package com.morivia.tv.data

/**
 * One deadline for the loading screen (388): Home opens at most [MS] after the loading screen starts, at the start of
 * the app or at the press on a profile, whatever the network does. What is still on its way then carries on behind
 * Home and fills it in. The waits under the loading screen share what is left of it ([waitLeftMs]); [OUT_MS] of it is
 * kept for the line's run to its end, so the fade has started by then.
 */
object LoadingDeadline {
    const val MS = 5_000L
    /** Kept at the end for the run to the end of the line and the first frames of the fade. */
    const val OUT_MS = 1_500L

    @Volatile private var startedAt = 0L

    /** The loading screen starts now ([nowMs], uptime). */
    fun start(nowMs: Long = android.os.SystemClock.uptimeMillis()) {
        startedAt = nowMs
    }

    /** The app starts: counted from [processStartMs] when the app was started a moment ago, else from now. */
    fun startOfApp(processStartMs: Long, nowMs: Long = android.os.SystemClock.uptimeMillis()) {
        startedAt = appStart(processStartMs, nowMs)
    }

    internal fun appStart(processStartMs: Long, nowMs: Long): Long =
        if (processStartMs in 1..nowMs && nowMs - processStartMs < FRESH_PROCESS_MS) processStartMs else nowMs

    /** An app started longer ago than this was already running: its loading screen counts from now. */
    private const val FRESH_PROCESS_MS = 10_000L

    /** How long the waits may still take at [nowMs]: 0 once past; the old cap when no loading screen started. */
    fun waitLeftMs(nowMs: Long = android.os.SystemClock.uptimeMillis()): Long = left(startedAt, nowMs)

    /** True once the waits' share of the deadline is over. */
    fun passed(nowMs: Long = android.os.SystemClock.uptimeMillis()): Boolean = startedAt != 0L && waitLeftMs(nowMs) == 0L

    internal fun left(started: Long, now: Long): Long =
        if (started == 0L) FirstEntry.HOME_READY_MS else (started + MS - OUT_MS - now).coerceAtLeast(0L)
}
