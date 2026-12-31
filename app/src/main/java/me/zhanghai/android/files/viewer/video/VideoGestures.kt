/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.video

import kotlin.math.abs
import kotlin.math.roundToInt

/** What a one-finger drag on the video controls, decided once it leaves the touch slop. */
enum class VideoDrag { NONE, SEEK, BRIGHTNESS, VOLUME, SWITCH_VIDEO }

/** What vertical swipes over the video do (user configurable in the player menu). */
enum class VerticalSwipeAction(val id: Int) {
    BRIGHTNESS_VOLUME(0),
    SWITCH_VIDEO(1),
    OFF(2);

    companion object {
        fun of(id: Int): VerticalSwipeAction = entries.firstOrNull { it.id == id } ?: BRIGHTNESS_VOLUME
    }
}

/** Where a drag started: free, on the time bar, or on a system gesture edge. */
enum class DragZone { FREE, SEEK_BAR, SYSTEM_EDGE }

object VideoGestures {
    /** A swipe across the whole width moves this far (or the whole video, if shorter). */
    const val FULL_WIDTH_SEEK_MS = 120_000L

    /** A swipe over this share of the height goes from minimum to maximum. */
    private const val FULL_RANGE_HEIGHT = 0.7f

    /** Vertical travel fraction needed to commit switching to the next/previous video. */
    const val SWITCH_VIDEO_HEIGHT_FRACTION = 0.14f

    /** Minimum vertical pixel travel to commit switching videos even on short landscape screens. */
    const val SWITCH_VIDEO_MIN_PX = 96f

    /**
     * Volume only starts after a longer, clearly vertical swipe: a brush of the thumb on the right
     * half must not turn the sound up (owner request; also for people watching without sound).
     */
    private const val VOLUME_START_SLOPS = 2.5f

    /**
     * Horizontal wins only when clearly horizontal; vertical follows [verticalAction]
     * (default: left half = brightness, right = volume).
     */
    fun classify(
        dx: Float,
        dy: Float,
        slop: Float,
        startX: Float,
        width: Int,
        verticalAction: VerticalSwipeAction = VerticalSwipeAction.BRIGHTNESS_VOLUME
    ): VideoDrag = when {
        abs(dx) < slop && abs(dy) < slop -> VideoDrag.NONE
        abs(dx) > abs(dy) * 1.2f -> VideoDrag.SEEK
        verticalAction == VerticalSwipeAction.OFF -> VideoDrag.NONE
        verticalAction == VerticalSwipeAction.SWITCH_VIDEO ->
            if (abs(dy) >= slop && abs(dy) > abs(dx) * 1.2f) VideoDrag.SWITCH_VIDEO else VideoDrag.NONE
        abs(dy) > abs(dx) && startX < width / 2f -> VideoDrag.BRIGHTNESS
        // Right half: wait until the swipe is long and straight enough to mean "volume".
        abs(dy) >= slop * VOLUME_START_SLOPS && abs(dy) > abs(dx) * 1.5f -> VideoDrag.VOLUME
        else -> VideoDrag.NONE
    }

    /**
     * Direction for [VideoDrag.SWITCH_VIDEO]: `+1` = next video (swiped up, negative [dy]),
     * `-1` = previous video (swiped down, positive [dy]), `0` = threshold not reached.
     */
    fun verticalSwitchDirection(dy: Float, height: Int): Int {
        if (height <= 0) return 0
        val threshold = maxOf(height * SWITCH_VIDEO_HEIGHT_FRACTION, SWITCH_VIDEO_MIN_PX)
        return when {
            -dy >= threshold -> 1
            dy >= threshold -> -1
            else -> 0
        }
    }

    /**
     * The system's edge gestures (swipe up to go home, pull down the notifications) win over
     * every drag; on the time bar only the horizontal seek is the player's.
     */
    fun allowedIn(zone: DragZone, drag: VideoDrag): Boolean = when (zone) {
        DragZone.FREE -> true
        DragZone.SEEK_BAR -> drag == VideoDrag.SEEK
        DragZone.SYSTEM_EDGE -> false
    }

    /**
     * Whether the controls come back when playback stops. Not for the pause of the seek gesture
     * itself (the preview would be under the bars, a1015), nor for the short wait for data after a
     * seek; a real pause, the end or an interruption (a call) brings them back.
     */
    fun showsControlsWhenStopped(
        seekingByGesture: Boolean,
        playWhenReady: Boolean,
        buffering: Boolean,
        suppressed: Boolean
    ): Boolean = !seekingByGesture && (!playWhenReady || suppressed || !buffering)

    fun seekTarget(startMs: Long, dx: Float, width: Int, durationMs: Long): Long {
        if (width <= 0) return startMs
        val span = if (durationMs > 0) minOf(durationMs, FULL_WIDTH_SEEK_MS) else FULL_WIDTH_SEEK_MS
        val target = startMs + (dx / width * span).toLong()
        val max = if (durationMs > 0) durationMs else Long.MAX_VALUE
        return target.coerceIn(0L, max)
    }

    /** Window brightness (0..1) after dragging [dy] pixels (up is negative, i.e. brighter). */
    fun brightness(start: Float, dy: Float, height: Int): Float {
        if (height <= 0) return start
        return (start - dy / (height * FULL_RANGE_HEIGHT)).coerceIn(MIN_BRIGHTNESS, 1f)
    }

    /**
     * Stream volume step after dragging [dy] pixels. Slower than brightness (the whole height for
     * the whole range), and from silence the first [MUTED_DEAD_ZONE] of the height does nothing,
     * so a muted video does not start playing aloud by accident.
     */
    fun volume(start: Int, dy: Float, height: Int, max: Int): Int {
        if (height <= 0 || max <= 0) return start
        var travel = -dy
        if (start == 0 && travel > 0) {
            travel = (travel - height * MUTED_DEAD_ZONE).coerceAtLeast(0f)
        }
        return (start + travel / height * max).roundToInt().coerceIn(0, max)
    }

    /** Share of the height to swipe up from silence before the sound comes on. */
    const val MUTED_DEAD_ZONE = 0.15f

    /** `+0:15  1:23 / 45:00` */
    fun seekLabel(startMs: Long, targetMs: Long, durationMs: Long): String {
        val delta = targetMs - startMs
        val sign = if (delta < 0) "−" else "+"
        val total = if (durationMs > 0) " / " + formatTime(durationMs) else ""
        return sign + formatTime(abs(delta)) + "\n" + formatTime(targetMs) + total
    }

    const val MIN_BRIGHTNESS = 0.01f
    const val HOLD_SPEED = 2f
    val HOLD_SPEEDS = floatArrayOf(1.5f, 2f, 2.5f, 3f, 4f, 5f)

    fun normalizeHoldSpeed(speed: Float): Float =
        HOLD_SPEEDS.minByOrNull { abs(it - speed) } ?: HOLD_SPEED
}
