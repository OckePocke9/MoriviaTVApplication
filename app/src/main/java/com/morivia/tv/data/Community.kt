package com.morivia.tv.data

import com.morivia.tv.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

/** One viewer's comment or review of a title or episode. */
data class TitleComment(
    val id: Long,
    val user: String,
    val text: String,
    val spoiler: Boolean,
    val review: Boolean,
    val likes: Int,
    /** The writer's own score from 1 to 10, when they gave one. */
    val stars: Int?,
    val date: String,
)

/**
 * What Trakt tells anyone about a title, without an account (https://trakt.docs.apiary.io):
 * comments, related titles and the rating of every episode.
 */
object TraktPublic {
    val available: Boolean get() = BuildConfig.TRAKT_ID.isNotBlank()

    private val ratingCache = java.util.concurrent.ConcurrentHashMap<String, Map<Int, Map<Int, Double>>>()

    private fun kind(type: String) = if (type == "movie") "movies" else "shows"

    private suspend fun array(path: String): List<JSONObject> = withContext(Dispatchers.IO) {
        val request = Request.Builder().url("https://api.trakt.tv/$path")
            .header("User-Agent", MoriviaHttp.USER_AGENT)
            .header("trakt-api-version", "2")
            .header("trakt-api-key", BuildConfig.TRAKT_ID)
            .build()
        MoriviaHttp.client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) error("HTTP ${response.code}")
            JSONArray(response.body?.string().orEmpty()).objectList()
        }
    }

    /** Comments are Markdown; shown as plain text, a link keeps its words and loses its address. */
    private fun plain(text: String) = text
        .replace(Regex("""\[([^\]]*)\]\(\s*[^)]*\)"""), "$1")
        .replace(Regex("""\*\*|__"""), "")

    /** The most liked comments, or null when Trakt did not answer. */
    suspend fun comments(type: String, imdb: String, season: Int? = null, episode: Int? = null): List<TitleComment>? {
        if (!available || !imdb.startsWith("tt")) return emptyList()
        val place = if (season != null && episode != null) "shows/$imdb/seasons/$season/episodes/$episode" else "${kind(type)}/$imdb"
        return try {
            array("$place/comments/likes?limit=30").mapNotNull { o ->
                val text = plain(o.optString("comment").replace("[spoiler]", "").replace("[/spoiler]", "")).trim()
                if (text.isEmpty()) return@mapNotNull null
                val user = o.optJSONObject("user")
                val stars = (o.optJSONObject("user_stats")?.optInt("rating") ?: o.optInt("user_rating")).takeIf { it in 1..10 }
                TitleComment(
                    id = o.optLong("id"),
                    user = user?.optString("name").orEmpty().ifBlank { user?.optString("username").orEmpty() },
                    text = text,
                    spoiler = o.optBoolean("spoiler") || o.optString("comment").contains("[spoiler]"),
                    review = o.optBoolean("review"),
                    likes = o.optInt("likes"),
                    stars = stars,
                    date = o.optString("created_at").take(10),
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    suspend fun related(type: String, imdb: String): List<MetaPreview> {
        if (!available || !imdb.startsWith("tt")) return emptyList()
        return try {
            array("${kind(type)}/$imdb/related?limit=20").mapNotNull { o ->
                val id = o.optJSONObject("ids")?.optString("imdb").orEmpty()
                if (!id.startsWith("tt")) null else trackedTitle(id, type == "movie", o.optString("title"), o.optInt("year"))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        }
    }

    /** Season number → episode number → rating out of 10. Null when Trakt did not answer. */
    suspend fun episodeRatings(imdb: String): Map<Int, Map<Int, Double>>? {
        if (!available || !imdb.startsWith("tt")) return emptyMap()
        ratingCache[imdb]?.let { return it }
        return try {
            val found = array("shows/$imdb/seasons?extended=episodes,full")
                .filter { it.optInt("number") > 0 }
                .associate { season ->
                    season.optInt("number") to season.optJSONArray("episodes").objectList()
                        .filter { it.optDouble("rating", 0.0) > 0 && it.optInt("votes", 1) > 0 }
                        .associate { it.optInt("number") to it.optDouble("rating") }
                }
                .filterValues { it.isNotEmpty() }
            if (found.isNotEmpty()) ratingCache[imdb] = found
            found
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }
}
