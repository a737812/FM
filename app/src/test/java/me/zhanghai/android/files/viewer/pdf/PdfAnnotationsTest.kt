/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.pdf

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.Deflater

class PdfAnnotationsTest {

    private val date = "D:20261231120000Z"
    private val link = "<</Type /Annot /Subtype /Link /Rect [1 2 3 4] /Border [0 0 0]>>"

    /** Two pages; the first one with a link in place, the second one with what [secondPage] says. */
    private fun objects(secondPage: String = "") = listOf(
        "<</Type /Catalog /Pages 2 0 R>>",
        "<</Type /Pages /Kids [3 0 R 4 0 R] /Count 2 /MediaBox [0 0 200 400]>>",
        "<</Type/Page/Parent 2 0 R/Contents 5 0 R/Annots[$link]/Name#20X (a \\) >> b)>>",
        "<</Type /Page /Parent 2 0 R /Rotate 90 $secondPage>>",
        "<</Length 9>>\nstream\n0 0 m 1 l\nendstream",
        "[$link 7 0 R]",
        "<</Type /Annot /Subtype /Text /Rect [5 5 25 25] /Contents (from another app)>>"
    )

    /** With a table of cross-references. */
    private fun classicPdf(secondPage: String = "", trailerExtra: String = "", ending: String = "\n"): ByteArray {
        val out = StringBuilder("%PDF-1.4\n%\u00E2\u00E3\n")
        val offsets = ArrayList<Int>()
        for ((i, body) in objects(secondPage).withIndex()) {
            offsets.add(out.length)
            out.append("${i + 1} 0 obj\n$body\nendobj\n")
        }
        val xref = out.length
        out.append("xref\n0 ${offsets.size + 1}\n0000000000 65535 f \n")
        for (offset in offsets) out.append(offset.toString().padStart(10, '0')).append(" 00000 n \n")
        out.append("trailer\n<</Size ${offsets.size + 1} /Root 1 0 R /ID [<00FF> <00FF>] $trailerExtra>>\n")
        out.append("startxref\n$xref\n%%EOF$ending")
        return out.toString().toByteArray(Charsets.ISO_8859_1)
    }

    private fun deflate(data: ByteArray): ByteArray {
        val deflater = Deflater().apply { setInput(data); finish() }
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(1024)
        while (!deflater.finished()) out.write(buffer, 0, deflater.deflate(buffer))
        deflater.end()
        return out.toByteArray()
    }

    /** With an object stream and a compressed stream of cross-references with a predictor. */
    private fun modernPdf(secondPage: String = "", trailerExtra: String = ""): ByteArray {
        val out = ByteArrayOutputStream()
        fun write(text: String) = out.write(text.toByteArray(Charsets.ISO_8859_1))
        val all = objects(secondPage)
        write("%PDF-1.5\n")
        val contentOffset = out.size()
        write("5 0 obj\n${all[4]}\nendobj\n")
        val inStream = listOf(1, 2, 3, 4, 6, 7)
        val header = StringBuilder()
        val bodies = StringBuilder()
        for (number in inStream) {
            header.append("$number ${bodies.length} ")
            bodies.append(all[number - 1]).append(' ')
        }
        val objectStream = deflate((header.toString() + bodies.trimEnd()).toByteArray(Charsets.ISO_8859_1))
        val streamOffset = out.size()
        write("8 0 obj\n<</Type /ObjStm /N 6 /First ${header.length} /Filter /FlateDecode /Length 10 0 R>>\nstream\r\n")
        out.write(objectStream)
        write("\r\nendstream\nendobj\n")
        val lengthOffset = out.size()
        write("10 0 obj ${objectStream.size} endobj\n")
        val xref = out.size()
        val rows = ArrayList<IntArray>()
        rows.add(intArrayOf(0, 0, 255))
        for (number in 1..10) {
            rows.add(
                when (number) {
                    5 -> intArrayOf(1, contentOffset, 0)
                    8 -> intArrayOf(1, streamOffset, 0)
                    9 -> intArrayOf(1, xref, 0)
                    10 -> intArrayOf(1, lengthOffset, 0)
                    else -> intArrayOf(2, 8, inStream.indexOf(number))
                }
            )
        }
        val table = ByteArrayOutputStream()
        var above = ByteArray(4)
        for (row in rows) {
            val bytes = byteArrayOf(row[0].toByte(), (row[1] shr 8).toByte(), row[1].toByte(), row[2].toByte())
            table.write(2)
            for (i in bytes.indices) table.write(bytes[i] - above[i])
            above = bytes
        }
        val data = deflate(table.toByteArray())
        write(
            "9 0 obj\n<</Type /XRef /Size 11 /W [1 2 1] /Root 1 0 R /Filter [/FlateDecode] " +
                "/DecodeParms [<</Predictor 12 /Columns 4>>] /Length ${data.size} $trailerExtra>>\nstream\n"
        )
        out.write(data)
        write("\nendstream\nendobj\nstartxref\n$xref\n%%EOF")
        return out.toByteArray()
    }

    private fun open(bytes: ByteArray) = PdfFileStructure.open(PdfByteSource(bytes))

    private val area = floatArrayOf(20f, 310f, 80f, 310f, 20f, 298f, 80f, 298f)

    private fun highlight(name: String = "om-1") =
        PdfMarkup(PdfMarkup.Kind.HIGHLIGHT, 0xFFEB3B, areas = listOf(area), name = name)

    private val allKinds = listOf(
        highlight(),
        PdfMarkup(PdfMarkup.Kind.UNDERLINE, 0xE53935, areas = listOf(area, area), name = "om-2"),
        PdfMarkup(
            PdfMarkup.Kind.INK, 0x1E88E5, strokes = listOf(floatArrayOf(1f, 2f, 3.5f, 4f), floatArrayOf(9f, 9f)),
            strokeWidth = 2.5f, name = "om-3"
        ),
        PdfMarkup(
            PdfMarkup.Kind.NOTE, 0xFFEB3B, icon = floatArrayOf(10f, 20f, 30f, 40f), text = "批注 (ñ)\nline", name = "om-4"
        )
    )

    /** Adds [changes] and checks what is always so. */
    private fun save(original: ByteArray, changes: List<PdfPageChange>): ByteArray {
        val before = open(original)
        val update = PdfAnnotations.update(before, changes, date, original.last() == 10.toByte())
        val result = original + update
        assertArrayEquals(original, result.copyOf(original.size))
        PdfAnnotations.check(open(result), before, changes)
        // What is on the pages is still found, by the reader for damaged files too.
        assertEquals(before.pages.size, PdfTextExtractor.parse(result)!!.pageCount)
        return result
    }

    private fun assertAllKinds(read: List<PdfMarkup>) {
        assertEquals(allKinds.map { it.kind }, read.map { it.kind })
        assertEquals(allKinds.map { it.color }, read.map { it.color })
        assertEquals(allKinds.map { it.name }, read.map { it.name })
        assertTrue(read.all { it.isOwn && it.objectNumber > 0 })
        assertArrayEquals(area, read[0].areas.single(), 0.001f)
        assertEquals(2, read[1].areas.size)
        assertArrayEquals(allKinds[2].strokes[0], read[2].strokes[0], 0.001f)
        assertArrayEquals(allKinds[2].strokes[1], read[2].strokes[1], 0.001f)
        assertEquals(2.5f, read[2].strokeWidth, 0.001f)
        assertEquals("批注 (ñ)\nline", read[3].text)
        assertArrayEquals(allKinds[3].icon, read[3].icon, 0.001f)
    }

    @Test
    fun annotationsAreAddedAfterTheDocumentWithBothKindsOfCrossReference() {
        for (original in listOf(classicPdf(), classicPdf(ending = ""), modernPdf())) {
            val modern = original[7] == '5'.code.toByte()
            assertEquals(modern, open(original).usesXrefStream)
            val result = save(original, listOf(PdfPageChange(1, allKinds, emptySet())))
            val structure = open(result)
            assertEquals(modern, structure.usesXrefStream)
            assertEquals(open(original).lastXref, structure.trailer["Prev"]!!.whole())
            assertAllKinds(PdfAnnotations.read(structure, 1))
            assertTrue(PdfAnnotations.read(structure, 0).isEmpty())
            assertEquals(90, structure.pages[1].geometry!!.rotation)
            assertEquals(400f, structure.pages[1].geometry!!.width, 0f)
        }
    }

    @Test
    fun whatAPageHadStaysAsItWasWritten() {
        for (original in listOf(classicPdf(), modernPdf())) {
            val result = save(original, listOf(PdfPageChange(0, listOf(highlight()), emptySet())))
            val structure = open(result)
            val page = structure.objectAt(3)!!.value
            assertEquals("(a \\) >> b)", page["Name X"]!!.text())
            assertTrue(page.text().contains("/Name#20X"))
            val items = structure.annotationItems(structure.pages[0])
            assertEquals(link, items[0].text())
            assertEquals(2, items.size)
            // Only that page, the annotation and how it looks are new.
            val added = String(result, original.size, result.size - original.size, Charsets.ISO_8859_1)
            assertEquals(if (structure.usesXrefStream) 4 else 3, Regex("""\d+ 0 obj""").findAll(added).count())
        }
    }

    @Test
    fun annotationsInAnArrayOfTheirOwnAreKept() {
        for (original in listOf(classicPdf("/Annots 6 0 R"), modernPdf("/Annots 6 0 R"))) {
            val before = PdfAnnotations.read(open(original), 1)
            assertEquals("from another app", before.single().text)
            assertFalse(before.single().isOwn)
            val structure = open(save(original, listOf(PdfPageChange(1, listOf(highlight()), emptySet()))))
            assertEquals(3, structure.annotationItems(structure.pages[1]).size)
            assertEquals(listOf(PdfMarkup.Kind.NOTE, PdfMarkup.Kind.HIGHLIGHT), PdfAnnotations.read(structure, 1).map { it.kind })
        }
    }

    @Test
    fun savedAnnotationsAreTakenAwayAndMoreCanBeAdded() {
        for (original in listOf(classicPdf(), modernPdf())) {
            val first = save(original, listOf(PdfPageChange(0, allKinds, emptySet()), PdfPageChange(1, allKinds, emptySet())))
            val saved = PdfAnnotations.read(open(first), 0)
            val second = save(
                first, listOf(PdfPageChange(0, listOf(highlight("om-9")), setOf(saved[0].objectNumber, saved[2].objectNumber)))
            )
            val structure = open(second)
            assertEquals(listOf("om-2", "om-4", "om-9"), PdfAnnotations.read(structure, 0).map { it.name })
            assertAllKinds(PdfAnnotations.read(structure, 1))
            val rest = PdfAnnotations.read(structure, 0).map { it.objectNumber }.toSet()
            val third = open(save(second, listOf(PdfPageChange(0, emptyList(), rest))))
            assertEquals(link, third.annotationItems(third.pages[0]).single().text())
        }
    }

    private fun assertRefused(reason: PdfStructureException.Reason, bytes: ByteArray) {
        try {
            open(bytes)
        } catch (e: PdfStructureException) {
            assertEquals(reason, e.reason)
            return
        }
        fail("It was not refused")
    }

    @Test
    fun encryptedAndDamagedDocumentsAreRefused() {
        val encrypted = PdfStructureException.Reason.ENCRYPTED
        val unsupported = PdfStructureException.Reason.UNSUPPORTED
        assertRefused(encrypted, classicPdf(trailerExtra = "/Encrypt 5 0 R"))
        assertRefused(encrypted, modernPdf(trailerExtra = "/Encrypt 5 0 R"))
        val good = String(classicPdf(), Charsets.ISO_8859_1)
        fun changed(from: String, to: String): ByteArray {
            assertTrue(from in good)
            return good.replaceFirst(from, to).toByteArray(Charsets.ISO_8859_1)
        }
        assertRefused(unsupported, ByteArray(0))
        assertRefused(unsupported, "%PDF-1.4\n".toByteArray())
        // Something moved: nothing is where the file says.
        assertRefused(unsupported, changed("%PDF-1.4\n", "%PDF-1.4\n%moved\n"))
        // By one line break, everything is still there after a white space, and it is checked.
        assertEquals(2, open(changed("%PDF-1.4\n", "%PDF-1.4\n\n")).pages.size)
        assertRefused(unsupported, changed("%PDF-1.4\n", "junk\n%PDF-1.4\n"))
        assertRefused(unsupported, changed("startxref\n", "startxref\n9"))
        assertRefused(unsupported, changed("/Kids [3 0 R 4 0 R]", "/Kids [3 0 R 3 0 R]"))
        assertRefused(unsupported, changed("/Kids [3 0 R 4 0 R]", "/Kids [3 0 R 9 0 R]"))
        // Cut anywhere, and with any byte lost, it is refused or it is read; it never fails otherwise.
        for (whole in listOf(classicPdf(), modernPdf())) {
            for (cut in 0 until whole.size) {
                for (bytes in listOf(whole.copyOf(cut), whole.copyOfRange(0, cut) + whole.copyOfRange(cut + 1, whole.size))) {
                    try {
                        val structure = open(bytes)
                        for (page in structure.pages.indices) PdfAnnotations.read(structure, page)
                    } catch (_: PdfStructureException) {
                    }
                }
            }
        }
    }

    @Test
    fun aSignedDocumentIsRecognized() {
        assertFalse(open(classicPdf()).isSigned)
        val signed = String(classicPdf(), Charsets.ISO_8859_1)
            .replace("<</Type /Catalog /Pages 2 0 R>>", "<</Pages 2 0 R/AcroForm<</SigFlags 3>>>>".padEnd(31))
        // The catalog is longer: only its reading is tested, so the offsets are made again.
        val body = signed.substringBefore("xref\n0")
        val xref = StringBuilder("xref\n0 8\n0000000000 65535 f \n")
        for (n in 1..7) xref.append(body.indexOf("\n$n 0 obj").plus(1).toString().padStart(10, '0')).append(" 00000 n \n")
        val file = body + xref + "trailer\n<</Size 8 /Root 1 0 R>>\nstartxref\n${body.length}\n%%EOF\n"
        assertTrue(open(file.toByteArray(Charsets.ISO_8859_1)).isSigned)
    }

    @Test
    fun aFileForOldAndNewReadersIsReadAndUpdated() {
        // The table hides object 6 as free, and a stream says where it is.
        val base = String(classicPdf("/Annots 6 0 R"), Charsets.ISO_8859_1).substringBefore("xref\n0")
        val stream = base.length
        val place = base.indexOf("\n6 0 obj") + 1
        val row = "01" + place.toString(16).padStart(4, '0') + "00"
        val body = base + "8 0 obj\n<</Type /XRef /Size 9 /W [1 2 1] /Index [6 1] /Length 4>>\nstream\n" +
            String(ByteArray(4) { row.substring(it * 2, it * 2 + 2).toInt(16).toByte() }, Charsets.ISO_8859_1) +
            "\nendstream\nendobj\n"
        val xref = StringBuilder("xref\n0 8\n0000000000 65535 f \n")
        for (n in 1..7) {
            xref.append(if (n == 6) "0000000000 00000 f \n" else
                (body.indexOf("\n$n 0 obj") + 1).toString().padStart(10, '0') + " 00000 n \n")
        }
        val file = (body + xref + "trailer\n<</Size 9 /Root 1 0 R /XRefStm $stream>>\nstartxref\n${body.length}\n%%EOF\n")
            .toByteArray(Charsets.ISO_8859_1)
        val structure = open(save(file, listOf(PdfPageChange(1, listOf(highlight()), emptySet()))))
        assertEquals(3, structure.annotationItems(structure.pages[1]).size)
    }

    @Test
    fun editsAreUndoneAndCancelEachOther() {
        val edits = PdfMarkupEdits()
        val saved = PdfMarkup(PdfMarkup.Kind.NOTE, 0, icon = floatArrayOf(0f, 0f, 9f, 9f), name = "om-s", objectNumber = 12)
        val a = highlight("om-a")
        assertFalse(edits.isModified)
        edits.add(3, a)
        assertEquals(listOf(saved, a), edits.apply(3, listOf(saved)))
        assertEquals(listOf(saved), edits.apply(2, listOf(saved)))
        edits.remove(3, a)
        assertFalse(edits.isModified)
        edits.remove(3, saved)
        assertTrue(edits.apply(3, listOf(saved)).isEmpty())
        assertEquals(setOf(12), edits.changes().single().removed)
        assertTrue(edits.changes().single().added.isEmpty())
        assertEquals(3, edits.undo())
        assertEquals(3, edits.undo())
        assertEquals(listOf(a), edits.changes().single().added)
        assertEquals(3, edits.undo())
        assertEquals(-1, edits.undo())
        assertTrue(edits.isEmpty)
    }

    @Test
    fun numbersAreWrittenAsPdfReadsThem() {
        assertEquals("0", PdfAnnotations.number(0f))
        assertEquals("-0.5", PdfAnnotations.number(-0.5f))
        assertEquals("12.346", PdfAnnotations.number(12.3456f))
        assertEquals("1000000", PdfAnnotations.number(1e6f))
        assertEquals("0", PdfAnnotations.number(-0.0001f))
    }

    @Test
    fun aTouchFindsTheAnnotationUnderIt() {
        assertTrue(highlight().isAt(50f, 305f, 2f))
        assertFalse(highlight().isAt(50f, 330f, 2f))
        val ink = allKinds[2]
        assertTrue(ink.isAt(2f, 3f, 1f))
        assertFalse(ink.isAt(6f, 7f, 0.5f))
        val straight = FloatArray(200) { if (it % 2 == 0) it / 2f else 5f }
        assertArrayEquals(floatArrayOf(0f, 5f, 99f, 5f), PdfMarkup.simplified(straight, 0.1f), 0f)
        val corner = floatArrayOf(0f, 0f, 5f, 0f, 10f, 0f, 10f, 5f, 10f, 10f)
        assertArrayEquals(floatArrayOf(0f, 0f, 10f, 0f, 10f, 10f), PdfMarkup.simplified(corner, 0.1f), 0f)
    }
}
