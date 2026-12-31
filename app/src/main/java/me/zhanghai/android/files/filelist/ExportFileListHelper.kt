/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.ColorStateList
import android.widget.CheckBox
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.LifecycleOwner
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java8.nio.file.LinkOption
import java8.nio.file.Path
import java8.nio.file.Paths
import java8.nio.file.attribute.BasicFileAttributes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.file.FileItem
import me.zhanghai.android.files.provider.archive.isArchivePath
import me.zhanghai.android.files.provider.common.deleteIfExists
import me.zhanghai.android.files.provider.common.newDirectoryStream
import me.zhanghai.android.files.provider.common.newOutputStream
import me.zhanghai.android.files.provider.common.readAttributes
import me.zhanghai.android.files.theme.custom.OpenManagerPalette
import me.zhanghai.android.files.ui.bindToLifecycle
import me.zhanghai.android.files.ui.isUiAlive
import me.zhanghai.android.files.ui.runWithProgressDialog
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object ExportFileListHelper {

    fun showDialog(
        activity: Activity,
        currentDir: Path,
        allFiles: List<FileItem>,
        selectedFiles: List<FileItem>?,
        onComplete: () -> Unit
    ) {
        if (!activity.isUiAlive) return
        val filesToExport = if (!selectedFiles.isNullOrEmpty()) {
            selectedFiles.filter { !it.isParentDirectoryItem }
        } else {
            allFiles.filter { !it.isParentDirectoryItem }
        }

        if (filesToExport.isEmpty()) {
            Toast.makeText(activity, R.string.om_export_no_files, Toast.LENGTH_SHORT).show()
            return
        }

        val context = activity
        val palette = OpenManagerPalette.from(context)
        val container = android.widget.LinearLayout(context).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(48, 24, 48, 16)
        }

        val scopeInfo = TextView(context).apply {
            text = if (!selectedFiles.isNullOrEmpty()) {
                context.getString(R.string.export_file_list_selected, filesToExport.size)
            } else {
                context.getString(R.string.export_file_list_all, filesToExport.size)
            }
            textSize = 15f
            setTextColor(palette.textPrimary)
            setPadding(0, 0, 0, 16)
        }
        container.addView(scopeInfo)

        val formatLabel = TextView(context).apply {
            text = context.getString(R.string.export_file_list_format)
            textSize = 13f
            setTextColor(palette.textSecondary)
        }
        container.addView(formatLabel)

        val radioGroup = RadioGroup(context)
        val formats = listOf(
            0 to context.getString(R.string.export_file_list_names_only),
            1 to context.getString(R.string.export_file_list_names_sizes),
            2 to context.getString(R.string.export_file_list_full_paths),
            3 to context.getString(R.string.export_file_list_full_details)
        )

        var selectedFormat = 0
        val tintList = ColorStateList.valueOf(palette.accentColor)
        for ((id, label) in formats) {
            val rb = RadioButton(context).apply {
                text = label
                this.id = id
                setTextColor(palette.textPrimary)
                buttonTintList = tintList
                if (id == 0) isChecked = true
            }
            radioGroup.addView(rb)
        }
        container.addView(radioGroup)

        radioGroup.setOnCheckedChangeListener { _, checkedId ->
            selectedFormat = checkedId
        }

        val allLevels = CheckBox(context).apply {
            setText(R.string.om_export_all_levels)
            setTextColor(palette.textPrimary)
            buttonTintList = tintList
            isChecked = false
        }
        // The screens of the main list are all FragmentActivity: the tree needs their scope.
        val treeActivity = activity as? FragmentActivity
        if (treeActivity != null && filesToExport.any { it.attributes.isDirectory }) container.addView(allLevels)

        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.export_file_list_title)
            .setView(container)
            .setPositiveButton(R.string.export_file_list_copy_clipboard) { _, _ ->
                if (allLevels.isChecked && treeActivity != null) {
                    exportTree(treeActivity, currentDir, filesToExport, selectedFormat, toClipboard = true, onComplete)
                    return@setPositiveButton
                }
                val text = generateExportText(filesToExport, selectedFormat)
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("File List", text))
                Toast.makeText(
                    activity,
                    context.getString(R.string.export_file_list_copied, filesToExport.size),
                    Toast.LENGTH_SHORT
                ).show()
                onComplete()
            }
            .setNeutralButton(R.string.export_file_list_save_file) { _, _ ->
                if (allLevels.isChecked && treeActivity != null) {
                    exportTree(treeActivity, currentDir, filesToExport, selectedFormat, toClipboard = false, onComplete)
                    return@setNeutralButton
                }
                saveExportToFileAsync(activity, currentDir, filesToExport, selectedFormat, onComplete)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        if (activity is LifecycleOwner) {
            dialog.bindToLifecycle(activity)
        }
        if (activity.isUiAlive) {
            dialog.show()
        }
    }

    /** Everything inside the folders too, written while it is found; it can be cancelled. */
    private fun exportTree(
        activity: FragmentActivity,
        currentDir: Path,
        files: List<FileItem>,
        format: Int,
        toClipboard: Boolean,
        onComplete: () -> Unit
    ) {
        val title = activity.getString(R.string.export_file_list_title)
        activity.runWithProgressDialog(title, activity.getString(R.string.loading), cancelButton = true) { update ->
            val outcome = runCatching {
                withContext(Dispatchers.IO) {
                    var lastUpdate = 0L
                    val onProgress = { items: Int ->
                        val now = System.nanoTime()
                        if (now - lastUpdate > PROGRESS_INTERVAL_NANOS) {
                            lastUpdate = now
                            update(activity.getString(R.string.om_export_progress, items))
                        }
                        isActive
                    }
                    if (toClipboard) {
                        val text = FileTreeExport.LimitedText(MAX_CLIPBOARD_CHARS)
                        TreeOutcome(writeTree(activity, files, null, format, text, onProgress), null, text.toString())
                    } else {
                        saveTree(activity, currentDir, files, format, onProgress)
                    }
                }
            }
            if (!activity.isUiAlive) return@runWithProgressDialog
            outcome.fold(
                onSuccess = {
                    val message = if (it.text != null) {
                        val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        clipboard.setPrimaryClip(ClipData.newPlainText("File List", it.text))
                        activity.getString(R.string.export_file_list_copied, it.result.items)
                    } else {
                        activity.getString(R.string.om_export_tree_saved, it.result.items, it.file!!.toUserFriendlyString())
                    }
                    val note = if (it.result.unreadable == 0) "" else "\n" + activity.resources.getQuantityString(
                        R.plurals.om_export_unreadable, it.result.unreadable, it.result.unreadable
                    )
                    Toast.makeText(activity, message + note, Toast.LENGTH_LONG).show()
                    onComplete()
                },
                onFailure = { e ->
                    if (e is CancellationException) throw e
                    if (e is FileTreeExport.CancelledException) return@fold
                    val message = if (e is FileTreeExport.LimitedText.TooLongException) {
                        activity.getString(R.string.om_export_too_long_for_clipboard)
                    } else {
                        activity.getString(R.string.om_export_save_failed, e.message.orEmpty())
                    }
                    Toast.makeText(activity, message, Toast.LENGTH_LONG).show()
                }
            )
        }
    }

    private class TreeOutcome(val result: FileTreeExport.Result, val file: Path?, val text: String?)

    /** In the folder itself, or in Download where that one cannot be written (as an archive). */
    private fun saveTree(
        context: Context,
        currentDir: Path,
        files: List<FileItem>,
        format: Int,
        onProgress: (Int) -> Boolean
    ): TreeOutcome {
        val inDownload = Paths.get("/storage/emulated/0/Download/file_list_${System.currentTimeMillis()}.txt")
        var target = if (currentDir.isArchivePath) inDownload else currentDir.resolve("file_list.txt")
        val output = try {
            target.newOutputStream()
        } catch (e: IOException) {
            if (target == inDownload) throw e
            target = inDownload
            target.newOutputStream()
        }
        var isComplete = false
        try {
            val result = output.bufferedWriter().use { writeTree(context, files, target, format, it, onProgress) }
            isComplete = true
            return TreeOutcome(result, target, null)
        } finally {
            // Cancelled or failed: half a list would look like a whole one.
            if (!isComplete) runCatching { target.deleteIfExists() }
        }
    }

    private fun writeTree(
        context: Context,
        files: List<FileItem>,
        /** The list itself, which is not part of it. */
        target: Path?,
        format: Int,
        out: Appendable,
        onProgress: (Int) -> Boolean
    ): FileTreeExport.Result {
        val roots = files.filter { it.path != target }.map {
            FileTreeExport.Node(
                it.path, it.name, it.path.toUserFriendlyString(), it.attributes.isDirectory,
                it.attributesNoFollowLinks.isSymbolicLink, it.attributes.size(),
                it.attributes.lastModifiedTime().toMillis()
            )
        }
        val texts = FileTreeExport.Texts(context.getString(R.string.om_export_unreadable_mark)) {
            context.resources.getQuantityString(R.plurals.om_export_unreadable, it, it)
        }
        return FileTreeExport.write(roots, { childrenOf(it.ref, target) }, format, texts, out, onProgress)
    }

    /** Folders first and by name. An entry whose attributes cannot be read is still listed. */
    private fun childrenOf(folder: Path, target: Path?): List<FileTreeExport.Node<Path>> {
        val nodes = ArrayList<FileTreeExport.Node<Path>>()
        folder.newDirectoryStream().use { stream ->
            for (child in stream) {
                if (child == target) continue
                val attributes = try {
                    child.readAttributes(BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
                } catch (_: IOException) {
                    null
                }
                nodes.add(
                    FileTreeExport.Node(
                        child, child.name, child.toUserFriendlyString(), attributes?.isDirectory == true,
                        attributes?.isSymbolicLink == true, attributes?.size() ?: 0,
                        attributes?.lastModifiedTime()?.toMillis() ?: 0
                    )
                )
            }
        }
        nodes.sortWith(
            compareBy<FileTreeExport.Node<Path>> { !it.isDirectory }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name }
        )
        return nodes
    }

    private fun saveExportToFileAsync(
        activity: Activity,
        currentDir: Path,
        filesToExport: List<FileItem>,
        selectedFormat: Int,
        onComplete: () -> Unit
    ) {
        val destPath = if (currentDir.isArchivePath) {
            Paths.get("/storage/emulated/0/Download/file_list_${System.currentTimeMillis()}.txt")
        } else {
            currentDir.resolve("file_list.txt")
        }
        val destName = destPath.fileName.toString()

        val writeWorker = {
            val text = generateExportText(filesToExport, selectedFormat)
            destPath.newOutputStream().use { out ->
                out.write(text.toByteArray(Charsets.UTF_8))
            }
        }

        if (activity is FragmentActivity) {
            activity.runWithProgressDialog(
                title = activity.getString(R.string.export_file_list_title),
                initialMessage = activity.getString(R.string.loading)
            ) {
                val res = runCatching {
                    withContext(Dispatchers.IO) { writeWorker() }
                }
                if (!activity.isUiAlive) return@runWithProgressDialog
                res.fold(
                    onSuccess = {
                        Toast.makeText(
                            activity,
                            activity.getString(R.string.export_file_list_saved, destName),
                            Toast.LENGTH_SHORT
                        ).show()
                        onComplete()
                    },
                    onFailure = { e ->
                        Toast.makeText(activity, activity.getString(R.string.om_export_save_failed, e.message.orEmpty()), Toast.LENGTH_SHORT).show()
                    }
                )
            }
            return
        }

        CoroutineScope(Dispatchers.IO).launch {
            val res = runCatching { writeWorker() }
            withContext(Dispatchers.Main) {
                if (!activity.isUiAlive) return@withContext
                res.fold(
                    onSuccess = {
                        Toast.makeText(
                            activity,
                            activity.getString(R.string.export_file_list_saved, destName),
                            Toast.LENGTH_SHORT
                        ).show()
                        onComplete()
                    },
                    onFailure = { e ->
                        Toast.makeText(activity, activity.getString(R.string.om_export_save_failed, e.message.orEmpty()), Toast.LENGTH_SHORT).show()
                    }
                )
            }
        }
    }

    internal fun generateExportText(files: List<FileItem>, format: Int): String {
        val dateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
        val sb = StringBuilder()

        for (file in files) {
            val name = file.name
            val size = FileTreeExport.formatSize(file.attributes.size())
            val path = file.path.toUserFriendlyString()
            val date = dateFormat.format(Date(file.attributes.lastModifiedTime().toMillis()))

            when (format) {
                0 -> sb.appendLine(name)
                1 -> sb.appendLine("$name\t$size")
                2 -> sb.appendLine(path)
                3 -> sb.appendLine("$name\t$size\t$date\t$path")
            }
        }
        return sb.toString().trimEnd()
    }

    private const val PROGRESS_INTERVAL_NANOS = 200_000_000L

    /** Android refuses a clipboard text of about 1 MB (2 bytes a character) with a crash. */
    private const val MAX_CLIPBOARD_CHARS = 200_000
}
