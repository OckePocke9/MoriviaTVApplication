package com.morivia.tv.data

import kotlin.math.abs
import kotlin.math.roundToInt

/** One picture mode the TV offers. */
data class PictureMode(val id: Int, val width: Int, val height: Int, val rate: Float)

/** Matching the TV's refresh rate to the video, so that a 24 fps film is not shown unevenly on a 60 Hz picture. */
object FrameRate {
    private val COMMON = floatArrayOf(23.976f, 24f, 25f, 29.97f, 30f, 48f, 50f, 59.94f, 60f)

    /** The usual frame rate behind these frame times (microseconds, in order), or 0 when they show none. */
    fun fromTimes(times: LongArray): Float {
        if (times.size < 2) return 0f
        val steps = LongArray(times.size - 1) { times[it + 1] - times[it] }
        val middle = steps.sortedArray()[steps.size / 2]
        if (middle <= 0) return 0f
        // A dropped frame leaves a double step; such steps are left out of the average.
        val usual = steps.filter { it > middle * 3 / 4 && it < middle * 5 / 4 }
        val rate = (1_000_000.0 * usual.size / usual.sum()).toFloat()
        val near = COMMON.minByOrNull { abs(it - rate) } ?: return 0f
        return if (abs(near - rate) < near * 0.01f) near else 0f
    }

    /**
     * The id of the mode to ask for: the smallest picture size that holds [lines] (0 keeps the current size)
     * at a refresh rate that shows [rate] evenly (0 keeps the current rate). 0 means the TV's own choice.
     */
    fun mode(modes: List<PictureMode>, current: PictureMode, rate: Float, lines: Int): Int {
        if (rate <= 0f && lines <= 0) return 0
        val tall = if (lines > 0) modes.map { it.height }.filter { it >= lines }.minOrNull() else null
        val sameSize = modes.filter { if (tall != null) it.height == tall else it.width == current.width && it.height == current.height }
        if (rate <= 0f) return sameSize.minByOrNull { abs(it.rate - current.rate) }?.id ?: 0
        return sameSize
            .mapNotNull { mode ->
                val times = (mode.rate / rate).roundToInt()
                // Close enough takes in 24 Hz for a 23.976 fps film, and 60 Hz for 29.97 fps.
                val off = abs(mode.rate - rate * times)
                if (times >= 1 && off < 0.07f * times) Triple(mode.id, off / times, times) else null
            }
            // The closest rate first; among equals the lowest.
            .sortedWith(compareBy({ it.second }, { it.third }))
            .firstOrNull()?.first ?: 0
    }
}
