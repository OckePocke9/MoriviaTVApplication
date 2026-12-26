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

    /** The profiles' copies of their Simkl libraries (396), kept apart; only the open profile's stays in memory. */
    private val looks = HashMap<String, SimklLook>()
    private var look: SimklLook? = null

    /** When Simkl last answered for the open profile, since the app was started; 0 when it has not. */
    val lookedAt: Long get() = look?.lookedAt ?: 0L

    private fun lookFor(id: String, auth: String): SimklLook = looks.getOrPut(id) {
        SimklLook(
            scope = scope,
            calls = object : SimklCalls {
                override suspend fun text(path: String) = call(path, null, auth)
                override suspend fun rows(path: String, take: (String, JSONObject) -> Unit) = readRows(path, auth, take)
            },
            folder = context.filesDir,
            id = id,
            recall = { prefs(id).getString(KEY_LOOK, null) },
            remember = { prefs(id).edit { putString(KEY_LOOK, it) } },
            log = { android.util.Log.i("MoriviaTracking", "Simkl: $it") },
        )
    }

    /** What is kept on this TV of [id]'s Simkl library goes, also what is still being read. */
    private fun forgetCopy(id: String) {
        looks.remove(id)?.forget() ?: SimklLook.delete(context.filesDir, id)
        if (id == profileId) look = null
        java.io.File(context.filesDir, "simkl_watched_$id.txt").delete()
    }

    fun loadFor(id: String) {
        profileId = id
        val auth = prefs(id).getString(KEY_TOKEN, null)
        token = auth
        userName = prefs(id).getString(KEY_NAME, "").orEmpty()
        look = auth?.let { lookFor(id, it) }
        looks.values.forEach { if (it !== look) it.rest() }
        // The marks kept before 396: the copy has them all.
        if (prefs(id).contains(KEY_ACTIVITY) || prefs(id).contains(KEY_LIBRARY_ACTIVITY)) {
            prefs(id).edit { remove(KEY_ACTIVITY).remove(KEY_LIBRARY_ACTIVITY) }
            scope.launch(Dispatchers.IO) { java.io.File(context.filesDir, "simkl_watched_$id.txt").delete() }
        }
    }

    fun deleteFor(id: String) {
        forgetCopy(id)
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
        profileId?.let {
            forgetCopy(it)
            prefs(it).edit { remove(KEY_TOKEN).remove(KEY_NAME).remove(KEY_LOOK) }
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

    /**
     * Paused films and episodes, asked for only when Simkl says they have changed (396). Entries without a running time
     * are left out: their place is unknown.
     */
    suspend fun playback(): List<WatchEntry> {
        val text = library().playback()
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
        profileId?.let {
            // Maybe another account than before: its library is read anew, at once.
            forgetCopy(it)
            prefs(it).edit { putString(KEY_TOKEN, received).remove(KEY_LOOK) }
            look = lookFor(it, received)
        }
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
        val told = look
        scope.launch(Dispatchers.IO) {
            runCatching {
                val request = Request.Builder()
                    .url(address("scrobble/$sent"))
                    .header("Authorization", "Bearer $auth")
                    .header("simkl-api-key", BuildConfig.SIMKL_ID)
                    .post(body.toString().toRequestBody("application/json".toMediaType()))
                    .build()
                MoriviaHttp.client.newCall(request).execute().close()
                if (finished) told?.soon()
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

    private fun library(): SimklLook = look ?: error("not connected")

    /**
     * Everything the account has marked watched, from the copy on this TV (396); [atOnce] asks Simkl first in any case
     * and fails when it does not answer.
     */
    suspend fun history(atOnce: Boolean = false): TrackHistory {
        val copy = library().copy(atOnce)
        return TrackHistory(withContext(Dispatchers.Default) { copy.watched() }, emptyList())
    }

    /**
     * Everything on the viewer's five Simkl lists, read only (389), as the Library page shows it (anime keep the id
     * the viewer chose), each with when it was put on the list or last watched. Fails when Simkl was never read whole.
     */
    suspend fun libraryTitles(): ServiceLibrary {
        val from = library()
        val before = from.asked
        val copy = from.copy()
        val anime = AppGraph.settings.animeId
        return withContext(Dispatchers.Default) { copy.library(anime, requests = from.asked - before) }
    }

    /** Every film and episode watched on Simkl (389), with the running time Simkl gives for the film or series where it gives one. */
    suspend fun watchedMinutes(): Map<String, Int?> {
        val copy = library().copy()
        return withContext(Dispatchers.Default) { copy.minutes() }
    }

    /** One of Simkl's answers with titles, read as a stream, so even thousands of series never sit in memory as text. */
    private suspend fun readRows(path: String, auth: String, take: (String, JSONObject) -> Unit) = withContext(Dispatchers.IO) {
        MoriviaHttp.client.newCall(request(path, auth)).execute().use { response ->
            if (response.code == 400 && response.body.string().contains("max_items")) throw SimklTooMuch()
            if (!response.isSuccessful) throw ServiceRefused(response.code, retryAfterOf(response.header("Retry-After")))
            SimklAnswer.rows(response.body.charStream(), take)
            Unit
        }
    }

    override suspend fun items(listId: String): List<MetaPreview> {
        val copy = library().copy()
        val anime = AppGraph.settings.animeId
        return withContext(Dispatchers.Default) { copy.cards(listId, anime) }
    }

    override suspend fun watchlist(title: MetaPreview, add: Boolean) {
        if (add) return moveTo(title, SimklCopy.PLAN)
        val entry = JSONObject().put("ids", JSONObject().put("imdb", title.id))
        val from = library()
        val answer = call("sync/history/remove", JSONObject().put(if (title.type == "movie") "movies" else "shows", JSONArray().put(entry)))
        val lost = runCatching { SimklPlaced.notFound(JSONObject(answer), title) }.getOrDefault(false)
        from.changed { if (lost) it else it.without(title) }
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
        val from = library()
        val answer = call("sync/add-to-list", JSONObject().put(if (title.type == "movie") "movies" else "shows", JSONArray().put(entry)))
        val placed = SimklPlaced.of(answer, title, listId)
        val at = System.currentTimeMillis()
        from.changed { if (placed == null) it else it.placed(title, placed, at) }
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

    private suspend fun call(path: String, body: JSONObject? = null, auth: String = token ?: error("not connected")): String = withContext(Dispatchers.IO) {
        MoriviaHttp.client.newCall(request(path, auth, body)).execute().use { response ->
            if (!response.isSuccessful) throw ServiceRefused(response.code, retryAfterOf(response.header("Retry-After")))
            response.body?.string().orEmpty()
        }
    }

    private fun request(path: String, auth: String, body: JSONObject? = null) = Request.Builder().url(address(path))
        .header("Authorization", "Bearer $auth")
        .header("simkl-api-key", BuildConfig.SIMKL_ID)
        .apply { if (body != null) post(body.toString().toRequestBody("application/json".toMediaType())) }
        .build()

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
        /** When Simkl was last asked and how long it is then left alone (396), see [SimklPace]. */
        const val KEY_LOOK = "simkl_look"
        /** Kept before 396; only removed now. */
        const val KEY_ACTIVITY = "simkl_activity"
        const val KEY_LIBRARY_ACTIVITY = "simkl_library_activity"
    }
}
