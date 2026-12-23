package com.morivia.tv.data

import kotlinx.coroutines.CancellationException

/**
 * The first step of a full fetch, the profile list (385): tried up to [attempts] times, [gapMs] apart, and given up at
 * once when [keepOn] says the fetch is no longer wanted (another profile, or no account). True when a try succeeded.
 */
internal suspend fun tryWhole(
    attempts: Int,
    gapMs: Long,
    keepOn: () -> Boolean,
    sleep: suspend (Long) -> Unit = { kotlinx.coroutines.delay(it) },
    failedTry: (Int, Exception) -> Unit = { _, _ -> },
    work: suspend () -> Unit,
): Boolean {
    for (attempt in 1..attempts) {
        if (!keepOn()) return false
        try {
            work()
            return true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failedTry(attempt, e)
            if (attempt < attempts) {
                sleep(gapMs)
                if (!keepOn()) return false
            }
        }
    }
    return false
}

/**
 * The other steps of a full fetch (385): each fails on its own, keeping what this TV has, and the steps after it
 * still run. [failed] tells afterwards whether any of them failed.
 */
internal class FetchParts(private val failedPart: (String, Exception) -> Unit = { _, _ -> }) {
    var failed = false
        private set

    suspend fun run(name: String, work: suspend () -> Unit) {
        try {
            work()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failed = true
            failedPart(name, e)
        }
    }
}
