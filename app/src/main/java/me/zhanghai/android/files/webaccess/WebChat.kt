/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.webaccess

import java.io.File
import java.io.InputStream

/**
 * What the phone and the browsers write to each other (#46). Only in memory and only the last
 * [MAX_MESSAGES]: it is gone when the browser access stops. The files a browser sends do stay, in
 * [folder].
 */
class WebChat(
    /** Where the files from the browsers go, or null not to accept any. */
    val folder: File?
) {
    /** [location] is its path in the phone, if it has one. */
    class Attachment(val name: String, val size: Long, val location: String?, val open: () -> InputStream)

    class Message(
        val id: Long,
        val fromPhone: Boolean,
        val timeMillis: Long,
        val text: String,
        val attachment: Attachment?
    )

    class TooLongException : Exception()

    private val messages = ArrayDeque<Message>()
    private var lastId = 0L

    /** Called with the new message on the thread that added it. */
    @Volatile
    var onMessage: ((Message) -> Unit)? = null

    /** Null when there is nothing in [text]. */
    @Throws(TooLongException::class)
    fun send(fromPhone: Boolean, text: String): Message? {
        val clean = cleanText(text)
        if (clean.isEmpty()) return null
        if (clean.length > MAX_TEXT) throw TooLongException()
        return add(fromPhone, clean, null)
    }

    fun send(fromPhone: Boolean, attachment: Attachment): Message = add(fromPhone, "", attachment)

    private fun add(fromPhone: Boolean, text: String, attachment: Attachment?): Message {
        val message = synchronized(messages) {
            Message(++lastId, fromPhone, System.currentTimeMillis(), text, attachment).also {
                messages.addLast(it)
                while (messages.size > MAX_MESSAGES) messages.removeFirst()
            }
        }
        onMessage?.invoke(message)
        return message
    }

    /** The messages after the one with the id [since]. */
    fun after(since: Long): List<Message> = synchronized(messages) { messages.filter { it.id > since } }

    fun attachment(id: Long): Attachment? =
        synchronized(messages) { messages.firstOrNull { it.id == id } }?.attachment

    fun clear() = synchronized(messages) { messages.clear() }

    fun toJson(since: Long): String {
        val new = after(since)
        val json = StringBuilder("""{"last":""").append(new.lastOrNull()?.id ?: since)
            .append(""","max":""").append(MAX_TEXT)
            .append(""","files":""").append(folder != null)
            .append(""","messages":[""")
        new.forEachIndexed { i, message ->
            if (i > 0) json.append(',')
            json.append("""{"id":""").append(message.id)
                .append(""","phone":""").append(message.fromPhone)
                .append(""","time":""").append(message.timeMillis)
                .append(""","text":""").append(WebAccessServer.json(message.text))
            message.attachment?.let {
                json.append(""","file":""").append(WebAccessServer.json(it.name)).append(""","size":""").append(it.size)
            }
            json.append('}')
        }
        return json.append("]}").toString()
    }

    companion object {
        const val MAX_TEXT = 4000
        const val MAX_MESSAGES = 200
        private const val MAX_NAME_BYTES = 180

        /** Without control characters, which show nothing or mess up what is around them. */
        fun cleanText(text: String): String =
            text.replace("\r\n", "\n").filter { it == '\n' || it == '\t' || !(it.isISOControl() || isInvisible(it)) }.trim()

        /** Marks that change the direction of the text: "photo\u202Egpj.exe" looks like a picture. */
        private fun isInvisible(char: Char): Boolean = char in '\u202A'..'\u202E' || char in '\u2066'..'\u2069'

        /** A name from outside, made safe for any storage: no folders, never hidden, not too long. */
        fun safeName(name: String): String {
            val base = name.substringAfterLast('/').substringAfterLast('\\')
                .filterNot { it.isISOControl() || isInvisible(it) }
                .map { if (it in "<>:\"|?*") '_' else it }.joinToString("")
                .trim().trimStart('.').trimEnd('.', ' ').trim()
            if (base.isEmpty()) return "file"
            val dot = base.lastIndexOf('.')
            val extension = if (dot > 0 && base.length - dot <= 12) base.substring(dot) else ""
            var stem = base.removeSuffix(extension)
            while ((stem + extension).toByteArray(Charsets.UTF_8).size > MAX_NAME_BYTES) {
                // Not half of a character made of two, like most emoji.
                stem = stem.dropLast(if (stem.last().isLowSurrogate() && stem.length > 1) 2 else 1)
            }
            return stem + extension
        }

        /** [name] in [folder], or "name (2)" and so on when there is one already. */
        fun freeFile(folder: File, name: String): File {
            val first = File(folder, name)
            if (!first.exists()) return first
            val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
            return generateSequence(2) { it + 1 }
                .map { File(folder, "${name.substring(0, dot)} ($it)${name.substring(dot)}") }
                .first { !it.exists() }
        }
    }
}
