package com.morivia.tv.data

import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf

import androidx.core.content.edit

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.toColorInt
import com.morivia.tv.design.MoriviaTheme
import com.morivia.tv.profiles.MAX_PROFILES
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Keeps a profile in step with the account: add-ons, library, watched marks and Continue Watching
 * are fetched from the account, and what the viewer does on this TV is sent back one change at a
 * time. The library follows the account the way the account's own apps do: see [syncLibrary].
 */
class AccountSync(
    context: Context,
    private val account: AccountStore,
    private val profiles: ProfileStore,
    private val addons: AddonStore,
    private val history: HistoryStore,
    private val scope: CoroutineScope,
    private val changed: () -> Unit,
) {
    /** Removes a profile and everything it kept on this TV; set by the app. */
    var removeProfile: (String) -> Unit = {}

    /** Runs at every fetch, after the profile's own data: shared settings and connected TVs ([SharedSync]). */
    var alsoPull: suspend () -> Unit = {}

    /** Whether a film or episode is playing; set by the app. Nothing is fetched on its own meanwhile. */
    var isPlaying: () -> Boolean = { false }

    private val pacing = SyncPacing()

    /** What was used here without an account, waiting for the account's first profile to be fetched ([GuestCarry]). */
    var guestCarry: GuestCarry.Snapshot? = null

    /** The uptime clock, with what plays now told to [pacing]. */
    private fun upNow(): Long {
        pacing.playing = isPlaying()
        return android.os.SystemClock.elapsedRealtime()
    }

    /** This TV's id on the account. */
    val deviceId: String get() = clientId

    private val prefs = context.getSharedPreferences("morivia_sync", Context.MODE_PRIVATE)
    private val lock = Mutex()

    var syncing by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set

    /** When the active profile was last fetched, or 0. */
    var lastSynced by mutableLongStateOf(0L)
        private set

    private val clientId: String by lazy {
        prefs.getString("client", null) ?: UUID.randomUUID().toString().also { prefs.edit { putString("client", it) } }
    }

    /** Marks and positions the account does not have yet, by profile (395); kept with the rest of what belongs to the account. */
    private val waiting = HashMap<String, SyncWaiting>()
    private var flushing: Job? = null

    private val active: Boolean get() = account.signedIn

    // True while the account's add-ons are being put on this TV, so those changes are not sent back.
    private var applying = false
    private var addonsJob: Job? = null

    /** A change to the add-ons here that the account could not take when it was made (395). */
    private var addonsLeft = false

    init {
        addons.onChanged = { if (!applying) addonsChanged() }
    }

    /** The add-on list changed on this TV: the account follows a moment later. */
    private fun addonsChanged() {
        if (!active) return
        val profile = profiles.activeId ?: return
        addonsJob?.cancel()
        addonsJob = scope.launch {
            delay(ADDONS_AFTER_MS)
            lock.withLock {
                if (profiles.activeId != profile) return@withLock
                try {
                    followAccount()
                    pullProfiles()
                    val owner = addonOwner() ?: return@withLock
                    val n = numberOf(owner) ?: return@withLock
                    syncAddons(n, owner)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failed = true
                    addonsLeft = true
                    android.util.Log.w("MoriviaSync", "Add-on sync failed: ${e.message}")
                }
            }
        }
    }

    fun showProfile() {
        lastSynced = profiles.activeId?.let { prefs.getLong("at_$it", 0) } ?: 0
        failed = false
    }

    /** The account's number for the active profile, or null when the account has none for it yet. */
    private fun number(): Int? = numberOf(profiles.activeId)

    /** What the account keeps for one profile, as Settings > Account shows it (383). */
    data class ProfileCounts(val addons: Int, val plugins: Int, val library: Int, val progress: Int, val watched: Int)

    /**
     * What the account keeps for each profile on this TV, by profile id, from the account server (383); null when
     * it cannot be asked (offline, or a server without the overview). Only counts come back, never what is in them.
     */
    suspend fun overview(): Map<String, ProfileCounts>? {
        if (!active) return null
        return try {
            val o = JSONObject(account.userRpc("get_sync_overview"))
            fun count(map: String, key: String) = o.optJSONObject(map)?.optInt(key, 0) ?: 0
            profiles.profiles.mapNotNull { p ->
                val key = (numberOf(p.id) ?: return@mapNotNull null).toString()
                p.id to ProfileCounts(
                    addons = count("addons", key),
                    // Of a first profile just made here the account may still count what lies there from before (395).
                    plugins = if (newFirst?.profileId == p.id) 0 else count("plugins", key),
                    library = count("library_items", key),
                    progress = count("watch_progress", key),
                    watched = count("watched_items", key),
                )
            }.toMap()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("MoriviaSync", "Account overview not read: ${e.javaClass.simpleName}")
            null
        }
    }

    /**
     * The same while someone looks at it (395): read at once, and again when something changed here or was heard from
     * another device, at most every [OVERVIEW_EVERY_MS]. When it cannot be read, what was read before stands.
     */
    fun overviews(): Flow<Map<String, ProfileCounts>> =
        combine(AccountChanges.count, snapshotFlow { lastSynced to profiles.profiles.map { it.id } }) { changes, here -> changes to here }
            .distinctUntilChanged()
            .conflate()
            .transform {
                overview()?.let { emit(it) }
                delay(OVERVIEW_EVERY_MS)
            }

    /**
     * The profile's number on the account (1 to 6) whose add-ons the profile in use reads, for the add-ons page on
     * morivia.app; null without an account or before the profile has reached it.
     */
    fun addonPageNumber(): Int? = if (active) addonOwner()?.let(::numberOf) else null

    /**
     * Reads only the add-on list of the profile in use from the account, as while the add-ons page on morivia.app is
     * open on a phone (388). Never waits behind a running sync: then that sync brings the list anyway.
     */
    suspend fun refreshAddons() {
        if (!active) return
        val profile = profiles.activeId ?: return
        if (!lock.tryLock()) return
        try {
            if (profiles.activeId != profile) return
            val owner = addonOwner() ?: return
            val n = numberOf(owner) ?: return
            syncAddons(n, owner)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("MoriviaSync", "Add-on list not read: ${e.javaClass.simpleName}")
        } finally {
            lock.unlock()
        }
    }

    fun numberOf(id: String?): Int? {
        if (id == null) return null
        return prefs.getInt("number_$id", 0).takeIf { it > 0 }
    }

    /**
     * What is remembered here belongs to one account on one server. When another one signs in,
     * it is forgotten, so nothing from the last account is taken for this one's.
     */
    private fun followAccount() {
        val user = account.userId ?: return
        val owner = account.server.host + "|" + user
        if (prefs.getString("owner", null) == owner) return
        val client = clientId
        // What a guest set up on this TV goes with them to their account; what another account left here does not.
        val carry = prefs.getString("owner", null) == null
        prefs.edit { clear().putString("client", client).putString("owner", owner).putBoolean("carry", carry) }
        history.leaveAccount(profiles.profiles.map { it.id })
        waiting.clear()
        addonsLeft = false
        listMemory.failed()
        lastSynced = 0
    }

    /** Signed out here: what this TV remembered of the account goes, so a later sign-in starts afresh. */
    fun forgetAccount() {
        synchronized(entryFetch) { entryFetch.forget() }
        val client = clientId
        prefs.edit { clear().putString("client", client) }
        waiting.clear()
        addonsLeft = false
        listMemory.failed()
        lastSynced = 0
    }

    // ---- Fetching ----

    /** When entering a profile fetches everything (385, [EntryFetch]). */
    private val entryFetch = EntryFetch()

    /** The account and profile a full fetch is for. */
    private fun fetchKey(profile: String) = (account.userId ?: "") + "|" + profile

    /**
     * Fetches the account's copy. Without [force] (a profile was entered) it is skipped only when a full fetch of the
     * same profile succeeded less than half a minute ago, and while one runs no second one starts ([EntryFetch]).
     * With [force] (Sync now, a sign-in), at most every half minute ([SyncPacing]).
     */
    fun pull(force: Boolean = false): Boolean {
        if (!active) return false
        val profile = profiles.activeId ?: return false
        showProfile()
        val key = fetchKey(profile)
        if (force) {
            if (!LIVE_SYNC && !pacing.forced(profile, upNow())) return false
            synchronized(entryFetch) { entryFetch.started(key) }
        } else {
            val answer = synchronized(entryFetch) { entryFetch.ask(key, upNow()) }
            if (answer != EntryFetch.Answer.START) return false
            if (!LIVE_SYNC) pacing.entry(profile, upNow())
        }
        addonsPending = true
        pullEverything(profile, key, listMayRest = !force)
        return true
    }

    /** True once this TV has had the account's add-on list (the first profile's, shared by all) at least once. */
    val addonListHere: Boolean
        get() = (addonOwner() ?: profiles.activeId)?.let { prefs.getBoolean("addons_joined_$it", false) } == true

    /** A list of the profile's own begun on this TV is empty and already the account's: entering it waits for nothing (379). */
    fun ownListStarted(profileId: String) {
        prefs.edit { putBoolean("addons_joined_$profileId", true) }
    }

    /** True from a fetch's start until its add-on step is over. */
    var addonsPending = false
        private set

    /**
     * Counts the fetches whose add-on step is over (done, failed or skipped). The loading screen waits for the next
     * one before Home is built, so Home never opens on this TV's list while the account's is still to come.
     */
    var addonRounds by mutableIntStateOf(0)
        private set

    /**
     * Fetches everything for [profile]. [full]: a profile was entered or Sync now was chosen, which also read the whole
     * history ([WHOLE_HISTORY_ON_FULL_FETCH]); the other fetches (back after fifteen minutes, a heard change) read
     * only its changes. [listMayRest]: a profile was entered, usually right after its list was read ([ProfileListMemory]).
     */
    private fun pullEverything(profile: String, key: String, full: Boolean = true, listMayRest: Boolean = false) {
        synchronized(entryFetch) { entryFetch.started(key) }
        scope.launch {
            var ok = false
            try {
                lock.withLock {
                    if (profiles.activeId != profile) {
                        addonsPending = false
                        addonRounds++
                        return@withLock
                    }
                    syncing = true
                    failed = false
                    var addonsOver = false
                    try {
                        // The profile list first: when it cannot be had the whole fetch is tried again, three times,
                        // three seconds apart, unless the profile in use changed or the account is gone (385).
                        val listed = tryWhole(PROFILE_TRIES, PROFILE_RETRY_MS, keepOn = { active && profiles.activeId == profile },
                            failedTry = { attempt, e -> android.util.Log.w("MoriviaSync", "Account sync failed (try $attempt): ${e.message}") }) {
                            followAccount()
                            pullProfiles(mayRest = listMayRest)
                        }
                        if (!listed) {
                            failed = true
                            return@withLock
                        }
                        ok = true
                        // Every other part fails on its own: what this TV has stays, and the parts after it still run.
                        val parts = FetchParts { name, e -> android.util.Log.w("MoriviaSync", "$name not fetched: ${e.message}") }

                        val n = number()
                        if (n != null) {
                            // Add-ons follow the first profile's on the account, or the profile's own when it has them (379).
                            parts.run("Add-ons") { addonOwner()?.let { owner -> numberOf(owner)?.let { syncAddons(it, owner) } } }
                            addonsOver = true
                            addonsPending = false
                            addonRounds++
                            parts.run("Library") {
                                syncLibrary(n, profile)
                                libraryAt = System.currentTimeMillis()
                            }
                            // Its numbers are counted as its lists come (395), so a slow one holds up no other.
                            listsArrived()
                            parts.run("History") { pullHistory(n, profile, full = full) }
                            if (profile == profiles.primaryId) parts.run("Guest use") { carryGuest() }
                            listsArrived()
                            changed()
                        }
                        parts.run("Settings") {
                            alsoPull()
                            if (profiles.activeId == profile) prefs.edit { putBoolean(PLUGINS_COME + profile, true) }
                        }
                        listsArrived()
                        if (profiles.activeId == profile) {
                            lastSynced = System.currentTimeMillis()
                            prefs.edit { putLong("at_$profile", lastSynced) }
                        }
                        failed = parts.failed
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        failed = true
                        android.util.Log.w("MoriviaSync", "Account sync failed: ${e.message}")
                    } finally {
                        if (!addonsOver) { addonsPending = false; addonRounds++ }

                        syncing = false
                    }
                }
            } finally {
                val next = synchronized(entryFetch) { entryFetch.ended(key, ok, upNow()) }
                // One more after it, when it failed or was for another profile than the one entered since.
                if (next != null) {
                    addonsPending = true
                    pullEverything(next.substringAfterLast('|'), next, listMayRest = true)
                }
            }
        }
    }

    /**
     * Once the account's first profile has its library, progress and watched marks here, what was saved without an
     * account and the account lacks is added here and sent up; the account wins every overlap ([GuestCarry]).
     */
    private fun carryGuest() {
        val guest = guestCarry ?: return
        guestCarry = null
        if (!GuestCarry.ON || guest.isEmpty) return
        val plan = GuestCarry.plan(
            guest,
            accountLibrary = history.library.map { "${it.title.type}:${it.title.id}" }.toSet(),
            accountProgress = history.positions().associate { it.videoId to it.updatedAt },
            accountWatched = history.moriviaWatched(),
        )
        history.adoptGuest(plan)
        if (plan.library.isNotEmpty()) libraryOnly()
        plan.progress.forEach { progress(it) }
        // Watched marks go up per title, with its kind and name where the guest had them.
        val titles = (guest.library.map { it.title } + guest.progress.map { it.title }).associateBy { it.id }
        plan.watched.map { GuestCarry.parts(it) }.groupBy { it.first }.forEach { (id, videos) ->
            val title = titles[id]
            val type = title?.type ?: if (videos.any { it.second != null }) "series" else "movie"
            sendWatched(id, type, title?.name.orEmpty(), videos.map { it.second to it.third })
        }
        android.util.Log.i("MoriviaSync", "Brought from use without an account: ${plan.library.size} titles, ${plan.progress.size} positions, ${plan.watched.size} watched")
    }

    /** What a guest saved here that is still on its way to profile [id]: only the account's first profile gets it. */
    private fun guestFor(id: String): GuestCarry.Snapshot? = guestCarry?.takeIf { GuestCarry.ON && !it.isEmpty && id == profiles.primaryId }

    /** How many of a guest's titles are on their way to profile [id]'s Library (395). */
    fun guestTitlesFor(id: String): Int = guestFor(id)?.library?.size ?: 0

    /** Which lists of [id], the profile in use, have come from the account since the sign-in; a guest's things join them first (395). */
    fun listsCome(id: String): ListsCome {
        val joined = guestFor(id) == null
        return ListsCome(
            addons = addonListHere,
            plugins = prefs.getBoolean(PLUGINS_COME + id, false),
            library = joined && history.loadedProfile == id && history.libraryJoinedAccount,
            progress = joined && prefs.contains("progress_$id"),
        )
    }

    /** Told each time lists of the profile in use have come from the account, so its numbers are counted again (395). */
    var listsArrived: () -> Unit = {}

    /**
     * Fetches the account's profiles on their own, so Who's watching has them straight after sign-in. Without an answer it
     * is tried again while the page stays open, four times in all with longer and longer pauses, before it counts as failed;
     * between the tries the account is free for what the viewer does meanwhile, such as a PIN (395).
     */
    suspend fun fetchProfiles() {
        if (!active) return
        val fetched = tryAfter(PROFILE_GAPS_MS) {
            lock.withLock {
                if (!active) return@withLock
                followAccount()
                pullProfiles(mayRest = true)
            }
        }
        if (!fetched) failed = true
    }

    /** Called when the account switched a profile on this TV to add-ons of its own, or back to the shared ones. */
    var ownAddonsChanged: (String) -> Unit = {}

    /** Whose add-on list the profile in use reads and the account keeps: its own, or the first profile's (379). */
    private fun addonOwner(): String? {
        val active = profiles.activeId
        return if (active != null && profiles.ownsAddons(active)) active else profiles.primaryId
    }

    /**
     * The account says which profiles use the first profile's add-ons (an older server says nothing: all do). A choice
     * made on this TV that has not reached the account yet stays as it is here until it has.
     */
    private fun followOwnAddons(rows: List<JSONObject>) {
        for (row in rows) {
            if (!row.has("uses_primary_addons")) return
            val n = row.optInt("profile_index")
            if (n < 2) continue
            val local = profiles.profiles.firstOrNull { numberOf(it.id) == n } ?: continue
            if (prefs.getBoolean(OWN_ADDONS_PENDING + local.id, false)) continue
            val own = !row.optBoolean("uses_primary_addons", true)
            if (own) {
                if (profiles.ownsAddons(local.id)) continue
                profiles.setOwnAddons(local.id, true)
                ownAddonsChanged(local.id)
                continue
            }
            // Shared on the account (385: lists are no longer shared): this TV keeps, or once makes, the profile's own
            // list and tells the account so.
            sharedOnAccount(local.id)
            prefs.edit { putBoolean(OWN_ADDONS_PENDING + local.id, true) }
        }
    }

    /** Called when the account says a profile here uses the first profile's lists (385): it is given its own. */
    var sharedOnAccount: (String) -> Unit = {}

    /**
     * The choice of own add-ons made on this TV (a new profile, or the row in Settings > Add-ons) goes to the account,
     * once the profile has its number there; tried again with every profile sync until it has gone (379).
     */
    private suspend fun sendOwnAddons() {
        for (local in profiles.profiles.toList()) {
            if (!prefs.getBoolean(OWN_ADDONS_PENDING + local.id, false)) continue
            val n = numberOf(local.id)?.takeIf { it in 2..6 } ?: continue
            try {
                OwnWrites.around {
                    account.userRpc("profile_set_own_addons", JSONObject().put("p_profile_id", n).put("p_own", profiles.ownsAddons(local.id)))
                }
                prefs.edit { remove(OWN_ADDONS_PENDING + local.id) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                listMemory.failed()
                android.util.Log.w("MoriviaSync", "Own add-ons not on the account yet: ${e.javaClass.simpleName}")
            }
        }
    }

    /** A profile's own-add-ons choice changed on this TV: the account follows now, or with a later sync. */
    fun setOwnAddons(profileId: String) {
        if (!active) return
        prefs.edit { putBoolean(OWN_ADDONS_PENDING + profileId, true) }
        scope.launch {
            lock.withLock {
                try {
                    followAccount()
                    pullProfiles()
                    if (profiles.activeId == profileId) addonOwner()?.let { owner -> numberOf(owner)?.let { syncAddons(it, owner) } }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failed = true
                }
            }
        }
    }

    /** Called when the account switched a profile on this TV to its own plugins, Collections or media servers, or back (382). */
    var ownDataChanged: (String, OwnData) -> Unit = { _, _ -> }

    /** Called when the account changed a profile's own picture link, or whether it is shown (382). */
    var pictureChanged: (String) -> Unit = {}

    /**
     * The account says, kind by kind, which profiles use the first profile's plugins, Collections and media servers
     * (382; a server before v4 says nothing: all do, as before). A choice made here that has not gone up yet stays.
     */
    private fun followOwnData(rows: List<JSONObject>) {
        for (kind in OwnData.entries) {
            for (row in rows) {
                if (!row.has(kind.accountFlag)) return
                val n = row.optInt("profile_index")
                if (n < 2) continue
                val local = profiles.profiles.firstOrNull { numberOf(it.id) == n } ?: continue
                if (prefs.getBoolean(ownDataPending(kind, local.id), false)) continue
                val own = !row.optBoolean(kind.accountFlag, true)
                if (!own) {
                    // Shared on the account (385): kept, or once made, the profile's own, and the account is told.
                    sharedOnAccount(local.id)
                    prefs.edit { putBoolean(ownDataPending(kind, local.id), true) }
                    continue
                }
                if (profiles.ownsData(local.id, kind)) continue
                profiles.setOwnData(local.id, kind, true)
                ownDataChanged(local.id, kind)
            }
        }
    }

    /** The own-list choices made on this TV go to the account once the profile has its number there (382). */
    private suspend fun sendOwnData() {
        for (local in profiles.profiles.toList()) {
            val waiting = OwnData.entries.filter { prefs.getBoolean(ownDataPending(it, local.id), false) }
            if (waiting.isEmpty()) continue
            val n = numberOf(local.id)?.takeIf { it in 2..6 } ?: continue
            try {
                // A new profile takes all three of its own at once, in one call.
                val all = waiting.size == OwnData.entries.size && OwnData.entries.all { profiles.ownsData(local.id, it) }
                val calls = if (all) listOf("all" to true) else waiting.map { it.key to profiles.ownsData(local.id, it) }
                for ((kind, own) in calls) {
                    OwnWrites.around {
                        account.userRpc("profile_set_own_data", JSONObject().put("p_profile_id", n).put("p_kind", kind).put("p_own", own))
                    }
                }
                prefs.edit { waiting.forEach { remove(ownDataPending(it, local.id)) } }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                listMemory.failed()
                android.util.Log.w("MoriviaSync", "Own lists not on the account yet: ${e.javaClass.simpleName}")
            }
        }
    }

    /** A profile's own-list choice changed on this TV: the account follows now, or with a later sync (382). */
    fun setOwnData(profileId: String, kinds: Collection<OwnData>) {
        if (!active) return
        prefs.edit { kinds.forEach { putBoolean(ownDataPending(it, profileId), true) } }
        scope.launch {
            lock.withLock {
                try {
                    followAccount()
                    pullProfiles()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failed = true
                }
            }
            ownDataSent()
        }
    }

    /** Run after an own-list choice went up: the lists themselves follow (382). */
    var ownDataSent: suspend () -> Unit = {}

    private fun ownDataPending(kind: OwnData, profileId: String) = OWN_DATA_PENDING + kind.key + "_" + profileId

    /**
     * The account's own picture link of each profile, and whether it is shown (382; never logged). A choice made on
     * this TV that has not gone up yet stays as it is here.
     */
    private fun followPictureLinks(rows: List<JSONObject>) {
        for (row in rows) {
            if (!row.has("uses_picture_link")) return
            val n = row.optInt("profile_index")
            val local = profiles.profiles.firstOrNull { numberOf(it.id) == n } ?: continue
            val link = if (row.isNull("picture_url")) null else row.optString("picture_url").takeIf { PictureLink.acceptable(it) }
            val uses = if (prefs.contains(PICTURE_PENDING + local.id)) local.usesPictureLink else row.optBoolean("uses_picture_link") && link != null
            if (local.pictureUrl == link && local.usesPictureLink == uses) continue
            profiles.update(local.copy(pictureUrl = link, usesPictureLink = uses))
            pictureChanged(local.id)
        }
    }

    private suspend fun sendPictureLinks() {
        for (local in profiles.profiles.toList()) {
            if (!prefs.contains(PICTURE_PENDING + local.id)) continue
            val n = numberOf(local.id) ?: continue
            val use = prefs.getBoolean(PICTURE_PENDING + local.id, false)
            try {
                OwnWrites.around { account.userRpc("profile_use_picture_link", JSONObject().put("p_profile_id", n).put("p_use", use)) }
                prefs.edit { remove(PICTURE_PENDING + local.id) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                listMemory.failed()
                // An account without the link any more (removed on the site) answers no_link: the choice is done.
                if (e.message.orEmpty().contains("no_link")) prefs.edit { remove(PICTURE_PENDING + local.id) }
                android.util.Log.w("MoriviaSync", "Picture choice not on the account yet: ${e.javaClass.simpleName}")
            }
        }
    }

    /** The profile shows its own picture, or a built-in one again (382): the account follows now, or later. */
    fun usePictureLink(profileId: String, use: Boolean) {
        if (!active) return
        prefs.edit { putBoolean(PICTURE_PENDING + profileId, use) }
        scope.launch {
            lock.withLock {
                try {
                    sendPictureLinks()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failed = true
                }
            }
        }
    }

    /**
     * A TV with no profile yet takes the account's first one as its primary profile. The others are
     * paired by name, and those the TV does not have are added. With [mayRest] the list read less than ten seconds ago
     * still counts (395); waiting removals and the PIN locks go to and come from the account all the same.
     */
    private suspend fun pullProfiles(mayRest: Boolean = false) {
        retryDeletes()
        if (mayRest && listMemory.recent(account.userId, android.os.SystemClock.elapsedRealtime())) {
            val locked = lockedNumbers()
            // A lock that is gone may mean that the profile is gone: only the list itself tells.
            if (profiles.profiles.none { it.accountPin && numberOf(it.id)?.let { n -> n !in locked } == true }) {
                followLocks(listMemory.numbers, locked)
                return
            }
        }
        listMemory.begin()
        // The account's order too (378); an older server without it still gives the profiles.
        // v3 (379) adds whether each profile uses the first profile's add-ons; v4 (382) the same for plugins,
        // Collections and media servers, and the profile's own picture link.
        val rows = profileRows()
        val locked = lockedNumbers()
        // A profile deleted here whose removal the account has not taken yet is not brought back (380); its number
        // stays taken below (sendProfiles gets every row), so no new profile is given it meanwhile.
        val stillDeleting = pendingDeletes()
        settleNewFirst(rows)
        for (row in PendingDeletes.withoutPending(rows, stillDeleting) { it.optInt("profile_index") }.sortedBy { it.optInt("profile_index") }) {
            val n = row.optInt("profile_index")
            val name = row.optString("name").trim()
            if (n < 1 || name.isEmpty()) continue
            val local = profiles.profiles.firstOrNull { prefs.getInt("number_${it.id}", 0) == n }
                ?: profiles.profiles.firstOrNull { prefs.getInt("number_${it.id}", 0) == 0 && it.name.equals(name, ignoreCase = true) }
                    // A first profile made here meets the account's: what lies there comes here first, and is not written over (395).
                    ?.also { if (it.id == profiles.primaryId) meetsFirst() }
                // Added once only: a profile removed on this TV stays removed.
                ?: if (prefs.getBoolean("added_$n", false) || profiles.profiles.size >= MAX_PROFILES) null
                else profiles.create(name, accountTheme(row) ?: themeFor(row.optString("avatar_color_hex")), avatar = accountAvatar(row).orEmpty())
            if (local != null) prefs.edit { putInt("number_${local.id}", n).putBoolean("added_$n", true) }
        }
        followFirst()
        sendProfiles(rows.associateBy { it.optInt("profile_index") })
        val onAccount = rows.map { it.optInt("profile_index") }.toSet()
        followLocks(onAccount, locked)
        // Read before this TV's own choices go up, so a choice that just went up is not undone by the rows read before it.
        followOwnAddons(rows)
        sendOwnAddons()
        followOwnData(rows)
        sendOwnData()
        followPictureLinks(rows)
        sendPictureLinks()
        followOrder(rows)
        listMemory.applied(account.userId, onAccount, android.os.SystemClock.elapsedRealtime())
        if (newFirst?.taken == true || firstMet) firstMade()
        firstMet = false
    }

    /** The account's profiles as they are now, from the newest function the server has. */
    private suspend fun profileRows(): List<JSONObject> =
        runCatching { JSONArray(account.userRpc("sync_pull_profiles_v4")).objects() }
            .recoverCatching { if (it is CancellationException) throw it else JSONArray(account.userRpc("sync_pull_profiles_v3")).objects() }
            .recoverCatching { if (it is CancellationException) throw it else JSONArray(account.userRpc("sync_pull_profiles_v2")).objects() }
            .getOrElse { if (it is CancellationException) throw it else JSONArray(account.userRpc("sync_pull_profiles")).objects() }

    // ---- The account's first profile, made here (395, [NewFirst]) ----

    /** A first profile made here that the account has not answered for, or whose own copies are not up yet. */
    private var newFirst: NewFirst?
        get() = NewFirst.of(prefs.getString(KEY_NEW_FIRST, null))
        set(value) = prefs.edit(commit = true) { if (value == null) remove(KEY_NEW_FIRST) else putString(KEY_NEW_FIRST, value.text()) }

    /** Told when the account's first profile is settled: a new one's own copies go up in place of what lies there, one met is fetched. */
    var firstMade: () -> Unit = {}

    /** Told when another device turned out to have made the account's first profile: that one is first here too. */
    var firstElsewhere: () -> Unit = {}

    /** The account's first profile is another device's: from here on its copies come here before any go up. */
    private fun meetsFirst() {
        firstMet = true
        firstElsewhere()
    }
    private var firstMet = false

    /** Whether the account holds profile [id], as far as this TV has seen (395). */
    fun onAccount(id: String): Boolean = prefs.contains("sent_$id")

    /** Whether [id] is a first profile just made here whose own copies take the place of the account's rows (395). */
    fun replacesRows(id: String): Boolean = newFirst?.let { it.taken && it.profileId == id } == true

    /** The own copies of the first profile [id] are on the account. */
    fun rowsReplaced(id: String) {
        if (newFirst?.profileId == id) newFirst = null
    }

    /** Reads from the account's profiles whether the first one, made here ([asked]), got there, and it alone. */
    private fun settleNewFirst(rows: List<JSONObject>, asked: NewFirst? = newFirst, wasThere: Boolean = false): NewFirst.Answer? {
        asked ?: return null
        if (profiles.profiles.none { it.id == asked.profileId }) {
            newFirst = null
            return null
        }
        if (asked.taken) return NewFirst.Answer.OURS
        val there = PendingDeletes.withoutPending(rows, pendingDeletes()) { it.optInt("profile_index") }.associate {
            it.optInt("profile_index") to profileState(it.optString("name").trim(), it.optString("theme"), it.optString("avatar"))
        }
        val answer = asked.answer(there, wasThere)
        when (answer) {
            NewFirst.Answer.MISSING -> Unit
            NewFirst.Answer.OURS -> newFirst = asked.copy(taken = true)
            NewFirst.Answer.ALIKE -> newFirst = null
            NewFirst.Answer.NOT_OURS -> {
                newFirst = null
                prefs.edit { remove("number_${asked.profileId}").remove("added_${asked.number}") }
            }
        }
        return answer
    }

    /**
     * The first profile here was made while another device made the account's (395): the lowest number is first, as on
     * every other TV, and the one made here goes on with what it has as lists of its own, last in the row as any new one.
     */
    private fun followFirst() {
        val made = profiles.primaryId ?: return
        if (numberOf(made) != null) return
        val first = profiles.profiles.filter { numberOf(it.id) != null }.minByOrNull { numberOf(it.id) ?: Int.MAX_VALUE } ?: return
        profiles.makePrimary(first.id)
        profiles.arrange(profiles.profiles.map { it.id } - made)
        profiles.startsOwnAddons(made)
        profiles.setOwnAddons(made, true)
        for (kind in OwnData.entries) {
            profiles.startsOwnData(made, kind)
            profiles.setOwnData(made, kind, true)
        }
        for (login in SharedLogin.entries) {
            profiles.startsOwnLogin(made, login)
            profiles.setOwnLogin(made, login, true)
        }
        prefs.edit {
            putBoolean(OWN_ADDONS_PENDING + made, true)
            OwnData.entries.forEach { putBoolean(ownDataPending(it, made), true) }
        }
        meetsFirst()
    }

    /** When the list was last read and applied here ([ProfileListMemory], 395). */
    private val listMemory = ProfileListMemory()

    /** The numbers of the account's profiles that have a PIN. */
    private suspend fun lockedNumbers(): Set<Int> = JSONArray(account.userRpc("sync_pull_profile_locks")).objects()
        .filter { it.optBoolean("pin_enabled") }.map { it.optInt("profile_index") }.toSet().also { locksRead = it }

    /** What [lockedNumbers] last read. */
    private var locksRead: Set<Int> = emptySet()

    /** A lock set on the account locks the profile here, and one taken away there opens it here. */
    private fun followLocks(onAccount: Set<Int>, locked: Set<Int>) {
        for (local in profiles.profiles.toList()) {
            val n = numberOf(local.id) ?: continue
            if (n !in onAccount) continue
            when (AccountLocks.follow(local.accountPin, n in locked, changing = pinsChanging.containsKey(local.id))) {
                true -> profiles.update(local.copy(accountPin = true))
                false -> profiles.update(local.copy(accountPin = false, pinHash = null))
                null -> Unit
            }
        }
    }

    /**
     * The profiles show in the account's order on every TV and on the site (378). The first time an account has no
     * order yet, the order this TV had is sent up once, so a move made before stays.
     */
    private suspend fun followOrder(rows: List<JSONObject>) {
        if (rows.none { it.has("sort_order") }) return
        // A move made here the account has not taken yet goes again, instead of following the account's older order;
        // once it has gone, the account is followed again (391).
        if (prefs.getBoolean(KEY_ORDER_PENDING, false)) {
            try {
                val numbers = profiles.profiles.mapNotNull { numberOf(it.id) }
                if (numbers.isNotEmpty()) sendOrder(numbers)
                prefs.edit { putBoolean(KEY_ORDER_SENT, true).putBoolean(KEY_ORDER_PENDING, false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                listMemory.failed()
                android.util.Log.w("MoriviaSync", "Profile order still not sent; tried again at the next fetch")
            }
            return
        }
        val placed = rows.map { it.optInt("profile_index") to (if (it.isNull("sort_order")) null else it.optInt("sort_order")) }
        if (placed.all { it.second == null }) {
            if (prefs.getBoolean(KEY_ORDER_SENT, false)) return
            val here = profiles.profiles.mapNotNull { numberOf(it.id) }
            if (here.isNotEmpty() && here != here.sorted()) sendOrder(here)
            prefs.edit { putBoolean(KEY_ORDER_SENT, true) }
            return
        }
        prefs.edit { putBoolean(KEY_ORDER_SENT, true) }
        val byNumber = profiles.profiles.associateBy { numberOf(it.id) }
        profiles.arrange(accountOrder(placed).mapNotNull { byNumber[it]?.id })
    }

    private suspend fun sendOrder(numbers: List<Int>) {
        OwnWrites.around { account.userRpc("profiles_set_order", JSONObject().put("p_order", JSONArray(numbers))) }
    }

    /** A profile moved on Who's watching: the account takes the new order at once. */
    fun orderChanged() {
        if (!active) return
        // Kept until the account has the order, so a fetch meanwhile does not put the old one back (391).
        prefs.edit { putBoolean(KEY_ORDER_PENDING, true) }
        scope.launch {
            lock.withLock {
                try {
                    followAccount()
                    val numbers = profiles.profiles.mapNotNull { numberOf(it.id) }
                    if (numbers.isNotEmpty()) sendOrder(numbers)
                    prefs.edit { putBoolean(KEY_ORDER_SENT, true).putBoolean(KEY_ORDER_PENDING, false) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failed = true
                    listMemory.failed()
                    android.util.Log.w("MoriviaSync", "Profile order not sent: ${e.message}")
                }
            }
        }
    }

    /**
     * Asks the account whether [pin] opens the profile. Null when the account could not be asked
     * (offline, or the profile is not on the account): the TV then goes by the last PIN that was right.
     */
    suspend fun checkPin(profile: Profile, pin: String): PinCheck? {
        if (!active) return null
        val n = numberOf(profile.id) ?: return null
        return runCatching {
            // The account counts wrong tries too: five lock the profile's PIN there for three minutes (386). So one PIN
            // typed is one try: it is never sent again by itself when the line is cut (395).
            pinCheck(account.userRpcOnce("profile_pin_check", JSONObject().put("p_profile_id", n).put("p_pin", pin)))
        }.getOrNull()
    }

    /** The row profile_pin_check and profile_pin_change answer with. */
    data class PinCheck(val ok: Boolean, val attemptsLeft: Int, val retryAfterSeconds: Int)

    private fun pinCheck(raw: String): PinCheck {
        val text = raw.trim()
        val row = if (text.startsWith("[")) JSONArray(text).optJSONObject(0) ?: JSONObject() else JSONObject(text)
        return PinCheck(row.optBoolean("ok"), row.optInt("attempts_left"), row.optInt("retry_after_seconds"))
    }

    /** A profile changed on this TV (name or colour): the account follows straight away. */
    fun profilesChanged() {
        if (!active) return
        scope.launch {
            lock.withLock {
                try {
                    followAccount()
                    pullProfiles()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failed = true
                }
            }
        }
    }

    /** A profile removed on this TV goes from the account too, with what the account kept for it. */
    fun profileDeleted(profileId: String) {
        dropWaiting(profileId)
        val n = numberOf(profileId) ?: return
        prefs.edit { remove("number_$profileId").remove("sent_$profileId").remove("seen_$profileId").remove("added_$n") }
        if (!active) return
        if (account.userId == null) return
        // Kept until the account has it gone: a failed call (offline) is tried again on every fetch, and the profile
        // never comes back here meanwhile (380).
        prefs.edit { putString(KEY_DELETING, PendingDeletes.encode(PendingDeletes.added(pendingDeletes(), n))) }
        scope.launch { lock.withLock { sendDelete(n) } }
    }

    private fun pendingDeletes(): Set<Int> = PendingDeletes.decode(prefs.getString(KEY_DELETING, null))

    /** Asks the account to remove profile [n]; true once it is gone there. A failure keeps it for the next fetch. */
    private suspend fun sendDelete(n: Int): Boolean {
        val user = account.userId ?: return false
        val done = try {
            OwnWrites.around { account.userSend("DELETE", "/rest/v1/profiles?user_id=eq.$user&profile_index=eq.$n") }
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failed = true
            listMemory.failed()
            android.util.Log.w("MoriviaSync", "Profile removal not sent yet; tried again at the next fetch")
            false
        }
        prefs.edit { putString(KEY_DELETING, PendingDeletes.encode(PendingDeletes.answered(pendingDeletes(), n, done))) }
        return done
    }

    /** Removals the account has not taken yet go again before the profiles are read (380). */
    private suspend fun retryDeletes() {
        for (n in pendingDeletes()) sendDelete(n)
    }

    /** Profiles whose PIN change made here the account has not answered yet, with how many are under way (381). */
    private val pinsChanging = java.util.concurrent.ConcurrentHashMap<String, Int>()

    /** What became of a PIN change sent to the account (391). */
    enum class PinChange { SAVED, REFUSED, NOT_SENT, NO_ACCOUNT, LOCKED_ELSEWHERE }

    /**
     * Whether the account has a PIN on this profile that this TV has not heard of (395): one set on another TV or on the
     * site meanwhile. The lock is then shown here too. No when the account cannot be asked: the change itself then tells.
     */
    suspend fun lockedElsewhere(profileId: String): Boolean {
        if (!active) return false
        val n = numberOf(profileId) ?: return false
        val locked = try {
            n in lockedNumbers()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
        if (locked) showLock(profileId)
        return locked
    }

    /** The profile is locked on the account: its lock is shown here too. */
    private fun showLock(profileId: String) {
        profiles.profiles.firstOrNull { it.id == profileId }?.let { if (!it.accountPin) profiles.update(it.copy(accountPin = true)) }
    }

    /**
     * A PIN chosen or taken away on this TV goes to the account, so every TV asks for the same one. A profile locked
     * there needs its [current] PIN, which the account checks (378). The lock on this TV changes only once the account
     * has said yes (391): then the profile, read afresh, takes the new PIN. No second try is made by itself, since a
     * change sent twice could count as a wrong PIN on the account; when the answer is lost, the account is asked once
     * whether it took the change (395, [tookPin]).
     */
    suspend fun setPin(profileId: String, pin: String?, current: String? = null): PinChange {
        if (!active) return PinChange.NO_ACCOUNT
        // The account asked the TV to slow down: said at once instead of after a wait nobody sees (395).
        if (AccountCooldown.turnsAway()) return PinChange.NOT_SENT
        // Until the account answers, a read of the profiles leaves this lock as this TV has it (381).
        pinsChanging.merge(profileId, 1, Int::plus)
        try {
            return lock.withLock {
                try {
                    followAccount()
                    pullProfiles()
                    val n = numberOf(profileId) ?: return@withLock PinChange.NOT_SENT
                    val lockedBefore = n in locksRead
                    // Locked on another TV meanwhile (395): sent without the PIN it has, the change would only count as a
                    // wrong try there.
                    if (AccountLocks.lockedMeanwhile(pin, current, lockedBefore)) {
                        showLock(profileId)
                        return@withLock PinChange.LOCKED_ELSEWHERE
                    }
                    val ok = try {
                        pinCheck(
                            account.userRpcOnce(
                                "profile_pin_change",
                                JSONObject().put("p_profile_id", n).put("p_current_pin", current.orEmpty()).put("p_new_pin", pin.orEmpty()),
                            ),
                        ).ok
                    } catch (e: Exception) {
                        if (!AccountLocks.answerLost(e) || !tookPin(n, pin, lockedBefore)) throw e
                        android.util.Log.i("MoriviaSync", "The answer to a PIN change was lost; the account has the change")
                        true
                    }
                    if (!ok) {
                        android.util.Log.w("MoriviaSync", "PIN not changed: the account did not take the current PIN")
                        return@withLock PinChange.REFUSED
                    }
                    // Under the same lock as every fetch, so no read of the profiles falls between the yes and this.
                    profiles.profiles.firstOrNull { it.id == profileId }?.let { profiles.update(it.withPin(pin).copy(accountPin = pin != null)) }
                    PinChange.SAVED
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failed = true
                    listMemory.failed()
                    android.util.Log.w("MoriviaSync", "PIN not sent: ${e.message}")
                    PinChange.NOT_SENT
                }
            }
        } finally {
            pinsChanging.computeIfPresent(profileId) { _, count -> (count - 1).takeIf { it > 0 } }
        }
    }

    /**
     * Whether the account took a PIN change whose answer never came (395). A lock set or taken away shows in the account's
     * lock state; a lock that only got another PIN is asked with the new one, once, since a wrong PIN counts as a try.
     */
    private suspend fun tookPin(n: Int, pin: String?, lockedBefore: Boolean): Boolean =
        if (AccountLocks.asksNewPin(pin, lockedBefore)) {
            pinCheck(account.userRpcOnce("profile_pin_check", JSONObject().put("p_profile_id", n).put("p_pin", pin))).ok
        } else {
            (n in lockedNumbers()) == (pin != null)
        }

    /**
     * The other way: a profile made or renamed on this TV goes to the account, so a new account
     * gets the profile its owner makes here. A name changed on the account comes to the TV, unless
     * the profile was changed here since the two last agreed.
     */
    private suspend fun sendProfiles(onAccount: Map<Int, JSONObject>) {
        val taken = onAccount.keys.toMutableSet()
        profiles.profiles.forEach { taken += prefs.getInt("number_${it.id}", 0) }
        // The first profile first, so it has the lowest number; every other new one a number above it (379), so a
        // new profile never becomes the first one on a TV that reads the account afresh (lowest number = first).
        val primary = profiles.primaryId
        for (local in profiles.profiles.sortedBy { if (it.id == primary) 0 else 1 }) {
            var n = prefs.getInt("number_${local.id}", 0)
            if (n == 0) {
                val firstNumber = if (local.id == primary) null else prefs.getInt("number_$primary", 0).takeIf { it > 0 }
                n = newProfileNumber(taken, firstNumber, MAX_PROFILES) ?: continue
                taken += n
                prefs.edit { putInt("number_${local.id}", n).putBoolean("added_$n", true) }
            }
            val row = onAccount[n]
            // Name, theme and picture: what this TV last sent, and what it last saw on the account.
            val here = profileState(local.name, local.theme.key, local.avatar)
            // A theme that was removed from Morivia reads as Original here, so it is not sent up as a change.
            val sent = prefs.getString("sent_${local.id}", null)?.let(::withoutRetiredTheme)
            val seen = prefs.getString("seen_${local.id}", null)?.let(::withoutRetiredTheme)
            val theirs = row?.optString("name")?.trim().orEmpty()
            val theirTheme = row?.let { accountTheme(it) }
            val theirAvatar = row?.let { accountAvatar(it) }
            val there = profileState(theirs.ifEmpty { local.name }, theirTheme?.key ?: local.theme.key, theirAvatar ?: local.avatar)
            val push: suspend () -> Unit = {
                val body = JSONObject().put("p_profile_id", n).put("p_name", local.name).put("p_avatar_color_hex", accountColor(local.theme))
                    .put("p_theme", local.theme.key).put("p_avatar", local.avatar)
                OwnWrites.around { account.userRpc("sync_push_profile", body) }
                prefs.edit { putString("sent_${local.id}", here).putString("seen_${local.id}", here) }
            }
            // The account's first profile goes up as a new row or not at all, never over one that is there (395).
            val pushFirst: suspend () -> Unit = {
                val asked = NewFirst(local.id, n, taken = false, sent = profileState(local.name.trim(), local.theme.key, local.avatar))
                newFirst = asked
                var wasThere = false
                val body = JSONObject().put("profile_index", n).put("name", local.name.trim()).put("avatar_color_hex", accountColor(local.theme))
                    .put("theme", local.theme.key).put("avatar", local.avatar)
                val answered = try {
                    OwnWrites.around { account.userSend("POST", "/rest/v1/profiles", body.toString(), "return=minimal") }
                    true
                } catch (e: AccountException) {
                    // 409: a profile with this number was there before this TV asked, so what lies there may be its: from here
                    // on nothing is replaced, however much it looks like this one. A server that takes no rows this way gets
                    // it as every other profile.
                    wasThere = e.code == 409
                    if (wasThere) {
                        newFirst = null
                        meetsFirst()
                    }
                    if (wasThere) true else if (e.code in listOf(400, 403, 404, 405, 422)) false else throw e
                }
                if (answered) {
                    val answer = settleNewFirst(profileRows(), asked, wasThere)
                    // Not this TV's: the next try follows the account's list as it is.
                    if (answer != NewFirst.Answer.OURS && answer != NewFirst.Answer.ALIKE) throw AccountException("first_profile_elsewhere")
                    prefs.edit { putString("sent_${local.id}", here).putString("seen_${local.id}", here) }
                } else {
                    newFirst = null
                    push()
                }
            }
            when {
                // It was on the account and is there no longer: removed on the site or on another TV, so it goes
                // from this one too. The account decides which profiles there are, also when none is left.
                row == null && sent != null -> {
                    dropWaiting(local.id)
                    prefs.edit { remove("number_${local.id}").remove("sent_${local.id}").remove("seen_${local.id}").remove("added_$n") }
                    removeProfile(local.id)
                }
                // Not on the account yet.
                row == null -> if (NewFirst.becomes(local.id == primary, onAccount.keys, pendingDeletes())) pushFirst() else push()
                // The two met for the first time: nothing is overwritten on either side.
                sent == null -> prefs.edit { putString("sent_${local.id}", here).putString("seen_${local.id}", there) }
                // Last sent by an older Morivia, before theme and picture went up: this TV's are sent once.
                !sent.startsWith(STATE_V2) -> push()
                // Changed here since it was last sent.
                sent != here -> push()
                // Changed on the account (the site or another TV), and untouched here.
                seen != there -> {
                    profiles.update(local.copy(name = theirs.ifEmpty { local.name }, theme = theirTheme ?: local.theme, avatar = theirAvatar ?: local.avatar))
                    prefs.edit { putString("sent_${local.id}", there).putString("seen_${local.id}", there) }
                }
                // The account has no theme or picture yet (set from the site, or by an older Morivia).
                row.isNull("theme") || row.isNull("avatar") -> push()
            }
        }
    }

    private fun accountColor(theme: MoriviaTheme): String = String.format("#%06X", theme.accent.toArgb() and 0xFFFFFF)

    private fun profileState(name: String, theme: String, avatar: String) = "$STATE_V2$name|$theme|$avatar"

    /** A saved profile state with a removed theme (Bronze, Coral, Lime, Mint, Sky, Teal) as Original. */
    private fun withoutRetiredTheme(state: String): String {
        if (!state.startsWith(STATE_V2)) return state
        val parts = state.removePrefix(STATE_V2).split("|")
        if (parts.size < 3) return state
        val theme = parts[parts.size - 2]
        if (MoriviaTheme.RETIRED_LAUNCHERS.none { it.equals(theme, ignoreCase = true) }) return state
        return profileState(parts.dropLast(2).joinToString("|"), MoriviaTheme.ORIGINAL.key, parts.last())
    }

    /** The profile's theme on the account, or null when it has none or one this Morivia does not know. */
    private fun accountTheme(row: JSONObject): MoriviaTheme? =
        if (!row.has("theme") || row.isNull("theme")) null
        else row.optString("theme").let { key ->
            // A theme Morivia no longer has (Bronze, Coral, Lime, Mint, Sky, Teal) is Original.
            MoriviaTheme.entries.firstOrNull { it.key == key }
                ?: MoriviaTheme.ORIGINAL.takeIf { MoriviaTheme.RETIRED_LAUNCHERS.any { it.equals(key, ignoreCase = true) } }
        }

    /** The profile's picture on the account ("" for the initial), or null when it has none or one this Morivia does not draw. */
    private fun accountAvatar(row: JSONObject): String? =
        if (!row.has("avatar") || row.isNull("avatar")) null else row.optString("avatar").takeIf { AvatarCatalog.acceptable(it) }

    private fun themeFor(hex: String): MoriviaTheme {
        val wanted = runCatching { hex.toColorInt() }.getOrNull() ?: return MoriviaTheme.fromKey(null)
        fun distance(color: Color): Int {
            val c = color.toArgb()
            val r = (c shr 16 and 255) - (wanted shr 16 and 255)
            val g = (c shr 8 and 255) - (wanted shr 8 and 255)
            val b = (c and 255) - (wanted and 255)
            return r * r + g * g + b * b
        }
        return MoriviaTheme.entries.minBy { distance(it.accent) }
    }

    /**
     * Keeps the add-on list the same on this TV and on the account, both ways: an add-on added,
     * taken away, switched off or moved on one side is added, taken away or moved on the other.
     */
    private suspend fun syncAddons(n: Int, profile: String) {
        val user = account.userId ?: return
        // What waited goes with this; a change made meanwhile starts its own round.
        val waited = addonsLeft
        addonsLeft = false
        try {
            syncAddonList(n, profile, user)
        } catch (e: Exception) {
            if (waited) addonsLeft = true
            throw e
        }
    }

    private suspend fun syncAddonList(n: Int, profile: String, user: String) {
        // [profile] is the first profile, whose list every profile shares; the one in use may be another.
        val inUse = profiles.activeId
        val rows = JSONArray(account.userGet("/rest/v1/addons?user_id=eq.$user&profile_id=eq.$n&select=*"))
            .objects()
            .sortedBy { it.optInt("sort_order") }
        fun clean(url: String): String? = runCatching { AddonStore.normalize(url) }.getOrNull()
        // By the address the TV knows an add-on by; the account's own spelling is kept for writing back.
        val remote = LinkedHashMap<String, JSONObject>()
        rows.forEach { row -> clean(row.optString("url"))?.let { if (it !in remote) remote[it] = row } }
        val on = remote.filterValues { it.optBoolean("enabled", true) }.keys.toList()
        val known = prefs.getStringSet("addons_$profile", emptySet()).orEmpty().mapNotNull(::clean).toMutableSet()
        val skip = prefs.getStringSet("addons_skip_$profile", emptySet()).orEmpty().toMutableSet()
        fun here() = addons.addons.map { it.manifestUrl }
        // An account with nothing where this TV knew several: its list was started over, so this TV fills it again.
        if (addonListStartedOver(remote.keys, known)) known.clear()
        var firstJoin = false
        if (!prefs.getBoolean("addons_joined_$profile", false)) {
            firstJoin = true
            // Add-ons another account left on this TV stay on the TV only.
            if (!prefs.getBoolean("carry", true)) skip += here().filter { it !in remote }
            prefs.edit { putBoolean("addons_joined_$profile", true).putStringSet("addons_skip_$profile", skip) }
        }
        applying = true
        // Every change below reaches Home as one, and none at all when the list ends as it was.
        try { addons.batch {
            if (firstJoin) {
                // A guest's two defaults go up only to an account with no add-ons of its own (as a new account
                // ends up with them); an account that has add-ons keeps its own list. From now on they are the account's.
                val drop = guestDefaultsToDrop(remote.keys, addons.guestDefaults)
                addons.addons.filter { it.manifestUrl in drop }.forEach { addons.remove(it) }
                addons.guestDefaults.forEach { addons.forgetGuestDefault(it) }
            }
            val removed = addons.removedByUser
            val plan = planAddons(remote.keys, on, known, here(), removed)
            android.util.Log.i(
                "MoriviaSync",
                "Add-ons: account ${remote.size} (${on.size} on), known ${known.size}, here ${here().size}, " +
                    "removing ${plan.removeHere.size}, fetching ${plan.installHere.size}, deleting ${plan.deleteRemote.size}",
            )
            // Taken away or switched off on the account: goes from this TV too.
            addons.addons.filter { it.manifestUrl in plan.removeHere }.forEach { addons.remove(it) }
            known.retainAll(on.toSet())
            // On the account and not here (new, or lost here without the viewer taking it away): installed here.
            for (url in plan.installHere) {
                runCatching { addons.install(url) }
                    .onFailure { e -> android.util.Log.w("MoriviaSync", "Add-on from the account not installed (${runCatching { java.net.URI(url).host }.getOrNull()}): ${e.javaClass.simpleName}") }
                if (url in here()) known += url
            }
            if (profiles.activeId != inUse) return@batch
            // Taken away here by the viewer, and only that: goes from the account. The row is named by its id
            // where the account gives one, so the address (which can hold a key) stays out of the request line.
            for (url in plan.deleteRemote) {
                val row = remote[url]
                val id = row?.opt("id")?.takeIf { it != JSONObject.NULL }?.toString()
                val filter = if (id != null) "id=eq." + java.net.URLEncoder.encode(id, "UTF-8")
                else "url=eq." + java.net.URLEncoder.encode(row?.optString("url") ?: url, "UTF-8")
                OwnWrites.around { account.userSend("DELETE", "/rest/v1/addons?user_id=eq.$user&profile_id=eq.$n&$filter") }
                known -= url
            }
            // Told, or the account has no such add-on any more.
            addons.forgetRemoved(removed.filter { it in plan.deleteRemote || it !in remote })
            val mine = here().filter { it !in skip && (it !in remote || it in on) }
            val theirs = on.filter { it in mine }
            val last = prefs.getString("addons_order_$profile", null)
            if (last != null && mine.joinToString("\n") == last && theirs.size == mine.size && theirs != mine) {
                // Only the order changed, and it changed on the account.
                addons.arrange(theirs + here().filter { it !in theirs })
            } else if (mine != theirs) {
                // Added or moved here: the account takes this TV's list.
                val body = JSONArray()
                mine.forEachIndexed { i, url ->
                    val addon = addons.addons.first { it.manifestUrl == url }
                    body.put(
                        JSONObject().put("profile_id", n).put("url", remote[url]?.optString("url") ?: url)
                            .put("name", addon.name).put("sort_order", i).put("enabled", true),
                    )
                }
                if (body.length() > 0) {
                    OwnWrites.around { account.userSend("POST", "/rest/v1/addons?on_conflict=user_id,profile_id,url", body.toString(), "resolution=merge-duplicates,return=minimal") }
                }
            }
            val now = here().filter { it !in skip }
            known += now
            prefs.edit { putStringSet("addons_$profile", known).putString("addons_order_$profile", now.joinToString("\n")) }
        } } finally {
            applying = false
        }
    }

    /**
     * Brings watched marks and Continue Watching in step with the account (383): only what changed since
     * the last fetch is read, from the account's change lists. The whole history is read instead when this profile has
     * no place in those lists yet, the fetch is a full one ([WHOLE_HISTORY_ON_FULL_FETCH], 385), the last whole read is more
     * than six hours old, or the change lists cannot be read;
     * the places are taken BEFORE such a read, so a change made during it comes again as a change.
     */
    private suspend fun pullHistory(n: Int, profile: String, full: Boolean = false) {
        // What this TV still has to tell goes first, so the answer already has it (395).
        sendOld(n, profile)
        historyFetched(profile)
        val now = System.currentTimeMillis()
        val haveCursors = prefs.contains(watchedCursorKey(profile)) && prefs.contains(progressCursorKey(profile))
        if (changesOnly(full, WHOLE_HISTORY_ON_FULL_FETCH, haveCursors, now - prefs.getLong(historyFullKey(profile), 0L))) {
            val done = try {
                pullHistoryChanges(n, profile)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("MoriviaSync", "History changes not read, reading it all: ${e.javaClass.simpleName}")
                false
            }
            if (done) return
        }
        // The whole list only holds what is marked now, so what other devices un-marked since is read from the changes (395).
        val watchedSince = prefs.getLong(watchedCursorKey(profile), 0L)
        val unmarked = if (haveCursors) unmarkedSince(n, watchedSince) else emptySet()
        // Not readable now: the place stays, so they are read at the next fetch.
        val watchedPlace = if (unmarked == null) watchedSince else historyCursor("sync_get_watched_items_delta_cursor", n)
        val progressPlace = historyCursor("sync_get_watch_progress_delta_cursor", n)
        if (!pullHistoryFully(n, profile, unmarked.orEmpty())) return
        prefs.edit {
            if (watchedPlace != null && progressPlace != null) {
                putLong(watchedCursorKey(profile), watchedPlace).putLong(progressCursorKey(profile), progressPlace)
                    .putLong(historyFullKey(profile), now)
            } else {
                remove(watchedCursorKey(profile)).remove(progressCursorKey(profile))
            }
        }
    }

    /** The videos other devices marked as not watched after [since]; null when the change list cannot be read now. */
    private suspend fun unmarkedSince(n: Int, since: Long): Set<String>? = try {
        historyChangesOf(historyChanges("sync_pull_watched_items_delta", n, since).orEmpty(), emptyList(), clientId).unmarked
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    /** The newest change on the account in one of the change lists, null when it cannot be read. */
    private suspend fun historyCursor(name: String, n: Int): Long? = try {
        JSONArray("[" + account.userRpc(name, JSONObject().put("p_profile_id", n)).trim() + "]").let {
            if (it.isNull(0)) 0L else it.optLong(0, -1L).takeIf { v -> v >= 0 }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    /** Every change after [since] in one change list, page by page; null when there are more than a whole read is worth. */
    private suspend fun historyChanges(name: String, n: Int, since: Long): List<JSONObject>? {
        val out = ArrayList<JSONObject>()
        var place = since
        for (page in 1..MAX_PAGES) {
            val body = JSONObject().put("p_profile_id", n).put("p_since_event_id", place).put("p_limit", HISTORY_CHANGES_PAGE)
            val rows = JSONArray(account.userRpc(name, body)).objects()
            out += rows
            val next = rows.maxOfOrNull { it.optLong("event_id") } ?: return out
            if (rows.size < HISTORY_CHANGES_PAGE || next <= place) return out
            place = next
        }
        return null
    }

    /** Puts in what changed on the account since the last fetch; false when the whole history must be read instead. */
    private suspend fun pullHistoryChanges(n: Int, profile: String): Boolean {
        val watchedSince = prefs.getLong(watchedCursorKey(profile), 0L)
        val progressSince = prefs.getLong(progressCursorKey(profile), 0L)
        val watchedRows = historyChanges("sync_pull_watched_items_delta", n, watchedSince) ?: return false
        val progressRows = historyChanges("sync_pull_watch_progress_delta", n, progressSince) ?: return false
        val watchedPlace = maxOf(watchedSince, watchedRows.maxOfOrNull { it.optLong("event_id") } ?: 0L)
        val progressPlace = maxOf(progressSince, progressRows.maxOfOrNull { it.optLong("event_id") } ?: 0L)
        android.util.Log.i("MoriviaSync", "History changes from the account: ${watchedRows.size} watched, ${progressRows.size} in progress")
        if (profiles.activeId != profile) return true
        // A video changed here and not sent yet stays as it is here (395).
        val mine = waitingOf(profile)
        val changes = historyChangesOf(watchedRows, progressRows, clientId).let { all ->
            HistoryChanges(
                marked = all.marked.filterKeys { !mine.markWaits(it) },
                unmarked = all.unmarked.filterNotTo(LinkedHashSet(), mine::markWaits),
                progress = all.progress.filterNot { mine.goneSince(it.optString("progress_key"), progressVideo(it), it.optLong("last_watched")) },
                removed = all.removed.filterNotTo(LinkedHashSet(), mine::placeWaits),
            )
        }

        // Videos marked watched and started again since, or watched here only (a tracking service) and in progress now.
        val rewatching = changes.progress.filter {
            val id = progressVideo(it)
            val at = changes.marked[id]
            if (at != null) it.optLong("last_watched") > at else history.isWatched(id)
        }.map(::progressVideo).toSet()
        val wanted = changes.progress.filter {
            val id = progressVideo(it)
            val here = history.entry(id)
            (id in rewatching || (id !in changes.marked && !history.isWatched(id))) && it.optLong("duration") > 0 &&
                (here == null || here.updatedAt < it.optLong("last_watched"))
        }.sortedByDescending { it.optLong("last_watched") }.distinctBy { it.optString("content_id") }.take(MAX_LOOKUPS)
        val progress = coroutineScope { wanted.map { async { entry(it) } }.awaitAll().filterNotNull() }

        if (profiles.activeId != profile) return true
        history.forgetWatchedFromAccount(changes.unmarked)
        history.dropProgress(changes.removed)
        val known = prefs.getStringSet("progress_$profile", emptySet()).orEmpty()
        prefs.edit {
            putStringSet("progress_$profile", known - changes.removed + changes.progress.map(::progressVideo))
                .putLong(watchedCursorKey(profile), watchedPlace).putLong(progressCursorKey(profile), progressPlace)
        }
        history.import(TrackHistory(changes.marked.keys, progress), morivia = true, rewatching = rewatching)
        nextEpisodes(profile, watchedRows.filter { videoId(it) in changes.marked }.mapNotNull(::seriesMark))
        return true
    }

    private fun progressVideo(row: JSONObject): String = row.optString("video_id").ifBlank { videoId(row) }

    /** A watched row of the account as an episode's mark; null for a film or a whole title. */
    private fun seriesMark(row: JSONObject): SeriesMark? {
        val title = row.text("content_id") ?: return null
        return SeriesMark(title, row.text("content_type") ?: "series", row.number("season") ?: return null, row.number("episode") ?: return null, row.optLong("watched_at"))
    }

    // ---- The next episode of what was watched elsewhere (395, [NextFromAccount]) ----

    /** Whether Continue Watching follows Morivia's own marks; with a service as its source that service says what is next. */
    var nextFromMarks: () -> Boolean = { true }

    /** Reads which titles were taken out of Continue Watching on the account's other devices, unless just read. */
    var readRemovals: suspend (String) -> Unit = {}

    /** Returns once no page is fading, so a card never comes in the middle of a fade. */
    var awaitStill: suspend () -> Unit = {}

    private var nextJob: Job? = null

    /**
     * Brings the next episode of each series the account's [marks] say was watched since this TV last showed it. Looked
     * up on its own after the fetch, a few titles at a time, so neither the fetch nor the way into Home waits for it.
     */
    private fun nextEpisodes(profile: String, marks: List<SeriesMark>) {
        if (marks.isEmpty() || !nextFromMarks()) return
        val before = nextJob
        nextJob = scope.launch {
            before?.join()
            if (profiles.activeId != profile) return@launch
            val newest = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { NextFromAccount.newest(marks).take(NextFromAccount.TITLES) }
            if (NextFromAccount.wanted(newest, history::shownAt, nextDone(profile)).isEmpty()) return@launch
            readRemovals(profile)
            if (profiles.activeId != profile || !nextFromMarks()) return@launch
            val wanted = NextFromAccount.wanted(newest, history::shownAt, nextDone(profile))
            val found = ArrayList<Pair<MetaDetail, SeriesMark>>()
            for (batch in wanted.chunked(NextFromAccount.AT_ONCE)) {
                found += coroutineScope {
                    batch.map { mark -> async { runCatching { addons.meta(mark.type, mark.titleId) }.getOrNull()?.let { it to mark } } }.awaitAll().filterNotNull()
                }
                if (profiles.activeId != profile) return@launch
            }
            awaitStill()
            if (profiles.activeId != profile || !active) return@launch
            val added = history.addNextFromAccount(profile, found)
            // One without details (no add-on had it, or no network) is looked up again at a later fetch.
            val done = NextFromAccount.remember(nextDone(profile), found.map { it.second })
            prefs.edit { putString(nextDoneKey(profile), JSONObject(done).toString()) }
            android.util.Log.i("MoriviaSync", "Next episodes from the account: ${wanted.size} series looked up, ${found.size} found, $added new")
            if (added > 0) nextArrived()
        }
    }

    /** Told at every fetch of the history, so what else waits for the account can go too. */
    var historyFetched: (String) -> Unit = {}

    /** Told when next episodes came into Continue Watching; its row on Home follows the list by itself. */
    var nextArrived: () -> Unit = {}

    /** The series already looked up for a mark, with that mark's time. */
    private fun nextDone(profile: String): Map<String, Long> = runCatching {
        val o = JSONObject(prefs.getString(nextDoneKey(profile), null) ?: "{}")
        o.keys().asSequence().associateWith { o.optLong(it) }
    }.getOrDefault(emptyMap())

    private fun nextDoneKey(profile: String) = "next_done_$profile"

    /**
     * Reads the account's whole watch history; false when the profile changed before it was put in. [unmarked]: what other
     * devices marked as not watched since this TV last looked, which the whole history cannot tell.
     */
    private suspend fun pullHistoryFully(n: Int, profile: String, unmarked: Set<String>): Boolean {
        val watched = HashSet<String>()
        // When each video was last marked watched, so a film started again afterwards stays in Continue Watching.
        val watchedAt = HashMap<String, Long>()
        val episodes = ArrayList<SeriesMark>()
        var page = 1
        while (page <= MAX_PAGES) {
            val body = JSONObject().put("p_profile_id", n).put("p_page", page).put("p_page_size", WATCHED_PAGE)
            val rows = JSONArray(account.userRpc("sync_pull_watched_items", body)).objects()
            rows.forEach {
                val id = videoId(it)
                watched += id
                watchedAt[id] = maxOf(watchedAt[id] ?: 0L, it.optLong("watched_at"))
                seriesMark(it)?.let(episodes::add)
            }
            if (rows.isEmpty()) break
            page++
        }

        // A video changed here and not sent yet stays as it is here (395).
        val mine = waitingOf(profile)
        val unmarkedNow = unmarkedElsewhere(unmarked, watched, mine::markWaits)
        watched.removeAll(mine::markWaits)
        episodes.removeAll { mine.markWaits("${it.titleId}:${it.season}:${it.episode}") }
        val rows = JSONArray(account.userRpc("sync_pull_watch_progress", JSONObject().put("p_profile_id", n)))
            .objects()
            .filterNot { mine.goneSince(it.optString("progress_key"), progressVideo(it), it.optLong("last_watched")) }
            .sortedByDescending { it.optLong("last_watched") }
        // Videos watched before and started again: their new position counts.
        val rewatching = rows.filter {
            val id = it.optString("video_id").ifBlank { videoId(it) }
            // Watched on the account before and started again since, or marked watched only by a tracking
            // service such as Trakt while the account says it is being watched now.
            if (id in watched) it.optLong("last_watched") > (watchedAt[id] ?: Long.MAX_VALUE) else history.isWatched(id)
        }.map { it.optString("video_id").ifBlank { videoId(it) } }.toSet()
        // The account keeps only ids and positions, so titles are looked up for the newest ones.
        val wanted = rows.filter {
            val id = it.optString("video_id").ifBlank { videoId(it) }
            val here = history.entry(id)
            (id in rewatching || (id !in watched && !history.isWatched(id))) && it.optLong("duration") > 0 &&
                (here == null || here.updatedAt < it.optLong("last_watched"))
        }.distinctBy { it.optString("content_id") }.take(MAX_LOOKUPS)
        val progress = coroutineScope {
            wanted.map { async { entry(it) } }.awaitAll().filterNotNull()
        }

        if (profiles.activeId != profile) return false
        history.forgetWatchedFromAccount(unmarkedNow)
        // A title taken out of Continue Watching on another TV goes from this one too.
        val onAccount = rows.map { it.optString("video_id").ifBlank { videoId(it) } }.toSet()
        val known = prefs.getStringSet("progress_$profile", emptySet()).orEmpty()
        history.dropProgress(removedElsewhere(history.positions(), known, onAccount, prefs.getLong("at_$profile", 0)).filterNot(mine::placeWaits))
        prefs.edit { putStringSet("progress_$profile", onAccount) }
        history.import(TrackHistory(watched, progress), morivia = true, rewatching = rewatching)
        nextEpisodes(profile, episodes)
        return true
    }

    private suspend fun entry(row: JSONObject): WatchEntry? {
        val titleId = row.optString("content_id").ifBlank { return null }
        val type = row.optString("content_type").ifBlank { "movie" }
        val videoId = row.optString("video_id").ifBlank { videoId(row) }
        val meta = runCatching { addons.meta(type, titleId) }.getOrNull() ?: return null
        val video = meta.videos.firstOrNull { it.id == videoId }
        return WatchEntry(
            videoId = videoId,
            title = meta.toPreview(),
            season = row.number("season"),
            episode = row.number("episode"),
            videoTitle = video?.title,
            released = video?.released,
            positionMs = row.optLong("position"),
            durationMs = row.optLong("duration"),
            updatedAt = row.optLong("last_watched"),
        )
    }

    /**
     * Brings the library in step with the account. The first time, the account's whole library is
     * taken (titles only on this TV are kept and sent up); after that only the account's changes
     * since the last one applied, removals included. Then this TV's own waiting changes are sent.
     */
    private suspend fun syncLibrary(n: Int, profile: String) {
        if (history.loadedProfile != profile) return
        // The cursor is read first, so a change made while the list is read comes again as a change.
        val newest = JSONArray("[" + account.userRpc("sync_get_library_delta_cursor", JSONObject().put("p_profile_id", n)) + "]").optLong(0)
        // The account's change list is shorter than what this TV has read: it was started over.
        if (history.libraryJoinedAccount && newest < history.libraryCursorId) history.leaveAccount(listOf(profile))
        if (!history.libraryJoinedAccount) {
            val remote = accountLibrary(n).mapNotNull(::savedTitle)
            history.joinAccountLibrary(profile, remote, newest)
        }
        var cursor = history.libraryCursorId
        for (page in 1..MAX_PAGES) {
            val body = JSONObject().put("p_profile_id", n).put("p_since_event_id", cursor).put("p_limit", LIBRARY_PAGE)
            val rows = JSONArray(account.userRpc("sync_pull_library_delta", body)).objects()
            val changes = rows.mapNotNull { row ->
                val id = row.optString("content_id").ifBlank { return@mapNotNull null }
                val type = row.optString("content_type").ifBlank { return@mapNotNull null }
                val removed = row.optString("operation").trim().equals("delete", ignoreCase = true)
                LibraryChange(row.optLong("event_id"), id, type, if (removed) null else savedTitle(row))
            }
            android.util.Log.i("MoriviaSync", "Library changes from the account: ${changes.size} after $cursor")
            if (changes.isEmpty() || history.loadedProfile != profile) break
            history.applyAccountChanges(profile, changes)
            val next = changes.maxOf { it.eventId }
            if (next <= cursor) break
            cursor = next
            if (rows.size < LIBRARY_PAGE) break
        }
        sendLibrary(n, profile)
    }

    /** Sends the library changes waiting on this TV; they stay waiting if any part fails. */
    private suspend fun sendLibrary(n: Int, profile: String) {
        val waiting = history.pendingLibrary()
        if (waiting.profileId != profile || (waiting.saved.isEmpty() && waiting.removed.isEmpty())) return
        waiting.saved.chunked(LIBRARY_PAGE).forEach { batch ->
            // Built off the main thread: a big Library sends thousands of rows (389).
            val items = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { JSONArray().also { a -> batch.forEach { a.put(libraryRow(it)) } } }
            OwnWrites.around { account.userRpc("sync_push_library_items", JSONObject().put("p_items", items).put("p_profile_id", n).put("p_origin_client_id", clientId)) }
        }
        waiting.removed.chunked(LIBRARY_PAGE).forEach { batch ->
            val keys = JSONArray()
            batch.forEach { (id, type) -> keys.put(JSONObject().put("content_id", id).put("content_type", type)) }
            OwnWrites.around { account.userRpc("sync_delete_library_items", JSONObject().put("p_keys", keys).put("p_profile_id", n).put("p_origin_client_id", clientId)) }
        }
        history.librarySent(waiting)
        android.util.Log.i("MoriviaSync", "Library sent: ${waiting.saved.size} saved, ${waiting.removed.size} removed")
    }

    /** Runs a library sync on its own: after a change on this TV, or as the viewer moves around. */
    private fun libraryOnly() {
        if (!active) return
        val profile = profiles.activeId ?: return
        scope.launch {
            lock.withLock {
                val n = number() ?: return@withLock
                if (profiles.activeId != profile) return@withLock
                try {
                    followAccount()
                    syncLibrary(n, profile)
                    libraryAt = System.currentTimeMillis()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failed = true
                    android.util.Log.w("MoriviaSync", "Library sync failed: ${e.message}")
                }
            }
        }
    }

    private var libraryAt = 0L
    private var nudge: Job? = null
    private var ticking: Job? = null

    /** A title was saved or taken out here: sent straight away. */
    fun pushLibrary() = libraryOnly()

    /**
     * What is watched and the library, on their own: on another page, back in front and every fifteen minutes
     * ([SyncPacing]). One at a time; a look asked for while one runs is not repeated.
     */
    private fun watchState() {
        if (!active || watching?.isActive == true) return
        val profile = profiles.activeId ?: return
        watching = scope.launch {
            lock.withLock {
                val n = number() ?: return@withLock
                if (profiles.activeId != profile) return@withLock
                try {
                    followAccount()
                    syncLibrary(n, profile)
                    libraryAt = System.currentTimeMillis()
                    pullHistory(n, profile)
                    changed()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    android.util.Log.w("MoriviaSync", "Watch state fetch failed: ${e.message}")
                }
            }
        }
    }

    private var watching: Job? = null

    /** The viewer moved to another page or came back to the app: a quick look, at most every two minutes. */
    fun nudgeLibrary() {
        if (!LIVE_SYNC) {
            val profile = profiles.activeId ?: return
            if (!active || nudge?.isActive == true || !pacing.activity(profile, upNow())) return
            nudge = scope.launch {
                delay(SyncPacing.ACTIVITY_DELAY_MS)
                watchState()
            }
            return
        }
        if (!active || nudge?.isActive == true) return
        if (System.currentTimeMillis() - libraryAt < NUDGE_EVERY_MS) return
        nudge = scope.launch {
            delay(NUDGE_AFTER_MS)
            libraryOnly()
        }
    }

    /**
     * While the app is open: a small look at what the account changed every half minute, so what is
     * edited on the website or another TV shows here within seconds, and the library every 15 minutes
     * even if nobody touches anything. Nothing runs while the app is in the background.
     */
    fun foreground(open: Boolean) {
        ticking?.cancel()
        ticking = null
        pacing.inFront = open
        if (open) again.start() else again.stop()
        if (!open) {
            live.stop()
            return
        }
        if (!LIVE_SYNC) {
            // No open channel; fetched when coming to the front and every fifteen minutes.
            // Since 379 the live channel rides on top of this (it connects only when signed in): it only fetches sooner,
            // and when it is refused or down nothing else changes.
            if (LIVE_CHANNEL) live.start() else live.stop()
            val profile = profiles.activeId
            if (active && profile != null && pacing.panel(profile, upNow())) {
                nudge?.cancel()
                nudge = scope.launch {
                    delay(SyncPacing.ACTIVITY_DELAY_MS)
                    if (profiles.activeId == profile) pullEverything(profile, fetchKey(profile), full = false)
                }
            } else {
                nudgeLibrary()
            }
            ticking = scope.launch {
                while (true) {
                    delay(SyncPacing.PERIODIC_MS)
                    val now = profiles.activeId ?: continue
                    if (active && pacing.periodic(now, upNow())) watchState()
                }
            }
            return
        }
        live.start()
        nudgeLibrary()
        ticking = scope.launch {
            var libraryDue = System.currentTimeMillis() + TICK_EVERY_MS
            while (true) {
                // The live channel says at once; this look is only for when it is down.
                if (!live.listening) lookForChanges() else seen = null
                delay(LOOK_EVERY_MS)
                if (System.currentTimeMillis() >= libraryDue) {
                    libraryDue = System.currentTimeMillis() + TICK_EVERY_MS
                    libraryOnly()
                }
            }
        }
    }

    /** The account server's live channel, which says straight away when the account changed elsewhere. */
    private val live = AccountLive(account, scope, { clientId }) { elsewhere, row -> heard(OwnWrites.hear(elsewhere, row)) }
    private var hearing: Job? = null

    /** The fetch that ends the moment after an own write, when something was heard in it that may be another device's (395). */
    private var afterOwn: Job? = null
    private var afterOwnAt = 0L

    /** When the viewer last pressed a key ([android.os.SystemClock.uptimeMillis]), so heard changes wait for a still moment. */
    var lastInputAt: () -> Long = { 0L }

    /**
     * A change was heard: fetched once the burst of changes is over, while nobody is pressing keys and nothing plays
     * (a change heard during playback waits for its end). This TV's own writes coming back are left alone (379); what
     * may be its own or another device's is fetched once, when this TV has written nothing for a moment (395).
     */
    private fun heard(what: OwnWrites.Hear) {
        when (what) {
            OwnWrites.Hear.OWN -> return
            OwnWrites.Hear.NOW -> putIn()
            OwnWrites.Hear.AFTER -> scope.launch {
                if (afterOwn?.isActive == true) return@launch
                afterOwn = scope.launch {
                    while (true) delay(OwnWrites.left().takeIf { it > 0 } ?: break)
                    // Should such a fetch send something itself, the next one is not on its heels.
                    delay((afterOwnAt + AFTER_OWN_EVERY_MS - android.os.SystemClock.uptimeMillis()).coerceAtLeast(0L))
                    afterOwnAt = android.os.SystemClock.uptimeMillis()
                    putIn()
                }
            }
        }
    }

    private fun putIn() {
        scope.launch {
            hearing?.cancel()
            hearing = scope.launch {
                val heardAt = android.os.SystemClock.uptimeMillis()
                delay(HEARD_AFTER_MS)
                while (!stillNow(isPlaying(), android.os.SystemClock.uptimeMillis() - lastInputAt())) delay(STILL_LOOK_MS)
                if (!active || !pacing.inFront) return@launch
                val profile = profiles.activeId
                if (profile == null) {
                    // No profile chosen yet, so Who's watching is open: its profiles follow the account (395).
                    lock.withLock {
                        if (active && profiles.activeId == null) runCatching { followAccount(); pullProfiles() }.onFailure { if (it is CancellationException) throw it }
                    }
                    return@launch
                }
                // When a heard change is put in, only times: how long it waited and how long ago the last key was.
                val startAt = android.os.SystemClock.uptimeMillis()
                android.util.Log.i("MoriviaSync", "Heard change: putting in after ${startAt - heardAt} ms, last key ${startAt - lastInputAt()} ms ago")
                addonsPending = true
                pullEverything(profile, fetchKey(profile), full = false)
                android.util.Log.i("MoriviaSync", "Heard change: put in, ${android.os.SystemClock.uptimeMillis() - startAt} ms")
            }
        }
    }

    /** What the account last looked like, as a hash of when each part last changed; null until the first look. */
    private var seen: String? = null
    private var seenUser: String? = null

    /**
     * Asks only when each synced part last changed, and fetches everything when any of it did.
     * The first look after the app opens only remembers what it saw.
     */
    private suspend fun lookForChanges() {
        if (!active || syncing) return
        val user = account.userId ?: return
        val n = number()
        val now = runCatching {
            val parts = listOf(
                "/rest/v1/account_data?user_id=eq.$user&select=kind,updated_at&order=kind",
                "/rest/v1/account_keys?user_id=eq.$user&select=profile_index,service,updated_at&order=profile_index,service",
                "/rest/v1/profiles?user_id=eq.$user&select=profile_index,name,avatar_color_hex,theme,avatar,updated_at&order=profile_index",
                "/rest/v1/addons?user_id=eq.$user&select=profile_id,url,enabled,sort_order&order=profile_id,sort_order,url",
                "/rest/v1/tracking_accounts?user_id=eq.$user&select=profile_id,provider,created_at&order=profile_id,provider",
            ) + listOfNotNull(n?.let { "/rest/v1/library?user_id=eq.$user&profile_id=eq.$it&select=content_type,content_id&order=content_type,content_id" })
            val digest = java.security.MessageDigest.getInstance("SHA-256")
            parts.forEach { digest.update(account.userGet(it).toByteArray()) }
            digest.digest().joinToString("") { "%02x".format(it) }
        }.getOrNull() ?: return
        val before = seen.takeIf { seenUser == user }
        seen = now
        seenUser = user
        if (before != null && before != now) {
            android.util.Log.i("MoriviaSync", "The account changed elsewhere: fetching it")
            pull(force = true)
        }
    }

    /** Every title in the account's library. Throws if any part cannot be read. */
    private suspend fun accountLibrary(n: Int): List<JSONObject> {
        val all = LinkedHashMap<String, JSONObject>()
        var offset = 0
        repeat(MAX_PAGES) {
            val body = JSONObject().put("p_profile_id", n).put("p_limit", LIBRARY_PAGE).put("p_offset", offset)
            val rows = JSONArray(account.userRpc("sync_pull_library", body)).objects()
            val before = all.size
            rows.forEach { all[it.optString("content_type") + "/" + it.optString("content_id")] = it }
            if (all.size == before) return all.values.toList()
            offset += rows.size
        }
        // More than can be read in one go: not safe to treat as the whole list.
        throw AccountException("library_too_long", 0)
    }

    private fun savedTitle(row: JSONObject): SavedTitle? {
        val id = row.optString("content_id").ifBlank { return null }
        val genres = row.optJSONArray("genres")
        return SavedTitle(
            MetaPreview(
                id = id,
                type = row.text("content_type") ?: "movie",
                name = row.text("name") ?: row.text("title") ?: return null,
                poster = row.text("poster"),
                posterShape = row.text("poster_shape")?.lowercase() ?: "poster",
                background = row.text("background"),
                logo = row.text("logo"),
                description = row.text("description"),
                releaseInfo = row.text("release_info"),
                imdbRating = row.text("imdb_rating"),
                genres = if (genres == null) emptyList() else List(genres.length()) { genres.optString(it) },
            ),
            row.optLong("added_at"),
        )
    }

    // ---- Sending ----

    /** A position on this TV; sent a little later, so a film in progress is not one request a second. */
    fun progress(entry: WatchEntry) {
        if (!active) return
        val profile = profiles.activeId ?: return
        // An episode that has not been started has no length yet, and the account only keeps positions.
        if (entry.durationMs <= 0) return
        // Written down once per video (395): the TV's own Continue Watching has the newest position, should the app be
        // closed before it is sent.
        if (waitingOf(profile).place(placeOf(entry))) keepWaiting(profile)
        if (flushing?.isActive == true) return
        flushing = scope.launch {
            delay(SEND_AFTER_MS)
            waiting.keys.toList().forEach { sendNew(it, withPlaces = true) }
        }
    }

    /**
     * Before Sign out (395): what still waits its moment to be sent goes now, positions too, and so does what the account
     * could not take before. What was just watched goes first; one part that fails does not stop the others.
     */
    suspend fun sendLast() {
        if (!active) return
        flushing?.cancel()
        waiting.keys.toList().forEach { sendNew(it, withPlaces = true) }
        if (addonsJob?.isActive == true) addonsLeft = true
        addonsJob?.cancel()
        sendLeft(lists = true)
    }

    /** Sends what the account could not take before; [lists]: also what is more than history, which reads the account's lists. */
    private suspend fun sendLeft(lists: Boolean): Boolean {
        val parts = FetchParts { name, e -> android.util.Log.w("MoriviaSync", "$name still not sent: ${e.javaClass.simpleName}") }
        if (lists) lock.withLock {
            if (addonsLeft || profilesWait()) parts.run("Profiles") { followAccount(); pullProfiles() }
            if (addonsLeft) parts.run("Add-ons") { addonOwner()?.let { owner -> numberOf(owner)?.let { syncAddons(it, owner) } } }
            val profile = profiles.activeId
            val n = number()
            if (profile != null && n != null && libraryWaits()) parts.run("Library") { syncLibrary(n, profile) }
        }
        for (profile in profiles.profiles.map { it.id }) {
            val n = numberOf(profile) ?: continue
            if (!waitingOf(profile).all().isEmpty) parts.run("History") { sendOld(n, profile) }
        }
        return !parts.failed
    }

    private fun libraryWaits(): Boolean = number() != null && history.pendingLibrary().let { it.profileId == profiles.activeId && (it.saved.isNotEmpty() || it.removed.isNotEmpty()) }

    // ---- Again by itself ([SendAgain], 395) ----

    /** The other kinds ([SharedSync], own settings, lists and choices, keys, hours): whether any waits, and sending them. */
    var othersWait: () -> Boolean = { false }
    var sendOthers: suspend () -> Unit = {}

    private val again = SendAgain(
        scope,
        waits = { active && leftOver() },
        mayTry = { active && !AccountCooldown.turnsAway() },
        send = {
            // While something plays only what was watched goes; what reads the account's lists waits for the end.
            val playing = isPlaying()
            val sent = sendLeft(lists = !playing)
            if (!playing) {
                sendOthers()
                if (sent && active && !leftOver()) failed = false
            }
            android.util.Log.i("MoriviaSync", if (leftOver()) "Sent again: something still waits" else "Sent again: nothing waits")
        },
    ).also { AccountChanges.callFailed = it::failed }

    /** The TV has a network again (395): what waits goes at once. */
    fun networkBack() = again.networkBack()

    /** Whether anything tried before is still not on the account. A profile the account has no number for is not waited for. */
    private fun leftOver(): Boolean =
        profiles.profiles.any { numberOf(it.id) != null && waitingOf(it.id).leftOver } || addonsLeft || libraryWaits() ||
            profilesWait(numbered = true) || othersWait()

    /** Whether a profile was made, changed, moved or deleted here, or chose something, that the account does not have yet. */
    private fun profilesWait(numbered: Boolean = false): Boolean =
        pendingDeletes().isNotEmpty() || prefs.getBoolean(KEY_ORDER_PENDING, false) ||
            prefs.all.keys.any { it.startsWith(OWN_ADDONS_PENDING) || it.startsWith(OWN_DATA_PENDING) || it.startsWith(PICTURE_PENDING) } ||
            profiles.profiles.any {
                prefs.getString("sent_${it.id}", null)?.let(::withoutRetiredTheme) != profileState(it.name, it.theme.key, it.avatar) &&
                    (!numbered || prefs.contains("number_${it.id}") || roomOnAccount())
            }

    /** Whether the account has a number left for a profile made here ([newProfileNumber]). */
    private fun roomOnAccount(): Boolean {
        val taken = profiles.profiles.mapNotNullTo(HashSet()) { prefs.getInt("number_${it.id}", 0).takeIf { n -> n > 0 } }
        return newProfileNumber(taken, prefs.getInt("number_${profiles.primaryId}", 0).takeIf { it > 0 }, MAX_PROFILES) != null
    }

    private fun placeOf(entry: WatchEntry) = SyncWaiting.Place(
        progressKey(entry.title.id, entry.season, entry.episode), entry.videoId, entry.title.id, entry.title.type, entry.title.name,
        entry.season, entry.episode, entry.positionMs, entry.durationMs, entry.updatedAt,
    )

    // ---- What waits for the account ([SyncWaiting], 395) ----

    private fun waitingOf(profile: String): SyncWaiting =
        waiting.getOrPut(profile) { SyncWaiting.fromJson(prefs.getString(WAITING + profile, null)) }

    private val writing = HashSet<String>()

    /** Writes down what waits for [profile]; many changes made at once are one write. */
    private fun keepWaiting(profile: String) {
        if (!writing.add(profile)) return
        scope.launch {
            kotlinx.coroutines.yield()
            writing.remove(profile)
            val mine = waiting[profile] ?: return@launch
            prefs.edit { if (mine.isEmpty) remove(WAITING + profile) else putString(WAITING + profile, mine.toJson()) }
        }
    }

    private fun dropWaiting(profile: String) {
        waiting.remove(profile)
        prefs.edit { remove(WAITING + profile) }
    }

    /** One batch at a time, so two changes to a video reach the account in the order they were made. */
    private val sending = Mutex()

    /** Sends what was just changed here. What cannot be sent waits for the next fetch ([sendOld]). */
    private suspend fun sendNew(profile: String, withPlaces: Boolean = false) = sending.withLock {
        val mine = waiting[profile] ?: return@withLock
        val batch = mine.fresh(withPlaces)
        val n = numberOf(profile)
        // A profile the account does not have yet: its things wait until it does.
        if (n == null || !prefs.contains("sent_$profile")) mine.tried(batch) else sendBatch(n, profile, mine, batch, keepPlaces = true)
    }

    /**
     * Before a fetch: sends what could not be sent when it was made. The account does not compare the times of marks and
     * removals, so its own changes since this TV last looked are read first, and a later one made elsewhere stands.
     */
    private suspend fun sendOld(n: Int, profile: String) = sending.withLock {
        val mine = waitingOf(profile)
        val had = mine.forgetSent()
        if (mine.isEmpty) {
            if (had) keepWaiting(profile)
            return@withLock
        }
        if (!active || !prefs.contains("sent_$profile")) return@withLock
        if (history.loadedProfile == profile) mine.refresh { place -> history.entry(place.videoId)?.takeIf { it.durationMs > 0 }?.let(::placeOf) }
        try {
            val waits = mine.all()
            if (waits.marks.isNotEmpty()) {
                mine.yieldMarks(theirChanges("sync_pull_watched_items_delta", "watched_item_changes", n, prefs.getLong(watchedCursorKey(profile), 0L), "watched_at", ::videoId) { mine.markWaits(it) })
            }
            if (waits.places.isNotEmpty() || waits.gone.isNotEmpty()) {
                mine.yieldPlaces(theirChanges("sync_pull_watch_progress_delta", "watch_progress_changes", n, prefs.getLong(progressCursorKey(profile), 0L), "last_watched", { it.optString("progress_key") }) { true })
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("MoriviaSync", "What waits here is not sent now: ${e.javaClass.simpleName}")
            return@withLock
        }
        sendBatch(n, profile, mine, mine.all(), keepPlaces = false)
        keepWaiting(profile)
    }

    /**
     * The newest change other devices made to each video since [since], for those [wanted]. A mark or position that is there
     * has its own time; for one taken away the account's list of changes ([table]) says when.
     */
    private suspend fun theirChanges(
        function: String, table: String, n: Int, since: Long, time: String, key: (JSONObject) -> String, wanted: (String) -> Boolean,
    ): Map<String, SyncWaiting.Theirs> {
        val last = LinkedHashMap<String, JSONObject>()
        historyChanges(function, n, since).orEmpty().sortedBy { it.optLong("event_id") }
            .filter { it.optString("origin_client_id") != clientId && wanted(key(it)) }.forEach { last[key(it)] = it }
        fun taken(row: JSONObject) = row.optString("operation").trim().equals("delete", ignoreCase = true)
        val times = HashMap<Long, Long>()
        for (ids in last.values.filter(::taken).map { it.optLong("event_id") }.chunked(TIMES_PART)) {
            JSONArray(account.userGet("/rest/v1/$table?event_id=in.(${ids.joinToString(",")})&select=event_id,changed_at")).objects().forEach {
                SyncWaiting.changedAt(it.optString("changed_at"))?.let { at -> times[it.optLong("event_id")] = at }
            }
        }
        return last.mapNotNull { (k, row) ->
            k to SyncWaiting.Theirs(taken(row), if (taken(row)) times[row.optLong("event_id")] ?: return@mapNotNull null else row.optLong(time))
        }.toMap()
    }

    private suspend fun sendBatch(n: Int, profile: String, mine: SyncWaiting, batch: SyncWaiting.Batch, keepPlaces: Boolean) {
        if (batch.isEmpty) return
        // Signed out, or another account, while it was on its way: nothing more goes.
        val goOn = { active && waiting[profile] === mine }
        val (on, off) = batch.marks.partition { it.watched }
        fun markRow(mark: SyncWaiting.Mark): JSONObject {
            val row = JSONObject().put("content_id", mark.titleId).put("season", mark.season ?: JSONObject.NULL).put("episode", mark.episode ?: JSONObject.NULL)
            if (mark.watched) row.put("content_type", mark.type).put("title", mark.name).put("watched_at", mark.at)
            return row
        }
        sendRows("sync_push_watched_items", n, "p_items", on, ::markRow, goOn) { mine.over(it) }
        sendRows("sync_delete_watched_items", n, "p_keys", off, ::markRow, goOn) { mine.over(it) }
        sendRows("sync_delete_watch_progress", n, "p_keys", batch.gone, { it.key }, goOn) { mine.over(it) }
        sendRows("sync_push_watch_progress", n, "p_entries", batch.places, { place ->
            val row = JSONObject().put("content_id", place.titleId).put("content_type", place.type).put("name", place.name)
                .put("video_id", place.videoId).put("position", place.positionMs).put("duration", place.durationMs)
                .put("last_watched", place.at).put("progress_key", place.key)
            place.season?.let { row.put("season", it) }
            place.episode?.let { row.put("episode", it) }
            row
        }, goOn) { mine.over(it, keep = keepPlaces) }
        mine.tried(batch)
        // Positions alone, while playing, change nothing that was written down.
        if (batch.marks.isNotEmpty() || batch.gone.isNotEmpty()) keepWaiting(profile)
    }

    /**
     * Sends [rows] in parts. [over] is told of each the account has taken, or will never take; the others stay. A part
     * refused for what is in it is sent in halves, so one bad row takes no other with it.
     */
    private suspend fun <T> sendRows(function: String, n: Int, field: String, rows: List<T>, json: (T) -> Any, goOn: () -> Boolean, over: (T) -> Unit) {
        for (part in rows.chunked(SEND_PART)) {
            if (!goOn()) return
            try {
                account.userRpc(function, JSONObject().put(field, JSONArray(part.map(json))).put("p_profile_id", n).put("p_origin_client_id", clientId))
                AccountChanges.happened()
                part.forEach(over)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed = true
                val code = (e as? AccountException)?.code ?: 0
                when {
                    SyncWaiting.mayStillBeTaken(code) -> return
                    part.size > 1 && SyncWaiting.badContent(code) ->
                        part.chunked((part.size + 1) / 2).forEach { sendRows(function, n, field, it, json, goOn, over) }
                    else -> {
                        android.util.Log.w("MoriviaSync", "Never taken by the account ($code): ${part.size} rows")
                        part.forEach(over)
                    }
                }
            }
        }
    }

    /** Videos marked watched or not watched. [videos] holds season and episode, both null for a film. */
    fun watched(titleId: String, type: String, name: String, videos: List<Pair<Int?, Int?>>, value: Boolean) {
        if (!active || videos.isEmpty()) return
        val profile = profiles.activeId ?: return
        val now = System.currentTimeMillis()
        val mine = waitingOf(profile)
        videos.forEach { (season, episode) -> mine.mark(SyncWaiting.Mark(titleId, type, name, season, episode, value, now)) }
        // Either way the half-watched position goes.
        mine.takeAway(videos.map { (season, episode) -> progressKey(titleId, season, episode) }, now)
        keepWaiting(profile)
        scope.launch { sendNew(profile) }
    }

    /** Watched marks sent up without touching any position (the account's own positions win). */
    private fun sendWatched(titleId: String, type: String, name: String, videos: List<Pair<Int?, Int?>>) {
        if (!active || videos.isEmpty()) return
        val profile = profiles.activeId ?: return
        val now = System.currentTimeMillis()
        val mine = waitingOf(profile)
        videos.forEach { (season, episode) -> mine.mark(SyncWaiting.Mark(titleId, type, name, season, episode, true, now)) }
        keepWaiting(profile)
        scope.launch { sendNew(profile) }
    }

    /** Removes positions from the account, so no TV offers to resume them. */
    fun forget(keys: List<String>) {
        if (!active || keys.isEmpty()) return
        val profile = profiles.activeId ?: return
        waitingOf(profile).takeAway(keys, System.currentTimeMillis())
        keepWaiting(profile)
        scope.launch { sendNew(profile) }
    }

    // The fields the account keeps for a library title.
    private fun libraryRow(saved: SavedTitle): JSONObject {
        val title = saved.title
        val row = JSONObject()
            .put("content_id", title.id)
            .put("content_type", title.type)
            .put("name", title.name)
            .put("poster_shape", title.posterShape.uppercase())
            .put("genres", JSONArray(title.genres))
            .put("added_at", saved.addedAt.takeIf { it > 0 } ?: System.currentTimeMillis())
        row.put("poster", title.poster ?: JSONObject.NULL)
        row.put("background", title.background ?: JSONObject.NULL)
        row.put("description", title.description ?: JSONObject.NULL)
        row.put("release_info", title.releaseInfo ?: JSONObject.NULL)
        row.put("imdb_rating", title.imdbRating?.toDoubleOrNull() ?: JSONObject.NULL)
        row.put("addon_base_url", JSONObject.NULL)
        return row
    }


    private fun watchedCursorKey(profile: String) = "watched_cursor_$profile"
    private fun progressCursorKey(profile: String) = "progress_cursor_$profile"
    private fun historyFullKey(profile: String) = "history_full_at_$profile"

    private fun videoId(row: JSONObject): String {
        val season = row.number("season")
        val episode = row.number("episode")
        val id = row.optString("content_id")
        return if (season != null && episode != null) "$id:$season:$episode" else id
    }

    private fun JSONObject.number(name: String): Int? = if (isNull(name)) null else optInt(name)

    private fun JSONObject.text(name: String): String? = if (isNull(name)) null else optString(name).ifBlank { null }

    private fun JSONArray.objects(): List<JSONObject> = (0 until length()).mapNotNull { optJSONObject(it) }

    companion object {
        /** Marks a profile state that holds theme and picture too (build 72 on). */
        private const val STATE_V2 = "v2|"
        /**
         * The positions here that another TV has removed: the account had them at the last fetch
         * ([known]) and has them no longer ([onAccount]), and nothing was watched here since then
         * ([lastFetch]). A position the account never had is one still waiting to be sent, and stays.
         */
        /** What the account's change lists say, newest change per video, this TV's own changes left out (383). */
        class HistoryChanges(
            val marked: Map<String, Long>,
            val unmarked: Set<String>,
            val progress: List<JSONObject>,
            val removed: Set<String>,
        )

        fun historyChangesOf(watchedRows: List<JSONObject>, progressRows: List<JSONObject>, ownClient: String): HistoryChanges {
            fun video(row: JSONObject): String {
                val id = row.optString("content_id")
                val season = if (row.isNull("season")) null else row.optInt("season")
                val episode = if (row.isNull("episode")) null else row.optInt("episode")
                return if (season != null && episode != null) "$id:$season:$episode" else id
            }
            fun removal(row: JSONObject) = row.optString("operation").trim().equals("delete", ignoreCase = true)
            fun others(rows: List<JSONObject>) =
                rows.filter { it.optString("origin_client_id") != ownClient && it.optString("content_id").isNotBlank() }
                    .sortedBy { it.optLong("event_id") }
            val marked = LinkedHashMap<String, Long>()
            val unmarked = LinkedHashSet<String>()
            for (row in others(watchedRows)) {
                val id = video(row)
                if (removal(row)) { marked.remove(id); unmarked += id } else { unmarked.remove(id); marked[id] = row.optLong("watched_at") }
            }
            val latest = LinkedHashMap<String, JSONObject>()
            for (row in others(progressRows)) latest[row.optString("video_id").ifBlank { video(row) }] = row
            return HistoryChanges(
                marked = marked,
                unmarked = unmarked,
                progress = latest.values.filterNot(::removal),
                removed = latest.filterValues(::removal).keys,
            )
        }

        /** Which of the videos [unmarked] on other devices lose their mark here: not one marked again since, nor one changed here. */
        fun unmarkedElsewhere(unmarked: Set<String>, onAccount: Set<String>, changedHere: (String) -> Boolean): Set<String> =
            unmarked.filterNotTo(HashSet()) { it in onAccount || changedHere(it) }

        fun removedElsewhere(here: Collection<WatchEntry>, known: Set<String>, onAccount: Set<String>, lastFetch: Long): List<String> =
            here.filter { it.videoId in known && it.videoId !in onAccount && it.updatedAt <= lastFetch }.map { it.videoId }

        fun progressKey(titleId: String, season: Int?, episode: Int?): String =
            if (season != null && episode != null) "${titleId}_s${season}e$episode" else titleId

        /**
         * Whether the account server's live channel tells this TV at once when the account changes elsewhere. Off: the
         * account is fetched at times ([SyncPacing]), so a change made elsewhere shows here within
         * about fifteen minutes, or when the app comes back to the front or is opened again.
         */
        const val LIVE_SYNC = false
        /**
         * The live channel on top of the paced sync (379): a change made elsewhere is put in within seconds while the
         * app is in front, and when the channel is refused or down the paced sync carries on alone.
         */
        const val LIVE_CHANNEL = true
        /** Tries at fetching the account's profiles, and the time between them (three, three seconds apart). */
        const val PROFILE_TRIES = 3
        /** The account had no profile order and this TV sent its own once (378). */
        const val KEY_ORDER_SENT = "order_sent"
        /** An order moved here that the account has not taken yet (391). */
        const val KEY_ORDER_PENDING = "order_pending"
        /** Profile numbers deleted on this TV that the account has not removed yet (380). */
        const val KEY_DELETING = "deleting"
        /** A first profile made on this TV, until its own copies are on the account ([NewFirst], 395). */
        private const val KEY_NEW_FIRST = "new_first"
        /** A profile's own-add-ons choice made on this TV that the account does not have yet (379). */
        const val OWN_ADDONS_PENDING = "own_addons_pending_"
        /** A profile's own-list choice (plugins, Collections, media servers) not on the account yet (382). */
        const val OWN_DATA_PENDING = "own_data_pending_"
        /** Whether a profile shows its own picture, chosen here and not on the account yet (382). */
        const val PICTURE_PENDING = "picture_pending_"
        const val PROFILE_RETRY_MS = 3_000L
        val PROFILE_GAPS_MS = listOf(2_000L, 4_000L, 6_000L)
        private const val NUDGE_EVERY_MS = 2 * 60_000L
        private const val NUDGE_AFTER_MS = 2_500L
        private const val TICK_EVERY_MS = 15 * 60_000L
        private const val LOOK_EVERY_MS = 30_000L
        private const val HEARD_AFTER_MS = 1_000L
        private const val STILL_LOOK_MS = 1_000L
        /** Fetches after own writes are at least this far apart (395). */
        private const val AFTER_OWN_EVERY_MS = 15_000L
        /** The numbers in Settings > Account are read again at most this often while they are seen (395). */
        private const val OVERVIEW_EVERY_MS = 4_000L
        /** How long no key may have been pressed before a heard change is put in. */
        const val STILL_AFTER_MS = 1_500L

        /** Whether a heard change can be put in now: nothing plays and no key was pressed for [STILL_AFTER_MS]. */
        fun stillNow(playing: Boolean, sinceKeyMs: Long): Boolean = !playing && sinceKeyMs >= STILL_AFTER_MS
        private const val SEND_AFTER_MS = 20_000L
        /** What waits for the account, by profile (395). */
        private const val WAITING = "waiting_"
        /** Set once a profile's settings, plugins among them, were fetched (395). */
        private const val PLUGINS_COME = "plugins_come_"
        /** Marks or positions sent in one call at most. */
        private const val SEND_PART = 500
        /** Changes whose time is asked for in one call at most. */
        private const val TIMES_PART = 100
        private const val ADDONS_AFTER_MS = 3_000L
        private const val LIBRARY_PAGE = 500
        private const val WATCHED_PAGE = 900
        private const val MAX_PAGES = 20
        private const val MAX_LOOKUPS = 30
        /** The whole watch history is read again at least this often; in between only the changes (383). */
        private const val FULL_HISTORY_EVERY_MS = 6L * 60 * 60 * 1000

        /**
         * Entering a profile and Sync now read the whole watched and progress lists (the places in the change lists
         * first, then everything), as the reference does; the looks in between read only the changes (385).
         * False: they read only the changes too, the whole lists at most every six hours (383).
         */
        const val WHOLE_HISTORY_ON_FULL_FETCH = true

        /** Whether a fetch of the history reads only the changes since the last one ([full]: entry or Sync now). */
        internal fun changesOnly(full: Boolean, wholeOnFull: Boolean, haveCursors: Boolean, sinceWholeMs: Long): Boolean =
            haveCursors && !(full && wholeOnFull) && sinceWholeMs < FULL_HISTORY_EVERY_MS
        private const val HISTORY_CHANGES_PAGE = 900
    }
}

/** What one add-on sync does: the account wins, and only add-ons the viewer took away here are deleted there. */
internal data class AddonPlan(val removeHere: List<String>, val installHere: List<String>, val deleteRemote: List<String>)

/**
 * [remote] is every add-on on the account, [on] those switched on, [known] what this TV has seen on the account,
 * [here] what this TV has now and [removedByUser] what the viewer took away on this TV.
 */
/**
 * Which default add-ons given to a guest by an earlier test build ([defaultsHere]) leave this TV when it first joins an
 * account whose list is [remote]: every one the account does not have itself. Nothing goes up to an account because it
 * was a default.
 */
internal fun guestDefaultsToDrop(remote: Collection<String>, defaultsHere: Collection<String>): List<String> =
    defaultsHere.filter { it !in remote }

/** Whether the account's add-on list was started over: nothing there where this TV knew several. */
internal fun addonListStartedOver(remote: Collection<String>, known: Set<String>): Boolean = remote.isEmpty() && known.size >= 2

internal fun planAddons(
    remote: Collection<String>,
    on: Collection<String>,
    known: Set<String>,
    here: Collection<String>,
    removedByUser: Set<String>,
): AddonPlan {
    val removeHere = here.filter { (it in known && it !in remote) || (it in remote && it !in on) }
    val installHere = on.filter { it !in here && it !in removedByUser }
    val deleteRemote = remote.filter { it !in here && it in removedByUser }
    return AddonPlan(removeHere, installHere, deleteRemote)
}

/**
 * The number a new profile gets on the account (379): the lowest free one above the first profile's, so the first
 * profile always has the lowest number and every TV agrees on it. The first profile itself ([firstNumber] null)
 * takes the lowest free one. Null when there is no such number: the profile then stays on this TV only.
 */
internal fun newProfileNumber(taken: Set<Int>, firstNumber: Int?, max: Int): Int? =
    ((firstNumber ?: 0) + 1..max).firstOrNull { it !in taken }

/** Who is first after the first profile goes: the one with the lowest number on the account, else the first here. */
internal fun heirOf(remaining: List<String>, numberOf: (String) -> Int?): String? =
    remaining.minByOrNull { numberOf(it) ?: Int.MAX_VALUE }
