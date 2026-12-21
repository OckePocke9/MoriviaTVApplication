package com.morivia.tv.main

import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.core.net.toUri
import com.morivia.tv.design.shadePicture
import com.morivia.tv.design.focusMotion
import androidx.compose.animation.fadeIn
import androidx.compose.animation.togetherWith
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.Tracks
import androidx.media3.common.text.Cue
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import com.morivia.tv.data.SourceHealth
import com.morivia.tv.data.AudioPick
import com.morivia.tv.data.Buffering
import com.morivia.tv.data.readAhead
import com.morivia.tv.data.PlaybackStats
import com.morivia.tv.data.audioOutputKey
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.FfmpegSubtitleExtractorsFactory
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.withFfmpegSubtitles
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.setSubtitleViewportSize
import io.github.anilbeesetti.nextlib.media3ext.renderer.subtitleDelayMilliseconds
import androidx.media3.ui.compose.PlayerSurface
import androidx.media3.ui.compose.modifiers.resizeWithContentScale
import androidx.media3.ui.compose.state.rememberPresentationState
import coil3.compose.AsyncImage
import kotlinx.coroutines.launch
import com.morivia.tv.design.Choice
import com.morivia.tv.data.SubtitleSync
import com.morivia.tv.data.MoriviaHttp
import com.morivia.tv.data.SpeechModel
import com.morivia.tv.AppGraph
import com.morivia.tv.R
import com.morivia.tv.design.ChoiceDialog
import com.morivia.tv.data.Diagnostics
import com.morivia.tv.data.AddonSubtitle
import com.morivia.tv.data.DebridException
import com.morivia.tv.data.TorrentException
import com.morivia.tv.data.TorrentPlayback
import com.morivia.tv.data.TorrentStatusLine
import com.morivia.tv.data.PlayRequest
import com.morivia.tv.data.SkipDatabase
import com.morivia.tv.data.Chapter
import com.morivia.tv.data.Chapters
import com.morivia.tv.data.chapterSegments
import com.morivia.tv.data.SkipSegment
import com.morivia.tv.data.ProfileSettings
import com.morivia.tv.data.MpvEngine
import com.morivia.tv.data.identity
import com.morivia.tv.data.DolbyVision
import com.morivia.tv.data.Languages
import com.morivia.tv.design.CapsuleButton
import com.morivia.tv.design.LocalMoriviaTheme
import com.morivia.tv.design.MoriviaColors
import com.morivia.tv.design.MoriviaIcons
import com.morivia.tv.design.MoriviaSpinner
import com.morivia.tv.design.MoriviaText
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import java.text.DateFormat
import java.util.Date

internal const val SEEK_MS = 10_000L
internal const val LONG_SEEK_MS = 30_000L
internal const val HIDE_AFTER_MS = 4_000L
internal const val UP_NEXT_SECONDS = 10
/** A file shorter than this is a clip or a source's error video, never the film or episode. */
internal const val CLIP_BELOW_MS = 3 * 60_000L
internal const val PAUSE_SCREEN_AFTER_MS = 5_000L
internal const val PRELOAD_BEFORE_END_MS = 150_000L
private const val TORRENT_READ_TIMEOUT_MS = 90_000

/** What Settings → Advanced shows about the video just played. */
private fun playbackReport(context: android.content.Context, request: PlayRequest, stats: PlaybackStats, output: VideoOutput): List<Pair<String, String>> {
    fun text(id: Int) = context.getString(id)
    val choices = AppGraph.settings.buffer
    return listOf(
        text(R.string.info_source) to request.stream.addon,
        text(R.string.advanced_model) to Diagnostics.device(),
        text(R.string.advanced_screen) to Diagnostics.screen(context),
        text(R.string.advanced_hdr) to Diagnostics.hdr(context).joinToString(", "),
        text(R.string.stats_video) to PlaybackStats.describeVideo(stats.video),
        text(R.string.stats_video_decoder) to stats.videoDecoder,
        text(R.string.playback_dolby) to output.decision,
        text(R.string.stats_audio) to PlaybackStats.describeAudio(stats.audio),
        text(R.string.stats_audio_decoder) to stats.audioDecoder,
        text(R.string.buffer_title) to "${choices.aheadSeconds} s · ${Buffering.memoryMb(context, choices)?.let { "$it MB" } ?: text(R.string.playback_language_auto)} · ${choices.connections}×",
        text(R.string.stats_first_frame) to if (stats.firstFrameMs >= 0) PlaybackStats.seconds(stats.firstFrameMs) else "",
        text(R.string.stats_stalls) to "${stats.rebuffers} · ${PlaybackStats.seconds(stats.rebufferMs)}",
        text(R.string.stats_dropped) to stats.droppedFrames.toString(),
    ).filter { it.second.isNotBlank() }
}

/** The panels that open from the player's buttons. */
internal enum class Panel { None, Subtitles, Audio, Speed, Aspect, Sources, Episodes, More, Party, Chapters }

/** How the picture fills the screen. */
internal enum class AspectMode(val label: Int, val scale: ContentScale, val zoom: Float = 1f) {
    Normal(R.string.player_normal, ContentScale.Fit),
    Stretch(R.string.aspect_stretch, ContentScale.FillBounds),
    FitWidth(R.string.aspect_fit_width, ContentScale.FillWidth),
    FitHeight(R.string.aspect_fit_height, ContentScale.FillHeight),
    Crop(R.string.aspect_crop, ContentScale.Crop),
    SlightZoom(R.string.aspect_slight_zoom, ContentScale.Fit, 1.12f),
    CinemaZoom(R.string.aspect_cinema_zoom, ContentScale.Fit, 1.33f),
}

/** The playback speeds Morivia offers. */
internal val SPEEDS = listOf(0.25f, 0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)

/**
 * Morivia's player: the video fills the screen and the remote plays, pauses and seeks.
 * With the controls hidden, Centre plays or pauses and Left and Right jump ten seconds.
 * With them shown, the bar seeks and the buttons open subtitles, audio, speed, picture, sources and episodes.
 */
@Composable
fun PlayerScreen() {
    val request = AppGraph.playing ?: return
    // Back from the player stands on this source in the list.
    androidx.compose.runtime.SideEffect { AppGraph.streams.played = request.stream }
    key(request) {
        val url = request.stream.url
        val own = AppGraph.debrid.ownTorrent(request.stream)
        if (own != null) DebridPlayer(request, request.stream.copy(url = null, infoHash = own)) else if (url != null) PlayWith(request, url, null) else if (request.stream.isUsenet) {
            DebridPlayer(request)
        } else if (request.stream.isTorrent) {
            // With a debrid account a torrent is only ever played through it; peer-to-peer needs the setting.
            when {
                AppGraph.debrid.resolving -> DebridPlayer(request)
                AppGraph.settings.p2pAllowed -> TorrentPlayer(request)
                else -> {
                    BackHandler { AppGraph.playing = null }
                    StartProblem(R.string.torrent_off)
                }
            }
        }
    }
}

/** The engine the viewer asked for. Watch parties stay on the standard player, which can keep in step. */
@Composable
private fun PlayWith(request: PlayRequest, url: String, torrent: TorrentPlayback?) {
    // A disc image: its film is played from inside it.
    if (torrent == null && com.morivia.tv.data.UdfReader.isDiscImage(url)) {
        DiscPlayer(request, url)
        return
    }
    val mpv = request.mpv ?: AppGraph.settings.usesMpv(request.meta)
    // A source MPV was slow to open earlier goes to the standard player at once, unless that one failed on it.
    val slow = remember { mpv && !request.standardFailed && request.stream.identity in MpvEngine.slowSources }
    LaunchedEffect(Unit) { if (slow) AppGraph.showNotice(R.string.notice_standard_player) }
    // Decided once, so joining or leaving a party does not restart the video.
    // Locked (ClearKey) streams open only in the standard player.
    val use = remember { mpv && !slow && MpvEngine.supported && AppGraph.party.code == null && request.stream.clearKey == null }
    if (use) MpvContent(request, url, torrent) else PlayerContent(request, url, torrent)
}

@OptIn(UnstableApi::class)
@Composable
private fun PlayerContent(request: PlayRequest, url: String, torrent: TorrentPlayback?) {
    val context = LocalContext.current
    val resources = androidx.compose.ui.platform.LocalResources.current
    val view = LocalView.current

    val timing = remember { SubtitleTiming() }
    val tap = remember { AudioTap() }
    val audioTiming = remember {
        AppGraph.settings.useOutput(audioOutputKey(context))
        AudioTiming().apply { delayMs = AppGraph.settings.audioDelayMs.toLong() }
    }
    // Set when the video was handed over early, so leaving does not write the older position back.
    val movedOn = remember { booleanArrayOf(false) }
    var recommendationsDismissed by remember { mutableStateOf(false) }
    val stats = remember { PlaybackStats() }
    // A file the viewer set to play without Dolby Vision gets only its HDR10 base layer.
    val withoutDolby = remember { AppGraph.settings.withoutDolby(request.stream.identity) }
    val videoOutput = remember {
        AppGraph.settings.let { VideoOutput(if (withoutDolby) DolbyVision.BASE else it.dolbyVision, it.convertProfile5, it.dropHdr10Plus) }
    }
    var statsShown by remember { mutableStateOf(false) }
    // Pictures for the place jumped to, for films that are one file on the web.
    val frames = remember { if (request.meta != null && torrent == null) FrameReader.forUrl(url, request.stream.headers) else null }
    // Reads a film ahead onto the disk, when the profile keeps films there.
    val ahead = remember { arrayOfNulls<com.morivia.tv.data.ReadAhead>(1) }
    // Until the film first plays, a server that does not answer is given up on quickly, so the other player
    // (or the viewer) can try at once instead of waiting most of a minute.
    val opened = remember { booleanArrayOf(false) }
    val player = remember {
        val http = DefaultHttpDataSource.Factory()
            .setConnectTimeoutMs(OPEN_CONNECT_TIMEOUT_MS)
            .setUserAgent(com.morivia.tv.data.MoriviaHttp.USER_AGENT)
            .setAllowCrossProtocolRedirects(true)
            .setDefaultRequestProperties(request.stream.headers)
        // A torrent answers as the pieces arrive, which can take much longer than a web server.
        if (torrent != null) http.setReadTimeoutMs(TORRENT_READ_TIMEOUT_MS)
        val profile = AppGraph.settings
        val output = AudioOutput(
            profile.audioDecoders, profile.downmix, profile.centerLevel, profile.lfeLevel, profile.keepMixVolume,
            passthrough = profile.passthrough && !request.decodedAudio,
        )
        val choices = profile.buffer
        // A film or episode can use several connections and the disk; other videos and torrents are read as they are.
        val network = Buffering.source(context, choices, url, onDemand = request.meta != null && torrent == null, http)
        val data = DefaultDataSource.Factory(context, network)
        ahead[0] = Buffering.readAhead(context, choices, url, onDemand = request.meta != null && torrent == null, http)
        val renderers = MoriviaRenderers(context, timing, audioTiming, output, videoOutput, tap, styledSubtitles = AppGraph.settings.assStyles)
        ExoPlayer.Builder(context, renderers)
            // Subtitle formats with their own styling are passed on whole for libass, unless the viewer wants
            // them as plain words in their own style.
            .setMediaSourceFactory(
                (
                    if (AppGraph.settings.assStyles) DefaultMediaSourceFactory(data, FfmpegSubtitleExtractorsFactory(DefaultExtractorsFactory())).withFfmpegSubtitles(data)
                    else DefaultMediaSourceFactory(data, DefaultExtractorsFactory())
                ).let { factory -> request.stream.clearKey?.let { key -> factory.setDrmSessionManagerProvider { clearKeyManager(key, http) } } ?: factory }
                    .setLoadErrorHandlingPolicy(object : androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy() {
                        override fun getRetryDelayMsFor(info: androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo): Long =
                            if (!opened[0] && info.errorCount > OPEN_RETRIES) C.TIME_UNSET else super.getRetryDelayMsFor(info)
                    }),
            )
            .apply {
                Buffering.loadControl(context, choices)?.let { setLoadControl(it) }
                // The picture goes straight through the hardware, for TVs that stutter otherwise.
                if (AppGraph.settings.tunneling) {
                    setTrackSelector(DefaultTrackSelector(context).apply { setParameters(buildUponParameters().setTunnelingEnabled(true)) })
                }
            }
            .build()
            .apply {
                // The TV keeps its own frame rate: the player asks for no change of its own either.
                videoChangeFrameRateStrategy = C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF
                val screen = resources.displayMetrics
                setSubtitleViewportSize(screen.widthPixels, screen.heightPixels)
                // "Into the video": libass draws at the video's own size, as if the words were part of the picture.
                if (AppGraph.settings.assIntoVideo) {
                    addListener(object : Player.Listener {
                        override fun onVideoSizeChanged(videoSize: VideoSize) {
                            if (videoSize.width > 0 && videoSize.height > 0) setSubtitleViewportSize(videoSize.width, videoSize.height)
                        }
                    })
                }
                addAnalyticsListener(stats)
                // The profile's languages: audio first, then subtitles (on in that language, off, or as the video says).
                val settings = AppGraph.settings
                val params = trackSelectionParameters.buildUpon()
                wantedLanguage(settings.audioLanguage)?.let { params.setPreferredAudioLanguage(it) }
                if (settings.maxAudioChannels > 0) params.setMaxAudioChannelCount(settings.maxAudioChannels)
                when (settings.subtitleLanguage) {
                    ProfileSettings.LANGUAGE_AUTO -> Unit
                    ProfileSettings.LANGUAGE_OFF -> params.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                    else -> {
                        val languages = listOfNotNull(wantedLanguage(settings.subtitleLanguage), wantedLanguage(settings.secondSubtitleLanguage))
                        // Only these languages turn on by themselves, never the video's own choice in some other language.
                        params.setPreferredTextLanguages(*languages.toTypedArray()).setSelectUndeterminedTextLanguage(false)
                            .setIgnoredTextSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                    }
                }
                trackSelectionParameters = params.build()
                setMediaItem(playingItem(url, request).build(), request.startMs)
                // With the TV's mode to change, the sound waits until it has, so the change is never heard.
                // The film loads and shows its first picture paused and silent behind the cover; it starts playing
                // once, when the cover goes.
                volume = 0f
                prepare()
                playWhenReady = false
            }
    }

    val readyAt = remember { longArrayOf(-1L) }
    var playing by remember { mutableStateOf(false) }
    /** Whether the viewer wants it playing: true while it buffers after a jump, so the button shows Pause then. */
    var going by remember { mutableStateOf(true) }
    var buffering by remember { mutableStateOf(true) }
    var started by remember { mutableStateOf(false) }
    // The loading screen stays until the film's first picture is really on the screen, never over a black one.
    var pictured by remember { mutableStateOf(false) }
    var firstFrame by remember { mutableStateOf(false) }
    var coverDone by remember { mutableStateOf(false) }
    val shownAt = remember { longArrayOf(0L) }
    // An HDR film's first pictures come out in plain colours until the decoder has read its colour details; the
    // loading screen stays over them until the colours are right, so they never change in view.
    LaunchedEffect(firstFrame) {
        if (!firstFrame) return@LaunchedEffect
        val colour = player.videoFormat?.colorInfo
        val hdr = colour != null && (colour.colorTransfer == C.COLOR_TRANSFER_ST2084 || colour.colorTransfer == C.COLOR_TRANSFER_HLG || colour.colorSpace == C.COLOR_SPACE_BT2020)
        // Every film's first pictures can still change colour as the decoder settles; HDR ones take longer.
        kotlinx.coroutines.delay(if (hdr) HDR_SETTLE_MS else SDR_SETTLE_MS)
        // All the loading is done behind the cover: the film is playing with a little in hand before it is shown.
        kotlinx.coroutines.withTimeoutOrNull(READY_WAIT_MS) {
            while (player.totalBufferedDuration < READY_AHEAD_MS) kotlinx.coroutines.delay(50)
        }
        // The first moment of playing, while the picture and sound settle into step, still happens silently
        // behind the cover, so the film is already running evenly when it is seen.
        // The sound can take a few seconds to start on a TV or receiver that is handed it undecoded, and the
        // picture waits for it, so the film is only shown once it has really been running for a moment.
        val from = player.currentPosition
        player.play()
        kotlinx.coroutines.withTimeoutOrNull(RUN_IN_WAIT_MS) {
            while (player.currentPosition - from < 40) kotlinx.coroutines.delay(20)
            val moving = player.currentPosition
            while (player.currentPosition - moving < RUN_IN_MS) kotlinx.coroutines.delay(20)
        }
        // The cover's own spinner goes first, so it is never seen over the film as the cover fades.
        coverDone = true
        kotlinx.coroutines.delay(COVER_SPINNER_OUT_MS.toLong())
        shownAt[0] = android.os.SystemClock.uptimeMillis()
        pictured = true
        if (!(AppGraph.settings.matchFrameRate || AppGraph.settings.matchResolution)) {
            val sound = androidx.compose.animation.core.Animatable(0f)
            sound.animateTo(1f, tween(SOUND_IN_MS)) { player.volume = value }
        }
    }
    var failed by remember { mutableStateOf(false) }
    // "Report issue" is open, from the More panel or the error message.
    var reporting by remember { mutableStateOf(false) }
    var errorText by remember { mutableStateOf<String?>(null) }
    var position by remember { mutableLongStateOf(request.startMs) }
    val seekTarget = remember { longArrayOf(-1L) }
    val seekScope = androidx.compose.runtime.rememberCoroutineScope()
    var seekJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var duration by remember { mutableLongStateOf(0L) }
    // A film starts clean: the controls come up only when the viewer asks for them.
    var controls by remember { mutableStateOf(false) }
    // The remote stays quiet over the picture and ticks again once the controls are up.
    androidx.compose.runtime.SideEffect { com.morivia.tv.design.NavigationSounds.playerControls = controls }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { com.morivia.tv.design.NavigationSounds.playerControls = false } }
    var touch by remember { mutableIntStateOf(0) }
    var panel by remember { mutableStateOf(Panel.None) }
    var lastPanel by remember { mutableStateOf(Panel.None) }
    var tracks by remember { mutableStateOf(Tracks.EMPTY) }
    var audioChecked by remember { mutableStateOf(false) }
    var cues by remember { mutableStateOf<List<Cue>>(emptyList()) }
    var aspect by remember { mutableStateOf(AspectMode.Normal) }
    var speed by remember { mutableFloatStateOf(1f) }
    var addonSubtitles by remember { mutableStateOf<List<AddonSubtitle>>(emptyList()) }
    var subtitlesLoading by remember { mutableStateOf(false) }
    var chosenAddonSubtitle by remember { mutableStateOf<AddonSubtitle?>(null) }
    var sync by remember { mutableStateOf<SubtitleSyncJob?>(null) }
    // Syncing to a line: where the video was when the viewer heard it, and the file's lines to pick from.
    var lineHeardAt by remember { mutableStateOf<Long?>(null) }
    var fileLines by remember { mutableStateOf<List<Pair<Long, String>>?>(null) }
    var introFrom by remember(request.video?.id) { mutableStateOf<Long?>(null) }
    val scope = rememberCoroutineScope()
    var pendingSubtitleId by remember { mutableStateOf<String?>(null) }
    var autoSubtitleDone by remember { mutableStateOf(false) }
    var ended by remember { mutableStateOf(false) }
    var infoShown by remember { mutableStateOf(false) }
    var subtitleDelay by remember { mutableLongStateOf(0L) }
    var pauseScreen by remember { mutableStateOf(false) }
    var segments by remember { mutableStateOf<List<SkipSegment>>(emptyList()) }
    var chapters by remember { mutableStateOf<List<Chapter>>(emptyList()) }
    var skipped by remember { mutableStateOf<Set<SkipSegment>>(emptySet()) }
    val segment = segments.firstOrNull { position >= it.startMs && position < it.endMs - 1_500 }
    val skipFocus = remember { FocusRequester() }
    val night = remember { NightMode() }
    var peers by remember { mutableStateOf<TorrentStatusLine?>(null) }
    var upNextCancelled by remember { mutableStateOf(false) }
    var countdown by remember { mutableIntStateOf(UP_NEXT_SECONDS) }

    DisposableEffect(player) {
        var restarted = false
        val listener = object : Player.Listener {
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                going = playWhenReady
            }

            override fun onRenderedFirstFrame() { firstFrame = true }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playing = isPlaying
                player.report(if (isPlaying) "start" else "pause", request)
            }

            override fun onPlaybackStateChanged(state: Int) {
                buffering = state == Player.STATE_BUFFERING
                if (state == Player.STATE_READY) {
                    // The link that works is the one to keep.
                    val video = request.videoId
                    val title = request.meta?.id
                    if (!started && video != null && title != null) AppGraph.settings.rememberStart(video, title, request.stream)
                    if (!started) player.startAtSameShare(request)
                    if (!started) ahead[0]?.from(player.share())
                    if (!started) readyAt[0] = player.currentPosition
                    opened[0] = true
                    started = true
                    SourceHealth.worked(request.stream.addon)
                }
                // A shorter file than the one watched before: start it over instead of ending at once.
                if (state == Player.STATE_ENDED && !restarted && request.startMs > 0 && player.duration in 1..request.startMs) {
                    restarted = true
                    player.seekTo(0)
                    return
                }
                ended = state == Player.STATE_ENDED
                if (ended) {
                    controls = true
                    player.remember(request)
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                // Sound the TV or receiver would not take undecoded is decoded here instead, from the same place.
                if (AppGraph.settings.passthrough && !request.decodedAudio && error.errorCode in AUDIO_OUTPUT_ERRORS) {
                    AppGraph.playing = request.copy(
                        decodedAudio = true, auto = false,
                        startMs = if (started) player.currentPosition else request.startMs,
                        startLengthMs = if (started) 0L else request.startLengthMs,
                    )
                    return
                }
                // A source that will not start here gets one go in MPV before another source is tried.
                if (!started && AppGraph.settings.mpvOnFail && request.mpv != false && MpvEngine.supported &&
                    request.stream.clearKey == null && AppGraph.party.code == null
                ) {
                    AppGraph.playing = request.copy(mpv = true, standardFailed = true)
                    return
                }
                if (!started && tryAnotherSource(request)) return
                errorText = error.errorCodeName
                failed = true
                controls = true
            }

            override fun onTracksChanged(current: Tracks) {
                tracks = current
                // Dolby Vision profile 5 has no normal picture inside: without Dolby Vision on the screen its colours come
                // out green and purple, so MPV takes over and rebuilds them, unless the viewer chose otherwise.
                // MPV cannot open protected streams, so those stay here.
                if (!request.reshapeDolbyVision && request.stream.clearKey == null && profile5Elsewhere(current, context)) {
                    AppGraph.playing = request.copy(
                        mpv = true, reshapeDolbyVision = true, auto = false,
                        startMs = if (started) player.currentPosition else request.startMs,
                        startLengthMs = if (started) 0L else request.startLengthMs,
                    )
                    return
                }
                if (!audioChecked) audioChecked = player.avoidSideAudio(current)
                // An add-on subtitle was just added to the video: turn it on once its track exists.
                val wanted = pendingSubtitleId ?: return
                for (group in current.groups) {
                    if (group.type != C.TRACK_TYPE_TEXT) continue
                    for (i in 0 until group.length) {
                        if (group.getTrackFormat(i).id?.contains(wanted) == true) {
                            pendingSubtitleId = null
                            player.selectTrack(group, i)
                            return
                        }
                    }
                }
            }

            override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
                if (reason == Player.DISCONTINUITY_REASON_SEEK) ahead[0]?.from(player.share())
            }

            override fun onCues(cueGroup: CueGroup) {
                cues = cueGroup.cues
            }
        }
        player.addListener(listener)
        view.keepScreenOn = true
        onDispose {
            view.keepScreenOn = false
            if (started) {
                // Kept for Settings → Advanced, and the address for its speed test (in memory only).
                Diagnostics.savePlayback(context, playbackReport(context, request, stats, videoOutput))
                if (request.meta != null && torrent == null) AppGraph.lastStream = url to request.stream.headers
            }
            if (!movedOn[0]) player.remember(request)
            player.report("stop", request)
            player.removeListener(listener)
            ahead[0]?.close()
            frames?.close()
            player.release()
        }
    }

    // A source Morivia picked itself gets a set time to start before the next one is tried.
    LaunchedEffect(player) {
        if (!request.auto) return@LaunchedEffect
        val seconds = AppGraph.settings.rules.startSeconds
        delay(1000L * if (torrent != null) maxOf(seconds, 60) else seconds)
        if (!started && !failed) tryAnotherSource(request)
    }

    // The time and the bar follow the video twice a second.
    LaunchedEffect(player) {
        var ticks = 0
        while (true) {
            position = seekTarget[0].takeIf { it >= 0 } ?: player.currentPosition
            if (torrent != null && !started) peers = torrent.status()
            duration = player.duration.takeIf { it > 0 } ?: 0L
            // Saved every few seconds, so a switched-off TV loses almost nothing.
            if (++ticks % 10 == 0) player.remember(request)
            // Near the end of an episode, the next one's sources are asked for already.
            val following = request.nextVideo
            val show = request.meta
            if (following != null && show != null && duration > 0 && position > 0 && duration - position < PRELOAD_BEFORE_END_MS &&
                AppGraph.settings.rules.preloadNext
            ) {
                AppGraph.streams.preload(show, following)
            }
            delay(500)
        }
    }

    // Subtitles from every add-on that has them for this title or episode.
    LaunchedEffect(request.videoId) {
        val type = request.type ?: return@LaunchedEffect
        val id = request.videoId ?: return@LaunchedEffect
        val store = AppGraph.addons
        val sources = store.addons.filter { it.serves("subtitles", type, id) }
        if (sources.isEmpty()) return@LaunchedEffect
        subtitlesLoading = true
        addonSubtitles = coroutineScope {
            sources.map { addon -> async { runCatching { store.subtitles(addon, type, id) }.getOrDefault(emptyList()) } }
                .awaitAll()
                .flatten()
                .distinctBy { it.url }
        }.let { found -> com.morivia.tv.data.SubtitleArchives.unpack(context, com.morivia.tv.data.preferredSubtitles(found, AppGraph.settings)) }
        subtitlesLoading = false
    }

    // Controls fade out a few seconds after the last key press while the video plays.
    LaunchedEffect(controls, touch, playing, panel) {
        if (controls && playing && !failed && panel == Panel.None) {
            delay(HIDE_AFTER_MS)
            controls = false
        }
    }

    val rootFocus = remember { FocusRequester() }
    var rootFocused by remember { mutableStateOf(false) }
    val barFocus = remember { FocusRequester() }
    val playFocus = remember { FocusRequester() }
    val retryFocus = remember { FocusRequester() }
    val buttonFocus = remember { Panel.entries.associateWith { FocusRequester() } }

    // Where focus goes: the bar when the controls appear, the button that opened a panel when it closes,
    // the player itself when the controls hide, and Try again when the source fails.
    LaunchedEffect(controls, panel, failed, started, segment) {
        runCatching {
            when {
                panel != Panel.None -> Unit
                failed -> retryFocus.requestFocus()
                !controls && started && segment != null -> skipFocus.requestFocus()
                !controls || !started -> rootFocus.requestFocus()
                lastPanel != Panel.None -> {
                    buttonFocus.getValue(lastPanel).requestFocus()
                    lastPanel = Panel.None
                }
                else -> {
                    barFocus.requestFocus()
                    // Again once the bar has surely been laid out: right after the controls appear the first try
                    // can miss, and then Down never reaches the buttons.
                    withFrameNanos { }
                    withFrameNanos { }
                    barFocus.requestFocus()
                }
            }
        }
    }

    fun show() {
        controls = true
        touch++
    }

    // Quick presses add up: the bar moves at once and the film jumps once, when the presses stop, instead of
    // loading again at every step.
    fun seek(by: Long) {
        val end = if (duration > 0) duration else Long.MAX_VALUE
        val from = seekTarget[0].takeIf { it >= 0 } ?: player.currentPosition
        val target = (from + by).coerceIn(0L, end)
        seekTarget[0] = target
        position = target
        show()
        seekJob?.cancel()
        seekJob = seekScope.launch {
            kotlinx.coroutines.delay(SEEK_SETTLE_MS)
            player.seekTo(target)
            seekTarget[0] = -1L
            position = player.currentPosition
            announceToParty(request, player)
        }
    }

    // Leaving with the remote's Home key, without backing out of the film, pauses it where it is, so it waits
    // there to be picked up again.
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val watcher = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP) {
                if (player.playWhenReady) {
                    player.pause()
                    player.remember(request)
                }
            }
        }
        lifecycle.addObserver(watcher)
        onDispose { lifecycle.removeObserver(watcher) }
    }

    fun togglePlay() {
        // While it buffers after a jump it is still meant to play, so OK pauses it then.
        if (player.playWhenReady && player.playbackState != Player.STATE_ENDED) player.pause() else player.play()
        announceToParty(request, player)
        show()
    }

    /** Whether the open panel came from the remote's audio or subtitle key while the controls were hidden. */
    var fromRemoteKey by remember { mutableStateOf(false) }

    fun open(which: Panel) {
        panel = which
        lastPanel = which
        touch++
    }

    fun closePanel() {
        panel = Panel.None
        touch++
        // A panel the remote's own key opened over the picture goes back to the picture.
        if (fromRemoteKey) {
            fromRemoteKey = false
            controls = false
        }
    }

    LaunchedEffect(started) {
        if (started && request.openParty && AppGraph.party.available) { show(); open(Panel.Party) }
    }

    fun chooseAddonSubtitle(sub: AddonSubtitle) {
        val configId = "morivia-sub-${sub.url.hashCode()}"
        chosenAddonSubtitle = sub
        val already = tracks.groups.firstOrNull { g ->
            g.type == C.TRACK_TYPE_TEXT && (0 until g.length).any { g.getTrackFormat(it).id?.contains(configId) == true }
        }
        if (already != null) {
            val index = (0 until already.length).first { already.getTrackFormat(it).id?.contains(configId) == true }
            player.selectTrack(already, index)
            return
        }
        // Add the file to the video and pick it up where the video is now.
        val item = playingItem(url, request)
            .setSubtitleConfigurations(
                listOf(
                    MediaItem.SubtitleConfiguration.Builder(sub.url.toUri())
                        .setId(configId)
                        .setMimeType(sub.mimeType)
                        .setLanguage(sub.lang)
                        .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                        .build(),
                ),
            )
            .build()
        pendingSubtitleId = configId
        player.setMediaItem(item, player.currentPosition)
        player.prepare()
    }

    // Handed over from MPV, which could not draw its subtitle track smoothly: the same track is shown here.
    LaunchedEffect(tracks, started) {
        val pick = request.subtitlePick ?: return@LaunchedEffect
        if (autoSubtitleDone || !started) return@LaunchedEffect
        val own = tracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }
            .flatMap { g -> (0 until g.length).map { g to it } }
            .filter { (g, i) -> g.getTrackFormat(i).id?.contains("morivia-sub") != true }
        if (own.isEmpty()) return@LaunchedEffect
        autoSubtitleDone = true
        val at = pick.among(own.map { (g, i) -> g.getTrackFormat(i).let { it.language to isPictureSubtitle(it) } }) ?: return@LaunchedEffect
        val (group, index) = own[at]
        if (group.isTrackSupported(index)) player.selectTrack(group, index)
    }

    // With a subtitle language chosen in Settings, take the first add-on file in it. The video's own track
    // in that language stays when there is no such file, or when add-on files are not wanted first.
    LaunchedEffect(subtitlesLoading, tracks, started) {
        val wanted = wantedLanguage(AppGraph.settings.subtitleLanguage)
        if (autoSubtitleDone || request.subtitlePick != null || wanted == null || !started || subtitlesLoading) return@LaunchedEffect
        autoSubtitleDone = true
        val heard = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO && it.isSelected }
            .flatMap { g -> (0 until g.length).filter { g.isTrackSelected(it) }.map { g.getTrackFormat(it).language } }
            .firstOrNull()
        // Sound already in the subtitle language: only the words the video forces on, if it has any.
        if (AppGraph.settings.forcedSubtitles && heard != null && Languages.matches(heard, wanted)) {
            val forced = tracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }
                .flatMap { g -> (0 until g.length).map { g to it } }
                .firstOrNull { (g, i) ->
                    val f = g.getTrackFormat(i)
                    g.isTrackSupported(i) && f.selectionFlags and C.SELECTION_FLAG_FORCED != 0 && Languages.matches(f.language.orEmpty(), wanted)
                }
            if (forced != null) player.selectTrack(forced.first, forced.second) else player.subtitlesOff()
            return@LaunchedEffect
        }
        // The first choice from the video or an add-on, otherwise the second one the same way.
        for (language in listOfNotNull(wanted, wantedLanguage(AppGraph.settings.secondSubtitleLanguage))) {
            val inVideo = tracks.groups.any { g ->
                g.type == C.TRACK_TYPE_TEXT && (0 until g.length).any { Languages.matches(g.getTrackFormat(it).language, language) }
            }
            if (inVideo && !AppGraph.settings.addonSubtitlesFirst) return@LaunchedEffect
            val file = addonSubtitles.firstOrNull { Languages.matches(it.lang, language) }
            if (file != null) chooseAddonSubtitle(file)
            if (file != null || inVideo) return@LaunchedEffect
        }
        // Neither language anywhere: the track the video marks as its own choice is shown when it states no language,
        // as on home-made files. One in some other language stays off.
        val texts = tracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }
        if (texts.none { it.isSelected }) {
            texts.flatMap { g -> (0 until g.length).map { g to it } }
                .firstOrNull { (g, i) ->
                    val f = g.getTrackFormat(i)
                    g.isTrackSupported(i) && f.selectionFlags and C.SELECTION_FLAG_DEFAULT != 0 && Languages.unstated(f.language)
                }
                ?.let { (g, i) -> player.selectTrack(g, i) }
        }
    }

    fun applySubtitleDelay(ms: Long) {
        subtitleDelay = ms
        timing.delayMs = ms
        player.subtitleDelayMilliseconds = ms
        // Reading the same spot again makes the new timing show at once.
        player.seekTo(player.currentPosition)
    }

    /** The video's own text subtitle, which an add-on's file can be compared with. */
    fun builtInSubtitle(): Pair<Tracks.Group, Int>? = tracks.groups
        .filter { it.type == C.TRACK_TYPE_TEXT }
        .flatMap { group -> (0 until group.length).map { group to it } }
        .filter { (group, index) -> group.isTrackSupported(index) && group.getTrackFormat(index).id?.contains("morivia-sub-") != true }
        .minByOrNull { (group, index) -> if (group.getTrackFormat(index).selectionFlags and C.SELECTION_FLAG_FORCED != 0) 1 else 0 }

    fun stopSync() {
        sync?.abandoned = true
        sync = null
    }

    // Matches an add-on's subtitle file to the film once by itself, when the profile asks for it:
    // against the video's own subtitles when it has some, otherwise against the speech.
    val autoSynced = remember { HashSet<String>() }
    LaunchedEffect(started, chosenAddonSubtitle) {
        val file = chosenAddonSubtitle ?: return@LaunchedEffect
        if (!started || !AppGraph.settings.autoSyncSubtitles || file.url in autoSynced || sync != null) return@LaunchedEffect
        delay(AUTO_SYNC_AFTER_MS)
        if (sync != null || chosenAddonSubtitle != file) return@LaunchedEffect
        autoSynced += file.url
        sync = SubtitleSyncJob(if (builtInSubtitle() != null) SyncKind.BuiltIn else SyncKind.Speech)
    }

    LaunchedEffect(sync) {
        val job = sync ?: return@LaunchedEffect
        val file = chosenAddonSubtitle ?: return@LaunchedEffect
        val fileCues = job.cues(file.url)
        var problem = R.string.sync_sub_failed
        var found: Long? = null
        if (fileCues == null) {
            problem = R.string.sync_sub_no_file
        } else if (job.kind == SyncKind.Speech) {
            if (!tap.decoded) {
                problem = R.string.sync_sub_passthrough
            } else {
                if (!SpeechModel.ready(context.filesDir)) job.state = SyncState.Downloading
                if (!SpeechModel.fetch(context.filesDir, MoriviaHttp.client)) {
                    problem = R.string.sync_sub_no_model
                } else {
                    runCatching { SpeechListener(context.filesDir, job) }.getOrNull()?.use { listener ->
                        tap.listener = listener::feed
                        try {
                            // The speech is heard at its own time in the video, the same clock the picture and the
                            // subtitles keep; the sound delay only moves the sound to the lips, so it plays no part here.
                            found = job.compare(fileCues) { !ended && tap.decoded }
                        } finally {
                            tap.listener = null
                        }
                    }
                }
            }
        } else {
            val builtIn = builtInSubtitle()
            if (builtIn != null) {
                val before = subtitleDelay
                applySubtitleDelay(0)
                player.selectTrack(builtIn.first, builtIn.second)
                try {
                    coroutineScope {
                        val watching = launch {
                            while (true) {
                                if (player.isPlaying) job.add(player.currentPosition.toDouble(), if (cues.isEmpty()) 0f else 1f)
                                delay(SubtitleSync.STEP_MS)
                            }
                        }
                        found = job.compare(fileCues) { !ended }
                        watching.cancel()
                    }
                } finally {
                    if (!job.abandoned) {
                        chooseAddonSubtitle(file)
                        if (found == null) applySubtitleDelay(before)
                    }
                }
            }
        }
        val delayFound = found
        if (delayFound != null) {
            applySubtitleDelay(delayFound)
            job.state = SyncState.Done(delayFound)
        } else {
            job.state = SyncState.Failed(problem)
        }
        delay(6000)
        sync = null
    }

    // Night mode and silence skipping follow the profile's choice.
    val nightLevel = AppGraph.settings.nightLevel
    val skipSilence = AppGraph.settings.skipSilence
    LaunchedEffect(player, nightLevel, started) { night.set(player.audioSessionId, nightLevel) }
    LaunchedEffect(player, skipSilence) { player.skipSilenceEnabled = skipSilence }
    val boost = remember { VolumeBoost() }
    val boostLevel = AppGraph.settings.volumeBoost
    LaunchedEffect(player, boostLevel, started) { boost.set(player.audioSessionId, boostLevel) }

    // The TV's refresh rate and picture size follow the video when the profile asks for it.
    val meter = remember(player) { FrameRateMeter() }
    DisposableEffect(player) {
        player.setVideoFrameMetadataListener(meter)
        onDispose { player.clearVideoFrameMetadataListener(meter) }
    }
    // The mode changes once, while the source still loads, before the film is seen or heard; never during it.
    // The screen first fades to black, so the TV's own moment of black while it changes mode falls inside ours
    // and is not seen as a blink; then it fades back in.
    var displayReady by remember { mutableStateOf(!(AppGraph.settings.matchFrameRate || AppGraph.settings.matchResolution)) }
    val modeShade = remember { androidx.compose.animation.core.Animatable(0f) }
    val modeChanged = remember { booleanArrayOf(false) }
    val leaveScope = androidx.compose.runtime.rememberCoroutineScope()
    var leaving by remember { mutableStateOf(false) }
    // Leaving a film the TV changed mode for: the sound stops, the screen fades to black, the TV changes back while
    // it is black, and only then does the source list fade in, so the TV's own black is never seen as a blink.
    // Leaving any film: the sound fades out with the picture to black, then the page behind fades in.
    fun leave() {
        if (leaving) return
        leaving = true
        leaveScope.launch {
            val from = player.volume
            launch { androidx.compose.animation.core.Animatable(from).animateTo(0f, tween(MODE_SHADE_MS)) { player.volume = value } }
            modeShade.animateTo(1f, tween(MODE_SHADE_MS, easing = androidx.compose.animation.core.FastOutSlowInEasing))
            player.pause()
            if (modeChanged[0]) restoreDisplay(context)
            modeChanged[0] = false
            com.morivia.tv.design.ScreenLeave.run(through = true) { AppGraph.playing = null }
        }
    }
    // Once it may decide, it stays so: a change of tracks during the switch must not stop it halfway, in black.
    var decide by remember { mutableStateOf(false) }
    // Decided once the source is ready: changing mode while it still opens can leave the video stuck.
    if (!decide && !displayReady && (started || failed)) decide = true
    LaunchedEffect(decide) {
        if (!decide) return@LaunchedEffect
        try {
        val video = player.videoFormat ?: tracks.groups.firstOrNull { it.type == C.TRACK_TYPE_VIDEO }?.getTrackFormat(0)
        var rate = video?.frameRate?.takeIf { it > 0 } ?: 0f
        // A file that does not state its frame rate plays silently for a moment, unseen, to measure it.
        if (rate <= 0f && AppGraph.settings.matchFrameRate) {
            kotlinx.coroutines.withTimeoutOrNull(RATE_MEASURE_MS) { androidx.compose.runtime.snapshotFlow { meter.rate }.first { it > 0f } }
            rate = meter.rate
        }
        val height = video?.height?.coerceAtLeast(0) ?: 0
        val changes = displayModeFor(context, rate, height) != null
        if (changes) {
            modeShade.animateTo(1f, tween(MODE_SHADE_MS))
            modeChanged[0] = switchDisplayFor(context, rate, height)
        }
        // The loading screen comes back while the source goes on loading.
        if (changes) launch { modeShade.animateTo(0f, tween(MODE_SHADE_MS * 2)) }
        androidx.compose.runtime.snapshotFlow { started || failed }.first { it }
        // What played unseen is played again, from where the film was to start.
        val from = readyAt[0]
        if (from >= 0 && player.currentPosition - from > 250) player.seekTo(from)
        } finally {
            // Whatever happens, the screen never stays black and the sound comes back.
            displayReady = true
            if (modeShade.value > 0f) leaveScope.launch { modeShade.animateTo(0f, tween(MODE_SHADE_MS * 2)) }
        }
        val fade = androidx.compose.animation.core.Animatable(0f)
        fade.animateTo(1f, tween(SOUND_IN_MS)) { player.volume = value }
    }
    // A media session: Bluetooth remotes, headsets and the TV system reach the player through it.
    DisposableEffect(player) {
        val session = runCatching {
            androidx.media3.session.MediaSession.Builder(context, player).setId("morivia_${System.nanoTime()}").build()
        }.getOrNull()
        onDispose { session?.release() }
    }
    DisposableEffect(player) {
        onDispose {
            // The sound stops before the TV changes mode back, so the change is not heard as a crack.
            player.volume = 0f
            night.release()
            boost.release()
            matchDisplay(context, 0f)
        }
    }

    // The file's own chapters, read once it plays so they never hold up the start.
    LaunchedEffect(url, started) {
        if (started && chapters.isEmpty()) chapters = Chapters.read(url, request.stream.headers)
    }
    // Intro, recap and credits times: the public databases, and the file's chapter names for the rest.
    var databaseSegments by remember { mutableStateOf<List<SkipSegment>>(emptyList()) }
    LaunchedEffect(request.videoId, duration > 0) {
        val meta = request.meta ?: return@LaunchedEffect
        val video = request.video ?: return@LaunchedEffect
        if (duration > 0) databaseSegments = SkipDatabase.segments(meta, video, duration, AppGraph.settings.animeSkipId)
    }
    LaunchedEffect(databaseSegments, chapters, duration > 0) {
        val named = chapterSegments(chapters, duration).filter { part -> databaseSegments.none { it.kind == part.kind } }
        segments = databaseSegments + named
        noteCredits(request, segments, duration)
    }
    LaunchedEffect(segment, started) {
        val part = segment ?: return@LaunchedEffect
        if (started && AppGraph.settings.skipsAutomatically(part.kind) && part !in skipped) {
            skipped = skipped + part
            player.seekTo(part.endMs)
        }
    }

    // A while into a pause the picture dims and shows what is being watched.
    LaunchedEffect(playing, touch, panel, buffering) {
        pauseScreen = false
        if (!playing && started && pictured && !ended && !failed && !buffering && panel == Panel.None && request.meta != null) {
            delay(PAUSE_SCREEN_AFTER_MS)
            controls = false
            pauseScreen = true
        }
    }

    // Up next: at the end of an episode, count down and go on to the next one.
    val nextUp = request.nextVideo
    val nearEnd = duration >= CLIP_BELOW_MS && (ended || (started && position >= upNextAt(AppGraph.settings.upNextAt, duration)))
    val upNext = nearEnd && !upNextCancelled && nextUp != null && request.meta != null && AppGraph.settings.autoplayNext
    val recommend = ended && duration >= CLIP_BELOW_MS && !recommendationsDismissed && request.meta?.type == "movie" && panel == Panel.None
    fun openNext() {
        val meta = request.meta ?: return
        // The episode counts as watched even when the card was used before the very end.
        rememberPlayback(request, duration, duration, live = false)
        movedOn[0] = true
        AppGraph.playing = null
        AppGraph.streams.open(meta, nextUp ?: return, upNext = true)
    }
    LaunchedEffect(recommend) { if (recommend) controls = false }
    val askStill = upNext && AppGraph.settings.stillWatchingAfter in 1..AppGraph.autoEpisodes
    LaunchedEffect(upNext) {
        if (!upNext || askStill) return@LaunchedEffect
        countdown = UP_NEXT_SECONDS
        while (countdown > 0) {
            delay(1000)
            // The countdown waits while the video is paused.
            if (playing || ended) countdown--
        }
        AppGraph.autoEpisodes++
        openNext()
    }

    fun back() {
        when {
            recommend -> {
                recommendationsDismissed = true
                runCatching { rootFocus.requestFocus() }
            }
            upNext -> upNextCancelled = true
            panel != Panel.None -> closePanel()
            pauseScreen -> {
                pauseScreen = false
                show()
            }
            controls && !failed && started -> controls = false
            else -> leave()
        }
    }
    BackHandler { back() }

    fun switchToMpv() {
        AppGraph.playing = request.copy(mpv = true, startMs = if (started) player.currentPosition else request.startMs, startLengthMs = if (started) 0L else request.startLengthMs, auto = false, standardFailed = failed)
    }

    val presentation = rememberPresentationState(player)
    val lift by animateDpAsState(if (controls) 150.dp else SUBTITLE_REST, com.morivia.tv.design.railMotion(), label = "subtitle lift")
    // Sorting hundreds of sources takes the Streamer over 100 ms, so it is done only when the answers or
    // the rules change, not on every frame the controls redraw.
    val sources by remember {
        androidx.compose.runtime.derivedStateOf {
            val sourceRules = AppGraph.settings.rules
            AppGraph.streams.answers.flatMap { it.streams }.filter { it.plays(AppGraph.torrentSources) }
                .let { all -> sourceRules.sorted(all.filter { sourceRules.allows(it) }.ifEmpty { all }) { it } }
        }
    }
    val meta = request.meta
    val canMark = AppGraph.settings.introDbKey.isNotBlank() && meta?.id?.startsWith("tt") == true && request.video?.episode != null
    LaunchedEffect(lineHeardAt) {
        fileLines = null
        val heard = lineHeardAt ?: return@LaunchedEffect
        val url = chosenAddonSubtitle?.url ?: return@LaunchedEffect
        // The lines the file has around that moment, allowing for it being some way off.
        val lines = subtitleLines(url)
        val near = lines.filter { (start, _) -> kotlin.math.abs(start + subtitleDelay - heard) <= LINE_REACH_MS }
        if (near.isEmpty()) {
            AppGraph.showNotice(if (lines.isEmpty()) R.string.sync_sub_no_file else R.string.sync_sub_no_line)
            lineHeardAt = null
            player.play()
        } else {
            fileLines = near
        }
    }
    val hasEpisodes = meta != null && request.video != null && meta.videos.isNotEmpty()
    val next = request.nextVideo

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .clipToBounds()
            .onPreviewKeyEvent {
                // Back is answered here, so it does not first only leave the focused control.
                if (it.key == Key.Back && panel == Panel.None) {
                    if (it.type == KeyEventType.KeyUp) back()
                    return@onPreviewKeyEvent true
                }
                if (it.type == KeyEventType.KeyDown) AppGraph.autoEpisodes = 0
                if (it.type == KeyEventType.KeyDown && (controls || pauseScreen)) touch++
                false
            }
            .focusRequester(rootFocus)
            .onFocusChanged { rootFocused = it.isFocused }
            .focusable()
            .onKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) return@onKeyEvent false
                // The controls are up but the player itself kept the focus (a skip button that went away, a missed
                // first try): the arrows take it to the timeline instead of doing nothing.
                if (controls && rootFocused && panel == Panel.None && e.key in ARROWS) {
                    return@onKeyEvent runCatching { barFocus.requestFocus() }.isSuccess
                }
                when (e.key) {
                    Key.MediaPlayPause -> { togglePlay(); true }
                    Key.MediaPlay -> { player.play(); announceToParty(request, player); show(); true }
                    Key.MediaPause -> { player.pause(); announceToParty(request, player); show(); true }
                    Key.MediaRewind -> { seek(-SEEK_MS); true }
                    Key.MediaFastForward -> { seek(SEEK_MS); true }
                    // The remote's own audio and subtitle keys open those panels.
                    Key.MediaAudioTrack -> { fromRemoteKey = !controls; open(Panel.Audio); true }
                    Key.ChannelUp, Key.PageUp -> { if (request.channel != null) AppGraph.stepChannel(1); request.channel != null }
                    Key.ChannelDown, Key.PageDown -> { if (request.channel != null) AppGraph.stepChannel(-1); request.channel != null }
                    Key.Captions -> { fromRemoteKey = !controls; open(Panel.Subtitles); true }
                    else -> if (controls || failed || recommend) {
                        false
                    } else {
                        when (e.key) {
                            Key.DirectionCenter, Key.Enter, Key.NumPadEnter, Key.Spacebar -> { togglePlay(); true }
                            Key.DirectionLeft -> { seek(-SEEK_MS); true }
                            Key.DirectionRight -> { seek(SEEK_MS); true }
                            Key.DirectionUp, Key.DirectionDown -> { show(); true }
                            else -> false
                        }
                    }
                }
            },
    ) {
        PlayerSurface(
            player = player,
            modifier = Modifier
                .resizeWithContentScale(aspect.scale, presentation.videoSizeDp)
                .graphicsLayer { scaleX = aspect.zoom; scaleY = aspect.zoom }
                .align(Alignment.Center),
        )

        val hdrPicture = remember(tracks, started) { isHdr(player.videoFormat) }
        SubtitleLayer(cues, lift, AppGraph.settings.subtitleSize / 100f, hdrPicture)
        if (pauseScreen) PauseScreen(request)
        if (infoShown && started && !pauseScreen) StreamInfoOverlay(player, request, Modifier.align(Alignment.TopEnd).padding(top = 88.dp, end = 40.dp))
        if (!pauseScreen) RatingNotice(request, started && !controls, Modifier.align(Alignment.TopStart).padding(top = 48.dp, start = 56.dp))
        SimklRewatchAsk(request, started)
        if (statsShown && started && !pauseScreen) StatsOverlay(player, stats, Modifier.align(Alignment.TopStart).padding(top = 88.dp, start = 40.dp))

        // The cover fades away over the first picture of the video instead of being cut from it.
        // A file with no picture, or a picture that never reports itself, does not keep the loading screen up.
        LaunchedEffect(started) { if (started && !firstFrame) { kotlinx.coroutines.delay(FIRST_PICTURE_WAIT_MS); firstFrame = true } }
        // The cover goes only when the film is shown, never in between: the list of tracks can be empty for a moment
        // while they are chosen again, which used to lift the cover for a few frames. A file with no picture is
        // shown by the wait above.
        AnimatedVisibility(!(started && displayReady && pictured) && !failed, enter = androidx.compose.animation.EnterTransition.None, exit = fadeOut(tween(com.morivia.tv.design.PAGE_FADE_MS))) {
            StartingCover(request, torrent?.let { torrentLine(peers) }, loading = !coverDone)
        }
        // Once the film is seen, a short wait for data shows nothing: only a real stall brings up the spinner,
        // and never in the first moments of the film.
        var stalled by remember { mutableStateOf(false) }
        val waiting = started && displayReady && pictured && buffering && !failed
        LaunchedEffect(waiting) {
            stalled = false
            if (waiting) {
                kotlinx.coroutines.delay(STALL_SHOW_MS)
                // Nothing shows over the first seconds of the film.
                val quiet = shownAt[0] + QUIET_START_MS - android.os.SystemClock.uptimeMillis()
                if (quiet > 0) kotlinx.coroutines.delay(quiet)
                stalled = true
            }
        }
        AnimatedVisibility(waiting && stalled, Modifier.align(Alignment.Center), enter = fadeIn(tween(PAGE_FADE_SHORT_MS)), exit = fadeOut(tween(PAGE_FADE_SHORT_MS))) {
            MoriviaSpinner(size = 44.dp)
        }
        if (modeShade.value > 0f) Box(Modifier.fillMaxSize().graphicsLayer { alpha = modeShade.value }.background(Color.Black))

        // While a source is still starting only its cover is shown.
        val glare = AppGraph.settings.dimControlsOnHdr && hdrPicture
        // The controls rise a little as they fade in and sink as they fade out.
        AnimatedVisibility(
            (controls && started) || failed,
            enter = fadeIn(com.morivia.tv.design.railMotion()) + androidx.compose.animation.slideInVertically(tween(CONTROLS_MOVE_MS)) { it / 40 },
            exit = fadeOut(com.morivia.tv.design.railMotion()) + androidx.compose.animation.slideOutVertically(tween(CONTROLS_MOVE_MS)) { it / 40 },
        ) {
            Box(Modifier.fillMaxSize().alpha(if (glare) HDR_CONTROLS else 1f)) {
                Box(
                    Modifier.fillMaxSize().shadePicture(
                        Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.6f), 0.28f to Color.Transparent, 0.5f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.88f)),
                        across = false,
                    ),
                )
                Row(Modifier.align(Alignment.TopStart).fillMaxWidth().padding(start = 56.dp, top = 40.dp, end = 56.dp)) {
                    Column(Modifier.weight(1f)) {
                        BasicText(request.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MoriviaText.Title.copy(color = Color.White))
                        request.subtitle?.takeIf { it.isNotBlank() }?.let {
                            BasicText(it, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary))
                        }
                    }
                    Spacer(Modifier.width(24.dp))
                    BasicText(timeOfDay(position), style = MoriviaText.Heading.copy(color = Color.White))
                }
                if (failed) {
                    Column(
                        Modifier.align(Alignment.Center).padding(horizontal = 64.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        BasicText(stringResource(R.string.player_error), style = MoriviaText.Heading.copy(color = Color.White))
                        Spacer(Modifier.height(24.dp))
                        // The buttons go on a second line when they do not fit, as in longer languages.
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                            CapsuleButton(
                                stringResource(R.string.player_retry),
                                onClick = {
                                    failed = false
                                    player.prepare()
                                    player.play()
                                },
                                modifier = Modifier.focusRequester(retryFocus),
                                primary = true,
                            )
                            if (sources.size > 1) {
                                CapsuleButton(stringResource(R.string.player_other_source), onClick = {
                                    failed = false
                                    open(Panel.Sources)
                                })
                            }
                            // mpv cannot open ClearKey-protected streams, so it is not offered for them.
                            if (MpvEngine.supported && AppGraph.party.code == null && request.stream.clearKey == null) {
                                CapsuleButton(stringResource(R.string.player_switch_mpv), onClick = { switchToMpv() })
                            }
                            CapsuleButton(stringResource(R.string.report_issue), onClick = { reporting = true })
                            CapsuleButton(stringResource(R.string.player_back), onClick = { AppGraph.playing = null })
                        }
                    }
                } else {
                    // The pause mark comes and goes softly instead of popping in and out.
                    AnimatedVisibility(
                        !playing && started && pictured && !buffering,
                        Modifier.align(Alignment.Center),
                        enter = fadeIn(tween(PAUSE_MARK_MS)) + androidx.compose.animation.scaleIn(tween(PAUSE_MARK_MS), initialScale = 0.85f),
                        exit = fadeOut(tween(PAUSE_MARK_MS)) + androidx.compose.animation.scaleOut(tween(PAUSE_MARK_MS), targetScale = 0.85f),
                    ) {
                        Box(
                            Modifier.size(84.dp).clip(RoundedCornerShape(50)).background(Color.Black.copy(alpha = 0.4f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Image(MoriviaIcons.Pause, contentDescription = null, modifier = Modifier.size(36.dp), colorFilter = ColorFilter.tint(Color.White))
                        }
                    }
                    // The timeline and its buttons keep the media direction, so Left is always back.
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(start = 56.dp, end = 56.dp, bottom = 32.dp)) {
                        SeekPreview(frames, position, duration, waiting = started && buffering)
                        SeekBar(
                            position = position,
                            duration = duration,
                            modifier = Modifier.focusRequester(barFocus).focusProperties { down = playFocus },
                            onSeek = { long -> seek(if (long > 0) LONG_SEEK_MS else if (long < 0) -LONG_SEEK_MS else 0) },
                            onStep = { forward -> seek(if (forward) SEEK_MS else -SEEK_MS) },
                            onToggle = { togglePlay() },
                            onDown = { runCatching { playFocus.requestFocus() }.isSuccess },
                        )
                        Spacer(Modifier.height(10.dp))
                        Row {
                            BasicText(clock(position), style = MoriviaText.Small.copy(color = Color.White))
                            chapters.lastOrNull { it.startMs <= position }?.title?.let {
                                BasicText("  ·  $it", style = MoriviaText.Small.copy(color = MoriviaColors.TextSecondary), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Spacer(Modifier.weight(1f))
                            if (duration > 0) {
                                BasicText("-" + clock(duration - position) + "  ·  " + endsAt(duration - position, speed), style = MoriviaText.Small.copy(color = MoriviaColors.TextSecondary))
                            }
                        }
                        Spacer(Modifier.height(14.dp))
                        Row(Modifier.enterAtStart(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            PlayerButton(
                                if (going) MoriviaIcons.Pause else MoriviaIcons.Play,
                                stringResource(if (going) R.string.player_pause else R.string.player_play),
                                Modifier.focusRequester(playFocus),
                                onClick = { togglePlay() },
                            )
                            if (next != null && meta != null) {
                                PlayerButton(MoriviaIcons.Next, stringResource(R.string.player_next), onClick = {
                                    AppGraph.playing = null
                                    AppGraph.streams.open(meta, next, upNext = true)
                                })
                            }
                            Spacer(Modifier.width(14.dp))
                            PlayerButton(MoriviaIcons.Subtitles, stringResource(R.string.player_subtitles), Modifier.focusRequester(buttonFocus.getValue(Panel.Subtitles))) { open(Panel.Subtitles) }
                            PlayerButton(MoriviaIcons.Audio, stringResource(R.string.player_audio), Modifier.focusRequester(buttonFocus.getValue(Panel.Audio))) { open(Panel.Audio) }
                            PlayerButton(MoriviaIcons.Speed, stringResource(R.string.player_speed), Modifier.focusRequester(buttonFocus.getValue(Panel.Speed)), badge = if (speed != 1f) speedLabel(speed) else null) { open(Panel.Speed) }
                            PlayerButton(MoriviaIcons.Aspect, stringResource(R.string.player_aspect), Modifier.focusRequester(buttonFocus.getValue(Panel.Aspect))) { open(Panel.Aspect) }
                            if (sources.isNotEmpty()) {
                                PlayerButton(MoriviaIcons.Sources, stringResource(R.string.player_sources), Modifier.focusRequester(buttonFocus.getValue(Panel.Sources))) { open(Panel.Sources) }
                            }
                            if (chapters.isNotEmpty()) {
                                PlayerButton(MoriviaIcons.Chapters, stringResource(R.string.player_chapters), Modifier.focusRequester(buttonFocus.getValue(Panel.Chapters))) { open(Panel.Chapters) }
                            }
                            if (hasEpisodes) {
                                PlayerButton(MoriviaIcons.Episodes, stringResource(R.string.player_episodes), Modifier.focusRequester(buttonFocus.getValue(Panel.Episodes))) { open(Panel.Episodes) }
                            }
                            if (AppGraph.party.available && (!AppGraph.experience.essential || AppGraph.party.code != null)) {
                                PlayerButton(
                                    MoriviaIcons.People,
                                    stringResource(R.string.party_title),
                                    Modifier.focusRequester(buttonFocus.getValue(Panel.Party)),
                                    badge = AppGraph.party.members.size.takeIf { AppGraph.party.code != null && it > 0 }?.toString(),
                                ) { open(Panel.Party) }
                            }
                            PlayerButton(MoriviaIcons.More, stringResource(R.string.player_more), Modifier.focusRequester(buttonFocus.getValue(Panel.More))) { open(Panel.More) }
                        }
                    }
                    }
                }
            }
        }

        if (segment != null && started && panel == Panel.None && !upNext && !failed && !pauseScreen) {
            CapsuleButton(
                stringResource(
                    when (segment.kind) {
                        SkipSegment.Kind.Intro -> R.string.skip_intro
                        SkipSegment.Kind.Recap -> R.string.skip_recap
                        SkipSegment.Kind.Outro -> R.string.skip_credits
                    },
                ),
                onClick = {
                    skipped = skipped + segment
                    player.seekTo(segment.endMs)
                    position = segment.endMs
                    announceToParty(request, player)
                },
                modifier = Modifier.align(Alignment.BottomEnd).padding(end = 56.dp, bottom = if (controls) 190.dp else 48.dp).focusRequester(skipFocus),
                primary = true,
            )
        }

        PartyPlayback(
            player = player,
            request = request,
            started = started,
            controls = controls,
            quiet = panel == Panel.None && !upNext && !failed && !pauseScreen,
            restoreFocus = { runCatching { if (controls) barFocus.requestFocus() else rootFocus.requestFocus() } },
        )

        if (askStill && nextUp != null) {
            StillWatchingDialog(
                onYes = {
                    AppGraph.autoEpisodes = 0
                    openNext()
                },
                onStop = {
                    AppGraph.autoEpisodes = 0
                    AppGraph.playing = null
                },
            )
        }

        if (upNext && nextUp != null && !askStill) {
            UpNextCard(
                video = nextUp,
                seconds = countdown,
                onPlay = ::openNext,
                modifier = Modifier.align(Alignment.BottomEnd),
            )
        }

        if (recommend) request.meta?.let { FilmRecommendations(it) }

        sync?.state?.let { SyncChip(it, Modifier.align(Alignment.TopCenter)) }

        if (reporting) ReportIssueDialog(request, position, mpv = false, error = errorText) { reporting = false }
        // Panels slide in from the side and fade, and leave the same way, instead of appearing at once.
        androidx.compose.animation.AnimatedContent(
            panel,
            Modifier.fillMaxSize(),
            transitionSpec = {
                (fadeIn(tween(PANEL_MOVE_MS)) + androidx.compose.animation.slideInHorizontally(tween(PANEL_MOVE_MS)) { it / 12 }) togetherWith
                    (fadeOut(tween(PANEL_MOVE_MS)) + androidx.compose.animation.slideOutHorizontally(tween(PANEL_MOVE_MS)) { it / 12 })
            },
            label = "playerPanel",
        ) { shownPanel ->
        when (shownPanel) {
            Panel.None -> Unit
            Panel.Party -> PartyPanel(request, player, onClose = { closePanel() })
            Panel.Subtitles -> SubtitlePanel(
                tracks = tracks,
                addonSubtitles = addonSubtitles,
                loading = subtitlesLoading,
                chosenAddon = chosenAddonSubtitle,
                onOff = {
                    autoSubtitleDone = true
                    stopSync()
                    chosenAddonSubtitle = null
                    player.subtitlesOff()
                    closePanel()
                },
                onTrack = { group, index ->
                    autoSubtitleDone = true
                    stopSync()
                    chosenAddonSubtitle = null
                    player.selectTrack(group, index)
                    closePanel()
                },
                onAddon = {
                    autoSubtitleDone = true
                    stopSync()
                    closePanel()
                    chooseAddonSubtitle(it)
                },
                onDismiss = { closePanel() },
            )
            Panel.Audio -> AudioPanel(tracks, onTrack = { group, index ->
                player.selectTrack(group, index)
                closePanel()
            }, onDismiss = { closePanel() })
            Panel.Speed -> SpeedPanel(speed, onPick = {
                speed = it
                player.setPlaybackSpeed(it)
                announceToParty(request, player)
                closePanel()
            }, onDismiss = { closePanel() })
            Panel.More -> MorePanel(
                dolbyOn = if (withoutDolby || videoOutput.decision.isNotEmpty()) !withoutDolby else null,
                onDolby = {
                    AppGraph.settings.setWithoutDolby(request.stream.identity, !withoutDolby)
                    // Played again from here, so the new choice takes effect at once.
                    AppGraph.playing = request.copy(startMs = if (started) player.currentPosition else request.startMs, startLengthMs = if (started) 0L else request.startLengthMs, auto = false, attempt = request.attempt + 1)
                },
                subtitleDelayMs = subtitleDelay,
                infoShown = infoShown,
                statsShown = statsShown,
                onStats = {
                    statsShown = !statsShown
                    closePanel()
                },
                nightLevel = AppGraph.settings.nightLevel,
                skipSilence = AppGraph.settings.skipSilence,
                audioDelayMs = AppGraph.settings.audioDelayMs,
                onAudioDelay = {
                    AppGraph.settings.changeAudioDelay(it)
                    audioTiming.delayMs = AppGraph.settings.audioDelayMs.toLong()
                    player.seekTo(player.currentPosition)
                },
                onDelay = {
                    stopSync()
                    applySubtitleDelay(it)
                },
                syncRows = if (chosenAddonSubtitle == null) {
                    emptyList()
                } else if (sync != null) {
                    listOf(Choice("sync_stop", stringResource(R.string.sync_sub_stop)))
                } else {
                    listOfNotNull(
                        Choice("sync_line", stringResource(R.string.sync_sub_line), stringResource(R.string.sync_sub_line_sub)),
                        Choice(
                            "sync_speech", stringResource(R.string.sync_sub_speech),
                            if (SpeechModel.ready(context.filesDir)) null else stringResource(R.string.sync_sub_speech_sub, SpeechModel.MEGABYTES),
                        ),
                        Choice("sync_builtin", stringResource(R.string.sync_sub_builtin)).takeIf { builtInSubtitle() != null },
                    )
                },
                onSync = { key ->
                    closePanel()
                    stopSync()
                    if (key == "sync_line") {
                        lineHeardAt = player.currentPosition
                        player.pause()
                        return@MorePanel
                    }
                    when (key) {
                        "sync_speech" -> sync = SubtitleSyncJob(SyncKind.Speech)
                        "sync_builtin" -> sync = SubtitleSyncJob(SyncKind.BuiltIn)
                    }
                    if (key != "sync_stop") player.play()
                },
                onInfo = {
                    infoShown = !infoShown
                    closePanel()
                },
                onNight = { AppGraph.settings.changeNightLevel(it) },
                onSilence = { AppGraph.settings.changeSkipSilence(!AppGraph.settings.skipSilence) },
                onExternal = {
                    closePanel()
                    player.pause()
                    if (ExternalPlayer.open(context, request, player.currentPosition, addonSubtitles, segments)) AppGraph.playing = null
                    else AppGraph.showNotice(R.string.notice_no_player_app)
                },
                onReport = {
                    closePanel()
                    reporting = true
                },
                markRows = if (canMark) {
                    listOfNotNull(
                        Choice("mark_intro_start", stringResource(R.string.mark_intro_start), introFrom?.let { clock(it) }),
                        introFrom?.let { Choice("mark_intro_end", stringResource(R.string.mark_intro_end)) },
                        Choice("mark_outro", stringResource(R.string.mark_outro)),
                    )
                } else emptyList(),
                onMark = { key ->
                    closePanel()
                    val now = player.currentPosition
                    if (key == "mark_intro_start") {
                        introFrom = now
                        AppGraph.showNotice(R.string.mark_started)
                    } else {
                        val intro = key == "mark_intro_end"
                        val from = if (intro) introFrom ?: now else now
                        val to = if (intro) now else player.duration
                        val imdb = request.meta?.id
                        val season = request.video?.season
                        val episode = request.video?.episode
                        if (to - from < 5000 || imdb == null || season == null || episode == null) {
                            AppGraph.showNotice(R.string.mark_too_short)
                        } else {
                            scope.launch {
                                val taken = SkipDatabase.submit(imdb, season, episode, if (intro) "intro" else "outro", from, to, AppGraph.settings.introDbKey)
                                AppGraph.showNotice(if (taken) R.string.mark_sent else R.string.mark_failed)
                            }
                            introFrom = null
                        }
                    }
                },
                engineLabel = if (MpvEngine.supported && AppGraph.party.code == null && request.stream.clearKey == null) stringResource(R.string.player_switch_mpv) else null,
                onEngine = { switchToMpv() },
                onDismiss = { closePanel() },
            )
            Panel.Chapters -> ChaptersPanel(chapters, position, onPick = { chapter ->
                closePanel()
                player.seekTo(chapter.startMs)
            }, onDismiss = { closePanel() })
            Panel.Aspect -> AspectPanel(aspect, onPick = {
                aspect = it
                closePanel()
            }, onDismiss = { closePanel() })
            Panel.Sources -> SourcesPanel(sources, request.stream, onPick = { stream ->
                closePanel()
                // A source the viewer picked is never swapped for another by itself.
                if (stream != request.stream) AppGraph.playing = request.copy(stream = stream, startMs = if (started) player.currentPosition else request.startMs, startLengthMs = if (started) 0L else request.startLengthMs, auto = false)
            }, onDismiss = { closePanel() })
            Panel.Episodes -> if (meta != null) {
                EpisodesPanel(meta, request.video, onPick = { video ->
                    closePanel()
                    if (video.id != request.video?.id) {
                        AppGraph.playing = null
                        AppGraph.streams.open(meta, video)
                    }
                }, onDismiss = { closePanel() })
            }
        }
        }
    }

    val heard = lineHeardAt
    val lines = fileLines
    if (heard != null && lines != null) {
        // The list opens on the line the present timing would show then.
        val closest = lines.minByOrNull { kotlin.math.abs(it.first + subtitleDelay - heard) }
        ChoiceDialog(
            stringResource(R.string.sync_sub_line_title),
            lines.map { (start, text) -> Choice(start.toString(), text, clock(start)) },
            closest?.first?.toString().orEmpty(),
            onPick = {
                applySubtitleDelay(heard - it.toLong())
                lineHeardAt = null
                player.play()
            },
            onDismiss = {
                lineHeardAt = null
                player.play()
            },
        )
    }
}

private const val LINE_REACH_MS = 60_000L

/**
 * Moves off a commentary or audio-description track the player started on. True once the audio tracks
 * were looked at, so it happens only at the start.
 */
private fun Player.avoidSideAudio(current: Tracks): Boolean {
    val audio = current.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
    if (audio.isEmpty()) return false
    val all = audio.flatMap { g -> (0 until g.length).map { g to it } }
    val list = all.map { (g, i) ->
        val f = g.getTrackFormat(i)
        AudioPick.Track(f.language, f.label, f.roleFlags and (C.ROLE_FLAG_COMMENTARY or C.ROLE_FLAG_DESCRIBES_VIDEO) != 0)
    }
    val selected = all.indexOfFirst { (g, i) -> g.isTrackSelected(i) }
    AudioPick.better(list, selected)?.let { all[it].let { (g, i) -> selectTrack(g, i) } }
    return true
}

/** Turns on one track of a group (a subtitle or an audio language) and keeps it over the player's own choice. */
internal fun Player.selectTrack(group: Tracks.Group, index: Int) {
    trackSelectionParameters = trackSelectionParameters.buildUpon()
        .setTrackTypeDisabled(group.type, false)
        .setOverrideForType(androidx.media3.common.TrackSelectionOverride(group.mediaTrackGroup, index))
        .build()
}

/** The subtitle track is made of pictures, as on discs. A track read as ready-made lines names its own kind in `codecs`. */
private fun isPictureSubtitle(format: androidx.media3.common.Format): Boolean = listOf(format.sampleMimeType, format.codecs).any {
    it == androidx.media3.common.MimeTypes.APPLICATION_PGS || it == androidx.media3.common.MimeTypes.APPLICATION_VOBSUB ||
        it == androidx.media3.common.MimeTypes.APPLICATION_DVBSUBS
}

internal fun Player.subtitlesOff() {
    trackSelectionParameters = trackSelectionParameters.buildUpon()
        .clearOverridesOfType(C.TRACK_TYPE_TEXT)
        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
        .build()
}

private const val RATE_MEASURE_MS = 3_000L
private const val SOUND_IN_MS = 400
private const val MODE_SHADE_MS = 300
private const val STALL_SHOW_MS = 1_500L
private const val FIRST_PICTURE_WAIT_MS = 3_000L
private const val HDR_SETTLE_MS = 1_000L
private const val SDR_SETTLE_MS = 500L
private const val READY_WAIT_MS = 4_000L
private const val READY_AHEAD_MS = 1_500L
private const val COVER_SPINNER_OUT_MS = 200
private const val COVER_TEXT_FADE_MS = 250
private const val PAUSE_MARK_MS = 220
private const val PANEL_MOVE_MS = 220
private const val CONTROLS_MOVE_MS = 260
private const val RUN_IN_MS = 400L
private const val SEEK_SETTLE_MS = 450L
private const val RUN_IN_WAIT_MS = 6_000L
private const val COVER_SPIN_MS = 1000L
private const val QUIET_START_MS = 8_000L
private const val PAGE_FADE_SHORT_MS = 250
private const val OPEN_CONNECT_TIMEOUT_MS = 5_000
private const val OPEN_RETRIES = 1

/** The backdrop, name and a spinner while a source starts. */
@Composable
internal fun StartingCover(request: PlayRequest, status: String? = null, loading: Boolean = true) {
    val spin by androidx.compose.animation.core.animateFloatAsState(if (loading) 1f else 0f, tween(COVER_SPINNER_OUT_MS), label = "coverSpinner")
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        val art = request.meta?.background ?: request.meta?.poster
        if (art != null) {
            AsyncImage(art, contentDescription = null, contentScale = ContentScale.Crop, alpha = 0.45f, modifier = Modifier.fillMaxSize())
        }
        Box(Modifier.fillMaxSize().shadePicture(Brush.verticalGradient(0f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.85f)), across = false))
        Column(Modifier.align(Alignment.BottomStart).padding(start = 56.dp, bottom = 56.dp)) {
            Box(Modifier.graphicsLayer { alpha = spin }) { CoverSpinner(36.dp) }
            Spacer(Modifier.height(18.dp))
            BasicText(request.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MoriviaText.Display.copy(color = Color.White))
            request.subtitle?.takeIf { it.isNotBlank() }?.let {
                BasicText(it, maxLines = 1, style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary))
            }
            Spacer(Modifier.height(4.dp))
            BasicText(
                listOf(request.stream.addon, request.stream.name.replace('\n', ' ')).filter { it.isNotBlank() }.distinct().joinToString("  ·  "),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MoriviaText.Small.copy(color = MoriviaColors.TextTertiary),
            )
            // The status line keeps its place whether or not it has words, so nothing moves as the steps change;
            // the words fade from one step to the next.
            Spacer(Modifier.height(4.dp))
            androidx.compose.animation.Crossfade(status ?: "", animationSpec = tween(COVER_TEXT_FADE_MS), label = "coverStatus") { line ->
                BasicText(line.ifEmpty { " " }, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MoriviaText.Small.copy(color = Color.White))
            }
        }
    }
}

/**
 * The loading screen's spinner turns by the clock, so when one step's loading screen gives way to the next the
 * spinner carries on where it was instead of jumping back to the start.
 */
@Composable
private fun CoverSpinner(size: androidx.compose.ui.unit.Dp) {
    var now by remember { mutableStateOf(android.os.SystemClock.uptimeMillis()) }
    LaunchedEffect(Unit) { while (true) androidx.compose.runtime.withFrameMillis { now = android.os.SystemClock.uptimeMillis() } }
    androidx.compose.foundation.Canvas(Modifier.size(size)) {
        val angle = (now % COVER_SPIN_MS) * 360f / COVER_SPIN_MS
        val stroke = 3.dp.toPx()
        drawCircle(Color.White.copy(alpha = 0.22f), style = androidx.compose.ui.graphics.drawscope.Stroke(stroke))
        drawArc(
            color = Color.White,
            startAngle = angle - 90f,
            sweepAngle = 90f,
            useCenter = false,
            style = androidx.compose.ui.graphics.drawscope.Stroke(stroke, cap = androidx.compose.ui.graphics.StrokeCap.Round),
        )
    }
}

/**
 * The progress bar. In focus it grows and shows a knob; Left and Right jump ten seconds,
 * holding them jumps thirty, and Centre plays or pauses.
 */
@Composable
internal fun SeekBar(
    position: Long,
    duration: Long,
    modifier: Modifier,
    onSeek: (Long) -> Unit,
    onStep: (Boolean) -> Unit,
    onToggle: () -> Unit,
    onDown: () -> Boolean = { false },
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val fraction = if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
    val accent = LocalMoriviaTheme.current.accent
    val thickness by animateDpAsState(if (focused) 8.dp else 5.dp, focusMotion(), label = "bar")
    androidx.compose.foundation.layout.BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .height(22.dp)
            .onKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) return@onKeyEvent false
                val held = e.nativeKeyEvent.repeatCount > 3
                when (e.key) {
                    Key.DirectionLeft -> { if (held) onSeek(-1) else onStep(false); true }
                    Key.DirectionRight -> { if (held) onSeek(1) else onStep(true); true }
                    Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> { onToggle(); true }
                    // Down is sent to the buttons here: the focus search alone sometimes found nothing on the Streamer.
                    Key.DirectionDown -> onDown()
                    else -> false
                }
            }
            .focusable(interactionSource = interaction),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(Modifier.fillMaxWidth().height(thickness).clip(RoundedCornerShape(50)).background(Color.White.copy(alpha = 0.22f))) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(fraction).background(accent))
        }
        if (focused) {
            Box(
                Modifier
                    .offset(x = maxWidth * fraction - 9.dp)
                    .size(18.dp)
                    .clip(RoundedCornerShape(50))
                    .background(Color.White),
            )
        }
    }
}

/** A player control, as the title page's actions: round, opening into a pill with its name in focus. */
@Composable
internal fun PlayerButton(
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    badge: String? = null,
    onClick: () -> Unit,
) {
    // The title page's round action: closed it is a ball with its icon, in focus it widens into a pill with its
    // name, one at a time. A setting away from normal, such as the speed, shows as a tag on it.
    Box {
        com.morivia.tv.design.ActionBall(icon, label, onClick, modifier)
        if (badge != null) {
            BasicText(
                badge,
                maxLines = 1,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .offset(x = 6.dp, y = (-6).dp)
                    .clip(RoundedCornerShape(50))
                    .background(LocalMoriviaTheme.current.accent)
                    .padding(horizontal = 7.dp, vertical = 2.dp),
                style = MoriviaText.Small.copy(color = Color.White),
            )
        }
    }
}

/** 1:02:03 or 4:05. */
internal fun clock(ms: Long): String {
    val total = (ms.coerceAtLeast(0L) / 1000).toInt()
    val h = total / 3600
    val m = total % 3600 / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

/** The clock in the corner; [tick] makes it follow the video's own updates. */
@Suppress("UNUSED_PARAMETER")
internal fun timeOfDay(tick: Long): String = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date())

/** "Ends at 22:47": when the video ends if it plays on from here at this speed. */
@Composable
internal fun endsAt(leftMs: Long, speed: Float): String {
    val at = System.currentTimeMillis() + (leftMs / speed.coerceAtLeast(0.1f)).toLong()
    return stringResource(R.string.player_ends_at, DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(at)))
}

internal fun speedLabel(speed: Float): String =
    (if (speed % 1f == 0f) speed.toInt().toString() else speed.toString().trimEnd('0')) + "×"

/** The next episode's card in the corner at the end of an episode, with a countdown and Play now. */
@Composable
internal fun UpNextCard(video: com.morivia.tv.data.Video, seconds: Int, onPlay: () -> Unit, modifier: Modifier) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    Column(
        modifier
            .padding(end = 56.dp, bottom = 150.dp)
            .width(340.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(MoriviaColors.Dialog)
            .padding(20.dp),
    ) {
        BasicText(stringResource(R.string.player_up_next, seconds), style = MoriviaText.Small.copy(color = MoriviaColors.TextTertiary))
        Spacer(Modifier.height(6.dp))
        val number = listOfNotNull(
            video.season?.let { stringResource(R.string.detail_season, it) },
            video.episode?.let { stringResource(R.string.detail_episode, it) },
        ).joinToString("  ·  ")
        BasicText(number, style = MoriviaText.Small.copy(color = MoriviaColors.TextSecondary))
        BasicText(video.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MoriviaText.Heading.copy(color = Color.White))
        Spacer(Modifier.height(14.dp))
        CapsuleButton(stringResource(R.string.player_play_now), onClick = onPlay, modifier = Modifier.focusRequester(focus), primary = true)
    }
}

/**
 * When a source Morivia picked itself does not start: forgets its link and goes back to the list,
 * which takes the next one. False when the viewer chose it or no tries are left.
 */
internal fun tryAnotherSource(request: PlayRequest): Boolean {
    SourceHealth.failed(request.stream.addon)
    if (!request.auto) return false
    request.videoId?.let { AppGraph.settings.forgetLink(it) }
    if (!AppGraph.streams.retry(AppGraph.settings.rules.tries)) return false
    AppGraph.playing = null
    return true
}

/** Writes how far this video has been played to the profile's watch history. */
private fun Player.remember(request: PlayRequest) = rememberPlayback(request, currentPosition, duration, isCurrentMediaItemLive)

/**
 * A resume point measured against another length (a tracker gives a share of the listed runtime, or
 * another release was watched) is moved to the same share of this file.
 */
private fun Player.startAtSameShare(request: PlayRequest) {
    val was = request.startLengthMs
    if (request.startMs <= 0 || was <= 0 || duration <= 0) return
    if (kotlin.math.abs(duration - was) < maxOf(60_000L, was / 50)) return
    val moved = request.startMs * duration / was
    if (kotlin.math.abs(moved - currentPosition) > 5_000) seekTo(moved.coerceIn(0L, maxOf(0L, duration - 10_000)))
}

private val AUDIO_OUTPUT_ERRORS = setOf(
    PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
    PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED,
)

/** How long a film plays before its subtitles are matched by themselves, so there is speech to compare. */
private const val AUTO_SYNC_AFTER_MS = 15_000L

/**
 * Where reading ahead to disk starts, as a share of the file: past what the player has buffered (and a little more),
 * so the two never fetch the same bytes at once and reading ahead never slows the picture down.
 */
private fun Player.share(): Float = if (duration > 0) (maxOf(bufferedPosition, currentPosition) + AHEAD_GAP_MS).toFloat() / duration else 0f

private const val AHEAD_GAP_MS = 30_000L

/** The file with its title and artwork, so the TV's own "now playing" and a phone's controls show what plays. */
private fun playingItem(url: String, request: PlayRequest): MediaItem.Builder = MediaItem.Builder()
    .setUri(url)
    .setMediaMetadata(
        androidx.media3.common.MediaMetadata.Builder()
            .setTitle(request.title)
            .setSubtitle(request.subtitle)
            .setArtworkUri((request.meta?.poster ?: request.meta?.background)?.toUri())
            .build(),
    )

internal fun rememberPlayback(request: PlayRequest, position: Long, duration: Long, live: Boolean) {
    val meta = request.meta ?: return
    if (live || duration in 1 until CLIP_BELOW_MS) return
    AppGraph.history.record(meta, request.video, position, duration)
}

/** Tells the connected tracking account what is playing and how far it has come. */
private fun Player.report(action: String, request: PlayRequest) = reportPlayback(action, request, currentPosition, duration, isCurrentMediaItemLive)

internal fun reportPlayback(action: String, request: PlayRequest, position: Long, length: Long, live: Boolean) {
    val meta = request.meta ?: return
    if (length < CLIP_BELOW_MS || live) return
    request.stream.server?.let { AppGraph.media.report(it, action, position, length) }
    val percent = position * 100f / length
    AppGraph.simkl.scrobble(action, meta, request.video, position, length)
    AppGraph.trakt.scrobble(action, meta, request.video, percent)
    if (action == "stop" && percent >= 80f) AppGraph.mdblist.finished(meta, request.video)
}

/** A torrent source: finds peers and the file, then plays it. Leaving stops the torrent and deletes the data. */
@Composable
private fun TorrentPlayer(request: PlayRequest) {
    val context = LocalContext.current.applicationContext
    var playback by remember { mutableStateOf<TorrentPlayback?>(null) }
    var problem by remember { mutableStateOf<TorrentException.Reason?>(null) }
    LaunchedEffect(Unit) {
        try {
            playback = TorrentPlayback.open(context, request.stream, request.video)
        } catch (e: TorrentException) {
            if (!tryAnotherSource(request)) problem = e.reason
        }
    }
    DisposableEffect(Unit) { onDispose { playback?.close() } }

    val ready = playback
    if (ready != null) {
        PlayWith(request, ready.url, ready)
        return
    }
    BackHandler { AppGraph.playing = null }
    val reason = problem
    if (reason == null) {
        StartingCover(request, stringResource(R.string.torrent_connecting))
    } else {
        StartProblem(
            when (reason) {
                TorrentException.Reason.NoPeers -> R.string.torrent_no_peers
                TorrentException.Reason.NoVideo -> R.string.torrent_no_video
                TorrentException.Reason.NoSpace -> R.string.torrent_no_space
                TorrentException.Reason.Engine -> R.string.torrent_failed
            },
        )
    }
}

/**
 * A torrent source with a debrid account connected: the service gives a web link. When it cannot,
 * the reason is shown; the torrent is never fetched peer-to-peer instead.
 */
@Composable
private fun DebridPlayer(request: PlayRequest, stream: com.morivia.tv.data.Stream = request.stream) {
    var link by remember { mutableStateOf<String?>(null) }
    var problem by remember { mutableStateOf<DebridException.Reason?>(null) }
    LaunchedEffect(Unit) {
        try {
            link = AppGraph.debrid.resolve(stream, request.video)
        } catch (e: DebridException) {
            if (!tryAnotherSource(request)) problem = e.reason
        }
    }
    val ready = link
    val reason = problem
    if (ready != null) {
        PlayWith(request, ready, null)
    } else {
        BackHandler { AppGraph.playing = null }
        if (reason == null) {
            StartingCover(request, stringResource(R.string.debrid_asking))
        } else {
            StartProblem(
                when (reason) {
                    DebridException.Reason.NotCached -> R.string.debrid_not_cached
                    DebridException.Reason.BadKey -> R.string.debrid_key_wrong
                    DebridException.Reason.Failed -> R.string.debrid_failed
                },
            )
        }
    }
}

/** Why a source could not start, with the way back. */
@Composable
private fun StartProblem(text: Int) {
    val back = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { back.requestFocus() } }
    Column(
        Modifier.fillMaxSize().background(Color.Black),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        BasicText(stringResource(text), style = MoriviaText.Body.copy(color = Color.White))
        Spacer(Modifier.height(20.dp))
        CapsuleButton(stringResource(R.string.player_back), onClick = { AppGraph.playing = null }, modifier = Modifier.focusRequester(back), primary = true)
    }
}

/** "12 peers · 3.4 MB/s" while a torrent's first pieces arrive. */
@Composable
internal fun torrentLine(line: TorrentStatusLine?): String {
    if (line == null) return stringResource(R.string.torrent_connecting)
    val speed = if (line.bytesPerSecond >= 1_000_000) {
        String.format(androidx.compose.ui.platform.LocalConfiguration.current.locales[0], "%.1f MB/s", line.bytesPerSecond / 1_000_000.0)
    } else {
        "${line.bytesPerSecond / 1000} kB/s"
    }
    return stringResource(R.string.torrent_progress, line.peers, speed)
}

/** Unlocks a ClearKey stream with the keys it came with, or asks its license server. */
@OptIn(UnstableApi::class)
private fun clearKeyManager(key: com.morivia.tv.data.ClearKey, http: DefaultHttpDataSource.Factory): androidx.media3.exoplayer.drm.DrmSessionManager {
    val callback = if (key.keys.isEmpty() && key.licenseUrl != null) androidx.media3.exoplayer.drm.HttpMediaDrmCallback(key.licenseUrl, http)
    else androidx.media3.exoplayer.drm.LocalMediaDrmCallback(key.licenseJson())
    return androidx.media3.exoplayer.drm.DefaultDrmSessionManager.Builder()
        .setUuidAndExoMediaDrmProvider(C.CLEARKEY_UUID, androidx.media3.exoplayer.drm.FrameworkMediaDrm.DEFAULT_PROVIDER)
        .setMultiSession(true)
        .build(callback)
}

/** The video is Dolby Vision profile 5, this screen cannot show it, and MPV can rebuild its colours instead. */
@OptIn(UnstableApi::class)
private fun profile5Elsewhere(tracks: Tracks, context: android.content.Context): Boolean {
    val choice = AppGraph.settings.dolbyVision
    if (choice == DolbyVision.PASS || choice == DolbyVision.STRIP) return false
    if (!MpvEngine.supported || AppGraph.party.code != null) return false
    val profile5 = tracks.groups.any { g ->
        g.type == C.TRACK_TYPE_VIDEO && (0 until g.length).any { DolbyVision.profileOf(g.getTrackFormat(it).codecs) == 5 }
    }
    return profile5 && !DolbySupport.of(context).screen
}

/** Reads a disc image's file list, then plays its film through MPV, which reads Blu-ray stream files. */
@Composable
private fun DiscPlayer(request: PlayRequest, url: String) {
    var proxy by remember { mutableStateOf<com.morivia.tv.data.DiscProxy?>(null) }
    var problem by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        proxy = try {
            com.morivia.tv.data.DiscProxy.open(url, request.stream.headers)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("MoriviaDisc", "disc image: ${e.javaClass.simpleName}")
            null
        }
        if (proxy == null && !tryAnotherSource(request)) problem = true
    }
    DisposableEffect(Unit) { onDispose { proxy?.close() } }
    val ready = proxy
    when {
        ready != null -> PlayWith(request.copy(mpv = request.mpv ?: true), ready.address, null)
        problem -> {
            BackHandler { AppGraph.playing = null }
            StartProblem(R.string.disc_failed)
        }
        else -> {
            BackHandler { AppGraph.playing = null }
            StartingCover(request, stringResource(R.string.disc_reading))
        }
    }
}

/** The four arrow keys. */
private val ARROWS = setOf(Key.DirectionUp, Key.DirectionDown, Key.DirectionLeft, Key.DirectionRight)
