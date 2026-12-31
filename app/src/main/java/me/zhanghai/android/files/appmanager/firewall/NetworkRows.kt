/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager.firewall

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.text.format.DateUtils
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import me.zhanghai.android.files.R
import me.zhanghai.android.files.databinding.ItemNetworkEventBinding
import me.zhanghai.android.files.databinding.ItemNetworkSocketBinding
import me.zhanghai.android.files.file.formatBinaryFileSize
import me.zhanghai.android.files.theme.custom.OpenManagerPalette
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The country as it is read, or null if it is not known. */
internal fun placeName(country: String?): String? =
    if (country == null || country == IpCountryLookup.LAN) country else IpCountryLookup.name(country)

/**
 * What goes under the name [host] of a computer: whose it is, its address "ip:port", where it is and
 * what it is for. Without a name, the address is already the title.
 */
internal fun endpointDetails(context: Context, host: String?, destination: String, port: Int, proto: String): String = listOfNotNull(
    IpHostResolver.provider(host), destination.takeIf { !host.isNullOrEmpty() },
    placeName(IpCountryLookup.get(context).countryOf(LiveSocket.plainAddress(destination))),
    NetworkStatsAggregator.service(port, proto)
).joinToString(" · ")

/** Looks for the names of [addresses], unless the person does not want anything to be asked. */
internal fun requestNames(context: Context, addresses: Collection<String>) {
    if (!NetworkIntelClient.isOfflineMode(context)) IpHostResolver.instance.request(addresses)
}

/** A connection ready to be shown. [title]: its app, or its program. [name]: the one of its address, if it is known. */
internal data class ConnectionRow(val info: ConnectionInfo, val title: String, val name: String?) {
    companion object {
        fun of(info: ConnectionInfo, appName: String) = ConnectionRow(
            info, info.elfLabel ?: appName, if (info.host.isEmpty()) IpHostResolver.instance.hostOf(info.address) else null
        )
    }
}

internal fun ConnectionStatus.label(): Int = when (this) {
    ConnectionStatus.ACTIVE -> R.string.om_net_status_active
    ConnectionStatus.CLOSED -> R.string.om_net_status_closed
    ConnectionStatus.BLOCKED -> R.string.om_fw_state_blocked
    ConnectionStatus.ALLOWED -> R.string.om_fw_state_allowed
}

internal fun ConnectionStatus.color(palette: OpenManagerPalette): Int = when (this) {
    ConnectionStatus.ACTIVE, ConnectionStatus.ALLOWED -> FirewallUi.allowedColor(palette)
    ConnectionStatus.CLOSED -> palette.textSecondary
    ConnectionStatus.BLOCKED -> FirewallUi.blockedColor(palette)
}

/** The icon of the app of [info], or the one of the programs that are not apps. */
internal fun showConnectionIcon(scope: CoroutineScope, view: ImageView, info: ConnectionInfo, app: NetworkApp?): Job? {
    if (info.elfLabel == null) return FirewallUi.showIcon(scope, view, app)
    view.imageTintList = null
    // The one of an app may still be on its way.
    view.tag = null
    view.setImageResource(R.drawable.ic_exec_elf_generic)
    return null
}

/** The title of a part of a list, or a line that explains something in it. */
internal class NetworkTextHolder(val view: TextView) : RecyclerView.ViewHolder(view) {
    companion object {
        fun create(context: Context, palette: OpenManagerPalette, isHeader: Boolean) = NetworkTextHolder(TextView(context).apply {
            textSize = 13f
            setTextColor(if (isHeader) palette.accentColor else palette.textSecondary)
            typeface = if (isHeader) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            val side = FirewallUi.dp(context, 16)
            setPadding(side, FirewallUi.dp(context, if (isHeader) 14 else 6), side, FirewallUi.dp(context, if (isHeader) 4 else 10))
            layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        })
    }
}

/** A connection, open or of before: whose it is, what it talks, with whom, and how and when it went. */
internal class NetworkConnectionHolder private constructor(
    root: View, private val item: ItemNetworkEventBinding, private val palette: OpenManagerPalette
) : RecyclerView.ViewHolder(root) {
    private var iconJob: Job? = null
    private val clock = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    /** [onOpen] gets whether the person also wants to know about the address. */
    fun show(row: ConnectionRow, app: NetworkApp?, scope: CoroutineScope, onOpen: (Boolean) -> Unit) {
        val context = itemView.context
        val info = row.info
        iconJob?.cancel()
        iconJob = showConnectionIcon(scope, item.ivIcon, info, app)
        item.tvTitle.text = row.title
        item.tvService.text = info.service
        item.tvFlag.text = IpCountryLookup.flag(IpCountryLookup.get(context).countryOf(info.address))
        item.tvTarget.text = info.target(row.name)
        item.tvStatus.setText(info.status.label())
        item.tvStatus.setTextColor(info.status.color(palette))
        item.tvTime.isVisible = info.time > 0
        if (info.time > 0) item.tvTime.text = timeText(context, info.time)
        item.tvBytes.isVisible = info.bytes > 0
        if (info.bytes > 0) item.tvBytes.text = formatBinaryFileSize(info.bytes)
        itemView.setOnClickListener { onOpen(false) }
        item.btnInspect.setOnClickListener { onOpen(true) }
    }

    /** The hour, under its day if it is not today. */
    private fun timeText(context: Context, time: Long): String {
        val hour = clock.format(Date(time))
        if (DateUtils.isToday(time)) return hour
        val flags = DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_NO_YEAR or DateUtils.FORMAT_ABBREV_ALL
        return DateUtils.formatDateTime(context, time, flags) + "\n" + hour
    }

    fun recycle() {
        iconJob?.cancel()
    }

    companion object {
        /** [isCard]: in its own box, and not one more of a list. */
        fun create(parent: ViewGroup, palette: OpenManagerPalette, isCard: Boolean = false): NetworkConnectionHolder {
            val context = parent.context
            val inflater = LayoutInflater.from(context)
            val card = if (isCard) ItemNetworkSocketBinding.inflate(inflater, parent, false) else null
            val item = card?.row ?: ItemNetworkEventBinding.inflate(inflater, parent, false)
            if (card != null) {
                item.root.background = null
                card.root.background =
                    FirewallUi.box(context, palette, palette.cardBg, palette.dividerLineColor, FirewallUi.dp(context, 1).coerceAtLeast(1))
            }
            item.tvTitle.setTextColor(palette.textPrimary)
            item.tvService.setTextColor(palette.textSecondary)
            item.tvTarget.setTextColor(palette.textPrimary)
            item.tvTime.setTextColor(palette.textSecondary)
            item.tvBytes.setTextColor(palette.textSecondary)
            item.btnInspect.imageTintList = ColorStateList.valueOf(ColorUtils.setAlphaComponent(palette.iconTint, 0xA0))
            return NetworkConnectionHolder(card?.root ?: item.root, item, palette)
        }
    }
}
