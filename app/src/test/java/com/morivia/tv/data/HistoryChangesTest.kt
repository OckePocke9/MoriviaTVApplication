package com.morivia.tv.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Only the changes are read for watched marks and Continue Watching (383). */
class HistoryChangesTest {
    private fun watched(event: Long, op: String, id: String, client: String = "other", season: Int? = null, episode: Int? = null) =
        JSONObject().put("event_id", event).put("operation", op).put("origin_client_id", client).put("content_id", id)
            .put("season", season ?: JSONObject.NULL).put("episode", episode ?: JSONObject.NULL).put("watched_at", event * 10)

    private fun progress(event: Long, op: String, id: String, client: String = "other") =
        JSONObject().put("event_id", event).put("operation", op).put("origin_client_id", client).put("content_id", id)
            .put("video_id", id).put("season", JSONObject.NULL).put("episode", JSONObject.NULL).put("last_watched", event)

    @Test fun theNewestChangeOfAVideoCounts() {
        val c = AccountSync.historyChangesOf(
            listOf(watched(3, "delete", "tt1"), watched(1, "upsert", "tt1"), watched(2, "upsert", "tt2", season = 1, episode = 4)),
            listOf(progress(5, "upsert", "tt3"), progress(6, "delete", "tt3"), progress(7, "upsert", "tt4")),
            "me",
        )
        assertEquals(setOf("tt2:1:4"), c.marked.keys)
        assertEquals(setOf("tt1"), c.unmarked)
        assertEquals(listOf("tt4"), c.progress.map { it.optString("video_id") })
        assertEquals(setOf("tt3"), c.removed)
    }

    /** Before a whole read: what was un-marked elsewhere loses its mark here, unless marked again since or changed here (395). */
    @Test fun whatWasUnmarkedElsewhereGoesHereToo() {
        assertEquals(setOf("tt1"), AccountSync.unmarkedElsewhere(setOf("tt1", "tt2", "tt3"), setOf("tt2", "tt9")) { it == "tt3" })
        assertEquals(emptySet<String>(), AccountSync.unmarkedElsewhere(emptySet(), setOf("tt2")) { false })
    }

    @Test fun thisTvsOwnChangesAreLeftOut() {
        val c = AccountSync.historyChangesOf(listOf(watched(1, "upsert", "tt1", client = "me")), listOf(progress(2, "upsert", "tt2", client = "me")), "me")
        assertTrue(c.marked.isEmpty() && c.unmarked.isEmpty() && c.progress.isEmpty() && c.removed.isEmpty())
    }
}
