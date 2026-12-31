/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.pdf

import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Reads and writes the annotations of a PDF. They are added with an incremental update: new
 * versions of the pages changed, the annotations and a cross-reference to them, all after the end
 * of the file. Not a byte of what was there changes, so a signature stays valid and any reader
 * can go back to the document as it was.
 */
object PdfAnnotations {

    /** The annotations of a page that this app can show. */
    fun read(file: PdfFileStructure, page: Int): List<PdfMarkup> {
        val out = ArrayList<PdfMarkup>()
        for (item in file.annotationItems(file.pages[page])) {
            // One that is written in an odd way is not shown; the others are.
            val markup = try {
                readOne(file, item)
            } catch (_: PdfStructureException) {
                null
            } catch (_: PdfSyntax.Incomplete) {
                null
            }
            markup?.let { out.add(it) }
        }
        return out
    }

    private fun readOne(file: PdfFileStructure, item: PdfValue): PdfMarkup? {
        val dictionary = file.resolve(item)?.takeIf { it.isDictionary } ?: return null
        val subtype = file.resolve(dictionary["Subtype"])?.name()
        val kind = PdfMarkup.Kind.values().find { it.subtype == subtype } ?: return null
        val flags = file.resolve(dictionary["F"])?.whole() ?: 0L
        if (flags and HIDDEN_FLAGS != 0L) return null
        // A reply to another annotation is part of its conversation, not of the page.
        if (kind == PdfMarkup.Kind.NOTE && dictionary["IRT"] != null) return null
        val number = item.reference()?.first ?: 0
        val name = textOf(file.resolve(dictionary["NM"]))
        val color = colorOf(file.numbers(dictionary["C"]), kind)
        return when (kind) {
            PdfMarkup.Kind.HIGHLIGHT, PdfMarkup.Kind.UNDERLINE -> {
                val points = file.numbers(dictionary["QuadPoints"]) ?: return null
                val areas = (0 until points.size / 8).map { points.copyOfRange(it * 8, it * 8 + 8) }
                if (areas.isEmpty()) null else PdfMarkup(kind, color, areas = areas, name = name, objectNumber = number)
            }
            PdfMarkup.Kind.INK -> {
                val list = file.resolve(dictionary["InkList"])?.takeIf { it.isArray } ?: return null
                val strokes = list.items().mapNotNull { file.numbers(it) }.filter { it.size >= 2 && it.size % 2 == 0 }
                val style = file.resolve(dictionary["BS"])?.takeIf { it.isDictionary }
                val width = style?.let { file.resolve(it["W"])?.number() } ?: 1.0
                if (strokes.isEmpty()) null else PdfMarkup(
                    kind, color, strokes = strokes, strokeWidth = width.toFloat(), name = name, objectNumber = number
                )
            }
            PdfMarkup.Kind.NOTE -> {
                val box = file.numbers(dictionary["Rect"])?.takeIf { it.size == 4 } ?: return null
                val icon = floatArrayOf(minOf(box[0], box[2]), minOf(box[1], box[3]), maxOf(box[0], box[2]), maxOf(box[1], box[3]))
                val text = textOf(file.resolve(dictionary["Contents"]))
                PdfMarkup(kind, color, icon = icon, text = text, name = name, objectNumber = number)
            }
        }
    }

    private fun colorOf(parts: FloatArray?, kind: PdfMarkup.Kind): Int {
        fun rgb(r: Float, g: Float, b: Float): Int {
            fun byte(v: Float) = (v * 255).roundToInt().coerceIn(0, 255)
            return (byte(r) shl 16) or (byte(g) shl 8) or byte(b)
        }
        return when (parts?.size) {
            1 -> rgb(parts[0], parts[0], parts[0])
            3 -> rgb(parts[0], parts[1], parts[2])
            4 -> (1 - parts[3]).let { rgb((1 - parts[0]) * it, (1 - parts[1]) * it, (1 - parts[2]) * it) }
            else -> if (kind == PdfMarkup.Kind.INK || kind == PdfMarkup.Kind.UNDERLINE) 0x000000 else 0xFFEB3B
        }
    }

    private fun textOf(value: PdfValue?): String {
        val bytes = value?.string() ?: return ""
        fun starts(vararg mark: Int) = bytes.size >= mark.size && mark.indices.all { bytes[it].toInt() and 0xFF == mark[it] }
        return when {
            starts(0xFE, 0xFF) -> String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
            starts(0xFF, 0xFE) -> String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
            starts(0xEF, 0xBB, 0xBF) -> String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
            else -> String(bytes, Charsets.ISO_8859_1)
        }
    }

    // --- Writing ---

    /**
     * What has to go after the end of [file] for its pages to have [changes]. [date] is a PDF date
     * (`D:20261231120000Z`). [endsWithLine] says whether the last byte of the file ends a line.
     */
    fun update(file: PdfFileStructure, changes: List<PdfPageChange>, date: String, endsWithLine: Boolean): ByteArray {
        require(changes.isNotEmpty())
        val out = Output(file.size)
        if (!endsWithLine) out.text("\n")
        var next = file.nextObject
        /** Object number to where it is and its generation. */
        val written = java.util.TreeMap<Int, Pair<Long, Int>>()
        fun begin(number: Int, generation: Int = 0) {
            written[number] = out.position to generation
            out.text("$number $generation obj\n")
        }
        for (change in changes) {
            val page = file.pages[change.page]
            val references = ArrayList<Int>()
            for (markup in change.added) {
                val appearance = next++
                val number = next++
                begin(appearance)
                writeAppearance(out, markup)
                begin(number)
                writeAnnotation(out, markup, appearance, page, date)
                references.add(number)
            }
            // Before the new version of the page is put together: what it has now.
            val dictionary = file.objectAt(page.number)?.value
                ?: throw PdfStructureException.unsupported("There is no page ${page.number}")
            val kept = file.annotationItems(page).filter { it.reference()?.first !in change.removed }
            begin(page.number, page.generation)
            writePage(out, dictionary, kept, references)
        }
        writeCrossReference(out, file, written, next, date)
        return out.toByteArray()
    }

    /** The page as it was, byte for byte, but for its /Annots. */
    private fun writePage(out: Output, page: PdfValue, kept: List<PdfValue>, added: List<Int>) {
        out.text("<<")
        for (entry in page.entries()) {
            if (entry.key == "Annots") continue
            out.text("\n")
            out.value(entry.rawKey)
            out.text(" ")
            out.value(entry.value)
        }
        if (kept.isNotEmpty() || added.isNotEmpty()) {
            out.text("\n/Annots [")
            for (item in kept) {
                out.text("\n")
                out.value(item)
            }
            for (number in added) out.text("\n$number 0 R")
            out.text("\n]")
        }
        out.text("\n>>\nendobj\n")
    }

    private fun writeAnnotation(out: Output, markup: PdfMarkup, appearance: Int, page: PdfFileStructure.Page, date: String) {
        val b = markup.bounds()
        out.text("<</Type /Annot /Subtype /${markup.kind.subtype}\n/Rect [${numbers(*b)}]\n")
        out.text("/P ${page.number} ${page.generation} R\n/F 4 /C [${color(markup.color)}]\n")
        out.text("/NM ")
        out.string(markup.name)
        out.text("\n/M ($date) /CreationDate ($date)\n")
        when (markup.kind) {
            PdfMarkup.Kind.HIGHLIGHT, PdfMarkup.Kind.UNDERLINE ->
                out.text("/QuadPoints [${markup.areas.joinToString(" ") { numbers(*it) }}]\n")
            PdfMarkup.Kind.INK -> {
                out.text("/InkList [${markup.strokes.joinToString(" ") { "[${numbers(*it)}]" }}]\n")
                out.text("/BS <</Type /Border /W ${number(markup.strokeWidth)} /S /S>>\n")
            }
            PdfMarkup.Kind.NOTE -> out.text("/Name /Note\n")
        }
        if (markup.text.isNotEmpty()) {
            out.text("/Contents ")
            out.string(markup.text)
            out.text("\n")
        }
        out.text("/AP <</N $appearance 0 R>>>>\nendobj\n")
    }

    /** How the annotation looks, for the readers that do not draw it by themselves. */
    private fun writeAppearance(out: Output, markup: PdfMarkup) {
        val b = markup.bounds()
        val content = StringBuilder()
        var resources = "<<>>"
        when (markup.kind) {
            PdfMarkup.Kind.HIGHLIGHT -> {
                // Multiplied, the letters stay black under the color.
                resources = "<</ExtGState <</G0 <</Type /ExtGState /BM /Multiply /ca 1 /AIS false>>>>>>"
                content.append("/G0 gs ${color(markup.color)} rg\n")
                for (a in markup.areas) {
                    content.append(numbers(a[0], a[1])).append(" m ").append(numbers(a[2], a[3])).append(" l ")
                    content.append(numbers(a[6], a[7])).append(" l ").append(numbers(a[4], a[5])).append(" l h f\n")
                }
            }
            PdfMarkup.Kind.UNDERLINE -> {
                content.append("${color(markup.color)} RG\n")
                for (area in markup.areas) {
                    val line = PdfMarkup.underline(area)
                    content.append(number(line[4])).append(" w ").append(numbers(line[0], line[1])).append(" m ")
                    content.append(numbers(line[2], line[3])).append(" l S\n")
                }
            }
            PdfMarkup.Kind.INK -> {
                content.append("${color(markup.color)} RG ${number(markup.strokeWidth)} w 1 J 1 j\n")
                for (stroke in markup.strokes) {
                    content.append(numbers(stroke[0], stroke[1])).append(" m\n")
                    // A single point is a dot: a line of no length with round ends.
                    if (stroke.size < 4) content.append(numbers(stroke[0], stroke[1])).append(" l\n")
                    for (i in 2 until stroke.size - 1 step 2) content.append(numbers(stroke[i], stroke[i + 1])).append(" l\n")
                    content.append("S\n")
                }
            }
            PdfMarkup.Kind.NOTE -> {
                val w = b[2] - b[0]
                val h = b[3] - b[1]
                content.append("${color(markup.color)} rg 0.2 0.2 0.2 RG ${number(w * 0.05f)} w\n")
                content.append("${numbers(b[0] + w * 0.05f, b[1] + h * 0.05f, w * 0.9f, h * 0.9f)} re B\n")
                for (row in 1..3) {
                    val y = b[1] + h * (0.1f + row * 0.2f)
                    content.append("${numbers(b[0] + w * 0.2f, y)} m ${numbers(b[0] + w * 0.8f, y)} l S\n")
                }
            }
        }
        out.text("<</Type /XObject /Subtype /Form /FormType 1 /BBox [${numbers(*b)}] /Resources $resources ")
        out.text("/Length ${content.length}>>\nstream\n$content\nendstream\nendobj\n")
    }

    private fun writeCrossReference(
        out: Output, file: PdfFileStructure, written: java.util.TreeMap<Int, Pair<Long, Int>>, next: Int, date: String
    ) {
        val xref = out.position
        val trailer = StringBuilder()
        for (key in arrayOf("Root", "Info")) file.trailer[key]?.let { trailer.append("/$key ${it.text()}\n") }
        file.resolve(file.trailer["ID"])?.takeIf { it.isArray }?.items()?.firstOrNull()?.string()?.let { first ->
            // The first part is the document's for ever and the second one is of this version.
            val version = MessageDigest.getInstance("MD5").run {
                update(first)
                update("$date $xref".toByteArray())
                digest()
            }
            trailer.append("/ID [<${hex(first)}> <${hex(version)}>]\n")
        }
        trailer.append("/Prev ${file.lastXref}\n")
        if (file.usesXrefStream) {
            written[next] = xref to 0
            val data = ByteArrayOutputStream()
            for ((_, place) in written) {
                val (position, generation) = place
                data.write(1)
                for (shift in 40 downTo 0 step 8) data.write((position ushr shift).toInt() and 0xFF)
                data.write(generation ushr 8)
                data.write(generation and 0xFF)
            }
            val index = sections(written.keys).joinToString(" ") { "${it.first} ${it.last - it.first + 1}" }
            out.text("$next 0 obj\n<</Type /XRef /Size ${next + 1} /W [1 6 2] /Index [$index]\n$trailer")
            out.text("/Length ${data.size()}>>\nstream\n")
            out.bytes(data.toByteArray())
            out.text("\nendstream\nendobj\n")
        } else {
            // Object 0 is always free; some readers expect every table to start with it.
            out.text("xref\n0 1\n0000000000 65535 f\r\n")
            for (section in sections(written.keys)) {
                out.text("${section.first} ${section.last - section.first + 1}\n")
                for (number in section) {
                    val (position, generation) = written.getValue(number)
                    if (position > 9_999_999_999L) throw PdfStructureException.unsupported("The file is too large")
                    // Twenty bytes each, with an end of line of two.
                    out.text(position.toString().padStart(10, '0') + " " + generation.toString().padStart(5, '0') + " n\r\n")
                }
            }
            out.text("trailer\n<</Size $next\n$trailer>>\n")
        }
        out.text("startxref\n$xref\n%%EOF\n")
    }

    private fun sections(numbers: Collection<Int>): List<IntRange> {
        val out = ArrayList<IntRange>()
        for (number in numbers) {
            val last = out.lastOrNull()
            if (last != null && last.last + 1 == number) out[out.size - 1] = last.first..number else out.add(number..number)
        }
        return out
    }

    /**
     * Reads [updated], which was [before] with an update of [changes] added, and makes sure that
     * it is what it had to be. Nothing takes the place of a document without this.
     */
    fun check(updated: PdfFileStructure, before: PdfFileStructure, changes: List<PdfPageChange>) {
        fun fail(message: String): Nothing = throw PdfStructureException.unsupported("After writing: $message")
        if (updated.pages.size != before.pages.size) fail("${updated.pages.size} pages")
        if (updated.trailer["Root"]?.text() != before.trailer["Root"]?.text()) fail("another catalog")
        for ((i, page) in updated.pages.withIndex()) if (page.number != before.pages[i].number) fail("another page $i")
        for (change in changes) {
            val old = before.objectAt(before.pages[change.page].number)!!.value.entries().filter { it.key != "Annots" }
            val new = updated.objectAt(updated.pages[change.page].number)!!.value.entries().filter { it.key != "Annots" }
            if (old.map { it.key to it.value.text() } != new.map { it.key to it.value.text() }) fail("the page ${change.page}")
            val kept = before.annotationItems(before.pages[change.page]).filter { it.reference()?.first !in change.removed }
            val now = updated.annotationItems(updated.pages[change.page])
            if (now.size != kept.size + change.added.size) fail("${now.size} annotations")
            if (now.take(kept.size).map { it.text() } != kept.map { it.text() }) fail("other annotations")
            for ((item, markup) in now.drop(kept.size).zip(change.added)) {
                val read = readOne(updated, item)
                if (read == null || read.kind != markup.kind || read.name != markup.name || read.text != markup.text) {
                    fail("an annotation")
                }
                val appearance = updated.resolve(updated.resolve(item)!!["AP"])?.get("N")?.reference()
                    ?.let { updated.objectAt(it.first) }
                if (appearance == null || appearance.streamStart < 0) fail("an appearance")
            }
        }
    }

    private class Output(private val base: Long) {
        private val buffer = ByteArrayOutputStream()

        val position: Long get() = base + buffer.size()

        fun text(text: String) = bytes(text.toByteArray(Charsets.ISO_8859_1))

        fun bytes(bytes: ByteArray) = buffer.write(bytes, 0, bytes.size)

        fun value(value: PdfValue) = buffer.write(value.bytes, value.start, value.end - value.start)

        /** A string: as it is when it is plain ASCII, or else in UTF-16. */
        fun string(value: String) {
            if (value.all { it in ' '..'~' }) {
                text("(" + value.replace("\\", "\\\\").replace("(", "\\(").replace(")", "\\)") + ")")
            } else {
                text("<FEFF${hex(value.toByteArray(Charsets.UTF_16BE))}>")
            }
        }

        fun toByteArray(): ByteArray = buffer.toByteArray()
    }

    private fun hex(bytes: ByteArray): String {
        val out = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            out.append("0123456789ABCDEF"[b.toInt() shr 4 and 15]).append("0123456789ABCDEF"[b.toInt() and 15])
        }
        return out.toString()
    }

    private fun color(rgb: Int): String =
        numbers((rgb shr 16 and 0xFF) / 255f, (rgb shr 8 and 0xFF) / 255f, (rgb and 0xFF) / 255f)

    private fun numbers(vararg values: Float): String = values.joinToString(" ") { number(it) }

    /** Three decimals with a point, whatever the language of the phone, and no exponent. */
    internal fun number(value: Float): String {
        if (value.isNaN() || value.isInfinite()) throw PdfStructureException.unsupported("Not a number")
        val thousandths = (value.toDouble() * 1000).roundToLong()
        val sign = if (thousandths < 0) "-" else ""
        val whole = kotlin.math.abs(thousandths) / 1000
        val rest = (kotlin.math.abs(thousandths) % 1000).toString().padStart(3, '0').trimEnd('0')
        return if (rest.isEmpty()) "$sign$whole" else "$sign$whole.$rest"
    }

    /** Invisible (for unknown ones), hidden or not to be seen on a screen. */
    private const val HIDDEN_FLAGS = 2L or 32L
}
