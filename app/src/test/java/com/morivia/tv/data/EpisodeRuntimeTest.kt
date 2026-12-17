package com.morivia.tv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EpisodeRuntimeTest {
    @Test
    fun readsTheUsualForms() {
        assertEquals(45, minutesOf("45"))
        assertEquals(45, minutesOf("45 min"))
        assertEquals(65, minutesOf("1h 5m"))
        assertEquals(60, minutesOf("1h"))
        assertNull(minutesOf("0"))
        assertNull(minutesOf("unknown"))
    }
}
