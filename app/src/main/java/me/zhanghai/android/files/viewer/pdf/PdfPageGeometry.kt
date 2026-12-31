/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.pdf

import kotlin.math.abs
import kotlin.math.hypot

/**
 * The part of a page that is shown and how it is turned: what goes between the coordinates of the
 * PDF (points, from the bottom up) and a place in the page as it is seen, from 0 to 1 from its
 * top left corner. A fraction does not depend on the zoom, the scroll or the size of the screen.
 */
class PdfPageGeometry private constructor(
    val left: Float,
    val bottom: Float,
    val right: Float,
    val top: Float,
    /** Clockwise, in degrees: 0, 90, 180 or 270. */
    val rotation: Int
) {
    private val boxWidth: Float get() = right - left
    private val boxHeight: Float get() = top - bottom

    /** The size of the page as it is seen, in points. */
    val width: Float get() = if (rotation % 180 == 0) boxWidth else boxHeight
    val height: Float get() = if (rotation % 180 == 0) boxHeight else boxWidth

    /** Turns the [points] (x, y, x, y...) of the PDF into fractions of the page. */
    fun toPage(points: FloatArray): FloatArray {
        val out = FloatArray(points.size)
        for (i in 0 until points.size - 1 step 2) {
            val u = (points[i] - left) / boxWidth
            val v = (points[i + 1] - bottom) / boxHeight
            when (rotation) {
                90 -> { out[i] = v; out[i + 1] = u }
                180 -> { out[i] = 1 - u; out[i + 1] = v }
                270 -> { out[i] = 1 - v; out[i + 1] = 1 - u }
                else -> { out[i] = u; out[i + 1] = 1 - v }
            }
        }
        return out
    }

    /** The other way round: fractions of the page into points of the PDF. */
    fun toPdf(fractions: FloatArray): FloatArray {
        val out = FloatArray(fractions.size)
        for (i in 0 until fractions.size - 1 step 2) {
            val x = fractions[i]
            val y = fractions[i + 1]
            val u: Float
            val v: Float
            when (rotation) {
                90 -> { u = y; v = x }
                180 -> { u = 1 - x; v = y }
                270 -> { u = 1 - y; v = 1 - x }
                else -> { u = x; v = 1 - y }
            }
            out[i] = left + u * boxWidth
            out[i + 1] = bottom + v * boxHeight
        }
        return out
    }

    /** Whether a page drawn with this size has this shape: if not, nothing can be placed on it. */
    fun matches(drawnWidth: Int, drawnHeight: Int): Boolean {
        if (drawnWidth <= 0 || drawnHeight <= 0) return false
        // The drawn size is in whole points, which on a very small page is a large part of it.
        val slack = 0.02f + 1.5f / minOf(drawnWidth, drawnHeight)
        val drawn = drawnWidth.toFloat() / drawnHeight
        return abs(width / height / drawn - 1f) <= slack
    }

    companion object {
        /** What a page without a size gets, as in the renderer: US Letter. */
        private val DEFAULT_BOX = floatArrayOf(0f, 0f, 612f, 792f)

        /** Null when the boxes leave nothing to show. */
        fun of(mediaBox: FloatArray?, cropBox: FloatArray?, rotate: Int): PdfPageGeometry? {
            val media = normalized(mediaBox) ?: DEFAULT_BOX
            val crop = normalized(cropBox)
            val box = if (crop == null) media else floatArrayOf(
                maxOf(media[0], crop[0]), maxOf(media[1], crop[1]),
                minOf(media[2], crop[2]), minOf(media[3], crop[3])
            )
            if (box[2] - box[0] < 0.01f || box[3] - box[1] < 0.01f) return null
            val quarters = ((rotate / 90) % 4 + 4) % 4
            return PdfPageGeometry(box[0], box[1], box[2], box[3], quarters * 90)
        }

        private fun normalized(box: FloatArray?): FloatArray? {
            if (box == null || box.size < 4 || box.any { it.isNaN() || it.isInfinite() }) return null
            val sorted = floatArrayOf(
                minOf(box[0], box[2]), minOf(box[1], box[3]), maxOf(box[0], box[2]), maxOf(box[1], box[3])
            )
            return sorted.takeIf { it[2] - it[0] > 0f && it[3] - it[1] > 0f }
        }
    }
}

/**
 * The text of a page and where each character is drawn. For every character of [text] there are
 * six numbers in [glyphs]: where it starts and ends on its base line, and the vector as long as
 * the font size that goes up from it. A white space the extractor puts in has NaN: it is nowhere.
 */
class PdfPageText(val text: String, private val glyphs: FloatArray) {

    fun isPlaced(index: Int): Boolean = !glyphs[index * 6].isNaN()

    /**
     * The areas that cover the characters from [start] to [end] (not included), one for each
     * line: four corners (x, y) in the order that PDF viewers write them, which is top left, top
     * right, bottom left and bottom right as the text is read.
     */
    fun quads(start: Int, end: Int): List<FloatArray> {
        val out = ArrayList<FloatArray>()
        var run: FloatArray? = null
        for (i in start.coerceAtLeast(0) until end.coerceAtMost(text.length)) {
            if (!isPlaced(i)) continue
            val current = run
            if (current == null || !extend(current, i)) {
                current?.let { out.add(quadOf(it)) }
                run = glyphs.copyOfRange(i * 6, i * 6 + 6)
            }
        }
        run?.let { out.add(quadOf(it)) }
        return out
    }

    /** Makes [run] reach the character [i] if it goes on the same line; false if it does not. */
    private fun extend(run: FloatArray, i: Int): Boolean {
        val at = i * 6
        val size = hypot(run[4], run[5])
        val otherSize = hypot(glyphs[at + 4], glyphs[at + 5])
        val em = maxOf(size, otherSize)
        if (em <= 0f) return false
        // Along the line: square to the vector that goes up.
        val dirX = run[5] / size
        val dirY = -run[4] / size
        val dx = glyphs[at] - run[2]
        val dy = glyphs[at + 1] - run[3]
        val along = dx * dirX + dy * dirY
        val across = dx * run[4] / size + dy * run[5] / size
        val sameWay = (glyphs[at + 4] * run[4] + glyphs[at + 5] * run[5]) / (size * otherSize) > 0.98f
        if (!sameWay || abs(across) > 0.35f * em || along < -0.5f * em || along > MAX_GAP_EM * em) return false
        run[2] = glyphs[at + 2]
        run[3] = glyphs[at + 3]
        if (otherSize > size) {
            run[4] = glyphs[at + 4]
            run[5] = glyphs[at + 5]
        }
        return true
    }

    private fun quadOf(run: FloatArray): FloatArray {
        val upX = run[4] * ASCENT
        val upY = run[5] * ASCENT
        val downX = run[4] * DESCENT
        val downY = run[5] * DESCENT
        return floatArrayOf(
            run[0] + upX, run[1] + upY, run[2] + upX, run[3] + upY,
            run[0] - downX, run[1] - downY, run[2] - downX, run[3] - downY
        )
    }

    /**
     * The character drawn at (or nearest to) the point ([x], [y]) of the PDF, or -1 when there is
     * none closer than [reach] points.
     */
    fun nearest(x: Float, y: Float, reach: Float): Int {
        var best = -1
        var bestDistance = reach
        for (i in text.indices) {
            if (!isPlaced(i)) continue
            val at = i * 6
            val size = hypot(glyphs[at + 4], glyphs[at + 5])
            if (size <= 0f) continue
            val upX = glyphs[at + 4] / size
            val upY = glyphs[at + 5] / size
            val dx = x - glyphs[at]
            val dy = y - glyphs[at + 1]
            val along = dx * upY - dy * upX
            val up = dx * upX + dy * upY
            val advance = (glyphs[at + 2] - glyphs[at]) * upY - (glyphs[at + 3] - glyphs[at + 1]) * upX
            val sideways = outside(along, minOf(0f, advance), maxOf(0f, advance))
            // Another line is farther away than another character of the same line.
            val distance = hypot(sideways, 2f * outside(up, -DESCENT * size, ASCENT * size))
            if (distance < bestDistance) {
                best = i
                bestDistance = distance
                if (distance == 0f) break
            }
        }
        return best
    }

    /** The word that the character [index] is in. A Chinese or Japanese character is one by itself. */
    fun wordAt(index: Int): IntRange {
        if (!isPartOfWord(text[index])) return index..index
        var first = index
        var last = index
        while (first > 0 && isPartOfWord(text[first - 1])) first--
        while (last + 1 < text.length && isPartOfWord(text[last + 1])) last++
        return first..last
    }

    private fun isPartOfWord(c: Char): Boolean =
        (c.isLetterOrDigit() || c == '\'' || c == '\u2019' || c == '\u00AD' || c in '\u0300'..'\u036F') &&
            c !in '\u2E80'..'\u9FFF' && c !in '\uF900'..'\uFAFF'

    private fun outside(value: Float, from: Float, to: Float): Float = when {
        value < from -> from - value
        value > to -> value - to
        else -> 0f
    }

    companion object {
        /** How far letters go over and under the base line, in font sizes. */
        private const val ASCENT = 0.88f
        private const val DESCENT = 0.22f
        /** A wider gap than this on the same line is another column. */
        private const val MAX_GAP_EM = 2.5f
    }
}
