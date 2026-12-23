package com.morivia.tv.data

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import com.morivia.tv.AppGraph
import com.morivia.tv.BuildConfig
import com.morivia.tv.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/** A code to enter on Simkl's page so this TV may use the account. */
data class SimklPin(val code: String, val url: String, val expiresInSeconds: Int, val intervalSeconds: Int)

/** The profile's Simkl account (https://simkl.docs.apiary.io): connect by PIN, then report what is watched. */
class SimklStore(private val context: Context, private val scope: CoroutineScope) : TrackSource {
    private var profileId: String? = null
    private var token by mutableStateOf<String?>(null)

    val available: Boolean get() = BuildConfig.SIMKL_ID.isNotBlank()
    override val label = "Simkl"
    override val connected: Boolean get() = token != null

    private fun prefs(id: String) = context.getSharedPreferences("morivia_tracking_$id", Context.MODE_PRIVATE)

    /** The connected account's name, for "Connected as"; empty until Simkl has told it. */
    var userName by mutableStateOf("")
        private set

    fun loadFor(id: String) {
        profileId = id
        token = prefs(id).getString(KEY_TOKEN, null)
        userName = prefs(id).getString(KEY_NAME, "").orEmpty()
    }

    fun deleteFor(id: String) {
        prefs(id).edit { clear() }
        java.io.File(context.filesDir, "simkl_watched_$id.txt").delete()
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
        profileId?.let {
            prefs(it).edit { remove(KEY_TOKEN).remove(KEY_NAME).remove(KEY_ACTIVITY).remove(KEY_LIBRARY_ACTIVITY) }
            java.io.File(context.filesDir, "simkl_watched_$it.txt").delete()
        }
        onDisconnect?.invoke()
    }

    /** Asks Simkl for the account's name once it is not known yet. */
    suspend fun refreshName() {
        if (token == null || userName.isNotBlank()) return
        val owner = profileId
        val user = JSONObject(call("users/settings", JSONObject())).optJSONObject("user") ?: return
        val name = user.optString("name").takeIf { it.isNotBlank() && it != "null" } ?: return
        if (owner != profileId) return
        userName = name
        owner?.let { prefs(it).edit { putString(KEY_NAME, name) } }
    }

    /** Paused films and episodes. Entries without a running time are left out: their place is unknown. */
    suspend fun playback(): List<WatchEntry> {
        val text = call("sync/playback")
        if (!text.trimStart().startsWith("[")) return emptyList()
        return JSONArray(text).objectList().mapNotNull { row ->
            val episode = row.optJSONObject("episode")
            val parent = (if (episode != null) row.optJSONObject("show") else row.optJSONObject("movie")) ?: return@mapNotNull null
            val imdb = parent.optJSONObject("ids")?.optString("imdb")?.takeIf { it.startsWith("tt") } ?: return@mapNotNull null
            val minutes = (episode?.optInt("runtime") ?: 0).takeIf { it > 0 } ?: parent.optInt("runtime").takeIf { it > 0 }
                ?: return@mapNotNull null
            val season = episode?.optInt("season")
            val number = episode?.let { it.optInt("number", it.optInt("episode", 0)) }
            val duration = minutes * 60_000L
            WatchEntry(
                videoId = if (episode != null) "$imdb:$season:$number" else imdb,
                title = trackedTitle(imdb, episode == null, parent.optString("title"), parent.optInt("year")),
                season = season,
                episode = number,
                videoTitle = episode?.optString("title")?.takeIf { it.isNotBlank() && it != "null" },
                released = null,
                positionMs = (duration * row.optDouble("progress", 0.0) / 100).toLong(),
                durationMs = duration,
                updatedAt = isoMillis(row.optString("paused_at")),
            )
        }
    }

    suspend fun startPin(): SimklPin {
        val o = get("oauth/pin")
        val code = o.optString("user_code")
        if (code.isBlank()) error("no code")
        return SimklPin(
            code = code,
            url = o.optString("verification_url").ifBlank { "https://simkl.com/pin" },
            expiresInSeconds = o.optInt("expires_in", 900),
            intervalSeconds = o.optInt("interval", 5).coerceAtLeast(3),
        )
    }

    /** True once the viewer has approved the code; the account is then connected. */
    suspend fun checkPin(pin: SimklPin): Boolean {
        val o = get("oauth/pin/${pin.code}")
        val received = o.optString("access_token")
        if (received.isBlank()) return false
        token = received
        profileId?.let { prefs(it).edit { putString(KEY_TOKEN, received).remove(KEY_ACTIVITY) } }
        return true
    }

    /** Plays the viewer chose to count again on Simkl (Track rewatches: Semi-automatic), by video id. */
    private val rewatchChosen = java.util.Collections.synchronizedSet(mutableSetOf<String>())


    fun chooseRewatch(videoId: String, count: Boolean) {
        if (count) rewatchChosen += videoId else rewatchChosen -= videoId
    }

    /**
     * How far a play has come, in percent, for Simkl: a natural end, or a stop inside the end credits,
     * counts as all of it.
     */
    fun progressOf(videoId: String, positionMs: Long, lengthMs: Long): Float {
        if (lengthMs <= 0) return 0f
        if (positionMs >= lengthMs - END_SLACK_MS || EndCredits.reached(videoId, positionMs)) return 100f
        return (positionMs * 100f / lengthMs).coerceIn(0f, 100f)
    }

    /**
     * Reports playback: action is "start", "pause" or "stop". A stop below the profile's watched threshold
     * is sent as a pause, so Simkl keeps the place but marks nothing watched; at or past it Simkl marks the
     * video watched. With Track rewatches a finished play of something already watched counts again.
     * Titles without an IMDb id are left out.
     */
    fun scrobble(action: String, meta: MetaDetail, video: Video?, positionMs: Long, lengthMs: Long) {
        val auth = token ?: return
        if (!meta.id.startsWith("tt")) return
        val videoId = video?.id ?: meta.id
        val percent = progressOf(videoId, positionMs, lengthMs)
        val settings = AppGraph.settings
        val finished = action == "stop" && percent >= settings.simklThreshold
        val sent = if (action == "stop" && !finished) "pause" else action
        val ids = JSONObject().put("ids", JSONObject().put("imdb", meta.id))
        val body = JSONObject().put("progress", percent.toDouble())
        if (finished) {
            val again = when (settings.simklRewatch) {
                ProfileSettings.REWATCH_AUTO -> true
                ProfileSettings.REWATCH_SEMI -> videoId in rewatchChosen
                else -> false
            }
            if (again) body.put("allow_rewatch", true)
            rewatchChosen -= videoId
        }
        if (meta.type == "movie") {
            body.put("movie", ids)
        } else {
            val season = video?.season ?: return
            val episode = video.episode ?: return
            body.put("show", ids).put("episode", JSONObject().put("season", season).put("number", episode))
        }
        scope.launch(Dispatchers.IO) {
            runCatching {
                val request = Request.Builder()
                    .url(address("scrobble/$sent"))
                    .header("Authorization", "Bearer $auth")
                    .header("simkl-api-key", BuildConfig.SIMKL_ID)
                    .post(body.toString().toRequestBody("application/json".toMediaType()))
                    .build()
                MoriviaHttp.client.newCall(request).execute().close()
            }
        }
    }

    override suspend fun lists(): List<TrackList> {
        val texts = AppLanguage.texts(context)
        return listOf(
            TrackList("plantowatch", texts.getString(R.string.list_plan_to_watch)),
            TrackList("watching", texts.getString(R.string.list_watching)),
            TrackList("hold", texts.getString(R.string.list_on_hold)),
            TrackList("completed", texts.getString(R.string.list_completed)),
            TrackList("dropped", texts.getString(R.string.list_dropped)),
        )
    }

    /**
     * Everything the account has marked watched. Simkl's activity time is asked first: when nothing changed since the
     * last read, the marks kept on the TV are used, so a large library is not fetched again every hour. When it is
     * fetched, each answer is read as a stream, row by row, so even thousands of series never sit in memory as text.
     */
    suspend fun history(): TrackHistory = withContext(Dispatchers.IO) {
        val owner = profileId ?: error("no profile")
        val kept = java.io.File(context.filesDir, "simkl_watched_$owner.txt")
        val activity = runCatching { JSONObject(call("sync/activities")).optString("all") }.getOrDefault("")
        val p = prefs(owner)
        if (activity.isNotBlank() && activity == p.getString(KEY_ACTIVITY, null) && kept.exists()) {
            return@withContext TrackHistory(kept.readLines().filter { it.isNotBlank() }.toSet(), emptyList())
        }
        val watched = HashSet<String>()
        for (kind in listOf("movies", "shows", "anime")) {
            stream("sync/all-items/$kind/?extended=full") { reader -> readItems(reader, kind, watched) }
        }
        if (owner == profileId) {
            kept.writeText(watched.joinToString("\n"))
            p.edit { putString(KEY_ACTIVITY, activity) }
        }
        TrackHistory(watched, emptyList())
    }

    /**
     * Everything on the viewer's five Simkl lists, read only (389), as the Library page shows it (anime keep the id
     * the viewer chose), each with when it was put on the list or last watched. Any failed request fails the read.
     */
    suspend fun libraryTitles(): ServiceLibrary {
        // As Simkl asks: its activities first, and the three full lists only when something changed since the last
        // whole read (one call instead of four, and nothing taken twice).
        val owner = profileId
        val activity = JSONObject(call("sync/activities")).optString("all")
        if (activity.isNotBlank() && owner != null && activity == prefs(owner).getString(KEY_LIBRARY_ACTIVITY, null)) {
            return ServiceLibrary(emptyList(), 0, requests = 1)
        }
        var skipped = 0
        val titles = listOf("movies", "shows", "anime").flatMap { kind ->
            val text = call("sync/all-items/$kind/").trim()
            // Simkl answers an empty list with nothing, "null", "[]" or "{}"; an object is read; anything else (a web
            // page, a cut-off answer) fails the whole read, so nothing half-understood is brought in.
            val rows = when {
                text.isEmpty() || text == "null" || text == "[]" || text == "{}" -> emptyList()
                text.startsWith("{") -> JSONObject(text).optJSONArray(kind).objectList()
                else -> error("not JSON")
            }
            rows.mapNotNull { row ->
                val item = row.optJSONObject("movie") ?: row.optJSONObject("show") ?: return@mapNotNull null
                val ids = item.optJSONObject("ids")
                val imdb = ids?.optString("imdb").orEmpty()
                val id = if (kind == "anime") animeId(ids) else imdb
                if (id.isBlank() || (id == imdb && !imdb.startsWith("tt"))) return@mapNotNull null.also { skipped++ }
                val base = trackedTitle(id, kind == "movies", item.optString("title"), item.optInt("year"))
                val title = if (imdb.startsWith("tt")) base.copy(poster = posterFor(imdb))
                else base.copy(poster = item.optString("poster").takeIf { it.isNotBlank() && it != "null" }?.let { "https://simkl.in/posters/${it}_m.webp" })
                val at = listOf("added_to_watchlist_at", "last_watched_at").firstNotNullOfOrNull { k ->
                    row.optString(k).takeIf { it.isNotBlank() && it != "null" }?.let(::isoMillis)?.takeIf { it > 0 }
                }
                ServiceTitle(title, at)
            }
        }
        if (owner != null && owner == profileId && activity.isNotBlank()) prefs(owner).edit { putString(KEY_LIBRARY_ACTIVITY, activity) }
        return ServiceLibrary(titles, skipped, requests = 4)
    }

    /**
     * Every film and episode watched on Simkl, read only (389), with the running time Simkl gives for the film or
     * series where it gives one. Read as a stream, as [history] is.
     */
    suspend fun watchedMinutes(): Map<String, Int?> = withContext(Dispatchers.IO) {
        val found = HashMap<String, Int?>()
        for (kind in listOf("movies", "shows", "anime")) {
            stream("sync/all-items/$kind/?extended=full") { reader ->
                reader.beginObject()
                while (reader.hasNext()) {
                    if (reader.nextName() != kind || reader.peek() != android.util.JsonToken.BEGIN_ARRAY) {
                        reader.skipValue()
                        continue
                    }
                    reader.beginArray()
                    while (reader.hasNext()) readMinutesRow(reader, kind == "movies", found)
                    reader.endArray()
                }
                reader.endObject()
            }
        }
        found
    }

    private fun readMinutesRow(reader: android.util.JsonReader, movie: Boolean, found: MutableMap<String, Int?>) {
        if (reader.peek() != android.util.JsonToken.BEGIN_OBJECT) return reader.skipValue()
        var status = ""
        var imdb = ""
        var runtime: Int? = null
        val episodes = ArrayList<String>()
        reader.beginObject()
        while (reader.hasNext()) {
            when (reader.nextName()) {
                "status" -> status = reader.stringOrNull().orEmpty()
                "runtime" -> runtime = reader.intOrNull()?.takeIf { it > 0 } ?: runtime
                "movie", "show" -> {
                    if (reader.peek() != android.util.JsonToken.BEGIN_OBJECT) { reader.skipValue(); continue }
                    reader.beginObject()
                    while (reader.hasNext()) {
                        when (reader.nextName()) {
                            "ids" -> {
                                if (reader.peek() != android.util.JsonToken.BEGIN_OBJECT) { reader.skipValue(); continue }
                                reader.beginObject()
                                while (reader.hasNext()) {
                                    if (reader.nextName() == "imdb") imdb = reader.stringOrNull().orEmpty() else reader.skipValue()
                                }
                                reader.endObject()
                            }
                            "runtime" -> runtime = reader.intOrNull()?.takeIf { it > 0 } ?: runtime
                            else -> reader.skipValue()
                        }
                    }
                    reader.endObject()
                }
                "seasons" -> readSeasons(reader, episodes)
                else -> reader.skipValue()
            }
        }
        reader.endObject()
        if (!imdb.startsWith("tt")) return
        if (movie) {
            if (status == "completed") found[imdb] = runtime
        } else {
            episodes.forEach { found["$imdb:$it"] = runtime }
        }
    }

    /** Reads one all-items answer: {"movies"|"shows"|"anime": [ {status, movie|show: {ids: {imdb}}, seasons: [...]} ]}. */
    private fun readItems(reader: android.util.JsonReader, kind: String, watched: MutableSet<String>) {
        if (reader.peek() != android.util.JsonToken.BEGIN_OBJECT) return reader.skipValue()
        reader.beginObject()
        while (reader.hasNext()) {
            if (reader.nextName() != kind || reader.peek() != android.util.JsonToken.BEGIN_ARRAY) {
                reader.skipValue()
                continue
            }
            reader.beginArray()
            while (reader.hasNext()) readRow(reader, kind == "movies", watched)
            reader.endArray()
        }
        reader.endObject()
    }

    private fun readRow(reader: android.util.JsonReader, movie: Boolean, watched: MutableSet<String>) {
        if (reader.peek() != android.util.JsonToken.BEGIN_OBJECT) return reader.skipValue()
        var status = ""
        var imdb = ""
        val episodes = ArrayList<String>()
        reader.beginObject()
        while (reader.hasNext()) {
            when (reader.nextName()) {
                "status" -> status = reader.stringOrNull().orEmpty()
                "movie", "show" -> imdb = readImdb(reader)
                "seasons" -> readSeasons(reader, episodes)
                else -> reader.skipValue()
            }
        }
        reader.endObject()
        if (!imdb.startsWith("tt")) return
        if (movie) {
            if (status == "completed") watched += imdb
        } else {
            episodes.forEach { watched += "$imdb:$it" }
        }
    }

    private fun readImdb(reader: android.util.JsonReader): String {
        if (reader.peek() != android.util.JsonToken.BEGIN_OBJECT) return "".also { reader.skipValue() }
        var imdb = ""
        reader.beginObject()
        while (reader.hasNext()) {
            if (reader.nextName() == "ids" && reader.peek() == android.util.JsonToken.BEGIN_OBJECT) {
                reader.beginObject()
                while (reader.hasNext()) {
                    if (reader.nextName() == "imdb") imdb = reader.stringOrNull().orEmpty() else reader.skipValue()
                }
                reader.endObject()
            } else {
                reader.skipValue()
            }
        }
        reader.endObject()
        return imdb
    }

    /** Seasons as "season:episode" pairs. */
    private fun readSeasons(reader: android.util.JsonReader, out: MutableList<String>) {
        if (reader.peek() != android.util.JsonToken.BEGIN_ARRAY) return reader.skipValue()
        reader.beginArray()
        while (reader.hasNext()) {
            if (reader.peek() != android.util.JsonToken.BEGIN_OBJECT) {
                reader.skipValue()
                continue
            }
            var number = 1
            val inSeason = ArrayList<Int>()
            reader.beginObject()
            while (reader.hasNext()) {
                when (reader.nextName()) {
                    "number" -> number = reader.intOrNull() ?: 1
                    "episodes" -> {
                        if (reader.peek() != android.util.JsonToken.BEGIN_ARRAY) {
                            reader.skipValue()
                        } else {
                            reader.beginArray()
                            while (reader.hasNext()) {
                                if (reader.peek() != android.util.JsonToken.BEGIN_OBJECT) {
                                    reader.skipValue()
                                    continue
                                }
                                reader.beginObject()
                                while (reader.hasNext()) {
                                    if (reader.nextName() == "number") reader.intOrNull()?.let(inSeason::add) else reader.skipValue()
                                }
                                reader.endObject()
                            }
                            reader.endArray()
                        }
                    }
                    else -> reader.skipValue()
                }
            }
            reader.endObject()
            inSeason.forEach { out += "$number:$it" }
        }
        reader.endArray()
    }

    private fun android.util.JsonReader.stringOrNull(): String? =
        if (peek() == android.util.JsonToken.NULL) null.also { nextNull() } else if (peek() == android.util.JsonToken.STRING || peek() == android.util.JsonToken.NUMBER) nextString() else null.also { skipValue() }

    private fun android.util.JsonReader.intOrNull(): Int? =
        if (peek() == android.util.JsonToken.NUMBER) runCatching { nextInt() }.getOrNull() else null.also { skipValue() }

    /** Reads an answer as a stream; an answer that is not JSON (Simkl sends "null" for an empty list) is skipped. */
    private suspend fun stream(path: String, read: (android.util.JsonReader) -> Unit) = withContext(Dispatchers.IO) {
        val auth = token ?: error("not connected")
        val request = Request.Builder().url(address(path))
            .header("Authorization", "Bearer $auth")
            .header("simkl-api-key", BuildConfig.SIMKL_ID)
            .build()
        MoriviaHttp.client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw ServiceRefused(response.code, retryAfterOf(response.header("Retry-After")))
            val body = response.body ?: return@use
            android.util.JsonReader(body.charStream()).use { reader ->
                reader.isLenient = true
                // An object is read; Simkl's empty answers ("null", "[]") are nothing; anything else (a web page) fails.
                when (reader.peek()) {
                    android.util.JsonToken.BEGIN_OBJECT -> read(reader)
                    android.util.JsonToken.NULL -> Unit
                    android.util.JsonToken.BEGIN_ARRAY -> { reader.beginArray(); if (reader.hasNext()) error("not understood"); reader.endArray() }
                    else -> error("not understood")
                }
            }
        }
    }

    /** The id an anime goes by, in the order the viewer prefers; add-ons for anime may want MAL or Kitsu ids. */
    private fun animeId(ids: JSONObject?): String {
        val imdb = ids?.optString("imdb").orEmpty()
        val prefix = AppGraph.settings.animeId
        if (prefix != ProfileSettings.ANIME_IMDB) {
            val other = ids?.optString(prefix).orEmpty()
            if (other.isNotBlank() && other != "null") return "$prefix:$other"
        }
        return imdb
    }

    override suspend fun items(listId: String): List<MetaPreview> = listOf("movies", "shows", "anime").flatMap { kind ->
        val text = call("sync/all-items/$kind/$listId")
        val rows = if (text.trimStart().startsWith("{")) JSONObject(text).optJSONArray(kind).objectList() else emptyList()
        rows.mapNotNull { row ->
            val item = row.optJSONObject("movie") ?: row.optJSONObject("show") ?: return@mapNotNull null
            val ids = item.optJSONObject("ids")
            val imdb = ids?.optString("imdb").orEmpty()
            val id = if (kind == "anime") animeId(ids) else imdb
            if (id.isBlank() || (id == imdb && !imdb.startsWith("tt"))) return@mapNotNull null
            val title = trackedTitle(id, kind == "movies", item.optString("title"), item.optInt("year"))
            if (imdb.startsWith("tt")) title.copy(poster = posterFor(imdb)) else title.copy(poster = item.optString("poster").takeIf { it.isNotBlank() && it != "null" }?.let { "https://simkl.in/posters/${it}_m.webp" })
        }
    }.distinctBy { it.id }

    override suspend fun watchlist(title: MetaPreview, add: Boolean) {
        val entry = JSONObject().put("ids", JSONObject().put("imdb", title.id))
        if (add) entry.put("to", "plantowatch")
        val body = JSONObject().put(if (title.type == "movie") "movies" else "shows", JSONArray().put(entry))
        call(if (add) "sync/add-to-list" else "sync/history/remove", body)
    }

    suspend fun rate(title: MetaPreview, stars: Int?) {
        val entry = JSONObject().put("ids", JSONObject().put("imdb", title.id))
        if (stars != null) entry.put("rating", stars)
        val body = JSONObject().put(if (title.type == "movie") "movies" else "shows", JSONArray().put(entry))
        call(if (stars != null) "sync/ratings" else "sync/ratings/remove", body)
    }

    /** Puts a title on one of Simkl's own lists, such as Watching or Dropped. */
    suspend fun moveTo(title: MetaPreview, listId: String) {
        val entry = JSONObject().put("ids", JSONObject().put("imdb", title.id)).put("to", listId)
        call("sync/add-to-list", JSONObject().put(if (title.type == "movie") "movies" else "shows", JSONArray().put(entry)))
    }

    private fun kind(type: String) = if (type == "movie") "movies" else "tv"

    /** What viewers of this title also liked, as Simkl lists it. Needs no account. */
    suspend fun related(type: String, imdb: String): List<MetaPreview> {
        if (!available || !imdb.startsWith("tt")) return emptyList()
        return try {
            val found = withContext(Dispatchers.IO) {
                MoriviaHttp.client.newCall(Request.Builder().url(address("search/id").newBuilder().addQueryParameter("imdb", imdb).build()).build())
                    .execute().use { if (it.isSuccessful) it.body?.string().orEmpty() else "" }
            }
            val id = if (found.trimStart().startsWith("[")) {
                JSONArray(found).objectList().firstOrNull()?.optJSONObject("ids")?.optLong("simkl") ?: 0L
            } else {
                0L
            }
            if (id <= 0) return emptyList()
            get("${kind(type)}/$id", full = true).optJSONArray("users_recommendations").objectList().mapNotNull { o ->
                val other = o.optJSONObject("ids")?.optLong("simkl") ?: 0L
                val name = o.optString("title")
                if (other <= 0 || name.isBlank()) return@mapNotNull null
                val poster = o.optString("poster").takeIf { it.isNotBlank() && it != "null" }
                MetaPreview(
                    id = "simkl:$other",
                    type = type,
                    name = name,
                    poster = poster?.let { "https://simkl.in/posters/${it}_m.webp" },
                    releaseInfo = o.optInt("year").takeIf { it > 0 }?.toString(),
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        }
    }

    /** The IMDb id behind one of Simkl's titles, so add-ons understand it. */
    suspend fun imdbId(type: String, id: String): String? = try {
        get("${kind(type)}/${id.removePrefix("simkl:")}", full = true).optJSONObject("ids")?.optString("imdb")?.takeIf { it.startsWith("tt") }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    private suspend fun call(path: String, body: JSONObject? = null): String = withContext(Dispatchers.IO) {
        val auth = token ?: error("not connected")
        val request = Request.Builder().url(address(path))
            .header("Authorization", "Bearer $auth")
            .header("simkl-api-key", BuildConfig.SIMKL_ID)
            .apply { if (body != null) post(body.toString().toRequestBody("application/json".toMediaType())) }
            .build()
        MoriviaHttp.client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw ServiceRefused(response.code, retryAfterOf(response.header("Retry-After")))
            response.body?.string().orEmpty()
        }
    }

    private fun address(path: String) = "${ServiceHosts.simkl}/$path".toHttpUrl().newBuilder()
        .addQueryParameter("client_id", BuildConfig.SIMKL_ID)
        .addQueryParameter("app-name", "Morivia")
        .addQueryParameter("app-version", BuildConfig.VERSION_NAME)
        .build()

    private suspend fun get(path: String, full: Boolean = false): JSONObject = withContext(Dispatchers.IO) {
        val url = address(path).newBuilder().apply { if (full) addQueryParameter("extended", "full") }.build()
        MoriviaHttp.client.newCall(Request.Builder().url(url).build()).execute().use { response ->
            if (!response.isSuccessful) error("HTTP ${response.code}")
            JSONObject(response.body?.string().orEmpty())
        }
    }

    private companion object {
        const val KEY_TOKEN = "simkl_token"

        /** A stop this close to the end is a natural end. */
        private const val END_SLACK_MS = 3_000L
        const val KEY_NAME = "simkl_name"
        const val KEY_ACTIVITY = "simkl_activity"
        /** Simkl's activity time at the last whole library read for the import (389). */
        const val KEY_LIBRARY_ACTIVITY = "simkl_library_activity"
    }
}
