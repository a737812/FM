/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.pdf

import java.io.ByteArrayOutputStream
import java.io.IOException

/** Why something is not done with a document: nothing has been written when this is thrown. */
class PdfStructureException(val reason: Reason, message: String) : IOException(message) {
    enum class Reason {
        /** Everything in it, also what would be added, has to be encrypted. */
        ENCRYPTED,
        /** Damaged, or written in a way this does not follow for sure. */
        UNSUPPORTED
    }

    companion object {
        fun unsupported(message: String) = PdfStructureException(Reason.UNSUPPORTED, message)
    }
}

/** A file read by parts. */
interface PdfSource {
    val size: Long

    /** Reads up to [length] bytes at [position]: how many, 0 or less at the end. */
    @Throws(IOException::class)
    fun read(position: Long, buffer: ByteArray, offset: Int, length: Int): Int

    /** The bytes from [position], [length] of them or those there are until the end. */
    @Throws(IOException::class)
    fun bytes(position: Long, length: Int): ByteArray {
        val available = minOf(length.toLong(), size - position)
        if (position < 0 || available <= 0) return ByteArray(0)
        val out = ByteArray(available.toInt())
        var filled = 0
        while (filled < out.size) {
            val n = read(position + filled, out, filled, out.size - filled)
            if (n <= 0) throw IOException("The file ends at ${position + filled}, before its size")
            filled += n
        }
        return out
    }
}

class PdfByteSource(private val content: ByteArray) : PdfSource {
    override val size: Long get() = content.size.toLong()

    override fun read(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
        if (position >= content.size) return -1
        val count = minOf(length, content.size - position.toInt())
        content.copyInto(buffer, offset, position.toInt(), position.toInt() + count)
        return count
    }
}

/**
 * A value of a PDF (dictionary, array, name...) left as the bytes it is written with, so that what
 * is not changed can be written again exactly as it was.
 */
class PdfValue(val bytes: ByteArray, val start: Int, val end: Int) {

    val isDictionary: Boolean get() = startsWith("<<")
    val isArray: Boolean get() = startsWith("[")
    val isNull: Boolean get() = text() == "null"

    fun startsWith(token: String): Boolean =
        end - start >= token.length && token.indices.all { bytes[start + it] == token[it].code.toByte() }

    fun text(): String = String(bytes, start, end - start, Charsets.ISO_8859_1)

    /** `N G R`: the number of the object and its generation. */
    fun reference(): Pair<Int, Int>? {
        if (end <= start || bytes[end - 1] != 'R'.code.toByte()) return null
        val m = REFERENCE.matchEntire(text()) ?: return null
        return (m.groupValues[1].toIntOrNull() ?: return null) to (m.groupValues[2].toIntOrNull() ?: return null)
    }

    fun number(): Double? = text().toDoubleOrNull()?.takeIf { it.isFinite() }

    /** A whole number that is not negative. */
    fun whole(): Long? = text().removePrefix("+").takeIf { t -> t.isNotEmpty() && t.all { it in '0'..'9' } }?.toLongOrNull()

    fun name(): String? = if (startsWith("/")) PdfSyntax.decodeName(text().substring(1)) else null

    /** The bytes of a `(...)` or `<...>` string. */
    fun string(): ByteArray? = when {
        startsWith("(") -> PdfSyntax.decodeLiteral(this)
        startsWith("<") && !isDictionary -> PdfSyntax.decodeHex(this)
        else -> null
    }

    /** The keys and values of a dictionary, in order. A key can be repeated in a bad file. */
    fun entries(): List<Entry> {
        if (!isDictionary) throw PdfStructureException.unsupported("Not a dictionary: ${text().take(40)}")
        val out = ArrayList<Entry>()
        var i = PdfSyntax.skipSpace(bytes, start + 2, end)
        while (i < end && bytes[i] != '>'.code.toByte()) {
            if (bytes[i] != '/'.code.toByte()) throw PdfStructureException.unsupported("A dictionary's key is not a name")
            val keyEnd = PdfSyntax.valueEnd(bytes, i, end)
            val valueStart = PdfSyntax.skipSpace(bytes, keyEnd, end)
            val valueEnd = PdfSyntax.valueEnd(bytes, valueStart, end)
            out.add(Entry(PdfValue(bytes, i, keyEnd), PdfValue(bytes, valueStart, valueEnd)))
            i = PdfSyntax.skipSpace(bytes, valueEnd, end)
        }
        return out
    }

    class Entry(val rawKey: PdfValue, val value: PdfValue) {
        val key: String = rawKey.name()!!
    }

    operator fun get(key: String): PdfValue? = entries().lastOrNull { it.key == key }?.value?.takeIf { !it.isNull }

    fun items(): List<PdfValue> {
        if (!isArray) throw PdfStructureException.unsupported("Not an array: ${text().take(40)}")
        val out = ArrayList<PdfValue>()
        var i = PdfSyntax.skipSpace(bytes, start + 1, end)
        while (i < end && bytes[i] != ']'.code.toByte()) {
            val itemEnd = PdfSyntax.valueEnd(bytes, i, end)
            out.add(PdfValue(bytes, i, itemEnd))
            i = PdfSyntax.skipSpace(bytes, itemEnd, end)
        }
        return out
    }

    companion object {
        private val REFERENCE = Regex("""(\d+)[\s\u0000]+(\d+)[\s\u0000]+R""")

        fun of(text: String): PdfValue = text.toByteArray(Charsets.ISO_8859_1).let { PdfValue(it, 0, it.size) }
    }
}

/** Where things end in a PDF, and nothing else: no value is changed by reading it. */
internal object PdfSyntax {
    /** More bytes are needed to know where the value ends. */
    class Incomplete : IOException("The value does not end")

    private const val MAX_DEPTH = 200

    fun isSpace(b: Byte): Boolean = when (b.toInt()) {
        0, 9, 10, 12, 13, 32 -> true
        else -> false
    }

    private fun isDelimiter(b: Byte): Boolean = when (b.toInt().toChar()) {
        '(', ')', '<', '>', '[', ']', '{', '}', '/', '%' -> true
        else -> false
    }

    private fun isRegular(b: Byte) = !isSpace(b) && !isDelimiter(b)

    fun isDigit(b: Byte): Boolean = b in '0'.code..'9'.code

    /** Past the white space and comments at [from]. */
    fun skipSpace(b: ByteArray, from: Int, limit: Int = b.size): Int {
        var i = from
        while (i < limit) {
            if (isSpace(b[i])) {
                i++
            } else if (b[i] == '%'.code.toByte()) {
                while (i < limit && b[i] != 10.toByte() && b[i] != 13.toByte()) i++
            } else {
                break
            }
        }
        return i
    }

    fun startsWith(b: ByteArray, at: Int, token: String): Boolean =
        at >= 0 && at + token.length <= b.size && token.indices.all { b[at + it] == token[it].code.toByte() }

    /**
     * Where the value that starts at [from] ends. Throws [Incomplete] when it reaches [limit]:
     * there may be more of it.
     */
    fun valueEnd(b: ByteArray, from: Int, limit: Int = b.size, depth: Int = 0): Int {
        if (from >= limit) throw Incomplete()
        if (depth > MAX_DEPTH) throw PdfStructureException.unsupported("Too many values inside values")
        return when (b[from].toInt().toChar()) {
            '<' -> {
                if (from + 1 >= limit) throw Incomplete()
                if (b[from + 1] == '<'.code.toByte()) containerEnd(b, from + 2, limit, true, depth) else hexEnd(b, from, limit)
            }
            '[' -> containerEnd(b, from + 1, limit, false, depth)
            '(' -> literalEnd(b, from, limit)
            '/' -> regularEnd(b, from + 1, limit)
            else -> {
                if (!isRegular(b[from])) throw PdfStructureException.unsupported("Not a value at $from")
                val end = regularEnd(b, from, limit)
                if (isWhole(b, from, end)) referenceEnd(b, end, limit) ?: end else end
            }
        }
    }

    private fun containerEnd(b: ByteArray, from: Int, limit: Int, dictionary: Boolean, depth: Int): Int {
        var i = from
        while (true) {
            i = skipSpace(b, i, limit)
            if (i >= limit) throw Incomplete()
            if (dictionary && b[i] == '>'.code.toByte()) {
                if (i + 1 >= limit) throw Incomplete()
                if (b[i + 1] != '>'.code.toByte()) throw PdfStructureException.unsupported("A dictionary ends badly")
                return i + 2
            }
            if (!dictionary && b[i] == ']'.code.toByte()) return i + 1
            i = valueEnd(b, i, limit, depth + 1)
        }
    }

    private fun hexEnd(b: ByteArray, from: Int, limit: Int): Int {
        for (i in from + 1 until limit) if (b[i] == '>'.code.toByte()) return i + 1
        throw Incomplete()
    }

    private fun literalEnd(b: ByteArray, from: Int, limit: Int): Int {
        var i = from
        var level = 0
        while (i < limit) {
            when (b[i].toInt().toChar()) {
                '\\' -> i++
                '(' -> level++
                ')' -> if (--level == 0) return i + 1
            }
            i++
        }
        throw Incomplete()
    }

    private fun regularEnd(b: ByteArray, from: Int, limit: Int): Int {
        var i = from
        while (i < limit && isRegular(b[i])) i++
        if (i >= limit && limit == b.size) throw Incomplete()
        return i
    }

    private fun isWhole(b: ByteArray, from: Int, end: Int): Boolean = (from until end).all { isDigit(b[it]) }

    /** After a number at [after]: where `G R` ends if it is a reference. */
    private fun referenceEnd(b: ByteArray, after: Int, limit: Int): Int? {
        val generation = skipSpace(b, after, limit)
        if (generation >= limit) return if (limit == b.size) throw Incomplete() else null
        if (generation == after || !isDigit(b[generation])) return null
        val end = regularEnd(b, generation, limit)
        if (!isWhole(b, generation, end)) return null
        val r = skipSpace(b, end, limit)
        if (r >= limit) return if (limit == b.size) throw Incomplete() else null
        if (r == end || b[r] != 'R'.code.toByte()) return null
        if (r + 1 >= limit) return if (limit == b.size) throw Incomplete() else r + 1
        return if (isRegular(b[r + 1])) null else r + 1
    }

    private fun hex(b: Byte): Int = Character.digit(b.toInt().toChar(), 16)

    fun decodeName(raw: String): String {
        if ('#' !in raw) return raw
        val out = StringBuilder()
        var i = 0
        while (i < raw.length) {
            val code = if (raw[i] == '#' && i + 2 < raw.length) raw.substring(i + 1, i + 3).toIntOrNull(16) else null
            if (code != null) {
                out.append(code.toChar())
                i += 3
            } else {
                out.append(raw[i++])
            }
        }
        return out.toString()
    }

    fun decodeHex(value: PdfValue): ByteArray {
        val out = ByteArrayOutputStream()
        var high = -1
        for (i in value.start + 1 until value.end - 1) {
            val digit = hex(value.bytes[i])
            if (digit < 0) continue
            if (high < 0) {
                high = digit
            } else {
                out.write(high * 16 + digit)
                high = -1
            }
        }
        if (high >= 0) out.write(high * 16)
        return out.toByteArray()
    }

    fun decodeLiteral(value: PdfValue): ByteArray {
        val b = value.bytes
        val end = value.end - 1
        val out = ByteArrayOutputStream()
        var i = value.start + 1
        while (i < end) {
            val c = b[i++].toInt().toChar()
            if (c == '\r') {
                // Any end of line in a string is one line feed.
                if (i < end && b[i] == 10.toByte()) i++
                out.write(10)
                continue
            }
            if (c != '\\' || i >= end) {
                out.write(b[i - 1].toInt())
                continue
            }
            when (val escaped = b[i++].toInt().toChar()) {
                'n' -> out.write(10)
                'r' -> out.write(13)
                't' -> out.write(9)
                'b' -> out.write(8)
                'f' -> out.write(12)
                '\r' -> if (i < end && b[i] == 10.toByte()) i++
                '\n' -> Unit
                in '0'..'7' -> {
                    var code = escaped - '0'
                    var digits = 1
                    while (digits < 3 && i < end && b[i] in '0'.code..'7'.code) {
                        code = code * 8 + (b[i++] - '0'.code)
                        digits++
                    }
                    out.write(code)
                }
                else -> out.write(b[i - 1].toInt())
            }
        }
        return out.toByteArray()
    }
}
