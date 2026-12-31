/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.pdf

import kotlin.math.abs
import kotlin.math.hypot

/** An annotation of a page, in the coordinates of the PDF. */
class PdfMarkup(
    val kind: Kind,
    /** 0xRRGGBB. */
    val color: Int,
    /** The lines of text marked: four corners each, as [PdfPageText.quads] gives them. */
    val areas: List<FloatArray> = emptyList(),
    /** What was drawn by hand: the points (x, y) of each stroke. */
    val strokes: List<FloatArray> = emptyList(),
    val strokeWidth: Float = 0f,
    /** The left, bottom, right and top sides of a note's icon. */
    val icon: FloatArray? = null,
    val text: String = "",
    /** Its /NM, which says that this app made it. */
    val name: String = "",
    /** Its object in the file, or 0 when it is not saved yet. */
    val objectNumber: Int = 0
) {
    enum class Kind(val subtype: String) {
        HIGHLIGHT("Highlight"), UNDERLINE("Underline"), INK("Ink"), NOTE("Text")
    }

    /** Made with this app: only these are taken away, others can have replies or a meaning of their own. */
    val isOwn: Boolean get() = name.startsWith(NAME_PREFIX)

    /** Left, bottom, right and top. */
    fun bounds(): FloatArray {
        icon?.let { return it }
        val points = if (kind == Kind.INK) strokes else areas
        val out = floatArrayOf(Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE)
        for (list in points) {
            for (i in 0 until list.size - 1 step 2) {
                out[0] = minOf(out[0], list[i])
                out[1] = minOf(out[1], list[i + 1])
                out[2] = maxOf(out[2], list[i])
                out[3] = maxOf(out[3], list[i + 1])
            }
        }
        val margin = if (kind == Kind.INK) strokeWidth / 2 + 1 else 0f
        out[0] -= margin
        out[1] -= margin
        out[2] += margin
        out[3] += margin
        return out
    }

    /** Whether the point ([x], [y]) is on it, or closer than [reach]. */
    fun isAt(x: Float, y: Float, reach: Float): Boolean {
        val b = bounds()
        if (x < b[0] - reach || x > b[2] + reach || y < b[1] - reach || y > b[3] + reach) return false
        return when (kind) {
            Kind.NOTE -> true
            Kind.INK -> strokes.any { distanceTo(it, x, y) <= reach + strokeWidth / 2 }
            else -> areas.any { isInside(it, x, y, reach) }
        }
    }

    private fun distanceTo(stroke: FloatArray, x: Float, y: Float): Float {
        var best = hypot(stroke[0] - x, stroke[1] - y)
        for (i in 2 until stroke.size - 1 step 2) {
            val dx = stroke[i] - stroke[i - 2]
            val dy = stroke[i + 1] - stroke[i - 1]
            val length = dx * dx + dy * dy
            val t = if (length <= 0f) 0f else {
                (((x - stroke[i - 2]) * dx + (y - stroke[i - 1]) * dy) / length).coerceIn(0f, 1f)
            }
            best = minOf(best, hypot(stroke[i - 2] + t * dx - x, stroke[i - 1] + t * dy - y))
        }
        return best
    }

    private fun isInside(area: FloatArray, x: Float, y: Float, reach: Float): Boolean {
        // Along the top side and along the left one, from the top left corner.
        val wx = area[2] - area[0]
        val wy = area[3] - area[1]
        val hx = area[4] - area[0]
        val hy = area[5] - area[1]
        val w = hypot(wx, wy)
        val h = hypot(hx, hy)
        if (w <= 0f || h <= 0f) return false
        val along = ((x - area[0]) * wx + (y - area[1]) * wy) / w
        val down = ((x - area[0]) * hx + (y - area[1]) * hy) / h
        return along in -reach..w + reach && down in -reach..h + reach
    }

    companion object {
        const val NAME_PREFIX = "om-"

        /** The line under [area] of an underline: its ends, and how thick it is. */
        fun underline(area: FloatArray): FloatArray {
            val up = 0.09f
            return floatArrayOf(
                area[4] + (area[0] - area[4]) * up, area[5] + (area[1] - area[5]) * up,
                area[6] + (area[2] - area[6]) * up, area[7] + (area[3] - area[7]) * up,
                (hypot(area[0] - area[4], area[1] - area[5]) * 0.06f).coerceAtLeast(0.5f)
            )
        }

        /** Leaves out the points of a stroke that do not change its shape by more than [tolerance]. */
        fun simplified(points: FloatArray, tolerance: Float): FloatArray {
            val count = points.size / 2
            if (count < 3) return points
            val keep = BooleanArray(count)
            keep[0] = true
            keep[count - 1] = true
            val pending = ArrayDeque<IntArray>()
            pending.addLast(intArrayOf(0, count - 1))
            while (pending.isNotEmpty()) {
                val (from, to) = pending.removeLast()
                val dx = points[to * 2] - points[from * 2]
                val dy = points[to * 2 + 1] - points[from * 2 + 1]
                val length = hypot(dx, dy)
                var farthest = -1
                var distance = tolerance
                for (i in from + 1 until to) {
                    val px = points[i * 2] - points[from * 2]
                    val py = points[i * 2 + 1] - points[from * 2 + 1]
                    // A stroke that comes back to where it started has no line to measure from.
                    val d = if (length < tolerance) hypot(px, py) else abs(px * dy - py * dx) / length
                    if (d > distance) {
                        distance = d
                        farthest = i
                    }
                }
                if (farthest < 0) continue
                keep[farthest] = true
                pending.addLast(intArrayOf(from, farthest))
                pending.addLast(intArrayOf(farthest, to))
            }
            val out = FloatArray(keep.count { it } * 2)
            var n = 0
            for (i in 0 until count) {
                if (!keep[i]) continue
                out[n++] = points[i * 2]
                out[n++] = points[i * 2 + 1]
            }
            return out
        }
    }
}

/** What changes in the annotations of a page (from 0). */
class PdfPageChange(
    val page: Int,
    val added: List<PdfMarkup>,
    /** The object numbers of the saved ones to take away. */
    val removed: Set<Int>
)

/** The annotations made and taken away since the document was saved, which can be undone. */
class PdfMarkupEdits {
    private class Step(val page: Int, val markup: PdfMarkup, val isAdded: Boolean)

    private val steps = ArrayList<Step>()

    val isEmpty: Boolean get() = steps.isEmpty()

    /** Whether there is something to save: adding and taking away the same one leaves nothing. */
    val isModified: Boolean get() = changes().isNotEmpty()

    fun add(page: Int, markup: PdfMarkup) {
        steps.add(Step(page, markup, true))
    }

    fun remove(page: Int, markup: PdfMarkup) {
        steps.add(Step(page, markup, false))
    }

    /** Takes back the last step: the page it was in, or -1 when there is none. */
    fun undo(): Int = steps.takeLast()?.page ?: -1

    // java.util.List has its own removeLast from Android 15 on, which is not in the others.
    private fun <T> ArrayList<T>.takeLast(): T? = if (isEmpty()) null else removeAt(size - 1)

    fun clear() = steps.clear()

    /** The annotations of [page], given the [saved] ones. */
    fun apply(page: Int, saved: List<PdfMarkup>): List<PdfMarkup> {
        if (steps.none { it.page == page }) return saved
        val out = ArrayList(saved)
        for (step in steps) {
            if (step.page != page) continue
            if (step.isAdded) {
                out.add(step.markup)
            } else {
                out.removeAll { it === step.markup || (it.objectNumber != 0 && it.objectNumber == step.markup.objectNumber) }
            }
        }
        return out
    }

    fun changes(): List<PdfPageChange> = steps.map { it.page }.distinct().sorted().mapNotNull { page ->
        val removed = steps.filter { it.page == page && !it.isAdded }.map { it.markup }
        val added = steps.filter { it.page == page && it.isAdded }.map { it.markup }
            .filter { markup -> removed.none { it === markup } }
        val removedNumbers = removed.mapNotNullTo(LinkedHashSet()) { markup -> markup.objectNumber.takeIf { it != 0 } }
        if (added.isEmpty() && removedNumbers.isEmpty()) null else PdfPageChange(page, added, removedNumbers)
    }
}
