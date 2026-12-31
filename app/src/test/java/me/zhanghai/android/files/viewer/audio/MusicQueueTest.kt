/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.audio

import androidx.media3.common.Player
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MusicQueueTest {
    @Test
    fun shuffleStartsWithTheSongPlayingAndHasEachOnce() {
        for (current in listOf(0, 7, 49)) {
            val order = MusicQueue.shuffled(50, current, Random(1))
            assertEquals(current, order[0])
            assertEquals((0 until 50).toList(), order.sorted())
        }
        assertArrayEquals(intArrayOf(), MusicQueue.shuffled(0, 0, Random(1)))
        // An index out of the list, as before anything has played.
        assertArrayEquals(intArrayOf(0), MusicQueue.shuffled(1, -1, Random(1)))
    }

    @Test
    fun songsMoveInTheQueue() {
        val order = intArrayOf(3, 1, 2, 0)
        assertArrayEquals(intArrayOf(1, 2, 3, 0), MusicQueue.moved(order, 0, 2))
        assertArrayEquals(intArrayOf(0, 3, 1, 2), MusicQueue.moved(order, 3, 0))
        assertArrayEquals(order, MusicQueue.moved(order, 0, 9))
    }

    @Test
    fun whatPlaysAfterASong() {
        assertEquals(1, MusicQueue.positionAfterEnd(0, 3, Player.REPEAT_MODE_OFF))
        assertNull(MusicQueue.positionAfterEnd(2, 3, Player.REPEAT_MODE_OFF))
        assertEquals(0, MusicQueue.positionAfterEnd(2, 3, Player.REPEAT_MODE_ALL))
        assertEquals(2, MusicQueue.positionAfterEnd(2, 3, Player.REPEAT_MODE_ONE))
        assertNull(MusicQueue.positionAfterEnd(0, 0, Player.REPEAT_MODE_ALL))
    }

    @Test
    fun theRepeatButtonGoesThroughAllModes() {
        val modes = generateSequence(Player.REPEAT_MODE_OFF, MusicQueue::nextRepeatMode).take(4).toList()
        assertEquals(
            listOf(
                Player.REPEAT_MODE_OFF, Player.REPEAT_MODE_ALL, Player.REPEAT_MODE_ONE,
                Player.REPEAT_MODE_OFF
            ),
            modes
        )
    }

    @Test
    fun theQueueAsThePlayerTellsIt() {
        val next = mapOf(2 to 0, 0 to 1, 1 to -1)
        assertArrayEquals(intArrayOf(2, 0, 1), MusicQueue.order(3, 2) { next.getValue(it) })
        // Never more songs than there are, whatever the player says.
        assertArrayEquals(intArrayOf(0, 0), MusicQueue.order(2, 0) { 0 })
    }

    @Test
    fun filesNextToASong() {
        assertEquals(listOf("a.b.lrc", "a.b.LRC", "a.b.mp3.lrc"), SongFiles.lyricsNames("a.b.mp3"))
        assertEquals("Cover.PNG", SongFiles.coverName(listOf("folder.jpg", "x.jpg", "Cover.PNG", "cover.txt")))
        assertNull(SongFiles.coverName(listOf("holiday.jpg", "cover.mp3")))
    }
}
