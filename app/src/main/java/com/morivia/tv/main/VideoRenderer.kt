package com.morivia.tv.main

import android.content.Context
import android.media.MediaCodecInfo.CodecProfileLevel
import android.view.Display
import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.FormatHolder
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import com.morivia.tv.data.DoviNative
import com.morivia.tv.data.DolbyVision
import com.morivia.tv.data.HevcRewriter
import com.morivia.tv.data.VideoPlan

/** The Dolby Vision settings, read from the profile when a player is made. */
internal class VideoOutput(val dolbyVision: String, val convertProfile5: Boolean, val dropHdr10Plus: Boolean) {
    /** What was done with the video's Dolby Vision, for the playback report; empty for other video. */
    var decision = ""
}

/** What the screen and the decoders can do with Dolby Vision. */
internal class DolbySupport private constructor(val screen: Boolean, val profile7: Boolean, val profile8: Boolean) {
    companion object {
        // The profile numbers are plain constants; an older system simply has no such decoder.
        @android.annotation.SuppressLint("InlinedApi")
        @OptIn(UnstableApi::class)
        fun of(context: Context): DolbySupport {
            val display = (context.getSystemService(Context.DISPLAY_SERVICE) as android.hardware.display.DisplayManager)
                .getDisplay(Display.DEFAULT_DISPLAY)
            @Suppress("DEPRECATION")
            val screen = display?.hdrCapabilities?.supportedHdrTypes?.contains(Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION) == true
            val profiles = runCatching {
                MediaCodecUtil.getDecoderInfos(MimeTypes.VIDEO_DOLBY_VISION, false, false)
                    .flatMap { info -> info.profileLevels.map { it.profile } }
            }.getOrDefault(emptyList())
            return DolbySupport(screen, CodecProfileLevel.DolbyVisionProfileDvheDtb in profiles, CodecProfileLevel.DolbyVisionProfileDvheSt in profiles)
        }
    }
}

/**
 * Media3's video renderer, which also carries out the profile's Dolby Vision and HDR10+ choices:
 * the track is announced as what it becomes, and each frame is rewritten on its way to the decoder.
 */
@OptIn(UnstableApi::class)
internal class MoriviaVideoRenderer(
    builder: Builder,
    context: Context,
    private val output: VideoOutput,
) : MediaCodecVideoRenderer(builder) {
    private val support by lazy { DolbySupport.of(context) }
    private val rewriter = HevcRewriter { nal, mode -> DoviNative.convert(nal, mode) }
    private var plan = VideoPlan()

    private fun planFor(format: Format): VideoPlan {
        val dolby = format.sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION
        if (!dolby && format.sampleMimeType != MimeTypes.VIDEO_H265) return VideoPlan()
        val profile = if (dolby) DolbyVision.profileOf(format.codecs) else null
        return DolbyVision.plan(
            profile, output.dolbyVision, output.convertProfile5, output.dropHdr10Plus,
            support.screen, support.profile7, support.profile8, DoviNative.available,
        )
    }

    private fun announced(format: Format, plan: VideoPlan): Format {
        if (format.sampleMimeType != MimeTypes.VIDEO_DOLBY_VISION) return format
        val codecs = format.codecs ?: return format
        return when {
            plan.asBaseLayer -> format.buildUpon().setSampleMimeType(MimeTypes.VIDEO_H265).setCodecs(null).build()
            plan.convertMode != null -> format.buildUpon().setCodecs(DolbyVision.asProfile8(codecs)).build()
            else -> format
        }
    }

    override fun supportsFormat(mediaCodecSelector: MediaCodecSelector, format: Format): Int =
        super.supportsFormat(mediaCodecSelector, announced(format, planFor(format)))

    override fun onInputFormatChanged(formatHolder: FormatHolder): DecoderReuseEvaluation? {
        val format = formatHolder.format
        if (format != null) {
            plan = planFor(format)
            formatHolder.format = announced(format, plan)
            if (format.sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION) {
                val profile = DolbyVision.profileOf(format.codecs) ?: "?"
                output.decision = "${format.codecs ?: profile} → " + when {
                    plan.asBaseLayer -> "HDR10"
                    plan.convertMode != null -> "Dolby Vision 8"
                    else -> "Dolby Vision $profile"
                }
            }
        }
        return super.onInputFormatChanged(formatHolder)
    }

    override fun onQueueInputBuffer(buffer: DecoderInputBuffer) {
        val data = buffer.data
        if (data != null && !buffer.isEncrypted && !data.isReadOnly) rewriter.rewrite(data, plan)
        super.onQueueInputBuffer(buffer)
    }
}
