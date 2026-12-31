/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.archive

import android.content.Context
import java8.nio.file.Path
import java8.nio.file.Paths
import java8.nio.file.attribute.BasicFileAttributes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.file.MimeType
import me.zhanghai.android.files.provider.archive.archiver.ForwardEntryReader
import me.zhanghai.android.files.provider.common.newInputStream
import me.zhanghai.android.files.provider.common.readAttributes
import me.zhanghai.android.libarchive.ArchiveException
import java.io.File
import java.io.IOException
import java.io.InputStream

/**
 * The images of an archive as files, for the image viewer: each one is unpacked once, when its page
 * is loaded, and everything (size, EXIF, the bitmap, the tiles) is then read from that copy.
 *
 * One at a time: each reader of a 7z or a RAR has a dictionary of up to hundreds of MB. The oldest
 * copies go when they pass [MAX_CACHED_BYTES], and all those of this viewer, which are in a folder
 * called [name], go when it closes.
 */
class ArchivePageCache(context: Context, val name: String) {
    private val cacheDir = context.cacheDir
    private val directory = File(File(cacheDir, DIRECTORY), name)
    private val dispatcher = Dispatchers.IO.limitedParallelism(1)

    // Only used on the dispatcher.
    private var readerArchive: Path? = null
    private var reader: ForwardEntryReader? = null

    /**
     * The file to read [path] from: its copy when it is in an archive (or [path] itself when the
     * phone has no room for one). Cancelling it does not lose how far the archive was unpacked.
     */
    @Throws(IOException::class)
    suspend fun getReadablePath(path: Path): Path =
        if (path is ArchivePath) withContext(dispatcher) { unpack(path) { isActive } } else path

    /** Copies of [paths] with their own names, for other apps. */
    @Throws(IOException::class)
    suspend fun stageForShare(paths: List<Path>, mimeType: MimeType): List<Path> =
        withContext(dispatcher) {
            ArchiveShareHelper.stagePathsForShare(cacheDir, paths, paths.map { mimeType }) {
                unpack(it as ArchivePath) { isActive }.newInputStream()
            }.map { it.first }
        }

    /** Frees the memory of the open archive. */
    fun releaseReader() {
        dispatcher.asExecutor().execute { closeReader() }
    }

    fun clear() {
        dispatcher.asExecutor().execute {
            closeReader()
            directory.deleteRecursively()
        }
    }

    @Throws(IOException::class)
    private fun unpack(path: ArchivePath, isActive: () -> Boolean): Path {
        val attributes = path.readAttributes(BasicFileAttributes::class.java)
        val outer = path.outermostArchiveFile.readAttributes(BasicFileAttributes::class.java)
        val key = NestedArchiveCache.key(
            path.toUri().toString(), outer.size(), outer.lastModifiedTime().toMillis(),
            attributes.size(), attributes.lastModifiedTime().toMillis()
        )
        val file = try {
            NestedArchiveCache.getOrCopy(
                directory, NestedArchiveCache.fileName(key, path.fileName.toString()),
                attributes.size(), { cacheDir.usableSpace }, MAX_CACHED_BYTES
            ) { open(path, isActive) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // It may have stopped in the middle of an entry.
            closeReader()
            throw e
        } ?: return path
        return Paths.get(file.path)
    }

    @Throws(IOException::class)
    private fun open(path: ArchivePath, isActive: () -> Boolean): InputStream {
        val archive = path.fileSystem.archiveFile
        if (archive != readerArchive) {
            closeReader()
            reader = path.fileSystem.newForwardReader()
            readerArchive = archive
        }
        try {
            reader?.open(path.fileSystem.getEntry(path).name, isActive)
                ?.let { return ArchiveExceptionInputStream(it, path) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Otherwise the usual way has more to try with a damaged archive.
            if (e.isFinalArchiveError) {
                throw (e as? ArchiveException)?.toFileSystemOrInterruptedIOException(path) ?: e
            }
        }
        return path.newInputStream()
    }

    private fun closeReader() {
        try {
            reader?.close()
        } catch (e: ArchiveException) {
            e.printStackTrace()
        }
        reader = null
        readerArchive = null
    }

    companion object {
        private const val MAX_CACHED_BYTES = 256L * 1024 * 1024

        private const val DIRECTORY = "archive_pages"

        /** Deletes what a viewer left when the app was closed under it. */
        fun deleteOldCopies(context: Context) {
            for (directory in File(context.cacheDir, DIRECTORY).listFiles().orEmpty()) {
                NestedArchiveCache.deleteOldCopies(directory)
                // Only when it is empty.
                directory.delete()
            }
        }
    }
}
