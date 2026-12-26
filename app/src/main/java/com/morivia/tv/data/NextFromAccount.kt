package com.morivia.tv.data

/** One watched episode as the account keeps it: which series, which episode, and when it was marked. */
data class SeriesMark(val titleId: String, val type: String, val season: Int, val episode: Int, val at: Long)

/**
 * The account keeps watched marks and positions, but not which episode comes next (395). So a TV that hears of a watched
 * episode works the next one out by itself, exactly as the TV where it was watched did, and shows it in Continue
 * Watching with the time of the mark. Nothing about it is sent anywhere.
 */
object NextFromAccount {
    /** Only the series marked last are looked up, a few at a time. */
    const val TITLES = 30
    const val AT_ONCE = 4

    /** Each series' newest mark, the newest series first; of episodes marked at the same moment the last one counts. */
    fun newest(marks: Collection<SeriesMark>): List<SeriesMark> {
        val order = compareBy<SeriesMark>({ it.at }, { it.season }, { it.episode })
        return marks.groupBy { it.titleId }.values.map { it.maxWith(order) }.sortedByDescending { it.at }
    }

    /**
     * The series worth looking up among the [TITLES] newest: marked after this TV last showed the title in Continue
     * Watching or it was taken out there ([shownAt]), and not looked up for this very mark before ([done]).
     */
    fun wanted(marks: Collection<SeriesMark>, shownAt: (String) -> Long, done: Map<String, Long>): List<SeriesMark> =
        newest(marks).take(TITLES).filter { it.at > shownAt(it.titleId) && it.at > (done[it.titleId] ?: Long.MIN_VALUE) }

    /** [done] with [looked] added, the newest [KEPT] titles only. */
    fun remember(done: Map<String, Long>, looked: Collection<SeriesMark>): Map<String, Long> =
        (done + looked.associate { it.titleId to it.at }).entries.sortedByDescending { it.value }.take(KEPT).associate { it.key to it.value }

    private const val KEPT = 100
}

/**
 * The episode that comes after [video] has been watched, or null when there is none, or it is watched or under way
 * already. With [fromFurthest] it comes after the furthest watched episode instead.
 */
fun MetaDetail.nextEpisode(video: Video, watched: Set<String>, inProgress: Set<String>, fromFurthest: Boolean): Video? {
    val last = if (fromFurthest) {
        videos.filter { (it.season ?: 0) > 0 && it.id in watched }.maxWithOrNull(compareBy({ it.season ?: 0 }, { it.episode ?: 0 })) ?: video
    } else video
    return videoAfter(last)?.takeIf { it.id !in watched && it.id !in inProgress }
}
