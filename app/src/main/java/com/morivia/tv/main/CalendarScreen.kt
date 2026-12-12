package com.morivia.tv.main

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import com.morivia.tv.AppGraph
import com.morivia.tv.R
import com.morivia.tv.data.CalendarEpisode
import com.morivia.tv.data.EpisodeCalendar
import com.morivia.tv.design.LocalMoriviaSurfaces
import com.morivia.tv.design.LocalMoriviaTheme
import com.morivia.tv.design.SelectChip
import com.morivia.tv.design.MoriviaColors
import com.morivia.tv.design.MoriviaSpinner
import com.morivia.tv.design.MoriviaText
import com.morivia.tv.design.focusMotion
import com.morivia.tv.design.focusZoom

/** Home's row of new episodes from the series this profile follows, ending with the way to the calendar. */
@Composable
internal fun NewEpisodesRow(episodes: List<CalendarEpisode>, restoreKey: String, onFocused: (String) -> Unit) {
    Column {
        BasicText(
            stringResource(R.string.calendar_new_episodes),
            modifier = Modifier.padding(start = 48.dp, bottom = 10.dp),
            style = MoriviaText.RowTitle.copy(color = Color.White),
        )
        LazyRow(
            contentPadding = PaddingValues(horizontal = 48.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            items(episodes, key = { it.video.id }) { episode ->
                val key = "new|${episode.video.id}"
                val requester = remember { FocusRequester() }
                if (key == restoreKey) LaunchedEffect(Unit) { runCatching { requester.requestFocus() } }
                EpisodeCard(episode, Modifier.focusRequester(requester).onFocusChanged { if (it.isFocused) onFocused(key) }, showDate = true)
            }
            item("calendar") {
                val key = "new|calendar"
                val requester = remember { FocusRequester() }
                if (key == restoreKey) LaunchedEffect(Unit) { runCatching { requester.requestFocus() } }
                SeeAllCard(
                    modifier = Modifier.focusRequester(requester),
                    onFocused = { onFocused(key) },
                    onClick = { AppGraph.calendarOpen = true },
                )
            }
        }
    }
}

/** The calendar: the coming episodes of the followed series, one row per day. */
@Composable
fun CalendarScreen() {
    val calendar = AppGraph.calendar
    BackHandler { AppGraph.calendarOpen = false }
    LaunchedEffect(Unit) { calendar.refresh() }
    val first = remember { FocusRequester() }
    val days = calendar.upcoming().groupBy { it.day }.toList()
    var byMonth by rememberSaveable { mutableStateOf(false) }
    val listChip = remember { FocusRequester() }
    LaunchedEffect(days.isNotEmpty(), byMonth) { if (days.isNotEmpty() && !byMonth) runCatching { first.requestFocus() } }
    LaunchedEffect(Unit) { if (days.isEmpty()) runCatching { listChip.requestFocus() } }

    Column(Modifier.fillMaxSize()) {
        BasicText(
            stringResource(R.string.calendar_title),
            modifier = Modifier.padding(start = 48.dp, top = 36.dp, end = 48.dp),
            style = MoriviaText.Display.copy(color = Color.White),
        )
        BasicText(
            stringResource(R.string.calendar_sub),
            modifier = Modifier.padding(start = 48.dp, top = 6.dp, end = 48.dp),
            style = MoriviaText.Body.copy(color = MoriviaColors.TextTertiary),
        )
        // Two ways to read the same dates: a row per day, or the month as a grid with the chosen day beside it.
        Row(Modifier.padding(start = 48.dp, top = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SelectChip(stringResource(R.string.calendar_view_days), selected = !byMonth, onClick = { byMonth = false }, modifier = Modifier.focusRequester(listChip))
            SelectChip(stringResource(R.string.calendar_view_month), selected = byMonth, onClick = { byMonth = true })
        }
        Spacer(Modifier.height(18.dp))
        when {
            byMonth -> MonthView(calendar.upcoming())
            days.isEmpty() && calendar.loading -> MoriviaSpinner(Modifier.padding(start = 48.dp), size = 28.dp)
            days.isEmpty() -> BasicText(
                stringResource(R.string.calendar_empty),
                modifier = Modifier.padding(start = 48.dp),
                style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary),
            )
            else -> LazyColumn(
                contentPadding = PaddingValues(bottom = 48.dp),
                verticalArrangement = Arrangement.spacedBy(26.dp),
            ) {
                items(days, key = { it.first }) { (day, list) ->
                    Column {
                        BasicText(
                            EpisodeCalendar.label(day),
                            modifier = Modifier.padding(start = 48.dp, bottom = 10.dp),
                            style = MoriviaText.RowTitle.copy(color = Color.White),
                        )
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 48.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(18.dp),
                        ) {
                            items(list, key = { it.video.id }) { episode ->
                                val isFirst = day == days.first().first && episode == list.first()
                                EpisodeCard(episode, if (isFirst) Modifier.focusRequester(first) else Modifier, showDate = false)
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * The months the calendar covers as grids, Monday or Sunday first as the viewer's locale has it. A day with episodes
 * carries a mark and how many; the episodes of the day in focus are listed beside the grid.
 */
@Composable
private fun MonthView(episodes: List<CalendarEpisode>) {
    val byDay = remember(episodes) { episodes.groupBy { it.day } }
    val today = remember { EpisodeCalendar.day(0) }
    val months = remember { (0..2).map { offset -> Calendar.getInstance().apply { set(Calendar.DAY_OF_MONTH, 1); add(Calendar.MONTH, offset) } } }
    var monthIndex by rememberSaveable { androidx.compose.runtime.mutableIntStateOf(0) }
    var chosen by rememberSaveable { mutableStateOf(today) }
    val todayRequester = remember { FocusRequester() }
    // OK on a day with episodes goes over to its list; Left from there comes back to the grid.
    val listFocus = remember { FocusRequester() }
    val chosenFocus = remember { FocusRequester() }
    var toList by remember { mutableStateOf(false) }
    val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
    Row(Modifier.fillMaxSize().padding(start = 48.dp, end = 48.dp)) {
        Column(Modifier.width(470.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                months.forEachIndexed { index, month ->
                    val name = SimpleDateFormat("LLLL", locale).format(month.time).replaceFirstChar { it.titlecase(locale) }
                    SelectChip(name, selected = index == monthIndex, onClick = { monthIndex = index })
                }
            }
            Spacer(Modifier.height(14.dp))
            val month = months[monthIndex]
            val firstWeekday = Calendar.getInstance(locale).firstDayOfWeek
            val names = java.text.DateFormatSymbols.getInstance(locale).shortWeekdays
            Row {
                (0 until 7).forEach { i ->
                    val weekday = (firstWeekday - 1 + i) % 7 + 1
                    BasicText(names[weekday], modifier = Modifier.width(CELL_WIDTH), style = MoriviaText.Small.copy(color = MoriviaColors.TextTertiary))
                }
            }
            Spacer(Modifier.height(6.dp))
            val lead = (month.get(Calendar.DAY_OF_WEEK) - firstWeekday + 7) % 7
            val length = month.getActualMaximum(Calendar.DAY_OF_MONTH)
            val format = remember { SimpleDateFormat("yyyy-MM-dd", Locale.US) }
            (0 until (lead + length + 6) / 7).forEach { week ->
                Row(Modifier.padding(bottom = 6.dp)) {
                    (0 until 7).forEach { column ->
                        val number = week * 7 + column - lead + 1
                        if (number in 1..length) {
                            val date = (month.clone() as Calendar).apply { set(Calendar.DAY_OF_MONTH, number) }
                            val key = format.format(date.time)
                            DayCell(
                                number = number,
                                count = byDay[key]?.size ?: 0,
                                isToday = key == today,
                                isPast = key < today,
                                modifier = (if (key == today) Modifier.focusRequester(todayRequester) else Modifier)
                                    .then(if (key == chosen) Modifier.focusRequester(chosenFocus) else Modifier),
                                onFocused = { chosen = key },
                                onClick = { chosen = key; if (byDay[key] != null) toList = true },
                            )
                        } else {
                            Spacer(Modifier.width(CELL_WIDTH))
                        }
                    }
                }
            }
        }
        Spacer(Modifier.width(32.dp))
        Column(Modifier.weight(1f)) {
            BasicText(EpisodeCalendar.label(chosen), style = MoriviaText.RowTitle.copy(color = Color.White))
            Spacer(Modifier.height(12.dp))
            val list = byDay[chosen].orEmpty()
            if (list.isEmpty()) {
                BasicText(stringResource(R.string.calendar_day_none), style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary))
            } else {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(14.dp), contentPadding = PaddingValues(bottom = 32.dp)) {
                    items(list, key = { it.video.id }) { episode ->
                        val back = Modifier.focusProperties { left = chosenFocus }
                        DayEpisode(episode, if (episode == list.first()) back.focusRequester(listFocus) else back)
                    }
                }
                if (toList) LaunchedEffect(Unit) {
                    runCatching { listFocus.requestFocus() }
                    toList = false
                }
            }
        }
    }
    LaunchedEffect(Unit) { if (monthIndex == 0) runCatching { todayRequester.requestFocus() } }
}

private val CELL_WIDTH = 64.dp

/** One day in the month grid. */
@Composable
private fun DayCell(number: Int, count: Int, isToday: Boolean, isPast: Boolean, modifier: Modifier, onFocused: () -> Unit, onClick: () -> Unit) {
    val theme = LocalMoriviaTheme.current
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val shape = RoundedCornerShape(10.dp)
    Box(
        modifier
            .width(CELL_WIDTH)
            .padding(end = 6.dp)
            .height(44.dp)
            .clip(shape)
            .background(if (focused) Color.White else if (count > 0) LocalMoriviaSurfaces.current.cardRest else Color.Transparent)
            .border(2.dp, if (isToday && !focused) theme.accent else Color.Transparent, shape)
            .onFocusChanged { if (it.isFocused) onFocused() }
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
    ) {
        val ink = when {
            focused -> MoriviaColors.InkDark
            isPast -> MoriviaColors.TextTertiary
            else -> Color.White
        }
        BasicText(number.toString(), modifier = Modifier.align(Alignment.TopStart).padding(start = 8.dp, top = 4.dp), style = MoriviaText.Small.copy(color = ink))
        if (count > 0) {
            Box(
                Modifier.align(Alignment.BottomEnd).padding(end = 6.dp, bottom = 5.dp).size(18.dp).clip(RoundedCornerShape(50))
                    .background(if (focused) MoriviaColors.InkDark else theme.accent),
            ) {
                BasicText(count.toString(), modifier = Modifier.align(Alignment.Center), style = MoriviaText.Small.copy(color = Color.White))
            }
        }
    }
}

/** An episode of the chosen day: the series' poster, its name and the episode. */
@Composable
private fun DayEpisode(episode: CalendarEpisode, modifier: Modifier) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val shape = RoundedCornerShape(10.dp)
    val video = episode.video
    val number = if (video.season != null && video.episode != null) stringResource(R.string.continue_episode, video.season, video.episode) else null
    Row(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (focused) Color.White else LocalMoriviaSurfaces.current.cardRest)
            .clickable(interactionSource = interaction, indication = null) { openTitle(episode.series) }
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val art = episode.series.poster ?: episode.series.background
        Box(Modifier.width(44.dp).aspectRatio(2f / 3f).clip(RoundedCornerShape(6.dp)).background(MoriviaColors.GlassButton)) {
            if (art != null) AsyncImage(model = art, contentDescription = episode.series.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
        Spacer(Modifier.width(14.dp))
        Column {
            BasicText(episode.series.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MoriviaText.Body.copy(color = if (focused) MoriviaColors.InkDark else Color.White))
            BasicText(
                listOfNotNull(number, video.title.takeIf { it.isNotBlank() }).joinToString("  ·  "),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MoriviaText.Small.copy(color = if (focused) MoriviaColors.InkDark else MoriviaColors.TextTertiary),
            )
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
                .graphicsLayer { scaleX = scale; scaleY = scale }
                .clip(shape)
                .background(LocalMoriviaSurfaces.current.cardRest)
                .border(2.dp, if (focused) Color.White else Color.Transparent, shape)
                .clickable(interactionSource = interaction, indication = null) { openTitle(episode.series) },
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
