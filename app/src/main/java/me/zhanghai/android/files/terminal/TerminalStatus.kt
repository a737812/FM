/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.terminal

import android.content.Context
import android.provider.Settings
import me.zhanghai.android.files.R

/**
 * The lines OpenManager itself writes in the terminal: connecting, reconnecting, tunnels, how a
 * session ended. All of them look the same, a colored mark and its text, and the one that waits
 * for something moves.
 *
 * The frames of [Motion] and the rounded card chrome of [card] are adapted from CLI kit,
 * https://github.com/benjilx/cli-kit, Copyright (c) 2026 Ben Gordon, MIT License (its notice is
 * in docs/licenses/cli-kit.txt).
 */
class TerminalStatus(
    /** Without it a waiting line stays still, as with the phone's animations off. */
    private val isAnimated: Boolean = true,
    private val print: (String) -> Unit
) {
    enum class Mark(internal val symbol: String, internal val color: String) {
        DONE("✔", "1;32"), FAIL("✘", "1;31"), WARN("▲", "1;33"), INFO("●", "36"), STOP("■", "1;33")
    }

    enum class Motion(internal val frames: List<String>) {
        CONNECTING(listOf("●──○", "○•─○", "○─•○", "○──●", "○──●", "○─•○", "○•─○", "●──○")),
        RETRYING(
            List(6) { "●··▕" } + listOf("·●·▕", "··●▕", "··●▐", "··●▐") + List(6) { "··●▕" }
        )
    }

    private var ticker: Thread? = null
    private var motion = Motion.CONNECTING
    private var text = ""
    private var frame = 0

    /** Shows [text] moving until [done], [clear] or another [wait]. */
    @Synchronized
    fun wait(motion: Motion, text: String) {
        this.motion = motion
        this.text = text
        frame = 0
        draw()
        if (!isAnimated || ticker != null) return
        ticker = Thread({
            while (true) {
                try {
                    Thread.sleep(FRAME_MS)
                } catch (_: InterruptedException) {
                    return@Thread
                }
                synchronized(this) {
                    // Another thread may have finished the line meanwhile.
                    if (ticker !== Thread.currentThread()) return@Thread
                    frame++
                    draw()
                }
            }
        }, "OMTerminalStatus").apply { isDaemon = true; start() }
    }

    private fun draw() {
        // No line wrap: only the last row of a wrapped line could be drawn again.
        print("$CLEAR$HIDE_CURSOR\u001b[?7l\u001b[36m${motion.frames[frame % motion.frames.size]}\u001b[0m $text\u001b[?7h")
    }

    /** A line that stays; the moving one, if any, goes on below it. */
    @Synchronized
    fun line(mark: Mark, text: String) {
        if (this.text.isEmpty()) {
            print(format(mark, text))
        } else {
            print(CLEAR + format(mark, text))
            draw()
        }
    }

    /** Ends the moving line with [text] in its place. */
    @Synchronized
    fun done(mark: Mark, text: String) {
        clear()
        print(format(mark, text))
    }

    /** Removes the moving line. Does nothing without one. */
    @Synchronized
    fun clear() {
        ticker?.interrupt()
        ticker = null
        if (text.isEmpty()) return
        text = ""
        print("$CLEAR$SHOW_CURSOR")
    }

    companion object {
        private const val FRAME_MS = 100L
        private const val CLEAR = "\r\u001b[2K"
        private const val HIDE_CURSOR = "\u001b[?25l"
        private const val SHOW_CURSOR = "\u001b[?25h"

        fun format(mark: Mark, text: String): String = "\u001b[${mark.color}m${mark.symbol}\u001b[0m $text\r\n"

        /**
         * A rounded CLI-kit style hint card (`╭─ Title ──╮ / │ ... │ / ╰──────────╯`) sized to fit
         * the terminal's column width, with CJK double-width cell alignment and clean wrapping.
         */
        fun card(
            title: String,
            cause: String,
            fix: String,
            mark: Mark = Mark.WARN,
            width: Int = 44
        ): String {
            val boxWidth = width.coerceIn(30, 64)
            val inner = boxWidth - 2 // inside ╭...╮
            val textWidth = (inner - 4).coerceAtLeast(16) // "│ " + "▲ " + text + " │"
            val dim = "\u001b[2m"
            val reset = "\u001b[0m"
            val markColor = "\u001b[${mark.color}m"
            val fixColor = "\u001b[32m"

            val titleClipped = truncateCells(title, (inner - 4).coerceAtLeast(4))
            val topFill = (inner - 3 - displayWidth(titleClipped)).coerceAtLeast(1)

            val sb = StringBuilder(256)
            sb.append(dim).append("╭─ ").append(reset)
                .append(titleClipped)
                .append(dim).append(' ').append("─".repeat(topFill)).append("╮").append(reset)
                .append("\r\n")

            fun appendSection(prefix: String, prefixColor: String, body: String) {
                val wrapped = wrapCells(body, textWidth)
                wrapped.forEachIndexed { idx, line ->
                    val lead = if (idx == 0) prefix else "  "
                    val used = 2 + displayWidth(line)
                    val pad = (inner - 2 - used).coerceAtLeast(0)
                    sb.append(dim).append("│ ").append(reset)
                    if (idx == 0) sb.append(prefixColor).append(lead).append(reset) else sb.append(lead)
                    sb.append(line)
                    if (pad > 0) sb.append(" ".repeat(pad))
                    sb.append(dim).append(" │").append(reset).append("\r\n")
                }
            }

            appendSection("${mark.symbol} ", markColor, cause)
            appendSection("❯ ", fixColor, fix)

            sb.append(dim).append("╰").append("─".repeat(inner)).append("╯").append(reset).append("\r\n")
            return sb.toString()
        }

        /** How a session ended, in the phone's language. [code]: negative for a signal. */
        fun ending(
            context: Context,
            isRemote: Boolean,
            code: Int,
            diagnosisCard: String? = null
        ): String {
            val close = context.getString(R.string.om_term_enter_to_close)
            val (mark, text) = when {
                code > 0 && !isRemote -> Mark.FAIL to context.getString(R.string.om_term_ended_code, code)
                code < 0 -> Mark.STOP to context.getString(R.string.om_term_ended_signal, -code)
                isRemote -> Mark.INFO to context.getString(R.string.om_term_ended_remote)
                else -> Mark.DONE to context.getString(R.string.om_term_ended)
            }
            val prefix = if (!diagnosisCard.isNullOrEmpty()) "\r\n$diagnosisCard" else "\r\n"
            return prefix + format(mark, "$text \u001b[2m· $close\u001b[0m").removeSuffix("\r\n")
        }

        internal fun displayWidth(text: String): Int {
            var w = 0
            var i = 0
            while (i < text.length) {
                val cp = text.codePointAt(i)
                w += codePointWidth(cp)
                i += Character.charCount(cp)
            }
            return w
        }

        private fun codePointWidth(cp: Int): Int = when {
            cp < 0x20 || cp == 0x7F -> 0
            // East Asian Wide / Fullwidth ranges (CJK, Hangul, Kana, Fullwidth punctuation)
            cp in 0x1100..0x115F ||
                cp in 0x2E80..0x303E ||
                cp in 0x3040..0xA4CF ||
                cp in 0xAC00..0xD7A3 ||
                cp in 0xF900..0xFAFF ||
                cp in 0xFE10..0xFE19 ||
                cp in 0xFE30..0xFE6F ||
                cp in 0xFF00..0xFF60 ||
                cp in 0xFFE0..0xFFE6 ||
                cp in 0x20000..0x2FFFD -> 2
            else -> 1
        }

        private fun truncateCells(text: String, maxCells: Int): String {
            if (displayWidth(text) <= maxCells) return text
            val sb = StringBuilder()
            var used = 0
            var i = 0
            while (i < text.length) {
                val cp = text.codePointAt(i)
                val w = codePointWidth(cp)
                if (used + w > maxCells - 1) break
                sb.appendCodePoint(cp)
                used += w
                i += Character.charCount(cp)
            }
            sb.append('…')
            return sb.toString()
        }

        internal fun wrapCells(text: String, maxCells: Int): List<String> {
            val out = ArrayList<String>()
            val line = StringBuilder()
            var used = 0
            fun flush() {
                if (line.isNotEmpty()) {
                    out += line.toString().trimEnd()
                    line.setLength(0)
                    used = 0
                }
            }
            val tokens = text.split(Regex("""(?<= )"""))
            for (token in tokens) {
                val tokenWidth = displayWidth(token.trimEnd())
                if (used > 0 && used + tokenWidth > maxCells) {
                    flush()
                }
                var i = 0
                while (i < token.length) {
                    val cp = token.codePointAt(i)
                    val w = codePointWidth(cp)
                    if (used == 0 && cp == ' '.code) {
                        i += Character.charCount(cp)
                        continue
                    }
                    if (used > 0 && used + w > maxCells) {
                        flush()
                        if (cp == ' '.code) {
                            i += Character.charCount(cp)
                            continue
                        }
                    }
                    line.appendCodePoint(cp)
                    used += w
                    i += Character.charCount(cp)
                }
            }
            flush()
            return if (out.isEmpty()) listOf("") else out
        }

        fun create(context: Context, print: (String) -> Unit): TerminalStatus {
            val scale = runCatching {
                Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
            }.getOrDefault(1f)
            return TerminalStatus(scale > 0f, print)
        }
    }
}
