package com.morivia.tv.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** One episode on the calendar: the series it belongs to and the episode itself. */
data class CalendarEpisode(val series: MetaPreview, val video: Video) {
    val day: String get() = video.released.orEmpty()
}

/**
 * When the episodes of the series this profile follows come out: the series in its library and the ones it
 * has been watching. Kept in memory and read again after a while, or when the profile changes.
 */
class EpisodeCalendar(private val addons: AddonStore, private val history: HistoryStore) {
    var episodes by mutableStateOf<List<CalendarEpisode>>(emptyList())
        private set
    var loading by mutableStateOf(false)
        private set
    private var loadedAt = 0L
    private var loadedFor = ""

    /** The series this profile follows, the library first. */
    private fun followed(): List<MetaPreview> =
        (history.library.map { it.title } + history.watchingTitles())
            .filter { it.type == SERIES }
            .distinctBy { it.id }
            .take(MAX_SERIES)

    /** Reads the episode dates again when they are old or the followed series have changed. */
    suspend fun refresh(force: Boolean = false) {
        val series = followed()
        val key = series.joinToString(",") { it.id }
        if (!force && key == loadedFor && System.currentTimeMillis() - loadedAt < MAX_AGE_MS) return
        if (series.isEmpty()) {
            episodes = emptyList()
            loadedFor = key
            return
        }
        loading = true
        try {
            val from = day(-PAST_DAYS)
            val to = day(FUTURE_DAYS)
            val gate = Semaphore(PARALLEL)
            val found = coroutineScope {
                series.map { title ->
                    async {
                        gate.withPermit {
                            try {
                                val meta = addons.meta(SERIES, title.id) ?: return@withPermit emptyList()
                                val shown = title.copy(
                                    poster = title.poster ?: meta.poster,
                                    background = title.background ?: meta.background,
                                )
                                meta.videos
                                    .filter { (it.season ?: 0) > 0 && it.released != null && it.released in from..to }
                                    .map { CalendarEpisode(shown, it) }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                emptyList()
                            }
                        }
                    }
                }.awaitAll().flatten()
            }
            episodes = found.sortedWith(compareBy({ it.day }, { it.series.name }, { it.video.season }, { it.video.episode }))
            loadedAt = System.currentTimeMillis()
            loadedFor = key
        } finally {
            loading = false
        }
    }

    /** Forgets everything, for another profile. */
    fun clear() {
        episodes = emptyList()
        loadedAt = 0L
        loadedFor = ""
    }

    /** Series with an episode out in the last days that has not been watched: the newest episode of each. */
    fun newEpisodes(): List<CalendarEpisode> {
        val today = day(0)
        return episodes
            .filter { it.day <= today && !history.isWatched(it.video.id) }
            .sortedByDescending { it.day }
            .distinctBy { it.series.id }
    }

    /** Episodes still to come, the soonest first. */
    fun upcoming(): List<CalendarEpisode> {
        val today = day(0)
        return episodes.filter { it.day >= today }
    }

    companion object {
        private const val SERIES = "series"
        private const val MAX_SERIES = 60
        private const val PARALLEL = 6
        private const val PAST_DAYS = 14
        private const val FUTURE_DAYS = 60
        private const val MAX_AGE_MS = 6 * 60 * 60 * 1000L

        /** The day [offset] days from today as yyyy-MM-dd. */
        fun day(offset: Int): String {
            val c = Calendar.getInstance()
            c.add(Calendar.DAY_OF_YEAR, offset)
            return SimpleDateFormat("yyyy-MM-dd", Locale.US).format(c.time)
        }

        /** A yyyy-MM-dd day as the viewer reads dates, with the weekday. */
        fun label(day: String): String = runCatching {
            val parsed: Date = SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(day) ?: return day
            // The locale's own order and marks: "Saturday 12 December", "Samstag, 12. Dezember", "lördag 12 december".
            val locale = Locale.getDefault()
            SimpleDateFormat(android.text.format.DateFormat.getBestDateTimePattern(locale, "EEEEdMMMM"), locale).format(parsed).replaceFirstChar { it.titlecase(Locale.getDefault()) }
        }.getOrDefault(day)
    }
}
