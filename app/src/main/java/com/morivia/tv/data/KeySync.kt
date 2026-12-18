package com.morivia.tv.data

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/**
 * API keys typed on morivia.app come to the TV, and keys typed on the TV go to the account, so the
 * site shows them. Table `account_keys`: one row per
 * profile number (1–6) and service, and number 0 for every profile without a row of its own.
 *
 * On the TV a profile either uses the first profile's logins or has its own ([SharedLogin]). The
 * first profile's logins go with the first profile's row, or row 0 when it has none; a profile with a
 * login of its own goes with its own row (row 0 while it has none). A row of its own on the account
 * gives the profile a login of its own here too.
 *
 * Per login this TV remembers the value both sides last agreed on (as a hash, never the key) and the
 * row's time then. The newer side wins: a row newer than that is applied exactly as if the key had been
 * typed (checked with the service first), a key changed here goes up, a row taken away on the site
 * clears the key here, and a key cleared here takes its row away. Trakt and Simkl are sign-ins, not
 * keys, and stay on the TV; so does a Real-Debrid code sign-in.
 */
class KeySync(context: Context, private val account: AccountStore, private val profiles: ProfileStore) {

    /** One service as the TV keeps it for the profile in use. */
    class Slot(
        val service: String,
        val login: SharedLogin,
        /** The key in use; "" for none; null when this service is not a key here (skip it). */
        val read: () -> String?,
        /** Uses [key] as if typed; false when the service refused it. */
        val apply: suspend (key: String) -> Boolean,
        val clear: () -> Unit,
    )

    /** Set by the app: the profile in use's services, and how to give that profile a login of its own. */
    var slots: () -> List<Slot> = { emptyList() }
    var takeOwnLogin: (SharedLogin) -> Unit = {}
    /** A key from the account was refused by its service. */
    var refused: () -> Unit = {}

    private val state = context.getSharedPreferences("morivia_sync", Context.MODE_PRIVATE)
    private val lock = Mutex()

    private class Row(val index: Int, val value: String, val at: Long)

    /**
     * Forgets what this TV and the account last agreed on, at every sign-in and sign-out. A TV that has just signed
     * in knows nothing yet: it takes the account's keys, and a key missing here is never read as one cleared here.
     */
    fun newSession() {
        state.edit { state.all.keys.filter { it.startsWith("keys_") }.forEach { remove(it) } }
    }

    suspend fun sync(profileNumber: (String?) -> Int?) {
        if (!account.signedIn) return
        val user = account.userId ?: return
        val id = profiles.activeId ?: return
        lock.withLock {
            val list = JSONArray(account.userGet("/rest/v1/account_keys?user_id=eq.$user&select=user_id,profile_index,service,value,updated_at"))
            val rows = (0 until list.length()).mapNotNull { list.optJSONObject(it) }
                // Never a key of another account, whatever the server answers.
                .filter { it.optString("user_id") == user }
                .map { Row(it.optInt("profile_index", -1), it.optString("value").trim(), it.optLong("updated_at")) to it.optString("service") }
            fun row(index: Int?, service: String) = index?.let { i -> rows.firstOrNull { it.first.index == i && it.second == service }?.first }

            val first = profiles.primaryId ?: id
            val mine = profileNumber(id)
            val firstNumber = profileNumber(first)
            for (slot in slots()) {
                // A row of its own on the account: this profile gets a login of its own here.
                if (id != first && row(mine, slot.service) != null && !profiles.ownsLogin(id, slot.login)) {
                    withContext(Dispatchers.Main) { takeOwnLogin(slot.login) }
                }
                val owned = id != first && profiles.ownsLogin(id, slot.login)
                val ownIndex = if (owned) mine else firstNumber
                val own = row(ownIndex, slot.service)
                val remote = own ?: row(0, slot.service)
                // Where a key typed here goes: the profile's own row, or for the first profile's logins its row if it has one, else row 0.
                val target = if (owned) mine else if (own != null) firstNumber else 0
                // A profile not on the account yet has no number: it waits.
                if (target == null) continue
                runCatching { one(slot, if (owned) "own_$id" else "first", remote, owned && own == null, target, own != null || target == 0 && remote != null) }
                    .onFailure { if (it is CancellationException) throw it else android.util.Log.w("MoriviaSync", "Key sync skipped for ${slot.service}") }
            }
        }
    }

    private suspend fun one(slot: Slot, holder: String, remote: Row?, fallback: Boolean, target: Int, targetExists: Boolean) {
        val local = withContext(Dispatchers.Main) { slot.read() } ?: return
        val base = "keys_${holder}_${slot.service}"
        val agreed = state.getString("${base}_hash", "").orEmpty()
        val agreedAt = state.getLong("${base}_at", 0L)
        val agreedIndex = state.getInt("${base}_index", -1)
        fun log(what: String) = android.util.Log.i("MoriviaSync", "Key ${slot.service} ($holder): $what")
        fun remember(value: String, at: Long, index: Int) = state.edit {
            putString("${base}_hash", hash(value)).putLong("${base}_at", at).putInt("${base}_index", index)
        }
        val step = keyStep(
            localHash = hash(local),
            agreed = agreed,
            agreedAt = agreedAt,
            agreedIndex = agreedIndex,
            remote = remote?.let { RemoteKey(it.index, it.at) },
            fallback = fallback,
        )
        when (step) {
            KeyStep.Nothing -> Unit
            // A login of this profile's own, changed here, goes up before row 0 (everyone's default) is looked at.
            KeyStep.SendOwn -> { upload(slot, base, local, target); log("sent to row $target") }
            // Changed on the site (or another TV) since the two last agreed: the TV takes it.
            KeyStep.FollowAccount -> {
                remote ?: return
                if (remote.value == local) {
                    log("same as row ${remote.index}")
                    remember(local, remote.at, remote.index)
                } else if (remote.value.isEmpty()) {
                    withContext(Dispatchers.Main) { slot.clear() }
                    log("cleared by row ${remote.index}")
                    remember("", remote.at, remote.index)
                } else if (slot.apply(remote.value)) {
                    log("taken from row ${remote.index}")
                    remember(remote.value, remote.at, remote.index)
                } else {
                    // Refused by the service: the TV keeps what it had, and does not send it over the site's key.
                    log("row ${remote.index} refused by the service")
                    remember(local, remote.at, remote.index)
                    withContext(Dispatchers.Main) { refused() }
                }
            }
            // Taken away on the site: the key goes from the TV too, unless it was changed here meanwhile.
            KeyStep.ClearHere -> {
                if (local.isNotEmpty()) withContext(Dispatchers.Main) { slot.clear() }
                log("row taken away on the site, cleared here")
                remember("", 0L, -1)
            }
            // Cleared here, by the viewer, after this TV and the account agreed on it: the account follows.
            KeyStep.RemoveOnAccount -> {
                val user = account.userId ?: return
                // Only a row of this login's own goes; row 0 serves the other profiles too.
                if (targetExists && (target != 0 || holder == "first")) {
                    account.userSend("DELETE", "/rest/v1/account_keys?user_id=eq.$user&profile_index=eq.$target&service=eq.${slot.service}")
                }
                log("cleared here, row $target removed")
                remember("", 0L, -1)
            }
            // Typed here: the account follows.
            KeyStep.Send -> {
                upload(slot, base, local, target)
                log("sent to row $target")
            }
        }
    }

    private suspend fun upload(slot: Slot, base: String, local: String, target: Int) {
        val user = account.userId ?: return
        val now = System.currentTimeMillis()
        val body = JSONObject().put("user_id", user).put("profile_index", target).put("service", slot.service)
            .put("value", local).put("updated_at", now)
        account.userSend(
            "POST", "/rest/v1/account_keys?on_conflict=user_id,profile_index,service",
            JSONArray().put(body).toString(), "resolution=merge-duplicates,return=minimal",
        )
        state.edit { putString("${base}_hash", hash(local)).putLong("${base}_at", now).putInt("${base}_index", target) }
    }

    private fun hash(value: String): String {
        if (value.isEmpty()) return ""
        return MessageDigest.getInstance("SHA-256").digest("morivia-key:$value".toByteArray()).joinToString("") { "%02x".format(it) }
    }
}

/** A key's row on the account, as far as deciding what to do goes. */
internal class RemoteKey(val index: Int, val at: Long)

internal enum class KeyStep { Nothing, SendOwn, FollowAccount, ClearHere, RemoveOnAccount, Send }

/**
 * What one key sync does with a key. [localHash] is the key here ("" for none), [agreed] and [agreedAt] what this TV
 * and the account last agreed on (forgotten at every sign-in, see [KeySync.newSession]). A key is only removed from the
 * account when this TV had agreed on one with it and the viewer cleared it here since: a key merely missing here, as
 * on a TV that has just signed in, never takes the account's key away.
 */
internal fun keyStep(localHash: String, agreed: String, agreedAt: Long, agreedIndex: Int, remote: RemoteKey?, fallback: Boolean): KeyStep = when {
    fallback && localHash.isNotEmpty() && localHash != agreed -> KeyStep.SendOwn
    remote != null && (remote.at > agreedAt || remote.index != agreedIndex) -> KeyStep.FollowAccount
    remote == null && agreedAt > 0 && localHash == agreed -> KeyStep.ClearHere
    localHash == agreed -> KeyStep.Nothing
    localHash.isNotEmpty() -> KeyStep.Send
    agreed.isNotEmpty() && agreedAt > 0 -> KeyStep.RemoveOnAccount
    else -> KeyStep.Nothing
}
