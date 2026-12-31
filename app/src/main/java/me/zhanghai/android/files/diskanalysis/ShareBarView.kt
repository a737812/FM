/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.diskanalysis

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.View

/** A bar with parts one after another, each with its share of the width and its color. */
class ShareBarView(context: Context, private val trackColor: Int?) : View(context) {
    private var shares = floatArrayOf()
    private var colors = intArrayOf()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val outline = Path()
    private val gap = 2 * resources.displayMetrics.density

    init {
        // The numbers beside it say the same.
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun show(shares: FloatArray, colors: IntArray) {
        this.shares = shares
        this.colors = colors
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val width = width.toFloat()
        val height = height.toFloat()
        val radius = minOf(height / 2, 4 * resources.displayMetrics.density)
        outline.reset()
        outline.addRoundRect(0f, 0f, width, height, radius, radius, Path.Direction.CW)
        val saved = canvas.save()
        canvas.clipPath(outline)
        if (layoutDirection == LAYOUT_DIRECTION_RTL) canvas.scale(-1f, 1f, width / 2, 0f)
        trackColor?.let { canvas.drawColor(it) }
        var start = 0f
        for (i in shares.indices) {
            if (shares[i] <= 0f) continue
            // Something small is still seen.
            val end = minOf(width, start + maxOf(shares[i] * width, gap))
            paint.color = colors[i]
            canvas.drawRect(start, 0f, if (end < width && shares.size > 1) maxOf(end - gap, start + 1) else end, height, paint)
            start = end
        }
        canvas.restoreToCount(saved)
    }
}
