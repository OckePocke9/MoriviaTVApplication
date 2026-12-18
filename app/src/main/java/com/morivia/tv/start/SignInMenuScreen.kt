package com.morivia.tv.start

import androidx.activity.compose.LocalActivity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize

import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import com.morivia.tv.design.startToEnd
import com.morivia.tv.design.shadePicture
import com.morivia.tv.design.MoriviaText
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.morivia.tv.AppGraph
import com.morivia.tv.R
import com.morivia.tv.Screen
import com.morivia.tv.design.CapsuleButton
import com.morivia.tv.design.MoriviaColors
import com.morivia.tv.design.MoriviaWordmark

/**
 * The start menu and the pages behind it, over one wall of posters that keeps gliding while the pages
 * change: the page leaving fades out as the next one fades in and settles into place.
 */
@Composable
fun SignInPages() {
    val graph = AppGraph
    // After signing in the screen is no longer a sign-in page; the last one stays while this fades away.
    val last = remember { arrayOf<Screen>(Screen.SignInMenu) }
    graph.screen.let { if (it.signIn) last[0] = it }
    // The wall glides for as long as a sign-in page is up: the TV does not dim or start its
    // screensaver here, which would stop it.
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
    // A code to sign in with is made while the menu is up, so the QR code is there the moment its page opens.
    LaunchedEffect(Unit) { graph.prefetchTvLogin() }
    Box(Modifier.fillMaxSize().background(MoriviaColors.Background)) {
        PosterWall(graph.wallPosters)
        // The two shades over the wall belong to no page: the menu's (dark under its words) and the dialogs' (dim all
        // over). Opening a dialog its shade comes first and the menu's goes under it; closing, the menu's comes back
        // first. The wall never shows brighter in between, and the shades are drawn as stretched pictures, which the
        // Streamer draws far faster than a shade worked out for every pixel.
        val dialog = last[0] != Screen.SignInMenu
        val dim = androidx.compose.animation.core.animateFloatAsState(
            if (dialog) 1f else 0f,
            if (dialog) tween(PAGE_IN_MS, easing = FastOutSlowInEasing) else tween(PAGE_IN_MS, delayMillis = PAGE_OUT_MS / 2, easing = FastOutSlowInEasing),
            label = "dialog shade",
        )
        val menuShade = androidx.compose.animation.core.animateFloatAsState(
            if (dialog) 0f else 1f,
            if (dialog) tween(PAGE_OUT_MS, delayMillis = PAGE_IN_MS, easing = FastOutSlowInEasing) else tween(PAGE_OUT_MS, easing = FastOutSlowInEasing),
            label = "menu shade",
        )
        Box(
            Modifier.fillMaxSize().shadePicture(
                startToEnd(
                    0f to MoriviaColors.Background,
                    0.34f to MoriviaColors.Background.copy(alpha = 0.96f),
                    0.62f to MoriviaColors.Background.copy(alpha = 0.70f),
                    1f to MoriviaColors.Background.copy(alpha = 0.34f),
                ),
            ) { menuShade.value },
        )
        Box(
            Modifier.fillMaxSize().shadePicture(
                androidx.compose.ui.graphics.Brush.verticalGradient(
                    listOf(MoriviaColors.Background.copy(alpha = 0.72f), MoriviaColors.Background.copy(alpha = 0.94f)),
                ),
                across = false,
            ) { dim.value },
        )
        AnimatedContent(
            targetState = last[0],
            modifier = Modifier.fillMaxSize(),
            // Each page fades itself ([pageFade]): drawn straight onto the screen with the alpha, never through an
            // offscreen picture of the whole screen, which made every open and close stutter on the Streamer.
            transitionSpec = { (EnterTransition.None togetherWith ExitTransition.None).using(null) },
            label = "sign-in page",
        ) { page ->
            when (page) {
                Screen.SignInQr -> SignInQrScreen(signUp = false)
                Screen.SignUpQr -> SignInQrScreen(signUp = true)
                is Screen.SignInEmail -> EmailSignInScreen(page.signUp)
                else -> SignInMenuScreen()
            }
        }
    }
}

internal const val PAGE_IN_MS = 380
internal const val PAGE_OUT_MS = 240
/** The page coming in starts after a few frames, once it has been built, so building it is never part of the fade. */
internal const val PAGE_IN_DELAY_MS = 60

/**
 * A sign-in page's fade in and out: its parts drawn with the alpha one by one (ModulateAlpha), which costs nothing
 * extra, instead of the whole page first into an offscreen picture of the screen.
 */
@OptIn(androidx.compose.animation.ExperimentalAnimationApi::class)
@Composable
internal fun AnimatedVisibilityScope.pageFade(): Modifier {
    val alpha = transition.animateFloat(
        transitionSpec = {
            if (targetState == EnterExitState.Visible) tween(PAGE_IN_MS, delayMillis = PAGE_IN_DELAY_MS, easing = FastOutSlowInEasing)
            else tween(PAGE_OUT_MS, easing = FastOutSlowInEasing)
        },
        label = "page fade",
    ) { if (it == EnterExitState.Visible) 1f else 0f }
    return Modifier.graphicsLayer {
        this.alpha = alpha.value
        compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.ModulateAlpha
    }
}
/** After this the page that was left has faded out and been taken away. */
private const val SETTLE_MS = 460L

/** Start menu: Sign In, Continue without account, Sign Up, beside a slowly gliding wall of posters. */
@Composable
internal fun AnimatedVisibilityScope.SignInMenuScreen() {
    val graph = AppGraph
    val activity = LocalActivity.current
    val requesters = remember { List(3) { FocusRequester() } }

    BackHandler { activity?.finish() }

    // Focus lands on the way the viewer came in or left by: Continue without account after a guest
    // signs out. It is asked for again once the page left behind is gone and when a dialog has closed,
    // because focus otherwise falls on the first button then.
    val want = remember { graph.signInFocus.coerceIn(0, 2) }
    var settled by remember { mutableStateOf(false) }
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(windowFocused) {
        runCatching { requesters[if (settled) graph.signInFocus.coerceIn(0, 2) else want].requestFocus() }
        if (!settled) {
            kotlinx.coroutines.delay(SETTLE_MS)
            runCatching { requesters[want].requestFocus() }
            graph.signInFocus = want
            settled = true
        }
    }

    // The shade under the words (solid on the left, open over the posters on the right) is drawn by [SignInPages].
    Box(Modifier.fillMaxSize().then(pageFade())) {
        Column(
            Modifier.align(Alignment.CenterStart).padding(start = 64.dp).width(450.dp).animateEnterExit(
                enter = slideInHorizontally(tween(PAGE_IN_MS, delayMillis = PAGE_IN_DELAY_MS, easing = FastOutSlowInEasing)) { -it / 12 },
                exit = slideOutHorizontally(tween(PAGE_OUT_MS, easing = FastOutSlowInEasing)) { -it / 16 },
            ),
        ) {
            MoriviaWordmark(markSize = com.morivia.tv.design.START_MARK_SIZE, textSize = com.morivia.tv.design.START_MARK_TEXT)
            Spacer(Modifier.height(30.dp))
            BasicText(
                stringResource(R.string.signin_headline),
                // Room above the first line, so the dot of an i is not cut off.
                modifier = Modifier.padding(top = 6.dp),
                style = MoriviaText.Display.copy(
                    fontSize = 38.sp,
                    lineHeight = 50.sp,
                    color = Color.White,
                    lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
                ),
            )
            Spacer(Modifier.height(12.dp))
            BasicText(
                stringResource(R.string.signin_subline),
                style = MoriviaText.Body.copy(fontSize = 15.sp, lineHeight = 22.sp, color = MoriviaColors.TextSecondary),
            )
            Spacer(Modifier.height(32.dp))
            val labels = listOf(R.string.signin_sign_in, R.string.signin_guest, R.string.signin_sign_up)
            labels.forEachIndexed { index, label ->
                CapsuleButton(
                    text = stringResource(label),
                    modifier = Modifier
                        .width(320.dp)
                        .focusRequester(requesters[index])
                        .onFocusChanged { if (it.isFocused && settled) graph.signInFocus = index },
                    onClick = {
                        when (index) {
                            0 -> graph.screen = Screen.SignInQr
                            1 -> graph.continueAsGuest()
                            else -> graph.screen = Screen.SignUpQr
                        }
                    },
                )
                if (index < labels.lastIndex) Spacer(Modifier.height(12.dp))
            }
        }
    }
}

/**
 * The wall behind every sign-in page: the films most watched right now, gliding down to the right.
 * A film comes in at the top left and leaves at the bottom right. Where the wall stands follows the
 * clock, not the app, so it has moved on while the app was closed and never starts over.
 */
@Composable
internal fun PosterWall(posters: List<String>) {
    if (posters.size < WALL_COLUMNS) return
    val rows = posters.size / WALL_COLUMNS
    // Wall-clock time says where the wall stands; the frame clock moves it, so every frame is one even step.
    val startedAt = remember { System.currentTimeMillis() / 1000.0 }
    val elapsed = remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) {
        val first = withFrameNanos { it }
        while (true) withFrameNanos { elapsed.longValue = it - first }
    }
    val density = LocalDensity.current
    val stepX = with(density) { (WALL_POSTER + WALL_GAP).toPx() }
    val stepY = with(density) { (WALL_POSTER * 1.5f + WALL_GAP).toPx() }
    val speedX = with(density) { WALL_SPEED.toPx() }
    // One poster down for each poster to the right: a straight line from corner to corner.
    val speedY = speedX * (stepY / stepX)
    val tileWidth = stepX * WALL_COLUMNS
    val tileHeight = stepY * rows
    val shape = RoundedCornerShape(10.dp)

    // Each poster is its own layer that only moves: nothing is drawn again while the wall glides. A poster
    // that has left at the bottom right comes back in at the top left, outside the screen both times.
    Box(Modifier.fillMaxSize()) {
        repeat(rows * WALL_COLUMNS) { index ->
            val homeX = (index % WALL_COLUMNS) * stepX
            val homeY = (index / WALL_COLUMNS) * stepY
            AsyncImage(
                model = posters[index],
                contentDescription = null,
                contentScale = ContentScale.Crop,
                // Grey only until the picture is there: a fill under every poster was drawn each frame for nothing.
                placeholder = androidx.compose.ui.graphics.painter.ColorPainter(MoriviaColors.GlassRest),
                error = androidx.compose.ui.graphics.painter.ColorPainter(MoriviaColors.GlassRest),
                modifier = Modifier
                    .size(width = WALL_POSTER, height = WALL_POSTER * 1.5f)
                    .graphicsLayer {
                        val seconds = startedAt + elapsed.longValue / 1e9
                        translationX = ((homeX + seconds * speedX) % tileWidth).toFloat() - stepX
                        translationY = ((homeY + seconds * speedY) % tileHeight).toFloat() - stepY
                        this.shape = shape
                        clip = true
                    },
            )
        }
    }
}

private const val WALL_COLUMNS = 8
internal const val WALL_POSTER_DP = 150
private val WALL_POSTER = WALL_POSTER_DP.dp
private val WALL_GAP = 16.dp
/** How far the wall glides to the right in a second. */
private val WALL_SPEED = 9.dp
