/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.translation

import kotlinx.coroutines.runBlocking
import me.zhanghai.android.files.viewer.arsc.ArscTranslationDictionary
import me.zhanghai.android.files.viewer.translation.TranslationExchange.Entry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslationMatcherTest {

    private fun matcher(dictionary: String, insideTexts: Boolean = false) =
        TranslationMatcher(ArscTranslationDictionary.parse(dictionary), insideTexts)

    private fun TranslationMatcher.translate(source: String) = translate("", source)

    @Test
    fun exactThenRegexThenPartial() {
        val matcher = matcher(
            "3 files=Tres archivos\nregex:^(\\d+) files\$=\$1 archivos\npartial:files=ficheros\npartial:Open=Abrir\n"
        )
        assertEquals("Tres archivos", matcher.translate("3 files"))
        assertEquals("12 archivos", matcher.translate("12 files"))
        assertEquals("Abrir ficheros", matcher.translate("Open files"))
        assertNull(matcher.translate("Close"))
        assertEquals(0, matcher.ignoredRules)
    }

    @Test
    fun partialIsWholeWordsInOnePass() {
        val matcher = matcher("file=archivo\nfile manager=gestor de file\n文件=file\n", insideTexts = true)
        // The longest first, and what is written is not translated again.
        assertEquals("My gestor de file, archivo!", matcher.translate("My file manager, file!"))
        assertNull(matcher.translate("profile files"))
        assertEquals("打开file夹", matcher.translate("打开文件夹"))
        assertNull(matcher("file=archivo").translate("My file"))
    }

    @Test
    fun partialLeavesMarksAlone() {
        val matcher = matcher("name=nombre\ns=x\nb=y\n", insideTexts = true)
        assertEquals("nombre {name} %s <b>nombre</b> https://name.org", matcher.translate("name {name} %s <b>name</b> https://name.org"))
    }

    @Test
    fun invalidAndSlowRegexesAreIgnored() {
        val matcher = matcher("regex:(open=x\nregex:(a+)+\$=x\nregex:(a|aa)*b=x\nregex:[(+*]=x\nregex:(ab)+c=x\nOpen=Abrir\n")
        assertEquals(3, matcher.ignoredRules)
        assertEquals("Abrir", matcher.translate("Open"))
        assertEquals("x", matcher.translate("ababc"))

        // Nothing in it looks wrong, but it takes seconds.
        val slow = matcher("regex:" + "(a*)".repeat(2) + "b=x\nregex:^c=x\n")
        assertNull(slow.translate("a".repeat(2000)))
        assertEquals(1, slow.ignoredRules)
        assertEquals("xd", slow.translate("cd"))
    }

    @Test
    fun replacementNeverFailsNorBreaksTheFormat() {
        val matcher = matcher("regex:Hi (\\w+)=\$1 \$2 \$\nregex:Copy %s=Copiar\nSend %d=Enviar\npartial:Send=Enviar\n")
        assertEquals("Ana \$2 \$", matcher.translate("Hi Ana"))
        assertNull(matcher.translate("Copy %s"))
        // The exact one loses the number; the word does not.
        assertEquals("Enviar %d", matcher.translate("Send %d"))
    }

    @Test
    fun rulesInCsvAndJson() {
        val csv = matcher("source,translation,match\n\\d+ files,archivos,regex\nOpen,Abrir,partial\nSave,Guardar,\n")
        val json = matcher(
            """[{"source": "\\d+ files", "translation": "archivos", "match": "regex"},
                {"source": "Open", "translation": "Abrir", "match": "partial"},
                {"source": "Save", "translation": "Guardar"}]"""
        )
        for (matcher in listOf(csv, json)) {
            assertEquals("archivos", matcher.translate("7 files"))
            assertEquals("Abrir it", matcher.translate("Open it"))
            assertEquals("Guardar", matcher.translate("Save"))
            assertNull(matcher.translate("Save it"))
        }
    }

    @Test
    fun onlyTheUnmatchedGoOnline() = runBlocking<Unit> {
        val entries = listOf("Open", "Close", "Open it", "Brand", "Send %s").map { Entry("", it) }
        val asked = ArrayList<String>()
        val written = HashMap<Int, String>()
        val run = TranslationRun(entries, TranslationExchange::fit) { i, text -> written[i] = text }
        run.run(matcher("Open=Abrir\npartial:Open=Abrir\nBrand=Brand\nSend %s=Enviar\n")) { texts, _ ->
            asked += texts
            texts.map { if (it == "Close") "Cerrar" else "[$it]" }
        }
        // "Brand" is to be left as it is, and the dictionary breaks "Send %s".
        assertEquals(listOf("Close", "Send %s"), asked)
        assertEquals("Abrir", written[0])
        assertEquals("Cerrar", written[1])
        assertEquals("Abrir it", written[2])
        assertFalse(3 in written)
        assertEquals("[Send %s]", written[4])
        assertEquals(2, run.fromDictionary)
        assertEquals(5, run.processed)
        assertFalse(run.isUnanswered)
    }

    @Test
    fun stopsWhenNobodyAnswers() = runBlocking<Unit> {
        var requests = 0
        val run = TranslationRun(List(500) { Entry("", "Text $it") }, TranslationExchange::fit) { _, _ -> }
        run.run(null) { texts, _ ->
            requests++
            texts.map { null }
        }
        assertEquals(2, requests)
        assertTrue(run.isUnanswered)
        assertEquals(0, run.translated)
    }
}
