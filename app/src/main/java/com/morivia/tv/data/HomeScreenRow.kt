package com.morivia.tv.data

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.tv.TvContract
import android.net.Uri
import android.os.Build
import androidx.annotation.RequiresApi

/**
 * Continue Watching on the TV's own home screen. The rows are the profile's partly watched videos and
 * next episodes; choosing one opens Morivia on it through a morivia:// link.
 */
object HomeScreenRow {
    const val SCHEME = "morivia"
    const val MAX = 10

    fun link(profileId: String, entry: WatchEntry): Uri = Uri.Builder()
        .scheme(SCHEME).authority("watch")
        .appendQueryParameter("profile", profileId)
        .appendQueryParameter("video", entry.videoId)
        .appendQueryParameter("type", entry.title.type)
        .appendQueryParameter("id", entry.title.id)
        .appendQueryParameter("name", entry.title.name)
        .build()

    /** Makes the home screen's rows match [entries]. A TV without such a row is left alone. */
    @Synchronized
    fun publish(context: Context, profileId: String, entries: List<WatchEntry>) {
        if (Build.VERSION.SDK_INT >= 26) runCatching { write(context, profileId, entries) }
    }

    private class Row(val id: Long, val shown: Boolean, val engaged: Long)

    @RequiresApi(26)
    private fun write(context: Context, profileId: String, entries: List<WatchEntry>) {
        val resolver = context.contentResolver
        val all = TvContract.WatchNextPrograms.CONTENT_URI
        val rows = HashMap<String, Row>()
        val extra = mutableListOf<Long>()
        resolver.query(all, arrayOf("_id", "internal_provider_id", "browsable", "last_engagement_time_utc_millis"), null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val row = Row(c.getLong(0), c.getInt(2) != 0, c.getLong(3))
                val key = c.getString(1)
                if (key == null || rows.put(key, row) != null) extra += row.id
            }
        }
        fun remove(id: Long) {
            resolver.delete(ContentUris.withAppendedId(all, id), null, null)
        }
        entries.forEach { entry ->
            val key = "$profileId|${entry.videoId}"
            val row = rows.remove(key)
            // The viewer took this card off the home screen: it stays off until they watch more of it.
            if (row != null && !row.shown && entry.updatedAt <= row.engaged) return@forEach
            val values = values(context, profileId, key, entry)
            if (row != null && row.shown) {
                resolver.update(ContentUris.withAppendedId(all, row.id), values, null, null)
            } else {
                row?.let { remove(it.id) }
                resolver.insert(all, values)
            }
        }
        (rows.values.map { it.id } + extra).forEach(::remove)
    }

    private fun values(context: Context, profileId: String, key: String, e: WatchEntry) = ContentValues().apply {
        put("internal_provider_id", key)
        put("type", if (e.episode != null) TYPE_EPISODE else TYPE_MOVIE)
        put("watch_next_type", if (e.isNextUp) NEXT else CONTINUE)
        put("last_engagement_time_utc_millis", e.updatedAt)
        put("title", e.title.name)
        e.videoTitle?.takeIf { e.episode != null }?.let { put("episode_title", it) }
        e.season?.let { put("season_display_number", it.toString()) }
        e.episode?.let { put("episode_display_number", it.toString()) }
        e.title.description?.let { put("short_description", it) }
        val wide = e.title.background
        (wide ?: e.title.poster)?.let {
            put("poster_art_uri", it)
            put("poster_art_aspect_ratio", if (wide != null) RATIO_WIDE else RATIO_POSTER)
        }
        if (e.durationMs > 0) {
            put("last_playback_position_millis", e.positionMs.toInt())
            put("duration_millis", e.durationMs.toInt())
        }
        put("intent_uri", Intent(Intent.ACTION_VIEW, link(profileId, e)).setPackage(context.packageName).toUri(Intent.URI_INTENT_SCHEME))
    }

    // The values Android's TV provider defines for these columns.
    private const val TYPE_MOVIE = 0
    private const val TYPE_EPISODE = 3
    private const val CONTINUE = 0
    private const val NEXT = 1
    private const val RATIO_WIDE = 0
    private const val RATIO_POSTER = 5
}
