package com.morivia.tv.data

import org.json.JSONObject
import java.util.concurrent.atomic.AtomicInteger

/**
 * This TV's own writes to the account, so the live channel does not fetch back what it just sent (379). Most of the
 * account's tables carry no writer's id, so what is heard while a write runs, or within [WINDOW_MS] after it, may be
 * this TV's own. A row with a time this TV gave it is known again by that ([sends]); for any other the account is
 * fetched once when the window has passed (395), so what another device changed in that moment is never left lying.
 */
object OwnWrites {
    private val running = AtomicInteger()
    @Volatile private var lastAt = 0L
    private val rows = ArrayDeque<String>()

    suspend fun <T> around(block: suspend () -> T): T {
        running.incrementAndGet()
        try {
            return block().also { AccountChanges.happened() }
        } finally {
            lastAt = android.os.SystemClock.uptimeMillis()
            running.decrementAndGet()
        }
    }

    /** What to do about a change that was heard. */
    enum class Hear {
        /** Fetched now. */
        NOW,
        /** Perhaps this TV's own: fetched once, when the window has passed. */
        AFTER,
        /** This TV's own: nothing to fetch. */
        OWN,
    }

    /** [elsewhere]: the row names another device; [row]: what is known of it ([rowOf]). */
    fun hear(elsewhere: Boolean, row: String?, now: Long = android.os.SystemClock.uptimeMillis()): Hear =
        hearing(elsewhere, row != null && synchronized(rows) { row in rows }, ownAt(running.get(), lastAt, now))

    internal fun hearing(elsewhere: Boolean, own: Boolean, inWindow: Boolean): Hear = when {
        elsewhere -> Hear.NOW
        own -> Hear.OWN
        inWindow -> Hear.AFTER
        else -> Hear.NOW
    }

    /** A row about to go up with a time of this TV's own, as [rowOf] will read it when it comes back. */
    fun sends(row: String?) {
        if (row == null) return
        synchronized(rows) {
            rows.addLast(row)
            while (rows.size > ROWS_KEPT) rows.removeFirst()
        }
    }

    /** What makes a row of [table] this one and no other: only those with a time the writer gives; null for any other. */
    fun rowOf(table: String, record: JSONObject?): String? {
        val at = record?.optLong("updated_at")?.takeIf { it > 0 } ?: return null
        return when (table) {
            "account_data" -> "$table/${record.optString("kind")}/$at"
            "account_keys" -> "$table/${record.optInt("profile_index")}/${record.optString("service")}/$at"
            else -> null
        }
    }

    /** How long until a change heard now would no longer be taken for this TV's own; a write under way counts as just ended. */
    fun left(now: Long = android.os.SystemClock.uptimeMillis()): Long = leftAt(running.get(), lastAt, now)

    internal fun leftAt(runningWrites: Int, lastWriteAt: Long, now: Long): Long = when {
        runningWrites > 0 -> WINDOW_MS
        lastWriteAt == 0L -> 0L
        else -> (lastWriteAt + WINDOW_MS - now).coerceAtLeast(0L)
    }

    /** Whether a change heard at [now] may be this TV's own: a write is running, or one ended within [WINDOW_MS]. */
    fun ownAt(runningWrites: Int, lastWriteAt: Long, now: Long): Boolean =
        runningWrites > 0 || (lastWriteAt > 0 && now - lastWriteAt < WINDOW_MS)

    const val WINDOW_MS = 4_000L
    private const val ROWS_KEPT = 60
}
