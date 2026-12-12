package com.morivia.tv.main

import com.morivia.tv.design.focusMotion
import com.morivia.tv.design.focusZoom
import android.content.Intent
import android.speech.RecognizerIntent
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import com.morivia.tv.data.MetaPreview
import com.morivia.tv.data.SearchResult
import com.morivia.tv.design.IconCapsule
import com.morivia.tv.design.LocalMoriviaSurfaces
import com.morivia.tv.design.MoriviaColors
import com.morivia.tv.design.MoriviaIcons
import com.morivia.tv.design.MoriviaSpinner
import com.morivia.tv.design.MoriviaText

private const val FIELD_KEY = "field"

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
    val fieldRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (restoreKey == FIELD_KEY) runCatching { fieldRequester.requestFocus() } }

    val prompt = stringResource(R.string.search_voice_prompt)
    val voiceIntent = remember {
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PROMPT, prompt)
    }
    val canTalk = remember { voiceIntent.resolveActivity(context.packageManager) != null }
    val voice = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { answer ->
        val said = answer.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        if (!said.isNullOrBlank()) {
            model.type(said)
            model.submit()
        }
    }

    val result = model.result
    val recent = remember(model.historyVersion, AppGraph.profiles.activeId) { model.recent() }
    // Down from the field goes to the first recent search, not to whichever chip sits under its middle.
    val firstRecent = remember { FocusRequester() }
    val scope = rememberCoroutineScope()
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
                        IconCapsule(
                            MoriviaIcons.Mic,
                            contentDescription = stringResource(R.string.search_voice),
                            onClick = { runCatching { voice.launch(voiceIntent) } },
                            size = 56.dp,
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
                        Column {
                            SectionTitle(stringResource(R.string.search_recent))
                            LazyRow(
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
                                        onClick = { model.searchAgain(q) },
                                        modifier = Modifier
                                            .focusRequester(requester)
                                            .onFocusChanged { if (it.isFocused) { focusKey = key; restoreKey = FOCUS_RESTORED } },
                                    )
                                }
                                item("recent|clear") {
                                    CapsuleButton(
                                        stringResource(R.string.search_recent_clear),
                                        onClick = {
                                            model.clearRecent()
                                            runCatching { fieldRequester.requestFocus() }
                                            // Focus goes back to the field, but the keyboard opens only when the viewer presses OK.
                                            scope.launch { kotlinx.coroutines.delay(80); keyboard?.hide() }
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
            SearchResult.NoSources -> item("none") { SearchNote(stringResource(R.string.search_no_sources)) }
            is SearchResult.Done -> {
                if (result.groups.isEmpty()) item("empty") { SearchNote(stringResource(R.string.search_none, result.query)) }
                result.top?.let { top ->
                    item("top/${top.type}/${top.id}") {
                        Column {
                            SectionTitle(stringResource(R.string.search_top))
                            val key = "top|${top.type}/${top.id}"
                            val requester = remember { FocusRequester() }
                            if (key == restoreKey) LaunchedEffect(Unit) { runCatching { requester.requestFocus() } }
                            TopResultCard(
                                top,
                                modifier = Modifier.padding(start = 48.dp, top = 8.dp, bottom = 8.dp).focusRequester(requester),
                                onFocused = { focusKey = key; restoreKey = FOCUS_RESTORED },
                            )
                        }
                    }
                }
                result.groups.forEach { group ->
                    item("group/${group.type}/${result.query}") {
                        Column {
                            SectionTitle(typeLabel(group.type))
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = 48.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(16.dp),
                            ) {
                                items(group.items, key = { it.id }) { item ->
                                    val key = "${group.type}|${item.id}"
                                    val requester = remember { FocusRequester() }
                                    if (key == restoreKey) LaunchedEffect(Unit) { runCatching { requester.requestFocus() } }
                                    PosterCard(
                                        item,
                                        modifier = Modifier.focusRequester(requester),
                                        height = RowCardHeight,
                                        onFocused = { focusKey = key; restoreKey = FOCUS_RESTORED },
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
    onValueChange: (String) -> Unit,
    onSearch: () -> Unit,
    onMove: (FocusDirection) -> Unit,
    modifier: Modifier = Modifier,
) {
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
                            stringResource(R.string.search_hint),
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
