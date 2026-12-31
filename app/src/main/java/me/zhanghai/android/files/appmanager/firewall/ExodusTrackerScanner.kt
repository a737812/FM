/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager.firewall

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipFile

/** One of the trackers that Exodus Privacy knows. [codeSignature] is as they write it: "com.one.|com.other." */
data class TrackerSignature(
    val id: String,
    val name: String,
    val categories: List<String>,
    val codeSignature: String,
    val website: String
)

/** With a [signatureCount] of 0 nothing was looked for: the list of trackers was never downloaded. */
data class AppTrackerScanResult(
    val packageName: String,
    val trackers: List<TrackerSignature>,
    val signatureCount: Int,
    val dbUpdatedAt: Long
)

/** Looks for many classes at once in the bytes of a DEX. It can be used for many files, also at the same time. */
class TrackerMatcher(signatures: List<TrackerSignature>) {
    /** Those that can be looked for. */
    val signatures: List<TrackerSignature> = signatures.filter { ExodusTrackerScanner.prefixes(it.codeSignature).isNotEmpty() }

    // A tree of bytes: the first one of those that follow each one, and the next one at its side. 0 is none.
    private var bytes = ByteArray(1024)
    private var children = IntArray(1024)
    private var siblings = IntArray(1024)
    private var size = 1

    /** The signatures that end at each byte. */
    private val ends: Array<IntArray?>

    init {
        val endings = HashMap<Int, ArrayList<Int>>()
        this.signatures.forEachIndexed { index, signature ->
            for (prefix in ExodusTrackerScanner.prefixes(signature.codeSignature)) {
                var node = 0
                for (byte in prefix.toByteArray()) {
                    val old = next(node, byte)
                    node = if (old != 0) old else add(node, byte)
                }
                endings.getOrPut(node) { ArrayList(1) }.add(index)
            }
        }
        ends = arrayOfNulls(size)
        for ((node, indexes) in endings) ends[node] = indexes.toIntArray()
    }

    private fun next(node: Int, byte: Byte): Int {
        var child = children[node]
        while (child != 0 && bytes[child] != byte) child = siblings[child]
        return child
    }

    private fun add(node: Int, byte: Byte): Int {
        if (size == bytes.size) {
            bytes = bytes.copyOf(size * 2)
            children = children.copyOf(size * 2)
            siblings = siblings.copyOf(size * 2)
        }
        bytes[size] = byte
        siblings[size] = children[node]
        children[node] = size
        return size++
    }

    /**
     * Reads one DEX in pieces. Its strings are one after another, each one with its length before and a
     * zero after it, so a class can only start there. What is not a string starts nothing that matters.
     */
    inner class Scan {
        private val found = java.util.BitSet()
        private var state = LENGTH
        private var node = 0

        fun feed(buffer: ByteArray, count: Int) {
            for (i in 0 until count) {
                val byte = buffer[i]
                if (state == LENGTH) {
                    // It takes more than one byte if it is long: all but the last one have the first bit.
                    if (byte >= 0) {
                        state = TEXT
                        node = 0
                    }
                } else if (byte == ZERO) {
                    state = LENGTH
                } else if (state == TEXT) {
                    node = next(node, byte)
                    if (node == 0) state = SKIP else ends[node]?.forEach { found.set(it) }
                }
            }
        }

        /** Reads until the end. [onRead] may throw to stop it. */
        fun feed(input: InputStream, onRead: () -> Unit = {}) {
            state = LENGTH
            val buffer = ByteArray(BUFFER_SIZE)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                onRead()
                feed(buffer, count)
            }
        }

        /** By name. */
        fun result(): List<TrackerSignature> =
            signatures.filterIndexed { index, _ -> found[index] }.sortedBy { it.name.lowercase() }
    }

    private companion object {
        const val SKIP = 0
        const val LENGTH = 1
        const val TEXT = 2
        const val ZERO: Byte = 0
        const val BUFFER_SIZE = 64 * 1024
    }
}

/**
 * Which trackers an app has inside, as Exodus Privacy says but all in the phone: from Internet only
 * comes the list of trackers, and nobody is told which apps there are. It finds the classes that the
 * app names, so one that it only mentions counts too.
 */
object ExodusTrackerScanner {
    private const val TAG = "OMFirewall"
    private const val TRACKERS_URL = "https://reports.exodus-privacy.eu.org/api/trackers"
    private const val META_ID = "exodus_trackers"
    const val DB_TTL_MS = 7 * 24 * 60 * 60 * 1000L
    private const val TIMEOUT_MS = 15_000
    private const val TOTAL_MS = 60_000L
    private const val MAX_BYTES = 8L * 1024 * 1024

    private class Database(val matcher: TrackerMatcher, val updatedAt: Long)

    private val mutex = Mutex()
    private var database: Database? = null

    // region No Android here

    /** Reads the answer of Exodus, and also [toJson]. The ones without a signature are left out. */
    internal fun parseTrackers(json: String): List<TrackerSignature> {
        val trackers = JSONObject(json).optJSONObject("trackers") ?: return emptyList()
        val result = ArrayList<TrackerSignature>()
        for (key in trackers.keys()) {
            val item = trackers.optJSONObject(key) ?: continue
            fun text(name: String) = if (item.isNull(name)) "" else item.optString(name).trim()
            val categories = item.optJSONArray("categories") ?: JSONArray()
            val tracker = TrackerSignature(
                id = key,
                name = text("name"),
                categories = (0 until categories.length()).map { categories.optString(it) }.filter { it.isNotEmpty() },
                codeSignature = text("code_signature"),
                website = text("website")
            )
            if (tracker.name.isNotEmpty() && prefixes(tracker.codeSignature).isNotEmpty()) result += tracker
        }
        return result
    }

    /** Only what is used: the descriptions are most of what Exodus sends. */
    internal fun toJson(trackers: List<TrackerSignature>): String {
        val all = JSONObject()
        for (tracker in trackers) {
            all.put(
                tracker.id,
                JSONObject().put("name", tracker.name).put("categories", JSONArray(tracker.categories))
                    .put("code_signature", tracker.codeSignature).put("website", tracker.website)
            )
        }
        return JSONObject().put("trackers", all).toString()
    }

    /**
     * How the classes of a signature start in a DEX: "com.one.sdk." is "Lcom/one/sdk/". Those with only one
     * word ("NC" is what Exodus writes when it does not know) would be found in any app.
     */
    internal fun prefixes(codeSignature: String): List<String> = codeSignature.split('|').mapNotNull { part ->
        val name = part.trim().removePrefix("^").replace("\\.", ".").replace('/', '.')
        val isName = '.' in name.trimEnd('.') && name[0] != '.' && ".." !in name &&
            name.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '.' || it == '_' || it == '$' || it == '-' }
        if (isName) "L" + name.replace('.', '/') else null
    }.distinct()

    private val DEX = Regex("classes\\d*\\.dex")

    /** Blocking. [onRead] may throw to stop it. */
    @Throws(IOException::class)
    internal fun scanApks(apks: List<File>, matcher: TrackerMatcher, onRead: () -> Unit = {}): List<TrackerSignature> {
        val scan = matcher.Scan()
        for (apk in apks) {
            ZipFile(apk).use { zip ->
                for (entry in zip.entries()) {
                    if (DEX.matches(entry.name)) zip.getInputStream(entry).use { scan.feed(it, onRead) }
                }
            }
        }
        return scan.result()
    }

    // endregion

    /**
     * Downloads the list of trackers if there is none, if it is of more than a week ago or with
     * [forceRefresh]. If it cannot be done the old one is used, and without any it throws, except in
     * offline mode or without [mayDownload]: then it is an empty one.
     */
    private suspend fun load(context: Context, forceRefresh: Boolean, mayDownload: Boolean = true): Database = mutex.withLock {
        val cache = NetworkIntelCache.get(context)
        val now = System.currentTimeMillis()
        val old = database ?: cache.getMeta(META_ID)?.let { entry ->
            runCatching { Database(TrackerMatcher(parseTrackers(entry.json)), entry.fetchedAt) }.getOrNull()
        }?.takeIf { it.matcher.signatures.isNotEmpty() }?.also { database = it }
        if (!mayDownload || NetworkIntelClient.isOfflineMode(context)) return@withLock old ?: Database(TrackerMatcher(emptyList()), 0)
        if (old != null && !forceRefresh && NetworkIntelCache.isFresh(old.updatedAt, now, DB_TTL_MS)) return@withLock old
        try {
            val trackers = NetworkHttp.get(
                TRACKERS_URL, mapOf("Accept" to "application/json"), TIMEOUT_MS, TOTAL_MS, MAX_BYTES
            ) { parseTrackers(it.bufferedReader().readText()) }
            if (trackers.isEmpty()) throw IOException("Exodus sent no trackers")
            cache.putMeta(META_ID, toJson(trackers), now)
            Database(TrackerMatcher(trackers), now).also { database = it }
        } catch (e: Exception) {
            Log.w(TAG, "The trackers were not downloaded", e)
            old ?: throw if (e is IOException) e else IOException(e)
        }
    }

    /** Returns when the list that is in use was downloaded, or 0 if there is none. */
    @Throws(IOException::class)
    suspend fun updateDatabase(context: Context, forceRefresh: Boolean = true): Long =
        withContext(Dispatchers.IO) { load(context.applicationContext, forceRefresh).updatedAt }

    /** When the list that there is was downloaded, or 0. It never uses the network. */
    suspend fun databaseDate(context: Context): Long =
        withContext(Dispatchers.IO) { load(context.applicationContext, forceRefresh = false, mayDownload = false).updatedAt }

    /**
     * Throws if the app is not there, if it cannot be read, or if there is no list and it cannot be downloaded.
     * Without [mayDownload] it uses the list that there is, also an old one.
     */
    @Throws(IOException::class)
    suspend fun scan(
        context: Context, packageName: String, mayDownload: Boolean = true
    ): AppTrackerScanResult = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val info = try {
            app.packageManager.getApplicationInfo(packageName, 0)
        } catch (e: android.content.pm.PackageManager.NameNotFoundException) {
            throw IOException("$packageName is not installed", e)
        }
        val database = load(app, false, mayDownload)
        val job = currentCoroutineContext()
        val trackers = if (database.matcher.signatures.isEmpty()) emptyList() else {
            val apks = listOfNotNull(info.sourceDir) + info.splitSourceDirs.orEmpty()
            scanApks(apks.map { File(it) }, database.matcher) { job.ensureActive() }
        }
        AppTrackerScanResult(packageName, trackers, database.matcher.signatures.size, database.updatedAt)
    }
}
