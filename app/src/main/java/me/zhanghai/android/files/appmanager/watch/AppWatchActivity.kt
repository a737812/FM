/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager.watch

import android.content.Context
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Environment
import android.text.InputType
import android.text.TextUtils
import android.text.format.DateFormat
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java8.nio.file.Paths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.BuildConfig
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.app.clipboardManager
import me.zhanghai.android.files.filelist.FileListActivity
import me.zhanghai.android.files.linux.OmToolUi
import me.zhanghai.android.files.theme.custom.OpenManagerPalette
import me.zhanghai.android.files.ui.ThemedFastScroller
import me.zhanghai.android.files.ui.applyEdgeToEdgeInsets
import me.zhanghai.android.files.ui.bindToLifecycle
import me.zhanghai.android.files.util.copyText
import java.io.File
import java.util.Date

/** What an app does while it is used: its files, connections, processes and Android's services. */
class AppWatchActivity : AppActivity() {
    private lateinit var palette: OpenManagerPalette
    private lateinit var packageNameToWatch: String
    private lateinit var tabs: LinearLayout
    private lateinit var search: EditText
    private lateinit var status: TextView
    private lateinit var action: TextView
    private lateinit var openApp: TextView
    private lateinit var saveItem: MenuItem
    private var uid = -1
    private var sharedBy = 1
    private val adapter = RowAdapter()

    // Only touched with the lock: the file is read off the main thread.
    private val log = WatchLog()
    private val lock = Mutex()

    private enum class State { IDLE, STARTING, RUNNING, ENDED }

    private var state = State.IDLE
    private var tab: WatchLog.Group? = null
    private var failure: String? = null
    private var shownFor: String? = null

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        palette = OpenManagerPalette.from(this)
        packageNameToWatch = intent.getStringExtra(EXTRA_PACKAGE).orEmpty()
        val info = runCatching { packageManager.getApplicationInfo(packageNameToWatch, 0) }.getOrNull()
        if (info == null || !AppWatch.isSupported(this)) {
            finish()
            return
        }
        uid = info.uid
        sharedBy = packageManager.getPackagesForUid(uid)?.size ?: 1
        tab = savedInstanceState?.getString(STATE_TAB)?.let { WatchLog.Group.valueOf(it) }
        buildUi(info.loadLabel(packageManager).toString())
        lifecycleScope.launch {
            // Back to one that is still going on, or that ended meanwhile.
            val isRunning = withContext(Dispatchers.IO) {
                if (AppWatch.session(applicationContext)?.packageName != packageNameToWatch) null
                else AppWatch.isRunning(applicationContext)
            }
            if (isRunning != null) state = if (isRunning) State.RUNNING else State.ENDED
            showState()
            if (BuildConfig.DEBUG && savedInstanceState == null && intent.getBooleanExtra("DEMO_WATCH_START", false)) start()
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    refresh(false)
                    delay(REFRESH_MS)
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        tab?.let { outState.putString(STATE_TAB, it.name) }
    }

    override fun onDestroy() {
        super.onDestroy()
        // Left for good: it neither goes on nor stays on the phone.
        if (isFinishing && state != State.IDLE) {
            val context = applicationContext
            val packageName = packageNameToWatch
            Thread {
                // Waits for one that was starting. Another screen may have begun with another app.
                if (AppWatch.session(context)?.packageName == packageName) {
                    AppWatch.stop(context)
                    AppWatch.forget(context)
                }
                BinderNames.forget()
            }.start()
        }
    }

    // region The screen

    private fun buildUi(label: String) {
        val toolbar = MaterialToolbar(this).apply {
            title = label
            setSubtitle(R.string.om_watch_title)
            setBackgroundColor(palette.toolbarBg)
            setTitleTextColor(palette.textPrimary)
            setSubtitleTextColor(palette.textSecondary)
            setNavigationIcon(R.drawable.arrow_back_icon_white_24dp)
            navigationIcon?.setTint(palette.iconTint)
            setNavigationOnClickListener { finish() }
            overflowIcon?.setTint(palette.iconTint)
            saveItem = menu.add(R.string.om_watch_save).apply {
                setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
                setOnMenuItemClickListener {
                    save()
                    true
                }
            }
        }
        status = text(13f, palette.textPrimary)
        action = OmToolUi.pill(this, palette, getString(R.string.om_watch_start), true) {
            when (state) {
                State.RUNNING -> stop()
                State.STARTING -> Unit
                else -> start()
            }
        }
        openApp = OmToolUi.pill(this, palette, getString(R.string.om_app_open), false) { openApp() }
        openApp.isVisible = packageManager.getLaunchIntentForPackage(packageNameToWatch) != null
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = box(palette.cardBg)
            addView(status)
            addView(LinearLayout(context).apply {
                setPadding(0, dp(10), 0, 0)
                addView(action)
                addView(openApp, margins(start = 8))
            })
        }
        tabs = LinearLayout(this)
        search = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setSingleLine()
            setHint(R.string.search)
            textSize = 15f
            setTextColor(palette.textPrimary)
            setHintTextColor(palette.textSecondary)
            background = box(palette.cardBg)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            doAfterTextChanged { lifecycleScope.launch { refresh(true) } }
        }
        val list = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(context)
            adapter = this@AppWatchActivity.adapter
            itemAnimator = null
            setHasFixedSize(true)
            clipToPadding = false
            setPadding(0, 0, 0, dp(24))
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(palette.screenBg)
            addView(toolbar, wide())
            addView(card, wide().apply { setMargins(dp(12), dp(10), dp(12), 0) })
            addView(HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
                clipToPadding = false
                setPadding(dp(12), dp(10), dp(12), 0)
                addView(tabs)
            })
            addView(search, wide().apply { setMargins(dp(12), dp(10), dp(12), dp(6)) })
            addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        })
        toolbar.applyEdgeToEdgeInsets(applyTop = true, applyHorizontal = true)
        list.applyEdgeToEdgeInsets(applyBottom = true, applyHorizontal = true, includeIme = true)
        ThemedFastScroller.create(list)
        showTabs()
        showState()
    }

    private fun showTabs() {
        tabs.removeAllViews()
        for (group in listOf(null) + WatchLog.Group.entries) {
            val view = OmToolUi.pill(this, palette, getString(groupName(group)), group == tab) {
                if (tab != group) {
                    tab = group
                    showTabs()
                    lifecycleScope.launch { refresh(true) }
                }
            }
            view.isSelected = group == tab
            tabs.addView(view, margins(start = if (tabs.childCount == 0) 0 else 8))
        }
    }

    private fun groupName(group: WatchLog.Group?): Int = when (group) {
        null -> R.string.om_watch_all
        WatchLog.Group.FILES -> R.string.om_watch_files
        WatchLog.Group.NETWORK -> R.string.om_watch_network
        WatchLog.Group.PROCESSES -> R.string.om_watch_processes
        WatchLog.Group.SERVICES -> R.string.om_watch_services
    }

    private fun showState() {
        val lines = mutableListOf<String>()
        val problem = failure ?: log.error?.let { getString(R.string.om_watch_unsupported, it) }
        when {
            problem != null -> lines += problem
            state == State.IDLE -> lines += getString(R.string.om_watch_intro)
            state == State.STARTING || (state == State.RUNNING && !log.isReady) -> lines += getString(R.string.om_watch_preparing)
            state == State.RUNNING -> lines += getString(R.string.om_watch_running, AppWatch.MAX_MINUTES)
            log.ended == "time" -> lines += getString(R.string.om_watch_ended_time, AppWatch.MAX_MINUTES)
            log.ended == "size" -> lines += getString(R.string.om_watch_ended_size)
            else -> lines += getString(R.string.om_watch_ended)
        }
        if (sharedBy > 1) lines += getString(R.string.om_watch_shared, sharedBy)
        if (log.notSeen.isNotEmpty()) {
            lines += getString(R.string.om_watch_not_seen, log.notSeen.map { describe(it, "…").lowercase() }.distinct().joinToString(", "))
        }
        if (log.lost > 0) lines += getString(R.string.om_watch_lost, log.lost)
        if (log.isFull) lines += getString(R.string.om_watch_ended_size)
        // Asked over and over while it goes on: the screen is only laid out again for something new.
        show(status, lines.joinToString("\n\n"))
        show(action, getString(if (state == State.RUNNING) R.string.stop else R.string.om_watch_start))
        action.alpha = if (state == State.STARTING) 0.5f else 1f
        if (saveItem.isVisible != adapter.itemCount > 0) saveItem.isVisible = adapter.itemCount > 0
    }

    private fun show(view: TextView, text: String) {
        if (view.text.toString() != text) view.text = text
    }

    private suspend fun refresh(isAsked: Boolean) {
        if (state == State.IDLE) return
        val file = AppWatch.file(this)
        val group = tab
        val query = search.text.toString().trim()
        val rows = lock.withLock {
            withContext(Dispatchers.IO) {
                val isNew = runCatching { log.read(file, System.nanoTime()) }.getOrDefault(false)
                if (log.hasServices) BinderNames.load()
                if (isNew || isAsked || shownFor == null) log.rows(group, query) else null
            }
        }
        if (log.ended != null || log.error != null) state = State.ENDED
        if (rows != null) {
            shownFor = query
            adapter.show(rows)
        }
        showState()
    }

    // endregion

    // region Starting and stopping

    private fun start() {
        if (state == State.STARTING) return
        state = State.STARTING
        failure = null
        showState()
        lifecycleScope.launch {
            val error = lock.withLock {
                withContext(Dispatchers.IO) {
                    log.clear()
                    if (AppWatch.hasRoot()) AppWatch.start(applicationContext, packageNameToWatch, uid) else NO_ROOT
                }
            }
            shownFor = null
            adapter.show(emptyList())
            state = if (error == null) State.RUNNING else State.IDLE
            failure = when (error) {
                null -> null
                NO_ROOT -> getString(R.string.om_watch_needs_root)
                else -> getString(R.string.om_watch_unsupported, error)
            }
            showState()
            if (BuildConfig.DEBUG) Log.d(TAG, "start $packageNameToWatch uid=$uid error=$error")
        }
    }

    private fun stop() {
        state = State.STARTING
        showState()
        lifecycleScope.launch {
            withContext(Dispatchers.IO) { AppWatch.stop(applicationContext) }
            state = State.ENDED
            refresh(true)
        }
    }

    private fun openApp() {
        val intent = packageManager.getLaunchIntentForPackage(packageNameToWatch) ?: return
        runCatching { startActivity(intent) }.onFailure { toast(getString(R.string.om_app_no_launchable_ui)) }
    }

    // endregion

    // region Rows

    private fun describe(kind: String, detail: String): String = when (kind) {
        "open" -> getString(
            when (detail) {
                "write" -> R.string.om_watch_write
                "read_write" -> R.string.om_watch_read_write
                "create" -> R.string.om_watch_create
                "read" -> R.string.om_watch_read
                else -> R.string.om_watch_files
            }
        )
        "delete" -> getString(R.string.om_watch_delete)
        "delete_folder" -> getString(R.string.om_watch_delete_folder)
        "create_folder" -> getString(R.string.om_watch_create_folder)
        "rename" -> getString(R.string.om_watch_rename, detail)
        "permissions" -> getString(R.string.om_watch_permissions, detail)
        "connect" -> getString(R.string.om_watch_connect)
        "send" -> getString(R.string.om_watch_send)
        "listen" -> getString(R.string.om_watch_listen)
        "tls_sni", "tls_sni_write" -> getString(R.string.om_watch_tls)
        "run" -> getString(R.string.om_watch_run)
        "new_process" -> getString(R.string.om_watch_new_process)
        "exit" -> getString(R.string.om_watch_exit)
        "change_user" -> getString(R.string.om_watch_change_user, detail)
        "binder" -> getString(R.string.om_watch_services)
        else -> kind
    }

    private fun title(row: WatchLog.Row): String = when (row.kind) {
        "binder" -> {
            val code = row.detail.toIntOrNull() ?: 0
            "${row.text.substringAfterLast('.')}.${BinderNames.method(row.text, code) ?: "#$code"}"
        }
        else -> row.text
    }

    private fun subtitle(row: WatchLog.Row): String {
        // The kernel counts from when the phone started, like System.nanoTime().
        val at = System.currentTimeMillis() - (System.nanoTime() - row.lastNs) / 1_000_000
        val what = if (row.kind == "binder") row.text else describe(row.kind, row.detail)
        return "$what · ×${row.count} · ${DateFormat.format("HH:mm:ss", Date(at))}"
    }

    private inner class RowAdapter : RecyclerView.Adapter<RowHolder>() {
        private var shown = emptyList<WatchLog.Row>()

        @Suppress("NotifyDataSetChanged")
        fun show(rows: List<WatchLog.Row>) {
            shown = rows
            notifyDataSetChanged()
        }

        override fun getItemCount(): Int = shown.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RowHolder {
            val title = text(14f, palette.textPrimary).apply {
                maxLines = 3
                ellipsize = TextUtils.TruncateAt.MIDDLE
            }
            val subtitle = text(12f, palette.textSecondary).apply {
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            }
            val row = LinearLayout(this@AppWatchActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(9), dp(16), dp(9))
                val ripple = TypedValue()
                theme.resolveAttribute(android.R.attr.selectableItemBackground, ripple, true)
                setBackgroundResource(ripple.resourceId)
                addView(title)
                addView(subtitle)
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            }
            return RowHolder(row, title, subtitle)
        }

        override fun onBindViewHolder(holder: RowHolder, position: Int) {
            val row = shown[position]
            holder.title.text = title(row)
            holder.subtitle.text = subtitle(row)
            holder.itemView.setOnClickListener { showRow(row) }
        }
    }

    private class RowHolder(view: View, val title: TextView, val subtitle: TextView) : RecyclerView.ViewHolder(view)

    private fun showRow(row: WatchLog.Row) {
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(describe(row.kind, row.detail))
            .setMessage("${title(row)}\n\n${subtitle(row)}" + if (row.thread.isEmpty()) "" else "\n${row.thread}")
            .setPositiveButton(android.R.string.ok, null)
            .setNegativeButton(R.string.copy) { _, _ -> clipboardManager.copyText(title(row), this) }
        if (row.group == WatchLog.Group.FILES && row.text.startsWith("/")) {
            dialog.setNeutralButton(R.string.om_watch_go) { _, _ ->
                val folder = File(row.text).parent ?: "/"
                runCatching { startActivity(FileListActivity.createViewIntent(Paths.get(folder))) }
            }
        }
        dialog.create().bindToLifecycle(this).show()
    }

    private fun save() {
        lifecycleScope.launch {
            val file = withContext(Dispatchers.IO) {
                runCatching {
                    val folder = File(Environment.getExternalStorageDirectory(), "OM2/app-activity").apply { mkdirs() }
                    val name = "$packageNameToWatch-${DateFormat.format("yyyyMMdd-HHmmss", Date())}.txt"
                    val rows = lock.withLock { log.rows(null, "") }
                    File(folder, name).also { file ->
                        file.bufferedWriter().use { out ->
                            for (group in WatchLog.Group.entries) {
                                out.write("== ${getString(groupName(group))}\n")
                                rows.filter { it.group == group }.forEach { out.write("${title(it)}\t${subtitle(it)}\n") }
                            }
                        }
                    }
                }.getOrNull()
            }
            toast(if (file != null) getString(R.string.om_watch_saved, file.path) else getString(R.string.om_watch_save_failed))
        }
    }

    // endregion

    private fun text(size: Float, color: Int) = TextView(this).apply {
        textSize = size
        setTextColor(color)
        gravity = Gravity.START
    }

    private fun box(color: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(12).toFloat()
        setStroke(1, palette.dividerLineColor)
    }

    private fun wide() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

    private fun margins(start: Int) =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { marginStart = dp(start) }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    companion object {
        private const val TAG = "OMAppWatch"
        private const val EXTRA_PACKAGE = "package"
        private const val STATE_TAB = "tab"
        private const val REFRESH_MS = 700L
        private const val NO_ROOT = "no root"

        fun createIntent(context: Context, packageName: String): Intent =
            Intent(context, AppWatchActivity::class.java).putExtra(EXTRA_PACKAGE, packageName)
    }
}
