package com.morivia.tv.data

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit

/**
 * Settings → Tracking → Sources, kept for each profile on its own (tracking is personal):
 * where the Library opens, which service Continue Watching and resume positions come from,
 * where "More like this" comes from and where the viewer's scores are sent.
 * Also when each service was last synced.
 */
class TrackingSources(private val context: Context) {
    private var profileId: String? = null

    var library by mutableStateOf(MORIVIA)
        private set
    var progress by mutableStateOf(MORIVIA)
        private set
    var similar by mutableStateOf(TRAKT)
        private set
    var ratings by mutableStateOf(OFF)
        private set

    /** How many days of Trakt activity Continue Watching takes in when Trakt is its source; 0 for all. */
    var traktWindowDays by mutableIntStateOf(0)
        private set

    /** Whether title pages show Trakt's comments. */
    var traktComments by mutableStateOf(true)
        private set

    /** MDBList lists kept out of the Library and Manage Lists (the Watchlist is always shown). */
    var mdblistHidden by mutableStateOf<Set<String>>(emptySet())
        private set

    /** Changes whenever a service was synced, so "Last synced" is read again. */
    var syncedChanges by mutableIntStateOf(0)
        private set

    private fun prefs(id: String) = context.getSharedPreferences("morivia_sources_$id", Context.MODE_PRIVATE)

    /**
     * Loads [id]'s choices. [oldSimilar] is the earlier "More like this" setting, taken over once.
     * A profile that had Trakt before Sources existed keeps Continue Watching from Trakt, as it was.
     */
    fun loadFor(id: String, oldSimilar: String, traktConnected: Boolean, simklConnected: Boolean) {
        profileId = id
        val p = prefs(id)
        library = p.getString(KEY_LIBRARY, null)?.takeIf { it in SERVICES } ?: MORIVIA
        progress = p.getString(KEY_PROGRESS, null)?.takeIf { it in SERVICES } ?: if (traktConnected) TRAKT else MORIVIA
        similar = p.getString(KEY_SIMILAR, null)?.takeIf { it in SIMILAR } ?: when (oldSimilar) {
            ProfileSettings.SIMILAR_TMDB -> TMDB
            ProfileSettings.SIMILAR_SIMKL -> SIMKL
            else -> TRAKT
        }
        // Scores went to Simkl whenever it was connected before this choice existed.
        ratings = p.getString(KEY_RATINGS, null)?.takeIf { it in RATINGS } ?: if (simklConnected) SIMKL else OFF
        traktWindowDays = p.getInt(KEY_WINDOW, 0).takeIf { it in WINDOWS } ?: 0
        traktComments = p.getBoolean(KEY_COMMENTS, true)
        mdblistHidden = p.getStringSet(KEY_MDBLIST_HIDDEN, null)?.toSet().orEmpty()
        syncedChanges++
    }

    fun deleteFor(id: String) {
        prefs(id).edit { clear() }
    }

    fun changeLibrary(value: String) {
        library = value
        save(KEY_LIBRARY, value)
    }

    fun changeProgress(value: String) {
        progress = value
        save(KEY_PROGRESS, value)
    }

    fun changeSimilar(value: String) {
        similar = value
        save(KEY_SIMILAR, value)
    }

    fun changeRatings(value: String) {
        ratings = value
        save(KEY_RATINGS, value)
    }

    fun changeTraktWindow(days: Int) {
        traktWindowDays = days
        profileId?.let { prefs(it).edit { putInt(KEY_WINDOW, days) } }
    }

    fun changeTraktComments(on: Boolean) {
        traktComments = on
        profileId?.let { prefs(it).edit { putBoolean(KEY_COMMENTS, on) } }
    }

    /** Shows or hides one MDBList list in the Library and Manage Lists. */
    fun toggleMdblistList(id: String) {
        mdblistHidden = if (id in mdblistHidden) mdblistHidden - id else mdblistHidden + id
        profileId?.let { prefs(it).edit { putStringSet(KEY_MDBLIST_HIDDEN, mdblistHidden) } }
    }

    /** The oldest moment Continue Watching shows, or 0 when everything counts. */
    fun progressSince(now: Long = System.currentTimeMillis()): Long =
        if (progress == TRAKT && traktWindowDays > 0) now - traktWindowDays * 86_400_000L else 0L

    /** When [service] was last synced for this profile; 0 when never. */
    fun syncedAt(service: String): Long = profileId?.let { prefs(it).getLong("synced_$service", 0L) } ?: 0L

    fun markSynced(service: String) {
        profileId?.let { prefs(it).edit { putLong("synced_$service", System.currentTimeMillis()) } }
        syncedChanges++
    }

    /** Forgets when a disconnected service was synced. */
    fun forgetSynced(service: String) {
        profileId?.let { prefs(it).edit { remove("synced_$service") } }
        syncedChanges++
    }

    private fun save(key: String, value: String) {
        profileId?.let { prefs(it).edit { putString(key, value) } }
    }

    companion object {
        const val MORIVIA = "morivia"
        const val TRAKT = "trakt"
        const val SIMKL = "simkl"
        const val MDBLIST = "mdblist"
        const val TMDB = "tmdb"
        const val OFF = "off"

        /** Library Source and Watch Progress offer the same four. */
        val SERVICES = listOf(MORIVIA, TRAKT, SIMKL, MDBLIST)

        /** More Like This source. */
        val SIMILAR = listOf(TMDB, TRAKT, SIMKL)

        /** Where the viewer's scores are sent, besides Morivia itself. */
        val RATINGS = listOf(OFF, SIMKL, MDBLIST)

        private const val KEY_LIBRARY = "library"
        private const val KEY_PROGRESS = "progress"
        private const val KEY_SIMILAR = "similar"
        private const val KEY_RATINGS = "ratings"
        private const val KEY_WINDOW = "trakt_window_days"
        private const val KEY_COMMENTS = "trakt_comments"
        private const val KEY_MDBLIST_HIDDEN = "mdblist_hidden"

        /** Continue Watching Window: days of Trakt activity, 0 for all of it. */
        val WINDOWS = listOf(14, 30, 60, 90, 180, 365, 0)
    }
}

/** How much a profile has watched somewhere: films, series and episodes. */
data class WatchCounts(val movies: Int, val series: Int, val episodes: Int) {
    companion object {
        /**
         * Counts watched marks: "tt123" is a film (or a whole series), "tt123:1:2" an episode.
         * A series counts once however many of its episodes were seen.
         */
        fun of(watched: Collection<String>): WatchCounts {
            val episodes = watched.filter { it.count { c -> c == ':' } >= 2 }
            val series = episodes.mapTo(HashSet()) { it.substringBeforeLast(':').substringBeforeLast(':') }
            val movies = watched.count { ':' !in it && it !in series }
            return WatchCounts(movies, series.size, episodes.size)
        }
    }
}
