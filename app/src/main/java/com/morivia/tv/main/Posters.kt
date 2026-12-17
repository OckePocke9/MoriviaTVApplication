package com.morivia.tv.main

import com.morivia.tv.design.focusMotion
import com.morivia.tv.design.focusZoom
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import com.morivia.tv.design.LocalMoriviaTheme
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.luminance
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.morivia.tv.AppGraph
import com.morivia.tv.R
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.morivia.tv.design.Choice
import com.morivia.tv.design.ChoiceDialog
import com.morivia.tv.data.EntityPage
import com.morivia.tv.data.MetaPreview
import com.morivia.tv.data.TmdbStore
import com.morivia.tv.data.ProfileSettings
import com.morivia.tv.design.LocalMoriviaSurfaces
import com.morivia.tv.design.MoriviaColors
import com.morivia.tv.design.MoriviaIcons
import com.morivia.tv.design.MoriviaText

/** Width ÷ height of a card for the add-on's poster shape. */
fun posterRatio(shape: String): Float = when (shape) {
    "landscape" -> 16f / 9f
    "square" -> 1f
    else -> 2f / 3f
}

/** The height every card in a row shares, so posters, squares and landscape cards line up. */
val RowCardHeight: Dp
    get() = when (AppGraph.settings.cardSize) {
        ProfileSettings.CARD_SMALL -> 160.dp
        ProfileSettings.CARD_LARGE -> 232.dp
        else -> 192.dp
    }

/** Posters per row in a grid; landscape cards are wider, so fewer of them fit. */
val PosterColumns: Int get() = if (AppGraph.settings.landscapeCards) 4 else 6

/** Opens a title's page. */
fun openTitle(item: MetaPreview) {
    if (item.type == TmdbStore.PERSON) {
        val id = item.id.substringAfter(':').toIntOrNull() ?: return
        AppGraph.trail.openEntity(EntityPage.Person(id, item.name))
    } else {
        AppGraph.trail.openTitle(item)
    }
}

/**
 * A title card: the artwork on dark glass, the name underneath the artwork while it loads.
 * In focus it grows a little and gets a white ring.
 */
@Composable
@OptIn(ExperimentalFoundationApi::class)
fun PosterCard(
    item: MetaPreview,
    modifier: Modifier = Modifier,
    width: Dp? = null,
    height: Dp? = null,
    onFocused: () -> Unit = {},
    beforeOpen: () -> Unit = {},
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val scale by animateFloatAsState(
        focusZoom(focused, 1.08f),
        focusMotion(),
        label = "posterScale",
    )
    val glow = AppGraph.settings.focusGlow && focused
    val glowColor = LocalMoriviaTheme.current.accent
    val shape = RoundedCornerShape(12.dp)
    // Landscape cards use the wide artwork; a title without it has its poster cropped, so rows stay even.
    val wide = AppGraph.settings.landscapeCards &&
        (item.background != null || (item.type != TmdbStore.PERSON && posterRatio(item.posterShape) < 1f))
    val ratio = if (wide) 16f / 9f else posterRatio(item.posterShape)
    val art = if (wide) item.background ?: item.poster else AppGraph.settings.posterFor(item.id) ?: item.poster
    var shown by remember(art) { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    val sized = when {
        width != null -> modifier.width(width).aspectRatio(ratio)
        height != null -> modifier.height(height).aspectRatio(ratio, matchHeightConstraintsFirst = true)
        else -> modifier.fillMaxWidth().aspectRatio(ratio)
    }
    Box(
        sized
            // Focus sits outside the zoom, so the page scrolls to the card's resting size: the rows do not move
            // up and down with the zoom as focus passes along them.
            .onFocusChanged { if (it.isFocused) onFocused() }
            // A long press opens the title menu.
            .combinedClickable(
                interactionSource = interaction,
                indication = null,
                onLongClick = { if (item.type != TmdbStore.PERSON) menu = true },
            ) {
                beforeOpen()
                openTitle(item)
            }
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .drawBehind {
                if (!glow) return@drawBehind
                // Three ever fainter rings outwards from the card.
                for (ring in 1..3) {
                    val spread = ring * 3.dp.toPx()
                    drawRoundRect(
                        glowColor.copy(alpha = 0.42f / ring),
                        topLeft = Offset(-spread, -spread),
                        size = Size(size.width + spread * 2, size.height + spread * 2),
                        cornerRadius = CornerRadius(12.dp.toPx() + spread),
                    )
                }
            }
            .clip(shape)
            .background(if (focused) MoriviaColors.GlassFocus else LocalMoriviaSurfaces.current.cardRest)
            // Without artwork a faint edge keeps the card visible, also with black cards.
            .border(2.dp, if (focused) Color.White else if (!shown) Color.White.copy(alpha = 0.10f) else Color.Transparent, shape),
        contentAlignment = Alignment.Center,
    ) {
        // The name stands in until the artwork is there, so a card is never blank or named twice.
        if (!shown) {
            BasicText(
                item.name,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(10.dp),
                style = MoriviaText.Small.copy(color = MoriviaColors.TextSecondary, textAlign = TextAlign.Center),
            )
        }
        if (art != null) {
            AsyncImage(
                model = art,
                contentDescription = item.name,
                contentScale = ContentScale.Crop,
                onSuccess = { shown = true },
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (shown && AppGraph.settings.posterLabels) {
            BasicText(
                item.name,
                maxLines = if (wide) 1 else 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color.Black.copy(alpha = 0.72f)).padding(horizontal = 8.dp, vertical = 6.dp),
                style = MoriviaText.Small.copy(color = Color.White, textAlign = TextAlign.Center),
            )
        }
        // One mark in the top corner: a check once the title is seen to the end with nothing left, which takes the
        // place of the library mark; until then the library mark, for a title in the library. They cross-fade.
        val mark = when {
            !shown || item.type == TmdbStore.PERSON -> null
            AppGraph.history.isFinished(item.id, item.type) -> CornerMark.FINISHED
            AppGraph.settings.libraryMarks && AppGraph.history.inLibrary(item.id) -> CornerMark.LIBRARY
            else -> null
        }
        androidx.compose.animation.Crossfade(mark, Modifier.align(Alignment.TopEnd).padding(8.dp), animationSpec = androidx.compose.animation.core.tween(260), label = "cornerMark") { shownMark ->
            when (shownMark) {
                CornerMark.FINISHED -> FinishedMark(Modifier)
                CornerMark.LIBRARY -> LibraryMark(Modifier)
                null -> Unit
            }
        }
    }
    if (menu) TitleMenu(item) { menu = false }
}

/** The mark on a card whose title is in the library: the Library icon on a dark round. */
@Composable
private fun LibraryMark(modifier: Modifier) {
    Box(modifier.size(30.dp).clip(androidx.compose.foundation.shape.CircleShape).background(Color.Black.copy(alpha = 0.66f)), contentAlignment = Alignment.Center) {
        androidx.compose.foundation.Image(
            com.morivia.tv.design.MoriviaIcons.Library,
            contentDescription = null,
            modifier = Modifier.size(16.dp),
            colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(Color.White),
        )
    }
}

private enum class CornerMark { LIBRARY, FINISHED }

/**
 * The mark on a card whose title is watched to the end: a small round in the theme colour with a check, softly
 * lifted off the picture. Dark ink on a light theme colour, white on the others.
 */
@Composable
private fun FinishedMark(modifier: Modifier) {
    val theme = LocalMoriviaTheme.current
    val ink = if (theme.accent.luminance() > 0.6f) MoriviaColors.InkDark else Color.White
    Box(
        modifier
            .size(21.dp)
            .shadow(10.dp, androidx.compose.foundation.shape.CircleShape, spotColor = Color.Transparent)
            .clip(androidx.compose.foundation.shape.CircleShape)
            .background(theme.swatch),
    ) {
        androidx.compose.foundation.Canvas(Modifier.align(Alignment.Center).size(20.dp)) {
            // The check sits on a 24 by 24 grid, drawn at 20 dp.
            val u = size.minDimension / 24f
            val check = androidx.compose.ui.graphics.Path().apply {
                moveTo(5.2f * u, 12.4f * u)
                lineTo(9.3f * u, 16.4f * u)
                lineTo(18.8f * u, 6.9f * u)
            }
            drawPath(
                check,
                ink,
                style = androidx.compose.ui.graphics.drawscope.Stroke(
                    width = 2.3f * u,
                    cap = androidx.compose.ui.graphics.StrokeCap.Square,
                    join = androidx.compose.ui.graphics.StrokeJoin.Miter,
                ),
            )
        }
    }
}

/** The last card of a Home row: opens the whole catalog. */
@Composable
fun SeeAllCard(modifier: Modifier = Modifier, height: androidx.compose.ui.unit.Dp = RowCardHeight, onFocused: () -> Unit = {}, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val shape = RoundedCornerShape(12.dp)
    val ink = if (focused) MoriviaColors.InkDark else Color.White
    Column(
        modifier
            .size(width = 128.dp, height = height)
            .clip(shape)
            .background(if (focused) Color.White else LocalMoriviaSurfaces.current.cardRest)
            .onFocusChanged { if (it.isFocused) onFocused() }
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.size(44.dp).clip(RoundedCornerShape(50)).background(if (focused) MoriviaColors.InkDark.copy(alpha = 0.08f) else MoriviaColors.GlassButton),
            contentAlignment = Alignment.Center,
        ) {
            Image(MoriviaIcons.ChevronRight, contentDescription = null, modifier = Modifier.size(22.dp), colorFilter = ColorFilter.tint(ink))
        }
        Spacer(Modifier.height(12.dp))
        BasicText(stringResource(R.string.home_see_all), style = MoriviaText.Body.copy(color = ink))
    }
}

/** "Movies", "Series", or the add-on's own type name with a capital letter. */
@Composable
fun typeLabel(type: String, plural: Boolean = true): String = when (type) {
    "movie" -> stringResource(if (plural) R.string.type_movies else R.string.type_movie)
    "series" -> stringResource(if (plural) R.string.type_series else R.string.type_series_one)
    "tv" -> stringResource(R.string.type_tv)
    "channel" -> stringResource(R.string.type_channels)
    TmdbStore.PERSON -> stringResource(R.string.type_people)
    else -> type.replaceFirstChar { it.uppercase() }
}

/** Long press on a poster: open it, watch its trailer, keep it in the library, or mark a film watched. */
@Composable
private fun TitleMenu(item: MetaPreview, onDismiss: () -> Unit) {
    val history = AppGraph.history
    val saved = history.inLibrary(item.id)
    val seen = history.isWatched(item.id)
    val choices = buildList {
        add(Choice("details", stringResource(R.string.continue_details)))
        add(Choice("trailer", stringResource(R.string.detail_trailer)))
        add(Choice("library", stringResource(if (saved) R.string.library_remove else R.string.library_add)))
        if (item.type == "movie") add(Choice("watched", stringResource(if (seen) R.string.watched_unmark else R.string.watched_mark)))
    }
    ChoiceDialog(
        item.name,
        choices,
        "",
        onPick = { picked ->
            onDismiss()
            when (picked) {
                "details" -> openTitle(item)
                "trailer" -> AppGraph.playTrailerOf(item)
                "library" -> history.toggleLibrary(item)
                "watched" -> history.setWatchedTitle(item, !seen)
            }
        },
        onDismiss = onDismiss,
    )
}
