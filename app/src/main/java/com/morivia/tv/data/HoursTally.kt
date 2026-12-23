package com.morivia.tv.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * Hours watched for one profile (389): every film ("tt…") and episode ("tt…:season:episode") counted once, with its
 * length in minutes; a key whose length is not known yet waits (null) and does not count. The start is every film and
 * episode watched on each connected service and in Morivia, once per service; after that only what is played to its
 * end in Morivia is added. No service's own total is ever used. Pure bookkeeping here; [ImportRunner] reads and sends.
 */
class HoursTally {
    /** Key → minutes, or null while the length is unknown. */
    val minutes = HashMap<String, Int?>()
    /** Keys the account does not have as they are here yet. */
    val unsent = LinkedHashSet<String>()
    /** Services whose start is counted on this TV. */
    val counted = HashSet<String>()
    /** Services counted here whose marker the account does not have yet. */
    val markersUnsent = LinkedHashSet<String>()
    /** Library keys brought in here that the account's brought-in list does not have yet. */
    val importedUnsent = LinkedHashSet<String>()
    /** Titles of each service that did not fit in the Library (389). */
    val leftOut = HashMap<String, Int>()
    /** The account said the list is full: counting goes on here, nothing more is sent. */
    var full = false
    /** The one-time copies done (390), as their [onceKey]s: here, or on any TV of the account. */
    val once = HashSet<String>()
    /** For each service, when it was last disconnected (seconds; 390): a new connection after it copies once more. */
    val again = HashMap<String, Long>()

    /** The round a service is in: 0 until it is first disconnected. */
    fun round(service: String): Long = again[service] ?: 0L

    /**
     * Whether [step] was copied once for [service] in its round (390). The hours of round 0 count as copied with the
     * 389 marker too, so a profile counted then is not counted again.
     */
    fun copied(step: String, service: String): Boolean {
        val round = round(service)
        return onceKey(step, service, round) in once || (step == STEP_HOURS && round == 0L && service in counted)
    }

    fun totalMinutes(): Long = minutes.values.sumOf { (it ?: 0).toLong() }

    /** Whole hours. */
    fun hours(): Int = (totalMinutes() / 60).toInt()

    /** Keys still waiting for a length. */
    fun waiting(): List<String> = minutes.filterValues { it == null }.keys.toList()

    /**
     * What the account has: its keys come in, a length known there fills one unknown here, and what this TV knows that
     * the account does not (a key, or a length) waits to be sent. A length once known is never changed.
     */
    fun mergeServer(server: Map<String, Int?>) {
        server.forEach { (key, value) ->
            if (!valid(key)) return@forEach
            val here = minutes[key]
            when {
                key !in minutes -> { minutes[key] = value; unsent.remove(key) }
                here == null && value != null -> { minutes[key] = value; unsent.remove(key) }
                here != null && value == null -> unsent.add(key)
                else -> unsent.remove(key)
            }
        }
        minutes.keys.forEach { if (it !in server) unsent.add(it) }
    }

    /** One service's watched films and episodes, for its start: new keys come in, unknown lengths are filled. */
    fun addStart(found: Map<String, Int?>): Int {
        var changed = 0
        found.forEach { (key, value) ->
            if (!valid(key)) return@forEach
            if (key !in minutes) { minutes[key] = value?.takeIf(::usable); unsent.add(key); changed++ }
            else if (minutes[key] == null && value != null && usable(value)) { minutes[key] = value; unsent.add(key); changed++ }
        }
        return changed
    }

    /** A length found for a key that waits for one. */
    fun fill(key: String, value: Int): Boolean {
        if (key !in minutes || minutes[key] != null || !usable(value)) return false
        minutes[key] = value
        unsent.add(key)
        return true
    }

    /** Played to the end in Morivia: the key counts once, with the length the player had. */
    fun played(key: String, value: Int?): Boolean {
        if (!valid(key)) return false
        if (key in minutes) return value != null && fill(key, value)
        minutes[key] = value?.takeIf(::usable)
        unsent.add(key)
        return true
    }

    fun toJson(): String {
        val m = JSONObject()
        minutes.forEach { (k, v) -> m.put(k, v ?: JSONObject.NULL) }
        return JSONObject()
            .put("m", m)
            .put("u", JSONArray(unsent.toList()))
            .put("c", JSONArray(counted.toList()))
            .put("mu", JSONArray(markersUnsent.toList()))
            .put("iu", JSONArray(importedUnsent.toList()))
            .put("full", full)
            .put("lo", JSONObject(leftOut as Map<*, *>))
            .put("on", JSONArray(once.toList()))
            .put("ag", JSONObject(again as Map<*, *>))
            .toString()
    }

    companion object {
        const val TRAKT = "trakt"
        const val SIMKL = "simkl"
        const val MDBLIST = "mdblist"
        const val MORIVIA = "morivia"

        /** The account's mark that a service's start is fully there (kind 'imported'); '#' is in no title key. */
        fun marker(service: String) = "#done:$service"

        /** What is copied once from each service (390): its library titles, its positions and the start of its hours. */
        const val STEP_LIBRARY = "lib"
        const val STEP_POSITIONS = "pos"
        const val STEP_HOURS = "hours"

        /** The account's mark that [step] was copied once from [service] in its [round]: "#once:<step>:<service>:<round>". */
        fun onceKey(step: String, service: String, round: Long) = "#once:$step:$service:$round"

        /** The account's mark of a disconnect (390): "#again:<service>:<when, in seconds>". */
        fun againKey(service: String, at: Long) = "#again:$service:$at"

        /** The service and time (seconds) of an [againKey]; null for any other key. */
        fun againOf(key: String): Pair<String, Long>? {
            if (!key.startsWith("#again:")) return null
            val rest = key.removePrefix("#again:")
            val at = rest.substringAfterLast(':').toLongOrNull() ?: return null
            val service = rest.substringBeforeLast(':').takeIf { it.isNotBlank() } ?: return null
            return service to at
        }

        /** A service's name from its marker, or null for a library key. */
        fun markerService(key: String): String? = key.removePrefix("#done:").takeIf { key.startsWith("#done:") && it.isNotBlank() }

        /**
         * A title taken out of Continue Watching (389), kept on the account so another TV leaves the services' positions
         * of it out too: "#cw:<title id>:<when, in seconds>".
         */
        fun removedKey(titleId: String, at: Long) = "#cw:$titleId:${at / 1000}"

        /** The title and the time (ms) of a [removedKey]; null for any other key. */
        fun removedOf(key: String): Pair<String, Long>? {
            if (!key.startsWith("#cw:")) return null
            val rest = key.removePrefix("#cw:")
            val at = rest.substringAfterLast(':').toLongOrNull() ?: return null
            val title = rest.substringBeforeLast(':').takeIf { it.isNotBlank() } ?: return null
            return title to at * 1000
        }

        /** The account takes keys up to 80 characters. */
        fun valid(key: String) = key.isNotBlank() && key.length <= 80 && !key.startsWith("#")

        /** The account keeps lengths from 0 to 6000 minutes; 0 means none known. */
        fun usable(value: Int) = value in 1..6000

        /** A key's title: the film itself, or the series an episode belongs to; and whether it is an episode. */
        fun titleOf(key: String): Pair<String, Boolean> {
            val parts = key.split(':')
            if (parts.size >= 3 && parts[parts.size - 1].toIntOrNull() != null && parts[parts.size - 2].toIntOrNull() != null) {
                return parts.dropLast(2).joinToString(":") to true
            }
            return key to false
        }

        fun fromJson(text: String?): HoursTally {
            val t = HoursTally()
            if (text.isNullOrBlank()) return t
            runCatching {
                val o = JSONObject(text)
                o.optJSONObject("m")?.let { m -> m.keys().forEach { k -> t.minutes[k] = if (m.isNull(k)) null else m.optInt(k) } }
                fun list(name: String) = o.optJSONArray(name)?.let { a -> List(a.length()) { a.optString(it) } }.orEmpty()
                t.unsent += list("u")
                t.counted += list("c")
                t.markersUnsent += list("mu")
                t.importedUnsent += list("iu")
                t.full = o.optBoolean("full")
                o.optJSONObject("lo")?.let { lo -> lo.keys().forEach { k -> t.leftOut[k] = lo.optInt(k) } }
                t.once += list("on")
                o.optJSONObject("ag")?.let { ag -> ag.keys().forEach { k -> t.again[k] = ag.optLong(k) } }
            }
            return t
        }
    }
}
