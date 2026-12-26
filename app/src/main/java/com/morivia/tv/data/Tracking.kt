package com.morivia.tv.data

import androidx.core.content.edit
import com.morivia.tv.AppGraph

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.morivia.tv.BuildConfig
import com.morivia.tv.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/** One list of a tracking service, such as a watchlist. */
data class TrackList(val id: String, val name: String)

/** A title on a service's lists, with when it was put there; null when the service tells no time (389). */
data class ServiceTitle(val title: MetaPreview, val listedAt: Long?)

/**
 * A service's whole library, read in one go (389); [skipped] rows had no id the Library can use; [requests] is how
 * many calls the read took.
 */
data class ServiceLibrary(val titles: List<ServiceTitle>, val skipped: Int = 0, val requests: Int = 0)

/** A service answered with an error status (389); [retryAfterSeconds] is what it asked for in Retry-After, if anything. */
class ServiceRefused(val status: Int, val retryAfterSeconds: Long?) : Exception("HTTP $status")

/** Reads Retry-After in seconds (the date form is not used by these services); null when missing or unreadable. */
internal fun retryAfterOf(value: String?): Long? = value?.trim()?.toLongOrNull()?.takeIf { it >= 0 }

/** What [TraktStore.duplicates] found: all plays, repeats at the same moment, and later repeats. */
data class TraktDuplicates(val plays: Int, val sameTime: List<Long>, val later: List<Long>)

/** What a service knows about the viewer's watching, to be copied onto this device. */
data class TrackHistory(val watched: Set<String>, val progress: List<WatchEntry>)

/** What a Trakt account has watched in all. */
data class TraktStats(val movies: Int, val shows: Int, val episodes: Int, val hours: Int)

/** A list the viewer made themselves. An empty id is a list not yet created. */
data class OwnList(val id: String, val name: String, val description: String, val privacy: String)

/** A tracking service whose lists the Library can show. */
interface TrackSource {
    val label: String
    val connected: Boolean
    suspend fun lists(): List<TrackList>
    suspend fun items(listId: String): List<MetaPreview>
    /** Puts a title on the service's watchlist or takes it off. */
    suspend fun watchlist(title: MetaPreview, add: Boolean)
}

/** The list id every service uses for its watchlist. */
const val WATCHLIST = "watchlist"

/** The watchlist, named in the app's language. */
internal fun watchlist(context: Context) = TrackList(WATCHLIST, AppLanguage.texts(context).getString(R.string.list_watchlist))

/** The poster for an IMDb id, from the artwork server the add-on catalogs use. */
internal fun posterFor(imdb: String) = "https://images.metahub.space/poster/medium/$imdb/img"

internal fun trackedTitle(imdb: String, movie: Boolean, name: String, year: Int, genres: List<String> = emptyList()) = MetaPreview(
    id = imdb,
    type = if (movie) "movie" else "series",
    name = name,
    poster = posterFor(imdb),
    releaseInfo = year.takeIf { it > 0 }?.toString(),
    genres = genres,
)

/** A Trakt genre ("science-fiction") as it reads on screen ("Science Fiction"). */
internal fun traktGenre(slug: String): String =
    slug.split('-').filter { it.isNotBlank() }.joinToString(" ") { word -> word.replaceFirstChar { it.uppercaseChar() } }

internal fun JSONArray?.objectList(): List<JSONObject> =
    if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

private suspend fun send(request: Request): Pair<Int, String> = withContext(Dispatchers.IO) {
    MoriviaHttp.client.newCall(request).execute().use { it.code to (it.body?.string().orEmpty()) }
}

/** As [send], and throws [ServiceRefused] (with Retry-After) for any status outside 200–299. */
private suspend fun sendOk(request: Request): String = withContext(Dispatchers.IO) {
    MoriviaHttp.client.newCall(request).execute().use {
        if (it.code !in 200..299) throw ServiceRefused(it.code, retryAfterOf(it.header("Retry-After")))
        it.body?.string().orEmpty()
    }
}

private fun JSONObject.asBody() = toString().toRequestBody("application/json".toMediaType())

internal fun isoMillis(text: String): Long = runCatching {
    SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.parse(text.take(19))?.time ?: 0L
}.getOrDefault(0L)

/** A code to approve on Trakt's page. */
data class TraktCode(val code: String, val url: String, val device: String, val expiresInSeconds: Int, val intervalSeconds: Int)

class TrackingRefused : Exception()

private const val TRAKT_PAGE_SIZE = 250
private const val TRAKT_MAX_PAGES = 100

/** The profile's Trakt account (https://trakt.docs.apiary.io): connect by code, report playback, read lists and history. */
class TraktStore(private val context: Context, private val scope: CoroutineScope) : TrackSource {
    private var profileId: String? = null
    private var token by mutableStateOf<String?>(null)

    override val label = "Trakt"
    val available: Boolean get() = BuildConfig.TRAKT_ID.isNotBlank()
    override val connected: Boolean get() = token != null

    /** The connected account's name, for "Connected as"; empty until Trakt has told it. */
    var userName by mutableStateOf("")
        private set

    private fun prefs(id: String) = context.stored("morivia_trakt_$id")

    /** True when Trakt refused the sign-in even after renewing it: the profile has to connect again. */
    var expired by mutableStateOf(false)
        private set

    fun loadFor(id: String) {
        profileId = id
        expired = false
        token = prefs(id).getString("token", null)
        userName = prefs(id).getString("name", "").orEmpty()
    }

    fun deleteFor(id: String) {
        prefs(id).edit { clear() }
        if (id == profileId) {
            token = null
            userName = ""
        }
    }

    /** Told when the viewer disconnects this service (390), so a new connection copies its history once more. */
    var onDisconnect: (() -> Unit)? = null

    fun disconnect() {
        token = null
        userName = ""
        profileId?.let { prefs(it).edit { clear() } }
        onDisconnect?.invoke()
    }

    /** Asks Trakt for the account's name once it is not known yet. */
    suspend fun refreshName() {
        if (token == null || userName.isNotBlank()) return
        val owner = profileId
        val user = JSONObject(call("users/settings")).optJSONObject("user") ?: return
        val name = user.optString("username").ifBlank { user.optString("name") }
        if (name.isBlank() || owner != profileId) return
        userName = name
        owner?.let { prefs(it).edit { putString("name", name) } }
    }

    suspend fun startCode(): TraktCode {
        val o = JSONObject(auth("oauth/device/code", JSONObject().put("client_id", BuildConfig.TRAKT_ID)).second)
        return TraktCode(
            code = o.getString("user_code"),
            url = o.optString("verification_url").ifBlank { "https://trakt.tv/activate" },
            device = o.getString("device_code"),
            expiresInSeconds = o.optInt("expires_in", 600),
            intervalSeconds = o.optInt("interval", 5).coerceAtLeast(3),
        )
    }

    /** True once the code is approved. Throws [TrackingRefused] when Trakt will never accept it. */
    suspend fun checkCode(code: TraktCode): Boolean {
        val body = JSONObject().put("code", code.device).put("client_id", BuildConfig.TRAKT_ID)
        if (BuildConfig.TRAKT_SECRET.isNotBlank()) body.put("client_secret", BuildConfig.TRAKT_SECRET)
        val (status, text) = auth("oauth/device/token", body)
        // 400: not approved yet. 429: asking too often.
        if (status == 400 || status == 429) return false
        if (status != 200) throw TrackingRefused()
        keep(JSONObject(text))
        return true
    }

    /** Keeps a new sign-in for [owner]; when another profile opened meanwhile, it is stored for [owner] only. */
    private fun keep(o: JSONObject, owner: String? = profileId) {
        val access = o.getString("access_token")
        owner?.let {
            prefs(it).edit {
                putString("token", access)
                putString("refresh", o.optString("refresh_token"))
                putLong("until", System.currentTimeMillis() + o.optLong("expires_in", 604_800) * 1000)
            }
        }
        if (owner != profileId) return
        expired = false
        token = access
    }

    private suspend fun auth(path: String, body: JSONObject) = send(
        Request.Builder().url("${ServiceHosts.traktAuth}/$path")
            .header("User-Agent", MoriviaHttp.USER_AGENT)
            .post(body.asBody())
            .build(),
    )

    private val renewing = kotlinx.coroutines.sync.Mutex()

    /**
     * The access token, renewed when it is about to run out, or at once when [force] (Trakt refused it).
     * Refresh tokens work only once, so one renewal runs at a time and the others take its result.
     */
    private suspend fun access(force: Boolean = false): String = renewing.withLock {
        val owner = profileId ?: error("no profile")
        val p = prefs(owner)
        val before = token ?: error("not connected")
        // Another call renewed it while this one waited.
        val current = p.getString("token", null) ?: before
        if (force && current != before) return@withLock current
        if (!force && System.currentTimeMillis() < p.getLong("until", 0) - 3_600_000) return@withLock current
        val body = JSONObject()
            .put("refresh_token", p.getString("refresh", ""))
            .put("client_id", BuildConfig.TRAKT_ID)
            .put("redirect_uri", "urn:ietf:wg:oauth:2.0:oob")
            .put("grant_type", "refresh_token")
        if (BuildConfig.TRAKT_SECRET.isNotBlank()) body.put("client_secret", BuildConfig.TRAKT_SECRET)
        val (status, text) = auth("oauth/token", body)
        if (status != 200) return@withLock current
        keep(JSONObject(text), owner)
        p.getString("token", null) ?: current
    }

    private suspend fun call(path: String, body: JSONObject? = null, method: String? = null): String {
        fun request(bearer: String) = Request.Builder().url("${ServiceHosts.trakt}/$path")
            .header("User-Agent", MoriviaHttp.USER_AGENT)
            .header("trakt-api-version", "2")
            .header("trakt-api-key", BuildConfig.TRAKT_ID)
            .header("Authorization", "Bearer $bearer")
            .apply {
                if (method != null) method(method, body?.asBody()) else if (body != null) post(body.asBody())
            }
            .build()
        return try {
            sendOk(request(access()))
        } catch (e: ServiceRefused) {
            if (e.status != 401) throw e
            // A token Trakt no longer takes is renewed once and the call made again.
            try {
                sendOk(request(access(force = true)))
            } catch (again: ServiceRefused) {
                if (again.status == 401) expired = true
                throw again
            }
        }
    }

    /** Deletes the title's paused positions, so Continue Watching does not bring it back. */
    suspend fun removePlayback(titleId: String) {
        array("sync/playback")
            .filter { row -> title(row)?.id == titleId }
            .forEach { call("sync/playback/${it.optLong("id")}", method = "DELETE") }
    }

    private fun title(o: JSONObject): MetaPreview? {
        val movie = o.optJSONObject("movie")
        val item = movie ?: o.optJSONObject("show") ?: return null
        val imdb = item.optJSONObject("ids")?.optString("imdb").orEmpty()
        if (!imdb.startsWith("tt")) return null
        // With "extended=full" Trakt names the title's genres, which the Library can then choose between.
        val genres = item.optJSONArray("genres")?.let { a -> List(a.length()) { a.optString(it) } }.orEmpty()
            .filter { it.isNotBlank() }.map { traktGenre(it) }
        return trackedTitle(imdb, movie != null, item.optString("title"), item.optInt("year"), genres)
    }

    private suspend fun array(path: String) = JSONArray(call(path)).objectList()

    /**
     * A list Trakt may hand out in pages: pages are asked for until one comes back short.
     * A page that starts like the one before means Trakt sent the whole list at once.
     */
    private suspend fun allPages(path: String): List<JSONObject> {
        val all = mutableListOf<JSONObject>()
        var previous: String? = null
        for (page in 1..TRAKT_MAX_PAGES) {
            val rows = array(path + (if ('?' in path) "&" else "?") + "page=$page&limit=$TRAKT_PAGE_SIZE")
            val first = rows.firstOrNull()?.toString()
            if (rows.isEmpty() || first == previous) break
            all += rows
            previous = first
            if (rows.size < TRAKT_PAGE_SIZE) break
        }
        return all
    }

    override suspend fun lists(): List<TrackList> = listOf(watchlist(context)) +
        array("users/me/lists").mapNotNull { o ->
            val id = o.optJSONObject("ids")?.optString("trakt").orEmpty()
            if (id.isBlank()) null else TrackList(id, o.optString("name"))
        }

    override suspend fun items(listId: String): List<MetaPreview> {
        val rows = if (listId == WATCHLIST) {
            array("sync/watchlist/movies?extended=full") + array("sync/watchlist/shows?extended=full")
        } else {
            array("users/me/lists/$listId/items/movie,show?extended=full")
        }
        return rows.sortedByDescending { it.optString("listed_at") }.mapNotNull { title(it) }.distinctBy { it.id }
    }

    override suspend fun watchlist(title: MetaPreview, add: Boolean) {
        val entry = JSONArray().put(JSONObject().put("ids", JSONObject().put("imdb", title.id)))
        val body = JSONObject().put(if (title.type == "movie") "movies" else "shows", entry)
        call(if (add) "sync/watchlist" else "sync/watchlist/remove", body)
    }

    /**
     * Everything in the viewer's Trakt library, read only (389): the Watchlist and every list of their own, as the
     * Library page reads them, each title with when it was listed. Rows without an IMDb id are left out and counted.
     * Any failed request fails the whole read, so a half-read library never counts.
     */
    suspend fun libraryTitles(): ServiceLibrary {
        val lists = array("users/me/lists").mapNotNull { o -> o.optJSONObject("ids")?.optString("trakt")?.takeIf { it.isNotBlank() } }
        val rows = array("sync/watchlist/movies?extended=full") + array("sync/watchlist/shows?extended=full") +
            lists.flatMap { id -> array("users/me/lists/$id/items/movie,show?extended=full") }
        var skipped = 0
        val titles = rows.mapNotNull { row ->
            val title = title(row) ?: return@mapNotNull null.also { if (row.has("movie") || row.has("show")) skipped++ }
            ServiceTitle(title, isoMillis(row.optString("listed_at")).takeIf { it > 0 })
        }
        return ServiceLibrary(titles, skipped, requests = 3 + lists.size)
    }

    /**
     * Every film and episode the viewer has watched on Trakt, read only (389), with its running time in minutes where
     * Trakt gives one (a film's own; for an episode the series' usual one); null where it gives none.
     */
    suspend fun watchedMinutes(): Map<String, Int?> {
        val found = HashMap<String, Int?>()
        fun minutes(o: JSONObject?) = o?.optInt("runtime", 0)?.takeIf { it > 0 }
        allPages("sync/watched/movies?extended=full").forEach { o ->
            val movie = o.optJSONObject("movie")
            title(o)?.let { found[it.id] = minutes(movie) }
        }
        val shows = allPages("sync/watched/shows?extended=full")
        shows.forEach { o ->
            val show = title(o) ?: return@forEach
            val runtime = minutes(o.optJSONObject("show"))
            o.optJSONArray("seasons").objectList().forEach { season ->
                season.optJSONArray("episodes").objectList().forEach {
                    found["${show.id}:${season.optInt("number")}:${it.optInt("number")}"] = runtime
                }
            }
        }
        if (shows.isNotEmpty() && shows.none { it.has("seasons") }) {
            allPages("sync/history/episodes?extended=full").forEach { row ->
                val show = row.optJSONObject("show")?.optJSONObject("ids")?.optString("imdb")?.takeIf { it.startsWith("tt") } ?: return@forEach
                val episode = row.optJSONObject("episode") ?: return@forEach
                val key = "$show:${episode.optInt("season")}:${episode.optInt("number")}"
                found[key] = found[key] ?: minutes(episode) ?: minutes(row.optJSONObject("show"))
            }
        }
        return found
    }

    /** Gives the title a score from 1 to 10, or takes the score away. */
    suspend fun rate(title: MetaPreview, stars: Int?) {
        val entry = JSONObject().put("ids", JSONObject().put("imdb", title.id))
        if (stars != null) entry.put("rating", stars)
        val body = JSONObject().put(if (title.type == "movie") "movies" else "shows", JSONArray().put(entry))
        call(if (stars != null) "sync/ratings" else "sync/ratings/remove", body)
    }

    /** Every score the viewer has given films and series on Trakt, by IMDb id. */
    suspend fun myRatings(): Map<String, Int> {
        val scores = HashMap<String, Int>()
        (array("sync/ratings/movies") + array("sync/ratings/shows")).forEach { o ->
            val id = title(o)?.id ?: return@forEach
            val stars = o.optInt("rating")
            if (stars in 1..10) scores[id] = stars
        }
        return scores
    }

    /**
     * Sends scores whose kind is not known (films or series): each id is offered as both, and
     * Trakt keeps the one that matches.
     */
    suspend fun rateAll(scores: Map<String, Int>) {
        if (scores.isEmpty()) return
        fun entries() = JSONArray().apply {
            scores.forEach { (id, stars) -> put(JSONObject().put("ids", JSONObject().put("imdb", id)).put("rating", stars)) }
        }
        call("sync/ratings", JSONObject().put("movies", entries()).put("shows", entries()))
    }

    /** The viewer's own lists, which can be changed (the watchlist is not one of them). */
    suspend fun ownLists(): List<OwnList> = array("users/me/lists").mapNotNull { o ->
        val id = o.optJSONObject("ids")?.optLong("trakt") ?: 0L
        if (id <= 0) null else OwnList(id.toString(), o.optString("name"), o.optString("description"), o.optString("privacy", "private"))
    }

    suspend fun saveList(list: OwnList) {
        val body = JSONObject().put("name", list.name).put("description", list.description).put("privacy", list.privacy)
        if (list.id.isEmpty()) call("users/me/lists", body) else call("users/me/lists/${list.id}", body, "PUT")
    }

    suspend fun deleteList(id: String) {
        call("users/me/lists/$id", method = "DELETE")
    }

    suspend fun reorderLists(ids: List<String>) {
        call("users/me/lists/reorder", JSONObject().put("rank", JSONArray(ids.map { it.toLong() })))
    }

    suspend fun listItem(listId: String, title: MetaPreview, add: Boolean) {
        val entry = JSONArray().put(JSONObject().put("ids", JSONObject().put("imdb", title.id)))
        val body = JSONObject().put(if (title.type == "movie") "movies" else "shows", entry)
        call("users/me/lists/$listId/items" + if (add) "" else "/remove", body)
    }

    /** How much the account has watched: movies, series, episodes and hours. */
    suspend fun stats(): TraktStats {
        val o = JSONObject(call("users/me/stats"))
        val movies = o.optJSONObject("movies")
        val episodes = o.optJSONObject("episodes")
        val minutes = (movies?.optLong("minutes") ?: 0L) + (episodes?.optLong("minutes") ?: 0L)
        return TraktStats(movies?.optInt("watched") ?: 0, o.optJSONObject("shows")?.optInt("watched") ?: 0, episodes?.optInt("watched") ?: 0, (minutes / 60).toInt())
    }

    /**
     * Adds watched films ("tt…") and episodes ("tt…:season:episode") to the viewer's Trakt history,
     * dated at their release. Returns how many films and episodes Trakt took.
     */
    suspend fun addHistory(keys: Collection<String>, dates: Map<String, String> = emptyMap()): Pair<Int, Int> {
        val movies = keys.filter { it.startsWith("tt") && ':' !in it }
        val episodes = keys.filter { it.startsWith("tt") && it.count { c -> c == ':' } == 2 }
            .mapNotNull { k -> k.split(':').let { p -> p[1].toIntOrNull()?.let { s -> p[2].toIntOrNull()?.let { e -> Triple(p[0], s, e) } } } }
        var films = 0
        var parts = 0
        for (chunk in movies.chunked(200)) {
            val list = JSONArray()
            chunk.forEach { list.put(JSONObject().put("watched_at", dates[it] ?: "released").put("ids", JSONObject().put("imdb", it))) }
            val added = JSONObject(call("sync/history", JSONObject().put("movies", list))).optJSONObject("added")
            films += added?.optInt("movies") ?: 0
        }
        for (shows in episodes.groupBy { it.first }.entries.chunked(40)) {
            val list = JSONArray()
            shows.forEach { (imdb, eps) ->
                val seasons = JSONArray()
                eps.groupBy { it.second }.forEach { (season, inSeason) ->
                    val numbers = JSONArray()
                    inSeason.forEach { numbers.put(JSONObject().put("number", it.third).put("watched_at", dates["${it.first}:${it.second}:${it.third}"] ?: "released")) }
                    seasons.put(JSONObject().put("number", season).put("episodes", numbers))
                }
                list.put(JSONObject().put("ids", JSONObject().put("imdb", imdb)).put("seasons", seasons))
            }
            val added = JSONObject(call("sync/history", JSONObject().put("shows", list))).optJSONObject("added")
            parts += added?.optInt("episodes") ?: 0
        }
        return films to parts
    }

    /**
     * Plays in the viewer's Trakt history that repeat another play of the same film or episode.
     * The earliest play of each stays; [sameTime] are repeats logged at the very same moment (copies
     * made by an import), the rest are later plays of something already watched.
     */
    suspend fun duplicates(): TraktDuplicates {
        val names = mutableMapOf<Long, String>()
        val plays = allPages("sync/history").mapNotNull { row ->
            val id = row.optLong("id").takeIf { it > 0 } ?: return@mapNotNull null
            val at = row.optString("watched_at")
            val key = when (row.optString("type")) {
                "movie" -> row.optJSONObject("movie")?.optJSONObject("ids")?.optLong("trakt")?.let { "m$it" }
                "episode" -> row.optJSONObject("episode")?.optJSONObject("ids")?.optLong("trakt")?.let { "e$it" }
                else -> null
            } ?: return@mapNotNull null
            val name = when (row.optString("type")) {
                "movie" -> row.optJSONObject("movie")?.optString("title")
                else -> row.optJSONObject("show")?.optString("title") + " S" + row.optJSONObject("episode")?.optInt("season") + "E" + row.optJSONObject("episode")?.optInt("number")
            }
            names[id] = name.orEmpty()
            Triple(key, at, id)
        }
        // When rows are added or removed while the pages are read, Trakt hands some rows out twice (and skips
        // others). A read like that cannot say what repeats, so nothing is offered for removal.
        check(plays.distinctBy { it.third }.size == plays.size) { "Trakt history changed while it was read" }
        val same = mutableListOf<Long>()
        val later = mutableListOf<Long>()
        plays.groupBy { it.first }.values.filter { it.size > 1 }.forEach { group ->
            val sorted = group.sortedWith(compareBy({ it.second }, { it.third }))
            val first = sorted.first()
            sorted.drop(1).forEach { if (it.second == first.second) same += it.third else later += it.third }
        }
        return TraktDuplicates(plays.size, same, later)
    }

    /** Removes plays from the viewer's Trakt history by their history ids; returns how many Trakt removed. */
    suspend fun removePlays(ids: List<Long>): Int {
        var removed = 0
        for (chunk in ids.chunked(500)) {
            val list = JSONArray(); chunk.forEach { list.put(it) }
            val deleted = JSONObject(call("sync/history/remove", JSONObject().put("ids", list))).optJSONObject("deleted")
            removed += (deleted?.optInt("movies") ?: 0) + (deleted?.optInt("episodes") ?: 0)
        }
        return removed
    }

    /** Watched videos and the playback positions Trakt has saved. */
    suspend fun history(): TrackHistory {
        val watched = mutableSetOf<String>()
        val movies = allPages("sync/watched/movies")
        val shows = allPages("sync/watched/shows")
        movies.forEach { o -> title(o)?.let { watched += it.id } }
        shows.forEach { o ->
            val show = title(o) ?: return@forEach
            o.optJSONArray("seasons").objectList().forEach { season ->
                season.optJSONArray("episodes").objectList().forEach {
                    watched += "${show.id}:${season.optInt("number")}:${it.optInt("number")}"
                }
            }
        }
        // Trakt no longer lists the seasons with the watched shows: the episodes come from the history then.
        if (shows.isNotEmpty() && shows.none { it.has("seasons") }) {
            allPages("sync/history/episodes").forEach { row ->
                val show = row.optJSONObject("show")?.optJSONObject("ids")?.optString("imdb")?.takeIf { it.startsWith("tt") } ?: return@forEach
                val episode = row.optJSONObject("episode") ?: return@forEach
                watched += "$show:${episode.optInt("season")}:${episode.optInt("number")}"
            }
        }
        val progress = array("sync/playback?extended=full").mapNotNull { o ->
            val title = title(o) ?: return@mapNotNull null
            val episode = o.optJSONObject("episode")
            val movie = o.optJSONObject("movie")
            val minutes = (episode ?: movie)?.optInt("runtime") ?: 0
            if (minutes <= 0) return@mapNotNull null
            val duration = minutes * 60_000L
            val season = episode?.optInt("season")
            val number = episode?.optInt("number")
            WatchEntry(
                videoId = if (episode != null) "${title.id}:$season:$number" else title.id,
                title = title,
                season = season,
                episode = number,
                videoTitle = episode?.optString("title"),
                released = null,
                positionMs = (duration * o.optDouble("progress", 0.0) / 100).toLong(),
                durationMs = duration,
                updatedAt = isoMillis(o.optString("paused_at")),
            )
        }
        return TrackHistory(watched, progress)
    }

    /** Reports playback: action is "start", "pause" or "stop". Trakt marks it watched near the end. */
    fun scrobble(action: String, meta: MetaDetail, video: Video?, percent: Float) {
        if (token == null || !meta.id.startsWith("tt")) return
        val ids = JSONObject().put("ids", JSONObject().put("imdb", meta.id))
        val body = JSONObject().put("progress", percent.coerceIn(0f, 100f).toDouble())
        if (meta.type == "movie") {
            body.put("movie", ids)
        } else {
            val season = video?.season ?: return
            val episode = video.episode ?: return
            body.put("show", ids).put("episode", JSONObject().put("season", season).put("number", episode))
        }
        scope.launch { runCatching { call("scrobble/$action", body) } }
    }
}

/** One site's rating of a title, as MDBList reports it; [id] is one of [MdblistStore.SITES]. */
data class SiteRating(val id: String, val site: String, val text: String)

/** A code to approve on MDBList's page; [qr] is that page with the code already filled in. */
data class MdblistCode(val code: String, val url: String, val qr: String, val device: String, val expiresInSeconds: Int, val intervalSeconds: Int)

/**
 * MDBList (https://api.mdblist.com/docs/authentication/) in two parts: the account, signed in by
 * code, for lists, the watchlist and watched marks; and the account's API key, for ratings.
 */
class MdblistStore(private val context: Context, private val scope: CoroutineScope) : TrackSource {
    private var profileId: String? = null
    private var key by mutableStateOf<String?>(null)

    /** The API key in use, for the account copy on morivia.app; null when none. */
    val apiKey: String? get() = key
    private var token by mutableStateOf<String?>(null)
    var keyUser by mutableStateOf("")
        private set
    /** The connected account's name, for "Connected as". */
    var userName by mutableStateOf("")
        private set
    private val ratingCache = java.util.concurrent.ConcurrentHashMap<String, List<SiteRating>>()

    /** Whether title pages show the sites' ratings. */
    var ratingsOn by mutableStateOf(true)
        private set
    /** Whether the big picture on Home shows them as well. */
    var ratingsOnHome by mutableStateOf(false)
        private set
    /** The sites the viewer has switched off, from [SITES]. */
    var sitesOff by mutableStateOf(emptySet<String>())
        private set

    override val label = "MDBList"
    val available: Boolean get() = BuildConfig.MDBLIST_ID.isNotBlank()
    override val connected: Boolean get() = token != null
    val keyConnected: Boolean get() = key != null
    val canRate: Boolean get() = key != null || token != null

    private fun prefs(id: String) = context.stored("morivia_mdblist_$id")

    // Whose API key is in use: this profile's, or the first profile's when the key is shared.
    private var keyOwner: String? = null

    /** Loads [id]'s MDBList account, with the API key from [keyFrom] (its own, or the first profile's). */
    fun loadFor(id: String, keyFrom: String = id) {
        profileId = id
        keyOwner = keyFrom
        key = prefs(keyFrom).getString("key", null)
        keyUser = prefs(keyFrom).getString("user", "").orEmpty()
        token = prefs(id).getString("token", null)
        userName = prefs(id).getString("name", "").orEmpty()
        readChoices()
        ratingCache.clear()
    }

    /** Which ratings show and where, as the profile's file has it now: when loaded, and when it came from the account (395). */
    fun readChoices() {
        val p = prefs(profileId ?: return)
        ratingsOn = p.getBoolean("ratings_on", true)
        ratingsOnHome = p.getBoolean("ratings_home", false)
        sitesOff = p.getStringSet("sites_off", emptySet()).orEmpty().toSet()
        siteOrder = ordered(p.getString("sites_order", "").orEmpty().split(','))
    }

    /** True when ratings can be read and the viewer wants them shown. */
    val showsRatings: Boolean get() = canRate && ratingsOn

    fun changeRatingsOn(on: Boolean) {
        ratingsOn = on
        profileId?.let { prefs(it).edit { putBoolean("ratings_on", on) } }
    }

    fun changeRatingsOnHome(on: Boolean) {
        ratingsOnHome = on
        profileId?.let { prefs(it).edit { putBoolean("ratings_home", on) } }
    }

    fun changeSite(id: String, on: Boolean) {
        sitesOff = if (on) sitesOff - id else sitesOff + id
        profileId?.let { prefs(it).edit { putStringSet("sites_off", sitesOff) } }
    }

    /** [found] without the sites the viewer switched off, in the viewer's order. */
    fun shown(found: List<SiteRating>): List<SiteRating> = found.filter { it.id !in sitesOff }.sortedBy { r -> siteOrder.indexOf(r.id) }

    /** The rating sites in the viewer's order: ids from [SITES]. */
    var siteOrder by mutableStateOf(SITES.map { it.first })
        private set

    /** Puts a site first; the rest keep their order. */
    fun moveSiteFirst(id: String) {
        siteOrder = listOf(id) + siteOrder.filter { it != id }
        profileId?.let { prefs(it).edit { putString("sites_order", siteOrder.joinToString(",")) } }
    }

    /** A saved order with unknown ids left out and sites added later put at the end. */
    private fun ordered(saved: List<String>): List<String> {
        val known = SITES.map { it.first }
        val kept = saved.filter { it in known }.distinct()
        return kept + known.filter { it !in kept }
    }

    fun deleteFor(id: String) {
        prefs(id).edit { clear() }
        if (id == profileId) {
            token = null
            userName = ""
            ratingCache.clear()
        }
        if (id == keyOwner) {
            key = null
            keyUser = ""
        }
    }

    /** Forgets only [id]'s own API key, so a profile taking a key of its own starts empty. */
    fun deleteKeyFor(id: String) {
        prefs(id).edit { remove("key").remove("user") }
    }

    /** Signs the account out; the API key stays. */
    /** Told when the viewer disconnects this service (390), so a new connection copies its history once more. */
    var onDisconnect: (() -> Unit)? = null

    fun disconnect() {
        token = null
        userName = ""
        ratingCache.clear()
        profileId?.let { prefs(it).edit { remove("token").remove("refresh").remove("until").remove("name") } }
        onDisconnect?.invoke()
    }

    fun removeKey() {
        key = null
        keyUser = ""
        ratingCache.clear()
        keyOwner?.let { prefs(it).edit { remove("key").remove("user") } }
    }

    /** Checks the API key with MDBList and keeps it. Throws [TrackingRefused] for a wrong key. */
    suspend fun connectKey(entered: String) {
        val (status, text) = send(request(address("user", entered.trim())).build())
        if (status == 401 || status == 403) throw TrackingRefused()
        if (status != 200) error("HTTP $status")
        val name = nameIn(text)
        keyOwner?.let { prefs(it).edit { putString("key", entered.trim()).putString("user", name) } }
        ratingCache.clear()
        key = entered.trim()
        keyUser = name
    }

    suspend fun startCode(): MdblistCode {
        val form = FormBody.Builder().add("client_id", BuildConfig.MDBLIST_ID).add("scope", "write").build()
        val (status, text) = send(request("${ServiceHosts.mdblist}/oauth/device-authorization/".toHttpUrl()).post(form).build())
        if (status != 200) error("HTTP $status")
        val o = JSONObject(text)
        val page = o.optString("verification_uri").ifBlank { "https://mdblist.com/oauth/device/" }
        val code = o.getString("user_code")
        return MdblistCode(
            code = code,
            url = page,
            qr = o.optString("verification_uri_complete").ifBlank { "$page?user_code=$code" },
            device = o.getString("device_code"),
            expiresInSeconds = o.optInt("expires_in", 300),
            intervalSeconds = o.optInt("interval", 5).coerceAtLeast(3),
        )
    }

    /** True once the code is approved. Throws [TrackingRefused] when it never will be. */
    suspend fun checkCode(code: MdblistCode): Boolean {
        val (status, text) = token(
            FormBody.Builder()
                .add("grant_type", "urn:ietf:params:oauth:grant-type:device_code")
                .add("device_code", code.device),
        )
        if (status == 200) {
            val owner = profileId
            keep(JSONObject(text))
            val name = runCatching { nameIn(call("user")) }.getOrDefault("")
            userName = name
            owner?.let { prefs(it).edit { putString("name", name) } }
            return true
        }
        return when (runCatching { JSONObject(text).optString("error") }.getOrDefault("")) {
            "authorization_pending", "slow_down" -> false
            "access_denied", "expired_token", "invalid_client", "unauthorized_client" -> throw TrackingRefused()
            else -> false
        }
    }

    private suspend fun token(form: FormBody.Builder) = send(
        request("${ServiceHosts.mdblist}/oauth/token/".toHttpUrl())
            .post(form.add("client_id", BuildConfig.MDBLIST_ID).build())
            .build(),
    )

    private fun keep(o: JSONObject) {
        val access = o.getString("access_token")
        profileId?.let {
            prefs(it).edit {
                putString("token", access)
                putLong("until", System.currentTimeMillis() + o.optLong("expires_in", 2_592_000) * 1000)
                o.optString("refresh_token").takeIf { r -> r.isNotBlank() }?.let { r -> putString("refresh", r) }
            }
        }
        token = access
    }

    /** The access token, renewed during its last day. */
    private suspend fun access(): String {
        val p = profileId?.let { prefs(it) } ?: error("no profile")
        val current = token ?: error("not connected")
        if (System.currentTimeMillis() < p.getLong("until", 0) - 86_400_000) return current
        val (status, text) = token(FormBody.Builder().add("grant_type", "refresh_token").add("refresh_token", p.getString("refresh", "").orEmpty()))
        if (status != 200) return current
        keep(JSONObject(text))
        return token ?: current
    }

    private fun request(url: HttpUrl) = Request.Builder().url(url).header("User-Agent", MoriviaHttp.USER_AGENT)

    private fun nameIn(text: String) = JSONObject(text).let { it.optString("username").ifBlank { it.optString("name") } }

    private fun address(path: String, apiKey: String) =
        "${ServiceHosts.mdblist}/$path".toHttpUrl().newBuilder().addQueryParameter("apikey", apiKey).build()

    private suspend fun answer(request: Request): String = sendOk(request)

    /** Sends the viewer's score for a title, or takes it away when [stars] is null. */
    suspend fun rate(title: MetaPreview, stars: Int?) {
        val entry = JSONObject().put("ids", JSONObject().put("imdb", title.id))
        if (stars != null) entry.put("rating", stars)
        val body = JSONObject().put(if (title.type == "movie") "movies" else "shows", JSONArray().put(entry))
        call(if (stars != null) "sync/ratings" else "sync/ratings/remove", body)
    }

    /** A call made as the signed-in account. */
    private suspend fun call(path: String, body: JSONObject? = null): String = answer(
        request("${ServiceHosts.mdblist}/$path".toHttpUrl())
            .header("Authorization", "Bearer ${access()}")
            .apply { if (body != null) post(body.asBody()) }
            .build(),
    )

    /** The viewer's lists, except those hidden under Tracking → MDBList features; the Watchlist always. */
    override suspend fun lists(): List<TrackList> {
        val hidden = AppGraph.sources.mdblistHidden
        return listOf(watchlist(context)) + ownLists().filterNot { it.id in hidden }
    }

    /** Every list of the viewer's own on MDBList, the Watchlist left out. */
    suspend fun ownLists(): List<TrackList> {
        return JSONArray(call("lists/user")).objectList().mapNotNull { o ->
            val slug = o.optString("slug")
            val user = o.optString("user_name").ifBlank { userName }
            if (slug.isBlank() || user.isBlank()) null else TrackList("$user/$slug", o.optString("name"))
        }
    }

    override suspend fun items(listId: String): List<MetaPreview> {
        val o = JSONObject(call(if (listId == WATCHLIST) "watchlist/items" else "lists/$listId/items"))
        fun read(name: String, movie: Boolean) = o.optJSONArray(name).objectList().mapNotNull { item ->
            val imdb = item.optString("imdb_id").ifBlank { item.optJSONObject("ids")?.optString("imdb").orEmpty() }
            if (!imdb.startsWith("tt")) null else trackedTitle(imdb, movie, item.optString("title"), item.optInt("release_year"))
        }
        return (read("movies", true) + read("shows", false)).distinctBy { it.id }
    }

    /**
     * What the Library page shows from MDBList, read only (389): the Watchlist and the lists not hidden, each title
     * with when it was listed where MDBList tells it. Any failed request fails the whole read.
     */
    suspend fun libraryTitles(): ServiceLibrary {
        var skipped = 0
        val lists = lists()
        val titles = lists.flatMap { list ->
            val o = JSONObject(call(if (list.id == WATCHLIST) "watchlist/items" else "lists/${list.id}/items"))
            fun read(name: String, movie: Boolean) = o.optJSONArray(name).objectList().mapNotNull { item ->
                val imdb = item.optString("imdb_id").ifBlank { item.optJSONObject("ids")?.optString("imdb").orEmpty() }
                if (!imdb.startsWith("tt")) return@mapNotNull null.also { skipped++ }
                val at = listOf("listed_at", "watchlist_at", "added_at").firstNotNullOfOrNull { k ->
                    item.optString(k).takeIf { it.isNotBlank() && it != "null" }?.let(::isoMillis)?.takeIf { it > 0 }
                }
                ServiceTitle(trackedTitle(imdb, movie, item.optString("title"), item.optInt("release_year")), at)
            }
            read("movies", true) + read("shows", false)
        }
        return ServiceLibrary(titles, skipped, requests = 1 + lists.size)
    }

    /** Every film and episode watched on MDBList, read only (389), with minutes where MDBList gives them. */
    suspend fun watchedMinutes(): Map<String, Int?> {
        val found = HashMap<String, Int?>()
        fun imdbOf(o: JSONObject?) = o?.optJSONObject("ids")?.optString("imdb")?.takeIf { it.startsWith("tt") }
        fun minutes(o: JSONObject?) = o?.optInt("runtime", 0)?.takeIf { it > 0 }
        var query: String? = "limit=1000"
        var pages = 0
        while (query != null && pages++ < 50) {
            val page = JSONObject(call("sync/watched?$query"))
            page.optJSONArray("movies").objectList().forEach { row ->
                val movie = row.optJSONObject("movie")
                imdbOf(movie)?.let { found[it] = minutes(movie) ?: minutes(row) }
            }
            page.optJSONArray("shows").objectList().forEach { row ->
                val show = imdbOf(row.optJSONObject("show")) ?: return@forEach
                val runtime = minutes(row.optJSONObject("show"))
                row.optJSONArray("seasons").objectList().forEach { season ->
                    val number = season.optInt("number", -1)
                    if (number < 0) return@forEach
                    season.optJSONArray("episodes").objectList().forEach { e -> found["$show:$number:${e.optInt("number")}"] = minutes(e) ?: runtime }
                }
            }
            page.optJSONArray("episodes").objectList().forEach { row ->
                val episode = row.optJSONObject("episode") ?: return@forEach
                val show = imdbOf(row.optJSONObject("show") ?: episode.optJSONObject("show")) ?: return@forEach
                val season = episode.optInt("season", -1)
                val number = episode.optInt("number", episode.optInt("episode", 0))
                if (season >= 0 && number > 0) found["$show:$season:$number"] = minutes(episode) ?: minutes(row)
            }
            val paging = page.optJSONObject("pagination") ?: page
            val cursor = paging.optString("next_cursor").takeIf { it.isNotBlank() && it != "null" }
            query = when {
                cursor != null -> "limit=1000&cursor=" + java.net.URLEncoder.encode(cursor, "UTF-8")
                paging.optBoolean("has_more") -> "limit=1000&offset=${paging.optInt("offset") + paging.optInt("limit", 1000)}"
                else -> null
            }
        }
        return found
    }

    override suspend fun watchlist(title: MetaPreview, add: Boolean) {
        val entry = JSONArray().put(JSONObject().put("ids", JSONObject().put("imdb", title.id)))
        val body = JSONObject().put(if (title.type == "movie") "movies" else "shows", entry)
        call(if (add) "watchlist/items/add" else "watchlist/items/remove", body)
    }

    /** Watched films and episodes, and the positions MDBList has saved, for "Sync now". */
    suspend fun history(): TrackHistory {
        val watched = mutableSetOf<String>()
        fun imdbOf(o: JSONObject?) = o?.optJSONObject("ids")?.optString("imdb")?.takeIf { it.startsWith("tt") }
        var query: String? = "limit=1000"
        var pages = 0
        // The list comes in pages; a page says where the next one starts.
        while (query != null && pages++ < 50) {
            val page = JSONObject(call("sync/watched?$query"))
            page.optJSONArray("movies").objectList().forEach { row -> imdbOf(row.optJSONObject("movie"))?.let { watched += it } }
            page.optJSONArray("shows").objectList().forEach { row ->
                val show = imdbOf(row.optJSONObject("show")) ?: return@forEach
                row.optJSONArray("seasons").objectList().forEach { season ->
                    val number = season.optInt("number", -1)
                    if (number < 0) return@forEach
                    season.optJSONArray("episodes").objectList().forEach { e -> watched += "$show:$number:${e.optInt("number")}" }
                }
            }
            page.optJSONArray("episodes").objectList().forEach { row ->
                val episode = row.optJSONObject("episode") ?: return@forEach
                val show = imdbOf(row.optJSONObject("show") ?: episode.optJSONObject("show")) ?: return@forEach
                val season = episode.optInt("season", -1)
                val number = episode.optInt("number", episode.optInt("episode", 0))
                if (season >= 0 && number > 0) watched += "$show:$season:$number"
            }
            val paging = page.optJSONObject("pagination") ?: page
            val cursor = paging.optString("next_cursor").takeIf { it.isNotBlank() && it != "null" }
            query = when {
                cursor != null -> "limit=1000&cursor=" + java.net.URLEncoder.encode(cursor, "UTF-8")
                paging.optBoolean("has_more") -> "limit=1000&offset=${paging.optInt("offset") + paging.optInt("limit", 1000)}"
                else -> null
            }
        }
        return TrackHistory(watched, runCatching { playback() }.getOrDefault(emptyList()))
    }

    /** Paused films and episodes. Entries without a running time are left out: their place is unknown. */
    private suspend fun playback(): List<WatchEntry> = JSONArray(call("sync/playback")).objectList().mapNotNull { row ->
        val episode = row.optJSONObject("episode")
        val movie = row.optJSONObject("movie")
        val show = row.optJSONObject("show") ?: episode?.optJSONObject("show")
        val imdb = (if (episode != null) show else movie)?.optJSONObject("ids")?.optString("imdb")?.takeIf { it.startsWith("tt") }
            ?: return@mapNotNull null
        val minutes = row.optInt("runtime").takeIf { it > 0 } ?: (episode ?: movie)?.optInt("runtime")?.takeIf { it > 0 } ?: return@mapNotNull null
        val name = (if (episode != null) show else movie)?.optString("title").orEmpty()
        val year = (if (episode != null) show else movie)?.optInt("year") ?: 0
        val title = trackedTitle(imdb, episode == null, name, year)
        val season = episode?.optInt("season")
        val number = episode?.let { it.optInt("number", it.optInt("episode", 0)) }
        val duration = minutes * 60_000L
        WatchEntry(
            videoId = if (episode != null) "$imdb:$season:$number" else imdb,
            title = title,
            season = season,
            episode = number,
            videoTitle = episode?.optString("title")?.takeIf { it.isNotBlank() && it != "null" },
            released = null,
            positionMs = (duration * row.optString("progress").toDoubleOrNull().let { it ?: 0.0 } / 100).toLong(),
            durationMs = duration,
            updatedAt = isoMillis(row.optString("paused_at").ifBlank { row.optString("updated_at") }),
        )
    }

    /** Ratings from the sites MDBList collects; empty when not connected or unknown. */
    suspend fun ratings(imdb: String, movie: Boolean): List<SiteRating> {
        if (!canRate || !imdb.startsWith("tt")) return emptyList()
        ratingCache[imdb]?.let { return it }
        // A failed request is not remembered, so the ratings are asked for again next time.
        val found = runCatching {
            val path = "imdb/${if (movie) "movie" else "show"}/$imdb"
            val apiKey = key
            val o = JSONObject(if (apiKey != null) answer(request(address(path, apiKey)).build()) else call(path))
            o.optJSONArray("ratings").objectList().mapNotNull { r ->
                val value = r.optDouble("value", 0.0)
                if (value <= 0) return@mapNotNull null
                val number = if (value % 1.0 == 0.0) value.toInt().toString() else value.toString()
                // Written the way the viewer's language writes a percentage: "79%" in English, "79 %" in Swedish.
                val percent = java.text.NumberFormat.getPercentInstance().apply { maximumFractionDigits = 1 }.format(value / 100)
                when (r.optString("source")) {
                    "imdb" -> SiteRating("imdb", "IMDb", number)
                    "tmdb" -> SiteRating("tmdb", "TMDB", percent)
                    "trakt" -> SiteRating("trakt", "Trakt", percent)
                    "tomatoes" -> SiteRating("tomatoes", "Rotten Tomatoes", percent)
                    "popcorn", "tomatoesaudience" -> SiteRating("popcorn", "Popcornmeter", percent)
                    "metacritic" -> SiteRating("metacritic", "Metacritic", number)
                    "letterboxd" -> SiteRating("letterboxd", "Letterboxd", number)
                    "myanimelist" -> SiteRating("myanimelist", "MyAnimeList", number)
                    else -> null
                }
            }.distinctBy { it.id }.sortedBy { r -> SITES.indexOfFirst { it.first == r.id } }
        }.getOrElse { return emptyList() }
        ratingCache[imdb] = found
        return found
    }

    /** Marks a video watched on MDBList once it has played nearly to the end. */
    fun finished(meta: MetaDetail, video: Video?) {
        if (token == null || !meta.id.startsWith("tt")) return
        val ids = JSONObject().put("imdb", meta.id)
        val body = if (meta.type == "movie") {
            JSONObject().put("movies", JSONArray().put(JSONObject().put("ids", ids)))
        } else {
            val season = video?.season ?: return
            val episode = video.episode ?: return
            val seasons = JSONArray().put(
                JSONObject().put("number", season).put("episodes", JSONArray().put(JSONObject().put("number", episode))),
            )
            JSONObject().put("shows", JSONArray().put(JSONObject().put("ids", ids).put("seasons", seasons)))
        }
        scope.launch { runCatching { call("sync/watched", body) } }
    }

    companion object {
        /** The rating sites, in the order they are listed and shown: id to name. */
        val SITES = listOf(
            "imdb" to "IMDb",
            "tmdb" to "TMDB",
            "tomatoes" to "Rotten Tomatoes",
            "metacritic" to "Metacritic",
            "trakt" to "Trakt",
            "letterboxd" to "Letterboxd",
            "popcorn" to "Popcornmeter",
            "myanimelist" to "MyAnimeList",
        )
    }
}
