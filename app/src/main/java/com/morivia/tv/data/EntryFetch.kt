package com.morivia.tv.data

/**
 * When entering a profile fetches everything from the account (385). Every entry asks for a full fetch; it is
 * skipped only when a full fetch for the same account and profile succeeded less than half a minute ago and none is
 * running. While one runs no second one starts: one more runs after it only when the running one failed or was for
 * another profile. Keys are account and profile; times are the device's uptime clock.
 */
class EntryFetch {
    enum class Answer { START, SKIP, WAIT }

    private var running: String? = null
    private var queued: String? = null
    private val succeeded = HashMap<String, Long>()

    /** A profile was entered. START: fetch now; WAIT: one is running, decided when it ends; SKIP: nothing to do. */
    fun ask(key: String, now: Long): Answer {
        if (running != null) {
            queued = key
            return Answer.WAIT
        }
        val last = succeeded[key]
        if (last != null && now - last < FRESH_MS) return Answer.SKIP
        running = key
        return Answer.START
    }

    /** A full fetch started by other means (Sync now, a sign-in). */
    fun started(key: String) {
        if (running == null) running = key
    }

    /** The fetch for [key] ended. Returns the key to fetch next, or null. */
    fun ended(key: String, ok: Boolean, now: Long): String? {
        if (ok) succeeded[key] = now
        if (running != key) return null
        running = null
        val next = queued
        queued = null
        if (next == null || (ok && next == key)) return null
        running = next
        return next
    }

    /** Signed out or another account: nothing counts any longer. */
    fun forget() {
        succeeded.clear()
        queued = null
    }

    companion object {
        /** A full fetch that succeeded this recently is not done again on entry. */
        const val FRESH_MS = 30_000L
    }
}
