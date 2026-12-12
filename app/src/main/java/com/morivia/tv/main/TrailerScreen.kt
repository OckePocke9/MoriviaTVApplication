package com.morivia.tv.main

import android.annotation.SuppressLint
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.morivia.tv.AppGraph
import com.morivia.tv.R
import com.morivia.tv.data.ProfileSettings
import com.morivia.tv.design.CapsuleButton
import com.morivia.tv.design.MoriviaColors
import com.morivia.tv.design.MoriviaSpinner
import com.morivia.tv.design.MoriviaText
import kotlinx.coroutines.delay
import java.util.Locale

/**
 * Morivia's trailer player. The video comes from YouTube's own embedded player (an official source);
 * the screen around it, the keys and the progress line are Morivia's. OK pauses, Left and Right move
 * ten seconds, Back closes. When YouTube refuses the video, the YouTube app is offered instead.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun TrailerScreen(id: String) {
    val context = LocalContext.current
    val focus = remember { FocusRequester() }
    var web by remember { mutableStateOf<WebView?>(null) }
    var state by remember { mutableIntStateOf(STATE_LOADING) }
    var position by remember { mutableFloatStateOf(0f) }
    var length by remember { mutableFloatStateOf(0f) }
    var failed by remember { mutableStateOf(false) }
    // The controls show for a moment after each key and while paused.
    var touched by remember { mutableIntStateOf(0) }
    var controls by remember { mutableStateOf(true) }
    LaunchedEffect(touched, state) {
        controls = true
        if (state == STATE_PLAYING) {
            delay(CONTROLS_MS)
            controls = false
        }
    }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    BackHandler { AppGraph.trailer = null }

    fun run(script: String) = web?.evaluateJavascript("if (window.player && player.$script) player.$script", null)

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .focusRequester(focus)
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown || failed) return@onPreviewKeyEvent false
                touched++
                when (event.key) {
                    Key.DirectionCenter, Key.Enter, Key.MediaPlayPause, Key.Spacebar ->
                        run(if (state == STATE_PLAYING) "pauseVideo()" else "playVideo()")
                    Key.MediaPlay -> run("playVideo()")
                    Key.MediaPause -> run("pauseVideo()")
                    Key.DirectionRight, Key.MediaFastForward -> run("seekTo(player.getCurrentTime() + $STEP_S, true)")
                    Key.DirectionLeft, Key.MediaRewind -> run("seekTo(Math.max(0, player.getCurrentTime() - $STEP_S), true)")
                    else -> return@onPreviewKeyEvent false
                }
                true
            }
            .focusable(),
    ) {
        if (!failed) {
            AndroidView(
                factory = { ctx ->
                    WebView(ctx).apply {
                        isFocusable = false
                        isFocusableInTouchMode = false
                        setBackgroundColor(android.graphics.Color.BLACK)
                        settings.javaScriptEnabled = true
                        settings.mediaPlaybackRequiresUserGesture = false
                        webChromeClient = WebChromeClient()
                        addJavascriptInterface(
                            Bridge(
                                onState = { s -> post { if (s == STATE_ENDED) AppGraph.trailer = null else state = s } },
                                onTime = { p, l -> post { position = p; length = l } },
                                onError = {
                                    post {
                                        // Another of the title's trailers may be allowed here; the error shows when none is.
                                        val next = AppGraph.trailerOthers.firstOrNull()
                                        if (next != null) {
                                            AppGraph.trailerOthers = AppGraph.trailerOthers.drop(1)
                                            AppGraph.trailer = next
                                        } else {
                                            failed = true
                                        }
                                    }
                                },
                            ),
                            "Morivia",
                        )
                        // A real address as the page's origin: YouTube refuses embeds that have none.
                        loadDataWithBaseURL(ORIGIN, page(id, captions()), "text/html", "utf-8", null)
                        web = this
                    }
                },
                onRelease = { it.destroy() },
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (state == STATE_LOADING && !failed) MoriviaSpinner(Modifier.align(Alignment.Center), size = 40.dp)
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
        AnimatedVisibility(controls && !failed && state != STATE_LOADING, Modifier.align(Alignment.BottomCenter), enter = fadeIn(), exit = fadeOut()) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.8f))))
                    .padding(start = 64.dp, end = 64.dp, top = 60.dp, bottom = 40.dp),
            ) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    BasicText(stringResource(R.string.detail_trailer), style = MoriviaText.Title.copy(color = Color.White))
                    BasicText("${clock(position)} / ${clock(length)}", style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary))
                }
                Spacer(Modifier.height(14.dp))
                WatchBar(if (length > 0f) (position / length).coerceIn(0f, 1f) else 0f)
            }
        }
    }
}

/** Calls from the page; they come on a background thread. */
private class Bridge(
    val onState: (Int) -> Unit,
    val onTime: (Float, Float) -> Unit,
    val onError: () -> Unit,
) {
    @JavascriptInterface fun state(value: Int) = onState(value)
    @JavascriptInterface fun time(position: Float, length: Float) = onTime(position, length)
    @JavascriptInterface fun failed(code: Int) {
        android.util.Log.w("MoriviaTrailer", "YouTube refused the trailer: error $code")
        onError()
    }
}

/** The language for captions, from the profile's subtitle setting; null leaves them off. */
private fun captions(): String? = when (val wanted = AppGraph.settings.subtitleLanguage) {
    ProfileSettings.LANGUAGE_OFF, ProfileSettings.LANGUAGE_AUTO -> null
    else -> wantedLanguage(wanted)?.take(2) ?: Locale.getDefault().language
}

private fun clock(seconds: Float): String {
    val s = seconds.toInt().coerceAtLeast(0)
    return String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60)
}

private fun page(id: String, captions: String?, muted: Boolean = false): String {
    val video = id.filter { it.isLetterOrDigit() || it == '-' || it == '_' }
    val cc = if (captions != null) "cc_load_policy: 1, cc_lang_pref: '$captions', hl: '$captions'," else ""
    return """
<!DOCTYPE html><html><head><meta name="viewport" content="width=device-width, initial-scale=1">
<style>html, body, #p { margin: 0; width: 100%; height: 100%; background: #000; overflow: hidden; }</style></head>
<body><div id="p"></div>
<script src="https://www.youtube.com/iframe_api"></script>
<script>
var player;
function onYouTubeIframeAPIReady() {
  player = new YT.Player('p', {
    width: '100%', height: '100%', videoId: '$video', host: 'https://www.youtube-nocookie.com',
    playerVars: { autoplay: 1, controls: 0, rel: 0, playsinline: 1, iv_load_policy: 3, fs: 0, disablekb: 1, origin: '$ORIGIN', $cc },
    events: {
      onReady: function (e) { ${if (muted) "e.target.mute(); " else ""}e.target.playVideo(); },
      onStateChange: function (e) { Morivia.state(e.data); if (e.data === 0) Morivia.state(-2); },
      onError: function (e) { Morivia.failed(e.data); }
    }
  });
  setInterval(function () {
    if (player && player.getCurrentTime) Morivia.time(player.getCurrentTime() || 0, player.getDuration() || 0);
  }, 500);
}
</script></body></html>
""".trimIndent()
}

private const val ORIGIN = "https://morivia.app"
private const val STATE_LOADING = -1
private const val STATE_PLAYING = 1
private const val STATE_ENDED = -2
private const val STEP_S = 10
private const val CONTROLS_MS = 3_000L

/**
 * A trailer playing silently behind the Home hero. It fades in once it plays, under the same fade into the page
 * colour as the picture, and reports when it ends ([onEnd] with true) or cannot play (false).
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun BackgroundTrailer(id: String, page: Color, rtl: Boolean, onEnd: (ended: Boolean) -> Unit) {
    var playing by remember { mutableStateOf(false) }
    val shown by androidx.compose.animation.core.animateFloatAsState(if (playing) 1f else 0f, androidx.compose.animation.core.tween(900), label = "trailer fade")
    Box(Modifier.fillMaxSize().graphicsLayer { alpha = shown }) {
        AndroidView(
            factory = { ctx ->
                WebView(ctx).apply {
                    isFocusable = false
                    isFocusableInTouchMode = false
                    setBackgroundColor(android.graphics.Color.BLACK)
                    settings.javaScriptEnabled = true
                    settings.mediaPlaybackRequiresUserGesture = false
                    webChromeClient = WebChromeClient()
                    addJavascriptInterface(
                        Bridge(
                            onState = { s ->
                                post {
                                    when (s) {
                                        STATE_PLAYING -> playing = true
                                        STATE_ENDED -> { playing = false; onEnd(true) }
                                    }
                                }
                            },
                            onTime = { _, _ -> },
                            onError = { post { playing = false; onEnd(false) } },
                        ),
                        "Morivia",
                    )
                    loadDataWithBaseURL(ORIGIN, page(id, null, muted = true), "text/html", "utf-8", null)
                }
            },
            onRelease = { it.destroy() },
            modifier = Modifier.fillMaxSize(),
        )
        // The same fade into the page as the hero picture: from the text side and from below.
        val edge = if (rtl) Brush.horizontalGradient(0.35f to Color.Transparent, 0.75f to page)
        else Brush.horizontalGradient(0.25f to page, 0.65f to Color.Transparent)
        Box(Modifier.fillMaxSize().background(edge))
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.55f to Color.Transparent, 1f to page)))
    }
}
