/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager.firewall

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ExodusTrackerScannerTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun tracker(name: String, signature: String) = TrackerSignature(name, name, listOf("Analytics"), signature, "")

    private val firebase = tracker("Firebase", "com.google.firebase.analytics.|com.google.android.gms.measurement.")
    private val adjust = tracker("Adjust", "com.adjust.sdk.")
    private val ads = tracker("AdMob", "com.google.android.gms.ads")
    private val matcher = TrackerMatcher(listOf(firebase, adjust, ads))

    /** As the strings of a DEX are: the length, the text and a zero. */
    private fun strings(vararg texts: String): ByteArray = ByteArrayOutputStream().apply {
        for (text in texts) {
            if (text.length >= 0x80) write(text.length and 0x7F or 0x80)
            write(if (text.length >= 0x80) text.length shr 7 else text.length)
            write(text.toByteArray())
            write(0)
        }
    }.toByteArray()

    private fun find(bytes: ByteArray): List<String> =
        matcher.Scan().apply { feed(ByteArrayInputStream(bytes)) }.result().map { it.name }

    @Test
    fun readsTheListOfExodus() {
        val json = """{"trackers":{
            "49":{"id":49,"name":"Google Firebase Analytics","description":"Long","creation_date":"2017-09-24",
                "code_signature":"com.google.firebase.analytics.|com.google.android.gms.measurement.",
                "network_signature":"firebase\\.com","website":"https://firebase.google.com/","categories":["Analytics"]},
            "7":{"id":7,"name":"Unknown","code_signature":"NC","website":"","categories":[]},
            "8":{"id":8,"name":"Empty","code_signature":"","categories":[]},
            "9":{"id":9,"name":"Null","code_signature":null},
            "10":7}}"""
        val expected = TrackerSignature(
            "49", "Google Firebase Analytics", listOf("Analytics"),
            "com.google.firebase.analytics.|com.google.android.gms.measurement.", "https://firebase.google.com/"
        )
        val trackers = ExodusTrackerScanner.parseTrackers(json)
        assertEquals(listOf(expected), trackers)
        // The one that is kept is smaller, and says the same.
        val kept = ExodusTrackerScanner.toJson(trackers)
        assertTrue("Long" !in kept)
        assertEquals(trackers, ExodusTrackerScanner.parseTrackers(kept))
        assertTrue(ExodusTrackerScanner.parseTrackers("{}").isEmpty())
    }

    @Test
    fun writesTheSignaturesAsADexDoes() {
        assertEquals(
            listOf("Lcom/google/firebase/analytics/", "Lcom/adjust/sdk"),
            ExodusTrackerScanner.prefixes("com.google.firebase.analytics.| com\\.adjust\\.sdk |com.adjust.sdk")
        )
        // They would be in any app, or are not a name.
        for (bad in listOf("", "NC", "com.", ".", "|", "com..one", ".com.one", "com.(one|two).", "com.one.*")) {
            assertEquals(bad, emptyList<String>(), ExodusTrackerScanner.prefixes(bad))
        }
    }

    @Test
    fun findsTheClasses() {
        val classes = strings("", "<init>", "Lcom/adjust/sdk/Adjust;", "Lcom/google/android/gms/ads/AdView;", "Lcom/google/zoo;")
        assertEquals(listOf("Adjust", "AdMob"), find(classes))
        assertEquals(listOf("Firebase"), find(strings("a".repeat(300), "Lcom/google/android/gms/measurement/A;")))
        assertEquals(listOf("Adjust"), find(strings("Lcom/adjust/sdk/" + "a".repeat(200) + ";")))
    }

    @Test
    fun aTextThatOnlyHasTheNameInsideIsNotAClass() {
        val texts = strings("com.adjust.sdk.", "see Lcom/adjust/sdk/Adjust;", "Lcom/adjust/sd", "Lcom/adjust/sdkother;", "LLcom/adjust/sdk/A;")
        assertEquals(emptyList<String>(), find(texts))
    }

    @Test
    fun itDoesNotMatterWhereEachPieceEnds() {
        val bytes = strings("one", "Lcom/adjust/sdk/Adjust;", "two")
        for (cut in 0..bytes.size) {
            val scan = matcher.Scan()
            scan.feed(bytes, cut)
            val rest = bytes.copyOfRange(cut, bytes.size)
            scan.feed(rest, rest.size)
            assertEquals("$cut", listOf(adjust), scan.result())
        }
    }

    @Test
    fun looksInAllTheDexOfAllTheApks() {
        fun apk(name: String, vararg entries: Pair<String, ByteArray>): File = folder.newFile(name).also { file ->
            ZipOutputStream(file.outputStream()).use { zip ->
                for ((entry, bytes) in entries) {
                    zip.putNextEntry(ZipEntry(entry))
                    zip.write(bytes)
                    zip.closeEntry()
                }
            }
        }
        val base = apk(
            "base.apk", "classes.dex" to strings("one"), "classes2.dex" to strings("", "Lcom/adjust/sdk/Adjust;"),
            // It is not code that the app runs by itself.
            "assets/classes.dex" to strings("", "Lcom/google/android/gms/ads/AdView;")
        )
        val split = apk("split.apk", "classes.dex" to strings("", "Lcom/google/firebase/analytics/A;"))
        var reads = 0
        assertEquals(listOf(adjust, firebase), ExodusTrackerScanner.scanApks(listOf(base, split), matcher) { reads++ })
        assertTrue(reads >= 3)
        assertEquals(listOf(adjust), ExodusTrackerScanner.scanApks(listOf(base), matcher))
    }

    @Test
    fun aListWithoutAnythingFindsNothing() {
        val empty = TrackerMatcher(listOf(tracker("Unknown", "NC")))
        assertTrue(empty.signatures.isEmpty())
        assertTrue(empty.Scan().apply { feed(ByteArrayInputStream(strings("Lcom/adjust/sdk/A;"))) }.result().isEmpty())
    }
}
