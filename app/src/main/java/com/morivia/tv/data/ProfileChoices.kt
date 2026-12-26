package com.morivia.tv.data

import android.content.SharedPreferences
import org.json.JSONObject

/**
 * The choices a profile makes about its services (395): where Library and Continue Watching come from, what is taken
 * from TMDB, which rating sites show and how debrid services are used. They stand in the same files as sign-ins and
 * keys, so only the names listed here ever leave the TV, each with the kind of value it has. Everything else in those
 * files (keys, tokens, names, sync times, anything added later) stays where it is.
 */
object ProfileChoices {
    /** One file's choices: its name on the account, the file on this TV, and the kind of each value ([encodeValues]). */
    enum class Group(val key: String, val file: String, val kinds: Map<String, String>) {
        TRACKING(
            "tracking", "morivia_sources_",
            mapOf(
                "library" to "s", "progress" to "s", "similar" to "s", "ratings" to "s", "trakt_window_days" to "i",
                "trakt_comments" to "b", "mdblist_hidden" to "ss",
            ),
        ),
        TMDB("tmdb", "morivia_tmdb_", mapOf("language" to "s", "off" to "ss", "enriching" to "b")),
        MDBLIST(
            "mdblist", "morivia_mdblist_",
            mapOf("ratings_on" to "b", "ratings_home" to "b", "sites_off" to "ss", "sites_order" to "s"),
        ),
        DEBRID("debrid", "morivia_debrid_", mapOf("resolve" to "b", "prepare" to "i")),
    }

    /** The choices among a file's [values], in the account's form. */
    fun encode(group: Group, values: Map<String, Any?>): JSONObject {
        val typed = encodeValues(values) { it in group.kinds }
        group.kinds.forEach { (key, kind) -> if (typed.has(key) && typed.getJSONObject(key).optString("t") != kind) typed.remove(key) }
        return typed
    }

    /** The profile's document: every group in [files], also one without any choice made (all of it is as it starts). */
    fun document(files: Map<Group, Map<String, Any?>>): JSONObject {
        val out = JSONObject()
        for (group in Group.entries) files[group]?.let { out.put(group.key, encode(group, it)) }
        return out
    }

    /** Whether no choice was ever made in [document]: then there is nothing to send. */
    fun nothingChosen(document: JSONObject): Boolean = Group.entries.all { (document.optJSONObject(it.key)?.length() ?: 0) == 0 }

    /** [group]'s choices in the account's [document]; null when it does not have the group, which is then left alone. */
    fun decode(group: Group, document: JSONObject): Map<String, Any>? {
        val theirs = document.optJSONObject(group.key) ?: return null
        return decodeValues(theirs) { key -> theirs.optJSONObject(key)?.optString("t") == group.kinds[key] }
    }

    /** Puts [values] in place of the group's choices; one that is not among them is as it starts. Nothing else is touched. */
    fun write(editor: SharedPreferences.Editor, group: Group, values: Map<String, Any?>) {
        for (key in group.kinds.keys) {
            @Suppress("UNCHECKED_CAST")
            when (val value = values[key]) {
                is Boolean -> editor.putBoolean(key, value)
                is Int -> editor.putInt(key, value)
                is String -> editor.putString(key, value)
                is Set<*> -> editor.putStringSet(key, value as Set<String>)
                else -> editor.remove(key)
            }
        }
    }
}
