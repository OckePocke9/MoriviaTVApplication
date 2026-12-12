package com.morivia.tv.data

import org.junit.Assert.assertEquals
import org.junit.Test

class FrameRateTest {
    /** Frame times as a Matroska file stores them: rounded to whole milliseconds. */
    private fun times(rate: Double, count: Int = 72): LongArray =
        LongArray(count) { Math.round(it * 1000.0 / rate) * 1000 }

    @Test
    fun filmRatesAreToldApart() {
        assertEquals(23.976f, FrameRate.fromTimes(times(24000.0 / 1001)), 0.0001f)
        assertEquals(24f, FrameRate.fromTimes(times(24.0)), 0.0001f)
        assertEquals(25f, FrameRate.fromTimes(times(25.0)), 0.0001f)
        assertEquals(59.94f, FrameRate.fromTimes(times(60000.0 / 1001)), 0.0001f)
    }

    @Test
    fun aDroppedFrameDoesNotChangeTheAnswer() {
        val all = times(25.0, 80)
        assertEquals(25f, FrameRate.fromTimes(all.filterIndexed { i, _ -> i != 10 && i != 40 }.toLongArray()), 0.0001f)
    }

    @Test
    fun oddRatesGiveNothing() {
        assertEquals(0f, FrameRate.fromTimes(times(15.0)), 0.0001f)
    }

    private val current = PictureMode(1, 3840, 2160, 60f)
    private val tv = listOf(
        current,
        PictureMode(2, 3840, 2160, 23.976f),
        PictureMode(3, 3840, 2160, 24f),
        PictureMode(4, 3840, 2160, 50f),
        PictureMode(5, 3840, 2160, 59.94f),
        PictureMode(6, 1920, 1080, 23.976f),
    )

    @Test
    fun theTvGetsTheVideosOwnRate() {
        assertEquals(2, FrameRate.mode(tv, current, 23.976f, 0))
        assertEquals(3, FrameRate.mode(tv, current, 24f, 0))
        assertEquals(4, FrameRate.mode(tv, current, 25f, 0))
        assertEquals(5, FrameRate.mode(tv, current, 29.97f, 0))
        assertEquals(6, FrameRate.mode(tv, current, 23.976f, 800))
    }

    @Test
    fun aTvWithOnly24HzStillTakesA23976Film() {
        assertEquals(3, FrameRate.mode(tv.filter { it.id != 2 }, current, 23.976f, 0))
    }

    @Test
    fun nothingToMatchLeavesTheTvAlone() {
        assertEquals(0, FrameRate.mode(tv, current, 0f, 0))
        assertEquals(0, FrameRate.mode(listOf(current), current, 25f, 0))
    }
}
