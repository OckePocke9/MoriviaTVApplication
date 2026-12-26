package com.morivia.tv.data

import com.morivia.tv.data.OwnWrites.Hear
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** What is done about a change heard just after this TV wrote something itself (395). */
class OwnWritesTest {
    @Test
    fun `another device's change is fetched at once, also right after an own one`() {
        assertEquals(Hear.NOW, OwnWrites.hearing(elsewhere = true, own = false, inWindow = true))
        assertEquals(Hear.NOW, OwnWrites.hearing(elsewhere = false, own = false, inWindow = false))
    }

    @Test
    fun `this TV's own row coming back is left alone, however late`() {
        assertEquals(Hear.OWN, OwnWrites.hearing(elsewhere = false, own = true, inWindow = true))
        assertEquals(Hear.OWN, OwnWrites.hearing(elsewhere = false, own = true, inWindow = false))
    }

    @Test
    fun `what may be another device's is fetched when the moment has passed`() =
        assertEquals(Hear.AFTER, OwnWrites.hearing(elsewhere = false, own = false, inWindow = true))

    @Test
    fun `the moment ends four seconds after the last write`() {
        assertEquals(4_000L, OwnWrites.leftAt(1, 10_000L, 50_000L))
        assertEquals(1_000L, OwnWrites.leftAt(0, 10_000L, 13_000L))
        assertEquals(0L, OwnWrites.leftAt(0, 10_000L, 14_000L))
        assertEquals(0L, OwnWrites.leftAt(0, 0L, 1_000L))
    }

    @Test
    fun `a row is known by the time its writer gave it, and only then`() {
        val sent = JSONObject().put("kind", "settings").put("updated_at", 1798230000123L)
        val back = JSONObject().put("user_id", "u").put("kind", "settings").put("updated_at", 1798230000123L)
        assertEquals(OwnWrites.rowOf("account_data", sent), OwnWrites.rowOf("account_data", back))
        assert(OwnWrites.rowOf("account_data", sent) != OwnWrites.rowOf("account_data", JSONObject(back.toString()).put("updated_at", 1798230000124L)))
        assert(OwnWrites.rowOf("account_data", sent) != OwnWrites.rowOf("account_data", JSONObject(back.toString()).put("kind", "plugins")))
        assertNull(OwnWrites.rowOf("profiles", JSONObject().put("name", "One").put("updated_at", "2026-12-25T22:00:00+00:00")))
        assertNull(OwnWrites.rowOf("account_data", JSONObject()))
        assertNull(OwnWrites.rowOf("account_data", null))
    }
}
