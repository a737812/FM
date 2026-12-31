/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.translation

import android.content.Context
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Environment
import android.util.Log
import android.view.Gravity
import android.view.Menu
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.graphics.ColorUtils
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.BuildConfig
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.provider.content.resolver.Resolver
import me.zhanghai.android.files.theme.custom.OpenManagerPalette
import me.zhanghai.android.files.ui.isUiAlive
import me.zhanghai.android.files.viewer.arsc.ArscOnlineTranslator
import me.zhanghai.android.files.viewer.arsc.ArscTranslationDictionary
import me.zhanghai.android.files.viewer.arsc.ArscTranslationDictionary.DictionaryMode
import java.io.File
import java.util.Locale

/** The list of a translation mode, as [TranslationWorkflow] sees it. */
interface TranslationHost<T : Any> {
    /** What the list shows now, in its order. */
    val shownItems: List<T>
    /** Every item that a dictionary or an imported file may change. */
    val allItems: List<T>
    /** The items that a row of the list stands for. */
    fun itemsOf(row: T): List<T> = listOf(row)
    fun entryOf(item: T): TranslationExchange.Entry
    fun isTechnical(item: T): Boolean
    fun isEdited(item: T): Boolean
    /** [text] as it can be written for [source], or null when it would break its format. */
    fun fit(source: String, text: String): String? = TranslationExchange.fit(source, text)

    fun setTranslation(item: T, text: String)
    fun onTranslationsChanged()
    fun onSelectionChanged()

    val documentName: String
    val sourceLabel: String
    val targetLabel: String
    /** Whether the key tells an entry from the others. */
    val hasKeys: Boolean
        get() = true
    val sourceLang: String
        get() = "auto"
    val targetLang: String
    fun onTargetLangChosen(lang: String) {}
}

/**
 * What the translation modes of ARSC, DEX, XML and JSON share: the selection of entries, the
 * automatic translation (dictionary first, then online), the dictionaries and the files to
 * translate elsewhere. To be made in onCreate(), after the activity's own back callback.
 */
class TranslationWorkflow<T : Any>(
    private val activity: AppActivity,
    private val palette: OpenManagerPalette,
    private val host: TranslationHost<T>
) {
    private class Output(val text: String, val message: (String) -> String)

    private val selection = TranslationSelection<T>()
    private val preferences = activity.getSharedPreferences("translation", Context.MODE_PRIVATE)

    private var onOpened: ((String, String) -> Unit)? = null
    private val openLauncher = activity.registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val action = onOpened
        onOpened = null
        if (uri != null && action != null) read({ nameOf(uri) }, {
            activity.contentResolver.openInputStream(uri)!!.use { it.readBytes().toString(Charsets.UTF_8) }
        }, action)
    }

    private var pendingOutput: Output? = null
    // With another type, Android adds its extension to the name.
    private val createLauncher = activity.registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        val output = pendingOutput
        pendingOutput = null
        if (uri == null || output == null) return@registerForActivityResult
        activity.lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    activity.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(output.text.toByteArray()) }
                    nameOf(uri)
                }
            }
            result.onSuccess { toast(output.message(it)) }.onFailure { showSaveError(it) }
        }
    }

    private val selectionCount = TextView(activity).apply {
        textSize = 14f
        setTextColor(palette.textPrimary)
        setPadding(0, 0, dp(12), 0)
    }

    /** Hidden until something is selected. */
    val selectionBar: View = HorizontalScrollView(activity).apply {
        isHorizontalScrollBarEnabled = false
        isVisible = false
        setBackgroundColor(palette.cardBg)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        addView(LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(6), dp(12), dp(6))
            addView(selectionCount)
            addView(pill(string(R.string.om_trans_translate_selected), true) { showAutoTranslate() })
            addView(pill(string(R.string.select_all)) {
                selection.selectAll(host.shownItems)
                showSelection()
            })
            addView(pill(string(R.string.clear)) { clearSelection() })
        })
    }

    private val backCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = clearSelection()
    }.also { activity.onBackPressedDispatcher.addCallback(activity, it) }

    fun addMenuItems(menu: Menu, order: Int) {
        fun add(title: Int, action: () -> Unit) {
            menu.add(Menu.NONE, Menu.NONE, order, title).setOnMenuItemClickListener {
                action()
                true
            }
        }
        add(R.string.om_arsc_trans_auto_translate) { showAutoTranslate() }
        add(R.string.om_arsc_trans_apply_dict) { showApplyDictionary() }
        add(R.string.om_arsc_trans_generate_dict) { showGenerateDictionary() }
        add(R.string.om_trans_import) { showImport() }
        add(R.string.om_trans_export) { showExport() }
    }

    // -----------------------------------------------------------------------------------------
    // Selection
    // -----------------------------------------------------------------------------------------

    /** A tap calls [onTap] unless some rows are being selected. */
    fun bindRow(view: View, item: T, onTap: () -> Unit) {
        val isSelected = item in selection
        view.isSelected = isSelected
        view.foreground = if (isSelected) ColorDrawable(ColorUtils.setAlphaComponent(palette.accentColor, 0x50)) else null
        view.setOnClickListener {
            if (selection.isActive) {
                selection.toggle(item)
                showSelection()
            } else {
                onTap()
            }
        }
        view.setOnLongClickListener {
            selection.longPress(item, host.shownItems)
            showSelection()
            true
        }
    }

    fun clearSelection() {
        selection.clear()
        showSelection()
    }

    /** For a list whose rows are others now; whoever calls it draws them again. */
    fun retainSelection(existing: Collection<T>) {
        if (!selection.isActive) return
        selection.retain(existing)
        updateSelectionBar()
    }

    private fun showSelection() {
        updateSelectionBar()
        host.onSelectionChanged()
    }

    private fun updateSelectionBar() {
        selectionBar.isVisible = selection.isActive
        selectionCount.text = string(R.string.om_trans_selected_format, selection.size)
        backCallback.isEnabled = selection.isActive
    }

    /** The selected rows, or all the listed ones when there is no selection. */
    private fun rowsInScope(): List<T> = if (selection.isActive) selection.of(host.allItems) else host.shownItems

    // -----------------------------------------------------------------------------------------
    // Automatic translation
    // -----------------------------------------------------------------------------------------

    fun showAutoTranslate() {
        val rows = rowsInScope()
        val engines = RadioGroup(activity)
        val google = radio(engines, string(R.string.om_arsc_trans_engine_google))
        val myMemory = radio(engines, string(R.string.om_arsc_trans_engine_mymemory))
        val libre = radio(engines, string(R.string.om_arsc_trans_engine_libre))
        engines.check(google.id)
        val from = field(host.sourceLang, string(R.string.om_arsc_trans_source_lang_hint))
        val to = field(host.targetLang, string(R.string.om_arsc_trans_target_lang_hint))
        val pickLang = pill(string(R.string.om_arsc_trans_pick_lang_code)) {
            val languages = ArscOnlineTranslator.COMMON_TARGET_LANGS
            MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.om_arsc_trans_select_target_lang)
                .setItems(languages.map { it.second }.toTypedArray()) { _, which -> to.setText(languages[which].first) }
                .show()
        }
        val endpoint = field("", "https://libretranslate.com/translate").apply { isVisible = false }
        val apiKey = field("", string(R.string.om_arsc_trans_api_key_hint)).apply { isVisible = false }
        engines.setOnCheckedChangeListener { _, id ->
            endpoint.isVisible = id == libre.id
            apiKey.isVisible = id == libre.id
        }

        var dictionary = savedDictionary(host.targetLang)
        val insideTexts = check(R.string.om_trans_dict_inside)
        lateinit var dictionaryPill: TextView
        fun showDictionary() {
            dictionaryPill.text =
                string(R.string.om_trans_dict_first, dictionary?.name ?: string(R.string.om_trans_dict_none))
            insideTexts.isVisible = dictionary != null
        }
        dictionaryPill = pill("") {
            chooseDictionary {
                dictionary = it
                showDictionary()
            }
        }
        showDictionary()

        val overwrite = check(R.string.om_arsc_trans_include_already_translated)
        val skipTechnical = check(R.string.om_arsc_trans_skip_technical, true)
        MaterialAlertDialogBuilder(activity)
            .setTitle(
                if (selection.isActive) {
                    string(R.string.om_trans_translate_selected) + " (${rows.size})"
                } else {
                    string(R.string.om_arsc_trans_auto_translate)
                }
            )
            .setView(
                scroll(engines, from, to, pickLang, endpoint, apiKey, dictionaryPill, insideTexts, overwrite, skipTechnical)
            )
            .setPositiveButton(R.string.om_arsc_trans_start_translate) { _, _ ->
                val config = ArscOnlineTranslator.Config(
                    engine = when (engines.checkedRadioButtonId) {
                        myMemory.id -> ArscOnlineTranslator.Engine.MYMEMORY
                        libre.id -> ArscOnlineTranslator.Engine.LIBRE_TRANSLATE
                        else -> ArscOnlineTranslator.Engine.GOOGLE_GTX
                    },
                    sourceLang = from.text.toString().trim().ifEmpty { "auto" },
                    targetLang = to.text.toString().trim().ifEmpty { host.targetLang },
                    customEndpoint = endpoint.text.toString().trim(),
                    apiKey = apiKey.text.toString().trim()
                )
                host.onTargetLangChosen(config.targetLang)
                saveDictionaryChoice(config.targetLang, dictionary)
                val wanted = rows.filter {
                    val entry = host.entryOf(it)
                    entry.source.isNotBlank() && (overwrite.isChecked || !entry.isTranslated) &&
                        (!skipTechnical.isChecked || !host.isTechnical(it))
                }
                if (wanted.isEmpty()) {
                    toast(string(R.string.om_arsc_trans_nothing_to_translate))
                } else {
                    autoTranslate(wanted, config, dictionary, insideTexts.isChecked)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        if (BuildConfig.DEBUG) Log.d(TAG, "auto-translate target=${host.targetLang}")
    }

    private fun autoTranslate(
        rows: List<T>,
        config: ArscOnlineTranslator.Config,
        dictionary: File?,
        insideTexts: Boolean
    ) {
        val status = text(string(R.string.om_arsc_trans_progress_running, 0, rows.size))
        val bar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply { max = rows.size }
        var job: Job? = null
        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.om_arsc_trans_auto_translate)
            .setView(scroll(status, bar))
            .setNegativeButton(android.R.string.cancel) { _, _ -> job?.cancel() }
            .setCancelable(false)
            .show()
        val run = TranslationRun(rows.map { host.entryOf(it) }, host::fit) { i, text ->
            for (item in host.itemsOf(rows[i])) host.setTranslation(item, text)
        }
        job = activity.lifecycleScope.launch {
            var matcher: TranslationMatcher? = null
            var isUnreadable = false
            try {
                if (dictionary != null) {
                    matcher = withContext(Dispatchers.IO) {
                        runCatching {
                            TranslationMatcher(ArscTranslationDictionary.parse(dictionary.readText()), insideTexts)
                        }.getOrNull()
                    }
                    // Its texts are not sent to the service just because the file could not be read.
                    isUnreadable = matcher == null
                    if (isUnreadable) return@launch
                }
                run.run(matcher, onProgress = { done ->
                    activity.runOnUiThread {
                        if (activity.isUiAlive) {
                            bar.progress = done
                            status.text = string(R.string.om_arsc_trans_progress_running, done, rows.size)
                        }
                    }
                }) { texts, onDone ->
                    withContext(Dispatchers.IO) {
                        ArscOnlineTranslator.translateBatch(texts, config) { done, _ -> onDone(done) }
                    }
                }
                if (!run.isUnanswered) selection.clear()
            } finally {
                if (activity.isUiAlive) {
                    dialog.dismiss()
                    host.onTranslationsChanged()
                    showSelection()
                    val failed = run.processed - run.translated
                    if (BuildConfig.DEBUG) {
                        Log.d(TAG, "auto-translated ${run.translated} failed=$failed to ${config.targetLang}")
                    }
                    toast(
                        when {
                            isUnreadable -> string(R.string.om_arsc_trans_dict_load_failed)
                            run.isUnanswered -> string(R.string.om_dex_trans_no_reply)
                            else -> string(R.string.om_arsc_trans_auto_done_format, run.translated, failed)
                        } + (if (run.fromDictionary > 0) "\n" + string(R.string.om_trans_dict_used_format, run.fromDictionary) else "") +
                            ignoredRules(matcher)
                    )
                }
            }
        }
    }

    // -----------------------------------------------------------------------------------------
    // Dictionaries
    // -----------------------------------------------------------------------------------------

    /** The one last used for [lang]: a dictionary is of one language. */
    private fun savedDictionary(lang: String): File? =
        preferences.getString(DICTIONARY_KEY + lang, null)?.let { File(folder(DICTIONARIES), it) }?.takeIf { it.isFile }

    private fun saveDictionaryChoice(lang: String, file: File?) =
        preferences.edit().putString(DICTIONARY_KEY + lang, file?.name).apply()

    /** The file of the dictionaries folder with [raw], copied there if it comes from elsewhere. */
    private fun keepDictionary(name: String, raw: String): File {
        val file = freeFile(folder(DICTIONARIES), name) { it.readText() == raw }
        if (!file.exists()) file.writeText(raw)
        return file
    }

    private fun chooseDictionary(onChosen: (File?) -> Unit) {
        val files = filesIn(folder(DICTIONARIES))
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.om_arsc_trans_dict_pick_recent)
            .setItems((listOf(string(R.string.om_trans_dict_none)) + files.map { it.name }).toTypedArray()) { _, which ->
                onChosen(files.getOrNull(which - 1))
            }
            .setPositiveButton(R.string.om_arsc_trans_dict_browse_file) { _, _ ->
                browse { name, raw ->
                    activity.lifecycleScope.launch {
                        val file = withContext(Dispatchers.IO) { runCatching { keepDictionary(name, raw) } }
                        file.onSuccess(onChosen).onFailure { showSaveError(it) }
                    }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showApplyDictionary() {
        val overwrite = check(R.string.om_arsc_trans_dict_overwrite)
        val insideTexts = check(R.string.om_trans_dict_inside)
        showOpenDialog(
            R.string.om_arsc_trans_apply_dict, DICTIONARIES, R.string.om_arsc_trans_dict_none_in_folder,
            overwrite, insideTexts, text(string(R.string.om_trans_dict_rules), 12f)
        ) { name, raw ->
            var matcher: TranslationMatcher? = null
            change({ entries ->
                val dictionary = ArscTranslationDictionary.parse(raw)
                if (dictionary.totalEntries == 0) return@change null
                // A dictionary that cannot be copied is applied all the same.
                runCatching { saveDictionaryChoice(host.targetLang, keepDictionary(name, raw)) }
                val used = TranslationMatcher(dictionary, insideTexts.isChecked).also { matcher = it }
                TranslationExchange.plan(entries, overwrite.isChecked, host::fit) {
                    // One that breaks the format is still offered, to be counted.
                    used.translate(it.key, it.source, host::fit) ?: used.exact(it.key, it.source)
                }
            }, R.string.om_arsc_trans_dict_empty) { plan ->
                string(R.string.om_arsc_trans_dict_applied_format, plan.changes.size, plan.alreadyTranslated + plan.broken) +
                    ignoredRules(matcher)
            }
        }
    }

    private fun ignoredRules(matcher: TranslationMatcher?): String =
        matcher?.ignoredRules?.takeIf { it > 0 }?.let { "\n" + string(R.string.om_trans_dict_ignored_format, it) }.orEmpty()

    private fun showGenerateDictionary() {
        val onlyEdited = check(R.string.om_arsc_trans_dict_only_modified)
        val choices = listOfNotNull(
            string(R.string.om_arsc_trans_dict_fmt_mt_source) to "txt",
            "MTD (.mtd)" to "mtd",
            (string(R.string.om_arsc_trans_dict_fmt_key) to "txt").takeIf { host.hasKeys },
            string(R.string.om_arsc_trans_dict_fmt_json) to "json",
            "CSV (.csv)" to "csv"
        )
        showSaveDialog(R.string.om_arsc_trans_generate_dict, DICTIONARIES, "dict", choices, onlyEdited, onSaved = {
            if (savedDictionary(host.targetLang) == null) saveDictionaryChoice(host.targetLang, it)
        }) { choice ->
            val mode = if (host.hasKeys && choice == 2) DictionaryMode.KEY_TO_TARGET else DictionaryMode.SOURCE_TO_TARGET
            val pairs = LinkedHashMap<String, String>()
            for (item in host.allItems) {
                val entry = host.entryOf(item)
                if (!entry.isTranslated || entry.translation.isEmpty() || entry.translation == entry.source ||
                    (onlyEdited.isChecked && !host.isEdited(item))
                ) {
                    continue
                }
                pairs[if (mode == DictionaryMode.KEY_TO_TARGET) entry.key else entry.source] = entry.translation
            }
            if (pairs.isEmpty()) {
                toast(string(R.string.om_arsc_trans_dict_empty))
                return@showSaveDialog null
            }
            val text = when (choices[choice].second) {
                "json" -> ArscTranslationDictionary.exportJson(pairs, mode, host.sourceLabel, host.targetLabel)
                "csv" -> TranslationExchange.toCsv(
                    listOf(listOf("source", "translation")) + pairs.map { listOf(it.key, it.value) }
                )
                else -> ArscTranslationDictionary.exportMtText(pairs, mode, host.sourceLabel, host.targetLabel)
            }
            Output(text) { string(R.string.om_arsc_trans_dict_saved_format, pairs.size, it) }
        }
    }

    // -----------------------------------------------------------------------------------------
    // Files to translate elsewhere
    // -----------------------------------------------------------------------------------------

    private fun showExport() {
        val entries = rowsInScope().flatMap { host.itemsOf(it) }.map { host.entryOf(it) }
        if (entries.isEmpty()) {
            toast(string(R.string.om_trans_import_empty))
            return
        }
        val formats = TranslationExchange.Format.entries
        val choices = formats.map { "${it.name} (.${it.extension})" to it.extension }
        showSaveDialog(R.string.om_trans_export, TRANSLATIONS, "translation", choices) { choice ->
            val text = TranslationExchange.export(entries, formats[choice], host.sourceLabel, host.targetLabel)
            Output(text) {
                string(R.string.om_trans_exported_format, entries.size, entries.count { e -> !e.isTranslated }, it)
            }
        }
    }

    private fun showImport() {
        val overwrite = check(R.string.om_arsc_trans_dict_overwrite)
        showOpenDialog(R.string.om_trans_import, TRANSLATIONS, R.string.om_trans_none_in_folder, overwrite) { _, raw ->
            change({ entries ->
                val imported = TranslationExchange.parse(raw)
                if (imported.all { it.translation.isBlank() }) return@change null
                TranslationExchange.plan(entries, imported, overwrite.isChecked, host.hasKeys, host::fit)
            }, R.string.om_trans_import_empty) { plan ->
                string(R.string.om_trans_imported_format, plan.changes.size, plan.alreadyTranslated, plan.broken)
            }
        }
    }

    /** Writes what [plan] finds for the entries, away from the main thread; null is a file with nothing. */
    private fun change(
        plan: (List<TranslationExchange.Entry>) -> TranslationExchange.Plan?,
        emptyMessage: Int,
        message: (TranslationExchange.Plan) -> String
    ) {
        val items = host.allItems
        val entries = items.map { host.entryOf(it) }
        activity.lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { plan(entries) }.getOrNull() }
            if (result == null) {
                toast(string(emptyMessage))
                return@launch
            }
            for ((i, text) in result.changes) host.setTranslation(items[i], text)
            host.onTranslationsChanged()
            toast(message(result))
        }
    }

    // -----------------------------------------------------------------------------------------
    // Files
    // -----------------------------------------------------------------------------------------

    private fun folder(name: String): File {
        val shared = File(Environment.getExternalStorageDirectory(), "OpenManager/$name")
        if ((shared.isDirectory || shared.mkdirs()) && shared.canWrite()) return shared
        return File(activity.getExternalFilesDir(name) ?: activity.cacheDir, name).apply { mkdirs() }
    }

    private fun filesIn(folder: File): List<File> =
        folder.listFiles { file -> file.isFile && file.extension.lowercase(Locale.ROOT) in EXTENSIONS }.orEmpty()
            .sortedByDescending { it.lastModified() }.take(MAX_FILES)

    /** [name] in [folder], or "name (2)" and so on while it is taken by another file. */
    private fun freeFile(folder: File, name: String, isSame: (File) -> Boolean = { false }): File {
        // The name may come from another app: never a path.
        val clean = File(name).name.ifEmpty { "translation" }
        val base = clean.substringBeforeLast('.')
        val extension = clean.substringAfterLast('.', "").lowercase(Locale.ROOT).takeIf { it in EXTENSIONS } ?: "txt"
        return generateSequence(1) { it + 1 }
            .map { File(folder, if (it == 1) "$base.$extension" else "$base ($it).$extension") }
            .first { !it.exists() || isSame(it) }
    }

    private fun nameOf(uri: Uri): String =
        runCatching { Resolver.getDisplayName(uri) }.getOrNull() ?: uri.lastPathSegment.orEmpty().substringAfterLast('/')

    private fun browse(action: (String, String) -> Unit) {
        onOpened = action
        openLauncher.launch(arrayOf("*/*"))
    }

    private fun read(name: () -> String, text: () -> String, action: (String, String) -> Unit) {
        activity.lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { name() to text() } }
            result.onSuccess { action(it.first, it.second) }
                .onFailure { toast(string(R.string.om_arsc_trans_dict_load_failed)) }
        }
    }

    private fun showOpenDialog(
        title: Int,
        folderName: String,
        emptyMessage: Int,
        vararg options: View,
        action: (String, String) -> Unit
    ) {
        val folder = folder(folderName)
        val files = filesIn(folder)
        lateinit var dialog: AlertDialog
        val rows = files.map { file ->
            text("${file.name} (${file.length()} B)").apply {
                setPadding(dp(10), dp(10), dp(10), dp(10))
                background = roundRect(palette.cardBg, true)
                (layoutParams as LinearLayout.LayoutParams).topMargin = dp(4)
                setOnClickListener {
                    dialog.dismiss()
                    read({ file.name }, { file.readText() }, action)
                }
            }
        }
        val empty = if (files.isEmpty()) listOf(text(string(emptyMessage, folder.path), 13f)) else emptyList()
        dialog = MaterialAlertDialogBuilder(activity)
            .setTitle(title)
            .setView(scroll(*options, *empty.toTypedArray(), *rows.toTypedArray()))
            .setPositiveButton(R.string.om_arsc_trans_dict_browse_file) { _, _ -> browse(action) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** [choices] are the names of the formats and their extensions; [build] gets the index of one. */
    private fun showSaveDialog(
        title: Int,
        folderName: String,
        prefix: String,
        choices: List<Pair<String, String>>,
        vararg options: View,
        onSaved: (File) -> Unit = {},
        build: (Int) -> Output?
    ) {
        val folder = folder(folderName)
        val formats = RadioGroup(activity)
        val buttons = choices.map { radio(formats, it.first) }
        formats.check(buttons.first().id)
        val suggested = ArscTranslationDictionary.suggestFileName(
            host.documentName, host.sourceLabel, host.targetLabel, choices.first().second
        ).replaceFirst("dict", prefix)
        val name = field(suggested, "")
        fun chosen() = buttons.indexOfFirst { it.isChecked }.coerceAtLeast(0)
        formats.setOnCheckedChangeListener { _, _ ->
            name.setText(name.text.toString().substringBeforeLast('.') + "." + choices[chosen()].second)
        }
        fun typedName() = name.text.toString().trim().ifEmpty { suggested }
        fun export(output: Output) {
            pendingOutput = output
            createLauncher.launch(typedName())
        }
        MaterialAlertDialogBuilder(activity)
            .setTitle(title)
            .setView(scroll(formats, name, *options, text(string(R.string.om_arsc_trans_dict_folder_format, folder.path), 12f)))
            .setPositiveButton(R.string.save) { _, _ ->
                val output = build(chosen()) ?: return@setPositiveButton
                activity.lifecycleScope.launch {
                    val file = withContext(Dispatchers.IO) {
                        runCatching { freeFile(folder, typedName()).apply { writeText(output.text) } }.getOrNull()
                    }
                    if (file == null) {
                        export(output)
                        return@launch
                    }
                    onSaved(file)
                    MaterialAlertDialogBuilder(activity)
                        .setTitle(title)
                        .setMessage(output.message(file.path))
                        .setPositiveButton(android.R.string.ok, null)
                        .show()
                }
            }
            .setNeutralButton(R.string.om_arsc_trans_dict_export_saf) { _, _ -> build(chosen())?.let { export(it) } }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showSaveError(error: Throwable) =
        toast(string(R.string.om_arsc_trans_dict_save_failed, error.message ?: "I/O"))

    // -----------------------------------------------------------------------------------------
    // Views
    // -----------------------------------------------------------------------------------------

    private fun dp(v: Int): Int = (v * activity.resources.displayMetrics.density).toInt()

    private fun string(id: Int, vararg args: Any): String = activity.getString(id, *args)

    private fun toast(message: String) = Toast.makeText(activity, message, Toast.LENGTH_LONG).show()

    private fun scroll(vararg views: View) = ScrollView(activity).apply {
        addView(LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(4))
            for (view in views) addView(view)
        })
    }

    private fun text(value: String, size: Float = 14f) = TextView(activity).apply {
        text = value
        textSize = size
        setTextColor(if (size < 14f) palette.textSecondary else palette.textPrimary)
        setPadding(0, dp(6), 0, dp(6))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    private fun radio(group: RadioGroup, label: String) = RadioButton(activity).apply {
        id = View.generateViewId()
        text = label
        setTextColor(palette.textPrimary)
        group.addView(this)
    }

    private fun field(value: String, fieldHint: String) = EditText(activity).apply {
        setText(value)
        hint = fieldHint
        setSingleLine(true)
        setTextColor(palette.textPrimary)
        setHintTextColor(palette.textSecondary)
    }

    private fun check(label: Int, checked: Boolean = false) = CheckBox(activity).apply {
        text = string(label)
        setTextColor(palette.textPrimary)
        isChecked = checked
    }

    private fun roundRect(color: Int, stroke: Boolean) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(8).toFloat()
        if (stroke) setStroke(1, palette.dividerLineColor)
    }

    private fun pill(label: String, isMain: Boolean = false, onClick: () -> Unit) = TextView(activity).apply {
        text = label
        textSize = 13f
        setPadding(dp(12), dp(8), dp(12), dp(8))
        setTextColor(if (isMain) palette.onAccentColor else palette.textPrimary)
        background = roundRect(if (isMain) palette.accentColor else palette.screenBg, !isMain)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { setMargins(0, dp(2), dp(6), dp(2)) }
        setOnClickListener { onClick() }
    }

    companion object {
        private const val TAG = "OMTranslation"
        private const val DICTIONARIES = "dictionaries"
        private const val TRANSLATIONS = "translations"
        private const val DICTIONARY_KEY = "dictionary_"
        private const val MAX_FILES = 20
        private val EXTENSIONS = setOf("txt", "mtd", "json", "csv")
    }
}
