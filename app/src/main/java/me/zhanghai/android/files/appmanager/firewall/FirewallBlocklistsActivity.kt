/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager.firewall

import android.app.Application
import android.content.res.ColorStateList
import android.os.Bundle
import android.os.SystemClock
import android.text.InputType
import android.text.format.DateUtils
import android.util.Log
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.viewModels
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewModelScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.databinding.ActivityFirewallBlocklistsBinding
import me.zhanghai.android.files.databinding.ItemBlocklistBinding
import me.zhanghai.android.files.databinding.ItemNetworkSwitchBinding
import me.zhanghai.android.files.file.formatBinaryFileSize
import me.zhanghai.android.files.theme.custom.OpenManagerPalette
import me.zhanghai.android.files.ui.applyEdgeToEdgeInsets
import me.zhanghai.android.files.ui.bindToLifecycle
import java.text.NumberFormat

/** The downloads of [FirewallBlocklistsActivity], that go on when the phone is turned around. */
internal class BlocklistDownloads(application: Application) : AndroidViewModel(application) {
    /** [error]: null if it went well. */
    class Finished(val list: Blocklist, val error: String?)

    /** How many bytes came of each one that is being downloaded, or that waits for its turn. */
    val progress = MutableStateFlow<Map<String, Long>>(emptyMap())

    /** Each one is for only one that listens, and waits for it. */
    val finished = Channel<Finished>(Channel.UNLIMITED)
    private val turn = Mutex()

    fun start(lists: List<Blocklist>) {
        for (list in lists.filter { it.id !in progress.value }) {
            progress.update { it + (list.id to 0L) }
            viewModelScope.launch { turn.withLock { download(list) } }
        }
    }

    private suspend fun download(list: Blocklist) {
        var shownAt = 0L
        val error = try {
            BlocklistManager.download(getApplication<Application>(), list.id) { bytes ->
                val now = SystemClock.elapsedRealtime()
                if (now - shownAt >= SHOW_MS) {
                    shownAt = now
                    progress.update { it + (list.id to bytes) }
                }
            }
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("OMFirewall", "${list.id} was not downloaded", e)
            e.message ?: e.javaClass.simpleName
        }
        progress.update { it - list.id }
        finished.trySend(Finished(list, error))
    }

    private companion object {
        const val SHOW_MS = 200L
    }
}

/** The lists of what is better not to talk to, where they are used, and what of all this may use the network. */
class FirewallBlocklistsActivity : AppActivity() {
    private lateinit var binding: ActivityFirewallBlocklistsBinding
    private lateinit var palette: OpenManagerPalette
    private val downloads: BlocklistDownloads by viewModels()
    private val changer = FirewallChanger(this) { showPrivacy() }

    private val rows = HashMap<String, ItemBlocklistBinding>()
    private var statuses = emptyList<BlocklistStatus>()

    /** The kinds of lists that changed since they were last put where they work. */
    private val changedKinds = HashSet<BlocklistKind>()
    private var hasRoot = false
    private var isHostsOn = false
    private var isHostsBusy = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        theme.applyStyle(R.style.ThemeOverlay_OmCompactBar, true)
        palette = OpenManagerPalette.from(this)
        binding = ActivityFirewallBlocklistsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.appBarLayout.applyEdgeToEdgeInsets(applyTop = true, applyHorizontal = true)
        binding.scrollView.applyEdgeToEdgeInsets(applyBottom = true, applyHorizontal = true)
        applyPalette()

        BlocklistManager.CATALOG.forEach { addRow(it) }
        binding.btnUpdateAll.setOnClickListener { updateAll() }
        setUpSwitch(binding.rowHosts, R.string.om_bl_hosts_title) { setHosts(it) }
        setUpSwitch(binding.rowOffline, R.string.om_net_offline) {
            NetworkIntelClient.setOfflineMode(this, it)
            showLists()
        }
        binding.rowOffline.tvSummary.setText(R.string.om_net_offline_summary)
        setUpSwitch(binding.rowLog, R.string.om_net_log_background) { changer.setLogConnections(it) }
        binding.rowLog.tvSummary.setText(R.string.om_net_log_background_summary)
        setUpSwitch(binding.rowKey, R.string.om_bl_key_title) {}
        binding.rowKey.switchValue.isVisible = false
        binding.rowKey.root.setOnClickListener { askKey() }
        showHosts()

        lifecycleScope.launch {
            changer.state = withContext(Dispatchers.IO) { FirewallEngine.state(applicationContext) }
            showPrivacy()
            load()
            launch { downloads.progress.collect { showLists() } }
            launch { for (one in downloads.finished) onFinished(one) }
            // It may have to ask for root, and the lists do not wait for it.
            loadHosts()
        }
    }

    override fun onResume() {
        super.onResume()
        // Another screen may have changed it.
        showPrivacy()
    }

    private fun applyPalette() {
        FirewallUi.applyBars(this, palette, binding.rootLayout, binding.appBarLayout, binding.toolbar)
        binding.headerDivider.setBackgroundColor(palette.dividerLineColor)
        binding.pbDownloading.setIndicatorColor(palette.accentColor)
        binding.pbDownloading.trackColor = palette.dividerLineColor
        for (title in listOf(binding.tvAds, binding.tvMalware, binding.tvHosts, binding.tvPrivacy)) title.setTextColor(palette.accentColor)
        binding.tvIpHint.setTextColor(palette.textSecondary)
        for (card in listOf(binding.cardAds, binding.cardMalware, binding.cardHosts, binding.cardPrivacy)) {
            card.background =
                FirewallUi.box(this, palette, palette.cardBg, palette.dividerLineColor, FirewallUi.dp(this, 1).coerceAtLeast(1))
            card.clipToOutline = true
        }
        FirewallUi.showButton(binding.btnUpdateAll, palette, R.drawable.download_icon_white_24dp, isMain = true)
    }

    private fun setUpSwitch(row: ItemNetworkSwitchBinding, title: Int, onChange: (Boolean) -> Unit) {
        row.tvTitle.setText(title)
        row.tvTitle.setTextColor(palette.textPrimary)
        row.tvSummary.setTextColor(palette.textSecondary)
        FirewallUi.tintSwitch(row.switchValue, palette)
        row.switchValue.contentDescription = getString(title)
        // There are many with the same id, and Android would give the state of one of them to all.
        row.switchValue.isSaveEnabled = false
        row.switchValue.setOnClickListener { onChange(row.switchValue.isChecked) }
        row.root.setOnClickListener { row.switchValue.performClick() }
    }

    // region The lists

    private fun addRow(list: Blocklist) {
        val card = if (list.category == BlocklistCategory.ADS_TRACKERS) binding.cardAds else binding.cardMalware
        val row = ItemBlocklistBinding.inflate(layoutInflater, card, true)
        rows[list.id] = row
        row.tvName.text = list.name
        row.tvName.setTextColor(palette.textPrimary)
        row.tvDescription.setTextColor(palette.textSecondary)
        val description = DESCRIPTIONS[list.id]
        row.tvDescription.isVisible = description != null
        if (description != null) row.tvDescription.setText(description)
        row.tvStatus.setTextColor(palette.textSecondary)
        FirewallUi.showPill(
            row.tvKind, palette, if (list.kind == BlocklistKind.IP) "IP/CIDR" else getString(R.string.om_bl_kind_domains), palette.accentColor
        )
        FirewallUi.tintSwitch(row.switchEnabled, palette)
        row.switchEnabled.isSaveEnabled = false
        row.switchEnabled.contentDescription = list.name
        row.switchEnabled.setOnClickListener { setEnabled(list, row.switchEnabled.isChecked) }
        row.root.setOnClickListener { row.switchEnabled.performClick() }
        row.btnDownload.imageTintList = ColorStateList.valueOf(palette.iconTint)
        row.btnDownload.setOnClickListener { download(listOf(list)) }
    }

    private suspend fun load() {
        statuses = withContext(Dispatchers.IO) { BlocklistManager.statuses(applicationContext) }
        showLists()
    }

    private fun showLists() {
        val progress = downloads.progress.value
        val isOffline = NetworkIntelClient.isOfflineMode(this)
        binding.pbDownloading.isInvisible = progress.isEmpty()
        binding.btnUpdateAll.alpha = if (isOffline) DISABLED_ALPHA else 1f
        for (status in statuses) {
            val row = rows[status.list.id] ?: continue
            val bytes = progress[status.list.id]
            row.switchEnabled.isChecked = status.isEnabled
            row.btnDownload.isEnabled = bytes == null
            row.btnDownload.alpha = if (isOffline || bytes != null) DISABLED_ALPHA else 1f
            row.tvStatus.text = if (bytes != null) getString(R.string.om_bl_downloading, formatBinaryFileSize(bytes)) else metaText(status.meta)
        }
    }

    private fun metaText(meta: BlocklistMeta?): String {
        if (meta == null) return getString(R.string.om_bl_not_downloaded)
        val flags = DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_ALL
        val date = DateUtils.formatDateTime(this, meta.updatedAt, flags)
        return getString(R.string.om_bl_entries, NumberFormat.getIntegerInstance().format(meta.entryCount), date)
    }

    private fun updateAll() {
        val enabled = statuses.filter { it.isEnabled }.map { it.list }
        if (enabled.isEmpty()) toast(getString(R.string.om_bl_none_enabled)) else download(enabled)
    }

    private fun download(lists: List<Blocklist>) {
        if (NetworkIntelClient.isOfflineMode(this)) toast(getString(R.string.om_net_intel_offline)) else downloads.start(lists)
    }

    /** One that is not in the phone would do nothing, so to choose it also downloads it. */
    private fun setEnabled(list: Blocklist, isEnabled: Boolean) {
        lifecycleScope.launch {
            val error = withContext(Dispatchers.IO) {
                runCatching { BlocklistManager.setEnabled(applicationContext, list.id, isEnabled) }.exceptionOrNull()
            }
            load()
            if (error != null) {
                toast(getString(R.string.om_fw_save_failed))
                return@launch
            }
            if (statuses.any { it.list.id == list.id && it.isDownloaded }) {
                changedKinds += list.kind
                useChanged()
            } else if (isEnabled) {
                download(listOf(list))
            }
        }
    }

    private suspend fun onFinished(one: BlocklistDownloads.Finished) {
        load()
        if (one.error != null) toast(getString(R.string.om_bl_failed, one.list.name, one.error))
        else if (statuses.any { it.list.id == one.list.id && it.isEnabled }) changedKinds += one.list.kind
        // With several of them, once at the end.
        if (downloads.progress.value.isEmpty()) useChanged()
    }

    /** Puts the changes in the firewall, and in /etc/hosts if the lists are there. */
    private suspend fun useChanged() {
        val kinds = changedKinds.toSet()
        changedKinds.clear()
        // Off, the firewall reads them when it is turned on.
        if (BlocklistKind.IP in kinds && changer.state.enabled) changer.apply()
        if (BlocklistKind.DOMAIN in kinds && isHostsOn && !isHostsBusy) changeHosts(true, isSilent = true)
    }

    // endregion

    // region /etc/hosts

    private suspend fun loadHosts() {
        val (isRoot, isOn) = withContext(Dispatchers.IO) { FirewallEngine.hasRoot().let { it to (it && BlocklistManager.isHostsActive()) } }
        hasRoot = isRoot
        isHostsOn = isOn
        isHostsBusy = false
        showHosts()
    }

    private fun showHosts() {
        val row = binding.rowHosts
        val isUsable = hasRoot && !isHostsBusy
        row.switchValue.isChecked = isHostsOn
        row.switchValue.isEnabled = isUsable
        row.root.isEnabled = isUsable
        row.root.alpha = if (hasRoot) 1f else DISABLED_ALPHA
        val summary = getString(R.string.om_bl_hosts_summary)
        row.tvSummary.text = if (hasRoot || isHostsBusy) summary else "$summary\n${getString(R.string.om_bl_hosts_root)}"
    }

    private fun setHosts(isOn: Boolean) {
        if (isHostsBusy) return
        lifecycleScope.launch { changeHosts(isOn, isSilent = false) }
    }

    private suspend fun changeHosts(isOn: Boolean, isSilent: Boolean) {
        val context = applicationContext
        isHostsBusy = true
        showHosts()
        val result = withContext(Dispatchers.IO) {
            if (isOn) BlocklistManager.applyHosts(context) else BlocklistManager.HostsResult(BlocklistManager.removeHosts())
        }
        val message = when {
            !result.isDone -> getString(R.string.om_bl_hosts_failed)
            !isOn -> null
            result.entries == 0 -> getString(R.string.om_bl_hosts_empty)
            result.isTruncated -> getString(R.string.om_bl_hosts_truncated, result.entries)
            else -> getString(R.string.om_bl_hosts_done, result.entries)
        }
        if (message != null && (!isSilent || !result.isDone)) toast(message)
        // What the phone says, and not what was asked for.
        loadHosts()
    }

    // endregion

    // region Privacy

    private fun showPrivacy() {
        binding.rowOffline.switchValue.isChecked = NetworkIntelClient.isOfflineMode(this)
        binding.rowLog.switchValue.isChecked = changer.state.logConnections
        binding.rowKey.tvSummary.setText(
            if (NetworkIntelClient.ipApiIsKey(this) == null) R.string.om_bl_key_none else R.string.om_bl_key_set
        )
    }

    private fun askKey() {
        val input = EditText(this).apply {
            setText(NetworkIntelClient.ipApiIsKey(this@FirewallBlocklistsActivity))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setSingleLine(true)
            setTextColor(palette.textPrimary)
        }
        val side = FirewallUi.dp(this, 20)
        val body = FrameLayout(this).apply {
            setPadding(side, FirewallUi.dp(context, 8), side, 0)
            addView(input)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.om_bl_key_title)
            .setView(body)
            .setPositiveButton(R.string.save) { _, _ ->
                if (!NetworkIntelClient.setIpApiIsKey(this, input.text.toString())) toast(getString(R.string.om_bl_key_invalid))
                showPrivacy()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create().bindToLifecycle(this).show()
    }

    // endregion

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    companion object {
        private const val DISABLED_ALPHA = 0.5f

        private val DESCRIPTIONS = mapOf(
            "hagezi_multi" to R.string.om_bl_desc_hagezi_multi,
            "hagezi_pro" to R.string.om_bl_desc_hagezi_pro,
            "stevenblack" to R.string.om_bl_desc_stevenblack,
            "oisd_big" to R.string.om_bl_desc_oisd_big,
            "hagezi_tif" to R.string.om_bl_desc_hagezi_tif,
            "bitwire_outbound" to R.string.om_bl_desc_bitwire,
            "firehol_l1" to R.string.om_bl_desc_firehol
        )
    }
}
