package com.morivia.tv.data

import android.content.Context
import androidx.core.content.edit
import com.morivia.tv.R
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** The parts of a title page that TMDB can fill in, each of them switchable. */
enum class TmdbPart { Artwork, Basics, Details, Credits, Companies, Episodes, SeasonPosters, Trailers, Similar, Collection }

/** A person in a title's cast or crew. [job] is set for crew; actors have a [character]. */
data class CreditPerson(val id: Int, val name: String, val character: String?, val job: String?, val photo: String?)

/** A production company or a television network. */
data class TmdbCompany(val id: Int, val name: String, val logo: String?, val network: Boolean)

/** What TMDB adds to a title beyond what the add-on said. */
data class TitleExtras(
    val tmdbId: Int,
    val people: List<CreditPerson>,
    val companies: List<TmdbCompany>,
    val similar: List<MetaPreview>,
    val collectionName: String?,
    val collection: List<MetaPreview>,
    val seasonPosters: Map<Int, String>,
)

/** One episode as TMDB knows it. */
data class TmdbEpisode(
    val name: String?,
    val overview: String?,
    val still: String?,
    val released: String?,
    val runtime: Int,
    val vote: Double,
)

/** A person's page: photo, biography and the titles they worked on. */
data class TmdbPersonPage(
    val name: String,
    val photo: String?,
    val biography: String?,
    val born: String?,
    val birthplace: String?,
    val titles: List<MetaPreview>,
)

/** The viewer's own TMDB key and what this profile wants from TMDB. */
class TmdbStore(private val context: Context) {
    private var prefs: SharedPreferences? = null
    private var key by mutableStateOf<String?>(null)

    /** The API key in use, for the account copy on morivia.app; null when none. */
    val apiKey: String? get() = key

    /** "" follows the app's language. */
    var language by mutableStateOf("")
        private set
    private var off by mutableStateOf(emptySet<String>())

    /** Whether title pages take anything from TMDB at all; each part has its own switch as well. */
    var enriching by mutableStateOf(true)
        private set

    /** Goes up whenever a change would give a title page other content. */
    var revision by mutableIntStateOf(0)
        private set

    val connected: Boolean get() = key != null

    fun loadFor(profileId: String) {
        val p = context.stored("morivia_tmdb_$profileId")
        prefs = p
        key = p.getString("key", null)
        readChoices()
    }

    /** What the profile wants from TMDB, as its file has it now: read when it is loaded and when it came from the account (395). */
    fun readChoices() {
        val p = prefs ?: return
        language = p.getString("language", "").orEmpty()
        off = p.getStringSet("off", emptySet()).orEmpty().toSet()
        enriching = p.getBoolean("enriching", true)
        revision++
    }

    fun deleteFor(profileId: String) {
        context.stored("morivia_tmdb_$profileId").edit { clear() }
    }

    fun uses(part: TmdbPart): Boolean = enriching && part.name !in off

    /** The part's own switch, whatever the main switch says. */
    fun partOn(part: TmdbPart): Boolean = part.name !in off

    fun changeEnriching(on: Boolean) {
        enriching = on
        prefs?.edit { putBoolean("enriching", on) }
        revision++
    }

    fun change(part: TmdbPart, on: Boolean) {
        off = if (on) off - part.name else off + part.name
        prefs?.edit { putStringSet("off", off) }
        revision++
    }

    fun changeLanguage(value: String) {
        language = value
        prefs?.edit { putString("language", value) }
        revision++
    }

    /** Saves the key when TMDB accepts it. False means TMDB refused it; no connection throws. */
    suspend fun connect(entered: String): Boolean {
        val wanted = entered.trim()
        val code = withContext(Dispatchers.IO) {
            MoriviaHttp.client.newCall(request(wanted, "authentication", emptyMap())).execute().use { it.code }
        }
        if (code == 401) return false
        check(code in 200..299) { "TMDB $code" }
        key = wanted
        prefs?.edit { putString("key", wanted) }
        revision++
        return true
    }

    fun disconnect() {
        key = null
        prefs?.edit { remove("key") }
        revision++
    }

    // Requests ------------------------------------------------------------------------------

    private val locale: String
        get() = language.ifEmpty {
            // "Same as the app": the app follows the TV's language. toLanguageTag gives the current codes (he, id).
            val device = Locale.getDefault()
            val short = device.toLanguageTag().substringBefore('-')
            val region = device.country.let { if (it == "419") "MX" else it }
            if (region.isEmpty()) short else "$short-$region"
        }

    private fun request(secret: String, path: String, params: Map<String, String>): Request {
        val url = "$API/$path".toHttpUrl().newBuilder()
        params.forEach { (name, value) -> url.addQueryParameter(name, value) }
        // A short key goes in the address; the long "read access token" goes in a header.
        val token = secret.length > 40
        if (!token) url.addQueryParameter("api_key", secret)
        val request = Request.Builder().url(url.build())
        if (token) request.header("Authorization", "Bearer $secret")
        return request.build()
    }

    private suspend fun get(path: String, params: Map<String, String> = emptyMap(), language: String = locale): JSONObject? {
        val secret = key ?: return null
        return withContext(Dispatchers.IO) {
            runCatching {
                MoriviaHttp.client.newCall(request(secret, path, params + ("language" to language))).execute().use {
                    if (it.isSuccessful) JSONObject(it.body?.string().orEmpty()) else null
                }
            }.getOrNull()
        }
    }

    private fun kind(type: String) = if (type == "movie") "movie" else "tv"

    /** The TMDB number behind an add-on's id ("tt…" or "tmdb:…"). */
    private suspend fun tmdbId(type: String, id: String): Int? {
        if (id.startsWith("tmdb:")) return id.removePrefix("tmdb:").substringBefore(':').toIntOrNull()
        if (!id.startsWith("tt")) return null
        val found = get("find/$id", mapOf("external_source" to "imdb_id")) ?: return null
        val first = found.optJSONArray(if (type == "movie") "movie_results" else "tv_results")?.optJSONObject(0)
        return first?.optInt("id")?.takeIf { it > 0 }
    }

    /** The IMDb id add-ons know a TMDB title by. */
    suspend fun imdbId(type: String, id: String): String? {
        val number = id.removePrefix("tmdb:").toIntOrNull() ?: return null
        return get("${kind(type)}/$number/external_ids")?.text("imdb_id")?.takeIf { it.startsWith("tt") }
    }

    // Title pages ---------------------------------------------------------------------------

    /** Fills a title page in from TMDB, following the switches. Null when TMDB does not know the title. */
    suspend fun enrich(meta: MetaDetail): Pair<MetaDetail, TitleExtras>? {
        if (!connected || !enriching || (meta.type != "movie" && meta.type != "series")) return null
        val number = tmdbId(meta.type, meta.id) ?: return null
        val movie = meta.type == "movie"
        val short = locale.substringBefore('-')
        val append = if (movie) {
            "credits,videos,images,recommendations,release_dates"
        } else {
            "aggregate_credits,videos,images,recommendations,content_ratings"
        }
        val languages = listOf(short, "en", "null").distinct().joinToString(",")
        val o = get(
            "${kind(meta.type)}/$number",
            mapOf("append_to_response" to append, "include_image_language" to languages, "include_video_language" to languages),
        ) ?: return null

        var m = meta
        if (uses(TmdbPart.Artwork)) {
            val logos = o.optJSONObject("images")?.optJSONArray("logos").objectList()
            val logo = logos.firstOrNull { it.text("iso_639_1") == short } ?: logos.firstOrNull { it.text("iso_639_1") == "en" }
            m = m.copy(
                background = image(o.text("backdrop_path"), "w1280") ?: m.background,
                poster = image(o.text("poster_path"), "w500") ?: m.poster,
                logo = image(logo?.text("file_path"), "w500") ?: m.logo,
            )
        }
        if (uses(TmdbPart.Basics)) {
            m = m.copy(
                name = o.text(if (movie) "title" else "name") ?: m.name,
                description = o.text("overview") ?: m.description,
            )
        }
        if (uses(TmdbPart.Details)) {
            val minutes = o.optInt("runtime")
            val date = o.text(if (movie) "release_date" else "first_air_date")
            m = m.copy(
                runtime = if (movie && minutes > 0) "$minutes min" else m.runtime,
                genres = o.optJSONArray("genres").objectList().mapNotNull { it.text("name") }.ifEmpty { m.genres },
                status = if (movie) m.status else o.text("status") ?: m.status,
                releaseInfo = m.releaseInfo ?: date?.take(4),
                country = o.optJSONArray("production_countries").objectList().mapNotNull { it.text("name") }
                    .joinToString(", ").ifEmpty { m.country },
                ageRating = ageRating(o, movie) ?: m.ageRating,
            )
        }
        if (uses(TmdbPart.Trailers)) {
            val videos = o.optJSONObject("videos")?.optJSONArray("results").objectList()
                .filter { it.text("site").equals("YouTube", ignoreCase = true) && it.text("type") in setOf("Trailer", "Teaser") && it.text("key") != null }
                // The studio's own (official) videos always come first, so an upload by someone else never wins
                // because of its language; then trailers before teasers; the viewer's language, then English; then
                // the largest picture and the newest.
                .sortedWith(
                    compareByDescending<org.json.JSONObject> { it.optBoolean("official") }
                        .thenBy { if (it.text("type") == "Trailer") 0 else 1 }
                        .thenBy { when (it.text("iso_639_1")) { short -> 0; "en" -> 1; else -> 2 } }
                        .thenByDescending { it.optInt("size") }
                        .thenByDescending { it.text("published_at").orEmpty() },
                )
                .mapNotNull { it.text("key") }
                .distinct()
            if (videos.isNotEmpty()) m = m.copy(trailers = videos)
        }

        val people = if (uses(TmdbPart.Credits)) people(o, movie) else emptyList()
        val companies = if (uses(TmdbPart.Companies)) {
            o.optJSONArray("networks").objectList().mapNotNull { company(it, network = true) } +
                o.optJSONArray("production_companies").objectList().mapNotNull { company(it, network = false) }.distinctBy { it.id }.take(8)
        } else {
            emptyList()
        }
        val similar = if (uses(TmdbPart.Similar)) {
            o.optJSONObject("recommendations")?.optJSONArray("results").objectList().mapNotNull { preview(it, meta.type) }.distinctBy { it.id }
        } else {
            emptyList()
        }
        var collectionName: String? = null
        var collection = emptyList<MetaPreview>()
        val belongs = o.optJSONObject("belongs_to_collection")
        if (belongs != null && uses(TmdbPart.Collection)) {
            val c = get("collection/${belongs.optInt("id")}")
            if (c != null) {
                collectionName = c.text("name")
                collection = c.optJSONArray("parts").objectList()
                    .sortedBy { it.text("release_date") ?: "9999" }
                    .mapNotNull { preview(it, "movie") }
                    .distinctBy { it.id }
            }
        }
        val posters = if (!movie && uses(TmdbPart.SeasonPosters)) {
            o.optJSONArray("seasons").objectList()
                .mapNotNull { s -> image(s.text("poster_path"), "w342")?.let { s.optInt("season_number") to it } }
                .toMap()
        } else {
            emptyMap()
        }
        // The page names TMDB beside the add-on that gave the title.
        m = m.copy(source = listOf(m.source, "TMDB").filter { it.isNotBlank() }.distinct().joinToString(" · "))
        return m to TitleExtras(number, people, companies, similar, collectionName, collection, posters)
    }

    private fun ageRating(o: JSONObject, movie: Boolean): String? {
        val home = Locale.getDefault().country
        val list = o.optJSONObject(if (movie) "release_dates" else "content_ratings")?.optJSONArray("results").objectList()
        fun of(country: String): String? {
            val entry = list.firstOrNull { it.text("iso_3166_1") == country } ?: return null
            return if (movie) {
                entry.optJSONArray("release_dates").objectList().firstNotNullOfOrNull { it.text("certification") }
            } else {
                entry.text("rating")
            }
        }
        return of(home) ?: of("US")
    }

    private fun people(o: JSONObject, movie: Boolean): List<CreditPerson> {
        val credits = o.optJSONObject(if (movie) "credits" else "aggregate_credits")
        val creators = o.optJSONArray("created_by").objectList().mapNotNull { person(it, null, "Creator") }
        val crew = credits?.optJSONArray("crew").objectList().mapNotNull { c ->
            val jobs = if (movie) listOfNotNull(c.text("job")) else c.optJSONArray("jobs").objectList().mapNotNull { it.text("job") }
            val job = jobs.firstOrNull { it == "Director" } ?: jobs.firstOrNull { it == "Writer" || it == "Screenplay" }
            // A series lists every episode director; only films name their directors here.
            if (job == null || (!movie && job == "Director")) null else person(c, null, if (job == "Director") "Director" else "Writer")
        }.sortedBy { if (it.job == "Director") 0 else 1 }.take(6)
        val cast = credits?.optJSONArray("cast").objectList().take(20).mapNotNull { c ->
            val character = c.text("character") // A series: the part played in the most episodes.
                ?: c.optJSONArray("roles").objectList().maxByOrNull { it.optInt("episode_count") }?.text("character")
            person(c, character, null)
        }
        // Who made it leads, then the actors; writers come after them so the actors are seen first.
        val (directors, writers) = crew.partition { it.job == "Director" }
        return (creators + directors + cast + writers).distinctBy { it.id to (it.job == null) }
    }

    private fun person(o: JSONObject, character: String?, job: String?): CreditPerson? {
        val id = o.optInt("id")
        val name = o.text("name") ?: return null
        if (id <= 0) return null
        return CreditPerson(id, name, character, job, image(o.text("profile_path"), "w185"))
    }

    private fun company(o: JSONObject, network: Boolean): TmdbCompany? {
        val name = o.text("name") ?: return null
        return TmdbCompany(o.optInt("id"), name, image(o.text("logo_path"), "w300"), network)
    }

    /** The episodes of one season, by episode number. */
    suspend fun season(series: Int, season: Int): Map<Int, TmdbEpisode> {
        val o = get("tv/$series/season/$season") ?: return emptyMap()
        return o.optJSONArray("episodes").objectList().associate { e ->
            e.optInt("episode_number") to TmdbEpisode(
                name = e.text("name"),
                overview = e.text("overview"),
                still = image(e.text("still_path"), "w300"),
                released = e.text("air_date"),
                runtime = e.optInt("runtime"),
                vote = e.optDouble("vote_average", 0.0),
            )
        }
    }

    // People, companies, search --------------------------------------------------------------

    suspend fun personPage(id: Int): TmdbPersonPage? {
        val o = get("person/$id", mapOf("append_to_response" to "combined_credits")) ?: return null
        val biography = o.text("biography") ?: get("person/$id", language = "en-US")?.text("biography")
        val credits = o.optJSONObject("combined_credits")
        val acting = credits?.optJSONArray("cast").objectList()
            // Talk and news shows would crowd out the real work.
            .filter { c -> c.optJSONArray("genre_ids").ints().none { it == 10767 || it == 10763 } }
        val making = credits?.optJSONArray("crew").objectList()
            .filter { it.text("job") in setOf("Director", "Writer", "Screenplay", "Creator") }
        val titles = (acting + making)
            .filter { it.text("poster_path") != null }
            .sortedByDescending { it.optInt("vote_count") }
            .mapNotNull { preview(it, if (it.text("media_type") == "tv") "series" else "movie") }
            .distinctBy { it.id + it.type }
        return TmdbPersonPage(
            name = o.text("name").orEmpty(),
            photo = image(o.text("profile_path"), "h632"),
            biography = biography,
            born = o.text("birthday"),
            birthplace = o.text("place_of_birth"),
            titles = titles,
        )
    }

    /** Titles and people for a search word. People have the type [PERSON]. */
    suspend fun search(query: String): List<MetaPreview> = searchKnown(query).map { it.first }

    /** The search, each title with how many people voted on it at TMDB (0 for people), a measure of how well known it is. */
    suspend fun searchKnown(query: String): List<Pair<MetaPreview, Int>> {
        val o = get("search/multi", mapOf("query" to query, "include_adult" to "false")) ?: return emptyList()
        return o.optJSONArray("results").objectList().mapNotNull { r ->
            val votes = r.optInt("vote_count")
            when (r.text("media_type")) {
                "movie" -> preview(r, "movie")?.let { it to votes }
                "tv" -> preview(r, "series")?.let { it to votes }
                "person" -> {
                    val photo = image(r.text("profile_path"), "w342") ?: return@mapNotNull null
                    val name = r.text("name") ?: return@mapNotNull null
                    MetaPreview(id = "tmdbperson:${r.optInt("id")}", type = PERSON, name = name, poster = photo) to 0
                }
                else -> null
            }
        }
    }

    /**
     * Every person whose name matches the search word, best known first, from TMDB's own people search (the mixed
     * search above gives only the few people among its first twenty results). One without a photo is kept: the card
     * then shows the name.
     */
    suspend fun searchPeople(query: String): List<MetaPreview> = (1..PEOPLE_PAGES).flatMap { page ->
        val o = get("search/person", mapOf("query" to query, "include_adult" to "false", "page" to page.toString())) ?: return@flatMap emptyList()
        o.optJSONArray("results").objectList().mapNotNull { r ->
            val name = r.text("name") ?: return@mapNotNull null
            MetaPreview(id = "tmdbperson:${r.optInt("id")}", type = PERSON, name = name, poster = image(r.text("profile_path"), "w342"))
        }
    }

    // Lists for Discover, Collections and company pages ---------------------------------------

    /** TMDB's lists shown as if they were an add-on's catalogs. */
    val source: Addon
        get() {
            // Made again when the app's language changes, so the lists' names follow it.
            val tag = AppPrefs.language
            built?.let { if (it.first == tag) return it.second }
            return buildSource().also { built = tag to it }
        }

    private var built: Pair<String, Addon>? = null

    private fun buildSource(): Addon {
        val texts = AppLanguage.texts(context)
        val catalogs = listOf("movie", "series").flatMap { type ->
            val genres = (if (type == "movie") MOVIE_GENRES else TV_GENRES).keys.toList()
            LISTS.map { (id, nameRes) ->
                val name = texts.getString(nameRes)
                val extras = buildList {
                    add(CatalogExtra("skip", false, emptyList()))
                    if (id != "trending") {
                        add(CatalogExtra("genre", false, genres))
                        add(CatalogExtra("year", false, (Calendar.getInstance().get(Calendar.YEAR) downTo 1950).map { it.toString() }))
                    }
                }
                AddonCatalog(type, id, name, extras)
            } + SERVICES.map { (provider, name) ->
                // What a streaming service carries in this country, from TMDB's own data.
                AddonCatalog(type, "provider_$provider", name, listOf(CatalogExtra("skip", false, emptyList()), CatalogExtra("genre", false, genres)))
            }
        }
        return Addon(
            manifestUrl = "$SOURCE_ID/manifest.json", id = SOURCE_ID, version = "1", name = "TMDB", description = "",
            logo = null, types = listOf("movie", "series"), idPrefixes = null, resources = emptyList(),
            catalogs = catalogs, rawManifest = "",
        )
    }

    /** One page of a list. "skip" counts titles already shown; TMDB gives twenty at a time. */
    suspend fun titles(type: String, list: String, extras: Map<String, String>): List<MetaPreview> {
        val kind = kind(type)
        val page = ((extras["skip"]?.toIntOrNull() ?: 0) + PAGE / 2) / PAGE + 1
        val params = mutableMapOf("page" to page.toString())
        val path = if (list == "trending") {
            "trending/$kind/week"
        } else {
            val dated = if (kind == "movie") "primary_release_date" else "first_air_date"
            params["include_adult"] = "false"
            params["sort_by"] = when (list) {
                "top_rated" -> "vote_average.desc"
                "recent" -> "$dated.desc"
                "most_voted" -> "vote_count.desc"
                else -> "popularity.desc"
            }
            if (list == "top_rated") params["vote_count.gte"] = "300"
            if (list.startsWith("provider_")) {
                params["with_watch_providers"] = list.removePrefix("provider_")
                params["watch_region"] = region()
                params["with_watch_monetization_types"] = "flatrate"
            }
            if (list == "recent") {
                params["$dated.lte"] = today()
                params["vote_count.gte"] = "10"
            }
            val genres = if (kind == "movie") MOVIE_GENRES else TV_GENRES
            genres[extras["genre"]]?.let { params["with_genres"] = it.toString() }
            extras["year"]?.let { params[if (kind == "movie") "primary_release_year" else "first_air_date_year"] = it }
            extras["company"]?.let { params["with_companies"] = it }
            extras["network"]?.let { params["with_networks"] = it }
            "discover/$kind"
        }
        val o = get(path, params) ?: error("TMDB")
        return o.optJSONArray("results").objectList().mapNotNull { preview(it, type) }
    }

    private fun preview(o: JSONObject, type: String): MetaPreview? {
        val id = o.optInt("id")
        val name = o.text("title") ?: o.text("name") ?: return null
        if (id <= 0) return null
        val date = o.text("release_date") ?: o.text("first_air_date")
        val vote = o.optDouble("vote_average", 0.0)
        return MetaPreview(
            id = "tmdb:$id",
            type = type,
            name = name,
            poster = image(o.text("poster_path"), "w342"),
            background = image(o.text("backdrop_path"), "w1280"),
            description = o.text("overview"),
            releaseInfo = date?.take(4),
            imdbRating = vote.takeIf { it > 0 }?.let { String.format(Locale.US, "%.1f", it) },
        )
    }

    /** The country whose streaming catalogues are shown: the TV's own, or the United States. */
    private fun region(): String = Locale.getDefault().country.takeIf { it.length == 2 } ?: "US"

    private fun image(path: String?, size: String): String? = path?.let { "https://image.tmdb.org/t/p/$size$it" }

    private fun JSONObject.text(key: String): String? =
        if (isNull(key)) null else optString(key).trim().takeIf { it.isNotEmpty() }

    private fun JSONArray?.ints(): List<Int> = if (this == null) emptyList() else List(length()) { optInt(it) }

    companion object {
        const val SOURCE_ID = "morivia.tmdb"
        const val PERSON = "person"
        const val KEY_PAGE = "themoviedb.org/settings/api"
        private const val API = "https://api.themoviedb.org/3"
        private const val PAGE = 20
        /** Pages of TMDB's people search read for a search: forty people at most. */
        private const val PEOPLE_PAGES = 2

        /** Streaming services by their TMDB provider number; names are the services' own. */
        private val SERVICES = listOf(
            "8" to "Netflix", "337" to "Disney+", "9|119" to "Prime Video", "350" to "Apple TV+", "1899" to "Max",
            "531" to "Paramount+", "15" to "Hulu", "1773" to "SkyShowtime", "76" to "Viaplay",
        )

        private val LISTS = listOf(
            "trending" to R.string.tmdb_trending,
            "popular" to R.string.entity_popular,
            "top_rated" to R.string.entity_top,
            "recent" to R.string.tmdb_recent,
            "most_voted" to R.string.tmdb_most_voted,
        )

        /** Screen names for the genres above; the English key is what TMDB is asked for. */
        val GENRE_NAMES: Map<String, Int> = mapOf(
            "Action" to R.string.genre_action,
            "Adventure" to R.string.genre_adventure,
            "Animation" to R.string.genre_animation,
            "Comedy" to R.string.genre_comedy,
            "Crime" to R.string.genre_crime,
            "Documentary" to R.string.genre_documentary,
            "Drama" to R.string.genre_drama,
            "Family" to R.string.genre_family,
            "Fantasy" to R.string.genre_fantasy,
            "History" to R.string.genre_history,
            "Horror" to R.string.genre_horror,
            "Music" to R.string.genre_music,
            "Mystery" to R.string.genre_mystery,
            "Romance" to R.string.genre_romance,
            "Science Fiction" to R.string.genre_science_fiction,
            "Thriller" to R.string.genre_thriller,
            "War" to R.string.genre_war,
            "Western" to R.string.genre_western,
            "Action & Adventure" to R.string.genre_action_adventure,
            "Kids" to R.string.genre_kids,
            "Reality" to R.string.genre_reality,
            "Sci-Fi & Fantasy" to R.string.genre_scifi_fantasy,
            "War & Politics" to R.string.genre_war_politics,
        )

        private val MOVIE_GENRES = linkedMapOf(
            "Action" to 28, "Adventure" to 12, "Animation" to 16, "Comedy" to 35, "Crime" to 80, "Documentary" to 99,
            "Drama" to 18, "Family" to 10751, "Fantasy" to 14, "History" to 36, "Horror" to 27, "Music" to 10402,
            "Mystery" to 9648, "Romance" to 10749, "Science Fiction" to 878, "Thriller" to 53, "War" to 10752, "Western" to 37,
        )

        private val TV_GENRES = linkedMapOf(
            "Action & Adventure" to 10759, "Animation" to 16, "Comedy" to 35, "Crime" to 80, "Documentary" to 99,
            "Drama" to 18, "Family" to 10751, "Kids" to 10762, "Mystery" to 9648, "Reality" to 10764,
            "Sci-Fi & Fantasy" to 10765, "War & Politics" to 10768, "Western" to 37,
        )
    }
}

/** Today as "2026-12-05"; java.time is not on the oldest TVs this runs on. */
private fun today(): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
