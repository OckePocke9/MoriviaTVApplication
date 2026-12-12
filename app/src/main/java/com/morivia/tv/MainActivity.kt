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
    }

    private fun takeLink(intent: Intent) {
        intent.data?.takeIf { it.scheme == HomeScreenRow.SCHEME }?.let { AppGraph.pendingLink = it }
    }

    override fun onStop() {
        super.onStop()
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
        val handled = super.dispatchKeyEvent(event)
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

    private companion object {
        val DIRECTION_KEYS = setOf(
            android.view.KeyEvent.KEYCODE_DPAD_UP, android.view.KeyEvent.KEYCODE_DPAD_DOWN,
            android.view.KeyEvent.KEYCODE_DPAD_LEFT, android.view.KeyEvent.KEYCODE_DPAD_RIGHT,
        )
        const val FASTER_AFTER_REPEATS = 8
        const val FASTEST_AFTER_REPEATS = 24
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
            val shown = graph.screen.let { if (it.signIn) Screen.SignInMenu else it }
            PictureCrossfade(shown, Modifier.fillMaxSize(), durationMs = 420, prepare = true) { screen ->
                when (screen) {
                    Screen.Loading -> LoadingScreen(graph.profiles.lastTheme, lit = !graph.loadingChosenProfile)
                    Screen.SignInMenu, Screen.SignInQr, Screen.SignUpQr, is Screen.SignInEmail -> com.morivia.tv.start.SignInPages()
                    Screen.WhoIsWatching -> WhoIsWatchingScreen()
                    is Screen.ProfileEditor -> ProfileEditorScreen(screen.profileId, screen.fromSettings)
                    Screen.Main -> MainShell()
                }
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
private const val BACK_HOLD_MS = 500L

private const val LARGE_TEXT_SCALE = 1.18f
