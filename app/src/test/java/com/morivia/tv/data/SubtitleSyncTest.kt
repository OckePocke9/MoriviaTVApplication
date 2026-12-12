package com.morivia.tv.data

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleSyncTest {
    @Test
    fun readsSubRipVttAndAss() {
        val srt = "1\n00:00:01,500 --> 00:00:03,000\nHej\n\n2\n01:00:00,000 --> 01:00:02,250\nDå"
        assertEquals(listOf(1500L..3000L, 3_600_000L..3_602_250L), SubtitleSync.cueTimes(srt))
        assertEquals(listOf(62_000L..64_000L), SubtitleSync.cueTimes("WEBVTT\n\n01:02.000 --> 01:04.000 align:start\nx"))
        assertEquals(listOf(1_000L..2_500L), SubtitleSync.cueTimes("[Events]\nDialogue: 0,0:00:01.00,0:00:02.50,Default,,0,0,0,,Hi, there"))
    }

    /** Speech at random moments; the file's cues are the same moments but written 7.3 s early. */
    @Test
    fun findsTheShift() {
        val random = Random(5)
        var at = 8_000L
        val spoken = ArrayList<LongRange>()
        while (at < 600_000) {
            val length = random.nextLong(900, 3500)
            spoken.add(at..at + length)
            at += length + random.nextLong(300, 6000)
        }
        val cues = spoken.map { it.first - 7_300..it.last - 7_300 }.filter { it.first >= 0 }
        // A minute and a half of listening, with some noise.
        val reference = (1000L until 1900L).associateWith { step ->
            val time = step * SubtitleSync.STEP_MS
            val speaking = spoken.any { time in it }
            if (random.nextFloat() < 0.1f) (if (speaking) 0.2f else 0.7f) else if (speaking) 0.9f else 0.05f
        }
        val result = SubtitleSync.match(reference, cues)!!
        assertEquals(7_300L.toDouble(), result.delayMs.toDouble(), 200.0)
        assertTrue(result.certain)
    }

    @Test
    fun noiseIsNotCertain() {
        val random = Random(9)
        val cues = (0 until 200).map { it * 4_000L + random.nextLong(0, 1500)..it * 4_000L + 2_500 + random.nextLong(0, 1000) }
        val reference = (0L until 900L).associateWith { random.nextFloat() }
        assertTrue(SubtitleSync.match(reference, cues)?.certain != true)
    }
}
