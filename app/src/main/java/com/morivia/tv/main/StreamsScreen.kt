package com.morivia.tv.main

import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.core.net.toUri
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.CompositingStrategy
import com.morivia.tv.design.startToEnd
import com.morivia.tv.AppGraph
import com.morivia.tv.R
import com.morivia.tv.data.SourceHealth
import com.morivia.tv.data.PlayRequest
import com.morivia.tv.data.Stream
import com.morivia.tv.data.StreamRequest
import com.morivia.tv.data.WatchParty
import com.morivia.tv.data.identity
import com.morivia.tv.data.ProfileSettings
import com.morivia.tv.data.MpvEngine
import com.morivia.tv.design.CapsuleButton
import com.morivia.tv.design.Choice
import com.morivia.tv.design.ChoiceDialog
import com.morivia.tv.design.LocalMoriviaSurfaces
import com.morivia.tv.design.LocalMoriviaTheme
import com.morivia.tv.design.MoriviaColors
import com.morivia.tv.design.MoriviaSpinner
import com.morivia.tv.design.MoriviaText
import com.morivia.tv.design.SelectChip
import kotlinx.coroutines.launch

private const val ALL = ""
private const val GROUP_WAIT_MS = 5_000L

/** The source list for a movie or an episode: every add-on's answers, filterable by add-on. */
@Composable
fun StreamsScreen() {
    val model = AppGraph.streams
    val request = model.request ?: return
    val context = LocalContext.current
    BackHandler { com.morivia.tv.design.ScreenLeave.run { model.close() } }

    var filter by rememberSaveable(request.videoId) { mutableStateOf(ALL) }
    val answers = model.answers
    val all = answers.flatMap { it.streams }
    val viaDebrid = AppGraph.torrentSources
    fun listed(s: Stream) = AppGraph.offers(s) && (s.playable || s.isUsenet || (viaDebrid && s.isTorrent))
    // Sources that start at once come first: web links, then torrents a debrid service already holds.
    val cached = if (AppGraph.debrid.resolving) AppGraph.debrid.cached else emptySet()
    fun waits(s: Stream) = cached.isNotEmpty() && s.isTorrent && s.infoHash?.lowercase() !in cached
    val settings = AppGraph.settings
    val rules = settings.rules
    var showFiltered by rememberSaveable(request.videoId) { mutableStateOf(false) }
    val listedAll = all.filter { listed(it) }
    val passing = listedAll.filter { rules.allows(it) }
    val filteredOut = listedAll.size - passing.size
    val ordered = rules.sorted(if (showFiltered) listedAll else passing) { it }.sortedBy { waits(it) }
    // "Show hidden" lists everything, past the limits too.
    val playable = if (showFiltered) ordered else rules.limited(ordered) { it }
    // Grouped by picture size, 4K first, each group keeping its own order.
    val shown = playable.filter { filter == ALL || it.addon == filter }.sortedBy { qualityGroup(it) }
    val hiddenTorrents = if (viaDebrid) 0 else all.count { it.isTorrent }
    val subtitle = episodeLine(request)
    var askFor by remember { mutableStateOf<Stream?>(null) }
    var askAuto by remember { mutableStateOf(false) }
    fun start(stream: Stream, auto: Boolean = false) {
        if (auto) model.tried.add(stream.identity)
        // Anime with its own player skips the question and the other app.
        val animeEngine = settings.animeEngine(request.meta)
        if (stream.url != null && animeEngine == null && settings.playerChoice == ProfileSettings.PLAYER_ASK) {
            askFor = stream
            askAuto = auto
        } else {
            val external = stream.url != null && animeEngine == null && settings.playerChoice == ProfileSettings.PLAYER_EXTERNAL
            // Chosen by hand, the list fades into the player's loading screen instead of being cut from it.
            if (auto || external) play(context, request, stream, subtitle, external = external, auto = auto)
            else com.morivia.tv.design.ScreenLeave.run(through = true) { play(context, request, stream, subtitle) }
        }
    }

    // Automatic start: wait for the add-ons' answers and start the first source that fits.
    // Autoplay modes start a source; so do the remembered link and, on the next episode, the same release group.
    val group = if (rules.binge) remember(request.videoId) { settings.bingeFor(request.meta.id) } else null
    val remembered = if (rules.reuseLast) remember(request.videoId) { settings.lastLink(request.videoId) } else null
    // In a watch party that shares its source, that one is started when this TV finds it too.
    val shared = AppGraph.party.title?.takeIf { it.videoId == request.videoId }?.hint
    val automatic = settings.autoplay != ProfileSettings.AUTOPLAY_MANUAL || (model.fromUpNext && group != null) || remembered != null || shared != null
    var autoPending by remember(request.videoId) { mutableStateOf(automatic && !model.autoplayHandled) }
    BackHandler(enabled = autoPending) {
        autoPending = false
        model.autoplayHandled = true
    }
    LaunchedEffect(request.videoId, autoPending) {
        if (!autoPending) return@LaunchedEffect
        fun begin(stream: Stream) {
            model.autoplayHandled = true
            autoPending = false
            start(stream, auto = true)
        }
        if (shared == null && remembered != null && remembered.identity !in model.tried && AppGraph.offers(remembered) && (remembered.url != null || AppGraph.torrentSources)) {
            begin(remembered)
            return@LaunchedEffect
        }
        val rule = runCatching { Regex(settings.autoplayRegex, RegexOption.IGNORE_CASE) }.getOrNull()
        var askedExact = false
        val began = System.currentTimeMillis()
        val deadline = began + settings.sourceWaitSeconds * 1000L
        while (true) {
            val held = if (AppGraph.debrid.resolving) AppGraph.debrid.cached else emptySet()
            val candidates = rules.sorted(
                model.answers.flatMap { it.streams }
                    .filter { it.plays(AppGraph.torrentSources) && AppGraph.offers(it) && rules.allows(it) && it.identity !in model.tried },
            ) { it }.sortedBy { held.isNotEmpty() && it.isTorrent && it.infoHash?.lowercase() !in held }
                .sortedBy { SourceHealth.shaky(it.addon) }
                .let { list -> rules.limited(list) { it } }
            val sameGroup = group?.let { key -> candidates.firstOrNull { "${it.addon}\n${it.bingeGroup}" == key } }
            val scoped = candidates.filter { rules.autoplayFrom(it) }
            val byMode = when (settings.autoplay) {
                ProfileSettings.AUTOPLAY_MATCH -> scoped.firstOrNull { s -> rule?.containsMatchIn("${s.name} ${s.description}") == true }
                ProfileSettings.AUTOPLAY_FIRST -> scoped.firstOrNull()
                else -> null
            }
            // The same release group gets a few seconds to answer before another source is taken.
            val groupWaitOver = group == null || !model.loading || System.currentTimeMillis() - began > GROUP_WAIT_MS
            val fromParty = shared?.let { hint ->
                model.answers.flatMap { it.streams }
                    .firstOrNull { it.plays(AppGraph.torrentSources) && AppGraph.offers(it) && it.identity !in model.tried && WatchParty.hintFor(it) == hint }
            }
            // The host's source is listed but its debrid service has not said yet that it holds it: that answer is
            // waited for (asked at once), rather than starting another source.
            val exactWaiting = shared != null && fromParty == null && System.currentTimeMillis() - began < PARTY_WAIT_MS &&
                shared !in AppGraph.debrid.checked && model.answers.any { a -> a.streams.any { WatchParty.hintFor(it) == shared } }
            if (exactWaiting && !askedExact) {
                askedExact = true
                launch { runCatching { AppGraph.debrid.checkCached(listOf(shared)) } }
            }
            // While add-ons are still answering, the party's source is waited for.
            // Joining a party never shows the list: when this TV does not have the host's exact source, the best
            // one it has starts instead.
            val pick = if (exactWaiting) null else fromParty ?: if (shared != null && model.loading) null else sameGroup ?: byMode.takeIf { groupWaitOver }
                ?: if (shared != null) candidates.firstOrNull() else null
            if (pick != null) {
                if (shared != null) android.util.Log.i("MoriviaParty", "join: exact=${pick === fromParty} all=${model.answers.sumOf { it.streams.size }} sameHint=${model.answers.flatMap { it.streams }.filter { WatchParty.hintFor(it) == shared }.map { "${it.plays(AppGraph.torrentSources)}/${AppGraph.offers(it)}/${it.identity in model.tried}" }} hintIsHash=${shared.length == 40}")
                begin(pick)
                return@LaunchedEffect
            }
            // A party's source is waited for while the add-ons still answer, past the usual wait; then this TV's best one starts.
            // Just after the app starts the debrid service may not be known yet, and nothing seems playable for a moment.
            val partyWaiting = shared != null && (model.loading || candidates.isEmpty() || exactWaiting) && System.currentTimeMillis() - began < PARTY_WAIT_MS
            if (!partyWaiting && (!model.loading || System.currentTimeMillis() > deadline)) {
                if (shared != null || model.partyOnly) android.util.Log.i("MoriviaParty", "join: shared=${shared != null} loading=${model.loading} candidates=${candidates.size}")
                if (shared != null) candidates.firstOrNull()?.let { begin(it); return@LaunchedEffect }
                model.autoplayHandled = true
                autoPending = false
                return@LaunchedEffect
            }
            delay(200)
        }
    }

    val hashes = if (AppGraph.debrid.resolving) all.mapNotNull { if (it.isTorrent) it.infoHash else it.debridLink?.second } else emptyList()
    val checking = AppGraph.debrid.canCheck && hashes.any { it.lowercase() !in AppGraph.debrid.checked }
    LaunchedEffect(request.videoId, hashes.size) {
        if (hashes.isNotEmpty()) AppGraph.debrid.checkCached(hashes)
    }
    // Turns the first torrent sources into links ahead of time, when the profile asks for it.
    val ahead = AppGraph.debrid.prepareCount
    LaunchedEffect(request.videoId, model.loading, ahead) {
        if (model.loading || ahead == 0 || !AppGraph.debrid.resolving) return@LaunchedEffect
        model.answers.flatMap { it.streams }.filter { it.isTorrent }.take(ahead).forEach {
            try {
                AppGraph.debrid.resolve(it, request.video)
            } catch (e: com.morivia.tv.data.DebridException) {
                // Not ready ahead of time: it is asked for again when the viewer picks it.
            }
        }
    }

    val firstRequester = remember { FocusRequester() }
    var focusedOnce by remember(request.videoId) { mutableStateOf(false) }
    var moved by remember(request.videoId) { mutableStateOf(false) }
    val list = rememberLazyListState()
    val lastMove = remember { longArrayOf(0L) }
    // Sources that come in after the page opened glide in softly instead of appearing at once.
    val listIn = remember(request.videoId) { androidx.compose.animation.core.Animatable(if (shown.isNotEmpty()) 1f else 0f) }
    LaunchedEffect(shown.isNotEmpty()) {
        if (shown.isNotEmpty() && listIn.value < 1f) {
            listIn.animateTo(1f, androidx.compose.animation.core.tween(com.morivia.tv.design.PAGE_FADE_MS, easing = androidx.compose.animation.core.FastOutSlowInEasing))
        }
    }
    // Coming back from the player, the source that was played has the focus; otherwise the first one.
    val focusAt = model.played?.let { shown.indexOf(it) }?.takeIf { it >= 0 } ?: 0
    // It keeps the focus, also after the cached ones have moved to the top, until a key is pressed.
    LaunchedEffect(shown.isNotEmpty(), cached.size) {
        if (shown.isNotEmpty() && (!focusedOnce || !moved)) {
            focusedOnce = true
            // The source above it stays in view, which shows that the list goes on upwards.
            // The list holds a heading before each group, so the row's place counts the headings above it.
            val at = focusAt + shown.take(focusAt + 1).map { qualityGroup(it) }.distinct().size
            list.scrollToItem((at - 1).coerceAtLeast(0))
            withFrameNanos { }
            runCatching { firstRequester.requestFocus() }
        }
    }
    // A key for each source that stays the same when the order changes.
    val seen = HashMap<String, Int>()
    val keys = shown.map { s ->
        val base = "${s.addon}/${s.url ?: s.externalUrl ?: s.ytId ?: s.infoHash}/${s.fileIdx}/${s.name}"
        val count = seen.getOrDefault(base, 0)
        seen[base] = count + 1
        "$base/$count"
    }

    Box(
        Modifier.fillMaxSize().onPreviewKeyEvent {
            if (it.key != Key.Back && it.type == KeyEventType.KeyDown) moved = true
            false
        },
    ) {
        val background = LocalMoriviaSurfaces.current.background
        // The page colour, the faded artwork and its shade are drawn once into one layer, so scrolling the
        // list redraws a single full-screen picture instead of three (the Streamer's GPU cannot keep up
        // with three at 60 frames a second).
        Box(Modifier.fillMaxSize().graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.background(background)) {
            val art = request.meta.background ?: request.meta.poster
            if (art != null) {
                AsyncImage(
                    model = art,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    alpha = 0.28f,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            Box(Modifier.fillMaxSize().background(startToEnd(0f to background, 0.7f to background.copy(alpha = 0.8f), 1f to background.copy(alpha = 0.4f))))
        }

        Column(Modifier.fillMaxSize().padding(start = 64.dp, end = 64.dp, top = 40.dp)) {
            BasicText(stringResource(R.string.streams_title), style = MoriviaText.Small.copy(color = MoriviaColors.TextTertiary))
            Spacer(Modifier.height(4.dp))
            BasicText(request.meta.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MoriviaText.Display.copy(color = Color.White))
            if (subtitle != null) {
                BasicText(subtitle, maxLines = 1, style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary))
            }
            Spacer(Modifier.height(18.dp))
            if ((answers.size > 1 && playable.isNotEmpty()) || filteredOut > 0) {
                val entry268 = androidx.compose.foundation.lazy.rememberLazyListState()
                LazyRow(state = entry268, modifier = Modifier.enterAtStart(entry268), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    item(ALL) {
                        SelectChip("${stringResource(R.string.streams_all)}  ${playable.size}", filter == ALL, { filter = ALL })
                    }
                    if (answers.size > 1) {
                        items(answers.filter { a -> a.streams.any { s -> playable.any { it === s } } }, key = { it.addon }) { a ->
                            SelectChip("${a.addon}  ${a.streams.count { s -> playable.any { it === s } }}", filter == a.addon, { filter = a.addon })
                        }
                    }
                    if (filteredOut > 0) {
                        item("filtered") {
                            SelectChip(stringResource(R.string.streams_filtered, filteredOut), showFiltered, { showFiltered = !showFiltered })
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
            }
            when {
                answers.isEmpty() -> Note(stringResource(R.string.streams_no_addons))
                // Until the debrid services have said which torrents they hold, an empty list only means "not yet".
                shown.isEmpty() && (model.loading || checking) -> Row(verticalAlignment = Alignment.CenterVertically) {
                    MoriviaSpinner(size = 24.dp)
                    Spacer(Modifier.width(14.dp))
                    Note(stringResource(R.string.streams_looking))
                }
                shown.isEmpty() -> Note(stringResource(R.string.streams_none))
                // The focused source rests at one height and the list glides under it, as on Home, so a held key
                // moves on in one even motion instead of catching up at the edge in jerks.
                else -> androidx.compose.runtime.CompositionLocalProvider(androidx.compose.foundation.gestures.LocalBringIntoViewSpec provides SourcesScrollSpec) { LazyColumn(
                    state = list,
                    // Scrolled, the sources fade out under the title instead of being cut in half by it. The fade
                    // needs a layer of its own, so it is only there while the list is scrolled.
                    modifier = Modifier
                        // A held or very quick key moves on at an even pace the scrolling can follow, never ahead of it.
                        .onPreviewKeyEvent { e ->
                            val k = e.nativeKeyEvent
                            if (k.action != android.view.KeyEvent.ACTION_DOWN) return@onPreviewKeyEvent false
                            if (k.keyCode != android.view.KeyEvent.KEYCODE_DPAD_DOWN && k.keyCode != android.view.KeyEvent.KEYCODE_DPAD_UP) return@onPreviewKeyEvent false
                            val now = k.eventTime
                            if (now - lastMove[0] < SOURCE_STEP_MS) true else { lastMove[0] = now; false }
                        }
                        .graphicsLayer {
                            alpha = listIn.value
                            translationY = (1f - listIn.value) * 24.dp.toPx()
                            compositingStrategy = if (list.canScrollBackward) CompositingStrategy.Offscreen else CompositingStrategy.Auto
                        }
                        .drawWithContent {
                            drawContent()
                            if (list.canScrollBackward) {
                                drawRect(
                                    androidx.compose.ui.graphics.Brush.verticalGradient(
                                        listOf(Color.Transparent, Color.Black),
                                        endY = SOURCE_FADE.toPx(),
                                    ),
                                    size = androidx.compose.ui.geometry.Size(size.width, SOURCE_FADE.toPx()),
                                    blendMode = androidx.compose.ui.graphics.BlendMode.DstIn,
                                )
                            }
                        },
                    contentPadding = PaddingValues(bottom = 48.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    // Each heading is an item of its own, so every source row stays the same, reusable size.
                    shown.forEachIndexed { index, stream ->
                        val group = qualityGroup(stream)
                        if (index == 0 || qualityGroup(shown[index - 1]) != group) {
                            item(key = "group/$group", contentType = "group") {
                                BasicText(
                                    QUALITY_GROUPS[group],
                                    style = MoriviaText.Title.copy(color = Color.White),
                                    modifier = Modifier.padding(top = if (index == 0) 0.dp else 12.dp),
                                )
                            }
                        }
                        item(key = keys[index], contentType = "source") {
                            StreamRow(
                                stream,
                                modifier = if (index == focusAt) Modifier.focusRequester(firstRequester) else Modifier,
                                onClick = { start(stream) },
                            )
                        }
                    }
                    if (model.loading) {
                        item("loading") {
                            Box(Modifier.fillMaxWidth().padding(12.dp), contentAlignment = Alignment.Center) { MoriviaSpinner(size = 24.dp) }
                        }
                    }
                    if (hiddenTorrents > 0) {
                        item("hidden") { Note(stringResource(R.string.streams_torrents_hidden, hiddenTorrents)) }
                    }
                } }
            }
            if (shown.isEmpty() && hiddenTorrents > 0 && !model.loading) {
                Spacer(Modifier.height(10.dp))
                Note(stringResource(R.string.streams_torrents_hidden, hiddenTorrents))
            }
        }
    }

    // From a watch party's Watch the list is never seen: Back from the player goes straight back to the party page.
    var started by remember(request.videoId) { mutableStateOf(false) }
    val playingNow = AppGraph.playing != null
    LaunchedEffect(playingNow) {
        if (playingNow) started = true else if (started && model.partyOnly) model.close()
    }
    if (autoPending || (model.partyOnly && started)) {
        // Joining a party's source, the list is never seen: the cover is whole, and the player comes in over it.
        AutoStartCover(solid = shared != null || model.partyOnly, onCancel = {
            autoPending = false
            model.autoplayHandled = true
        })
    }
    askFor?.let { stream ->
        ChoiceDialog(
            title = stringResource(R.string.streams_open_with),
            choices = listOfNotNull(
                Choice(ProfileSettings.PLAYER_INTERNAL, stringResource(R.string.playback_player_internal)),
                Choice(ProfileSettings.PLAYER_MPV, stringResource(R.string.playback_player_mpv)).takeIf { MpvEngine.supported },
                Choice(ProfileSettings.PLAYER_EXTERNAL, stringResource(R.string.playback_player_external)),
            ),
            selected = ProfileSettings.PLAYER_INTERNAL,
            onPick = {
                askFor = null
                play(context, request, stream, subtitle, external = it == ProfileSettings.PLAYER_EXTERNAL, auto = askAuto, mpv = it == ProfileSettings.PLAYER_MPV)
            },
            onDismiss = { askFor = null },
        )
    }
}

@Composable
private fun Note(text: String) {
    BasicText(text, style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary))
}

/** "S1 · E3 · Title" for an episode, or null for a movie. */
@Composable
private fun episodeLine(request: StreamRequest): String? {
    val video = request.video ?: return null
    return listOfNotNull(
        video.season?.let { if (it == 0) stringResource(R.string.detail_specials) else stringResource(R.string.detail_season, it) },
        video.episode?.let { stringResource(R.string.detail_episode, it) },
        video.title.takeIf { it.isNotBlank() },
    ).joinToString("  ·  ")
}

/** How long joining a party's title waits for the add-ons to find the host's source. */
private const val PARTY_WAIT_MS = 30_000L

/** Keeps the focused source near the top third of the list while it scrolls. */
private object SourcesScrollSpec : androidx.compose.foundation.gestures.BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float = offset - containerSize * SOURCE_REST
}

private const val SOURCE_REST = 0.3f
private const val SOURCE_STEP_MS = 120L

/** The headings of the source groups, in their order. */
private val QUALITY_GROUPS = listOf("4K", "1080p", "720p", "SD")

private fun qualityGroup(stream: Stream): Int = when (stream.quality) {
    "4K" -> 0
    "1080p" -> 1
    "720p" -> 2
    else -> 3
}

private fun play(
    context: Context,
    request: StreamRequest,
    stream: Stream,
    subtitle: String?,
    external: Boolean = false,
    auto: Boolean = false,
    mpv: Boolean? = null,
) {
    val link = when {
        stream.url != null && external -> {
            val resume = AppGraph.history.resumeMs(request.videoId)
            val handed = PlayRequest(stream, request.meta.name, subtitle, request.meta, request.video, startMs = resume)
            // The add-ons' subtitles go along, so the other app can show them too.
            AppGraph.scope.launch {
                val subtitles = async { ExternalPlayer.subtitlesFor(context, handed) }
                val segments = async { ExternalPlayer.segmentsFor(handed, AppGraph.history.resumeLengthMs(request.videoId)) }
                if (!ExternalPlayer.open(context, handed, resume, subtitles.await(), segments.await())) AppGraph.showNotice(R.string.notice_no_player_app)
            }
            return
        }
        stream.url != null || stream.isTorrent || stream.isUsenet -> {
            val resume = AppGraph.history.resumeMs(request.videoId)
            val length = AppGraph.history.resumeLengthMs(request.videoId)
            AppGraph.playing = PlayRequest(stream, request.meta.name, subtitle, request.meta, request.video, startMs = resume, startLengthMs = length, auto = auto, mpv = mpv)
            return
        }
        stream.ytId != null -> {
            AppGraph.trailerOthers = emptyList()
            AppGraph.trailer = stream.ytId
            return
        }
        else -> stream.externalUrl ?: return
    }
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, link.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

/** One source: a quality badge, the add-on's name for it and its details, and the size. */
@Composable
private fun StreamRow(stream: Stream, modifier: Modifier, onClick: () -> Unit) {
    val theme = LocalMoriviaTheme.current
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val ink = if (focused) MoriviaColors.InkDark else Color.White
    val soft = if (focused) MoriviaColors.InkDark.copy(alpha = 0.62f) else MoriviaColors.TextSecondary
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 72.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(if (focused) Color.White else LocalMoriviaSurfaces.current.cardRest)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .width(78.dp)
                .height(44.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(if (focused) theme.accent else MoriviaColors.GlassButton),
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                BasicText(stream.quality ?: kindBadge(stream.release.quality), style = MoriviaText.Body.copy(color = if (focused && theme.isLight) MoriviaColors.InkDark else Color.White))
                stream.hdr?.let {
                    BasicText(it, style = MoriviaText.Small.copy(color = if (focused && theme.isLight) MoriviaColors.InkDark else Color.White.copy(alpha = 0.8f)))
                }
            }
        }
        Spacer(Modifier.width(18.dp))
        Column(Modifier.weight(1f)) {
            val held = stream.isTorrent && AppGraph.debrid.resolving && stream.infoHash?.lowercase() in AppGraph.debrid.cached
            if (held) {
                BasicText(
                    stringResource(R.string.stream_cached),
                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(theme.accent).padding(horizontal = 8.dp, vertical = 1.dp),
                    style = MoriviaText.Small.copy(color = if (theme.isLight) MoriviaColors.InkDark else Color.White),
                )
                Spacer(Modifier.height(3.dp))
            }
            // Worked out once per source, not again on every frame a row scrolls in.
            val rules = AppGraph.settings.rules
            val resolving = AppGraph.debrid.resolving
            val title = remember(stream, rules, resolving) {
                (rules.nameOf(stream)?.let { listOf(it) } ?: listOf(stream.addon, stream.name.replace('\n', ' '), if (stream.isUsenet) "Usenet" else if (!stream.isTorrent) "" else if (resolving) "Debrid" else "P2P")).filter { it.isNotBlank() }.distinct().joinToString("  ·  ")
            }
            BasicText(
                title,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MoriviaText.Body.copy(color = ink),
            )
            val external = stringResource(R.string.streams_external)
            val details = remember(stream, rules, external) {
                if (stream.url == null && !stream.isTorrent && !stream.isUsenet) external else rules.detailsOf(stream) ?: stream.description
            }
            if (details.isNotBlank()) {
                BasicText(details, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MoriviaText.Small.copy(color = soft, textDirection = TextDirection.Content))
            }
        }
        stream.size?.let {
            Spacer(Modifier.width(18.dp))
            BasicText(it, style = MoriviaText.Small.copy(color = soft))
        }
    }
}

/**
 * Opens a YouTube video: the YouTube app for TV first, then any real app for the web link.
 * The link is a normal web address, because YouTube for TV closes on "vnd.youtube:" links.
 * The TV's placeholder app, which only says that nothing can open it, does not count.
 */
internal fun youTubeIntent(context: Context, id: String): Intent? {
    val link = "https://www.youtube.com/watch?v=$id".toUri()
    val candidates = listOf(
        Intent(Intent.ACTION_VIEW, link).setPackage("com.google.android.youtube.tv"),
        Intent(Intent.ACTION_VIEW, link),
    ).map { it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
    return candidates.firstOrNull { i ->
        context.packageManager.queryIntentActivities(i, 0)
            .any { it.activityInfo.packageName != "com.android.tv.frameworkpackagestubs" }
    }
}

/** Shown while Morivia waits for the first source that fits; the button shows the list instead. */
@Composable
private fun AutoStartCover(solid: Boolean = false, onCancel: () -> Unit) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    val backdrop = if (solid) com.morivia.tv.design.LocalMoriviaSurfaces.current.background else Color.Black.copy(alpha = 0.72f)
    Box(Modifier.fillMaxSize().background(backdrop), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            MoriviaSpinner(size = 40.dp)
            Spacer(Modifier.height(18.dp))
            BasicText(stringResource(R.string.streams_autoplay), style = MoriviaText.Heading.copy(color = Color.White))
            Spacer(Modifier.height(22.dp))
            CapsuleButton(stringResource(R.string.streams_autoplay_cancel), onClick = onCancel, modifier = Modifier.focusRequester(focus))
        }
    }
}

/**
 * With no resolution in its name, the badge names the kind of copy instead ("WEB", "BluRay"), so it never shows
 * an empty dash; only a source that says nothing of either has the dash.
 */
private fun kindBadge(quality: String): String = when (quality) {
    "BluRay REMUX" -> "REMUX"
    "WEB-DL", "WEBRip" -> "WEB"
    "HDRip", "HC HD-Rip" -> "HD"
    "DVDRip" -> "DVD"
    "HDTV" -> "TV"
    com.morivia.tv.data.Release.UNKNOWN -> "—"
    else -> quality
}

/** How far the list of sources fades out under the title once it is scrolled. */
private val SOURCE_FADE = 40.dp
