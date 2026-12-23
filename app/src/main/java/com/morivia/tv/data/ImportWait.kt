package com.morivia.tv.data

/**
 * When the import may ask a service again (389). A read that fails (any error status, a web page or a cut-off answer
 * instead of the expected data, a timeout) gives nothing from that service this time and waits before the next try:
 * 15 minutes, then twice as long after each failure in a row, at most a day, and never less than the service asked
 * for in Retry-After. A read that worked is not made again for [AGAIN_AFTER_MS]. So the import never asks at every
 * start and never in a loop.
 */
object ImportWait {
    const val FIRST_MS = 15 * 60_000L
    const val MOST_MS = 24 * 3_600_000L
    const val AGAIN_AFTER_MS = 30 * 60_000L

    /** MDBList counts every call against a small daily allowance (1,000 on its free tier): its lists every 6 hours. */
    const val MDBLIST_AGAIN_AFTER_MS = 6 * 3_600_000L

    fun againAfter(service: String) = if (service == TrackingSources.MDBLIST) MDBLIST_AGAIN_AFTER_MS else AGAIN_AFTER_MS

    /** The pause after the [failures]-th failure in a row ([failures] from 1). */
    fun pause(failures: Int, retryAfterMs: Long?): Long {
        val grown = (FIRST_MS shl (failures - 1).coerceIn(0, 7)).coerceAtMost(MOST_MS)
        return maxOf(grown, (retryAfterMs ?: 0L).coerceIn(0L, MOST_MS))
    }

    /** One stored state: failures in a row and the time before which nothing is asked. */
    data class State(val failures: Int = 0, val until: Long = 0L) {
        fun text() = "$failures,$until"

        companion object {
            fun of(text: String?): State {
                val parts = text?.split(',') ?: return State()
                return State(parts.getOrNull(0)?.toIntOrNull() ?: 0, parts.getOrNull(1)?.toLongOrNull() ?: 0L)
            }
        }
    }

    fun mayAsk(state: State, now: Long) = now >= state.until

    fun failed(state: State, now: Long, retryAfterMs: Long?): State {
        val n = state.failures + 1
        return State(n, now + pause(n, retryAfterMs))
    }

    fun worked(now: Long, again: Long = AGAIN_AFTER_MS) = State(0, now + again)

    /** What went wrong, value-free, for the log: a status code or the kind of fault. */
    fun reason(e: Throwable): String = when (e) {
        is ServiceRefused -> "HTTP ${e.status}"
        is org.json.JSONException -> "answer not understood"
        is java.net.SocketTimeoutException, is java.io.InterruptedIOException -> "too slow"
        is java.io.IOException -> "no connection"
        else -> "answer not understood"
    }

    fun retryAfterMs(e: Throwable): Long? = (e as? ServiceRefused)?.retryAfterSeconds?.times(1000)
}
