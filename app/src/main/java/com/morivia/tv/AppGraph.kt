package com.morivia.tv

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import com.morivia.tv.data.Addon
import com.morivia.tv.data.AddonCatalog
import com.morivia.tv.R
import com.morivia.tv.data.AddonStore
import com.morivia.tv.data.rowTitles
import com.morivia.tv.data.DebridStore
import com.morivia.tv.data.HistoryStore
import com.morivia.tv.data.CollectionStore
import com.morivia.tv.data.SimklStore
import com.morivia.tv.data.AccountStore
import com.morivia.tv.data.CatalogSource
import com.morivia.tv.data.SessionMode
import com.morivia.tv.data.SessionStore
import com.morivia.tv.data.MetaPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import com.morivia.tv.data.ProfileSettings
import com.morivia.tv.data.ProfileStore
import com.morivia.tv.data.SearchModel
import com.morivia.tv.data.DiscoverModel
import com.morivia.tv.data.BrowseModel
import com.morivia.tv.data.DetailModel
import com.morivia.tv.data.PlayRequest
import com.morivia.tv.data.StreamModel
import com.morivia.tv.design.MoriviaTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withPermit

sealed interface Screen {
    data object Loading : Screen
    data object SignInMenu : Screen
    data object SignInQr : Screen
    /** Sign Up: the same code page, with a QR code that opens the site's page for a new account. */
    data object SignUpQr : Screen
    data class SignInEmail(val signUp: Boolean) : Screen
    data object WhoIsWatching : Screen
    data class ProfileEditor(val profileId: String?, val fromSettings: Boolean = false) : Screen
    data object Main : Screen

    /** The start menu and the pages behind it share one moving wall of posters. */
    val signIn: Boolean get() = this is SignInMenu || this is SignInQr || this is SignUpQr || this is SignInEmail
}

/** One Home row: a catalog from an installed add-on. */
data class HomeRow(
    val addon: Addon,
    val catalog: AddonCatalog,
    val items: List<MetaPreview>,
    /** Fixed choices for the catalog, such as a genre. */
    val extras: Map<String, String> = emptyMap(),
    /** Shown instead of the catalog's name, for example the genre. */
    val title: String? = null,
    /** Set when the row is one of the viewer's collections. */
    val collectionId: String? = null,
    /** The folder inside the collection that is open; empty for the collection's own catalogs. */
    val folderId: String? = null,
    /** Where Back goes from this row's own page. */
    val parent: HomeRow? = null,
) {
    val key: String get() = collectionId?.let { "collection/$it" + folderId?.let { f -> "/$f" }.orEmpty() } ?: ("${addon.id}/${catalog.type}/${catalog.id}" + extras.entries.joinToString("") { "/${it.key}=${it.value}" })
    val name: String get() = title ?: catalog.name
}

sealed interface HomeState {
    data object Loading : HomeState
    data object Failed : HomeState
    data object NoAddons : HomeState
    data class Ready(val hero: List<MetaPreview>, val rows: List<HomeRow>, val revision: Int) : HomeState
}

/** The app's shared state: stores, the current screen and Home content. */
// Every store holds the application context only (see init), which lives as long as the app.
@android.annotation.SuppressLint("StaticFieldLeak")
object AppGraph {
    lateinit var profiles: ProfileStore
        private set
    lateinit var session: SessionStore
        private set
    lateinit var account: AccountStore
        private set
    lateinit var catalogs: CatalogSource
        private set
    lateinit var settings: ProfileSettings
        private set
    /** Never loaded for a profile: how every setting is out of the box. */
    lateinit var defaults: ProfileSettings
        private set
    lateinit var updates: com.morivia.tv.data.UpdateStore
        private set
    lateinit var experience: com.morivia.tv.data.ExperienceStore
        private set
    lateinit var sync: com.morivia.tv.data.AccountSync
    lateinit var devices: com.morivia.tv.data.DeviceRegistration
    /** The first profile's settings, plugins and collections on the account, and the connected TVs. */
    lateinit var shared: com.morivia.tv.data.SharedSync
        private set

    /** API keys both ways with morivia.app. */
    lateinit var keys: com.morivia.tv.data.KeySync
        private set
    lateinit var party: com.morivia.tv.data.WatchParty
        private set
    lateinit var simkl: SimklStore
        private set
    lateinit var trakt: com.morivia.tv.data.TraktStore
        private set
    lateinit var mdblist: com.morivia.tv.data.MdblistStore
        private set
    /** Settings → Tracking → Sources, for the open profile. */
    lateinit var sources: com.morivia.tv.data.TrackingSources
        private set
    lateinit var tmdb: com.morivia.tv.data.TmdbStore
        private set
    lateinit var media: com.morivia.tv.data.MediaStore
        private set
    lateinit var plugins: com.morivia.tv.data.PluginStore
        private set

    /** What Home can show as rows: the media servers' libraries, then the add-ons' catalogs. */
    fun homeCatalogs(): List<Pair<Addon, AddonCatalog>> =
        (media.sources() + addons.addons).flatMap { addon -> addon.catalogs.filter { !it.needsInput }.map { addon to it } }

    /** Copies the watched marks and positions from the media servers onto this device. */
    suspend fun importMediaHistory(server: com.morivia.tv.data.MediaServer): Boolean {
        val profile = profiles.activeId
        val found = runCatching { media.history(server) }.getOrNull() ?: return false
        if (profiles.activeId != profile) return false
        history.import(found)
        return true
    }

    /** The connected tracking services, for the Library and watchlists. */
    val trackSources: List<com.morivia.tv.data.TrackSource> get() = listOf(trakt, simkl, mdblist).filter { it.connected }

    // The last pages visited, not every one since the app opened.
    private val relatedCache = object : LinkedHashMap<String, List<MetaPreview>>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<MetaPreview>>?) = size > 60
    }

    /** "More like this" from Trakt or Simkl, remembered so going back finds the same row. */
    suspend fun related(source: String, type: String, id: String): List<MetaPreview> {
        val key = "$source/$type/$id"
        relatedCache[key]?.let { return it }
        val found = when (source) {
            ProfileSettings.SIMILAR_SIMKL -> if (id.startsWith("tt")) simkl.related(type, id) else emptyList()
            else -> if (id.startsWith("tt")) com.morivia.tv.data.TraktPublic.related(type, id) else emptyList()
        }
        if (found.isNotEmpty()) relatedCache[key] = found
        return found
    }

    fun knownRelated(source: String, type: String, id: String): List<MetaPreview> = relatedCache["$source/$type/$id"].orEmpty()

    /** Keeps the viewer's score here and sends it to the connected services. */
    fun rate(title: MetaPreview, stars: Int?) {
        history.setRating(title.id, stars)
        ratingChanges++
        if (!title.id.startsWith("tt")) return
        ratingsSending.incrementAndGet()
        scope.launch {
            val failed = try {
                // Trakt keeps every TV's scores the same; Settings → Tracking → Ratings adds Simkl or MDBList.
                val to = sources.ratings
                listOf(
                    trakt.connected && runCatching { trakt.rate(title, stars) }.isFailure,
                    to == com.morivia.tv.data.TrackingSources.SIMKL && simkl.connected && runCatching { simkl.rate(title, stars) }.isFailure,
                    to == com.morivia.tv.data.TrackingSources.MDBLIST && mdblist.connected && runCatching { mdblist.rate(title, stars) }.isFailure,
                ).any { it }
            } finally {
                ratingsSending.decrementAndGet()
                ratingChanges++
            }
            if (failed) showNotice(com.morivia.tv.R.string.tracking_sync_failed)
        }
    }

    /** Takes a title out of Continue Watching here and in Trakt's paused list. */
    fun removeFromContinue(titleId: String) {
        history.removeFromContinue(titleId)
        if (trakt.connected && titleId.startsWith("tt")) {
            scope.launch {
                if (runCatching { trakt.removePlayback(titleId) }.isFailure) showNotice(com.morivia.tv.R.string.tracking_sync_failed)
            }
        }
    }

    /** Copies Trakt's watched marks and positions onto this device. */
    suspend fun syncTrakt(): Boolean {
        if (!trakt.connected) return false
        val profile = profiles.activeId
        val found = runCatching { trakt.history() }.getOrNull() ?: return false
        if (profiles.activeId != profile) return false
        val days = settings.continueDays
        val since = System.currentTimeMillis() - days * 86_400_000L
        val progress = if (days > 0) found.progress.filter { it.updatedAt >= since } else found.progress
        importTracked(com.morivia.tv.data.TrackingSources.TRAKT, found.copy(progress = progress))
        noteWatchedSeries(profile)
        runCatching { trakt.refreshName() }
        pullRatings()
        return true
    }

    /**
     * Every series with a watched episode is held against its aired episodes, so one seen to the end gets its
     * mark on the poster without its page being opened first. A few at a time; one that cannot be read is skipped.
     */
    private suspend fun noteWatchedSeries(profile: String?) {
        val ids = history.seriesWithWatchedEpisodes()
        if (ids.isEmpty()) return
        val gate = kotlinx.coroutines.sync.Semaphore(SERIES_CHECK_AT_ONCE)
        kotlinx.coroutines.coroutineScope {
            ids.forEach { id ->
                launch {
                    val meta = gate.withPermit { runCatching { addons.meta("series", id) }.getOrNull() } ?: return@launch
                    if (profiles.activeId == profile) history.noteSeries(meta)
                }
            }
        }
    }

    /**
     * Takes a service's watched marks onto this device, and its positions only when it is the
     * profile's Watch Progress source: Continue Watching follows one service at a time.
     */
    private fun importTracked(service: String, found: com.morivia.tv.data.TrackHistory) {
        history.import(if (sources.progress == service) found else found.copy(progress = emptyList()))
        sources.markSynced(service)
    }

    /** Copies MDBList's watched marks and positions onto this device. */
    suspend fun syncMdblist(): Boolean {
        if (!mdblist.connected) return false
        val profile = profiles.activeId
        val found = runCatching { mdblist.history() }.getOrNull() ?: return false
        if (profiles.activeId != profile) return false
        importTracked(com.morivia.tv.data.TrackingSources.MDBLIST, found)
        return true
    }

    /** Syncs one service by its key in [com.morivia.tv.data.TrackingSources]. */
    suspend fun syncService(service: String): Boolean = when (service) {
        com.morivia.tv.data.TrackingSources.TRAKT -> syncTrakt()
        com.morivia.tv.data.TrackingSources.SIMKL -> syncSimkl()
        com.morivia.tv.data.TrackingSources.MDBLIST -> syncMdblist()
        com.morivia.tv.data.TrackingSources.MORIVIA -> syncMorivia()
        else -> false
    }

    /**
     * What Simkl and MDBList have marked watched that Trakt has not: films ("tt…") and episodes
     * ("tt…:season:episode"). Titles without an IMDb id are left out, Trakt could not place them.
     */
    suspend fun missingOnTrakt(): Set<String> {
        val onTrakt = trakt.history().watched
        val elsewhere = mutableSetOf<String>()
        if (simkl.connected) elsewhere += simkl.history().watched
        if (mdblist.connected) elsewhere += mdblist.history().watched
        elsewhere += importedWatched().keys
        return elsewhere.filter { it.startsWith("tt") && it !in onTrakt }.toSet()
    }

    /** Counts repeated plays in Trakt's history; removes nothing. */
    suspend fun traktDuplicates(): com.morivia.tv.data.TraktDuplicates = trakt.duplicates()

    /**
     * Watched marks handed to this TV as a file (`watched-import.json` in the app's own folder on
     * the device: key → ISO time watched), used once by Copy history to Trakt.
     */
    private fun importedWatched(): Map<String, String> = runCatching {
        val file = java.io.File(appContext.getExternalFilesDir(null), "watched-import.json")
        if (!file.exists()) return emptyMap()
        val o = org.json.JSONObject(file.readText())
        o.keys().asSequence().associateWith { o.optString(it) }.filterValues { it.isNotBlank() }
    }.getOrDefault(emptyMap())

    /** Removes the given plays from Trakt's history and reads it back; returns how many went. */
    suspend fun removeTraktRepeats(ids: List<Long>): Int {
        val removed = trakt.removePlays(ids)
        android.util.Log.i("MoriviaTracking", "Removed from Trakt: $removed of ${ids.size} repeated plays")
        runCatching { syncTrakt() }
        return removed
    }

    /** Adds [keys] to Trakt and reads Trakt's history back. */
    suspend fun copyToTrakt(keys: Set<String>): Pair<Int, Int> {
        val added = trakt.addHistory(keys, importedWatched())
        android.util.Log.i("MoriviaTracking", "Copied to Trakt: ${added.first} films, ${added.second} episodes of ${keys.size}")
        runCatching { syncTrakt() }
        return added
    }

    /** Morivia's own history: fetched from the account again (a guest keeps it on this TV only). */
    suspend fun syncMorivia(): Boolean {
        if (account.signedIn) {
            sync.pull(force = true)
            kotlinx.coroutines.delay(150)
            while (sync.syncing) kotlinx.coroutines.delay(200)
        }
        sources.markSynced(com.morivia.tv.data.TrackingSources.MORIVIA)
        return !sync.failed
    }

    /** Picks where Continue Watching and resume positions come from, and fetches them at once. */
    fun changeProgressSource(service: String) {
        sources.changeProgress(service)
        scope.launch { syncService(service) }
    }

    /**
     * How much the profile has watched: on Morivia (this profile's marks) and on each connected
     * service, read from the service itself. A service that is not connected or cannot be read is null.
     */
    suspend fun watchCounts(services: Collection<String>): Map<String, com.morivia.tv.data.WatchCounts?> {
        val counts = linkedMapOf<String, com.morivia.tv.data.WatchCounts?>()
        counts[com.morivia.tv.data.TrackingSources.MORIVIA] = com.morivia.tv.data.WatchCounts.of(history.moriviaWatched())
        suspend fun read(service: String, connected: Boolean, load: suspend () -> com.morivia.tv.data.TrackHistory) {
            if (service !in services) return
            counts[service] = if (!connected) null else runCatching { com.morivia.tv.data.WatchCounts.of(load().watched) }
                // Leaving the page cancels the read: that is no failure and must not go on to the next service.
                .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
                .onFailure { android.util.Log.w("MoriviaTracking", "$service could not be read: ${it.javaClass.simpleName} ${it.message?.take(200)}") }
                .getOrNull()
        }
        read(com.morivia.tv.data.TrackingSources.TRAKT, trakt.connected) { trakt.history() }
        read(com.morivia.tv.data.TrackingSources.SIMKL, simkl.connected) { simkl.history() }
        read(com.morivia.tv.data.TrackingSources.MDBLIST, mdblist.connected) { mdblist.history() }
        return counts
    }

    /** Where "More like this" is read from, as the title page and the end of a video ask for it. */
    val similarSource: String get() = when (sources.similar) {
        // TMDB needs its key and Simkl its sign-in; without them Trakt's public list stands in.
        com.morivia.tv.data.TrackingSources.TMDB -> if (tmdb.connected) ProfileSettings.SIMILAR_TMDB else ProfileSettings.SIMILAR_TRAKT
        com.morivia.tv.data.TrackingSources.SIMKL -> if (simkl.connected) ProfileSettings.SIMILAR_SIMKL else ProfileSettings.SIMILAR_TRAKT
        else -> ProfileSettings.SIMILAR_TRAKT
    }

    @Volatile private var ratingChanges = 0
    /** Scores on their way to Trakt: Trakt cannot be read as the whole truth until they arrive. */
    private val ratingsSending = java.util.concurrent.atomic.AtomicInteger(0)
    private var ratingsAt = 0L

    /** A quick look for scores given on other devices, at most every two minutes. */
    fun refreshRatings() {
        if (!trakt.connected || System.currentTimeMillis() - ratingsAt < 2 * 60_000L) return
        ratingsAt = System.currentTimeMillis()
        scope.launch { pullRatings() }
    }

    /**
     * Scores live in Trakt, so every TV shows the same ones.
     * Scores given on this TV that Trakt does not have yet are sent up once per profile first.
     */
    private suspend fun pullRatings() {
        if (!trakt.connected) return
        val profile = profiles.activeId ?: return
        if (ratingsSending.get() > 0) return
        val before = ratingChanges
        var scores = runCatching { trakt.myRatings() }.getOrNull() ?: return
        val prefs = appContext.getSharedPreferences("morivia_sync", android.content.Context.MODE_PRIVATE)
        if (!prefs.getBoolean("ratings_sent_$profile", false)) {
            val missing = history.allRatings().filterKeys { it.startsWith("tt") && it !in scores }
            if (missing.isNotEmpty() && runCatching { trakt.rateAll(missing) }.isFailure) return
            prefs.edit { putBoolean("ratings_sent_$profile", true) }
            scores = scores + missing
        }
        ratingsAt = System.currentTimeMillis()
        // A score given here while Trakt was being read wins; the next look picks it up.
        if (profiles.activeId != profile || ratingChanges != before || ratingsSending.get() > 0) return
        history.replaceRatings(profile, scores + history.allRatings().filterKeys { !it.startsWith("tt") })
    }

    /** Copies Simkl's watched marks onto this device. */
    suspend fun syncSimkl(): Boolean {
        if (!simkl.connected) return false
        val profile = profiles.activeId
        val found = runCatching { simkl.history() }.getOrNull() ?: return false
        if (profiles.activeId != profile) return false
        val positions = if (sources.progress == com.morivia.tv.data.TrackingSources.SIMKL) runCatching { simkl.playback() }.getOrDefault(emptyList()) else emptyList()
        importTracked(com.morivia.tv.data.TrackingSources.SIMKL, found.copy(progress = positions))
        runCatching { simkl.refreshName() }
        return true
    }
    lateinit var collections: CollectionStore
        private set
    lateinit var debrid: DebridStore
        private set
    lateinit var history: HistoryStore
    lateinit var live: com.morivia.tv.data.LiveTvStore
        private set
    lateinit var addons: AddonStore
        private set
    private lateinit var appContext: Context

    /**
     * The app's own work, kept apart from any screen. A failure in one piece of background work (a sync, a
     * refresh) is noted and stays there: it never closes the app.
     */
    val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Main.immediate +
            kotlinx.coroutines.CoroutineExceptionHandler { _, e -> android.util.Log.w("Morivia", "Background work failed: ${e.javaClass.simpleName}") },
    )

    /** The Search tab: what was typed and what was found, kept while other tabs are open. */
    val search = SearchModel(scope, { addons }, { tmdb }, { media }) {
        profiles.activeId?.let { appContext.getSharedPreferences("morivia_search_$it", Context.MODE_PRIVATE) }
    }

    /** The Discover tab: the chosen type, catalog and genre. */
    val discover = DiscoverModel(scope, { addons }) { tmdb }

    /** The Movies and Series tabs. */
    val browse = BrowseModel(
        store = { addons },
        homeSources = {
            settings.arranged(homeCatalogs()) { (addon, catalog) -> catalogKey(addon, catalog) }
                .filter { (addon, catalog) -> catalogKey(addon, catalog) !in settings.hiddenCatalogs }
        },
    )

    /** The open title page. */
    val detail = DetailModel(scope, { addons }, { tmdb }) { simkl }

    /** The way back through title, person and company pages. */
    val trail = com.morivia.tv.data.Trail(detail)

    /** Every catalog a collection can use: the add-ons' and, with a TMDB key, TMDB's lists. */
    fun collectionCatalogs(): List<Pair<Addon, AddonCatalog>> =
        homeCatalogs() + (if (tmdb.connected) tmdb.source.catalogs.map { tmdb.source to it } else emptyList())

    /** The source list for the title or episode about to play. */
    val streams = StreamModel(scope, { addons }, { media }) { plugins }.also { model ->
        model.found = { list ->
            if (debrid.resolving) debrid.checkCached(list.mapNotNull { if (it.isTorrent) it.infoHash else it.debridLink?.second })
        }
    }

    /** What the player is showing, or null. */
    var playing by mutableStateOf<PlayRequest?>(null)

    var screen by mutableStateOf<Screen>(Screen.Loading)

    /** A theme being previewed app-wide in Appearance (resting on a colour), or null. */
    var previewTheme by mutableStateOf<MoriviaTheme?>(null)

    /** The open tab and Settings section, kept while other screens (like the profile editor) are shown. */
    var mainTab by mutableStateOf("HOME")
    var settingsSection by mutableStateOf("")

    /** Set by "Open add-ons" and the like: Settings opens with focus on the section's first setting, not on the list. */
    var settingsIntoPane = false

    /** Who's watching was opened from Settings ("Switch profile"): Back returns there instead of leaving the app. */
    var whoFromSettings = false

    /** Which sign-in button had focus, so focus returns to it. */
    var signInFocus by mutableIntStateOf(0)

    /** Posters gliding behind the sign-in pages. */
    var wallPosters by mutableStateOf<List<String>>(emptyList())
        private set

    var home by mutableStateOf<HomeState>(HomeState.Loading)
        private set

    /** The add-on list revision Home was built from; a change means Home reloads. */
    private var homeRevision = -1
    private var homeArrangement = ""
    private var homeJob: Job? = null
    private var homeRetryJob: Job? = null

    /** A catalog opened with "See All", shown over the current tab, or null. */
    var seeAll by mutableStateOf<HomeRow?>(null)

    /** Continue Watching's own page, with every title in progress. */
    var continueAll by mutableStateOf(false)

    /** The YouTube id of the trailer playing over everything, or null. */
    var trailer by mutableStateOf<String?>(null)

    /** The title's other trailers, tried in turn when YouTube does not allow the one playing outside its own app. */
    var trailerOthers: List<String> = emptyList()

    /** True while the trailer playing started by itself on a title's page: any key stops it. */
    var trailerAuto by mutableStateOf(false)

    /** Plays the first of [ids]; the rest wait in case it cannot play. [auto]: started by itself, without controls. */
    fun playTrailers(ids: List<String>, auto: Boolean = false) {
        if (com.morivia.tv.data.YouTubeTrailers.TRAILERS_PAUSED && !BuildConfig.OFFLINE_TRAILER_TEST) { if (!auto) showNotice(R.string.trailers_paused); return }
        val list = ids.distinct()
        if (list.isEmpty()) return
        trailerOthers = list.drop(1)
        trailerAuto = auto
        trailer = list.first()
    }

    /** The channels channel up and down move through: the list the playing channel was picked from. */
    private var liveList: List<com.morivia.tv.data.LiveChannel> = emptyList()

    /** The channel last played, so Live TV puts focus back on it when the player closes; cleared once used. */
    var lastChannel: String? = null

    fun playChannel(channel: com.morivia.tv.data.LiveChannel, list: List<com.morivia.tv.data.LiveChannel>) {
        liveList = list
        lastChannel = channel.key
        playing = com.morivia.tv.data.PlayRequest(
            liveStream(channel, channel.url),
            channel.name,
            live.nowAndNext(channel).first?.title,
            channel = channel.key,
        )
    }

    /** A programme that already aired, from the provider's archive. */
    fun playCatchUp(channel: com.morivia.tv.data.LiveChannel, programme: com.morivia.tv.data.LiveProgramme) {
        val url = live.catchUp(channel, programme) ?: return
        playing = com.morivia.tv.data.PlayRequest(liveStream(channel, url), programme.title, channel.name)
    }

    /** Channel up (+1) or down (-1) from the one playing. */
    fun stepChannel(delta: Int) {
        val key = playing?.channel ?: return
        if (liveList.isEmpty()) return
        val at = liveList.indexOfFirst { it.key == key }.coerceAtLeast(0)
        playChannel(liveList[(at + delta).mod(liveList.size)], liveList)
    }

    private fun liveStream(channel: com.morivia.tv.data.LiveChannel, url: String) = com.morivia.tv.data.Stream(
        addon = live.sources.firstOrNull { it.id == channel.sourceId }?.name.orEmpty(),
        name = channel.name, description = "", url = url, externalUrl = null, ytId = null, infoHash = null,
        headers = emptyMap(), bingeGroup = null, clearKey = channel.clearKey,
    )

    // The trailer ids of titles whose menu was opened, read ahead so Trailer starts at once.
    private val trailerIds = java.util.concurrent.ConcurrentHashMap<String, List<String>>()

    private suspend fun trailerIdsOf(item: MetaPreview): List<String> =
        trailerIds[item.type + "/" + item.id] ?: runCatching { addons.meta(item.type, item.id) }.getOrNull()?.trailers.orEmpty()
            .also { if (it.isNotEmpty()) trailerIds[item.type + "/" + item.id] = it }

    /** Reads a title's trailer and its video files ahead, while its menu is open, so choosing Trailer starts it at once. */
    fun prepareTrailerOf(item: MetaPreview) {
        if (com.morivia.tv.data.YouTubeTrailers.TRAILERS_PAUSED) return
        scope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val first = trailerIdsOf(item).firstOrNull() ?: return@launch
            runCatching { com.morivia.tv.data.YouTubeTrailers.resolve(first, com.morivia.tv.data.YouTubeTrailers.maxHeight(settings.trailer4k)) }
        }
    }

    /**
     * A title the viewer rests on (a card, the hero): its page, ratings and logo are read ahead, so the page opens
     * with everything in place at once (see DetailModel.readAhead).
     */
    fun readTitleAhead(item: MetaPreview) {
        detail.readAhead(item) { meta ->
            if (mdblist.showsRatings) runCatching { mdblist.ratings(meta.id, meta.type == "movie") }
            meta.logo?.let { logo ->
                coil3.SingletonImageLoader.get(appContext).enqueue(coil3.request.ImageRequest.Builder(appContext).data(logo).build())
            }
        }
    }

    /** Plays the first trailer of a title known only from its card, reading its page first. */
    fun playTrailerOf(item: MetaPreview, auto: Boolean = false) {
        if (com.morivia.tv.data.YouTubeTrailers.TRAILERS_PAUSED && !BuildConfig.OFFLINE_TRAILER_TEST) { if (!auto) showNotice(R.string.trailers_paused); return }
        scope.launch {
            val ids = trailerIdsOf(item)
            if (ids.isNotEmpty()) playTrailers(ids, auto) else if (!auto) showNotice(R.string.trailer_none)
        }
    }

    /** A short message shown at the bottom of the screen for a few seconds. */
    var notice by mutableStateOf<Int?>(null)
        private set
    private var noticeJob: Job? = null

    /** Episodes in a row that started by themselves since a key was last pressed. */
    var autoEpisodes = 0

    /** Torrent sources are listed when a debrid account turns them into links, or, without one, when P2P is turned on. */
    val torrentSources: Boolean get() = debrid.resolving || settings.p2pAllowed

    /** A source this TV can offer: what the debrid account holds, or, with no debrid account and P2P on, any torrent. */
    fun offers(stream: com.morivia.tv.data.Stream): Boolean =
        debrid.offers(stream) || (stream.isTorrent && !stream.markedUncached && !debrid.resolving && settings.p2pAllowed)

    /** A string from the resources, for work that runs outside a screen. */
    fun text(textRes: Int, vararg args: Any): String = com.morivia.tv.data.AppLanguage.texts(appContext).getString(textRes, *args)

    fun showNotice(textRes: Int) {
        notice = textRes
        noticeJob?.cancel()
        noticeJob = scope.launch {
            delay(3500)
            notice = null
        }
    }

    fun init(context: Context) {
        appContext = context.applicationContext
        session = SessionStore(appContext).also { it.load() }
        account = AccountStore(appContext).also { it.load() }
        // The session ended on the server or was cleared: back to the sign-in menu.
        if (session.mode == SessionMode.ACCOUNT && !account.signedIn) {
            session.set(SessionMode.SIGNED_OUT)
            // Not chosen by the viewer: the start menu says so, as Nuvio TV does.
            signedOutNotice = true
        }
        // An account deleted elsewhere still has a working access token for a while: back to the sign-in menu at once.
        if (session.mode == SessionMode.ACCOUNT) scope.launch { checkAccountAtStart() }
        // An account has its own profiles; without one the TV shows those made without an account.
        profiles = ProfileStore(appContext).also { it.use(if (session.mode == SessionMode.ACCOUNT) account.userId else null) }
        catalogs = CatalogSource(appContext)
        settings = ProfileSettings(appContext)
        defaults = ProfileSettings(appContext)
        tmdb = com.morivia.tv.data.TmdbStore(appContext)
        addons = AddonStore(appContext).also { it.migrate(profiles.profiles.map { p -> p.id }) }
        addons.tmdb = tmdb
        media = com.morivia.tv.data.MediaStore(appContext, scope)
        addons.media = media
        plugins = com.morivia.tv.data.PluginStore(appContext)
        debrid = DebridStore(appContext)
        history = HistoryStore(appContext)
        history.fromFurthest = { settings.nextFromFurthest }
        history.showUnaired = { settings.showUnaired }
        history.progressSince = { sources.progressSince() }
        live = com.morivia.tv.data.LiveTvStore(settings)
        collections = CollectionStore(appContext)
        simkl = SimklStore(appContext, scope)
        trakt = com.morivia.tv.data.TraktStore(appContext, scope)
        mdblist = com.morivia.tv.data.MdblistStore(appContext, scope)
        sources = com.morivia.tv.data.TrackingSources(appContext)
        updates = com.morivia.tv.data.UpdateStore(appContext, scope) { showNotice(R.string.update_ready_notice) }
        updates.checkDaily()
        party = com.morivia.tv.data.WatchParty(appContext, account, scope)
        // Add-ons or titles that arrive from the account change what Home shows.
        sync = com.morivia.tv.data.AccountSync(appContext, account, profiles, addons, history, scope) {
            if (screen == Screen.Main) loadHome()
        }
        history.sync = sync
        // The account's list of TVs (shown on morivia.app): sent at every sign-in and at a start already signed in.
        devices = com.morivia.tv.data.DeviceRegistration(appContext, account) { sync.deviceId }
        scope.launch {
            androidx.compose.runtime.snapshotFlow { account.userId }.collect { id ->
                if (id != null) {
                    dropAheadTvLogin()
                    launch(kotlinx.coroutines.Dispatchers.IO) { devices.signedIn() }
                } else {
                    devices.signedOut()
                    // The server ended the session while the app was open (the account deleted, or this TV removed
                    // from it on morivia.app): the account is left as by Sign out, and the start menu says so.
                    launch {
                        delay(UNEXPECTED_SIGN_OUT_SETTLE_MS)
                        if (account.userId == null && session.mode == SessionMode.ACCOUNT && !signingOut) leaveAccountUnexpected()
                    }
                }
            }
        }
        sync.removeProfile = { id ->
            // Removed on the account while it was in use here: back to Who's watching.
            val inUse = profiles.activeId == id
            deleteProfile(id, onAccount = false)
            if (inUse && screen is Screen.Main) screen = Screen.WhoIsWatching
        }
        experience = com.morivia.tv.data.ExperienceStore(appContext)
        shared = com.morivia.tv.data.SharedSync(appContext, account, profiles, scope)
        shared.applied = { kind -> sharedArrived(kind) }
        shared.numberOf = { sync.numberOf(it) }
        keys = com.morivia.tv.data.KeySync(appContext, account, profiles)
        keys.slots = ::keySlots
        keys.takeOwnLogin = { changeOwnLogin(it, true) }
        keys.refused = { showNotice(R.string.account_key_refused) }
        // A key typed, changed or cleared on this TV goes to the account a moment later.
        scope.launch {
            androidx.compose.runtime.snapshotFlow { keySnapshot() }
                .distinctUntilChanged()
                .drop(1)
                .collectLatest {
                    kotlinx.coroutines.delay(KEY_PUSH_AFTER_MS)
                    syncKeys()
                }
        }
        // A failure here (an older account database without these tables) never marks the account sync as failed.
        sync.isPlaying = { playing != null }
        sync.alsoPull = {
            try {
                shared.sync()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("MoriviaSync", "Shared sync skipped: ${e.message}")
            }
            syncKeys()
        }
        separateAccountProfiles()
        dropRemovedFeatureKeys()
        profiles.active?.let { loadProfileData(it.id) }
        wallPosters = catalogs.savedWallPosters()
    }

    /**
     * Once: settings kept by features that were removed (ratings on cards and the Cloud library) are
     * deleted from every profile, so they neither stay on the TV nor travel to the account again.
     */
    private fun dropRemovedFeatureKeys() {
        val done = appContext.getSharedPreferences("morivia_cleanup", Context.MODE_PRIVATE)
        if (done.getBoolean("removed_features_2", false)) return
        val folder = java.io.File(appContext.applicationInfo.dataDir, "shared_prefs")
        folder.listFiles().orEmpty().map { it.name.removeSuffix(".xml") }.forEach { name ->
            when {
                name.startsWith("morivia_settings_") -> appContext.getSharedPreferences(name, Context.MODE_PRIVATE).edit { remove("card_ratings").remove("search_newest") }
                name.startsWith("morivia_debrid_") -> appContext.getSharedPreferences(name, Context.MODE_PRIVATE).edit { remove("cloud") }
            }
        }
        done.edit { putBoolean("removed_features_2", true) }
    }

    /**
     * Once, for a TV that signed in before accounts had profiles of their own: the profiles it has were
     * shared by the guest and the account. They are cleared with what they kept, so the account shows
     * its own profiles only and a guest starts by making one.
     */
    private fun separateAccountProfiles() {
        val prefs = appContext.getSharedPreferences("morivia_session", Context.MODE_PRIVATE)
        if (prefs.getBoolean("profiles_separated", false)) return
        prefs.edit { putBoolean("profiles_separated", true) }
        if (session.mode != SessionMode.ACCOUNT) return
        profiles.guestIds().forEach { forgetProfileData(it) }
        profiles.clearGuests()
        appContext.getSharedPreferences("morivia_sync", Context.MODE_PRIVATE).edit { clear() }
    }

    /**
     * Runs while the loading screen shows and returns when the next screen is ready to be seen: the
     * account's profiles are here, Home has its rows, and the sign-in pages have their posters.
     */
    suspend fun warmUp() {
        if (session.mode == SessionMode.SIGNED_OUT) {
            // The list of films, then their pictures: the wall is whole when the sign-in page shows.
            kotlinx.coroutines.withTimeoutOrNull(WALL_WAIT_MS) {
                wallPosters = catalogs.refreshWallPosters()
                loadWallPictures()
            }
            return
        }
        // Signed in, the wall is not shown now: its list is kept fresh for the next time, and its pictures
        // wait until the app has opened. Loaded during the loading screen they made its first second stutter.
        scope.launch {
            wallPosters = catalogs.refreshWallPosters()
            kotlinx.coroutines.delay(WALL_LATER_MS)
            loadWallPictures()
        }
        if (session.mode == SessionMode.ACCOUNT) kotlinx.coroutines.withTimeoutOrNull(PROFILES_WAIT_MS) { sync.fetchProfiles() }
        // Home is only built when a profile opens by itself; otherwise the viewer picks one first.
        if (startPageNow() == com.morivia.tv.data.StartPage.HOME) {
            if (profiles.activeId == null) enterProfile(profiles.profiles.first(), navigate = false) else loadHome()
            prepareProfile()
        }
    }

    /** True while the TV is used without an account. */
    val guest: Boolean get() = session.mode == SessionMode.GUEST

    /**
     * Waits until the open profile is ready to use: what the account has for it is fetched, Home is
     * built, the pictures Home opens with are there and Discover has its first page. Gives up after
     * a while, so the app still opens without a network.
     */
    private suspend fun prepareProfile() {
        kotlinx.coroutines.withTimeoutOrNull(HOME_WAIT_MS) {
            if (session.mode == SessionMode.ACCOUNT) {
                // The account is asked at once. As Nuvio TV, Home does not wait for it when this TV already has the
                // account's add-on list: Home is built from that, and rebuilt once only if the fetch changes the list.
                // Only the first entry on this TV waits a moment for the list, so Home does not first open empty.
                val wait = com.morivia.tv.data.AddonWait.forEntry(signedIn = true, listHere = sync.addonListHere)
                val round = sync.addonRounds
                if ((sync.pull() || sync.addonsPending) && wait > 0) {
                    kotlinx.coroutines.withTimeoutOrNull(wait) {
                        androidx.compose.runtime.snapshotFlow { sync.addonRounds }.first { it > round }
                    }
                }
            }
            // Built anew when the add-ons changed meanwhile, never from the list as it was before they came.
            loadHome(force = homeRevision != addons.revision && home !is HomeState.Ready)

            homeJob?.join()
            androidx.compose.runtime.snapshotFlow { home }.first { it !is HomeState.Loading }
            kotlinx.coroutines.coroutineScope {
                launch { kotlinx.coroutines.withTimeoutOrNull(PICTURES_WAIT_MS) { loadHomePictures() } }
                launch {
                    runCatching {
                        discover.ensure()
                        discover.pager?.let { if (it.items.isEmpty() && !it.loading) it.loadMore() }
                    }
                }
            }
        }
    }

    /** The pictures Home shows first: the featured title and the start of the first rows. */
    private suspend fun loadHomePictures() = kotlinx.coroutines.coroutineScope {
        val ready = home as? HomeState.Ready ?: return@coroutineScope
        val metrics = appContext.resources.displayMetrics
        val loader = coil3.SingletonImageLoader.get(appContext)
        val cardWidth = (128 * metrics.density).toInt()
        val featured = ready.hero.firstOrNull()
        val wide = listOfNotNull(featured?.background)
        val small = listOfNotNull(featured?.logo) +
            ready.rows.take(HOME_ROWS_READY).flatMap { row -> row.items.take(HOME_CARDS_READY).mapNotNull { it.poster } }
        (wide.map { it to (metrics.widthPixels to metrics.heightPixels) } + small.distinct().map { it to (cardWidth to cardWidth * 3 / 2) })
            .map { (url, size) ->
                async {
                    runCatching {
                        val result = loader.execute(coil3.request.ImageRequest.Builder(appContext).data(url).size(size.first, size.second).build())
                        // Handed to the graphics chip now, while the loading screen shows: sent on Home's first
                        // frame instead, the big picture and the posters held that frame up for a long moment.
                        ((result as? coil3.request.SuccessResult)?.image as? coil3.BitmapImage)?.bitmap?.prepareToDraw()
                    }
                }
            }.awaitAll()
    }

    fun screenAfterLoading(): Screen {
        // Signed out after the menu was left once: the TV is used without an account, as a guest is.
        if (session.mode == SessionMode.SIGNED_OUT && session.seenStart) useWithoutAccount()
        return startScreen()
    }

    private fun startScreen(): Screen = when (startPageNow()) {
        com.morivia.tv.data.StartPage.MENU -> Screen.SignInMenu
        com.morivia.tv.data.StartPage.HOME -> {
            if (profiles.activeId == null) enterProfile(profiles.profiles.first(), navigate = false)
            Screen.Main
        }
        com.morivia.tv.data.StartPage.WHO_IS_WATCHING -> Screen.WhoIsWatching
    }

    private fun startPageNow() = com.morivia.tv.data.startPage(
        session.mode, session.seenStart, profiles.profiles.size, profiles.profiles.firstOrNull()?.locked == true,
        com.morivia.tv.data.AppPrefs.rememberLastProfile, profiles.active?.locked,
    )

    /** True when the app tile, back from the TV's home screen, may carry on in Home as the profile used last. */
    val staysOnReturn: Boolean
        get() = com.morivia.tv.data.AppPrefs.rememberLastProfile && profiles.active?.locked == false

    /**
     * The app was left (Exit or Back) and opened again while it still ran in the background: it lands where a
     * cold start would, Who's watching or Home as the profile used last, and not on the page it was left on.
     * Called before the first frame, so the page it was left on never shows.
     */
    fun reopened() {
        if (playing != null || (screen != Screen.Main && screen != Screen.WhoIsWatching)) return
        // A fresh opening starts on Home, not on the tab or page the app was left on.
        if (screen == Screen.Main) {
            mainTab = "HOME"
            settingsSection = ""
            trail.clear()
        }
        when (startPageNow()) {
            com.morivia.tv.data.StartPage.WHO_IS_WATCHING -> if (screen == Screen.Main) screen = Screen.WhoIsWatching
            com.morivia.tv.data.StartPage.HOME -> if (screen == Screen.WhoIsWatching) profiles.active?.let { enterProfile(it) }
            com.morivia.tv.data.StartPage.MENU -> Unit
        }
    }

    /** Fetches the wall's pictures at the size they are shown in, so they are there when it is drawn. */
    private suspend fun loadWallPictures() = kotlinx.coroutines.coroutineScope {
        val density = appContext.resources.displayMetrics.density
        val width = (com.morivia.tv.start.WALL_POSTER_DP * density).toInt()
        val loader = coil3.SingletonImageLoader.get(appContext)
        // A few at a time: all at once they fill the graphics card's queue and what is on screen stutters.
        val gate = kotlinx.coroutines.sync.Semaphore(WALL_AT_ONCE)
        wallPosters.map { url ->
            async {
                gate.withPermit {
                    loader.execute(coil3.request.ImageRequest.Builder(appContext).data(url).size(width, width * 3 / 2).build())
                }
            }
        }.awaitAll()
    }

    private const val WALL_WAIT_MS = 8_000L
    private const val WALL_LATER_MS = 20_000L
    private const val WALL_AT_ONCE = 3
    private const val PROFILES_WAIT_MS = 6_000L
    private const val HOME_WAIT_MS = 15_000L
    /** How often, and how far apart (times the attempt), a Home row that could not be read is asked for again. */
    private const val HOME_ROW_RETRIES = 10
    private const val HOME_ROW_RETRY_MS = 15_000L
    private const val SERIES_CHECK_AT_ONCE = 4
    /**
     * Until the start menu has faded in. Clearing waits for that: a guest's sign-out deletes what was
     * saved, and doing it in the middle of the fade made the fade stutter.
     */
    private const val SIGN_OUT_FADE_MS = 1_200L
    /** The longest a sign-out waits for the wall's pictures before the start menu fades in. */
    private const val SIGN_OUT_WALL_MS = 450L
    /** A theme picked in Settings goes to the account this long after the last pick. */
    private const val THEME_SEND_AFTER_MS = 1_500L
    private const val SYNC_START_MS = 400L
    private const val PICTURES_WAIT_MS = 6_000L
    private const val HOME_ROWS_READY = 4
    private const val HOME_CARDS_READY = 9
    /** The loading screen between the profile picker and Home never just flashes by. */
    private const val PROFILE_LOADING_MIN_MS = 700L
    /** The longest a profile waits for the picture of the sign-in pages before its things are read anyway. */
    private const val COVER_WAIT_MS = 300L
    private const val KEY_PUSH_AFTER_MS = 2_000L

    // ---- A sign-in code made ahead ----

    /** The code made ahead (it stays until the next one has come), the request making one, and codes made while idle. */
    @Volatile private var tvLoginAhead: com.morivia.tv.data.TvLogin? = null
    private var tvLoginAheadJob: Job? = null
    private var tvLoginAheadMade = 0

    /**
     * Keeps a sign-in code ready while the start menu is up (`TvCodeAhead`): a new one a little before the one held
     * could no longer be shown for five minutes, which is then dropped; seven in a row at most while nobody presses
     * anything. [active]: the viewer did something on the menu (opened it, moved on it, opened a page), which starts
     * that count again.
     */
    fun prefetchTvLogin(active: Boolean = false) {
        if (!account.server.configured || account.signedIn) return
        if (active) tvLoginAheadMade = 0
        if (tvLoginAheadJob?.isActive == true) return
        val now = System.currentTimeMillis()
        val held = tvLoginAhead
        if (!com.morivia.tv.data.TvCodeAhead.wantsNew(held?.expiresAtMs, now, tvLoginAheadMade)) {
            // The idle count is used up and the code held can no longer be shown: it goes; the page makes its own.
            if (held != null && !com.morivia.tv.data.TvCodeAhead.usable(held.expiresAtMs, now)) {
                tvLoginAhead = null
                dropTvLogin(held)
            }
            return
        }
        tvLoginAheadMade++
        tvLoginAheadJob = scope.launch {
            val made = runCatching { account.startTvLogin() }.onFailure { e ->
                if (e is kotlinx.coroutines.CancellationException) throw e
            }.getOrNull() ?: return@launch
            if (account.signedIn) {
                dropTvLogin(made)
                return@launch
            }
            // The code it replaces stays usable until this one is here; then it goes from the server.
            val old = tvLoginAhead
            tvLoginAhead = made
            if (old != null) dropTvLogin(old)
        }
    }

    /**
     * The code made ahead, if the server still gives it five minutes and the margin; on screen it counts down from a
     * full five minutes. The next one is made at once for the time after. Null when there is none; the page then asks
     * itself.
     */
    fun takeTvLogin(): com.morivia.tv.data.TvLogin? {
        val now = System.currentTimeMillis()
        val held = tvLoginAhead
        tvLoginAhead = null
        val ready = held?.takeIf { com.morivia.tv.data.TvCodeAhead.usable(it.expiresAtMs, now) }
        if (held != null && ready == null) dropTvLogin(held)
        prefetchTvLogin(active = true)
        return ready?.copy(expiresAtMs = com.morivia.tv.data.TvCodeAhead.shownUntil(ready.expiresAtMs, now))
    }

    /** A code the TV no longer shows goes from the server, so it can no longer be approved. Never waited for. */
    fun dropTvLogin(login: com.morivia.tv.data.TvLogin) {
        scope.launch(Dispatchers.IO) { runCatching { account.dropTvLogin(login) } }
    }

    /** Signed in by any route: the code kept ready is not needed any more. */
    private fun dropAheadTvLogin() {
        tvLoginAheadJob?.cancel()
        tvLoginAhead?.let(::dropTvLogin)
        tvLoginAhead = null
    }

    fun continueAsGuest() {
        finishSignOut()
        signInFocus = 1
        session.markSeen()
        session.set(SessionMode.GUEST)
        // Never an account's profiles. Without one the TV gets one profile of its own and goes straight in;
        // with several, or a PIN, the picker asks first.
        profiles.use(null)
        enterWithoutAccount()
    }

    /** Gives the TV used without an account its one profile when it has none yet. */
    private fun ensureGuestProfile() {
        if (profiles.profiles.isNotEmpty()) return
        profiles.create(com.morivia.tv.data.GUEST_PROFILE_NAME, MoriviaTheme.ORIGINAL)
    }

    /** Into the app without an account: one open profile goes straight to Home through Loading, else Who's watching. */
    private fun enterWithoutAccount() {
        ensureGuestProfile()
        val only = profiles.profiles.singleOrNull()?.takeIf { !it.locked }
        if (only != null) enterProfile(only) else screen = Screen.WhoIsWatching
    }

    /** Called once the account server has given this TV a session. */
    fun accountSignedIn() {
        finishSignOut()
        // A new sign-in takes the account's keys first; a key missing on this TV never removes one there.
        keys.newSession()
        shared.newSession()
        signInFocus = 0
        signInFromApp = false
        session.markSeen()
        // What was used without an account goes along to the account's first profile once that is fetched.
        sync.guestCarry = if (session.mode == SessionMode.GUEST && profiles.activeId != null) {
            com.morivia.tv.data.GuestCarry.Snapshot(history.library, history.positions().toList(), history.moriviaWatched())
        } else {
            null
        }
        session.set(SessionMode.ACCOUNT)
        profiles.use(account.userId)
        // Who's watching opens with the account's profiles already on it. The account's Essential / Advanced choice is
        // asked for alongside, so the first-time choice shows after Loading only when the account has none.
        scope.launch {
            val choice = launch {
                runCatching { shared.takeExperienceAtSignIn() }
                experience.reload()
            }
            sync.fetchProfiles()
            kotlinx.coroutines.withTimeoutOrNull(EXPERIENCE_AT_SIGN_IN_MS) { choice.join() }
            // Signing in always leads to the account's profiles (Oscar), in the theme and icon of its first profile;
            // a new account without one shows Add profile there.
            val first = profiles.profiles.firstOrNull()?.theme ?: MoriviaTheme.ORIGINAL
            profiles.rememberTheme(first)
            showLauncherIcon(first)
            screen = Screen.WhoIsWatching
        }
    }

    /** The launcher icon follows [theme] when icons follow the theme, else it stays Original. */
    private fun showLauncherIcon(theme: MoriviaTheme) {
        val wanted = if (settings.iconFollowsTheme) theme else MoriviaTheme.ORIGINAL
        scope.launch(launcherThread) { applyLauncherIcon(wanted) }
    }

    /** True while the sign-in pages were opened from Settings without an account: Back goes back there. */
    var signInFromApp = false

    /** Without an account, Settings > Account opens the code page; nothing saved on this TV is removed first. */
    fun signInFromSettings() {
        signInFromApp = true
        screen = Screen.SignInQr
    }

    /** Leaves the sign-in pages opened from Settings, back where they were opened. */
    fun backFromSignIn() {
        // A direction pressed while the sign-in pages fade out waits for the setting that opened them (377).
        if (com.morivia.tv.design.SettingsFocus.returnTo != null) com.morivia.tv.design.SettingsFocus.holdForReturn()
        signInFromApp = false
        screen = Screen.Main
    }

    /** Signed out after the menu was left once: from here the TV is used without an account. */
    private fun useWithoutAccount() {
        session.set(SessionMode.GUEST)
        profiles.use(null)
        ensureGuestProfile()
    }

    /**
     * Signs this TV out of the account and stays in the app without one. What the account kept on this TV goes from it:
     * its profiles with their PINs, add-ons, library, progress, settings and the tracking and other sign-ins kept per
     * profile, and what was used here without an account. Nothing on the account itself is removed.
     */
    fun signOutHere() {
        if (signingOut || session.mode != SessionMode.ACCOUNT) return
        signingOut = true
        leavingAccount = true
        signInFocus = 0
        party.leave()
        homeJob?.cancel()
        // Signed out is Original (Oscar), but the switch is never seen: the page being left keeps its theme until a
        // picture of it covers the screen (see [startMenuShown]); only under that picture does the app turn Original.
        // The account's things go from the TV once the menu has faded in.
        showLauncherIcon(MoriviaTheme.ORIGINAL)
        scope.launch {
            val wall = async { kotlinx.coroutines.withTimeoutOrNull(WALL_WAIT_MS) { loadWallPictures() } }
            kotlinx.coroutines.withTimeoutOrNull(SIGN_OUT_WALL_MS) { wall.await() }
            screen = Screen.SignInMenu
            kotlinx.coroutines.delay(SIGN_OUT_FADE_MS)
            finishSignOut()
        }
    }

    /**
     * At every start with an account, as Nuvio TV: the server is asked in the background whether the account still
     * exists. Only a clear "gone" leaves it, by the same soft way as Sign out, and never while the loading screen shows
     * or a video plays: then once that is over. No answer (no network, a timeout, a server error) keeps the account.
     */
    private suspend fun checkAccountAtStart() {
        if (account.sessionAlive() != false) return
        leaveAccountUnexpected()
    }

    /** The account is gone without the viewer choosing it: after loading and never during a video, left as by Sign out. */
    private suspend fun leaveAccountUnexpected() {
        androidx.compose.runtime.snapshotFlow { screen !is Screen.Loading && playing == null }.first { it }
        if (session.mode != SessionMode.ACCOUNT || signingOut) return
        signedOutNotice = true
        signOutHere()
    }

    /** "You were signed out" waits on the start menu: set when the account went without the viewer choosing it. */
    var signedOutNotice by mutableStateOf(false)
    private const val UNEXPECTED_SIGN_OUT_SETTLE_MS = 500L

    /** What the account kept on this TV goes: its profiles, their PINs, data and sign-ins. Nothing on the account goes. */
    private fun leaveAccountHere() {
        loadedProfile = null
        val ids = profiles.profiles.map { it.id } + profiles.guestIds()
        account.signOut()
        sync.forgetAccount()
        profiles.clearAll()
        profiles.use(null)
        profiles.clearGuests()
        profiles.use(null)
        session.set(SessionMode.SIGNED_OUT)
        session.forgetSeen()
        settings.plainText()
        keys.newSession()
        shared.newSession()
        mainTab = "HOME"
        settingsSection = ""
        home = HomeState.Loading
        ids.forEach { forgetProfileData(it) }
        profiles.rememberTheme(MoriviaTheme.ORIGINAL)
        signOutLoading = false
    }

    /** As a guest goes back to where one can sign in. Nothing kept on the TV is removed. */
    fun signOut(toSignIn: Boolean = false) {
        if (signingOut) return
        signingOut = true
        // The start menu fades in first, over a wall whose pictures are being fetched meanwhile. What
        // is cleared goes once the page being left has faded out, so it does not change while it leaves.
        // Focus lands on the way the viewer came in: Sign In for an account, Continue without account for a guest.
        signInFocus = if (toSignIn || session.mode == SessionMode.ACCOUNT) 0 else 1
        scope.launch {
            // The wall's pictures are fetched first, for a moment at most: pictures arriving in the middle of the
            // fade made it stutter on the Streamer. The rest keep coming after the page has changed.
            val wall = async { kotlinx.coroutines.withTimeoutOrNull(WALL_WAIT_MS) { loadWallPictures() } }
            kotlinx.coroutines.withTimeoutOrNull(SIGN_OUT_WALL_MS) { wall.await() }
            screen = Screen.SignInMenu
            // What is cleared goes once the start menu has fully faded in and settled, never during the fade.
            kotlinx.coroutines.delay(SIGN_OUT_FADE_MS)
            finishSignOut()
        }
    }

    private var signingOut = false
    /** The sign-out under way leaves an account (not a guest going back to the menu). */
    private var leavingAccount = false

    /**
     * The start menu has just taken the screen, still under the picture of the page left. Leaving an account, its text
     * is normal size in Morivia's font from now: changed here, unseen, it never changes or moves once the menu shows.
     */
    fun startMenuShown() {
        if (signingOut && leavingAccount) {
            settings.plainText()
            // Under the same picture the app turns Original, so the start menu is Original before it shows.
            signOutLoading = true
            profiles.rememberTheme(MoriviaTheme.ORIGINAL)
        }
    }
    /** True from Sign out of an account until its things are gone from the TV: the app shows Original meanwhile. */
    var signOutLoading by mutableStateOf(false)
        private set

    /** Also called before anyone comes in again, should that happen while the page is still fading. */
    private fun finishSignOut() {
        if (!signingOut) return
        signingOut = false
        if (leavingAccount) {
            leavingAccount = false
            leaveAccountHere()
        } else {
            clearSignedIn()
        }
    }

    private fun clearSignedIn() {
        loadedProfile = null

        party.leave()
        mainTab = "HOME"
        settingsSection = ""
        if (session.mode == SessionMode.ACCOUNT) account.signOut()
        if (guest) {
            // A guest who signs out leaves nothing behind: what was saved on this TV goes with them.
            homeJob?.cancel()
            home = HomeState.Loading
            profiles.guestIds().forEach { forgetProfileData(it) }
            profiles.clearGuests()
        }
        session.set(SessionMode.SIGNED_OUT)
        keys.newSession()
        shared.newSession()
        profiles.use(null)
    }

    /** Resumes a Continue Watching entry: fetches the title's details and looks for sources. */
    fun playEntry(entry: com.morivia.tv.data.WatchEntry, manual: Boolean = false) {
        scope.launch {
            val meta = runCatching { addons.meta(entry.title.type, entry.title.id) }.getOrNull()
            if (meta == null) {
                showNotice(com.morivia.tv.R.string.notice_no_details)
                return@launch
            }
            val video = meta.videos.firstOrNull { it.id == entry.videoId }
            streams.open(meta, video)
            // "Play manually" always shows the list instead of starting a source by itself.
            if (manual) streams.autoplayHandled = true
        }
    }

    fun enterProfile(profile: com.morivia.tv.data.Profile, navigate: Boolean = true) {
        whoFromSettings = false
        val other = profiles.activeId != profile.id
        if (other) {
            party.leave()
            // Another viewer starts on Home, not on the page the last one left open.
            mainTab = "HOME"
            settingsSection = ""
        }
        profiles.select(profile)
        // The same profile again, its things already here: nothing is read again (reading and parsing every store
        // held the screen's thread for a tenth of a second on the Streamer as the way into Home started). The
        // account is still asked for news, once the way in is over, as on every entry.
        val reload = other || loadedProfile != profile.id
        fun load() {
            if (reload) loadProfileData(profile.id) else scope.launch { afterEntry(); sync.pull() }
            refreshLauncherIcon()
            loadHome()
        }
        trail.clear()
        // The same profile again with Home already built opens at once.
        if (!navigate || (!other && home is HomeState.Ready)) {
            load()
            if (!navigate) return
            // Its first pictures are read and handed to the graphics chip while Home is built unseen.
            scope.launch { runCatching { loadHomePictures() } }
            screen = Screen.Main
            return
        }
        // Another profile: the loading screen stays until its Home is ready to use. It comes first, and the profile's
        // things are read once the screen left stands still: under its picture when leaving the sign-in pages (whose
        // wall glides), else while the loading screen is still built unseen. Read at the press, they held the gliding
        // wall for a tenth of a second on the Streamer before anything else moved.
        val fromSignIn = screen.signIn
        screen = Screen.Loading
        scope.launch {
            val started = System.currentTimeMillis()
            awaitStillScreen(fromSignIn)
            if (profiles.activeId != profile.id) return@launch
            load()
            prepareProfile()
            kotlinx.coroutines.delay((PROFILE_LOADING_MIN_MS - (System.currentTimeMillis() - started)).coerceAtLeast(0))
            // Home is built (heavy first frames) only once the loading line has finished its sweep and stands empty.
            if (screen == Screen.Loading && profiles.activeId == profile.id) com.morivia.tv.design.LoadingSweep.awaitEnd()
            if (screen == Screen.Loading && profiles.activeId == profile.id) screen = Screen.Main
        }
    }

    /** True while a picture of the screen left covers the screen, leaving the sign-in pages (set by the root). */
    var coverUp by androidx.compose.runtime.mutableStateOf(false)

    /** Waits a frame, and when leaving the sign-in pages until their picture covers the screen (at most a moment). */
    private suspend fun awaitStillScreen(fromSignIn: Boolean) {
        // The app's own scope has no frame clock: the frame is waited for on the screen's.
        kotlinx.coroutines.withContext(androidx.compose.ui.platform.AndroidUiDispatcher.Main) { androidx.compose.runtime.withFrameNanos { } }
        if (fromSignIn) kotlinx.coroutines.withTimeoutOrNull(COVER_WAIT_MS) {
            androidx.compose.runtime.snapshotFlow { coverUp }.first { it }
        }
    }

    private suspend fun syncKeys() {
        try {
            keys.sync { sync.numberOf(it) }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            // An older account database without the table: the keys simply stay on this TV.
            android.util.Log.w("MoriviaSync", "Key sync skipped")
        }
    }

    /** What the keys of the profile in use are now, read as state, so a change shows. */
    private fun keySnapshot(): List<Any?> = listOf(
        profiles.activeId, tmdb.apiKey, mdblist.apiKey, settings.introDbKey, settings.animeSkipId, debrid.accounts,
    )

    /** The services whose API keys go both ways with morivia.app, for the profile in use. */
    private fun keySlots(): List<com.morivia.tv.data.KeySync.Slot> {
        fun debridSlot(service: com.morivia.tv.data.DebridService) = com.morivia.tv.data.KeySync.Slot(
            service.key, com.morivia.tv.data.SharedLogin.DEBRID,
            read = { debrid.pastedKey(service) },
            apply = { key ->
                try {
                    debrid.connectWithKey(service, key)
                    true
                } catch (e: com.morivia.tv.data.DebridException) {
                    if (e.reason == com.morivia.tv.data.DebridException.Reason.BadKey) false else throw e
                }
            },
            clear = { debrid.disconnect(service) },
        )
        return listOf(
            com.morivia.tv.data.KeySync.Slot(
                "tmdb", com.morivia.tv.data.SharedLogin.TMDB, read = { tmdb.apiKey.orEmpty() }, apply = { tmdb.connect(it) }, clear = { tmdb.disconnect() },
            ),
            com.morivia.tv.data.KeySync.Slot(
                "mdblist", com.morivia.tv.data.SharedLogin.MDBLIST_KEY, read = { mdblist.apiKey.orEmpty() },
                apply = { key ->
                    try {
                        mdblist.connectKey(key)
                        true
                    } catch (e: com.morivia.tv.data.TrackingRefused) {
                        false
                    }
                },
                clear = { mdblist.removeKey() },
            ),
            com.morivia.tv.data.KeySync.Slot(
                "introdb", com.morivia.tv.data.SharedLogin.SKIP_TIMES, read = { settings.introDbKey },
                apply = { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { settings.changeIntroDbKey(it) }; true },
                clear = { settings.changeIntroDbKey("") },
            ),
            com.morivia.tv.data.KeySync.Slot(
                "animeskip", com.morivia.tv.data.SharedLogin.SKIP_TIMES, read = { settings.animeSkipId },
                apply = { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { settings.changeAnimeSkipId(it) }; true },
                clear = { settings.changeAnimeSkipId("") },
            ),
        ) + com.morivia.tv.data.DebridService.entries.map(::debridSlot)
    }

    /** Whose login a profile uses for an integration: its own, or the first profile's. */
    private fun loginsOf(id: String, login: com.morivia.tv.data.SharedLogin): String =
        if (profiles.ownsLogin(id, login)) id else profiles.primaryId ?: id

    /**
     * Gives the profile in use a login of its own for an integration (empty the first time), or takes it
     * back to the first profile's. The first profile's logins are never touched by this.
     */
    fun changeOwnLogin(login: com.morivia.tv.data.SharedLogin, own: Boolean) {
        val id = profiles.activeId ?: return
        if (id == profiles.primaryId || profiles.ownsLogin(id, login) == own) return
        if (own && profiles.startsOwnLogin(id, login)) {
            when (login) {
                com.morivia.tv.data.SharedLogin.DEBRID -> debrid.deleteFor(id)
                com.morivia.tv.data.SharedLogin.TMDB -> tmdb.deleteFor(id)
                com.morivia.tv.data.SharedLogin.SKIP_TIMES -> settings.clearKeysOf(id)
                com.morivia.tv.data.SharedLogin.MDBLIST_KEY -> mdblist.deleteKeyFor(id)
            }
        }
        profiles.setOwnLogin(id, login, own)
        val from = loginsOf(id, login)
        when (login) {
            com.morivia.tv.data.SharedLogin.DEBRID -> debrid.loadFor(from)
            com.morivia.tv.data.SharedLogin.TMDB -> tmdb.loadFor(from)
            com.morivia.tv.data.SharedLogin.SKIP_TIMES -> settings.loadFor(profiles.primaryId ?: id, keysFrom = from)
            com.morivia.tv.data.SharedLogin.MDBLIST_KEY -> mdblist.loadFor(id, keyFrom = from)
        }
    }

    /** The account's copy of something every profile shares was put on this TV: the stores take it up. */
    private fun sharedArrived(kind: com.morivia.tv.data.SharedSync.Kind) {
        val id = profiles.activeId ?: return
        val first = profiles.primaryId ?: id
        when (kind) {
            com.morivia.tv.data.SharedSync.Kind.SETTINGS ->
                settings.loadFor(first, keysFrom = loginsOf(id, com.morivia.tv.data.SharedLogin.SKIP_TIMES))
            com.morivia.tv.data.SharedSync.Kind.PLUGINS -> {
                plugins.loadFor(first)
                scope.launch { plugins.fetchMissing() }
            }
            com.morivia.tv.data.SharedSync.Kind.COLLECTIONS -> collections.loadFor(first)
            com.morivia.tv.data.SharedSync.Kind.EXPERIENCE -> experience.reload()
            com.morivia.tv.data.SharedSync.Kind.MEDIA -> media.loadFor(first)
        }
        if (screen == Screen.Main) loadHome()
    }

    /** Loads every store with one profile's data and starts its background syncs. */
    /** The profile whose things (settings, add-ons, history...) are read into the app now. */
    private var loadedProfile: String? = null

    private fun loadProfileData(id: String) {
        loadedProfile = id
        // Every profile uses the first profile's settings, add-ons and services, so a change in any
        // profile is a change for all. History, library, scores and the tracking accounts (Trakt, Simkl,
        // MDBList) stay personal, and each integration can be given a login of the profile's own.
        val shared = profiles.primaryId ?: id
        settings.loadFor(shared, keysFrom = loginsOf(id, com.morivia.tv.data.SharedLogin.SKIP_TIMES))
        addons.loadFor(shared)
        debrid.loadFor(loginsOf(id, com.morivia.tv.data.SharedLogin.DEBRID))
        history.loadFor(id)
        // One viewer's search is not left on the screen for the next.
        search.reset()
        live.loadFor(id)
        collections.loadFor(shared)
        com.morivia.tv.data.DcTitles.removeFrom(collections)
        simkl.loadFor(id)
        trakt.loadFor(id)
        mdblist.loadFor(id, keyFrom = loginsOf(id, com.morivia.tv.data.SharedLogin.MDBLIST_KEY))
        sources.loadFor(id, oldSimilar = settings.similarSource, traktConnected = trakt.connected, simklConnected = simkl.connected)
        tmdb.loadFor(loginsOf(id, com.morivia.tv.data.SharedLogin.TMDB))
        media.loadFor(shared)
        plugins.loadFor(shared)
        this.shared.watch()
        // The services' and the account's news (watched marks, progress, plugins) change what Home shows. Chosen on
        // Who's watching with Home already built, the app goes straight into Home: they are then asked for once that
        // fade has ended, so the rows they change are not rebuilt inside it. Otherwise (the loading screen) at once.
        scope.launch {
            afterEntry()
            plugins.refresh()
        }
        // Every connected service brings its watched marks; only the Watch Progress source brings positions.
        scope.launch { afterEntry(); syncTrakt() }
        scope.launch { afterEntry(); syncSimkl() }
        scope.launch { afterEntry(); syncMdblist() }
        scope.launch { afterEntry(); sync.pull() }
        refreshHourly()
    }

    /**
     * Returns at once, unless the app is on its way straight into Main (a profile chosen with its Home already
     * built): then once Main has fully faded in, or after a while at most.
     */
    private suspend fun afterEntry() {
        // Lets the caller finish first: the screen it goes to is set after this is started.
        kotlinx.coroutines.yield()
        kotlinx.coroutines.withTimeoutOrNull(ENTRY_WAIT_MS) {
            androidx.compose.runtime.snapshotFlow {
                val fade = com.morivia.tv.design.RootFade
                screen != Screen.Main || (!fade.fading && (fade.shown == Screen.Main || fade.shown == null))
            }.first { it }
        }
        // Then until the remote has rested a moment (at most a while): the services' news rebuilds rows, and
        // arriving while the first swipes run right after the app starts, it made them catch.
        val until = android.os.SystemClock.uptimeMillis() + ENTRY_QUIET_MAX_MS
        while (android.os.SystemClock.uptimeMillis() < until &&
            android.os.SystemClock.uptimeMillis() - lastKeyAt < ENTRY_QUIET_MS) {
            kotlinx.coroutines.delay(ENTRY_QUIET_STEP_MS)
        }
    }

    /** When the remote was last pressed; background news waits for a rest after it (see [afterEntry]). */
    @Volatile var lastKeyAt = 0L

    /** When a direction key last went down (uptime): a focus asked for again never moves behind it (377). */
    @Volatile var lastMoveAt = 0L
    private const val ENTRY_QUIET_MS = 1500L
    private const val ENTRY_QUIET_MAX_MS = 20_000L
    private const val ENTRY_QUIET_STEP_MS = 250L

    private var hourlyJob: kotlinx.coroutines.Job? = null

    /**
     * Next Up and Continue Watching stay current while the app stays open: every hour the tracking services and
     * the account are read again, so newly aired episodes and plays on other devices show up.
     */
    private fun refreshHourly() {
        hourlyJob?.cancel()
        val profile = profiles.activeId
        hourlyJob = scope.launch {
            while (true) {
                delay(HOURLY_MS)
                if (profiles.activeId != profile) return@launch
                if (playing != null) continue
                syncTrakt()
                syncSimkl()
                syncMdblist()
                // Without the live channel the account has its own fifteen-minute look ([com.morivia.tv.data.SyncPacing]).
                if (com.morivia.tv.data.AccountSync.LIVE_SYNC) sync.pull()
            }
        }
    }

    /** The last film or episode's address and headers, for the speed test. Never saved. */
    var lastStream: Pair<String, Map<String, String>>? = null

    /** A morivia:// link waiting until a profile is open. */
    var pendingLink by mutableStateOf<android.net.Uri?>(null)

    fun openPendingLink() {
        val link = pendingLink ?: return
        // A card belongs to a profile; an unlocked one opens straight away, otherwise the viewer picks.
        if (screen == Screen.WhoIsWatching) {
            profiles.profiles.firstOrNull { it.id == link.getQueryParameter("profile") && !it.locked }?.let { enterProfile(it) }
            return
        }
        if (screen != Screen.Main) return
        pendingLink = null
        val type = link.getQueryParameter("type").orEmpty()
        val id = link.getQueryParameter("id").orEmpty()
        if (type.isEmpty() || id.isEmpty()) return
        val entry = link.getQueryParameter("video")?.let { history.entry(it) }
        playing = null
        streams.close()
        trail.clear()
        seeAll = null
        continueAll = false
        trailer = null
        mainTab = "HOME"
        if (entry != null) playEntry(entry)
        else trail.openTitle(com.morivia.tv.data.MetaPreview(id, type, link.getQueryParameter("name").orEmpty(), poster = null))
    }

    /** Brings the TV home screen's Continue Watching cards up to date. A locked profile shows none. */
    fun publishHomeRow() {
        scope.launch {
            // The player saves its position as the app leaves the screen; read after that.
            delay(1200)
            val profile = profiles.active
            val shown = profile != null && !profile.locked && settings.homeScreenRow && session.mode != SessionMode.SIGNED_OUT
            val entries = if (shown) history.continueWatching().filterNot { it.unreleased }.take(com.morivia.tv.data.HomeScreenRow.MAX) else emptyList()
            val id = profile?.id.orEmpty()
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                com.morivia.tv.data.HomeScreenRow.publish(appContext, id, entries)
            }
        }
    }

    /** Keeps the chosen theme for the active profile. */
    fun setActiveTheme(theme: MoriviaTheme) {
        val profile = profiles.active ?: return
        profiles.update(profile.copy(theme = theme))
        refreshLauncherIcon()
        // The account follows at once, as after the profile editor's Save: once the viewer has stopped on a theme,
        // so stepping through several sends only the last one.
        themeSend?.cancel()
        themeSend = scope.launch {
            kotlinx.coroutines.delay(THEME_SEND_AFTER_MS)
            sync.profilesChanged()
        }
    }
    private var themeSend: kotlinx.coroutines.Job? = null

    /** Set when Back is held anywhere outside the player: "Exit Morivia?" shows. */
    var askExit by mutableStateOf(false)

    /** Removes a profile from this TV and, unless the account removed it first, from the account. */
    fun deleteProfile(id: String, onAccount: Boolean = true) {
        // Any profile can go, the first one too. What everyone shared then belongs to the next profile.
        val wasPrimary = id == profiles.primaryId
        if (onAccount) sync.profileDeleted(id)
        profiles.delete(id)
        val heir = profiles.primaryId
        if (wasPrimary && heir != null) inheritShared(id, heir)
        forgetProfileData(id)
        if (wasPrimary && heir != null && profiles.activeId == heir) loadProfileData(heir)
    }

    /**
     * The first profile was removed: the settings, add-ons, collections, plugins and media servers every profile
     * shared, and the logins it shared, move to the profile that is first now, so nobody loses them. A login the
     * new first profile had of its own stays its own.
     */
    private fun inheritShared(from: String, to: String) {
        fun copy(prefix: String, keep: Set<String> = emptySet()) {
            val source = appContext.getSharedPreferences(prefix + from, Context.MODE_PRIVATE).all
            if (source.isEmpty()) return
            val target = appContext.getSharedPreferences(prefix + to, Context.MODE_PRIVATE)
            val kept = target.all.filterKeys { it in keep }
            target.edit {
                clear()
                (source + kept).forEach { (key, value) ->
                    @Suppress("UNCHECKED_CAST")
                    when (value) {
                        is String -> putString(key, value)
                        is Boolean -> putBoolean(key, value)
                        is Int -> putInt(key, value)
                        is Long -> putLong(key, value)
                        is Float -> putFloat(key, value)
                        is Set<*> -> putStringSet(key, value as Set<String>)
                    }
                }
            }
        }
        // While it was not first, these logins were read from its own files only when it owned them.
        val owned = com.morivia.tv.data.SharedLogin.entries.filter { profiles.ownedBefore(to, it) }.toSet()
        copy("morivia_settings_", keep = if (com.morivia.tv.data.SharedLogin.SKIP_TIMES in owned) SKIP_KEYS else emptySet())
        copy("morivia_addons_")
        copy("morivia_collections_")
        copy("morivia_plugins_")
        copy("morivia_media_")
        if (com.morivia.tv.data.SharedLogin.DEBRID !in owned) copy("morivia_debrid_")
        if (com.morivia.tv.data.SharedLogin.TMDB !in owned) copy("morivia_tmdb_")
        if (com.morivia.tv.data.SharedLogin.MDBLIST_KEY !in owned) {
            val key = appContext.getSharedPreferences("morivia_mdblist_$from", Context.MODE_PRIVATE)
            val keyValue = key.getString("key", null)
            if (keyValue != null) {
                appContext.getSharedPreferences("morivia_mdblist_$to", Context.MODE_PRIVATE).edit {
                    putString("key", keyValue)
                    putString("user", key.getString("user", "").orEmpty())
                }
            }
        }
    }

    /**
     * Gives profile [to] the settings [from] keeps for itself: its Live TV sources and favourite channels, and which
     * service each tracking feature uses. Everything else in Settings is one for all profiles already. Sign-ins to
     * Trakt, Simkl and MDBList stay with each profile.
     */
    fun copySettings(from: String, to: String) {
        if (from == to) return
        settings.saveLiveData(to, settings.liveData(from))
        val source = appContext.getSharedPreferences("morivia_sources_$from", Context.MODE_PRIVATE).all
        appContext.getSharedPreferences("morivia_sources_$to", Context.MODE_PRIVATE).edit {
            clear()
            source.forEach { (key, value) ->
                when (value) {
                    is String -> putString(key, value)
                    is Boolean -> putBoolean(key, value)
                    is Int -> putInt(key, value)
                    is Long -> putLong(key, value)
                    is Float -> putFloat(key, value)
                }
            }
        }
        if (profiles.activeId == to) loadProfileData(to)
    }

    /**
     * Gives profile [to] the same API keys as profile [from]: TMDB, MDBList, IntroDB and Anime-Skip, and the debrid
     * services. Keys [from] shares with the first profile are shared by [to] too; keys of its own are copied as
     * [to]'s own. Sign-ins to Trakt, Simkl and MDBList lists stay with each profile; settings are already one for all.
     */
    fun copyKeys(from: String, to: String) {
        if (from == to) return
        val first = profiles.primaryId ?: return
        fun copyFile(name: String, source: String, only: Set<String>? = null) {
            val values = appContext.getSharedPreferences(name + source, Context.MODE_PRIVATE).all
                .filterKeys { only == null || it in only }
            appContext.getSharedPreferences(name + to, Context.MODE_PRIVATE).edit {
                if (only == null) clear() else only.forEach { remove(it) }
                values.forEach { (key, value) ->
                    @Suppress("UNCHECKED_CAST")
                    when (value) {
                        is String -> putString(key, value)
                        is Boolean -> putBoolean(key, value)
                        is Int -> putInt(key, value)
                        is Long -> putLong(key, value)
                        is Float -> putFloat(key, value)
                        is Set<*> -> putStringSet(key, value as Set<String>)
                    }
                }
            }
        }
        com.morivia.tv.data.SharedLogin.entries.forEach { login ->
            val source = loginsOf(from, login)
            if (to != first && source == first) {
                // [from] uses the shared keys: so does [to] from now on.
                profiles.setOwnLogin(to, login, false)
                return@forEach
            }
            if (source == to) return@forEach
            if (to != first) {
                profiles.startsOwnLogin(to, login)
                profiles.setOwnLogin(to, login, true)
            }
            when (login) {
                com.morivia.tv.data.SharedLogin.DEBRID -> copyFile("morivia_debrid_", source)
                com.morivia.tv.data.SharedLogin.TMDB -> copyFile("morivia_tmdb_", source)
                com.morivia.tv.data.SharedLogin.SKIP_TIMES -> copyFile("morivia_settings_", source, SKIP_KEYS)
                com.morivia.tv.data.SharedLogin.MDBLIST_KEY -> copyFile("morivia_mdblist_", source, setOf("key", "user"))
            }
        }
        // The profile in use takes up its new keys at once; the account gets them as every key change does.
        if (profiles.activeId == to || to == first) profiles.activeId?.let { loadProfileData(it) }
        scope.launch { syncKeys() }
    }

    private val SKIP_KEYS = setOf("anime_skip_id", "introdb_key", "poster_pattern")

    private fun forgetProfileData(id: String) {
        appContext.deleteSharedPreferences("morivia_search_$id")
        settings.deleteFor(id)
        addons.deleteFor(id)
        debrid.deleteFor(id)
        history.deleteFor(id)
        collections.deleteFor(id)
        simkl.deleteFor(id)
        trakt.deleteFor(id)
        mdblist.deleteFor(id)
        sources.deleteFor(id)
        tmdb.deleteFor(id)
        media.deleteFor(id)
        plugins.deleteFor(id)
    }

    /** The home-screen icon and tile use the active profile's theme, or Original when that is turned off. */
    fun refreshLauncherIcon() {
        val theme = profiles.active?.theme ?: MoriviaTheme.ORIGINAL
        val wanted = if (settings.iconFollowsTheme) theme else MoriviaTheme.ORIGINAL
        // About forty calls to the system, each a round trip: off the screen's thread, one change at a time in order,
        // so choosing a profile never holds up a frame.
        scope.launch(launcherThread) { applyLauncherIcon(wanted) }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val launcherThread = Dispatchers.IO.limitedParallelism(1)

    /** Builds Home from every installed add-on's catalogs, in add-on order. Does nothing if Home is current. */
    fun loadHome(force: Boolean = false) {
        if (!force && homeJob?.isActive == true) return
        if (!force && home is HomeState.Ready && homeRevision == addons.revision && homeArrangement == arrangementNow()) return
        homeJob?.cancel()
        homeRetryJob?.cancel()
        if (home !is HomeState.Ready) home = HomeState.Loading
        homeJob = scope.launch {
            addons.ensureDefaults(guest = session.mode != SessionMode.ACCOUNT)
            val revision = addons.revision
            val arrangement = arrangementNow()
            val all = homeCatalogs()
            val sources = settings.arranged(all) { (addon, catalog) -> catalogKey(addon, catalog) }
                .filter { (addon, catalog) -> catalogKey(addon, catalog) !in settings.hiddenCatalogs }
            if (sources.isEmpty()) {
                homeRevision = revision
                home = if (addons.defaultsInstalled) HomeState.NoAddons else HomeState.Failed
                return@launch
            }
            val today = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
            val hide = settings.hideUnreleased
            suspend fun fetchRow(addon: Addon, catalog: AddonCatalog) = runCatching {
                val items = addons.rowTitles(addon, catalog)
                HomeRow(addon, catalog, if (hide) items.filterNot { it.unreleased(today) } else items)
            }
            val loaded = sources.map { (addon, catalog) -> async { fetchRow(addon, catalog) } }.awaitAll()
            val found = HashMap<Pair<Addon, AddonCatalog>, HomeRow>()
            sources.forEachIndexed { i, source -> loaded[i].getOrNull()?.takeIf { it.items.isNotEmpty() }?.let { found[source] = it } }
            // A catalog that could not be read (a slow or busy add-on) is asked for again below instead of staying out.
            var missing = sources.filterIndexed { i, _ -> loaded[i].isFailure }
            val rows = sources.mapNotNull { found[it] }
            homeArrangement = arrangement
            homeRevision = revision
            // Collections go above or below the add-on rows, from every catalog (hidden ones too).
            // A snapshot, so a collection deleted meanwhile cannot break the split.
            val mine = collections.collections.toList()
            val everyCatalog = collectionCatalogs()
            val built = mine.map { c -> async { collectionRow(c, everyCatalog) } }.awaitAll()
            val pinned = mine.filter { it.pinned }.mapTo(HashSet()) { it.id }
            val (above, below) = built.filterNotNull().partition { row -> row.collectionId in pinned }
            val shown = above + rows + below
            home = if (shown.isEmpty()) HomeState.Failed else HomeState.Ready(heroFrom(rows.ifEmpty { shown }), shown, revision)
            if (missing.isEmpty()) return@launch
            // Rows that could not be read are asked for again a while later; each one that comes through takes
            // its place in the add-on order. The hero and the rows already shown stay as they are.
            homeRetryJob = scope.launch {
                for (attempt in 1..HOME_ROW_RETRIES) {
                    delay(HOME_ROW_RETRY_MS * attempt)
                    val again = missing.map { source -> async { source to fetchRow(source.first, source.second) } }.awaitAll()
                    missing = again.filter { it.second.isFailure }.map { it.first }
                    val came = again.mapNotNull { (source, result) -> result.getOrNull()?.takeIf { it.items.isNotEmpty() }?.let { source to it } }
                    if (came.isNotEmpty()) {
                        val current = home as? HomeState.Ready ?: return@launch
                        if (current.revision != revision) return@launch
                        found.putAll(came)
                        home = HomeState.Ready(current.hero, above + sources.mapNotNull { found[it] } + below, revision)
                    }
                    if (missing.isEmpty()) return@launch
                }
            }
        }
    }

    fun catalogKey(addon: Addon, catalog: AddonCatalog): String = "${addon.id}/${catalog.type}/${catalog.id}"

    private fun arrangementNow(): String = settings.catalogArrangement + "#" + collections.signature + "#" + tmdb.connected + "#" + media.revision

    /** One row from a collection's catalogs, taking titles from each in turn. */
    private suspend fun collectionRow(c: com.morivia.tv.data.TitleCollection, all: List<Pair<Addon, AddonCatalog>>): HomeRow? {
        fun find(keys: List<String>) = keys.mapNotNull { key -> all.firstOrNull { catalogKey(it.first, it.second) == key } }
        // A collection with folders is a row of folder cards; its titles load when one is opened.
        if (c.folders.isNotEmpty()) {
            val first = find(c.allCatalogs).firstOrNull() ?: return null
            return HomeRow(first.first, first.second, emptyList(), title = c.title, collectionId = c.id)
        }
        val sources = find(c.catalogs)
        if (sources.isEmpty()) return null
        val lists = sources.map { (addon, catalog) -> runCatching { addons.rowTitles(addon, catalog) }.getOrDefault(emptyList()) }
        val items = buildList {
            for (i in 0 until (lists.maxOfOrNull { it.size } ?: 0)) lists.forEach { list -> list.getOrNull(i)?.let(::add) }
        }.distinctBy { it.id }
        if (items.isEmpty()) return null
        return HomeRow(sources.first().first, sources.first().second, items, title = c.title, collectionId = c.id)
    }

    /** Featured titles for the hero: taken in turn from the first two rows, only titles with a backdrop. */
    private fun heroFrom(rows: List<HomeRow>): List<MetaPreview> =
        heroOf(rows.map { catalogKey(it.addon, it.catalog) to it.items })

    /**
     * The hero for a page, from its catalogs (each a catalog key and its titles, in the page's order): the
     * catalogs chosen for the hero in Settings when the page has any of them, otherwise its first two, taken in
     * turn, only titles with a backdrop. Home, Movies and Series all use it, so they follow the same settings.
     */
    fun heroOf(catalogs: List<Pair<String, List<MetaPreview>>>): List<MetaPreview> {
        val chosen = catalogs.filter { it.first in settings.heroCatalogs }
        val pools = chosen.ifEmpty { catalogs.take(2) }.map { (_, items) -> items.filter { it.background != null }.take(HERO_SIZE) }
        return buildList {
            var i = 0
            while (size < HERO_SIZE && pools.any { i < it.size }) {
                pools.forEach { pool -> if (i < pool.size && size < HERO_SIZE) add(pool[i]) }
                i++
            }
        }
    }

    fun retryHome() {
        home = HomeState.Loading
        loadHome(force = true)
    }

    private const val HERO_SIZE = 10
    private const val HOURLY_MS = 3_600_000L
    /** At most this long, things that change Home wait for the fade into Home to end (see afterEntry). */
    private const val ENTRY_WAIT_MS = 4_000L
    /** How long Who's watching waits for the account's Essential / Advanced choice beyond its profiles at sign-in. */
    private const val EXPERIENCE_AT_SIGN_IN_MS = 2_000L

    /** The launcher icon and banner follow the active profile's theme, without restarting the app. */
    private fun applyLauncherIcon(theme: MoriviaTheme) {
        val pm = appContext.packageManager
        // Enable the new tile first so the launcher never sees the app without one.
        (listOf(theme) + MoriviaTheme.entries.filter { it != theme }).forEach { t ->
            val component = ComponentName(appContext, "com.morivia.tv.Launcher" + t.label)
            val wanted = if (t == theme) {
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            } else {
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            }
            val current = pm.getComponentEnabledSetting(component)
            val effective = if (current == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT) {
                if (t == MoriviaTheme.ORIGINAL) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            } else {
                current
            }
            if (effective != wanted) {
                pm.setComponentEnabledSetting(component, wanted, PackageManager.DONT_KILL_APP)
            }
        }
        MoriviaTheme.RETIRED_LAUNCHERS.forEach { label ->
            val component = ComponentName(appContext, "com.morivia.tv.Launcher$label")
            if (pm.getComponentEnabledSetting(component) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED) {
                pm.setComponentEnabledSetting(component, PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP)
            }
        }
    }
}
