/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager.settingsdb

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.text.SpannableString
import android.text.TextUtils
import android.text.style.RelativeSizeSpan
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.topjohnwu.superuser.Shell
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.BuildConfig
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.linux.OmToolUi
import me.zhanghai.android.files.provider.root.LibSuFileServiceLauncher
import me.zhanghai.android.files.provider.root.ShizukuManager
import me.zhanghai.android.files.theme.custom.OpenManagerPalette
import me.zhanghai.android.files.ui.ThemedFastScroller
import me.zhanghai.android.files.ui.applyEdgeToEdgeInsets
import me.zhanghai.android.files.ui.bindToLifecycle
import me.zhanghai.android.files.ui.isUiAlive

/** Android's settings database (system, secure and global): see, search, change, add and delete. */
class SettingsDatabaseActivity : AppActivity() {
    private lateinit var palette: OpenManagerPalette
    private lateinit var database: SettingsDatabase
    private lateinit var tabs: LinearLayout
    private lateinit var search: EditText
    private lateinit var notice: View
    private lateinit var noticeText: TextView
    private lateinit var progress: ProgressBar
    private lateinit var empty: TextView
    private lateinit var addItem: MenuItem
    private val adapter = RowAdapter()

    private var tab = SettingsList.NAMESPACES.first()
    private var rows = emptyList<SettingsDatabase.Row>()
    /** The tables that can be changed now. */
    private var writable = emptySet<String>()
    private var loadJob: Job? = null
    private val shizukuListener: () -> Unit = { runOnUiThread { if (isUiAlive) load() } }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        palette = OpenManagerPalette.from(this)
        database = SettingsDatabase(applicationContext)
        savedInstanceState?.getString(STATE_TAB)?.let { tab = it }
        buildUi()
        ShizukuManager.init(this)
        ShizukuManager.addBinderListener(shizukuListener)
        load()
        if (BuildConfig.DEBUG) runDemo(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (BuildConfig.DEBUG) runDemo(intent)
    }

    /** They may have changed in Android's own settings meanwhile. */
    override fun onRestart() {
        super.onRestart()
        load()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_TAB, tab)
    }

    override fun onDestroy() {
        super.onDestroy()
        ShizukuManager.removeBinderListener(shizukuListener)
    }

    // region The screen

    private fun buildUi() {
        val toolbar = MaterialToolbar(this).apply {
            // A long name in most languages, next to a button.
            title = SpannableString(getString(R.string.om_sdb_title)).apply {
                setSpan(RelativeSizeSpan(0.8f), 0, length, 0)
            }
            setBackgroundColor(palette.toolbarBg)
            setTitleTextColor(palette.textPrimary)
            setNavigationIcon(R.drawable.arrow_back_icon_white_24dp)
            navigationIcon?.setTint(palette.iconTint)
            setNavigationOnClickListener { finish() }
            addItem = menu.add(R.string.om_sdb_add).apply {
                setIcon(R.drawable.add_icon_white_24dp)
                icon?.mutate()?.setTint(palette.iconTint)
                setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
                isVisible = false
                setOnMenuItemClickListener {
                    confirmRisk { showAdd() }
                    true
                }
            }
        }
        tabs = LinearLayout(this)
        search = field(getString(R.string.search), false).apply {
            setSingleLine()
            doAfterTextChanged { filter() }
        }
        notice = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = box(palette.cardBg)
            noticeText = text(13f, palette.textPrimary)
            addView(noticeText)
            addView(LinearLayout(context).apply {
                setPadding(0, dp(10), 0, 0)
                addView(OmToolUi.pill(context, palette, getString(R.string.running_apps_action_request_root), true) { askRoot() })
                addView(OmToolUi.pill(context, palette, getString(R.string.running_apps_action_request_shizuku), false) { askShizuku() }, margins(start = 8))
            })
            isVisible = false
        }
        progress = ProgressBar(this).apply { isVisible = false }
        empty = text(14f, palette.textSecondary).apply {
            setText(R.string.om_sdb_empty)
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(40), dp(24), dp(40))
            isVisible = false
        }
        val list = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(context)
            adapter = this@SettingsDatabaseActivity.adapter
            itemAnimator = null
            setHasFixedSize(true)
            clipToPadding = false
            setPadding(0, 0, 0, dp(24))
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(palette.screenBg)
            addView(toolbar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
                clipToPadding = false
                setPadding(dp(12), dp(10), dp(12), 0)
                addView(tabs)
            })
            addView(search, wide().apply { setMargins(dp(12), dp(10), dp(12), dp(6)) })
            addView(notice, wide().apply { setMargins(dp(12), dp(4), dp(12), dp(6)) })
            addView(progress, LinearLayout.LayoutParams(dp(36), dp(36)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(24)
            })
            addView(empty, wide())
            addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        })
        toolbar.applyEdgeToEdgeInsets(applyTop = true, applyHorizontal = true)
        list.applyEdgeToEdgeInsets(applyBottom = true, applyHorizontal = true, includeIme = true)
        ThemedFastScroller.create(list)
        showTabs()
    }

    private fun showTabs() {
        tabs.removeAllViews()
        for (name in SettingsList.NAMESPACES + TAB_CHANGED) {
            val label = when (name) {
                "system" -> "System"
                "secure" -> "Secure"
                "global" -> "Global"
                else -> getString(R.string.om_sdb_changed)
            }
            val view = OmToolUi.pill(this, palette, label, name == tab) {
                if (tab != name) {
                    tab = name
                    showTabs()
                    load()
                }
            }
            view.isSelected = name == tab
            tabs.addView(view, margins(start = if (tabs.childCount == 0) 0 else 8))
        }
    }

    private fun load(onLoaded: (() -> Unit)? = null) {
        val tab = tab
        loadJob?.cancel()
        progress.isVisible = rows.isEmpty()
        empty.isVisible = false
        loadJob = lifecycleScope.launch {
            val (loaded, tables, isPartial) = withContext(Dispatchers.IO) {
                Triple(
                    if (tab == TAB_CHANGED) database.listChanged() else database.list(tab),
                    database.writableNamespaces(), database.isPartial
                )
            }
            rows = loaded
            writable = tables
            progress.isVisible = false
            showNotice(
                if (tab == TAB_CHANGED) SettingsAccess.notice(loaded.mapTo(mutableSetOf()) { it.namespace }, tables, false)
                else SettingsAccess.notice(setOf(tab), tables, isPartial)
            )
            addItem.isVisible = tab in tables
            filter()
            onLoaded?.invoke()
        }
    }

    private fun showNotice(kind: SettingsAccess.Notice) {
        notice.isVisible = kind != SettingsAccess.Notice.NONE
        when (kind) {
            SettingsAccess.Notice.READ_ONLY -> noticeText.setText(R.string.om_sdb_read_only)
            SettingsAccess.Notice.PARTIAL -> noticeText.setText(R.string.om_sdb_partial)
            SettingsAccess.Notice.NONE -> Unit
        }
    }

    private fun filter() {
        val query = search.text.toString().trim()
        adapter.show(if (query.isEmpty()) rows else rows.filter { SettingsList.matches(it.name, it.value, query) })
        empty.isVisible = !progress.isVisible && adapter.itemCount == 0
    }

    private inner class RowAdapter : RecyclerView.Adapter<RowHolder>() {
        private var shown = emptyList<SettingsDatabase.Row>()

        @Suppress("NotifyDataSetChanged")
        fun show(rows: List<SettingsDatabase.Row>) {
            shown = rows
            notifyDataSetChanged()
        }

        override fun getItemCount(): Int = shown.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RowHolder {
            val name = text(14f, palette.textPrimary).apply { typeface = Typeface.DEFAULT_BOLD }
            val value = text(12.5f, palette.textSecondary).apply {
                typeface = Typeface.MONOSPACE
                maxLines = 3
                ellipsize = TextUtils.TruncateAt.END
            }
            val original = text(12f, palette.accentColor).apply {
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            }
            val row = LinearLayout(this@SettingsDatabaseActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(10), dp(16), dp(10))
                val ripple = TypedValue()
                theme.resolveAttribute(android.R.attr.selectableItemBackground, ripple, true)
                setBackgroundResource(ripple.resourceId)
                addView(name)
                addView(value)
                addView(original)
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            }
            return RowHolder(row, name, value, original)
        }

        override fun onBindViewHolder(holder: RowHolder, position: Int) {
            val row = shown[position]
            holder.name.text = if (tab == TAB_CHANGED) "${row.namespace} · ${row.name}" else row.name
            // A value can be hundreds of KB: only what fits is laid out.
            holder.value.text = row.value?.take(400) ?: getString(R.string.om_sdb_missing)
            val original = database.original(row.namespace, row.name)
            holder.original.isVisible = original != null
            if (original != null) holder.original.text = originalText(original)
            holder.itemView.setOnClickListener { showEdit(row) }
            holder.itemView.setOnLongClickListener {
                showMenu(row)
                true
            }
        }
    }

    private class RowHolder(view: View, val name: TextView, val value: TextView, val original: TextView) :
        RecyclerView.ViewHolder(view)

    private fun originalText(original: SettingsDatabase.Original): String =
        getString(R.string.om_sdb_original_format, original.value?.take(200) ?: getString(R.string.om_sdb_missing))

    // endregion

    // region Changing a setting

    private fun showEdit(row: SettingsDatabase.Row) {
        if (row.namespace !in writable) {
            showMenu(row)
            return
        }
        confirmRisk {
            val input = field("", true).apply {
                setText(row.value.orEmpty())
                setSelection(text.length)
            }
            val original = database.original(row.namespace, row.name)
            val form = form(input)
            if (original != null) {
                form.addView(text(12.5f, palette.accentColor).apply {
                    text = originalText(original)
                    setPadding(0, dp(8), 0, 0)
                })
            }
            val dialog = MaterialAlertDialogBuilder(this)
                .setTitle(row.name)
                .setView(form)
                .setPositiveButton(R.string.save) { _, _ ->
                    val value = input.text.toString()
                    if (value != row.value) write(row.namespace, row.name, value)
                }
                .setNegativeButton(android.R.string.cancel, null)
            if (original != null) {
                dialog.setNeutralButton(R.string.om_backup_restore) { _, _ -> write(row.namespace, row.name, original.value) }
            } else {
                dialog.setNeutralButton(R.string.delete) { _, _ -> confirmDelete(row) }
            }
            dialog.create().bindToLifecycle(this).show()
        }
    }

    private fun showAdd() {
        val namespace = tab
        val name = field(getString(R.string.om_create_item_hint), false).apply { setSingleLine() }
        val value = field(getString(R.string.om_sdb_value), true)
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.om_sdb_add)
            .setView(form(name, value))
            .setPositiveButton(R.string.save) { _, _ -> write(namespace, name.text.toString().trim(), value.text.toString()) }
            .setNegativeButton(android.R.string.cancel, null)
            .create().bindToLifecycle(this)
        dialog.show()
        val save = dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE)
        fun check() {
            val text = name.text.toString().trim()
            val exists = rows.any { it.name == text }
            name.error = if (exists) getString(R.string.om_sdb_exists) else null
            save.isEnabled = SettingsList.isValidName(text) && !exists
        }
        name.doAfterTextChanged { check() }
        save.isEnabled = false
    }

    private fun showMenu(row: SettingsDatabase.Row) {
        val actions = mutableListOf<Pair<Int, () -> Unit>>(
            R.string.om_dex_copy_name to { copy(row.name) },
            R.string.om_sdb_copy_value to { copy(row.value.orEmpty()) }
        )
        if (row.namespace in writable) {
            actions.add(0, R.string.edit to { showEdit(row) })
            database.original(row.namespace, row.name)?.let { original ->
                actions += R.string.om_backup_restore to { write(row.namespace, row.name, original.value) }
            }
            if (row.value != null) actions += R.string.delete to { confirmRisk { confirmDelete(row) } }
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(row.name)
            .setItems(actions.map { getString(it.first) }.toTypedArray()) { _, index -> actions[index].second() }
            .create().bindToLifecycle(this).show()
    }

    private fun confirmDelete(row: SettingsDatabase.Row) {
        MaterialAlertDialogBuilder(this)
            .setTitle(row.name)
            .setMessage(R.string.om_sdb_delete_message)
            .setPositiveButton(R.string.delete) { _, _ -> write(row.namespace, row.name, null) }
            .setNegativeButton(android.R.string.cancel, null)
            .create().bindToLifecycle(this).show()
    }

    /** Once: a wrong value here can leave the phone without something it needs. */
    private fun confirmRisk(onAccepted: () -> Unit) {
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        if (prefs.getBoolean(KEY_WARNED, false)) {
            onAccepted()
            return
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.om_sdb_title)
            .setMessage(R.string.om_sdb_warning)
            .setPositiveButton(R.string.om_sdb_understood) { _, _ ->
                prefs.edit().putBoolean(KEY_WARNED, true).apply()
                onAccepted()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create().bindToLifecycle(this).show()
    }

    private fun write(namespace: String, name: String, value: String?, onDone: ((String?) -> Unit)? = null) {
        lifecycleScope.launch {
            val error = withContext(Dispatchers.IO) { database.write(namespace, name, value) }
            if (error == null) {
                toast(getString(R.string.om_sdb_saved))
            } else {
                MaterialAlertDialogBuilder(this@SettingsDatabaseActivity)
                    .setTitle(name)
                    .setMessage(getString(R.string.om_sdb_failed) + if (error.isEmpty()) "" else "\n\n$error")
                    .setPositiveButton(android.R.string.ok, null)
                    .create().bindToLifecycle(this@SettingsDatabaseActivity).show()
            }
            load { onDone?.invoke(error) }
        }
    }

    // endregion

    // region Access

    private fun askRoot() {
        lifecycleScope.launch {
            val isRoot = withContext(Dispatchers.IO) {
                runCatching {
                    LibSuFileServiceLauncher.initBuilder()
                    Shell.cmd("id").exec().out.any { it.contains("uid=0") }
                }.getOrDefault(false)
            }
            if (isRoot) load() else toast(getString(R.string.running_apps_root_failed_toast))
        }
    }

    private fun askShizuku() {
        if (!ShizukuManager.isAvailable()) {
            if (ShizukuManager.isInstalled(this)) ShizukuManager.openShizukuApp(this)
            else toast(getString(R.string.om_apps_needs_root_or_shizuku))
            return
        }
        ShizukuManager.requestPermission(this) { granted -> if (granted) runOnUiThread { if (isUiAlive) load() } }
    }

    // endregion

    // region Pieces

    private fun text(size: Float, color: Int) = TextView(this).apply {
        textSize = size
        setTextColor(color)
    }

    private fun field(hintText: String, isMultiLine: Boolean) = EditText(this).apply {
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
            if (isMultiLine) InputType.TYPE_TEXT_FLAG_MULTI_LINE else 0
        hint = hintText
        textSize = 15f
        if (isMultiLine) maxLines = 8
        setTextColor(palette.textPrimary)
        setHintTextColor(palette.textSecondary)
        background = box(palette.cardBg)
        setPadding(dp(12), dp(10), dp(12), dp(10))
    }

    private fun form(vararg fields: View) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(24), dp(8), dp(24), 0)
        for (field in fields) addView(field, wide().apply { topMargin = dp(8) })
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

    private fun copy(text: String) {
        val clip = ClipData.newPlainText(null, text)
        // A value of several hundred KB does not fit in Android's clipboard.
        val isCopied = runCatching {
            (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(clip)
        }.isSuccess
        toast(getString(if (isCopied) R.string.om_sdb_copied else R.string.om_sdb_failed))
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

    // endregion

    /** E2E, debug builds only: DEMO_SDB_SET "namespace/name=value" and DEMO_SDB_RESTORE "namespace/name". */
    private fun runDemo(intent: Intent) {
        intent.getStringExtra("DEMO_SDB_TAB")?.let {
            tab = it
            showTabs()
            load()
        }
        intent.getStringExtra("DEMO_SDB_QUERY")?.let { search.setText(it) }
        val setting = intent.getStringExtra("DEMO_SDB_SET") ?: intent.getStringExtra("DEMO_SDB_RESTORE") ?: return
        val (namespace, rest) = setting.split('/', limit = 2)
        val name = rest.substringBefore('=')
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(KEY_WARNED, true).apply()
        val value = if ('=' in rest) rest.substringAfter('=') else database.original(namespace, name)?.value
        write(namespace, name, value) { error ->
            val now = rows.firstOrNull { it.namespace == namespace && it.name == name }?.value
            Log.d(TAG, "write $namespace/$name error=$error now=$now original=${database.original(namespace, name) != null}")
        }
    }

    companion object {
        private const val TAG = "OMSettingsDb"
        private const val PREFS = "om_settings_database_ui"
        private const val KEY_WARNED = "warned"
        private const val STATE_TAB = "tab"
        private const val TAB_CHANGED = "changed"
    }
}
