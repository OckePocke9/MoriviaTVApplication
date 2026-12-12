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
) {
    val initial: String get() = name.trim().firstOrNull()?.uppercase() ?: "?"
    val locked: Boolean get() = pinHash != null || accountPin

    fun pinMatches(pin: String): Boolean = pinHash != null && pinHash == hashPin(id, pin)

    fun withPin(pin: String?): Profile = copy(pinHash = pin?.let { hashPin(id, it) }, accountPin = accountPin && pin != null)

    companion object {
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

    /** True the first time a profile takes a login of its own for [login]: it then starts empty. */
    fun startsOwnLogin(id: String, login: SharedLogin): Boolean {
        val key = "own_started_${login.key}_$id"
        if (prefs.getBoolean(key, false)) return false
        prefs.edit { putBoolean(key, true) }
        return true
    }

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
            )
        }
        activeId = prefs.getString(KEY_LAST_ID, null)?.takeIf { id -> profiles.any { it.id == id } }
        primaryKey = prefs.getString(KEY_PRIMARY, null)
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

    private fun rememberTheme(theme: MoriviaTheme) {
        prefs.edit { putString(KEY_LAST_THEME, theme.key) }
    }

    private fun save() {
        val array = JSONArray()
        profiles.forEach { p ->
            array.put(
                JSONObject().put("id", p.id).put("name", p.name).put("theme", p.theme.key)
                    .put("pin", p.pinHash ?: "")
                    .put("avatar", p.avatar)
                    .put("apin", p.accountPin),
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

/** How this TV is used: not chosen yet, without an account, or signed in to a Morivia account. */
enum class SessionMode { SIGNED_OUT, GUEST, ACCOUNT }

/** Remembers [SessionMode] between starts. */
class SessionStore(context: Context) {
    private val prefs = context.getSharedPreferences("morivia_session", Context.MODE_PRIVATE)

    var mode by mutableStateOf(SessionMode.SIGNED_OUT)
        private set

    fun load() {
        mode = runCatching { SessionMode.valueOf(prefs.getString("mode", null) ?: "") }
            .getOrDefault(SessionMode.SIGNED_OUT)
    }

    fun set(newMode: SessionMode) {
        mode = newMode
        prefs.edit { putString("mode", newMode.name) }
    }
}
