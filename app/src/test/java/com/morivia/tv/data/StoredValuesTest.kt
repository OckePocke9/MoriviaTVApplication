package com.morivia.tv.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Build 395: a stored value of another kind than expected never stops the app; it counts as not chosen. */
class StoredValuesTest {
    private val strange: Map<String, Any?> = mapOf(
        "yes" to true, "int" to 7, "long" to 5_000_000_000L, "float" to 2.9f, "nan" to Float.NaN,
        "text" to "12", "set" to setOf("a", "b"),
    )
    private val kept = MemoryPreferences(strange)
    private val read = StoredValues(kept)

    @Test fun whatFitsIsReadAsItIs() {
        assertEquals(true, read.getBoolean("yes", false))
        assertEquals(7, read.getInt("int", 0))
        assertEquals(5_000_000_000L, read.getLong("long", 0L))
        assertEquals(2.9f, read.getFloat("float", 0f))
        assertEquals("12", read.getString("text", null))
        assertEquals(setOf("a", "b"), read.getStringSet("set", null))
        assertEquals(4, read.getInt("missing", 4))
        assertNull(read.getString("missing", null))
    }

    @Test fun aNumberOfAnotherSizeIsTheNumberItIs() {
        assertEquals(2, read.getInt("float", 0))
        assertEquals(Int.MAX_VALUE, read.getInt("long", 0))
        assertEquals(7L, read.getLong("int", 0L))
        assertEquals(7f, read.getFloat("int", 0f))
    }

    @Test fun everyOtherKindIsNotChosen() {
        for (key in strange.keys - "yes") assertEquals(key, true, read.getBoolean(key, true))
        for (key in strange.keys - "text") assertEquals(key, "usual", read.getString(key, "usual"))
        for (key in strange.keys - "set") assertEquals(key, setOf("usual"), read.getStringSet(key, mutableSetOf("usual")))
        for (key in listOf("yes", "text", "set", "nan")) {
            assertEquals(key, 9, read.getInt(key, 9))
            assertEquals(key, 9L, read.getLong(key, 9L))
            assertEquals(key, 9f, read.getFloat(key, 9f))
        }
    }

    @Test fun readingChangesNothingThatIsKept() {
        everyOtherKindIsNotChosen()
        assertEquals(strange, kept.all)
    }

    @Test fun aRowsValueThatIsNotOfItsKindIsLeftOut() {
        val row = JSONObject(
            """{"a":{"t":"b","v":"perhaps"},"b":{"t":"i","v":"many"},"c":{"t":"i","v":null},"d":{"t":"f","v":[1]},
               "e":{"t":"s","v":null},"f":{"t":"s","v":{"x":1}},"g":{"t":"ss","v":"one"},"h":{"t":"ss"},
               "i":{"t":"new","v":1},"j":{"v":1},"k":5,"l":null,"m":"text","n":[]}""",
        )
        assertTrue(decodeValues(row) { true }.isEmpty())
        assertTrue(decodeValues(JSONObject()) { true }.isEmpty())
    }

    @Test fun aRowsNumberIsTakenAsTheKindItSays() {
        val row = JSONObject(
            """{"a":{"t":"i","v":12.0},"b":{"t":"i","v":"12"},"c":{"t":"l","v":"5000000000"},"d":{"t":"f","v":3},
               "e":{"t":"s","v":4},"f":{"t":"b","v":"true"},"g":{"t":"ss","v":["x",null,3,"y"]},"h":{"t":"i","v":9000000000}}""",
        )
        assertEquals(
            mapOf("a" to 12, "b" to 12, "c" to 5_000_000_000L, "d" to 3f, "e" to "4", "f" to true, "g" to setOf("x", "y"), "h" to Int.MAX_VALUE),
            decodeValues(row) { true },
        )
    }

    @Test fun whatThisAppWritesComesBackUnchanged() {
        val mine = mapOf("a" to true, "b" to -3, "c" to 5_000_000_000L, "d" to 1.5f, "e" to "", "f" to setOf("x"), "g" to emptySet<String>())
        assertEquals(mine, decodeValues(encodeValues(mine) { true }) { true })
    }

    @Test fun recentSearchesOfAnotherKindAreNone() {
        assertEquals(emptyMap<Int, String>(), searchesIn(JSONObject("""{"@f":{"t":"i","v":2},"search_history":{"t":"s","v":null}}""")))
    }
}
