/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.pdf

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfTextSearchTest {

    private fun found(page: String, query: String): List<String> =
        PdfTextSearch.find(page, PdfTextSearch.query(query)!!).map { page.substring(it.start, it.end) }

    @Test
    fun capitalsAndAccentsMakeNoDifference() {
        assertEquals(listOf("Canción", "CANCION"), found("Canción y CANCION", "cancion"))
        assertEquals(listOf("cancion"), found("cancion", "CANCIÓN"))
        // Accents written apart, as some documents do.
        assertEquals(listOf("Cancio\u0301n"), found("Cancio\u0301n", "canción"))
        assertEquals(listOf("Straße"), found("Straße", "STRASSE"))
        assertEquals(listOf("ΟΔΟΣ"), found("ΟΔΟΣ", "οδος"))
        assertEquals(listOf("Ёлка"), found("Ёлка", "елка"))
        // й is a letter of its own, not an и with an accent.
        assertEquals(emptyList<String>(), found("мой", "мои"))
    }

    @Test
    fun ligaturesWidthsQuotesAndDashesAreTheSame() {
        assertEquals(listOf("oﬃce"), found("the oﬃce", "office"))
        assertEquals(listOf("ＡＢＣ１２"), found("ＡＢＣ１２", "abc12"))
        assertEquals(listOf("don’t"), found("I don’t", "don't"))
        assertEquals(listOf("2010–2020"), found("2010–2020", "2010-2020"))
    }

    @Test
    fun wordsAndSentencesCutAtTheEndOfALineAreFound() {
        assertEquals(listOf("an exam-\nple"), found("this is an exam-\nple", "an example"))
        assertEquals(listOf("well-\nknown"), found("a well-\nknown name", "well-known"))
        assertEquals(listOf("two\n  words"), found("two\n  words", "two words"))
        assertEquals(listOf("soft\u00ADware"), found("soft\u00ADware", "software"))
        assertEquals(emptyList<String>(), found("no-where", "nowhere"))
    }

    @Test
    fun chineseJapaneseAndKoreanTextIsFound() {
        assertEquals(listOf("批注"), found("PDF需要增加批注功能", "批注"))
        // The line ends, or the file has spaces, in the middle of the word.
        assertEquals(listOf("搜\n索"), found("增加搜\n索功能", "搜索"))
        assertEquals(listOf("搜 索"), found("搜 索", "搜索"))
        assertEquals(listOf("搜索"), found("搜索", "搜 索"))
        // Radicals and half width kana that some fonts give for the usual characters.
        assertEquals(listOf("\u2F42件"), found("\u2F42件", "文件"))
        assertEquals(listOf("ｶﾅ"), found("ｶﾅ", "カナ"))
        assertEquals(listOf("검색"), found("문서 검색", "검색"))
        // か and が are two characters, and 하 is not the start of 한.
        assertEquals(emptyList<String>(), found("が", "か"))
        assertEquals(emptyList<String>(), found("한국", "하"))
        assertEquals(emptyList<String>(), found("문서 검색", "문서검색"))
        assertEquals(listOf("𠮷野"), found("𠮷野家", "𠮷野"))
    }

    @Test
    fun nothingToLookForIsNotASearch() {
        assertNull(PdfTextSearch.query(""))
        assertNull(PdfTextSearch.query("  \n"))
        assertNotNull(PdfTextSearch.query("."))
        assertEquals(2, PdfTextSearch.find("aaaaa", PdfTextSearch.query("aa")!!).size)
        assertEquals(1, PdfTextSearch.find("aaaaa", PdfTextSearch.query("aa")!!, 1).size)
    }

    @Test
    fun matchesAreNumberedInTheOrderOfTheDocument() {
        val area = listOf(floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f))
        val results = PdfSearchResults()
        assertEquals(0, results.position)
        assertFalse(results.move(true))
        // From page 6 on screen to the end, and then from the start.
        assertFalse(results.add(5, emptyList()))
        assertTrue(results.add(7, listOf(area, area)))
        assertFalse(results.add(9, listOf(area)))
        assertEquals(1, results.position)
        results.add(2, listOf(area, area))
        assertEquals(5, results.total)
        assertEquals(3, results.position)
        assertEquals(7 to 0, results.page to results.index)
        results.move(true)
        results.move(true)
        assertEquals(9 to 0, results.page to results.index)
        results.move(true)
        assertEquals(2 to 0, results.page to results.index)
        assertEquals(1, results.position)
        results.move(false)
        assertEquals(5, results.position)
        results.move(false)
        assertEquals(7 to 1, results.page to results.index)
    }

    // --- Places ---

    private val font = "<</Type /Font /Subtype /TrueType /BaseFont /X /FirstChar 65 /Widths [500 600 700 800]>>"

    /** A page of 200 x 400 points with [content]; "A" to "D" are 5, 6, 7 and 8 points wide at size 10. */
    private fun page(content: String, attributes: String = "/MediaBox [0 0 200 400]"): PdfTextExtractor.ParsedPdf {
        val pdf = "%PDF-1.4\n1 0 obj\n<</Type /Catalog /Pages 2 0 R>>\nendobj\n" +
            "2 0 obj\n<</Type /Pages /Kids [3 0 R] /Count 1 $attributes>>\nendobj\n" +
            "3 0 obj\n<</Type /Page /Parent 2 0 R /Contents 4 0 R /Resources <</Font <</F1 5 0 R>>>>>>\nendobj\n" +
            "4 0 obj\n<</Length ${content.length}>>\nstream\n$content\nendstream\nendobj\n" +
            "5 0 obj\n$font\nendobj\n" +
            "trailer <</Size 6 /Root 1 0 R>>\n%%EOF\n"
        return PdfTextExtractor.parse(pdf.toByteArray(Charsets.ISO_8859_1))!!
    }

    private fun quads(parsed: PdfTextExtractor.ParsedPdf, query: String): List<List<FloatArray>> {
        val text = PdfTextExtractor.extractPlacedText(parsed, 0)!!
        return PdfTextSearch.find(text.text, PdfTextSearch.query(query)!!).map { text.quads(it.start, it.end) }
    }

    private fun assertQuad(expected: List<Float>, actual: FloatArray) =
        assertArrayEquals(expected.toFloatArray(), actual, 0.01f)

    @Test
    fun aMatchCoversItsLettersOnly() {
        val found = quads(page("BT /F1 10 Tf 20 300 Td (ABCD) Tj ET"), "bc")
        assertEquals(1, found.size)
        // After the A (5 points), as wide as B and C (13), from under the base line to over it.
        assertQuad(listOf(25f, 308.8f, 38f, 308.8f, 25f, 297.8f, 38f, 297.8f), found[0].single())
    }

    @Test
    fun scaledMovedAndSpacedTextIsPlacedWhereItIsDrawn() {
        // Twice as large, from the top down as Chromium draws, and with space between letters.
        val found = quads(page("q 2 0 0 -2 10 390 cm BT /F1 10 Tf 1 Tc 1 0 0 -1 15 45 Tm (AB) Tj ET Q"), "b")
        // x = 10 + 2 * (15 + 5 + 1), y = 390 - 2 * 45
        assertQuad(listOf(52f, 317.6f, 64f, 317.6f, 52f, 295.6f, 64f, 295.6f), found[0].single())
    }

    @Test
    fun aMatchInTwoLinesHasTwoAreas() {
        val found = quads(page("BT /F1 10 Tf 20 300 Td (AB) Tj 0 -12 Td (CD) Tj ET"), "b c")
        assertEquals(2, found.single().size)
        assertQuad(listOf(25f, 308.8f, 31f, 308.8f, 25f, 297.8f, 31f, 297.8f), found[0][0])
        assertQuad(listOf(20f, 296.8f, 27f, 296.8f, 20f, 285.8f, 27f, 285.8f), found[0][1])
    }

    @Test
    fun textTurnedOnItsSideHasATurnedArea() {
        // Upwards: a letter's top is to the left.
        val found = quads(page("BT /F1 10 Tf 0 1 -1 0 100 50 Tm (AB) Tj ET"), "ab")
        assertQuad(listOf(91.2f, 50f, 91.2f, 61f, 102.2f, 50f, 102.2f, 61f), found[0].single())
    }

    @Test
    fun aFormsTextIsPlacedThroughItsMatrix() {
        val content = "q 1 0 0 1 100 0 cm /X Do Q"
        val form = "BT /F1 10 Tf 0 0 Td (AB) Tj ET"
        val pdf = "%PDF-1.4\n1 0 obj\n<</Type /Catalog /Pages 2 0 R>>\nendobj\n" +
            "2 0 obj\n<</Type /Pages /Kids [3 0 R] /Count 1>>\nendobj\n" +
            "3 0 obj\n<</Type /Page /Contents 4 0 R /Resources <</Font <</F1 5 0 R>> /XObject <</X 6 0 R>>>>>>\nendobj\n" +
            "4 0 obj\n<</Length ${content.length}>>\nstream\n$content\nendstream\nendobj\n5 0 obj\n$font\nendobj\n" +
            "6 0 obj\n<</Type /XObject /Subtype /Form /Matrix [1 0 0 1 0 50] /Length ${form.length}>>\nstream\n$form\nendstream\nendobj\n" +
            "trailer <</Size 7 /Root 1 0 R>>\n%%EOF\n"
        val found = quads(PdfTextExtractor.parse(pdf.toByteArray(Charsets.ISO_8859_1))!!, "ab")
        assertQuad(listOf(100f, 58.8f, 111f, 58.8f, 100f, 47.8f, 111f, 47.8f), found[0].single())
    }

    @Test
    fun placesInThePageFollowItsRotationAndItsVisiblePart() {
        val point = floatArrayOf(50f, 100f)
        fun at(attributes: String): FloatArray =
            PdfTextExtractor.pageGeometry(page("", attributes), 0)!!.let { geometry ->
                val there = geometry.toPage(point)
                assertArrayEquals(point, geometry.toPdf(there), 0.001f)
                there
            }
        assertArrayEquals(floatArrayOf(0.25f, 0.75f), at("/MediaBox [0 0 200 400]"), 0.001f)
        // Turned clockwise, the left side is up: the bottom left corner goes to the top left one.
        assertArrayEquals(floatArrayOf(0.25f, 0.25f), at("/MediaBox [0 0 200 400] /Rotate 90"), 0.001f)
        assertArrayEquals(floatArrayOf(0.75f, 0.25f), at("/MediaBox [0 0 200 400] /Rotate 180"), 0.001f)
        assertArrayEquals(floatArrayOf(0.75f, 0.75f), at("/MediaBox [0 0 200 400] /Rotate -90"), 0.001f)
        // Only a part is shown; the corners can come in any order and go out of the page.
        assertArrayEquals(
            floatArrayOf(0.2f, 0.8f), at("/MediaBox [0 0 200 400] /CropBox [140 420 30 20]"), 0.02f
        )
    }

    @Test
    fun aPageIsRecognizedByItsShape() {
        val geometry = PdfPageGeometry.of(floatArrayOf(0f, 0f, 595f, 842f), null, 90)!!
        assertTrue(geometry.matches(842, 595))
        assertFalse(geometry.matches(595, 842))
        assertNull(PdfPageGeometry.of(floatArrayOf(0f, 0f, 100f, 100f), floatArrayOf(200f, 200f, 300f, 300f), 0))
        assertEquals(612f, PdfPageGeometry.of(null, null, 0)!!.width, 0f)
    }

    @Test
    fun theNearestCharacterIsTheOneOfTheSameLine() {
        val text = PdfTextExtractor.extractPlacedText(page("BT /F1 10 Tf 20 300 Td (AB) Tj 0 -12 Td (CD) Tj ET"), 0)!!
        assertEquals(text.text.indexOf('B'), text.nearest(28f, 303f, 30f))
        // Past the end of the first line, the last letter of it.
        assertEquals(text.text.indexOf('B'), text.nearest(45f, 303f, 30f))
        assertEquals(text.text.indexOf('C'), text.nearest(21f, 290f, 30f))
        assertEquals(-1, text.nearest(150f, 100f, 30f))
    }

    @Test
    fun fontsWithoutWidthsAndOlderChineseEncodingsArePlaced() {
        fun placed(fontDict: String, content: String): PdfPageText {
            val pdf = "%PDF-1.4\n1 0 obj\n<</Type /Catalog /Pages 2 0 R>>\nendobj\n" +
                "2 0 obj\n<</Type /Pages /Kids [3 0 R] /Count 1>>\nendobj\n" +
                "3 0 obj\n<</Type /Page /Contents 4 0 R /Resources <</Font <</F1 5 0 R>>>>>>\nendobj\n" +
                "4 0 obj\n<</Length ${content.length}>>\nstream\n$content\nendstream\nendobj\n5 0 obj\n$fontDict\nendobj\n" +
                "6 0 obj\n<</Type /Font /Subtype /CIDFontType2 /BaseFont /SimSun /DW 1000>>\nendobj\n" +
                "trailer <</Size 7 /Root 1 0 R>>\n%%EOF\n"
            return PdfTextExtractor.extractPlacedText(PdfTextExtractor.parse(pdf.toByteArray(Charsets.ISO_8859_1))!!, 0)!!
        }
        // Helvetica: H 722, i 222.
        val latin = placed("<</Type /Font /Subtype /Type1 /BaseFont /Helvetica>>", "BT /F1 10 Tf 0 0 Td (Hi) Tj ET")
        assertEquals(9.44f, latin.quads(0, 2).single()[2], 0.01f)
        // 批注 in GBK is C5 FA D7 A2.
        val chinese = placed(
            "<</Type /Font /Subtype /Type0 /BaseFont /SimSun /Encoding /GBK-EUC-H /DescendantFonts [6 0 R]>>",
            "BT /F1 10 Tf 0 0 Td <41C5FAD7A2> Tj ET"
        )
        assertEquals("A批注", chinese.text)
        assertEquals(5f, chinese.quads(1, 3).single()[0], 0.01f)
        assertEquals(25f, chinese.quads(1, 3).single()[2], 0.01f)
    }

    @Test
    fun anEncryptedDocumentHasNoTextToSearch() {
        val pdf = "%PDF-1.4\n1 0 obj\n<</Type /Catalog /Pages 2 0 R>>\nendobj\n" +
            "2 0 obj\n<</Type /Pages /Kids [3 0 R] /Count 1>>\nendobj\n3 0 obj\n<</Type /Page>>\nendobj\n" +
            "4 0 obj\n<</Filter /Standard>>\nendobj\ntrailer <</Size 5 /Root 1 0 R /Encrypt 4 0 R>>\n%%EOF\n"
        val parsed = PdfTextExtractor.parse(pdf.toByteArray(Charsets.ISO_8859_1))!!
        assertTrue(parsed.isEncrypted)
        assertNull(PdfTextExtractor.extractPlacedText(parsed, 0))
    }
}
