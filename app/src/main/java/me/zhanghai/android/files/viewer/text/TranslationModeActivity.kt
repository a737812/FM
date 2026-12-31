/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.text

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Menu
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.widget.Toolbar
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.DividerItemDecoration
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.BuildConfig
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.theme.custom.OpenManagerPalette
import me.zhanghai.android.files.ui.applyEdgeToEdgeInsets
import me.zhanghai.android.files.ui.isUiAlive
import me.zhanghai.android.files.viewer.arsc.ArscTranslationGuard
import me.zhanghai.android.files.viewer.translation.TranslationExchange
import me.zhanghai.android.files.viewer.translation.TranslationHost
import me.zhanghai.android.files.viewer.translation.TranslationWorkflow
import java.io.File
import java.util.Locale

/**
 * Translation mode for an Android strings.xml or a JSON language file, as MT Manager has it: the
 * original text (from a reference file such as en.json, or the value it had) with its translation
 * beside it, and a dialog to translate one after another. The texts go back to the editor, which
 * saves the file as usual; only the edited values change in it.
 */
class TranslationModeActivity : AppActivity() {

    private lateinit var palette: OpenManagerPalette
    private lateinit var toolbar: Toolbar
    private lateinit var etSearch: EditText
    private lateinit var list: RecyclerView
    private lateinit var file: File

    private val isXml: Boolean
        get() = file.extension == "xml"
    private var fileText = ""
    private var entries: List<JsonTranslation.Entry> = emptyList()
    private val changes = HashMap<Int, String>()
    private var reference: Map<String, String>? = null
    private var referenceName: String? = null
    private var untranslatedOnly = false
    /** Each row with the entries it translates: a text repeated in an XML is one row, as in MT Manager. */
    private var rows: Map<Int, List<Int>> = emptyMap()
    private var shown: List<Int> = emptyList()

    private val pickReference = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val refText = contentResolver.openInputStream(uri)!!.use { String(it.readBytes(), Charsets.UTF_8) }
                    scan(refText).associate { it.key to it.value }
                }
            }
            if (!isUiAlive) return@launch
            result.onSuccess {
                reference = it
                referenceName = uri.lastPathSegment?.substringAfterLast('/')
                refresh()
            }.onFailure {
                Toast.makeText(
                    this@TranslationModeActivity,
                    getString(R.string.om_translation_invalid_format, it.message ?: it.toString()),
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private lateinit var workflow: TranslationWorkflow<Int>
    private val host = object : TranslationHost<Int> {
        override val shownItems: List<Int>
            get() = shown
        override val allItems: List<Int>
            get() = entries.indices.toList()

        override fun itemsOf(row: Int): List<Int> = rows[row] ?: listOf(row)

        override fun entryOf(item: Int): TranslationExchange.Entry {
            val translated = isTranslated(item)
            return TranslationExchange.Entry(
                entries[item].key, source(item), if (translated) current(item) else "", translated
            )
        }

        override fun isTechnical(item: Int): Boolean =
            ArscTranslationGuard.isLikelyNonTranslatable(entries[item].key, source(item))

        override fun isEdited(item: Int): Boolean = item in changes
        override fun setTranslation(item: Int, text: String) = translate(listOf(item), text)
        override fun onTranslationsChanged() = refresh()

        override fun onSelectionChanged() {
            list.adapter?.notifyDataSetChanged()
        }

        override val documentName: String
            get() = this@TranslationModeActivity.documentName.substringAfterLast('/').substringBeforeLast('.')
        override val sourceLabel: String
            get() = referenceName ?: "ref"
        override val targetLabel: String
            get() = targetLang
        /**
         * From the file's name (vi.json → vi) or its folder (values-vi/strings.xml → vi). The file
         * here is a copy in the cache (text.json): the language is in the real name.
         */
        override val targetLang: String
            get() = intent.getStringExtra(EXTRA_FOLDER)?.takeIf { isXml }?.let { XmlTranslation.targetLangFromFolder(it) }
                ?: JsonTranslation.targetLangFromFileName(this@TranslationModeActivity.documentName.substringAfterLast('/'))
                ?: Locale.getDefault().language.takeIf { it.length == 2 } ?: "es"
    }

    private val unsaved = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = confirmLeave()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        palette = OpenManagerPalette.from(this)
        val path = intent.getStringExtra(EXTRA_FILE)
        if (path == null) {
            finish()
            return
        }
        file = File(path)
        onBackPressedDispatcher.addCallback(this, unsaved)
        workflow = TranslationWorkflow(this, palette, host)
        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        toolbar = Toolbar(this).apply {
            setBackgroundColor(palette.toolbarBg)
            setTitleTextColor(palette.textPrimary)
            setSubtitleTextColor(palette.textSecondary)
            title = getString(R.string.om_translation_title)
            subtitle = documentName
            setNavigationIcon(R.drawable.arrow_back_icon_white_24dp)
            navigationIcon?.setTint(palette.iconTint)
            setNavigationOnClickListener { if (changes.isEmpty()) finish() else confirmLeave() }
            minimumHeight = dp(56)
        }
        buildMenu()
        etSearch = EditText(this).apply {
            setHint(R.string.om_translation_search_hint)
            setSingleLine(true)
            setTextColor(palette.textPrimary)
            setHintTextColor(palette.textSecondary)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) = refresh()
            })
        }
        list = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@TranslationModeActivity)
            adapter = EntryAdapter()
            addItemDecoration(DividerItemDecoration(context, DividerItemDecoration.VERTICAL))
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(palette.screenBg)
            addView(toolbar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(etSearch, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                setMargins(dp(12), dp(4), dp(12), 0)
            })
            addView(workflow.selectionBar)
            addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        setContentView(root)
        toolbar.applyEdgeToEdgeInsets(applyTop = true, applyHorizontal = true)
        list.applyEdgeToEdgeInsets(applyBottom = true, applyHorizontal = true)

        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val t = file.readText(Charsets.UTF_8)
                    t to scan(t)
                }
            }
            if (!isUiAlive) return@launch
            result.onSuccess { (t, e) ->
                fileText = t
                entries = e
                refresh()
                if (e.isEmpty()) showAndClose(getString(R.string.om_translation_no_strings))
                if (BuildConfig.DEBUG) android.util.Log.d("OMTranslation", "entries=${e.size} keys=" + e.take(5).joinToString { it.key })
            }.onFailure {
                showAndClose(getString(R.string.om_translation_invalid_format, it.message ?: it.toString()))
            }
        }
    }

    private val documentName: String
        get() = intent.getStringExtra(EXTRA_NAME).orEmpty()

    private fun scan(text: String): List<JsonTranslation.Entry> =
        if (isXml) XmlTranslation.scan(text) else JsonTranslation.scan(text)

    private fun showAndClose(message: String) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.om_translation_title)
            .setMessage(message)
            .setPositiveButton(android.R.string.ok) { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .show()
    }

    private fun buildMenu() {
        val menu = toolbar.menu
        menu.add(Menu.NONE, MENU_REFERENCE, 1, R.string.om_translation_reference)
        menu.add(Menu.NONE, MENU_UNTRANSLATED, 2, R.string.om_translation_untranslated_only).isCheckable = true
        workflow.addMenuItems(menu, 3)
        menu.add(Menu.NONE, MENU_APPLY, 5, R.string.om_translation_apply)
        toolbar.overflowIcon?.setTint(palette.iconTint)
        toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                MENU_REFERENCE -> pickReference.launch(
                    arrayOf("application/json", "application/xml", "text/*", "application/octet-stream")
                )
                MENU_UNTRANSLATED -> {
                    untranslatedOnly = !untranslatedOnly
                    item.isChecked = untranslatedOnly
                    refresh()
                }
                MENU_APPLY -> applyAndFinish()
            }
            true
        }
    }

    private fun current(i: Int): String = changes[i] ?: entries[i].value

    /** The text to translate from: the reference file's value for the key, or the value it had. */
    private fun source(i: Int): String = reference?.get(entries[i].key) ?: entries[i].value

    private fun isTranslated(i: Int): Boolean {
        val value = current(i)
        return if (reference != null) value.isNotEmpty() && value != source(i) else i in changes
    }

    /** Sets the text of every entry of a row. */
    private fun translate(row: List<Int>, value: String) {
        for (i in row) if (value == entries[i].value) changes.remove(i) else changes[i] = value
    }

    private fun refresh() {
        val query = etSearch.text.toString().trim()
        // With a reference file the same text may come from different originals: a row for each.
        rows = entries.indices
            .groupBy { if (isXml && reference == null) entries[it].value to changes[it] else it }
            .values.associateBy { it.first() }
        shown = rows.keys.filter { i ->
            (!untranslatedOnly || !isTranslated(i)) &&
                (query.isEmpty() || rows.getValue(i).any { entries[it].key.contains(query, true) } ||
                    current(i).contains(query, true) || source(i).contains(query, true))
        }
        val done = rows.keys.count { isTranslated(it) }
        val progress = getString(
            if (reference != null) R.string.om_translation_progress_format else R.string.om_translation_edited_format,
            done, rows.size
        )
        toolbar.subtitle = progress + " · " +
            (referenceName?.let { getString(R.string.om_translation_reference_format, it) } ?: documentName)
        unsaved.isEnabled = changes.isNotEmpty()
        workflow.retainSelection(rows.keys)
        list.adapter?.notifyDataSetChanged()
    }

    private fun edit(i: Int) {
        val row = rows[i] ?: listOf(i)
        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        val sourceView = TextView(this).apply {
            text = source(i)
            setTextIsSelectable(true)
            setTextColor(palette.textSecondary)
            setPadding(0, 0, 0, dp(8))
        }
        val input = EditText(this).apply {
            setText(current(i))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 2
            setSelection(text.length)
        }
        val warning = TextView(this).apply {
            text = getString(
                R.string.om_arsc_trans_placeholder_warning_format,
                ArscTranslationGuard.extractPlaceholders(source(i)).joinToString(" ")
            )
            setTextColor(WARNING_COLOR)
        }
        fun updateWarning() {
            val mismatch = ArscTranslationGuard.hasPlaceholderMismatch(source(i), input.text.toString())
            warning.visibility = if (mismatch) View.VISIBLE else View.GONE
        }
        updateWarning()
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) = updateWarning()
        })
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), 0)
            addView(sourceView)
            addView(input)
            addView(warning)
        }
        fun save() {
            translate(row, input.text.toString())
            refresh()
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(row.take(3).joinToString { entries[it].key } + if (row.size > 3) "…" else "")
            .setView(ScrollView(this).apply { addView(content) })
            .setPositiveButton(android.R.string.ok) { _, _ -> save() }
            .setNeutralButton(R.string.om_translation_ok_next) { _, _ ->
                save()
                val position = shown.indexOf(i)
                // Next one still to translate after this one (the list may have dropped this row).
                val next = shown.firstOrNull { it > i && !isTranslated(it) }
                    ?: shown.getOrNull(position + 1)
                if (next != null) {
                    (list.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(shown.indexOf(next).coerceAtLeast(0), dp(48))
                    edit(next)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        input.requestFocus()
    }

    private fun confirmLeave() {
        if (changes.isEmpty()) {
            finish()
            return
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.om_translation_title)
            .setMessage(R.string.om_translation_unsaved)
            .setPositiveButton(R.string.om_translation_apply) { _, _ -> applyAndFinish() }
            .setNegativeButton(R.string.om_translation_discard) { _, _ -> finish() }
            .setNeutralButton(android.R.string.cancel, null)
            .show()
    }

    private fun applyAndFinish() {
        if (changes.isEmpty()) {
            finish()
            return
        }
        val out = if (isXml) {
            XmlTranslation.apply(fileText, entries, changes)
        } else {
            JsonTranslation.apply(fileText, entries, changes)
        }
        lifecycleScope.launch {
            val written = withContext(Dispatchers.IO) { runCatching { file.writeText(out, Charsets.UTF_8) } }
            if (!isUiAlive) return@launch
            if (written.isSuccess) {
                setResult(Activity.RESULT_OK, Intent().putExtra(EXTRA_FILE, file.absolutePath))
                finish()
            } else {
                val error = written.exceptionOrNull()
                Toast.makeText(
                    this@TranslationModeActivity,
                    getString(R.string.om_export_save_failed, error?.message ?: error.toString()),
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private inner class EntryAdapter : RecyclerView.Adapter<EntryHolder>() {
        override fun getItemCount(): Int = shown.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): EntryHolder {
            val density = resources.displayMetrics.density
            val pad = (10 * density).toInt()
            val key = TextView(parent.context).apply {
                textSize = 11f
                typeface = Typeface.MONOSPACE
                setTextColor(palette.textSecondary)
                // The names of an XML's strings are in the dialog: here only the texts, as in MT Manager.
                visibility = if (isXml) View.GONE else View.VISIBLE
            }
            val original = TextView(parent.context).apply {
                textSize = 15f
                setTextColor(palette.textPrimary)
            }
            val translation = TextView(parent.context).apply {
                textSize = 15f
                setPadding(pad, pad, pad, pad)
            }
            val layout = LinearLayout(parent.context).apply {
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                addView(LinearLayout(parent.context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(pad, pad, pad, pad)
                    addView(key)
                    addView(original)
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(translation, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
            }
            return EntryHolder(layout, key, original, translation)
        }

        override fun onBindViewHolder(holder: EntryHolder, position: Int) {
            val i = shown[position]
            val translated = isTranslated(i)
            val value = if (translated) current(i) else ""
            holder.key.text = entries[i].key
            holder.original.text = source(i)
            holder.translation.text = value
            val mismatch = ArscTranslationGuard.hasPlaceholderMismatch(source(i), value)
            holder.translation.setTextColor(if (mismatch) WARNING_COLOR else palette.textPrimary)
            holder.translation.setBackgroundColor(if (translated) 0x1A00C853 else 0x14808080)
            workflow.bindRow(holder.itemView, i) { edit(i) }
        }
    }

    private class EntryHolder(
        view: View, val key: TextView, val original: TextView, val translation: TextView
    ) : RecyclerView.ViewHolder(view)

    companion object {
        const val EXTRA_FILE = "om.translation.file"
        const val EXTRA_NAME = "om.translation.name"
        private const val EXTRA_FOLDER = "om.translation.folder"
        private const val WARNING_COLOR = 0xFFFFA000.toInt()
        private const val MENU_REFERENCE = 1
        private const val MENU_UNTRANSLATED = 2
        private const val MENU_APPLY = 3

        /** [file] is a copy of the text; [name] and [folder] are the document's own. */
        fun createIntent(context: Context, file: File, name: String, folder: String?): Intent =
            Intent(context, TranslationModeActivity::class.java)
                .putExtra(EXTRA_FILE, file.absolutePath)
                .putExtra(EXTRA_NAME, name)
                .putExtra(EXTRA_FOLDER, folder)
    }
}
