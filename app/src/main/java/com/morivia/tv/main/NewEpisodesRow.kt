package com.morivia.tv.main

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.runtime.getValue
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.morivia.tv.R
import com.morivia.tv.data.CalendarEpisode
import com.morivia.tv.data.EpisodeCalendar
import com.morivia.tv.design.LocalMoriviaSurfaces
import com.morivia.tv.design.MoriviaColors
import com.morivia.tv.design.MoriviaText
import com.morivia.tv.design.focusMotion
import com.morivia.tv.design.focusZoom

/** Home's row of new episodes from the series this profile follows. */
@Composable
internal fun NewEpisodesRow(episodes: List<CalendarEpisode>, restoreKey: String, onFocused: (String) -> Unit) {
    Column {
        BasicText(
            stringResource(R.string.calendar_new_episodes),
            modifier = Modifier.padding(start = 48.dp, bottom = 10.dp),
            style = MoriviaText.RowTitle.copy(color = Color.White),
        )
        val entry59 = androidx.compose.foundation.lazy.rememberLazyListState()
        LazyRow(
            state = entry59,
            modifier = Modifier.enterAtStart(entry59),
            contentPadding = PaddingValues(horizontal = 48.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            items(episodes, key = { it.video.id }) { episode ->
                val key = "new|${episode.video.id}"
                val requester = remember { FocusRequester() }
                if (key == restoreKey) LaunchedEffect(Unit) { runCatching { requester.requestFocus() } }
                EpisodeCard(episode, Modifier.focusRequester(requester).onFocusChanged { if (it.isFocused) onFocused(key) }, showDate = true)
            }
        }
    }
}

/** An episode as a wide card, like the ones in Continue Watching: the series and the episode's number and name. */
@Composable
private fun EpisodeCard(episode: CalendarEpisode, modifier: Modifier, showDate: Boolean) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val scale by animateFloatAsState(focusZoom(focused, 1.06f), focusMotion(), label = "episodeScale")
    val shape = RoundedCornerShape(12.dp)
    val video = episode.video
    val number = if (video.season != null && video.episode != null) stringResource(R.string.continue_episode, video.season, video.episode) else null
    Column(Modifier.width(260.dp)) {
        Box(
            modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                // Focus sits outside the zoom, so the page scrolls to the card's resting size and does not move with it.
                .clickable(interactionSource = interaction, indication = null) { openTitle(episode.series) }
                .graphicsLayer { scaleX = scale; scaleY = scale }
                .clip(shape)
                .background(LocalMoriviaSurfaces.current.cardRest)
                .border(2.dp, if (focused) Color.White else Color.Transparent, shape),
        ) {
            // The episode's own picture could give away what happens; the series' picture is shown instead.
            val art = episode.series.background ?: episode.series.poster
            if (art != null) AsyncImage(model = art, contentDescription = episode.series.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            val badge = listOfNotNull(number, if (showDate) EpisodeCalendar.label(episode.day) else null).joinToString("  ·  ")
            if (badge.isNotEmpty()) ArtBadge(badge, Modifier.align(Alignment.TopStart).padding(8.dp))
        }
        Spacer(Modifier.height(10.dp))
        BasicText(
            episode.series.name,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MoriviaText.Body.copy(color = if (focused) Color.White else MoriviaColors.TextSecondary),
        )
        BasicText(
            video.title.ifBlank { " " },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MoriviaText.Small.copy(color = MoriviaColors.TextTertiary),
        )
    }
}
