package com.morivia.tv.main

import com.morivia.tv.design.focusMotion
import com.morivia.tv.design.focusZoom
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.morivia.tv.AppGraph
import com.morivia.tv.R
import com.morivia.tv.data.MetaDetail
import com.morivia.tv.data.TitleComment
import com.morivia.tv.data.TraktPublic
import com.morivia.tv.data.Video
import com.morivia.tv.design.joinFacts
import com.morivia.tv.design.CapsuleButton
import com.morivia.tv.design.LocalMoriviaSurfaces
import com.morivia.tv.design.LocalMoriviaTheme
import com.morivia.tv.design.MoriviaColors
import com.morivia.tv.design.MoriviaDialog
import com.morivia.tv.design.MoriviaSpinner
import com.morivia.tv.design.MoriviaText
import com.morivia.tv.design.SelectChip
import kotlinx.coroutines.launch
import java.util.Locale

/** Content that may be larger than its box: the remote's arrows scroll it, and leave it at the edges. */
@Composable
internal fun ScrollArea(modifier: Modifier = Modifier, sideways: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    val down = rememberScrollState()
    val across = rememberScrollState()
    val scope = rememberCoroutineScope()
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val scrollable = down.maxValue in 1 until Int.MAX_VALUE || (sideways && across.maxValue in 1 until Int.MAX_VALUE)
    val shape = RoundedCornerShape(14.dp)
    // Right-to-left languages scroll sideways from the right.
    val forward = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -180f else 180f
    Column(
        modifier
            .onKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) return@onKeyEvent false
                val (state, step) = when (e.key) {
                    Key.DirectionDown -> down to 180f
                    Key.DirectionUp -> down to -180f
                    Key.DirectionRight -> (if (sideways) across else return@onKeyEvent false) to forward
                    Key.DirectionLeft -> (if (sideways) across else return@onKeyEvent false) to -forward
                    else -> return@onKeyEvent false
                }
                val room = if (step > 0) state.value < state.maxValue else state.value > 0
                if (room) scope.launch { state.animateScrollBy(step) }
                room
            }
            .border(1.dp, if (focused && scrollable) Color.White.copy(alpha = 0.35f) else Color.Transparent, shape)
            .focusable(interactionSource = interaction)
            .padding(10.dp)
            .verticalScroll(down)
            .then(if (sideways) Modifier.horizontalScroll(across) else Modifier),
        content = content,
    )
}

/** Ten numbers to score a title with. */
@Composable
internal fun RateDialog(name: String, current: Int?, onRate: (Int?) -> Unit, onDismiss: () -> Unit) {
    val theme = LocalMoriviaTheme.current
    val start = remember { FocusRequester() }
    var pointed by remember { mutableIntStateOf(current ?: 7) }
    MoriviaDialog(onDismiss = onDismiss, width = 640.dp) {
        LaunchedEffect(Unit) { runCatching { start.requestFocus() } }
        BasicText(name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MoriviaText.Title.copy(color = Color.White))
        Spacer(Modifier.height(6.dp))
        BasicText("★ $pointed / 10", style = MoriviaText.Heading.copy(color = theme.accent))
        Spacer(Modifier.height(18.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (stars in 1..10) {
                val interaction = remember { MutableInteractionSource() }
                val focused by interaction.collectIsFocusedAsState()
                val fill = when {
                    focused -> Color.White
                    stars <= pointed -> theme.accent
                    else -> MoriviaColors.GlassButton
                }
                Box(
                    Modifier
                        .then(if (stars == (current ?: 7)) Modifier.focusRequester(start) else Modifier)
                        .onFocusChanged { if (it.isFocused) pointed = stars }
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(fill)
                        .clickable(interactionSource = interaction, indication = null) { onRate(stars) },
                    contentAlignment = Alignment.Center,
                ) {
                    val ink = if (focused || (stars <= pointed && theme.isLight)) MoriviaColors.InkDark else Color.White
                    BasicText("$stars", style = MoriviaText.Body.copy(color = ink))
                }
            }
        }
        if (current != null) {
            Spacer(Modifier.height(20.dp))
            CapsuleButton(stringResource(R.string.rate_remove), onClick = { onRate(null) })
        }
    }
}

/** Comments and reviews as cards; one with spoilers keeps its text to itself until opened. */
@Composable
internal fun CommentsRow(comments: List<TitleComment>) {
    var open by remember { mutableStateOf<TitleComment?>(null) }
    Column {
        BasicText(
            stringResource(R.string.detail_comments),
            modifier = Modifier.padding(start = 64.dp, bottom = 12.dp),
            style = MoriviaText.RowTitle.copy(color = Color.White),
        )
        val sideways = androidx.compose.foundation.lazy.rememberLazyListState()
        LazyRow(
            state = sideways,
            modifier = Modifier.keepSideways(sideways),
            contentPadding = PaddingValues(horizontal = 64.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            items(comments, key = { it.id }) { comment ->
                val interaction = remember { MutableInteractionSource() }
                val focused by interaction.collectIsFocusedAsState()
                val scale by animateFloatAsState(focusZoom(focused, 1.05f), focusMotion(), label = "commentScale")
                val shape = RoundedCornerShape(14.dp)
                Column(
                    Modifier
                        .size(width = 300.dp, height = 140.dp)
                        .graphicsLayer { scaleX = scale; scaleY = scale }
                        .clip(shape)
                        .background(LocalMoriviaSurfaces.current.cardRest)
                        .border(2.dp, if (focused) Color.White else Color.Transparent, shape)
                        .clickable(interactionSource = interaction, indication = null) { open = comment }
                        .padding(16.dp),
                ) {
                    CommentHeading(comment)
                    Spacer(Modifier.height(8.dp))
                    BasicText(
                        if (comment.spoiler) stringResource(R.string.comment_spoiler) else comment.text,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                        style = MoriviaText.Small.copy(textDirection = TextDirection.Content, color = if (comment.spoiler) MoriviaColors.TextTertiary else MoriviaColors.TextSecondary),
                    )
                }
            }
        }
    }
    open?.let { comment ->
        val close = remember { FocusRequester() }
        MoriviaDialog(onDismiss = { open = null }, width = 720.dp) {
            LaunchedEffect(Unit) { runCatching { close.requestFocus() } }
            CommentHeading(comment)
            Spacer(Modifier.height(12.dp))
            ScrollArea(Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
                BasicText(comment.text, style = MoriviaText.Content.copy(color = Color.White, lineHeight = 21.sp))
            }
            Spacer(Modifier.height(16.dp))
            CapsuleButton(stringResource(R.string.addons_close), onClick = { open = null }, modifier = Modifier.focusRequester(close))
        }
    }
}

@Composable
private fun CommentHeading(comment: TitleComment) {
    val parts = listOfNotNull(
        comment.user.ifBlank { "Trakt" },
        comment.stars?.let { "★ $it" },
        if (comment.review) stringResource(R.string.comment_review) else null,
        "♥ ${comment.likes}".takeIf { comment.likes > 0 },
    )
    // A fixed line keeps every card the same, also when a name has a symbol taller than the text.
    BasicText(joinFacts(parts), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.height(22.dp), style = MoriviaText.Small.copy(color = Color.White))
}

/** The comments on one episode, with spoilers hidden until asked for. */
@Composable
internal fun EpisodeCommentsDialog(meta: MetaDetail, video: Video, onDismiss: () -> Unit) {
    var comments by remember { mutableStateOf<List<TitleComment>?>(null) }
    var loading by remember { mutableStateOf(true) }
    var spoilers by remember { mutableStateOf(false) }
    val close = remember { FocusRequester() }
    LaunchedEffect(video.id) {
        comments = TraktPublic.comments(meta.type, meta.id, video.season, video.episode)
        loading = false
    }
    MoriviaDialog(onDismiss = onDismiss, width = 720.dp) {
        LaunchedEffect(Unit) { runCatching { close.requestFocus() } }
        BasicText(video.title.ifBlank { meta.name }, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MoriviaText.Title.copy(color = Color.White))
        Spacer(Modifier.height(12.dp))
        val found = comments
        when {
            loading -> MoriviaSpinner(size = 28.dp)
            found == null -> BasicText(stringResource(R.string.comments_failed), style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary))
            found.isEmpty() -> BasicText(stringResource(R.string.comments_none), style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary))
            else -> ScrollArea(Modifier.fillMaxWidth().heightIn(max = 300.dp)) {
                found.forEach { comment ->
                    CommentHeading(comment)
                    BasicText(
                        if (comment.spoiler && !spoilers) stringResource(R.string.comment_spoiler_hidden) else comment.text,
                        modifier = Modifier.padding(top = 4.dp, bottom = 16.dp),
                        style = MoriviaText.Content.copy(color = MoriviaColors.TextSecondary, lineHeight = 21.sp),
                    )
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            CapsuleButton(stringResource(R.string.addons_close), onClick = onDismiss, modifier = Modifier.focusRequester(close))
            if (found?.any { it.spoiler } == true) {
                CapsuleButton(
                    stringResource(if (spoilers) R.string.comments_hide_spoilers else R.string.comments_show_spoilers),
                    onClick = { spoilers = !spoilers },
                )
            }
        }
    }
}

private fun heat(rating: Double): Color = when {
    rating >= 8.5 -> Color(0xFF1B7F4B)
    rating >= 7.8 -> Color(0xFF4C9A3B)
    rating >= 7.0 -> Color(0xFFB8941F)
    rating >= 6.0 -> Color(0xFFC96A1E)
    else -> Color(0xFFB23B3B)
}

/** The episodes' ratings, one season at a time: a season is picked at the top, its episodes are listed below. */
@Composable
internal fun EpisodeRatingsDialog(meta: MetaDetail, onDismiss: () -> Unit) {
    var ratings by remember { mutableStateOf<Map<Int, Map<Int, Double>>?>(null) }
    var loading by remember { mutableStateOf(true) }
    var season by remember { mutableStateOf<Int?>(null) }
    val close = remember { FocusRequester() }
    LaunchedEffect(meta.id) {
        ratings = TraktPublic.episodeRatings(meta.id)
        loading = false
    }
    // Regular seasons first; specials (season 0) last.
    val seasons = ratings.orEmpty().keys.sortedWith(compareBy<Int> { it == 0 }.thenBy { it })
    val shown = season?.takeIf { it in seasons } ?: seasons.firstOrNull()
    val titles = remember(meta.id, meta.videos) {
        meta.videos.filter { it.season != null && it.episode != null }.associate { (it.season to it.episode) to it.title }
    }
    MoriviaDialog(onDismiss = onDismiss, width = 820.dp) {
        LaunchedEffect(Unit) { runCatching { close.requestFocus() } }
        BasicText(stringResource(R.string.ratings_title), style = MoriviaText.Title.copy(color = Color.White))
        BasicText(stringResource(R.string.ratings_from), style = MoriviaText.Small.copy(color = MoriviaColors.TextTertiary))
        Spacer(Modifier.height(12.dp))
        val found = ratings
        when {
            loading -> MoriviaSpinner(size = 28.dp)
            found.isNullOrEmpty() || shown == null -> BasicText(stringResource(R.string.ratings_none), style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary))
            else -> {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(vertical = 4.dp)) {
                    items(seasons, key = { it }) { s ->
                        SelectChip(
                            if (s == 0) stringResource(R.string.detail_specials) else stringResource(R.string.detail_season, s),
                            selected = s == shown,
                            onClick = { season = s },
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                // The new season's list fades in over the old one.
                androidx.compose.animation.Crossfade(shown, animationSpec = focusMotion(220), label = "ratingsSeason") { at ->
                    val episodes = found[at].orEmpty()
                    ScrollArea(Modifier.fillMaxWidth().heightIn(max = 230.dp)) {
                        for (number in 1..(episodes.keys.maxOrNull() ?: 0)) {
                            val value = episodes[number]
                            Row(Modifier.padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    Modifier.size(width = 48.dp, height = 30.dp).clip(RoundedCornerShape(6.dp))
                                        .background(value?.let(::heat) ?: MoriviaColors.GlassButton),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    BasicText(
                                        value?.let { String.format(Locale.US, "%.1f", it) } ?: "–",
                                        style = MoriviaText.Small.copy(color = Color.White, textAlign = TextAlign.Center),
                                    )
                                }
                                Spacer(Modifier.width(14.dp))
                                BasicText(
                                    listOfNotNull("$number", titles[at to number]?.takeIf { it.isNotBlank() }).joinToString("  ·  "),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    style = MoriviaText.Body.copy(color = Color.White),
                                )
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        CapsuleButton(stringResource(R.string.addons_close), onClick = onDismiss, modifier = Modifier.focusRequester(close))
    }
}

/** Every trailer the title has, by its YouTube picture. */
@Composable
internal fun TrailersRow(trailers: List<String>, memory: FocusMemory) {
    val context = LocalContext.current
    Column {
        BasicText(
            stringResource(R.string.detail_trailers),
            modifier = Modifier.padding(start = 64.dp, bottom = 12.dp),
            style = MoriviaText.RowTitle.copy(color = Color.White),
        )
        val sideways = androidx.compose.foundation.lazy.rememberLazyListState()
        LazyRow(
            state = sideways,
            modifier = Modifier.keepSideways(sideways),
            contentPadding = PaddingValues(horizontal = 64.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            items(trailers, key = { it }) { id ->
                val interaction = remember { MutableInteractionSource() }
                val focused by interaction.collectIsFocusedAsState()
                val scale by animateFloatAsState(focusZoom(focused, 1.06f), focusMotion(), label = "trailerScale")
                val shape = RoundedCornerShape(12.dp)
                Box(
                    Modifier
                        .remembered("trailer|$id", memory)
                        .size(width = 224.dp, height = 126.dp)
                        .graphicsLayer { scaleX = scale; scaleY = scale }
                        .clip(shape)
                        .background(LocalMoriviaSurfaces.current.cardRest)
                        .border(2.dp, if (focused) Color.White else Color.Transparent, shape)
                        .clickable(interactionSource = interaction, indication = null) { AppGraph.playTrailers(listOf(id) + trailers) },
                    contentAlignment = Alignment.Center,
                ) {
                    AsyncImage(
                        // No YouTube thumbnail while trailers are paused (see YouTubeTrailers.TRAILERS_PAUSED).
                        model = if (com.morivia.tv.data.YouTubeTrailers.TRAILERS_PAUSED) null else "https://i.ytimg.com/vi/$id/mqdefault.jpg",
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                    ArtBadge("▶")
                }
            }
        }
    }
}
