/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager.firewall

import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/** The rules, the readings of traffic and the last events, in three small files of the app. Blocking. */
class FirewallRuleStore(private val folder: File) {
    private val rulesFile = File(folder, RULES_FILE)
    private val trafficFile = File(folder, TRAFFIC_FILE)
    private val eventsFile = File(folder, EVENTS_FILE)

    /** A file that is missing or damaged is a firewall that is off, never a crash. */
    @Synchronized
    fun load(): FirewallState = read(rulesFile)?.let { FirewallState.fromJson(it) } ?: FirewallState()

    @Synchronized
    @Throws(IOException::class)
    fun save(state: FirewallState) = write(rulesFile, state.toJson())

    @Synchronized
    fun loadTraffic(): TrafficHistory =
        read(trafficFile)?.let { runCatching { TrafficHistory.fromJson(it) }.getOrNull() } ?: TrafficHistory()

    @Synchronized
    @Throws(IOException::class)
    fun saveTraffic(history: TrafficHistory) = write(trafficFile, history.toJson())

    @Synchronized
    fun loadEvents(): FirewallEventLog =
        read(eventsFile)?.let { runCatching { FirewallEventLog.fromJson(it) }.getOrNull() } ?: FirewallEventLog()

    @Synchronized
    @Throws(IOException::class)
    fun saveEvents(log: FirewallEventLog) = write(eventsFile, log.toJson())

    private fun read(file: File): JSONObject? =
        runCatching { if (file.isFile) JSONObject(file.readText()) else null }.getOrNull()

    /** Either the old file or the new one is there, also if the phone turns off in the middle. */
    private fun write(file: File, json: JSONObject) {
        folder.mkdirs()
        val temporary = File(folder, "${file.name}.tmp")
        try {
            FileOutputStream(temporary).use {
                it.write(json.toString().toByteArray())
                it.fd.sync()
            }
            if (!temporary.renameTo(file)) throw IOException("Cannot replace ${file.name}")
        } finally {
            temporary.delete()
        }
    }

    companion object {
        const val RULES_FILE = "om_firewall_rules.json"
        const val TRAFFIC_FILE = "om_firewall_traffic.json"
        const val EVENTS_FILE = "om_firewall_events.json"
    }
}
