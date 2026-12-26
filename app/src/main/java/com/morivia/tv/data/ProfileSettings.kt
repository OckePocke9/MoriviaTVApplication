package com.morivia.tv.data

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import org.json.JSONObject

/** Settings that belong to one profile. Reloaded whenever another profile is chosen. */
class ProfileSettings(private val context: Context) {
    private var prefs: SharedPreferences? = null
    /** Where the Anime-Skip and IntroDB keys are kept: the shared settings, or a profile's own. */
    private var keyPrefs: SharedPreferences? = null
    /** Where every profile's Live TV sources are kept: the first profile's file, as before 379. */
    private var livePrefs: SharedPreferences? = null

    var blackBackground by mutableStateOf(false)
        private set
    var blackCards by mutableStateOf(false)
        private set
    /** All text a size larger, for reading from further away. */
    var largeText by mutableStateOf(false)
        private set
    var iconFollowsTheme by mutableStateOf(true)
        private set

    fun loadFor(profileId: String, keysFrom: String = profileId, liveFrom: String = profileId) {
        val p = context.stored("morivia_settings_$profileId")
        prefs = p
        livePrefs = context.stored("morivia_settings_$liveFrom")
        blackBackground = p.getBoolean(KEY_BLACK_BACKGROUND, false)
        blackCards = p.getBoolean(KEY_BLACK_CARDS, false)
        largeText = p.getBoolean("large_text", false)
        appFont = p.getString("app_font", FONT_MORIVIA) ?: FONT_MORIVIA
        com.morivia.tv.design.MoriviaFonts.choice = appFont
        iconFollowsTheme = p.getBoolean(KEY_ICON_FOLLOWS_THEME, true)
        loadPlayback(p)
        cardSize = p.getString("card_size", CARD_MEDIUM) ?: CARD_MEDIUM
        landscapeCards = p.getBoolean("landscape_cards", false)
        posterLabels = p.getBoolean("poster_labels", false)
        libraryMarks = p.getBoolean("library_marks", true)
        heroTrailers = p.getBoolean("hero_trailers", false)
        trailer4k = p.getBoolean("trailer_4k", bigMemory)
        trailerAutoplay = p.getBoolean("trailer_autoplay", true)
        trailerDelaySeconds = p.getInt("trailer_delay_seconds", TRAILER_DELAY_DEFAULT)
        trailerInBackground = p.getBoolean("trailer_in_background", false)
        trailerPauseOnScroll = p.getBoolean("trailer_pause_on_scroll", true)
        trailerButton = p.getBoolean("trailer_button", true)
        heroTrailersMuted = p.getBoolean("hero_trailers_muted", true)
        showHero = p.getBoolean("show_hero", true)
        showContinue = p.getBoolean("show_continue", true)
        showLiveRow = p.getBoolean("show_live_row", true)
        liveTv = p.getBoolean("live_tv", true)
        railLabels = p.getBoolean("rail_labels", true)
        showcaseMinutes = p.getInt("showcase_minutes", SHOWCASE_DEFAULT)
        showCatalogType = p.getBoolean("show_catalog_type", true)
        showAddonName = p.getBoolean("show_addon_name", false)
        blurUnwatched = p.getBoolean("blur_unwatched", false)
        similarSource = p.getString("similar_source", SIMILAR_AUTO) ?: SIMILAR_AUTO
        hiddenServiceLists = p.getStringSet("hidden_service_lists", emptySet()).orEmpty().toSet()
        animeId = p.getString("anime_id", ANIME_IMDB) ?: ANIME_IMDB
        simklThreshold = p.getInt("simkl_threshold", SIMKL_THRESHOLD_DEFAULT).coerceIn(SIMKL_THRESHOLD_DEFAULT, 100)
        simklRewatch = p.getString("simkl_rewatch", REWATCH_OFF)?.takeIf { it in REWATCH_MODES } ?: REWATCH_OFF
        continueDays = p.getInt("continue_days", 0)
        catalogOrder = p.getString("catalog_order", "").orEmpty().split('\n').filter { it.isNotEmpty() }
        hiddenCatalogs = p.getStringSet("hidden_catalogs", emptySet()).orEmpty().toSet()
        heroCatalogs = p.getStringSet("hero_catalogs", emptySet()).orEmpty().toSet()
        hideUnreleased = p.getBoolean("hide_unreleased", false)
        fullHero = p.getBoolean("full_hero", false)
        nextFromFurthest = p.getBoolean("next_from_furthest", false)
        showUnaired = p.getBoolean("show_unaired", false)
        upNextAt = p.getString("up_next_at", "end") ?: "end"
        delayPerOutput = p.getBoolean("delay_per_output", false)
        val keys = context.stored("morivia_settings_$keysFrom")
        keyPrefs = keys
        animeSkipId = keys.getString("anime_skip_id", "").orEmpty()
        introDbKey = keys.getString("introdb_key", "").orEmpty()
        posterPattern = keys.getString("poster_pattern", "").orEmpty()
        output = ""
        homeScreenRow = p.getBoolean("home_screen_row", true)
    }

    fun changeBlackBackground(value: Boolean) {
        blackBackground = value
        prefs?.edit { putBoolean(KEY_BLACK_BACKGROUND, value) }
    }

    fun changeLargeText(value: Boolean) {
        largeText = value
        prefs?.edit { putBoolean("large_text", value) }
    }

    /** The app's typeface: Morivia's own pair, Plus Jakarta Sans everywhere, or the device's. */
    var appFont by mutableStateOf(FONT_MORIVIA)
        private set

    fun changeAppFont(value: String) {
        appFont = value
        com.morivia.tv.design.MoriviaFonts.choice = value
        prefs?.edit { putString("app_font", value) }
    }

    /** Signed out, no profile's text settings apply: normal size, Morivia's font. Nothing saved changes. */
    fun plainText() {
        largeText = false
        appFont = FONT_MORIVIA
        com.morivia.tv.design.MoriviaFonts.choice = FONT_MORIVIA
    }

    fun changeBlackCards(value: Boolean) {
        blackCards = value
        prefs?.edit { putBoolean(KEY_BLACK_CARDS, value) }
    }

    fun changeIconFollowsTheme(value: Boolean) {
        iconFollowsTheme = value
        prefs?.edit { putBoolean(KEY_ICON_FOLLOWS_THEME, value) }
    }

    /** Where "More like this" comes from. */
    var similarSource by mutableStateOf(SIMILAR_AUTO)
        private set

    /** Service lists the viewer does not want in the Library, as "Service/list id". */
    var hiddenServiceLists by mutableStateOf<Set<String>>(emptySet())
        private set

    /** Which id anime from Simkl goes by: "imdb", "mal", "kitsu" or "tvdb". */
    var animeId by mutableStateOf(ANIME_IMDB)
        private set

    /** How far back Trakt's paused playback counts for Continue Watching, in days; 0 for all of it. */
    var continueDays by mutableIntStateOf(0)
        private set

    fun changeAnimeId(value: String) {
        animeId = value
        prefs?.edit { putString("anime_id", value) }
    }

    /** How far, in percent, a film or episode must play before Simkl marks it watched (80–100). */
    var simklThreshold by mutableIntStateOf(SIMKL_THRESHOLD_DEFAULT)
        private set

    fun changeSimklThreshold(value: Int) {
        simklThreshold = value.coerceIn(SIMKL_THRESHOLD_DEFAULT, 100)
        prefs?.edit { putInt("simkl_threshold", simklThreshold) }
    }

    /** Whether a finished play of something already watched counts again on Simkl: off, semi (asks) or auto. */
    var simklRewatch by mutableStateOf(REWATCH_OFF)
        private set

    fun changeSimklRewatch(value: String) {
        simklRewatch = value.takeIf { it in REWATCH_MODES } ?: REWATCH_OFF
        prefs?.edit { putString("simkl_rewatch", simklRewatch) }
    }

    fun setServiceListHidden(key: String, hidden: Boolean) {
        hiddenServiceLists = if (hidden) hiddenServiceLists + key else hiddenServiceLists - key
        prefs?.edit { putStringSet("hidden_service_lists", hiddenServiceLists) }
    }

    // Layout
    var cardSize by mutableStateOf(CARD_MEDIUM)
        private set
    var landscapeCards by mutableStateOf(false)
        private set
    var posterLabels by mutableStateOf(false)
        private set
    /** A small mark on cards of titles in this profile's library. */
    var libraryMarks by mutableStateOf(true)
        private set
    /** The title's trailer plays silently behind the Home hero after resting on it for a moment. */
    var heroTrailers by mutableStateOf(false)
        private set
    /** Trailers up to 4K; off keeps them at 1080p. On by default unless the device has little memory (2.3 GB or less). */
    var trailer4k by mutableStateOf(bigMemory)
        private set
    /** On a title's page, after resting on Play for a while, the title's trailer plays by itself. */
    var trailerAutoplay by mutableStateOf(true)
        private set
    /** Seconds Play rests in focus before the trailer plays by itself (3 to 15). */
    var trailerDelaySeconds by mutableIntStateOf(TRAILER_DELAY_DEFAULT)
        private set
    /** The trailer that plays by itself takes the backdrop's place, with the page still shown over it. */
    var trailerInBackground by mutableStateOf(false)
        private set
    /** A trailer in the background pauses while the page is scrolled down and goes on at the top. */
    var trailerPauseOnScroll by mutableStateOf(true)
        private set
    /** The Trailer button on a title's page. */
    var trailerButton by mutableStateOf(true)
        private set
    /** Trailers behind the Home hero play without sound. */
    var heroTrailersMuted by mutableStateOf(true)
        private set

    private val bigMemory: Boolean
        get() {
            val total = runCatching {
                val info = android.app.ActivityManager.MemoryInfo()
                (context.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager).getMemoryInfo(info)
                info.totalMem
            }.getOrDefault(0L)
            return total <= 0L || total > SMALL_MEMORY_BYTES
        }
    var showHero by mutableStateOf(true)
        private set
    var showContinue by mutableStateOf(true)
        private set
    /** Favourite live channels as a row on Home. */
    var showLiveRow by mutableStateOf(true)
        private set
    /** Live TV in the menu and on Home; off hides it everywhere, its sources are kept. */
    var liveTv by mutableStateOf(true)
        private set
    /** Small names under the icons of the closed side menu. */
    var railLabels by mutableStateOf(true)
        private set

    var showCatalogType by mutableStateOf(true)
        private set
    var showAddonName by mutableStateOf(false)
        private set
    var blurUnwatched by mutableStateOf(false)
        private set

    fun changeCardSize(value: String) {
        cardSize = value
        prefs?.edit { putString("card_size", value) }
    }

    private fun keep(key: String, value: Boolean) {
        prefs?.edit { putBoolean(key, value) }
    }

    fun changeLandscapeCards(v: Boolean) { landscapeCards = v; keep("landscape_cards", v) }
    fun changePosterLabels(v: Boolean) { posterLabels = v; keep("poster_labels", v) }
    fun changeLibraryMarks(v: Boolean) { libraryMarks = v; keep("library_marks", v) }
    fun changeHeroTrailers(v: Boolean) { heroTrailers = v; keep("hero_trailers", v) }
    fun changeTrailer4k(v: Boolean) { trailer4k = v; keep("trailer_4k", v) }
    fun changeTrailerAutoplay(v: Boolean) { trailerAutoplay = v; keep("trailer_autoplay", v) }
    fun changeTrailerDelaySeconds(v: Int) { trailerDelaySeconds = v; prefs?.edit { putInt("trailer_delay_seconds", v) } }
    fun changeTrailerInBackground(v: Boolean) { trailerInBackground = v; keep("trailer_in_background", v) }
    fun changeTrailerPauseOnScroll(v: Boolean) { trailerPauseOnScroll = v; keep("trailer_pause_on_scroll", v) }
    fun changeTrailerButton(v: Boolean) { trailerButton = v; keep("trailer_button", v) }
    fun changeHeroTrailersMuted(v: Boolean) { heroTrailersMuted = v; keep("hero_trailers_muted", v) }
    fun changeShowHero(v: Boolean) { showHero = v; keep("show_hero", v) }
    fun changeShowContinue(v: Boolean) { showContinue = v; keep("show_continue", v) }
    fun changeShowLiveRow(v: Boolean) { showLiveRow = v; keep("show_live_row", v) }
    fun changeLiveTv(v: Boolean) { liveTv = v; keep("live_tv", v) }
    fun changeRailLabels(v: Boolean) { railLabels = v; keep("rail_labels", v) }

    /** Idle minutes before the Showcase starts; 0 for never. */
    var showcaseMinutes by mutableIntStateOf(SHOWCASE_DEFAULT)
        private set

    fun changeShowcaseMinutes(value: Int) {
        showcaseMinutes = value
        prefs?.edit { putInt("showcase_minutes", value) }
    }
    fun changeShowCatalogType(v: Boolean) { showCatalogType = v; keep("show_catalog_type", v) }
    fun changeShowAddonName(v: Boolean) { showAddonName = v; keep("show_addon_name", v) }
    fun changeBlurUnwatched(v: Boolean) { blurUnwatched = v; keep("blur_unwatched", v) }

    // Home catalogs: the viewer's own order, and the ones kept off Home.
    var catalogOrder by mutableStateOf<List<String>>(emptyList())
        private set
    var hiddenCatalogs by mutableStateOf<Set<String>>(emptySet())
        private set

    /** Changes whenever Home has to be rebuilt for a new arrangement. */
    val catalogArrangement: String get() = catalogOrder.joinToString(",") + "|" + hiddenCatalogs.sorted().joinToString(",") + "|" + heroCatalogs.sorted().joinToString(",") + "|" + hideUnreleased

    /** Catalogs whose titles are featured at the top of Home; none chosen means the first rows. */
    var heroCatalogs by mutableStateOf<Set<String>>(emptySet())
        private set
    var hideUnreleased by mutableStateOf(false)
        private set
    /** The featured picture covers the whole screen. */
    var fullHero by mutableStateOf(false)
        private set
    /** Next up follows the furthest episode seen instead of the one just finished. */
    var nextFromFurthest by mutableStateOf(false)
        private set
    var showUnaired by mutableStateOf(false)
        private set
    /** When the next episode's card appears. */
    var upNextAt by mutableStateOf("end")
        private set
    /** Each loudspeaker or headphone keeps its own sound delay. */
    var delayPerOutput by mutableStateOf(false)
        private set
    /** The viewer's own Anime-Skip client ID; empty leaves that database unused. */
    var animeSkipId by mutableStateOf("")
        private set
    /** The viewer's own IntroDB key, for sending in intro and credits times. */
    var introDbKey by mutableStateOf("")
        private set

    /**
     * An address for posters with {imdb} where the title's IMDb id goes, such as a rating-poster service.
     * It goes to the account with the first profile's settings ([SharedSync]), so it comes back after signing out.
     */
    var posterPattern by mutableStateOf("")
        private set

    /** The poster from [posterPattern] for an IMDb title, or null to use the usual one. */
    fun posterFor(id: String): String? {
        val pattern = posterPattern
        if (pattern.isBlank() || !id.startsWith("tt") || "{imdb}" !in pattern) return null
        return pattern.replace("{imdb}", id.substringBefore(':'))
    }
    private var output = ""

    fun changeUpNextAt(v: String) { upNextAt = v; prefs?.edit { putString("up_next_at", v) } }
    fun changeDelayPerOutput(v: Boolean) {
        delayPerOutput = v
        keep("delay_per_output", v)
        if (!v) audioDelayMs = prefs?.getInt("audio_delay", 0) ?: 0
    }
    fun changePosterPattern(v: String) { posterPattern = v.trim(); keyPrefs?.edit { putString("poster_pattern", posterPattern) } }
    fun changeIntroDbKey(v: String) { introDbKey = v.trim(); keyPrefs?.edit { putString("introdb_key", introDbKey) } }

    /** Empties a profile's own Anime-Skip and IntroDB keys, before it starts using keys of its own. */
    fun clearKeysOf(profileId: String) {
        context.stored("morivia_settings_$profileId").edit { remove("anime_skip_id").remove("introdb_key") }
    }

    fun changeAnimeSkipId(v: String) { animeSkipId = v.trim(); keyPrefs?.edit { putString("anime_skip_id", animeSkipId) } }

    /** Called as a video starts: takes up the sound delay kept for where the sound goes now. */
    fun useOutput(key: String) {
        if (!delayPerOutput) return
        output = key
        audioDelayMs = prefs?.getInt("audio_delay_$key", prefs?.getInt("audio_delay", 0) ?: 0) ?: 0
    }

    /** Continue Watching also shows on the TV's home screen. */
    var homeScreenRow by mutableStateOf(true)
        private set

    fun setHeroCatalog(key: String, featured: Boolean) {
        heroCatalogs = if (featured) heroCatalogs + key else heroCatalogs - key
        prefs?.edit { putStringSet("hero_catalogs", heroCatalogs) }
    }
    fun changeHideUnreleased(v: Boolean) { hideUnreleased = v; keep("hide_unreleased", v) }
    fun changeFullHero(v: Boolean) { fullHero = v; keep("full_hero", v) }
    fun changeNextFromFurthest(v: Boolean) { nextFromFurthest = v; keep("next_from_furthest", v) }
    fun changeShowUnaired(v: Boolean) { showUnaired = v; keep("show_unaired", v) }
    fun changeHomeScreenRow(v: Boolean) { homeScreenRow = v; keep("home_screen_row", v) }

    fun changeCatalogOrder(keys: List<String>) {
        catalogOrder = keys
        prefs?.edit { putString("catalog_order", keys.joinToString("\n")) }
    }

    fun setCatalogHidden(key: String, hidden: Boolean) {
        hiddenCatalogs = if (hidden) hiddenCatalogs + key else hiddenCatalogs - key
        prefs?.edit { putStringSet("hidden_catalogs", hiddenCatalogs) }
    }

    /** Sorts by the viewer's order; catalogs they have not placed keep the add-on order, after the placed ones. */
    fun <T> arranged(items: List<T>, key: (T) -> String): List<T> =
        items.sortedBy { item -> catalogOrder.indexOf(key(item)).let { if (it < 0) Int.MAX_VALUE else it } }

    // Playback
    var autoplay by mutableStateOf(AUTOPLAY_MANUAL)
        private set
    var autoplayRegex by mutableStateOf("")
        private set
    var sourceWaitSeconds by mutableIntStateOf(15)
        private set
    var playerChoice by mutableStateOf(PLAYER_INTERNAL)
        private set
    /** Whether torrent (peer-to-peer) sources are played without a debrid account; off until the viewer has read the notice and agreed. */
    var p2pAllowed by mutableStateOf(false)
        private set
    var autoplayNext by mutableStateOf(true)
        private set
    var subtitleLanguage by mutableStateOf(LANGUAGE_DEFAULT)
        private set
    var audioLanguage by mutableStateOf(LANGUAGE_DEFAULT)
        private set
    var subtitleSize by mutableIntStateOf(100)
        private set
    /** An add-on's subtitle file is chosen before the video's own one in the same language. */
    var addonSubtitlesFirst by mutableStateOf(true)
        private set
    /** Add-on subtitles are listed only in the profile's subtitle languages. */
    var subtitlesPreferredOnly by mutableStateOf(false)
        private set

    /** Filters, sorting and the finer points of autoplay. */
    var rules by mutableStateOf(SourceRules())
        private set

    fun changeRules(value: SourceRules) {
        rules = value
        prefs?.edit { putString("source_rules", value.toJson()) }
    }

    /** Keeps the link that started a video and the release group of its series. */
    fun rememberStart(videoId: String, titleId: String, stream: Stream) {
        val p = prefs ?: return
        stream.bingeGroup?.let { group ->
            // The newest [BINGE_MAX] series are kept, in order, so what goes to the account stays small.
            val order = p.getString(BINGE_ORDER, null).orEmpty().split('\n').filter { it.isNotEmpty() }
            val (next, dropped) = bingeOrderAfter(order, titleId)
            p.edit {
                putString("binge_$titleId", "${stream.addon}\n$group")
                putString(BINGE_ORDER, next.joinToString("\n"))
                dropped.forEach { remove("binge_$it") }
            }
        }
        if (stream.url == null && !stream.isTorrent) return
        val links = runCatching { JSONObject(p.getString("last_links", "{}") ?: "{}") }.getOrDefault(JSONObject())
        links.put(
            videoId,
            JSONObject()
                .put("at", System.currentTimeMillis())
                .put("addon", stream.addon).put("name", stream.name).put("description", stream.description)
                .put("url", stream.url ?: "").put("infoHash", stream.infoHash ?: "")
                .put("fileIdx", stream.fileIdx ?: -1).put("binge", stream.bingeGroup ?: "")
                .put("headers", JSONObject(stream.headers)),
        )
        // Only the most recent fifty are kept.
        while (links.length() > 50) {
            val oldest = links.keys().asSequence().minByOrNull { links.optJSONObject(it)?.optLong("at") ?: 0L } ?: break
            links.remove(oldest)
        }
        p.edit { putString("last_links", links.toString()) }
    }

    /** The link that played this video last, if it is still young enough. */
    fun lastLink(videoId: String): Stream? {
        val p = prefs ?: return null
        val links = runCatching { JSONObject(p.getString("last_links", "{}") ?: "{}") }.getOrNull() ?: return null
        val o = links.optJSONObject(videoId) ?: return null
        if (System.currentTimeMillis() - o.optLong("at") > rules.reuseHours * 3_600_000L) return null
        val headers = o.optJSONObject("headers")
        return Stream(
            addon = o.optString("addon"),
            name = o.optString("name"),
            description = o.optString("description"),
            url = o.optString("url").takeIf { it.isNotBlank() },
            externalUrl = null,
            ytId = null,
            infoHash = o.optString("infoHash").takeIf { it.isNotBlank() },
            headers = buildMap { headers?.keys()?.forEach { put(it, headers.optString(it)) } },
            bingeGroup = o.optString("binge").takeIf { it.isNotBlank() },
            fileIdx = o.optInt("fileIdx", -1).takeIf { it >= 0 },
        )
    }

    /** Files the viewer chose to play without Dolby Vision (as HDR10), by source; at most the last 200. */
    fun withoutDolby(identity: String): Boolean = prefs?.getStringSet("no_dolby", emptySet())?.contains(identity.hashCode().toString()) == true

    fun setWithoutDolby(identity: String, value: Boolean) {
        val p = prefs ?: return
        val key = identity.hashCode().toString()
        val now = p.getStringSet("no_dolby", emptySet()).orEmpty().toMutableSet()
        if (value) now += key else now -= key
        p.edit { putStringSet("no_dolby", now.toList().takeLast(200).toSet()) }
    }

    /** A profile's live TV sources and favourite channels; kept under its own id, so profiles never share them. */
    fun liveData(profileId: String): JSONObject = runCatching { JSONObject(livePrefs?.getString("live_$profileId", "{}") ?: "{}") }.getOrDefault(JSONObject())

    fun saveLiveData(profileId: String, data: JSONObject) {
        livePrefs?.edit { putString("live_$profileId", data.toString()) }
    }

    /**
     * Copy settings: [to]'s Live TV sources and favourites become [from]'s, in the first profile's file read by its
     * name, so this also works before any profile has been opened since the app started (393).
     */
    fun copyLiveData(from: String, to: String, firstId: String) {
        val first = context.stored("morivia_settings_$firstId")
        first.edit { putString(liveKey(to), liveCopyOf(first.getString(liveKey(from), null))) }
    }

    fun forgetLink(videoId: String) {
        val p = prefs ?: return
        val links = runCatching { JSONObject(p.getString("last_links", "{}") ?: "{}") }.getOrNull() ?: return
        links.remove(videoId)
        p.edit { putString("last_links", links.toString()) }
    }

    /** The add-on and release group last watched of a series, as "addon\ngroup". */
    fun bingeFor(titleId: String): String? = prefs?.getString("binge_$titleId", null)

    /** A soft glow in the theme's colour around the poster in focus. */
    var focusGlow by mutableStateOf(false)
        private set
    /** Whether the side menu always shows its names. */
    var sidebarNames by mutableStateOf(false)
        private set
    /** Focus changes without zooming and sliding, for quicker browsing. */
    var reduceMotion by mutableStateOf(false)
        private set
    /** Rows the viewer does not want on a title's page. */
    var hiddenDetail by mutableStateOf<Set<String>>(emptySet())
        private set
    /** How the MPV player decodes video: "auto", "direct" or "off". */
    var mpvDecoding by mutableStateOf(MPV_AUTO)
        private set

    fun changeFocusGlow(value: Boolean) {
        focusGlow = value
        prefs?.edit { putBoolean("focus_glow", value) }
    }

    fun changeSidebarNames(value: Boolean) {
        sidebarNames = value
        prefs?.edit { putBoolean("sidebar_names", value) }
    }

    fun changeReduceMotion(value: Boolean) {
        reduceMotion = value
        prefs?.edit { putBoolean("reduce_motion", value) }
    }

    fun showDetail(section: String, shown: Boolean) {
        hiddenDetail = if (shown) hiddenDetail - section else hiddenDetail + section
        prefs?.edit { putStringSet("hidden_detail", hiddenDetail) }
    }

    fun changeMpvDecoding(value: String) {
        mpvDecoding = value
        prefs?.edit { putString("mpv_decoding", value) }
    }

    private fun loadPlayback(p: SharedPreferences) {
        focusGlow = p.getBoolean("focus_glow", false)
        sidebarNames = p.getBoolean("sidebar_names", false)
        reduceMotion = p.getBoolean("reduce_motion", false)
        hiddenDetail = p.getStringSet("hidden_detail", emptySet()).orEmpty().toSet()
        mpvDecoding = p.getString("mpv_decoding", MPV_AUTO) ?: MPV_AUTO
        rules = SourceRules.parse(p.getString("source_rules", null))
        autoplay = p.getString("autoplay", AUTOPLAY_MANUAL) ?: AUTOPLAY_MANUAL
        autoplayRegex = p.getString("autoplay_regex", "") ?: ""
        sourceWaitSeconds = p.getInt("source_wait", 15)
        playerChoice = p.getString("player", PLAYER_INTERNAL) ?: PLAYER_INTERNAL
        autoplayNext = p.getBoolean("autoplay_next", true)
        p2pAllowed = p.getBoolean("p2p_allowed", false)
        // The one old switch for every part becomes the starting value of each part's own switch.
        val skipAll = p.getBoolean("skip_auto", false)
        skipIntroAuto = p.getBoolean("skip_auto_intro", skipAll)
        skipRecapAuto = p.getBoolean("skip_auto_recap", skipAll)
        skipCreditsAuto = p.getBoolean("skip_auto_credits", skipAll)
        mpvOnFail = p.getBoolean("mpv_on_fail", true)
        animePlayer = p.getString("anime_player", ANIME_PLAYER_SAME) ?: ANIME_PLAYER_SAME
        // The TV keeps its own frame rate: Match frame rate was taken away, whatever was kept before.
        matchFrameRate = false
        nightLevel = p.getInt("night_level", 0)
        skipSilence = p.getBoolean("skip_silence", false)
        stillWatchingAfter = p.getInt("still_watching", 3)
        subtitleColor = p.getString("subtitle_color", SUBTITLE_WHITE) ?: SUBTITLE_WHITE
        subtitleBackground = p.getBoolean("subtitle_background", false)
        subtitleOutline = p.getBoolean("subtitle_outline", true)
        subtitleRaise = p.getInt("subtitle_raise", 0)
        audioDelayMs = p.getInt("audio_delay", 0)
        volumeBoost = p.getInt("volume_boost", 0)
        tunneling = p.getBoolean("tunneling", false)
        externalSkipTimes = p.getBoolean("external_skip_times", true)
        audioDecoders = p.getString("audio_decoders", DECODERS_AUTO) ?: DECODERS_AUTO
        maxAudioChannels = p.getInt("max_channels", 0)
        downmix = p.getBoolean("downmix", false)
        passthrough = p.getBoolean("dolby_passthrough", true)
        centerLevel = p.getInt("mix_center", -3)
        lfeLevel = p.getInt("mix_lfe", StereoMix.LFE_OFF)
        keepMixVolume = p.getBoolean("mix_keep_volume", false)
        buffer = BufferChoices(
            // The old switch for a longer buffer becomes four minutes ahead.
            aheadSeconds = p.getInt("buffer_ahead", if (p.getBoolean("long_buffer", false)) 240 else BufferChoices.STANDARD_AHEAD),
            startMs = p.getInt("buffer_start", 0),
            memoryMb = p.getInt("buffer_memory", 0),
            diskMb = p.getInt("buffer_disk", 0),
            connections = p.getInt("buffer_connections", 1),
            chunkMb = p.getInt("buffer_chunk", 8),
        )
        dolbyVision = p.getString("dolby_vision", DolbyVision.AUTO) ?: DolbyVision.AUTO
        convertProfile5 = p.getBoolean("dv5_convert", false)
        dropHdr10Plus = p.getBoolean("drop_hdr10_plus", false)
        matchResolution = p.getBoolean("match_resolution", false)
        dimControlsOnHdr = p.getBoolean("dim_hdr_controls", true)
        secondSubtitleLanguage = p.getString("subtitle_language_2", LANGUAGE_OFF) ?: LANGUAGE_OFF
        hideSoundDescriptions = p.getBoolean("hide_sdh", false)
        assStyles = p.getBoolean("ass_styles", true)
        autoSyncSubtitles = p.getBoolean("auto_sync_subtitles", false)
        assIntoVideo = p.getBoolean("ass_into_video", false)
        subtitleBold = p.getBoolean("subtitle_bold", false)
        subtitleLanguage = p.getString("subtitle_language", LANGUAGE_DEFAULT) ?: LANGUAGE_DEFAULT
        addonSubtitlesFirst = p.getBoolean("addon_subtitles_first", true)
        subtitlesPreferredOnly = p.getBoolean("subtitles_preferred_only", false)
        audioLanguage = p.getString("audio_language", LANGUAGE_DEFAULT) ?: LANGUAGE_DEFAULT
        subtitleSize = p.getInt("subtitle_size", 100)
        subtitleStyle = SubtitleStyle.fromJson(p.getString("subtitle_style", null))
        forcedSubtitles = p.getBoolean("forced_subtitles", false)
        onlyPreferredSubtitles = p.getBoolean("only_preferred_subtitles", false)
    }

    fun changeAutoplay(mode: String, regex: String = autoplayRegex) {
        autoplay = mode
        autoplayRegex = regex
        prefs?.edit { putString("autoplay", mode).putString("autoplay_regex", regex) }
    }

    fun changeSourceWait(seconds: Int) {
        sourceWaitSeconds = seconds
        prefs?.edit { putInt("source_wait", seconds) }
    }

    fun changePlayer(choice: String) {
        playerChoice = choice
        prefs?.edit { putString("player", choice) }
    }

    fun changeP2pAllowed(value: Boolean) {
        p2pAllowed = value
        prefs?.edit { putBoolean("p2p_allowed", value) }
    }

    // The player's extras.
    var skipIntroAuto by mutableStateOf(false)
        private set
    var skipRecapAuto by mutableStateOf(false)
        private set
    var skipCreditsAuto by mutableStateOf(false)
        private set
    /** A source the standard player cannot start is opened in MPV before another source is tried. */
    var mpvOnFail by mutableStateOf(true)
        private set
    /** The player for anime: [ANIME_PLAYER_SAME] follows [playerChoice], else [PLAYER_INTERNAL] or [PLAYER_MPV]. */
    var animePlayer by mutableStateOf(ANIME_PLAYER_SAME)
        private set

    fun skipsAutomatically(kind: SkipSegment.Kind): Boolean = when (kind) {
        SkipSegment.Kind.Intro -> skipIntroAuto
        SkipSegment.Kind.Recap -> skipRecapAuto
        SkipSegment.Kind.Outro -> skipCreditsAuto
    }

    /** The engine anime goes to, or null when anime follows the usual player choice or this is not anime. */
    fun animeEngine(meta: MetaDetail?): String? {
        if (animePlayer == ANIME_PLAYER_SAME || meta == null || !isAnime(meta)) return null
        return animePlayer
    }

    /** Whether the standard player or MPV opens this title when nothing else decides. */
    fun usesMpv(meta: MetaDetail?): Boolean = (animeEngine(meta) ?: playerChoice) == PLAYER_MPV
    var matchFrameRate by mutableStateOf(false)
        private set
    var nightLevel by mutableIntStateOf(0)
        private set
    var skipSilence by mutableStateOf(false)
        private set
    var stillWatchingAfter by mutableIntStateOf(3)
        private set
    var subtitleColor by mutableStateOf(SUBTITLE_WHITE)
        private set
    var subtitleBackground by mutableStateOf(false)
        private set
    var subtitleOutline by mutableStateOf(true)
        private set
    var subtitleRaise by mutableIntStateOf(0)
        private set

    /** Sound and loading extras. */
    var audioDelayMs by mutableIntStateOf(0)
        private set
    var volumeBoost by mutableIntStateOf(0)
        private set
    /** Whether intro, recap and credits times go along when a video opens in another player app. */
    var externalSkipTimes by mutableStateOf(true)
        private set
    var tunneling by mutableStateOf(false)
        private set
    var buffer by mutableStateOf(BufferChoices())
        private set
    var secondSubtitleLanguage by mutableStateOf(LANGUAGE_OFF)
        private set
    var hideSoundDescriptions by mutableStateOf(false)
        private set
    /** An add-on's subtitle file is matched to the film by itself once, soon after it starts. */
    var autoSyncSubtitles by mutableStateOf(false)
        private set
    /** ASS/SSA subtitles keep the file's own fonts, colours and positions, drawn by libass. */
    var assStyles by mutableStateOf(true)
        private set
    /** Styled subtitles are drawn into the picture at the video's size instead of over it at the screen's. */
    var assIntoVideo by mutableStateOf(false)
        private set
    var subtitleBold by mutableStateOf(false)
        private set

    /** Dolby Vision, HDR10+ and the display. */
    var dolbyVision by mutableStateOf(DolbyVision.AUTO)
        private set
    var convertProfile5 by mutableStateOf(false)
        private set
    var dropHdr10Plus by mutableStateOf(false)
        private set
    var matchResolution by mutableStateOf(false)
        private set
    var dimControlsOnHdr by mutableStateOf(true)
        private set

    fun changeDolbyVision(v: String) { dolbyVision = v; prefs?.edit { putString("dolby_vision", v) } }
    fun changeConvertProfile5(v: Boolean) { convertProfile5 = v; keep("dv5_convert", v) }
    fun changeDropHdr10Plus(v: Boolean) { dropHdr10Plus = v; keep("drop_hdr10_plus", v) }
    fun changeMatchResolution(v: Boolean) { matchResolution = v; keep("match_resolution", v) }
    fun changeDimControlsOnHdr(v: Boolean) { dimControlsOnHdr = v; keep("dim_hdr_controls", v) }

    fun changeAudioDelay(ms: Int) {
        audioDelayMs = ms.coerceIn(-2000, 2000)
        val key = if (delayPerOutput && output.isNotEmpty()) "audio_delay_$output" else "audio_delay"
        prefs?.edit { putInt(key, audioDelayMs) }
    }
    fun changeVolumeBoost(db: Int) { volumeBoost = db; prefs?.edit { putInt("volume_boost", db) } }
    fun changeTunneling(v: Boolean) { tunneling = v; keep("tunneling", v) }
    fun changeExternalSkipTimes(v: Boolean) { externalSkipTimes = v; keep("external_skip_times", v) }
    fun changeBuffer(v: BufferChoices) {
        buffer = v
        prefs?.edit {
            putInt("buffer_ahead", v.aheadSeconds)
            putInt("buffer_start", v.startMs)
            putInt("buffer_memory", v.memoryMb)
            putInt("buffer_disk", v.diskMb)
            putInt("buffer_connections", v.connections)
            putInt("buffer_chunk", v.chunkMb)
        }
    }
    fun changeSecondSubtitleLanguage(code: String) { secondSubtitleLanguage = code; prefs?.edit { putString("subtitle_language_2", code) } }
    fun changeHideSoundDescriptions(v: Boolean) { hideSoundDescriptions = v; keep("hide_sdh", v) }
    fun changeAssStyles(v: Boolean) { assStyles = v; keep("ass_styles", v) }
    fun changeAutoSyncSubtitles(v: Boolean) { autoSyncSubtitles = v; keep("auto_sync_subtitles", v) }
    fun changeAssIntoVideo(v: Boolean) { assIntoVideo = v; keep("ass_into_video", v) }
    fun changeSubtitleBold(v: Boolean) { subtitleBold = v; keep("subtitle_bold", v) }

    var subtitleStyle by mutableStateOf(SubtitleStyle())
        private set
    /** Only the video's forced words when the sound is already in the subtitle language. */
    var forcedSubtitles by mutableStateOf(false)
        private set
    /** The player's list shows only the languages chosen here. */
    var onlyPreferredSubtitles by mutableStateOf(false)
        private set

    fun changeSubtitleStyle(v: SubtitleStyle) { subtitleStyle = v; prefs?.edit { putString("subtitle_style", v.toJson()) } }
    fun changeForcedSubtitles(v: Boolean) { forcedSubtitles = v; keep("forced_subtitles", v) }
    fun changeOnlyPreferredSubtitles(v: Boolean) { onlyPreferredSubtitles = v; keep("only_preferred_subtitles", v) }

    /** How subtitles look goes back to how Morivia comes. */
    fun resetSubtitleStyle() {
        changeSubtitleStyle(SubtitleStyle())
        changeSubtitleColor(SUBTITLE_WHITE)
        changeSubtitleBold(false)
        changeSubtitleOutline(true)
        changeSubtitleBackground(false)
        changeSubtitleRaise(0)
        changeSubtitleSize(100)
    }

    /** Decoding and mixing of surround sound. */
    var audioDecoders by mutableStateOf(DECODERS_AUTO)
        private set
    var maxAudioChannels by mutableIntStateOf(0)
        private set
    var downmix by mutableStateOf(false)
        private set

    /** Dolby Digital (AC-3) and Dolby Digital Plus (E-AC-3, Atmos too) go to the TV or receiver undecoded when it takes them. */
    var passthrough by mutableStateOf(true)
        private set
    var centerLevel by mutableIntStateOf(-3)
        private set
    var lfeLevel by mutableIntStateOf(StereoMix.LFE_OFF)
        private set
    var keepMixVolume by mutableStateOf(false)
        private set

    fun changeAudioDecoders(v: String) { audioDecoders = v; prefs?.edit { putString("audio_decoders", v) } }
    fun changeMaxAudioChannels(v: Int) { maxAudioChannels = v; prefs?.edit { putInt("max_channels", v) } }
    fun changeDownmix(v: Boolean) { downmix = v; keep("downmix", v) }
    fun changePassthrough(v: Boolean) { passthrough = v; prefs?.edit { putBoolean("dolby_passthrough", v) } }
    fun changeCenterLevel(db: Int) { centerLevel = db; prefs?.edit { putInt("mix_center", db) } }
    fun changeLfeLevel(db: Int) { lfeLevel = db; prefs?.edit { putInt("mix_lfe", db) } }
    fun changeKeepMixVolume(v: Boolean) { keepMixVolume = v; keep("mix_keep_volume", v) }

    fun changeSkipIntroAuto(v: Boolean) { skipIntroAuto = v; keep("skip_auto_intro", v) }
    fun changeSkipRecapAuto(v: Boolean) { skipRecapAuto = v; keep("skip_auto_recap", v) }
    fun changeSkipCreditsAuto(v: Boolean) { skipCreditsAuto = v; keep("skip_auto_credits", v) }
    fun changeMpvOnFail(v: Boolean) { mpvOnFail = v; keep("mpv_on_fail", v) }
    fun changeAnimePlayer(v: String) { animePlayer = v; prefs?.edit { putString("anime_player", v) } }
    fun changeMatchFrameRate(v: Boolean) { matchFrameRate = v; keep("match_frame_rate", v) }
    fun changeSkipSilence(v: Boolean) { skipSilence = v; keep("skip_silence", v) }
    fun changeSubtitleBackground(v: Boolean) { subtitleBackground = v; keep("subtitle_background", v) }
    fun changeSubtitleOutline(v: Boolean) { subtitleOutline = v; keep("subtitle_outline", v) }
    fun changeNightLevel(v: Int) { nightLevel = v; prefs?.edit { putInt("night_level", v) } }
    fun changeStillWatchingAfter(v: Int) { stillWatchingAfter = v; prefs?.edit { putInt("still_watching", v) } }
    fun changeSubtitleRaise(v: Int) { subtitleRaise = v; prefs?.edit { putInt("subtitle_raise", v) } }
    fun changeSubtitleColor(v: String) { subtitleColor = v; prefs?.edit { putString("subtitle_color", v) } }

    fun changeAutoplayNext(value: Boolean) {
        autoplayNext = value
        prefs?.edit { putBoolean("autoplay_next", value) }
    }

    fun changeSubtitleLanguage(code: String) {
        subtitleLanguage = code
        prefs?.edit { putString("subtitle_language", code) }
    }

    fun changeAddonSubtitlesFirst(v: Boolean) { addonSubtitlesFirst = v; keep("addon_subtitles_first", v) }
    fun changeSubtitlesPreferredOnly(v: Boolean) { subtitlesPreferredOnly = v; keep("subtitles_preferred_only", v) }

    fun changeAudioLanguage(code: String) {
        audioLanguage = code
        prefs?.edit { putString("audio_language", code) }
    }

    fun changeSubtitleSize(percent: Int) {
        subtitleSize = percent
        prefs?.edit { putInt("subtitle_size", percent) }
    }

    /**
     * Takes a deleted profile's Live TV sources out of the first profile's file, where every profile's are kept (392).
     * Written only when they are there, so a profile without them changes nothing.
     */
    fun forgetLiveData(profileId: String, firstId: String) {
        val first = context.stored("morivia_settings_$firstId")
        if (liveKeyToForget(first.all.keys, profileId) != null) first.edit { remove(liveKey(profileId)) }
    }

    /** Removes a deleted profile's settings file. */
    fun deleteFor(profileId: String) {
        context.deleteSharedPreferences("morivia_settings_$profileId")
    }

    companion object {
        /** At or below this much memory (2355 MiB) trailers stay at 1080p unless 4K is chosen. */
        private const val SMALL_MEMORY_BYTES = 2355L * 1024 * 1024
        const val TRAILER_DELAY_DEFAULT = 7
        const val SHOWCASE_DEFAULT = 5
        const val MPV_AUTO = "auto"
        const val MPV_DIRECT = "direct"
        const val MPV_OFF = "off"
        const val ANIME_IMDB = "imdb"
        const val ANIME_MAL = "mal"
        const val ANIME_KITSU = "kitsu"
        const val ANIME_TVDB = "tvdb"
        val ANIME_IDS = listOf(ANIME_IMDB, ANIME_MAL, ANIME_KITSU, ANIME_TVDB)
        const val SIMKL_THRESHOLD_DEFAULT = 80
        val SIMKL_THRESHOLDS = listOf(80, 85, 90, 95, 100)
        const val REWATCH_OFF = "off"
        const val REWATCH_SEMI = "semi"
        const val REWATCH_AUTO = "auto"
        val REWATCH_MODES = listOf(REWATCH_OFF, REWATCH_SEMI, REWATCH_AUTO)
        const val SIMILAR_AUTO = "auto"
        const val SIMILAR_TMDB = "tmdb"
        const val SIMILAR_TRAKT = "trakt"
        const val SIMILAR_SIMKL = "simkl"
        const val SUBTITLE_WHITE = "white"
        const val SUBTITLE_YELLOW = "yellow"
        const val SUBTITLE_CYAN = "cyan"
        const val SUBTITLE_GREEN = "green"
        const val CARD_SMALL = "small"
        const val CARD_MEDIUM = "medium"
        const val CARD_LARGE = "large"
        const val AUTOPLAY_MANUAL = "manual"
        const val AUTOPLAY_FIRST = "first"
        const val AUTOPLAY_MATCH = "match"
        const val PLAYER_INTERNAL = "internal"
        const val ANIME_PLAYER_SAME = "same"
        const val FONT_MORIVIA = "morivia"
        const val FONT_JAKARTA = "jakarta"
        const val FONT_DEVICE = "device"

        private val ANIME_ID_PREFIXES = listOf("kitsu:", "mal:", "anilist:", "anidb:")

        /** Anime: an anime database id, an "Anime" genre, or Japanese animation. */
        fun isAnime(meta: MetaDetail): Boolean =
            ANIME_ID_PREFIXES.any { meta.id.startsWith(it) } ||
                meta.genres.any { it.equals("anime", ignoreCase = true) } ||
                (meta.genres.any { it.equals("animation", ignoreCase = true) } && meta.country.orEmpty().contains("japan", ignoreCase = true))
        const val PLAYER_MPV = "mpv"
        const val PLAYER_EXTERNAL = "external"
        const val PLAYER_ASK = "ask"
        const val DECODERS_DEVICE = "device"
        const val DECODERS_AUTO = "auto"
        const val DECODERS_APP = "app"
        const val LANGUAGE_AUTO = "auto"
        /** What subtitles and sound are set to until the viewer picks something else. */
        const val LANGUAGE_DEFAULT = "en"
        const val LANGUAGE_OFF = "off"
        const val LANGUAGE_DEVICE = "device"

        private const val KEY_BLACK_BACKGROUND = "black_background"
        private const val KEY_BLACK_CARDS = "black_cards"
        private const val KEY_ICON_FOLLOWS_THEME = "icon_follows_theme"
    }
}

/** The entry that holds a profile's Live TV sources in the first profile's settings file. */
internal fun liveKey(profileId: String): String = "live_$profileId"

/** The Live TV entry of a deleted profile that is to be taken out of [keys], or null when it has none (392). */
internal fun liveKeyToForget(keys: Set<String>, profileId: String): String? = liveKey(profileId).takeIf { it in keys }

/** What a copied Live TV entry holds: the source's sources and favourites, or none when it has no entry (393). */
internal fun liveCopyOf(saved: String?): String = runCatching { JSONObject(saved ?: "{}") }.getOrDefault(JSONObject()).toString()
