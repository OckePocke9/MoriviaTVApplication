package com.morivia.tv.main

import com.morivia.tv.design.focusMotion
import com.morivia.tv.design.focusZoom
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.draw.drawBehind
import androidx.core.content.ContextCompat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.focus.focusProperties
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import com.morivia.tv.design.CapsuleButton
import kotlinx.coroutines.launch
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.onPreInterceptKeyBeforeSoftKeyboard
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.morivia.tv.AppGraph
import com.morivia.tv.R
import com.morivia.tv.data.Diag
import com.morivia.tv.data.MetaPreview
import com.morivia.tv.data.SearchResult
import com.morivia.tv.data.SearchGroup
import com.morivia.tv.design.IconCapsule
import com.morivia.tv.design.LocalMoriviaSurfaces
import com.morivia.tv.design.MoriviaColors
import com.morivia.tv.design.MoriviaIcons
import com.morivia.tv.design.MoriviaSpinner
import com.morivia.tv.design.MoriviaText

private const val FIELD_KEY = "field"

/** Focus goes to the first result once a search started from a recent search has answered. */
private const val RESULTS_KEY = "\u0000results"

/** How long the app waits for its own listening to start before the system's voice screen takes over. */
private const val VOICE_READY_MS = 2500L

/** The Search tab: a search field with voice search, then the best match and one row per type. */
@Composable
fun SearchScreen() {
    val model = AppGraph.search
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current

    // Coming back to the tab puts focus where it was; the first visit starts in the field.
    var focusKey by rememberSaveable { mutableStateOf(FIELD_KEY) }
    var restoreKey by remember { mutableStateOf(focusKey) }
    // Back from a title puts focus back on the result it was opened from.
    val returns = com.morivia.tv.design.LocalReturns.current
    LaunchedEffect(returns) { if (returns > 0 && focusKey != FIELD_KEY) restoreKey = focusKey }
    val fieldRequester = remember { FocusRequester() }
    // The keyboard opens by itself each time Search opens on its field, but only once the page has faded in, so the
    // page and the keyboard never come in at the same moment. Until then focusing the field does not open it.
    var opened by remember { mutableStateOf(false) }
    var fieldFocused by remember { mutableStateOf(false) }
    // The field takes typing (and so connects to the keyboard) only once the side menu has closed after focus came
    // to it, so that connecting costs the closing menu no frame.
    var typing by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        val onField = restoreKey == FIELD_KEY && runCatching { fieldRequester.requestFocus() }.isSuccess
        // The page is first built unseen under the picture of the page left; the keyboard waits until that change is
        // over and the page has faded in.
        while (com.morivia.tv.design.ScreenLeave.running || com.morivia.tv.design.ScreenLeave.warming || com.morivia.tv.design.ScreenLeave.crossing) {
            androidx.compose.runtime.withFrameNanos { }
        }
        kotlinx.coroutines.delay(com.morivia.tv.design.PAGE_FADE_MS.toLong() + KEYBOARD_AFTER_PAGE_MS)
        opened = true
        if (onField && !com.morivia.tv.main.ShowcaseClock.showing) keyboard?.show()
    }
    // The Showcase never has the keyboard over it: it is put away the moment the Showcase starts.
    LaunchedEffect(Unit) {
        androidx.compose.runtime.snapshotFlow { com.morivia.tv.main.ShowcaseClock.showing }.collect { if (it) keyboard?.hide() }
    }

    val prompt = stringResource(R.string.search_voice_prompt)
    val voiceIntent = remember {
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PROMPT, prompt)
    }
    // The system's voice screen: used when the app may not listen itself.
    val voice = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { answer ->
        val said = answer.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        if (!said.isNullOrBlank()) {
            model.type(said)
            model.submit()
        } else if (answer.resultCode == android.app.Activity.RESULT_OK) AppGraph.showNotice(R.string.search_no_speech)
    }
    // The app listens itself, so the words show in the field and search while the viewer is still talking.
    var listening by remember { mutableStateOf(false) }
    val recognizer = remember {
        if (SpeechRecognizer.isRecognitionAvailable(context)) runCatching { SpeechRecognizer.createSpeechRecognizer(context) }.getOrNull() else null
    }
    DisposableEffect(recognizer) { onDispose { recognizer?.destroy() } }
    val canTalk = remember { recognizer != null || voiceIntent.resolveActivity(context.packageManager) != null }
    fun systemVoice() {
        Diag.log { "voice: system voice screen" }
        runCatching { voice.launch(voiceIntent) }.onFailure { Diag.log { "voice: no system voice screen" } }
    }
    // While the app listens itself: whether the recognizer got ready, and whether any words came.
    var ready by remember { mutableStateOf(false) }
    var heard by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    fun listen() {
        val r = recognizer ?: return systemVoice()
        ready = false
        heard = false
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) { listening = true; ready = true; Diag.log { "voice: ready" } }
            override fun onBeginningOfSpeech() { Diag.log { "voice: speech begins" } }
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() { Diag.log { "voice: speech ends" } }
            override fun onEvent(eventType: Int, params: Bundle?) {}
            override fun onPartialResults(partial: Bundle?) {
                partial?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                    ?.takeIf { it.isNotBlank() }?.let { heard = true; model.hear(it) }
            }
            override fun onResults(results: Bundle?) {
                listening = false
                val said = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                Diag.log { "voice: result '${said.orEmpty()}'" }
                if (!said.isNullOrBlank()) {
                    model.type(said)
                    model.submit()
                } else if (!heard) AppGraph.showNotice(R.string.search_no_speech)
            }
            override fun onError(error: Int) {
                listening = false
                Diag.log { "voice: error $error, heard=$heard" }
                // The microphone worked but nothing was said.
                if (!heard && (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT)) {
                    AppGraph.showNotice(R.string.search_no_speech)
                    return
                }
                // Whatever went wrong before a word was heard (no microphone the app may use, as with a remote's
                // microphone on some TVs, no network, a busy recognizer), the system's own voice screen still
                // works: it fills the field and searches the same way.
                if (!heard) systemVoice()
            }
        })
        listening = true
        attempt++
        keyboard?.hide()
        runCatching {
            r.startListening(
                Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName),
            )
        }.onFailure {
            listening = false
            Diag.log { "voice: could not start, ${it.javaClass.simpleName}" }
            systemVoice()
        }
    }
    // A recognizer that never gets ready (it cannot reach the microphone) gives way to the system's voice screen.
    LaunchedEffect(attempt) {
        if (attempt == 0) return@LaunchedEffect
        kotlinx.coroutines.delay(VOICE_READY_MS)
        if (listening && !ready) {
            Diag.log { "voice: not ready after $VOICE_READY_MS ms" }
            recognizer?.cancel()
            listening = false
            systemVoice()
        }
    }
    val askMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) listen() else systemVoice()
    }
    // The app's own microphone button: starting to listen again clears the field first, so what is said stands alone.
    fun clearForVoice() { if (model.query.isNotEmpty()) model.type("") }
    fun talk() {
        if (!listening) clearForVoice()
        when {
            listening -> { recognizer?.stopListening(); listening = false }
            recognizer == null -> systemVoice()
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED -> listen()
            else -> askMic.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    // Saying something through the keyboard's microphone while text stands in the field: the old text is hidden at
    // once and the search is for the words said alone. The keyboard keeps its own text while it listens (changing it
    // under the keyboard could stop the listening); once the words have stopped coming, the old text is taken out.
    var spokenBase by remember { mutableStateOf<String?>(null) }
    var fieldText by remember { mutableStateOf("") }
    var spokenEdit by remember { mutableIntStateOf(0) }
    fun fieldChange(now: String) {
        val base = spokenBase
        if (base != null) {
            val said = com.morivia.tv.data.saidOver(base, now)
            if (said != null) {
                fieldText = now
                model.hear(said)
                spokenEdit++
                return
            }
            spokenBase = null
        } else {
            val said = com.morivia.tv.data.spokenAfter(model.query, now)
            if (now.length > model.query.length + 1) {
                // Which way text arrives on a device (never the text itself), to learn how its keyboard talks.
                android.util.Log.i(VOICE_TAG, "field: +${now.length - model.query.length} at end=${now.startsWith(model.query)} space=${now.getOrNull(model.query.length)?.isWhitespace() == true}")
            }
            if (said != null) {
                android.util.Log.i(VOICE_TAG, "voice: words came after the old text")
                spokenBase = model.query
                fieldText = now
                model.hear(said)
                spokenEdit++
                return
            }
        }
        model.type(now)
    }
    // The moment the keyboard's microphone starts (the remote's key, or a recording starting while the field is
    // typed in): the old text and its results go at once, and what is said then stands alone in the field.
    fun voiceStarts(signal: String) {
        android.util.Log.i(VOICE_TAG, "voice start: $signal")
        if (spokenBase != null || model.query.isEmpty() || listening) return
        spokenBase = model.query
        fieldText = model.query
        model.hear("")
    }
    val audio = remember { context.getSystemService(android.content.Context.AUDIO_SERVICE) as? android.media.AudioManager }
    DisposableEffect(audio) {
        val callback = object : android.media.AudioManager.AudioRecordingCallback() {
            override fun onRecordingConfigChanged(configs: MutableList<android.media.AudioRecordingConfiguration>?) {
                if (fieldFocused) android.util.Log.i(VOICE_TAG, "recording configs=${configs?.size ?: 0}")
                if (!configs.isNullOrEmpty() && fieldFocused && typing) voiceStarts("recording")
            }
        }
        runCatching { audio?.registerAudioRecordingCallback(callback, null) }
        onDispose { runCatching { audio?.unregisterAudioRecordingCallback(callback) } }
    }
    LaunchedEffect(spokenEdit) {
        if (spokenBase == null) return@LaunchedEffect
        kotlinx.coroutines.delay(SPOKEN_SETTLE_MS)
        spokenBase = null
    }

    val recentX = remember { HashMap<String, FocusRequester>() }
    val result = model.result
    val recent = remember(model.historyVersion, AppGraph.profiles.activeId) { model.recent() }
    // Down from the field goes to the first recent search, not to whichever chip sits under its middle.
    val firstRecent = remember { FocusRequester() }
    val scope = rememberCoroutineScope()
    // "Show all" on the Movies or Series row: every result of that kind, as a grid. Back returns to the rows.
    var showAll by rememberSaveable { mutableStateOf<String?>(null) }
    // The page and its rows keep their place while Show all is open, so Back lands on the Show all card it left.
    // As on Movies: the rows half a screen ahead and behind are kept built, so a step up or down never waits for a
    // row to be laid out.
    @OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
    val listState = rememberLazyListState(cacheWindow = androidx.compose.foundation.lazy.layout.LazyLayoutCacheWindow(aheadFraction = 0.5f, behindFraction = 0.5f))
    val rowStates = remember { HashMap<String, androidx.compose.foundation.lazy.LazyListState>() }
    val allOf = (result as? SearchResult.Done)?.groups?.firstOrNull { it.type == showAll }
    if (allOf != null) {
        androidx.activity.compose.BackHandler {
            com.morivia.tv.design.ScreenLeave.run(cross = true) {
                restoreKey = "all|${allOf.type}"
                showAll = null
            }
        }
        SearchAllGrid(allOf)
        return
    }
    // Rows sit on the page as the catalog rows of Movies and Series do: the focused row comes to the same height, a
    // held key moves at the same even pace, and each row glides back to its start when left.
    val rowSpec = LocalBringIntoViewSpec.current
    val pageSpec = remember(listState) { SearchScrollSpec(listState, HomeScrollSpec(listState) { false }) }
    val lastStep = remember { longArrayOf(0L, 0L) }
    @Composable
    fun androidx.compose.foundation.lazy.LazyItemScope.ResultRow(rowKey: String, heading: String, items: List<MetaPreview>, seeAll: Boolean, firstKey: String?, wide: Boolean = false) {
        Column(Modifier.animateItem(fadeInSpec = SEARCH_IN, placementSpec = com.morivia.tv.design.railMotion(), fadeOutSpec = SEARCH_OUT)) {
            SectionTitle(heading)
            @OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
            val rowState = rowStates.getOrPut(rowKey) {
                androidx.compose.foundation.lazy.LazyListState(cacheWindow = androidx.compose.foundation.lazy.layout.LazyLayoutCacheWindow(aheadFraction = 1f, behindFraction = 0.5f))
            }
            val first = remember { FocusRequester() }
            val rowScope = androidx.compose.runtime.rememberCoroutineScope()
            // Back from Show all: the row is brought to its end so the Show all card is there to take the focus.
            val allKey = "all|$rowKey"
            if (seeAll && restoreKey == allKey) LaunchedEffect(Unit) {
                val last = rowState.layoutInfo.totalItemsCount - 1
                if (last >= 0 && rowState.layoutInfo.visibleItemsInfo.none { it.index == last }) rowState.scrollToItem(last)
            }
            // The wide cards of Top results: the card in focus sits at the row's left edge, where the first card starts,
            // so the cards passed go out of sight at the edge whole and none is left half under the side menu.
            // A card in focus grows by an eighth from its middle, so a wide card grows further out to the left than a
            // poster does and its left side would be cut at the row's edge. The wide row starts that much further in,
            // so the card in focus, grown, begins exactly on the line of the heading above it.
            val grown = (com.morivia.tv.design.focusZoom(true, FOCUS_GROWTH) - 1f) / 2f
            val wideStart = 48.dp + RowCardHeight * (16f / 9f) * grown
            val edge = with(androidx.compose.ui.platform.LocalDensity.current) { wideStart.toPx() }
            val wideSpec = remember(edge) { EdgeScrollSpec(edge) }
            // Where the card in focus begins, grown: the wide row draws nothing left of it, so a sliver of the card
            // before never shows beside it, and the card in focus keeps its whole frame.
            val wideClip = with(androidx.compose.ui.platform.LocalDensity.current) {
                (wideStart - RowCardHeight * (16f / 9f) * grown).toPx() - 1f
            }
            // Room after the last wide card, so it too can come to the left edge and no card is ever left half seen there.
            var rowWidth by remember { androidx.compose.runtime.mutableIntStateOf(0) }
            val density = androidx.compose.ui.platform.LocalDensity.current
            val endRoom = if (!wide || rowWidth == 0) 48.dp else with(density) {
                (rowWidth.toDp() - RowCardHeight * (16f / 9f) - wideStart).coerceAtLeast(48.dp)
            }
            CompositionLocalProvider(LocalBringIntoViewSpec provides if (wide) wideSpec else rowSpec) {
                LazyRow(
                    state = rowState,
                    modifier = Modifier
                        .then(
                            if (wide) {
                                Modifier
                                    .onSizeChanged { rowWidth = it.width }
                                    .drawWithContent {
                                        clipRect(left = wideClip, top = -size.height, right = size.width * 2f, bottom = size.height * 2f) {
                                            this@drawWithContent.drawContent()
                                        }
                                    }
                            } else Modifier,
                        )
                        .firstOnEnter(rowState, first, rowScope, items.firstOrNull()?.id),
                    contentPadding = PaddingValues(start = if (wide) wideStart else 48.dp, end = endRoom, top = 8.dp, bottom = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    itemsIndexed(items, key = { _, it -> "${it.type}/${it.id}" }) { index, item ->
                        val key = "$rowKey|${item.type}/${item.id}"
                        val requester = if (index == 0) first else remember { FocusRequester() }
                        if (key == restoreKey || (key == firstKey && restoreKey == RESULTS_KEY)) LaunchedEffect(Unit) { runCatching { requester.requestFocus() } }
                        Captioned(item, Modifier.animateItem(fadeInSpec = SEARCH_IN, placementSpec = com.morivia.tv.design.railMotion(), fadeOutSpec = SEARCH_OUT)) {
                            PosterCard(
                                item,
                                modifier = Modifier.focusRequester(requester),
                                height = RowCardHeight,
                                landscape = wide,
                                onFocused = { focusKey = key; restoreKey = FOCUS_RESTORED },
                            )
                        }
                    }
                    if (seeAll) {
                        item("all") {
                            val requester = remember { FocusRequester() }
                            if (allKey == restoreKey) LaunchedEffect(Unit) { runCatching { requester.requestFocus() } }
                            SeeAllCard(
                                modifier = Modifier.focusRequester(requester),
                                onFocused = { focusKey = allKey; restoreKey = FOCUS_RESTORED },
                                onClick = { com.morivia.tv.design.ScreenLeave.run(cross = true) { showAll = rowKey } },
                            )
                        }
                    }
                }
            }
        }
    }
    CompositionLocalProvider(LocalBringIntoViewSpec provides pageSpec) {
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize()
            // Back from the side menu to the field: the field takes the focus again by name (it waits to take typing
            // while the menu closes, and so is not the same to the menu's own memory of where focus was).
            .focusProperties {
                onEnter = {
                    if (requestedFocusDirection == FocusDirection.Right && focusKey == FIELD_KEY &&
                        runCatching { fieldRequester.requestFocus() }.getOrDefault(false)
                    ) cancelFocusChange()
                }
            }
            .focusGroup()
            .onPreviewKeyEvent { e ->
            val k = e.nativeKeyEvent
            if (k.action != android.view.KeyEvent.ACTION_DOWN || k.repeatCount == 0) return@onPreviewKeyEvent false
            val (slot, gap) = when (k.keyCode) {
                android.view.KeyEvent.KEYCODE_DPAD_UP, android.view.KeyEvent.KEYCODE_DPAD_DOWN -> 0 to ROW_STEP_MS
                android.view.KeyEvent.KEYCODE_DPAD_LEFT, android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> 1 to CARD_STEP_MS
                else -> return@onPreviewKeyEvent false
            }
            if (k.eventTime - lastStep[slot] < gap) true else { lastStep[slot] = k.eventTime; false }
        },
        contentPadding = PaddingValues(
            top = 36.dp,
            bottom = with(androidx.compose.ui.platform.LocalDensity.current) { (androidx.compose.ui.platform.LocalWindowInfo.current.containerSize.height * SEARCH_ROOM).toDp() },
        ),
        verticalArrangement = Arrangement.spacedBy(26.dp),
    ) {
        item("header") {
            Column(Modifier.padding(horizontal = 48.dp)) {
                BasicText(stringResource(R.string.tab_search), style = MoriviaText.Display.copy(color = Color.White))
                Spacer(Modifier.height(18.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    // Down from the microphone or the clear button goes where Down from the field goes.
                    fun headerDown(e: androidx.compose.ui.input.key.KeyEvent): Boolean {
                        if (e.key != Key.DirectionDown) return false
                        if (e.type == KeyEventType.KeyDown) {
                            val toRecent = result == SearchResult.Idle && recent.isNotEmpty()
                            if (!toRecent || runCatching { firstRecent.requestFocus() }.isFailure) focusManager.moveFocus(FocusDirection.Down)
                        }
                        return true
                    }
                    if (canTalk) {
                        // Up from the results comes to the field, as it did with the microphone at the right; only Left
                        // from the field (or Right from the side menu side) brings focus to the microphone.
                        Box(
                            Modifier
                                .focusProperties {
                                    onEnter = {
                                        if (requestedFocusDirection == FocusDirection.Up &&
                                            runCatching { fieldRequester.requestFocus() }.getOrDefault(false)
                                        ) cancelFocusChange()
                                    }
                                }
                                .focusGroup(),
                        ) {
                        IconCapsule(
                            MoriviaIcons.Mic,
                            contentDescription = stringResource(R.string.search_voice),
                            onClick = ::talk,
                            size = 56.dp,
                            // Only white in focus, as the X beside the field; no ring in any state.
                            modifier = Modifier.onPreviewKeyEvent(::headerDown),
                        )
                        }
                        Spacer(Modifier.width(14.dp))
                    }
                    SearchField(
                        ready = opened && typing,
                        value = if (spokenBase != null) fieldText else model.query,
                        hidden = spokenBase?.length ?: 0,
                        loading = model.loading,
                        hint = if (listening) prompt else null,
                        onValueChange = ::fieldChange,
                        onVoiceKey = ::voiceStarts,
                        onSearch = {
                            keyboard?.hide()
                            model.submit()
                        },
                        onMove = { direction ->
                            keyboard?.hide()
                            val toRecent = direction == FocusDirection.Down && result == SearchResult.Idle && recent.isNotEmpty()
                            if (!toRecent || runCatching { firstRecent.requestFocus() }.isFailure) focusManager.moveFocus(direction)
                        },
                        modifier = Modifier
                            .weight(1f)
                            .focusRequester(fieldRequester)
                            .onFocusChanged {
                                fieldFocused = it.isFocused
                                if (!it.isFocused) typing = false
                                // Leaving the field ends the keyboard's listening: what was said is what stays.
                                if (!it.isFocused) spokenBase = null
                                if (it.isFocused) {
                                    focusKey = FIELD_KEY; restoreKey = FOCUS_RESTORED
                                    // Coming back to the field opens the keyboard, as it always has, once the side menu
                                    // has closed, so the menu and the keyboard never move at the same moment.
                                    scope.launch {
                                        if (opened) kotlinx.coroutines.delay(com.morivia.tv.design.RAIL_MS.toLong())
                                        if (!fieldFocused) return@launch
                                        typing = true
                                        if (opened && !com.morivia.tv.main.ShowcaseClock.showing) keyboard?.show()
                                    }
                                }
                            },
                    )
                    // Clears the field: its place is always kept, so the field never changes width; it fades in with text.
                    Spacer(Modifier.width(14.dp))
                    val hasText = model.query.isNotEmpty()
                    val clearShown by animateFloatAsState(if (hasText) 1f else 0f, androidx.compose.animation.core.tween(SPINNER_FADE_MS), label = "searchClear")
                    IconCapsule(
                        MoriviaIcons.Close,
                        contentDescription = stringResource(R.string.search_recent_clear),
                        onClick = {
                            spokenBase = null
                            model.type("")
                            runCatching { fieldRequester.requestFocus() }
                            if (fieldFocused) keyboard?.show()
                        },
                        size = 56.dp,
                        modifier = Modifier
                            .graphicsLayer { alpha = clearShown }
                            .focusProperties { canFocus = hasText }
                            .onPreviewKeyEvent(::headerDown),
                    )
                }
            }
        }
        when (result) {
            SearchResult.Idle -> {
                if (recent.isEmpty()) {
                    item("idle") { SearchNote(stringResource(R.string.search_intro)) }
                } else {
                    // Recent searches, newest first: a heading with Clear search history at its right, then one line per
                    // search with its own X. Removing one fades it out and the lines below glide up.
                    item("recent") {
                        Row(
                            Modifier
                                .animateItem(fadeInSpec = SEARCH_IN, placementSpec = com.morivia.tv.design.railMotion(), fadeOutSpec = SEARCH_OUT)
                                // The lines below start closer: from Clear search history down to the first X is the
                                // same room as from the field down to Clear search history, and as between the lines.
                                .layout { measurable, constraints ->
                                    val placeable = measurable.measure(constraints)
                                    val height = (placeable.height - RECENT_RAISE.roundToPx()).coerceAtLeast(0)
                                    layout(placeable.width, height) { placeable.place(0, 0) }
                                }
                                .fillMaxWidth()
                                .padding(end = 48.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(Modifier.weight(1f)) { SectionTitle(stringResource(R.string.search_recent)) }
                            CapsuleButton(
                                stringResource(R.string.settings_search_history_clear),
                                onClick = {
                                    runCatching { fieldRequester.requestFocus() }
                                    model.clearRecent()
                                },
                                modifier = Modifier
                                    .padding(bottom = 10.dp)
                                    .focusProperties { up = fieldRequester }
                                    .onFocusChanged { if (it.isFocused) { focusKey = "recent|clear"; restoreKey = FOCUS_RESTORED } },
                            )
                        }
                    }
                    itemsIndexed(recent, key = { _, q -> "recent|$q" }) { index, q ->
                        val key = "recent|$q"
                        val own = remember { FocusRequester() }
                        val requester = if (index == 0) firstRecent else own
                        val forget = remember(q) { recentX.getOrPut(q) { FocusRequester() } }
                        if (key == restoreKey) LaunchedEffect(Unit) { runCatching { requester.requestFocus() } }
                        Row(
                            Modifier
                                .animateItem(fadeInSpec = SEARCH_IN, placementSpec = com.morivia.tv.design.railMotion(), fadeOutSpec = SEARCH_OUT)
                                .fillMaxWidth()
                                .padding(horizontal = 48.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CapsuleButton(
                                q,
                                onClick = {
                                    // The line goes away with the results, so focus waits for the first result.
                                    restoreKey = RESULTS_KEY
                                    model.searchAgain(q)
                                },
                                modifier = Modifier
                                    .focusRequester(requester)
                                    .then(if (index == 0) Modifier.focusProperties { up = fieldRequester } else Modifier)
                                    .onFocusChanged { if (it.isFocused) { focusKey = key; restoreKey = FOCUS_RESTORED } },
                            )
                            Spacer(Modifier.weight(1f))
                            PlainX(
                                contentDescription = stringResource(R.string.search_recent_clear),
                                onClick = {
                                    // Focus moves first, to the next line's X (the one before if this was the last, the
                                    // field if none is left), so it never falls away while the line fades out.
                                    val next = recent.getOrNull(index + 1) ?: recent.getOrNull(index - 1)
                                    val to = next?.let { recentX[it] } ?: fieldRequester
                                    runCatching { to.requestFocus() }
                                    model.forgetRecent(q)
                                },
                                size = 52.dp,
                                modifier = Modifier.focusRequester(forget),
                            )
                        }
                    }
                }
            }
            SearchResult.NoSources -> item("none") {
                if (restoreKey == RESULTS_KEY) LaunchedEffect(Unit) { runCatching { fieldRequester.requestFocus() } }
                SearchNote(stringResource(R.string.search_no_sources))
            }
            is SearchResult.Done -> {
                if (result.groups.isEmpty() && result.top.isEmpty()) item("empty") {
                    if (restoreKey == RESULTS_KEY) LaunchedEffect(Unit) { runCatching { fieldRequester.requestFocus() } }
                    SearchNote(stringResource(R.string.search_none, result.query))
                }
                // Top results: the best known movies and series of the name, up to five, with no Show all.
                val topFirst = result.top.firstOrNull()?.let { "top|${it.type}/${it.id}" }
                if (result.top.isNotEmpty()) item("top") {
                    ResultRow("top", stringResource(R.string.search_top), result.top, seeAll = false, firstKey = topFirst, wide = true)
                }
                val firstKey = topFirst ?: result.groups.firstOrNull()?.let { g -> g.items.firstOrNull()?.let { "${g.type}|${it.type}/${it.id}" } }
                // Then Movies and Series, thirty each and Show all, and People.
                result.groups.forEach { group ->
                    item("group/${group.type}") {
                        ResultRow(
                            group.type,
                            typeLabel(group.type),
                            group.items.take(SEARCH_ROW_MAX),
                            seeAll = group.items.size > SEARCH_ROW_MAX || group.type == "movie" || group.type == "series",
                            firstKey = firstKey,
                        )
                    }
                }
            }
        }
    }
    }
}

/** How far the recent searches sit up under their heading, so the room above the first X matches the rest. */
private val RECENT_RAISE = 29.dp

@Composable
private fun SectionTitle(text: String) {
    BasicText(text, modifier = Modifier.padding(start = 48.dp, bottom = 10.dp), style = MoriviaText.RowTitle.copy(color = Color.White))
}

@Composable
private fun SearchNote(text: String) {
    BasicText(text, modifier = Modifier.padding(horizontal = 48.dp), style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary))
}

/**
 * A glass capsule with a magnifier. It turns white in focus.
 * On a remote the arrows move between the field, the voice button and the results instead of the cursor.
 */
@Composable
private fun SearchField(
    value: String,
    /** How many letters at the start of [value] are not shown (old text that words said through the keyboard replace). */
    hidden: Int = 0,
    loading: Boolean,
    /** Shown in an empty field in place of the usual hint, such as while the app listens. */
    hint: String?,
    onValueChange: (String) -> Unit,
    /** The remote's microphone or search key seen before the keyboard takes it, or the keyboard starting to listen. */
    onVoiceKey: (String) -> Unit = {},
    onSearch: () -> Unit,
    onMove: (FocusDirection) -> Unit,
    /** Until the page has come in, the field takes no typing, so the system keyboard cannot open over the page left. */
    ready: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val keyboard = LocalSoftwareKeyboardController.current
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val ink = if (focused) MoriviaColors.InkDark else Color.White
    val signs = remember { ImeSigns() }
    signs.hasText = value.isNotEmpty()
    SideEffect {
        if (value != signs.fromIme) {
            signs.fromIme = value
            signs.appEditAt = android.os.SystemClock.uptimeMillis()
        }
    }
    signs.view = androidx.compose.ui.platform.LocalView.current
    androidx.compose.ui.platform.InterceptPlatformTextInput(
        interceptor = { request, next ->
            next.startInputMethod(object : androidx.compose.ui.platform.PlatformTextInputMethodRequest {
                override fun createInputConnection(outAttributes: android.view.inputmethod.EditorInfo): android.view.inputmethod.InputConnection {
                    signs.openAt = android.os.SystemClock.uptimeMillis()
                    signs.composing = false
                    android.util.Log.i(VOICE_TAG, "ic: open")
                    return TracedConnection(request.createInputConnection(outAttributes), signs, onVoiceKey)
                }
            })
        },
    ) {
    BasicTextField(
        value = value,
        onValueChange = { signs.fromIme = it; onValueChange(it) },
        visualTransformation = if (hidden > 0) HideStart(hidden) else androidx.compose.ui.text.input.VisualTransformation.None,
        singleLine = true,
        readOnly = !ready,
        interactionSource = interaction,
        textStyle = MoriviaText.Body.copy(color = ink),
        cursorBrush = SolidColor(ink),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search, autoCorrectEnabled = false, showKeyboardOnFocus = false),
        keyboardActions = KeyboardActions(onSearch = { onSearch() }),
        modifier = modifier
            .height(56.dp)
            .onPreInterceptKeyBeforeSoftKeyboard { e ->
                signs.keyAt = android.os.SystemClock.uptimeMillis()
                val native = e.nativeKeyEvent
                // Which key, never which letter.
                android.util.Log.i(VOICE_TAG, "key: ${if (e.type == KeyEventType.KeyDown) "down" else "up"} ${if (native.isPrintingKey) "printable" else "code=${native.keyCode}"}")
                if (e.type == KeyEventType.KeyDown && com.morivia.tv.data.isVoiceKey(native.keyCode)) onVoiceKey("key")
                false
            }
            .onPreviewKeyEvent { e ->
                if (e.type == KeyEventType.KeyDown && com.morivia.tv.data.isVoiceKey(e.nativeKeyEvent.keyCode)) onVoiceKey("key")
                // OK on the remote opens the keyboard again after it was closed.
                if (e.key == Key.DirectionCenter) {
                    if (e.type == KeyEventType.KeyUp) keyboard?.show()
                    return@onPreviewKeyEvent true
                }
                val direction = when (e.key) {
                    Key.DirectionDown -> FocusDirection.Down
                    Key.DirectionLeft -> FocusDirection.Left
                    Key.DirectionRight -> FocusDirection.Right
                    else -> null
                }
                if (direction != null && e.type == KeyEventType.KeyDown) onMove(direction)
                direction != null
            },
        decorationBox = { inner ->
            Row(
                Modifier
                    .fillMaxSize()
                    .clip(RoundedCornerShape(50))
                    .background(if (focused) Color.White else MoriviaColors.GlassButton)
                    .padding(horizontal = 22.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Image(MoriviaIcons.Search, contentDescription = null, modifier = Modifier.size(22.dp), colorFilter = ColorFilter.tint(ink))
                Spacer(Modifier.width(14.dp))
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (value.isEmpty()) {
                        BasicText(
                            hint ?: stringResource(R.string.search_hint),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MoriviaText.Body.copy(color = if (focused) MoriviaColors.InkDark.copy(alpha = 0.5f) else MoriviaColors.TextTertiary),
                        )
                    }
                    inner()
                }
                // The spinner keeps its place and fades in and out, so the letters never shift when it comes and goes.
                val spin by animateFloatAsState(if (loading) 1f else 0f, androidx.compose.animation.core.tween(SPINNER_FADE_MS), label = "searchSpin")
                Spacer(Modifier.width(12.dp))
                Box(Modifier.size(22.dp).graphicsLayer { alpha = spin }) {
                    if (spin > 0f) MoriviaSpinner(color = ink, size = 22.dp)
                }
            }
        },
    )
    }
}

/** What the field knows about the keyboard and the remote, to tell speech from typing. */
private class ImeSigns {
    var keyAt = 0L
    var openAt = 0L
    var appEditAt = 0L
    var composing = false
    var hasText = false
    var view: android.view.View? = null
    /** The app in front with the keyboard up, asked at the moment the keyboard calls. */
    fun inFront(): Boolean = view?.hasWindowFocus() == true
    fun keyboardUp(): Boolean = view?.let { androidx.core.view.ViewCompat.getRootWindowInsets(it) }
        ?.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime()) == true
    var fromIme = ""
}

/**
 * The keyboard's line into the field, passed on untouched. Each call is noted by name and length only (never the text),
 * and the keyboard starting to listen is told at once.
 */
private class TracedConnection(
    target: android.view.inputmethod.InputConnection,
    private val signs: ImeSigns,
    private val onSpeech: (String) -> Unit,
) : android.view.inputmethod.InputConnectionWrapper(target, false) {
    private fun seen(edit: com.morivia.tv.data.ImeEdit, method: String, length: Int) {
        val now = android.os.SystemClock.uptimeMillis()
        val front = signs.inFront()
        val up = signs.keyboardUp()
        val sign = com.morivia.tv.data.speechSign(
            edit, length, signs.composing, now - signs.keyAt, now - signs.openAt, now - signs.appEditAt, signs.hasText && front && up,
        )
        android.util.Log.i(VOICE_TAG, "ic: $method len=$length composing=${signs.composing} sinceKey=${now - signs.keyAt} front=$front keyboard=$up sign=$sign")
        if (sign) onSpeech("keyboard $method")
    }
    private fun note(what: String) = android.util.Log.i(VOICE_TAG, "ic: $what")

    override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
        seen(com.morivia.tv.data.ImeEdit.Commit, "commitText", text?.length ?: 0)
        signs.composing = false
        return super.commitText(text, newCursorPosition)
    }
    override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
        seen(com.morivia.tv.data.ImeEdit.Compose, "setComposingText", text?.length ?: 0)
        signs.composing = !text.isNullOrEmpty()
        return super.setComposingText(text, newCursorPosition)
    }
    override fun finishComposingText(): Boolean {
        seen(com.morivia.tv.data.ImeEdit.FinishComposing, "finishComposingText", 0)
        signs.composing = false
        return super.finishComposingText()
    }
    override fun setComposingRegion(start: Int, end: Int): Boolean {
        note("setComposingRegion len=${end - start}")
        signs.composing = start != end
        return super.setComposingRegion(start, end)
    }
    override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
        note("deleteSurroundingText $beforeLength/$afterLength")
        return super.deleteSurroundingText(beforeLength, afterLength)
    }
    override fun beginBatchEdit(): Boolean { note("beginBatchEdit"); return super.beginBatchEdit() }
    override fun endBatchEdit(): Boolean { note("endBatchEdit"); return super.endBatchEdit() }
    override fun setSelection(start: Int, end: Int): Boolean { note("setSelection"); return super.setSelection(start, end) }
    override fun performEditorAction(editorAction: Int): Boolean { note("performEditorAction $editorAction"); return super.performEditorAction(editorAction) }
    override fun sendKeyEvent(event: android.view.KeyEvent?): Boolean {
        note("sendKeyEvent action=${event?.action} ${if (event?.isPrintingKey == true) "printable" else "code=${event?.keyCode}"}")
        return super.sendKeyEvent(event)
    }
    override fun performPrivateCommand(action: String?, data: android.os.Bundle?): Boolean {
        note("privateCommand $action")
        return super.performPrivateCommand(action, data)
    }
    override fun closeConnection() { note("close"); super.closeConnection() }
}

/** The X on a recent search: only the mark at rest, lit like every other button in focus. */
@Composable
private fun PlainX(
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: androidx.compose.ui.unit.Dp = 52.dp,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val light = com.morivia.tv.design.focusLight(focused)
    Box(
        modifier
            .size(size)
            .clip(RoundedCornerShape(50))
            .drawBehind { drawRect(Color.White.copy(alpha = light)) }
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            MoriviaIcons.Close,
            contentDescription = contentDescription,
            modifier = Modifier.size(size * 0.44f),
            colorFilter = ColorFilter.tint(androidx.compose.ui.graphics.lerp(Color.White, MoriviaColors.InkDark, light)),
        )
    }
}

/** Words said through the keyboard are left with the keyboard this long after the last one, then the old text goes. */
private const val SPOKEN_SETTLE_MS = 2000L
/** Logcat tag for how voice input arrives on a device: which signal fired, never what was said or typed. */
private const val VOICE_TAG = "MoriviaVoice"

/** Shows a field's text without its first [count] letters and the spaces after them. */
private class HideStart(private val count: Int) : androidx.compose.ui.text.input.VisualTransformation {
    override fun filter(text: androidx.compose.ui.text.AnnotatedString): androidx.compose.ui.text.input.TransformedText {
        var start = count.coerceAtMost(text.length)
        while (start < text.length && text[start].isWhitespace()) start++
        val shown = text.length - start
        return androidx.compose.ui.text.input.TransformedText(
            text.subSequence(start, text.length),
            object : androidx.compose.ui.text.input.OffsetMapping {
                override fun originalToTransformed(offset: Int) = (offset - start).coerceIn(0, shown)
                override fun transformedToOriginal(offset: Int) = (offset + start).coerceAtMost(text.length)
            },
        )
    }
}

/** Old results and recent searches fade out first and the new ones fade in after, never drawn over each other. */
private const val SEARCH_OUT_MS = 160
private val SEARCH_OUT = androidx.compose.animation.core.tween<Float>(SEARCH_OUT_MS)
private val SEARCH_IN = androidx.compose.animation.core.tween<Float>(240, delayMillis = SEARCH_OUT_MS)
private const val SPINNER_FADE_MS = 180
private const val KEYBOARD_AFTER_PAGE_MS = 60L
/**
 * The page moves as Movies does between its rows, but a row that fits on screen with the page at its very top (Top
 * results under the field) is shown with the page at its top: going down from the field the page stays still and only
 * the focus moves, and going back up it returns to the same place.
 */
private class SearchScrollSpec(
    private val list: androidx.compose.foundation.lazy.LazyListState,
    private val rows: androidx.compose.foundation.gestures.BringIntoViewSpec,
) : androidx.compose.foundation.gestures.BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
        if (list.firstVisibleItemIndex == 0) {
            val scrolled = list.firstVisibleItemScrollOffset.toFloat()
            if (offset + scrolled + size <= containerSize) return -scrolled
        }
        return rows.calculateScrollDistance(offset, size, containerSize)
    }
}

/** How much a card in focus grows (as PosterCard does). */
private const val FOCUS_GROWTH = 1.08f

/** A row's card in focus comes to the row's left edge (its start padding), and the row glides there. */
private class EdgeScrollSpec(private val edge: Float) : androidx.compose.foundation.gestures.BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float = offset - edge
}

/** Room under the last row, as on Movies and Series, so every row can come to the same height on screen. */
private const val SEARCH_ROOM = 0.45f

/** The first results of a kind shown in its row; the rest are a "Show all" away. */
private const val SEARCH_ROW_MAX = 30

/**
 * Every search result of one kind, as a grid of posters in the add-ons' order. It opens, scrolls and closes as a
 * catalog's Show all does: faded in once its first frames are drawn, a held key at the same even pace, and back from
 * the side menu on the very card it left.
 */
@Composable
private fun SearchAllGrid(group: SearchGroup) {
    val shown = remember(group.type) { androidx.compose.animation.core.Animatable(if (AppGraph.settings.reduceMotion || com.morivia.tv.design.ScreenLeave.crossing) 1f else 0f) }
    LaunchedEffect(group.type) {
        if (shown.value >= 1f) return@LaunchedEffect
        repeat(ALL_SETTLE_FRAMES) { androidx.compose.runtime.withFrameNanos { } }
        shown.animateTo(1f, androidx.compose.animation.core.tween(ALL_OPEN_FADE_MS, easing = androidx.compose.animation.core.FastOutSlowInEasing))
    }
    val first = remember { FocusRequester() }
    // Back from a title's page lands on that title again; otherwise the grid starts at the first one.
    var focusKey by rememberSaveable(group.type) { mutableStateOf("") }
    var restoreKey by remember { mutableStateOf(focusKey) }
    val returns = com.morivia.tv.design.LocalReturns.current
    LaunchedEffect(returns) { if (returns > 0) restoreKey = focusKey }
    LaunchedEffect(group.type) { if (group.items.none { it.id == restoreKey }) runCatching { first.requestFocus() } }
    val lastStep = remember { longArrayOf(0L, 0L) }
    val requesters = remember(group.type) { HashMap<String, FocusRequester>() }
    Column(Modifier.fillMaxSize().graphicsLayer { alpha = shown.value }) {
        BasicText(
            typeLabel(group.type) + "  ·  " + group.items.size,
            style = MoriviaText.Display.copy(color = Color.White),
            modifier = Modifier.padding(start = 48.dp, top = 36.dp, end = 48.dp),
        )
        Spacer(Modifier.height(12.dp))
        androidx.compose.foundation.lazy.grid.LazyVerticalGrid(
            columns = androidx.compose.foundation.lazy.grid.GridCells.Fixed(PosterColumns),
            modifier = Modifier.fillMaxSize()
                // Back from the side menu, focus comes back to the very card it left, never the one nearest the menu.
                .focusProperties {
                    onEnter = {
                        if (requestedFocusDirection == FocusDirection.Right) {
                            val back = requesters[focusKey]
                            if (back != null && runCatching { back.requestFocus() }.getOrDefault(false)) cancelFocusChange()
                        }
                    }
                }
                .onPreviewKeyEvent { e ->
                    val k = e.nativeKeyEvent
                    if (k.action != android.view.KeyEvent.ACTION_DOWN || k.repeatCount == 0) return@onPreviewKeyEvent false
                    val (slot, gap) = when (k.keyCode) {
                        android.view.KeyEvent.KEYCODE_DPAD_UP, android.view.KeyEvent.KEYCODE_DPAD_DOWN -> 0 to ROW_STEP_MS
                        android.view.KeyEvent.KEYCODE_DPAD_LEFT, android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> 1 to CARD_STEP_MS
                        else -> return@onPreviewKeyEvent false
                    }
                    if (k.eventTime - lastStep[slot] < gap) true else { lastStep[slot] = k.eventTime; false }
                },
            contentPadding = PaddingValues(start = 48.dp, end = 48.dp, top = 12.dp, bottom = 48.dp),
            horizontalArrangement = Arrangement.spacedBy(18.dp),
            verticalArrangement = Arrangement.spacedBy(22.dp),
        ) {
            items(group.items.size, key = { group.items[it].id }) { index ->
                val item = group.items[index]
                val requester = if (index == 0) first else remember { FocusRequester() }
                requesters[item.id] = requester
                if (item.id == restoreKey) LaunchedEffect(Unit) { runCatching { requester.requestFocus() } }
                Captioned(item) { PosterCard(item, modifier = Modifier.focusRequester(requester), onFocused = { focusKey = item.id; restoreKey = FOCUS_RESTORED }) }
            }
        }
    }
}

/**
 * A card on Search with its name and year under it, always: one line of name, cut short with an ellipsis, and the
 * year in the quieter text below. The lines take their room from the start (also with no year), so nothing moves when
 * a picture arrives, and the text is exactly as wide as the card.
 */
@Composable
private fun Captioned(item: MetaPreview, modifier: Modifier = Modifier, card: @Composable () -> Unit) {
    androidx.compose.ui.layout.Layout(
        modifier = modifier,
        content = {
            card()
            Column {
                BasicText(
                    item.name,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    style = MoriviaText.Small.copy(color = Color.White),
                )
                BasicText(
                    item.releaseInfo?.take(4)?.takeIf { it.isNotBlank() } ?: " ",
                    maxLines = 1,
                    style = MoriviaText.Small.copy(color = com.morivia.tv.design.MoriviaColors.TextSecondary),
                )
            }
        },
    ) { parts, constraints ->
        val card = parts[0].measure(constraints.copy(minHeight = 0, maxHeight = androidx.compose.ui.unit.Constraints.Infinity))
        val gap = CAPTION_GAP.roundToPx()
        val caption = parts[1].measure(androidx.compose.ui.unit.Constraints.fixedWidth(card.width))
        layout(card.width, card.height + gap + caption.height) {
            card.place(0, 0)
            caption.place(0, card.height + gap)
        }
    }
}

private val CAPTION_GAP = 10.dp

private const val ALL_SETTLE_FRAMES = 3
private const val ALL_OPEN_FADE_MS = 260
