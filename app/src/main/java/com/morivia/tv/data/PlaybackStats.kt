package com.morivia.tv.data

import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.analytics.AnalyticsListener
import java.util.Locale

/** What is measured while one video plays, for the statistics overlay and the last playback report. */
@OptIn(UnstableApi::class)
class PlaybackStats : AnalyticsListener {
    private val made = SystemClock.elapsedRealtime()
    var videoDecoder = ""
        private set
    var audioDecoder = ""
        private set
    var video: Format? = null
        private set
    var audio: Format? = null
        private set
    var firstFrameMs = -1L
        private set
    var rebuffers = 0
        private set
    private var rebufferedMs = 0L
    private var rebufferStart = 0L
    var droppedFrames = 0
        private set
    var bandwidth = 0L
        private set
    /** Set after a jump, so the wait that follows it is not counted as a stall. */
    private var jumped = false

    val rebufferMs: Long get() = rebufferedMs + if (rebufferStart > 0) SystemClock.elapsedRealtime() - rebufferStart else 0

    override fun onVideoDecoderInitialized(eventTime: AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) {
        videoDecoder = decoderName
    }

    override fun onAudioDecoderInitialized(eventTime: AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) {
        audioDecoder = decoderName
    }

    override fun onVideoInputFormatChanged(eventTime: AnalyticsListener.EventTime, format: Format, decoderReuseEvaluation: DecoderReuseEvaluation?) {
        video = format
    }

    override fun onAudioInputFormatChanged(eventTime: AnalyticsListener.EventTime, format: Format, decoderReuseEvaluation: DecoderReuseEvaluation?) {
        audio = format
    }

    override fun onRenderedFirstFrame(eventTime: AnalyticsListener.EventTime, output: Any, renderTimeMs: Long) {
        if (firstFrameMs < 0) firstFrameMs = SystemClock.elapsedRealtime() - made
    }

    override fun onPositionDiscontinuity(
        eventTime: AnalyticsListener.EventTime,
        oldPosition: Player.PositionInfo,
        newPosition: Player.PositionInfo,
        reason: Int,
    ) {
        jumped = true
    }

    override fun onPlaybackStateChanged(eventTime: AnalyticsListener.EventTime, state: Int) {
        if (state == Player.STATE_BUFFERING && firstFrameMs >= 0 && !jumped) {
            rebuffers++
            rebufferStart = SystemClock.elapsedRealtime()
        } else if (state != Player.STATE_BUFFERING) {
            if (rebufferStart > 0) rebufferedMs += SystemClock.elapsedRealtime() - rebufferStart
            rebufferStart = 0
            if (state == Player.STATE_READY) jumped = false
        }
    }

    override fun onDroppedVideoFrames(eventTime: AnalyticsListener.EventTime, droppedFrames: Int, elapsedMs: Long) {
        this.droppedFrames += droppedFrames
    }

    override fun onBandwidthEstimate(eventTime: AnalyticsListener.EventTime, totalLoadTimeMs: Int, totalBytesLoaded: Long, bitrateEstimate: Long) {
        bandwidth = bitrateEstimate
    }

    companion object {
        fun describeVideo(f: Format?): String = f?.let {
            listOfNotNull(
                if (it.width > 0) "${it.width} × ${it.height}" else null,
                it.codecs ?: it.sampleMimeType?.substringAfter('/'),
                it.frameRate.takeIf { rate -> rate > 0 }?.let { rate -> String.format(Locale.US, "%.3f fps", rate) },
            ).joinToString(" · ")
        }.orEmpty()

        fun describeAudio(f: Format?): String = f?.let {
            listOfNotNull(
                it.codecs ?: it.sampleMimeType?.substringAfter('/'),
                it.channelCount.takeIf { count -> count > 0 }?.let { count -> "$count ch" },
                it.sampleRate.takeIf { hz -> hz > 0 }?.let { hz -> "${hz / 1000} kHz" },
            ).joinToString(" · ")
        }.orEmpty()

        fun megabits(bits: Long): String = String.format(Locale.US, "%.1f Mbit/s", bits / 1_000_000.0)

        fun seconds(ms: Long): String = String.format(Locale.US, "%.1f s", ms / 1000.0)
    }
}
