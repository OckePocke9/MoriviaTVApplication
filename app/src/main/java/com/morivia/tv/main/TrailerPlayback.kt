package com.morivia.tv.main

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import com.morivia.tv.data.TrailerSource

/**
 * Morivia's player for trailers: YouTube's picture and sound files, or its HLS list, played by Media3 with
 * the best quality up to [maxHeight]. It buffers 30 to 120 seconds (at most 100 MB), starts after 5 seconds
 * and never repeats.
 */
@OptIn(UnstableApi::class)
internal fun trailerPlayer(context: Context, source: TrailerSource, maxHeight: Int): ExoPlayer {
    // Read over IPv4, through the client that found the files (their addresses are tied to it).
    val http = OkHttpDataSource.Factory(
        com.morivia.tv.data.YouTubeTrailers.files.newBuilder()
            .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
            .build(),
    ).setUserAgent(TRAILER_AGENT)
    val chunked = DataSource.Factory { YouTubeChunks(http.createDataSource()) }
    val media: MediaSource = when (source) {
        is TrailerSource.Split -> MergingMediaSource(
            ProgressiveMediaSource.Factory(chunked).createMediaSource(MediaItem.fromUri(source.video)),
            ProgressiveMediaSource.Factory(chunked).createMediaSource(MediaItem.fromUri(source.audio)),
        )
        is TrailerSource.Hls -> HlsMediaSource.Factory(http).createMediaSource(MediaItem.fromUri(source.url))
        is TrailerSource.Single -> ProgressiveMediaSource.Factory(http).createMediaSource(MediaItem.fromUri(source.url))
    }
    val selector = DefaultTrackSelector(context).apply {
        setParameters(
            buildUponParameters()
                .setForceHighestSupportedBitrate(true)
                .setMaxVideoSize(maxHeight * 16 / 9, maxHeight),
        )
    }
    val load = DefaultLoadControl.Builder()
        .setBufferDurationsMs(30_000, 120_000, 5_000, 10_000)
        .setTargetBufferBytes(100 * 1024 * 1024)
        .setPrioritizeTimeOverSizeThresholds(false)
        .build()
    val bandwidth = DefaultBandwidthMeter.Builder(context).setInitialBitrateEstimate(50_000_000L).build()
    return ExoPlayer.Builder(context)
        .setTrackSelector(selector)
        .setLoadControl(load)
        .setBandwidthMeter(bandwidth)
        .build()
        .apply {
            repeatMode = ExoPlayer.REPEAT_MODE_OFF
            setMediaSource(media)
            prepare()
        }
}

/**
 * Reads a YouTube file ten megabytes at a time, asking for each piece with YouTube's own "range" in the address:
 * YouTube slows down or drops one long download of a file, but serves pieces at full speed. A piece shorter than
 * asked for is the end of the file. Other addresses are read as they are.
 */
@OptIn(UnstableApi::class)
private class YouTubeChunks(private val upstream: DataSource) : BaseDataSource(true) {
    private var uri: Uri? = null
    private var base: DataSpec? = null
    private var position = 0L
    private var remaining = C.LENGTH_UNSET.toLong()
    private var chunkLeft = 0L
    private var chunked = false
    private var open = false

    override fun open(dataSpec: DataSpec): Long {
        uri = dataSpec.uri
        base = dataSpec
        chunked = dataSpec.uri.host.orEmpty().endsWith(".googlevideo.com")
        transferInitializing(dataSpec)
        if (!chunked) {
            val length = upstream.open(dataSpec)
            open = true
            transferStarted(dataSpec)
            return length
        }
        position = dataSpec.position
        val total = dataSpec.uri.getQueryParameter("clen")?.toLongOrNull()
        remaining = when {
            dataSpec.length != C.LENGTH_UNSET.toLong() -> dataSpec.length
            total != null -> (total - position).coerceAtLeast(0)
            else -> C.LENGTH_UNSET.toLong()
        }
        openChunk()
        transferStarted(dataSpec)
        return remaining
    }

    private fun openChunk() {
        val spec = base ?: return
        val size = if (remaining == C.LENGTH_UNSET.toLong()) CHUNK else minOf(CHUNK, remaining)
        val end = position + size - 1
        val address = spec.uri.buildUpon().appendQueryParameter("range", "$position-$end").build()
        upstream.open(spec.buildUpon().setUri(address).setPosition(0).setLength(C.LENGTH_UNSET.toLong()).build())
        open = true
        chunkLeft = size
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (!chunked) return upstream.read(buffer, offset, length).also { if (it > 0) bytesTransferred(it) }
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        if (chunkLeft == 0L) {
            // The piece came whole: the next one follows.
            upstream.close()
            open = false
            openChunk()
        }
        val read = upstream.read(buffer, offset, minOf(length.toLong(), chunkLeft).toInt())
        // A piece shorter than asked for was the last one.
        if (read == C.RESULT_END_OF_INPUT) return C.RESULT_END_OF_INPUT
        position += read
        chunkLeft -= read
        if (remaining != C.LENGTH_UNSET.toLong()) remaining -= read
        bytesTransferred(read)
        return read
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        if (open) {
            open = false
            upstream.close()
            transferEnded()
        }
        uri = null
    }

    companion object {
        private const val CHUNK = 10L * 1024 * 1024
    }
}

private const val TRAILER_AGENT =
    "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15"
