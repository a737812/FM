/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.PopupMenu
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java8.nio.file.Path
import java8.nio.file.Paths
import me.zhanghai.android.files.BuildConfig
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.application
import me.zhanghai.android.files.provider.archive.isArchivePath
import me.zhanghai.android.files.provider.linux.isLinuxPath
import java.net.URI

/**
 * The recent folders of the app, for the side menu and the path dialog. They have a preferences
 * file of their own, so they stay out of the settings backup. Main thread only.
 */
object RecentFolders {
    private const val PREFS = "om_recent_folders"
    private const val KEY = "folders"

    private val store = RecentFoldersStore(object : RecentFoldersStore.Storage {
        private val prefs by lazy { application.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }

        override fun read(): String? = prefs.getString(KEY, null)

        override fun write(value: String?) {
            prefs.edit().putString(KEY, value).apply()
        }
    })

    val paths: List<Path>
        get() = store.folders.mapNotNull { runCatching { Paths.get(URI(it)) }.getOrNull() }

    val isEmpty: Boolean
        get() = store.folders.isEmpty()

    fun visit(path: Path) {
        if (path.isArchivePath || path.isInsideRecycleBin) return
        if (path.isLinuxPath &&
            !RecentFoldersStore.isWorthKeeping(path.toFile().path, BuildConfig.APPLICATION_ID)
        ) return
        store.visit(path.toUri().toString())
    }

    fun remove(path: Path) = store.remove(path.toUri().toString())

    fun clear() = store.clear()

    /** Holding a recent folder: open it in the other panel, or forget it. */
    fun showMenu(activity: FileListActivity, anchor: View, path: Path, onOpened: () -> Unit, onRemoved: () -> Unit) {
        val popup = PopupMenu(anchor.context, anchor)
        if (activity.canOpenInOtherPanel) {
            popup.menu.add(R.string.om_bookmark_open_other_panel).setOnMenuItemClickListener {
                activity.openInOtherPanel(path)
                onOpened()
                true
            }
        }
        popup.menu.add(R.string.remove).setOnMenuItemClickListener {
            remove(path)
            onRemoved()
            true
        }
        popup.show()
    }

    /** Every recent folder in a list, with the button that forgets them all. */
    fun showDialog(activity: FileListActivity) {
        var folders = paths
        val adapter = object : BaseAdapter() {
            override fun getCount(): Int = folders.size
            override fun getItem(position: Int): Path = folders[position]
            override fun getItemId(position: Int): Long = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val row = convertView
                    ?: activity.layoutInflater.inflate(R.layout.drawer_custom_storage_item, parent, false)
                activity.bindRecentFolderRow(row, folders[position])
                return row
            }
        }
        val dialog: AlertDialog = MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.om_recent_folders)
            .setAdapter(adapter) { _, which -> activity.openInActivePanel(folders[which]) }
            .setNeutralButton(R.string.om_recent_folders_clear) { _, _ -> clear() }
            .setNegativeButton(R.string.close, null)
            .create()
        dialog.listView.setOnItemLongClickListener { _, row, position, _ ->
            showMenu(activity, row, folders[position], onOpened = { dialog.dismiss() }) {
                folders = paths
                if (folders.isEmpty()) dialog.dismiss() else adapter.notifyDataSetChanged()
            }
            true
        }
        dialog.show()
    }
}
