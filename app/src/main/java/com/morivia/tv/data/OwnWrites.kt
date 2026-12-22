package com.morivia.tv.data

import java.util.concurrent.atomic.AtomicInteger

/**
 * This TV's own writes to the account, so the live channel does not fetch back what it just sent (379). The account's
 * tables carry no writer's id, so a change heard while a write runs, or within [WINDOW_MS] after it, counts as this
 * TV's own; anything another device changed in that moment still arrives with the next paced look.
 */
object OwnWrites {
    private val running = AtomicInteger()
    @Volatile private var lastAt = 0L

    suspend fun <T> around(block: suspend () -> T): T {
        running.incrementAndGet()
        try {
            return block()
        } finally {
            lastAt = android.os.SystemClock.uptimeMillis()
            running.decrementAndGet()
        }
    }

    fun recent(now: Long = android.os.SystemClock.uptimeMillis()): Boolean = ownAt(running.get(), lastAt, now)

    /** Whether a change heard at [now] is this TV's own: a write is running, or one ended within [WINDOW_MS]. */
    fun ownAt(runningWrites: Int, lastWriteAt: Long, now: Long): Boolean =
        runningWrites > 0 || (lastWriteAt > 0 && now - lastWriteAt < WINDOW_MS)

    const val WINDOW_MS = 4_000L
}
