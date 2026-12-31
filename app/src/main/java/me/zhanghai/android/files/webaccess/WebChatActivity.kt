/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.webaccess

import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputFilter
import android.text.InputType
import android.text.format.DateUtils
import android.view.Gravity
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.appcompat.widget.Toolbar
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java8.nio.file.Path
import java8.nio.file.Paths
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.app.clipboardManager
import me.zhanghai.android.files.file.MimeType
import me.zhanghai.android.files.file.formatBinaryFileSize
import me.zhanghai.android.files.filelist.FileListActivity
import me.zhanghai.android.files.provider.common.isDirectory
import me.zhanghai.android.files.provider.common.newInputStream
import me.zhanghai.android.files.provider.common.size
import me.zhanghai.android.files.provider.linux.isLinuxPath
import me.zhanghai.android.files.theme.custom.OpenManagerPalette
import me.zhanghai.android.files.ui.applyEdgeToEdgeInsets
import me.zhanghai.android.files.util.copyText
import me.zhanghai.android.files.util.showToast
import java.io.File

/** Messages and files between this phone and the browsers connected to it (#46). */
class WebChatActivity : AppActivity() {
    private lateinit var palette: OpenManagerPalette
    private lateinit var emptyText: TextView
    private lateinit var list: RecyclerView
    private lateinit var input: EditText
    private lateinit var sendButton: ImageButton
    private lateinit var attachButton: ImageButton
    private val adapter = MessageAdapter()

    private val filePicker = registerForActivityResult(FileListActivity.OpenFileContract()) { path ->
        if (path != null) sendFile(path)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        palette = OpenManagerPalette.from(this)
        val toolbar = Toolbar(this).apply {
            setBackgroundColor(palette.toolbarBg)
            setTitleTextColor(palette.textPrimary)
            setTitle(R.string.om_web_chat_title)
            setNavigationIcon(R.drawable.arrow_back_icon_white_24dp)
            navigationIcon?.setTint(palette.iconTint)
            setNavigationOnClickListener { finish() }
            minimumHeight = dp(56)
        }
        emptyText = TextView(this).apply {
            setTextColor(palette.textSecondary)
            setPadding(dp(24), dp(24), dp(24), dp(24))
            setLineSpacing(0f, 1.15f)
        }
        list = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@WebChatActivity).apply { stackFromEnd = true }
            adapter = this@WebChatActivity.adapter
            itemAnimator = null
            clipToPadding = false
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        input = EditText(this).apply {
            id = R.id.webChatInput
            setHint(R.string.om_web_chat_hint)
            setTextColor(palette.textPrimary)
            setHintTextColor(palette.textSecondary)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            maxLines = 5
            filters = arrayOf(InputFilter.LengthFilter(WebChat.MAX_TEXT))
        }
        attachButton = iconButton(R.drawable.add_icon_white_24dp, R.string.om_web_chat_attach) {
            filePicker.launch(listOf(MimeType.ANY))
        }
        sendButton = iconButton(R.drawable.ic_compose_send_24dp, R.string.om_web_chat_send) { sendText() }
        val inputBar = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(palette.bottomBarBg)
            setPadding(dp(4), dp(4), dp(4), dp(4))
            addView(attachButton, LinearLayout.LayoutParams(dp(48), dp(48)))
            addView(input, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(sendButton, LinearLayout.LayoutParams(dp(48), dp(48)))
        }
        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(palette.bottomBarBg)
            addView(inputBar)
        }
        val match = ViewGroup.LayoutParams.MATCH_PARENT
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(palette.screenBg)
            addView(toolbar, LinearLayout.LayoutParams(match, wrap))
            addView(emptyText, LinearLayout.LayoutParams(match, wrap))
            addView(list, LinearLayout.LayoutParams(match, 0, 1f))
            addView(bottom, LinearLayout.LayoutParams(match, wrap))
        })
        toolbar.applyEdgeToEdgeInsets(applyTop = true, applyHorizontal = true)
        list.applyEdgeToEdgeInsets(applyHorizontal = true)
        bottom.applyEdgeToEdgeInsets(applyBottom = true, applyHorizontal = true, includeIme = true)

        WebAccessService.status.observe(this) { status ->
            sendButton.isEnabled = status.running
            attachButton.isEnabled = status.running
            showEmptyText()
        }
        WebAccessService.messages.observe(this) { messages ->
            val isNew = messages.size != adapter.messages.size ||
                messages.lastOrNull()?.id != adapter.messages.lastOrNull()?.id
            if (isNew) {
                adapter.messages = messages
                adapter.notifyDataSetChanged()
                if (messages.isNotEmpty()) list.scrollToPosition(messages.size - 1)
            }
            showEmptyText()
            // Observers are only called while the screen is seen.
            WebAccessService.markMessagesSeen()
        }
    }

    private fun showEmptyText() {
        val isRunning = WebAccessService.status.value?.running == true
        emptyText.isVisible = !isRunning || adapter.messages.isEmpty()
        emptyText.text = if (isRunning) {
            getString(R.string.om_web_chat_empty, WebAccessService.receivedFolder.path)
        } else {
            getString(R.string.om_web_chat_stopped)
        }
    }

    private fun iconButton(@DrawableRes icon: Int, @StringRes description: Int, onClick: () -> Unit) =
        ImageButton(this).apply {
            setImageResource(icon)
            setColorFilter(palette.accentColor)
            background = null
            contentDescription = getString(description)
            setOnClickListener { onClick() }
        }

    private fun sendText() {
        val chat = WebAccessService.chat ?: return
        try {
            if (chat.send(true, input.text.toString()) != null) input.text.clear()
        } catch (_: WebChat.TooLongException) {
            // The field does not take more than that.
        }
    }

    private fun sendFile(path: Path) {
        lifecycleScope.launch {
            val attachment = try {
                withContext(Dispatchers.IO) {
                    if (path.isDirectory()) null
                    else WebChat.Attachment(
                        path.fileName.toString(), path.size(), path.toString().takeIf { path.isLinuxPath }
                    ) { path.newInputStream() }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                showToast(e.message ?: e.toString())
                return@launch
            }
            if (attachment != null) WebAccessService.chat?.send(true, attachment)
        }
    }

    private fun onMessageClick(message: WebChat.Message) {
        val attachment = message.attachment
        if (attachment == null) {
            clipboardManager.copyText(message.text, this)
            return
        }
        val location = attachment.location ?: return
        if (File(location).exists()) {
            startActivity(FileListActivity.createLocateFileIntent(this, Paths.get(location)))
        } else {
            showToast(R.string.om_web_chat_file_gone)
        }
    }

    private inner class MessageAdapter : RecyclerView.Adapter<MessageHolder>() {
        var messages: List<WebChat.Message> = emptyList()

        override fun getItemCount(): Int = messages.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): MessageHolder = MessageHolder()

        override fun onBindViewHolder(holder: MessageHolder, position: Int) = holder.bind(messages[position])
    }

    private inner class MessageHolder : RecyclerView.ViewHolder(LinearLayout(this@WebChatActivity)) {
        private val background = GradientDrawable().apply { cornerRadius = dp(14).toFloat() }
        private val text = TextView(this@WebChatActivity).apply { textSize = 15f }
        private val detail = TextView(this@WebChatActivity).apply { textSize = 11.5f }
        private val bubble = LinearLayout(this@WebChatActivity).apply {
            orientation = LinearLayout.VERTICAL
            background = this@MessageHolder.background
            setPadding(dp(12), dp(8), dp(12), dp(8))
            addView(text)
            addView(detail)
        }

        init {
            (itemView as LinearLayout).apply {
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                )
                addView(bubble)
            }
        }

        fun bind(message: WebChat.Message) {
            val attachment = message.attachment
            val textColor = if (message.fromPhone) palette.onAccentColor else palette.textPrimary
            background.setColor(if (message.fromPhone) palette.accentColor else palette.cardBg)
            text.setTextColor(textColor)
            text.text = attachment?.name ?: message.text
            text.setTypeface(null, if (attachment != null) Typeface.BOLD else Typeface.NORMAL)
            val time = DateUtils.formatDateTime(this@WebChatActivity, message.timeMillis, DateUtils.FORMAT_SHOW_TIME)
            detail.setTextColor(if (message.fromPhone) textColor else palette.textSecondary)
            detail.text = if (attachment == null) time else formatBinaryFileSize(attachment.size) + " · " + time
            (itemView as LinearLayout).gravity = if (message.fromPhone) Gravity.END else Gravity.START
            val margin = dp(48)
            itemView.setPadding(if (message.fromPhone) margin else 0, dp(3), if (message.fromPhone) 0 else margin, dp(3))
            bubble.setOnClickListener { onMessageClick(message) }
        }
    }
}
