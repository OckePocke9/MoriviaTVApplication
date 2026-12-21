package com.morivia.tv.data

/**
 * A sign-in code that runs out is swapped for a new one by itself, while its page is on screen, a few times in a row:
 * about half an hour, so a TV left on the page does not keep asking the server for codes. After that, or when a new
 * code could not be had, the page says so and "New code" is there as before. Pressing it starts the count again.
 */
class CodeRenewal(private val max: Int = MAX) {
    var count = 0
        private set
    private var stopped = false

    /** The code has run out: true when a new one is fetched by itself. */
    fun onExpired(onScreen: Boolean): Boolean {
        if (!onScreen || stopped || count >= max) return false
        count++
        return true
    }

    /** No new code came: the page shows that, and waits for "New code". */
    fun onFetchFailed() {
        stopped = true
    }

    /** "New code" pressed: a fresh count. */
    fun onManual() {
        count = 0
        stopped = false
    }

    companion object {
        /** Six codes of five minutes. */
        const val MAX = 6
    }
}
