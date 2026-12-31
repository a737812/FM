/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.text

import android.content.res.ColorStateList
import android.graphics.Typeface
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import androidx.core.widget.ImageViewCompat
import androidx.lifecycle.lifecycleScope
import java8.nio.file.Path
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.BuildConfig
import me.zhanghai.android.files.R
import me.zhanghai.android.files.databinding.TextEditorActivityBinding
import me.zhanghai.android.files.provider.common.isDirectory
import me.zhanghai.android.files.provider.common.newDirectoryStream
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.theme.custom.OpenManagerPalette
import me.zhanghai.android.files.util.DesktopInputPolicy
import me.zhanghai.android.files.util.valueCompat

/**
 * The folder of the open file, in a column beside the editor on landscape screens wide enough for
 * both (see [DesktopInputPolicy.isFolderPanelAvailable]): a tap opens another file of it, or goes
 * into a folder. It reads names only, in the background, and nothing at all while it is hidden.
 */
internal class EditorFolderPanel(
    private val activity: TextEditorActivity,
    private val binding: TextEditorActivityBinding,
    private val onOpenFile: (Path) -> Unit
) {
    /** One row. [name] is kept apart: getting it from a remote path is not free. */
    class Entry(val path: Path, val name: String, val isDirectory: Boolean)

    private val palette = OpenManagerPalette.from(activity)
    private val adapter = EntryAdapter()
    private var entries: List<Entry> = emptyList()
    private var folder: Path? = null
    /** The folder [entries] are from: not [folder] yet while that one is being read. */
    private var loadedFolder: Path? = null
    private var currentFile: Path? = null
    private var loadJob: Job? = null

    /** Width of the list itself, without the bars or the cutout at the screen's edge. */
    private val contentWidth: Int

    val isShown: Boolean
        get() = binding.folderPanel.isVisible

    init {
        val configuration = activity.resources.configuration
        val density = activity.resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()

        contentWidth = dp(DesktopInputPolicy.folderPanelWidthDp(configuration.screenWidthDp))
        binding.folderPanel.updateLayoutParams<ViewGroup.LayoutParams> { width = contentWidth }
        val barHeight = dp(DesktopInputPolicy.barHeightDp(DesktopInputPolicy.isCompactHeight(configuration)))
        for (view in listOf<View>(binding.folderPanelTitle, binding.folderPanelUp, binding.folderPanelClose)) {
            view.updateLayoutParams<ViewGroup.LayoutParams> { height = barHeight }
        }

        binding.folderPanel.setBackgroundColor(palette.drawerBg)
        binding.folderPanelHeader.setBackgroundColor(palette.toolbarBg)
        binding.folderPanelDivider.setBackgroundColor(palette.dividerLineColor)
        binding.folderPanelTitle.setTextColor(palette.textPrimary)
        binding.folderPanelMessage.setTextColor(palette.textSecondary)
        for (button in listOf<ImageButton>(binding.folderPanelUp, binding.folderPanelClose)) {
            ImageViewCompat.setImageTintList(button, ColorStateList.valueOf(palette.iconTint))
        }
        binding.folderPanelUp.setOnClickListener { folder?.parent?.let { load(it) } }

        binding.folderPanelList.adapter = adapter
        binding.folderPanelList.setOnItemClickListener { _, _, position, _ ->
            val entry = entries.getOrNull(position) ?: return@setOnItemClickListener
            if (entry.isDirectory) load(entry.path) else onOpenFile(entry.path)
        }
    }

    /**
     * Shows the folder of [file], with that file marked. For the same file as before the panel
     * stays in the folder the user went to; [reload] reads it again.
     */
    fun show(file: Path, reload: Boolean) {
        val parent = file.parent ?: return hide()
        val target = folder?.takeIf { file == currentFile } ?: parent
        currentFile = file
        setShown(true)
        if (reload || target != folder) load(target) else adapter.notifyDataSetChanged()
    }

    fun hide() {
        loadJob?.cancel()
        loadJob = null
        folder = null
        loadedFolder = null
        entries = emptyList()
        adapter.notifyDataSetChanged()
        setShown(false)
    }

    private fun setShown(shown: Boolean) {
        binding.folderPanel.isVisible = shown
        binding.folderPanelDivider.isVisible = shown
    }

    /** The panel is at the screen's start edge: it keeps clear of the bars and the cutout there. */
    fun applyInsets(left: Int, top: Int, right: Int, bottom: Int) {
        val isRtl = binding.root.layoutDirection == View.LAYOUT_DIRECTION_RTL
        val edge = if (isRtl) right else left
        val panelWidth = contentWidth + edge
        if (binding.folderPanel.layoutParams.width != panelWidth) {
            binding.folderPanel.updateLayoutParams<ViewGroup.LayoutParams> { width = panelWidth }
        }
        binding.folderPanel.updatePadding(left = if (isRtl) 0 else edge, right = if (isRtl) edge else 0)
        binding.folderPanelHeader.updatePadding(top = top)
        binding.folderPanelList.updatePadding(bottom = bottom)
    }

    private fun load(target: Path) {
        val isSameFolder = target == loadedFolder
        folder = target
        binding.folderPanelTitle.text = target.fileName?.toString()?.takeIf { it.isNotEmpty() } ?: target.toString()
        binding.folderPanelUp.isEnabled = target.parent != null
        binding.folderPanelUp.alpha = if (target.parent != null) 1f else 0.35f
        if (!isSameFolder) {
            loadedFolder = null
            entries = emptyList()
            adapter.notifyDataSetChanged()
        }
        binding.folderPanelMessage.isVisible = false
        val showHidden = Settings.FILE_LIST_SHOW_HIDDEN_FILES.valueCompat
        val shownFile = currentFile
        loadJob?.cancel()
        loadJob = activity.lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                try {
                    val read = target.newDirectoryStream().use { stream ->
                        stream.mapNotNull { path ->
                            ensureActive()
                            val name = path.fileName?.toString() ?: return@mapNotNull null
                            if (!showHidden && name.startsWith(".") && path != shownFile) return@mapNotNull null
                            Entry(path, name, path.isDirectory())
                        }
                    }
                    sorted(read)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // No permission, a server that is gone, an archive that was deleted.
                    android.util.Log.w("OMEditorFolder", "The folder could not be read", e)
                    null
                }
            }
            entries = result.orEmpty()
            loadedFolder = target
            adapter.notifyDataSetChanged()
            binding.folderPanelMessage.setText(if (result == null) R.string.error else R.string.empty)
            binding.folderPanelMessage.isVisible = entries.isEmpty()
            if (!isSameFolder) {
                val position = entries.indexOfFirst { it.path == currentFile }
                binding.folderPanelList.setSelection((position - 2).coerceAtLeast(0))
            }
            if (BuildConfig.DEBUG) android.util.Log.d("OMEditorFolder", "folder=$target entries=${entries.size}")
        }
    }

    private inner class EntryAdapter : BaseAdapter() {
        override fun getCount(): Int = entries.size
        override fun getItem(position: Int): Any = entries[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val view = convertView
                ?: activity.layoutInflater.inflate(R.layout.text_editor_folder_item, parent, false)
            val entry = entries[position]
            val isCurrent = entry.path == currentFile
            view.findViewById<TextView>(R.id.folderItemName).apply {
                text = entry.name
                setTextColor(if (isCurrent) palette.accentColor else palette.filePrimaryText)
                setTypeface(null, if (isCurrent) Typeface.BOLD else Typeface.NORMAL)
            }
            view.findViewById<ImageView>(R.id.folderItemIcon).apply {
                setImageResource(
                    if (entry.isDirectory) R.drawable.directory_icon_white_24dp else R.drawable.text_file_icon_white_24dp
                )
                ImageViewCompat.setImageTintList(
                    this,
                    ColorStateList.valueOf(
                        if (isCurrent || entry.isDirectory) palette.accentColor else palette.textSecondary
                    )
                )
            }
            return view
        }
    }

    companion object {
        /** Folders first, then by name without looking at the case. */
        fun sorted(entries: List<Entry>): List<Entry> = entries.sortedWith(
            compareBy<Entry> { !it.isDirectory }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name }
        )
    }
}
