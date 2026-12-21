package com.morivia.tv.main

import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.graphics.toArgb
import com.morivia.tv.data.SourceHealth
import com.morivia.tv.data.AudioPick
import com.morivia.tv.data.SubtitleFont
import com.morivia.tv.data.SubtitleStyle
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.ui.graphics.graphicsLayer
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import kotlin.math.roundToInt
import com.morivia.tv.AppGraph
import com.morivia.tv.R
import com.morivia.tv.data.AddonSubtitle
import com.morivia.tv.data.Chapter
import com.morivia.tv.data.Languages
import com.morivia.tv.data.MpvEngine
import com.morivia.tv.data.MpvOptions
import com.morivia.tv.data.MpvState
import com.morivia.tv.data.MpvTrack
import com.morivia.tv.data.PlayRequest
import com.morivia.tv.data.ProfileSettings
import com.morivia.tv.data.SkipDatabase
import com.morivia.tv.data.audioOutputKey
import com.morivia.tv.data.SkipSegment
import com.morivia.tv.data.SubtitlePick
import com.morivia.tv.data.TorrentPlayback
import com.morivia.tv.data.TorrentStatusLine
import com.morivia.tv.data.chapterSegments
import com.morivia.tv.data.identity
import com.morivia.tv.design.shadePicture
import com.morivia.tv.design.CapsuleButton
import com.morivia.tv.design.Choice
import com.morivia.tv.design.MoriviaColors
import com.morivia.tv.design.MoriviaIcons
import com.morivia.tv.design.MoriviaSpinner
import com.morivia.tv.design.MoriviaText
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.ln

/** How long mpv may take to start a source that is not a torrent. */
private const val MPV_START_LIMIT_MS = 60_000L

/** The Dolby formats the TV's sound output takes undecoded, as mpv names them. */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
private fun passthroughFormats(context: android.content.Context): String {
    val output = runCatching {
        androidx.media3.exoplayer.audio.AudioCapabilities.getCapabilities(context, androidx.media3.common.AudioAttributes.DEFAULT, null)
    }.getOrNull() ?: return ""
    return listOfNotNull(
        "ac3".takeIf { output.supportsEncoding(androidx.media3.common.C.ENCODING_AC3) },
        "eac3".takeIf { output.supportsEncoding(androidx.media3.common.C.ENCODING_E_AC3) || output.supportsEncoding(androidx.media3.common.C.ENCODING_E_AC3_JOC) },
    ).joinToString(",")
}

private fun mpvOptions(context: android.content.Context, request: PlayRequest, torrent: Boolean): MpvOptions {
    val s = AppGraph.settings
    val look = s.subtitleStyle
    fun hex(name: String, percent: Int) = "#%02X%06X".format(percent * 255 / 100, subtitleColor(name).toArgb() and 0xFFFFFF)
    return MpvOptions(
        decoding = s.mpvDecoding,
        headers = request.stream.headers,
        startMs = request.startMs,
        audioLanguage = wantedLanguage(s.audioLanguage),
        subtitleLanguages = listOfNotNull(wantedLanguage(s.subtitleLanguage), wantedLanguage(s.secondSubtitleLanguage)),
        subtitlesOff = s.subtitleLanguage == ProfileSettings.LANGUAGE_OFF,
        downmix = s.downmix,
        passthrough = if (s.passthrough && !request.decodedAudio) passthroughFormats(context) else "",
        maxChannels = s.maxAudioChannels,
        subtitleScale = s.subtitleSize / 100f,
        subtitleColor = hex(s.subtitleColor, look.textAlpha),
        subtitleFont = when (look.font) {
            SubtitleStyle.FONT_SERIF -> "Noto Serif"
            SubtitleStyle.FONT_MONO -> "Droid Sans Mono"
            SubtitleStyle.FONT_OWN -> SubtitleFont.name
            else -> null
        },
        subtitleFontDir = SubtitleFont.folder.takeIf { look.font == SubtitleStyle.FONT_OWN && SubtitleFont.name != null },
        subtitleOutlineColor = hex(look.outlineColor, look.textAlpha),
        subtitleOutlineSize = if (s.subtitleOutline) look.outlineWidth + 1 else 0,
        subtitleBackColor = hex(look.backColor, look.backAlpha),
        subtitleShadow = look.shadow,
        subtitleBold = s.subtitleBold,
        subtitleBackground = s.subtitleBackground,
        subtitleRaise = s.subtitleRaise,
        assStyles = s.assStyles,
        assIntoVideo = s.assIntoVideo,
        hideSoundDescriptions = s.hideSoundDescriptions,
        reshapeDolbyVision = request.reshapeDolbyVision,
        slowSource = torrent,
        bufferSeconds = s.buffer.aheadSeconds,
        bufferMb = if (s.buffer.memoryMb > 0) s.buffer.memoryMb else 64,
    )
}

/**
 * The player screen on the mpv engine. The remote works as in the standard player.
 * Watch parties stay on the standard player.
 */
@Composable
internal fun MpvContent(request: PlayRequest, url: String, torrent: TorrentPlayback?) {
    val context = LocalContext.current
    val view = LocalView.current
    val engine = remember {
        AppGraph.settings.useOutput(audioOutputKey(context))
        MpvEngine(context, url, mpvOptions(context, request, torrent != null))
    }

    var state by remember { mutableStateOf(MpvState(positionMs = request.startMs)) }
    var started by remember { mutableStateOf(false) }
    var shown by remember { mutableStateOf(false) }
    var coverDone by remember { mutableStateOf(false) }
    val shownAt = remember { longArrayOf(0L) }
    val exitShade = remember { androidx.compose.animation.core.Animatable(0f) }
    val exitScope = androidx.compose.runtime.rememberCoroutineScope()
    var leaving by remember { mutableStateOf(false) }
    // Leaving the film: the picture fades to black, then the page behind fades in.
    fun leave() {
        if (leaving) return
        leaving = true
        exitScope.launch {
            exitShade.animateTo(1f, tween(MPV_EXIT_MS, easing = androidx.compose.animation.core.FastOutSlowInEasing))
            com.morivia.tv.design.ScreenLeave.run(through = true) { AppGraph.playing = null }
        }
    }
    var failed by remember { mutableStateOf(false) }
    // "Report issue" is open, from the More panel or the error message.
    var reporting by remember { mutableStateOf(false) }
    // A film starts clean: the controls come up only when the viewer asks for them.
    var controls by remember { mutableStateOf(false) }
    // The remote stays quiet over the picture and ticks again once the controls are up.
    androidx.compose.runtime.SideEffect { com.morivia.tv.design.NavigationSounds.playerControls = controls }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { com.morivia.tv.design.NavigationSounds.playerControls = false } }
    var touch by remember { mutableIntStateOf(0) }
    var panel by remember { mutableStateOf(Panel.None) }
    var lastPanel by remember { mutableStateOf(Panel.None) }
    var tracks by remember { mutableStateOf<List<MpvTrack>>(emptyList()) }
    var audioChecked by remember { mutableStateOf(false) }
    var chapters by remember { mutableStateOf<List<Chapter>>(emptyList()) }
    var videoInfo by remember { mutableStateOf<String?>(null) }
    var aspect by remember { mutableStateOf(AspectMode.Normal) }
    var speed by remember { mutableFloatStateOf(1f) }
    var addonSubtitles by remember { mutableStateOf<List<AddonSubtitle>>(emptyList()) }
    var subtitlesLoading by remember { mutableStateOf(false) }
    var chosenAddonSubtitle by remember { mutableStateOf<AddonSubtitle?>(null) }
    var autoSubtitleDone by remember { mutableStateOf(false) }
    var infoShown by remember { mutableStateOf(false) }
    var subtitleDelay by remember { mutableLongStateOf(0L) }
    var pauseScreen by remember { mutableStateOf(false) }
    var segments by remember { mutableStateOf<List<SkipSegment>>(emptyList()) }
    var databaseSegments by remember { mutableStateOf<List<SkipSegment>>(emptyList()) }
    var skipped by remember { mutableStateOf<Set<SkipSegment>>(emptySet()) }
    var peers by remember { mutableStateOf<TorrentStatusLine?>(null) }
    var upNextCancelled by remember { mutableStateOf(false) }
    var countdown by remember { mutableIntStateOf(UP_NEXT_SECONDS) }
    val movedOn = remember { booleanArrayOf(false) }
    var recommendationsDismissed by remember { mutableStateOf(false) }

    val position = state.positionMs
    val duration = state.durationMs
    val playing = started && !state.paused && !state.ended
    val buffering = state.buffering
    val ended = state.ended
    val segment = segments.firstOrNull { position >= it.startMs && position < it.endMs - 1_500 }

    fun remember(at: Long = state.positionMs) {
        if (started && !movedOn[0]) rememberPlayback(request, at, state.durationMs, live = false)
    }

    fun report(action: String) {
        if (started) reportPlayback(action, request, state.positionMs, state.durationMs, live = false)
    }

    // The picture and the sound follow the engine twice a second.
    LaunchedEffect(engine) {
        var ticks = 0
        var restarted = false
        val openedAt = android.os.SystemClock.elapsedRealtime()
        while (true) {
            val snapshot = engine.snapshot()
            // A source mpv opens but never starts, such as a sound format the TV takes and then never plays,
            // goes to the standard player after a minute rather than leaving the loading screen up for ever.
            if (!started && !failed && torrent == null && android.os.SystemClock.elapsedRealtime() - openedAt > MPV_START_LIMIT_MS) {
                if (!request.standardFailed) {
                    AppGraph.showNotice(R.string.notice_standard_player)
                    AppGraph.playing = request.copy(mpv = false)
                    break
                }
                if (tryAnotherSource(request)) break
                failed = true
                controls = true
            }
            if (engine.started && !started) {
                val video = request.videoId
                val title = request.meta?.id
                if (video != null && title != null) AppGraph.settings.rememberStart(video, title, request.stream)
                started = true
                SourceHealth.worked(request.stream.addon)
            }
            // AV1 that the TV hands over garbled plays in the standard player, which shows it right.
            if (snapshot?.garbledAv1 == true) {
                val at = snapshot.state.positionMs
                AppGraph.playing = request.copy(mpv = false, startMs = if (at > 0) at else request.startMs, startLengthMs = if (at > 0) 0L else request.startLengthMs, auto = false)
                break
            }
            // An MP4 file mpv is slow to open starts within seconds in the standard player, unless that one failed on it.
            if (engine.slowToOpen && torrent == null && !request.standardFailed) {
                MpvEngine.slowSources += request.stream.identity
                AppGraph.showNotice(R.string.notice_standard_player)
                AppGraph.playing = request.copy(mpv = false)
                break
            }
            // Subtitles mpv has to draw itself can be more than the TV's graphics chip manages. The standard player
            // then shows the same track, unless it failed on this video.
            if (engine.tooSlowToDraw && snapshot != null && !request.standardFailed) {
                val own = snapshot.tracks.filter { it.type == "sub" && !it.external }
                val pick = SubtitlePick.of(own.map { it.language to MpvEngine.isPicture(it.codec) }, own.indexOfFirst { it.selected })
                AppGraph.showNotice(R.string.notice_standard_player)
                AppGraph.playing = request.copy(mpv = false, startMs = snapshot.state.positionMs.takeIf { it > 0 } ?: request.startMs, startLengthMs = if (snapshot.state.positionMs > 0) 0L else request.startLengthMs, auto = false, subtitlePick = pick)
                break
            }
            // No answer at all means the engine has hung, which is a failure like any other.
            if ((engine.failed || snapshot == null) && !failed) {
                // A file mpv cannot start, such as a Dolby Vision profile 7 film whose second layer it pairs and
                // then never draws, plays in the standard player first, unless that one failed on it.
                if (!started && torrent == null && !request.standardFailed) {
                    AppGraph.showNotice(R.string.notice_standard_player)
                    AppGraph.playing = request.copy(mpv = false)
                    break
                }
                if (!started && tryAnotherSource(request)) break
                failed = true
                controls = true
            }
            if (snapshot == null) break
            val now = snapshot.state
            // While a new position or an error is on its way, the last known one stays.
            state = if (now.durationMs > 0) now else now.copy(positionMs = state.positionMs, durationMs = state.durationMs)
            if (torrent != null && !started) peers = torrent.status()
            if (started) {
                tracks = snapshot.tracks
                if (!audioChecked) {
                    val audio = snapshot.tracks.filter { it.type == "audio" }
                    if (audio.isNotEmpty()) {
                        audioChecked = true
                        AudioPick.better(audio.map { AudioPick.Track(it.language, it.title) }, audio.indexOfFirst { it.selected })
                            ?.let { engine.selectAudio(audio[it].id) }
                    }
                }
                videoInfo = snapshot.video
                if (chapters.isEmpty()) chapters = snapshot.chapters
                // A shorter file than the one watched before: start it over instead of ending at once.
                if (now.ended && !restarted && request.startMs > 0 && now.durationMs in 1..request.startMs) {
                    restarted = true
                    engine.seekTo(0)
                    engine.setPaused(false)
                }
            }
            if (++ticks % 10 == 0) remember()
            val following = request.nextVideo
            val show = request.meta
            if (following != null && show != null && state.durationMs > 0 && state.positionMs > 0 &&
                state.durationMs - state.positionMs < PRELOAD_BEFORE_END_MS && AppGraph.settings.rules.preloadNext
            ) {
                AppGraph.streams.preload(show, following)
            }
            delay(500)
        }
    }

    LaunchedEffect(playing) { if (started) report(if (playing) "start" else "pause") }
    LaunchedEffect(ended) {
        if (ended) {
            controls = true
            remember(state.durationMs)
        }
    }

    DisposableEffect(engine) {
        view.keepScreenOn = true
        onDispose {
            view.keepScreenOn = false
            remember()
            report("stop")
            engine.release()
            matchDisplay(context, 0f)
        }
    }

    LaunchedEffect(engine) {
        if (!request.auto) return@LaunchedEffect
        val seconds = AppGraph.settings.rules.startSeconds
        delay(1000L * if (torrent != null) maxOf(seconds, 60) else seconds)
        if (!started && !failed) tryAnotherSource(request)
    }

    // The profile's sound choices, once there is something to hear.
    val nightLevel = AppGraph.settings.nightLevel
    LaunchedEffect(started, nightLevel) { if (started) engine.setNightLevel(nightLevel) }
    LaunchedEffect(started) {
        if (!started) return@LaunchedEffect
        engine.setBoost(AppGraph.settings.volumeBoost)
        engine.setAudioDelay(AppGraph.settings.audioDelayMs.toLong())
    }
    LaunchedEffect(started, state.frameRate, state.height) {
        if (started) matchDisplay(context, state.frameRate, state.height)
    }
    // MPV paces the pictures by the TV's refresh rate, which it is told here and again after every switch.
    DisposableEffect(engine) {
        val displays = context.getSystemService(android.hardware.display.DisplayManager::class.java)
        fun tell() { displays?.getDisplay(android.view.Display.DEFAULT_DISPLAY)?.let { engine.displayRate(it.refreshRate) } }
        val listener = object : android.hardware.display.DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = Unit
            override fun onDisplayRemoved(displayId: Int) = Unit
            override fun onDisplayChanged(displayId: Int) { if (displayId == android.view.Display.DEFAULT_DISPLAY) tell() }
        }
        tell()
        displays?.registerDisplayListener(listener, android.os.Handler(android.os.Looper.getMainLooper()))
        onDispose { displays?.unregisterDisplayListener(listener) }
    }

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

    val unknown = stringResource(R.string.player_unknown_language)
    val numbered = stringResource(R.string.player_track)
    fun chooseAddonSubtitle(sub: AddonSubtitle) {
        val title = "morivia-sub-${sub.url.hashCode()}"
        chosenAddonSubtitle = sub
        val already = tracks.firstOrNull { it.type == "sub" && it.external && it.title == title }
        if (already != null) engine.selectSubtitle(already.id) else engine.addSubtitle(sub.url, title, sub.lang)
    }

    // The same choice as in the standard player: an add-on's file first, unless that is turned off.
    LaunchedEffect(subtitlesLoading, tracks.isNotEmpty(), started) {
        val wanted = wantedLanguage(AppGraph.settings.subtitleLanguage)
        if (autoSubtitleDone || wanted == null || !started || tracks.isEmpty() || subtitlesLoading) return@LaunchedEffect
        autoSubtitleDone = true
        val heard = tracks.firstOrNull { it.type == "audio" && it.selected }?.language
        if (AppGraph.settings.forcedSubtitles && heard != null && Languages.matches(heard, wanted)) {
            engine.selectSubtitle(tracks.firstOrNull { it.type == "sub" && it.forced && Languages.matches(it.language.orEmpty(), wanted) }?.id)
            return@LaunchedEffect
        }
        for (language in listOfNotNull(wanted, wantedLanguage(AppGraph.settings.secondSubtitleLanguage))) {
            val inVideo = tracks.any { it.type == "sub" && !it.external && Languages.matches(it.language.orEmpty(), language) }
            if (inVideo && !AppGraph.settings.addonSubtitlesFirst) return@LaunchedEffect
            val file = addonSubtitles.firstOrNull { Languages.matches(it.lang, language) }
            if (file != null) chooseAddonSubtitle(file)
            if (file != null || inVideo) return@LaunchedEffect
        }
        // Neither language anywhere: the track the video marks as its own choice is shown when it states no language,
        // as on home-made files. One in some other language stays off.
        if (tracks.none { it.type == "sub" && it.selected }) {
            tracks.firstOrNull { it.type == "sub" && !it.external && it.default && Languages.unstated(it.language) }?.let { engine.selectSubtitle(it.id) }
        }
    }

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

    fun show() {
        controls = true
        touch++
    }

    fun seekTo(ms: Long) {
        val target = if (duration > 0) ms.coerceIn(0L, duration) else ms.coerceAtLeast(0L)
        engine.seekTo(target)
        state = state.copy(positionMs = target)
    }

    fun seek(by: Long) {
        seekTo(state.positionMs + by)
        show()
    }

    // Leaving with the remote's Home key, without backing out of the film, pauses it where it is, so it waits
    // there to be picked up again.
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val watcher = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP) {
                if (!state.paused) {
                    engine.setPaused(true)
                    remember()
                }
            }
        }
        lifecycle.addObserver(watcher)
        onDispose { lifecycle.removeObserver(watcher) }
    }

    fun togglePlay() {
        if (state.ended) {
            seekTo(0)
            engine.setPaused(false)
        } else {
            engine.setPaused(!state.paused)
        }
        state = state.copy(paused = !state.paused)
        show()
    }

    LaunchedEffect(segment, started) {
        val part = segment ?: return@LaunchedEffect
        if (started && AppGraph.settings.skipsAutomatically(part.kind) && part !in skipped) {
            skipped = skipped + part
            seekTo(part.endMs)
        }
    }

    // Subtitles move up out of the way of the controls.
    LaunchedEffect(controls, started) { if (started) engine.setSubtitleLifted(controls) }

    LaunchedEffect(controls, touch, playing, panel) {
        if (controls && playing && !failed && panel == Panel.None) {
            delay(HIDE_AFTER_MS)
            controls = false
        }
    }

    LaunchedEffect(playing, touch, panel, buffering) {
        pauseScreen = false
        if (!playing && started && !ended && !failed && !buffering && panel == Panel.None && request.meta != null) {
            delay(PAUSE_SCREEN_AFTER_MS)
            controls = false
            pauseScreen = true
        }
    }

    val rootFocus = remember { FocusRequester() }
    val barFocus = remember { FocusRequester() }
    val playFocus = remember { FocusRequester() }
    val retryFocus = remember { FocusRequester() }
    val skipFocus = remember { FocusRequester() }
    val buttonFocus = remember { Panel.entries.associateWith { FocusRequester() } }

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
                else -> barFocus.requestFocus()
            }
        }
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

    val nextUp = request.nextVideo
    val nearEnd = duration >= CLIP_BELOW_MS && (ended || (started && position >= upNextAt(AppGraph.settings.upNextAt, duration)))
    val upNext = nearEnd && !upNextCancelled && nextUp != null && request.meta != null && AppGraph.settings.autoplayNext
    val recommend = ended && duration >= CLIP_BELOW_MS && !recommendationsDismissed && request.meta?.type == "movie" && panel == Panel.None
    val askStill = upNext && AppGraph.settings.stillWatchingAfter in 1..AppGraph.autoEpisodes
    LaunchedEffect(recommend) { if (recommend) controls = false }
    fun openNext() {
        val meta = request.meta ?: return
        rememberPlayback(request, duration, duration, live = false)
        movedOn[0] = true
        AppGraph.playing = null
        AppGraph.streams.open(meta, nextUp ?: return, upNext = true)
    }
    LaunchedEffect(upNext) {
        if (!upNext || askStill) return@LaunchedEffect
        countdown = UP_NEXT_SECONDS
        while (countdown > 0) {
            delay(1000)
            if (!state.paused || state.ended) countdown--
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

    fun switchToStandard() {
        AppGraph.playing = request.copy(mpv = false, startMs = if (started) state.positionMs else request.startMs, startLengthMs = if (started) 0L else request.startLengthMs, auto = false)
    }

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
    val hasEpisodes = meta != null && request.video != null && meta.videos.isNotEmpty()

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .onPreviewKeyEvent {
                if (it.key == Key.Back && panel == Panel.None) {
                    if (it.type == KeyEventType.KeyUp) back()
                    return@onPreviewKeyEvent true
                }
                if (it.type == KeyEventType.KeyDown) AppGraph.autoEpisodes = 0
                if (it.type == KeyEventType.KeyDown && (controls || pauseScreen)) touch++
                false
            }
            .focusRequester(rootFocus)
            .focusable()
            .onKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) return@onKeyEvent false
                when (e.key) {
                    Key.MediaPlayPause -> { togglePlay(); true }
                    Key.MediaPlay -> { engine.setPaused(false); show(); true }
                    Key.MediaPause -> { engine.setPaused(true); show(); true }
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
        AndroidView(
            factory = { c ->
                SurfaceView(c).apply {
                    isFocusable = false
                    holder.addCallback(object : SurfaceHolder.Callback {
                        override fun surfaceCreated(holder: SurfaceHolder) = engine.attach(holder.surface)
                        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = engine.resize(width, height)
                        override fun surfaceDestroyed(holder: SurfaceHolder) = engine.detach()
                    })
                }
            },
            modifier = if (engine.embedded) Modifier.embeddedPictureSize(state.aspect, aspect) else Modifier.fillMaxSize(),
        )

        // The TV's decoder draws only the picture, so the lines of text subtitles are drawn here.
        if (engine.embedded && engine.subtitleText.isNotEmpty()) {
            val lift by androidx.compose.animation.core.animateDpAsState(if (controls) 150.dp else SUBTITLE_REST, com.morivia.tv.design.railMotion(), label = "mpv subtitle lift")
            SubtitleLayer(
                textCues(engine.subtitleText),
                lift,
                AppGraph.settings.subtitleSize / 100f,
                state.hdr,
            )
        }

        if (pauseScreen) PauseScreen(request)

        // All the loading is done behind the cover: it stays until the film plays with its colours settled, its own
        // spinner goes first, and then it fades away over the film.
        LaunchedEffect(started) {
            if (!started || shown) return@LaunchedEffect
            kotlinx.coroutines.delay(MPV_SETTLE_MS)
            kotlinx.coroutines.withTimeoutOrNull(MPV_READY_WAIT_MS) { androidx.compose.runtime.snapshotFlow { buffering }.first { !it } }
            coverDone = true
            kotlinx.coroutines.delay(MPV_SPINNER_OUT_MS)
            shownAt[0] = android.os.SystemClock.uptimeMillis()
            shown = true
        }
        AnimatedVisibility(!shown && !failed, enter = androidx.compose.animation.EnterTransition.None, exit = fadeOut(tween(com.morivia.tv.design.PAGE_FADE_MS))) {
            StartingCover(request, torrent?.let { torrentLine(peers) }, loading = !coverDone)
        }
        // Only a real stall brings up the spinner, never in the first seconds of the film.
        var stalled by remember { mutableStateOf(false) }
        val waiting = shown && buffering && !failed && !ended
        LaunchedEffect(waiting) {
            stalled = false
            if (waiting) {
                kotlinx.coroutines.delay(MPV_STALL_SHOW_MS)
                val quiet = shownAt[0] + MPV_QUIET_START_MS - android.os.SystemClock.uptimeMillis()
                if (quiet > 0) kotlinx.coroutines.delay(quiet)
                stalled = true
            }
        }
        AnimatedVisibility(waiting && stalled, Modifier.align(Alignment.Center), enter = fadeIn(tween(250)), exit = fadeOut(tween(250))) {
            MoriviaSpinner(size = 44.dp)
        }
        if (exitShade.value > 0f) Box(Modifier.fillMaxSize().graphicsLayer { alpha = exitShade.value }.background(Color.Black))

        if (!pauseScreen) RatingNotice(request, started && !controls, Modifier.align(Alignment.TopStart).padding(top = 48.dp, start = 56.dp))
        SimklRewatchAsk(request, started)
        if (infoShown && started && !pauseScreen) {
            val lines = listOfNotNull(
                "mpv",
                listOf(request.stream.addon, request.stream.name.replace('\n', ' ')).filter { it.isNotBlank() }.distinct().joinToString(" · "),
                videoInfo,
                tracks.firstOrNull { it.type == "audio" && it.selected }?.let { mpvDetails(it) },
            )
            Column(Modifier.align(Alignment.TopEnd).padding(top = 88.dp, end = 40.dp).background(Color.Black.copy(alpha = 0.78f), RoundedCornerShape(16.dp)).padding(18.dp)) {
                lines.forEach { BasicText(it, style = MoriviaText.Small.copy(color = Color.White)) }
            }
        }

        val glare = AppGraph.settings.dimControlsOnHdr && state.hdr
        AnimatedVisibility((controls && started) || failed, enter = fadeIn(com.morivia.tv.design.railMotion()), exit = fadeOut(com.morivia.tv.design.railMotion())) {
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
                                // A fresh engine, since a failed or hung one may not take the address again.
                                onClick = { AppGraph.playing = request.copy(startMs = if (started) state.positionMs else request.startMs, startLengthMs = if (started) 0L else request.startLengthMs, auto = false, attempt = request.attempt + 1) },
                                modifier = Modifier.focusRequester(retryFocus),
                                primary = true,
                            )
                            // The same order as in the standard player: another source comes before the other player.
                            if (sources.size > 1) {
                                CapsuleButton(stringResource(R.string.player_other_source), onClick = { open(Panel.Sources) })
                            }
                            CapsuleButton(stringResource(R.string.player_switch_standard), onClick = { switchToStandard() })
                            CapsuleButton(stringResource(R.string.report_issue), onClick = { reporting = true })
                            CapsuleButton(stringResource(R.string.player_back), onClick = { AppGraph.playing = null })
                        }
                    }
                } else {
                    // The timeline and its buttons keep the media direction, so Left is always back.
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(start = 56.dp, end = 56.dp, bottom = 32.dp)) {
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
                                    if (playing) MoriviaIcons.Pause else MoriviaIcons.Play,
                                    stringResource(if (playing) R.string.player_pause else R.string.player_play),
                                    Modifier.focusRequester(playFocus),
                                    onClick = { togglePlay() },
                                )
                                if (request.nextVideo != null && meta != null) {
                                    PlayerButton(MoriviaIcons.Next, stringResource(R.string.player_next), onClick = { openNext() })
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
                                if (AppGraph.party.available && !AppGraph.experience.essential) {
                                    // Watch parties keep in step on the standard player, so this moves over to it.
                                    PlayerButton(MoriviaIcons.People, stringResource(R.string.party_title)) {
                                        AppGraph.playing = request.copy(mpv = false, startMs = if (started) state.positionMs else request.startMs, startLengthMs = if (started) 0L else request.startLengthMs, auto = false, openParty = true)
                                    }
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
                    seekTo(segment.endMs)
                },
                modifier = Modifier.align(Alignment.BottomEnd).padding(end = 56.dp, bottom = if (controls) 190.dp else 48.dp).focusRequester(skipFocus),
                primary = true,
            )
        }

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
            UpNextCard(video = nextUp, seconds = countdown, onPlay = { openNext() }, modifier = Modifier.align(Alignment.BottomEnd))
        }
        if (recommend) request.meta?.let { FilmRecommendations(it) }

        if (reporting) ReportIssueDialog(request, position, mpv = true, error = null) { reporting = false }
        when (panel) {
            Panel.None, Panel.Party -> Unit
            Panel.Subtitles -> {
                BackHandler { closePanel() }
                val builtIn = tracks.filter { it.type == "sub" && !it.external && (it.selected || listsSubtitle(it.language)) }
                val chosen = tracks.firstOrNull { it.type == "sub" && it.selected }
                val off = stringResource(R.string.player_off)
                val builtInHeading = stringResource(R.string.player_built_in)
                val forced = stringResource(R.string.player_forced)
                val rows = builtIn.mapIndexed { n, t ->
                    Choice("t${t.id}", mpvName(t, unknown, numbered, n), listOfNotNull(t.title?.takeIf { it.isNotBlank() && !it.equals(mpvName(t, unknown, numbered, n), ignoreCase = true) }, forced.takeIf { t.forced }, mpvCodec(t.codec)?.takeUnless { c -> t.title.orEmpty().contains(c, ignoreCase = true) }).joinToString(" · ").ifBlank { null })
                }
                SidePanel(
                    title = stringResource(R.string.player_subtitles),
                    sections = buildList {
                        add(PanelSection(null, listOf(Choice("off", off))))
                        if (rows.isNotEmpty()) add(PanelSection(builtInHeading, rows))
                        addAll(addonSubtitleSections(addonSubtitles, unknown, chosenAddonSubtitle))
                    },
                    selected = when {
                        chosen == null -> "off"
                        chosen.external -> chosenAddonSubtitle?.let { "a${it.url}" }
                        else -> "t${chosen.id}"
                    },
                    note = if (subtitlesLoading) stringResource(R.string.player_looking_subtitles) else null,
                    onPick = { key ->
                        closePanel()
                        autoSubtitleDone = true
                        when {
                            key == "off" -> {
                                chosenAddonSubtitle = null
                                engine.selectSubtitle(null)
                            }
                            key.startsWith("a") -> addonSubtitles.firstOrNull { "a${it.url}" == key }?.let { chooseAddonSubtitle(it) }
                            else -> {
                                chosenAddonSubtitle = null
                                engine.selectSubtitle(key.drop(1).toInt())
                            }
                        }
                    },
                )
            }
            Panel.Audio -> {
                BackHandler { closePanel() }
                val audio = tracks.filter { it.type == "audio" }
                val rows = audio.mapIndexed { n, t ->
                    Choice("t${t.id}", mpvName(t, unknown, numbered, n), listOfNotNull(t.title?.takeIf { it.isNotBlank() && !it.equals(mpvName(t, unknown, numbered, n), ignoreCase = true) }, mpvDetails(t).ifBlank { null }).joinToString(" · ").ifBlank { null })
                }
                SidePanel(
                    title = stringResource(R.string.player_audio),
                    sections = listOf(PanelSection(null, rows)),
                    selected = audio.firstOrNull { it.selected }?.let { "t${it.id}" },
                    note = if (audio.size <= 1) stringResource(R.string.player_no_tracks) else null,
                    onPick = { key ->
                        closePanel()
                        engine.selectAudio(key.drop(1).toInt())
                    },
                )
            }
            Panel.Speed -> SpeedPanel(speed, onPick = {
                speed = it
                engine.setSpeed(it)
                closePanel()
            }, onDismiss = { closePanel() })
            Panel.Aspect -> AspectPanel(aspect, onPick = {
                aspect = it
                // Filling crops what sticks out, so "fit width" fills only when the video is narrower than the screen.
                val wide = state.aspect > 16f / 9f + 0.01f
                val narrow = state.aspect > 0f && state.aspect < 16f / 9f - 0.01f
                engine.setPicture(
                    stretch = it == AspectMode.Stretch,
                    fill = it == AspectMode.Crop || (it == AspectMode.FitWidth && narrow) || (it == AspectMode.FitHeight && wide),
                    zoom = ln(it.zoom.toDouble()) / ln(2.0),
                )
                closePanel()
            }, onDismiss = { closePanel() })
            Panel.Chapters -> ChaptersPanel(chapters, position, onPick = { chapter ->
                closePanel()
                seekTo(chapter.startMs)
            }, onDismiss = { closePanel() })
            Panel.Sources -> SourcesPanel(sources, request.stream, onPick = { stream ->
                closePanel()
                if (stream != request.stream) AppGraph.playing = request.copy(stream = stream, startMs = if (started) state.positionMs else request.startMs, startLengthMs = if (started) 0L else request.startLengthMs, auto = false)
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
            Panel.More -> MorePanel(
                subtitleDelayMs = subtitleDelay,
                infoShown = infoShown,
                nightLevel = AppGraph.settings.nightLevel,
                // mpv has no silence skipping.
                skipSilence = null,
                audioDelayMs = AppGraph.settings.audioDelayMs,
                onAudioDelay = {
                    AppGraph.settings.changeAudioDelay(it)
                    engine.setAudioDelay(AppGraph.settings.audioDelayMs.toLong())
                },
                onDelay = {
                    subtitleDelay = it
                    engine.setSubtitleDelay(it)
                },
                onInfo = {
                    infoShown = !infoShown
                    closePanel()
                },
                onNight = { AppGraph.settings.changeNightLevel(it) },
                onSilence = {},
                onExternal = {
                    closePanel()
                    engine.setPaused(true)
                    if (ExternalPlayer.open(context, request, state.positionMs, addonSubtitles, segments)) AppGraph.playing = null
                    else AppGraph.showNotice(R.string.notice_no_player_app)
                },
                onReport = {
                    closePanel()
                    reporting = true
                },
                engineLabel = stringResource(R.string.player_switch_standard),
                onEngine = { switchToStandard() },
                onDismiss = { closePanel() },
            )
        }
    }
}

private fun mpvName(track: MpvTrack, unknown: String, numbered: String, index: Int): String =
    track.language?.takeIf { !it.equals("und", true) }?.let { Languages.name(it, unknown) } ?: numbered.format(index + 1)

/** "TRUEHD · 5.1" */
@Composable
private fun mpvDetails(track: MpvTrack): String = listOfNotNull(
    mpvCodec(track.codec),
    when (track.channels) {
        0 -> null
        1 -> stringResource(R.string.player_channels_mono)
        2 -> stringResource(R.string.player_channels_stereo)
        6 -> "5.1"
        8 -> "7.1"
        else -> stringResource(R.string.player_channels_count, track.channels)
    },
    // A title such as "DTS-HD MA 5.1" already says the codec and the channels.
).filterNot { part -> track.title.orEmpty().contains(part, ignoreCase = true) }.joinToString(" · ")

/** mpv's codec names, as people know them; null when mpv names none. */
@Composable
private fun mpvCodec(codec: String?): String? = when (val c = codec?.trim()?.lowercase(Locale.ROOT).orEmpty()) {
    "" -> null
    "hdmv_pgs_subtitle", "pgssub" -> "PGS"
    "dvd_subtitle", "dvdsub" -> "VobSub"
    "dvb_subtitle" -> "DVB"
    "subrip", "srt" -> "SRT"
    "ass", "ssa" -> c.uppercase(Locale.ROOT)
    "webvtt" -> "WebVTT"
    "mov_text" -> stringResource(R.string.player_timed_text)
    "eac3" -> "Dolby Digital Plus"
    "ac3" -> "Dolby Digital"
    "truehd" -> "Dolby TrueHD"
    "dts" -> "DTS"
    "aac" -> "AAC"
    "opus" -> "Opus"
    "flac" -> "FLAC"
    "vorbis" -> "Vorbis"
    "mp3" -> "MP3"
    else -> c.uppercase(Locale.ROOT)
}

/**
 * Where the picture goes when the TV's decoder draws it. The decoder stretches the picture over its whole
 * surface, so the surface itself takes the video's shape and the viewer's choice of size.
 */
private fun Modifier.embeddedPictureSize(videoAspect: Float, mode: AspectMode): Modifier = this.fillMaxSize().layout { measurable, constraints ->
    val w = constraints.maxWidth.toFloat()
    val h = constraints.maxHeight.toFloat()
    val screen = w / h
    val video = if (videoAspect > 0f) videoAspect else screen
    val (width, height) = when (mode) {
        AspectMode.Stretch -> w to h
        AspectMode.Crop -> if (video > screen) h * video to h else w to w / video
        AspectMode.FitWidth -> w to w / video
        AspectMode.FitHeight -> h * video to h
        else -> if (video > screen) w to w / video else h * video to h
    }
    val placedWidth = (width * mode.zoom).roundToInt().coerceAtLeast(1)
    val placedHeight = (height * mode.zoom).roundToInt().coerceAtLeast(1)
    val placeable = measurable.measure(Constraints.fixed(placedWidth, placedHeight))
    layout(constraints.maxWidth, constraints.maxHeight) {
        placeable.place(((w - placedWidth) / 2).roundToInt(), ((h - placedHeight) / 2).roundToInt())
    }
}

/** Subtitle lines as the one cue [SubtitleLayer] draws. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private fun textCues(text: String) = listOf(androidx.media3.common.text.Cue.Builder().setText(text).build())

private const val MPV_SETTLE_MS = 1_000L
private const val MPV_READY_WAIT_MS = 4_000L
private const val MPV_SPINNER_OUT_MS = 200L
private const val MPV_STALL_SHOW_MS = 1_500L
private const val MPV_QUIET_START_MS = 8_000L
private const val MPV_EXIT_MS = 300
