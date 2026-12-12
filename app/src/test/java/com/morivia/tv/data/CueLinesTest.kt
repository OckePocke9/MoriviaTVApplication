package com.morivia.tv.data

import org.junit.Assert.assertEquals
import org.junit.Test

class CueLinesTest {
    @Test
    fun readsSubRipLines() {
        val file = "1\r\n00:00:01,000 --> 00:00:02,000\r\n<i>Hello</i>\r\nthere\r\n\r\n2\r\n00:00:05,500 --> 00:00:06,000\r\n{\\an8}Bye\r\n"
        assertEquals(listOf(1000L to "Hello there", 5500L to "Bye"), SubtitleSync.cueLines(file))
    }

    @Test
    fun readsAssLines() {
        val file = "Dialogue: 0,0:00:02.50,0:00:03.00,Default,,0,0,0,,{\\i1}One\\Ntwo, three"
        assertEquals(listOf(2500L to "One two, three"), SubtitleSync.cueLines(file))
    }
}
