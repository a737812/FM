/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.audio

import androidx.media3.common.Player
import kotlin.random.Random

/**
 * The order the songs play in: an array with the index of the song that plays in each place. Pure,
 * and the same for the songs of ExoPlayer and for the MIDI files, which another player plays.
 */
internal object MusicQueue {
    /**
     * A random order that starts at [current]. ExoPlayer's own leaves the current song anywhere in
     * it, so without repeating the music ended before all the songs had played.
     */
    fun shuffled(count: Int, current: Int, random: Random): IntArray {
        if (count == 0) return IntArray(0)
        val first = current.coerceIn(0, count - 1)
        return (listOf(first) + (0..<count).filter { it != first }.shuffled(random)).toIntArray()
    }

    /** [order] with the song in place [from] taken to place [to]. */
    fun moved(order: IntArray, from: Int, to: Int): IntArray {
        if (from !in order.indices || to !in order.indices) return order
        return order.toMutableList().apply { add(to, removeAt(from)) }.toIntArray()
    }

    /** The place in the order after [position] when its song ends; null to stop there. */
    fun positionAfterEnd(position: Int, count: Int, repeatMode: Int): Int? = when {
        count == 0 -> null
        repeatMode == Player.REPEAT_MODE_ONE -> position
        position + 1 < count -> position + 1
        repeatMode == Player.REPEAT_MODE_ALL -> 0
        else -> null
    }

    /** Off, the whole queue, this song, and off again. */
    fun nextRepeatMode(repeatMode: Int): Int = when (repeatMode) {
        Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
        Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
        else -> Player.REPEAT_MODE_OFF
    }

    /**
     * The order of [count] songs, given the [first] one and the one [next] to another (-1 after the
     * last), which is how a player tells it.
     */
    fun order(count: Int, first: Int, next: (Int) -> Int): IntArray {
        val order = ArrayList<Int>(count)
        var index = first
        while (index in 0..<count && order.size < count) {
            order += index
            index = next(index)
        }
        return order.toIntArray()
    }
}
