package com.morivia.tv.data

/**
 * What a TV used without an account takes along when it signs in, as Nuvio TV does: the account's own library,
 * progress and watched marks stay as they are and come first; what the viewer saved here without an account and the
 * account does not have yet is added to the account's first profile. Nothing on the account is changed or removed;
 * add-ons, plugins, profiles and settings are the account's. [ON] turns it off.
 */
object GuestCarry {
    const val ON = true

    /** The guest profile's library, progress and watched marks, taken just before signing in. */
    data class Snapshot(val library: List<SavedTitle>, val progress: List<WatchEntry>, val watched: Set<String>) {
        val isEmpty: Boolean get() = library.isEmpty() && progress.isEmpty() && watched.isEmpty()
    }

    /** What is added to the account: titles, positions and watched videos it does not have. */
    data class Plan(val library: List<SavedTitle>, val progress: List<WatchEntry>, val watched: Set<String>)

    /**
     * [accountLibrary] holds "type:id" keys, [accountProgress] when each video was last played on the account, and
     * [accountWatched] the account's watched videos. The account wins every overlap: a title it has, a video it marks
     * watched, and a position it has that is as new as the guest's or newer.
     */
    fun plan(
        guest: Snapshot,
        accountLibrary: Set<String>,
        accountProgress: Map<String, Long>,
        accountWatched: Set<String>,
    ): Plan {
        val library = guest.library
            .filter { "${it.title.type}:${it.title.id}" !in accountLibrary }
            .distinctBy { "${it.title.type}:${it.title.id}" }
        val progress = guest.progress
            .filter { it.durationMs > 0 && it.videoId !in accountWatched }
            .filter { entry -> accountProgress[entry.videoId]?.let { it < entry.updatedAt } ?: true }
            .distinctBy { it.videoId }
        val watched = guest.watched.filter { it !in accountWatched && it !in accountProgress }.toSet()
        return Plan(library, progress, watched)
    }

    /** A watched id "title" or "title:season:episode" as its title and episode. */
    fun parts(videoId: String): Triple<String, Int?, Int?> {
        val bits = videoId.split(":")
        if (bits.size >= 3) {
            val season = bits[bits.size - 2].toIntOrNull()
            val episode = bits[bits.size - 1].toIntOrNull()
            if (season != null && episode != null) return Triple(bits.dropLast(2).joinToString(":"), season, episode)
        }
        return Triple(videoId, null, null)
    }
}
