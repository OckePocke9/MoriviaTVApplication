package com.morivia.tv.data

/**
 * The sign-in code on screen and the one made ahead (the owner, build 376): every code page counts down from a full five
 * minutes, the code there from the first frame. The account server gives a code ten minutes, so a code may be shown
 * only while the server still gives it five minutes and a margin. While the start menu is up it keeps such a code
 * ready, made anew a little before it gets too old; the one replaced is dropped on the server. A menu nobody touches
 * makes a few codes and then stops, so a TV left there does not make codes for ever; the next press on the menu starts
 * the count again, and a page with no ready code makes its own. A code the TV stops showing is dropped, unless it was
 * just approved.
 */
object TvCodeAhead {
    /** How long a code page shows a code: always a full five minutes. */
    const val SHOWN_MS = 5 * 60_000L
    /** Kept on top of the five minutes for a TV clock a little off the server's and the time a request takes. */
    const val MARGIN_MS = 20_000L
    /** The menu makes the next code when the one it holds has less than this left (about 4 min 20 s after it was made). */
    const val REFRESH_BELOW_MS = SHOWN_MS + MARGIN_MS + 20_000L
    /** Codes made in a row while nobody presses anything on the menu (the first and six replacements). */
    const val IDLE_MAKES = 7
    /** How often the menu looks at the code it holds. */
    const val CHECK_EVERY_MS = 15_000L

    /** How long a page opened before the code made ahead has come waits for it, before it asks for one itself (395). */
    const val COMING_WAIT_MS = 4_000L

    /** Waits for the request making a code, [onItsWay]; false when there is none or it takes longer than [waitMs]. */
    suspend fun waitFor(onItsWay: kotlinx.coroutines.Job?, waitMs: Long = COMING_WAIT_MS): Boolean {
        if (onItsWay?.isActive != true) return false
        return kotlinx.coroutines.withTimeoutOrNull(waitMs) { onItsWay.join() } != null
    }

    /** Which of its tries a page's own first request is: the code it [waited] for in vain was the first (395). */
    fun firstOwnTry(waited: Boolean): Int = if (waited) 2 else 1

    /** Whether a code may be put on screen: the server still gives it five minutes and the margin. */
    fun usable(expiresAtMs: Long, nowMs: Long): Boolean = expiresAtMs - nowMs >= SHOWN_MS + MARGIN_MS

    /** Whether the menu makes a new code now: none held or one getting old, and the idle count not used up. */
    fun wantsNew(expiresAtMs: Long?, nowMs: Long, made: Int): Boolean =
        (expiresAtMs == null || expiresAtMs - nowMs < REFRESH_BELOW_MS) && made < IDLE_MAKES

    /** When a code put on screen now stops counting: five minutes from now, never after the server's own end. */
    fun shownUntil(expiresAtMs: Long, nowMs: Long): Long = minOf(expiresAtMs, nowMs + SHOWN_MS)

    /** Whether a code the TV stops showing is dropped on the server: always, unless it was just approved. */
    fun dropOnLeave(approved: Boolean): Boolean = !approved
}
