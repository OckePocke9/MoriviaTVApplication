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
    /** Wrong PIN tries kept on this TV (see [checkPin]). */
    lateinit var pinGuard: com.morivia.tv.data.PinGuard
        private set

    /** The profile Who's watching puts focus on when it opens next: the one just edited or added (378). */
    var whoFocusId: String? = null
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
    /** Which profiles were on the account at sign-in, for their first page (395). */
    lateinit var welcome: com.morivia.tv.data.WelcomeBack
        private set
    lateinit var sync: com.morivia.tv.data.AccountSync
    lateinit var devices: com.morivia.tv.data.DeviceRegistration
    /** The first profile's settings, plugins and collections on the account, and the connected TVs. */
    lateinit var shared: com.morivia.tv.data.SharedSync
        private set
    /** The settings of profiles 2–6 on the account, each its own (379). */
    lateinit var ownSettings: com.morivia.tv.data.ProfileSettingsSync
    /** The plugins, Collections and media servers profiles 2–6 keep of their own, on the account (382). */
    lateinit var ownData: com.morivia.tv.data.ProfileDataSync
        private set
    /** Every profile's choices about its services on the account (395). */
    lateinit var ownChoices: com.morivia.tv.data.ProfileChoicesSync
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
        // Kept on the account, so another TV does not bring it back from a service's positions (389).
        val at = System.currentTimeMillis()
        scope.launch { importer.removedFromContinue(titleId, at) }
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
        // Trakt's positions are copied once first (390), so the account gets them before Continue Watching has them.
        importer.positionsOnce(com.morivia.tv.data.TrackingSources.TRAKT) { progress }
        importTracked(com.morivia.tv.data.TrackingSources.TRAKT, found.copy(progress = progress))
        requestImport()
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
    private fun importTracked(service: String, found: com.morivia.tv.data.TrackHistory, at: Long = System.currentTimeMillis()) {
        // As in 387: only the chosen source feeds Continue Watching after the one-time copy (390).
        history.import(if (sources.progress == service) found else found.copy(progress = emptyList()))
        // Simkl is not asked at every sync (396): "Last synced" tells when it last answered.
        if (at > 0) sources.markSynced(service, at)
    }

    /** Copies MDBList's watched marks and positions onto this device. */
    suspend fun syncMdblist(): Boolean {
        if (!mdblist.connected) return false
        val profile = profiles.activeId
        val found = runCatching { mdblist.history() }.getOrNull() ?: return false
        if (profiles.activeId != profile) return false
        importer.positionsOnce(com.morivia.tv.data.TrackingSources.MDBLIST) { found.progress }
        importTracked(com.morivia.tv.data.TrackingSources.MDBLIST, found)
        requestImport()
        return true
    }

    /** Brings the services' titles into the Library and counts Hours watched (389); read only from the services. */
    lateinit var importer: com.morivia.tv.data.ImportRunner
        private set

    /**
     * One service's lists into the profile's Library, then Hours watched. The reads are worked through off the main
     * thread; nothing is ever sent to the service.
     */
    /**
     * Asks for one import run (389): it waits on its own until Home is settled, so the caller (a sync, the hourly round)
     * goes on at once. Asked again while one waits or runs, it runs once more after it, not more.
     */
    private fun requestImport() {
        if (importJob?.isActive == true) { importAgain = true; return }
        val profile = profiles.activeId ?: return
        importJob = scope.launch {
            do {
                importAgain = false
                homeSettled()
                if (profiles.activeId != profile) return@launch
                bringIn()
            } while (importAgain)
        }
    }
    private var importJob: kotlinx.coroutines.Job? = null
    private var importAgain = false

    private suspend fun bringIn() {
        // Every connected service in one run and a fixed order (Trakt, Simkl, MDBList), as the Library has a limit.
        val d = kotlinx.coroutines.Dispatchers.Default
        val reads = ArrayList<Pair<String, suspend () -> com.morivia.tv.data.ServiceLibrary>>()
        if (trakt.connected) reads += com.morivia.tv.data.TrackingSources.TRAKT to { kotlinx.coroutines.withContext(d) { trakt.libraryTitles() } }
        if (simkl.connected) reads += com.morivia.tv.data.TrackingSources.SIMKL to { kotlinx.coroutines.withContext(d) { simkl.libraryTitles() } }
        if (mdblist.connected) reads += com.morivia.tv.data.TrackingSources.MDBLIST to { kotlinx.coroutines.withContext(d) { mdblist.libraryTitles() } }
        importer.libraries(reads)
        countHours()
    }

    /** The start of Hours watched for each connected service and Morivia's own history, once each; then lengths. */
    private suspend fun countHours() {
        val readers = LinkedHashMap<String, suspend () -> Map<String, Int?>>()
        val d = kotlinx.coroutines.Dispatchers.Default
        if (trakt.connected) readers[com.morivia.tv.data.HoursTally.TRAKT] = { kotlinx.coroutines.withContext(d) { trakt.watchedMinutes() } }
        if (simkl.connected) readers[com.morivia.tv.data.HoursTally.SIMKL] = { kotlinx.coroutines.withContext(d) { simkl.watchedMinutes() } }
        if (mdblist.connected) readers[com.morivia.tv.data.HoursTally.MDBLIST] = { kotlinx.coroutines.withContext(d) { mdblist.watchedMinutes() } }
        // With an account, Morivia's own history is counted once the account has brought it to this TV.
        if (!account.signedIn || (sync.lastSynced > 0 && !sync.syncing)) {
            readers[com.morivia.tv.data.HoursTally.MORIVIA] = { history.moriviaWatched().associateWith { null } }
        }
        importer.hours(readers)
        refreshNumbers()
    }

    /**
     * Waits until Home itself is on screen (past the loading screen, the fade and a profile's first-time pages) and
     * the remote has rested a few seconds, so the import's work never meets the way into Home (389).
     */
    private suspend fun homeSettled() {
        androidx.compose.runtime.snapshotFlow {
            val fade = com.morivia.tv.design.RootFade
            screen == Screen.Main && !(experience.mode == null || experience.askOnce) && playing == null &&
                !fade.fading && (fade.shown == Screen.Main || fade.shown == null)
        }.first { it }
        delay(IMPORT_AFTER_HOME_MS)
        val until = android.os.SystemClock.uptimeMillis() + IMPORT_QUIET_MAX_MS
        while (android.os.SystemClock.uptimeMillis() < until &&
            android.os.SystemClock.uptimeMillis() - lastKeyAt < IMPORT_QUIET_MS) delay(250)
    }
    private const val IMPORT_AFTER_HOME_MS = 3_000L
    private const val IMPORT_QUIET_MS = 3_000L
    private const val IMPORT_QUIET_MAX_MS = 60_000L

    /** The open profile's numbers as last counted on this TV, each null before it was counted once. */
    var profileTotals by mutableStateOf(com.morivia.tv.data.ProfileTotals())
        private set
    private var totalsJob: kotlinx.coroutines.Job? = null

    private fun readTotals(id: String): com.morivia.tv.data.ProfileTotals {
        val p = appContext.getSharedPreferences("morivia_numbers_$id", Context.MODE_PRIVATE)
        fun number(key: String) = p.getInt(key, -1).takeIf { it >= 0 }
        return com.morivia.tv.data.ProfileTotals(number("addons"), number("plugins"), number("library"), number("progress"), number("hours"))
    }

    /** Counts the open profile's numbers again, off the main thread, a moment after the last change. */
    fun refreshNumbers() {
        val id = profiles.activeId ?: return
        totalsJob?.cancel()
        totalsJob = scope.launch {
            delay(TOTALS_AFTER_MS)
            // Looked at now, not before the wait: the lists here are this profile's and no longer the one left's (395).
            if (profiles.activeId != id || history.loadedProfile != id) return@launch
            // With an account each list counts only once it was taken from there.
            val come = if (account.signedIn) sync.listsCome(id) else com.morivia.tv.data.ListsCome.ALL
            if (!come.any) return@launch
            val now = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                com.morivia.tv.data.ProfileTotals(
                    addons.addons.size, plugins.repositories.size, history.library.size, history.continueWatching().size, importer.hoursFor(id),
                )
            }
            if (profiles.activeId != id) return@launch
            val totals = profileTotals.after(now, come)
            if (totals == profileTotals) return@launch
            profileTotals = totals
            // Kept also when the next count starts meanwhile: what is shown and what is kept stay the same.
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable + kotlinx.coroutines.Dispatchers.IO) {
                appContext.getSharedPreferences("morivia_numbers_$id", Context.MODE_PRIVATE).edit {
                    fun keep(key: String, number: Int?) = putInt(key, number ?: -1)
                    keep("addons", totals.addons)
                    keep("plugins", totals.plugins)
                    keep("library", totals.library)
                    keep("progress", totals.progress)
                    keep("hours", totals.hours)
                }
            }
        }
    }
    private const val TOTALS_AFTER_MS = 300L

    /** How long two PINs just chosen wait for the account to say whether the profile got one elsewhere (395). */
    private const val LOCK_ASKED_MS = 3_000L

    /** Syncs one service by its key in [com.morivia.tv.data.TrackingSources]; [atOnce] when the viewer pressed Sync now. */
    suspend fun syncService(service: String, atOnce: Boolean = false): Boolean = when (service) {
        com.morivia.tv.data.TrackingSources.TRAKT -> syncTrakt()
        com.morivia.tv.data.TrackingSources.SIMKL -> syncSimkl(atOnce)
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

    /** Copies Simkl's watched marks onto this device; Simkl itself is asked when it is time to (396), or [atOnce]. */
    suspend fun syncSimkl(atOnce: Boolean = false): Boolean {
        if (!simkl.connected) return false
        val profile = profiles.activeId
        val found = runCatching { simkl.history(atOnce) }.getOrNull() ?: return false
        if (profiles.activeId != profile) return false
        // Simkl's positions: copied once (390), and read at each sync only when Simkl is the source (as in 387).
        importer.positionsOnce(com.morivia.tv.data.TrackingSources.SIMKL) { simkl.playback() }
        if (profiles.activeId != profile) return false
        val positions = if (sources.progress == com.morivia.tv.data.TrackingSources.SIMKL) runCatching { simkl.playback() }.getOrDefault(emptyList()) else emptyList()
        importTracked(com.morivia.tv.data.TrackingSources.SIMKL, found.copy(progress = positions), simkl.lookedAt)
        requestImport()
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
        profiles.activeId?.let { com.morivia.tv.data.StoredValues(appContext.getSharedPreferences("morivia_search_$it", Context.MODE_PRIVATE)) }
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

    /** True until the loading screen the app starts with goes on to its first page (395); later ones are a profile's. */
    private var startLoading = true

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

    /** The message showing goes at once, softly (382): a warning is not carried onto the next page. */
    fun hideNotice() {
        noticeJob?.cancel()
        notice = null
    }

    /**
     * Short messages shown one after the other, each as [showNotice] shows one (382). [after] lets a screen's motion
     * end first, so a message never comes in while the page under it is still fading.
     */
    /** Shows [texts] once the notices showing now have had their time, never cutting one off (391). */
    fun showNoticesAfter(texts: List<Int>) {
        if (texts.isEmpty()) return
        val before = noticeJob?.takeIf { it.isActive }
        noticeJob = scope.launch {
            if (before != null) {
                before.join()
                delay(NOTICE_GAP_MS)
            }
            texts.forEachIndexed { i, textRes ->
                if (i > 0) {
                    notice = null
                    delay(NOTICE_GAP_MS)
                }
                notice = textRes
                delay(3500)
            }
            notice = null
        }
    }

    /** Whether a PIN change goes to the account first (391): while signed in, the lock is the account's. */
    val pinsOnAccount: Boolean get() = account.signedIn

    /**
     * Sets or takes away profile [id]'s PIN (391). On an account the account is asked first and the lock on this TV
     * changes only at its yes; without one it is stored here at once, as before. Null when the change was saved, else the
     * notice that says why it was not.
     */
    suspend fun changePin(id: String, pin: String?, current: String?): Int? =
        when (sync.setPin(id, pin, current)) {
            com.morivia.tv.data.AccountSync.PinChange.SAVED -> null
            com.morivia.tv.data.AccountSync.PinChange.NO_ACCOUNT -> {
                profiles.profiles.firstOrNull { it.id == id }?.let { profiles.update(it.withPin(pin)) }
                null
            }
            com.morivia.tv.data.AccountSync.PinChange.LOCKED_ELSEWHERE -> R.string.pin_already
            else -> R.string.profile_pin_not_saved
        }

    /**
     * Asks the account, as the pad for a first PIN opens on profile [id], whether it got one elsewhere meanwhile (395).
     * The answer is there long before two PINs are typed, see [lockedElsewhere].
     */
    fun askLock(id: String): kotlinx.coroutines.Deferred<Boolean>? =
        if (pinsOnAccount) scope.async { sync.lockedElsewhere(id) } else null

    /** What [askLock] heard, waited for a moment at most; without an answer the change itself tells. */
    suspend fun lockedElsewhere(asked: kotlinx.coroutines.Deferred<Boolean>?): Boolean =
        asked != null && kotlinx.coroutines.withTimeoutOrNull(LOCK_ASKED_MS) { asked.await() } == true

    fun showNotices(texts: List<Int>, after: Long = 0L) {
        if (texts.isEmpty()) return
        noticeJob?.cancel()
        noticeJob = scope.launch {
            if (after > 0L) delay(after)
            texts.forEachIndexed { i, textRes ->
                if (i > 0) {
                    notice = null
                    delay(NOTICE_GAP_MS)
                }
                notice = textRes
                delay(3500)
            }
            notice = null
        }
    }

    fun init(context: Context) {
        appContext = context.applicationContext
        com.morivia.tv.data.ServiceHosts.load(appContext)
        session = SessionStore(appContext).also { it.load() }
        account = AccountStore(appContext).also { it.load() }
        // The session ended on the server or was cleared: back to the sign-in menu.
        if (session.mode == SessionMode.ACCOUNT && !account.signedIn) {
            session.set(SessionMode.SIGNED_OUT)
            // Not chosen by the viewer: the start menu says so.
            signedOutNotice = true
        }
        // An account deleted elsewhere still has a working access token for a while: back to the sign-in menu at once.
        if (session.mode == SessionMode.ACCOUNT) scope.launch { checkAccountAtStart() }
        // An account has its own profiles; without one the TV shows those made without an account.
        profiles = ProfileStore(appContext).also { it.use(if (session.mode == SessionMode.ACCOUNT) account.userId else null) }
        pinGuard = com.morivia.tv.data.PinGuard(appContext)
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
        // The days count only while Trakt is really what Continue Watching follows here (395).
        history.progressSince = { if (progressFromMorivia) 0L else sources.progressSince() }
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
        importer = com.morivia.tv.data.ImportRunner(
            appContext, history, account, { sync }, { profiles.activeId }, { account.signedIn },
            meta = { type, id -> addons.meta(type, id) },
            changed = { id -> if (profiles.activeId == id) refreshNumbers() },
        )
        // Watched on another device: the next episode comes into Continue Watching here too, when Morivia is its source (395).
        sync.nextFromMarks = { progressFromMorivia }
        sync.readRemovals = { id -> importer.accountHours(id) }
        sync.nextArrived = { refreshNumbers() }
        sync.listsArrived = { refreshNumbers() }
        sync.historyFetched = { id -> scope.launch { importer.sendAgain(id) } }
        sync.awaitStill = {
            androidx.compose.runtime.snapshotFlow { com.morivia.tv.design.RootFade.fading }.first { !it }
        }
        // A disconnect lets a new connection copy that service's history once more (390).
        trakt.onDisconnect = { scope.launch { importer.disconnected(com.morivia.tv.data.TrackingSources.TRAKT) } }
        simkl.onDisconnect = { scope.launch { importer.disconnected(com.morivia.tv.data.TrackingSources.SIMKL) } }
        mdblist.onDisconnect = { scope.launch { importer.disconnected(com.morivia.tv.data.TrackingSources.MDBLIST) } }
        // Played to the end here (never a mark set by hand): Hours watched grows (389).
        history.onPlayedToEnd = { key, minutes -> scope.launch { importer.played(key, minutes) } }
        // The account's list of TVs (shown on morivia.app): sent at every sign-in and at a start already signed in.
        devices = com.morivia.tv.data.DeviceRegistration(appContext, account) { sync.deviceId }
        // A code request says what this TV is called (386).
        account.deviceName = devices::name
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
            // Removed on the account while it was in use here: back to Who's watching. Also while its loading screen
            // shows, which otherwise waited for a profile no longer there and never went (380).
            val inUse = profiles.activeId == id
            deleteProfile(id, onAccount = false)
            // Not while signing out, whose start menu is on its way (395), nor behind the app's own loading screen, which
            // goes on to the right page by itself (395; it was cut short, with Who's watching up for a moment on the way).
            if (inUse && !signingOut && com.morivia.tv.data.removedLeadsToPicker(screen == Screen.Loading, startLoading, screen is Screen.Main)) {
                screen = Screen.WhoIsWatching
            }
        }
        experience = com.morivia.tv.data.ExperienceStore(appContext)
        // Profiles already here before 383 keep the Essential / Advanced choice this TV had; new ones are asked.
        com.morivia.tv.data.OwnSettings.closeCopies(appContext, profiles.profiles.map { it.id }, profiles.primaryId)
        experience.seedProfiles(profiles.profiles.map { it.id })
        // At the first start of 385 every profile that has its choice already has had its first-time pages (385).
        experience.seedDone385(profiles.profiles.map { it.id })
        welcome = com.morivia.tv.data.WelcomeBack(appContext)
        scope.launch { welcome.follow(this@AppGraph) }
        // Every profile keeps API keys of its own from 383; those using the first profile's get their own copy, once.
        ownKeysOnce()
        // The profiles here at the first start of 391 are left as they are; those arriving later get their own keys.
        recordProfilesOnce()
        shared = com.morivia.tv.data.SharedSync(appContext, account, profiles, scope)
        shared.applied = { kind -> sharedArrived(kind) }
        shared.numberOf = { sync.numberOf(it) }
        shared.onAccount = { sync.onAccount(it) }
        shared.replacesRows = { sync.replacesRows(it) }
        shared.rowsReplaced = { sync.rowsReplaced(it) }
        sync.firstMade = { scope.launch { runCatching { shared.sync() }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it } } }
        sync.firstElsewhere = {
            shared.firstElsewhere()
            ownSettings.watch()
            ownData.watch()
            ownChoices.watch()
        }
        ownSettings = com.morivia.tv.data.ProfileSettingsSync(appContext, account, profiles, scope) { sync.deviceId }
        ownSettings.numberOf = { sync.numberOf(it) }
        ownSettings.applied = { id ->
            if (profiles.activeId == id) {
                loadSettings(id)
                if (screen == Screen.Main) loadHome()
            }
        }
        ownData = com.morivia.tv.data.ProfileDataSync(appContext, account, profiles, scope) { sync.deviceId }
        ownData.numberOf = { sync.numberOf(it) }
        ownData.applied = { id, kind -> if (profiles.activeId == id && profiles.ownsData(id, kind)) reloadOwnData(id, kind) }
        ownChoices = com.morivia.tv.data.ProfileChoicesSync(appContext, account, profiles, scope) { sync.deviceId }
        ownChoices.numberOf = { sync.numberOf(it) }
        ownChoices.ownerOf = ::choicesOwner
        ownChoices.applied = ::choicesArrived
        shared.alsoNewSession = {
            ownSettings.newSession()
            ownData.newSession()
            ownChoices.newSession()
        }
        sync.ownDataChanged = { id, kind ->
            if (profiles.activeId == id) reloadOwnData(id, kind)
            ownData.ownChanged()
        }
        sync.ownDataSent = {
            try {
                ownData.sync()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("MoriviaSync", "Own lists skipped: ${e.javaClass.simpleName}")
            }
        }
        // The profile pictures on offer: the kept catalog at once, the server's at most once a day (379), guests too.
        com.morivia.tv.data.AvatarCatalog.load(appContext)
        scope.launch { com.morivia.tv.data.AvatarCatalog.refresh(appContext, account.server) }
        sync.ownAddonsChanged = { id -> if (profiles.activeId == id) reloadAddons(id) }
        sync.sharedOnAccount = { id -> sharedOnAccount(id) }
        // Every profile on this TV keeps its own lists (385).
        profiles.profiles.map { it.id }.forEach { makeListsOwn(it) }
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
        sync.lastInputAt = { lastKeyAt }
        sync.othersWait = {
            shared.waits() || ownSettings.waits() || ownData.waits() || ownChoices.waits() ||
                profiles.activeId?.let { sync.numberOf(it) != null && (keys.unsent() || importer.hoursWait(it)) } == true
        }
        sync.sendOthers = {
            for (part in listOf<suspend () -> Unit>(
                { if (shared.waits()) shared.sendLast() }, { if (ownSettings.waits()) ownSettings.sendLast() }, { if (ownData.waits()) ownData.sendLast() },
                { if (ownChoices.waits()) ownChoices.sendLast() }, { if (keys.unsent()) syncKeys() }, { profiles.activeId?.let { importer.sendAgain(it) } },
            )) runCatching { part() }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
        }
        followNetwork()
        sync.alsoPull = {
            // Each part on its own (385): one that fails keeps what this TV has, the others still run, and the
            // fetch tells it failed once all have run.
            var failure: Exception? = null
            for (part in listOf<suspend () -> Unit>({ shared.sync() }, { ownSettings.sync() }, { ownData.sync() }, { ownChoices.sync() })) {
                try {
                    part()
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    android.util.Log.w("MoriviaSync", "Shared sync skipped: ${e.message}")
                    if (failure == null) failure = e
                }
            }
            syncKeys()
            failure?.let { throw it }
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
        // The account's profiles are waited for only until the loading screen's deadline (388): a slow answer carries on
        // behind and the profiles update in place. Until then the TV's own list decides, PIN locks included.
        if (session.mode == SessionMode.ACCOUNT) {
            val fetch = scope.launch { kotlinx.coroutines.withTimeoutOrNull(PROFILES_WAIT_MS) { sync.fetchProfiles() } }
            kotlinx.coroutines.withTimeoutOrNull(com.morivia.tv.data.LoadingDeadline.waitLeftMs()) { fetch.join() }
                ?: android.util.Log.i("MoriviaLoading", "Profiles carry on behind the loading screen's deadline")
        }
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
        // Until the loading screen's one deadline (388): Home then opens with what has come, and the rest fills in.
        kotlinx.coroutines.withTimeoutOrNull(com.morivia.tv.data.LoadingDeadline.waitLeftMs()) {
            if (session.mode == SessionMode.ACCOUNT) {
                // The account is asked at once. Home does not wait for it when this TV already has the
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
            kotlinx.coroutines.withTimeoutOrNull(PICTURES_WAIT_MS) { loadHomePictures(firstOnly = true) }
        } ?: android.util.Log.i("MoriviaLoading", "Home opens at the loading screen's deadline")
        scope.launch {
            kotlinx.coroutines.withTimeoutOrNull(HOME_WAIT_MS) {
                androidx.compose.runtime.snapshotFlow {
                    com.morivia.tv.design.RootFade.shown == Screen.Main && !com.morivia.tv.design.RootFade.fading
                }.first { it }
            }
            afterEntry()
            // Once Home's own first motion is over too.
            delay(LATER_PICTURES_MS)
            runCatching { loadHomePictures(laterOnly = true) }
        }
        // Discover's first page is read once the way into Home is over (380): Home does not show it, and the loading
        // screen no longer waits for it.
        scope.launch {
            kotlinx.coroutines.withTimeoutOrNull(HOME_WAIT_MS) {
                androidx.compose.runtime.snapshotFlow {
                    com.morivia.tv.design.RootFade.shown == Screen.Main && !com.morivia.tv.design.RootFade.fading
                }.first { it }
            }
            afterEntry()
            runCatching {
                discover.ensure()
                discover.pager?.let { if (it.items.isEmpty() && !it.loading) it.loadMore() }
            }
        }
    }

    /** The pictures Home shows first: the featured title and the start of the first rows. */
    private suspend fun loadHomePictures(firstOnly: Boolean = false, laterOnly: Boolean = false) = kotlinx.coroutines.coroutineScope {
        val ready = home as? HomeState.Ready ?: return@coroutineScope
        val metrics = appContext.resources.displayMetrics
        val loader = coil3.SingletonImageLoader.get(appContext)
        val cardWidth = (128 * metrics.density).toInt()
        val featured = ready.hero.firstOrNull()
        // Behind the loading screen only what Home's first frame shows is waited for (380): the featured picture, its
        // logo and the first row. The rows below are read once Home is in, before they can be scrolled to.
        val rows = when {
            firstOnly -> ready.rows.take(HOME_ROWS_FIRST)
            laterOnly -> ready.rows.drop(HOME_ROWS_FIRST).take(HOME_ROWS_READY - HOME_ROWS_FIRST)
            else -> ready.rows.take(HOME_ROWS_READY)
        }
        val wide = if (laterOnly) emptyList() else listOfNotNull(featured?.background)
        val small = (if (laterOnly) emptyList() else listOfNotNull(featured?.logo)) +
            rows.flatMap { row -> row.items.take(HOME_CARDS_READY).mapNotNull { it.poster } }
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
        startLoading = false
        // Signed out after the menu was left once: the TV is used without an account, as a guest is.
        if (session.mode == SessionMode.SIGNED_OUT && session.seenStart) useWithoutAccount()
        val next = startScreen()
        // The profile used last was removed and its icon is still there (395): Original once the next page stands still.
        if (profiles.lastUsedGone) refreshLauncherIcon()
        return next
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
    /** The longest Sign out waits for the last changes to reach the account. */
    private const val LAST_SEND_MS = 4_000L
    /** A theme picked in Settings goes to the account this long after the last pick. */
    private const val THEME_SEND_AFTER_MS = 1_500L
    private const val SYNC_START_MS = 400L
    private const val PICTURES_WAIT_MS = 6_000L
    private const val HOME_ROWS_READY = 4
    /** Of those, the rows Home's first frame shows, waited for behind the loading screen (380; was all 4). */
    private const val HOME_ROWS_FIRST = 1
    /** The rows below are read this long after Home has faded in (380). */
    private const val LATER_PICTURES_MS = 800L
    private const val HOME_CARDS_READY = 9
    /** The longest Home waits for the loading screen to be fully in before it may take over (380). */
    private const val LOADING_IN_WAIT_MS = 1_000L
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
        val now = com.morivia.tv.data.TvCode.now()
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
        val now = com.morivia.tv.data.TvCode.now()
        val held = tvLoginAhead
        tvLoginAhead = null
        val ready = held?.takeIf { com.morivia.tv.data.TvCodeAhead.usable(it.expiresAtMs, now) }
        if (held != null && ready == null) dropTvLogin(held)
        prefetchTvLogin(active = true)
        return ready?.copy(expiresAtMs = com.morivia.tv.data.TvCodeAhead.shownUntil(ready.expiresAtMs, now))
    }

    /** True while a code made ahead is on its way from the account server (395). */
    val tvLoginComing: Boolean get() = tvLoginAheadJob?.isActive == true

    /** The code on its way when a code page opens before it has come (395); null when there is none or it fails. */
    suspend fun comingTvLogin(): com.morivia.tv.data.TvLogin? =
        if (com.morivia.tv.data.TvCodeAhead.waitFor(tvLoginAheadJob) && tvLoginAhead != null) takeTvLogin() else null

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
        // Profile 1 of a TV used without an account starts in English (383), unless a language was chosen here.
        if (profiles.profiles.isEmpty() && com.morivia.tv.data.AppPrefs.languageNeverChosen()) {
            com.morivia.tv.data.AppPrefs.changeLanguage("en")
            if (java.util.Locale.getDefault().language != "en") recreateScreen?.invoke()
        }
        // Essential or Advanced is asked when the profile is entered (383; each profile once, 385).
        experience.askAfterEntry()
        numbersPassedFor = null
        signedUpNumbers = false
        enterWithoutAccount()
    }

    /** Builds the screen anew in the app language (set by the activity). */
    var recreateScreen: (() -> Unit)? = null

    /** Gives the TV used without an account its one profile when it has none yet. */
    private fun ensureGuestProfile() {
        if (profiles.profiles.isNotEmpty()) return
        guestMadeNow = profiles.create(com.morivia.tv.data.GUEST_PROFILE_NAME, MoriviaTheme.ORIGINAL)
    }

    /** The profile made for a guest since the app was opened, as it was then (395); only in memory. */
    private var guestMadeNow: com.morivia.tv.data.Profile? = null

    /** Whether the profile in use has anything saved; true as well while its things are not read yet. */
    private fun somethingSaved(id: String): Boolean = history.loadedProfile != id || history.library.isNotEmpty() ||
        history.positions().isNotEmpty() || history.watchedCount > 0 || addons.addons.isNotEmpty() || plugins.repositories.isNotEmpty()

    /** Into the app without an account: one open profile goes straight to Home through Loading, else Who's watching. */
    private fun enterWithoutAccount() {
        ensureGuestProfile()
        val only = profiles.profiles.singleOrNull()?.takeIf { !it.locked }
        if (only != null) enterProfile(only) else screen = Screen.WhoIsWatching
    }

    /** Called once the account server has given this TV a session. */
    fun accountSignedIn() {
        // Signed in on a page for a new account, or on one for an account there is already.
        val signedUp = screen == Screen.SignUpQr || (screen as? Screen.SignInEmail)?.signUp == true
        connectedReady = false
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
        // Every profile has its first-time pages (its numbers, Essential or Advanced) when it is opened next (385).
        experience.askAfterEntry()
        numbersPassedFor = null
        // The first numbers page after a sign-up says the account was created (385).
        signedUpNumbers = signedUp
        // Who's watching opens straight after the sign-in page, with the account's profiles already on it (385: no
        // Account connected page in between). The account's Essential / Advanced choice is asked for alongside.
        scope.launch {
            val choice = launch {
                runCatching { shared.takeExperienceAtSignIn() }
                experience.reload()
            }
            sync.fetchProfiles()
            kotlinx.coroutines.withTimeoutOrNull(EXPERIENCE_AT_SIGN_IN_MS) { choice.join() }
            // Signing in leads to the account's profiles, in the theme and icon of its first profile;
            // a new account without one shows Add profile there.
            val first = profiles.profiles.firstOrNull()?.theme ?: MoriviaTheme.ORIGINAL
            profiles.rememberTheme(first)
            showLauncherIcon(first)
            // Always Who's watching after signing in or up (383): the account's profiles, or Add profile
            // when it has none.
            connectedReady = true
            screen = Screen.WhoIsWatching
        }
    }

    /** The profile whose first-time numbers page was passed (385): it shows once per first entry. */
    var numbersPassedFor by mutableStateOf<String?>(null)
        private set

    /** True for the first numbers page after a sign-up: it says Account created (385). */
    var signedUpNumbers by mutableStateOf(false)
        private set

    /** The entered profile's numbers for its first-time page (385); null until known, or when the account cannot be asked. */
    var entryCounts by mutableStateOf<com.morivia.tv.data.AccountSync.ProfileCounts?>(null)
        private set
    private var entryCountsJob: kotlinx.coroutines.Job? = null

    /** The entered profile's hours as the account counts them (390), read while its loading screen shows; null until known. */
    var entryHours by mutableStateOf<Int?>(null)
        private set
    private var entryHoursJob: kotlinx.coroutines.Job? = null

    /** The guest's titles on their way to the profile's Library when it was opened (395). */
    var entryGuestTitles by mutableStateOf(0)
        private set

    /** True while the profile in use shows its numbers page first (385): with an account, in its first-time pages. */
    val showsNumbers: Boolean
        get() = com.morivia.tv.data.FirstEntry.showsNumbers(session.mode == SessionMode.ACCOUNT, experience.askOnce) &&
            profiles.activeId != null && numbersPassedFor != profiles.activeId

    /** Continue on the numbers page: Essential or Advanced comes next. */
    fun numbersDone() {
        numbersPassedFor = profiles.activeId
        signedUpNumbers = false
    }

    /**
     * Back on a profile's first-time pages goes one page back and never closes the app (395): from Essential or Advanced
     * to the numbers page, from the first page to Who's watching. A guest whose one profile was made on the way here, with
     * nothing changed or saved since, comes back to the start menu; that way out clears the guest's profiles, so any other
     * guest goes to Who's watching, where nothing is cleared.
     */
    fun firstPagesBack() {
        val numbersBefore = !showsNumbers && profiles.activeId != null &&
            com.morivia.tv.data.FirstEntry.showsNumbers(session.mode == SessionMode.ACCOUNT, experience.askOnce)
        when {
            numbersBefore -> numbersPassedFor = null
            session.mode == SessionMode.GUEST &&
                com.morivia.tv.data.FirstEntry.untouchedGuest(profiles.profiles, guestMadeNow, ::somethingSaved) -> signOut()
            else -> {
                whoFromSettings = false
                screen = Screen.WhoIsWatching
            }
        }
    }

    /** Asks the account for [id]'s numbers while its loading screen shows, when its numbers page comes (385). */
    private fun askEntryCounts(id: String) {
        entryCountsJob?.cancel()
        entryHoursJob?.cancel()
        entryCounts = null
        entryHours = null
        entryGuestTitles = sync.guestTitlesFor(id)
        if (!showsNumbers) return
        entryHoursJob = scope.launch {
            val hours = runCatching { importer.accountHours(id) }.getOrNull()
            if (profiles.activeId == id) entryHours = hours
        }
        entryCountsJob = scope.launch {
            val counts = com.morivia.tv.data.FirstEntry.countsFor(sync.overview(), id)
            if (profiles.activeId == id) entryCounts = counts
        }
    }

    /**
     * Debug builds only (383 test aid): shows the pages that follow a sign-in again (Who's watching,
     * the Essential / Advanced question, Loading), with the session this TV already has. Nothing is signed in or
     * out, and no token is read. Never in a release build.
     */
    fun debugReplaySignIn() {
        if (!BuildConfig.DEBUG || session.mode != SessionMode.ACCOUNT || !account.signedIn || playing != null) return
        screen = Screen.SignInQr
        accountSignedIn()
    }

    /** True once the account's profiles are fetched after signing in. */
    var connectedReady by mutableStateOf(false)
        private set

    /** The launcher icon follows [theme] when icons follow the theme, else it stays Original. */
    private fun showLauncherIcon(theme: MoriviaTheme) {
        changeLauncherIcon(if (settings.iconFollowsTheme) theme else MoriviaTheme.ORIGINAL)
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
        // Signed out is Original (the owner's choice), but the switch is never seen: the page being left keeps its theme until a
        // picture of it covers the screen (see [startMenuShown]); only under that picture does the app turn Original.
        // The account's things go from the TV once the menu has faded in.
        showLauncherIcon(MoriviaTheme.ORIGINAL)
        // What was changed in the last moments goes to the account first (395): it has the time the pages change in, and a
        // little more behind the start menu, never longer.
        lastSend = scope.launch {
            kotlinx.coroutines.withTimeoutOrNull(LAST_SEND_MS) {
                listOf<suspend () -> Unit>(
                    { sync.sendLast() }, { shared.sendLast() }, { ownSettings.sendLast() }, { ownData.sendLast() }, { ownChoices.sendLast() },
                    { if (keys.unsent()) syncKeys() },
                ).forEach { send ->
                    launch { runCatching { send() }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it } }
                }
            }
        }
        scope.launch {
            val wall = async { kotlinx.coroutines.withTimeoutOrNull(WALL_WAIT_MS) { loadWallPictures() } }
            kotlinx.coroutines.withTimeoutOrNull(SIGN_OUT_WALL_MS) { wall.await() }
            screen = Screen.SignInMenu
            kotlinx.coroutines.delay(SIGN_OUT_FADE_MS)
            // Someone going on from the start menu ends the wait.
            val goesOn = launch { androidx.compose.runtime.snapshotFlow { screen }.first { it != Screen.SignInMenu }; lastSend?.cancel() }
            lastSend?.join()
            goesOn.cancel()
            finishSignOut()
            // The start menu could make no code ahead while the account was still here: now it can (395).
            if (screen == Screen.SignInMenu) prefetchTvLogin()
        }
    }

    /**
     * At every start with an account: the server is asked in the background whether the account still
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
        // The start choices go back to how Morivia starts (394): language, pictures, test versions and the build
        // number stay as they are.
        com.morivia.tv.data.AppPrefs.resetStartChoices()
        // The account's Continue Watching cards leave the TV's home screen too (394), off the main thread.
        scope.launch(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { com.morivia.tv.data.HomeScreenRow.publish(appContext, "", emptyList()) }
        }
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
    /** The last changes on their way to the account, while Sign out fades. */
    private var lastSend: kotlinx.coroutines.Job? = null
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
        lastSend?.cancel()
        lastSend = null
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
        ownKeysOnArrival(profile.id)
        whoFromSettings = false
        val other = profiles.activeId != profile.id
        if (other) party.leave()
        // Chosen on Who's watching, the same profile too lands on the top of Home through the loading screen (385),
        // exactly as another profile does.
        if (other || navigate) {
            // Another viewer starts on Home, not on the page the last one left open: no See All or Continue Watching
            // page over it, and no setting waiting to take focus back when Settings opens next (382).
            val place = com.morivia.tv.data.ProfileSwitch.start
            mainTab = place.tab
            settingsSection = place.settingsSection
            seeAll = null
            continueAll = place.continueAll
            settingsIntoPane = false
            com.morivia.tv.design.SettingsFocus.returnTo = null
            com.morivia.tv.design.SettingsFocus.returnBy = 0L
            com.morivia.tv.design.SettingsFocus.pending = null
        }
        profiles.select(profile)
        // Its first-time pages (385) are known at once, and its numbers are asked for while the loading screen shows.
        experience.expect(profile.id)
        askEntryCounts(profile.id)
        // Started without a press (navigate false), the same profile's things already here are not read again. Chosen
        // on Who's watching they are, as for another profile, under the loading screen (385).
        val reload = other || navigate || loadedProfile != profile.id
        fun load() {
            if (reload) loadProfileData(profile.id) else scope.launch { afterEntry(); sync.pull() }
            refreshLauncherIcon()
            loadHome()
        }
        trail.clear()
        // The same profile again, its things already read, opens at once where it was left, like Back (382; before,
        // only with Home built): no loading screen. Its Home, if not built yet, is built as usual on the page.
        if (!navigate || com.morivia.tv.data.ProfileSwitch.opensAtOnce(other, reload)) {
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
        // "Loading screen" off (383): straight to Home, which fills in as its rows come;
        // the profile's things are read once the screen left stands still.
        if (!com.morivia.tv.data.AppPrefs.startupSplash) {
            screen = Screen.Main
            scope.launch {
                awaitStillScreen(fromSignIn)
                if (profiles.activeId != profile.id) return@launch
                load()
                runCatching { loadHomePictures() }
            }
            return
        }
        if (screen != Screen.Loading) com.morivia.tv.start.LoadingEntry.fromProfile = true
        // The loading screen's deadline counts from the press (388).
        com.morivia.tv.data.LoadingDeadline.start()
        startLoading = false
        screen = Screen.Loading
        scope.launch {
            awaitStillScreen(fromSignIn)
            if (profiles.activeId != profile.id) return@launch
            load()
            prepareProfile()
            // No fixed least time any more (380; was 700 ms): only never out before the loading screen is fully in,
            // so it cannot flicker in and out. Home ready sooner leaves as soon as it is.
            kotlinx.coroutines.withTimeoutOrNull(LOADING_IN_WAIT_MS) {
                androidx.compose.runtime.snapshotFlow {
                    com.morivia.tv.design.RootFade.shown == Screen.Loading && !com.morivia.tv.design.RootFade.fading
                }.first { it }
            }
            // Home is ready: the line keeps sweeping while Home is built, and runs on to its end as the loading screen
            // fades out (387), so it never stands still and grey.
            if (screen == Screen.Loading && profiles.activeId == profile.id) {
                screen = Screen.Main
            }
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

    /** Whether Continue Watching follows Morivia: chosen, or the service chosen for it is not connected on this TV (395). */
    private val progressFromMorivia: Boolean
        get() = when (sources.progress) {
            com.morivia.tv.data.TrackingSources.TRAKT -> !trakt.connected
            com.morivia.tv.data.TrackingSources.SIMKL -> !simkl.connected
            com.morivia.tv.data.TrackingSources.MDBLIST -> !mdblist.connected
            else -> true
        }

    /** Whose file holds a profile's choices of one kind: TMDB's and the debrid services' stand with the login it uses. */
    private fun choicesOwner(id: String, group: com.morivia.tv.data.ProfileChoices.Group): String = when (group) {
        com.morivia.tv.data.ProfileChoices.Group.TMDB -> loginsOf(id, com.morivia.tv.data.SharedLogin.TMDB)
        com.morivia.tv.data.ProfileChoices.Group.DEBRID -> loginsOf(id, com.morivia.tv.data.SharedLogin.DEBRID)
        else -> id
    }

    /**
     * Choices of profile [id] came from the account (395). The profile in use reads them at a quiet moment, never in a
     * fade or while something plays; Home's rows do not depend on them, and what does shows it by itself.
     */
    private fun choicesArrived(id: String, groups: Set<com.morivia.tv.data.ProfileChoices.Group>) {
        scope.launch {
            androidx.compose.runtime.snapshotFlow { playing == null && !com.morivia.tv.design.RootFade.fading }.first { it }
            val active = profiles.activeId ?: return@launch
            for (group in groups) {
                if (choicesOwner(active, group) != id) continue
                when (group) {
                    com.morivia.tv.data.ProfileChoices.Group.TRACKING -> {
                        val before = sources.progress
                        sources.loadFor(id, oldSimilar = settings.similarSource, traktConnected = trakt.connected, simklConnected = simkl.connected)
                        // As when it is chosen here: the service now followed brings its positions.
                        if (sources.progress != before && !progressFromMorivia) launch { syncService(sources.progress) }
                    }
                    com.morivia.tv.data.ProfileChoices.Group.TMDB -> tmdb.readChoices()
                    com.morivia.tv.data.ProfileChoices.Group.MDBLIST -> mdblist.readChoices()
                    com.morivia.tv.data.ProfileChoices.Group.DEBRID -> debrid.readChoices()
                }
            }
            refreshNumbers()
        }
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
            com.morivia.tv.data.SharedLogin.SKIP_TIMES -> loadSettings(id)
            com.morivia.tv.data.SharedLogin.MDBLIST_KEY -> mdblist.loadFor(id, keyFrom = from)
        }
    }

    /**
     * A profile just made on this TV (379, the owner's choice "Egen lista från start"): any but the first starts with an
     * add-on list of its own, empty; nothing is added or copied. The account is told once the profile is there.
     */
    fun startOwnAddons(id: String) {
        if (id == profiles.primaryId) return
        if (profiles.startsOwnAddons(id)) {
            addons.startEmpty(id)
            sync.ownListStarted(id)
        }
        profiles.setOwnAddons(id, true)
        sync.setOwnAddons(id)
    }

    /** The profile in use reads its own add-ons, or the first profile's, again; Home follows. */
    private fun reloadAddons(id: String) {
        addons.loadFor(if (profiles.ownsAddons(id)) id else profiles.primaryId ?: id)
        // On another page (Own add-ons in Settings) Home follows a moment later from its own reload (380).
        if (screen == Screen.Main && mainTab == com.morivia.tv.main.MainTab.HOME.name) loadHome()
    }


    /** Whose plugins, Collections or media servers a profile reads: its own, or the first profile's (382). */
    private fun ownerOf(id: String, kind: com.morivia.tv.data.OwnData): String =
        com.morivia.tv.data.OwnData.owner(id, profiles.primaryId, profiles.ownsData(id, kind))

    /**
     * Every profile keeps its own add-ons, plugins, Collections and media servers (385: lists are no longer shared
     * between profiles). A profile that still used the first profile's (an older build, or the website) gets its own
     * copy of them once, and is kept as its own from then on, here and on the account, so nobody loses a list.
     * Returns true when something was copied.
     */
    private fun makeListsOwn(id: String): Boolean {
        val first = profiles.primaryId ?: return false
        if (id == first || profiles.profiles.none { it.id == id }) return false
        var kinds = 0
        val (addonsLeft, data) = com.morivia.tv.data.OwnData.sharedLeft(id, first, profiles.ownsAddons(id)) { profiles.ownsData(id, it) }
        if (addonsLeft) {
            profiles.startsOwnAddons(id)
            copyListFile("morivia_addons_", first, id)
            profiles.setOwnAddons(id, true)
            sync.setOwnAddons(id)
            kinds++
        }
        for (kind in data) {
            profiles.startsOwnData(id, kind)
            copyListFile(kind.file, first, id)
            profiles.setOwnData(id, kind, true)
            ownData.markChanged(id, kind)
        }
        if (data.isNotEmpty()) sync.setOwnData(id, data)
        kinds += data.size
        // Only how many lists, never which profile or what is in them.
        if (kinds > 0) android.util.Log.i("MoriviaSync", "Shared lists made own: $kinds")
        return kinds > 0
    }

    /** Tells the account's queue when the TV has a network again (395); a network without a way out does not count. */
    private fun followNetwork() {
        val manager = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager ?: return
        runCatching {
            manager.registerDefaultNetworkCallback(object : android.net.ConnectivityManager.NetworkCallback() {
                private var works = false
                override fun onCapabilitiesChanged(network: android.net.Network, capabilities: android.net.NetworkCapabilities) {
                    val now = capabilities.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                    if (now && !works) sync.networkBack()
                    works = now
                }
                override fun onLost(network: android.net.Network) { works = false }
            })
        }
    }

    /** Copies one list file of the first profile's to [to]'s own, whole. */
    private fun copyListFile(name: String, from: String, to: String) {
        val values = appContext.getSharedPreferences(name + from, Context.MODE_PRIVATE).all
        appContext.getSharedPreferences(name + to, Context.MODE_PRIVATE).edit(commit = true) {
            clear()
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

    /** The account says a profile here uses the first profile's lists (385): it keeps, or once makes, its own. */
    private fun sharedOnAccount(id: String) {
        if (makeListsOwn(id) && profiles.activeId == id) {
            reloadAddons(id)
            com.morivia.tv.data.OwnData.entries.forEach { reloadOwnData(id, it) }
        }
    }

    /**
     * A profile just made on this TV (382): any but the first starts with plugins, Collections and media servers of
     * its own, empty, as its add-ons. The account is told once the profile is there.
     */
    fun startOwnData(id: String) {
        if (id == profiles.primaryId) return
        for (kind in com.morivia.tv.data.OwnData.entries) {
            if (profiles.startsOwnData(id, kind)) startEmpty(id, kind)
            profiles.setOwnData(id, kind, true)
        }
        sync.setOwnData(id, com.morivia.tv.data.OwnData.entries)
    }

    /** A profile's own list, the first time it has one: empty. */
    private fun startEmpty(id: String, kind: com.morivia.tv.data.OwnData) {
        appContext.getSharedPreferences(kind.file + id, Context.MODE_PRIVATE).edit(commit = true) { clear() }
    }

    /** The profile in use reads its own list of [kind], or the first profile's, again; Home follows. */
    private fun reloadOwnData(id: String, kind: com.morivia.tv.data.OwnData) {
        val owner = ownerOf(id, kind)
        when (kind) {
            com.morivia.tv.data.OwnData.PLUGINS -> {
                plugins.loadFor(owner)
                scope.launch { plugins.fetchMissing() }
            }
            com.morivia.tv.data.OwnData.COLLECTIONS -> {
                collections.loadFor(owner)
                com.morivia.tv.data.DcTitles.removeFrom(collections)
            }
            com.morivia.tv.data.OwnData.MEDIA -> media.loadFor(owner)
        }
        if (screen == Screen.Main && mainTab == com.morivia.tv.main.MainTab.HOME.name) loadHome()
    }
    /** The account's copy of something every profile shares was put on this TV: the stores take it up. */
    private fun sharedArrived(kind: com.morivia.tv.data.SharedSync.Kind) {
        val id = profiles.activeId ?: return
        val first = profiles.primaryId ?: id
        when (kind) {
            com.morivia.tv.data.SharedSync.Kind.SETTINGS ->
                loadSettings(id)
            // A profile that keeps its own plugins, Collections or media servers is not changed by the first one's (382).
            com.morivia.tv.data.SharedSync.Kind.PLUGINS -> if (!profiles.ownsData(id, com.morivia.tv.data.OwnData.PLUGINS)) {
                plugins.loadFor(first)
                scope.launch { plugins.fetchMissing() }
            }
            com.morivia.tv.data.SharedSync.Kind.COLLECTIONS -> if (!profiles.ownsData(id, com.morivia.tv.data.OwnData.COLLECTIONS)) collections.loadFor(first)
            com.morivia.tv.data.SharedSync.Kind.EXPERIENCE -> experience.reload()
            com.morivia.tv.data.SharedSync.Kind.MEDIA -> if (!profiles.ownsData(id, com.morivia.tv.data.OwnData.MEDIA)) media.loadFor(first)
        }
        if (screen == Screen.Main) loadHome()
    }

    /** Loads every store with one profile's data and starts its background syncs. */
    /** The profile whose things (settings, add-ons, history...) are read into the app now. */
    private var loadedProfile: String? = null

    /**
     * The profile's own settings (379; the first time a copy of the first profile's), with the API keys of whoever's
     * keys it uses and every profile's Live TV sources from the first profile's file, as before.
     */
    private fun loadSettings(id: String) {
        val first = profiles.primaryId ?: id
        com.morivia.tv.data.OwnSettings.ensure(appContext, id, first)
        settings.loadFor(id, keysFrom = loginsOf(id, com.morivia.tv.data.SharedLogin.SKIP_TIMES), liveFrom = first)
        experience.loadFor(id)
    }

    private fun loadProfileData(id: String) {
        loadedProfile = id
        // Settings are each profile's own since 379. Every profile uses the first profile's add-ons and services,
        // so a change there in any profile is a change for all. History, library, scores and the tracking accounts
        // (Trakt, Simkl, MDBList) stay personal, and each integration can be given a login of the profile's own.
        val shared = profiles.primaryId ?: id
        // No list is shared between profiles any more (385): one that still used the first profile's has its own now.
        makeListsOwn(id)
        loadSettings(id)
        addons.loadFor(if (profiles.ownsAddons(id)) id else shared)
        debrid.loadFor(loginsOf(id, com.morivia.tv.data.SharedLogin.DEBRID))
        history.loadFor(id)
        profileTotals = readTotals(id)
        scope.launch { importer.open(id) }
        // One viewer's search is not left on the screen for the next.
        search.reset()
        live.loadFor(id)
        collections.loadFor(ownerOf(id, com.morivia.tv.data.OwnData.COLLECTIONS))
        com.morivia.tv.data.DcTitles.removeFrom(collections)
        simkl.loadFor(id)
        trakt.loadFor(id)
        mdblist.loadFor(id, keyFrom = loginsOf(id, com.morivia.tv.data.SharedLogin.MDBLIST_KEY))
        sources.loadFor(id, oldSimilar = settings.similarSource, traktConnected = trakt.connected, simklConnected = simkl.connected)
        tmdb.loadFor(loginsOf(id, com.morivia.tv.data.SharedLogin.TMDB))
        media.loadFor(ownerOf(id, com.morivia.tv.data.OwnData.MEDIA))
        plugins.loadFor(ownerOf(id, com.morivia.tv.data.OwnData.PLUGINS))
        this.shared.watch()
        ownSettings.watch()
        ownData.watch()
        ownChoices.watch()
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
        // Morivia's own history counts in Hours watched once the account has brought it (389).
        scope.launch {
            afterEntry()
            // After the account's fetch started above has ended (at most a minute), so Morivia's own history is here.
            delay(1_000)
            var waited = 0
            while (sync.syncing && waited++ < 300) delay(200)
            requestImport()
        }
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
        // Simkl is asked only for someone who uses the TV (396): not again until a key was pressed.
        var simklAt = android.os.SystemClock.uptimeMillis()
        hourlyJob = scope.launch {
            while (true) {
                delay(HOURLY_MS)
                if (profiles.activeId != profile) return@launch
                if (playing != null) continue
                syncTrakt()
                if (lastKeyAt > simklAt) {
                    simklAt = android.os.SystemClock.uptimeMillis()
                    syncSimkl()
                }
                syncMdblist()
                // The hours counted on other devices are read again too (395).
                profile?.let { importer.open(it) }
                requestImport()
                // Without the live channel the account has its own fifteen-minute look ([com.morivia.tv.data.SyncPacing]).
                if (com.morivia.tv.data.AccountSync.LIVE_SYNC) sync.pull()
            }
        }
    }

    /** The last film or episode's address and headers, for the speed test. Never saved. */
    var lastStream: Pair<String, Map<String, String>>? = null

    /** The title just pressed in the TV's home row, until its profile is open ([com.morivia.tv.data.PressedCard]). */
    var pendingLink by mutableStateOf<android.net.Uri?>(null)

    fun openPendingLink() {
        val link = pendingLink ?: return
        // A card belongs to a profile; an unlocked one opens straight away, otherwise the viewer picks.
        val card = link.getQueryParameter("profile")
        val its = profiles.profiles.firstOrNull { it.id == card }
        when (com.morivia.tv.data.PressedCard.step(screen, card, profiles.activeId, its != null, its?.locked == true)) {
            com.morivia.tv.data.PressedCard.Step.Wait -> return
            com.morivia.tv.data.PressedCard.Step.EnterItsProfile -> { its?.let { enterProfile(it) }; return }
            com.morivia.tv.data.PressedCard.Step.Forget -> { pendingLink = null; return }
            com.morivia.tv.data.PressedCard.Step.Open -> pendingLink = null
        }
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
    /**
     * Checks a profile's PIN (378): an account's lock is checked by the account, which locks the PIN
     * for three minutes after five wrong tries in a row (386). A profile without an account, or an account's profile while
     * the account cannot be asked (then the last PIN that was right), keeps the same rule on this TV.
     */
    suspend fun checkPin(profile: com.morivia.tv.data.Profile, pin: String): com.morivia.tv.data.PinAnswer {
        pinGuard.blockedUntil(profile.id).takeIf { it > 0L }?.let { return com.morivia.tv.data.PinAnswer(false, it) }
        val account = if (profile.accountPin) sync.checkPin(profile, pin) else null
        if (account != null) {
            val answer = pinGuard.fromAccount(profile.id, account.ok, account.retryAfterSeconds)
            // The last PIN that was right is kept, for when the account cannot be asked.
            if (answer.ok) profiles.profiles.firstOrNull { it.id == profile.id }?.let { if (!it.pinMatches(pin)) profiles.update(it.withPin(pin)) }
            return answer
        }
        // The account could not be asked and this TV never saw the PIN right: nothing to check against, and no try counts.
        if (!com.morivia.tv.data.pinCheckableHere(profile.accountPin, profile.pinHash)) return com.morivia.tv.data.PinAnswer(false, unchecked = true)
        return com.morivia.tv.data.withoutAccount(profile.accountPin, pinGuard.local(profile.id, profile.pinMatches(pin)))
    }

    fun deleteProfile(id: String, onAccount: Boolean = true) {
        pinGuard.forget(id)
        experience.forget(id)
        // Any profile can go, the first one too. What everyone shared then belongs to the next profile.
        val wasPrimary = id == profiles.primaryId
        // The next first profile is the one with the lowest number on the account, as on every other TV (379); a
        // profile moved first on Who's watching is not the first one for that.
        val heirChoice = if (wasPrimary) com.morivia.tv.data.heirOf(profiles.profiles.map { it.id }.filter { it != id }) { sync.numberOf(it) } else null
        if (onAccount) sync.profileDeleted(id)
        profiles.delete(id)
        heirChoice?.let { profiles.makePrimary(it) }
        val heir = profiles.primaryId
        if (wasPrimary && heir != null) inheritShared(id, heir)
        // Its Live TV sources are kept in the first profile's file, and the account's settings row with it: they go
        // too (392). After the takeover above, which brought every entry over to the new first profile.
        // The first profile's files are followed first (394), so the removal goes to the account also when no profile
        // was opened since the start.
        this.shared.watch()
        if (heir != null) settings.forgetLiveData(id, heir)
        forgetProfileData(id)
        if (wasPrimary && heir != null && profiles.activeId == heir) loadProfileData(heir)
        // The icon of the profile used last goes with it (395): Original, as Who's watching then looks, once the pages
        // stand still.
        if (profiles.lastUsedGone) refreshLauncherIcon()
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
        // Settings are each profile's own since 379: the new first profile keeps its own (a copy of the old first
        // profile's if it was never opened), and takes over every profile's Live TV sources and, unless it had keys
        // of its own, the shared keys.
        com.morivia.tv.data.OwnSettings.ensure(appContext, to, from)
        val oldFirst = appContext.getSharedPreferences("morivia_settings_$from", Context.MODE_PRIVATE).all
        val ownKeys = com.morivia.tv.data.SharedLogin.SKIP_TIMES in owned
        appContext.getSharedPreferences("morivia_settings_$to", Context.MODE_PRIVATE).edit {
            oldFirst.forEach { (key, value) ->
                if (!key.startsWith("live_") && (ownKeys || key !in SKIP_KEYS)) return@forEach
                when (value) {
                    is String -> putString(key, value)
                    is Boolean -> putBoolean(key, value)
                    is Int -> putInt(key, value)
                    is Long -> putLong(key, value)
                    is Float -> putFloat(key, value)
                }
            }
        }
        // A new first profile that had add-ons of its own keeps them; they are the shared list from now on.
        if (!profiles.ownedAddonsBefore(to)) copy("morivia_addons_")
        // The same for its own plugins, Collections and media servers (382).
        for (kind in com.morivia.tv.data.OwnData.entries) if (!profiles.ownedDataBefore(to, kind)) copy(kind.file)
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

    /** Whether the profiles are all still in the list: one may have been removed on another TV meanwhile (395). */
    private fun stillHere(vararg ids: String): Boolean = ids.all { id -> profiles.profiles.any { it.id == id } }

    /**
     * Gives profile [to] the settings [from] keeps for itself: its Live TV sources and favourite channels, and which
     * service each tracking feature uses. Everything else in Settings is one for all profiles already. Sign-ins to
     * Trakt, Simkl and MDBList stay with each profile. The theme goes along (395), except from the editor
     * ([withTheme] false), whose page shows it before Save and may have another one chosen by hand.
     */
    fun copySettings(from: String, to: String, withTheme: Boolean = true) {
        if (from == to || !stillHere(from, to)) return
        // With no profile opened since the start the first profile's files are not followed yet: followed now, so the
        // copy goes to the account as soon as it is written.
        this.shared.watch()
        ownSettings.watch()
        ownChoices.watch()
        // Since 379 every profile has settings of its own: they are copied too (keys stay with the keys' own choice).
        com.morivia.tv.data.OwnSettings.ensure(appContext, from, profiles.primaryId)
        com.morivia.tv.data.OwnSettings.copy(appContext, from, to)
        settings.copyLiveData(from, to, profiles.primaryId ?: from)
        // The choices about tracking, TMDB, ratings and debrid services (395), never a sign-in, a key or when a service was
        // last synced. A file the receiving profile takes from the first profile is not its own to change.
        for (group in com.morivia.tv.data.ProfileChoices.Group.entries) {
            val source = choicesOwner(from, group)
            if (choicesOwner(to, group) != to || source == to) continue
            val values = ownChoices.fileOf(source, group).all
            ownChoices.fileOf(to, group).edit { com.morivia.tv.data.ProfileChoices.write(this, group, values) }
        }
        if (withTheme) {
            val theme = profiles.profiles.firstOrNull { it.id == from }?.theme
            val target = profiles.profiles.firstOrNull { it.id == to }
            if (theme != null && target != null && target.theme != theme) {
                profiles.update(target.copy(theme = theme))
                if (profiles.activeId == to) refreshLauncherIcon()
            }
        }
        if (profiles.activeId == to) loadProfileData(to)
    }

    /**
     * Gives profile [to] the API keys of profile [from] it is missing: TMDB, MDBList, IntroDB and Anime-Skip, and the
     * debrid services (391). A key [to] has stays as it is; only where it has none does [from]'s go in. A debrid code
     * sign-in is never copied, and an integration [to] takes from the first profile is left alone. Sign-ins to Trakt,
     * Simkl and MDBList lists stay with each profile. Answers how many keys were filled in.
     */
    fun copyKeys(from: String, to: String): Int {
        if (from == to || !stillHere(from, to)) return 0
        ownKeysOnArrival(from)
        ownKeysOnArrival(to)
        val first = profiles.primaryId ?: return 0
        var filled = 0
        fun fillFile(name: String, source: String, fill: (Map<String, *>, Map<String, *>) -> com.morivia.tv.data.KeyFill.Fill) {
            val values = appContext.getSharedPreferences(name + source, Context.MODE_PRIVATE).all
            val target = appContext.getSharedPreferences(name + to, Context.MODE_PRIVATE)
            val answer = fill(values, target.all)
            if (answer.put.isEmpty()) return
            target.edit {
                answer.put.forEach { (key, value) ->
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
            filled += answer.filled
        }
        com.morivia.tv.data.SharedLogin.entries.forEach { login ->
            val source = loginsOf(from, login)
            if (source == to) return@forEach
            // [to] takes this integration from the first profile: left as it is, and nothing goes into another
            // profile's file.
            if (to != first && !profiles.ownsLogin(to, login)) return@forEach
            // The first profile's debrid code sign-in can't be copied: a target with no debrid of its own uses it, as
            // before 391, and that counts as filled in.
            if (to != first && login == com.morivia.tv.data.SharedLogin.DEBRID && com.morivia.tv.data.KeyFill.takesFirstDebrid(
                    sourceIsFirst = source == first,
                    sourceHasCodeSignIn = debrid.hasCodeSignIn(source),
                    target = appContext.getSharedPreferences("morivia_debrid_" + to, Context.MODE_PRIVATE).all,
                )
            ) {
                profiles.setOwnLogin(to, login, false)
                filled++
                return@forEach
            }
            when (login) {
                com.morivia.tv.data.SharedLogin.DEBRID -> fillFile("morivia_debrid_", source, com.morivia.tv.data.KeyFill::debrid)
                com.morivia.tv.data.SharedLogin.TMDB -> fillFile("morivia_tmdb_", source, com.morivia.tv.data.KeyFill::tmdb)
                com.morivia.tv.data.SharedLogin.SKIP_TIMES -> fillFile("morivia_settings_", source) { a, b -> com.morivia.tv.data.KeyFill.single(a, b, SKIP_KEYS) }
                com.morivia.tv.data.SharedLogin.MDBLIST_KEY -> fillFile("morivia_mdblist_", source, com.morivia.tv.data.KeyFill::mdblist)
            }
        }
        if (filled == 0) return 0
        // The profile in use takes up its new keys at once; the account gets them as every key change does.
        if (profiles.activeId == to || to == first) profiles.activeId?.let { loadProfileData(it) }
        scope.launch { syncKeys() }
        return filled
    }

    /**
     * A new profile starts with no keys of its own (383): every integration is its own and empty, unless
     * Copy API keys gives it another profile's.
     */
    fun startOwnKeys(id: String) {
        markKeysStarted(id)
        if (id == profiles.primaryId) return
        com.morivia.tv.data.SharedLogin.entries.forEach { login ->
            if (profiles.startsOwnLogin(id, login)) when (login) {
                com.morivia.tv.data.SharedLogin.DEBRID -> debrid.deleteFor(id)
                com.morivia.tv.data.SharedLogin.TMDB -> tmdb.deleteFor(id)
                com.morivia.tv.data.SharedLogin.SKIP_TIMES -> settings.clearKeysOf(id)
                com.morivia.tv.data.SharedLogin.MDBLIST_KEY -> mdblist.deleteKeyFor(id)
            }
            profiles.setOwnLogin(id, login, true)
        }
    }

    private val arrivedMarks get() = appContext.getSharedPreferences("morivia_profiles_391", Context.MODE_PRIVATE)

    /** Once, at the first start of 391: the profiles already on this TV keep their keys exactly as they are. */
    private fun recordProfilesOnce() {
        val marks = arrivedMarks
        val recorded = marks.getBoolean("recorded", false)
        if (recorded) return
        val known = com.morivia.tv.data.ArrivedKeys.firstRecord(false, marks.getStringSet("known", emptySet()).orEmpty(), profiles.profiles.map { it.id })
        marks.edit(commit = true) { putStringSet("known", known); putBoolean("recorded", true) }
    }

    private fun markKeysStarted(id: String) {
        val marks = arrivedMarks
        val known = marks.getStringSet("known", emptySet()).orEmpty()
        if (id !in known) marks.edit(commit = true) { putStringSet("known", known + id) }
    }

    /**
     * A profile that arrived from the account starts with its own empty keys, as one made in the editor (391): once,
     * so a later choice on the Sign-in row in Settings > Integrations stays as chosen.
     */
    private fun ownKeysOnArrival(id: String) {
        val marks = arrivedMarks
        val known = marks.getStringSet("known", emptySet()).orEmpty()
        if (!com.morivia.tv.data.ArrivedKeys.needsOwnKeys(id, profiles.primaryId, marks.getBoolean("recorded", false), known)) return
        startOwnKeys(id)
    }

    /**
     * Once, at the first start of 383 (the owner, 22 Dec): every profile that used the first profile's keys gets its own
     * copy of them, so nothing stops working and nothing is shared after that. A debrid code sign-in is not copied
     * (its tokens break when one copy renews them): such a profile keeps using the first profile's sign-in.
     */
    private fun ownKeysOnce() {
        val marks = appContext.getSharedPreferences("morivia_profiles_383", Context.MODE_PRIVATE)
        if (marks.getBoolean("own_keys", false)) return
        val first = profiles.primaryId
        if (first != null) profiles.profiles.map { it.id }.filter { it != first }.forEach { id ->
            com.morivia.tv.data.SharedLogin.entries.forEach { login ->
                if (profiles.ownsLogin(id, login)) return@forEach
                if (login == com.morivia.tv.data.SharedLogin.DEBRID && debrid.hasCodeSignIn(first)) return@forEach
                profiles.startsOwnLogin(id, login)
                copyKeyFile(login, first, id)
                profiles.setOwnLogin(id, login, true)
            }
        }
        marks.edit { putBoolean("own_keys", true) }
    }

    private fun copyKeyFile(login: com.morivia.tv.data.SharedLogin, from: String, to: String) {
        fun copyFile(name: String, only: Set<String>? = null) {
            val values = appContext.getSharedPreferences(name + from, Context.MODE_PRIVATE).all.filterKeys { only == null || it in only }
            appContext.getSharedPreferences(name + to, Context.MODE_PRIVATE).edit(commit = true) {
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
        when (login) {
            com.morivia.tv.data.SharedLogin.DEBRID -> copyFile("morivia_debrid_")
            com.morivia.tv.data.SharedLogin.TMDB -> copyFile("morivia_tmdb_")
            com.morivia.tv.data.SharedLogin.SKIP_TIMES -> copyFile("morivia_settings_", SKIP_KEYS)
            com.morivia.tv.data.SharedLogin.MDBLIST_KEY -> copyFile("morivia_mdblist_", setOf("key", "user"))
        }
    }

    private val SKIP_KEYS = setOf("anime_skip_id", "introdb_key", "poster_pattern")

    private fun forgetProfileData(id: String) {
        appContext.deleteSharedPreferences("morivia_search_$id")
        settings.deleteFor(id)
        com.morivia.tv.data.OwnSettings.forget(appContext, id)
        ownSettings.forget(id)
        ownData.forget(id)
        ownChoices.forget(id)
        addons.deleteFor(id)
        debrid.deleteFor(id)
        history.deleteFor(id)
        importer.deleteFor(id)
        appContext.deleteSharedPreferences("morivia_numbers_$id")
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
        changeLauncherIcon(if (settings.iconFollowsTheme) theme else MoriviaTheme.ORIGINAL)
    }

    /**
     * About forty calls to the system, each a round trip: off the screen's thread, one change at a time in order, so
     * choosing a profile never holds up a frame. A changed icon also sets the TV's own home screen, search and list of
     * apps to work: in the middle of a fade that stopped it for up to 0.3 s (seen when signing in to a first profile
     * with a theme of its own). So it waits until the pages have stood still for a moment (395).
     */
    private fun changeLauncherIcon(theme: MoriviaTheme) {
        iconChange?.cancel()
        iconChange = scope.launch(launcherThread) {
            kotlinx.coroutines.withTimeoutOrNull(ICON_WAIT_MS) {
                val fade = com.morivia.tv.design.RootFade
                do {
                    delay(ICON_STILL_MS)
                    androidx.compose.runtime.snapshotFlow { !fade.fading && fade.shown != Screen.Loading && screen != Screen.Loading }.first { it }
                    val before = fade.starts
                    delay(ICON_STILL_MS)
                } while (fade.fading || fade.starts != before)
            }
            applyLauncherIcon(theme)
        }
    }

    private var iconChange: kotlinx.coroutines.Job? = null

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

    /** How long the pages have stood still when the launcher icon is changed, and the longest that waits. */
    private const val ICON_STILL_MS = 700L
    private const val ICON_WAIT_MS = 12_000L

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

/** Between two messages of [AppGraph.showNotices]: the first fades out before the next comes in (382). */
private const val NOTICE_GAP_MS = 450L
