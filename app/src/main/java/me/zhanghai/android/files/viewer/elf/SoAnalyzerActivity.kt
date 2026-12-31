/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.elf

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Parcelable
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.tabs.TabLayout
import java8.nio.file.Path
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.app.clipboardManager
import me.zhanghai.android.files.appmanager.firewall.FirewallUi
import me.zhanghai.android.files.databinding.ActivitySoAnalyzerBinding
import me.zhanghai.android.files.databinding.ItemSoRowBinding
import me.zhanghai.android.files.extensions.OmPluginManager
import me.zhanghai.android.files.extensions.OmStoreActivity
import me.zhanghai.android.files.file.formatBinaryFileSize
import me.zhanghai.android.files.linux.OmToolUi
import me.zhanghai.android.files.linux.OmTools
import me.zhanghai.android.files.theme.custom.OpenManagerPalette
import me.zhanghai.android.files.ui.ThemedFastScroller
import me.zhanghai.android.files.ui.applyEdgeToEdgeInsets
import me.zhanghai.android.files.ui.showSafeDialog
import me.zhanghai.android.files.util.copyText
import me.zhanghai.android.files.util.extraPath
import me.zhanghai.android.files.util.showToast

/**
 * The inside of a native library: its structure, functions and strings, and the code of each function
 * as assembly or as C, with who uses what. All of it comes from [R2Bridge].
 */
class SoAnalyzerActivity : AppActivity() {
    private lateinit var binding: ActivitySoAnalyzerBinding
    private lateinit var palette: OpenManagerPalette
    private lateinit var viewModel: SoAnalyzerViewModel
    private lateinit var fileName: String

    private val listAdapter = RowAdapter()
    private val xrefsAdapter = RowAdapter()
    /** What the list shows, to not make it again when something else changes. */
    private var shownList: ListSource? = null
    private var listJob: Job? = null
    private var isListEmpty = false
    private val positions = HashMap<SoTab, Parcelable?>()
    private var shownDetail: SoDetail? = null

    private val backCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = viewModel.back()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        theme.applyStyle(R.style.ThemeOverlay_OmCompactBar, true)
        val path = intent.extraPath
        if (path == null) {
            finish()
            return
        }
        fileName = (path.fileName ?: path).toString()
        viewModel = ViewModelProvider(this)[SoAnalyzerViewModel::class.java]
        palette = OpenManagerPalette.from(this)
        binding = ActivitySoAnalyzerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        binding.toolbar.setNavigationOnClickListener { onBackPressedDispatcher.onBackPressed() }
        onBackPressedDispatcher.addCallback(this, backCallback)
        binding.appBarLayout.applyEdgeToEdgeInsets(applyTop = true, applyHorizontal = true)
        for (view in listOf(binding.rvList, binding.rvXrefs, binding.codeScroll)) {
            view.applyEdgeToEdgeInsets(applyBottom = true, applyHorizontal = true, includeIme = true)
        }
        applyPalette()
        setUpList(binding.rvList, listAdapter)
        setUpList(binding.rvXrefs, xrefsAdapter)
        viewModel.start(this, path)
        setUpTabs()
        binding.etSearch.doAfterTextChanged { viewModel.search(it?.toString().orEmpty()) }
        binding.btnCopy.setOnClickListener { copyDetail() }
        binding.retry.addView(OmToolUi.pill(this, palette, getString(R.string.retry), true) { viewModel.retry() })
        lifecycleScope.launch { viewModel.state.collect { show(it) } }
    }

    private fun applyPalette() {
        FirewallUi.applyBars(this, palette, binding.rootLayout, binding.appBarLayout, binding.toolbar)
        binding.toolbar.setSubtitleTextColor(palette.textSecondary)
        binding.tabLayout.setBackgroundColor(palette.appBarBg)
        binding.tabLayout.setSelectedTabIndicatorColor(palette.accentColor)
        binding.tabLayout.setTabTextColors(palette.textSecondary, palette.accentColor)
        binding.headerDivider.setBackgroundColor(palette.dividerLineColor)
        binding.etSearch.background = GradientDrawable().apply {
            setColor(palette.screenBg)
            cornerRadius = FirewallUi.dp(this@SoAnalyzerActivity, 10).toFloat()
            setStroke(1, palette.dividerLineColor)
        }
        binding.etSearch.setTextColor(palette.textPrimary)
        binding.etSearch.setHintTextColor(palette.textSecondary)
        binding.tvCount.setTextColor(palette.textSecondary)
        binding.btnCopy.imageTintList = ColorStateList.valueOf(palette.iconTint)
        binding.tvCode.setTextColor(palette.textPrimary)
        binding.tvCut.setTextColor(palette.textSecondary)
        binding.tvWorking.setTextColor(palette.textSecondary)
        binding.tvMessage.setTextColor(palette.textSecondary)
        binding.progressBar.indeterminateTintList = ColorStateList.valueOf(palette.accentColor)
    }

    private fun setUpList(view: RecyclerView, adapter: RowAdapter) {
        view.layoutManager = LinearLayoutManager(this)
        view.adapter = adapter
        view.itemAnimator = null
        view.setHasFixedSize(true)
        ThemedFastScroller.create(view)
    }

    private fun setUpTabs() {
        val chosen = viewModel.state.value.tab
        for (tab in SoTab.entries) {
            val title = when (tab) {
                SoTab.STRUCTURE -> R.string.om_so_tab_structure
                SoTab.FUNCTIONS -> R.string.om_so_tab_functions
                SoTab.STRINGS -> R.string.om_so_tab_strings
            }
            binding.tabLayout.addTab(binding.tabLayout.newTab().setText(title), tab == chosen)
        }
        binding.tabLayout.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab?) = viewModel.show(SoTab.entries[tab?.position ?: 0])
            override fun onTabUnselected(tab: TabLayout.Tab?) = Unit
            override fun onTabReselected(tab: TabLayout.Tab?) = binding.rvList.scrollToPosition(0)
        })
    }

    // region Showing

    private fun show(state: SoState) {
        val target = state.stack.lastOrNull()
        val isList = target == null
        backCallback.isEnabled = !isList
        // Not the toolbar's own ones: the activity would write its name over them.
        supportActionBar?.title = target?.title?.replace('\n', ' ') ?: fileName
        supportActionBar?.subtitle = when {
            target != null -> target.address.takeIf { it != target.title }
            else -> state.info.valueOrNull?.let { "${it.arch} · ${it.bits}-bit" }
        }
        binding.tabLayout.isVisible = isList
        binding.detailBar.isVisible = !isList

        val loaded: Loaded<Any>? = if (isList) state.current else state.detail
        binding.searchBar.isVisible = isList && state.tab != SoTab.STRUCTURE && loaded is Loaded.Ready
        binding.working.isVisible = loaded is Loaded.Loading
        binding.message.isVisible = loaded is Loaded.Failed
        binding.retry.isVisible = loaded is Loaded.Failed
        if (loaded is Loaded.Failed) binding.tvMessage.text = messageOf(loaded.error)

        if (isList) {
            binding.rvXrefs.isVisible = false
            binding.codeScroll.isVisible = false
            binding.rvList.isVisible = loaded is Loaded.Ready
            showSearch(state)
            showList(state)
            showEmpty()
        } else {
            binding.rvList.isVisible = false
            showDetail(target, state.detail.valueOrNull)
        }
    }

    private fun showSearch(state: SoState) {
        val hint = if (state.tab == SoTab.STRINGS) R.string.om_so_search_strings else R.string.om_so_search_functions
        binding.etSearch.setHint(hint)
        // The other tab has a search of its own.
        if (binding.etSearch.text.toString() != state.query) {
            binding.etSearch.setText(state.query)
            binding.etSearch.setSelection(binding.etSearch.length())
        }
    }

    /** By identity: nothing in it changes once it is made. */
    private class ListSource(val tab: SoTab, val all: Any?, val found: Any?, val query: String) {
        fun isSame(other: ListSource?): Boolean = other != null && tab == other.tab && all === other.all && found === other.found && query == other.query
    }

    private fun showList(state: SoState) {
        val query = state.query.trim()
        val found = when (state.tab) {
            SoTab.STRUCTURE -> null
            SoTab.FUNCTIONS -> state.foundFunctions?.takeIf { it.query == query }?.value
            SoTab.STRINGS -> state.foundStrings?.takeIf { it.query == query }?.value
        }
        val source = ListSource(state.tab, state.current.valueOrNull, found, query)
        val old = shownList
        if (source.isSame(old)) return
        if (old != null && old.tab != source.tab && old.all != null) positions[old.tab] = binding.rvList.layoutManager?.onSaveInstanceState()
        shownList = source
        isListEmpty = false
        listJob?.cancel()
        if (source.all == null) {
            listAdapter.show(emptyList())
            binding.tvCount.text = ""
            return
        }
        listJob = lifecycleScope.launch {
            val rows = withContext(Dispatchers.Default) { rowsOf(source) }
            listAdapter.show(rows)
            if (old?.tab != source.tab) {
                binding.rvList.scrollToPosition(0)
                positions[source.tab]?.let { binding.rvList.layoutManager?.onRestoreInstanceState(it) }
            } else if (old.query != source.query) binding.rvList.scrollToPosition(0)
            val total = when (val value = found ?: source.all) {
                is SoFunctions -> value.total
                is SoStrings -> value.total
                else -> rows.size
            }
            // With a search only at hand, the total is of what was not searched.
            binding.tvCount.text = if (query.isNotEmpty() && found == null || rows.size >= total) "${rows.size}" else "${rows.size} / $total"
            isListEmpty = rows.isEmpty()
            showEmpty()
        }
    }

    private fun showEmpty() {
        val state = viewModel.state.value
        if (state.stack.isNotEmpty() || state.current !is Loaded.Ready) return
        binding.message.isVisible = isListEmpty
        if (isListEmpty) binding.tvMessage.setText(R.string.empty)
    }

    private fun rowsOf(source: ListSource): List<Row> = when (val value = source.found ?: source.all) {
        is SoInfo -> structureOf(value)
        is SoFunctions -> value.functions.filter { source.found != null || it.name.contains(source.query, true) || it.address.contains(source.query, true) }
            .map { Row(it.name, it.address, formatBinaryFileSize(it.size), Goal.Function(it.address, it.name)) }
        is SoStrings -> value.strings.filter { source.found != null || it.text.contains(source.query, true) }
            .map {
                // Some have thousands of letters, and the row shows three lines.
                val text = it.text.take(MAX_ROW)
                Row(text, "${it.address}  ${it.section}".trim(), "", if (it.address.isEmpty()) null else Goal.Text(it.address, text))
            }
        else -> emptyList()
    }

    private fun structureOf(info: SoInfo): List<Row> = buildList {
        fun line(label: Int, value: String) {
            if (value.isNotBlank()) add(Row(getString(label), "", value, null))
        }
        line(R.string.om_so_architecture, "${info.arch} · ${info.bits}-bit")
        line(R.string.om_so_format, info.format.uppercase())
        line(R.string.om_so_byte_order, info.endian.takeIf { it.isNotBlank() }?.let { "$it-endian" }.orEmpty())
        line(R.string.om_so_entry, info.entry)
        if (info.sections.isNotEmpty()) add(Row(getString(R.string.om_so_sections, info.sections.size)))
        info.sections.mapTo(this) { Row(it.name.ifEmpty { "—" }, "${it.address}  ${it.permissions}".trim(), formatBinaryFileSize(it.size), null) }
        if (info.imports.isNotEmpty()) add(Row(getString(R.string.om_so_imports, info.imports.size)))
        info.imports.mapTo(this) { Row(it.name, it.plt, "", if (it.plt.isEmpty()) null else Goal.Import(it.plt, it.name)) }
        if (info.exports.isNotEmpty()) add(Row(getString(R.string.om_so_exports, info.exports.size)))
        info.exports.mapTo(this) {
            Row(it.name, it.address, formatBinaryFileSize(it.size), if (it.address.isEmpty()) null else Goal.Function(it.address, it.name))
        }
    }

    private fun showDetail(target: SoTarget, detail: SoDetail?) {
        binding.views.isVisible = target.isCode
        FirewallUi.showChips(binding.views, palette, SoView.entries.map { it.label }, target.view.ordinal) { viewModel.setView(SoView.entries[it]) }
        binding.codeScroll.isVisible = detail is SoDetail.Code
        binding.rvXrefs.isVisible = detail is SoDetail.References
        binding.btnCopy.isVisible = detail != null
        if (detail === shownDetail) {
            if (detail is SoDetail.References) showNoXrefs(detail)
            return
        }
        shownDetail = detail
        when (detail) {
            null -> Unit
            is SoDetail.Code -> {
                val isCut = detail.text.length > MAX_SHOWN
                // Up to the end of a line.
                binding.tvCode.text = if (isCut) detail.text.substring(0, detail.text.lastIndexOf('\n', MAX_SHOWN).takeIf { it > 0 } ?: MAX_SHOWN) else detail.text
                binding.tvCut.isVisible = isCut
                binding.codeScroll.scrollTo(0, 0)
                binding.codeWide.scrollTo(0, 0)
            }
            is SoDetail.References -> {
                xrefsAdapter.show(buildList {
                    fun section(title: Int, xrefs: List<SoXref>) {
                        if (xrefs.isEmpty()) return
                        add(Row(getString(title, xrefs.size)))
                        xrefs.mapTo(this) { Row(it.function.ifBlank { it.address }, it.address, it.type, if (it.address.isEmpty()) null else Goal.Xref(it)) }
                    }
                    section(R.string.om_so_xrefs_to, detail.xrefs.to)
                    section(R.string.om_so_xrefs_from, detail.xrefs.from)
                })
                binding.rvXrefs.scrollToPosition(0)
                showNoXrefs(detail)
            }
        }
    }

    private fun showNoXrefs(detail: SoDetail.References) {
        if (detail.xrefs.to.isNotEmpty() || detail.xrefs.from.isNotEmpty()) return
        binding.message.isVisible = true
        binding.tvMessage.setText(R.string.om_so_no_xrefs)
    }

    private fun messageOf(error: Throwable): String = when ((error as? R2Exception)?.reason) {
        R2Exception.Reason.MISSING -> getString(R.string.om_so_plugin_missing)
        R2Exception.Reason.TIMEOUT -> getString(R.string.om_so_timeout)
        R2Exception.Reason.TOO_BIG -> getString(R.string.om_so_too_big)
        R2Exception.Reason.BAD_ANSWER -> getString(R.string.om_so_bad_answer)
        else -> error.message ?: error.toString()
    }

    // endregion

    private fun open(goal: Goal) {
        when (goal) {
            is Goal.Function -> viewModel.open(goal.address, goal.name)
            is Goal.Import -> viewModel.open(goal.address, goal.name, view = SoView.XREFS)
            is Goal.Text -> viewModel.open(goal.address, goal.text, isCode = false)
            is Goal.Xref -> viewModel.open(goal.xref)
        }
    }

    private fun copyDetail() {
        val text = when (val detail = viewModel.state.value.detail.valueOrNull) {
            is SoDetail.Code -> detail.text
            is SoDetail.References -> xrefsAdapter.text()
            null -> return
        }
        copy(text)
    }

    private fun copy(text: String) {
        // The clipboard of Android does not take what is too long.
        runCatching { clipboardManager.copyText(text, this) }.onFailure { showToast(R.string.om_so_too_big) }
    }

    /** What opens when a row is tapped. */
    private sealed interface Goal {
        class Function(val address: String, val name: String) : Goal
        class Import(val address: String, val name: String) : Goal
        class Text(val address: String, val text: String) : Goal
        class Xref(val xref: SoXref) : Goal
    }

    /** With only the title, it is the name of a section of the list. */
    private class Row(val title: String, val subtitle: String, val value: String, val goal: Goal?, val isHeader: Boolean = false) {
        constructor(header: String) : this(header, "", "", null, true)
    }

    private class RowHolder(val item: ItemSoRowBinding) : RecyclerView.ViewHolder(item.root)

    private class HeaderHolder(val view: TextView) : RecyclerView.ViewHolder(view)

    private inner class RowAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        private var rows = emptyList<Row>()

        fun show(rows: List<Row>) {
            this.rows = rows
            notifyDataSetChanged()
        }

        fun text(): String = rows.joinToString("\n") { row -> listOf(row.title, row.subtitle, row.value).filter { it.isNotEmpty() }.joinToString("\t") }

        override fun getItemCount(): Int = rows.size

        override fun getItemViewType(position: Int): Int = if (rows[position].isHeader) 0 else 1

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            if (viewType == 0) return HeaderHolder(TextView(parent.context).apply {
                textSize = 13f
                setTextColor(palette.accentColor)
                typeface = Typeface.DEFAULT_BOLD
                val side = FirewallUi.dp(context, 16)
                setPadding(side, FirewallUi.dp(context, 14), side, FirewallUi.dp(context, 4))
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            })
            val item = ItemSoRowBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            item.tvTitle.setTextColor(palette.textPrimary)
            item.tvSubtitle.setTextColor(palette.textSecondary)
            item.tvValue.setTextColor(palette.textSecondary)
            val holder = RowHolder(item)
            item.root.setOnClickListener { rows.getOrNull(holder.bindingAdapterPosition)?.goal?.let { open(it) } }
            item.root.setOnLongClickListener {
                rows.getOrNull(holder.bindingAdapterPosition)?.let { copy(if (it.goal == null && it.subtitle.isEmpty()) it.value else it.title) }
                true
            }
            return holder
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val row = rows[position]
            if (holder is HeaderHolder) {
                holder.view.text = row.title
                return
            }
            val item = (holder as RowHolder).item
            item.tvTitle.text = row.title
            item.tvSubtitle.text = row.subtitle
            item.tvSubtitle.isVisible = row.subtitle.isNotEmpty()
            item.tvValue.text = row.value
            item.tvValue.isVisible = row.value.isNotEmpty()
        }
    }

    companion object {
        /** A longer text makes the screen slow. */
        private const val MAX_SHOWN = 120_000
        private const val MAX_ROW = 500

        /** Opens [path], or helps to get what is missing: the plugin, or its program. */
        fun start(activity: AppCompatActivity, path: Path) {
            val plugin = R2Bridge.plugin()
            when {
                plugin == null -> activity.showSafeDialog {
                    setTitle(R.string.om_so_analyze)
                    setMessage(R.string.om_so_plugin_needed)
                    setPositiveButton(R.string.om_so_open_store) { _, _ -> OmStoreActivity.start(activity, search = R2Bridge.PLUGIN_NAME) }
                    setNegativeButton(android.R.string.cancel, null)
                }
                !plugin.enabled -> activity.showSafeDialog {
                    setTitle(plugin.manifest.name)
                    setMessage(R.string.om_so_plugin_off)
                    setPositiveButton(R.string.om_java_tools_turn_on) { _, _ ->
                        OmPluginManager.setEnabled(activity, R2Bridge.PLUGIN_ID, true)
                        // If it could not be saved, not in circles.
                        if (R2Bridge.plugin()?.enabled == true) start(activity, path)
                    }
                    setNegativeButton(android.R.string.cancel, null)
                }
                !OmTools.isReady(activity, plugin.manifest) -> OmToolUi.confirmInstall(activity, plugin.manifest) { start(activity, path) }
                else -> activity.startActivity(Intent(activity, SoAnalyzerActivity::class.java).apply { extraPath = path })
            }
        }
    }
}
