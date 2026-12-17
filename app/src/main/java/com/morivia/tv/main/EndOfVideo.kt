package com.morivia.tv.main

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.morivia.tv.AppGraph
import com.morivia.tv.R
import com.morivia.tv.data.MetaDetail
import com.morivia.tv.data.MetaPreview
import com.morivia.tv.data.ProfileSettings
import com.morivia.tv.design.MoriviaText
import kotlinx.coroutines.delay
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.focus.onFocusChanged
import com.morivia.tv.design.CapsuleButton

/** When the next episode's card appears, as stored with the profile, and its name in Settings. */
internal val UP_NEXT_CHOICES = listOf("end", "p98", "p95", "s30", "m1", "m2", "m3")

@Composable
internal fun upNextLabel(choice: String): String = when (choice) {
    "p98" -> stringResource(R.string.up_next_percent, 98)
    "p95" -> stringResource(R.string.up_next_percent, 95)
    "s30" -> stringResource(R.string.up_next_seconds, 30)
    "m1" -> stringResource(R.string.up_next_minute)
    "m2" -> stringResource(R.string.up_next_minutes, 2)
    "m3" -> stringResource(R.string.up_next_minutes, 3)
    else -> stringResource(R.string.up_next_end)
}

/** The place in the video where the card appears; at the very end it waits for the video to finish. */
internal fun upNextAt(choice: String, durationMs: Long): Long = when (choice) {
    "p98" -> durationMs * 98 / 100
    "p95" -> durationMs * 95 / 100
    "s30" -> durationMs - 30_000
    "m1" -> durationMs - 60_000
    "m2" -> durationMs - 120_000
    "m3" -> durationMs - 180_000
    else -> Long.MAX_VALUE
}

/** Titles to suggest after a film, from the same service as "More like this". */
private suspend fun relatedTo(meta: MetaDetail): List<MetaPreview> {
    val source = AppGraph.similarSource
    return runCatching {
        if (source == ProfileSettings.SIMILAR_TMDB) AppGraph.tmdb.enrich(meta)?.second?.similar.orEmpty()
        else if (meta.id.startsWith("tt")) AppGraph.related(source, meta.type, meta.id) else emptyList()
    }.getOrDefault(emptyList())
}

/** After a film: a few titles like it, along the bottom of the screen. */
@Composable
internal fun FilmRecommendations(meta: MetaDetail) {
    var titles by remember(meta.id) { mutableStateOf<List<MetaPreview>>(emptyList()) }
    LaunchedEffect(meta.id) { titles = relatedTo(meta).take(6) }
    if (titles.isEmpty()) return
    val first = remember { FocusRequester() }
    // The player settles its own focus as the video ends, so this asks just after it.
    LaunchedEffect(titles) {
        delay(150)
        runCatching { first.requestFocus() }
    }
    // As in Nuvio TV: with trailers on title pages on, the chosen title's trailer plays after a 5 second count,
    // full screen with sound. Moving to another title, or pressing Trailer, ends the counting for this film.
    var selected by remember(titles) { mutableIntStateOf(0) }
    var autoOff by remember(meta.id) { mutableStateOf(!AppGraph.settings.trailerAutoplay) }
    var countdown by remember(meta.id) { mutableIntStateOf(0) }
    LaunchedEffect(titles, autoOff) {
        countdown = 0
        if (autoOff) return@LaunchedEffect
        for (n in POST_PLAY_COUNT downTo 1) {
            countdown = n
            delay(1000)
        }
        countdown = 0
        if (!autoOff && AppGraph.trailer == null) {
            autoOff = true
            AppGraph.playTrailerOf(titles[selected], auto = true)
        }
    }
    Box(
        Modifier.fillMaxSize().background(Brush.verticalGradient(0.35f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.95f))),
        contentAlignment = Alignment.BottomStart,
    ) {
        Column(Modifier.padding(bottom = 36.dp)) {
            Row(Modifier.padding(start = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                BasicText(stringResource(R.string.player_recommended), style = MoriviaText.RowTitle.copy(color = Color.White))
                Spacer(Modifier.width(24.dp))
                CapsuleButton(
                    if (countdown > 0) stringResource(R.string.trailer_in, countdown) else stringResource(R.string.detail_trailer),
                    onClick = {
                        autoOff = true
                        AppGraph.playTrailerOf(titles[selected])
                    },
                )
            }
            Spacer(Modifier.height(14.dp))
            val entry124 = androidx.compose.foundation.lazy.rememberLazyListState()
            LazyRow(
                state = entry124,
                modifier = Modifier.enterAtStart(entry124),
                contentPadding = PaddingValues(horizontal = 48.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                itemsIndexed(titles) { index, title ->
                    PosterCard(
                        title,
                        modifier = (if (index == 0) Modifier.focusRequester(first) else Modifier).onFocusChanged {
                            if (it.isFocused && index != selected) {
                                selected = index
                                autoOff = true
                            }
                        },
                        height = 150.dp,
                        beforeOpen = {
                            AppGraph.playing = null
                            AppGraph.streams.close()
                        },
                    )
                }
            }
        }
    }
}

private const val POST_PLAY_COUNT = 5
