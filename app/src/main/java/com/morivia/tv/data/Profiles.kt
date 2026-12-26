package com.morivia.tv.data

import android.content.Context
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import com.morivia.tv.design.MoriviaTheme
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.UUID

data class Profile(
    val id: String,
    val name: String,
    val theme: MoriviaTheme,
    /** SHA-256 of the profile id and its 4-digit PIN, or null when the profile is not locked. */
    val pinHash: String? = null,
    /** The name of a drawn picture, or empty for the initial. */
    val avatar: String = "",
    /** The lock is the account's: the PIN is checked there, and [pinHash] only keeps the last PIN that was right, for when the TV is offline. */
    val accountPin: Boolean = false,
    /** A picture of the profile's own, its https link, set on morivia.app (382); null when it has none. */
    val pictureUrl: String? = null,
    /** Whether [pictureUrl] is the picture shown instead of [avatar] (382). */
    val usesPictureLink: Boolean = false,
) {
    /** The own picture shown for this profile, or null: then the drawing or the initial (382). */
    val shownLink: String? get() = pictureUrl?.takeIf { usesPictureLink && PictureLink.acceptable(it) }

    val initial: String get() = initialOf(name)
    val locked: Boolean get() = pinHash != null || accountPin

    fun pinMatches(pin: String): Boolean = pinHash != null && pinHash == hashPin(id, pin)

    fun withPin(pin: String?): Profile = copy(pinHash = pin?.let { hashPin(id, it) }, accountPin = accountPin && pin != null)

    companion object {
        /** The letter of a profile called [name]: the first whole sign of it (395), or a question mark. */
        fun initialOf(name: String): String = VisibleSigns.first(name).uppercase().ifEmpty { "?" }

        fun hashPin(id: String, pin: String): String =
            MessageDigest.getInstance("SHA-256")
                .digest("morivia-pin:$id:$pin".toByteArray())
                .joinToString("") { "%02x".format(it) }
    }
}

/**
 * The profiles on this device. There is one set for the TV used without an account and one for each
 * account that has signed in here, so an account never shows the guest's profiles or the other way round.
 */
class ProfileStore(private val context: Context) {
    private var prefs = context.getSharedPreferences(GUEST_SPACE, Context.MODE_PRIVATE)

    /** Shows the profiles of [userId]'s account, or with null those made without an account. */
    fun use(userId: String?) {
        prefs = context.getSharedPreferences(if (userId == null) GUEST_SPACE else GUEST_SPACE + "_" + userId, Context.MODE_PRIVATE)
        load()
    }

    /** Every profile made without an account, for clearing them and what they kept. */
    fun guestIds(): List<String> {
        val raw = context.getSharedPreferences(GUEST_SPACE, Context.MODE_PRIVATE).getString(KEY_LIST, null) ?: return emptyList()
        val array = runCatching { JSONArray(raw) }.getOrDefault(JSONArray())
        return (0 until array.length()).mapNotNull { array.optJSONObject(it)?.optString("id")?.takeIf { id -> id.isNotBlank() } }
    }

    /** Empties the profiles in use here (the account's, at sign-out) with their PINs. */
    fun clearAll() {
        profiles.clear()
        activeId = null
        prefs.edit { clear() }
    }

    fun clearGuests() {
        context.getSharedPreferences(GUEST_SPACE, Context.MODE_PRIVATE).edit { clear() }
    }

    val profiles = mutableStateListOf<Profile>()
    var activeId by mutableStateOf<String?>(null)
        private set

    val active: Profile? get() = profiles.firstOrNull { it.id == activeId }

    // The id kept as the primary profile, so moving profiles around does not change which one it is.
    private var primaryKey by mutableStateOf<String?>(null)

    /** The primary profile, the first one made: it can never be removed, and every profile uses its settings. */
    val primaryId: String? get() = primaryKey?.takeIf { key -> profiles.any { it.id == key } } ?: profiles.firstOrNull()?.id

    /** Makes [id] the first profile (379: the heir with the lowest number on the account, as on every TV). */
    fun makePrimary(id: String) {
        if (profiles.none { it.id == id } || id == primaryKey) return
        primaryKey = id
        prefs.edit { putString(KEY_PRIMARY, id) }
    }

    private fun keepPrimary() {
        val id = primaryId
        if (id != primaryKey) {
            primaryKey = id
            prefs.edit { putString(KEY_PRIMARY, id) }
        }
    }

    /** Moves a profile one place left (-1) or right (1) on Who's watching. Returns false at an end. */
    fun move(id: String, delta: Int): Boolean {
        val from = profiles.indexOfFirst { it.id == id }
        val to = from + delta
        if (from < 0 || to !in profiles.indices) return false
        keepPrimary()
        profiles.add(to, profiles.removeAt(from))
        save()
        return true
    }

    /** Puts the profiles in the order of [ids]; profiles not in it keep their order after those that are (378). */
    fun arrange(ids: List<String>) {
        val wanted = profileOrder(profiles.map { it.id }, ids)
        if (wanted == profiles.map { it.id }) return
        keepPrimary()
        val byId = profiles.associateBy { it.id }
        profiles.clear()
        profiles.addAll(wanted.mapNotNull { byId[it] })
        save()
    }

    /**
     * Whether a profile uses its own login for an integration instead of the first profile's.
     * The first profile's logins are the shared ones, so for it this is always false.
     */
    fun ownsLogin(id: String, login: SharedLogin): Boolean =
        loginChanges >= 0 && id != primaryId && prefs.getBoolean("own_${login.key}_$id", false)

    /** Whether [id] had chosen a login of its own, read even after it became the first profile. */
    fun ownedBefore(id: String, login: SharedLogin): Boolean = prefs.getBoolean("own_${login.key}_$id", false)

    // Read by [ownsLogin], so the screens showing it follow a change.
    private var loginChanges by mutableIntStateOf(0)

    fun setOwnLogin(id: String, login: SharedLogin, own: Boolean) {
        if (id == primaryId) return
        prefs.edit { putBoolean("own_${login.key}_$id", own) }
        loginChanges++
    }

    /**
     * Whether a profile uses add-ons of its own instead of the first profile's (379). The first profile's list is the
     * shared one, so for it this is always false.
     */
    fun ownsAddons(id: String): Boolean = addonChanges >= 0 && id != primaryId && prefs.getBoolean("own_addons_$id", false)

    /** Whether [id] had add-ons of its own, read even after it became the first profile. */
    fun ownedAddonsBefore(id: String): Boolean = prefs.getBoolean("own_addons_$id", false)

    // Read by [ownsAddons], so the screens showing it follow a change.
    private var addonChanges by mutableIntStateOf(0)

    fun setOwnAddons(id: String, own: Boolean) {
        if (id == primaryId || prefs.getBoolean("own_addons_$id", false) == own) return
        prefs.edit { putBoolean("own_addons_$id", own) }
        addonChanges++
    }

    /**
     * Whether a profile keeps its own plugins, Collections or media servers instead of the first profile's (382). As
     * with add-ons, the first profile's are the shared ones, so for it this is always false; a profile that never chose
     * uses the first profile's, as every profile did before 382.
     */
    fun ownsData(id: String, kind: OwnData): Boolean = dataChanges >= 0 && id != primaryId && prefs.getBoolean(kind.prefKey(id), false)

    /** Whether [id] kept its own [kind], read even after it became the first profile. */
    fun ownedDataBefore(id: String, kind: OwnData): Boolean = prefs.getBoolean(kind.prefKey(id), false)

    // Read by [ownsData], so the screens showing it follow a change.
    private var dataChanges by mutableIntStateOf(0)

    fun setOwnData(id: String, kind: OwnData, own: Boolean) {
        if (id == primaryId || prefs.getBoolean(kind.prefKey(id), false) == own) return
        prefs.edit { putBoolean(kind.prefKey(id), own) }
        dataChanges++
    }

    /** True the first time a profile takes its own [kind]: it then starts empty, nothing copied. */
    fun startsOwnData(id: String, kind: OwnData): Boolean {
        val key = "own_started_${kind.key}_$id"
        if (prefs.getBoolean(key, false)) return false
        prefs.edit { putBoolean(key, true) }
        return true
    }

    /** True the first time a profile takes add-ons of its own: its list then starts empty. */
    fun startsOwnAddons(id: String): Boolean {
        val key = "own_started_addons_$id"
        if (prefs.getBoolean(key, false)) return false
        prefs.edit { putBoolean(key, true) }
        return true
    }

    /** True the first time a profile takes a login of its own for [login]: it then starts empty. */
    fun startsOwnLogin(id: String, login: SharedLogin): Boolean {
        val key = "own_started_${login.key}_$id"
        if (prefs.getBoolean(key, false)) return false
        prefs.edit { putBoolean(key, true) }
        return true
    }

    /** Whether the profile used last is no longer here: removed on this TV or another device (395). */
    val lastUsedGone: Boolean get() = usedLastIsGone(prefs.getString(KEY_LAST_ID, null), profiles.map { it.id })

    /** Theme of the profile used last: the loading screen shows it on every cold start. */
    val lastTheme: MoriviaTheme
        get() = MoriviaTheme.fromKey(prefs.getString(KEY_LAST_THEME, null))

    fun load() {
        profiles.clear()
        val raw = prefs.getString(KEY_LIST, null) ?: "[]"
        val array = runCatching { JSONArray(raw) }.getOrDefault(JSONArray())
        for (i in 0 until array.length()) {
            val o = array.optJSONObject(i) ?: continue
            profiles += Profile(
                id = o.optString("id"),
                name = o.optString("name"),
                theme = MoriviaTheme.fromKey(o.optString("theme")),
                pinHash = o.optString("pin").takeIf { it.isNotBlank() },
                avatar = o.optString("avatar"),
                accountPin = o.optBoolean("apin"),
                pictureUrl = o.optString("purl").takeIf { it.isNotBlank() },
                usesPictureLink = o.optBoolean("plink"),
            )
        }
        activeId = prefs.getString(KEY_LAST_ID, null)?.takeIf { id -> profiles.any { it.id == id } }
        primaryKey = prefs.getString(KEY_PRIMARY, null)
        // The loading screen comes in Original too when the profile used last is gone (395): set here, before its first
        // frame, so its colour never changes while it shows.
        if (lastUsedGone) rememberTheme(MoriviaTheme.ORIGINAL)
    }

    fun create(name: String, theme: MoriviaTheme, pin: String? = null, avatar: String = ""): Profile {
        val profile = Profile(UUID.randomUUID().toString(), name.trim(), theme, avatar = avatar).withPin(pin)
        profiles += profile
        save()
        keepPrimary()
        return profile
    }

    fun update(profile: Profile) {
        val index = profiles.indexOfFirst { it.id == profile.id }
        if (index >= 0) profiles[index] = profile.copy(name = profile.name.trim())
        save()
        if (profile.id == activeId) rememberTheme(profile.theme)
    }

    fun delete(id: String) {
        profiles.removeAll { it.id == id }
        if (activeId == id) activeId = null
        save()
    }

    fun select(profile: Profile) {
        activeId = profile.id
        prefs.edit { putString(KEY_LAST_ID, profile.id) }
        rememberTheme(profile.theme)
    }

    /** The theme the loading screen and the start of the app show until a profile is chosen. */
    fun rememberTheme(theme: MoriviaTheme) {
        prefs.edit { putString(KEY_LAST_THEME, theme.key) }
    }

    private fun save() {
        val array = JSONArray()
        profiles.forEach { p ->
            array.put(
                JSONObject().put("id", p.id).put("name", p.name).put("theme", p.theme.key)
                    .put("pin", p.pinHash ?: "")
                    .put("avatar", p.avatar)
                    .put("apin", p.accountPin)
                    .put("purl", p.pictureUrl ?: "")
                    .put("plink", p.usesPictureLink),
            )
        }
        prefs.edit { putString(KEY_LIST, array.toString()) }
    }

    private companion object {
        const val GUEST_SPACE = "morivia_profiles"
        const val KEY_PRIMARY = "primary"
        const val KEY_LIST = "profiles"
        const val KEY_LAST_ID = "last_profile_id"
        const val KEY_LAST_THEME = "last_theme"
    }
}

/** The integrations a profile may sign in to on its own; otherwise it uses the first profile's login. */
enum class SharedLogin(val key: String) { DEBRID("debrid"), TMDB("tmdb"), SKIP_TIMES("skip"), MDBLIST_KEY("mdblist_key") }

/** Whether the profile used last, [lastUsed], is missing among those [here]; never when none was used yet. */
internal fun usedLastIsGone(lastUsed: String?, here: List<String>): Boolean = lastUsed != null && lastUsed !in here

/**
 * Whether Who's watching opens when the profile in use is removed elsewhere: from the app's pages ([inside]) and from
 * that profile's own loading screen, which would wait for it for ever; never from the loading screen the app starts with
 * ([starting]), which goes on by itself (395).
 */
internal fun removedLeadsToPicker(loading: Boolean, starting: Boolean, inside: Boolean): Boolean = inside || (loading && !starting)

/** How this TV is used: not chosen yet, without an account, or signed in to a Morivia account. */
/** [current] in the order of [wanted]: those in [wanted] first, in its order, then the rest in their own order. */
fun profileOrder(current: List<String>, wanted: List<String>): List<String> {
    val first = wanted.filter { it in current }.distinct()
    return first + current.filter { it !in first }
}

/**
 * The account's profiles in the order they show (378): by their place (sort_order), those without one last, then by
 * their number. Each pair is (profile number, place or null).
 */
fun accountOrder(rows: List<Pair<Int, Int?>>): List<Int> =
    rows.sortedWith(compareBy<Pair<Int, Int?>>({ it.second == null }, { it.second ?: 0 }, { it.first })).map { it.first }

enum class SessionMode { SIGNED_OUT, GUEST, ACCOUNT }

/** Remembers [SessionMode] between starts. */
class SessionStore(context: Context) {
    private val prefs = context.getSharedPreferences("morivia_session", Context.MODE_PRIVATE)

    var mode by mutableStateOf(SessionMode.SIGNED_OUT)
        private set

    /** The start menu has been left once, by signing in or going on without an account: it is not shown at start again. */
    var seenStart by mutableStateOf(false)
        private set

    fun load() {
        mode = runCatching { SessionMode.valueOf(prefs.getString("mode", null) ?: "") }
            .getOrDefault(SessionMode.SIGNED_OUT)
        // A TV that was already signed in or used without an account has been past the menu.
        seenStart = prefs.getBoolean(KEY_SEEN, mode != SessionMode.SIGNED_OUT)
    }

    fun markSeen() {
        if (seenStart) return
        seenStart = true
        prefs.edit { putBoolean(KEY_SEEN, true) }
    }

    /** Signed out of an account: the start menu shows at every start again until a way in is chosen. */
    fun forgetSeen() {
        seenStart = false
        prefs.edit { putBoolean(KEY_SEEN, false) }
    }

    fun set(newMode: SessionMode) {
        mode = newMode
        prefs.edit { putString("mode", newMode.name) }
    }

    private companion object {
        const val KEY_SEEN = "seen_start"
    }
}

/** Where the app starts: the start menu only until it has been left once; after that, signed out is used without an account. */
/** The profile the app makes by itself without an account: always this name, in every language (the owner's choice). */
const val GUEST_PROFILE_NAME = "Profile 1"

/** The theme the app shows with no profile chosen: an account's first profile's on Who's watching, else Original (the owner's choice). */
fun themeWithoutProfile(mode: SessionMode, signingOut: Boolean, firstProfile: MoriviaTheme?): MoriviaTheme =
    if (mode == SessionMode.ACCOUNT && !signingOut && firstProfile != null) firstProfile else MoriviaTheme.ORIGINAL

fun startsOnMenu(mode: SessionMode, seenStart: Boolean): Boolean = mode == SessionMode.SIGNED_OUT && !seenStart

/** Where an opening of the app lands once the loading screen is done. */
enum class StartPage { MENU, HOME, WHO_IS_WATCHING }

/**
 * A fresh opening (a cold start, or the app left and opened again): one profile without a lock goes straight to
 * Home; with "Open last profile at start" on, the profile used last does too, unless it has a PIN lock or is gone.
 * [lastLocked] is null when there is no profile used last.
 */
fun startPage(
    mode: SessionMode,
    seenStart: Boolean,
    profileCount: Int,
    onlyLocked: Boolean,
    rememberLast: Boolean,
    lastLocked: Boolean?,
): StartPage = when {
    startsOnMenu(mode, seenStart) -> StartPage.MENU
    profileCount == 1 && !onlyLocked -> StartPage.HOME
    rememberLast && lastLocked == false -> StartPage.HOME
    else -> StartPage.WHO_IS_WATCHING
}
