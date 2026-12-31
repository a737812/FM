/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.webaccess

import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.NotificationIds
import me.zhanghai.android.files.app.wifiManager
import me.zhanghai.android.files.compat.mainExecutorCompat
import me.zhanghai.android.files.compat.stopForegroundCompat
import me.zhanghai.android.files.util.NotificationChannelTemplate
import me.zhanghai.android.files.util.NotificationTemplate
import me.zhanghai.android.files.util.WakeWifiLock
import me.zhanghai.android.files.util.getLocalAddress
import java.io.File
import java.net.InetAddress
import java.util.concurrent.Executors

val webAccessNotificationTemplate =
    NotificationTemplate(
        NotificationChannelTemplate(
            "web_access",
            R.string.om_web_access_channel,
            NotificationManagerCompat.IMPORTANCE_LOW,
            showBadge = false
        ),
        colorRes = R.color.color_primary,
        smallIcon = R.drawable.notification_icon,
        contentTitleRes = R.string.om_web_access_title,
        ongoing = true,
        onlyAlertOnce = true,
        category = NotificationCompat.CATEGORY_SERVICE,
        priority = NotificationCompat.PRIORITY_LOW
    )

/** Keeps the browser access running in the background until the user stops it. */
class WebAccessService : Service() {

    data class Status(
        val running: Boolean = false,
        val url: String? = null,
        val code: String? = null,
        val locked: Boolean = false,
        val error: String? = null,
        /** The only files that can be seen, or null for all the storage. */
        val shared: List<String>? = null,
        /** One for each network the phone is in, [url] being the first one. */
        val links: List<Link> = emptyList(),
        val hotspot: HotspotState = HotspotState()
    ) {
        /** The address with the code, to open directly (copied or shared on purpose by the user). */
        val directLink: String? get() = if (url != null) directLink(url) else null

        fun directLink(url: String): String? = if (code != null) "$url/?k=$code" else null
    }

    data class Link(val url: String, val kind: WebAccessAddresses.Kind)

    data class HotspotState(
        val isStarting: Boolean = false,
        val hasFailed: Boolean = false,
        /** Null when there is no hotspot of the app. */
        val name: String? = null,
        val password: String? = null
    )

    private val executor = Executors.newSingleThreadExecutor()
    @Volatile
    private var server: WebAccessServer? = null
    @Volatile
    private var destroyed = false
    private lateinit var wakeWifiLock: WakeWifiLock

    /** The chat of [server]. */
    private var openedChat: WebChat? = null

    // Only on the main thread.
    private val handler = Handler(Looper.getMainLooper())
    private val linksRunnable = Runnable { updateLinks() }
    private var hotspot: WebAccessHotspot? = null
    private var hotspotState = HotspotState()

    override fun onCreate() {
        super.onCreate()
        instance = this
        wakeWifiLock = WakeWifiLock(WebAccessService::class.java.simpleName)
        wakeWifiLock.isAcquired = true
        startForeground(NotificationIds.WEB_ACCESS, buildNotification(Status()))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        val shared = intent?.getStringArrayListExtra(EXTRA_SHARED)
        // The address of what was shared before is no longer the one to show.
        if (shared != null) {
            handler.removeCallbacks(linksRunnable)
            _status.value = Status(hotspot = hotspotState)
        }
        executor.execute {
            // Opening the screen again does not change the code. Other files do.
            if (server != null && shared == null) return@execute
            server?.stop()
            server = null
            // Who gets some files must not read what was written before.
            closeChat()
            startServer(shared)
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        super.onDestroy()
        destroyed = true
        if (instance === this) instance = null
        handler.removeCallbacks(linksRunnable)
        stopHotspot()
        // Same thread as the start, so a server still starting is stopped too.
        executor.execute {
            server?.stop()
            server = null
            closeChat()
        }
        executor.shutdown()
        wakeWifiLock.isAcquired = false
        stopForegroundCompat(ServiceCompat.STOP_FOREGROUND_REMOVE)
        _status.value = Status()
    }

    private fun startServer(shared: List<String>?) {
        val status = try {
            val index = assets.open("om_web/index.html").use { it.readBytes().toString(Charsets.UTF_8) }
            val code = WebAccessServer.newCode()
            val device = listOfNotNull(Build.MANUFACTURER?.replaceFirstChar { it.uppercase() }, Build.MODEL)
                .distinct().joinToString(" ")
            @Suppress("DEPRECATION")
            val root = shared?.let { File(it.first()).parentFile } ?: Environment.getExternalStorageDirectory()
            // "Nothing can be changed" when only some files are shared: no files are taken either.
            val newChat = WebChat(if (shared == null) receivedFolder else null)
            val webServer = WebAccessServer(
                root, code, index, device, shared?.mapTo(HashSet()) { File(it).name }, newChat
            )
            webServer.onLocked = { mainExecutorCompat.execute { publish(_status.value!!.copy(locked = true)) } }
            webServer.start()
            server = webServer
            if (destroyed) {
                webServer.stop()
                server = null
                return
            }
            openChat(newChat)
            val links = findLinks(webServer.port)
            Status(running = true, url = links.firstOrNull()?.url, code = code, shared = shared, links = links)
        } catch (e: Exception) {
            Status(error = e.message ?: e.toString())
        }
        mainExecutorCompat.execute {
            if (destroyed) return@execute
            publish(status.copy(hotspot = hotspotState))
            if (status.running) handler.postDelayed(linksRunnable, LINKS_INTERVAL_MILLIS) else stopSelf()
        }
    }

    private fun findLinks(port: Int): List<Link> {
        @Suppress("DEPRECATION")
        val wifiAddress = runCatching { wifiManager.connectionInfo?.ipAddress }.getOrNull() ?: 0
        val local = InetAddress::class.getLocalAddress()?.hostAddress
        val addresses = WebAccessAddresses.find(if (wifiAddress != 0) local else null)
        if (addresses.isEmpty() && local != null) {
            return listOf(Link("http://$local:$port", WebAccessAddresses.Kind.OTHER))
        }
        return addresses.map { Link("http://${it.host}:$port", it.kind) }
    }

    /** The phone joins and leaves networks, and its hotspot goes on and off, while this runs. */
    private fun updateLinks() {
        handler.removeCallbacks(linksRunnable)
        if (destroyed) return
        executor.execute {
            val port = server?.port ?: return@execute
            val links = findLinks(port)
            handler.post {
                val status = _status.value
                if (destroyed || status?.running != true) return@post
                if (links != status.links) publish(status.copy(url = links.firstOrNull()?.url, links = links))
                handler.removeCallbacks(linksRunnable)
                handler.postDelayed(linksRunnable, LINKS_INTERVAL_MILLIS)
            }
        }
    }

    private fun startHotspot() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val hotspot = hotspot ?: WebAccessHotspot { state ->
            hotspotState = HotspotState(
                isStarting = state.phase == WebAccessHotspot.Phase.STARTING,
                hasFailed = state.phase == WebAccessHotspot.Phase.FAILED,
                name = state.name.takeIf { state.phase == WebAccessHotspot.Phase.ON },
                password = state.password
            )
            if (!destroyed) {
                _status.value?.let { publish(it.copy(hotspot = hotspotState)) }
                // Its address takes a moment to be there.
                handler.removeCallbacks(linksRunnable)
                handler.postDelayed(linksRunnable, HOTSPOT_LINK_DELAY_MILLIS)
            }
        }.also { this.hotspot = it }
        hotspot.start()
    }

    private fun stopHotspot() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) hotspot?.stop()
    }

    private fun openChat(chat: WebChat) {
        openedChat = chat
        chat.onMessage = { mainExecutorCompat.execute { if (WebAccessService.chat === chat) showMessages() } }
        mainExecutorCompat.execute { setChat(chat) }
    }

    private fun closeChat() {
        val closed = openedChat ?: return
        openedChat = null
        closed.clear()
        // Not the one of a service started again meanwhile.
        mainExecutorCompat.execute { if (chat === closed) setChat(null) }
    }

    private fun setChat(newChat: WebChat?) {
        chat = newChat
        seenMessage = 0
        _messages.value = newChat?.after(0).orEmpty()
    }

    private fun showMessages() {
        _messages.value = chat?.after(0).orEmpty()
        val status = _status.value
        if (status?.running == true && !destroyed) publish(status)
    }

    private fun publish(status: Status) {
        _status.value = status
        // Calling it again just updates the notification (no extra permission needed).
        if (status.running && !destroyed) startForeground(NotificationIds.WEB_ACCESS, buildNotification(status))
    }

    private fun buildNotification(status: Status): android.app.Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, WebAccessActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, WebAccessService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val title = if (status.shared == null) getString(R.string.om_web_access_title)
        else getString(R.string.om_web_share_active_format, sharedNames(status.shared))
        val text = when {
            status.locked -> getString(R.string.om_web_access_locked)
            status.url != null -> getString(R.string.om_web_access_notification_text, status.url, status.code)
            status.running -> getString(R.string.om_web_access_no_network)
            else -> getString(R.string.om_web_access_starting)
        }
        val unread = unreadMessages
        val details = if (unread == 0) text else getString(R.string.om_web_chat_unread, unread) + "\n" + text
        return webAccessNotificationTemplate.createBuilder(this)
            .setContentTitle(title)
            .setContentText(details)
            .setStyle(NotificationCompat.BigTextStyle().bigText(details))
            .setContentIntent(open)
            .addAction(R.drawable.stop_icon_white_24dp, getString(R.string.stop), stop)
            .build()
    }

    companion object {
        const val ACTION_STOP = "me.zhanghai.android.files.webaccess.action.STOP"

        private val _status = MutableLiveData(Status())
        val status: LiveData<Status> get() = _status

        private const val LINKS_INTERVAL_MILLIS = 4000L
        private const val HOTSPOT_LINK_DELAY_MILLIS = 700L

        /** The one running, only used on the main thread. */
        private var instance: WebAccessService? = null

        /** What is being talked with the browsers, or null while the access is off. Main thread. */
        var chat: WebChat? = null
            private set

        private val _messages = MutableLiveData<List<WebChat.Message>>(emptyList())
        val messages: LiveData<List<WebChat.Message>> get() = _messages

        /** The last message the user had on screen. */
        private var seenMessage = 0L

        val unreadMessages: Int
            get() = _messages.value.orEmpty().count { !it.fromPhone && it.id > seenMessage }

        fun markMessagesSeen() {
            val last = _messages.value?.lastOrNull()?.id ?: return
            if (last <= seenMessage) return
            seenMessage = last
            // The notification and the screens say how many are unread.
            instance?.showMessages()
        }

        /** Where the files sent from a browser go. */
        @Suppress("DEPRECATION")
        val receivedFolder: File
            get() = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "OpenManager"
            )

        private const val EXTRA_SHARED = "me.zhanghai.android.files.webaccess.extra.SHARED"

        /** [shared]: files and folders of the same folder, or null for all the storage. */
        fun start(context: Context, shared: List<String>? = null) {
            ContextCompat.startForegroundService(
                context, Intent(context, WebAccessService::class.java).apply {
                    if (shared != null) putStringArrayListExtra(EXTRA_SHARED, ArrayList(shared))
                }
            )
        }

        fun sharedNames(shared: List<String>): String =
            File(shared.first()).name + if (shared.size > 1) " +${shared.size - 1}" else ""

        /** Only while the access is on, and with what [WebAccessHotspotSupport] says. */
        fun startHotspot() {
            if (_status.value?.running == true) instance?.startHotspot()
        }

        fun stopHotspot() {
            instance?.stopHotspot()
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, WebAccessService::class.java))
        }
    }
}
