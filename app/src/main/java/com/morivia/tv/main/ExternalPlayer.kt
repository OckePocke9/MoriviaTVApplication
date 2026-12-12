package com.morivia.tv.main

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Parcelable
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import com.morivia.tv.AppGraph
import com.morivia.tv.data.AddonSubtitle
import com.morivia.tv.data.PlayRequest
import com.morivia.tv.data.SkipDatabase
import com.morivia.tv.data.SkipSegment
import com.morivia.tv.data.SubtitleArchives
import com.morivia.tv.data.preferredSubtitles
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/**
 * Hands a video to another player app. Players that report back (MX Player, VLC, Just Player and mpv
 * do) tell how far the viewer got, which is then kept like Morivia's own playback.
 */
object ExternalPlayer {
    /** Set by the activity: starts the other app and waits for its answer. */
    var launcher: ((Intent) -> Unit)? = null
    private var pending: PlayRequest? = null

    /** The add-ons' subtitles for this video, in the profile's languages; none after a few seconds' wait. */
    suspend fun subtitlesFor(context: Context, request: PlayRequest): List<AddonSubtitle> {
        val type = request.type ?: return emptyList()
        val id = request.videoId ?: return emptyList()
        val store = AppGraph.addons
        val sources = store.addons.filter { it.serves("subtitles", type, id) }
        if (sources.isEmpty()) return emptyList()
        val found = withTimeoutOrNull(SUBTITLE_WAIT_MS) {
            coroutineScope {
                sources.map { addon -> async { runCatching { store.subtitles(addon, type, id) }.getOrDefault(emptyList()) } }
                    .awaitAll().flatten().distinctBy { it.url }
            }
        } ?: return emptyList()
        return runCatching { SubtitleArchives.unpack(context, preferredSubtitles(found, AppGraph.settings)) }.getOrDefault(emptyList())
    }

    /** Intro, recap and credits times for an episode, when the profile sends them along; none after a short wait. */
    suspend fun segmentsFor(request: PlayRequest, durationMs: Long): List<SkipSegment> {
        if (!AppGraph.settings.externalSkipTimes) return emptyList()
        val meta = request.meta ?: return emptyList()
        val video = request.video ?: return emptyList()
        return withTimeoutOrNull(SEGMENT_WAIT_MS) {
            SkipDatabase.segments(meta, video, durationMs, AppGraph.settings.animeSkipId)
        }.orEmpty()
    }

    /** False when no app can take the video. */
    fun open(
        context: Context,
        request: PlayRequest,
        resumeMs: Long,
        subtitles: List<AddonSubtitle> = emptyList(),
        segments: List<SkipSegment> = emptyList(),
    ): Boolean {
        val url = request.stream.url ?: return false
        val title = listOfNotNull(request.title, request.subtitle).joinToString(" · ")
        val start = resumeMs.coerceAtLeast(0L)
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(url.toUri(), "video/*")
            .putExtra("title", title)
            .putExtra(Intent.EXTRA_TITLE, title)
            // Vimu reads the name and the start point under its own keys.
            .putExtra("forcename", title)
            .putExtra("position", start.toInt())
            .putExtra("extra_position", start)
            .putExtra("startfrom", start.toInt())
            .putExtra("forceresume", start > 0)
            .putExtra("from_start", start == 0L)
            .putExtra("return_result", true)
        // Files kept by Morivia are shared through its file provider, so the other app may read them.
        val files = subtitles.take(MAX_SUBTITLES).mapNotNull { sub -> shareable(context, sub.url)?.let { it to sub } }
        if (files.isNotEmpty()) {
            val uris = files.map { it.first }
            val names = files.map { it.second.lang }
            // MX Player, mpv and Nova.
            intent.putExtra("subs", uris.map { it as Parcelable }.toTypedArray())
            intent.putExtra("subs.name", names.toTypedArray())
            intent.putExtra("subs.filename", files.map { it.second.lang + "." + it.second.url.substringBefore('?').substringAfterLast('.', "srt") }.toTypedArray())
            intent.putExtra("subs.enable", arrayOf(uris.first() as Parcelable))
            // Just Player.
            intent.putExtra("subtitle_uri", uris.map { it as Parcelable }.toTypedArray())
            intent.putExtra("subtitle_name", names.toTypedArray())
            // VLC and Vimu take one file.
            intent.putExtra("subtitles_location", uris.first())
            intent.putExtra("forcedsrt", uris.first().toString())
            val own = uris.filter { it.scheme == "content" }
            if (own.isNotEmpty()) {
                intent.clipData = ClipData.newRawUri("", own.first()).apply { own.drop(1).forEach { addItem(ClipData.Item(it)) } }
                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
        if (segments.isNotEmpty()) intent.putExtra("skip_segments", segmentsJson(segments))
        if (request.stream.headers.isNotEmpty()) {
            intent.putExtra("headers", request.stream.headers.flatMap { listOf(it.key, it.value) }.toTypedArray())
        }
        pending = request
        val launch = launcher
        val started = runCatching {
            if (launch != null) launch(intent) else context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.isSuccess
        if (!started) pending = null
        return started
    }

    /** A web address as it is, or a file of Morivia's as a content address another app may read; null when neither. */
    private fun shareable(context: Context, address: String): Uri? {
        val uri = runCatching { address.toUri() }.getOrNull() ?: return null
        if (uri.scheme != "file") return uri
        val path = uri.path ?: return null
        return runCatching { FileProvider.getUriForFile(context, FILE_AUTHORITY, java.io.File(path)) }.getOrNull()
    }

    /**
     * The times as players that skip by themselves read them: a list of parts, each with its kind
     * ("intro", "recap" or "outro") and its start and end in seconds.
     */
    internal fun segmentsJson(segments: List<SkipSegment>): String = JSONArray().apply {
        segments.sortedBy { it.startMs }.forEach { part ->
            put(
                JSONObject()
                    .put("type", part.kind.name.lowercase())
                    .put("start", part.startMs / 1000.0)
                    .put("end", part.endMs / 1000.0),
            )
        }
    }.toString()

    private const val SUBTITLE_WAIT_MS = 5_000L
    private const val SEGMENT_WAIT_MS = 4_000L
    private const val MAX_SUBTITLES = 20
    private const val FILE_AUTHORITY = "com.morivia.tv.files"

    @Suppress("DEPRECATION")
    fun finished(data: Intent?) {
        val request = pending ?: return
        pending = null
        val extras = data?.extras ?: return
        fun number(vararg keys: String) = keys.firstNotNullOfOrNull { (extras.get(it) as? Number)?.toLong() }
        val duration = number("duration", "extra_duration") ?: return
        val position = if (extras.get("end_by") == "playback_completion") duration else number("position", "extra_position") ?: return
        if (position <= 0 || duration <= 0) return
        rememberPlayback(request, position, duration, live = false)
        reportPlayback("stop", request, position, duration, live = false)
    }
}
