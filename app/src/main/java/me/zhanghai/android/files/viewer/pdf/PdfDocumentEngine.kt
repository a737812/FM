/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.pdf

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.ParcelFileDescriptor
import android.system.Os
import androidx.annotation.RequiresApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.lang.ref.SoftReference
import java.util.concurrent.ConcurrentHashMap

data class PageDimension(val width: Int, val height: Int) {
    val aspectRatio: Float
        get() = if (height > 0) width.toFloat() / height.toFloat() else 0.707f // Default A4 ratio
}

class PdfDocumentEngine private constructor(
    private val pfd: ParcelFileDescriptor,
    private val sourceFile: File? = null
) : Closeable {

    private val renderer = PdfRenderer(pfd)
    private val mutex = Mutex()
    @Volatile
    private var isClosed = false
    @Volatile
    private var resourcesClosed = false

    private val documentPageCount = renderer.pageCount

    val pageCount: Int
        get() = if (isClosed) 0 else documentPageCount

    private val dimensionsCache = ConcurrentHashMap<Int, PageDimension>()

    /** The file parsed for its text, kept while memory allows (search and copy go page by page). */
    private var parsedText: SoftReference<PdfTextExtractor.ParsedPdf>? = null
    /** It had no text we can read: do not parse it again for every page. */
    @Volatile
    private var parsedTextUnavailable = false
    /** Its text is encrypted for us. */
    @Volatile
    private var parsedTextEncrypted = false

    /**
     * For the parsed text, so that reading a long page does not stop the pages from being drawn.
     * It is taken before [mutex], never after.
     */
    private val textMutex = Mutex()
    /** The page whose characters were placed last: marking its text asks for it again and again. */
    private var lastPlaced: Pair<Int, PlacedPage>? = null

    init {
        // Read page 0 dimension synchronously to avoid initial jump
        if (pageCount > 0) {
            try {
                val page = renderer.openPage(0)
                dimensionsCache[0] = PageDimension(page.width, page.height)
                page.close()
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    suspend fun getPageDimension(pageIndex: Int): PageDimension = mutex.withLock {
        if (isClosed || pageIndex !in 0 until pageCount) {
            return dimensionsCache[0] ?: PageDimension(595, 842)
        }
        dimensionsCache[pageIndex]?.let { return it }

        return try {
            val page = renderer.openPage(pageIndex)
            val dim = PageDimension(page.width, page.height)
            page.close()
            dimensionsCache[pageIndex] = dim
            dim
        } catch (e: Exception) {
            dimensionsCache[0] ?: PageDimension(595, 842)
        }
    }

    /** Null until the page has been measured. */
    fun knownPageDimension(pageIndex: Int): PageDimension? = dimensionsCache[pageIndex]

    /** This is another version of the document of [other], with the same pages. */
    fun takePageDimensions(other: PdfDocumentEngine) {
        for ((page, dimension) in other.dimensionsCache) dimensionsCache.putIfAbsent(page, dimension)
    }

    /** The bytes of the document, for as long as they are not closed. */
    suspend fun openSource(): PdfDescriptorSource = mutex.withLock {
        if (isClosed) throw IOException("The document is closed")
        PdfDescriptorSource(ParcelFileDescriptor.dup(pfd.fileDescriptor))
    }

    fun getCachedPageDimension(pageIndex: Int): PageDimension {
        return dimensionsCache[pageIndex] ?: dimensionsCache[0] ?: PageDimension(595, 842)
    }

    suspend fun renderPage(pageIndex: Int, renderScale: Float): Bitmap? = mutex.withLock {
        if (isClosed || pageIndex !in 0 until pageCount) return null
        try {
            val page = renderer.openPage(pageIndex)
            try {
                val naturalWidth = page.width
                val naturalHeight = page.height
                dimensionsCache[pageIndex] = PageDimension(naturalWidth, naturalHeight)

                var scale = renderScale.coerceIn(1.0f, 4.0f)
                val maxDim = 3840
                if (naturalWidth * scale > maxDim || naturalHeight * scale > maxDim) {
                    scale = minOf(maxDim.toFloat() / naturalWidth, maxDim.toFloat() / naturalHeight)
                }

                // Out of memory for a sharp page: a softer one rather than a blank page.
                var bitmap: Bitmap? = null
                while (bitmap == null) {
                    try {
                        bitmap = renderAt(page, naturalWidth, naturalHeight, scale)
                    } catch (_: OutOfMemoryError) {
                        if (scale <= MIN_RETRY_SCALE) break
                        scale = (scale / 2).coerceAtLeast(MIN_RETRY_SCALE)
                    }
                }
                bitmap
            } finally {
                page.close()
            }
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    private fun renderAt(page: PdfRenderer.Page, naturalWidth: Int, naturalHeight: Int, scale: Float): Bitmap {
        val targetWidth = (naturalWidth * scale).toInt().coerceAtLeast(1)
        val targetHeight = (naturalHeight * scale).toInt().coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(targetWidth, targetHeight, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.WHITE)
            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        } catch (e: Throwable) {
            bitmap.recycle()
            throw e
        }
        return bitmap
    }

    suspend fun extractPageText(pageIndex: Int): String {
        if (Build.VERSION.SDK_INT >= 35) {
            val platformText = mutex.withLock {
                if (isClosed || pageIndex !in 0 until pageCount) return ""
                extractWithRendererApi35(pageIndex)
            }
            if (platformText.isNotEmpty()) return platformText
        }
        return textMutex.withLock {
            if (isClosed || pageIndex !in 0 until pageCount) return ""
            withContext(Dispatchers.IO) {
                parsedTextDocument()?.let { PdfTextExtractor.extractPageText(it, pageIndex) } ?: ""
            }
        }
    }

    /** The text of a page with the place of each character, and how the page is shown. */
    class PlacedPage(val text: PdfPageText, val geometry: PdfPageGeometry)

    /** Null when the text of the page cannot be read or placed. */
    suspend fun placedPage(pageIndex: Int): PlacedPage? = textMutex.withLock {
        if (isClosed || pageIndex !in 0 until pageCount) return null
        lastPlaced?.let { (index, page) -> if (index == pageIndex) return page }
        withContext(Dispatchers.IO) {
            val parsed = parsedTextDocument() ?: return@withContext null
            // Another count means that a page here is not the same page there.
            if (parsed.pageCount != pageCount) return@withContext null
            val geometry = PdfTextExtractor.pageGeometry(parsed, pageIndex) ?: return@withContext null
            PdfTextExtractor.extractPlacedText(parsed, pageIndex)?.let { PlacedPage(it, geometry) }
        }?.also { lastPlaced = pageIndex to it }
    }

    /**
     * Where [query] is in a page. Android 15 searches [text] itself in the pages whose text is not
     * read here, such as those of a document protected only against changes.
     */
    suspend fun searchPage(
        pageIndex: Int, text: String, query: PdfTextSearch.Query, limit: Int
    ): PdfPageMatches {
        val page = placedPage(pageIndex)
        if (page != null && page.text.text.isNotBlank()) {
            val matches = withContext(Dispatchers.Default) {
                PdfTextSearch.find(page.text.text, query, limit).map { match ->
                    page.text.quads(match.start, match.end).map { page.geometry.toPage(it) }
                }
            }
            return PdfPageMatches(true, matches)
        }
        if (Build.VERSION.SDK_INT < 35) return PdfPageMatches.NO_TEXT
        return mutex.withLock {
            if (isClosed || pageIndex !in 0 until pageCount) return PdfPageMatches.NO_TEXT
            withContext(Dispatchers.IO) { searchWithRendererApi35(pageIndex, text, limit) }
        }
    }

    @RequiresApi(35)
    private fun searchWithRendererApi35(pageIndex: Int, text: String, limit: Int): PdfPageMatches = try {
        val page = renderer.openPage(pageIndex)
        try {
            val width = page.width.toFloat()
            val height = page.height.toFloat()
            val matches = page.searchText(text).take(limit).map { match ->
                match.bounds.map { area ->
                    val left = area.left / width
                    val top = area.top / height
                    val right = area.right / width
                    val bottom = area.bottom / height
                    floatArrayOf(left, top, right, top, left, bottom, right, bottom)
                }
            }
            val hasText = matches.isNotEmpty() || page.textContents.any { !it.text.isNullOrBlank() }
            PdfPageMatches(hasText, matches)
        } finally {
            page.close()
        }
    } catch (_: Throwable) {
        PdfPageMatches.NO_TEXT
    }

    /** False when a document may have text that cannot be read here, rather than having none. */
    fun isTextReadable(): Boolean =
        Build.VERSION.SDK_INT >= 35 || !(parsedTextUnavailable || parsedTextEncrypted)

    private suspend fun parsedTextDocument(): PdfTextExtractor.ParsedPdf? {
        parsedText?.get()?.let { return it }
        if (parsedTextUnavailable) return null
        val startNanos = System.nanoTime()
        val parsed = runCatching {
            val file = sourceFile
            if (file != null) {
                if (fitsInMemory(file.length())) PdfTextExtractor.parse(file) else null
            } else {
                // The renderer's own file: not while it is being closed.
                mutex.withLock {
                    val size = if (isClosed) 0L else pfd.statSize
                    if (size in 1..MAX_PFD_TEXT_BYTES && fitsInMemory(size)) {
                        readPfdBytesSafely(size.toInt())
                    } else {
                        null
                    }
                }?.let { PdfTextExtractor.parse(it) }
            }
        }.onFailure {
            // A search stopped here says nothing about the document.
            if (it is CancellationException) throw it
        }.getOrNull()
        if (me.zhanghai.android.files.BuildConfig.DEBUG) {
            val runtime = Runtime.getRuntime()
            android.util.Log.i(
                "OMPdf", "text parse pages=${parsed?.pageCount ?: -1} ms=${(System.nanoTime() - startNanos) / 1_000_000}" +
                    " heapMb=${(runtime.totalMemory() - runtime.freeMemory()) / (1024 * 1024)}"
            )
        }
        if (parsed == null) {
            parsedTextUnavailable = true
            return null
        }
        parsedTextEncrypted = parsed.isEncrypted
        parsedText = SoftReference(parsed)
        return parsed
    }

    /** The whole file is read at once: not if that would leave the app without memory. */
    private fun fitsInMemory(size: Long): Boolean {
        val runtime = Runtime.getRuntime()
        return size < (runtime.maxMemory() - runtime.totalMemory() + runtime.freeMemory()) * 6 / 10
    }

    @RequiresApi(35)
    private fun extractWithRendererApi35(pageIndex: Int): String = try {
        val page = renderer.openPage(pageIndex)
        try {
            page.textContents
                .mapNotNull { it.text?.trim()?.takeIf(String::isNotEmpty) }
                .joinToString("\n")
        } finally {
            page.close()
        }
    } catch (_: Throwable) {
        ""
    }

    /** Positional pread on a dup fd so PdfRenderer's file offset stays untouched. */
    private fun readPfdBytesSafely(expectedSize: Int): ByteArray? = try {
        ParcelFileDescriptor.dup(pfd.fileDescriptor).use { dup ->
            val buf = ByteArray(expectedSize)
            var offset = 0
            while (offset < expectedSize) {
                val n = Os.pread(dup.fileDescriptor, buf, offset, expectedSize - offset, offset.toLong())
                if (n <= 0) break
                offset += n
            }
            if (offset == expectedSize) buf else buf.copyOf(offset)
        }
    } catch (_: Throwable) {
        null
    }

    private fun closeNativeResources() {
        if (resourcesClosed) return
        resourcesClosed = true
        try {
            renderer.close()
        } catch (e: Exception) {
            e.printStackTrace()
        }
        try {
            pfd.close()
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    override fun close() {
        if (isClosed) return
        isClosed = true
        if (mutex.tryLock()) {
            try {
                closeNativeResources()
            } finally {
                mutex.unlock()
            }
        } else {
            CoroutineScope(Dispatchers.IO).launch {
                mutex.withLock {
                    closeNativeResources()
                }
            }
        }
    }

    companion object {
        private const val MIN_RETRY_SCALE = 0.5f
        private const val MAX_PFD_TEXT_BYTES = 32L * 1024 * 1024

        fun open(file: File): Result<PdfDocumentEngine> = runCatching {
            val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            try {
                PdfDocumentEngine(pfd, file)
            } catch (e: Throwable) {
                try {
                    pfd.close()
                } catch (_: Exception) {}
                throw e
            }
        }

        fun open(pfd: ParcelFileDescriptor): Result<PdfDocumentEngine> = runCatching {
            try {
                PdfDocumentEngine(pfd, null)
            } catch (e: Throwable) {
                try {
                    pfd.close()
                } catch (_: Exception) {}
                throw e
            }
        }
    }
}
