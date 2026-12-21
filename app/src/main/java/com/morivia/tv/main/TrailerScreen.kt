package com.morivia.tv.main

import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.compose.PlayerSurface
import androidx.media3.ui.compose.SURFACE_TYPE_TEXTURE_VIEW
import androidx.media3.ui.compose.modifiers.resizeWithContentScale
import androidx.media3.ui.compose.state.rememberPresentationState
import com.morivia.tv.AppGraph
import com.morivia.tv.R
import com.morivia.tv.data.TrailerSource
import com.morivia.tv.data.YouTubeTrailers
import com.morivia.tv.design.CapsuleButton
import com.morivia.tv.design.MoriviaColors
import com.morivia.tv.design.MoriviaSpinner
import com.morivia.tv.design.MoriviaText
import com.morivia.tv.design.railMotion
import kotlinx.coroutines.delay
import java.util.Locale

/**
 * Morivia's trailer player. The trailer's video files are read from YouTube by Morivia's own code and played
 * in Morivia's own player. OK pauses, Left and Right move back and forward (further the longer the key is
 * held), Up shows the progress line and Down hides it; Back closes. Up to three of the title's trailers are
 * tried; when none plays, the YouTube app is offered instead.
 */
@OptIn(UnstableApi::class)
@Composable
fun TrailerScreen(id: String) {
    val context = LocalContext.current
    val focus = remember { FocusRequester() }
    // A 4K trailer that YouTube stops serving is tried again at 1080p, as on a TV that cannot show 4K.
    var maxHeight by remember { mutableIntStateOf(YouTubeTrailers.maxHeight(AppGraph.settings.trailer4k)) }
    var found by remember { mutableStateOf<TrailerSource?>(null) }
    var shownId by remember { mutableStateOf<String?>(null) }
    var dropped by remember { mutableStateOf<Pair<String, Int>?>(null) }
    var failed by remember { mutableStateOf(false) }
    // Videos whose files YouTube refused while playing; the next of the title's videos is tried instead, and once all
    // have been tried, the whole round again with a fresh visitor, before anything is given up.
    var refused by remember { mutableStateOf<Set<String>>(emptySet()) }
    var round by remember { mutableIntStateOf(0) }
    LaunchedEffect(id, maxHeight, refused, round) {
        dropped?.let { (gone, height) -> YouTubeTrailers.forget(gone, height) }
        val all = listOf(id) + AppGraph.trailerOthers
        val ids = (listOfNotNull(shownId) + all).distinct().filterNot { it in refused }
        val picked = if (ids.isEmpty()) null else YouTubeTrailers.firstPlayable(ids, maxHeight, asked = !AppGraph.trailerAuto)
        when {
            picked != null -> { shownId = picked.first; found = picked.second }
            round < TRAILER_ROUNDS && !AppGraph.trailerAuto -> {
                all.forEach { YouTubeTrailers.forget(it, maxHeight) }
                YouTubeTrailers.freshVisitor()
                shownId = null
                refused = emptySet()
                round++
            }
            else -> failed = true
        }
    }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    // A trailer that started by itself and cannot play just closes, as at its end.
    LaunchedEffect(failed) { if (failed && AppGraph.trailerAuto) AppGraph.trailer = null }
    BackHandler { AppGraph.trailer = null }

    val source = found
    val player = remember(source) { source?.let { trailerPlayer(context, it, maxHeight).apply { playWhenReady = true } } }
    var playing by remember { mutableStateOf(false) }
    var started by remember { mutableStateOf(false) }
    var position by remember { mutableLongStateOf(0L) }
    var length by remember { mutableLongStateOf(0L) }
    // The progress line shows for a moment after each key and while paused.
    var touched by remember { mutableIntStateOf(0) }
    var controls by remember { mutableStateOf(true) }
    LaunchedEffect(touched, playing) {
        controls = true
        if (playing) {
            delay(CONTROLS_MS)
            controls = false
        }
    }
    if (player != null) {
        DisposableEffect(player) {
            val listener = object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
                override fun onRenderedFirstFrame() { started = true }
                override fun onPlaybackStateChanged(state: Int) { if (state == Player.STATE_ENDED) AppGraph.trailer = null }
                override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                    (error.cause as? androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException)?.let { bad ->
                        val uri = bad.dataSpec.uri
                        android.util.Log.i("MoriviaTrailer", "refused ${bad.responseCode}: c=${uri.getQueryParameter("c")} range=${uri.getQueryParameter("range")} pos=${bad.dataSpec.position} len=${bad.dataSpec.length} host=${uri.host?.substringBefore(".")?.takeLast(6)} headers=${bad.dataSpec.httpRequestHeaders.keys}")
                    }
                    val lower = YouTubeTrailers.maxHeight(false)
                    val shown = shownId
                    if (maxHeight > lower && shown != null) {
                        dropped = shown to maxHeight
                        found = null
                        maxHeight = lower
                    } else if (shown != null) {
                        // These files were refused: the next video, or the next round, is tried.
                        dropped = shown to maxHeight
                        found = null
                        shownId = null
                        refused = refused + shown
                    } else {
                        failed = true
                    }
                }
            }
            player.addListener(listener)
            onDispose {
                player.removeListener(listener)
                player.release()
            }
        }
        LaunchedEffect(player) {
            while (true) {
                position = player.currentPosition
                length = player.duration.coerceAtLeast(0L)
                delay(TICK_MS)
            }
        }
    }
    val shown by animateFloatAsState(if (started) 1f else 0f, railMotion(), label = "trailerIn")

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .focusRequester(focus)
            .onPreviewKeyEvent { event ->
                // A trailer that started by itself takes no keys but Back, which stops it.
                if (AppGraph.trailerAuto) return@onPreviewKeyEvent event.key != Key.Back && event.key != Key.Escape
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                if (failed || player == null) return@onPreviewKeyEvent false
                touched++
                when (event.key) {
                    Key.DirectionCenter, Key.Enter, Key.NumPadEnter, Key.MediaPlayPause, Key.Spacebar ->
                        if (player.isPlaying) player.pause() else player.play()
                    Key.MediaPlay -> player.play()
                    Key.MediaPause -> player.pause()
                    Key.DirectionRight, Key.MediaFastForward -> player.seekTo((player.currentPosition + step(event.nativeKeyEvent.repeatCount)).coerceAtMost(player.duration.coerceAtLeast(0L)))
                    Key.DirectionLeft, Key.MediaRewind -> player.seekTo((player.currentPosition - step(event.nativeKeyEvent.repeatCount)).coerceAtLeast(0L))
                    Key.DirectionUp -> controls = true
                    Key.DirectionDown -> { controls = false; return@onPreviewKeyEvent true }
                    else -> return@onPreviewKeyEvent false
                }
                true
            }
            .focusable(),
    ) {
        if (player != null && !failed) {
            val presentation = rememberPresentationState(player)
            PlayerSurface(
                player = player,
                surfaceType = SURFACE_TYPE_TEXTURE_VIEW,
                modifier = Modifier
                    .resizeWithContentScale(ContentScale.Fit, presentation.videoSizeDp)
                    .graphicsLayer { alpha = shown }
                    .align(Alignment.Center),
            )
        }
        if (!started && !failed) MoriviaSpinner(Modifier.align(Alignment.Center), size = 40.dp)
        if (AppGraph.trailerAuto && !failed) {
            BasicText(
                stringResource(R.string.trailer_back_hint),
                style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary),
                modifier = Modifier.align(Alignment.TopEnd).padding(top = 36.dp, end = 48.dp).graphicsLayer { alpha = shown },
            )
        }
        if (failed) {
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                BasicText(stringResource(R.string.trailer_failed), style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary))
                Spacer(Modifier.height(20.dp))
                val button = remember { FocusRequester() }
                LaunchedEffect(Unit) { runCatching { button.requestFocus() } }
                CapsuleButton(
                    stringResource(R.string.trailer_open_youtube),
                    onClick = {
                        val intent = youTubeIntent(context, id)
                        val opened = intent != null && runCatching { context.startActivity(intent) }.isSuccess
                        if (!opened) AppGraph.showNotice(R.string.notice_no_trailer_app)
                        AppGraph.trailer = null
                    },
                    primary = true,
                    modifier = Modifier.focusRequester(button),
                )
            }
        }
        AnimatedVisibility(controls && started && !failed && !AppGraph.trailerAuto, Modifier.align(Alignment.BottomCenter), enter = fadeIn(railMotion()), exit = fadeOut(railMotion())) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.8f))))
                    .padding(start = 64.dp, end = 64.dp, top = 60.dp, bottom = 40.dp),
            ) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    BasicText(stringResource(R.string.detail_trailer), style = MoriviaText.Title.copy(color = Color.White))
                    BasicText("${trailerClock(position)} / ${trailerClock(length)}", style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary))
                }
                Spacer(Modifier.height(14.dp))
                WatchBar(if (length > 0L) (position.toFloat() / length).coerceIn(0f, 1f) else 0f)
            }
        }
    }
}

/** How far Left or Right moves: 3 seconds, and further while the key is held (5, 8, then 12 seconds). */
private fun step(repeat: Int): Long = when {
    repeat >= 12 -> 12_000L
    repeat >= 6 -> 8_000L
    repeat >= 2 -> 5_000L
    else -> 3_000L
}

private fun trailerClock(ms: Long): String {
    val s = (ms / 1000).toInt().coerceAtLeast(0)
    return String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60)
}

private const val CONTROLS_MS = 3_000L
private const val TRAILER_ROUNDS = 2
private const val TICK_MS = 500L

/**
 * A trailer playing behind a page (the Home hero, or a title's page) in Morivia's own player. It fades in once its
 * first picture shows, under the same fade into the page colour as the picture, and reports when it ends ([onEnd]
 * with true) or cannot play (false). [others] are tried when [id] cannot play. While [paused] it holds its place
 * and fades out; it goes on from there when [paused] turns false again. When the app leaves the screen it pauses.
 */
@OptIn(UnstableApi::class)
@Composable
internal fun BackgroundTrailer(
    id: String,
    page: Color,
    rtl: Boolean,
    onEnd: (ended: Boolean) -> Unit,
    others: List<String> = emptyList(),
    muted: Boolean = true,
    paused: Boolean = false,
    zoom: Float = HERO_ZOOM,
    onStarted: () -> Unit = {},
) {
    val context = LocalContext.current
    // A 4K trailer that YouTube stops serving is tried again at 1080p, as on a TV that cannot show 4K.
    var maxHeight by remember { mutableIntStateOf(YouTubeTrailers.maxHeight(AppGraph.settings.trailer4k)) }
    var source by remember { mutableStateOf<TrailerSource?>(null) }
    var shownId by remember { mutableStateOf<String?>(null) }
    var dropped by remember { mutableStateOf<Pair<String, Int>?>(null) }
    LaunchedEffect(id, maxHeight) {
        dropped?.let { (gone, height) -> YouTubeTrailers.forget(gone, height) }
        val picked = YouTubeTrailers.firstPlayable(listOfNotNull(shownId) + id + others, maxHeight)
        if (picked == null) onEnd(false) else { shownId = picked.first; source = picked.second }
    }
    val player: ExoPlayer? = remember(source) {
        source?.let { trailerPlayer(context, it, maxHeight).apply { volume = if (muted) 0f else 1f; playWhenReady = !paused } }
    }
    var started by remember { mutableStateOf(false) }
    var away by remember { mutableStateOf(false) }
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val watcher = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_PAUSE) away = true
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) away = false
        }
        owner.lifecycle.addObserver(watcher)
        onDispose { owner.lifecycle.removeObserver(watcher) }
    }
    if (player != null) {
        LaunchedEffect(player, muted) { player.volume = if (muted) 0f else 1f }
        LaunchedEffect(player, paused, away) { player.playWhenReady = !paused && !away }
        LaunchedEffect(started) { if (started) onStarted() }
        DisposableEffect(player) {
            val listener = object : Player.Listener {
                override fun onRenderedFirstFrame() { started = true }
                override fun onPlaybackStateChanged(state: Int) { if (state == Player.STATE_ENDED) { started = false; onEnd(true) } }
                override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                    started = false
                    val lower = YouTubeTrailers.maxHeight(false)
                    val shown = shownId
                    if (maxHeight > lower && shown != null) {
                        dropped = shown to maxHeight
                        source = null
                        maxHeight = lower
                    } else {
                        onEnd(false)
                    }
                }
            }
            player.addListener(listener)
            onDispose {
                player.removeListener(listener)
                player.release()
            }
        }
    }
    val shown by animateFloatAsState(if (started && !paused) 1f else 0f, railMotion(), label = "heroTrailer")
    Box(Modifier.fillMaxSize().graphicsLayer { alpha = shown }) {
        if (player != null) {
            val presentation = rememberPresentationState(player)
            PlayerSurface(
                player = player,
                surfaceType = SURFACE_TYPE_TEXTURE_VIEW,
                // Filling the hero, a little enlarged so no black bars of the video itself show.
                modifier = Modifier
                    .fillMaxSize()
                    .resizeWithContentScale(ContentScale.Crop, presentation.videoSizeDp)
                    .graphicsLayer { scaleX = zoom; scaleY = zoom },
            )
        }
        // The same fade into the page as the hero picture: from the text side and from below.
        val edge = if (rtl) Brush.horizontalGradient(0.35f to Color.Transparent, 0.75f to page)
        else Brush.horizontalGradient(0.25f to page, 0.65f to Color.Transparent)
        Box(Modifier.fillMaxSize().background(edge))
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.55f to Color.Transparent, 1f to page)))
    }
}

private const val HERO_ZOOM = 1.35f
