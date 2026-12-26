package com.morivia.tv.data

import android.content.Context
import androidx.compose.runtime.mutableStateMapOf
import androidx.core.content.edit

/**
 * What a PIN check answered: right or not, and until when (wall clock, ms) the profile's PIN takes no tries.
 * [unchecked]: the PIN could not be checked at all (391), which is not a wrong try; or the account did not answer and
 * the PIN is not the last right one known here (395), which counts as a try, although the account may have another by now.
 */
data class PinAnswer(val ok: Boolean, val blockedUntil: Long = 0L, val unchecked: Boolean = false)

/**
 * Whether this TV can check a PIN by itself when the account cannot be asked (391): a lock of its own, or an
 * account's lock whose last right PIN is kept here. An account's lock never opened on this TV cannot be checked.
 */
fun pinCheckableHere(accountPin: Boolean, keptHash: String?): Boolean = !accountPin || keptHash != null

/** [here], checked on this TV because the account did not answer: a PIN of the account's that is not known here may still be right. */
fun withoutAccount(accountPin: Boolean, here: PinAnswer): PinAnswer = if (accountPin && !here.ok) here.copy(unchecked = true) else here

/** One profile's wrong tries on this TV: [fails] in a row, and the end of a lockout (0 when none). */
data class PinTries(val fails: Int = 0, val blockedUntil: Long = 0L)

/** The PIN rule: five wrong tries in a row lock the profile's PIN for three minutes (378; five tries and three minutes since 386, as the account). */
object PinRule {
    const val TRIES = 5
    const val LOCK_MS = 3 * 60_000L

    fun blocked(tries: PinTries, now: Long): Boolean = tries.blockedUntil > now

    /** The tries after one more check that was [right] at [now]; a check during a lockout changes nothing. */
    fun after(tries: PinTries, right: Boolean, now: Long): PinTries = when {
        blocked(tries, now) -> tries
        right -> PinTries()
        tries.fails + 1 >= TRIES -> PinTries(0, now + LOCK_MS)
        else -> PinTries(tries.fails + 1, 0L)
    }
}

/**
 * The wrong tries kept on this TV, per profile, also across a restart: for a profile without an account, and for an
 * account's profile while the account cannot be asked. The account's own count is the server's (profile_pin_check).
 */
class PinGuard(context: Context) {
    private val prefs = context.getSharedPreferences("morivia_pin_tries", Context.MODE_PRIVATE)
    // Read by the PIN pads, so a lockout shows the moment it starts.
    private val until = mutableStateMapOf<String, Long>().also { map ->
        prefs.all.forEach { (key, value) -> if (key.startsWith("until_") && value is Long) map[key.removePrefix("until_")] = value }
    }

    private fun tries(id: String) = PinTries(prefs.getInt("fails_$id", 0), prefs.getLong("until_$id", 0L))

    private fun keep(id: String, tries: PinTries) {
        prefs.edit { putInt("fails_$id", tries.fails).putLong("until_$id", tries.blockedUntil) }
        until[id] = tries.blockedUntil
    }

    /** Until when the profile's PIN takes no tries, or 0. */
    fun blockedUntil(id: String): Long {
        val end = until[id] ?: 0L
        return end.takeIf { it > System.currentTimeMillis() } ?: 0L
    }

    /** Counts a check made on this TV. */
    fun local(id: String, right: Boolean): PinAnswer {
        val now = System.currentTimeMillis()
        val before = tries(id)
        if (PinRule.blocked(before, now)) return PinAnswer(false, before.blockedUntil)
        val after = PinRule.after(before, right, now)
        keep(id, after)
        return PinAnswer(right, after.blockedUntil.takeIf { it > now } ?: 0L)
    }

    /** What the account answered: its lockout is shown here too, and a right PIN clears the count kept here. */
    fun fromAccount(id: String, ok: Boolean, retryAfterSeconds: Int): PinAnswer {
        val now = System.currentTimeMillis()
        val end = if (!ok && retryAfterSeconds > 0) now + retryAfterSeconds * 1000L else 0L
        if (ok || end > 0L) keep(id, PinTries(0, end))
        return PinAnswer(ok, end)
    }

    fun forget(id: String) {
        prefs.edit { remove("fails_$id").remove("until_$id") }
        until.remove(id)
    }
}
