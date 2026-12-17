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
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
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
    LaunchedEffect(Unit) {
        if (restoreKey == FIELD_KEY && runCatching { fieldRequester.requestFocus() }.isSuccess && model.query.isNotBlank()) {
            // With a search already on screen the keyboard would cover its results; it opens when the viewer presses OK.
            kotlinx.coroutines.delay(80)
            keyboard?.hide()
        }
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
        }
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
                } else if (!heard) systemVoice()
            }
            override fun onError(error: Int) {
                listening = false
                Diag.log { "voice: error $error, heard=$heard" }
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
    fun talk() {
        when {
            listening -> { recognizer?.stopListening(); listening = false }
            recognizer == null -> systemVoice()
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED -> listen()
            else -> askMic.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    val result = model.result
    val recent = remember(model.historyVersion, AppGraph.profiles.activeId) { model.recent() }
    // Down from the field goes to the first recent search, not to whichever chip sits under its middle.
    val firstRecent = remember { FocusRequester() }
    val scope = rememberCoroutineScope()
    // "Show all" on the Movies or Series row: every result of that kind, as a grid. Back returns to the rows.
    var showAll by rememberSaveable { mutableStateOf<String?>(null) }
    val allOf = (result as? SearchResult.Done)?.groups?.firstOrNull { it.type == showAll }
    if (allOf != null) {
        androidx.activity.compose.BackHandler {
            restoreKey = "all|${allOf.type}"
            showAll = null
        }
        SearchAllGrid(allOf)
        return
    }
    LazyColumn(
        state = rememberLazyListState(),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 36.dp, bottom = 48.dp),
        verticalArrangement = Arrangement.spacedBy(26.dp),
    ) {
        item("header") {
            Column(Modifier.padding(horizontal = 48.dp)) {
                BasicText(stringResource(R.string.tab_search), style = MoriviaText.Display.copy(color = Color.White))
                Spacer(Modifier.height(18.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SearchField(
                        value = model.query,
                        loading = model.loading,
                        hint = if (listening) prompt else null,
                        onValueChange = model::type,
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
                            .onFocusChanged { if (it.isFocused) { focusKey = FIELD_KEY; restoreKey = FOCUS_RESTORED } },
                    )
                    if (canTalk) {
                        Spacer(Modifier.width(14.dp))
                        val accent = com.morivia.tv.design.LocalMoriviaTheme.current.accent
                        IconCapsule(
                            MoriviaIcons.Mic,
                            contentDescription = stringResource(R.string.search_voice),
                            onClick = ::talk,
                            size = 56.dp,
                            // A ring in the theme colour while the app listens.
                            modifier = if (listening) Modifier.border(3.dp, accent, RoundedCornerShape(50)) else Modifier,
                        )
                    }
                }
            }
        }
        when (result) {
            SearchResult.Idle -> {
                if (recent.isEmpty()) {
                    item("idle") { SearchNote(stringResource(R.string.search_intro)) }
                } else {
                    item("recent") {
                        // New results and recent searches fade in and glide into place, as a title page's rows do.
                        Column(Modifier.animateItem(fadeInSpec = com.morivia.tv.design.railMotion(), placementSpec = com.morivia.tv.design.railMotion(), fadeOutSpec = com.morivia.tv.design.railMotion())) {
                            SectionTitle(stringResource(R.string.search_recent))
                            val entry296 = androidx.compose.foundation.lazy.rememberLazyListState()
                            LazyRow(
                                state = entry296,
                                modifier = Modifier.enterAtStart(entry296),
                                contentPadding = PaddingValues(horizontal = 48.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                items(recent, key = { "recent|$it" }) { q ->
                                    val key = "recent|$q"
                                    val own = remember { FocusRequester() }
                                    val requester = if (q == recent.first()) firstRecent else own
                                    if (key == restoreKey) LaunchedEffect(Unit) { runCatching { requester.requestFocus() } }
                                    CapsuleButton(
                                        q,
                                        onClick = {
                                            // The chip goes away with the results, so focus waits for the first result.
                                            restoreKey = RESULTS_KEY
                                            model.searchAgain(q)
                                        },
                                        modifier = Modifier
                                            .focusRequester(requester)
                                            .onFocusChanged { if (it.isFocused) { focusKey = key; restoreKey = FOCUS_RESTORED } },
                                    )
                                }
                                // Clearing the recent searches lives in Settings > Layout, not here.
                            }
                        }
                    }
                }
            }
            SearchResult.NoSources -> item("none") {
                if (restoreKey == RESULTS_KEY) LaunchedEffect(Unit) { runCatching { fieldRequester.requestFocus() } }
                SearchNote(stringResource(R.string.search_no_sources))
            }
            is SearchResult.Done -> {
                if (result.groups.isEmpty()) item("empty") {
                    if (restoreKey == RESULTS_KEY) LaunchedEffect(Unit) { runCatching { fieldRequester.requestFocus() } }
                    SearchNote(stringResource(R.string.search_none, result.query))
                }
                if (result.top.isNotEmpty()) {
                    item("top/${result.query}") {
                        // New results and recent searches fade in and glide into place, as a title page's rows do.
                        Column(Modifier.animateItem(fadeInSpec = com.morivia.tv.design.railMotion(), placementSpec = com.morivia.tv.design.railMotion(), fadeOutSpec = com.morivia.tv.design.railMotion())) {
                            SectionTitle(stringResource(R.string.search_top))
                            val entry336 = androidx.compose.foundation.lazy.rememberLazyListState()
                            LazyRow(
                                state = entry336,
                                modifier = Modifier.enterAtStart(entry336),
                                contentPadding = PaddingValues(horizontal = 48.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(16.dp),
                            ) {
                                itemsIndexed(result.top, key = { _, it -> "${it.type}/${it.id}" }) { index, top ->
                                    val key = "top|${top.type}/${top.id}"
                                    val requester = remember { FocusRequester() }
                                    if (key == restoreKey || (index == 0 && restoreKey == RESULTS_KEY)) LaunchedEffect(Unit) { runCatching { requester.requestFocus() } }
                                    TopResultCard(
                                        top,
                                        modifier = Modifier.focusRequester(requester),
                                        onFocused = { focusKey = key; restoreKey = FOCUS_RESTORED },
                                    )
                                }
                            }
                        }
                    }
                }
                val firstKey = if (result.top.isEmpty()) result.groups.firstOrNull()?.let { g -> g.items.firstOrNull()?.let { "${g.type}|${it.id}" } } else null
                result.groups.forEach { group ->
                    item("group/${group.type}/${result.query}") {
                        // New results and recent searches fade in and glide into place, as a title page's rows do.
                        Column(Modifier.animateItem(fadeInSpec = com.morivia.tv.design.railMotion(), placementSpec = com.morivia.tv.design.railMotion(), fadeOutSpec = com.morivia.tv.design.railMotion())) {
                            SectionTitle(typeLabel(group.type))
                            // Coming down into the Movies or Series row lands on its first title (Oscar, 2026-12-16).
                            val rowState = androidx.compose.foundation.lazy.rememberLazyListState()
                            val first = remember { FocusRequester() }
                            val rowScope = androidx.compose.runtime.rememberCoroutineScope()
                            LazyRow(
                                state = rowState,
                                modifier = Modifier.firstOnEnter(rowState, first, rowScope, group.items.firstOrNull()?.id),
                                contentPadding = PaddingValues(horizontal = 48.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(16.dp),
                            ) {
                                itemsIndexed(group.items.take(SEARCH_ROW_MAX), key = { _, it -> it.id }) { index, item ->
                                    val key = "${group.type}|${item.id}"
                                    val requester = if (index == 0) first else remember { FocusRequester() }
                                    if (key == restoreKey || (key == firstKey && restoreKey == RESULTS_KEY)) LaunchedEffect(Unit) { runCatching { requester.requestFocus() } }
                                    PosterCard(
                                        item,
                                        modifier = Modifier.focusRequester(requester),
                                        height = RowCardHeight,
                                        onFocused = { focusKey = key; restoreKey = FOCUS_RESTORED },
                                    )
                                }
                                // Movies and Series always end in Show all; other rows when they hold more (Oscar, 2026-12-17).
                                if (group.items.size > SEARCH_ROW_MAX || group.type == "movie" || group.type == "series") {
                                    item("all|${group.type}") {
                                        val key = "all|${group.type}"
                                        val requester = remember { FocusRequester() }
                                        if (key == restoreKey) LaunchedEffect(Unit) { runCatching { requester.requestFocus() } }
                                        SeeAllCard(
                                            modifier = Modifier.focusRequester(requester),
                                            onFocused = { focusKey = key; restoreKey = FOCUS_RESTORED },
                                            onClick = { showAll = group.type },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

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
    loading: Boolean,
    /** Shown in an empty field in place of the usual hint, such as while the app listens. */
    hint: String?,
    onValueChange: (String) -> Unit,
    onSearch: () -> Unit,
    onMove: (FocusDirection) -> Unit,
    modifier: Modifier = Modifier,
) {
    val keyboard = LocalSoftwareKeyboardController.current
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val ink = if (focused) MoriviaColors.InkDark else Color.White
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        singleLine = true,
        interactionSource = interaction,
        textStyle = MoriviaText.Body.copy(color = ink),
        cursorBrush = SolidColor(ink),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search, autoCorrectEnabled = false),
        keyboardActions = KeyboardActions(onSearch = { onSearch() }),
        modifier = modifier
            .height(56.dp)
            .onPreviewKeyEvent { e ->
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
                if (loading) {
                    Spacer(Modifier.width(12.dp))
                    MoriviaSpinner(color = ink, size = 22.dp)
                }
            }
        },
    )
}

/** The best match: a wide card with the backdrop, the name, the type and the year. */
@Composable
private fun TopResultCard(item: MetaPreview, modifier: Modifier, onFocused: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val scale by animateFloatAsState(focusZoom(focused, 1.05f), focusMotion(), label = "topScale")
    val shape = RoundedCornerShape(14.dp)
    Box(
        modifier
            .height(RowCardHeight + 24.dp)
            .aspectRatio(16f / 9f, matchHeightConstraintsFirst = true)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(shape)
            .background(LocalMoriviaSurfaces.current.cardRest)
            .border(2.dp, if (focused) Color.White else Color.Transparent, shape)
            .onFocusChanged { if (it.isFocused) onFocused() }
            .clickable(interactionSource = interaction, indication = null) { openTitle(item) },
    ) {
        val art = item.background ?: item.poster
        if (art != null) {
            AsyncImage(model = art, contentDescription = item.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
        Box(
            Modifier
                .fillMaxSize()
                .background(Brush.verticalGradient(0.35f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.88f))),
        )
        Column(Modifier.align(Alignment.BottomStart).padding(18.dp)) {
            BasicText(
                item.name,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                style = MoriviaText.RowTitle.copy(color = Color.White),
            )
            Spacer(Modifier.height(4.dp))
            BasicText(
                listOfNotNull(typeLabel(item.type, plural = false), item.releaseInfo?.takeIf { it.isNotBlank() }).joinToString("  ·  "),
                style = MoriviaText.Small.copy(color = MoriviaColors.TextSecondary),
            )
        }
    }
}

/** The first results of a kind shown in its row; the rest are a "Show all" away. */
private const val SEARCH_ROW_MAX = 30

/** Every search result of one kind, as a grid of posters in the add-ons' order. */
@Composable
private fun SearchAllGrid(group: SearchGroup) {
    val first = remember { FocusRequester() }
    LaunchedEffect(group.type) { runCatching { first.requestFocus() } }
    Column(Modifier.fillMaxSize()) {
        BasicText(
            typeLabel(group.type) + "  ·  " + group.items.size,
            style = MoriviaText.Display.copy(color = Color.White),
            modifier = Modifier.padding(start = 48.dp, top = 36.dp, end = 48.dp),
        )
        Spacer(Modifier.height(12.dp))
        androidx.compose.foundation.lazy.grid.LazyVerticalGrid(
            columns = androidx.compose.foundation.lazy.grid.GridCells.Adaptive(RowCardHeight * 2 / 3),
            contentPadding = PaddingValues(horizontal = 48.dp, vertical = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            items(group.items.size, key = { group.items[it].id }) { index ->
                PosterCard(group.items[index], modifier = if (index == 0) Modifier.focusRequester(first) else Modifier, height = RowCardHeight)
            }
        }
    }
}
