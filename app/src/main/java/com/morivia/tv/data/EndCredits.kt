package com.morivia.tv.data

import java.util.concurrent.ConcurrentHashMap

/**
 * Where the end credits begin, per video id, when skip times or chapter names tell it. A play stopped inside the
 * credits counts as finished: it leaves Continue Watching and reaches Simkl as watched to the end.
 */
object EndCredits {
    private val starts = ConcurrentHashMap<String, Long>()

    fun note(videoId: String, startMs: Long?) {
        if (startMs == null) starts.remove(videoId) else starts[videoId] = startMs
    }

    /** True when [positionMs] lies inside the known end credits of [videoId]. */
    fun reached(videoId: String, positionMs: Long): Boolean = starts[videoId]?.let { positionMs >= it } == true

    fun forget(videoId: String) {
        starts.remove(videoId)
    }
}
