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
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import com.morivia.tv.design.startToEnd
import com.morivia.tv.design.steadyTo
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
import kotlinx.coroutines.flow.first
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
    // It is kept fresh while the menu is up (a few codes at most while nobody presses anything).
    val onMenu = graph.screen == Screen.SignInMenu
    LaunchedEffect(onMenu) {
        graph.prefetchTvLogin(active = true)
        while (onMenu) {
            kotlinx.coroutines.delay(com.morivia.tv.data.TvCodeAhead.CHECK_EVERY_MS)
            graph.prefetchTvLogin()
        }
    }
    Box(Modifier.fillMaxSize().background(MoriviaColors.Background)) {
        PosterWall(graph.wallPosters)
        // The two shades over the wall belong to no page: the menu's (dark under its words) and the dialogs' (dim all
        // over). Opening a dialog its shade comes first and the menu's goes under it; closing, the menu's comes back
        // first. The wall never shows brighter in between, and the shades are drawn as stretched pictures, which the
        // Streamer draws far faster than a shade worked out for every pixel.
        // The two cross slowly and overlap, so the menu's dark side melts away under the dialog's dim (and back)
        // instead of staying black and then going at once.
        val dialog = last[0] != Screen.SignInMenu
        val dim = androidx.compose.animation.core.animateFloatAsState(
            if (dialog) 1f else 0f,
            if (dialog) tween(SHADE_MS, easing = FastOutSlowInEasing)
            else tween(SHADE_MS, delayMillis = SHADE_BACK_LAG_MS, easing = androidx.compose.animation.core.FastOutLinearInEasing),
            label = "dialog shade",
        )
        val menuShade = androidx.compose.animation.core.animateFloatAsState(
            if (dialog) 0f else 1f,
            if (dialog) tween(SHADE_OUT_MS, delayMillis = SHADE_LAG_MS, easing = FastOutSlowInEasing)
            else tween(SHADE_MS, easing = FastOutSlowInEasing),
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
            // A page on its way out takes no presses (the owner, 377): an Up or Down pressed while it fades is kept for the
            // start menu coming in, which moves one step from the button the viewer came by. Back is never held here.
            // The same while all the sign-in pages fade out (Back to Settings): the press goes to the setting there.
            val leaving = transition.targetState != androidx.compose.animation.EnterExitState.Visible
            Box(
                Modifier.fillMaxSize().onPreviewKeyEvent { event ->
                    val gone = !graph.screen.signIn
                    if (!(leaving || gone) || !event.key.isMenuKey()) return@onPreviewKeyEvent false
                    if (event.type == KeyEventType.KeyDown) {
                        if (gone) {
                            com.morivia.tv.design.SettingsFocus.moveAfter = event.key.direction()
                            com.morivia.tv.design.SettingsFocus.moveBy = android.os.SystemClock.uptimeMillis() + MOVE_KEPT_MS
                        } else {
                            when (event.key) {
                                Key.DirectionUp -> menuStepWaiting.intValue -= 1
                                Key.DirectionDown -> menuStepWaiting.intValue += 1
                            }
                        }
                    }
                    true
                },
            ) {
                when (page) {
                    Screen.SignInQr -> SignInQrScreen(signUp = false)
                    Screen.SignUpQr -> SignInQrScreen(signUp = true)
                    is Screen.SignInEmail -> EmailSignInScreen(page.signUp)

                    else -> SignInMenuScreen()
                }
            }
        }
        SignedOutNotice(Modifier.align(Alignment.BottomCenter))
    }
}

/**
 * "You were signed out" when the account went without the viewer choosing it (deleted, or this
 * TV removed on morivia.app): once the start menu has faded in and settled, a glass pill fades in at the bottom for a
 * few seconds and fades out. It lies over the page and takes no room, so nothing on the menu moves.
 */
@Composable
private fun SignedOutNotice(modifier: Modifier) {
    val graph = AppGraph
    var show by remember { mutableStateOf(false) }
    LaunchedEffect(graph.signedOutNotice) {
        if (!graph.signedOutNotice) return@LaunchedEffect
        androidx.compose.runtime.snapshotFlow { graph.screen }.first { it == Screen.SignInMenu }
        kotlinx.coroutines.delay(NOTICE_AFTER_MS)
        show = true
        kotlinx.coroutines.delay(NOTICE_SHOWN_MS)
        show = false
        graph.signedOutNotice = false
    }
    val shown = androidx.compose.animation.core.animateFloatAsState(
        if (show) 1f else 0f,
        tween(if (show) PAGE_IN_MS else PAGE_OUT_MS + 120, easing = FastOutSlowInEasing),
        label = "signed out notice",
    )
    if (!show && shown.value == 0f) return
    Box(
        modifier
            .padding(bottom = 36.dp)
            .graphicsLayer { alpha = shown.value }
            .background(com.morivia.tv.design.MoriviaColors.Dialog.copy(alpha = 0.96f), RoundedCornerShape(50))
            .padding(horizontal = 26.dp, vertical = 14.dp),
    ) {
        BasicText(stringResource(R.string.account_signed_out_notice), style = MoriviaText.Body.copy(color = Color.White))
    }
}

/** After the start menu has come in (and the account's things have gone from the TV), then shown this long. */
private const val NOTICE_AFTER_MS = 1_500L
private const val NOTICE_SHOWN_MS = 3_200L

/** The shades over the wall as a dialog opens or closes: slower than the pages, so the wall's light changes softly. */
private const val SHADE_MS = 620
private const val SHADE_OUT_MS = 760
private const val SHADE_LAG_MS = 120
private const val SHADE_BACK_LAG_MS = 60
internal const val PAGE_IN_MS = 380
internal const val PAGE_OUT_MS = 240
/** The page coming in starts after a few frames, once it has been built, so building it is never part of the fade. */
internal const val PAGE_IN_DELAY_MS = 60
/** The frames a page is given to be built, unseen, before it starts to come in. */
private const val PAGE_BUILD_FRAMES = 3

/**
 * How far a sign-in page has come in, 0 to 1. It starts once the page is built, and moves on only as frames are drawn
 * (395): a page that took longer to build than a fixed wait leapt in half-way.
 * The page's fade and its movement both follow it. The first page is there at once; what is above it brings it in.
 */
@OptIn(androidx.compose.animation.ExperimentalAnimationApi::class)
@Composable
internal fun AnimatedVisibilityScope.pageComing(): androidx.compose.runtime.State<Float> {
    val come = remember {
        androidx.compose.animation.core.Animatable(if (transition.currentState == EnterExitState.Visible) 1f else 0f)
    }
    val wanted = transition.targetState == EnterExitState.Visible
    LaunchedEffect(wanted) {
        if (!wanted || come.value == 1f) return@LaunchedEffect
        // Only a few frames: the motion takes late ones as they come, and the page never lags behind the keyboard.
        repeat(PAGE_BUILD_FRAMES) { withFrameNanos { } }
        come.steadyTo(1f, PAGE_IN_MS)
    }
    return come.asState()
}

/**
 * A sign-in page's fade in ([come]) and out: its parts drawn with the alpha one by one (ModulateAlpha), which costs
 * nothing extra, instead of the whole page first into an offscreen picture of the screen.
 */
@OptIn(androidx.compose.animation.ExperimentalAnimationApi::class)
@Composable
internal fun AnimatedVisibilityScope.pageFade(come: androidx.compose.runtime.State<Float>): Modifier {
    val stay = transition.animateFloat(
        transitionSpec = {
            if (targetState == EnterExitState.Visible) tween(PAGE_IN_MS, easing = FastOutSlowInEasing)
            else tween(PAGE_OUT_MS, easing = FastOutSlowInEasing)
        },
        label = "page fade",
    ) { if (it == EnterExitState.PostExit) 0f else 1f }
    return Modifier.graphicsLayer {
        this.alpha = stay.value * come.value.coerceAtLeast(com.morivia.tv.design.BARELY_THERE)
        compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.ModulateAlpha
    }
}
/** After this the page that was left has faded out and been taken away. */
private const val SETTLE_MS = 460L

/** Up (-1) and Down (+1) pressed on a page while it faded out, for the start menu coming in. */
private val menuStepWaiting = androidx.compose.runtime.mutableIntStateOf(0)

/** How long a direction pressed while the sign-in pages fade out waits for the page coming in. */
private const val MOVE_KEPT_MS = 1_500L

private fun Key.direction(): androidx.compose.ui.focus.FocusDirection? = when (this) {
    Key.DirectionUp -> androidx.compose.ui.focus.FocusDirection.Up
    Key.DirectionDown -> androidx.compose.ui.focus.FocusDirection.Down
    Key.DirectionLeft -> androidx.compose.ui.focus.FocusDirection.Left
    Key.DirectionRight -> androidx.compose.ui.focus.FocusDirection.Right
    else -> null
}

private fun Key.isMenuKey() = this == Key.DirectionUp || this == Key.DirectionDown || this == Key.DirectionLeft ||
    this == Key.DirectionRight || this == Key.DirectionCenter || this == Key.Enter || this == Key.NumPadEnter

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
    // The owner, 377: once the viewer has pressed a key here, focus is theirs; it is never asked for again behind them.
    // Coming back before it had gone (Back pressed while it still faded out) is a new entry too.
    val shown = transition.targetState == androidx.compose.animation.EnterExitState.Visible
    var want by remember { androidx.compose.runtime.mutableIntStateOf(graph.signInFocus.coerceIn(0, 2)) }
    var settled by remember { mutableStateOf(false) }
    var focused by remember { androidx.compose.runtime.mutableIntStateOf(-1) }
    var moved by remember { mutableStateOf(false) }
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(windowFocused, shown) {
        if (!shown) {
            settled = false
            moved = false
            return@LaunchedEffect
        }
        if (settled) {
            runCatching { requesters[graph.signInFocus.coerceIn(0, 2)].requestFocus() }
            return@LaunchedEffect
        }
        menuStepWaiting.intValue = 0
        want = graph.signInFocus.coerceIn(0, 2)
        // From the first frame the buttons can take focus, the one the viewer came by has it; an Up or Down pressed
        // while the page left faded then moves one step from there.
        val started = System.currentTimeMillis()
        while (!moved && System.currentTimeMillis() - started < SETTLE_MS) {
            val step = menuStepWaiting.intValue
            val target = (want + step).coerceIn(0, 2)
            if (focused != target) runCatching { requesters[target].requestFocus() }
            if (focused == target && step != 0) moved = true
            withFrameNanos { }
        }
        // Only when nothing here has focus and the viewer has not moved (the page left took it with it).
        if (!moved && focused < 0) runCatching { requesters[(want + menuStepWaiting.intValue).coerceIn(0, 2)].requestFocus() }
        menuStepWaiting.intValue = 0
        graph.signInFocus = focused.takeIf { it >= 0 } ?: want
        settled = true
    }

    // The words come in from the edge they stand at, also when the page is mirrored (395).
    val edge = if (androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl) 1 else -1
    // The shade under the words (solid on the left, open over the posters on the right) is drawn by [SignInPages].
    val come = pageComing()
    Box(Modifier.fillMaxSize().then(pageFade(come))) {
        Column(
            Modifier.align(Alignment.CenterStart).padding(start = 64.dp).width(450.dp)
                .onPreviewKeyEvent { event ->
                    if (event.type == KeyEventType.KeyDown && event.key.isMenuKey()) moved = true
                    false
                }
                .animateEnterExit(
                    enter = EnterTransition.None,
                    exit = slideOutHorizontally(tween(PAGE_OUT_MS, easing = FastOutSlowInEasing)) { edge * it / 16 },
                )
                .graphicsLayer {
                    translationX = edge * size.width / 12f * (1f - come.value)
                    compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.ModulateAlpha
                },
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
                    // In a long language the words get smaller instead of being cut (395).
                    fit = true,
                    modifier = Modifier
                        .width(320.dp)
                        .focusRequester(requesters[index])
                        .onFocusChanged {
                            if (it.isFocused) focused = index else if (focused == index) focused = -1
                            if (it.isFocused && (settled || moved)) {
                                graph.signInFocus = index
                                // Someone is at the TV: the code made ahead is kept fresh again.
                                graph.prefetchTvLogin(active = true)
                            }
                        },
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
 * A film comes in at the top left and leaves at the bottom right (mirrored in right-to-left). Where the wall stands follows the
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
    // Mirrored, the posters stand from the right edge, so the wall comes in at the top right and leaves at the bottom
    // left (395): its open side stays the one away from the words.
    val onward = if (androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl) -1f else 1f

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
                        translationX = onward * (((homeX + seconds * speedX) % tileWidth).toFloat() - stepX)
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
