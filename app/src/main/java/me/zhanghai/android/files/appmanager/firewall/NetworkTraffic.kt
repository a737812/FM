/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager.firewall

import android.app.usage.NetworkStats
import android.app.usage.NetworkStatsManager
import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import android.os.Process
import android.net.TrafficStats
import com.topjohnwu.superuser.Shell
import me.zhanghai.android.files.appmanager.running.RunningAppsLoader
import java.io.File

/**
 * Bytes of each app. Android keeps them for weeks and gives them with usage access; without it, with
 * root, they come from the counters of the kernel, which only tell what happens between two readings.
 */
object NetworkTraffic {
    enum class Source { ANDROID, COUNTERS, NONE }

    class Report(
        val window: TrafficWindow,
        val source: Source,
        /** Null: nothing in this phone counts what is blocked. */
        val blockedBytes: Long?
    )

    /** Blocking. Also leaves a reading in the history. */
    fun load(context: Context, windowMs: Long): Report {
        val now = System.currentTimeMillis()
        val hasAccess = RunningAppsLoader.hasUsageAccess(context)
        val counters = if (hasAccess) emptyMap() else readCounters()
        val (history, isBlockedKnown) = FirewallEngine.recordTraffic(context, counters)
        val measured = history.window(windowMs, now)
        val blocked = if (isBlockedKnown) measured.blockedBytes else null
        return when {
            hasAccess -> {
                val traffic = fromAndroid(context, now - windowMs, now)
                Report(TrafficWindow(traffic, measured.blockedBytes, now - windowMs), Source.ANDROID, blocked)
            }
            counters.isNotEmpty() -> Report(measured, Source.COUNTERS, blocked)
            else -> Report(measured, Source.NONE, blocked)
        }
    }

    private fun fromAndroid(context: Context, start: Long, end: Long): Map<Int, Traffic> {
        val manager = context.getSystemService(Context.NETWORK_STATS_SERVICE) as? NetworkStatsManager ?: return emptyMap()
        val result = HashMap<Int, Traffic>()
        @Suppress("DEPRECATION")
        for (type in listOf(ConnectivityManager.TYPE_WIFI, ConnectivityManager.TYPE_MOBILE)) {
            // Before Android 10 the mobile one needs to know the SIM card: then only Wi-Fi is counted.
            runCatching {
                val stats = manager.querySummary(type, null, start, end) ?: return@runCatching
                try {
                    val bucket = NetworkStats.Bucket()
                    while (stats.hasNextBucket()) {
                        stats.getNextBucket(bucket)
                        // Negative ones are removed apps and what is shared with other devices.
                        if (bucket.uid < 0) continue
                        result[bucket.uid] = (result[bucket.uid] ?: Traffic.NONE) + Traffic(bucket.rxBytes, bucket.txBytes)
                    }
                } finally {
                    stats.close()
                }
            }
        }
        return result
    }

    /** Since the phone started. Empty: they cannot be read. */
    private fun readCounters(): Map<Int, Traffic> {
        val isRoot = Shell.isAppGrantedRoot() == true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (!isRoot) return emptyMap()
            val lines = Shell.cmd("dumpsys netstats 2>/dev/null").exec().out
            return NetworkStatsAggregator.parseNetstatsCounters(lines.joinToString("\n"))
        }
        val text = if (isRoot) {
            Shell.cmd("cat $QTAGUID 2>/dev/null").exec().out.joinToString("\n")
        } else {
            runCatching { File(QTAGUID).readText() }.getOrDefault("")
        }
        // Without root the file only has what is of this app.
        return NetworkStatsAggregator.parseQtaguid(text).takeIf { it.keys.any { uid -> uid != Process.myUid() } }.orEmpty()
    }

    /** Of the whole phone since it started: free, and without any permission. */
    fun totalBytes(): Long =
        (TrafficStats.getTotalRxBytes().coerceAtLeast(0) + TrafficStats.getTotalTxBytes().coerceAtLeast(0))

    private const val QTAGUID = "/proc/net/xt_qtaguid/stats"
}
