/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager.firewall

import android.content.Intent
import android.content.res.ColorStateList
import android.os.Bundle
import android.os.Process
import android.util.Log
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.Toast
import androidx.appcompat.widget.SearchView
import androidx.core.graphics.ColorUtils
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.BuildConfig
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.databinding.ActivityFirewallBinding
import me.zhanghai.android.files.databinding.ItemFirewallAppBinding
import me.zhanghai.android.files.file.formatBinaryFileSize
import me.zhanghai.android.files.theme.custom.OpenManagerPalette
import me.zhanghai.android.files.ui.ThemedFastScroller
import me.zhanghai.android.files.ui.applyEdgeToEdgeInsets
import me.zhanghai.android.files.ui.bindToLifecycle
import java.io.File

/** Which apps have network, on Wi-Fi and on mobile data. */
class FirewallActivity : AppActivity() {
    private enum class Filter { ALL, ALLOWED, BLOCKED, SYSTEM }

    private data class Row(
        val app: NetworkApp,
        val hasWifi: Boolean,
        val hasMobile: Boolean,
        val isProtected: Boolean,
        val traffic: Traffic?
    )

    private lateinit var binding: ActivityFirewallBinding
    private lateinit var palette: OpenManagerPalette
    private val adapter = AppAdapter()
    private val selfUid = Process.myUid()

    private val changer = FirewallChanger(this) { show() }
    private val state: FirewallState
        get() = changer.state
    private var apps = emptyList<NetworkApp>()
    private var traffic = emptyMap<Int, Traffic>()
    private var filter = Filter.ALL
    private var query = ""
    private var loadJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        theme.applyStyle(R.style.ThemeOverlay_OmCompactBar, true)
        palette = OpenManagerPalette.from(this)
        binding = ActivityFirewallBinding.inflate(layoutInflater)
        setContentView(binding.root)
        filter = savedInstanceState?.getString(STATE_FILTER)?.let { Filter.valueOf(it) } ?: Filter.ALL

        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.appBarLayout.applyEdgeToEdgeInsets(applyTop = true, applyHorizontal = true)
        binding.recyclerView.applyEdgeToEdgeInsets(applyBottom = true, applyHorizontal = true, includeIme = true)
        applyPalette()

        binding.switchMaster.setOnClickListener { changer.setEnabled(binding.switchMaster.isChecked) }
        binding.rowMaster.setOnClickListener { binding.switchMaster.performClick() }
        binding.switchAllowlist.setOnClickListener { setAllowlist(binding.switchAllowlist.isChecked) }
        binding.rowAllowlist.setOnClickListener { binding.switchAllowlist.performClick() }
        binding.recyclerView.apply {
            layoutManager = LinearLayoutManager(context)
            adapter = this@FirewallActivity.adapter
            itemAnimator = null
            setHasFixedSize(true)
        }
        ThemedFastScroller.create(binding.recyclerView)
        show()
        load(savedInstanceState == null)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_FILTER, filter.name)
    }

    private fun applyPalette() {
        FirewallUi.applyBars(this, palette, binding.rootLayout, binding.appBarLayout, binding.toolbar)
        binding.cardFirewall.setBackgroundColor(palette.cardBg)
        binding.cardDivider.setBackgroundColor(palette.dividerLineColor)
        binding.headerDivider.setBackgroundColor(palette.dividerLineColor)
        binding.tvMasterTitle.setTextColor(palette.textPrimary)
        binding.tvMasterStatus.setTextColor(palette.textSecondary)
        binding.tvAllowlistTitle.setTextColor(palette.textPrimary)
        binding.tvAllowlistStatus.setTextColor(palette.textSecondary)
        binding.tvEmptyState.setTextColor(palette.textSecondary)
        binding.progressBar.indeterminateTintList = ColorStateList.valueOf(palette.accentColor)
        FirewallUi.tintSwitch(binding.switchMaster, palette)
        FirewallUi.tintSwitch(binding.switchAllowlist, palette)
    }

    // region Loading and showing

    private fun load(isFirst: Boolean) {
        loadJob?.cancel()
        binding.progressBar.isVisible = apps.isEmpty()
        loadJob = lifecycleScope.launch {
            val context = applicationContext
            runCatching {
                withContext(Dispatchers.IO) {
                    if (isFirst) demo()
                    FirewallEngine.state(context) to FirewallApps.load(context).byUid.values.sortedWith(ORDER)
                }
            }.onSuccess { (newState, newApps) ->
                changer.state = newState
                apps = newApps
            }.onFailure {
                if (it is kotlinx.coroutines.CancellationException) throw it
                Log.w(TAG, "The apps could not be read", it)
            }
            binding.progressBar.isVisible = false
            show()
            val newStatus = withContext(Dispatchers.IO) { FirewallEngine.status(context) }
            changer.status = newStatus
            // It should be on and is not (Android ended it, or the phone was restarted without us).
            if (state.enabled && !newStatus.isActive) changer.apply()
            show()
            traffic = withContext(Dispatchers.IO) {
                runCatching { NetworkTraffic.load(context, TrafficHistory.DAY_MS).window.traffic }.getOrDefault(emptyMap())
            }
            show()
        }
    }

    private fun show() {
        val isOn = state.enabled
        binding.switchMaster.isChecked = isOn
        binding.switchAllowlist.isChecked = state.mode == FirewallMode.ALLOWLIST
        binding.tvMasterTitle.setText(if (isOn) R.string.om_fw_on else R.string.om_fw_off)
        val chosen = state.chosenUids(selfUid).size
        binding.tvMasterStatus.text = when {
            changer.isApplying -> getString(R.string.om_fw_applying)
            !isOn -> getString(R.string.om_fw_status_off)
            state.mode == FirewallMode.DENYLIST -> getString(R.string.om_fw_status_deny, chosen)
            else -> getString(R.string.om_fw_status_allow, chosen)
        }
        showBackend(isOn)

        val rows = apps.map { app ->
            Row(
                app, state.isAllowed(app.uid, NetworkKind.WIFI, selfUid), state.isAllowed(app.uid, NetworkKind.MOBILE, selfUid),
                state.isProtected(app.uid, selfUid), traffic[app.uid]
            )
        }
        val labels = Filter.entries.map { "${getString(filterName(it))} (${rows.count { row -> matches(row, it) }})" }
        FirewallUi.showChips(binding.chips, palette, labels, filter.ordinal) {
            filter = Filter.entries[it]
            show()
            binding.recyclerView.scrollToPosition(0)
        }
        val text = query.trim()
        val shown = rows.filter { row ->
            matches(row, filter) && (text.isEmpty() || row.app.label.contains(text, true) || row.app.packageName.contains(text, true))
        }
        adapter.submitList(shown)
        binding.tvEmptyState.setText(R.string.om_fw_empty)
        binding.tvEmptyState.isVisible = shown.isEmpty() && !binding.progressBar.isVisible
    }

    private fun showBackend(isOn: Boolean) {
        val status = changer.status
        binding.tvBackend.isVisible = status != null
        if (status == null) return
        val name = if (status.backend == FirewallEngine.Backend.ROOT) getString(R.string.om_fw_backend_root) else "VPN"
        binding.tvBackend.text = if (status.hasKernelModule) "$name · GKI kmod" else name
        val color = if (isOn) palette.accentColor else palette.textSecondary
        binding.tvBackend.setTextColor(color)
        binding.tvBackend.background = FirewallUi.box(this, palette, ColorUtils.setAlphaComponent(color, 0x1F), 0, 0)
    }

    private fun filterName(filter: Filter): Int = when (filter) {
        Filter.ALL -> R.string.om_watch_all
        Filter.ALLOWED -> R.string.om_fw_filter_allowed
        Filter.BLOCKED -> R.string.om_fw_filter_blocked
        Filter.SYSTEM -> R.string.running_apps_tab_system
    }

    private fun matches(row: Row, filter: Filter): Boolean = when (filter) {
        Filter.ALL -> true
        // One of the two is enough to have network.
        Filter.ALLOWED -> row.hasWifi || row.hasMobile
        Filter.BLOCKED -> !row.hasWifi && !row.hasMobile
        Filter.SYSTEM -> row.app.isSystem
    }

    // endregion

    // region Changes

    private fun setAllowlist(isAllowlist: Boolean) =
        changer.change { it.copy(mode = if (isAllowlist) FirewallMode.ALLOWLIST else FirewallMode.DENYLIST) }

    private fun confirmForAll(title: Int, kinds: List<NetworkKind>, isAllowed: Boolean) {
        val chosen = adapter.currentList.filter { !it.isProtected }.associate { it.app.uid to it.app.packageName }
        MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setMessage(getString(R.string.om_fw_bulk_confirm, chosen.size))
            .setPositiveButton(android.R.string.ok) { _, _ -> changer.change { it.withAllowed(chosen, kinds, isAllowed) } }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
            .bindToLifecycle(this)
            .show()
    }

    private fun setEssential(isAlwaysAllowed: Boolean) {
        if (isAlwaysAllowed) {
            changer.change { it.copy(allowEssentialSystem = true) }
            return
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.om_fw_essential)
            .setMessage(R.string.om_fw_essential_warning)
            .setPositiveButton(android.R.string.ok) { _, _ -> changer.change { it.copy(allowEssentialSystem = false) } }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
            .bindToLifecycle(this)
            .show()
    }

    private fun killBlocked() {
        val uids = apps.map { it.uid }.filter { uid -> NetworkKind.entries.any { !state.isAllowed(uid, it, selfUid) } }
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { FirewallEngine.kill(applicationContext, uids) }
            toast(killMessage(result))
        }
    }

    private fun killMessage(result: FirewallEngine.KillResult): String = when {
        !result.isDone -> getString(R.string.om_fw_kill_failed)
        result.killed == 0 -> getString(R.string.om_fw_kill_none)
        else -> getString(R.string.om_fw_kill_done, result.killed)
    }

    // endregion

    // region Menu

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.menu_firewall, menu)
        (menu.findItem(R.id.action_search).actionView as? SearchView)?.apply {
            queryHint = getString(R.string.search)
            setOnQueryTextListener(object : SearchView.OnQueryTextListener {
                override fun onQueryTextSubmit(text: String?): Boolean = onQueryTextChange(text)

                override fun onQueryTextChange(text: String?): Boolean {
                    this@FirewallActivity.query = text.orEmpty()
                    show()
                    return true
                }
            })
        }
        FirewallUi.tintMenu(menu, palette)
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        menu.findItem(R.id.action_essential).isChecked = state.allowEssentialSystem
        menu.findItem(R.id.action_kill_on_block).isChecked = state.killOnBlock
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.action_refresh -> {
                FirewallEngine.retryRoot()
                FirewallApps.forget()
                load(false)
            }
            R.id.action_connections -> NetworkConnectionsActivity.open(this)
            R.id.action_blocklists -> startActivity(Intent(this, FirewallBlocklistsActivity::class.java))
            R.id.action_block_wifi -> confirmForAll(R.string.om_fw_block_wifi_all, listOf(NetworkKind.WIFI), false)
            R.id.action_block_mobile -> confirmForAll(R.string.om_fw_block_mobile_all, listOf(NetworkKind.MOBILE), false)
            R.id.action_allow_all -> confirmForAll(R.string.om_fw_allow_all, NetworkKind.entries, true)
            R.id.action_kill_blocked -> killBlocked()
            R.id.action_essential -> setEssential(!item.isChecked)
            R.id.action_kill_on_block -> changer.change { it.copy(killOnBlock = !it.killOnBlock) }
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    // endregion

    private inner class AppAdapter : ListAdapter<Row, AppHolder>(DIFF) {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): AppHolder {
            val item = ItemFirewallAppBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            item.tvLabel.setTextColor(palette.textPrimary)
            item.tvStatus.setTextColor(palette.textSecondary)
            return AppHolder(item)
        }

        override fun onBindViewHolder(holder: AppHolder, position: Int) {
            val row = getItem(position)
            val item = holder.item
            holder.iconJob?.cancel()
            holder.iconJob = FirewallUi.showIcon(lifecycleScope, item.ivIcon, row.app)
            item.tvLabel.text = if (row.app.packageCount > 1) "${row.app.label} (+${row.app.packageCount - 1})" else row.app.label
            item.tvStatus.text = statusOf(row)
            showToggle(item.btnWifi, row, NetworkKind.WIFI, row.hasWifi)
            showToggle(item.btnMobile, row, NetworkKind.MOBILE, row.hasMobile)
        }

        override fun onViewRecycled(holder: AppHolder) {
            holder.iconJob?.cancel()
            holder.iconJob = null
        }
    }

    private class AppHolder(val item: ItemFirewallAppBinding) : RecyclerView.ViewHolder(item.root) {
        var iconJob: Job? = null
    }

    private fun statusOf(row: Row): String {
        val allowed = getString(
            if (row.isProtected) R.string.om_fw_state_protected else FirewallUi.stateName(row.hasWifi, row.hasMobile)
        )
        val traffic = row.traffic ?: return allowed
        return "$allowed · ${formatBinaryFileSize(traffic.tx)} ↑ / ${formatBinaryFileSize(traffic.rx)} ↓"
    }

    private fun showToggle(button: ImageButton, row: Row, kind: NetworkKind, isAllowed: Boolean) {
        FirewallUi.showToggle(button, palette, kind, isAllowed, row.isProtected, row.app.label)
        button.setOnClickListener { changer.toggle(row.app.uid, row.app.packageName, kind) }
    }

    /**
     * Debug builds: the checks of the emulator choose the rules without touching the screen, and
     * run the script for the phones with root, which there is not in the emulator for an app.
     */
    private fun demo() {
        if (!BuildConfig.DEBUG) return
        val packages = intent.getStringExtra("DEMO_FW_BLOCK")?.split(',')?.filter { it.isNotBlank() } ?: return
        val uids = FirewallApps.load(applicationContext).uidOfPackage
        val chosen = packages.mapNotNull { name -> uids[name]?.let { it to name } }.toMap()
        val new = FirewallEngine.update(applicationContext) {
            FirewallState(enabled = intent.getBooleanExtra("DEMO_FW_ENABLED", false)).withAllowed(chosen, NetworkKind.entries, false)
        }
        File(filesDir, "om_fw_demo.sh").writeText(FirewallScripts.apply(FirewallPolicy.of(new, selfUid)))
        File(filesDir, "om_fw_demo_clear.sh").writeText(FirewallScripts.clear())
        if (!new.enabled) FirewallEngine.applySoon(applicationContext) {}
        Log.d(TAG, "demo rules=${new.rules.keys} enabled=${new.enabled}")
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    companion object {
        private const val TAG = "OMFirewall"
        private const val STATE_FILTER = "filter"

        // The apps of the person first: Android brings hundreds.
        private val ORDER = compareBy<NetworkApp> { it.isSystem }
            .thenBy(String.CASE_INSENSITIVE_ORDER) { it.label }.thenBy { it.uid }

        private val DIFF = object : DiffUtil.ItemCallback<Row>() {
            override fun areItemsTheSame(oldItem: Row, newItem: Row) = oldItem.app.uid == newItem.app.uid

            override fun areContentsTheSame(oldItem: Row, newItem: Row) = oldItem == newItem

            // The same view: the icon does not blink when only the rule changes.
            override fun getChangePayload(oldItem: Row, newItem: Row): Any = Unit
        }
    }
}
