package com.morivia.tv.data

import android.content.SharedPreferences
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The marks every synced document has (395), with each of the four syncs' own names. */
class SyncMarksTest {
    private var clock = 0L
    private val one = JSONObject("""{"a":{"t":"b","v":true},"b":{"t":"ss","v":[1,"x"]}}""")
    private val two = JSONObject("""{"a":{"t":"b","v":false},"b":{"t":"ss","v":[1,"x"]}}""")

    /** The first profile's kinds, the settings of profiles 2–6, their own lists, and the service choices. */
    private val names = listOf(
        Triple("data_changed_", "data_seen_", "settings"),
        Triple("own_settings_changed_", "own_settings_seen_", "p2"),
        Triple("own_data_changed_", "own_data_seen_", "collections_p2"),
        Triple("choices_changed_", "choices_seen_", "p2"),
    )

    private fun each(check: (SyncMarks, String, SharedPreferences) -> Unit) = names.forEach { (changed, seen, document) ->
        val kept = MemoryPreferences()
        check(SyncMarks(kept, changed, seen) { clock }, document, kept)
    }

    private fun SyncMarks.step(document: String, theirAt: Long, localEmpty: Boolean = false, theirsHold: Boolean = true) =
        sharedStep(true, theirAt, seenAt(document), changedAt(document), localEmpty, theirsHold)

    /** What Sign out asks before it lets the account's things go (395). */
    @Test
    fun whatTheAccountDoesNotHaveIsToldUntilItHasIt() = each { marks, document, _ ->
        clock = 5_000L
        assertFalse(marks.unsent())
        marks.taken(document, 4_000L)
        assertFalse(marks.unsent())
        marks.changed(document)
        assertTrue(marks.unsent())
        // Sent, and the call was given up: still not there as far as this TV knows.
        marks.sending(document, one, marks.changedAt(document))
        assertTrue(marks.unsent())
        marks.sent(document, 6_000L)
        assertFalse(marks.unsent())
        // Changed again while the next copy was on its way.
        marks.changed(document)
        marks.sending(document, two, marks.changedAt(document))
        marks.changed(document)
        marks.sent(document, 7_000L)
        assertTrue(marks.unsent())
        marks.forget(document)
        assertFalse(marks.unsent())
    }

    /** One kind of document never answers for another: they are kept in the same file. */
    @Test
    fun theFourKindsOfDocumentAreAskedApart() {
        val kept = MemoryPreferences()
        val all = names.map { (changed, seen, _) -> SyncMarks(kept, changed, seen) { 5_000L } }
        all[2].changed("collections_p2")
        assertEquals(listOf(false, false, true, false), all.map { it.unsent() })
    }

    @Test
    fun aChangeOnATvWhoseClockIsBehindStillGoesUp() = each { marks, document, _ ->
        marks.taken(document, 10_000L)
        clock = 4_000L
        marks.changed(document)
        assertEquals(10_001L, marks.changedAt(document))
        assertEquals(SharedStep.Send, marks.step(document, theirAt = 10_000L))
    }

    @Test
    fun aChangeWhileTheDocumentIsOnItsWayGoesUpNext() = each { marks, document, _ ->
        marks.taken(document, 10_000L)
        for (behind in listOf(true, false)) {
            clock = if (behind) 4_000L else 50_000L
            marks.changed(document)
            marks.sending(document, one, marks.changedAt(document))
            marks.changed(document)
            val at = marks.seenAt(document) + 5_000L
            marks.sent(document, at)
            assertEquals(at, marks.seenAt(document))
            assertTrue(marks.changedAt(document) > at)
            assertEquals(SharedStep.Send, marks.step(document, theirAt = at))
            val again = marks.changedAt(document)
            marks.sending(document, two, again)
            marks.sent(document, again + 1)
            assertEquals(SharedStep.Nothing, marks.step(document, theirAt = again + 1))
        }
    }

    @Test
    fun aSentCopyWithoutAnAnswerIsNotAnotherDevicesChange() = each { marks, document, _ ->
        marks.taken(document, 10_000L)
        clock = 11_000L
        marks.changed(document)
        marks.sending(document, one, marks.changedAt(document))
        // The call is given up because of another change; the account, a minute ahead, had kept it all the same.
        clock = 12_000L
        marks.changed(document)
        marks.found(document, JSONObject("""{"b":{"v":[1,"x"],"t":"ss"},"a":{"v":true,"t":"b"}}"""), 71_000L)
        assertEquals(71_000L, marks.seenAt(document))
        assertEquals(SharedStep.Send, marks.step(document, theirAt = 71_000L))
    }

    @Test
    fun aCopyFromAnotherDeviceIsStillTaken() = each { marks, document, _ ->
        marks.taken(document, 10_000L)
        clock = 11_000L
        marks.changed(document)
        marks.sending(document, one, marks.changedAt(document))
        marks.found(document, two, 71_000L)
        assertEquals(10_000L, marks.seenAt(document))
        assertEquals(SharedStep.Take, marks.step(document, theirAt = 71_000L))
    }

    @Test
    fun anAnswerThatComesAfterSigningOutAgreesOnNothing() = each { marks, document, kept ->
        clock = 11_000L
        marks.changed(document)
        marks.sending(document, one, marks.changedAt(document))
        marks.forgetAll()
        marks.sent(document, 71_000L)
        assertEquals(emptyMap<String, Any?>(), kept.all)
    }

    @Test
    fun aDocumentSentWithoutAnotherChangeIsAgreed() = each { marks, document, _ ->
        clock = 90_000L
        marks.changed(document)
        marks.sending(document, one, marks.changedAt(document))
        marks.sent(document, 30_000L)
        assertEquals(30_000L, marks.changedAt(document))
        assertEquals(SharedStep.Nothing, marks.step(document, theirAt = 30_000L))
        assertEquals(SharedStep.Take, marks.step(document, theirAt = 30_001L))
    }

    @Test
    fun theTimeTheTvSetsIsLaterThanTheRowItReplaces() = each { marks, _, _ ->
        clock = 4_000L
        assertEquals(10_001L, marks.sendTime(readAt = 0L, theirAt = 10_000L))
        assertEquals(10_001L, marks.sendTime(readAt = 9_000L, theirAt = 10_000L))
        assertEquals(12_000L, marks.sendTime(readAt = 12_000L, theirAt = 10_000L))
        assertEquals(4_000L, marks.sendTime(readAt = 0L, theirAt = 0L))
    }

    @Test
    fun aTvThatJustSignedInTakesTheAccountsCopyWhateverItsClock() = each { marks, document, _ ->
        marks.taken(document, 10_000L)
        marks.forgetAll()
        clock = 99_000L
        marks.changed(document)
        assertEquals(SharedStep.Take, marks.step(document, theirAt = 10_000L))
    }

    @Test
    fun aLostFileComesBackFromTheAccount() = each { marks, document, _ ->
        marks.taken(document, 10_000L)
        assertEquals(SharedStep.Take, marks.step(document, theirAt = 10_000L, localEmpty = true))
        // Nothing to get back: nothing is done, again and again.
        assertEquals(SharedStep.Nothing, marks.step(document, theirAt = 10_000L, localEmpty = true, theirsHold = false))
    }

    @Test
    fun aFileTheViewerEmptiedGoesUpEmpty() = each { marks, document, _ ->
        marks.taken(document, 10_000L)
        clock = 11_000L
        marks.changed(document)
        assertEquals(SharedStep.Send, marks.step(document, theirAt = 10_000L, localEmpty = true))
    }

    @Test
    fun onlyThisSyncsOwnMarksAreForgotten() = each { marks, document, kept ->
        kept.edit().putLong("another_mark", 7L).apply()
        marks.taken(document, 10_000L)
        marks.taken("other", 20_000L)
        marks.forget(document)
        assertEquals(0L, marks.seenAt(document))
        assertEquals(20_000L, marks.seenAt("other"))
        marks.forgetAll()
        assertEquals(mapOf("another_mark" to 7L), kept.all)
    }
}

/** A preferences file kept in memory, for tests. */
internal class MemoryPreferences(start: Map<String, Any?> = emptyMap()) : SharedPreferences {
    private val values = LinkedHashMap<String, Any?>(start)

    override fun getAll(): MutableMap<String, *> = LinkedHashMap(values)
    override fun contains(key: String?) = key in values

    // As on Android: a value of another kind is a ClassCastException.
    override fun getString(key: String?, defValue: String?) = values[key]?.let { it as String } ?: defValue
    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String?, defValues: MutableSet<String>?) = values[key]?.let { it as MutableSet<String> } ?: defValues
    override fun getInt(key: String?, defValue: Int) = values[key]?.let { it as Int } ?: defValue
    override fun getLong(key: String?, defValue: Long) = values[key]?.let { it as Long } ?: defValue
    override fun getFloat(key: String?, defValue: Float) = values[key]?.let { it as Float } ?: defValue
    override fun getBoolean(key: String?, defValue: Boolean) = values[key]?.let { it as Boolean } ?: defValue

    override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        private val puts = LinkedHashMap<String, Any?>()
        private val gone = HashSet<String>()
        private var empty = false
        private fun put(key: String?, value: Any?) = apply { puts[key!!] = value }
        override fun putString(key: String?, value: String?) = put(key, value)
        override fun putStringSet(key: String?, values: MutableSet<String>?) = put(key, values)
        override fun putInt(key: String?, value: Int) = put(key, value)
        override fun putLong(key: String?, value: Long) = put(key, value)
        override fun putFloat(key: String?, value: Float) = put(key, value)
        override fun putBoolean(key: String?, value: Boolean) = put(key, value)
        override fun remove(key: String?) = apply { gone += key!! }
        override fun clear() = apply { empty = true }
        override fun commit(): Boolean {
            if (empty) values.clear()
            gone.forEach { values.remove(it) }
            puts.forEach { (key, value) -> if (value == null) values.remove(key) else values[key] = value }
            return true
        }
        override fun apply() { commit() }
    }
}
