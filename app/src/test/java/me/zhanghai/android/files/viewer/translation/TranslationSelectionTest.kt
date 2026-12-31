/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.translation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslationSelectionTest {

    private val list = (0..9).toList()
    private val selection = TranslationSelection<Int>()

    private val chosen: List<Int>
        get() = selection.of(list)

    @Test
    fun longPressStartsAndThenSelectsTheRange() {
        assertFalse(selection.isActive)
        selection.longPress(3, list)
        assertTrue(selection.isActive)
        assertEquals(listOf(3), chosen)
        assertEquals(3, selection.anchor)

        selection.longPress(6, list)
        assertEquals(listOf(3, 4, 5, 6), chosen)
        // Backward, from the same anchor.
        selection.longPress(1, list)
        assertEquals(listOf(1, 2, 3, 4, 5, 6), chosen)
        assertEquals(3, selection.anchor)
    }

    @Test
    fun tapTogglesOneAndMovesTheAnchor() {
        selection.longPress(2, list)
        selection.toggle(7)
        assertEquals(listOf(2, 7), chosen)
        assertEquals(7, selection.anchor)
        selection.longPress(9, list)
        assertEquals(listOf(2, 7, 8, 9), chosen)

        selection.toggle(8)
        assertEquals(listOf(2, 7, 9), chosen)
        assertEquals(7, selection.anchor)
        selection.toggle(7)
        assertTrue(selection.anchor in listOf(2, 9))

        selection.toggle(2)
        selection.toggle(9)
        assertFalse(selection.isActive)
        assertNull(selection.anchor)
        // It starts again, without a range from before.
        selection.longPress(5, list)
        assertEquals(listOf(5), chosen)
    }

    @Test
    fun rangeFollowsTheListAsItIsShown() {
        val filtered = listOf(8, 2, 5, 0)
        selection.longPress(2, filtered)
        selection.longPress(0, filtered)
        assertEquals(listOf(2, 5, 0), selection.of(filtered))

        // The anchor is not in this list: only the pressed one is added.
        selection.longPress(9, listOf(7, 9))
        assertEquals(listOf(0, 2, 5, 9), chosen)
        assertEquals(9, selection.anchor)
    }

    @Test
    fun selectAllClearAndRetain() {
        selection.longPress(4, list)
        selection.selectAll(list)
        assertEquals(10, selection.size)
        assertEquals(4, selection.anchor)

        selection.retain(listOf(1, 2))
        assertEquals(listOf(1, 2), chosen)
        assertTrue(selection.anchor in listOf(1, 2))

        selection.clear()
        assertFalse(selection.isActive)
        assertNull(selection.anchor)
        assertEquals(emptyList<Int>(), chosen)
    }
}
