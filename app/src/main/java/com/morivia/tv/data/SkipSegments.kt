package com.morivia.tv.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/** A part of an episode that can be jumped over. */
data class SkipSegment(val kind: Kind, val startMs: Long, val endMs: Long) {
    enum class Kind { Intro, Recap, Outro }
}

/**
 * Intro, recap and credits times from public databases: IntroDB (https://introdb.app) for series with an
 * IMDb id, and AniSkip (https://api.aniskip.com) for anime listed by MyAnimeList id.
 */
object SkipDatabase {
    private val client = MoriviaHttp.client

    suspend fun segments(meta: MetaDetail, video: Video, durationMs: Long, animeSkipId: String = ""): List<SkipSegment> = withContext(Dispatchers.IO) {
        runCatching {
            val episode = video.episode ?: return@runCatching emptyList()
            when {
                meta.id.startsWith("tt") -> introDb(meta.id, video.season ?: return@runCatching emptyList(), episode)
                meta.id.startsWith("mal:") -> {
                    val mal = meta.id.removePrefix("mal:").substringBefore(':')
                    val first = runCatching { aniSkip(mal, episode, durationMs) }.getOrDefault(emptyList())
                    val more = if (animeSkipId.isBlank()) emptyList()
                    else runCatching { aniListId(mal)?.let { animeSkip(it, episode, animeSkipId) }.orEmpty() }.getOrDefault(emptyList())
                    first + more.filter { part -> first.none { it.kind == part.kind } }
                }
                meta.id.startsWith("anilist:") && animeSkipId.isNotBlank() ->
                    animeSkip(meta.id.removePrefix("anilist:").substringBefore(':'), episode, animeSkipId)
                else -> emptyList()
            }
        }.getOrDefault(emptyList())
    }

    /**
     * Sends a viewer's own times to IntroDB with their own key (https://introdb.app/docs). True when it
     * was taken in.
     */
    suspend fun submit(imdb: String, season: Int, episode: Int, kind: String, startMs: Long, endMs: Long, key: String): Boolean =
        withContext(Dispatchers.IO) {
            runCatching {
                val body = JSONObject()
                    .put("imdb_id", imdb).put("segment_type", kind)
                    .put("season", season).put("episode", episode)
                    .put("start_sec", startMs / 1000.0).put("end_sec", endMs / 1000.0)
                    .toString()
                val request = Request.Builder().url("https://api.introdb.app/submit")
                    .header("User-Agent", MoriviaHttp.USER_AGENT)
                    .header("X-API-Key", key)
                    .post(body.toRequestBody("application/json".toMediaType()))
                    .build()
                client.newCall(request).execute().use { it.isSuccessful }
            }.getOrDefault(false)
        }

    private fun graphQl(url: String, query: String, variable: Pair<String, Any>, clientId: String? = null): JSONObject? {
        val body = JSONObject().put("query", query).put("variables", JSONObject().put(variable.first, variable.second)).toString()
        val request = Request.Builder().url(url).header("User-Agent", MoriviaHttp.USER_AGENT)
            .post(body.toRequestBody("application/json".toMediaType()))
        if (clientId != null) request.header("X-Client-ID", clientId)
        return client.newCall(request.build()).execute().use {
            if (it.isSuccessful) JSONObject(it.body?.string().orEmpty()).optJSONObject("data") else null
        }
    }

    /** Anime-Skip goes by AniList's numbers; AniList knows which one belongs to a MyAnimeList number. */
    private fun aniListId(mal: String): String? {
        val number = mal.toIntOrNull() ?: return null
        return graphQl("https://graphql.anilist.co", "query(\$id:Int){Media(idMal:\$id,type:ANIME){id}}", "id" to number)
            ?.optJSONObject("Media")?.optString("id")?.ifBlank { null }
    }

    /** Anime-Skip (https://anime-skip.com), with the viewer's own client ID: each mark runs until the next one. */
    private fun animeSkip(aniList: String, episode: Int, clientId: String): List<SkipSegment> {
        val data = graphQl(
            "https://api.anime-skip.com/graphql",
            "query(\$id:String!){findShowsByExternalId(service:ANILIST,serviceId:\$id){id}}",
            "id" to aniList, clientId,
        )
        val show = data?.optJSONArray("findShowsByExternalId")?.optJSONObject(0)?.optString("id") ?: return emptyList()
        val episodes = graphQl(
            "https://api.anime-skip.com/graphql",
            "query(\$show:ID!){findEpisodesByShowId(showId:\$show){number absoluteNumber timestamps{at type{name}}}}",
            "show" to show, clientId,
        )?.optJSONArray("findEpisodesByShowId") ?: return emptyList()
        val found = (0 until episodes.length()).map { episodes.getJSONObject(it) }.firstOrNull {
            it.optString("number").toDoubleOrNull() == episode.toDouble() && (it.optJSONArray("timestamps")?.length() ?: 0) > 0
        } ?: return emptyList()
        val marks = found.getJSONArray("timestamps")
        val sorted = (0 until marks.length()).map { marks.getJSONObject(it) }
            .map { (it.optDouble("at") * 1000).toLong() to (it.optJSONObject("type")?.optString("name").orEmpty()) }
            .sortedBy { it.first }
        return sorted.zipWithNext().mapNotNull { (mark, next) ->
            val kind = when {
                mark.second.contains("Intro") -> SkipSegment.Kind.Intro
                mark.second.contains("Credits") -> SkipSegment.Kind.Outro
                mark.second.contains("Recap") -> SkipSegment.Kind.Recap
                else -> return@mapNotNull null
            }
            segment(kind, mark.first, next.first)
        }
    }

    private fun get(url: String): JSONObject? =
        client.newCall(Request.Builder().url(url).header("User-Agent", MoriviaHttp.USER_AGENT).build()).execute().use {
            if (it.isSuccessful) JSONObject(it.body?.string().orEmpty()) else null
        }

    private fun introDb(imdb: String, season: Int, episode: Int): List<SkipSegment> {
        val o = get("https://api.introdb.app/segments?imdb_id=$imdb&season=$season&episode=$episode") ?: return emptyList()
        return listOf("recap" to SkipSegment.Kind.Recap, "intro" to SkipSegment.Kind.Intro, "outro" to SkipSegment.Kind.Outro)
            .mapNotNull { (key, kind) ->
                val part = o.optJSONObject(key) ?: return@mapNotNull null
                segment(kind, part.optLong("start_ms", -1), part.optLong("end_ms", -1))
            }
    }

    private fun aniSkip(mal: String, episode: Int, durationMs: Long): List<SkipSegment> {
        if (mal.toIntOrNull() == null) return emptyList()
        val o = get(
            "https://api.aniskip.com/v2/skip-times/$mal/$episode?types=op&types=ed&types=recap&episodeLength=${durationMs / 1000}",
        ) ?: return emptyList()
        val results = o.optJSONArray("results") ?: return emptyList()
        return (0 until results.length()).mapNotNull { i ->
            val item = results.optJSONObject(i) ?: return@mapNotNull null
            val interval = item.optJSONObject("interval") ?: return@mapNotNull null
            val kind = when (item.optString("skipType")) {
                "op" -> SkipSegment.Kind.Intro
                "ed" -> SkipSegment.Kind.Outro
                "recap" -> SkipSegment.Kind.Recap
                else -> return@mapNotNull null
            }
            segment(kind, (interval.optDouble("startTime") * 1000).toLong(), (interval.optDouble("endTime") * 1000).toLong())
        }
    }

    private fun segment(kind: SkipSegment.Kind, start: Long, end: Long): SkipSegment? =
        if (start >= 0 && end > start) SkipSegment(kind, start, end) else null
}
