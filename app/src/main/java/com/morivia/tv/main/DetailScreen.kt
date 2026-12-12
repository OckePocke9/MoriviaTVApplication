package com.morivia.tv.main

import com.morivia.tv.design.focusMotion
import com.morivia.tv.design.focusZoom
import androidx.activity.compose.BackHandler
import com.morivia.tv.design.PictureCrossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.request.transformations
import coil3.request.ImageRequest
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalLayoutDirection
import com.morivia.tv.design.joinFacts
import com.morivia.tv.AppGraph
import com.morivia.tv.data.SiteRating
import kotlinx.coroutines.delay
import com.morivia.tv.R
import androidx.compose.ui.draw.blur
import com.morivia.tv.data.toPreview
import com.morivia.tv.design.Choice
import com.morivia.tv.design.ChoiceDialog
import androidx.compose.foundation.combinedClickable
import com.morivia.tv.data.MetaDetail
import com.morivia.tv.data.Video
import com.morivia.tv.data.ProfileSettings
import com.morivia.tv.data.TitleComment
import com.morivia.tv.data.TraktPublic
import androidx.compose.foundation.horizontalScroll
import com.morivia.tv.design.CapsuleButton
import com.morivia.tv.design.LocalMoriviaSurfaces
import com.morivia.tv.design.LocalMoriviaTheme
import com.morivia.tv.design.MoriviaColors
import com.morivia.tv.design.MoriviaDialog
import com.morivia.tv.design.MoriviaSpinner
import com.morivia.tv.design.MoriviaText
import com.morivia.tv.design.SelectChip
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Locale

/** A title's page: backdrop, logo, facts, buttons, seasons and episodes, cast and crew. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DetailScreen() {
    val model = AppGraph.detail
    val meta = model.meta ?: return
    BackHandler { AppGraph.trail.back() }

    val extras = model.extras
    // The card that had focus, so coming back from a person or a related title lands on it again.
    val focusKey = rememberSaveable { mutableStateOf("") }
    val memory = remember { FocusMemory(focusKey, focusKey.value) }
    var anyFocus by remember { mutableStateOf(false) }

    val listState = rememberLazyListState()
    // Coming back to a card further down, the page must not pull itself to the top.
    var topFocused by remember { mutableStateOf(memory.restore.isEmpty()) }
    val rowSpec = LocalBringIntoViewSpec.current
    val listSpec = remember(listState) { HomeScrollSpec(listState) { topFocused } }
    val playRequester = remember { FocusRequester() }
    LaunchedEffect(meta.id) {
        // Back from another page: wait for the card to take focus again before falling back to Play.
        if (memory.restore.isNotEmpty()) delay(600)
        if (memory.restore.isEmpty() || !anyFocus) runCatching { playRequester.requestFocus() }
    }
    var reading by remember { mutableStateOf(false) }

    val settings = AppGraph.settings
    val online = meta.id.startsWith("tt")
    // "More like this": TMDB's list comes with the rest of TMDB's details; Trakt's and Simkl's are asked for here.
    val similarSource = AppGraph.similarSource
    var related by remember(meta.id, similarSource) { mutableStateOf(AppGraph.knownRelated(similarSource, meta.type, meta.id)) }
    LaunchedEffect(meta.id, similarSource) {
        if (online && similarSource != ProfileSettings.SIMILAR_TMDB) related = AppGraph.related(similarSource, meta.type, meta.id)
    }
    val similar = if (similarSource == ProfileSettings.SIMILAR_TMDB) extras?.similar.orEmpty() else related
    var comments by remember(meta.id) { mutableStateOf<List<TitleComment>>(emptyList()) }
    val showComments = AppGraph.sources.traktComments
    LaunchedEffect(meta.id, showComments) { comments = if (showComments) TraktPublic.comments(meta.type, meta.id).orEmpty() else emptyList() }
    var rated by remember { mutableStateOf(false) }

    val seasons = meta.seasons
    var season by rememberSaveable(meta.id) { mutableIntStateOf(-1) }
    // Until a season is picked, show the one with the episode Play would start: in progress, else the first not watched.
    val startVideo = remember(meta.id, meta.videos.size) {
        val history = AppGraph.history
        val current = history.currentFor(meta.id)
        (meta.videos.firstOrNull { it.id == current?.videoId }
            ?: meta.videos.firstOrNull { (it.season ?: 1) > 0 && !history.isWatched(it.id) })
    }
    val startSeason = startVideo?.season
    val shownSeason = if (season in seasons) season else startSeason?.takeIf { it in seasons }
        ?: seasons.firstOrNull { it != 0 } ?: seasons.firstOrNull()

    LaunchedEffect(meta.id, shownSeason, extras?.tmdbId) { if (shownSeason != null) model.loadSeason(shownSeason) }

    Box(
        Modifier.fillMaxSize().background(LocalMoriviaSurfaces.current.background).onFocusChanged { anyFocus = it.hasFocus },
    ) {
        DetailBackdrop(meta.background ?: meta.poster)
        CompositionLocalProvider(LocalBringIntoViewSpec provides listSpec) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 48.dp),
                verticalArrangement = Arrangement.spacedBy(30.dp),
            ) {
                item("top") {
                    DetailTop(
                        meta = meta,
                        playRequester = playRequester,
                        onFocusChange = { topFocused = it },
                        onRead = { reading = true },
                    )
                }
                if (shownSeason != null) {
                    item("seasons") {
                        CompositionLocalProvider(LocalBringIntoViewSpec provides rowSpec) {
                            SeasonRow(
                                seasons, shownSeason, extras?.seasonPosters.orEmpty(), meta.poster,
                                onRatings = if (online && TraktPublic.available) ({ rated = true }) else null,
                            ) { season = it }
                        }
                    }
                    item("episodes/$shownSeason") {
                        CompositionLocalProvider(LocalBringIntoViewSpec provides rowSpec) {
                            EpisodeRow(meta, meta.videos.filter { it.season == shownSeason }, startVideo?.id)
                        }
                    }
                }
                val hidden = AppGraph.settings.hiddenDetail
                val credits = if ("cast" in hidden) emptyList() else extras?.people.orEmpty()
                val names = if (credits.isEmpty() && "cast" !in hidden) people(meta) else emptyList()
                if (credits.isNotEmpty()) {
                    item("credits") {
                        CompositionLocalProvider(LocalBringIntoViewSpec provides rowSpec) { CreditsRow(credits, memory) }
                    }
                }
                if (names.isNotEmpty()) {
                    item("cast") {
                        CompositionLocalProvider(LocalBringIntoViewSpec provides rowSpec) { CastRow(names) }
                    }
                }
                if (extras != null && extras.collection.size > 1 && "collection" !in hidden) {
                    item("collection") {
                        CompositionLocalProvider(LocalBringIntoViewSpec provides rowSpec) {
                            TitleRow(extras.collectionName.orEmpty(), "collection", extras.collection, memory)
                        }
                    }
                }
                if (meta.trailers.size > 1 && "trailers" !in hidden) {
                    item("trailers") {
                        CompositionLocalProvider(LocalBringIntoViewSpec provides rowSpec) { TrailersRow(meta.trailers.take(12), memory) }
                    }
                }
                if (similar.isNotEmpty() && "similar" !in hidden) {
                    item("similar") {
                        CompositionLocalProvider(LocalBringIntoViewSpec provides rowSpec) {
                            TitleRow(stringResource(R.string.detail_similar), "similar", similar, memory)
                        }
                    }
                }
                if (comments.isNotEmpty() && "comments" !in hidden) {
                    item("comments") {
                        CompositionLocalProvider(LocalBringIntoViewSpec provides rowSpec) { CommentsRow(comments) }
                    }
                }
                if (extras != null && extras.companies.isNotEmpty() && "companies" !in hidden) {
                    item("companies") {
                        CompositionLocalProvider(LocalBringIntoViewSpec provides rowSpec) { CompanyRow(extras.companies, memory) }
                    }
                }
                if (meta.source.isNotBlank()) {
                    item("source") {
                        BasicText(
                            stringResource(R.string.detail_source, meta.source),
                            modifier = Modifier.padding(start = 64.dp),
                            style = MoriviaText.Small.copy(color = MoriviaColors.TextTertiary),
                        )
                    }
                }
            }
        }
        if (model.loading) {
            MoriviaSpinner(Modifier.align(Alignment.TopEnd).padding(32.dp), size = 26.dp)
        }
    }

    if (reading) ReadMoreDialog(meta) { reading = false }
    if (rated) EpisodeRatingsDialog(meta) { rated = false }
}

@Composable
private fun DetailBackdrop(image: String?) {
    val background = LocalMoriviaSurfaces.current.background
    val context = LocalContext.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    // The shading is painted into the picture (see HeroShade): as two overlays it cost
    // a Google TV Streamer's GPU a third of its frames on this page.
    val shade = remember(background, rtl) {
        HeroShade(
            background.toArgb(),
            bottomAlpha = 1f,
            rtl = rtl,
            across = listOf(0f to 1f, 0.45f to 0.75f, 1f to 0f),
            keepTop = false,
        )
    }
    Box(Modifier.fillMaxWidth().height(540.dp)) {
        PictureCrossfade(image, Modifier.fillMaxSize(), durationMs = 300) { url ->
            if (url != null) {
                val request = remember(url, shade) { ImageRequest.Builder(context).data(url).transformations(shade).build() }
                AsyncImage(model = request, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
        }
    }
}

@Composable
private fun DetailTop(
    meta: MetaDetail,
    playRequester: FocusRequester,
    onFocusChange: (Boolean) -> Unit,
    onRead: () -> Unit,
) {
    val context = LocalContext.current
    Column(
        Modifier.fillMaxWidth().heightIn(min = 470.dp).padding(start = 64.dp, top = 40.dp),
        verticalArrangement = Arrangement.Bottom,
    ) {
        var logoFailed by remember(meta.logo) { mutableStateOf(meta.logo == null) }
        if (!logoFailed) {
            AsyncImage(
                model = meta.logo,
                contentDescription = meta.name,
                contentScale = ContentScale.Fit,
                alignment = Alignment.BottomStart,
                onError = { logoFailed = true },
                modifier = Modifier.size(width = 400.dp, height = 120.dp),
            )
        } else {
            BasicText(
                meta.name,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.width(600.dp),
                style = MoriviaText.Display.copy(color = Color.White, fontSize = 38.sp, lineHeight = 44.sp),
            )
        }
        Spacer(Modifier.height(16.dp))
        var found by remember(meta.id) { mutableStateOf<List<SiteRating>>(emptyList()) }
        val rated = AppGraph.mdblist.showsRatings
        LaunchedEffect(meta.id, rated) { found = if (rated) AppGraph.mdblist.ratings(meta.id, meta.type == "movie") else emptyList() }
        // The sites switched off in Settings → Integrations → MDBList are left out.
        val ratings = AppGraph.mdblist.shown(found)
        val facts = buildList {
            add(typeLabel(meta.type, plural = false))
            meta.releaseInfo?.let(::add)
            meta.runtime?.let(::add)
            meta.ageRating?.let(::add)
            if (meta.genres.isNotEmpty()) add(meta.genres.take(3).joinToString(", "))
            statusLabel(meta.status)?.let(::add)
            // The row of site ratings below already says IMDb's; two numbers for it would disagree.
            if (!rated || ratings.none { it.site == "IMDb" }) meta.imdbRating?.let { add("★ $it") }
        }
        BasicText(joinFacts(facts), style = MoriviaText.Body.copy(color = Color.White.copy(alpha = 0.85f)))
        seriesProgress(meta)?.let {
            Spacer(Modifier.height(6.dp))
            BasicText(it, style = MoriviaText.Body.copy(color = LocalMoriviaTheme.current.accent))
        }
        if (rated && ratings.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            BasicText(
                ratings.joinToString("    ") { "${it.site} ${it.text}" },
                style = MoriviaText.Small.copy(color = MoriviaColors.TextSecondary),
            )
        }
        if (meta.description != null) {
            Spacer(Modifier.height(10.dp))
            BasicText(
                meta.description,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.width(560.dp),
                style = MoriviaText.Content.copy(color = MoriviaColors.TextSecondary, lineHeight = 20.sp),
            )
        }
        Spacer(Modifier.height(22.dp))
        Row(
            Modifier.onFocusChanged { onFocusChange(it.hasFocus) }.keepSideways().horizontalScroll(rememberScrollState()).padding(vertical = 4.dp).padding(end = 48.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            val history = AppGraph.history
            var saving by remember(meta.id) { mutableStateOf(false) }
            // With Trakt, Simkl or MDBList connected the title may be saved there and not here; the button says so.
            var savedThere by remember(meta.id) { mutableStateOf(false) }
            LaunchedEffect(meta.id, saving) {
                if (saving) return@LaunchedEffect
                savedThere = AppGraph.trackSources.any { service ->
                    val list = if (service === AppGraph.simkl) "plantowatch" else com.morivia.tv.data.WATCHLIST
                    runCatching { service.items(list).any { it.id == meta.id } }.getOrDefault(false)
                }
            }
            // Play goes on with what is in progress, else the first aired episode not yet watched. An episode that has
            // not aired yet has no sources, so with every aired one watched Play starts the series over.
            val current = history.currentFor(meta.id)
            val today = remember { SimpleDateFormat("yyyy-MM-dd", Locale.US).format(java.util.Date()) }
            val regular = meta.videos.filter { (it.season ?: 1) > 0 && (it.released?.take(10)?.let { day -> day <= today } ?: true) }
            val target = if (meta.type == "movie") {
                null
            } else {
                meta.videos.firstOrNull { it.id == current?.videoId }
                    ?: regular.firstOrNull { !history.isWatched(it.id) }
                    ?: regular.firstOrNull()
                    ?: meta.videos.firstOrNull()
            }
            val verb = stringResource(if (current != null && !current.isNextUp) R.string.detail_resume else R.string.detail_play)
            val episode = if (current != null && target?.season != null && target.episode != null) {
                "  " + stringResource(R.string.continue_episode, target.season, target.episode)
            } else {
                ""
            }
            CapsuleButton(
                verb + episode,
                onClick = { AppGraph.streams.open(meta, target) },
                primary = true,
                modifier = Modifier.focusRequester(playRequester),
            )
            meta.trailers.firstOrNull()?.let { trailer ->
                CapsuleButton(
                    stringResource(R.string.detail_trailer),
                    onClick = { AppGraph.playTrailers(listOf(trailer) + meta.trailers) },
                )
            }
            CapsuleButton(
                stringResource(
                    when {
                        history.inLibrary(meta.id) && AppGraph.trackSources.isEmpty() -> R.string.library_remove
                        history.inLibrary(meta.id) || savedThere -> R.string.library_saved
                        else -> R.string.library_add
                    },
                ),
                onClick = { if (AppGraph.trackSources.isEmpty()) history.toggleLibrary(meta.toPreview()) else saving = true },
            )
            if (saving) SaveDialog(meta.toPreview()) { saving = false }
            if (meta.videos.isEmpty() || meta.type == "movie") {
                val seen = history.isWatched(meta.id)
                CapsuleButton(
                    stringResource(if (seen) R.string.watched_unmark else R.string.watched_mark),
                    onClick = { history.setWatched(meta, listOf(null), !seen) },
                )
            }
            var rating by remember(meta.id) { mutableStateOf(false) }
            val stars = history.rating(meta.id)
            CapsuleButton(stars?.let { "★ $it" } ?: stringResource(R.string.detail_rate), onClick = { rating = true })
            if (rating) {
                RateDialog(
                    meta.name,
                    stars,
                    onRate = {
                        rating = false
                        AppGraph.rate(meta.toPreview(), it)
                    },
                    onDismiss = { rating = false },
                )
            }
            if (meta.description != null || meta.awards != null) {
                CapsuleButton(stringResource(R.string.detail_more), onClick = onRead)
            }
        }
    }
}

@Composable
private fun SeasonRow(
    seasons: List<Int>,
    selected: Int,
    posters: Map<Int, String>,
    fallback: String?,
    onRatings: (() -> Unit)?,
    onSelect: (Int) -> Unit,
) {
    Column {
        BasicText(
            stringResource(R.string.detail_episodes),
            modifier = Modifier.padding(start = 64.dp, bottom = 12.dp),
            style = MoriviaText.RowTitle.copy(color = Color.White),
        )
        // Coming into the row from above or below lands on the season shown, not the nearest chip.
        val shown = remember { androidx.compose.ui.focus.FocusRequester() }
        LazyRow(
            modifier = Modifier.keepSideways().focusRestorer(shown),
            contentPadding = PaddingValues(horizontal = 64.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(seasons, key = { it }) { s ->
                val chip = if (s == selected) Modifier.focusRequester(shown) else Modifier
                val label = if (s == 0) stringResource(R.string.detail_specials) else stringResource(R.string.detail_season, s)
                if (posters.isEmpty()) {
                    SelectChip(label, selected = s == selected, onClick = { onSelect(s) }, modifier = chip)
                } else {
                    Column(Modifier.width(112.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        AsyncImage(
                            model = posters[s] ?: fallback,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(width = 96.dp, height = 144.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(LocalMoriviaSurfaces.current.cardRest),
                        )
                        Spacer(Modifier.height(8.dp))
                        SelectChip(label, selected = s == selected, onClick = { onSelect(s) }, modifier = chip)
                    }
                }
            }
            if (onRatings != null) {
                item("ratings") {
                    Row {
                        Spacer(Modifier.width(18.dp))
                        SelectChip(stringResource(R.string.ratings_title), selected = false, onClick = onRatings)
                    }
                }
            }
        }
    }
}


@Composable
private fun EpisodeRow(meta: MetaDetail, episodes: List<Video>, startId: String?) {
    // Opens on the episode Play would start, so it is in view.
    val state = androidx.compose.foundation.lazy.rememberLazyListState(
        initialFirstVisibleItemIndex = episodes.indexOfFirst { it.id == startId }.coerceAtLeast(0),
    )
    LazyRow(
        state = state,
        modifier = Modifier.keepSideways(),
        contentPadding = PaddingValues(horizontal = 64.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        items(episodes, key = { it.id }) { EpisodeCard(meta, it) { AppGraph.streams.open(meta, it) } }
    }
}

@Composable
@OptIn(ExperimentalFoundationApi::class)
private fun EpisodeCard(meta: MetaDetail, video: Video, onClick: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val history = AppGraph.history
    val seen = history.isWatched(video.id)
    val entry = history.entry(video.id)
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val scale by animateFloatAsState(focusZoom(focused, 1.06f), focusMotion(), label = "episodeScale")
    val shape = RoundedCornerShape(12.dp)
    Column(Modifier.width(232.dp)) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .graphicsLayer { scaleX = scale; scaleY = scale }
                .clip(shape)
                .background(LocalMoriviaSurfaces.current.cardRest)
                .border(2.dp, if (focused) Color.White else Color.Transparent, shape)
                .combinedClickable(interactionSource = interaction, indication = null, onLongClick = { menu = true }, onClick = onClick),
        ) {
            // An episode not shown yet often has no picture, or one that does not load: the series picture stands in.
            var stillFailed by remember(video.id) { mutableStateOf(false) }
            val picture = video.thumbnail?.takeUnless { stillFailed } ?: meta.background
            if (picture != null) {
                // Hidden until watched, when the viewer has asked to avoid spoilers.
                val hide = if (AppGraph.settings.blurUnwatched && !seen) Modifier.blur(18.dp) else Modifier
                AsyncImage(
                    model = picture,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize().then(hide),
                    onError = { if (picture == video.thumbnail) stillFailed = true },
                )
            }
            if (seen) ArtBadge(stringResource(R.string.watched_badge), Modifier.align(Alignment.TopEnd).padding(8.dp))
            if (entry != null && !entry.isNextUp) WatchBar(entry.fraction, Modifier.align(Alignment.BottomCenter).padding(8.dp))
        }
        Spacer(Modifier.height(10.dp))
        val number = video.episode?.let { stringResource(R.string.detail_episode, it) }
        BasicText(
            listOfNotNull(number, video.title.takeIf { it.isNotBlank() }).joinToString("  ·  "),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MoriviaText.Body.copy(color = if (focused) Color.White else MoriviaColors.TextSecondary),
        )
        val facts = listOfNotNull(formatDate(video.released), video.rating?.let { "★ " + String.format(java.util.Locale.ROOT, "%.1f", it) })
        if (facts.isNotEmpty()) {
            BasicText(facts.joinToString("  ·  "), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MoriviaText.Small.copy(color = MoriviaColors.TextTertiary))
        }
    }
    if (menu) EpisodeMenu(meta, video, onPlay = onClick) { menu = false }
}

/** One person on the page: a name and everything they did, such as Director and Writer. */
private data class Person(val name: String, val roles: List<Int>)

/** One card per person, in the order they first appear; someone who both directed and wrote shows once. */
private fun people(meta: MetaDetail): List<Person> {
    val roles = LinkedHashMap<String, MutableList<Int>>()
    fun add(name: String, role: Int) {
        val list = roles.getOrPut(name.trim()) { mutableListOf() }
        if (role !in list) list += role
    }
    meta.directors.forEach { add(it, R.string.detail_director) }
    meta.writers.forEach { add(it, R.string.detail_writer) }
    meta.cast.forEach { add(it, R.string.detail_actor) }
    return roles.filterKeys { it.isNotBlank() }.map { (name, list) -> Person(name, list) }
}

@Composable
private fun CastRow(people: List<Person>) {
    Column {
        BasicText(
            stringResource(R.string.detail_cast),
            modifier = Modifier.padding(start = 64.dp, bottom = 12.dp),
            style = MoriviaText.RowTitle.copy(color = Color.White),
        )
        LazyRow(
            modifier = Modifier.keepSideways(),
            contentPadding = PaddingValues(horizontal = 64.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            items(people, key = { it.name }) { PersonCard(it) }
        }
    }
}

/** A round glass badge with initials; opening it searches for the person's name. */
@Composable
private fun PersonCard(person: Person) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val initials = person.name.split(' ').filter { it.isNotBlank() }.take(2).joinToString("") { it.take(1).uppercase() }
    Column(
        Modifier
            .width(124.dp)
            .clickable(interactionSource = interaction, indication = null) { searchFor(person.name) },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier
                .size(96.dp)
                .clip(CircleShape)
                .background(if (focused) Color.White else MoriviaColors.GlassButton),
            contentAlignment = Alignment.Center,
        ) {
            BasicText(initials, style = MoriviaText.Title.copy(color = if (focused) MoriviaColors.InkDark else Color.White))
        }
        Spacer(Modifier.height(10.dp))
        BasicText(
            person.name,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            style = MoriviaText.Small.copy(color = if (focused) Color.White else MoriviaColors.TextSecondary, textAlign = TextAlign.Center),
        )
        BasicText(person.roles.map { stringResource(it) }.joinToString(", "), maxLines = 1, style = MoriviaText.Small.copy(color = MoriviaColors.TextTertiary))
    }
}

/** Leaves the title page and shows what the add-ons find for a name. */
private fun searchFor(name: String) {
    AppGraph.trail.clear()
    AppGraph.seeAll = null
    AppGraph.search.type(name)
    AppGraph.search.submit()
    AppGraph.mainTab = MainTab.SEARCH.name
}

@Composable
private fun ReadMoreDialog(meta: MetaDetail, onDismiss: () -> Unit) {
    val close = remember { FocusRequester() }
    MoriviaDialog(onDismiss = onDismiss, width = 680.dp) {
        LaunchedEffect(Unit) { runCatching { close.requestFocus() } }
        BasicText(meta.name, style = MoriviaText.Title.copy(color = Color.White))
        Spacer(Modifier.height(14.dp))
        ScrollArea(Modifier.fillMaxWidth().heightIn(max = 300.dp)) {
            meta.description?.let {
                BasicText(it, style = MoriviaText.Content.copy(color = MoriviaColors.TextSecondary, lineHeight = 21.sp))
            }
            meta.awards?.let { Fact(stringResource(R.string.detail_awards), it) }
            meta.country?.let { Fact(stringResource(R.string.detail_country), it) }
        }
        Spacer(Modifier.height(22.dp))
        CapsuleButton(stringResource(R.string.addons_close), onClick = onDismiss, modifier = Modifier.focusRequester(close))
    }
}

@Composable
private fun Fact(label: String, value: String) {
    Spacer(Modifier.height(14.dp))
    BasicText(label, style = MoriviaText.Small.copy(color = MoriviaColors.TextTertiary))
    BasicText(value, style = MoriviaText.Body.copy(color = Color.White))
}

/**
 * Where the viewer stands in a series they have started: how many aired episodes are left, or, when
 * all are watched, the day the next one comes. Null for films and series not started yet.
 */
@Composable
private fun seriesProgress(meta: MetaDetail): String? {
    if (meta.type != "series") return null
    val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(java.util.Date())
    val episodes = meta.videos.filter { (it.season ?: 0) > 0 }
    if (episodes.none { AppGraph.history.isWatched(it.id) }) return null
    val aired = episodes.filter { v -> v.released?.take(10)?.let { it <= today } == true }
    val left = aired.count { !AppGraph.history.isWatched(it.id) }
    if (left > 0) return stringResource(R.string.detail_episodes_left, left)
    val next = episodes.filter { v -> v.released?.take(10)?.let { it > today } == true }.minByOrNull { it.released!! }
    return formatDate(next?.released?.take(10))?.let { stringResource(R.string.detail_next_episode, it) }
}

/** "2008-01-21" as the device's own medium date, such as "21 Jan 2008". */
private fun formatDate(day: String?): String? {
    if (day == null || day.length < 10) return null
    return runCatching {
        val parsed = SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(day) ?: return null
        DateFormat.getDateInstance(DateFormat.MEDIUM).format(parsed)
    }.getOrNull()
}


/** Long press on an episode: play it, or mark it, its season or the episodes before it. */
@Composable
private fun EpisodeMenu(meta: MetaDetail, video: Video, onPlay: () -> Unit, onDismiss: () -> Unit) {
    val history = AppGraph.history
    val seen = history.isWatched(video.id)
    val season = meta.videos.filter { it.season == video.season }.sortedBy { it.episode ?: 0 }
    var comments by remember { mutableStateOf(false) }
    if (comments) {
        EpisodeCommentsDialog(meta, video) {
            comments = false
            onDismiss()
        }
        return
    }
    ChoiceDialog(
        video.title.ifBlank { meta.name },
        buildList {
            add(Choice("play", stringResource(R.string.detail_play)))
            add(Choice("manual", stringResource(R.string.continue_manual)))
            add(Choice("mark", stringResource(if (seen) R.string.watched_unmark else R.string.watched_mark)))
            add(Choice("season", stringResource(R.string.watched_season)))
            add(Choice("unseason", stringResource(R.string.watched_season_clear)))
            add(Choice("previous", stringResource(R.string.watched_previous)))
            if (meta.id.startsWith("tt") && TraktPublic.available && AppGraph.sources.traktComments && video.season != null) {
                add(Choice("comments", stringResource(R.string.detail_comments)))
            }
        },
        "",
        onPick = { picked ->
            if (picked == "comments") {
                comments = true
                return@ChoiceDialog
            }
            onDismiss()
            when (picked) {
                "play" -> onPlay()
                "manual" -> {
                    onPlay()
                    AppGraph.streams.autoplayHandled = true
                }
                "unseason" -> history.setWatched(meta, season, false)
                "mark" -> history.setWatched(meta, listOf(video), !seen)
                "season" -> history.setWatched(meta, season, true)
                "previous" -> history.setWatched(
                    meta,
                    meta.videos.filter { (it.season ?: 0) > 0 }
                        .sortedWith(compareBy({ it.season ?: 0 }, { it.episode ?: 0 }))
                        .takeWhile { it.id != video.id },
                    true,
                )
            }
        },
        onDismiss = onDismiss,
    )
}

/** A series' state from the add-on or TMDB, in the app's language; unknown words are shown as they come. */
@Composable
private fun statusLabel(raw: String?): String? {
    val id = when (raw?.trim()?.lowercase()) {
        null, "" -> return null
        "continuing", "returning series", "running", "airing" -> R.string.status_running
        "ended" -> R.string.status_ended
        "canceled", "cancelled" -> R.string.status_canceled
        "in production" -> R.string.status_in_production
        "planned", "upcoming", "pilot" -> R.string.status_planned
        else -> return raw
    }
    return stringResource(id)
}
