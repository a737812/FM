/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.pdf

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View

/** An annotation as it is drawn: like [PdfMarkup], but placed in fractions of the page. */
class PdfPageMark(
    val kind: PdfMarkup.Kind,
    val color: Int,
    val areas: List<FloatArray> = emptyList(),
    /** For an underline, a line for each area; for a drawing, its strokes. */
    val lines: List<FloatArray> = emptyList(),
    /** As a fraction of the width of the page. */
    val lineWidths: List<Float> = emptyList(),
    /** Two opposite corners of a note's icon. */
    val icon: FloatArray? = null
) {
    companion object {
        fun of(markup: PdfMarkup, geometry: PdfPageGeometry): PdfPageMark = when (markup.kind) {
            PdfMarkup.Kind.HIGHLIGHT ->
                PdfPageMark(markup.kind, markup.color, areas = markup.areas.map { geometry.toPage(it) })
            PdfMarkup.Kind.UNDERLINE -> {
                val lines = markup.areas.map { PdfMarkup.underline(it) }
                PdfPageMark(
                    markup.kind, markup.color, lines = lines.map { geometry.toPage(it.copyOf(4)) },
                    lineWidths = lines.map { it[4] / geometry.width }
                )
            }
            PdfMarkup.Kind.INK -> PdfPageMark(
                markup.kind, markup.color, lines = markup.strokes.map { geometry.toPage(it) },
                lineWidths = markup.strokes.map { markup.strokeWidth / geometry.width }
            )
            PdfMarkup.Kind.NOTE ->
                PdfPageMark(markup.kind, markup.color, icon = markup.icon?.let { geometry.toPage(it) })
        }
    }
}

/**
 * What is drawn over a page: its annotations and the matches of a search. Everything is placed by fractions of the
 * page, so it stays in its place with any zoom, scroll or size of the screen.
 */
class PdfPageOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    /**
     * In paged mode the page is only a part of its view and zooms inside it: [setPageFrame] says
     * where it is. Otherwise it is the whole view.
     */
    var hasPageFrame = false
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    private val pageFrame = RectF()
    private val frame = RectF()

    private var matches: List<List<FloatArray>> = emptyList()
    private var currentMatch = -1

    private var marks: List<PdfPageMark> = emptyList()
    /** The one being made. */
    private var preview: PdfPageMark? = null

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val path = Path()

    fun setPageFrame(rect: RectF?) {
        if (rect == null) pageFrame.setEmpty() else pageFrame.set(rect)
        if (hasPageFrame) invalidate()
    }

    fun setMatches(matches: List<List<FloatArray>>, current: Int) {
        if (this.matches === matches && currentMatch == current) return
        this.matches = matches
        currentMatch = current
        invalidate()
    }

    fun setMarks(marks: List<PdfPageMark>) {
        if (this.marks === marks || (this.marks.isEmpty() && marks.isEmpty())) return
        this.marks = marks
        invalidate()
    }

    fun setPreview(mark: PdfPageMark?) {
        if (preview == null && mark == null) return
        preview = mark
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val preview = preview
        if (matches.isEmpty() && marks.isEmpty() && preview == null) return
        if (hasPageFrame) frame.set(pageFrame) else frame.set(0f, 0f, width.toFloat(), height.toFloat())
        if (frame.isEmpty) return
        for (mark in marks) drawMark(canvas, mark)
        preview?.let { drawMark(canvas, it) }
        for ((i, match) in matches.withIndex()) {
            fill.color = if (i == currentMatch) CURRENT_MATCH_COLOR else MATCH_COLOR
            for (area in match) drawArea(canvas, area)
        }
    }

    private fun drawMark(canvas: Canvas, mark: PdfPageMark) {
        val color = mark.color or 0xFF000000.toInt()
        when (mark.kind) {
            PdfMarkup.Kind.HIGHLIGHT -> {
                // The letters have to be seen through it, in the dark themes too.
                fill.color = (mark.color and 0xFFFFFF) or HIGHLIGHT_ALPHA
                for (area in mark.areas) drawArea(canvas, area)
            }
            PdfMarkup.Kind.UNDERLINE, PdfMarkup.Kind.INK -> {
                line.color = color
                for ((i, points) in mark.lines.withIndex()) {
                    line.strokeWidth = (mark.lineWidths[i] * frame.width()).coerceAtLeast(1f)
                    drawLine(canvas, points)
                }
            }
            PdfMarkup.Kind.NOTE -> mark.icon?.let { drawNote(canvas, it, color) }
        }
    }

    private fun drawLine(canvas: Canvas, points: FloatArray) {
        if (points.size < 2) return
        path.rewind()
        path.moveTo(x(points[0]), y(points[1]))
        // A single point is a dot.
        if (points.size < 4) path.lineTo(x(points[0]) + 0.1f, y(points[1]))
        for (i in 2 until points.size - 1 step 2) path.lineTo(x(points[i]), y(points[i + 1]))
        canvas.drawPath(path, line)
    }

    private fun drawNote(canvas: Canvas, icon: FloatArray, color: Int) {
        val left = x(minOf(icon[0], icon[2]))
        val right = x(maxOf(icon[0], icon[2]))
        val top = y(minOf(icon[1], icon[3]))
        val bottom = y(maxOf(icon[1], icon[3]))
        val width = right - left
        fill.color = color
        canvas.drawRect(left, top, right, bottom, fill)
        line.color = NOTE_LINE_COLOR
        line.strokeWidth = (width * 0.05f).coerceAtLeast(1f)
        canvas.drawRect(left, top, right, bottom, line)
        for (row in 1..3) {
            val rowY = top + (bottom - top) * (0.1f + row * 0.2f)
            canvas.drawLine(left + width * 0.2f, rowY, right - width * 0.2f, rowY, line)
        }
    }

    private fun x(fraction: Float) = frame.left + fraction * frame.width()

    private fun y(fraction: Float) = frame.top + fraction * frame.height()

    /** Fills [area]: top left, top right, bottom left and bottom right corners. */
    private fun drawArea(canvas: Canvas, area: FloatArray) {
        path.rewind()
        path.moveTo(x(area[0]), y(area[1]))
        path.lineTo(x(area[2]), y(area[3]))
        path.lineTo(x(area[6]), y(area[7]))
        path.lineTo(x(area[4]), y(area[5]))
        path.close()
        canvas.drawPath(path, fill)
    }

    companion object {
        private const val HIGHLIGHT_ALPHA = 0x70000000
        private const val NOTE_LINE_COLOR = 0xFF333333.toInt()
        private const val MATCH_COLOR = 0x66FFC400
        private const val CURRENT_MATCH_COLOR = 0xA6FF6D00.toInt()
    }
}
