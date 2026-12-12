package com.morivia.tv.main

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import coil3.compose.AsyncImage
import com.morivia.tv.AppGraph
import com.morivia.tv.R
import com.morivia.tv.data.LiveChannel
import com.morivia.tv.data.LiveSource
import com.morivia.tv.design.CapsuleButton
import com.morivia.tv.design.Choice
import com.morivia.tv.design.ChoiceDialog
import com.morivia.tv.design.LocalMoriviaSurfaces
import com.morivia.tv.design.LocalMoriviaTheme
import com.morivia.tv.design.MoriviaColors
import com.morivia.tv.design.MoriviaDialog
import com.morivia.tv.design.MoriviaSpinner
import com.morivia.tv.design.MoriviaText
import com.morivia.tv.design.SelectChip
import com.morivia.tv.design.SettingRow
import com.morivia.tv.design.TextEntryDialog
import com.morivia.tv.design.focusMotion
import com.morivia.tv.design.focusZoom
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Date

private const val FAVOURITES = "\u0001favourites"
private const val ALL = ""

/**
 * The Live TV tab: channels from the viewer's own sources, by group, with what is on now and next.
 * OK plays a channel; holding OK marks it a favourite or opens its guide, where aired programmes play
 * from the provider's archive.
 */
@Composable
fun LiveScreen() {
    val live = AppGraph.live
    val scope = rememberCoroutineScope()
    var group by rememberSaveable { mutableStateOf(ALL) }
    // With no source yet, Add a source goes straight to adding one.
    var managing by remember { mutableStateOf(false) }
    var addFirst by remember { mutableStateOf(false) }
    var guideFor by remember { mutableStateOf<LiveChannel?>(null) }
    val listState = rememberLazyListState()
    val requesters = remember { mutableMapOf<String, FocusRequester>() }
    // Focus goes back into the list after the player or a dialog closes, so it is never left nowhere.
    var restoreKey by remember { mutableStateOf(AppGraph.lastChannel) }
    var focusedKey by remember { mutableStateOf<String?>(null) }
    // The clock the now-and-next lines follow.
    var now by remember { androidx.compose.runtime.mutableLongStateOf(System.currentTimeMillis()) }
    // Read on entering, and again at once when a source is added or taken away.
    var knownSources by remember { androidx.compose.runtime.mutableIntStateOf(-1) }
    LaunchedEffect(live.sources.size) {
        val changed = knownSources >= 0
        knownSources = live.sources.size
        runCatching { live.refresh(force = changed) }
    }
    LaunchedEffect(Unit) {
        while (true) {
            delay(30_000)
            now = System.currentTimeMillis()
        }
    }
    val groups = remember(live.channels) { live.channels.map { it.group }.filter { it.isNotBlank() }.distinct() }
    val shown = when (group) {
        ALL -> live.channels
        FAVOURITES -> live.favouriteChannels()
        else -> live.channels.filter { it.group == group }
    }
    val restoring = restoreKey != null && !managing && guideFor == null && shown.isNotEmpty()
    LaunchedEffect(restoring, restoreKey, shown.size) {
        if (!restoring) return@LaunchedEffect
        val at = shown.indexOfFirst { it.key == restoreKey }
        if (at < 0) {
            restoreKey = shown.first().key
            return@LaunchedEffect
        }
        runCatching { listState.scrollToItem(at) }
    }

    Column(Modifier.fillMaxSize()) {
        BasicText(
            stringResource(R.string.tab_live),
            modifier = Modifier.padding(start = 48.dp, top = 36.dp),
            style = MoriviaText.Display.copy(color = Color.White),
        )
        Spacer(Modifier.height(16.dp))
        if (live.sources.isEmpty()) {
            Column(Modifier.padding(start = 48.dp).width(760.dp)) {
                BasicText(stringResource(R.string.live_empty), style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary))
                Spacer(Modifier.height(10.dp))
                BasicText(stringResource(R.string.live_own_sources), style = MoriviaText.Small.copy(color = MoriviaColors.TextTertiary))
                Spacer(Modifier.height(20.dp))
                // Opening the page lands on its only button, as the other pages land on their first card.
                val addSource = remember { FocusRequester() }
                LaunchedEffect(Unit) { runCatching { addSource.requestFocus() } }
                CapsuleButton(stringResource(R.string.live_add_source), onClick = { addFirst = true; managing = true }, modifier = Modifier.focusRequester(addSource), primary = true)
            }
        } else {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 48.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                item { SelectChip(stringResource(R.string.streams_all), group == ALL, { group = ALL }) }
                if (live.favourites.isNotEmpty()) {
                    item { SelectChip(stringResource(R.string.live_favourites), group == FAVOURITES, { group = FAVOURITES }) }
                }
                items(groups) { g -> SelectChip(g, group == g, { group = g }) }
                // Set a little apart, like Manage lists in Library.
                item { Spacer(Modifier.width(16.dp)) }
                item { SelectChip(stringResource(R.string.live_sources), false, { managing = true }) }
            }
            Spacer(Modifier.height(14.dp))
            when {
                live.loading && live.channels.isEmpty() -> Box(Modifier.fillMaxWidth().padding(40.dp), contentAlignment = Alignment.Center) {
                    MoriviaSpinner(size = 36.dp)
                }
                shown.isEmpty() -> BasicText(
                    stringResource(if (live.failed) R.string.live_failed else R.string.live_no_channels),
                    modifier = Modifier.padding(start = 48.dp, top = 12.dp),
                    style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary),
                )
                else -> LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(start = 48.dp, end = 48.dp, bottom = 48.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(shown, key = { it.key }) { channel ->
                        val requester = remember(channel.key) { requesters.getOrPut(channel.key) { FocusRequester() } }
                        if (restoring && channel.key == restoreKey) {
                            LaunchedEffect(Unit) {
                                // The player hands focus back a moment after it closes.
                                // Asked again only until it has focus, so a quick press is never pulled back.
                                for (i in 0 until 4) {
                                    delay(120)
                                    if (focusedKey == channel.key) break
                                    runCatching { requester.requestFocus() }
                                }
                                restoreKey = null
                                AppGraph.lastChannel = null
                            }
                        }
                        ChannelRow(channel, now, Modifier.focusRequester(requester).onFocusChanged { f ->
                            if (f.isFocused) focusedKey = channel.key else if (focusedKey == channel.key) focusedKey = null
                        }, onPlay = { AppGraph.playChannel(channel, shown) }, onMenu = { guideFor = channel })
                    }
                }
            }
        }
    }

    if (managing) {
        SourcesDialog(startAdding = addFirst, onDismiss = {
            managing = false
            addFirst = false
            restoreKey = AppGraph.lastChannel ?: ""
            scope.launch { runCatching { live.refresh(force = true) } }
        })
    }
    guideFor?.let { channel -> ChannelGuide(channel, onDismiss = { guideFor = null; restoreKey = channel.key }) }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChannelRow(channel: LiveChannel, now: Long, modifier: Modifier, onPlay: () -> Unit, onMenu: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val scale by animateFloatAsState(focusZoom(focused, 1.02f), focusMotion(), label = "channelScale")
    val shape = RoundedCornerShape(14.dp)
    val (on, next) = AppGraph.live.nowAndNext(channel, now)
    Row(
        modifier
            .fillMaxWidth()
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(shape)
            .background(if (focused) Color.White.copy(alpha = 0.14f) else LocalMoriviaSurfaces.current.cardRest)
            .border(2.dp, if (focused) Color.White else restEdge(), shape)
            .combinedClickable(interactionSource = interaction, indication = null, onLongClick = onMenu, onClick = onPlay)
            .padding(horizontal = 18.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(width = 96.dp, height = 54.dp).clip(RoundedCornerShape(8.dp)).background(Color.Black.copy(alpha = 0.35f)), contentAlignment = Alignment.Center) {
            if (channel.logo != null) {
                AsyncImage(model = channel.logo, contentDescription = channel.name, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize().padding(6.dp))
            } else {
                BasicText(channel.name.take(3).uppercase(), style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary))
            }
        }
        Spacer(Modifier.width(18.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                BasicText(channel.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MoriviaText.Body.copy(color = Color.White))
                if (channel.key in AppGraph.live.favourites) {
                    Spacer(Modifier.width(8.dp))
                    BasicText("★", style = MoriviaText.Small.copy(color = LocalMoriviaTheme.current.accent))
                }
            }
            if (on != null) {
                BasicText(on.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MoriviaText.Small.copy(color = MoriviaColors.TextSecondary))
                Spacer(Modifier.height(6.dp))
                WatchBar(((now - on.start).toFloat() / (on.end - on.start).coerceAtLeast(1)).coerceIn(0f, 1f), Modifier.width(260.dp))
            }
        }
        if (next != null) {
            Spacer(Modifier.width(18.dp))
            BasicText(
                "${startTime(next.start)}  ${next.title}",
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.width(340.dp),
                style = MoriviaText.Small.copy(color = MoriviaColors.TextTertiary),
            )
        }
    }
}

/** A channel's guide: today's programmes, the one on now marked; aired ones play from the archive. */
@Composable
private fun ChannelGuide(channel: LiveChannel, onDismiss: () -> Unit) {
    val live = AppGraph.live
    val favourite = channel.key in live.favourites
    val now = System.currentTimeMillis()
    val programmes = live.programmes(channel).filter { it.end > now - 86_400_000L }
    val choices = buildList {
        add(Choice("play", stringResource(R.string.live_watch_now)))
        add(Choice("favourite", stringResource(if (favourite) R.string.live_favourite_remove else R.string.live_favourite_add)))
        programmes.forEachIndexed { i, p ->
            val aired = p.end <= now
            val archive = aired && live.catchUp(channel, p) != null
            if (aired && !archive) return@forEachIndexed
            val detail = when {
                now in p.start until p.end -> stringResource(R.string.live_on_now)
                archive -> stringResource(R.string.live_from_archive)
                else -> null
            }
            add(Choice("p$i", "${day(p.start)} ${startTime(p.start)}  ${p.title}", detail))
        }
    }
    ChoiceDialog(
        channel.name,
        choices,
        "play",
        mark = false,
        onPick = { key ->
            onDismiss()
            when {
                key == "play" -> AppGraph.playChannel(channel, live.channels)
                key == "favourite" -> live.toggleFavourite(channel.key)
                key.startsWith("p") -> {
                    val p = programmes.getOrNull(key.drop(1).toIntOrNull() ?: -1) ?: return@ChoiceDialog
                    if (p.end <= System.currentTimeMillis()) AppGraph.playCatchUp(channel, p) else AppGraph.playChannel(channel, live.channels)
                }
            }
        },
        onDismiss = onDismiss,
    )
}

/** The profile's sources: each can be taken away; a new one is added with its kind, address and login. */
@Composable
private fun SourcesDialog(startAdding: Boolean, onDismiss: () -> Unit) {
    val live = AppGraph.live
    var adding by remember { mutableStateOf(startAdding) }
    var removing by remember { mutableStateOf<LiveSource?>(null) }
    if (!startAdding) MoriviaDialog(onDismiss = onDismiss, width = 640.dp) {
        BasicText(stringResource(R.string.live_sources), style = MoriviaText.Title.copy(color = Color.White))
        Spacer(Modifier.height(8.dp))
        BasicText(stringResource(R.string.live_own_sources), style = MoriviaText.Small.copy(color = MoriviaColors.TextSecondary))
        Spacer(Modifier.height(16.dp))
        live.sources.forEach { s ->
            SettingRow(title = s.name, subtitle = (if (s.kind == LiveSource.XTREAM) "Xtream Codes" else "M3U") + " · " + (s.url.toUri().host ?: s.url), onClick = { removing = s })
            Spacer(Modifier.height(8.dp))
        }
        Spacer(Modifier.height(8.dp))
        CapsuleButton(stringResource(R.string.live_add_source), onClick = { adding = true }, primary = true)
    }
    // Opened from the empty page, finishing or leaving the steps closes everything and shows the channels.
    if (adding) AddSourceDialog(onDone = { adding = false; if (startAdding) onDismiss() })
    removing?.let { s ->
        ChoiceDialog(
            s.name,
            listOf(Choice("remove", stringResource(R.string.continue_remove)), Choice("keep", stringResource(R.string.party_not_now))),
            "keep",
            mark = false,
            onPick = { if (it == "remove") live.remove(s.id); removing = null },
            onDismiss = { removing = null },
        )
    }
}

/** Kind first, then each field in turn, typed with the remote. Nothing is sent anywhere but the source itself. */
@Composable
private fun AddSourceDialog(onDone: () -> Unit) {
    var kind by remember { mutableStateOf<String?>(null) }
    var step by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    val chosen = kind
    if (chosen == null) {
        ChoiceDialog(
            stringResource(R.string.live_add_source),
            listOf(Choice(LiveSource.M3U, stringResource(R.string.live_kind_m3u)), Choice(LiveSource.XTREAM, stringResource(R.string.live_kind_xtream))),
            null,
            mark = false,
            onPick = { kind = it },
            onDismiss = onDone,
        )
        return
    }
    val xtream = chosen == LiveSource.XTREAM
    // Steps: name, address, then for Xtream user and password, then the guide (may be left empty).
    val last = if (xtream) 4 else 2
    val (title, hint) = when (step) {
        0 -> stringResource(R.string.live_field_name) to ""
        1 -> stringResource(if (xtream) R.string.live_field_server else R.string.live_field_playlist) to "https://"
        2 -> if (xtream) stringResource(R.string.live_field_user) to "" else stringResource(R.string.live_field_guide) to "https://"
        3 -> stringResource(R.string.live_field_password) to ""
        else -> stringResource(R.string.live_field_guide) to "https://"
    }
    val guideStep = step == last
    // Each step is a fresh field, so one answer does not carry into the next.
    androidx.compose.runtime.key(step) {
    TextEntryDialog(
        title = title,
        hint = hint,
        confirmLabel = stringResource(if (guideStep) R.string.live_add_source else R.string.live_next),
        busy = false,
        error = null,
        message = if (step == 0) stringResource(R.string.live_own_sources) else if (guideStep) stringResource(R.string.live_field_guide_sub) else null,
        password = xtream && step == 3,
        words = step == 0 || (xtream && step == 2),
        allowBlank = guideStep,
        onConfirm = { value ->
            when {
                step == 0 -> name = value
                step == 1 -> url = value.trim()
                xtream && step == 2 -> user = value
                xtream && step == 3 -> password = value
            }
            if (!guideStep) {
                step++
            } else {
                AppGraph.live.add(
                    LiveSource(
                        id = java.util.UUID.randomUUID().toString().take(8),
                        name = name.ifBlank { if (xtream) "Xtream" else "M3U" },
                        kind = chosen,
                        url = url,
                        user = user,
                        password = password,
                        guide = value.trim(),
                    ),
                )
                onDone()
            }
        },
        onDismiss = onDone,
    )
    }
}


/** With black cards a faint edge shows where a card is; otherwise the card colour does. */
@Composable
private fun restEdge(): Color =
    if (LocalMoriviaSurfaces.current.cardRest == Color.Black) Color.White.copy(alpha = 0.10f) else Color.Transparent

/** A programme's start, as the TV shows times. */
private fun startTime(at: Long): String = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(Date(at))

private fun day(at: Long): String = java.text.SimpleDateFormat("EEE", java.util.Locale.getDefault()).format(Date(at))

/** A row of the profile's favourite channels for Home. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun LiveChannelsRow() {
    val live = AppGraph.live
    LaunchedEffect(Unit) { runCatching { live.refresh() } }
    val favourites = live.favouriteChannels()
    if (favourites.isEmpty()) return
    Column {
        BasicText(
            stringResource(R.string.live_home_row),
            modifier = Modifier.padding(start = 48.dp, bottom = 10.dp),
            style = MoriviaText.RowTitle.copy(color = Color.White),
        )
        LazyRow(contentPadding = PaddingValues(horizontal = 48.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            items(favourites, key = { it.key }) { channel ->
                val interaction = remember { MutableInteractionSource() }
                val focused by interaction.collectIsFocusedAsState()
                val scale by animateFloatAsState(focusZoom(focused, 1.06f), focusMotion(), label = "liveScale")
                val shape = RoundedCornerShape(12.dp)
                Column(Modifier.width(220.dp)) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(124.dp)
                            .graphicsLayer { scaleX = scale; scaleY = scale }
                            .clip(shape)
                            .background(LocalMoriviaSurfaces.current.cardRest)
                            .border(2.dp, if (focused) Color.White else restEdge(), shape)
                            .combinedClickable(interactionSource = interaction, indication = null, onClick = { AppGraph.playChannel(channel, favourites) }),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (channel.logo != null) {
                            AsyncImage(model = channel.logo, contentDescription = channel.name, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize().padding(20.dp))
                        } else {
                            BasicText(channel.name, maxLines = 2, style = MoriviaText.Body.copy(color = Color.White))
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    BasicText(
                        live.nowAndNext(channel).first?.title ?: channel.name,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MoriviaText.Small.copy(color = if (focused) Color.White else MoriviaColors.TextSecondary),
                    )
                }
            }
        }
    }
}
