package com.morivia.tv.data

/**
 * Commentary and audio-description tracks are never chosen by themselves: when the player starts on
 * one, the main track in the same language (else any main track) is taken instead. Picking one by hand
 * still works.
 */
object AudioPick {
    private val SIDE = Regex("commentary|director|described|description|audio ?desc|\\bAD\\b|visually impaired|kommentar", RegexOption.IGNORE_CASE)

    /** One audio track as the players see it. */
    data class Track(val language: String?, val label: String?, val side: Boolean = false)

    fun isSide(track: Track): Boolean = track.side || track.label?.let { SIDE.containsMatchIn(it) } == true

    /** The index to switch to, or null when the selected track is fine or there is nothing better. */
    fun better(tracks: List<Track>, selected: Int): Int? {
        val now = tracks.getOrNull(selected) ?: return null
        if (!isSide(now)) return null
        val main = tracks.indices.filter { !isSide(tracks[it]) }
        return main.firstOrNull { tracks[it].language == now.language } ?: main.firstOrNull()
    }
}
