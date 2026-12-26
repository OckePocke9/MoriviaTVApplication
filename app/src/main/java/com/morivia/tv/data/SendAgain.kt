package com.morivia.tv.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * What the account could not take, for want of a network or an answer, goes again by itself while the app is in front
 * (395): half a minute later, then after longer and longer waits, and at once when the network comes back, until nothing
 * waits. While nothing has failed it does nothing at all.
 */
internal class SendAgain(
    private val scope: CoroutineScope,
    /** Whether anything made here is still not on the account although it was tried. */
    private val waits: suspend () -> Boolean,
    /** Whether the account may be asked now: signed in, and not told to slow down. */
    private val mayTry: () -> Boolean,
    private val send: suspend () -> Unit,
) {
    private val failures = Channel<Unit>(Channel.CONFLATED)
    private val network = Channel<Unit>(Channel.CONFLATED)
    private var job: Job? = null

    /** A call to the account failed. */
    fun failed() { failures.trySend(Unit) }

    /** The TV has a network again. */
    fun networkBack() { network.trySend(Unit) }

    fun start() {
        if (job?.isActive == true) return
        // Something may be left from before the app went to the back.
        failed()
        job = scope.launch {
            var tries = 0
            while (true) {
                if (!waits()) {
                    tries = 0
                    failures.receive()
                    // A network that came back before this failure says nothing about it.
                    network.tryReceive()
                    if (!waits()) {
                        // What failed may be on its own way still: looked at once more when that is over.
                        delay(SETTLE_MS)
                        continue
                    }
                }
                val back = withTimeoutOrNull(waitMs(tries)) { network.receive() } != null
                // The network has just come up: a moment for it to carry something.
                if (back) delay(NETWORK_SETTLE_MS)
                tries++
                if (mayTry() && waits()) send()
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
    }

    companion object {
        const val SETTLE_MS = 5_000L
        const val NETWORK_SETTLE_MS = 1_000L

        /** How long after try number [tries] the next one comes: 30 s, 1, 2 and 4 minutes, then every 5. */
        fun waitMs(tries: Int): Long = if (tries >= 4) 5 * 60_000L else 30_000L shl tries.coerceAtLeast(0)
    }
}
