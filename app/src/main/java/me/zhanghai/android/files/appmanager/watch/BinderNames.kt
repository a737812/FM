/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager.watch

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.util.zip.Inflater

/**
 * The names of the methods of Android's services, by their numbers: they change with each version,
 * so they are read from this phone's own framework, whose files anyone can read.
 */
object BinderNames {
    private var names: Map<String, Map<Int, String>>? = null

    /** Blocking the first time (some tenths of a second). */
    @Synchronized
    fun load() {
        if (names != null) return
        val found = HashMap<String, Map<Int, String>>()
        for (path in System.getenv("BOOTCLASSPATH").orEmpty().split(':')) {
            // One that cannot be read only leaves its services with their numbers.
            runCatching { readJar(File(path), found) }
        }
        names = found
    }

    @Synchronized
    fun forget() {
        names = null
    }

    /** Null for the services that are not Java, or of another app. */
    @Synchronized
    fun method(interfaceName: String, code: Int): String? = names?.get(interfaceName)?.get(code)

    private fun readJar(file: File, found: MutableMap<String, Map<Int, String>>) {
        if (!file.isFile) return
        // Mapped, not read: only what is looked at takes memory.
        val jar = RandomAccessFile(file, "r").use { it.channel.map(FileChannel.MapMode.READ_ONLY, 0, it.length()) }
        readJar(jar, found)
    }

    internal fun readJar(jar: ByteBuffer, found: MutableMap<String, Map<Int, String>>) {
        jar.order(ByteOrder.LITTLE_ENDIAN)
        var end = jar.limit() - 22
        while (jar.getInt(end) != 0x06054B50) end--
        var at = jar.getInt(end + 16)
        repeat(jar.getShort(end + 10).toInt() and 0xFFFF) {
            val nameLength = jar.getShort(at + 28).toInt() and 0xFFFF
            val name = String(ByteArray(nameLength) { jar.get(at + 46 + it) }, Charsets.ISO_8859_1)
            if (DEX.matches(name)) {
                val local = jar.getInt(at + 42)
                val start = local + 30 + (jar.getShort(local + 26).toInt() and 0xFFFF) + (jar.getShort(local + 28).toInt() and 0xFFFF)
                val packed = part(jar, start, jar.getInt(at + 20))
                val dex = if (jar.getShort(at + 10).toInt() == 0) packed else inflate(packed, jar.getInt(at + 24))
                readDex(dex, found)
            }
            at += 46 + nameLength + (jar.getShort(at + 30).toInt() and 0xFFFF) + (jar.getShort(at + 32).toInt() and 0xFFFF)
        }
    }

    private fun part(buffer: ByteBuffer, start: Int, size: Int): ByteBuffer {
        val copy = buffer.duplicate()
        copy.limit(start + size)
        copy.position(start)
        return copy.slice()
    }

    /** Outside the heap of the app, which is small. */
    private fun inflate(packed: ByteBuffer, size: Int): ByteBuffer {
        val result = ByteBuffer.allocateDirect(size)
        val inflater = Inflater(true)
        try {
            val input = ByteArray(1 shl 16)
            val output = ByteArray(1 shl 16)
            while (!inflater.finished()) {
                if (inflater.needsInput()) {
                    val count = minOf(input.size, packed.remaining())
                    packed.get(input, 0, count)
                    // The last byte that Inflater asks for with this format.
                    if (count == 0) inflater.setInput(byteArrayOf(0)) else inflater.setInput(input, 0, count)
                }
                result.put(output, 0, inflater.inflate(output))
            }
        } finally {
            inflater.end()
        }
        result.flip()
        return result
    }

    private val DEX = Regex("classes\\d*\\.dex")

    /** https://source.android.com/docs/core/runtime/dex-format */
    internal fun readDex(dex: ByteBuffer, found: MutableMap<String, Map<Int, String>>) {
        dex.order(ByteOrder.LITTLE_ENDIAN)
        val strings = dex.getInt(0x3C)
        val types = dex.getInt(0x44)
        val fields = dex.getInt(0x54)
        val classCount = dex.getInt(0x60)
        val classes = dex.getInt(0x64)
        val at = Cursor(dex)

        fun string(index: Int): String {
            at.position = dex.getInt(strings + index * 4)
            // As many letters as bytes: the names looked for are plain ASCII.
            val bytes = ByteArray(at.uleb())
            for (i in bytes.indices) bytes[i] = at.byte().toByte()
            return String(bytes, Charsets.ISO_8859_1)
        }

        for (i in 0 until classCount) {
            val item = classes + i * 32
            val data = dex.getInt(item + 24)
            val values = dex.getInt(item + 28)
            if (data == 0 || values == 0) continue
            val type = string(dex.getInt(types + dex.getInt(item) * 4))
            val isStub = type.endsWith(STUB)
            if (!isStub && !HAND_MADE.containsMatchIn(type)) continue

            at.position = data
            val staticCount = at.uleb()
            repeat(3) { at.uleb() }
            var index = 0
            val fieldIndexes = IntArray(staticCount) {
                index += at.uleb()
                at.uleb()
                index
            }
            at.position = values
            val numbers = arrayOfNulls<Int>(staticCount)
            for (j in 0 until minOf(at.uleb(), staticCount)) {
                val head = at.byte()
                when (head and 0x1F) {
                    // An int, with only the bytes it needs and its sign.
                    0x04 -> {
                        val size = (head shr 5) + 1
                        var value = 0
                        for (k in 0 until size) value = value or (at.byte() shl (8 * k))
                        numbers[j] = value shl (32 - 8 * size) shr (32 - 8 * size)
                    }
                    0x1E, 0x1F -> Unit
                    // Lists: not in these classes.
                    0x1C, 0x1D -> break
                    else -> at.position += (head shr 5) + 1
                }
            }
            val methods = HashMap<Int, String>()
            for (j in 0 until staticCount) {
                val number = numbers[j] ?: continue
                val name = string(dex.getInt(fields + fieldIndexes[j] * 8 + 4))
                methods[number] = when {
                    isStub && name.startsWith(PREFIX) -> name.removePrefix(PREFIX)
                    !isStub && name.endsWith(SUFFIX) -> camel(name.removeSuffix(SUFFIX))
                    else -> continue
                }
            }
            if (methods.isNotEmpty()) {
                found[type.removeSuffix(if (isStub) STUB else ";").removePrefix("L").replace('/', '.')] = methods
            }
        }
    }

    // GET_TYPE -> getType, like the names of the others.
    private fun camel(name: String): String =
        name.lowercase().split('_').joinToString("") { it.replaceFirstChar(Char::uppercaseChar) }.replaceFirstChar(Char::lowercaseChar)

    private const val STUB = "\$Stub;"
    private const val PREFIX = "TRANSACTION_"
    // The few that Android writes by hand, such as IContentProvider.
    private const val SUFFIX = "_TRANSACTION"
    private val HAND_MADE = Regex("/I[A-Z][A-Za-z]*;$")

    private class Cursor(private val buffer: ByteBuffer) {
        var position = 0

        fun byte(): Int = buffer.get(position++).toInt() and 0xFF

        fun uleb(): Int {
            var result = 0
            var shift = 0
            while (true) {
                val byte = byte()
                result = result or ((byte and 0x7F) shl shift)
                if (byte < 0x80 || shift >= 28) return result
                shift += 7
            }
        }
    }
}
