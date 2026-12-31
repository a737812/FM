/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.util

import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Many URIs of one folder, compressed: they repeat its whole path. For the images of an archive that
 * is the archive's own URI encoded again, so a comic with a long Chinese path went over the 1 MB
 * that Android lets an intent or a saved state have.
 */
object UriListCodec {
    fun encode(uris: Collection<String>): ByteArray {
        val bytes = ByteArrayOutputStream()
        // A URI never has a line break.
        GZIPOutputStream(bytes).use { it.write(uris.joinToString("\n").toByteArray()) }
        return bytes.toByteArray()
    }

    fun decode(bytes: ByteArray): List<String> =
        GZIPInputStream(bytes.inputStream()).use { it.readBytes() }.toString(Charsets.UTF_8)
            .split('\n').filter { it.isNotEmpty() }
}
