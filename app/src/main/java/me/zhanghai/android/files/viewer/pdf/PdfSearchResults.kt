/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.pdf

import java.util.TreeMap

/** What a search found in one page: the areas of each match, as fractions of the page. */
class PdfPageMatches(
    /** False for a page that is only an image. */
    val hasText: Boolean,
    val matches: List<List<FloatArray>>
) {
    companion object {
        val NO_TEXT = PdfPageMatches(false, emptyList())
    }
}

/**
 * The matches of a document, page by page as they are found, and which one is being shown. They
 * are numbered in the order of the document although the search starts at the page on screen.
 */
class PdfSearchResults {
    private val byPage = TreeMap<Int, List<List<FloatArray>>>()

    var total = 0
        private set

    /** The page (from 0) and the place in it of the match shown, or -1. */
    var page = -1
        private set
    var index = -1
        private set

    /** Its number in the whole document, from 1, or 0 when there is none. */
    val position: Int
        get() = if (page < 0) 0 else byPage.headMap(page).values.sumOf { it.size } + index + 1

    fun matchesOn(page: Int): List<List<FloatArray>> = byPage[page] ?: emptyList()

    /** True when these are the first ones: the first of them is then the one to show. */
    fun add(page: Int, matches: List<List<FloatArray>>): Boolean {
        if (matches.isEmpty()) return false
        byPage.put(page, matches)?.let { total -= it.size }
        total += matches.size
        if (this.page >= 0) return false
        this.page = page
        index = 0
        return true
    }

    /** Goes to the next match, or the previous one, and from the last to the first. */
    fun move(forward: Boolean): Boolean {
        if (page < 0) return false
        if (forward) {
            if (index + 1 < matchesOn(page).size) {
                index++
            } else {
                page = byPage.higherKey(page) ?: byPage.firstKey()
                index = 0
            }
        } else {
            if (index > 0) {
                index--
            } else {
                page = byPage.lowerKey(page) ?: byPage.lastKey()
                index = matchesOn(page).size - 1
            }
        }
        return true
    }
}
