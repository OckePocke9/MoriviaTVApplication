package com.morivia.tv.data

import com.morivia.tv.data.ProfileChoices.Group
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Build 395: the service choices of a profile on the account, and nothing else from their files. */
class ProfileChoicesTest {
    private val secrets = mapOf(
        "key" to "k", "user" to "u", "name" to "n", "token" to "t", "refresh" to "r", "until" to 5L, "client" to "c", "secret" to "s",
        "torbox_token" to "t", "torbox_name" to "n", "realdebrid_refresh" to "r", "synced_trakt" to 7L, "added_later" to "x",
    )

    @Test fun aFileFullOfTokensGivesADocumentWithoutThem() {
        val document = ProfileChoices.document(Group.entries.associateWith { secrets })
        assertTrue(ProfileChoices.nothingChosen(document))
        Group.entries.forEach { assertEquals(0, document.getJSONObject(it.key).length()) }
    }

    @Test fun onlyTheListedNamesGoUp() {
        val document = ProfileChoices.document(
            mapOf(
                Group.TRACKING to secrets + mapOf("library" to "trakt", "trakt_window_days" to 30, "trakt_comments" to false, "mdblist_hidden" to setOf("b", "a")),
                Group.DEBRID to secrets + mapOf("resolve" to false, "prepare" to 2),
            ),
        )
        assertEquals(setOf("library", "trakt_window_days", "trakt_comments", "mdblist_hidden"), document.getJSONObject("tracking").keys().asSequence().toSet())
        assertEquals(setOf("resolve", "prepare"), document.getJSONObject("debrid").keys().asSequence().toSet())
        // A group whose file belongs to the first profile is not there at all.
        assertFalse(document.has("tmdb") || document.has("mdblist"))
        // The account refuses names like these; none of ours is one.
        val names = Group.entries.flatMap { listOf(it.key) + it.kinds.keys }
        assertTrue(names.none { name -> listOf("token", "secret", "refresh", "password", "api_key", "client").any { it in name } })
    }

    @Test fun whatWentUpComesBackTheSame() {
        val values = mapOf("language" to "sv", "off" to setOf("Artwork", "Credits"), "enriching" to false)
        val document = JSONObject(ProfileChoices.document(mapOf(Group.TMDB to values)).toString())
        assertEquals(values, ProfileChoices.decode(Group.TMDB, document))
        assertNull(ProfileChoices.decode(Group.DEBRID, document))
    }

    @Test fun aValueOfAnotherKindOrAnUnknownNameIsNotTaken() {
        val document = JSONObject(
            """{"debrid":{"resolve":{"t":"s","v":"yes"},"prepare":{"t":"i","v":3},"torbox_token":{"t":"s","v":"x"}},"tracking":{"library":{"t":"b","v":true}}}""",
        )
        assertEquals(mapOf("prepare" to 3), ProfileChoices.decode(Group.DEBRID, document))
        assertEquals(emptyMap<String, Any>(), ProfileChoices.decode(Group.TRACKING, document))
        assertEquals(0, ProfileChoices.encode(Group.DEBRID, mapOf("resolve" to "yes")).length())
    }

    @Test fun aChoiceNotInTheDocumentGoesBackAndTheRestOfTheFileStays() {
        val editor = FakeEditor(secrets + mapOf("ratings_on" to false, "sites_order" to "imdb,tmdb"))
        ProfileChoices.write(editor, Group.MDBLIST, mapOf("ratings_home" to true))
        assertEquals(secrets + mapOf("ratings_home" to true), editor.values)
    }

    private class FakeEditor(start: Map<String, Any?>) : android.content.SharedPreferences.Editor {
        val values = HashMap(start)
        override fun putString(key: String, value: String?) = apply { values[key] = value }
        override fun putStringSet(key: String, value: MutableSet<String>?) = apply { values[key] = value }
        override fun putInt(key: String, value: Int) = apply { values[key] = value }
        override fun putLong(key: String, value: Long) = apply { values[key] = value }
        override fun putFloat(key: String, value: Float) = apply { values[key] = value }
        override fun putBoolean(key: String, value: Boolean) = apply { values[key] = value }
        override fun remove(key: String) = apply { values.remove(key) }
        override fun clear() = apply { values.clear() }
        override fun commit() = true
        override fun apply() = Unit
    }
}
