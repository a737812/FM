/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.translation

import me.zhanghai.android.files.viewer.arsc.ArscTranslationDictionary
import me.zhanghai.android.files.viewer.translation.TranslationExchange.Entry
import me.zhanghai.android.files.viewer.translation.TranslationExchange.Format
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslationExchangeTest {

    private val entries = listOf(
        Entry("app_name", "Files", "Archivos"),
        Entry("cancel", "Cancel"),
        Entry("quoted", "Say \"hi\", then; leave", "Di \"hola\", luego; vete"),
        Entry("lines", "One\nTwo\r\n\tThree \\n", "Uno\nDos\r\n\tTres \\n"),
        Entry("equation", "a = b", "a = c"),
        Entry("spaces", " edges ", " bordes "),
        Entry("comment", "# not a comment"),
        Entry("rule", "regex: not a rule", "regex: no es una regla")
    )

    private fun export(format: Format, list: List<Entry> = entries) = TranslationExchange.export(list, format, "en", "es")

    @Test
    fun jsonCsvAndTxtKeepEveryEntry() {
        for (format in listOf(Format.JSON, Format.CSV, Format.TXT)) {
            assertEquals(format.name, entries, TranslationExchange.parse(export(format)))
        }
    }

    @Test
    fun csvIsRfc4180() {
        val csv = export(Format.CSV)
        assertTrue(csv.startsWith("\uFEFFkey,source,translation,status\r\napp_name,Files,Archivos,translated\r\n"))
        assertTrue(csv.contains("\r\ncancel,Cancel,,untranslated\r\n"))
        assertTrue(csv.contains("\"Say \"\"hi\"\", then; leave\""))
    }

    @Test
    fun csvSavedByASpreadsheet() {
        val parsed = TranslationExchange.parse("translation;\"key\";source\nHola;a;Hello\n\n\"Uno\nDos\";b;x\n")
        assertEquals(listOf(Entry("a", "Hello", "Hola"), Entry("b", "x", "Uno\nDos")), parsed)
    }

    @Test
    fun mtdUsesMtManagerBlockFormatAndRoundTrips() {
        val mtd = export(Format.MTD)
        assertTrue(mtd.startsWith("{\n  \"Files\"\n  \"Archivos\"\n}\n"))
        assertTrue(mtd.contains("{\n  \"Cancel\"\n  \"\"\n}\n"))
        assertTrue(mtd.contains("{\n  \"# not a comment\"\n  \"\"\n}\n"))
        assertTrue(mtd.contains("{\n  \"One\\nTwo\\r\\n\\tThree \\\\n\"\n  \"Uno\\nDos\\r\\n\\tTres \\\\n\"\n}\n"))

        val filled = mtd
            .replace("{\n  \"Cancel\"\n  \"\"\n}", "{\n  \"Cancel\"\n  \"Cancelar\"\n}")
            .replace("{\n  \"# not a comment\"\n  \"\"\n}", "{\n  \"# not a comment\"\n  \"# no\"\n}")
        val dictionary = ArscTranslationDictionary.parse(filled)
        val expected = entries.filter { it.isTranslated }.associate { it.source to it.translation } +
            mapOf("Cancel" to "Cancelar", "# not a comment" to "# no")
        assertEquals(expected, dictionary.bySource)
        assertTrue(dictionary.rules.isEmpty())

        val plan = TranslationExchange.plan(entries, TranslationExchange.parse(filled), overwrite = false)
        assertEquals(mapOf(1 to "Cancelar", 6 to "# no"), plan.changes)
    }

    @Test
    fun mtdParsesRealMtManagerSampleWithCrlfAndEscapes() {
        val sample = "{\r\n  \"\\n\\tviewportHeight: \"\r\n  \"ViewportHeight:\"\r\n}\r\n" +
            "{\r\n  \"\\n\\tviewportWidth: \"\r\n  \"View < >\"\r\n}\r\n" +
            "{\r\n  \"schedule: \\\"\"\r\n  \"时间表：\"\r\n}\r\n"
        val parsed = TranslationExchange.parse(sample)
        assertEquals(
            listOf(
                Entry("", "\n\tviewportHeight: ", "ViewportHeight:"),
                Entry("", "\n\tviewportWidth: ", "View < >"),
                Entry("", "schedule: \"", "时间表：")
            ),
            parsed
        )
        val dict = ArscTranslationDictionary.parse(sample)
        assertEquals("ViewportHeight:", dict.bySource["\n\tviewportHeight: "])
        assertEquals("时间表：", dict.bySource["schedule: \""])
    }

    @Test
    fun mtdKeepsTheTranslationOfARepeatedText() {
        val mtd = export(Format.MTD, listOf(Entry("a", "Open"), Entry("b", "Open", "Abrir"), Entry("c", "Open")))
        assertEquals(1, Regex("\"Open\"").findAll(mtd).count())
        assertTrue(mtd.contains("{\n  \"Open\"\n  \"Abrir\"\n}"))
    }

    @Test
    fun answerOfAnAi() {
        val fenced = "```json\n[{\"key\": \"cancel\", \"source\": \"Cancel\", \"translation\": \"Cancelar\"}, {\"key\": \"x\", \"translation\": null}]\n```"
        assertEquals(listOf(Entry("cancel", "Cancel", "Cancelar"), Entry("x", "")), TranslationExchange.parse(fenced))

        val txt = "key: a\nsource: One\\nTwo\ntranslation: Uno\nDos\n\nsource: Three\ntranslation：Tres\n"
        assertEquals(listOf(Entry("a", "One\nTwo", "Uno\nDos"), Entry("", "Three", "Tres")), TranslationExchange.parse(txt))
    }

    @Test
    fun matchesByKeyAndThenByText() {
        val current = listOf(
            Entry("open", "Open"), Entry("open_2", "Open"),
            Entry("twice", "First"), Entry("twice", "Second"), Entry("item[0]", "New")
        )
        val imported = listOf(
            Entry("open", "Open", "Abrir"), Entry("open_2", "Open", "Abierto"),
            Entry("twice", "Second", "Segundo"), Entry("item[0]", "Old", "Viejo"), Entry("item[1]", "New", "Nuevo")
        )
        // "twice" is not one entry, and the array has moved: both go by their text.
        assertEquals(
            mapOf(0 to "Abrir", 1 to "Abierto", 3 to "Segundo", 4 to "Nuevo"),
            TranslationExchange.plan(current, imported, overwrite = false).changes
        )
        assertEquals(
            "Abrir", TranslationExchange.plan(current, imported, overwrite = false, useKeys = false).changes[1]
        )
        // The text was edited in the file: the key is enough.
        assertEquals(
            mapOf(0 to "Abrir"),
            TranslationExchange.plan(current, listOf(Entry("@string/open", "Open…", "Abrir")), overwrite = false).changes
        )
    }

    @Test
    fun overwriteBlankAndUnchanged() {
        val current = listOf(
            Entry("a", "Save", "Salvar"), Entry("b", "Exit"), Entry("c", "Copy", "Copiar"), Entry("d", "OK", "OK")
        )
        val imported = listOf(
            Entry("a", "Save", "Guardar"), Entry("b", "Exit", " "), Entry("c", "Copy", "Copiar"), Entry("d", "OK", "Vale")
        )
        val kept = TranslationExchange.plan(current, imported, overwrite = false)
        // One that is the same as the original is not a translation to protect.
        assertEquals(mapOf(3 to "Vale"), kept.changes)
        assertEquals(1, kept.alreadyTranslated)
        assertEquals(mapOf(0 to "Guardar", 3 to "Vale"), TranslationExchange.plan(current, imported, overwrite = true).changes)
        assertTrue(TranslationExchange.plan(current, listOf(Entry("b", "Exit", "Exit")), overwrite = true).changes.isEmpty())
    }

    @Test
    fun brokenPlaceholdersAreLeftOut() {
        val sources = listOf("Hello %s", "%1\$s of %2\$d", "Page {0}", "<b>Bold</b>", "%s: %d", "50% off")
        val texts = listOf("Hola", "%2\$d de %1\$s", "Página 0", "Negrita", "%d: %s", "50% de descuento")
        val plan = TranslationExchange.plan(
            sources.map { Entry("", it) }, sources.zip(texts) { s, t -> Entry("", s, t) }, overwrite = true
        )
        assertEquals(mapOf(1 to "%2\$d de %1\$s", 5 to "50% de descuento"), plan.changes)
        assertEquals(4, plan.broken)
    }

    @Test
    fun dictionariesAreImportedToo() {
        val byKey = TranslationExchange.parse("# Mode: KEY_TO_TARGET\ncancel=Cancelar\n")
        assertEquals(mapOf(1 to "Cancelar"), TranslationExchange.plan(entries, byKey, overwrite = false).changes)
        val flat = TranslationExchange.parse("{\"Cancel\": \"Cancelar\"}")
        assertEquals(mapOf(1 to "Cancelar"), TranslationExchange.plan(entries, flat, overwrite = false).changes)
        assertFalse(TranslationExchange.parse("Cancel\tCancelar").isEmpty())
    }
}
