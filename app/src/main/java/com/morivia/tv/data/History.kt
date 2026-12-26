package com.morivia.tv.data

import com.morivia.tv.AppGraph
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** One video that is partly watched, or the next episode waiting to be watched. */
data class WatchEntry(
    val videoId: String,
    val title: MetaPreview,
    val season: Int?,
    val episode: Int?,
    val videoTitle: String?,
    /** The episode's release date as yyyy-MM-dd, when known. */
    val released: String?,
    val positionMs: Long,
    val durationMs: Long,
    val updatedAt: Long,
) {
    val isNextUp: Boolean get() = positionMs == 0L && durationMs == 0L
    val fraction: Float get() = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
    val unreleased: Boolean get() = released != null && released > today()

    private fun today(): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
}

data class SavedTitle(val title: MetaPreview, val addedAt: Long)

/** One change to the account's library: [saved] is the title, or null when it was taken out. */
data class LibraryChange(val eventId: Long, val id: String, val type: String, val saved: SavedTitle?)

/** Library changes made on this TV that the account does not have yet. */
data class PendingLibrary(val profileId: String?, val saved: List<SavedTitle>, val removed: List<Pair<String, String>>, val revision: Long)

fun MetaDetail.toPreview() = MetaPreview(
    id = id, type = type, name = name, poster = poster, background = background, logo = logo,
    description = description, releaseInfo = releaseInfo, imdbRating = imdbRating, genres = genres,
)

/** One profile's library, watched marks and watch progress, kept on this device. */
class HistoryStore(private val context: Context) {
    /** Hears what the viewer changes on this TV; imports from services are not reported. */
    var sync: AccountSync? = null

    /** The profile's rules for Next Up. */
    var fromFurthest: () -> Boolean = { false }
    var showUnaired: () -> Boolean = { false }

    /** Told when a film or episode is played to its end here (key, minutes); a mark set by hand is not (389). */
    var onPlayedToEnd: (String, Int?) -> Unit = { _, _ -> }

    /** Continue Watching leaves out what was last played before this moment; 0 keeps everything. */
    var progressSince: () -> Long = { 0L }

    private var profileId: String? = null

    var library by mutableStateOf<List<SavedTitle>>(emptyList())
        private set
    private var progress by mutableStateOf<Map<String, WatchEntry>>(emptyMap())
    private var watched by mutableStateOf<Set<String>>(emptySet())
    /**
     * Morivia's own watch history: what was watched or marked in Morivia, here or on the account's
     * other devices, without what was only copied from Trakt, Simkl, MDBList or a media server.
     */
    private var own by mutableStateOf<Set<String>>(emptySet())

    /** How many titles have watch progress kept, and how many videos are marked watched in Morivia (what syncs). */
    val progressCount: Int get() = progress.size
    val watchedCount: Int get() = own.size
    private var ratings by mutableStateOf<Map<String, Int>>(emptyMap())
    /** Titles taken out of Continue Watching, with when: older progress from a service stays out. */
    private var dismissed = emptyMap<String, Long>()

    /** The viewer's own score for a title, 1 to 10. */
    fun rating(titleId: String): Int? = ratings[titleId]

    fun setRating(titleId: String, stars: Int?) {
        ratings = if (stars == null) ratings - titleId else ratings + (titleId to stars)
        val id = profileId ?: return
        val stored = JSONObject()
        ratings.forEach { (title, value) -> stored.put(title, value) }
        prefs(id).edit { putString(KEY_RATINGS, stored.toString()) }
    }

    private fun prefs(id: String) = context.getSharedPreferences("morivia_history_$id", Context.MODE_PRIVATE)

    fun loadFor(id: String) {
        // A Library still being written is finished first, so what is read is the newest.
        runCatching { librarySaver.submit {}.get() }
        profileId = id
        val p = prefs(id)
        library = readArray(p.getString(KEY_LIBRARY, null)) { o -> readTitle(o.getJSONObject("title"))?.let { SavedTitle(it, o.optLong("added")) } }
        progress = readArray(p.getString(KEY_PROGRESS, null), ::readEntry).associateBy { it.videoId }
        // Watched marks can run to tens of thousands with a big tracking library, so they live in files of their
        // own, not in the preferences that are read and written whole. Older versions kept them there.
        if (p.contains(KEY_WATCHED) || p.contains(KEY_OWN)) {
            watched = p.getStringSet(KEY_WATCHED, emptySet()).orEmpty().toSet()
            own = p.getStringSet(KEY_OWN, null)?.toSet() ?: emptySet()
            writeMarks(id, watched, own)
            p.edit { remove(KEY_WATCHED).remove(KEY_OWN) }
        } else {
            watched = readMarks(markFile(id, KEY_WATCHED))
            // Before Morivia kept its own history apart, marks could not be told apart: the account
            // sync fills in what was watched in Morivia.
            own = readMarks(markFile(id, KEY_OWN))
        }
        completed = p.getStringSet(KEY_COMPLETED, emptySet()).orEmpty().toSet()
        ratings = runCatching {
            val stored = JSONObject(p.getString(KEY_RATINGS, null) ?: "{}")
            stored.keys().asSequence().associateWith { stored.optInt(it) }
        }.getOrDefault(emptyMap())
        dismissed = runCatching {
            val stored = JSONObject(p.getString(KEY_DISMISSED, null) ?: "{}")
            stored.keys().asSequence().associateWith { stored.optLong(it) }
        }.getOrDefault(emptyMap())
        loadLibrarySync(p)
        broughtIn = importPrefs(id).getStringSet(KEY_BROUGHT_IN, emptySet()).orEmpty().toSet()
    }

    fun deleteFor(id: String) {
        // A Library still being written would come back after the clear.
        runCatching { librarySaver.submit {}.get() }
        prefs(id).edit { clear() }
        importPrefs(id).edit { clear() }
        markWriter.execute {
            markFile(id, KEY_WATCHED).delete()
            markFile(id, KEY_OWN).delete()
        }
        if (id == profileId) {
            library = emptyList()
            progress = emptyMap()
            watched = emptySet()
            own = emptySet()
            ratings = emptyMap()
            dismissed = emptyMap()
            pendingUpserts = emptySet()
            pendingDeletes = emptyMap()
            libraryCursor = 0L
            libraryJoined = false
            broughtIn = emptySet()
        }
    }

    // ---- Library ----

    private val libraryIds = androidx.compose.runtime.derivedStateOf { library.mapTo(HashSet()) { it.title.id } }

    fun inLibrary(id: String): Boolean = id in libraryIds.value

    fun toggleLibrary(title: MetaPreview) {
        val saved = !inLibrary(title.id)
        if (saved) {
            val key = syncKey(title.type, title.id)
            library = listOf(SavedTitle(title, System.currentTimeMillis())) + library
            pendingUpserts = pendingUpserts + key
            pendingDeletes = pendingDeletes - key
        } else {
            val removed = library.filter { it.title.id == title.id }
            library = library.filterNot { it.title.id == title.id }
            removed.forEach { r ->
                val key = syncKey(r.title.type, r.title.id)
                pendingUpserts = pendingUpserts - key
                pendingDeletes = pendingDeletes + (key to (r.title.id to r.title.type))
            }
        }
        libraryRevision++
        saveLibrary()
        saveLibrarySync()
        sync?.pushLibrary()
    }

    // ---- Library sync with the account ----
    //
    // The account's library is the one that counts. A change made on this TV waits until the
    // account has it, and until then the account's copy of that title does not overwrite it.
    // Everything else follows the account, removals included.

    /** Titles saved on this TV that the account does not have yet, as "type:id". */
    private var pendingUpserts = emptySet<String>()
    /** Titles taken out on this TV that the account may still have: "type:id" to id and type. */
    private var pendingDeletes = emptyMap<String, Pair<String, String>>()
    /** The newest account change this TV has applied. */
    private var libraryCursor = 0L
    /** Whether this TV has taken the account's whole library once. */
    private var libraryJoined = false
    /** Counts changes made here, so a send that raced a newer change does not clear it. */
    private var libraryRevision = 0L

    val libraryJoinedAccount: Boolean get() = libraryJoined
    val libraryCursorId: Long get() = libraryCursor
    val loadedProfile: String? get() = profileId

    /** What is waiting to be sent. */
    fun pendingLibrary(): PendingLibrary {
        val byKey = library.associateBy { syncKey(it.title.type, it.title.id) }
        return PendingLibrary(profileId, pendingUpserts.mapNotNull { byKey[it] }, pendingDeletes.values.toList(), libraryRevision)
    }

    /** Titles, positions and watched marks brought from use without an account: kept here and waiting to be sent. */
    fun adoptGuest(plan: GuestCarry.Plan) {
        if (plan.library.isNotEmpty()) {
            val keys = plan.library.map { syncKey(it.title.type, it.title.id) }
            library = (library + plan.library).distinctBy { syncKey(it.title.type, it.title.id) }.sortedByDescending { it.addedAt }
            pendingUpserts = pendingUpserts + keys
            libraryRevision++
            saveLibrary()
            saveLibrarySync()
        }
        if (plan.progress.isNotEmpty()) {
            progress = progress + plan.progress.associateBy { it.videoId }
            saveProgress()
        }
        if (plan.watched.isNotEmpty()) {
            watched = watched + plan.watched
            own = own + plan.watched
            saveWatched()
        }
    }

    // ---- Titles brought in from the services (389) ----

    /** Library keys ("type:id") brought in once, or known from the account: never brought in again by themselves. */
    private var broughtIn = emptySet<String>()

    private fun importPrefs(id: String) = context.getSharedPreferences("morivia_import_$id", Context.MODE_PRIVATE)

    fun broughtInKeys(): Set<String> = broughtIn

    /** How many more titles the account takes for this profile: removals not sent yet still count there. */
    fun libraryRoom(): Int = LibraryImport.LIMIT - library.size - pendingDeletes.size

    /** The keys in the Library now ("type:id"). */
    fun libraryKeys(): Set<String> = library.mapTo(HashSet()) { syncKey(it.title.type, it.title.id) }

    /** Keys to keep as brought in (from the account, or from another TV): they never come in by themselves. */
    fun noteBroughtIn(forProfile: String?, keys: Collection<String>) {
        if (forProfile == null || forProfile != profileId) return
        val fresh = keys.filter { it.isNotBlank() && it !in broughtIn }
        if (fresh.isEmpty()) return
        broughtIn = broughtIn + fresh
        val keep = broughtIn; librarySaver.execute { importPrefs(forProfile).edit { putStringSet(KEY_BROUGHT_IN, keep) } }
    }

    /**
     * Titles from the services (389), as one change: one list change, one save, one send to the account, as for what a
     * guest brought along. What the Library has, or had brought in before, is left out; nothing is removed. Returns the
     * keys that came in.
     */
    suspend fun addImported(forProfile: String?, titles: List<SavedTitle>): List<String> {
        if (forProfile == null || forProfile != profileId || titles.isEmpty()) return emptyList()
        // The lists are worked out off the main thread (thousands of titles); only the swap happens here. Should the
        // Library change meanwhile, it is worked out again from the new one.
        while (true) {
            val base = library
            val known = broughtIn
            val (fresh, merged) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                val have = base.mapTo(HashSet()) { syncKey(it.title.type, it.title.id) }
                val fresh = titles.filter { val k = syncKey(it.title.type, it.title.id); k !in have && k !in known }
                    .distinctBy { syncKey(it.title.type, it.title.id) }
                fresh to (base + fresh).sortedByDescending { it.addedAt }
            }
            if (forProfile != profileId) return emptyList()
            if (library !== base || broughtIn !== known) continue
            if (fresh.isEmpty()) return emptyList()
            val keys = fresh.map { syncKey(it.title.type, it.title.id) }
            library = merged
            pendingUpserts = pendingUpserts + keys
            pendingDeletes = pendingDeletes - keys.toSet()
            libraryRevision++
            broughtIn = broughtIn + keys
            val keep = broughtIn; librarySaver.execute { importPrefs(forProfile).edit { putStringSet(KEY_BROUGHT_IN, keep) } }
            saveLibrary()
            saveLibrarySync()
            sync?.pushLibrary()
            return keys
        }
    }

    /** The account has what was sent; anything changed here meanwhile stays waiting. */
    fun librarySent(sent: PendingLibrary) {
        if (sent.profileId != profileId || sent.revision != libraryRevision) return
        pendingUpserts = emptySet()
        pendingDeletes = emptyMap()
        saveLibrarySync()
    }

    /**
     * The account's whole library, taken the first time. Titles only on this TV are kept and
     * sent up once, so nothing saved before the library followed the account is lost.
     */
    fun joinAccountLibrary(forProfile: String, remote: List<SavedTitle>, cursor: Long) {
        if (forProfile != profileId) return
        val local = library.associateBy { syncKey(it.title.type, it.title.id) }
        if (!libraryJoined) {
            val remoteKeys = remote.map { syncKey(it.title.type, it.title.id) }.toSet()
            val localOnly = local.keys.filter { it !in remoteKeys && it !in pendingDeletes }
            if (localOnly.isNotEmpty()) {
                pendingUpserts = pendingUpserts + localOnly
                libraryRevision++
            }
        }
        val merged = LinkedHashMap<String, SavedTitle>()
        remote.forEach { merged[syncKey(it.title.type, it.title.id)] = keepLogo(it, local) }
        // What the account has is known here: a service never brings it in again by itself (389).
        noteBroughtIn(forProfile, merged.keys)
        pendingDeletes.keys.forEach(merged::remove)
        pendingUpserts.forEach { key -> local[key]?.let { merged[key] = it } }
        library = merged.values.sortedByDescending { it.addedAt }
        libraryCursor = maxOf(libraryCursor, cursor)
        libraryJoined = true
        saveLibrary()
        saveLibrarySync()
    }

    /**
     * The TV now follows another account (or the account's library was started over): each profile
     * takes that account's whole library again. The titles saved here stay and are sent up to it.
     */
    fun leaveAccount(profileIds: Collection<String>) {
        profileIds.forEach { id ->
            prefs(id).edit { remove(KEY_PENDING_SAVED).remove(KEY_PENDING_REMOVED).remove(KEY_CURSOR).remove(KEY_JOINED) }
        }
        if (profileId in profileIds) {
            pendingUpserts = emptySet()
            pendingDeletes = emptyMap()
            libraryCursor = 0L
            libraryJoined = false
            libraryRevision++
        }
    }

    /** Changes made on the account; a title with a change waiting here is left as it is. */
    fun applyAccountChanges(forProfile: String, changes: List<LibraryChange>) {
        if (forProfile != profileId || changes.isEmpty()) return
        val local = library.associateBy { syncKey(it.title.type, it.title.id) }
        val merged = LinkedHashMap(local)
        changes.sortedBy { it.eventId }.forEach { change ->
            val key = syncKey(change.type, change.id)
            if (key in pendingUpserts || key in pendingDeletes) return@forEach
            if (change.saved != null) merged[key] = keepLogo(change.saved, local) else merged.remove(key)
        }
        library = merged.values.sortedByDescending { it.addedAt }
        // Saved or removed on the account: known here, so a service never brings it back by itself (389).
        noteBroughtIn(forProfile, changes.map { syncKey(it.type, it.id) })
        libraryCursor = maxOf(libraryCursor, changes.maxOf { it.eventId })
        saveLibrary()
        saveLibrarySync()
    }

    // The account keeps no logos, so one this TV already has stays.
    private fun keepLogo(remote: SavedTitle, local: Map<String, SavedTitle>): SavedTitle {
        val logo = local[syncKey(remote.title.type, remote.title.id)]?.title?.logo
        return if (remote.title.logo == null && logo != null) remote.copy(title = remote.title.copy(logo = logo)) else remote
    }

    private fun syncKey(type: String, id: String) = "$type:$id"

    private fun saveLibrarySync() {
        val id = profileId ?: return
        val deletes = JSONArray()
        pendingDeletes.values.forEach { (titleId, type) -> deletes.put(JSONObject().put("id", titleId).put("type", type)) }
        prefs(id).edit {
            putStringSet(KEY_PENDING_SAVED, pendingUpserts)
            putString(KEY_PENDING_REMOVED, deletes.toString())
            putLong(KEY_CURSOR, libraryCursor)
            putBoolean(KEY_JOINED, libraryJoined)
            putLong(KEY_REVISION, libraryRevision)
        }
    }

    private fun loadLibrarySync(p: android.content.SharedPreferences) {
        pendingUpserts = p.getStringSet(KEY_PENDING_SAVED, emptySet()).orEmpty().toSet()
        pendingDeletes = readArray(p.getString(KEY_PENDING_REMOVED, null)) { o ->
            val titleId = o.optString("id").ifBlank { null } ?: return@readArray null
            val type = o.optString("type").ifBlank { "movie" }
            syncKey(type, titleId) to (titleId to type)
        }.toMap()
        libraryCursor = p.getLong(KEY_CURSOR, 0L)
        libraryJoined = p.getBoolean(KEY_JOINED, false)
        libraryRevision = p.getLong(KEY_REVISION, 0L)
    }

    /** Scores kept by the tracking service replace the ones here. */
    fun replaceRatings(forProfile: String?, scores: Map<String, Int>) {
        if (forProfile != profileId) return
        ratings = scores
        val id = profileId ?: return
        val stored = JSONObject()
        ratings.forEach { (title, value) -> stored.put(title, value) }
        prefs(id).edit { putString(KEY_RATINGS, stored.toString()) }
    }

    /** Every score given on this TV. */
    fun allRatings(): Map<String, Int> = ratings

    // ---- Watched and progress ----

    fun isWatched(videoId: String): Boolean = videoId in watched

    // Series seen to the end: every episode aired so far watched. Worked out where the episodes are known.
    private var completed by mutableStateOf<Set<String>>(emptySet())
    // Titles with something under way, or an episode out now waiting next: there is more of them to watch.
    private val goingOn by androidx.compose.runtime.derivedStateOf {
        progress.values.filterNot { it.isNextUp && it.unreleased }.mapTo(HashSet()) { it.title.id }
    }

    /**
     * True when a title is watched to the end with nothing left: a film seen, or a series whose every aired
     * episode is watched (or that was marked watched whole). Read from what is kept here, so a card asks no service.
     */
    fun isFinished(titleId: String, type: String): Boolean = when (type) {
        "movie" -> titleId in watched && titleId !in goingOn
        "series" -> (titleId in completed || titleId in watched) && titleId !in goingOn
        else -> false
    }

    /** Series with at least one episode marked watched here ("tt…" ids). */
    fun seriesWithWatchedEpisodes(): Set<String> =
        watched.mapNotNullTo(HashSet()) { key -> key.substringBefore(':').takeIf { ':' in key && it.startsWith("tt") } }

    /** Looks again at whether a series is seen to the end, now that its episodes are known. */
    fun noteSeries(meta: MetaDetail) {
        if (meta.type != "series") return
        val done = seriesComplete(meta.videos, watched, SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date()))
        if (done == (meta.id in completed)) return
        completed = if (done) completed + meta.id else completed - meta.id
        profileId?.let { id -> prefs(id).edit { putStringSet(KEY_COMPLETED, completed) } }
    }

    /** Morivia's own watch history, for the counts under Tracking. */
    fun moriviaWatched(): Set<String> = own

    fun entry(videoId: String): WatchEntry? = progress[videoId]

    /** Where playback of a video should start again. */
    fun resumeMs(videoId: String): Long = progress[videoId]?.positionMs ?: 0L

    /** The length the resume point was measured against; Trakt gives a share of the listed runtime. */
    fun resumeLengthMs(videoId: String): Long = progress[videoId]?.durationMs ?: 0L

    /** One entry per title for Continue Watching, the most recently watched first. */
    fun continueWatching(): List<WatchEntry> = progress.values
        .sortedByDescending { it.updatedAt }
        .distinctBy { it.title.id }
        .filterNot { it.isNextUp && it.unreleased && !showUnaired() }
        .let { list -> progressSince().let { since -> if (since > 0) list.filter { it.updatedAt >= since } else list } }

    /**
     * The titles being watched, the most recent first, including series waiting for an episode that has
     * not aired yet (Continue Watching hides those, but the calendar is where they belong).
     */
    fun watchingTitles(): List<MetaPreview> = progress.values
        .sortedByDescending { it.updatedAt }
        .distinctBy { it.title.id }
        .let { list -> progressSince().let { since -> if (since > 0) list.filter { it.updatedAt >= since } else list } }
        .map { it.title }

    /** The video to resume or play next for one title, if any. */
    fun currentFor(titleId: String): WatchEntry? = progress.values.filter { it.title.id == titleId }.maxByOrNull { it.updatedAt }

    /**
     * Records how far a video has been played. Near the end it counts as watched,
     * and a series moves on to its next episode.
     */
    fun record(meta: MetaDetail, video: Video?, positionMs: Long, durationMs: Long) {
        if (durationMs <= 0 || positionMs < MIN_PROGRESS_MS) return
        val videoId = video?.id ?: meta.id
        // A film stopped inside its end credits is finished, so it leaves Continue Watching.
        if (positionMs >= durationMs * WATCHED_AT || (meta.type == "movie" && EndCredits.reached(videoId, positionMs))) {
            if (!isWatched(videoId) || progress.containsKey(videoId)) {
                finish(meta, video)
                report(meta, listOf(video), true)
                // Played to the end in Morivia: the only way Hours watched grows after its start (389).
                val key = if (video?.season != null && video.episode != null) "${meta.id}:${video.season}:${video.episode}" else videoId
                onPlayedToEnd(key, (durationMs / 60_000L).toInt().takeIf { it > 0 })
            }
            return
        }
        val entry = entryFor(meta, video, positionMs, durationMs)
        progress = progress + (videoId to entry)
        sync?.progress(entry)
        saveProgress()
    }

    private fun finish(meta: MetaDetail, video: Video?) {
        val videoId = video?.id ?: meta.id
        watched = watched + videoId
        own = own + videoId
        var next = progress - videoId
        if (video != null) {
            meta.nextEpisode(video, watched, next.keys, fromFurthest())?.let { next = next + (it.id to entryFor(meta, it, 0, 0)) }
        }
        progress = next
        saveProgress()
        saveWatched()
        noteSeries(meta)
    }

    /** When this TV last had [titleId] in Continue Watching, or it was taken out there; the beginning of time when never. */
    fun shownAt(titleId: String): Long =
        maxOf(progress.values.filter { it.title.id == titleId }.maxOfOrNull { it.updatedAt } ?: Long.MIN_VALUE, dismissed[titleId] ?: Long.MIN_VALUE)

    /**
     * Episodes watched on another device of the account (395): the next one of each series comes into Continue Watching
     * as when it is watched here ([finish]), with the time of the mark. Nothing is sent. Returns how many came in.
     */
    fun addNextFromAccount(forProfile: String, found: List<Pair<MetaDetail, SeriesMark>>): Int {
        if (forProfile != profileId) return 0
        var next = progress
        for ((meta, mark) in found) {
            // Started, watched on or taken out here while it was looked up: that is newer.
            if (mark.at <= shownAt(mark.titleId)) continue
            val video = meta.videos.firstOrNull { it.season == mark.season && it.episode == mark.episode } ?: continue
            if (video.id !in watched && "${mark.titleId}:${mark.season}:${mark.episode}" !in watched) continue
            meta.nextEpisode(video, watched, next.keys, fromFurthest())?.let { next = next + (it.id to entryFor(meta, it, 0, 0).copy(updatedAt = mark.at)) }
        }
        val added = next.size - progress.size
        if (added > 0) {
            progress = next
            saveProgress()
        }
        found.forEach { (meta, _) -> noteSeries(meta) }
        return added
    }

    fun setWatched(meta: MetaDetail, videos: List<Video?>, value: Boolean) {
        report(meta, videos, value)
        val ids = videos.map { it?.id ?: meta.id }
        if (value) {
            // Finishing in episode order leaves "next up" after the last one marked.
            videos.forEach { finish(meta, it) }
        } else {
            watched = watched - ids.toSet()
            own = own - ids.toSet()
            progress = progress - ids.toSet()
            saveProgress()
            saveWatched()
            noteSeries(meta)
        }
    }

    /**
     * Marks what a Continue Watching card points at as watched. An episode goes through its series,
     * so the card moves on to the next one, like finishing it in the player.
     */
    suspend fun markEntryWatched(entry: WatchEntry) {
        if (entry.season == null) return setWatchedTitle(entry.title, true)
        val meta = runCatching { AppGraph.addons.meta(entry.title.type, entry.title.id) }.getOrNull()
        val video = meta?.videos?.firstOrNull { it.id == entry.videoId }
        if (meta == null || video == null) {
            forgetProgress(entry.videoId)
            return
        }
        setWatched(meta, listOf(video), true)
    }

    /** A film marked from its poster, without opening its page. */
    fun setWatchedTitle(title: MetaPreview, value: Boolean) {
        sync?.watched(title.id, title.type, title.name, listOf(null to null), value)
        watched = if (value) watched + title.id else watched - title.id
        own = if (value) own + title.id else own - title.id
        progress = progress - title.id
        saveProgress()
        saveWatched()
    }

    fun forgetProgress(videoId: String) {
        progress[videoId]?.let { sync?.forget(listOf(AccountSync.progressKey(it.title.id, it.season, it.episode))) }
        progress = progress - videoId
        saveProgress()
    }

    /** Every position kept here, for the account sync. */
    fun positions(): Collection<WatchEntry> = progress.values

    /** Takes away watched marks removed on the account elsewhere (383). Nothing is reported: the account already knows. */
    fun forgetWatchedFromAccount(videoIds: Collection<String>) {
        val gone = videoIds.filterTo(HashSet()) { it in watched || it in own }
        if (gone.isEmpty()) return
        watched = watched - gone
        own = own - gone
        saveWatched()
    }

    /** Takes away positions the account no longer has. Nothing is reported: the account already knows. */
    fun dropProgress(videoIds: Collection<String>) {
        if (videoIds.isEmpty()) return
        progress = progress - videoIds.toSet()
        saveProgress()
    }

    /** Empties Continue Watching, on the account too; the library and watched marks stay. */
    fun clearContinue() {
        // Without telling the account, the next sync would bring every entry back.
        sync?.forget(progress.values.flatMap { listOf(AccountSync.progressKey(it.title.id, it.season, it.episode), it.videoId) }.distinct())
        progress = emptyMap()
        saveProgress()
    }

    /**
     * Titles taken out of Continue Watching on another TV of the account (389), with when: a position from before
     * that stays out here too, one from after it (watched again) comes back as usual.
     */
    fun noteRemovedFromContinue(forProfile: String?, removed: Map<String, Long>) {
        if (forProfile == null || forProfile != profileId || removed.isEmpty()) return
        val newer = removed.filter { (title, at) -> at > (dismissed[title] ?: Long.MIN_VALUE) }
        if (newer.isEmpty()) return
        dismissed = dismissed + newer
        saveDismissed()
        val next = progress.filterValues { e -> e.updatedAt > (newer[e.title.id] ?: Long.MIN_VALUE) }
        if (next.size != progress.size) {
            progress = next
            saveProgress()
        }
    }

    /** Takes a title out of Continue Watching; watched marks stay. */
    fun removeFromContinue(titleId: String) {
        val gone = progress.values.filter { it.title.id == titleId }
        sync?.forget(gone.flatMap { listOf(AccountSync.progressKey(titleId, it.season, it.episode), it.videoId) }.distinct())
        progress = progress.filterValues { it.title.id != titleId }
        saveProgress()
        dismissed = dismissed + (titleId to System.currentTimeMillis())
        saveDismissed()
    }

    private fun report(meta: MetaDetail, videos: List<Video?>, value: Boolean) {
        sync?.watched(meta.id, meta.type, meta.name, videos.map { it?.season to it?.episode }, value)
    }

    private fun saveDismissed() {
        val id = profileId ?: return
        val stored = JSONObject()
        dismissed.entries.sortedByDescending { it.value }.take(MAX_ENTRIES).forEach { stored.put(it.key, it.value) }
        prefs(id).edit { putString(KEY_DISMISSED, stored.toString()) }
    }

    private fun entryFor(meta: MetaDetail, video: Video?, position: Long, duration: Long) = WatchEntry(
        videoId = video?.id ?: meta.id,
        title = meta.toPreview(),
        season = video?.season,
        episode = video?.episode,
        videoTitle = video?.title,
        released = video?.released,
        positionMs = position,
        durationMs = duration,
        updatedAt = System.currentTimeMillis(),
    )

    /**
     * Copies what a tracking service knows onto this device; newer positions here are kept.
     * [morivia] is true for what comes from the Morivia account, which is Morivia's own history.
     * [toAccount] (390): a position a tracking service brings that is newer than this TV's is also kept on the account,
     * through the same push as one watched here, so every TV signed in shows it. Nothing is sent to the services.
     */
    fun import(history: TrackHistory, morivia: Boolean = false, rewatching: Set<String> = emptySet(), toAccount: Boolean = false) {
        // An hourly sync of a large library mostly brings what is known already: nothing is copied or written then.
        val newMarks = history.watched.any { it !in watched }
        val newOwn = morivia && history.watched.any { it !in own }
        // Only a video newly marked watched leaves Continue Watching: one watched before and started again
        // on this TV keeps its new position, as does one the account says is being watched again.
        val finished = history.watched.filterTo(HashSet()) { it !in watched } - rewatching
        if (newMarks) watched = watched + history.watched
        if (newOwn) own = own + history.watched
        var next = progress - finished
        history.progress.forEach { entry ->
            val here = next[entry.videoId]
            val removed = entry.updatedAt <= (dismissed[entry.title.id] ?: Long.MIN_VALUE)
            if (!removed && (entry.videoId !in watched || entry.videoId in rewatching) && (here == null || here.updatedAt < entry.updatedAt)) {
                next = next + (entry.videoId to entry)
                // Finished titles and the ones taken off Continue Watching never get here; the account keeps the newest.
                if (toAccount) sync?.progress(entry)
            }
        }
        if (next != progress) {
            progress = next
            saveProgress()
        }
        if (newMarks || newOwn) saveWatched()
    }

    // ---- Storage ----

    /**
     * The Library is written on a thread of its own, in order (389: with thousands of titles brought in, building the
     * text took the main thread long enough to stop a row mid-move). [loadFor] waits for what is still being written.
     */
    private fun saveLibrary() {
        val id = profileId ?: return
        val titles = library
        librarySaver.execute {
            val array = JSONArray()
            titles.forEach { array.put(JSONObject().put("title", writeTitle(it.title)).put("added", it.addedAt)) }
            prefs(id).edit { putString(KEY_LIBRARY, array.toString()) }
        }
    }
    private val librarySaver = java.util.concurrent.Executors.newSingleThreadExecutor()

    private fun saveProgress() {
        val id = profileId ?: return
        val array = JSONArray()
        progress.values.sortedByDescending { it.updatedAt }.take(MAX_ENTRIES).forEach { e ->
            array.put(
                JSONObject().put("video", e.videoId).put("title", writeTitle(e.title))
                    .put("season", e.season ?: -1).put("episode", e.episode ?: -1)
                    .put("videoTitle", e.videoTitle.orEmpty()).put("released", e.released.orEmpty())
                    .put("position", e.positionMs).put("duration", e.durationMs).put("updated", e.updatedAt),
            )
        }
        prefs(id).edit { putString(KEY_PROGRESS, array.toString()) }
    }

    private fun saveWatched() {
        val id = profileId ?: return
        writeMarks(id, watched, own)
    }

    private fun markFile(id: String, kind: String) = java.io.File(context.filesDir, "history_${kind}_$id.txt")

    private fun readMarks(file: java.io.File): Set<String> =
        runCatching { file.useLines { lines -> lines.filter { it.isNotBlank() }.toHashSet() } }.getOrDefault(emptySet())

    /** Written in the background, one save after another, through a temporary file so a cut-off write loses nothing. */
    private fun writeMarks(id: String, watchedNow: Set<String>, ownNow: Set<String>) {
        markWriter.execute {
            for ((kind, marks) in listOf(KEY_WATCHED to watchedNow, KEY_OWN to ownNow)) {
                val file = markFile(id, kind)
                val temp = java.io.File(file.path + ".tmp")
                runCatching {
                    temp.bufferedWriter().use { out -> marks.forEach { out.write(it); out.newLine() } }
                    if (!temp.renameTo(file)) {
                        file.delete()
                        temp.renameTo(file)
                    }
                }
            }
        }
    }

    private val markWriter = java.util.concurrent.Executors.newSingleThreadExecutor()

    private fun <T : Any> readArray(text: String?, read: (JSONObject) -> T?): List<T> {
        val array = runCatching { JSONArray(text ?: "[]") }.getOrElse { JSONArray() }
        return (0 until array.length()).mapNotNull { i -> runCatching { read(array.getJSONObject(i)) }.getOrNull() }
    }

    private fun readEntry(o: JSONObject): WatchEntry? {
        val title = readTitle(o.getJSONObject("title")) ?: return null
        return WatchEntry(
            videoId = o.getString("video"),
            title = title,
            season = o.optInt("season", -1).takeIf { it >= 0 },
            episode = o.optInt("episode", -1).takeIf { it >= 0 },
            videoTitle = o.optString("videoTitle").ifBlank { null },
            released = o.optString("released").ifBlank { null },
            positionMs = o.optLong("position"),
            durationMs = o.optLong("duration"),
            updatedAt = o.optLong("updated"),
        )
    }

    private fun writeTitle(t: MetaPreview): JSONObject = JSONObject()
        .put("id", t.id).put("type", t.type).put("name", t.name).put("poster", t.poster.orEmpty())
        .put("shape", t.posterShape).put("background", t.background.orEmpty()).put("logo", t.logo.orEmpty())
        .put("description", t.description.orEmpty()).put("release", t.releaseInfo.orEmpty())
        .put("rating", t.imdbRating.orEmpty()).put("genres", JSONArray(t.genres))

    private fun readTitle(o: JSONObject): MetaPreview? {
        val id = o.optString("id").ifBlank { return null }
        fun text(key: String) = o.optString(key).ifBlank { null }
        val genres = o.optJSONArray("genres")
        return MetaPreview(
            id = id,
            type = o.optString("type"),
            name = o.optString("name"),
            poster = text("poster"),
            posterShape = text("shape") ?: "poster",
            background = text("background"),
            logo = text("logo"),
            description = text("description"),
            releaseInfo = text("release"),
            imdbRating = text("rating"),
            genres = if (genres == null) emptyList() else List(genres.length()) { genres.optString(it) },
        )
    }

    private companion object {
        const val KEY_LIBRARY = "library"
        const val KEY_PROGRESS = "progress"
        const val KEY_WATCHED = "watched"
        const val KEY_COMPLETED = "completed_series"
        const val KEY_OWN = "watched_own"
        const val KEY_RATINGS = "ratings"
        const val KEY_DISMISSED = "dismissed"
        const val KEY_PENDING_SAVED = "library_pending_saved"
        const val KEY_PENDING_REMOVED = "library_pending_removed"
        const val KEY_CURSOR = "library_cursor"
        const val KEY_JOINED = "library_joined"
        const val KEY_REVISION = "library_revision"
        /** The brought-in library keys (389), in their own preferences file per profile. */
        const val KEY_BROUGHT_IN = "brought_in"
        const val MIN_PROGRESS_MS = 10_000L
        const val WATCHED_AT = 0.9
        const val MAX_ENTRIES = 200
    }
}

/** The episode after this one in watching order; specials (season 0) are left out. */
fun MetaDetail.videoAfter(current: Video): Video? {
    val list = videos.filter { (it.season ?: 0) > 0 }.sortedWith(compareBy({ it.season ?: 0 }, { it.episode ?: 0 }))
    val index = list.indexOfFirst { it.id == current.id }
    return if (index >= 0) list.getOrNull(index + 1) else null
}

/**
 * Whether a series is seen to the end: it has aired episodes (specials aside), and every one of them is watched.
 * A series never started, or left halfway, is not; one whose new episode has aired is not again until it is seen.
 */
internal fun seriesComplete(videos: List<Video>, watched: Set<String>, today: String): Boolean {
    val aired = videos.filter { (it.season ?: 0) > 0 && it.released?.take(10)?.let { day -> day <= today } == true }
    return aired.isNotEmpty() && aired.all { it.id in watched }
}
