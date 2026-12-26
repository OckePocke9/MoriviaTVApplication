package com.morivia.tv.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * What was watched, marked or taken away in one profile and is not on the account yet (395): kept with its own time until
 * the account has it, so nothing made without network is lost and nothing gets a wrong time. Of two changes to the same
 * video the later one stands. The Library has its own waiting list ([HistoryStore]).
 */
class SyncWaiting {
    /** A video marked watched, or not watched. */
    data class Mark(
        val titleId: String, val type: String, val name: String, val season: Int?, val episode: Int?,
        val watched: Boolean, val at: Long,
    ) {
        val video: String get() = if (season != null && episode != null) "$titleId:$season:$episode" else titleId
    }

    /** How far a video was played; [key] is the account's name for it. */
    data class Place(
        val key: String, val videoId: String, val titleId: String, val type: String, val name: String,
        val season: Int?, val episode: Int?, val positionMs: Long, val durationMs: Long, val at: Long,
    )

    /** A position taken away. */
    data class Gone(val key: String, val at: Long)

    /** What goes to the account in one go. */
    data class Batch(val marks: List<Mark>, val gone: List<Gone>, val places: List<Place>) {
        val isEmpty: Boolean get() = marks.isEmpty() && gone.isEmpty() && places.isEmpty()
    }

    /** The newest change another device made to a video: when, and whether it took the mark or position away. */
    data class Theirs(val gone: Boolean, val at: Long)

    private val marks = LinkedHashMap<String, Mark>()
    private val places = LinkedHashMap<String, Place>()
    private val gone = LinkedHashMap<String, Gone>()

    /** Tried without success, or kept from before the app was opened: the account's own changes are looked at first. */
    private val old = HashSet<Any>()

    /** On the account already, and kept only so that a film being played is not written down again every few seconds. */
    private val sent = HashSet<Place>()

    val isEmpty: Boolean get() = marks.isEmpty() && places.isEmpty() && gone.isEmpty()

    /** Whether something was tried, now or before the app was opened, and is still not on the account. */
    val leftOver: Boolean get() = marks.values.any { it in old } || gone.values.any { it in old } || places.values.any { it in old }

    fun mark(new: Mark) {
        if ((marks[new.video]?.at ?: Long.MIN_VALUE) > new.at) return
        marks.remove(new.video)
        marks[new.video] = new
    }

    /** Notes a position; true when the video had none noted, so it has to be written down. */
    fun place(new: Place): Boolean {
        val takenAway = maxOf(gone[new.key]?.at ?: Long.MIN_VALUE, gone[new.videoId]?.at ?: Long.MIN_VALUE)
        if (takenAway > new.at || (places[new.key]?.at ?: Long.MIN_VALUE) > new.at) return false
        val first = new.key !in places || gone.containsKey(new.key) || gone.containsKey(new.videoId)
        gone.remove(new.key)
        gone.remove(new.videoId)
        places[new.key] = new
        return first
    }

    /** Positions taken away, by the account's name for them or by video. */
    fun takeAway(keys: Collection<String>, at: Long) = keys.forEach { key ->
        places.values.removeAll { (it.key == key || it.videoId == key) && it.at <= at }
        gone.remove(key)
        gone[key] = Gone(key, at)
    }

    /** What was just made here and never tried; positions only when asked for, as they go a little later. */
    fun fresh(withPlaces: Boolean) = Batch(
        marks.values.filter { it !in old },
        gone.values.filter { it !in old },
        if (withPlaces) places.values.filter { it !in old && it !in sent } else emptyList(),
    )

    /** Everything the account does not have. */
    fun all() = Batch(marks.values.toList(), gone.values.toList(), places.values.filter { it !in sent })

    /** The account has it, or will never take it. Something newer for the same video stays. */
    fun over(mark: Mark) { if (marks[mark.video] == mark) marks.remove(mark.video); old.remove(mark) }
    fun over(taken: Gone) { if (gone[taken.key] == taken) gone.remove(taken.key); old.remove(taken) }
    fun over(place: Place, keep: Boolean) {
        old.remove(place)
        if (places[place.key] != place) return
        if (keep) sent += place else places.remove(place.key)
    }

    /** What of [batch] is still here could not be sent now. */
    fun tried(batch: Batch) {
        batch.marks.filterTo(old) { marks[it.video] == it }
        batch.gone.filterTo(old) { gone[it.key] == it }
        batch.places.filterTo(old) { places[it.key] == it && it !in sent }
    }

    /** Lets go of positions the account has; true when there were any. */
    fun forgetSent(): Boolean {
        val had = places.values.removeAll { it in sent }
        sent.clear()
        return had
    }

    /** Takes the newest position this TV knows for each video: only its first one is written down here. */
    fun refresh(newest: (Place) -> Place?) {
        places.values.toList().forEach { place ->
            val now = newest(place) ?: return@forEach
            if (now.at <= place.at) return@forEach
            if (old.remove(place)) old += now
            places[place.key] = now
        }
    }

    /** Another device's later change to the same video stands, so this TV's older one is let go. By video. */
    fun yieldMarks(theirs: Map<String, Theirs>) {
        marks.values.removeAll { mine -> theirs[mine.video]?.let { it.at > mine.at } == true }
    }

    /** The same for positions, by the account's name for them. Of two positions the account itself keeps the newest. */
    fun yieldPlaces(theirs: Map<String, Theirs>) {
        places.values.removeAll { mine -> theirs[mine.key]?.let { it.gone && it.at > mine.at } == true }
        gone.values.removeAll { mine -> theirs[mine.key]?.let { !it.gone && it.at > mine.at } == true }
    }

    // What the account says about these is older than what waits here.
    fun markWaits(video: String): Boolean = video in marks
    fun placeWaits(videoId: String): Boolean = places.values.any { it.videoId == videoId && it !in sent }
    fun goneSince(key: String, videoId: String, at: Long): Boolean = listOfNotNull(gone[key], gone[videoId]).any { it.at >= at }

    fun toJson(): String = JSONObject()
        .put("marks", JSONArray(marks.values.map { m ->
            JSONObject().put("id", m.titleId).put("type", m.type).put("name", m.name).put("season", m.season).put("episode", m.episode)
                .put("watched", m.watched).put("at", m.at)
        }))
        .put("places", JSONArray(places.values.map { p ->
            JSONObject().put("key", p.key).put("video", p.videoId).put("id", p.titleId).put("type", p.type).put("name", p.name)
                .put("season", p.season).put("episode", p.episode).put("position", p.positionMs).put("duration", p.durationMs).put("at", p.at)
        }))
        .put("gone", JSONArray(gone.values.map { JSONObject().put("key", it.key).put("at", it.at) }))
        .toString()

    companion object {
        fun fromJson(text: String?): SyncWaiting {
            val waiting = SyncWaiting()
            val o = runCatching { JSONObject(text ?: return waiting) }.getOrElse { return waiting }
            fun rows(name: String) = o.optJSONArray(name)?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }.orEmpty()
            fun JSONObject.number(name: String): Int? = if (isNull(name)) null else optInt(name)
            rows("marks").forEach {
                waiting.mark(Mark(it.optString("id"), it.optString("type"), it.optString("name"), it.number("season"), it.number("episode"), it.optBoolean("watched"), it.optLong("at")))
            }
            rows("gone").forEach { waiting.takeAway(listOf(it.optString("key")), it.optLong("at")) }
            rows("places").forEach {
                waiting.place(
                    Place(
                        it.optString("key"), it.optString("video"), it.optString("id"), it.optString("type"), it.optString("name"),
                        it.number("season"), it.number("episode"), it.optLong("position"), it.optLong("duration"), it.optLong("at"),
                    ),
                )
            }
            waiting.tried(waiting.all())
            return waiting
        }

        /** The server's time of a change ("2026-12-24T16:19:16.856+00:00") in milliseconds, null when it is none. */
        fun changedAt(text: String): Long? = runCatching {
            val seconds = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", java.util.Locale.US)
            val fraction = Regex("\\.(\\d+)").find(text)?.groupValues?.get(1).orEmpty()
            seconds.parse(text.replaceFirst(Regex("\\.\\d+"), ""))!!.time + fraction.padEnd(3, '0').take(3).toLong()
        }.getOrNull()

        /** What an answer with this HTTP code means for what was sent: whether it can still be taken another time. */
        fun mayStillBeTaken(code: Int): Boolean = code !in 400..499 || code == 401 || code == 408 || code == 429

        /** Refused for what is in it, so one bad row may have held up the good ones sent with it. */
        fun badContent(code: Int): Boolean = code == 400 || code == 409 || code == 422
    }
}
