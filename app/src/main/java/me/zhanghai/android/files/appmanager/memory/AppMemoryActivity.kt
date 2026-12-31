/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager.memory

import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Environment
import android.text.InputType
import android.text.TextUtils
import android.text.format.Formatter
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java8.nio.file.Path
import java8.nio.file.Paths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.app.clipboardManager
import me.zhanghai.android.files.file.MimeType
import me.zhanghai.android.files.filelist.FileListActivity
import me.zhanghai.android.files.linux.OmToolUi
import me.zhanghai.android.files.provider.common.newOutputStream
import me.zhanghai.android.files.theme.custom.OpenManagerPalette
import me.zhanghai.android.files.ui.ThemedFastScroller
import me.zhanghai.android.files.ui.applyEdgeToEdgeInsets
import me.zhanghai.android.files.ui.bindToLifecycle
import me.zhanghai.android.files.util.copyText
import java.io.IOException

/** The memory of an app that is running: what it has loaded, its values and its texts. Read only. */
class AppMemoryActivity : AppActivity() {
    private lateinit var palette: OpenManagerPalette
    private lateinit var packageNameToRead: String
    private lateinit var status: TextView
    private lateinit var refresh: TextView
    private lateinit var openApp: TextView
    private lateinit var chooseProcess: TextView
    private lateinit var content: LinearLayout
    private lateinit var tabs: LinearLayout
    private lateinit var forms: Map<Tab, View>
    private lateinit var note: TextView
    private lateinit var mapKinds: LinearLayout
    private lateinit var filter: EditText
    private lateinit var searchText: EditText
    private lateinit var searchKind: TextView
    private lateinit var searchPlace: TextView
    private lateinit var address: EditText
    private lateinit var offsets: EditText
    private lateinit var size: EditText
    private lateinit var readKind: TextView
    private lateinit var library: EditText
    private var uid = -1
    private val adapter = RowAdapter()

    private enum class Tab { MAPS, SEARCH, READ, EXTRACT }

    // There may be thousands: what is below the title is only written for those on the screen.
    private class Row(
        val title: String, val address: ULong? = null, val onClick: (() -> Unit)? = null, val subtitle: () -> String
    )

    private class Results(val note: String = "", val rows: List<Row> = emptyList())

    private var tab = Tab.MAPS
    private var process: AppMemory.Process? = null
    private var processes = emptyList<AppMemory.Process>()
    private var maps: AppMemory.Maps? = null
    private var modules = emptyList<AppMemory.Module>()
    private var libraries = emptyList<AppMemory.Module>()
    private var isAllRegions = false
    private var isEverywhere = false
    private var kindToSearch = AppMemory.Search.BYTES
    private var typeToRead: ReadAs = ReadAs.Bytes
    private var results = emptyMap<Tab, Results>()
    private var isBusy = false
    private var failure: String? = null

    // Kept while the person chooses where to save it: its base only means something in that process.
    private var baseToExtract: ULong? = null
    private var pidToExtract = 0
    private var targetToExtract: Path? = null

    private sealed class ReadAs {
        object Bytes : ReadAs()
        object Text : ReadAs()
        class Value(val type: AppMemory.Type) : ReadAs()
    }

    private val targetPicker = registerForActivityResult(FileListActivity.CreateFileContract()) { target ->
        targetToExtract = target
        // If the screen was made again meanwhile, it is still looking for the process.
        if (target == null) baseToExtract = null else if (!isBusy) extract()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        palette = OpenManagerPalette.from(this)
        packageNameToRead = intent.getStringExtra(EXTRA_PACKAGE).orEmpty()
        val info = runCatching { packageManager.getApplicationInfo(packageNameToRead, 0) }.getOrNull()
        if (info == null || !AppMemory.isSupported(this)) {
            finish()
            return
        }
        uid = info.uid
        savedInstanceState?.getString(STATE_TAB)?.let { tab = Tab.valueOf(it) }
        baseToExtract = savedInstanceState?.getString(STATE_BASE)?.toULongOrNull()
        buildUi(info.loadLabel(packageManager).toString())
        pidToExtract = savedInstanceState?.getInt(STATE_PID, 0) ?: 0
        // Back to the process it was looking at.
        load(pidToExtract)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_TAB, tab.name)
        outState.putInt(STATE_PID, process?.pid ?: 0)
        baseToExtract?.let { outState.putString(STATE_BASE, it.toString()) }
    }

    // region The screen

    private fun buildUi(label: String) {
        val toolbar = MaterialToolbar(this).apply {
            title = label
            setSubtitle(R.string.om_mem_title)
            setBackgroundColor(palette.toolbarBg)
            setTitleTextColor(palette.textPrimary)
            setSubtitleTextColor(palette.textSecondary)
            setNavigationIcon(R.drawable.arrow_back_icon_white_24dp)
            navigationIcon?.setTint(palette.iconTint)
            setNavigationOnClickListener { finish() }
        }
        status = text(13f, palette.textPrimary)
        refresh = pill(getString(R.string.retry), true) { load(process?.pid ?: 0) }
        openApp = pill(getString(R.string.om_app_open), false) { openApp() }
        openApp.isVisible = packageManager.getLaunchIntentForPackage(packageNameToRead) != null
        chooseProcess = pill("", false) { chooseProcess() }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = box(palette.cardBg)
            addView(status)
            addView(scrolling(LinearLayout(context).apply {
                addView(refresh)
                addView(openApp, margins(8))
                addView(chooseProcess, margins(8))
            }), wide(10))
        }
        tabs = LinearLayout(this)
        forms = mapOf(
            Tab.MAPS to mapsForm(), Tab.SEARCH to searchForm(), Tab.READ to readForm(), Tab.EXTRACT to extractForm()
        )
        note = text(12f, palette.textSecondary)
        val list = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(context)
            adapter = this@AppMemoryActivity.adapter
            itemAnimator = null
            setHasFixedSize(true)
            clipToPadding = false
            setPadding(0, 0, 0, dp(24))
        }
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(scrolling(tabs).apply { setPadding(dp(12), dp(10), dp(12), 0) })
            forms.values.forEach { addView(it, wide().apply { setMargins(dp(12), dp(10), dp(12), 0) }) }
            addView(note, wide().apply { setMargins(dp(16), dp(8), dp(16), dp(4)) })
            addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(palette.screenBg)
            addView(toolbar, wide())
            addView(card, wide().apply { setMargins(dp(12), dp(10), dp(12), 0) })
            addView(content, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        })
        toolbar.applyEdgeToEdgeInsets(applyTop = true, applyHorizontal = true)
        list.applyEdgeToEdgeInsets(applyBottom = true, applyHorizontal = true, includeIme = true)
        ThemedFastScroller.create(list)
        showTabs()
        showState()
    }

    private fun mapsForm(): View {
        mapKinds = LinearLayout(this)
        filter = field(getString(R.string.search)).apply { doAfterTextChanged { showRows() } }
        return form(scrolling(mapKinds), filter)
    }

    private fun searchForm(): View {
        searchText = field("")
        searchKind = pill("", false) {
            val kinds = AppMemory.Search.entries
            choose(kinds.map { searchName(it) }, kinds.indexOf(kindToSearch)) {
                kindToSearch = kinds[it]
                showOptions()
            }
        }
        searchPlace = pill("", false) {
            isEverywhere = !isEverywhere
            showOptions()
        }
        val go = pill(getString(R.string.search), true) { search() }
        return form(searchText, scrolling(line(searchKind, searchPlace, go)))
    }

    private fun readForm(): View {
        address = field(getString(R.string.om_mem_address_hint))
        offsets = field(getString(R.string.om_mem_offsets_hint))
        size = field(getString(R.string.om_mem_size_hint, AppMemory.MAX_READ)).apply { setText("$DEFAULT_SIZE") }
        readKind = pill("", false) {
            val kinds = listOf(ReadAs.Bytes, ReadAs.Text) + AppMemory.Type.entries.map { ReadAs.Value(it) }
            val shown = kinds.indexOfFirst { readName(it) == readName(typeToRead) }
            choose(kinds.map { readName(it) }, shown) {
                typeToRead = kinds[it]
                showOptions()
            }
        }
        val go = pill(getString(R.string.om_mem_read), true) { read() }
        return form(address, offsets, size, scrolling(line(readKind, go)))
    }

    private fun extractForm(): View {
        library = field(getString(R.string.om_mem_address_hint))
        val go = pill(getString(R.string.om_mem_extract), true) { chooseTarget(library.text.toString()) }
        return form(library, scrolling(line(go)))
    }

    private fun showTabs() {
        showPills(tabs, Tab.entries.map { getString(tabName(it)) }, tab.ordinal) {
            tab = Tab.entries[it]
            showTabs()
        }
        forms.forEach { (key, form) -> form.isVisible = key == tab }
        showOptions()
        showRows()
    }

    private fun tabName(tab: Tab): Int = when (tab) {
        Tab.MAPS -> R.string.om_mem_tab_maps
        Tab.SEARCH -> R.string.search
        Tab.READ -> R.string.om_mem_read
        Tab.EXTRACT -> R.string.om_mem_extract
    }

    private fun showOptions() {
        showPills(mapKinds, listOf(getString(R.string.om_mem_modules), getString(R.string.om_mem_regions)), if (isAllRegions) 1 else 0) {
            isAllRegions = it == 1
            showOptions()
            showRows()
        }
        searchKind.text = withArrow(searchName(kindToSearch))
        searchPlace.text = getString(if (isEverywhere) R.string.om_mem_everywhere else R.string.om_mem_data)
        searchText.hint = if (kindToSearch == AppMemory.Search.BYTES) PATTERN_EXAMPLE else getString(R.string.om_mem_search_hint)
        readKind.text = withArrow(readName(typeToRead))
        size.isVisible = typeToRead == ReadAs.Bytes
    }

    private fun searchName(kind: AppMemory.Search): String = when (kind) {
        AppMemory.Search.BYTES -> getString(R.string.om_mem_bytes)
        AppMemory.Search.UTF8 -> getString(R.string.om_mem_text, "UTF-8")
        AppMemory.Search.UTF16 -> getString(R.string.om_mem_text, "UTF-16")
        AppMemory.Search.I16 -> getString(R.string.om_mem_integer, 16)
        AppMemory.Search.I32 -> getString(R.string.om_mem_integer, 32)
        AppMemory.Search.I64 -> getString(R.string.om_mem_integer, 64)
        AppMemory.Search.F32 -> getString(R.string.om_mem_decimal, 32)
        AppMemory.Search.F64 -> getString(R.string.om_mem_decimal, 64)
    }

    private fun readName(kind: ReadAs): String = when (kind) {
        ReadAs.Bytes -> getString(R.string.om_mem_bytes)
        ReadAs.Text -> getString(R.string.om_mem_text, "UTF-8")
        is ReadAs.Value -> when (kind.type) {
            AppMemory.Type.I8, AppMemory.Type.I16, AppMemory.Type.I32, AppMemory.Type.I64 ->
                getString(R.string.om_mem_integer, kind.type.size * 8)
            AppMemory.Type.U8, AppMemory.Type.U16, AppMemory.Type.U32, AppMemory.Type.U64 ->
                getString(R.string.om_mem_unsigned, kind.type.size * 8)
            AppMemory.Type.F32, AppMemory.Type.F64 -> getString(R.string.om_mem_decimal, kind.type.size * 8)
            AppMemory.Type.POINTER -> getString(R.string.om_mem_pointer)
        }
    }

    private fun showState() {
        val process = process
        val maps = maps
        val isReady = process != null && maps != null
        status.text = when {
            isReady -> "${process.name} · ${process.pid}\n" +
                getString(R.string.om_mem_summary, maps.count, bytes(maps.total), bytes(maps.writable)) +
                "\n\n" + getString(R.string.om_mem_about)
            else -> failure ?: getString(R.string.om_mem_working)
        }
        refresh.setText(if (isReady) R.string.refresh else R.string.retry)
        refresh.alpha = if (isBusy) 0.5f else 1f
        chooseProcess.isVisible = processes.size > 1
        chooseProcess.text = withArrow(getString(R.string.om_mem_processes, processes.size))
        content.isVisible = isReady
        showRows()
    }

    private fun showRows() {
        val shown = when (tab) {
            Tab.MAPS -> mapRows()
            Tab.EXTRACT -> Results(getString(R.string.om_mem_extract_about), libraries.map { module ->
                Row(module.name, onClick = { chooseTarget(AppMemory.hex(module.base)) }) {
                    "${AppMemory.hex(module.base)} · ${bytes(module.size)}\n${module.path}"
                }
            })
            else -> results[tab] ?: Results()
        }
        val text = if (isBusy) getString(R.string.om_mem_working) else shown.note
        note.isVisible = text.isNotEmpty()
        note.text = text
        adapter.show(shown.rows)
    }

    private fun mapRows(): Results {
        val query = filter.text.toString().trim()
        // An address finds what it is inside of.
        val at = query.takeIf { it.startsWith("0x", true) }?.let { AppMemory.parseNumber(it) }
        val rows = if (isAllRegions) {
            maps?.regions.orEmpty()
                .filter { if (at != null) at >= it.start && at < it.end else it.path.contains(query, true) || it.perms.contains(query, true) }
                .map {
                    Row(it.path.ifEmpty { getString(R.string.om_mem_no_name) }, it.start) {
                        "${it.perms} · ${AppMemory.hex(it.start)}–${AppMemory.hex(it.end)} · ${bytes(it.size)}"
                    }
                }
        } else {
            // Not from its base to its end: there may be others between its parts.
            val pathAt = at?.let { maps?.regionAt(it)?.path }
            modules.filter { if (at != null) it.path == pathAt else it.path.contains(query, true) }
                .map { Row(it.name, it.base) { "${AppMemory.hex(it.base)} · ${bytes(it.size)}\n${it.path}" } }
        }
        return Results(rows = rows)
    }

    // endregion

    // region Reading

    /** Runs [action] outside of the main thread, one at a time, and tells what goes wrong. */
    private fun <T> work(action: (AppMemory.Process?) -> T, onProblem: (String) -> Unit, onDone: (T) -> Unit) {
        if (isBusy) return
        isBusy = true
        showState()
        val target = process
        lifecycleScope.launch {
            var problem: AppMemory.MemoryException? = null
            var done: Result<T>? = null
            try {
                done = Result.success(withContext(Dispatchers.IO) { action(target) })
            } catch (e: AppMemory.MemoryException) {
                problem = e
            } catch (e: IOException) {
                problem = AppMemory.MemoryException(AppMemory.Problem.ENGINE, e.message ?: e.toString())
            } finally {
                isBusy = false
            }
            if (problem != null) {
                if (problem.problem == AppMemory.Problem.NOT_RUNNING || problem.problem == AppMemory.Problem.NEEDS_ROOT) {
                    // Nothing of what is on the screen is there any more.
                    forget()
                    failure = describe(problem)
                } else {
                    onProblem(describe(problem))
                }
            } else {
                done?.onSuccess(onDone)
            }
            showState()
        }
    }

    private fun forget() {
        process = null
        processes = emptyList()
        maps = null
        modules = emptyList()
        libraries = emptyList()
        results = emptyMap()
        baseToExtract = null
        targetToExtract = null
    }

    private class Loaded(
        val processes: List<AppMemory.Process>, val process: AppMemory.Process, val maps: AppMemory.Maps,
        val modules: List<AppMemory.Module>, val libraries: List<AppMemory.Module>
    )

    private fun load(pid: Int) {
        val context = applicationContext
        val isShared = (packageManager.getPackagesForUid(uid)?.size ?: 1) > 1
        failure = null
        work({
            val found = AppMemory.processes(packageNameToRead, uid, isShared)
            val chosen = found.firstOrNull { it.pid == pid } ?: found.firstOrNull()
                ?: throw AppMemory.MemoryException(AppMemory.Problem.NOT_RUNNING)
            val maps = AppMemory.maps(context, chosen)
            Loaded(found, chosen, maps, AppMemory.modules(context, chosen), AppMemory.libraries(maps.regions))
        }, { problem ->
            forget()
            failure = problem
        }) { loaded ->
            // Its addresses are others in another process.
            if (loaded.process.pid != process?.pid) results = emptyMap()
            processes = loaded.processes
            process = loaded.process
            maps = loaded.maps
            modules = loaded.modules
            libraries = loaded.libraries
            extract()
        }
    }

    private fun chooseProcess() {
        val shown = processes
        choose(shown.map { "${it.name} · ${it.pid}" }, shown.indexOfFirst { it.pid == process?.pid }) { load(shown[it].pid) }
    }

    private fun show(tab: Tab, note: String, rows: List<Row> = emptyList()) {
        results = results + (tab to Results(note, rows))
    }

    private fun search() {
        val kind = kindToSearch
        val text = searchText.text.toString()
        val isEverywhere = isEverywhere
        val context = applicationContext
        work({ AppMemory.scan(context, it ?: gone(), kind, text, isEverywhere) }, { show(Tab.SEARCH, it) }) { hits ->
            val note = if (hits.size >= AppMemory.MAX_HITS) getString(R.string.om_mem_found_many, hits.size)
            else getString(R.string.om_mem_found, hits.size)
            show(Tab.SEARCH, note, hits.map { Row(AppMemory.hex(it.address), it.address) { placeOf(it) } })
        }
    }

    private fun placeOf(hit: AppMemory.Hit): String {
        val region = maps?.regionAt(hit.address)
        val name = hit.module?.let { "$it+${AppMemory.hex(hit.offset)}" } ?: region?.path.orEmpty()
        return listOf(region?.perms.orEmpty(), name.ifEmpty { getString(R.string.om_mem_no_name) })
            .filter { it.isNotEmpty() }.joinToString(" · ")
    }

    private class Reading(val chain: AppMemory.Chain?, val rows: List<Row>)

    private fun read() {
        val from = address.text.toString()
        val links = offsets.text.toString().trim()
        val howMany = size.text.toString()
        val kind = typeToRead
        val context = applicationContext
        work({ target ->
            val process = target ?: gone()
            // What is written is checked first: a mistake does not need to ask for anything.
            val size = if (kind == ReadAs.Bytes) AppMemory.parseSize(howMany) else 0
            val offsets = if (links.isEmpty()) emptyList() else AppMemory.parseOffsets(links)
            val base = AppMemory.address(context, process, from)
            val chain = if (offsets.isEmpty()) null else AppMemory.chain(context, process, base, offsets)
            val at = if (chain != null) chain.address else base
            Reading(chain, if (at == null) emptyList() else rowsAt(context, process, at, kind, size))
        }, { show(Tab.READ, it) }) { reading ->
            val chain = reading.chain
            val steps = chain?.steps.orEmpty().mapIndexed { i, step ->
                Row(step.pointer?.let { AppMemory.hex(it) } ?: "—", step.pointer) {
                    getString(R.string.om_mem_step, i + 1, AppMemory.hex(step.readAt))
                }
            }
            val note = when {
                chain != null && chain.address == null -> getString(R.string.om_mem_chain_broken, chain.steps.size)
                chain?.address != null -> getString(R.string.om_mem_chain_end, AppMemory.hex(chain.address))
                reading.rows.isEmpty() -> getString(R.string.om_mem_no_text)
                else -> ""
            }
            show(Tab.READ, note, steps + reading.rows)
        }
    }

    private fun rowsAt(context: Context, process: AppMemory.Process, at: ULong, kind: ReadAs, size: Int): List<Row> = when (kind) {
        ReadAs.Bytes -> {
            val read = AppMemory.read(context, process, at, size)
            (read.bytes.indices step BYTES_PER_ROW).map { from ->
                val part = read.bytes.copyOfRange(from, minOf(from + BYTES_PER_ROW, read.bytes.size))
                val here = read.address + from.toULong()
                Row(AppMemory.hexOf(part), here) { "${AppMemory.hex(here)} · ${AppMemory.asciiOf(part)}" }
            }
        }
        ReadAs.Text -> {
            val read = AppMemory.string(context, process, at)
            if (read.length == 0) emptyList() else listOf(Row(read.text, read.address) { AppMemory.hex(read.address) })
        }
        is ReadAs.Value -> {
            val read = AppMemory.value(context, process, at, kind.type)
            val pointer = if (kind.type == AppMemory.Type.POINTER) read.text.toULongOrNull() else null
            // The next place to read is where a pointer goes, not where it is.
            listOf(Row(pointer?.let { AppMemory.hex(it) } ?: read.text, pointer ?: read.address) {
                "${AppMemory.hex(read.address)} · ${AppMemory.hexOf(read.bytes)}"
            })
        }
    }

    private fun gone(): Nothing = throw AppMemory.MemoryException(AppMemory.Problem.NOT_RUNNING)

    private fun openApp() {
        val intent = packageManager.getLaunchIntentForPackage(packageNameToRead) ?: return
        runCatching { startActivity(intent) }.onFailure { toast(getString(R.string.om_app_no_launchable_ui)) }
    }

    private fun describe(e: AppMemory.MemoryException): String = when (e.problem) {
        AppMemory.Problem.NEEDS_ROOT -> getString(R.string.om_mem_needs_root)
        AppMemory.Problem.NOT_RUNNING -> getString(R.string.om_mem_not_running)
        AppMemory.Problem.BAD_ADDRESS -> getString(R.string.om_mem_bad_address)
        AppMemory.Problem.NO_MODULE -> getString(R.string.om_mem_no_module, e.detail)
        AppMemory.Problem.UNREADABLE -> getString(R.string.om_mem_unreadable)
        AppMemory.Problem.BAD_PATTERN -> getString(R.string.om_mem_bad_pattern, AppMemory.MAX_PATTERN)
        AppMemory.Problem.BAD_VALUE -> getString(R.string.om_mem_bad_value)
        AppMemory.Problem.BAD_TEXT -> getString(R.string.om_mem_bad_text, AppMemory.MAX_PATTERN)
        AppMemory.Problem.BAD_SIZE -> getString(R.string.om_mem_bad_size, AppMemory.MAX_READ)
        AppMemory.Problem.BAD_OFFSETS -> getString(R.string.om_mem_bad_offsets, AppMemory.MAX_OFFSETS)
        AppMemory.Problem.NARROW -> getString(R.string.om_mem_narrow)
        AppMemory.Problem.NOT_LIBRARY -> getString(R.string.om_mem_not_library)
        AppMemory.Problem.TOO_BIG -> getString(R.string.om_mem_too_big, bytes(AppMemory.MAX_DUMP.toULong()))
        AppMemory.Problem.NO_SPACE -> getString(R.string.om_mem_no_space)
        AppMemory.Problem.ENGINE -> getString(R.string.om_mem_failed, e.detail)
    }

    // endregion

    // region Extracting a library

    private fun chooseTarget(text: String) {
        val context = applicationContext
        work({ AppMemory.address(context, it ?: gone(), text) }, ::toast) { base ->
            val module = libraries.firstOrNull { it.base == base }
            if (module == null) {
                toast(getString(R.string.om_mem_not_library))
                return@work
            }
            library.setText(AppMemory.hex(base))
            baseToExtract = base
            pidToExtract = process?.pid ?: 0
            val name = module.name.removeSuffix(" (deleted)").removeSuffix(".so")
            val folder = Paths.get(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).path)
            targetPicker.launch(Triple(MimeType.GENERIC, "$name-${base.toString(16)}.so", folder))
        }
    }

    private fun extract() {
        val base = baseToExtract
        val target = targetToExtract
        baseToExtract = null
        targetToExtract = null
        if (base == null || target == null) return
        val wanted = process?.takeIf { it.pid == pidToExtract }
        if (wanted == null) {
            toast(getString(R.string.om_mem_not_running))
            return
        }
        val context = applicationContext
        work({
            val file = AppMemory.dumpFile(context)
            try {
                val dump = AppMemory.dump(context, wanted, base, file)
                file.inputStream().use { input -> target.newOutputStream().use { input.copyTo(it) } }
                dump.size
            } finally {
                file.delete()
            }
        }, ::toast) { size -> toast(getString(R.string.om_mem_extracted, target.toString(), bytes(size.toULong()))) }
    }

    // endregion

    // region Rows

    private inner class RowAdapter : RecyclerView.Adapter<RowHolder>() {
        private var shown = emptyList<Row>()

        @Suppress("NotifyDataSetChanged")
        fun show(rows: List<Row>) {
            shown = rows
            notifyDataSetChanged()
        }

        override fun getItemCount(): Int = shown.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RowHolder {
            val title = text(14f, palette.textPrimary).apply {
                typeface = Typeface.MONOSPACE
                maxLines = 3
                ellipsize = TextUtils.TruncateAt.MIDDLE
            }
            val subtitle = text(12f, palette.textSecondary).apply {
                typeface = Typeface.MONOSPACE
                maxLines = 3
                ellipsize = TextUtils.TruncateAt.END
            }
            val row = LinearLayout(this@AppMemoryActivity).apply {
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
            holder.title.text = row.title
            holder.subtitle.text = row.subtitle()
            holder.itemView.setOnClickListener { row.onClick?.invoke() ?: showRow(row) }
        }
    }

    private class RowHolder(view: View, val title: TextView, val subtitle: TextView) : RecyclerView.ViewHolder(view)

    private fun showRow(row: Row) {
        val dialog = MaterialAlertDialogBuilder(this)
            .setMessage("${row.title}\n\n${row.subtitle()}")
            .setPositiveButton(android.R.string.ok, null)
            .setNegativeButton(R.string.copy) { _, _ -> clipboardManager.copyText(row.title, this) }
        val at = row.address
        if (at != null) {
            dialog.setNeutralButton(R.string.om_mem_read_here) { _, _ ->
                address.setText(AppMemory.hex(at))
                offsets.setText("")
                tab = Tab.READ
                showTabs()
                read()
            }
        }
        dialog.create().bindToLifecycle(this).show()
    }

    private fun choose(names: List<String>, chosen: Int, onChosen: (Int) -> Unit) {
        MaterialAlertDialogBuilder(this)
            .setSingleChoiceItems(names.toTypedArray(), chosen) { dialog, which ->
                dialog.dismiss()
                onChosen(which)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create().bindToLifecycle(this).show()
    }

    // endregion

    // region Pieces

    private fun showPills(line: LinearLayout, names: List<String>, chosen: Int, onChosen: (Int) -> Unit) {
        line.removeAllViews()
        names.forEachIndexed { i, name ->
            val view = pill(name, i == chosen) { if (i != chosen) onChosen(i) }
            view.isSelected = i == chosen
            line.addView(view, margins(if (i == 0) 0 else 8))
        }
    }

    private fun pill(label: String, isMain: Boolean, onClick: () -> Unit): TextView =
        OmToolUi.pill(this, palette, label, isMain, onClick)

    /** It opens a list. */
    private fun withArrow(label: String) = "$label ▾"

    private fun field(label: String) = EditText(this).apply {
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        setSingleLine()
        hint = label
        textSize = 15f
        setTextColor(palette.textPrimary)
        setHintTextColor(palette.textSecondary)
        background = box(palette.cardBg)
        setPadding(dp(12), dp(10), dp(12), dp(10))
    }

    private fun form(vararg views: View) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        views.forEachIndexed { i, view -> addView(view, wide(if (i == 0) 0 else 8)) }
    }

    private fun line(vararg views: View) = LinearLayout(this).apply {
        views.forEachIndexed { i, view -> addView(view, margins(if (i == 0) 0 else 8)) }
    }

    private fun scrolling(view: View) = HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        clipToPadding = false
        addView(view)
    }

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

    private fun wide(top: Int = 0) =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = dp(top) }

    private fun margins(start: Int) =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { marginStart = dp(start) }

    private fun bytes(size: ULong): String =
        Formatter.formatShortFileSize(this, size.coerceAtMost(Long.MAX_VALUE.toULong()).toLong())

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    // endregion

    companion object {
        private const val EXTRA_PACKAGE = "package"
        private const val STATE_TAB = "tab"
        private const val STATE_PID = "pid"
        private const val STATE_BASE = "base"
        private const val PATTERN_EXAMPLE = "48 8B ?? C0"
        private const val DEFAULT_SIZE = 256
        private const val BYTES_PER_ROW = 8

        fun createIntent(context: Context, packageName: String): Intent =
            Intent(context, AppMemoryActivity::class.java).putExtra(EXTRA_PACKAGE, packageName)
    }
}
