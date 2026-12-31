/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager.firewall

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.os.Bundle
import android.os.SystemClock
import android.view.Menu
import android.view.MenuItem
import android.view.ViewGroup
import android.widget.Toast
import androidx.appcompat.widget.SearchView
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.databinding.ActivityNetworkConnectionsBinding
import me.zhanghai.android.files.theme.custom.OpenManagerPalette
import me.zhanghai.android.files.ui.ThemedFastScroller
import me.zhanghai.android.files.ui.applyEdgeToEdgeInsets

/** All the connections, one after another: the open ones and the last ones that there were, of all the apps or of one. */
class NetworkConnectionsActivity : AppActivity() {
    private lateinit var binding: ActivityNetworkConnectionsBinding
    private lateinit var palette: OpenManagerPalette
    private val adapter = ConnectionAdapter()
    private val changer = FirewallChanger(this) { onRulesChanged() }

    /** Only the connections of this one. Null: all of them. */
    private var onlyUid: Int? = null
    private var filter = ConnectionFilter.ALL
    private var query = ""

    private var apps = emptyMap<Int, NetworkApp>()
    /** Null: nothing was read yet. */
    private var connections: List<ConnectionInfo>? = null
    private var hasSockets = true
    private var lastTouch = SystemClock.elapsedRealtime()

    /** As in [NetworkStatsActivity]: a single loop reads, so there are never two readings at once. */
    private val refreshes = Channel<Boolean>(Channel.CONFLATED)
    private var isForcePending = false
    private var isStatusOld = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        theme.applyStyle(R.style.ThemeOverlay_OmCompactBar, true)
        palette = OpenManagerPalette.from(this)
        binding = ActivityNetworkConnectionsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        onlyUid = if (intent.hasExtra(EXTRA_UID)) intent.getIntExtra(EXTRA_UID, FirewallEvent.NO_UID) else null
        savedInstanceState?.getString(STATE_FILTER)?.let { filter = ConnectionFilter.valueOf(it) }
        savedInstanceState?.getString(STATE_QUERY)?.let { query = it }

        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.subtitle = intent.getStringExtra(EXTRA_NAME)
        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.appBarLayout.applyEdgeToEdgeInsets(applyTop = true, applyHorizontal = true)
        binding.recyclerView.applyEdgeToEdgeInsets(applyBottom = true, applyHorizontal = true, includeIme = true)
        applyPalette()
        binding.recyclerView.apply {
            layoutManager = LinearLayoutManager(context)
            adapter = this@NetworkConnectionsActivity.adapter
            itemAnimator = null
            setHasFixedSize(true)
        }
        ThemedFastScroller.create(binding.recyclerView)
        binding.progressBar.isVisible = true
        showFilters()
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                // Another screen may have changed the rules meanwhile.
                isStatusOld = true
                launch {
                    IpHostResolver.instance.version.drop(1).collect {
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
        outState.putString(STATE_FILTER, filter.name)
        outState.putString(STATE_QUERY, query)
    }

    private fun applyPalette() {
        FirewallUi.applyBars(this, palette, binding.rootLayout, binding.appBarLayout, binding.toolbar)
        binding.toolbar.setSubtitleTextColor(palette.textSecondary)
        binding.headerDivider.setBackgroundColor(palette.dividerLineColor)
        binding.tvEmptyState.setTextColor(palette.textSecondary)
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
            load()
        } finally {
            binding.pbRefreshing.isInvisible = true
        }
    }

    private suspend fun load() {
        val context = applicationContext
        val uid = onlyUid
        val mustAsk = (changer.status == null || isStatusOld) && !changer.isApplying
        if (mustAsk) isStatusOld = false
        val (newApps, newStatus) = withContext(Dispatchers.IO) {
            runCatching { FirewallApps.load(context).byUid }.getOrDefault(apps) to
                if (mustAsk && FirewallEngine.state(context).enabled) runCatching { FirewallEngine.status(context) }.getOrNull() else null
        }
        val (newSockets, newConnections) = withContext(Dispatchers.IO) {
            // So that it is at hand when the rows are drawn.
            IpCountryLookup.get(context)
            val sockets = runCatching { FirewallEngine.sockets(context) }.getOrNull()
            val log = runCatching { FirewallEngine.recentEvents(context, sockets) }.getOrNull()
            if (log != null) IpHostResolver.instance.learn(log.hosts())
            sockets to ConnectionInfo.all(log?.events(uid = uid).orEmpty(), sockets?.filter { uid == null || it.uid == uid })
        }
        apps = newApps
        hasSockets = newSockets != null
        connections = newConnections
        // It is in memory by now, and it may have changed while the rest was read.
        changer.state = FirewallEngine.state(context)
        // If the rules changed while it was read, the next reading asks again.
        if (newStatus != null && !isStatusOld) changer.status = newStatus
        show()
    }

    // endregion

    private fun label(uid: Int): String = apps[uid]?.label ?: when (uid) {
        0 -> "root"
        FirewallEvent.NO_UID -> getString(R.string.om_net_unknown_app)
        else -> "UID $uid"
    }

    private fun showFilters() {
        FirewallUi.showChips(binding.chips, palette, ConnectionFilter.entries.map { filterName(it) }, filter.ordinal) {
            filter = ConnectionFilter.entries[it]
            showFilters()
            show(true)
        }
    }

    private fun filterName(filter: ConnectionFilter): String = when (filter) {
        ConnectionFilter.ALL -> getString(R.string.om_watch_all)
        ConnectionFilter.BLOCKED -> getString(R.string.om_fw_filter_blocked)
        ConnectionFilter.ALLOWED -> getString(R.string.om_fw_filter_allowed)
        ConnectionFilter.WEB -> "HTTP/TLS"
        ConnectionFilter.DNS -> "DNS"
        ConnectionFilter.ELF -> getString(R.string.om_net_filter_elf)
    }

    /** [isOther]: it is another list, and not the same one with something new. */
    private fun show(isOther: Boolean = false) {
        val all = connections ?: return
        binding.progressBar.isVisible = false
        val rows = all.filter { filter.accepts(it) }.map { ConnectionRow.of(it, label(it.uid)) }
            .filter { it.info.matches(query, label(it.info.uid), apps[it.info.uid]?.packageName, it.name) }
        // More than those would push each other out of the memory of the names.
        requestNames(this, rows.take(IpHostResolver.MAX_ASKED).filter { it.info.host.isEmpty() }.map { it.info.address })
        val layoutManager = binding.recyclerView.layoutManager as LinearLayoutManager
        // Who looks at the newest ones goes on seeing the newest ones, and who went down stays where they are.
        val hasNewer = layoutManager.findFirstCompletelyVisibleItemPosition() <= 0 &&
            rows.firstOrNull() != adapter.currentList.firstOrNull()
        adapter.submitList(rows) { if (isOther || hasNewer) binding.recyclerView.scrollToPosition(0) }
        binding.tvEmptyState.isVisible = rows.isEmpty()
        binding.tvEmptyState.setText(if (hasSockets) R.string.om_net_no_activity else R.string.om_net_connections_root)
    }

    private fun onRulesChanged() {
        if (changer.isApplying) return
        isStatusOld = true
        requestRefresh()
    }

    // region Menu

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.menu_network_connections, menu)
        val search = menu.findItem(R.id.action_search)
        (search.actionView as? SearchView)?.apply {
            queryHint = getString(R.string.om_net_log_search)
            maxWidth = Int.MAX_VALUE
            // The view has a query too, and it is empty.
            val before = this@NetworkConnectionsActivity.query
            if (before.isNotEmpty()) {
                search.expandActionView()
                setQuery(before, false)
                clearFocus()
            }
            setOnQueryTextListener(object : SearchView.OnQueryTextListener {
                override fun onQueryTextSubmit(text: String?): Boolean {
                    clearFocus()
                    return true
                }

                override fun onQueryTextChange(text: String?): Boolean {
                    this@NetworkConnectionsActivity.query = text.orEmpty()
                    show(true)
                    return true
                }
            })
        }
        FirewallUi.tintMenu(menu, palette)
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        menu.findItem(R.id.action_log_connections).isChecked = changer.state.logConnections
        menu.findItem(R.id.action_offline).isChecked = NetworkIntelClient.isOfflineMode(this)
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.action_refresh -> requestRefresh(true)
            R.id.action_log_connections -> changer.setLogConnections(!item.isChecked)
            R.id.action_offline -> {
                NetworkIntelClient.setOfflineMode(this, !item.isChecked)
                if (!item.isChecked) Toast.makeText(this, R.string.om_net_offline_summary, Toast.LENGTH_LONG).show()
            }
            R.id.action_blocklists -> startActivity(Intent(this, FirewallBlocklistsActivity::class.java))
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    // endregion

    private inner class ConnectionAdapter : ListAdapter<ConnectionRow, NetworkConnectionHolder>(DIFF) {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): NetworkConnectionHolder =
            NetworkConnectionHolder.create(parent, palette)

        override fun onBindViewHolder(holder: NetworkConnectionHolder, position: Int) {
            val row = getItem(position)
            val app = apps[row.info.uid]
            holder.show(row, app, lifecycleScope) {
                ConnectionDetailActivity.open(this@NetworkConnectionsActivity, row, label(row.info.uid), app, it)
            }
        }

        override fun onViewRecycled(holder: NetworkConnectionHolder) = holder.recycle()
    }

    companion object {
        private const val EXTRA_UID = "uid"
        private const val EXTRA_NAME = "name"
        private const val STATE_FILTER = "filter"
        private const val STATE_QUERY = "query"
        private const val REFRESH_MS = 3000L
        private const val IDLE_REFRESH_MS = 6000L
        private const val IDLE_MS = 2 * 60_000L
        private const val NAMES_MS = 500L

        /** With [uid], only those of the app called [name]. */
        internal fun open(context: Context, uid: Int? = null, name: String? = null) {
            val intent = Intent(context, NetworkConnectionsActivity::class.java)
            if (uid != null) intent.putExtra(EXTRA_UID, uid).putExtra(EXTRA_NAME, name)
            context.startActivity(intent)
        }

        private val DIFF = object : DiffUtil.ItemCallback<ConnectionRow>() {
            override fun areItemsTheSame(oldItem: ConnectionRow, newItem: ConnectionRow) = oldItem.info.isSame(newItem.info)

            override fun areContentsTheSame(oldItem: ConnectionRow, newItem: ConnectionRow) = oldItem == newItem

            // The same view: the icon does not blink when only its state changes.
            override fun getChangePayload(oldItem: ConnectionRow, newItem: ConnectionRow): Any = Unit
        }
    }
}
