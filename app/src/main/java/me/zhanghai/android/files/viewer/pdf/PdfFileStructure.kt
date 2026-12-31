/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.pdf

import java.io.ByteArrayOutputStream
import java.util.zip.DataFormatException
import java.util.zip.Inflater

/**
 * The structure of a PDF read by its cross-reference (tables and streams), as it has to be to add
 * something to it. [PdfTextExtractor] finds its way in damaged files; this one refuses anything
 * that is not exactly where the file says ([PdfStructureException]), because what is written
 * relies on it.
 */
class PdfFileStructure private constructor(private val source: PdfSource) {

    /** One object: [value], and where its data starts in the file if it is a stream. */
    class PdfObject(val number: Int, val generation: Int, val value: PdfValue, val streamStart: Long)

    class Page(val number: Int, val generation: Int, val geometry: PdfPageGeometry?)

    val size: Long get() = source.size

    /** Where the last cross-reference starts, which the next one has to point to. */
    var lastXref = 0L
        private set

    /** The last cross-reference is a stream (PDF 1.5) and not a table. */
    var usesXrefStream = false
        private set

    /** The first number that no object has. */
    var nextObject = 0
        private set

    /** The dictionary with the trailer's keys. */
    lateinit var trailer: PdfValue
        private set

    lateinit var pages: List<Page>
        private set

    /** Changes made after a signature are shown as such by the readers, although it stays valid. */
    var isSigned = false
        private set

    /**
     * An entry for each object: 0 if there is none, or its kind in the two lowest bits: in use at
     * an offset ([IN_FILE], generation in 16 bits more), in an object stream ([IN_STREAM], its
     * number and the index in 16 bits) or free.
     */
    private var entries = LongArray(1024)
    private var highest = -1

    private fun setEntry(number: Long, value: Long) {
        if (number !in 0 until MAX_OBJECTS) throw PdfStructureException.unsupported("Object number $number")
        val n = number.toInt()
        if (n >= entries.size) entries = entries.copyOf(maxOf(n + 1, minOf(entries.size * 2, MAX_OBJECTS)))
        // The newest comes first.
        if (entries[n] == 0L) entries[n] = value
        highest = maxOf(highest, n)
    }

    private fun load() {
        val tail = source.bytes(maxOf(0, size - TAIL_BYTES), TAIL_BYTES)
        val head = source.bytes(0, 8)
        if (!PdfSyntax.startsWith(head, 0, "%PDF-")) throw PdfStructureException.unsupported("It does not start with %PDF-")
        var at = tail.size - 9
        while (at >= 0 && !PdfSyntax.startsWith(tail, at, "startxref")) at--
        if (at < 0) throw PdfStructureException.unsupported("There is no startxref")
        val numberStart = PdfSyntax.skipSpace(tail, at + 9)
        var numberEnd = numberStart
        while (numberEnd < tail.size && PdfSyntax.isDigit(tail[numberEnd])) numberEnd++
        lastXref = PdfValue(tail, numberStart, numberEnd).whole()
            ?: throw PdfStructureException.unsupported("startxref says nothing")
        val seen = HashSet<Long>()
        var next: Long? = lastXref
        while (next != null) {
            if (!seen.add(next) || seen.size > MAX_SECTIONS) {
                throw PdfStructureException.unsupported("The cross-references go round")
            }
            next = readSection(next, seen.size == 1)
        }
        val declared = trailer["Size"]?.whole() ?: throw PdfStructureException.unsupported("The trailer has no /Size")
        if (declared > MAX_OBJECTS) throw PdfStructureException.unsupported("/Size $declared")
        nextObject = maxOf(declared.toInt(), highest + 1)
        val catalog = resolve(trailer["Root"])?.takeIf { it.isDictionary }
            ?: throw PdfStructureException.unsupported("There is no catalog")
        pages = readPages(catalog)
        val signatureFlags = resolve(resolve(catalog["AcroForm"])?.takeIf { it.isDictionary }?.get("SigFlags"))?.whole()
        isSigned = resolve(catalog["Perms"]) != null || (signatureFlags ?: 0L) and 1L != 0L
    }

    /** Reads a section of the cross-reference and gives where the one before it is. */
    private fun readSection(offset: Long, isLast: Boolean): Long? {
        val start = source.bytes(offset, 64)
        val i = PdfSyntax.skipSpace(start, 0)
        val dictionary = if (PdfSyntax.startsWith(start, i, "xref")) {
            readTable(offset + i + 4, isLast)
        } else {
            readXrefStream(offset, isLast)
        }
        return dictionary["Prev"]?.let {
            it.number()?.toLong()?.takeIf { previous -> previous in 1 until size }
                ?: throw PdfStructureException.unsupported("/Prev ${it.text()}")
        }
    }

    private fun checkTrailer(dictionary: PdfValue, isLast: Boolean) {
        if (dictionary["Encrypt"] != null) {
            throw PdfStructureException(PdfStructureException.Reason.ENCRYPTED, "The document is encrypted")
        }
        if (isLast) trailer = dictionary
    }

    private fun readTable(offset: Long, isLast: Boolean): PdfValue {
        val reader = Reader(offset)
        val numbers = ArrayList<Long>()
        val values = ArrayList<Long>()
        while (true) {
            var token = reader.token()
            if (token == "trailer") break
            val first = token.toLongOrNull()
            val count = reader.token().toLongOrNull()
            if (first == null || count == null || first < 0 || count < 0 || first + count > MAX_OBJECTS) {
                throw PdfStructureException.unsupported("A section of the cross-reference table: $token")
            }
            for (k in 0 until count) {
                val position = reader.token().toLongOrNull()
                val generation = reader.token().toIntOrNull()
                token = reader.token()
                if (position == null || generation == null || position < 0 || generation !in 0..65535) {
                    throw PdfStructureException.unsupported("An entry of the cross-reference table")
                }
                numbers.add(first + k)
                values.add(
                    when (token) {
                        // Some writers leave unused objects at offset 0 without marking them as free.
                        "n" -> if (position == 0L) FREE else inFile(position, generation)
                        "f" -> FREE
                        else -> throw PdfStructureException.unsupported("An entry of the cross-reference table: $token")
                    }
                )
            }
        }
        val dictionary = readValue(reader.position)
        checkTrailer(dictionary, isLast)
        if (isLast) usesXrefStream = false
        // A file for old and new readers: what the table hides as free is in this stream.
        dictionary["XRefStm"]?.let {
            readXrefStream(it.whole() ?: throw PdfStructureException.unsupported("/XRefStm ${it.text()}"), false)
        }
        for (k in numbers.indices) setEntry(numbers[k], values[k])
        return dictionary
    }

    private fun readXrefStream(offset: Long, isLast: Boolean): PdfValue {
        val stream = readObject(offset, null)
        val dictionary = stream.value
        if (stream.streamStart < 0 || !dictionary.isDictionary || dictionary["Type"]?.name() != "XRef") {
            throw PdfStructureException.unsupported("There is no cross-reference at $offset")
        }
        checkTrailer(dictionary, isLast)
        if (isLast) usesXrefStream = true
        val widths = dictionary["W"]?.items()?.map { it.whole()?.toInt() ?: -1 } ?: emptyList()
        if (widths.size < 3 || widths.any { it !in 0..8 }) throw PdfStructureException.unsupported("/W of a cross-reference")
        val index = dictionary["Index"]?.items()?.map { it.whole() ?: -1L }
            ?: listOf(0L, dictionary["Size"]?.whole() ?: -1L)
        if (index.size % 2 != 0 || index.any { it < 0 }) throw PdfStructureException.unsupported("/Index of a cross-reference")
        val data = decode(stream, allowReferences = false)
        val width = widths.sum()
        var i = 0
        for (section in index.indices step 2) {
            for (k in 0 until index[section + 1]) {
                if (i + width > data.size) throw PdfStructureException.unsupported("A cross-reference stream is cut")
                fun field(n: Int): Long {
                    val from = i + widths.take(n).sum()
                    var value = 0L
                    for (b in from until from + widths[n]) value = (value shl 8) or (data[b].toLong() and 0xFF)
                    return value
                }
                val second = field(1)
                val third = field(2)
                val entry = when (if (widths[0] == 0) 1L else field(0)) {
                    0L -> FREE
                    1L -> {
                        if (second < 0 || third !in 0..65535) throw PdfStructureException.unsupported("A cross-reference entry")
                        if (second == 0L) FREE else inFile(second, third.toInt())
                    }
                    2L -> {
                        if (second !in 1 until MAX_OBJECTS || third !in 0..65535) {
                            throw PdfStructureException.unsupported("A cross-reference entry")
                        }
                        (second shl 18) or (third shl 2) or IN_STREAM
                    }
                    // Any other kind is a null object.
                    else -> FREE
                }
                setEntry(index[section] + k, entry)
                i += width
            }
        }
        return dictionary
    }

    private fun inFile(position: Long, generation: Int): Long {
        if (position >= size) throw PdfStructureException.unsupported("An object after the end of the file")
        return (position shl 18) or (generation.toLong() shl 2) or IN_FILE
    }

    /** Reads words from a place of the file on. */
    private inner class Reader(from: Long) {
        private var chunk = ByteArray(0)
        private var chunkStart = from
        private var i = 0

        val position: Long get() = chunkStart + i

        private fun peek(): Int {
            if (i >= chunk.size) {
                chunkStart += chunk.size
                chunk = source.bytes(chunkStart, 32 * 1024)
                i = 0
                if (chunk.isEmpty()) throw PdfStructureException.unsupported("The cross-reference does not end")
            }
            return chunk[i].toInt()
        }

        fun token(): String {
            while (PdfSyntax.isSpace(peek().toByte())) i++
            val out = StringBuilder()
            while (true) {
                val c = peek()
                // "trailer<<" and "0000000016 00000 n" with any white space.
                if (PdfSyntax.isSpace(c.toByte()) || c == '<'.code) break
                if (out.length > 20) throw PdfStructureException.unsupported("The cross-reference table: $out")
                out.append((c and 0xFF).toChar())
                i++
            }
            return out.toString()
        }
    }

    /** Reads the value at [offset], however long it is, and what [read] makes of it. */
    private fun <T> readGrowing(offset: Long, read: (ByteArray) -> T): T {
        if (offset !in 0 until size) throw PdfStructureException.unsupported("Nothing at $offset")
        var length = 2048
        while (true) {
            val window = source.bytes(offset, length)
            try {
                return read(window)
            } catch (e: PdfSyntax.Incomplete) {
                if (window.size < length || length >= MAX_OBJECT_BYTES) {
                    throw PdfStructureException.unsupported("The object at $offset does not end")
                }
            }
            length *= 4
        }
    }

    private fun readValue(offset: Long): PdfValue = readGrowing(offset) { window ->
        val start = PdfSyntax.skipSpace(window, 0)
        PdfValue(window, start, PdfSyntax.valueEnd(window, start))
    }

    /** Reads `N G obj value` at [offset]; it has to be the object [expected]. */
    private fun readObject(offset: Long, expected: Int?): PdfObject = readGrowing(offset) { window ->
        fun need(i: Int) = if (i >= window.size) throw PdfSyntax.Incomplete() else i
        fun whole(from: Int): Int {
            var i = from
            while (PdfSyntax.isDigit(window[need(i)])) i++
            return i
        }
        val start = PdfSyntax.skipSpace(window, 0)
        val numberEnd = whole(start)
        val generationStart = PdfSyntax.skipSpace(window, numberEnd)
        val generationEnd = whole(generationStart)
        val keyword = PdfSyntax.skipSpace(window, generationEnd)
        need(keyword + 3)
        val number = PdfValue(window, start, numberEnd).whole()
        val generation = PdfValue(window, generationStart, generationEnd).whole()
        if (number == null || generation == null || generation > 65535 || !PdfSyntax.startsWith(window, keyword, "obj") ||
            (expected != null && number != expected.toLong()) || number >= MAX_OBJECTS
        ) {
            throw PdfStructureException.unsupported("The object ${expected ?: ""} is not at $offset")
        }
        val valueStart = PdfSyntax.skipSpace(window, keyword + 3)
        val valueEnd = PdfSyntax.valueEnd(window, valueStart)
        val after = PdfSyntax.skipSpace(window, valueEnd)
        need(after + 8)
        val streamStart = when {
            PdfSyntax.startsWith(window, after, "stream") -> {
                val data = after + 6
                when {
                    window[data] == 13.toByte() && window[data + 1] == 10.toByte() -> data + 2
                    window[data] == 10.toByte() || window[data] == 13.toByte() -> data + 1
                    else -> throw PdfStructureException.unsupported("The stream at $offset starts badly")
                }
            }
            PdfSyntax.startsWith(window, after, "endobj") -> -1
            else -> throw PdfStructureException.unsupported("The object at $offset ends badly")
        }
        PdfObject(
            number.toInt(), generation.toInt(), PdfValue(window, valueStart, valueEnd),
            if (streamStart < 0) -1 else offset + streamStart
        )
    }

    /** The current version of an object, or null when it is free or there is none. */
    fun objectAt(number: Int): PdfObject? {
        val entry = entries.getOrElse(number) { 0L }
        return when (entry and 3) {
            IN_FILE -> readObject(entry ushr 18, number).also {
                if (it.generation.toLong() != (entry ushr 2 and 0xFFFF)) {
                    throw PdfStructureException.unsupported("The object $number is of another generation")
                }
            }
            IN_STREAM -> objectInStream((entry ushr 18).toInt(), (entry ushr 2 and 0xFFFF).toInt(), number)
            else -> null
        }
    }

    /** The last object streams used: the pages of a document are usually together. */
    private val objectStreams = object : LinkedHashMap<Int, ObjectStream>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, ObjectStream>): Boolean = size > 4
    }

    private class ObjectStream(val data: ByteArray, val numbers: IntArray, val offsets: IntArray)

    private fun objectInStream(container: Int, index: Int, number: Int): PdfObject {
        val stream = objectStreams[container] ?: readObjectStream(container).also { objectStreams[container] = it }
        // The index can be wrong in some files; the number is what counts.
        val at = if (stream.numbers.getOrNull(index) == number) index else stream.numbers.indexOf(number)
        if (at < 0) throw PdfStructureException.unsupported("The object $number is not in the stream $container")
        try {
            val start = PdfSyntax.skipSpace(stream.data, stream.offsets[at])
            return PdfObject(number, 0, PdfValue(stream.data, start, PdfSyntax.valueEnd(stream.data, start)), -1)
        } catch (e: PdfSyntax.Incomplete) {
            throw PdfStructureException.unsupported("The object $number does not end")
        }
    }

    private fun readObjectStream(number: Int): ObjectStream {
        val entry = entries.getOrElse(number) { 0L }
        if (entry and 3 != IN_FILE) throw PdfStructureException.unsupported("There is no object stream $number")
        val stream = readObject(entry ushr 18, number)
        val count = resolve(stream.value["N"])?.whole()
        val first = resolve(stream.value["First"])?.whole()
        if (stream.streamStart < 0 || count == null || first == null || count > 100_000) {
            throw PdfStructureException.unsupported("The object stream $number")
        }
        val decoded = decode(stream, allowReferences = true)
        // A white space after the last value, so that it has an end.
        val data = decoded.copyOf(decoded.size + 1).also { it[decoded.size] = 10 }
        if (first > decoded.size) throw PdfStructureException.unsupported("The object stream $number is cut")
        val header = String(data, 0, first.toInt(), Charsets.ISO_8859_1).trim().split(WHITE_SPACE)
        if (header.size < count * 2) throw PdfStructureException.unsupported("The object stream $number is cut")
        val numbers = IntArray(count.toInt()) { header[it * 2].toIntOrNull() ?: -1 }
        val offsets = IntArray(count.toInt()) { k ->
            val offset = header[k * 2 + 1].toLongOrNull() ?: -1
            if (offset < 0 || first + offset >= data.size) {
                throw PdfStructureException.unsupported("The object stream $number is cut")
            }
            (first + offset).toInt()
        }
        return ObjectStream(data, numbers, offsets)
    }

    /** [value], or what it refers to. Null for a null or a missing object. */
    fun resolve(value: PdfValue?): PdfValue? {
        var current = value ?: return null
        var hops = 0
        while (true) {
            val (number, _) = current.reference() ?: return current.takeIf { !it.isNull }
            if (++hops > 16) throw PdfStructureException.unsupported("A reference goes round")
            current = objectAt(number)?.value ?: return null
        }
    }

    /** The data of a stream without its compression, if it is one that structures use. */
    private fun decode(stream: PdfObject, allowReferences: Boolean): ByteArray {
        val dictionary = stream.value
        fun get(key: String): PdfValue? {
            val value = dictionary[key] ?: return null
            if (value.reference() == null) return value
            if (!allowReferences) throw PdfStructureException.unsupported("/$key of a cross-reference is a reference")
            return resolve(value)
        }
        val length = get("Length")?.whole() ?: throw PdfStructureException.unsupported("A stream has no /Length")
        if (length > MAX_STREAM_BYTES || stream.streamStart + length > size) {
            throw PdfStructureException.unsupported("A stream of $length bytes")
        }
        val after = source.bytes(stream.streamStart + length, 24)
        if (!PdfSyntax.startsWith(after, PdfSyntax.skipSpace(after, 0), "endstream")) {
            throw PdfStructureException.unsupported("A stream does not end where it says")
        }
        val raw = source.bytes(stream.streamStart, length.toInt())
        var filter = get("Filter") ?: return raw
        var parameters = get("DecodeParms")
        if (filter.isArray) {
            val filters = filter.items()
            if (filters.isEmpty()) return raw
            if (filters.size > 1) throw PdfStructureException.unsupported("Filters ${filter.text()}")
            filter = filters[0]
            parameters = parameters?.let { p -> if (p.isArray) p.items().firstOrNull()?.takeIf { !it.isNull } else p }
        }
        if (filter.name() != "FlateDecode") throw PdfStructureException.unsupported("Filter ${filter.text()}")
        val data = inflate(raw)
        val dictionaryOfParameters = parameters?.takeIf { it.isDictionary } ?: return data
        fun parameter(key: String, usual: Int): Int =
            dictionaryOfParameters[key]?.let { it.whole()?.toInt() ?: -1 } ?: usual
        val predictor = parameter("Predictor", 1)
        if (predictor == 1) return data
        val columns = parameter("Columns", 1)
        if (predictor !in 10..15 || columns !in 1..65536 || parameter("Colors", 1) != 1 ||
            parameter("BitsPerComponent", 8) != 8
        ) {
            throw PdfStructureException.unsupported("Predictor $predictor")
        }
        return undoPngPrediction(data, columns)
    }

    private fun inflate(raw: ByteArray): ByteArray {
        val inflater = Inflater()
        try {
            inflater.setInput(raw)
            val out = ByteArrayOutputStream(raw.size * 3)
            val buffer = ByteArray(16 * 1024)
            while (!inflater.finished()) {
                val n = inflater.inflate(buffer)
                if (n == 0 && (inflater.needsInput() || inflater.needsDictionary())) {
                    throw PdfStructureException.unsupported("Compressed data is cut")
                }
                out.write(buffer, 0, n)
                if (out.size() > MAX_STREAM_BYTES) throw PdfStructureException.unsupported("A stream is too long")
            }
            return out.toByteArray()
        } catch (e: DataFormatException) {
            throw PdfStructureException.unsupported("Compressed data is damaged")
        } finally {
            inflater.end()
        }
    }

    private fun undoPngPrediction(data: ByteArray, columns: Int): ByteArray {
        val row = columns + 1
        if (data.size % row != 0) throw PdfStructureException.unsupported("Rows of a predictor")
        val rows = data.size / row
        val out = ByteArray(rows * columns)
        for (r in 0 until rows) {
            val from = r * row
            val to = r * columns
            for (c in 0 until columns) {
                val left = if (c > 0) out[to + c - 1].toInt() and 0xFF else 0
                val up = if (r > 0) out[to + c - columns].toInt() and 0xFF else 0
                val corner = if (c > 0 && r > 0) out[to + c - columns - 1].toInt() and 0xFF else 0
                val predicted = when (data[from].toInt()) {
                    0 -> 0
                    1 -> left
                    2 -> up
                    3 -> (left + up) / 2
                    4 -> paeth(left, up, corner)
                    else -> throw PdfStructureException.unsupported("Predictor of a row")
                }
                out[to + c] = (data[from + 1 + c] + predicted).toByte()
            }
        }
        return out
    }

    private fun paeth(left: Int, up: Int, corner: Int): Int {
        val estimate = left + up - corner
        val byLeft = kotlin.math.abs(estimate - left)
        val byUp = kotlin.math.abs(estimate - up)
        val byCorner = kotlin.math.abs(estimate - corner)
        return if (byLeft <= byUp && byLeft <= byCorner) left else if (byUp <= byCorner) up else corner
    }

    // --- Pages ---

    private class Node(val number: Int, val mediaBox: FloatArray?, val cropBox: FloatArray?, val rotate: Int)

    private fun readPages(catalog: PdfValue): List<Page> {
        val out = ArrayList<Page>()
        val root = catalog["Pages"]?.reference() ?: throw PdfStructureException.unsupported("There are no pages")
        val seen = HashSet<Int>()
        val pending = ArrayDeque<Node>()
        pending.addLast(Node(root.first, null, null, 0))
        while (true) {
            val node = pending.removeLastOrNull() ?: break
            if (!seen.add(node.number)) throw PdfStructureException.unsupported("The page ${node.number} is repeated")
            val item = objectAt(node.number)
            val dictionary = item?.value?.takeIf { it.isDictionary }
                ?: throw PdfStructureException.unsupported("There is no page ${node.number}")
            val media = resolve(dictionary["MediaBox"])?.let { box(it) } ?: node.mediaBox
            val crop = resolve(dictionary["CropBox"])?.let { box(it) } ?: node.cropBox
            val rotate = resolve(dictionary["Rotate"])?.number()?.toInt() ?: node.rotate
            val kids = resolve(dictionary["Kids"])
            if (kids == null) {
                if (resolve(dictionary["Type"])?.name() == "Pages") continue
                out.add(Page(node.number, item.generation, PdfPageGeometry.of(media, crop, rotate)))
                continue
            }
            for (kid in kids.items().asReversed()) {
                val (number, _) = kid.reference() ?: throw PdfStructureException.unsupported("A page is not an object")
                pending.addLast(Node(number, media, crop, rotate))
            }
        }
        if (out.isEmpty()) throw PdfStructureException.unsupported("There are no pages")
        return out
    }

    private fun box(value: PdfValue): FloatArray? {
        if (!value.isArray) return null
        val numbers = value.items().map { resolve(it)?.number()?.toFloat() ?: return null }
        return numbers.toFloatArray().takeIf { it.size == 4 }
    }

    /** Numbers in an array of numbers, or null when it is something else. */
    fun numbers(value: PdfValue?): FloatArray? {
        val array = resolve(value)?.takeIf { it.isArray } ?: return null
        return array.items().map { resolve(it)?.number()?.toFloat() ?: return null }.toFloatArray()
    }

    /** What is in the /Annots of a page: references, or annotations written in place. */
    fun annotationItems(page: Page): List<PdfValue> {
        val dictionary = objectAt(page.number)?.value ?: throw PdfStructureException.unsupported("There is no page ${page.number}")
        val annotations = resolve(dictionary["Annots"]) ?: return emptyList()
        return annotations.items()
    }

    companion object {
        private const val FREE = 3L
        private const val IN_FILE = 1L
        private const val IN_STREAM = 2L

        private const val MAX_OBJECTS = 4_000_000
        private const val MAX_SECTIONS = 4096
        private const val TAIL_BYTES = 2048
        private const val MAX_OBJECT_BYTES = 32 * 1024 * 1024
        private const val MAX_STREAM_BYTES = 48 * 1024 * 1024
        private val WHITE_SPACE = Regex("""[\s\u0000]+""")

        @Throws(PdfStructureException::class, java.io.IOException::class)
        fun open(source: PdfSource): PdfFileStructure {
            val structure = PdfFileStructure(source)
            try {
                structure.load()
            } catch (e: PdfSyntax.Incomplete) {
                throw PdfStructureException.unsupported("A value does not end")
            } catch (e: IllegalArgumentException) {
                throw PdfStructureException.unsupported(e.toString())
            } catch (e: IndexOutOfBoundsException) {
                throw PdfStructureException.unsupported(e.toString())
            }
            return structure
        }
    }
}
