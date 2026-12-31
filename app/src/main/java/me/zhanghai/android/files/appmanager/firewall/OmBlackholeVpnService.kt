/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager.firewall

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.Process
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.NotificationIds
import me.zhanghai.android.files.util.NotificationChannelTemplate
import me.zhanghai.android.files.util.NotificationTemplate
import java.io.FileDescriptor
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicLong

val firewallNotificationTemplate = NotificationTemplate(
    NotificationChannelTemplate(
        "firewall", R.string.om_fw_title, NotificationManagerCompat.IMPORTANCE_LOW, showBadge = false
    ),
    colorRes = R.color.color_primary,
    smallIcon = R.drawable.shield_icon_white_24dp,
    contentTitleRes = R.string.om_fw_title,
    ongoing = true,
    onlyAlertOnce = true,
    category = NotificationCompat.CATEGORY_SERVICE,
    priority = NotificationCompat.PRIORITY_LOW
)

/**
 * The firewall without root: a VPN that leads nowhere, where only the blocked apps are put. What
 * they send is thrown away, and only to whom it was goes to the list of recent activity. The other
 * apps do not go through here at all, so they keep all their speed. With nothing to block in the
 * network of now, there is no VPN.
 */
class OmBlackholeVpnService : VpnService() {
    private lateinit var thread: HandlerThread
    private lateinit var handler: Handler
    private var callback: ConnectivityManager.NetworkCallback? = null

    /** An app installed now may have to be blocked too, and one installed again has another UID. */
    private val packageReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            // In the middle of an update the app is not there: its rule must not go for that.
            if (intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)) return
            FirewallApps.forget()
            handler.post { update() }
        }
    }

    // Only touched in the thread of the handler.
    private var tunnel: Tunnel? = null
    private var kind: NetworkKind? = null
    private var isEnded = false

    override fun onCreate() {
        super.onCreate()
        thread = HandlerThread("OMFirewallVpn").apply { start() }
        handler = Handler(thread.looper)
        instance = this
        watchNetwork()
        val filter = IntentFilter(Intent.ACTION_PACKAGE_ADDED).apply {
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addDataScheme("package")
        }
        ContextCompat.registerReceiver(this, packageReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Always: what is started like this has some seconds to be in the foreground.
        runCatching { startForeground(NotificationIds.FIREWALL, notification(0)) }
            .onFailure { Log.w(TAG, "Not in the foreground", it) }
        handler.post {
            kind = FirewallEngine.networkKind(this) ?: kind
            update()
        }
        return START_STICKY
    }

    /** The network that the other apps use: this one is never among those of the VPN. */
    private fun watchNetwork() {
        val manager = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                // Before Android 7 it tells of every network, not only of the one in use.
                val now = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) FirewallEngine.kindOf(networkCapabilities)
                else FirewallEngine.networkKind(this@OmBlackholeVpnService)
                handler.post {
                    if (now == null || now == kind) return@post
                    kind = now
                    update()
                }
            }
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                manager.registerDefaultNetworkCallback(callback)
            } else {
                manager.registerNetworkCallback(
                    NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), callback
                )
            }
            this.callback = callback
        }.onFailure { Log.w(TAG, "Changes of network are not followed", it) }
    }

    /** Puts the apps that are blocked in the network of now in the VPN, and takes the others out. */
    private fun update() {
        if (isEnded) return
        if (!FirewallEngine.state(this).enabled) {
            shutdown()
            return
        }
        val (blocked, uids) = try {
            val apps = FirewallApps.load(this)
            val state = FirewallEngine.update(this) { it.reconciled(apps.uidOfPackage) }
            val packages = FirewallVpnPolicy.blockedPackages(state, apps.packages, kind, packageName, Process.myUid())
            packages to packages.mapNotNullTo(HashSet()) { apps.uidOfPackage[it] }
        } catch (e: Exception) {
            // It goes on with the ones of before: letting them out would be worse.
            Log.w(TAG, "The apps could not be read", e)
            return
        }
        if (blocked != tunnel?.packages.orEmpty()) {
            val old = tunnel
            tunnel = null
            if (blocked.isNotEmpty()) {
                // The new one replaces the old one: the apps are never let out in between.
                tunnel = runCatching { establish(blocked, uids) }.onFailure { Log.w(TAG, "No VPN", it) }.getOrNull()
                if (tunnel == null) {
                    old?.close()
                    FirewallEngine.onVpnRevoked(this)
                    shutdown()
                    return
                }
            }
            old?.close()
            Log.i(TAG, "network=$kind blocked=${blocked.size}")
        }
        runCatching { NotificationManagerCompat.from(this).notify(NotificationIds.FIREWALL, notification(blocked.size)) }
    }

    /** Writes down who wanted to talk with whom. In the thread of the tunnel, one packet at a time. */
    private inner class Watcher(private val uids: Set<Int>) {
        private val attempts = BlockedAttempts()

        fun onPacket(buffer: ByteArray, length: Int) {
            val now = System.currentTimeMillis()
            if (!attempts.mayLook(now)) return
            val packet = TunPacket.parse(buffer, length)?.takeIf { it.hasOneDestination } ?: return
            if (!attempts.isNew(packet, now)) return
            val event = FirewallEvent(now, ownerOf(packet), true, packet.proto, packet.remote, "tun", packet.host)
            FirewallEngine.recordBlocked(this@OmBlackholeVpnService, event)
        }

        /** Android tells it since version 10. Before, only with one app blocked is there no doubt. */
        private fun ownerOf(packet: TunPacket): Int {
            uids.singleOrNull()?.let { return it }
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || packet.sourcePort == 0) return FirewallEvent.NO_UID
            val manager = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val uid = runCatching {
                manager.getConnectionOwnerUid(
                    packet.protocol,
                    InetSocketAddress(InetAddress.getByAddress(packet.source), packet.sourcePort),
                    InetSocketAddress(InetAddress.getByAddress(packet.destination), packet.destinationPort)
                )
            }.getOrDefault(FirewallEvent.NO_UID)
            // Android itself asks for the names in the place of the apps.
            return if (uid in uids) uid else FirewallEvent.NO_UID
        }
    }

    private fun establish(packages: Set<String>, uids: Set<Int>): Tunnel? {
        val builder = Builder()
            .setSession(getString(R.string.om_fw_vpn_label))
            .setMtu(MTU)
            .addAddress("10.111.222.1", 32)
            .addAddress("fd00:6f6d:6677::1", 128)
            .addRoute("0.0.0.0", 0)
            .addRoute("::", 0)
            // Inside of it, so that not even the names that they look for get out.
            .addDnsServer("10.111.222.2")
            .setBlocking(false)
            .setConfigureIntent(openScreen())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) builder.setMetered(false)
        // Without any app in the list it would be for all of them.
        val added = packages.count { runCatching { builder.addAllowedApplication(it) }.isSuccess }
        if (added == 0) return null
        return Tunnel(builder.establish() ?: return null, packages, Watcher(uids)::onPacket).also { it.start() }
    }

    private fun notification(count: Int) = firewallNotificationTemplate.createBuilder(this)
        .setContentText(getString(R.string.om_fw_vpn_notification, count))
        .setContentIntent(openScreen())
        .build()

    private fun openScreen(): PendingIntent = PendingIntent.getActivity(
        this, 0, Intent(this, FirewallActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private fun shutdown() {
        isEnded = true
        if (instance === this) instance = null
        tunnel?.close()
        tunnel = null
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onRevoke() {
        handler.post {
            FirewallEngine.onVpnRevoked(this)
            shutdown()
        }
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        runCatching { unregisterReceiver(packageReceiver) }
        callback?.let { runCatching { (getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).unregisterNetworkCallback(it) } }
        handler.post {
            isEnded = true
            tunnel?.close()
            tunnel = null
        }
        thread.quitSafely()
        super.onDestroy()
    }

    /** Reads what comes in and forgets it. It sleeps while nothing comes. */
    private class Tunnel(
        private val descriptor: ParcelFileDescriptor,
        val packages: Set<String>,
        private val onPacket: (ByteArray, Int) -> Unit
    ) {
        // Closing one end wakes up the thread, which is the one that closes the VPN.
        private val pipe: Array<FileDescriptor> = Os.pipe()

        fun start() {
            Thread({
                val buffer = ByteArray(MTU)
                val tunnel = StructPollfd().apply {
                    fd = descriptor.fileDescriptor
                    events = OsConstants.POLLIN.toShort()
                }
                val end = StructPollfd().apply {
                    fd = pipe[0]
                    events = OsConstants.POLLIN.toShort()
                }
                try {
                    while (true) {
                        try {
                            Os.poll(arrayOf(tunnel, end), -1)
                        } catch (e: android.system.ErrnoException) {
                            if (e.errno == OsConstants.EINTR) continue
                            throw e
                        }
                        if (end.revents.toInt() != 0) break
                        if (tunnel.revents.toInt() and OsConstants.POLLIN == 0) break
                        val length = try {
                            Os.read(descriptor.fileDescriptor, buffer, 0, buffer.size)
                        } catch (e: android.system.ErrnoException) {
                            if (e.errno == OsConstants.EAGAIN || e.errno == OsConstants.EINTR) continue
                            throw e
                        }
                        if (length <= 0) break
                        dropped.addAndGet(length.toLong())
                        // Whatever is inside, the VPN goes on: without it the apps would get out.
                        runCatching { onPacket(buffer, length) }.onFailure { Log.w(TAG, "A packet was not read", it) }
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "The VPN ended", e)
                } finally {
                    runCatching { descriptor.close() }
                    runCatching { Os.close(pipe[0]) }
                }
            }, "OMFirewallDrain").start()
        }

        fun close() {
            runCatching { Os.close(pipe[1]) }
        }
    }

    companion object {
        private const val TAG = "OMFirewall"
        private const val MTU = 1500

        @Volatile
        private var instance: OmBlackholeVpnService? = null
        private val dropped = AtomicLong()

        val isRunning: Boolean
            get() = instance != null

        /** Since the app started. */
        val droppedBytes: Long
            get() = dropped.get()

        /** Starts it, or makes it follow the rules of now. */
        fun start(context: Context): Boolean = runCatching {
            ContextCompat.startForegroundService(context, Intent(context, OmBlackholeVpnService::class.java))
        }.onFailure { Log.w(TAG, "Not started", it) }.isSuccess

        /** Android is bound to it while there is a VPN: it only ends if the service itself closes it. */
        fun stop() {
            instance?.let { service -> service.handler.post { service.shutdown() } }
        }
    }
}
