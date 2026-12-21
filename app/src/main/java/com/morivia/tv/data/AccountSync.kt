package com.morivia.tv.data

import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf

import androidx.core.content.edit

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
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

    /** Positions waiting to be sent, per profile number and video. */
    private val positions = LinkedHashMap<String, Pair<Int, JSONObject>>()
    private var flushing: Job? = null

    private val active: Boolean get() = account.signedIn

    // True while the account's add-ons are being put on this TV, so those changes are not sent back.
    private var applying = false
    private var addonsJob: Job? = null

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
                    val n = numberOf(profiles.primaryId) ?: return@withLock
                    syncAddons(n, profiles.primaryId ?: profile)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failed = true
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
        positions.clear()
        lastSynced = 0
    }

    /** Signed out here: what this TV remembered of the account goes, so a later sign-in starts afresh. */
    fun forgetAccount() {
        val client = clientId
        prefs.edit { clear().putString("client", client) }
        positions.clear()
        lastSynced = 0
    }

    // ---- Fetching ----

    /** Fetches the account's copy. Without [force], not more often than every few minutes. */
    fun pull(force: Boolean = false): Boolean {
        if (!active) return false
        val profile = profiles.activeId ?: return false
        showProfile()
        if (!force && System.currentTimeMillis() - lastSynced < PULL_EVERY_MS) return false
        if (!LIVE_SYNC && !(if (force) pacing.forced(profile, upNow()) else pacing.entry(profile, upNow()))) return false
        addonsPending = true
        pullEverything(profile)
        return true
    }

    /** True once this TV has had the account's add-on list (the first profile's, shared by all) at least once. */
    val addonListHere: Boolean
        get() = (profiles.primaryId ?: profiles.activeId)?.let { prefs.getBoolean("addons_joined_$it", false) } == true

    /** True from a fetch's start until its add-on step is over. */
    var addonsPending = false
        private set

    /**
     * Counts the fetches whose add-on step is over (done, failed or skipped). The loading screen waits for the next
     * one before Home is built, so Home never opens on this TV's list while the account's is still to come.
     */
    var addonRounds by mutableIntStateOf(0)
        private set

    private fun pullEverything(profile: String) {
        scope.launch {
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
                    followAccount()
                    pullProfiles()
                    val n = number()
                    if (n != null) {
                        // Add-ons are shared by every profile here, so they follow the primary profile's on the account.
                        numberOf(profiles.primaryId)?.let { first -> syncAddons(first, profiles.primaryId ?: profile) }
                        addonsOver = true
                        addonsPending = false
                        addonRounds++
                        syncLibrary(n, profile)
                        libraryAt = System.currentTimeMillis()
                        pullHistory(n, profile)
                        if (profile == profiles.primaryId) carryGuest()
                        changed()
                    }
                    alsoPull()
                    if (profiles.activeId == profile) {
                        lastSynced = System.currentTimeMillis()
                        prefs.edit { putLong("at_$profile", lastSynced) }
                    }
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

    /** Fetches the account's profiles on their own, so Who's watching has them straight after sign-in. */
    suspend fun fetchProfiles() {
        if (!active) return
        lock.withLock {
            // As Nuvio TV's start-up fetch: three tries, a few seconds apart, before it counts as failed.
            val fetched = tryTimes(PROFILE_TRIES, PROFILE_RETRY_MS) {
                followAccount()
                pullProfiles()
            }
            if (!fetched) failed = true
        }
    }

    /**
     * A TV with no profile yet takes the account's first one as its primary profile. The others are
     * paired by name, and those the TV does not have are added.
     */
    private suspend fun pullProfiles() {
        val rows = JSONArray(account.userRpc("sync_pull_profiles")).objects()
        val locked = JSONArray(account.userRpc("sync_pull_profile_locks")).objects()
            .filter { it.optBoolean("pin_enabled") }.map { it.optInt("profile_index") }.toSet()
        for (row in rows.sortedBy { it.optInt("profile_index") }) {
            val n = row.optInt("profile_index")
            val name = row.optString("name").trim()
            if (n < 1 || name.isEmpty()) continue
            val local = profiles.profiles.firstOrNull { prefs.getInt("number_${it.id}", 0) == n }
                ?: profiles.profiles.firstOrNull { prefs.getInt("number_${it.id}", 0) == 0 && it.name.equals(name, ignoreCase = true) }
                // Added once only: a profile removed on this TV stays removed.
                ?: if (prefs.getBoolean("added_$n", false) || profiles.profiles.size >= MAX_PROFILES) null
                else profiles.create(name, accountTheme(row) ?: themeFor(row.optString("avatar_color_hex")), avatar = accountAvatar(row).orEmpty())
            if (local != null) prefs.edit { putInt("number_${local.id}", n).putBoolean("added_$n", true) }
        }
        sendProfiles(rows.associateBy { it.optInt("profile_index") })
        // A lock set on the account locks the profile here, and one taken away there opens it here.
        val onAccount = rows.map { it.optInt("profile_index") }.toSet()
        for (local in profiles.profiles.toList()) {
            val n = numberOf(local.id) ?: continue
            if (n !in onAccount) continue
            if (n in locked && !local.accountPin) profiles.update(local.copy(accountPin = true))
            else if (n !in locked && local.accountPin) profiles.update(local.copy(accountPin = false, pinHash = null))
        }
    }

    /**
     * Asks the account whether [pin] opens the profile. Null when the account could not be asked
     * (offline, or the profile is not on the account): the TV then goes by the last PIN that was right.
     */
    suspend fun checkPin(profile: Profile, pin: String): Boolean? {
        if (!active) return null
        val n = numberOf(profile.id) ?: return null
        return runCatching {
            account.userRpc("verify_profile_pin", JSONObject().put("p_profile_id", n).put("p_pin", pin)).trim() == "true"
        }.getOrNull()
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
        val n = numberOf(profileId) ?: return
        prefs.edit { remove("number_$profileId").remove("sent_$profileId").remove("seen_$profileId").remove("added_$n") }
        if (!active) return
        val user = account.userId ?: return
        scope.launch {
            runCatching { account.userSend("DELETE", "/rest/v1/profiles?user_id=eq.$user&profile_index=eq.$n") }
                .onFailure { failed = true }
        }
    }

    /** A PIN chosen or taken away on this TV goes to the account, so every TV asks for the same one. */
    fun setPin(profileId: String, pin: String?) {
        if (!active) return
        scope.launch {
            lock.withLock {
                try {
                    followAccount()
                    pullProfiles()
                    val n = numberOf(profileId) ?: return@withLock
                    account.userRpc("set_profile_pin", JSONObject().put("p_profile_id", n).put("p_pin", pin ?: ""))
                    profiles.profiles.firstOrNull { it.id == profileId }?.let { profiles.update(it.copy(accountPin = pin != null)) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failed = true
                    android.util.Log.w("MoriviaSync", "PIN not sent: ${e.message}")
                }
            }
        }
    }

    /**
     * The other way: a profile made or renamed on this TV goes to the account, so a new account
     * gets the profile its owner makes here. A name changed on the account comes to the TV, unless
     * the profile was changed here since the two last agreed.
     */
    private suspend fun sendProfiles(onAccount: Map<Int, JSONObject>) {
        val taken = onAccount.keys.toMutableSet()
        profiles.profiles.forEach { taken += prefs.getInt("number_${it.id}", 0) }
        for (local in profiles.profiles.toList()) {
            var n = prefs.getInt("number_${local.id}", 0)
            if (n == 0) {
                n = (1..MAX_PROFILES).firstOrNull { it !in taken } ?: continue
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
                account.userRpc("sync_push_profile", body)
                prefs.edit { putString("sent_${local.id}", here).putString("seen_${local.id}", here) }
            }
            when {
                // It was on the account and is there no longer: removed on the site or on another TV, so it goes
                // from this one too. The account decides which profiles there are, also when none is left.
                row == null && sent != null -> {
                    prefs.edit { remove("number_${local.id}").remove("sent_${local.id}").remove("seen_${local.id}").remove("added_$n") }
                    removeProfile(local.id)
                }
                // Not on the account yet.
                row == null -> push()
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
        if (!row.has("avatar") || row.isNull("avatar")) null else row.optString("avatar").takeIf { it.isEmpty() || it in com.morivia.tv.design.MORIVIA_AVATARS }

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
        if (remote.isEmpty() && known.size >= 2) known.clear()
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
                // A guest's two defaults go up only to an account with no add-ons of its own (as a new Nuvio account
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
                account.userSend("DELETE", "/rest/v1/addons?user_id=eq.$user&profile_id=eq.$n&$filter")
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
                    account.userSend("POST", "/rest/v1/addons?on_conflict=user_id,profile_id,url", body.toString(), "resolution=merge-duplicates,return=minimal")
                }
            }
            val now = here().filter { it !in skip }
            known += now
            prefs.edit { putStringSet("addons_$profile", known).putString("addons_order_$profile", now.joinToString("\n")) }
        } } finally {
            applying = false
        }
    }

    private suspend fun pullHistory(n: Int, profile: String) {

        val watched = HashSet<String>()
        // When each video was last marked watched, so a film started again afterwards stays in Continue Watching.
        val watchedAt = HashMap<String, Long>()
        var page = 1
        while (page <= MAX_PAGES) {
            val body = JSONObject().put("p_profile_id", n).put("p_page", page).put("p_page_size", WATCHED_PAGE)
            val rows = JSONArray(account.userRpc("sync_pull_watched_items", body)).objects()
            rows.forEach {
                val id = videoId(it)
                watched += id
                watchedAt[id] = maxOf(watchedAt[id] ?: 0L, it.optLong("watched_at"))
            }
            if (rows.isEmpty()) break
            page++
        }

        val rows = JSONArray(account.userRpc("sync_pull_watch_progress", JSONObject().put("p_profile_id", n)))
            .objects()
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

        if (profiles.activeId != profile) return
        // A title taken out of Continue Watching on another TV goes from this one too.
        val onAccount = rows.map { it.optString("video_id").ifBlank { videoId(it) } }.toSet()
        val known = prefs.getStringSet("progress_$profile", emptySet()).orEmpty()
        history.dropProgress(removedElsewhere(history.positions(), known, onAccount, prefs.getLong("at_$profile", 0)))
        prefs.edit { putStringSet("progress_$profile", onAccount) }
        history.import(TrackHistory(watched, progress), morivia = true, rewatching = rewatching)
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
            val items = JSONArray()
            batch.forEach { items.put(libraryRow(it)) }
            account.userRpc("sync_push_library_items", JSONObject().put("p_items", items).put("p_profile_id", n).put("p_origin_client_id", clientId))
        }
        waiting.removed.chunked(LIBRARY_PAGE).forEach { batch ->
            val keys = JSONArray()
            batch.forEach { (id, type) -> keys.put(JSONObject().put("content_id", id).put("content_type", type)) }
            account.userRpc("sync_delete_library_items", JSONObject().put("p_keys", keys).put("p_profile_id", n).put("p_origin_client_id", clientId))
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
        if (!open) {
            live.stop()
            return
        }
        if (!LIVE_SYNC) {
            // As Nuvio TV: no open channel; fetched when coming to the front and every fifteen minutes.
            live.stop()
            val profile = profiles.activeId
            if (active && profile != null && pacing.panel(profile, upNow())) {
                nudge?.cancel()
                nudge = scope.launch {
                    delay(SyncPacing.ACTIVITY_DELAY_MS)
                    if (profiles.activeId == profile) pullEverything(profile)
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
    private val live = AccountLive(account, scope) { heard() }
    private var hearing: Job? = null

    /** A change was heard: fetched once the burst of changes is over. */
    private fun heard() {
        hearing?.cancel()
        hearing = scope.launch {
            delay(HEARD_AFTER_MS)
            pull(force = true)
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
        val n = number() ?: return
        val row = JSONObject()
            .put("content_id", entry.title.id)
            .put("content_type", entry.title.type)
            .put("name", entry.title.name)
            .put("video_id", entry.videoId)
            .put("position", entry.positionMs)
            .put("duration", entry.durationMs)
            .put("last_watched", entry.updatedAt)
            .put("progress_key", progressKey(entry.title.id, entry.season, entry.episode))
        entry.season?.let { row.put("season", it) }
        entry.episode?.let { row.put("episode", it) }
        // An episode that has not been started has no length yet, and the account only keeps positions.
        if (entry.durationMs <= 0) return
        positions["$n|${entry.videoId}"] = n to row
        if (flushing?.isActive == true) return
        flushing = scope.launch {
            delay(SEND_AFTER_MS)
            flush()
        }
    }

    private suspend fun flush() {
        val waiting = positions.toList()
        positions.clear()
        waiting.groupBy { it.second.first }.forEach { (n, entries) ->
            if (!send("sync_push_watch_progress", n, "p_entries", JSONArray(entries.map { it.second.second }))) {
                // Kept for the next try, unless a newer position for the same video came in meanwhile.
                entries.forEach { (key, value) -> positions.putIfAbsent(key, value) }
            }
        }
    }

    /** Videos marked watched or not watched. [videos] holds season and episode, both null for a film. */
    fun watched(titleId: String, type: String, name: String, videos: List<Pair<Int?, Int?>>, value: Boolean) {
        if (!active || videos.isEmpty()) return
        val n = number() ?: return
        val now = System.currentTimeMillis()
        val rows = JSONArray()
        videos.forEach { (season, episode) ->
            val row = JSONObject()
                .put("content_id", titleId)
                .put("season", season ?: JSONObject.NULL)
                .put("episode", episode ?: JSONObject.NULL)
            if (value) row.put("content_type", type).put("title", name).put("watched_at", now)
            rows.put(row)
        }
        val keys = videos.map { (season, episode) -> progressKey(titleId, season, episode) }
        scope.launch {
            if (value) send("sync_push_watched_items", n, "p_items", rows) else send("sync_delete_watched_items", n, "p_keys", rows)
        }
        // Either way the half-watched position goes.
        forget(keys)
    }

    /** Watched marks sent up without touching any position (the account's own positions win). */
    private fun sendWatched(titleId: String, type: String, name: String, videos: List<Pair<Int?, Int?>>) {
        if (!active || videos.isEmpty()) return
        val n = number() ?: return
        val now = System.currentTimeMillis()
        val rows = JSONArray()
        videos.forEach { (season, episode) ->
            rows.put(
                JSONObject().put("content_id", titleId).put("season", season ?: JSONObject.NULL).put("episode", episode ?: JSONObject.NULL)
                    .put("content_type", type).put("title", name).put("watched_at", now),
            )
        }
        scope.launch { send("sync_push_watched_items", n, "p_items", rows) }
    }

    /** Removes positions from the account, so no TV offers to resume them. */
    fun forget(keys: List<String>) {
        if (!active || keys.isEmpty()) return
        val n = number() ?: return
        keys.forEach { key -> positions.entries.removeAll { it.value.first == n && it.value.second.optString("progress_key") == key } }
        scope.launch { send("sync_delete_watch_progress", n, "p_keys", JSONArray(keys)) }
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

    private suspend fun send(function: String, n: Int, field: String, rows: JSONArray): Boolean {
        val body = JSONObject().put(field, rows).put("p_profile_id", n).put("p_origin_client_id", clientId)
        return runCatching { account.userRpc(function, body) }.onFailure { if (it is CancellationException) throw it; failed = true }.isSuccess
    }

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
        fun removedElsewhere(here: Collection<WatchEntry>, known: Set<String>, onAccount: Set<String>, lastFetch: Long): List<String> =
            here.filter { it.videoId in known && it.videoId !in onAccount && it.updatedAt <= lastFetch }.map { it.videoId }

        fun progressKey(titleId: String, season: Int?, episode: Int?): String =
            if (season != null && episode != null) "${titleId}_s${season}e$episode" else titleId

        /**
         * Whether the account server's live channel tells this TV at once when the account changes elsewhere. Off: the
         * account is fetched at times, as Nuvio TV does ([SyncPacing]), so a change made elsewhere shows here within
         * about fifteen minutes, or when the app comes back to the front or is opened again.
         */
        const val LIVE_SYNC = false
        /** Tries at fetching the account's profiles, and the time between them (Nuvio TV: three, three seconds). */
        const val PROFILE_TRIES = 3
        const val PROFILE_RETRY_MS = 3_000L
        private const val PULL_EVERY_MS = 5 * 60_000L
        private const val NUDGE_EVERY_MS = 2 * 60_000L
        private const val NUDGE_AFTER_MS = 2_500L
        private const val TICK_EVERY_MS = 15 * 60_000L
        private const val LOOK_EVERY_MS = 30_000L
        private const val HEARD_AFTER_MS = 300L
        private const val SEND_AFTER_MS = 20_000L
        private const val ADDONS_AFTER_MS = 3_000L
        private const val LIBRARY_PAGE = 500
        private const val WATCHED_PAGE = 900
        private const val MAX_PAGES = 20
        private const val MAX_LOOKUPS = 30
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
