/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager.firewall

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Bundle
import android.os.Process
import android.text.format.DateUtils
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.app.clipboardManager
import me.zhanghai.android.files.databinding.ActivityConnectionDetailBinding
import me.zhanghai.android.files.databinding.ItemConnectionFieldBinding
import me.zhanghai.android.files.file.formatBinaryFileSize
import me.zhanghai.android.files.linux.OmToolUi
import me.zhanghai.android.files.theme.custom.OpenManagerPalette
import me.zhanghai.android.files.ui.applyEdgeToEdgeInsets
import me.zhanghai.android.files.util.copyText
import me.zhanghai.android.files.util.createViewIntent
import me.zhanghai.android.files.util.startActivitySafe
import java.text.DateFormat
import java.util.Date

/**
 * All about one connection. What the phone knows is shown at once; nobody out of it is asked until the
 * person does it, with the button here or with the eye of the row that opened it.
 */
class ConnectionDetailActivity : AppActivity() {
    private data class Field(val label: String, val value: String, val isBad: Boolean = false)

    private lateinit var binding: ActivityConnectionDetailBinding
    private lateinit var palette: OpenManagerPalette
    private val selfUid = Process.myUid()
    private val changer = FirewallChanger(this) { showRule() }

    private lateinit var info: ConnectionInfo
    private var appName = ""
    private var appPackage = ""

    /** The one of its address, if the app did not say it. */
    private var name: String? = null

    /** The lists of the phone that have it. Null: not known yet. */
    private var blocklists: List<String>? = null
    private var details = emptyList<Field>()
    private var report: IpIntelReport? = null
    private var intel = emptyList<Field>()
    private var intelJob: Job? = null
    private var hasInspected = false
    private var trackers: TrackerPanel? = null

    /** Without the path, and empty if it is only an address. */
    private val domain: String
        get() = BlocklistStore.domain(info.host.ifEmpty { name.orEmpty() }.substringBefore('/')).orEmpty()

    private val isLocal: Boolean
        get() = IpCountryLookup.get(this).countryOf(info.address) == IpCountryLookup.LAN

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        theme.applyStyle(R.style.ThemeOverlay_OmCompactBar, true)
        palette = OpenManagerPalette.from(this)
        binding = ActivityConnectionDetailBinding.inflate(layoutInflater)
        setContentView(binding.root)
        readIntent()

        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.appBarLayout.applyEdgeToEdgeInsets(applyTop = true, applyHorizontal = true)
        binding.scrollView.applyEdgeToEdgeInsets(applyBottom = true, applyHorizontal = true)
        applyPalette()

        binding.btnWifi.setOnClickListener { changer.toggleAndOffer(info.uid, appPackage, NetworkKind.WIFI) }
        binding.btnMobile.setOnClickListener { changer.toggleAndOffer(info.uid, appPackage, NetworkKind.MOBILE) }
        binding.btnCopyAll.setOnClickListener { clipboardManager.copyText(text(), this) }
        // Once there is an answer, the button is to ask again.
        binding.btnInspect.setOnClickListener { inspect(report?.fetchedAt?.let { it > 0 } == true) }
        showHeader()
        showRule()
        showTrackers()
        name = IpHostResolver.instance.hostOf(info.address)
        showDetails()
        showIntel()
        if (info.host.isEmpty()) requestNames(this, listOf(info.address))

        lifecycleScope.launch { load() }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                IpHostResolver.instance.version.collect {
                    val new = IpHostResolver.instance.hostOf(info.address)
                    if (new == name) return@collect
                    name = new
                    checkBlocklists()
                    showDetails()
                    showLinks()
                }
            }
        }
        // An answer that was already asked for comes again from the cache.
        val mustInspect = savedInstanceState?.getBoolean(STATE_INSPECTED) ?: intent.getBooleanExtra(EXTRA_AUTO_INSPECT, false)
        if (mustInspect) inspect(false)
    }

    override fun onResume() {
        super.onResume()
        // Offline mode may have been changed meanwhile.
        if (intelJob?.isActive != true) showIntel()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_INSPECTED, hasInspected)
    }

    private fun readIntent() {
        fun text(name: String) = intent.getStringExtra(name).orEmpty()
        info = ConnectionInfo(
            uid = intent.getIntExtra(EXTRA_UID, FirewallEvent.NO_UID),
            proto = text(EXTRA_PROTO),
            remote = text(EXTRA_REMOTE),
            status = ConnectionStatus.entries.firstOrNull { it.name == text(EXTRA_STATUS) } ?: ConnectionStatus.CLOSED,
            localPort = intent.getIntExtra(EXTRA_LOCAL_PORT, 0),
            host = text(EXTRA_HOST),
            state = text(EXTRA_STATE),
            iface = text(EXTRA_IFACE),
            proc = text(EXTRA_PROC),
            exe = text(EXTRA_EXE),
            time = intent.getLongExtra(EXTRA_TIME, 0),
            bytes = intent.getLongExtra(EXTRA_BYTES, 0)
        )
        appName = text(EXTRA_APP_NAME)
        appPackage = text(EXTRA_PACKAGE)
    }

    private fun applyPalette() {
        FirewallUi.applyBars(this, palette, binding.rootLayout, binding.appBarLayout, binding.toolbar)
        binding.headerDivider.setBackgroundColor(palette.dividerLineColor)
        for (card in listOf(binding.cardHeader, binding.cardDetails, binding.cardIntel, binding.cardTrackers)) {
            card.background =
                FirewallUi.box(this, palette, palette.cardBg, palette.dividerLineColor, FirewallUi.dp(this, 1).coerceAtLeast(1))
        }
        for (title in listOf(binding.tvDetailsTitle, binding.tvIntelTitle, binding.tvTrackersTitle)) {
            title.setTextColor(palette.accentColor)
        }
        binding.tvLabel.setTextColor(palette.textPrimary)
        binding.tvPackage.setTextColor(palette.textSecondary)
        binding.tvIntelNotice.setTextColor(palette.textSecondary)
        binding.pbIntel.indeterminateTintList = ColorStateList.valueOf(palette.accentColor)
        FirewallUi.showButton(binding.btnCopyAll, palette, R.drawable.copy_icon_white_24dp)
        FirewallUi.showButton(binding.btnInspect, palette, R.drawable.visibility_icon_white_24dp, isMain = true)
    }

    private suspend fun load() {
        val context = applicationContext
        val app = withContext(Dispatchers.IO) { runCatching { FirewallApps.load(context).byUid[info.uid] }.getOrNull() }
        showConnectionIcon(lifecycleScope, binding.ivIcon, info, app)
        checkBlocklists()
        changer.state = withContext(Dispatchers.IO) { FirewallEngine.state(context) }
        showRule()
    }

    private suspend fun checkBlocklists() {
        val context = applicationContext
        val (address, host) = info.address to domain
        blocklists = withContext(Dispatchers.IO) {
            runCatching { (BlocklistManager.matchDomain(context, host) + BlocklistManager.matchIp(context, address)).distinct() }.getOrNull()
        }
        showDetails()
    }

    // region The app

    private fun showHeader() {
        val elf = info.elfLabel
        showConnectionIcon(lifecycleScope, binding.ivIcon, info, null)
        binding.tvLabel.text = elf ?: appName
        val user = if (info.uid < 0) null else "UID ${info.uid} · ${NetworkStatsAggregator.uidName(info.uid)}"
        binding.tvPackage.text = (if (elf == null) listOf(appPackage, user) else listOf(info.exe, appName, user))
            .filterNot { it.isNullOrEmpty() }.distinct().joinToString("\n")
        FirewallUi.showPill(
            binding.tvState, palette, getString(if (info.isBlocked) R.string.om_fw_state_blocked else R.string.om_fw_state_allowed),
            if (info.isBlocked) FirewallUi.blockedColor(palette) else FirewallUi.allowedColor(palette)
        )
    }

    /** What the firewall does with its app from now on, that may not be what it did with this connection. */
    private fun showRule() {
        val state = changer.state
        val isKnown = info.uid >= 0
        binding.btnWifi.isVisible = isKnown
        binding.btnMobile.isVisible = isKnown
        val isProtected = state.isProtected(info.uid, selfUid)
        for ((button, kind) in listOf(binding.btnWifi to NetworkKind.WIFI, binding.btnMobile to NetworkKind.MOBILE)) {
            FirewallUi.showToggle(button, palette, kind, state.isAllowed(info.uid, kind, selfUid), isProtected, appName)
        }
    }

    private fun showTrackers() {
        val isApp = appPackage.isNotEmpty() && info.elfLabel == null
        binding.cardTrackers.isVisible = isApp
        if (!isApp) return
        trackers = TrackerPanel(this, palette, appPackage).also {
            binding.cardTrackers.addView(it.view)
            it.start(false)
        }
    }

    // endregion

    // region What the phone knows

    private fun showDetails() {
        val fields = ArrayList<Field>()
        fun add(label: Int, value: String?, isBad: Boolean = false) {
            if (!value.isNullOrEmpty()) fields += Field(getString(label), value, isBad)
        }
        val url = info.url(name)
        if (url != info.endpoint) add(R.string.om_net_label_url, url)
        when {
            info.isQuestion -> add(R.string.om_net_label_question, info.host)
            info.host.isNotEmpty() -> add(R.string.om_net_label_domain, info.host.substringBefore('/'))
            else -> add(R.string.om_net_label_host, name)
        }
        add(R.string.om_net_label_remote, info.endpoint)
        if (info.localPort != 0) add(R.string.om_net_label_local_port, info.localPort.toString())
        add(R.string.om_net_label_protocol, listOf(info.protocol, info.proto.uppercase()).distinct().joinToString(" · "))
        add(
            R.string.om_net_label_state,
            listOf(getString(info.status.label()), info.state).filter { it.isNotEmpty() }.joinToString(" · "), info.isBlocked
        )
        add(R.string.om_net_label_iface, info.iface)
        add(R.string.om_net_label_process, listOf(info.proc, info.exe).filter { it.isNotEmpty() }.distinct().joinToString("\n"))
        val country = IpCountryLookup.get(this).countryOf(info.address)
        add(
            R.string.om_net_label_country,
            "${IpCountryLookup.flag(country)} ${placeName(country) ?: getString(R.string.om_net_unknown_country)}"
        )
        if (info.time > 0) {
            add(R.string.om_net_label_time, DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.MEDIUM).format(Date(info.time)))
        }
        if (info.bytes > 0) add(R.string.om_net_label_bytes, formatBinaryFileSize(info.bytes))
        blocklists?.let {
            add(R.string.om_net_label_lists, it.joinToString(", ").ifEmpty { getString(R.string.om_net_lists_none) }, it.isNotEmpty())
        }
        // Drawn again, what the person was selecting would be lost.
        if (fields == details) return
        details = fields
        showFields(binding.details, fields)
    }

    private fun showFields(container: LinearLayout, fields: List<Field>) {
        container.removeAllViews()
        for (field in fields) {
            val item = ItemConnectionFieldBinding.inflate(layoutInflater, container, true)
            item.tvLabel.text = field.label
            item.tvLabel.setTextColor(palette.textSecondary)
            item.tvValue.text = field.value
            item.tvValue.setTextColor(if (field.isBad) FirewallUi.blockedColor(palette) else palette.textPrimary)
            item.btnCopy.imageTintList = ColorStateList.valueOf(palette.textSecondary)
            item.btnCopy.setOnClickListener { clipboardManager.copyText(field.value, this) }
        }
    }

    // endregion

    // region What others know

    /** The only thing here that asks somebody out of the phone. */
    private fun inspect(mustRefresh: Boolean) {
        if (intelJob?.isActive == true) return
        hasInspected = true
        intelJob = lifecycleScope.launch {
            binding.pbIntel.isVisible = true
            binding.btnInspect.isVisible = false
            report = NetworkIntelClient.lookupIp(applicationContext, info.address, domain, mustRefresh)
            binding.pbIntel.isVisible = false
            showIntel()
        }
    }

    private fun showIntel() {
        val report = report
        val isOffline = NetworkIntelClient.isOfflineMode(this)
        binding.tvIntelNotice.text = when {
            isLocal -> getString(R.string.om_net_intel_local)
            isOffline -> getString(R.string.om_net_intel_offline)
            report?.error != null -> getString(R.string.om_net_intel_failed, report.error)
            else -> getString(R.string.om_net_intel_hint)
        }
        binding.tvIntelNotice.isVisible = isLocal || isOffline || report == null || report.error != null
        // Offline there may still be an answer of the same day.
        binding.btnInspect.isVisible = !isLocal && !(isOffline && report != null)
        binding.btnInspect.setText(if (report != null && report.fetchedAt > 0) R.string.refresh else R.string.om_net_inspect)
        val isCached = report != null && report.fromCache && report.fetchedAt > 0
        binding.tvCache.isVisible = isCached
        if (isCached) {
            val flags = DateUtils.FORMAT_SHOW_TIME or if (DateUtils.isToday(report!!.fetchedAt)) 0 else DateUtils.FORMAT_SHOW_DATE
            val time = DateUtils.formatDateTime(this, report.fetchedAt, flags or DateUtils.FORMAT_ABBREV_ALL)
            FirewallUi.showPill(binding.tvCache, palette, getString(R.string.om_net_intel_cached, time), palette.accentColor)
        }
        val fields = if (report == null) emptyList() else fieldsOf(report)
        if (fields != intel) {
            intel = fields
            showFields(binding.intel, fields)
        }
        showLinks()
    }

    private fun fieldsOf(report: IpIntelReport): List<Field> {
        val fields = ArrayList<Field>()
        fun add(label: String, value: String, isBad: Boolean = false) {
            if (value.isNotEmpty()) fields += Field(label, value, isBad)
        }
        fun add(label: Int, value: String, isBad: Boolean = false) {
            add(getString(label), value, isBad)
        }
        fun join(vararg parts: String?) = parts.filterNot { it.isNullOrEmpty() }.distinct().joinToString(" · ")
        add(R.string.om_net_label_reputation, join(report.reputationScore?.let { "$it/100" }, report.rating))
        add(R.string.om_net_label_summary, report.summary)
        add(R.string.om_net_label_ip_type, if (isLocal) "" else typeOf(report))
        add(R.string.om_net_label_threat, report.threat)
        if (report.isBlacklistKnown) {
            val lists = report.blacklistSources.joinToString(", ")
            if (report.isBlacklisted) add(R.string.om_net_label_dnsbl, join(getString(R.string.om_net_dnsbl_listed), lists), true)
            else add(R.string.om_net_label_dnsbl, getString(R.string.om_net_dnsbl_clean))
        }
        add("ASN", report.asn)
        add(R.string.om_net_label_isp, report.isp)
        if (report.org != report.isp) add(R.string.om_net_label_org, report.org)
        val country = report.country.let { if (it.length == 2) IpCountryLookup.name(it.uppercase()) else it }
        add(R.string.om_net_label_location, listOf(report.city, country).filter { it.isNotEmpty() }.joinToString(", "))
        add(R.string.om_net_label_owner, report.rdapOwner)
        add(R.string.om_net_label_network, report.cidr)
        add(R.string.om_net_label_registrar, report.rdapRegistrar)
        add(R.string.om_net_label_dates, report.rdapDates)
        add(R.string.om_net_label_rdns, report.reverseDns)
        return fields
    }

    /** In the language of the phone when it is one of those that are known. */
    private fun typeOf(report: IpIntelReport): String {
        val types = LinkedHashSet<String>()
        when (report.ipType.orEmpty().lowercase().filter { it.isLetter() }) {
            "" -> Unit
            "residential" -> types += getString(R.string.om_net_type_residential)
            "mobile", "cellular" -> types += getString(R.string.om_net_type_mobile)
            "hosting", "datacenter", "datacentre" -> types += getString(R.string.om_net_type_datacenter)
            "vpn" -> types += "VPN"
            "proxy" -> types += "Proxy"
            "tor", "torexit", "torexitnode" -> types += "Tor"
            else -> types += report.ipTypeLabel.ifEmpty { report.ipType.orEmpty() }
        }
        if (report.isMobile) types += getString(R.string.om_net_type_mobile)
        if (report.isHosting) types += getString(R.string.om_net_type_datacenter)
        if (report.isVpn) types += "VPN"
        if (report.isProxy) types += "Proxy"
        if (report.isTor) types += "Tor"
        return types.joinToString(" · ")
    }

    /** They open in the browser of the person, who sees where they go. */
    private fun showLinks() {
        val links = ArrayList<Pair<String, String>>()
        if (!isLocal) {
            links += "bgp.he.net" to NetworkIntelClient.bgpHeUrl(info.address)
            report?.asn?.ifEmpty { null }?.let { links += "PeeringDB" to NetworkIntelClient.peeringDbSearchUrl(it) }
            domain.ifEmpty { null }?.let { links += "bgp.tools" to NetworkIntelClient.bgpToolsDnsUrl(it) }
        }
        binding.links.removeAllViews()
        for ((label, url) in links) {
            val pill = OmToolUi.pill(this, palette, label, false) { startActivitySafe(Uri.parse(url).createViewIntent()) }
            val size = ViewGroup.LayoutParams.WRAP_CONTENT
            binding.links.addView(pill, LinearLayout.LayoutParams(size, size).apply { marginEnd = FirewallUi.dp(this@ConnectionDetailActivity, 8) })
        }
    }

    // endregion

    private fun text(): String {
        fun lines(fields: List<Field>) = fields.joinToString("\n") { "${it.label}: ${it.value}" }
        return listOf("${binding.tvLabel.text}\n${binding.tvPackage.text}", lines(details), lines(intel), trackers?.text.orEmpty())
            .filter { it.isNotEmpty() }.joinToString("\n\n")
    }

    companion object {
        private const val STATE_INSPECTED = "inspected"
        private const val EXTRA_UID = "uid"
        private const val EXTRA_APP_NAME = "app_name"
        private const val EXTRA_PACKAGE = "package"
        private const val EXTRA_PROC = "proc"
        private const val EXTRA_EXE = "exe"
        private const val EXTRA_REMOTE = "remote"
        private const val EXTRA_LOCAL_PORT = "local_port"
        private const val EXTRA_PROTO = "proto"
        private const val EXTRA_STATUS = "status"
        private const val EXTRA_STATE = "state"
        private const val EXTRA_IFACE = "iface"
        private const val EXTRA_HOST = "host"
        private const val EXTRA_TIME = "time"
        private const val EXTRA_BYTES = "bytes"
        private const val EXTRA_AUTO_INSPECT = "auto_inspect"

        /** [appName]: the one of its app, also if a program of it did it. [autoInspect]: the person touched the eye. */
        internal fun open(context: Context, row: ConnectionRow, appName: String, app: NetworkApp?, autoInspect: Boolean) {
            val info = row.info
            context.startActivity(
                Intent(context, ConnectionDetailActivity::class.java)
                    .putExtra(EXTRA_UID, info.uid)
                    .putExtra(EXTRA_APP_NAME, appName)
                    .putExtra(EXTRA_PACKAGE, app?.packageName.orEmpty())
                    .putExtra(EXTRA_PROC, info.proc)
                    .putExtra(EXTRA_EXE, info.exe)
                    .putExtra(EXTRA_REMOTE, info.remote)
                    .putExtra(EXTRA_LOCAL_PORT, info.localPort)
                    .putExtra(EXTRA_PROTO, info.proto)
                    .putExtra(EXTRA_STATUS, info.status.name)
                    .putExtra(EXTRA_STATE, info.state)
                    .putExtra(EXTRA_IFACE, info.iface)
                    .putExtra(EXTRA_HOST, info.host)
                    .putExtra(EXTRA_TIME, info.time)
                    .putExtra(EXTRA_BYTES, info.bytes)
                    .putExtra(EXTRA_AUTO_INSPECT, autoInspect)
            )
        }
    }
}
