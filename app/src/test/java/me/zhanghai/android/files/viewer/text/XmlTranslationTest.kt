/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.text

import me.zhanghai.android.files.viewer.arsc.ArscTranslationGuard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.xml.parsers.DocumentBuilderFactory

class XmlTranslationTest {

    /** The file of the request (Telegram #1228): the strings of an app, exported. */
    private val export = javaClass.getResourceAsStream("/strings_export_91.xml")!!
        .use { it.readBytes().toString(Charsets.UTF_8) }

    private fun resources(body: String) = "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<resources>\n$body\n</resources>\n"

    /** The texts of [body], and how each one is written after changing it to [value]. */
    private fun rewrite(body: String, value: String): String {
        val text = resources(body)
        val out = XmlTranslation.apply(text, XmlTranslation.scan(text), mapOf(0 to value))
        parse(out)
        return out.removePrefix("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<resources>\n").removeSuffix("\n</resources>\n")
    }

    private fun value(raw: String): String =
        XmlTranslation.scan(resources("<string name=\"a\">$raw</string>")).single().value

    private fun parse(xml: String) =
        DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xml.byteInputStream())

    @Test
    fun theExportedFileListsEveryTextWithoutTags() {
        val entries = XmlTranslation.scan(export)
        assertEquals(91, entries.size)
        // MT Manager shows 0/89: "None" and "Select date" are there twice.
        assertEquals(89, entries.distinctBy { it.value }.size)
        assertEquals("androidx_startup", entries.first().key)
        assertEquals("show tooltip", entries.last().value)
        val byKey = entries.associate { it.key to it.value }
        assertEquals("%1\$d o'clock", byKey["m3c_time_picker_hour_suffix"])
        assertEquals("Date out of expected year range %1\$s - %2\$s", byKey["m3c_date_input_invalid_year_range"])
        assertEquals("999+", byKey["status_bar_notification_info_overflow"])
        assertFalse(entries.any { '<' in it.value })
    }

    @Test
    fun onlyTheEditedTextsChangeInTheExportedFile() {
        val entries = XmlTranslation.scan(export)
        fun index(key: String) = entries.indexOfFirst { it.key == key }
        val out = XmlTranslation.apply(
            export, entries,
            mapOf(
                index("m3c_time_picker_hour_suffix") to "%1\$d heures de l'après-midi",
                index("call_notification_answer_action") to "Répondre & parler",
                index("tab") to "Tab"
            )
        )
        // The apostrophes of this file are not escaped, so the new ones are not either.
        assertEquals(
            export.replace(">%1\$d o'clock<", ">%1\$d heures de l'après-midi<")
                .replace(">Answer<", ">Répondre &amp; parler<"),
            out
        )
        assertEquals(export, XmlTranslation.apply(export, entries, emptyMap()))
    }

    @Test
    fun aWholeTranslatedFileIsReadBackTheSame() {
        val entries = XmlTranslation.scan(export)
        val changes = entries.indices.associateWith { "«${entries[it].value}» <\"é\">\n&" }
        val out = XmlTranslation.apply(export, entries, changes)
        parse(out)
        val again = XmlTranslation.scan(out)
        assertEquals(entries.map { it.key }, again.map { it.key })
        assertEquals(changes.values.toList(), again.map { it.value })
    }

    @Test
    fun attributesCommentsAndSpacesStay() {
        val text = "\uFEFF<?xml version='1.0'?>\r\n<!-- <string name=\"no\">Commented</string> -->\r\n" +
            "<resources xmlns:tools=\"http://schemas.android.com/tools\" >\r\n" +
            "\t<string  tools:ignore=\"a>b\"   name = 'one'  formatted=\"false\" >\r\n\t\tHello\r\n\t\tworld \r\n\t</string >\r\n" +
            "\t<string name=\"two\">Two</string><!-- end -->\r\n</resources>"
        val entries = XmlTranslation.scan(text)
        assertEquals(listOf("one" to "Hello world", "two" to "Two"), entries.map { it.key to it.value })
        assertEquals(
            text.replace("Hello\r\n\t\tworld", "Hola mundo"),
            XmlTranslation.apply(text, entries, mapOf(0 to "Hola mundo"))
        )
    }

    @Test
    fun whatIsNotTextToTranslateIsLeftOut() {
        val entries = XmlTranslation.scan(
            resources(
                """
                <string name="app" translatable="false">Brand</string>
                <string name="alias">@string/other</string>
                <string name="system">@android:string/ok</string>
                <string name="empty"/>
                <color name="red">#F00</color>
                <string-array name="codes" translatable="false"><item>a</item></string-array>
                <string-array name="days"><item>Monday</item><item>@string/tue</item><item>Wednesday</item></string-array>
                <plurals name="files"><item quantity="one">%d file</item><item quantity="other">%d files</item></plurals>
                <style name="S"><item name="android:text">Styled</item></style>
                <string name="mail">@handle is here</string>
                """.trimIndent()
            )
        )
        assertEquals(
            listOf("days[0]", "days[2]", "files[one]", "files[other]", "mail"),
            entries.map { it.key }
        )
        assertEquals(emptyList<JsonTranslation.Entry>(), XmlTranslation.scan("<map><string name=\"pref\">x</string></map>"))
    }

    @Test
    fun entitiesAndEscapesAreShownAsText() {
        assertEquals("Tom & Jerry <3 \"é\" 'x'", value("Tom &amp; Jerry &lt;3 &quot;&#233;&quot; &apos;x&#x27;"))
        assertEquals("Don't\n\"go\"\t@ ? \\ é", value("Don\\'t\\n\\\"go\\\"\\t\\@ \\? \\\\ \\u00e9"))
        assertEquals("  It's  ", value("\"  It's  \""))
        assertEquals("C:\\dir \\u12", value("C:\\dir \\u12"))
    }

    @Test
    fun aProjectFileGetsItsEscapes() {
        fun written(raw: String, value: String) =
            rewrite("<string name=\"a\">$raw</string>", value).removePrefix("<string name=\"a\">").removeSuffix("</string>")
        assertEquals("L\\'heure \\\"x\\\" \\\\ &lt;b&gt; &amp;\\n2", written("Hour", "L'heure \"x\" \\ <b> &\n2"))
        assertEquals("\"  L'heure  \"", written("\"  Hour  \"", "  L'heure  "))
        assertEquals("\\u0020y\\u0020", written("x", " y "))
        assertEquals("\\@home", written("x", "@home"))
        assertEquals("\\?", written("x", "?"))
        assertEquals("", written("x", ""))
        assertEquals("nuevo", written("", "nuevo"))
    }

    @Test
    fun inlineTagsAreKept() {
        val body = "<string name=\"a\">Don\\'t <b>open</b> <xliff:g id=\"f\" example=\"it's\">%1\$s</xliff:g> &amp; go</string>"
        val text = "<resources xmlns:xliff=\"urn:oasis:names:tc:xliff:document:1.2\">$body</resources>"
        val entry = XmlTranslation.scan(text).single()
        assertEquals("Don't <b>open</b> <xliff:g id=\"f\" example=\"it's\">%1\$s</xliff:g> &amp; go", entry.value)
        val translated = "N'ouvre <b>pas</b> <xliff:g id=\"f\" example=\"it's\">%1\$s</xliff:g> & va < 3"
        assertFalse(ArscTranslationGuard.hasPlaceholderMismatch(entry.value, translated))
        val out = XmlTranslation.apply(text, listOf(entry), mapOf(0 to translated))
        assertTrue(
            out, out.contains(
                ">N\\'ouvre <b>pas</b> <xliff:g id=\"f\" example=\"it's\">%1\$s</xliff:g> &amp; va &lt; 3</string>"
            )
        )
        parse(out)
        // A tag that is not closed can not break the file.
        assertEquals(
            "<string name=\"a\">&lt;b&gt;mal</string>",
            rewrite("<string name=\"a\"><b>x</b></string>", "<b>mal")
        )
    }

    @Test
    fun cdataStaysCdata() {
        val body = "<string name=\"a\"><![CDATA[<a href=\"x\">It\\'s</a> & more]]></string>"
        assertEquals("<a href=\"x\">It's</a> & more", XmlTranslation.scan(resources(body)).single().value)
        assertEquals(
            "<string name=\"a\"><![CDATA[<a href=\"x\">C\\'est</a> & plus]]></string>",
            rewrite(body, "<a href=\"x\">C'est</a> & plus")
        )
        assertEquals("]]>", parse(resources(rewrite(body, "]]>"))).documentElement.textContent.trim())
    }

    @Test
    fun placeholdersSurviveTheTranslator() {
        for (entry in XmlTranslation.scan(export)) {
            val masked = ArscTranslationGuard.protect(entry.value)
            assertFalse(entry.value, masked.masked.contains('%'))
            assertEquals(entry.value, ArscTranslationGuard.restore(masked.masked, masked))
        }
        // A line break of the text is protected too, because it is shown as one.
        assertEquals(listOf("\n", "%1\$s"), ArscTranslationGuard.protect(value("Hi\\n%1\$s")).tokens)
    }

    @Test
    fun brokenXmlIsRefused() {
        for (bad in listOf(
            "<resources><string name=\"a\">x</resources>",
            "<resources><string name=\"a\">x</string>",
            "<resources><string name=\"a>x</string></resources>",
            "<resources><!-- x</resources>",
            "<resources><string name=\"a\">1 < 2</string></resources>"
        )) {
            assertThrows(bad, JsonTranslation.ParseException::class.java) { XmlTranslation.scan(bad) }
        }
    }

    @Test
    fun theTargetLanguageComesFromTheFolder() {
        assertEquals("es", XmlTranslation.targetLangFromFolder("values-es"))
        assertEquals("zh-CN", XmlTranslation.targetLangFromFolder("values-zh-rCN"))
        assertEquals("zh-TW", XmlTranslation.targetLangFromFolder("values-zh-rTW"))
        assertEquals("id", XmlTranslation.targetLangFromFolder("values-in"))
        assertEquals(null, XmlTranslation.targetLangFromFolder("values"))
        assertEquals(null, XmlTranslation.targetLangFromFolder("values-v31"))
        assertEquals(null, XmlTranslation.targetLangFromFolder("Download"))
    }
}
