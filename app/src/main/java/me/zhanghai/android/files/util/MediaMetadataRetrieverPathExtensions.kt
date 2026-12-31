/*
 * Copyright (c) 2020 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.util

import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import java.io.Closeable
import java.io.FileInputStream
import java.io.IOException
import java8.nio.file.Path
import me.zhanghai.android.files.provider.common.newByteChannel
import me.zhanghai.android.files.provider.document.isDocumentPath
import me.zhanghai.android.files.provider.document.resolver.DocumentResolver
import me.zhanghai.android.files.provider.ftp.isFtpPath
import me.zhanghai.android.files.provider.linux.isLinuxPath

val Path.isMediaMetadataRetrieverCompatible: Boolean
    get() = !isFtpPath

/**
 * Reads the media of [path], also when only root or Shizuku can: this process cannot open the files
 * of other apps in Android/data by their path, so they are read through their provider instead,
 * within [privilegedLimits]. Reads through a provider stop once [isActive] is false.
 *
 * What is returned is to be closed after the retriever is released. The retriever also closes the
 * channel by itself, but only whenever the media service lets go of it.
 */
fun MediaMetadataRetriever.setDataSource(
    path: Path,
    privilegedLimits: ChannelReadLimits = ChannelReadLimits.NONE,
    isActive: () -> Boolean = { true }
): Closeable =
    when {
        path.isLinuxPath ->
            useDirectlyOrElse(
                open = { FileInputStream(path.toFile()) },
                useDirectly = {
                    setDataSource(it.fd)
                    NOTHING_TO_CLOSE
                },
                fallback = { directError ->
                    try {
                        setChannelDataSource(
                            path, privilegedLimits, PRIVILEGED_WINDOW_BYTES, isActive
                        )
                    } catch (e: RuntimeException) {
                        e.addSuppressed(directError)
                        throw e
                    }
                }
            )
        path.isDocumentPath -> {
            DocumentResolver.openParcelFileDescriptor(path as DocumentResolver.Path, "r")
                .use { pfd -> setDataSource(pfd.fileDescriptor) }
            NOTHING_TO_CLOSE
        }
        else -> setChannelDataSource(path, ChannelReadLimits.NONE, 0, isActive)
    }

private fun MediaMetadataRetriever.setChannelDataSource(
    path: Path,
    limits: ChannelReadLimits,
    windowBytes: Int,
    isActive: () -> Boolean
): Closeable {
    val channel = try {
        path.newByteChannel()
    } catch (e: IOException) {
        throw IllegalArgumentException(e)
    }
    val source = PathMediaDataSource(BoundedChannelReader(channel, limits, windowBytes, isActive))
    val closeable = Closeable {
        try {
            source.close()
        } catch (e: IOException) {
            // The service that had the file open is gone, and the open file with it.
            e.printStackTrace()
        }
    }
    try {
        setDataSource(source)
    } catch (e: RuntimeException) {
        closeable.close()
        throw e
    }
    return closeable
}

/** Android reads media in pieces of 4 to 64 KB; a binder transaction takes up to 128 KB. */
private const val PRIVILEGED_WINDOW_BYTES = 64 * 1024

private val NOTHING_TO_CLOSE = Closeable {}

private class PathMediaDataSource(private val reader: BoundedChannelReader) : MediaDataSource() {
    @Throws(IOException::class)
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int =
        reader.readAt(position, buffer, offset, size)

    @Throws(IOException::class)
    override fun getSize(): Long = reader.size()

    @Throws(IOException::class)
    override fun close() {
        reader.close()
    }
}
