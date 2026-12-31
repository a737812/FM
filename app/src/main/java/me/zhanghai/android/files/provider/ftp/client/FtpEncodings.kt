package me.zhanghai.android.files.provider.ftp.client

import org.apache.commons.net.ftp.FTPClient
import org.apache.commons.net.ftp.FTPClientConfig
import org.apache.commons.net.ftp.FTPFile
import org.apache.commons.net.ftp.FTPReply
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

private const val REPLACEMENT_CHARACTER = '\uFFFD'

/**
 * Which encoding is really used with each server, for as long as the app runs.
 *
 * [Authority.AUTO_ENCODING] starts as UTF-8 and follows whatever the server sends. A plain UTF-8 is
 * also what every server saved before that option existed has, so it follows the server as well,
 * unless the server agreed to use UTF-8. Any other encoding was chosen by the user and is final.
 */
internal class FtpEncodings {
    private class State {
        @Volatile
        var isUtf8Enabled = false

        @Volatile
        var isUtf8Seen = false

        @Volatile
        var detected: String? = null
    }

    private val states = ConcurrentHashMap<Authority, State>()

    private fun getState(authority: Authority): State {
        states[authority]?.let { return it }
        val state = State()
        return states.putIfAbsent(authority, state) ?: state
    }

    fun getEffective(authority: Authority): String =
        when {
            !isAdaptive(authority) -> authority.encoding
            else -> getState(authority).detected ?: FtpEncodingDetector.UTF_8
        }

    /** Whether the server agreed to send and take UTF-8. */
    fun setUtf8Enabled(authority: Authority, isEnabled: Boolean) {
        getState(authority).isUtf8Enabled = isEnabled
    }

    /** A name that isn't ASCII came in valid UTF-8, so paths can be sent as such. */
    fun setUtf8Seen(authority: Authority) {
        getState(authority).isUtf8Seen = true
    }

    fun setDetected(authority: Authority, encoding: String) {
        getState(authority).detected = encoding
    }

    /** Only meaningful once connected, because it depends on what the server answered. */
    fun canDetect(authority: Authority): Boolean {
        if (!isAdaptive(authority)) {
            return false
        }
        val state = getState(authority)
        return state.detected == null
            && (authority.encoding == Authority.AUTO_ENCODING || !state.isUtf8Enabled)
    }

    /** Whether it's still unknown how to send this path. */
    fun needsProbe(authority: Authority, remotePath: String): Boolean =
        canDetect(authority) && !getState(authority).isUtf8Seen && !remotePath.isAscii()

    private fun isAdaptive(authority: Authority): Boolean =
        authority.encoding == Authority.AUTO_ENCODING || isUtf8(authority.encoding)

    companion object {
        fun isUtf8(encoding: String): Boolean =
            encoding.equals(FtpEncodingDetector.UTF_8, ignoreCase = true)
    }
}

internal fun String.isAscii(): Boolean = all { it.code < 0x80 }

/**
 * The deepest directory of this path that can be sent in any encoding. Its listing has the next
 * name of the path, in the encoding of the server.
 */
internal fun String.deepestAsciiDirectory(): String {
    val asciiPart = takeWhile { it.code < 0x80 }
    if (asciiPart.length == length) {
        return this
    }
    return asciiPart.substringBeforeLast('/', "").ifEmpty { "/" }
}

/** Whether some bytes of the line of this file weren't valid in the encoding of the client. */
internal val FTPFile.isGarbled: Boolean
    get() = (rawListing ?: name).orEmpty().contains(REPLACEMENT_CHARACTER)

/**
 * Asks for UTF-8 names. Windows servers send them in the code page of the PC until asked to.
 *
 * It's sent without looking at FEAT first, because some servers understand it and don't say so, and
 * the ones that don't understand it just refuse.
 *
 * @see <a href="https://datatracker.ietf.org/doc/html/rfc2640">RFC 2640</a>
 * @return whether the server accepted.
 */
@Throws(IOException::class)
internal fun FTPClient.negotiateUtf8(): Boolean =
    FTPReply.isPositiveCompletion(sendCommand("OPTS", "UTF8 ON"))

/**
 * Lists a directory and returns the bytes of every line, as the server sent them, or `null` if the
 * server refused.
 */
@Throws(IOException::class)
internal fun FTPClient.listRawLinesCompat(pathname: String): List<ByteArray>? {
    val originalEncoding = controlEncoding
    // Turns every byte into the character of the same number. The control connection keeps the
    // encoding it was opened with, and only listings follow this change.
    controlEncoding = Charsets.ISO_8859_1.name()
    // Some of those characters are line breaks or spaces to the parsers, but only the line matters.
    configure(FTPClientConfig("").apply { setUnparseableEntries(true) })
    try {
        return mlistDirCompat(pathname)
            ?.mapNotNull { it.rawListing?.toByteArray(Charsets.ISO_8859_1) }
    } finally {
        configure(FTPClientConfig(""))
        controlEncoding = originalEncoding
    }
}
