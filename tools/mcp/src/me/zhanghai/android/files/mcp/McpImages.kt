/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.mcp

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream

/** Pictures in the size that a model looks at: a bigger one only takes longer. */
object McpImages {
    private const val MAX_SIDE = 1568

    fun read(bytes: ByteArray): McpResult {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0) throw McpToolException("It is not an image that Android can read")
        val side = maxOf(bounds.outWidth, bounds.outHeight)
        val isSmall = side <= MAX_SIDE && bytes.size <= 3 shl 20
        if (isSmall && bounds.outMimeType in setOf("image/png", "image/jpeg", "image/webp", "image/gif")) {
            return McpResult.image(bytes, bounds.outMimeType)
        }
        var sample = 1
        while (side / (sample * 2) >= MAX_SIDE) sample *= 2
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: throw McpToolException("The image could not be read")
        return encode(bitmap)
    }

    fun encode(bitmap: Bitmap): McpResult {
        val scale = MAX_SIDE.toFloat() / maxOf(bitmap.width, bitmap.height)
        val small = if (scale >= 1) bitmap else Bitmap.createScaledBitmap(bitmap, (bitmap.width * scale).toInt().coerceAtLeast(1), (bitmap.height * scale).toInt().coerceAtLeast(1), true)
        val out = ByteArrayOutputStream()
        small.compress(Bitmap.CompressFormat.JPEG, 88, out)
        if (small !== bitmap) small.recycle()
        bitmap.recycle()
        return McpResult.image(out.toByteArray(), "image/jpeg")
    }
}
