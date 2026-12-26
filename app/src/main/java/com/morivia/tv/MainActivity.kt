package com.morivia.tv

import kotlinx.coroutines.launch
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
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.runtime.setValue
import com.morivia.tv.design.keysAfterTyping
import com.morivia.tv.design.moriviaGlow
import com.morivia.tv.design.ScreenCrossfade
import com.morivia.tv.design.steadyTo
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
        debugBlock(intent)
        if (BuildConfig.DEBUG) debugHolds()
        ExternalPlayer.launcher = { externalPlayer.launch(it) }
        AppGraph.recreateScreen = { recreate() }
        // Only a fresh opening follows a link; coming back from Recents does not repeat it.
        if (savedInstanceState == null) takeLink(intent.takeIf { it.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0 })
        // Opened again after it was left, while it still ran: it starts as a cold start would.
        if (savedInstanceState == null) AppGraph.reopened()
        // The start screens' light and the mark are painted ahead on another thread while the window opens: painted
        // by the first frames themselves, they held the loading screen's first frames up on a TV streamer.
        val metrics = resources.displayMetrics
        val screen = androidx.compose.ui.geometry.Size(metrics.widthPixels.toFloat(), metrics.heightPixels.toFloat())
        val themes = runCatching { listOf(AppGraph.profiles.lastTheme) + AppGraph.profiles.profiles.map { it.theme } }.getOrDefault(emptyList())
        val pictures = resources
        // The typefaces too, with the words Who's watching opens with: read while the loading line moved, they held
        // up its last frames.
        val context = this
        val words = runCatching {
            listOf("Morivia", getString(R.string.who_title), getString(R.string.who_subtitle), getString(R.string.who_menu_hint)) +
                AppGraph.profiles.profiles.map { it.name }
        }.getOrDefault(emptyList())
        Thread {
            com.morivia.tv.design.warmMarkPictures(pictures)
            com.morivia.tv.design.warmStageLight(screen, themes)
            com.morivia.tv.design.warmFonts(context, words)
        }.start()
        setContent { MoriviaRoot() }
        // The app paints every pixel itself; a window background under it is one more
        // full-screen layer, which costs about 3.5 ms a frame on a Google TV Streamer.
        window.setBackgroundDrawable(null)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        takeLink(intent)
        debugBlock(intent)
        // Debug builds only: walks the after-sign-in pages again with the session already here (383 test aid).
        if (BuildConfig.DEBUG && intent.getBooleanExtra("morivia_debug_replay_sign_in", false)) AppGraph.debugReplaySignIn()
        // Back from the TV home screen through the app tile, the app carries on where it was (391).
    }

    // Opened in any other way, a title pressed before that and still waiting is no longer wanted (395).
    private fun takeLink(intent: Intent?) {
        AppGraph.pendingLink = intent?.data?.takeIf { it.scheme == HomeScreenRow.SCHEME }
    }

    override fun onStop() {
        super.onStop()
        AppGraph.publishHomeRow()
        AppGraph.sync.foreground(false)
    }

    // Lint misreads this public Activity override as the restricted androidx.core one.
    @android.annotation.SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        AppGraph.lastKeyAt = android.os.SystemClock.uptimeMillis()
        if (event.action == android.view.KeyEvent.ACTION_DOWN && event.keyCode in DIRECTION_KEYS) AppGraph.lastMoveAt = AppGraph.lastKeyAt
        // A setting coming back after another screen has not got focus yet: the direction waits for it, so it is
        // neither lost nor undone (the owner, 377).
        if (com.morivia.tv.design.SettingsFocus.holding && event.keyCode in DIRECTION_KEYS) {
            if (event.action == android.view.KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                com.morivia.tv.design.SettingsFocus.moveAfter = when (event.keyCode) {
                    android.view.KeyEvent.KEYCODE_DPAD_UP -> androidx.compose.ui.focus.FocusDirection.Up
                    android.view.KeyEvent.KEYCODE_DPAD_DOWN -> androidx.compose.ui.focus.FocusDirection.Down
                    android.view.KeyEvent.KEYCODE_DPAD_LEFT -> androidx.compose.ui.focus.FocusDirection.Left
                    else -> androidx.compose.ui.focus.FocusDirection.Right
                }
                com.morivia.tv.design.SettingsFocus.moveBy = AppGraph.lastKeyAt + HELD_MOVE_MS
            }
            return true
        }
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

    /** Debug builds only (388 test aid): how long the loading line holds the app up once while it sweeps. */
    private fun debugBlock(intent: Intent?) {
        if (BuildConfig.DEBUG && intent?.hasExtra(EXTRA_DEBUG_BLOCK) == true) {
            com.morivia.tv.design.LoadingSweep.debugBlockMs = intent.getIntExtra(EXTRA_DEBUG_BLOCK, 0).toLong()
        }
    }

    /**
     * Debug builds only (388 test aid): a remote key held down, sent the way Android sends one (a press, repeats after
     * the repeat timeout, a release), so held moves can be measured where no real remote can be held:
     * `am broadcast -a com.morivia.tv.DEBUG_HOLD -p com.morivia.tv --ei key 22 --ei ms 1500`.
     */
    private fun debugHolds() {
        val handler = android.os.Handler(mainLooper)
        val receiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: android.content.Context, i: Intent) {
                val code = i.getIntExtra("key", android.view.KeyEvent.KEYCODE_DPAD_RIGHT)
                val ms = i.getIntExtra("ms", 1_500).toLong()
                val down = android.os.SystemClock.uptimeMillis()
                val first = android.view.ViewConfiguration.getKeyRepeatTimeout().toLong()
                val every = android.view.ViewConfiguration.getKeyRepeatDelay().toLong()
                fun send(action: Int, repeat: Int, at: Long) = handler.postAtTime({
                    dispatchKeyEvent(android.view.KeyEvent(down, at, action, code, repeat, 0, android.view.KeyCharacterMap.VIRTUAL_KEYBOARD, 0, if (repeat == 1) android.view.KeyEvent.FLAG_LONG_PRESS else 0))
                }, at)
                send(android.view.KeyEvent.ACTION_DOWN, 0, down)
                var at = down + first
                var n = 1
                while (at < down + ms) { send(android.view.KeyEvent.ACTION_DOWN, n++, at); at += every }
                send(android.view.KeyEvent.ACTION_UP, 0, down + ms)
            }
        }
        androidx.core.content.ContextCompat.registerReceiver(this, receiver, android.content.IntentFilter("com.morivia.tv.DEBUG_HOLD"), androidx.core.content.ContextCompat.RECEIVER_EXPORTED)
        lifecycle.addObserver(object : androidx.lifecycle.DefaultLifecycleObserver {
            override fun onDestroy(owner: androidx.lifecycle.LifecycleOwner) { unregisterReceiver(receiver) }
        })
    }

    companion object {
        /** Debug builds only: see [debugBlock]. */
        const val EXTRA_DEBUG_BLOCK = "morivia_debug_block_ms"
        /** How long a direction pressed while a setting comes back waits for it. */
        private const val HELD_MOVE_MS = 1_500L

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
        // Back in front: the account's list of TVs hears from this one, at most every fifteen minutes.
        AppGraph.scope.launch(kotlinx.coroutines.Dispatchers.IO) { AppGraph.devices.foreground() }
    }
}

@Composable
private fun MoriviaRoot() {
    val graph = AppGraph
    val theme = graph.previewTheme ?: graph.profiles.active?.takeIf { !graph.signOutLoading }?.theme
        ?: com.morivia.tv.data.themeWithoutProfile(graph.session.mode, graph.signOutLoading, graph.profiles.profiles.firstOrNull()?.theme)
    val surfaces = MoriviaSurfaces.of(graph.settings.blackBackground, graph.settings.blackCards)

    LaunchedEffect(graph.screen, graph.pendingLink) { graph.openPendingLink() }

    LaunchedEffect(Unit) {
        if (graph.screen == Screen.Loading) {
            // The loading screen stays until what comes next is ready, and never shorter than a moment.
            val started = System.currentTimeMillis()
            // The loading screen's one deadline counts from the start of the app (388): from the moment the TV started
            // it, when that was just now.
            com.morivia.tv.data.LoadingDeadline.startOfApp(android.os.Process.getStartUptimeMillis())
            graph.warmUp()
            if (AppPrefs.startupSplash) delay((LOADING_MIN_MS - (System.currentTimeMillis() - started)).coerceAtLeast(0))
            // The line keeps sweeping while the page after it is built (387): it runs to its end only as the loading
            // screen fades out, so it never stands still and grey.
            val next = graph.screenAfterLoading()
            // Straight into Home (one profile): as after choosing a profile on Who's watching, the loading screen
            // stays until Home is built and its big picture drawn unseen, and only then fades into it.
            if (next == Screen.Main) com.morivia.tv.design.SharedStage.awaitHomePicture = true
            graph.screen = next
        }
    }

    // Large text scales the type only; cards and spacing keep their size.
    val density = androidx.compose.ui.platform.LocalDensity.current
    val textScale = if (AppGraph.settings.largeText) LARGE_TEXT_SCALE else 1f
    // The TV's own text size counts up to 115 %, where every page still has room for its buttons (395); Morivia's
    // Large text comes on top of it.
    val scaled = androidx.compose.ui.unit.Density(density.density, minOf(density.fontScale, SYSTEM_TEXT_MOST) * textScale)
    CompositionLocalProvider(LocalMoriviaTheme provides theme, LocalMoriviaSurfaces provides surfaces, androidx.compose.ui.platform.LocalDensity provides scaled) {
        // The stage, when fully lit, paints every pixel itself: the background under it is then left out, one
        // full-screen layer less for the graphics chip on every frame of the stage screens.
        val stageCovers = androidx.compose.runtime.remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
        Box(Modifier.fillMaxSize().keysAfterTyping().drawBehind { if (stageCovers.floatValue < 1f) drawRect(surfaces.background) }) {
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
                // A picture of the loading screen is taken only once its line has finished its sweep.
                if (crossing && shown == Screen.Loading) com.morivia.tv.design.LoadingSweep.finish()
                val bitmap = if (crossing && !graph.settings.reduceMotion) wholePicture(rootPicture) else null
                if (bitmap == null) {
                    coverCut = false
                    shown = wanted
                    if (wanted == Screen.SignInMenu) graph.startMenuShown()
                    if (cover != null) {
                        coverAlpha.steadyTo(0f, COVER_FADE_MS)
                        cover = null
                        graph.coverUp = false
                    }
                    return@LaunchedEffect
                }
                // A hair from whole, so the graphics chip has drawn it see-through before the fade starts (395).
                coverAlpha.snapTo(COVER_HELD)
                cover = bitmap
                graph.coverUp = true
                coverCut = true
                shown = wanted
                if (wanted == Screen.SignInMenu) graph.startMenuShown()
                // The new screen's heavy first frames pass unseen under the picture; then the picture fades, only as
                // fast as frames are drawn, so a late one never makes it leap (395).
                com.morivia.tv.design.settle(COVER_CALM_FRAMES)
                coverAlpha.steadyTo(0f, COVER_FADE_MS)
                cover = null
                graph.coverUp = false
                coverCut = false
            }
            // Loading, Who's watching and the profile editor stand on one stage, drawn once under the fade between
            // them: the light and its colour carry on from one to the next instead of going dark in between.
            val onStage = shown == Screen.Loading || shown == Screen.WhoIsWatching || shown is Screen.ProfileEditor
            // From the stage into Home, the stage's light stays lit under Home until Home's big picture is there,
            // so the TV never shows black just before Home. At most a moment, if no picture comes.
            val holdForHome = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
            // The screen the root fade last brought fully in.
            val fadedIn = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(shown) }
            // The screen the root fade last started to bring in.
            val fadingIn = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(shown) }
            val wasOnStage = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(onStage) }
            LaunchedEffect(shown) {
                val fromStage = wasOnStage.value
                wasOnStage.value = onStage
                if (shown != Screen.Main || !fromStage) return@LaunchedEffect
                holdForHome.value = true
                try {
                    kotlinx.coroutines.withTimeoutOrNull(HOME_PICTURE_WAIT_MS) {
                        androidx.compose.runtime.snapshotFlow { com.morivia.tv.design.SharedStage.homePicture }.first { it }
                    }
                    // However long Main takes to be built before its fade starts (a slow start of the app, 388): the
                    // light stays under the loading screen until then, so it never goes out with that page still up.
                    androidx.compose.runtime.snapshotFlow { fadingIn.value == Screen.Main || fadedIn.value == Screen.Main }.first { it }
                    // And until Main is fully in: Main hides the stage then, which goes at once instead of fading out
                    // half-way through Main's fade, so nothing dark shows through it.
                    kotlinx.coroutines.withTimeoutOrNull(MAIN_IN_WAIT_MS) {
                        androidx.compose.runtime.snapshotFlow { fadedIn.value }.first { it == Screen.Main }
                    }
                } finally {
                    holdForHome.value = false
                }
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
                // Into Main, the stage goes once Main is fully in and hides it (see [holdForHome]).
                if (graph.settings.reduceMotion || coverCut || (onStage && leftScreen.value == Screen.Main) ||
                    (shown == Screen.Main && fadedIn.value == Screen.Main)
                ) androidx.compose.animation.core.snap()
                else androidx.compose.animation.core.tween(STAGE_FADE_MS, delayMillis = if (onStage) 0 else STAGE_HOLD_MS),
                label = "stage",
            )
            Box(
                Modifier.fillMaxSize().drawWithContent {
                    rootPicture.record { this@drawWithContent.drawContent() }
                    drawLayer(rootPicture)
                },
            ) {
            androidx.compose.runtime.SideEffect { stageCovers.floatValue = stageAlpha }
            if (stageAlpha > 0f) {
                Box(
                    Modifier.fillMaxSize()
                        .graphicsLayer { alpha = stageAlpha; compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.ModulateAlpha }
                        .moriviaGlow(com.morivia.tv.design.SharedStage.theme ?: graph.profiles.lastTheme, warmAhead = true),
                )
            }
            ScreenCrossfade(
                shown,
                Modifier.fillMaxSize(),
                cut = { coverCut },
                // From the stage into Home, the stage page stays until Home's big picture is there, so Home never
                // shows without it and then has it pop in. At most a moment, if no picture comes. Only after a profile
                // was chosen on Who's watching: never at the start of the app, nor around signing in or out.
                ready = { from, to ->
                    // The next page is built and its heavy first frames passed under the empty line: the line sweeps
                    // again while it waits for its picture, then runs to its end into it (387).
                    if (from == Screen.Loading) com.morivia.tv.design.LoadingSweep.resume(androidx.compose.runtime.withFrameNanos { it })
                    val fromStage = from == Screen.Loading || from == Screen.WhoIsWatching || from is Screen.ProfileEditor
                    val chosen = com.morivia.tv.design.SharedStage.awaitHomePicture
                    if (to == Screen.Main) com.morivia.tv.design.SharedStage.awaitHomePicture = false
                    val hero = graph.settings.showHero && (graph.home as? HomeState.Ready)?.hero?.isNotEmpty() == true
                    // Past the loading screen's deadline (388) its picture is not waited for: Home opens and it comes in.
                    val pictureWait = if (from == Screen.Loading) minOf(HOME_PICTURE_READY_MS, com.morivia.tv.data.LoadingDeadline.waitLeftMs()) else HOME_PICTURE_READY_MS
                    if (chosen && !coverCut && to == Screen.Main && fromStage && hero && pictureWait > 0 && graph.mainTab == com.morivia.tv.main.MainTab.HOME.name) {
                        kotlinx.coroutines.withTimeoutOrNull(pictureWait) {
                            androidx.compose.runtime.snapshotFlow { com.morivia.tv.design.SharedStage.homePicture }.first { it }
                        }
                        // The picture is drawn (and sent to the graphics chip) unseen once or twice before the fade.
                        repeat(PICTURE_DRAWN_FRAMES) { androidx.compose.runtime.withFrameNanos { } }
                    }
                    // Out of the loading screen as soon as what comes next is ready: its sweep runs on to the end, sped up
                    // (383), and the fade starts while it runs, so the line reaches its end as the loading screen is gone
                    // and runs straight into the app (387).
                    if (from == Screen.Loading) com.morivia.tv.design.LoadingSweep.finish(leadMs = (LOADING_OUT_MS / 2).toLong())
                    // The profile editor is built a few sections a frame, unseen: it fades in only once it is whole.
                    if (to is Screen.ProfileEditor) {
                        com.morivia.tv.profiles.EditorBuild.awaitWhole()
                        // Opened from Who's watching's menu (390): the fade starts as the menu's card has gone.
                        com.morivia.tv.profiles.EditorBuild.awaitHold()
                    }
                },
                // Between the stage and Main, the next screen is built and drawn unseen until frames come on time
                // again, and the fade eases in and out. Never around the sign-in pages: their changes stay as they are.
                settleFirst = { from, to -> stageOrMain(from) && stageOrMain(to) },
                onShown = { fadedIn.value = it; com.morivia.tv.design.RootFade.finished(it) },
                onFadeStart = { fadingIn.value = it; com.morivia.tv.design.RootFade.started(it) },
                durationMs = { from, to ->
                    if ((from == Screen.Main) != (to == Screen.Main) && stageOrMain(from) && stageOrMain(to) && !graph.settings.reduceMotion) {
                        // Loading into Home fades in the splash time (380); the other changes keep theirs.
                        if (from == Screen.Loading) LOADING_OUT_MS else MAIN_STAGE_FADE_MS
                    } else {
                        SCREEN_FADE_MS
                    }
                },
            ) { screen ->
              CompositionLocalProvider(com.morivia.tv.design.LocalSharedStage provides screen.takeIf { it == Screen.Loading || it == Screen.WhoIsWatching || it is Screen.ProfileEditor }) {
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
                    modifier = Modifier.fillMaxSize().graphicsLayer {
                        alpha = coverAlpha.value
                        compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.ModulateAlpha
                    },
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

/**
 * A picture of [layer], all of it (395): now and then the graphics chip hands one over with its lower part still empty,
 * and the next screen then showed there at once. Such a picture is taken again, a few times at most.
 */
private suspend fun wholePicture(layer: androidx.compose.ui.graphics.layer.GraphicsLayer): androidx.compose.ui.graphics.ImageBitmap? {
    var picture: androidx.compose.ui.graphics.ImageBitmap? = null
    repeat(PICTURE_TRIES) {
        val taken = runCatching { layer.toImageBitmap() }.getOrNull() ?: return picture
        picture = taken
        if (kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { runCatching { isWhole(taken.asAndroidBitmap()) }.getOrDefault(true) }) return taken
    }
    return picture
}

/** False when the picture's last line is empty and its first is not. */
private fun isWhole(picture: android.graphics.Bitmap): Boolean {
    val readable = picture.copy(android.graphics.Bitmap.Config.ARGB_8888, false) ?: return true
    fun empty(line: Int) = (1..3).all { android.graphics.Color.alpha(readable.getPixel(readable.width * it / 4, line)) == 0 }
    return (!empty(readable.height - 1) || empty(0)).also { if (readable !== picture) readable.recycle() }
}

private const val PICTURE_TRIES = 3
private const val LOADING_MIN_MS = 1200L
/** The picture of the screen left fades away over the next one in this long. */
private const val COVER_FADE_MS = 460
private const val COVER_HELD = 254f / 255f
/** So many frames on time in a row under the picture before it fades. */
private const val COVER_CALM_FRAMES = 4
/** One screen changes into another in this long, unless named below. */
private const val SCREEN_FADE_MS = 420
/** The shared stage fades as fast as the old page fades out under [ScreenCrossfade] (half of its 420 ms). */
private const val STAGE_FADE_MS = 210
/** How long the stage's light holds when a page off the stage comes: the few unseen frames and the old page's fade. */
private const val STAGE_HOLD_MS = 280
/** The longest the stage waits under Home for Home's big picture. */
private const val HOME_PICTURE_WAIT_MS = 2500L
/** The longest the stage page stays over a Home built unseen, waiting for Home's big picture. */
private const val HOME_PICTURE_READY_MS = 1200L
/** The longest the stage stays lit under Main while Main fades in. */
private const val MAIN_IN_WAIT_MS = 2500L
/** Frames Home's big picture is drawn unseen before Home fades in. */
private const val PICTURE_DRAWN_FRAMES = 2
/** The eased fade between Main and the stage (Settings to a profile, a profile to Home). */
private const val MAIN_STAGE_FADE_MS = 460
/** The loading screen fades into Home in this long (380; was [MAIN_STAGE_FADE_MS]). */
private const val LOADING_OUT_MS = 400

/** The stage's screens and Main: the changes among them are the root fade's own, never the sign-in pages'. */
private fun stageOrMain(screen: Screen): Boolean =
    screen == Screen.Main || screen == Screen.Loading || screen == Screen.WhoIsWatching || screen is Screen.ProfileEditor
private const val BACK_HOLD_MS = 500L

private const val LARGE_TEXT_SCALE = 1.18f
/** The most of the TV's own text size that counts (395). */
private const val SYSTEM_TEXT_MOST = 1.15f
