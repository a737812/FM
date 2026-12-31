/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.diskanalysis

import android.content.Context
import android.graphics.Typeface
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.ColorInt
import androidx.annotation.StringRes
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import me.zhanghai.android.files.R
import me.zhanghai.android.files.file.formatBinaryFileSize
import me.zhanghai.android.files.theme.custom.OpenManagerPalette
import java.text.NumberFormat
import java.util.Locale

/** The analysis from top to bottom: totals, categories, folders and largest files. */
class DiskAnalysisAdapter(
    private val palette: OpenManagerPalette,
    private val listener: Listener
) : RecyclerView.Adapter<DiskAnalysisAdapter.ViewHolder>() {

    interface Listener {
        fun onCancelAnalysis()
        fun onOpenFolder(folder: FolderUsage)
        fun onLeaveFolder()
        fun onFolderOptions(folder: FolderUsage)
        fun onFileOptions(file: LargeFile)
        fun onShowUnreadable(usage: DiskUsage)
    }

    /**
     * [share] draws a bar, from 0 to 1. A row with [dotColor] says what that color is. [button]
     * is for the row of the totals only.
     */
    private class Row(
        val title: CharSequence,
        val value: CharSequence = "",
        val detail: CharSequence = "",
        val isHeading: Boolean = false,
        val share: Float = -1f,
        @ColorInt val dotColor: Int = 0,
        val parts: LongArray? = null,
        val button: CharSequence? = null,
        val onClick: (() -> Unit)? = null,
        val onLongClick: (() -> Unit)? = null
    )

    private var rows: List<Row> = emptyList()
    private val colors = if (palette.isDark) DARK_COLORS else LIGHT_COLORS
    private val percentFormat = NumberFormat.getPercentInstance().apply { maximumFractionDigits = 1 }

    /** The row where the folders begin, or -1. */
    var foldersPosition = -1
        private set

    fun show(state: DiskAnalysisViewModel.State, context: Context) {
        rows = buildRows(state, context)
        // A few hundred light rows at most, of which only the ones on screen are drawn again.
        notifyDataSetChanged()
    }

    private fun buildRows(state: DiskAnalysisViewModel.State, context: Context): List<Row> {
        val rows = ArrayList<Row>()
        foldersPosition = -1
        val progress = state.progress
        val usage = state.usage
        if (progress != null) {
            rows += Row(
                context.getString(R.string.om_disk_analyzing),
                formatBinaryFileSize(progress.bytes),
                context.getString(R.string.om_disk_progress, number(progress.files), number(progress.folders)),
                isHeading = true, button = context.getString(android.R.string.cancel),
                onClick = listener::onCancelAnalysis
            )
        } else if (usage == null) {
            rows += Row(
                context.getString(if (state.isCancelled) R.string.om_disk_cancelled else R.string.error),
                detail = state.error.orEmpty(), isHeading = true
            )
        }
        if (usage == null) return rows
        val root = usage.root
        if (progress == null) {
            val space = state.space
            rows += Row(
                context.getString(R.string.om_disk_analyzed), formatBinaryFileSize(root.bytes),
                context.getString(R.string.om_disk_progress, number(root.files), number(usage.folderCount)) +
                    if (space == null) "" else "\n" + context.getString(
                        R.string.om_disk_used_of, formatBinaryFileSize(space.first), formatBinaryFileSize(space.second)
                    ),
                isHeading = true, parts = usage.categoryBytes
            )
        }
        if (usage.unreadableCount > 0) {
            // What Android counts as used and was not found is there, or is the system's and the apps'.
            val rest = state.space?.let { it.first - root.bytes } ?: 0
            rows += Row(
                context.resources.getQuantityString(
                    R.plurals.om_disk_unreadable, usage.unreadableCount, usage.unreadableCount
                ),
                detail = if (rest <= 0) context.getString(R.string.om_disk_unreadable_note)
                else context.getString(R.string.om_disk_unreadable_rest, formatBinaryFileSize(rest)),
                onClick = { listener.onShowUnreadable(usage) }
            )
        }
        for (category in FileCategory.entries) {
            val bytes = usage.categoryBytes[category.ordinal]
            val files = usage.categoryFiles[category.ordinal]
            if (files == 0L) continue
            rows += Row(
                context.getString(nameOf(category)), formatBinaryFileSize(bytes),
                context.getString(R.string.om_disk_category_detail, number(files), percent(bytes, root.bytes)),
                dotColor = colorOf(category)
            )
        }
        addFolders(state.trail, rows, context)
        rows += Row(context.getString(R.string.om_disk_largest_files), isHeading = true)
        if (usage.largestFiles.isEmpty()) rows += Row(context.getString(R.string.om_disk_no_files))
        val largest = usage.largestFiles.firstOrNull()?.bytes ?: 0
        for (file in usage.largestFiles) {
            rows += Row(
                file.name, formatBinaryFileSize(file.bytes),
                file.path.substringBeforeLast('/').removePrefix(root.path).ifEmpty { "/" },
                share = share(file.bytes, largest), dotColor = colorOf(FileCategory.of(file.name)),
                onClick = { listener.onFileOptions(file) }, onLongClick = { listener.onFileOptions(file) }
            )
        }
        return rows
    }

    private fun addFolders(trail: List<FolderUsage>, rows: ArrayList<Row>, context: Context) {
        val folder = trail.lastOrNull() ?: return
        foldersPosition = rows.size
        rows += Row(
            context.getString(R.string.om_disk_largest_folders),
            if (trail.size > 1) formatBinaryFileSize(folder.bytes) else "",
            if (trail.size > 1) folder.path else context.getString(R.string.om_disk_folders_hint), isHeading = true
        )
        if (trail.size > 1) {
            rows += Row("..", detail = trail[trail.size - 2].path, onClick = listener::onLeaveFolder)
        }
        for (child in folder.folders.orEmpty()) {
            rows += Row(
                child.name, formatBinaryFileSize(child.bytes),
                context.getString(R.string.om_disk_category_detail, number(child.files), percent(child.bytes, folder.bytes)),
                share = share(child.bytes, folder.bytes),
                onClick = { listener.onOpenFolder(child) }, onLongClick = { listener.onFolderOptions(child) }
            )
        }
        if (folder.otherFolders > 0) {
            rows += Row(
                context.getString(R.string.om_disk_other_folders, number(folder.otherFolders.toLong())),
                formatBinaryFileSize(folder.otherFoldersBytes), percent(folder.otherFoldersBytes, folder.bytes),
                share = share(folder.otherFoldersBytes, folder.bytes)
            )
        }
        if (folder.ownBytes > 0) {
            rows += Row(
                context.getString(R.string.om_disk_own_files), formatBinaryFileSize(folder.ownBytes),
                percent(folder.ownBytes, folder.bytes), share = share(folder.ownBytes, folder.bytes)
            )
        }
    }

    private fun share(bytes: Long, total: Long): Float = if (total <= 0) 0f else (bytes.toDouble() / total).toFloat()

    private fun percent(bytes: Long, total: Long): String =
        percentFormat.format(if (total <= 0) 0.0 else bytes.toDouble() / total)

    private fun number(value: Long): String = String.format(Locale.getDefault(), "%,d", value)

    @ColorInt
    private fun colorOf(category: FileCategory): Int =
        if (category == FileCategory.OTHER) palette.textSecondary else colors[category.ordinal]

    @StringRes
    private fun nameOf(category: FileCategory): Int = when (category) {
        FileCategory.IMAGES -> R.string.om_disk_images
        FileCategory.VIDEO -> R.string.om_disk_video
        FileCategory.AUDIO -> R.string.om_disk_audio
        FileCategory.DOCUMENTS -> R.string.om_disk_documents
        FileCategory.APK -> R.string.om_disk_apks
        FileCategory.ARCHIVES -> R.string.om_disk_archives
        FileCategory.OTHER -> R.string.om_disk_other
    }

    override fun getItemCount(): Int = rows.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder = ViewHolder(parent.context, palette)

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val row = rows[position]
        holder.title.text = row.title
        holder.title.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (row.isHeading) 17f else 15f)
        holder.title.setTypeface(null, if (row.isHeading) Typeface.BOLD else Typeface.NORMAL)
        holder.value.text = row.value
        holder.detail.isVisible = row.detail.isNotEmpty()
        holder.detail.text = row.detail
        holder.dot.isVisible = row.dotColor != 0
        holder.dot.show(floatArrayOf(1f), intArrayOf(row.dotColor))
        holder.bar.isVisible = row.share >= 0 || row.parts != null
        if (row.parts != null) {
            val total = row.parts.sum()
            holder.bar.show(
                FloatArray(row.parts.size) { share(row.parts[it], total) },
                IntArray(row.parts.size) { colorOf(FileCategory.entries[it]) }
            )
        } else if (row.share >= 0) {
            holder.bar.show(floatArrayOf(row.share), intArrayOf(palette.accentColor))
        }
        holder.bar.layoutParams.height = holder.dp(if (row.parts != null) 14 else 4)
        holder.button.isVisible = row.button != null
        holder.button.text = row.button
        holder.button.setOnClickListener(row.onClick?.takeIf { row.button != null }?.let { click -> View.OnClickListener { click() } })
        val click = row.onClick?.takeIf { row.button == null }
        holder.itemView.setOnClickListener(click?.let { View.OnClickListener { _ -> it() } })
        holder.itemView.isClickable = click != null
        holder.itemView.setOnLongClickListener(row.onLongClick?.let { View.OnLongClickListener { _ -> it(); true } })
        holder.itemView.isLongClickable = row.onLongClick != null
        holder.itemView.setPadding(holder.dp(16), holder.dp(if (row.isHeading) 18 else 9), holder.dp(16), holder.dp(9))
    }

    class ViewHolder(context: Context, palette: OpenManagerPalette) : RecyclerView.ViewHolder(LinearLayout(context)) {
        private val density = context.resources.displayMetrics.density
        fun dp(value: Int): Int = (value * density).toInt()

        val dot = ShareBarView(context, null)
        val title = TextView(context).apply {
            setTextColor(palette.textPrimary)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.MIDDLE
        }
        val value = TextView(context).apply {
            setTextColor(palette.textPrimary)
            textSize = 14f
            maxLines = 1
        }
        val detail = TextView(context).apply {
            setTextColor(palette.textSecondary)
            textSize = 12.5f
        }
        val bar = ShareBarView(context, palette.dividerLineColor)
        val button = Button(context)

        init {
            val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
            val match = ViewGroup.LayoutParams.MATCH_PARENT
            val firstLine = LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(dot, LinearLayout.LayoutParams(dp(12), dp(12)).apply { marginEnd = dp(10) })
                addView(title, LinearLayout.LayoutParams(0, wrap, 1f))
                addView(value, LinearLayout.LayoutParams(wrap, wrap).apply { marginStart = dp(12) })
            }
            (itemView as LinearLayout).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = RecyclerView.LayoutParams(match, wrap)
                val ripple = TypedValue()
                context.theme.resolveAttribute(android.R.attr.selectableItemBackground, ripple, true)
                setBackgroundResource(ripple.resourceId)
                addView(firstLine, LinearLayout.LayoutParams(match, wrap))
                addView(detail, LinearLayout.LayoutParams(match, wrap).apply { topMargin = dp(2) })
                addView(bar, LinearLayout.LayoutParams(match, dp(4)).apply { topMargin = dp(6) })
                addView(button, LinearLayout.LayoutParams(match, wrap).apply { topMargin = dp(8) })
            }
        }
    }

    private companion object {
        // Of FileCategory, in its order and without OTHER, which is gray. Neighbors were checked to
        // be told apart with any kind of color vision, and every color has its name beside it.
        val LIGHT_COLORS = intArrayOf(
            0xFF257DE0.toInt(), 0xFFF47230.toInt(), 0xFF00B894.toInt(), 0xFFF2A600.toInt(), 0xFFEE7FAC.toInt(), 0xFF008A17.toInt()
        )
        val DARK_COLORS = intArrayOf(
            0xFF338CED.toInt(), 0xFFE76624.toInt(), 0xFF00A888.toInt(), 0xFFD28E05.toInt(), 0xFFE24D8B.toInt(), 0xFF0AAC23.toInt()
        )
    }
}
