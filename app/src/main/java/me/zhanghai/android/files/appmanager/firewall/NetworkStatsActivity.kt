/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager.firewall

import android.content.Intent
import android.content.res.ColorStateList
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.text.format.DateUtils
import android.view.Gravity
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.Toast
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.topjohnwu.superuser.Shell
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.BuildConfig
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.app.clipboardManager
import me.zhanghai.android.files.appmanager.running.RunningAppsLoader
import me.zhanghai.android.files.databinding.ActivityNetworkStatsBinding
import me.zhanghai.android.files.databinding.ItemNetworkRowBinding
import me.zhanghai.android.files.file.formatBinaryFileSize
import me.zhanghai.android.files.theme.custom.OpenManagerPalette
import me.zhanghai.android.files.ui.ThemedFastScroller
import me.zhanghai.android.files.ui.applyEdgeToEdgeInsets
import me.zhanghai.android.files.ui.bindToLifecycle
import me.zhanghai.android.files.util.copyText

/** Who uses the network: the open connections, what happened lately, the bytes of each app and where they go. */
class NetworkStatsActivity : AppActivity() {
    private enum class Window(val ms: Long, val label: Int) {
        HOUR(TrafficHistory.HOUR_MS, R.string.om_net_hour),
        DAY(TrafficHistory.DAY_MS, R.string.om_net_day),
        WEEK(TrafficHistory.WEEK_MS, R.string.om_net_week)
    }

    private sealed class Item {
        data class Header(val title: Int) : Item()
        data class Hint(val text: Int, val isUsageAccess: Boolean = false) : Item()

        /** With [uid] it is an app; without it, a country or a [destination], with its [flag]. */
        data class Row(
            val key: String, val uid: Int?, val title: String, val value: String, val subtitle: String, val share: Int,
            val flag: String? = null, val destination: Destination? = null
        ) : Item()

        data class Filters(val chosen: FirewallEventFilter) : Item()
        data class Event(val row: ConnectionRow) : Item()

        /** Shows the rest of the part with this [title], or hides it again. */
        data class More(val title: Int, val count: Int, val isOpen: Boolean) : Item()
    }

    private lateinit var binding: ActivityNetworkStatsBinding
    private lateinit var palette: OpenManagerPalette
    private val adapter = ItemAdapter()
    private val selfUid = Process.myUid()

    private var period = Window.DAY
    private var apps = emptyMap<Int, NetworkApp>()
    private var report: NetworkTraffic.Report? = null
    /** The one that [report] is of. */
    private var reportPeriod = period
    /** Null: Android does not let them be seen. */
    private var sockets: List<LiveSocket>? = emptyList()
    private var hasSockets = false
    /** Null: the traffic has to be read again. */
    private var trafficAt: Long? = null
    private var lastTouch = SystemClock.elapsedRealtime()
    private val names = IpHostResolver.instance

    /**
     * Every reading is asked for here and done by a single loop, so there are never two at once. Only
     * the last one waits, because one reading is enough for all that asked before it.
     */
    private val refreshes = Channel<Boolean>(Channel.CONFLATED)
    /** The person asked, and it was not done yet: another one that comes later must not hide it. */
    private var isForcePending = false
    /** What the firewall says of itself has to be asked again. */
    private var isStatusOld = true

    private var log: FirewallEventLog? = null
    private var eventFilter = FirewallEventFilter.ALL
    /** The titles of the parts that are shown whole. */
    private var openParts = emptySet<Int>()

    private val changer = FirewallChanger(this) { onRulesChanged() }
    private var sheet: NetworkAppSheet? = null
    /** The app to show as soon as there is something to show of it. */
    private var pendingUid: Int? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        theme.applyStyle(R.style.ThemeOverlay_OmCompactBar, true)
        palette = OpenManagerPalette.from(this)
        binding = ActivityNetworkStatsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        if (savedInstanceState != null) {
            savedInstanceState.getString(STATE_WINDOW)?.let { period = Window.valueOf(it) }
            savedInstanceState.getString(STATE_FILTER)?.let { eventFilter = FirewallEventFilter.valueOf(it) }
            pendingUid = savedInstanceState.getInt(STATE_UID, -1).takeIf { it >= 0 }
        } else if (BuildConfig.DEBUG) {
            // For the checks in the emulator.
            pendingUid = intent.getIntExtra("DEMO_NET_UID", -1).takeIf { it >= 0 }
        }

        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.appBarLayout.applyEdgeToEdgeInsets(applyTop = true, applyHorizontal = true)
        binding.recyclerView.applyEdgeToEdgeInsets(applyBottom = true, applyHorizontal = true)
        applyPalette()
        binding.recyclerView.apply {
            layoutManager = LinearLayoutManager(context)
            adapter = this@NetworkStatsActivity.adapter
            itemAnimator = null
            setHasFixedSize(true)
        }
        ThemedFastScroller.create(binding.recyclerView)
        binding.tvSource.setOnClickListener { giveUsageAccess() }
        binding.btnConnections.setOnClickListener { NetworkConnectionsActivity.open(this) }
        showWindows()
        showSummary()
        binding.progressBar.isVisible = true
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                // The screen of the firewall may have changed it meanwhile.
                isStatusOld = true
                launch {
                    names.version.drop(1).collect {
                        show()
                        // They come in groups.
                        delay(NAMES_MS)
                    }
                }
                var next: Job? = null
                requestRefresh()
                for (isForced in refreshes) {
                    next?.cancel()
                    refresh(isForced)
                    next = launch {
                        // Left alone it reads less.
                        val isIdle = SystemClock.elapsedRealtime() - lastTouch > IDLE_MS
                        delay(if (isIdle) IDLE_REFRESH_MS else REFRESH_MS)
                        requestRefresh()
                    }
                }
            }
        }
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        lastTouch = SystemClock.elapsedRealtime()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_WINDOW, period.name)
        outState.putString(STATE_FILTER, eventFilter.name)
        val uid = sheet?.takeIf { it.isShowing }?.uid ?: pendingUid
        if (uid != null) outState.putInt(STATE_UID, uid)
    }

    private fun applyPalette() {
        FirewallUi.applyBars(this, palette, binding.rootLayout, binding.appBarLayout, binding.toolbar)
        binding.cardSummary.setBackgroundColor(palette.cardBg)
        binding.headerDivider.setBackgroundColor(palette.dividerLineColor)
        binding.tvTotal.setTextColor(palette.textPrimary)
        binding.tvConnections.setTextColor(palette.accentColor)
        binding.tvAllowed.setTextColor(palette.accentColor)
        binding.tvBlocked.setTextColor(FirewallUi.blockedColor(palette))
        binding.tvSource.setTextColor(palette.textSecondary)
        FirewallUi.showButton(binding.btnConnections, palette, R.drawable.ic_history_24dp)
        binding.pbSummary.progressTintList = ColorStateList.valueOf(palette.accentColor)
        binding.progressBar.indeterminateTintList = ColorStateList.valueOf(palette.accentColor)
        binding.pbRefreshing.setIndicatorColor(palette.accentColor)
        binding.pbRefreshing.trackColor = palette.dividerLineColor
    }

    // region Loading

    private fun requestRefresh(isForced: Boolean = false) {
        isForcePending = isForcePending || isForced
        refreshes.trySend(isForcePending)
    }

    /** Only from the loop of [refreshes]. */
    private suspend fun refresh(isForced: Boolean) {
        if (isForced) {
            isForcePending = false
            FirewallEngine.retryRoot()
            FirewallApps.forget()
            isStatusOld = true
            binding.pbRefreshing.isInvisible = false
        }
        try {
            val isOld = trafficAt?.let { SystemClock.elapsedRealtime() - it >= TRAFFIC_MS } ?: true
            // Also what changed in Android's settings meanwhile.
            val canAsk = report?.source != NetworkTraffic.Source.ANDROID && RunningAppsLoader.hasUsageAccess(applicationContext)
            if (isForced || isOld || canAsk) loadTraffic()
            loadSockets()
        } finally {
            binding.pbRefreshing.isInvisible = true
        }
    }

    private suspend fun loadSockets() {
        val context = applicationContext
        val (newApps, newSockets) = withContext(Dispatchers.IO) {
            runCatching { FirewallApps.load(context).byUid }.getOrDefault(apps) to
                runCatching { FirewallEngine.sockets(context) }.getOrNull()
        }
        val mustAsk = (changer.status == null || isStatusOld) && !changer.isApplying
        if (mustAsk) isStatusOld = false
        val (newLog, newStatus) = withContext(Dispatchers.IO) {
            // So that it is at hand when the rows are drawn.
            IpCountryLookup.get(context)
            val isOn = FirewallEngine.state(context).enabled
            runCatching { FirewallEngine.recentEvents(context, newSockets).also { names.learn(it.hosts()) } }.getOrNull() to
                if (isOn && mustAsk) runCatching { FirewallEngine.status(context) }.getOrNull() else null
        }
        apps = newApps
        sockets = newSockets
        log = newLog ?: log
        // It is in memory by now, and it may have changed while the rest was read.
        changer.state = FirewallEngine.state(context)
        // If the rules changed while it was read, the next reading asks again.
        if (newStatus != null && !isStatusOld) changer.status = newStatus
        hasSockets = true
        show()
        pendingUid?.let { showApp(it) }
        pendingUid = null
    }

    private suspend fun loadTraffic() {
        val context = applicationContext
        val asked = period
        val new = withContext(Dispatchers.IO) { runCatching { NetworkTraffic.load(context, asked.ms) }.getOrNull() }
        // Another time was chosen meanwhile, and its reading is already asked for.
        if (asked != period) return
        trafficAt = SystemClock.elapsedRealtime()
        if (new == null) return
        report = new
        reportPeriod = asked
        show()
    }

    private fun reloadTraffic() {
        trafficAt = null
        requestRefresh()
    }

    private fun giveUsageAccess() {
        if (report?.source == NetworkTraffic.Source.ANDROID) return
        lifecycleScope.launch {
            val isGiven = Shell.isAppGrantedRoot() == true && withContext(Dispatchers.IO) {
                Shell.cmd("cmd appops set $packageName GET_USAGE_STATS allow").exec().isSuccess
            }
            if (isGiven) reloadTraffic() else runCatching { startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) }
        }
    }

    // endregion

    // region Showing

    private fun showWindows() {
        FirewallUi.showChips(binding.chips, palette, Window.entries.map { getString(it.label) }, period.ordinal) {
            period = Window.entries[it]
            showWindows()
            reloadTraffic()
        }
    }

    private fun showSummary() {
        val allowed = report?.window?.allowedBytes ?: 0
        val blocked = report?.blockedBytes
        val total = allowed + (blocked ?: 0)
        binding.tvTotal.text = getString(R.string.om_net_total, formatBinaryFileSize(total))
        binding.tvAllowed.text = getString(R.string.om_net_allowed, formatBinaryFileSize(allowed))
        binding.tvBlocked.text = getString(R.string.om_net_blocked, blocked?.let { formatBinaryFileSize(it) } ?: "—")
        binding.pbSummary.progress = share(allowed, total)
        binding.pbSummary.progressBackgroundTintList = ColorStateList.valueOf(
            if (blocked != null && blocked > 0) FirewallUi.blockedColor(palette) else palette.dividerLineColor
        )
        val count = sockets?.count { it.isActive }
        binding.tvConnections.isVisible = hasSockets && count != null
        if (count != null) binding.tvConnections.text = getString(R.string.om_net_connections, count)
        val isMeasured = report?.source == NetworkTraffic.Source.COUNTERS
        binding.tvSource.isVisible = isMeasured
        if (isMeasured) {
            val since = DateUtils.formatDateTime(
                this, report!!.window.since,
                DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_ALL
            )
            binding.tvSource.text = getString(R.string.om_net_since, since, getString(R.string.om_net_usage_access))
        }
    }

    private fun show() {
        sheet?.takeIf { it.isShowing }?.let { updateSheet(it) }
        showSummary()
        // Until both are known the list would jump under the finger.
        val report = report
        if (report == null || !hasSockets) return
        binding.progressBar.isVisible = false
        val items = mutableListOf<Item>()
        addConnections(items)
        addEvents(items)
        addCountries(items)
        addDestinations(items)
        addTraffic(items, report)
        adapter.submitList(items)
    }

    private fun updateSheet(sheet: NetworkAppSheet) =
        sheet.update(sockets, log, report?.window?.traffic?.get(sheet.uid), getString(reportPeriod.label))

    private fun addConnections(items: MutableList<Item>) {
        val connections = NetworkStatsAggregator.connections(sockets.orEmpty())
        items += Item.Header(R.string.om_net_section_connections)
        when {
            sockets == null -> items += Item.Hint(R.string.om_net_connections_root)
            connections.isEmpty() -> items += Item.Hint(R.string.om_net_no_connections)
        }
        val most = connections.firstOrNull()?.sockets?.size ?: 0
        addPart(items, R.string.om_net_section_connections, connections) { own ->
            Item.Row(
                "c${own.uid}", own.uid, label(own.uid), own.sockets.size.toString(),
                getString(R.string.om_net_destinations, own.sockets.distinctBy { it.destination }.size),
                share(own.sockets.size.toLong(), most.toLong())
            )
        }
    }

    private fun addEvents(items: MutableList<Item>) {
        items += Item.Header(R.string.om_net_section_activity)
        items += Item.Filters(eventFilter)
        val status = changer.status
        val isSilent = changer.state.enabled && status != null && status.isActive && !status.tellsBlocked
        if (isSilent && eventFilter != FirewallEventFilter.ALLOWED) items += Item.Hint(R.string.om_net_no_block_log)
        val events = log?.events(eventFilter).orEmpty()
        if (events.isEmpty()) items += Item.Hint(R.string.om_net_no_activity)
        val shown = if (R.string.om_net_section_activity in openParts) events else events.take(FEW)
        requestNames(this, shown.filter { it.host.isEmpty() }.map { it.address })
        val rows = ConnectionInfo.ofEvents(events, sockets)
        addPart(items, R.string.om_net_section_activity, rows) { Item.Event(ConnectionRow.of(it, label(it.uid))) }
    }

    /** The first ones, or all of them if they were asked for. */
    private fun <T> addPart(items: MutableList<Item>, title: Int, all: List<T>, create: (T) -> Item) {
        val isOpen = title in openParts
        (if (isOpen) all else all.take(FEW)).mapTo(items) { create(it) }
        if (all.size > FEW) items += Item.More(title, all.size, isOpen)
    }

    private fun addCountries(items: MutableList<Item>) {
        val lookup = IpCountryLookup.get(this)
        val countries = NetworkStatsAggregator.topCountries(sockets.orEmpty(), MAX_COUNTRIES) { lookup.countryOf(it) }
        if (countries.isEmpty()) return
        items += Item.Header(R.string.om_net_section_countries)
        val most = countries.maxOf { it.count }.toLong()
        countries.mapTo(items) {
            Item.Row(
                "n${it.code}", null, countryName(it.code), it.count.toString(),
                getString(R.string.om_net_destinations, it.destinations), share(it.count.toLong(), most), IpCountryLookup.flag(it.code)
            )
        }
    }

    private fun addDestinations(items: MutableList<Item>) {
        val destinations = NetworkStatsAggregator.topDestinations(sockets.orEmpty(), MAX_DESTINATIONS)
        if (destinations.isEmpty()) return
        items += Item.Header(R.string.om_net_section_destinations)
        requestNames(this, destinations.map { LiveSocket.plainAddress(it.address) })
        destinations.mapTo(items) {
            val details = endpointDetails(this, hostOf(it), it.address, portOf(it), it.proto)
            Item.Row(
                "d${it.address}", null, titleOf(it), it.count.toString(),
                listOf(details, it.uids.joinToString(", ") { uid -> label(uid) }).filter { line -> line.isNotEmpty() }.joinToString("\n"),
                share(it.count.toLong(), destinations.first().count.toLong()), IpCountryLookup.flag(countryOf(it.address)), it
            )
        }
    }

    private fun hostOf(destination: Destination): String? = names.hostOf(LiveSocket.plainAddress(destination.address))

    private fun portOf(destination: Destination): Int = destination.address.substringAfterLast(':').toIntOrNull() ?: 0

    /** Its name if it is known, and if not its address: all the rest goes under it. */
    private fun titleOf(destination: Destination): String = hostOf(destination) ?: destination.address

    private fun addTraffic(items: MutableList<Item>, report: NetworkTraffic.Report) {
        items += Item.Header(R.string.om_net_section_traffic)
        val traffic = NetworkStatsAggregator.topTraffic(report.window.traffic, MAX_APPS)
        if (report.source == NetworkTraffic.Source.NONE) items += Item.Hint(R.string.om_net_usage_access, true)
        else if (traffic.isEmpty()) items += Item.Hint(R.string.om_net_no_traffic)
        traffic.mapTo(items) { (uid, bytes) ->
            Item.Row(
                "t$uid", uid, label(uid), formatBinaryFileSize(bytes.total),
                "▲ ${formatBinaryFileSize(bytes.tx)}   ▼ ${formatBinaryFileSize(bytes.rx)}",
                share(bytes.total, traffic.first().second.total)
            )
        }
    }

    private fun share(part: Long, whole: Long): Int = if (whole <= 0) 0 else (part * 1000 / whole).toInt()

    private fun label(uid: Int): String = apps[uid]?.label ?: when (uid) {
        0 -> "root"
        FirewallEvent.NO_UID -> getString(R.string.om_net_unknown_app)
        else -> "UID $uid"
    }

    private fun countryOf(destination: String): String? =
        IpCountryLookup.get(this).countryOf(LiveSocket.plainAddress(destination))

    private fun countryName(code: String?): String =
        if (code == null) getString(R.string.om_net_unknown_country) else IpCountryLookup.name(code)

    // endregion

    // region Connections

    private fun showApp(uid: Int) {
        if (sheet?.isShowing == true) return
        sheet = NetworkAppSheet(
            this, palette, uid, apps[uid], label(uid), changer,
            onToggle = { changer.toggleAndOffer(uid, apps[uid]?.packageName.orEmpty(), it) }, onKill = { kill(listOf(uid)) }
        ).also {
            updateSheet(it)
            it.show()
        }
    }

    private fun onRulesChanged() {
        sheet?.takeIf { it.isShowing }?.showRule()
        if (changer.isApplying) return
        // Whether it says what it blocks may be another now.
        isStatusOld = true
        requestRefresh()
    }

    private fun showDestination(destination: Destination) {
        val title = titleOf(destination)
        val message = "${aboutDestination(destination)}\n\n${appsOf(destination)}"
        MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(R.string.close, null)
            .setNeutralButton(R.string.copy) { _, _ -> clipboardManager.copyText("$title\n$message", this) }
            .create().bindToLifecycle(this).show()
    }

    private fun aboutDestination(destination: Destination): String {
        val host = hostOf(destination)
        val service = NetworkStatsAggregator.service(portOf(destination), destination.proto)
        val country = countryOf(destination.address)
        val place = placeName(country) ?: getString(R.string.om_net_unknown_country)
        return listOfNotNull(
            host?.let { getString(R.string.om_net_info_host, it) },
            IpHostResolver.provider(host)?.let { getString(R.string.om_net_info_provider, it) },
            getString(R.string.om_net_info_address, destination.address),
            getString(R.string.om_net_info_service, listOfNotNull(service, destination.proto.uppercase()).joinToString(" · ")),
            getString(R.string.om_net_info_country, "${IpCountryLookup.flag(country)} $place")
        ).joinToString("\n")
    }

    /** Who talks with it, and how its connections are now. */
    private fun appsOf(destination: Destination): String {
        val open = sockets.orEmpty().filter { it.isActive && it.destination == destination.address }.groupBy { it.uid }
        return destination.uids.joinToString("\n\n") { uid ->
            val own = open[uid].orEmpty()
            val states = own.groupingBy { it.state }.eachCount().map { (state, count) -> "$state $count" }
            listOf(
                label(uid), listOfNotNull(apps[uid]?.packageName, "UID $uid").joinToString(" · "),
                (listOf(getString(R.string.om_net_connections, own.size)) + states).joinToString(" · ")
            ).joinToString("\n")
        }
    }

    private fun confirmCloseAll() {
        // The parts of Android and this app keep theirs.
        val own = sockets.orEmpty().filter { it.isActive && it.uid != selfUid && !FirewallState.isEssential(it.uid) }
        if (own.isEmpty()) {
            toast(getString(if (sockets == null) R.string.om_net_connections_root else R.string.om_fw_kill_none))
            return
        }
        val uids = own.map { it.uid }.distinct()
        lifecycleScope.launch {
            val state = withContext(Dispatchers.IO) { FirewallEngine.state(applicationContext) }
            val blocked = uids.filter { uid -> NetworkKind.entries.any { !state.isAllowed(uid, it, selfUid) } }
            val dialog = MaterialAlertDialogBuilder(this@NetworkStatsActivity)
                .setTitle(R.string.om_net_close_all)
                .setMessage(getString(R.string.om_net_close_all_message, own.size, uids.size))
                .setPositiveButton(R.string.om_net_close_all) { _, _ -> kill(uids) }
                .setNegativeButton(android.R.string.cancel, null)
            if (blocked.isNotEmpty()) dialog.setNeutralButton(R.string.om_net_close_blocked) { _, _ -> kill(blocked) }
            dialog.create().bindToLifecycle(this@NetworkStatsActivity).show()
        }
    }

    private fun kill(uids: List<Int>) {
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { FirewallEngine.kill(applicationContext, uids) }
            toast(
                when {
                    !result.isDone -> getString(R.string.om_fw_kill_failed)
                    result.killed == 0 -> getString(R.string.om_fw_kill_none)
                    else -> getString(R.string.om_fw_kill_done, result.killed)
                }
            )
            requestRefresh()
        }
    }

    // endregion

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.menu_network_stats, menu)
        FirewallUi.tintMenu(menu, palette)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.action_refresh -> requestRefresh(true)
            R.id.action_close_all -> confirmCloseAll()
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    private inner class ItemAdapter : ListAdapter<Item, RecyclerView.ViewHolder>(DIFF) {
        override fun getItemViewType(position: Int): Int = when (getItem(position)) {
            is Item.Header -> 0
            is Item.Hint -> 1
            is Item.Row -> 2
            is Item.Filters -> 3
            is Item.Event -> 4
            is Item.More -> 5
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val context = parent.context
            return when (viewType) {
                2 -> {
                    val item = ItemNetworkRowBinding.inflate(LayoutInflater.from(context), parent, false)
                    item.tvTitle.setTextColor(palette.textPrimary)
                    item.tvValue.setTextColor(palette.accentColor)
                    item.tvSubtitle.setTextColor(palette.textSecondary)
                    item.pbShare.progressTintList = ColorStateList.valueOf(palette.accentColor)
                    item.pbShare.progressBackgroundTintList = ColorStateList.valueOf(palette.dividerLineColor)
                    RowHolder(item)
                }
                3 -> FiltersHolder(LinearLayout(context).apply {
                    val side = FirewallUi.dp(context, 16)
                    setPadding(side, FirewallUi.dp(context, 6), side, FirewallUi.dp(context, 6))
                    layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                })
                4 -> NetworkConnectionHolder.create(parent, palette)
                5 -> NetworkTextHolder.create(context, palette, true).apply {
                    val space = FirewallUi.dp(context, 14)
                    view.gravity = Gravity.CENTER
                    view.setPadding(space, space, space, space)
                }
                else -> NetworkTextHolder.create(context, palette, viewType == 0)
            }
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val item = getItem(position)) {
                is Item.Header -> (holder as NetworkTextHolder).view.setText(item.title)
                is Item.Hint -> (holder as NetworkTextHolder).view.apply {
                    setText(item.text)
                    if (item.isUsageAccess) setOnClickListener { giveUsageAccess() } else setOnClickListener(null)
                    isClickable = item.isUsageAccess
                }
                is Item.Row -> showRow(holder as RowHolder, item)
                is Item.Filters -> showFilters(holder as FiltersHolder, item)
                is Item.Event -> showEvent(holder as NetworkConnectionHolder, item.row)
                is Item.More -> (holder as NetworkTextHolder).view.apply {
                    text = if (item.isOpen) getString(R.string.om_net_show_less) else getString(R.string.om_net_show_all, item.count)
                    setOnClickListener {
                        openParts = if (item.isOpen) openParts - item.title else openParts + item.title
                        show()
                    }
                }
            }
        }

        override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
            (holder as? RowHolder)?.iconJob?.cancel()
            (holder as? NetworkConnectionHolder)?.recycle()
        }
    }

    private fun showFilters(holder: FiltersHolder, item: Item.Filters) {
        FirewallUi.showChips(holder.view, palette, FILTER_NAMES.map { getString(it) }, item.chosen.ordinal) {
            eventFilter = FirewallEventFilter.entries[it]
            show()
        }
    }

    private fun showEvent(holder: NetworkConnectionHolder, row: ConnectionRow) {
        val app = apps[row.info.uid]
        holder.show(row, app, lifecycleScope) { ConnectionDetailActivity.open(this, row, label(row.info.uid), app, it) }
    }

    private fun showRow(holder: RowHolder, row: Item.Row) {
        val item = holder.item
        holder.iconJob?.cancel()
        item.ivIcon.isVisible = row.flag == null
        item.tvFlag.isVisible = row.flag != null
        item.tvFlag.text = row.flag
        if (row.uid != null) holder.iconJob = FirewallUi.showIcon(lifecycleScope, item.ivIcon, apps[row.uid])
        item.tvTitle.text = row.title
        item.tvValue.text = row.value
        item.tvSubtitle.text = row.subtitle
        item.pbShare.progress = row.share
        item.root.setOnClickListener { if (row.uid != null) showApp(row.uid) else row.destination?.let { showDestination(it) } }
        // There is nothing more to say of a country.
        item.root.isClickable = row.uid != null || row.destination != null
    }

    private class FiltersHolder(val view: LinearLayout) : RecyclerView.ViewHolder(view)

    private class RowHolder(val item: ItemNetworkRowBinding) : RecyclerView.ViewHolder(item.root) {
        var iconJob: Job? = null
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    companion object {
        private const val STATE_WINDOW = "window"
        private const val STATE_FILTER = "filter"
        private const val STATE_UID = "uid"
        private const val REFRESH_MS = 3000L
        private const val IDLE_REFRESH_MS = 6000L
        private const val IDLE_MS = 2 * 60_000L
        private const val TRAFFIC_MS = 15_000L
        private const val NAMES_MS = 500L
        private const val MAX_APPS = 40
        private const val MAX_DESTINATIONS = 20
        private const val MAX_COUNTRIES = 12

        /** Of the long parts, how many are shown until the rest is asked for. */
        private const val FEW = 6

        /** In the order of [FirewallEventFilter]. */
        private val FILTER_NAMES = listOf(R.string.om_watch_all, R.string.om_fw_filter_blocked, R.string.om_fw_filter_allowed)

        private val DIFF = object : DiffUtil.ItemCallback<Item>() {
            override fun areItemsTheSame(oldItem: Item, newItem: Item) = when {
                oldItem is Item.Row && newItem is Item.Row -> oldItem.key == newItem.key
                oldItem is Item.Event && newItem is Item.Event -> oldItem.row.info.isSame(newItem.row.info)
                oldItem is Item.More && newItem is Item.More -> oldItem.title == newItem.title
                oldItem is Item.Filters && newItem is Item.Filters -> true
                else -> oldItem == newItem
            }

            override fun areContentsTheSame(oldItem: Item, newItem: Item) = oldItem == newItem

            override fun getChangePayload(oldItem: Item, newItem: Item): Any = Unit
        }
    }
}
