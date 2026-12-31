/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.file

import me.zhanghai.android.files.filelist.XmlCompiler
import me.zhanghai.android.files.viewer.classfile.ClassFileActions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

/** A compiled XML file on its own, outside its APK (Telegram #1198). */
class DecodeBinaryXmlTest {
    private val layout = """
        <?xml version="1.0" encoding="utf-8"?>
        <LinearLayout xmlns:android="http://schemas.android.com/apk/res/android"
            android:layout_width="12dp" android:enabled="true">
            <TextView android:text="Hello &amp; goodbye" />
        </LinearLayout>
    """.trimIndent()

    private fun compiled(): ByteArray {
        val dir = Files.createTempDirectory("axml").toFile()
        try {
            return XmlCompiler.compile(layout, XmlCompiler.loadTable(dir))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun aCompiledFileBecomesText() {
        val bytes = compiled()
        assertTrue(AxmlDecoder.isAxml(bytes))
        val xml = AxmlDecoder.decodeBinaryXml(bytes)!!
        assertTrue(xml, XmlCompiler.isTextXml(xml.toByteArray()))
        for (part in listOf(
            "<LinearLayout", "android:layout_width=\"12dp\"", "android:enabled=\"true\"",
            "android:text=\"Hello &amp; goodbye\"", "</LinearLayout>"
        )) {
            assertTrue("$part in $xml", xml.contains(part))
        }
    }

    @Test
    fun anAbxFileBecomesText() {
        val abx = AbxXml.write(AbxXml.Document(mutableListOf(AbxXml.Element("settings"))))
        assertTrue(AxmlDecoder.decodeBinaryXml(abx)!!.contains("<settings"))
    }

    @Test
    fun anythingElseIsRefused() {
        assertNull(AxmlDecoder.decodeBinaryXml(byteArrayOf()))
        assertNull(AxmlDecoder.decodeBinaryXml(byteArrayOf(3, 0, 8)))
        assertNull("plain text is left alone", AxmlDecoder.decodeBinaryXml(layout.toByteArray()))
        assertNull("only the magic number", AxmlDecoder.decodeBinaryXml(byteArrayOf(3, 0, 8, 0, 0, 0, 0, 0)))
        assertNull("cut in its first chunk", AxmlDecoder.decodeBinaryXml(compiled().copyOf(20)))
        assertNull("a broken ABX", AxmlDecoder.decodeBinaryXml(AbxXml.MAGIC + 0x7F.toByte()))
    }

    @Test
    fun theResultNeverReplacesAFile() {
        val folder = Files.createTempDirectory("axml").toFile()
        try {
            val first = ClassFileActions.freeName(folder, "main.decoded", "xml")
            assertEquals("main.decoded.xml", first.name)
            first.writeText("mine")
            assertEquals("main.decoded (2).xml", ClassFileActions.freeName(folder, "main.decoded", "xml").name)
        } finally {
            folder.deleteRecursively()
        }
    }
}
