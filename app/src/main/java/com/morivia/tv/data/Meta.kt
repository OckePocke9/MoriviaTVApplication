package com.morivia.tv.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/** One episode (or other video) of a title. */
data class Video(
    val id: String,
    val title: String,
    val season: Int?,
    val episode: Int?,
    val overview: String?,
    val thumbnail: String?,
    /** The release date as yyyy-MM-dd, when the add-on gives one. */
    val released: String?,
    /** The episode's rating out of 10, when the add-on or TMDB gives one. */
    val rating: Double? = null,
    /** The running time in minutes, when the add-on or TMDB gives one. */
    val runtime: Int? = null,
)

/** Everything the detail page shows about a title, as an add-on describes it. */
data class MetaDetail(
    val id: String,
    val type: String,
    val name: String,
    val poster: String?,
    val background: String?,
    val logo: String?,
    val description: String?,
    val releaseInfo: String?,
    val runtime: String?,
    val genres: List<String>,
    val imdbRating: String?,
    val status: String?,
    val country: String?,
    val awards: String?,
    val cast: List<String>,
    val directors: List<String>,
    val writers: List<String>,
    /** YouTube ids of the trailers. */
    val trailers: List<String>,
    val videos: List<Video>,
    /** The add-on the details came from. */
    val source: String,
    val ageRating: String? = null,
) {
    /** Season numbers in order, with specials (season 0) last. */
    val seasons: List<Int>
        get() = videos.mapNotNull { it.season }.distinct().sortedWith(compareBy({ it == 0 }, { it }))

    companion object {
        fun parse(m: JSONObject, fallbackType: String, source: String): MetaDetail {
            val trailers = buildList {
                m.optJSONArray("trailers")?.let { a ->
                    for (i in 0 until a.length()) a.optJSONObject(i)?.optString("source")?.takeIf { it.isNotBlank() }?.let(::add)
                }
                m.optJSONArray("trailerStreams")?.let { a ->
                    for (i in 0 until a.length()) a.optJSONObject(i)?.optString("ytId")?.takeIf { it.isNotBlank() }?.let(::add)
                }
            }.distinct()
            val videos = buildList {
                val a = m.optJSONArray("videos") ?: JSONArray()
                for (i in 0 until a.length()) {
                    val v = a.optJSONObject(i) ?: continue
                    val id = v.optString("id").ifBlank { continue }
                    add(
                        Video(
                            id = id,
                            title = v.optString("name").ifBlank { v.optString("title") }.htmlDecoded(),
                            season = v.optIntOrNull("season"),
                            episode = v.optIntOrNull("episode") ?: v.optIntOrNull("number"),
                            overview = (v.optText("overview") ?: v.optText("description"))?.htmlDecoded(),
                            thumbnail = v.optText("thumbnail"),
                            released = (v.optText("released") ?: v.optText("firstAired"))?.take(10),
                            rating = v.optText("rating")?.toDoubleOrNull()?.takeIf { it > 0 },
                            runtime = v.optText("runtime")?.let(::minutesOf),
                        ),
                    )
                }
            }.sortedWith(compareBy({ it.season ?: 0 }, { it.episode ?: 0 }))
            return MetaDetail(
                id = m.optString("id").ifBlank { m.optString("imdb_id") },
                type = m.optString("type").ifBlank { fallbackType },
                name = m.optString("name").htmlDecoded(),
                poster = m.optText("poster"),
                background = m.optText("background"),
                logo = m.optText("logo"),
                description = m.optText("description")?.htmlDecoded(),
                releaseInfo = m.optText("releaseInfo") ?: m.optText("year"),
                runtime = m.optText("runtime"),
                genres = (m.optJSONArray("genres") ?: m.optJSONArray("genre")).strings(),
                imdbRating = m.optText("imdbRating"),
                status = m.optText("status"),
                country = m.optText("country"),
                awards = m.optText("awards"),
                cast = m.optJSONArray("cast").strings(),
                directors = m.optJSONArray("director").strings(),
                writers = m.optJSONArray("writer").strings(),
                trailers = trailers,
                videos = videos,
                source = source,
            )
        }

        /** What a catalog card already knows, used until (or if) the full details arrive. */
        fun from(item: MetaPreview): MetaDetail = MetaDetail(
            id = item.id, type = item.type, name = item.name, poster = item.poster, background = item.background,
            logo = item.logo, description = item.description, releaseInfo = item.releaseInfo, runtime = null,
            genres = item.genres, imdbRating = item.imdbRating, status = null, country = null, awards = null,
            cast = emptyList(), directors = emptyList(), writers = emptyList(), trailers = emptyList(),
            videos = emptyList(), source = "",
        )
    }
}

private fun JSONObject.optText(key: String): String? =
    if (isNull(key)) null else optString(key).trim().takeIf { it.isNotEmpty() && it != "null" }

private fun JSONObject.optIntOrNull(key: String): Int? = if (has(key) && !isNull(key)) optInt(key) else null

/** The open detail page: the title, its details once loaded, and a small cache for going back and forth. */
/** How long the remote rests on a title before its page is read ahead. */
private const val READ_AHEAD_REST_MS = 450L

class DetailModel(
    private val scope: kotlinx.coroutines.CoroutineScope,
    private val store: () -> AddonStore,
    private val tmdb: () -> TmdbStore,
    private val simkl: () -> SimklStore,
) {
    var item by mutableStateOf<MetaPreview?>(null)
        private set
    var meta by mutableStateOf<MetaDetail?>(null)
        private set

    /** What TMDB adds (photos, companies, related titles), or null without a TMDB key. */
    var extras by mutableStateOf<TitleExtras?>(null)
        private set
    var loading by mutableStateOf(false)
        private set

    private class Page(val meta: MetaDetail, val extras: TitleExtras?, val revision: Int, val seasons: MutableSet<Int> = HashSet())

    private val cache = object : LinkedHashMap<String, Page>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Page>?) = size > 30
    }
    private var job: kotlinx.coroutines.Job? = null
    private var seasonJob: kotlinx.coroutines.Job? = null

    private fun key(title: MetaPreview) = "${title.type}/${title.id}"

    fun open(title: MetaPreview) {
        job?.cancel()
        seasonJob?.cancel()
        item = title
        val known = cache[key(title)]?.takeIf { it.revision == tmdb().revision }
        meta = known?.meta ?: MetaDetail.from(title)
        extras = known?.extras
        if (known != null) {
            // A page read ahead for a TMDB or Simkl card goes by the IMDb id it found, as a page read here does.
            if (known.meta.id != title.id) item = title.copy(id = known.meta.id)
            loading = false
            return
        }
        loading = true
        job = scope.launch {
            var wanted = title
            // TMDB's and Simkl's own titles go by their IMDb id, which add-ons understand.
            if (wanted.id.startsWith("tmdb:") || wanted.id.startsWith("simkl:")) {
                val imdb = if (wanted.id.startsWith("tmdb:")) tmdb().imdbId(wanted.type, wanted.id) else simkl().imdbId(wanted.type, wanted.id)
                if (imdb != null) {
                    wanted = wanted.copy(id = imdb)
                    item = wanted
                    meta = MetaDetail.from(wanted)
                }
            }
            val revision = tmdb().revision
            // A source that fails leaves the card's own details on the page, never a page that loads for ever.
            val full = try {
                store().meta(wanted.type, wanted.id)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            // The picture and the logo the page opened with stay: a fuller answer fills in the facts without the
            // page changing its look after it has appeared.
            val shownPicture = meta?.background
            val shownLogo = meta?.logo
            fun keepLook(next: MetaDetail) = next.copy(background = shownPicture ?: next.background, logo = shownLogo ?: next.logo)
            if (full != null) meta = keepLook(full)
            val added = try {
                tmdb().enrich(full ?: MetaDetail.from(wanted))
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            if (added != null) {
                meta = keepLook(added.first)
                extras = added.second
            }
            val shown = meta
            if (shown != null && (full != null || added != null)) cache[key(wanted)] = Page(shown, extras, revision)
            loading = false
        }
    }

    private var aheadJob: kotlinx.coroutines.Job? = null

    /**
     * Reads the full details of a title the viewer rests on (a card, the hero) ahead of time, so its page opens with
     * everything in place. It waits for the remote to rest a moment, is dropped when focus moves on, and does its work
     * off the main thread: the rows never wait for it. Nothing here asks YouTube for anything.
     */
    fun readAhead(title: MetaPreview, then: suspend (MetaDetail) -> Unit = {}) {
        aheadJob?.cancel()
        if (title.type == TmdbStore.PERSON) return
        val known = cache[key(title)]?.takeIf { it.revision == tmdb().revision }
        if (known != null) return
        aheadJob = scope.launch {
            kotlinx.coroutines.delay(READ_AHEAD_REST_MS)
            val revision = tmdb().revision
            val page = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                var wanted = title
                if (wanted.id.startsWith("tmdb:") || wanted.id.startsWith("simkl:")) {
                    val imdb = runCatching { if (wanted.id.startsWith("tmdb:")) tmdb().imdbId(wanted.type, wanted.id) else simkl().imdbId(wanted.type, wanted.id) }.getOrNull()
                    if (imdb != null) wanted = wanted.copy(id = imdb)
                }
                val full = try { store().meta(wanted.type, wanted.id) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { null }
                val added = try { tmdb().enrich(full ?: MetaDetail.from(wanted)) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { null }
                if (full == null && added == null) return@withContext null
                // The page keeps the picture and logo it opens with (the card's), as it does when it reads them itself.
                val shown = MetaDetail.from(title)
                fun keepLook(next: MetaDetail) = next.copy(background = shown.background ?: next.background, logo = shown.logo ?: next.logo)
                Page(keepLook(added?.first ?: full!!), added?.second, revision)
            } ?: return@launch
            // The page opened meanwhile reads for itself; a fuller answer it has is not replaced.
            if (item?.let { key(it) } != key(title) && cache[key(title)] == null) cache[key(title)] = page
            then(page.meta)
        }
    }

    /** A title's full details as its page loads them, for the source list opened from the hero. */
    suspend fun full(title: MetaPreview): MetaDetail {
        cache[key(title)]?.let { return it.meta }
        var wanted = title
        if (wanted.id.startsWith("tmdb:") || wanted.id.startsWith("simkl:")) {
            val imdb = runCatching { if (wanted.id.startsWith("tmdb:")) tmdb().imdbId(wanted.type, wanted.id) else simkl().imdbId(wanted.type, wanted.id) }.getOrNull()
            if (imdb != null) wanted = wanted.copy(id = imdb)
        }
        val found = try {
            store().meta(wanted.type, wanted.id)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        return found ?: MetaDetail.from(wanted)
    }

    /** Adds TMDB's episode names, descriptions and pictures to the season being looked at. */
    fun loadSeason(season: Int) {
        val title = item ?: return
        val more = extras ?: return
        val page = cache[key(title)] ?: return
        if (title.type == "movie" || !tmdb().uses(TmdbPart.Episodes) || !page.seasons.add(season)) return
        seasonJob?.cancel()
        seasonJob = scope.launch {
            val episodes = try {
                tmdb().season(more.tmdbId, season)
            } catch (e: kotlinx.coroutines.CancellationException) {
                // Left for another season: this one loads again when it is looked at.
                page.seasons.remove(season)
                throw e
            }
            if (episodes.isEmpty()) {
                page.seasons.remove(season)
                return@launch
            }
            val current = meta?.takeIf { item?.id == title.id } ?: return@launch
            val updated = current.copy(
                videos = current.videos.map { v ->
                    val e = if (v.season == season) episodes[v.episode] else null
                    if (e == null) {
                        v
                    } else {
                        v.copy(
                            title = e.name ?: v.title,
                            overview = e.overview ?: v.overview,
                            thumbnail = e.still ?: v.thumbnail,
                            released = v.released ?: e.released,
                            rating = v.rating ?: e.vote.takeIf { it > 0 },
                            runtime = v.runtime ?: e.runtime.takeIf { it > 0 },
                        )
                    }
                },
            )
            meta = updated
            cache[key(title)] = Page(updated, page.extras, page.revision, page.seasons)
        }
    }

    fun close() {
        job?.cancel()
        seasonJob?.cancel()
        item = null
        meta = null
        extras = null
        loading = false
    }
}

/** Minutes from an add-on's runtime, such as "45", "45 min" or "1h 5m"; null when it reads as none. */
internal fun minutesOf(text: String): Int? {
    val hours = Regex("""(\d+)\s*h""").find(text)?.groupValues?.get(1)?.toIntOrNull() ?: 0
    val minutes = Regex("""(\d+)\s*(m|min|$)""").find(text.substringAfter('h', text))?.groupValues?.get(1)?.toIntOrNull() ?: 0
    return (hours * 60 + minutes).takeIf { it > 0 }
}
