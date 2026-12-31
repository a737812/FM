/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.mcp

import android.app.Activity
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PersistableBundle
import android.text.InputFilter
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.lifecycle.Observer
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import me.zhanghai.android.files.extensions.OmPluginService
import me.zhanghai.android.files.extensions.PluginScreen
import java.text.DateFormat
import java.util.Date
import java.util.UUID

/** Turning the server on, who can connect to it and with what permission, and what they did. */
class McpScreen : PluginScreen {
    private lateinit var host: PluginScreen.Host
    private lateinit var activity: Activity
    private lateinit var store: McpStore
    private var shown = 0
    /** Back here, or after a question: with what they have done meanwhile. */
    private val focus = ViewTreeObserver.OnWindowFocusChangeListener { hasFocus -> if (hasFocus && shown != store.changes) show() }
    private val observer = Observer<OmPluginService.Status> { show() }

    override fun open(host: PluginScreen.Host) {
        this.host = host
        activity = host.activity()
        store = McpStore.get(activity)
        OmPluginService.status.observeForever(observer)
        activity.window.decorView.viewTreeObserver.addOnWindowFocusChangeListener(focus)
    }

    override fun close() {
        OmPluginService.status.removeObserver(observer)
        activity.window.decorView.viewTreeObserver.removeOnWindowFocusChangeListener(focus)
    }

    private fun show() {
        val status = OmPluginService.status.value!!
        host.clear()
        val isRunning = McpStore.isRunning()
        when {
            isRunning -> host.card(PluginScreen.GOOD, Texts.ON.get(), McpService.address(activity))
            status.pluginId == McpStore.PLUGIN_ID -> host.busy(Texts.STARTING.get())
            else -> host.card(if (status.error != null) PluginScreen.BAD else PluginScreen.PLAIN, Texts.OFF.get(), status.error ?: Texts.ABOUT.get())
        }
        val views = McpViews(activity)
        host.view(
            views.buttons(
                if (isRunning) views.button(McpIcon.POWER, Texts.TURN_OFF.get()) { OmPluginService.stop(activity) }
                else views.button(McpIcon.POWER, Texts.TURN_ON.get(), true) { turnOn() }
            )
        )

        host.heading(Texts.WHERE.get())
        host.view(
            views.card(
                views.option(McpIcon.USB, Texts.USB_TITLE.get(), Texts.ON_USB.get(), !store.isOnNetwork) { changeNetwork(false, isRunning) },
                views.option(McpIcon.WIFI, Texts.WIFI_TITLE.get(), Texts.ON_NETWORK.get(), store.isOnNetwork) { changeNetwork(true, isRunning) }
            )
        )

        host.heading(Texts.PROGRAMS.get())
        if (store.clients.isEmpty()) host.card(PluginScreen.PLAIN, "", Texts.NO_PROGRAMS.get())
        for (client in store.clients) host.view(clientCard(views, client))
        host.view(views.buttons(views.button(McpIcon.ADD, Texts.ADD.get(), isRunning && store.clients.isEmpty()) { edit(null) }))

        val log = store.log(30)
        shown = store.changes
        if (!isRunning && log.isEmpty()) return
        host.heading(Texts.DONE.get())
        if (log.isEmpty()) {
            host.card(PluginScreen.PLAIN, "", Texts.NOTHING_DONE.get())
            host.view(views.buttons(views.button(McpIcon.REFRESH, Texts.REFRESH.get()) { show() }))
            return
        }
        val format = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM)
        host.table(*log.flatMap { e ->
            val end = when (e.outcome) {
                McpProtocol.Outcome.DONE -> ""
                McpProtocol.Outcome.FAILED -> " · " + Texts.FAILED.get()
                McpProtocol.Outcome.REFUSED -> " · " + Texts.REFUSED.get()
            }
            listOf("${format.format(Date(e.time))} · ${e.client}$end", (e.tool + " " + McpService.readable(e.summary).take(300)).trim())
        }.toTypedArray())
        host.view(
            views.buttons(
                views.button(McpIcon.REFRESH, Texts.REFRESH.get()) { show() },
                views.button(McpIcon.REMOVE, Texts.CLEAR.get()) {
                    store.clearLog()
                    show()
                }
            )
        )
    }

    private fun turnOn() {
        // Without them nothing could be asked with the screen of another app in front.
        if (Build.VERSION.SDK_INT >= 33 && activity.checkSelfPermission(NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) activity.requestPermissions(arrayOf(NOTIFICATIONS), 1)
        OmPluginService.start(activity, McpStore.PLUGIN_ID)
        if (store.clients.isEmpty()) edit(null)
    }

    private fun changeNetwork(isOnNetwork: Boolean, isRunning: Boolean) {
        fun change() {
            store.setOnNetwork(isOnNetwork)
            if (isRunning) restart() else show()
        }
        if (!isOnNetwork) change() else MaterialAlertDialogBuilder(activity).setTitle(Texts.USE_NETWORK.get()).setMessage(Texts.NETWORK_WARNING.get())
            .setPositiveButton(android.R.string.ok) { _, _ -> change() }.setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun restart() {
        OmPluginService.stop(activity)
        // Once the port is free.
        activity.window.decorView.postDelayed({ if (!activity.isFinishing) OmPluginService.start(activity, McpStore.PLUGIN_ID) }, 700)
    }

    /** Keeps [client], and if [isStrict] leaves only the phone and USB, for all of them: at once, also if it is on. */
    private fun save(client: McpClient, isStrict: Boolean) {
        val mustRestart = isStrict && store.isOnNetwork && McpStore.isRunning()
        store.put(client, isStrict)
        show()
        if (mustRestart) restart()
        if (isStrict) host.toast(Texts.STRICT_SAVED.get(client.name))
    }

    /** Who it is, what it can do and what can be done with it. */
    private fun clientCard(views: McpViews, client: McpClient): LinearLayout {
        val card = views.card(views.row(McpIcon.ASSISTANT, client.name, null))
        val isStrict = client.isStrict && !store.isOnNetwork
        if (isStrict) card.addView(views.line(McpIcon.LOCK, Texts.STRICT.get(), views.palette.accentColor))
        val given = listOf(McpAccess.CHANGE, McpAccess.READ).associateWith { access -> McpGroup.entries.filter { client.access[it] == access } }
        for ((access, groups) in given) {
            if (groups.isNotEmpty()) card.addView(views.line(McpIcon.of(access), Texts.of(access).get() + ": " + groups.joinToString(", ") { Texts.of(it).get() }))
        }
        if (given.values.all { it.isEmpty() }) card.addView(views.line(McpIcon.NONE, Texts.NOTHING.get()))
        if (client.canUseRoot) card.addView(views.line(McpIcon.ROOT, Texts.WITH_ROOT.get()))
        if (!client.asksDestructive) card.addView(views.line(McpIcon.WARNING, Texts.WITHOUT_ASKING.get(), views.palette.textPrimary))
        val buttons = views.buttons(
            views.button(McpIcon.CHANGE, Texts.PERMISSIONS.get()) { edit(client) },
            views.button(McpIcon.REMOVE, Texts.REMOVE.get()) { remove(client) }
        )
        if (!isStrict) buttons.addView(views.button(McpIcon.LOCK, Texts.STRICT.get()) { save(client.strict(), true) })
        card.addView(buttons)
        return card
    }

    private fun dp(value: Int) = (value * activity.resources.displayMetrics.density).toInt()

    /** A new one when [client] is null. */
    private fun edit(client: McpClient?) {
        val access = McpGroup.entries.associateWithTo(LinkedHashMap()) { group ->
            client?.access?.get(group) ?: if (group in OFF_AT_FIRST) McpAccess.NONE else McpAccess.READ
        }
        val name = EditText(activity).apply {
            hint = Texts.NAME.get()
            setSingleLine()
            filters = arrayOf(InputFilter.LengthFilter(40))
            setText(client?.name ?: "Claude Code")
        }
        var canUseRoot = client?.canUseRoot == true
        var asksDestructive = client?.asksDestructive != false
        // Chosen here with its button, and nothing else touched since then.
        var isStrict = false
        val views = McpViews(activity)
        val strict = views.column()
        val options = views.column()
        val form = views.column(name, strict, options).apply { setPadding(dp(24), dp(8), dp(24), dp(8)) }
        fun fill() {
            strict.removeAllViews()
            if (isStrict) strict.addView(views.row(McpIcon.LOCK, Texts.STRICT_CHOSEN.get(), Texts.STRICT_D.get()))
            else {
                strict.addView(views.buttons(views.button(McpIcon.LOCK, Texts.STRICT.get()) {
                    access.putAll(McpClient.STRICT)
                    asksDestructive = true
                    isStrict = true
                    fill()
                }))
                strict.addView(views.text(Texts.STRICT_D.get(), 12.5f).apply { setPadding(0, dp(6), 0, 0) })
            }
            options.removeAllViews()
            fun changed() {
                if (!isStrict) return
                isStrict = false
                // Not while it is being touched.
                options.post { fill() }
            }
            options.addView(views.heading(Texts.CAN.get()))
            for (group in McpGroup.entries) {
                options.addView(views.row(McpIcon.of(group), Texts.of(group).get(), Texts.detailOf(group).get()))
                options.addView(views.choices(Texts.of(group).get(), choicesOf(group), access.getValue(group)) {
                    access[group] = it
                    changed()
                })
            }
            options.addView(views.heading(Texts.SAFETY.get()))
            options.addView(views.switch(McpIcon.ASKS, Texts.ASKS.get(), Texts.ASKS_D.get(), asksDestructive) {
                asksDestructive = it
                changed()
            })
            options.addView(views.switch(McpIcon.ROOT, Texts.ROOT.get(), Texts.ROOT_D.get(), canUseRoot) { canUseRoot = it })
        }
        fill()
        MaterialAlertDialogBuilder(activity).setTitle((if (client == null) Texts.ADD else Texts.PERMISSIONS).get())
            .setView(ScrollView(activity).apply { addView(form) })
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val key = if (client == null) McpClient.newKey() else null
                save(
                    McpClient(
                        client?.id ?: UUID.randomUUID().toString(), name.text.toString().trim().ifEmpty { "Claude Code" }, key?.let { McpClient.hash(it) } ?: client!!.keyHash,
                        access, canUseRoot, asksDestructive
                    ), isStrict
                )
                if (key != null) showKey(key)
            }.show()
    }

    /** Of what does not change anything it is only yes or no, and the terminal cannot only see. */
    private fun choicesOf(group: McpGroup): List<McpViews.Choice<McpAccess>> {
        val steps = if (group in ONLY_READ) listOf(McpAccess.NONE, McpAccess.READ) else if (group == McpGroup.TERMINAL) listOf(McpAccess.NONE, McpAccess.CHANGE) else McpAccess.entries
        return steps.map {
            if (group == McpGroup.TERMINAL && it == McpAccess.CHANGE) McpViews.Choice(it, McpIcon.ALLOW, Texts.ALLOW.get())
            else McpViews.Choice(it, McpIcon.of(it), Texts.of(it).get())
        }
    }

    /** The only time it is seen: the phone does not keep it. */
    private fun showKey(key: String) {
        val url = McpService.address(activity)
        val name = "openmanager-" + McpService.device
        val header = "\"Authorization\": \"Bearer $key\""
        val ways = arrayOf(
            "Claude Code" to "claude mcp add --transport http $name $url --header \"Authorization: Bearer $key\"",
            "OpenCode" to "\"mcp\": {\n  \"$name\": {\n    \"type\": \"remote\",\n    \"url\": \"$url\",\n    \"headers\": { $header }\n  }\n}",
            "mcpServers (JSON)" to "\"mcpServers\": {\n  \"$name\": {\n    \"type\": \"http\",\n    \"url\": \"$url\",\n    \"headers\": { $header }\n  }\n}",
            Texts.ONLY_KEY.get() to key
        )
        val message = TextView(activity).apply {
            text = Texts.KEY_ONCE.get() + if (store.isOnNetwork) "" else "\n\n" + Texts.USB_HOW.get("adb forward tcp:${McpService.PORT} tcp:${McpService.PORT}")
            setTextIsSelectable(true)
            setPadding(dp(24), dp(8), dp(24), dp(4))
        }
        val views = McpViews(activity)
        val form = views.column(message)
        for ((label, text) in ways) {
            val button = views.button(McpIcon.COPY, Texts.COPY_FOR.get(label)) { copy(text) }
            form.addView(button, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                setMargins(dp(24), dp(8), dp(24), 0)
            })
        }
        MaterialAlertDialogBuilder(activity).setTitle(Texts.CONNECT.get()).setView(ScrollView(activity).apply { addView(form) })
            .setCancelable(false).setPositiveButton(android.R.string.ok, null).show()
    }

    private fun copy(text: String) {
        val clip = ClipData.newPlainText("MCP", text)
        // Android does not show it on the screen.
        if (Build.VERSION.SDK_INT >= 33) clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
        (activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(clip)
        host.toast(Texts.COPIED.get())
    }

    private fun remove(client: McpClient) {
        MaterialAlertDialogBuilder(activity).setTitle(client.name).setMessage(Texts.REMOVE_ASK.get())
            .setPositiveButton(Texts.REMOVE.get()) { _, _ ->
                store.remove(client.id)
                show()
            }.setNegativeButton(android.R.string.cancel, null).show()
    }

    companion object {
        private const val NOTIFICATIONS = "android.permission.POST_NOTIFICATIONS"
        private val ONLY_READ = setOf(McpGroup.KERNEL, McpGroup.MEMORY)
        /** The memory of an app has what the person writes in it, also their passwords. */
        private val OFF_AT_FIRST = setOf(McpGroup.TERMINAL, McpGroup.MEMORY)
    }
}
