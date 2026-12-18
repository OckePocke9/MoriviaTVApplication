package com.morivia.tv

import android.app.Application
import android.content.Intent
import com.morivia.tv.data.HomeScreenRow
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import com.morivia.tv.main.ExternalPlayer
import com.morivia.tv.data.Diagnostics
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.runtime.setValue
import com.morivia.tv.design.moriviaGlow
import com.morivia.tv.design.PictureCrossfade
import com.morivia.tv.design.LocalMoriviaTheme
import com.morivia.tv.design.LocalMoriviaSurfaces
import com.morivia.tv.design.MoriviaSurfaces
import com.morivia.tv.design.MoriviaTheme
import com.morivia.tv.main.MainShell
import com.morivia.tv.main.ShowcaseClock
import com.morivia.tv.main.ShowcaseHost
import com.morivia.tv.profiles.ProfileEditorScreen
import com.morivia.tv.profiles.WhoIsWatchingScreen
import com.morivia.tv.start.LoadingScreen
import com.morivia.tv.main.PartyHost
import com.morivia.tv.data.AppPrefs
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.request.allowHardware
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

class MoriviaApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        Diagnostics.recordCrashes(this)
        AppPrefs.init(this)
        // Sets the default locale to the chosen app language; the wrapped context itself is not needed here.
        com.morivia.tv.data.AppLanguage.wrap(this)
        com.morivia.tv.data.SubtitleFont.init(this)
        SingletonImageLoader.setSafe { ImageLoader.Builder(it).allowHardware(AppPrefs.hardwareImages).build() }
        AppGraph.init(this)
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        // Android puts the TV's locale back as the default on every change (a new HDMI mode,
        // for one), which turned the chosen language's numbers and age ratings into the TV's.
        com.morivia.tv.data.AppLanguage.keepDefault()
    }
}

class MainActivity : ComponentActivity() {
    // Other player apps answer with how far the viewer got.
    private val externalPlayer = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { ExternalPlayer.finished(it.data) }

    override fun attachBaseContext(newBase: android.content.Context) = super.attachBaseContext(com.morivia.tv.data.AppLanguage.wrap(newBase))

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        com.morivia.tv.data.AppLanguage.keepDefault()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ExternalPlayer.launcher = { externalPlayer.launch(it) }
        // Only a fresh opening follows a link; coming back from Recents does not repeat it.
        if (savedInstanceState == null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) takeLink(intent)
        setContent { MoriviaRoot() }
        // The app paints every pixel itself; a window background under it is one more
        // full-screen layer, which costs about 3.5 ms a frame on a Google TV Streamer.
        window.setBackgroundDrawable(null)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        takeLink(intent)
        // Back from the TV home screen through the app tile: with two or more profiles the app opens on
        // Who is watching, as it does at a fresh start; with one profile it carries on where it was.
        val graph = AppGraph
        if (intent.getBooleanExtra(EXTRA_FROM_TILE, false) && wasStopped && graph.playing == null &&
            graph.profiles.profiles.size >= 2 && graph.screen == Screen.Main
        ) {
            graph.screen = Screen.WhoIsWatching
        }
        wasStopped = false
    }

    private var wasStopped = false

    private fun takeLink(intent: Intent) {
        intent.data?.takeIf { it.scheme == HomeScreenRow.SCHEME }?.let { AppGraph.pendingLink = it }
    }

    override fun onStop() {
        super.onStop()
        wasStopped = true
        AppGraph.publishHomeRow()
        AppGraph.sync.foreground(false)
    }

    // Lint misreads this public Activity override as the restricted androidx.core one.
    @android.annotation.SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (ShowcaseClock.swallow(event)) return true
        // Back held down asks "Exit Morivia?" wherever the viewer is, except while something plays.
        if (event.keyCode == android.view.KeyEvent.KEYCODE_BACK && AppGraph.playing == null) {
            if (event.action == android.view.KeyEvent.ACTION_DOWN && event.repeatCount > 0) {
                if (!backHeld && (event.isLongPress || event.eventTime - event.downTime >= BACK_HOLD_MS)) {
                    backHeld = true
                    AppGraph.askExit = true
                }
                return true
            }
            // The release that ends a hold is not a Back press.
            if (event.action == android.view.KeyEvent.ACTION_UP && backHeld) {
                backHeld = false
                return true
            }
        }
        var handled = super.dispatchKeyEvent(event)
        // After a touch nothing may have focus, and a direction key would go nowhere.
        if (!handled && event.action == android.view.KeyEvent.ACTION_DOWN && event.keyCode in DIRECTION_KEYS && AppGraph.playing == null) {
            handled = com.morivia.tv.main.FocusRescue.rescue()
        }
        // A direction held down moves faster the longer it is held: two steps per repeat, then three.
        if (handled && event.action == android.view.KeyEvent.ACTION_DOWN && AppGraph.playing == null && event.keyCode in DIRECTION_KEYS) {
            val extra = when {
                event.repeatCount >= FASTEST_AFTER_REPEATS -> 2
                event.repeatCount >= FASTER_AFTER_REPEATS -> 1
                else -> 0
            }
            repeat(extra) { super.dispatchKeyEvent(event) }
        }
        com.morivia.tv.design.NavigationSounds.after(this, event, handled)
        return handled
    }

    private var backHeld = false

    companion object {
        const val EXTRA_FROM_TILE = "com.morivia.tv.FROM_TILE"
        private val DIRECTION_KEYS = setOf(
            android.view.KeyEvent.KEYCODE_DPAD_UP, android.view.KeyEvent.KEYCODE_DPAD_DOWN,
            android.view.KeyEvent.KEYCODE_DPAD_LEFT, android.view.KeyEvent.KEYCODE_DPAD_RIGHT,
        )
        private const val FASTER_AFTER_REPEATS = 8
        private const val FASTEST_AFTER_REPEATS = 24
    }

    override fun onResume() {
        super.onResume()
        ShowcaseClock.touch()
        AppGraph.sync.foreground(true)
    }
}

@Composable
private fun MoriviaRoot() {
    val graph = AppGraph
    val theme = graph.previewTheme ?: graph.profiles.active?.theme ?: MoriviaTheme.ORIGINAL
    val surfaces = MoriviaSurfaces.of(graph.settings.blackBackground, graph.settings.blackCards)

    LaunchedEffect(graph.screen, graph.pendingLink) { graph.openPendingLink() }

    LaunchedEffect(Unit) {
        if (graph.screen == Screen.Loading) {
            // The loading screen stays until what comes next is ready, and never shorter than a moment.
            val started = System.currentTimeMillis()
            graph.warmUp()
            if (AppPrefs.startupSplash) delay((LOADING_MIN_MS - (System.currentTimeMillis() - started)).coerceAtLeast(0))
            graph.screen = graph.screenAfterLoading()
        }
    }

    // Large text scales the type only; cards and spacing keep their size.
    val density = androidx.compose.ui.platform.LocalDensity.current
    val textScale = if (AppGraph.settings.largeText) LARGE_TEXT_SCALE else 1f
    val scaled = androidx.compose.ui.unit.Density(density.density, density.fontScale * textScale)
    CompositionLocalProvider(LocalMoriviaTheme provides theme, LocalMoriviaSurfaces provides surfaces, androidx.compose.ui.platform.LocalDensity provides scaled) {
        Box(Modifier.fillMaxSize().background(surfaces.background)) {
            // The sign-in pages are one screen here: the wall keeps gliding while its pages change on top of it.
            val wanted = graph.screen.let { if (it.signIn) Screen.SignInMenu else it }
            // Into and out of the sign-in pages a picture of the screen left stays on top while the next one is built
            // under it, and only then fades away over it: the two cross, so nothing dark ever shows in between, and
            // only one screen is drawn besides the picture.
            val rootPicture = androidx.compose.ui.graphics.rememberGraphicsLayer()
            var shown by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(wanted) }
            var cover by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null) }
            val coverAlpha = androidx.compose.runtime.remember { androidx.compose.animation.core.Animatable(0f) }
            var coverCut by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
            LaunchedEffect(wanted) {
                if (wanted == shown) return@LaunchedEffect
                val crossing = (wanted == Screen.SignInMenu) != (shown == Screen.SignInMenu)
                val bitmap = if (crossing && !graph.settings.reduceMotion) runCatching { rootPicture.toImageBitmap() }.getOrNull() else null
                if (bitmap == null) {
                    coverCut = false
                    shown = wanted
                    if (cover != null) {
                        coverAlpha.animateTo(0f, androidx.compose.animation.core.tween(COVER_FADE_MS, easing = androidx.compose.animation.core.FastOutSlowInEasing))
                        cover = null
                    }
                    return@LaunchedEffect
                }
                coverAlpha.snapTo(1f)
                cover = bitmap
                coverCut = true
                shown = wanted
                // The new screen's heavy first frames pass unseen under the picture; then the picture fades.
                com.morivia.tv.design.settle()
                coverAlpha.animateTo(0f, androidx.compose.animation.core.tween(COVER_FADE_MS, easing = androidx.compose.animation.core.FastOutSlowInEasing))
                cover = null
                coverCut = false
            }
            // Loading, Who's watching and the profile editor stand on one stage, drawn once under the fade between
            // them: the light and its colour carry on from one to the next instead of going dark in between.
            val onStage = shown == Screen.Loading || shown == Screen.WhoIsWatching || shown is Screen.ProfileEditor
            // From the stage into Home, the stage's light stays lit under Home until Home's big picture is there,
            // so the TV never shows black just before Home. At most a moment, if no picture comes.
            val holdForHome = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
            val wasOnStage = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(onStage) }
            LaunchedEffect(shown) {
                val fromStage = wasOnStage.value
                wasOnStage.value = onStage
                if (shown != Screen.Main || !fromStage) return@LaunchedEffect
                holdForHome.value = true
                kotlinx.coroutines.withTimeoutOrNull(HOME_PICTURE_WAIT_MS) {
                    androidx.compose.runtime.snapshotFlow { com.morivia.tv.design.SharedStage.homePicture }.first { it }
                }
                holdForHome.value = false
            }
            // The screen shown before this one: updated after each change, so while a change is composed it still
            // names the screen being left.
            val leftScreen = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(shown) }
            LaunchedEffect(shown) {
                leftScreen.value = shown
                // Off to the sign-in pages: a profile chosen before no longer waits for Home's picture after them.
                if (!onStage && shown != Screen.Main) com.morivia.tv.design.SharedStage.awaitHomePicture = false
            }
            val stageAlpha by androidx.compose.animation.core.animateFloatAsState(
                if (onStage || holdForHome.value) 1f else 0f,
                // Leaving the stage, its light stays until the old page has faded out and then gives way as the new
                // page fades in, so the screen never goes black in between.
                // Coming from Main, the stage lights at once under Main, which hides it until it fades out over the lit
                // stage: no dark step between Main and Who's watching or the profile editor.
                // Only from Main itself, never across the sign-in pages (their own cover does that change).
                if (graph.settings.reduceMotion || coverCut || (onStage && leftScreen.value == Screen.Main)) androidx.compose.animation.core.snap()
                else androidx.compose.animation.core.tween(STAGE_FADE_MS, delayMillis = if (onStage) 0 else STAGE_HOLD_MS),
                label = "stage",
            )
            Box(
                Modifier.fillMaxSize().drawWithContent {
                    rootPicture.record { this@drawWithContent.drawContent() }
                    drawLayer(rootPicture)
                },
            ) {
            if (stageAlpha > 0f) {
                Box(
                    Modifier.fillMaxSize()
                        .graphicsLayer { alpha = stageAlpha; compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.ModulateAlpha }
                        .moriviaGlow(com.morivia.tv.design.SharedStage.theme ?: graph.profiles.lastTheme),
                )
            }
            PictureCrossfade(
                shown,
                Modifier.fillMaxSize(),
                durationMs = 420,
                prepare = true,
                cut = { _, _ -> coverCut },
                // From the stage into Home, the stage page stays until Home's big picture is there, so Home never
                // shows without it and then has it pop in. At most a moment, if no picture comes. Only after a profile
                // was chosen on Who's watching: never at the start of the app, nor around signing in or out.
                ready = { from, to ->
                    val fromStage = from == Screen.Loading || from == Screen.WhoIsWatching || from is Screen.ProfileEditor
                    val chosen = com.morivia.tv.design.SharedStage.awaitHomePicture
                    if (to == Screen.Main) com.morivia.tv.design.SharedStage.awaitHomePicture = false
                    val hero = graph.settings.showHero && (graph.home as? HomeState.Ready)?.hero?.isNotEmpty() == true
                    if (chosen && !coverCut && to == Screen.Main && fromStage && hero && graph.mainTab == com.morivia.tv.main.MainTab.HOME.name) {
                        kotlinx.coroutines.withTimeoutOrNull(HOME_PICTURE_READY_MS) {
                            androidx.compose.runtime.snapshotFlow { com.morivia.tv.design.SharedStage.homePicture }.first { it }
                        }
                    }
                },
            ) { screen ->
              CompositionLocalProvider(com.morivia.tv.design.LocalSharedStage provides (screen == Screen.Loading || screen == Screen.WhoIsWatching || screen is Screen.ProfileEditor)) {
                when (screen) {
                    Screen.Loading -> LoadingScreen(graph.profiles.lastTheme)
                    Screen.SignInMenu, Screen.SignInQr, Screen.SignUpQr, is Screen.SignInEmail -> com.morivia.tv.start.SignInPages()
                    Screen.WhoIsWatching -> WhoIsWatchingScreen()
                    is Screen.ProfileEditor -> ProfileEditorScreen(screen.profileId, screen.fromSettings)
                    Screen.Main -> MainShell()
                }
              }
            }
            }
            cover?.let { picture ->
                androidx.compose.foundation.Image(
                    bitmap = picture,
                    contentDescription = null,
                    contentScale = androidx.compose.ui.layout.ContentScale.FillBounds,
                    modifier = Modifier.fillMaxSize().graphicsLayer { alpha = coverAlpha.value },
                )
            }
            if (graph.askExit) {
                val activity = androidx.activity.compose.LocalActivity.current
                com.morivia.tv.main.ExitDialog(
                    onExit = { graph.askExit = false; com.morivia.tv.main.leaveApp(activity) },
                    onDismiss = { graph.askExit = false },
                    openedByHold = true,
                )
            }
            PartyHost()
            ShowcaseHost()
        }
    }
}

private const val LOADING_MIN_MS = 1200L
/** The picture of the screen left fades away over the next one in this long. */
private const val COVER_FADE_MS = 460
/** The shared stage fades as fast as the old page fades out under [PictureCrossfade] (half of its 420 ms). */
private const val STAGE_FADE_MS = 210
/** How long the stage's light holds when a page off the stage comes: the few unseen frames and the old page's fade. */
private const val STAGE_HOLD_MS = 280
/** The longest the stage waits under Home for Home's big picture. */
private const val HOME_PICTURE_WAIT_MS = 2500L
/** The longest the stage page stays over a Home built unseen, waiting for Home's big picture. */
private const val HOME_PICTURE_READY_MS = 1200L
private const val BACK_HOLD_MS = 500L

private const val LARGE_TEXT_SCALE = 1.18f
