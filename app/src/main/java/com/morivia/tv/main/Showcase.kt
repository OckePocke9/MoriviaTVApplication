package com.morivia.tv.main

import android.os.SystemClock
import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.morivia.tv.AppGraph
import com.morivia.tv.HomeState
import com.morivia.tv.Screen
import com.morivia.tv.data.MetaPreview
import com.morivia.tv.design.PictureCrossfade
import com.morivia.tv.design.shadePicture
import com.morivia.tv.design.joinFacts
import com.morivia.tv.design.MoriviaColors
import com.morivia.tv.design.MoriviaText
import kotlinx.coroutines.delay

/** Knows how long the remote has been left alone, and whether the Showcase is on screen. */
object ShowcaseClock {
    var showing by mutableStateOf(false)
        private set
    private var lastInput = SystemClock.elapsedRealtime()
    private var swallowed = 0

    fun touch() {
        lastInput = SystemClock.elapsedRealtime()
    }

    fun idleMillis(): Long = SystemClock.elapsedRealtime() - lastInput

    fun show() {
        showing = true
    }

    fun hide() {
        touch()
        showing = false
    }

    /** The key that closes the Showcase does nothing else. True when the event must stop here. */
    fun swallow(event: KeyEvent): Boolean {
        touch()
        val volume = event.keyCode == KeyEvent.KEYCODE_VOLUME_UP || event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN ||
            event.keyCode == KeyEvent.KEYCODE_VOLUME_MUTE
        if (showing && !volume && event.action == KeyEvent.ACTION_DOWN) {
            swallowed = event.keyCode
            showing = false
            return true
        }
        if (swallowed != 0 && event.keyCode == swallowed) {
            if (event.action == KeyEvent.ACTION_UP) swallowed = 0
            return true
        }
        return false
    }
}

/** Titles with a wide picture, from the rows on Home. */
private fun slides(): List<MetaPreview> {
    val home = AppGraph.home as? HomeState.Ready ?: return emptyList()
    return (home.hero + home.rows.flatMap { it.items.take(8) }).filter { it.background != null }.distinctBy { it.id }
}

/** Starts the Showcase after the chosen idle time and draws it over everything. */
@Composable
fun ShowcaseHost() {
    val focused by rememberUpdatedState(LocalWindowInfo.current.isWindowFocused)
    LaunchedEffect(Unit) {
        var wasFocused = true
        while (true) {
            delay(CHECK_MS)
            // A dialog or another app has the remote: the idle time starts over when it comes back.
            if (!focused || !wasFocused) ShowcaseClock.touch()
            wasFocused = focused
            val minutes = AppGraph.settings.showcaseMinutes
            val browsing = AppGraph.screen == Screen.Main && AppGraph.experience.mode != null && AppGraph.playing == null && AppGraph.streams.request == null
            if (!browsing) {
                ShowcaseClock.touch()
            } else if (focused && minutes > 0 && !ShowcaseClock.showing && ShowcaseClock.idleMillis() >= minutes * 60_000L && slides().isNotEmpty()) {
                ShowcaseClock.show()
            }
        }
    }
    // It comes and goes with a soft fade instead of jumping onto the screen (Oscar, 2026-12-17).
    androidx.compose.animation.AnimatedVisibility(
        visible = ShowcaseClock.showing,
        enter = androidx.compose.animation.fadeIn(tween(SHOW_FADE_MS)),
        exit = androidx.compose.animation.fadeOut(tween(HIDE_FADE_MS)),
    ) { Showcase() }
}

@Composable
private fun Showcase() {
    BackHandler(enabled = ShowcaseClock.showing) { ShowcaseClock.hide() }
    // The system keyboard is a window of its own above the app: it is put away so nothing of the app shows on the Showcase.
    val view = androidx.compose.ui.platform.LocalView.current
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) {
        keyboard?.hide()
        val input = view.context.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager
        input?.hideSoftInputFromWindow(view.windowToken, 0)
    }
    val list = remember { slides().shuffled().take(30) }
    if (list.isEmpty()) return
    var index by remember { mutableIntStateOf(0) }
    LaunchedEffect(list) {
        while (list.size > 1) {
            delay(SLIDE_MS)
            index = (index + 1) % list.size
        }
    }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        PictureCrossfade(list[index % list.size], Modifier.fillMaxSize(), durationMs = 1200) { item ->
            Slide(item)
        }
    }
}

@Composable
private fun Slide(item: MetaPreview) {
    // A slow zoom keeps the picture alive and spares the screen.
    val zoom = remember { Animatable(1f) }
    LaunchedEffect(Unit) { zoom.animateTo(1.09f, tween((SLIDE_MS + 1500).toInt(), easing = LinearEasing)) }
    Box(Modifier.fillMaxSize()) {
        AsyncImage(
            model = item.background,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize().graphicsLayer { scaleX = zoom.value; scaleY = zoom.value },
        )
        Box(Modifier.fillMaxSize().shadePicture(Brush.verticalGradient(0.5f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.88f)), across = false))
        Column(Modifier.align(Alignment.BottomStart).padding(48.dp)) {
            var logoFailed by remember { mutableStateOf(item.logo == null) }
            if (!logoFailed) {
                AsyncImage(
                    model = item.logo,
                    contentDescription = item.name,
                    contentScale = ContentScale.Fit,
                    alignment = Alignment.BottomStart,
                    onError = { logoFailed = true },
                    modifier = Modifier.size(width = 320.dp, height = 96.dp),
                )
            } else {
                BasicText(
                    item.name,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.width(560.dp),
                    style = MoriviaText.Display.copy(color = Color.White),
                )
            }
            Spacer(Modifier.height(12.dp))
            val ratings = heroRatings(item)
            val parts = listOfNotNull(
                item.genres.take(2).joinToString(", ").takeIf { it.isNotEmpty() },
                item.releaseInfo,
                item.imdbRating?.takeIf { ratings.none { r -> r.id == "imdb" } }?.let { "★ $it" },
            )
            BasicText(joinFacts(parts), style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary))
            HeroRatingsLine(ratings)
        }
    }
}

private const val CHECK_MS = 2_000L
private const val SLIDE_MS = 10_000L
private const val SHOW_FADE_MS = 900
private const val HIDE_FADE_MS = 450
