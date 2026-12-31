/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.audio

import android.graphics.Typeface
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.LinearSmoothScroller
import androidx.recyclerview.widget.RecyclerView
import me.zhanghai.android.files.R
import me.zhanghai.android.files.theme.custom.OpenManagerPalette

/** The lyrics: the line being sung stands out in the middle, and a tap on one goes to it. */
internal class LyricsPage(
    root: View,
    private val palette: OpenManagerPalette,
    private val seekTo: (Long) -> Unit
) {
    private val list = root.findViewById<RecyclerView>(R.id.rvLyrics)
    private val emptyText = root.findViewById<TextView>(R.id.tvNoLyrics)
    private val layoutManager = LinearLayoutManager(root.context)
    private val adapter = Adapter()

    private var lyrics: Lyrics? = null
    private var currentLine = -1
    /** Someone is reading further on: the list stays there for a moment. */
    private var readingUntilMs = 0L

    init {
        list.layoutManager = layoutManager
        list.adapter = adapter
        // The line changes its look every few seconds: without a blink.
        list.itemAnimator = null
        emptyText.setTextColor(palette.textSecondary)
        list.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                if (newState == RecyclerView.SCROLL_STATE_DRAGGING) {
                    readingUntilMs = SystemClock.uptimeMillis() + READING_MS
                }
            }
        })
        // Room for the first line and the last one to be in the middle too.
        list.addOnLayoutChangeListener { _, _, top, _, bottom, _, _, _, _ ->
            val padding = ((bottom - top) * EDGE_SHARE).toInt()
            if (list.paddingTop != padding) {
                list.post {
                    list.setPadding(list.paddingLeft, padding, list.paddingRight, padding)
                    scrollToCurrent(isSmooth = false)
                }
            }
        }
    }

    fun setLyrics(lyrics: Lyrics?, positionMs: Long) {
        this.lyrics = lyrics
        currentLine = lyrics?.indexAt(positionMs) ?: -1
        readingUntilMs = 0
        adapter.notifyDataSetChanged()
        emptyText.isVisible = lyrics == null
        list.isVisible = lyrics != null
        if (lyrics != null) scrollToCurrent(isSmooth = false)
    }

    fun setPosition(positionMs: Long) {
        val lyrics = lyrics ?: return
        val line = lyrics.indexAt(positionMs)
        if (line == currentLine) return
        val previous = currentLine
        currentLine = line
        if (previous >= 0) adapter.notifyItemChanged(previous)
        if (line >= 0) adapter.notifyItemChanged(line)
        if (SystemClock.uptimeMillis() >= readingUntilMs) scrollToCurrent(isSmooth = true)
    }

    private fun scrollToCurrent(isSmooth: Boolean) {
        val line = currentLine.coerceAtLeast(0)
        if (line >= adapter.itemCount) return
        if (!isSmooth || !list.isLaidOut || !list.isShown) {
            layoutManager.scrollToPositionWithOffset(line, 0)
            return
        }
        val scroller = object : LinearSmoothScroller(list.context) {
            override fun calculateDtToFit(
                viewStart: Int, viewEnd: Int, boxStart: Int, boxEnd: Int, snapPreference: Int
            ): Int = (boxStart + boxEnd) / 2 - (viewStart + viewEnd) / 2
        }
        scroller.targetPosition = line
        layoutManager.startSmoothScroll(scroller)
    }

    private inner class Adapter : RecyclerView.Adapter<Holder>() {
        override fun getItemCount(): Int = lyrics?.lines?.size ?: 0

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val density = parent.resources.displayMetrics.density
            val text = TextView(parent.context).apply {
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                )
                gravity = Gravity.CENTER
                setPadding((24 * density).toInt(), (9 * density).toInt(), (24 * density).toInt(), (9 * density).toInt())
                setLineSpacing(0f, 1.1f)
                val background = TypedValue()
                context.theme.resolveAttribute(android.R.attr.selectableItemBackground, background, true)
                setBackgroundResource(background.resourceId)
            }
            return Holder(text)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val lyrics = lyrics ?: return
            val line = lyrics.lines[position]
            val isCurrent = position == currentLine
            holder.text.apply {
                text = line.text
                // Only by color and weight: another size would move the lines below.
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                typeface = if (isCurrent) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                setTextColor(
                    when {
                        isCurrent -> palette.accentColor
                        lyrics.isSynced -> palette.textSecondary
                        else -> palette.textPrimary
                    }
                )
                isSelected = isCurrent
                if (lyrics.isSynced) {
                    setOnClickListener {
                        readingUntilMs = 0
                        seekTo(line.timeMs)
                    }
                } else {
                    setOnClickListener(null)
                    isClickable = false
                }
            }
        }
    }

    private class Holder(val text: TextView) : RecyclerView.ViewHolder(text)

    companion object {
        private const val READING_MS = 4_000L
        private const val EDGE_SHARE = 0.4f
    }
}
