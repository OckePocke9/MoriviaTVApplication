package com.morivia.tv.main

import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import com.morivia.tv.data.PictureMode
import com.morivia.tv.data.FrameRate
import androidx.media3.exoplayer.video.VideoFrameMetadataListener
import androidx.compose.runtime.mutableFloatStateOf
import android.media.MediaFormat
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.LoudnessEnhancer
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import com.morivia.tv.AppGraph
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.ForwardingRenderer
import androidx.media3.common.audio.ChannelMixingAudioProcessor
import androidx.media3.common.audio.ChannelMixingMatrix
import androidx.media3.exoplayer.audio.AudioCapabilities
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener
import com.morivia.tv.data.ProfileSettings
import com.morivia.tv.data.StereoMix
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.FfmpegAudioRenderer
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.FfmpegLibrary
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.FfmpegTextRenderer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.exoplayer.text.TextOutput
import com.morivia.tv.design.shadePicture
import com.morivia.tv.design.startToEnd
import com.morivia.tv.R
import com.morivia.tv.data.Languages
import com.morivia.tv.data.PlayRequest
import com.morivia.tv.design.CapsuleButton
import com.morivia.tv.design.Choice
import com.morivia.tv.design.MoriviaColors
import com.morivia.tv.design.MoriviaDialog
import com.morivia.tv.design.MoriviaText

/** Moves subtitles in time: positive shows them later. */
internal class SubtitleTiming {
    @Volatile
    var delayMs: Long = 0
}

/** Moves the sound against the picture: positive is heard later. */
internal class AudioTiming {
    @Volatile
    var delayMs: Long = 0
}

/** How the sound is decoded and mixed, read from the profile when a player is made. */
internal class AudioOutput(
    val decoders: String,
    val downmix: Boolean,
    val centerDb: Int,
    val lfeDb: Int,
    val keepVolume: Boolean,
    /** Dolby sound may go to the TV or receiver undecoded. */
    val passthrough: Boolean = true,
)

/**
 * Media3's renderers, with the subtitle renderer reading the clock through [SubtitleTiming] and the
 * sound's clock shifted by [AudioTiming], which the picture follows. The FFmpeg decoders play sound
 * the device has no decoder for, such as DTS and TrueHD.
 */
@OptIn(UnstableApi::class)
internal class MoriviaRenderers(
    context: Context,
    private val timing: SubtitleTiming,
    private val audio: AudioTiming,
    private val output: AudioOutput,
    private val video: VideoOutput,
    private val tap: AudioTap,
    /** False when ASS/SSA words are shown in the viewer's own subtitle style instead of drawn by libass. */
    private val styledSubtitles: Boolean = true,
) : DefaultRenderersFactory(context) {
    init {
        setEnableDecoderFallback(true)
    }

    override fun buildAudioRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        audioSink: AudioSink,
        eventHandler: Handler,
        eventListener: AudioRendererEventListener,
        out: ArrayList<Renderer>,
    ) {
        val first = out.size
        super.buildAudioRenderers(context, extensionRendererMode, mediaCodecSelector, enableDecoderFallback, audioSink, eventHandler, eventListener, out)
        if (output.decoders == ProfileSettings.DECODERS_DEVICE || !FfmpegLibrary.isAvailable()) return
        val ffmpeg = FfmpegAudioRenderer(eventHandler, eventListener, audioSink)
        // A renderer listed first is preferred when both can play the track.
        if (output.decoders == ProfileSettings.DECODERS_APP) out.add(first, ffmpeg) else out.add(ffmpeg)
    }

    override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink? {
        val sink = if (output.downmix) {
            // Mixing needs decoded sound, so the bitstream is not passed on to a receiver.
            @Suppress("DEPRECATION")
            DefaultAudioSink.Builder()
                .setAudioCapabilities(AudioCapabilities.DEFAULT_AUDIO_CAPABILITIES)
                .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                .setAudioProcessors(arrayOf(stereoMixer()))
                .build()
        } else if (!output.passthrough) {
            // Decoded here, never handed on as a bitstream.
            @Suppress("DEPRECATION")
            DefaultAudioSink.Builder()
                .setAudioCapabilities(AudioCapabilities.DEFAULT_AUDIO_CAPABILITIES)
                .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                .build()
        } else {
            super.buildAudioSink(context, enableFloatOutput, enableAudioTrackPlaybackParams) ?: return null
        }
        return object : ForwardingAudioSink(sink) {
            override fun configure(audioSinkConfig: AudioSink.AudioSinkConfig) {
                tap.configure(audioSinkConfig.format)
                super.configure(audioSinkConfig)
            }

            override fun handleBuffer(buffer: java.nio.ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
                tap.take(buffer, presentationTimeUs)
                return super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
            }

            override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
                val position = super.getCurrentPositionUs(sourceEnded)
                return if (position == AudioSink.CURRENT_POSITION_NOT_SET) position else position + audio.delayMs * 1000
            }
        }
    }

    /** Folds surround layouts into two speakers. */
    private fun stereoMixer(): ChannelMixingAudioProcessor {
        val mixer = ChannelMixingAudioProcessor()
        for (channels in 1..8) {
            val matrix = if (channels <= 2) {
                ChannelMixingMatrix(channels, channels, FloatArray(channels * channels) { if (it % (channels + 1) == 0) 1f else 0f })
            } else {
                ChannelMixingMatrix(channels, 2, StereoMix.coefficients(channels, output.centerDb, output.lfeDb, output.keepVolume))
            }
            mixer.putChannelMixingMatrix(matrix)
        }
        return mixer
    }

    override fun buildVideoRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        eventHandler: Handler,
        eventListener: VideoRendererEventListener,
        allowedVideoJoiningTimeMs: Long,
        out: ArrayList<Renderer>,
    ) {
        val first = out.size
        super.buildVideoRenderers(context, extensionRendererMode, mediaCodecSelector, enableDecoderFallback, eventHandler, eventListener, allowedVideoJoiningTimeMs, out)
        // The device's own video renderer comes first; it is replaced by Morivia's, built the same way.
        if (out.getOrNull(first) !is MediaCodecVideoRenderer) return
        val builder = MediaCodecVideoRenderer.Builder(context)
            .setCodecAdapterFactory(codecAdapterFactory)
            .setMediaCodecSelector(mediaCodecSelector)
            .setAllowedJoiningTimeMs(allowedVideoJoiningTimeMs)
            .setEnableDecoderFallback(enableDecoderFallback)
            .setEventHandler(eventHandler)
            .setEventListener(eventListener)
            .setMaxDroppedFramesToNotify(MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY)
        out[first] = MoriviaVideoRenderer(builder, context, video)
    }

    override fun buildTextRenderers(
        context: Context,
        output: TextOutput,
        outputLooper: Looper,
        extensionRendererMode: Int,
        out: ArrayList<Renderer>,
    ) {
        // Styled and picture subtitles are drawn by libass and FFmpeg. This renderer takes its timing
        // from the player itself, and has to stay unwrapped to be told the screen's size.
        if (styledSubtitles && FfmpegLibrary.isAvailable()) out.add(FfmpegTextRenderer(context, output, outputLooper))
        val built = ArrayList<Renderer>()
        super.buildTextRenderers(context, output, outputLooper, extensionRendererMode, built)
        built.forEach { renderer ->
            out.add(object : ForwardingRenderer(renderer) {
                override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
                    super.render(positionUs - timing.delayMs * 1000, elapsedRealtimeUs)
                }
            })
        }
    }
}

/** Night mode evens out loud and quiet parts: 0 is off, 1 gentle, 2 medium, 3 strong. */
internal class NightMode {
    private var effect: DynamicsProcessing? = null

    fun set(audioSessionId: Int, level: Int) {
        release()
        if (level == 0 || Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        runCatching {
            val config = DynamicsProcessing.Config.Builder(
                DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION, 2, false, 0, true, 1, false, 0, true,
            ).build()
            val processing = DynamicsProcessing(0, audioSessionId, config)
            val band = DynamicsProcessing.MbcBand(
                true, 20_000f, 3f, 120f, when (level) { 1 -> 2.5f; 2 -> 3.5f; else -> 5f }, when (level) { 1 -> -30f; 2 -> -35f; else -> -40f },
                6f, -90f, 1f, 0f, when (level) { 1 -> 6f; 2 -> 9f; else -> 12f },
            )
            processing.setMbcBandAllChannelsTo(0, band)
            processing.enabled = true
            effect = processing
        }
    }

    fun release() {
        runCatching { effect?.release() }
        effect = null
    }
}

/** Makes quiet sources louder by a number of decibels. */
internal class VolumeBoost {
    private var effect: LoudnessEnhancer? = null

    fun set(audioSessionId: Int, decibels: Int) {
        release()
        if (decibels <= 0) return
        runCatching {
            effect = LoudnessEnhancer(audioSessionId).apply {
                setTargetGain(decibels * 100)
                enabled = true
            }
        }
    }

    fun release() {
        runCatching { effect?.release() }
        effect = null
    }
}

private fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}

/**
 * Asks the TV for a display mode that fits the video: its frame rate, and its picture size when the
 * profile asks for that. Frame rate and size of zero give the display back.
 */
internal fun matchDisplay(context: Context, frameRate: Float, height: Int = 0) {
    val settings = AppGraph.settings
    if (!settings.matchFrameRate && !settings.matchResolution) return
    // With the picture size to match too, it waits for the size, so the TV switches once instead of twice.
    if (settings.matchResolution && height <= 0 && frameRate > 0f) return
    val rate = if (settings.matchFrameRate) frameRate else 0f
    val lines = if (settings.matchResolution) height else 0
    val window = context.activity()?.window ?: return
    @Suppress("DEPRECATION")
    val display = window.windowManager.defaultDisplay
    val wanted = FrameRate.mode(
        display.supportedModes.map(::pictureMode),
        pictureMode(display.mode),
        rate,
        lines,
    )
    Handler(Looper.getMainLooper()).post {
        window.attributes = window.attributes.apply { preferredDisplayModeId = wanted }
    }
}

/**
 * Like [matchDisplay], but waits until the TV has really changed mode (and a moment more, while its picture and
 * sound settle), so the video can start after the change instead of during it. True when the mode changed.
 */
internal fun displayModeFor(context: Context, frameRate: Float, height: Int): Int? {
    val settings = AppGraph.settings
    if (!settings.matchFrameRate && !settings.matchResolution) return null
    val rate = if (settings.matchFrameRate) frameRate else 0f
    val lines = if (settings.matchResolution) height else 0
    if (rate <= 0f && lines <= 0) return null
    val window = context.activity()?.window ?: return null
    @Suppress("DEPRECATION")
    val display = window.windowManager.defaultDisplay
    val wanted = FrameRate.mode(display.supportedModes.map(::pictureMode), pictureMode(display.mode), rate, lines)
    return wanted.takeIf { it != 0 && it != display.mode.modeId }
}

internal suspend fun switchDisplayFor(context: Context, frameRate: Float, height: Int): Boolean {
    val wanted = displayModeFor(context, frameRate, height) ?: return false
    val window = context.activity()?.window ?: return false
    @Suppress("DEPRECATION")
    val display = window.windowManager.defaultDisplay
    val manager = context.getSystemService(android.hardware.display.DisplayManager::class.java) ?: return false
    val changed = kotlinx.coroutines.CompletableDeferred<Unit>()
    val listener = object : android.hardware.display.DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {}
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == display.displayId && display.mode.modeId == wanted) changed.complete(Unit)
        }
    }
    manager.registerDisplayListener(listener, Handler(Looper.getMainLooper()))
    try {
        window.attributes = window.attributes.apply { preferredDisplayModeId = wanted }
        kotlinx.coroutines.withTimeoutOrNull(MODE_CHANGE_WAIT_MS) { changed.await() }
    } finally {
        manager.unregisterDisplayListener(listener)
    }
    // The TV shows nothing and plays no sound for a moment after the change: the video waits for it.
    kotlinx.coroutines.delay(MODE_SETTLE_MS)
    return true
}

/** Gives the TV back its own mode and waits until it has changed and settled. */
internal suspend fun restoreDisplay(context: Context) {
    val window = context.activity()?.window ?: return
    @Suppress("DEPRECATION")
    val display = window.windowManager.defaultDisplay
    val before = display.mode.modeId
    val manager = context.getSystemService(android.hardware.display.DisplayManager::class.java) ?: return
    val changed = kotlinx.coroutines.CompletableDeferred<Unit>()
    val listener = object : android.hardware.display.DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {}
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == display.displayId && display.mode.modeId != before) changed.complete(Unit)
        }
    }
    manager.registerDisplayListener(listener, Handler(Looper.getMainLooper()))
    try {
        window.attributes = window.attributes.apply { preferredDisplayModeId = 0 }
        if (kotlinx.coroutines.withTimeoutOrNull(MODE_CHANGE_WAIT_MS) { changed.await() } == null) return
    } finally {
        manager.unregisterDisplayListener(listener)
    }
    kotlinx.coroutines.delay(MODE_SETTLE_MS)
}

private const val MODE_CHANGE_WAIT_MS = 4_000L
private const val MODE_SETTLE_MS = 900L

private fun pictureMode(mode: android.view.Display.Mode) = PictureMode(mode.modeId, mode.physicalWidth, mode.physicalHeight, mode.refreshRate)

/** Measures the frame rate while the video plays, for files (often MKV) that do not state it. */
@OptIn(UnstableApi::class)
internal class FrameRateMeter : VideoFrameMetadataListener {
    private val times = LongArray(30)
    private var count = 0

    var rate by mutableFloatStateOf(0f)
        private set

    override fun onVideoFrameAboutToBeRendered(presentationTimeUs: Long, releaseTimeNs: Long, format: Format, mediaFormat: MediaFormat?) {
        if (rate > 0f) return
        // A seek or a long stop starts the count again.
        if (count > 0 && presentationTimeUs - times[count - 1] !in 1..200_000) count = 0
        times[count++] = presentationTimeUs
        if (count == times.size) {
            rate = FrameRate.fromTimes(times)
            count = 0
        }
    }
}

/** How strong the controls are drawn over an HDR picture. */
internal const val HDR_CONTROLS = 0.65f

@OptIn(UnstableApi::class)
internal fun isHdr(video: Format?): Boolean = video != null &&
    (video.sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION ||
        video.colorInfo?.colorTransfer.let { it == C.COLOR_TRANSFER_ST2084 || it == C.COLOR_TRANSFER_HLG })

/** What the player knows about the stream that is playing. */
@OptIn(UnstableApi::class)
@Composable
internal fun StreamInfoOverlay(player: ExoPlayer, request: PlayRequest, modifier: Modifier) {
    val video: Format? = player.videoFormat
    val audio: Format? = player.audioFormat
    val unknown = stringResource(R.string.player_unknown_language)
    val lines = buildList {
        add(stringResource(R.string.info_source) to listOf(request.stream.addon, request.stream.name.replace('\n', ' ')).filter { it.isNotBlank() }.distinct().joinToString(" · "))
        request.stream.description.lineSequence().firstOrNull()?.takeIf { it.isNotBlank() }?.let { add(stringResource(R.string.info_file) to it) }
        if (video != null) {
            val size = if (video.width > 0) "${video.width} × ${video.height}" else null
            val rate = video.frameRate.takeIf { it > 0 }?.let { String.format(java.util.Locale.US, "%.3f fps", it) }
            add(stringResource(R.string.info_video) to listOfNotNull(size, codecName(video), rate, bitrate(video)).joinToString(" · "))
        }
        if (audio != null) {
            val channels = audio.channelCount.takeIf { it > 0 }?.let { "$it ch" }
            val hz = audio.sampleRate.takeIf { it > 0 }?.let { "${it / 1000} kHz" }
            val language = audio.language?.let { Languages.name(it, unknown) }
            add(stringResource(R.string.info_audio) to listOfNotNull(language, codecName(audio), channels, hz, bitrate(audio)).joinToString(" · "))
        }
    }
    Column(modifier.widthIn(max = 560.dp).clip(RoundedCornerShape(16.dp)).background(Color.Black.copy(alpha = 0.78f)).padding(18.dp)) {
        lines.forEach { (label, value) ->
            Row {
                BasicText(label, modifier = Modifier.width(76.dp), style = MoriviaText.Small.copy(color = MoriviaColors.TextTertiary))
                BasicText(value, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MoriviaText.Small.copy(color = Color.White))
            }
        }
    }
}

@OptIn(UnstableApi::class)
private fun codecName(format: Format): String? = format.codecs ?: format.sampleMimeType?.substringAfter('/')

@OptIn(UnstableApi::class)
private fun bitrate(format: Format): String? =
    format.bitrate.takeIf { it > 0 }?.let { String.format(java.util.Locale.US, "%.1f Mbit/s", it / 1_000_000.0) }

/** The pause screen: what is being watched, over a dimmed picture. */
@Composable
internal fun PauseScreen(request: PlayRequest) {
    val meta = request.meta ?: return
    Box(Modifier.fillMaxSize().shadePicture(startToEnd(0f to Color.Black.copy(alpha = 0.9f), 1f to Color.Black.copy(alpha = 0.35f)))) {
        Column(Modifier.align(Alignment.CenterStart).padding(start = 64.dp).widthIn(max = 560.dp)) {
            BasicText(stringResource(R.string.pause_watching), style = MoriviaText.Small.copy(color = MoriviaColors.TextTertiary))
            Spacer(Modifier.height(6.dp))
            BasicText(meta.name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MoriviaText.Display.copy(color = Color.White))
            request.subtitle?.takeIf { it.isNotBlank() }?.let { BasicText(it, style = MoriviaText.Body.copy(color = Color.White)) }
            val about = request.video?.overview?.takeIf { it.isNotBlank() } ?: meta.description
            if (!about.isNullOrBlank()) {
                Spacer(Modifier.height(12.dp))
                BasicText(about, maxLines = 4, overflow = TextOverflow.Ellipsis, style = MoriviaText.Content.copy(color = MoriviaColors.TextSecondary))
            }
            if (meta.cast.isNotEmpty()) {
                Spacer(Modifier.height(18.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    meta.cast.take(3).forEach { name ->
                        BasicText(
                            name,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.clip(RoundedCornerShape(50)).background(MoriviaColors.GlassButton).padding(horizontal = 14.dp, vertical = 7.dp),
                            style = MoriviaText.Small.copy(color = Color.White),
                        )
                    }
                }
            }
        }
    }
}

/** Asked after several episodes have started by themselves with nobody pressing anything. */
@Composable
internal fun StillWatchingDialog(onYes: () -> Unit, onStop: () -> Unit) {
    val requester = remember { FocusRequester() }
    MoriviaDialog(onDismiss = onStop, width = 520.dp) {
        LaunchedEffect(Unit) { runCatching { requester.requestFocus() } }
        BasicText(stringResource(R.string.still_title), style = MoriviaText.Title.copy(color = Color.White))
        Spacer(Modifier.height(22.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            CapsuleButton(stringResource(R.string.still_yes), onClick = onYes, modifier = Modifier.focusRequester(requester), primary = true)
            CapsuleButton(stringResource(R.string.still_stop), onClick = onStop)
        }
    }
}

/** The "More" panel: extras that are used now and then. */
@Composable
internal fun MorePanel(
    subtitleDelayMs: Long,
    infoShown: Boolean,
    /** Null in the MPV player, which has no statistics overlay of Morivia's. */
    statsShown: Boolean? = null,
    onStats: () -> Unit = {},
    nightLevel: Int,
    skipSilence: Boolean?,
    audioDelayMs: Int,
    onAudioDelay: (Int) -> Unit,
    onDelay: (Long) -> Unit,
    onInfo: () -> Unit,
    onNight: (Int) -> Unit,
    onSilence: () -> Unit,
    onExternal: () -> Unit,
    onReport: () -> Unit,
    onDismiss: () -> Unit,
    /** The row that hands the video to the other engine, when that can be done. */
    engineLabel: String? = null,
    onEngine: () -> Unit = {},
    /** Rows that line an add-on's subtitle file up with the video. */
    syncRows: List<Choice> = emptyList(),
    onSync: (String) -> Unit = {},
    /** Rows that mark an episode's intro and credits for IntroDB. */
    markRows: List<Choice> = emptyList(),
    onMark: (String) -> Unit = {},
    /** On or off for a video with Dolby Vision; null for other video. */
    dolbyOn: Boolean? = null,
    onDolby: () -> Unit = {},
) {
    BackHandler(onBack = onDismiss)
    val on = stringResource(R.string.more_on)
    val off = stringResource(R.string.player_off)
    val nightName = listOf(off, stringResource(R.string.more_night_gentle), stringResource(R.string.more_night_medium), stringResource(R.string.more_night_strong))
    SidePanel(
        title = stringResource(R.string.player_more),
        sections = listOfNotNull(
            PanelSection(
                null,
                listOfNotNull(
                    Choice("info", stringResource(R.string.more_info), if (infoShown) on else off),
                    statsShown?.let { Choice("stats", stringResource(R.string.stats_title), if (it) on else off) },
                    Choice("night", stringResource(R.string.more_night), nightName[nightLevel]),
                    skipSilence?.let { Choice("silence", stringResource(R.string.more_silence), if (it) on else off) },
                    engineLabel?.let { Choice("engine", it) },
                    dolbyOn?.let { Choice("dolby", stringResource(R.string.more_dolby_file), if (it) on else off) },
                    Choice("external", stringResource(R.string.more_external)),
                    Choice("report", stringResource(R.string.report_issue)),
                ),
            ),
            PanelSection(
                stringResource(R.string.more_delay, String.format(androidx.compose.ui.platform.LocalConfiguration.current.locales[0], "%+.2f", subtitleDelayMs / 1000.0)),
                listOf(
                    Choice("later", stringResource(R.string.more_delay_later)),
                    Choice("earlier", stringResource(R.string.more_delay_earlier)),
                    Choice("reset", stringResource(R.string.more_delay_reset)),
                ) + syncRows,
            ),
            PanelSection(
                stringResource(R.string.more_audio_delay, String.format(androidx.compose.ui.platform.LocalConfiguration.current.locales[0], "%+.2f", audioDelayMs / 1000.0)),
                listOf(
                    Choice("audio_later", stringResource(R.string.more_audio_later)),
                    Choice("audio_earlier", stringResource(R.string.more_audio_earlier)),
                    Choice("audio_reset", stringResource(R.string.more_delay_reset)),
                ),
            ),
            if (markRows.isEmpty()) null else PanelSection("IntroDB", markRows),
        ),
        // Matches no row, so the first one gets the focus.
        selected = "",
        onPick = { key ->
            when (key) {
                "info" -> onInfo()
                "stats" -> onStats()
                "night" -> onNight((nightLevel + 1) % nightName.size)
                "silence" -> onSilence()
                "external" -> onExternal()
                "report" -> onReport()
                "engine" -> onEngine()
                "dolby" -> onDolby()
                "later" -> onDelay(subtitleDelayMs + DELAY_STEP_MS)
                "earlier" -> onDelay(subtitleDelayMs - DELAY_STEP_MS)
                "reset" -> onDelay(0)
                "audio_later" -> onAudioDelay(audioDelayMs + AUDIO_STEP_MS)
                "audio_earlier" -> onAudioDelay(audioDelayMs - AUDIO_STEP_MS)
                "audio_reset" -> onAudioDelay(0)
                else -> if (key.startsWith("sync_")) onSync(key) else if (key.startsWith("mark_")) onMark(key)
            }
        },
    )
}

private const val DELAY_STEP_MS = 250L
private const val AUDIO_STEP_MS = 50

/**
 * The age rating, shown for a few seconds when a film or episode starts from the beginning, like a
 * broadcaster's content notice. Nothing shows for titles without a rating or when resuming.
 */
@androidx.compose.runtime.Composable
internal fun RatingNotice(request: PlayRequest, started: Boolean, modifier: Modifier = Modifier) {
    val rating = request.meta?.ageRating?.takeIf { it.isNotBlank() } ?: return
    if (request.startMs > 0) return
    var shown by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    // Once only, after the controls have gone.
    var done by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    LaunchedEffect(started) {
        if (!started || done) return@LaunchedEffect
        done = true
        shown = true
        try {
            kotlinx.coroutines.delay(RATING_NOTICE_MS)
        } finally {
            shown = false
        }
    }
    androidx.compose.animation.AnimatedVisibility(
        shown,
        modifier = modifier,
        enter = androidx.compose.animation.fadeIn(com.morivia.tv.design.railMotion()),
        exit = androidx.compose.animation.fadeOut(com.morivia.tv.design.railMotion()),
    ) {
        Row(
            Modifier.background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(12.dp)).padding(horizontal = 18.dp, vertical = 12.dp),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
        ) {
            Box(Modifier.width(4.dp).height(28.dp).background(com.morivia.tv.design.LocalMoriviaTheme.current.accent, RoundedCornerShape(2.dp)))
            androidx.compose.foundation.layout.Spacer(Modifier.width(14.dp))
            Column {
                BasicText(stringResource(R.string.player_rated, rating), style = MoriviaText.Body.copy(color = Color.White))
                request.meta.genres.take(3).takeIf { it.isNotEmpty() }?.let {
                    BasicText(it.joinToString(", "), style = MoriviaText.Small.copy(color = MoriviaColors.TextSecondary))
                }
            }
        }
    }
}

private const val RATING_NOTICE_MS = 6_000L

/** Notes where the end credits begin, when they come in the last half of the video. */
internal fun noteCredits(request: PlayRequest, segments: List<com.morivia.tv.data.SkipSegment>, durationMs: Long) {
    val id = request.videoId ?: return
    val start = segments.firstOrNull { it.kind == com.morivia.tv.data.SkipSegment.Kind.Outro && it.startMs > durationMs / 2 }?.startMs
    com.morivia.tv.data.EndCredits.note(id, start)
}

/**
 * Track rewatches, Semi-automatic: when a new run of something already watched starts, asks once whether Simkl
 * should count it again when it finishes. Not this time (or Back) leaves Simkl as it is.
 */
@Composable
internal fun SimklRewatchAsk(request: PlayRequest, started: Boolean) {
    val id = request.videoId ?: return
    if (!AppGraph.simkl.connected || AppGraph.settings.simklRewatch != com.morivia.tv.data.ProfileSettings.REWATCH_SEMI) return
    if (request.startMs > 0 || request.meta?.id?.startsWith("tt") != true) return
    var asked by androidx.compose.runtime.saveable.rememberSaveable(id) { androidx.compose.runtime.mutableStateOf(false) }
    if (asked || !started || !AppGraph.history.isWatched(id)) return
    com.morivia.tv.design.ChoiceDialog(
        stringResource(R.string.simkl_rewatch_ask),
        listOf(
            com.morivia.tv.design.Choice("yes", stringResource(R.string.simkl_rewatch_yes)),
            com.morivia.tv.design.Choice("no", stringResource(R.string.simkl_rewatch_no)),
        ),
        "no",
        mark = false,
        onPick = {
            AppGraph.simkl.chooseRewatch(id, it == "yes")
            asked = true
        },
        onDismiss = { asked = true },
    )
}
