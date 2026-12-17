package com.morivia.tv.main

import kotlinx.coroutines.launch
import androidx.core.graphics.get
import com.morivia.tv.design.focusMotion
import com.morivia.tv.design.focusZoom
import coil3.toBitmap
import coil3.request.allowHardware
import coil3.request.ImageRequest
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.morivia.tv.AppGraph
import com.morivia.tv.R
import com.morivia.tv.data.CreditPerson
import com.morivia.tv.data.EntityPage
import com.morivia.tv.data.MetaPreview
import com.morivia.tv.data.TmdbCompany
import com.morivia.tv.design.MoriviaColors
import com.morivia.tv.design.MoriviaText

/** Which card on a page had focus ([restore] is what it was when the page was left). */
internal class FocusMemory(private val holder: MutableState<String>, val restore: String) {
    /** The card still to take focus back: once any card has had focus, none pulls focus to itself again. */
    var pending: String = restore
        private set

    fun focused(key: String) {
        holder.value = key
        pending = ""
    }
}

/** Remembers this card's focus, and takes focus again when the page is returned to. */
@Composable
internal fun Modifier.remembered(key: String, memory: FocusMemory): Modifier {
    val requester = remember { FocusRequester() }
    // Only on the way back: a card scrolled out of the list and in again must not take focus.
    if (key == memory.pending) LaunchedEffect(Unit) { if (key == memory.pending) runCatching { requester.requestFocus() } }
    return focusRequester(requester).onFocusChanged { if (it.hasFocus) memory.focused(key) }
}

/** Left and Right stay inside a row: at either end of it nothing happens. Coming in, it is as [enterAtStart]. */
internal fun Modifier.keepSideways(state: androidx.compose.foundation.lazy.LazyListState? = null): Modifier =
    focusProperties {
        onExit = {
            if (requestedFocusDirection == FocusDirection.Left || requestedFocusDirection == FocusDirection.Right) cancelFocusChange()
        }
    }.enterAtStart(state)

/**
 * Coming into a row from above or below always lands on its first item (Oscar, 2026-12-16): a row scrolled along
 * glides back to its start, then focus goes in as on entering a group, to the item at its start. [state] is the
 * row's scroll state when it is a lazy row.
 */
@OptIn(ExperimentalComposeUiApi::class)
internal fun Modifier.enterAtStart(state: androidx.compose.foundation.lazy.LazyListState? = null): Modifier = composed {
    val row = remember { FocusRequester() }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    focusRequester(row).focusProperties {
        onEnter = {
            val dir = requestedFocusDirection
            if (dir == FocusDirection.Down || dir == FocusDirection.Up) {
                val atStart = state == null || (state.firstVisibleItemIndex == 0 && state.firstVisibleItemScrollOffset == 0)
                // A row already at its start takes focus on its first item in the same move, so the page glides on
                // without a pause, also to a row still below the screen (the cast under a series' episodes).
                val moved = atStart && runCatching { row.requestFocus() }.getOrDefault(false)
                if (!moved) {
                    cancelFocusChange()
                    scope.launch {
                        if (state != null && (state.firstVisibleItemIndex != 0 || state.firstVisibleItemScrollOffset != 0)) state.animateScrollToItem(0)
                        androidx.compose.runtime.withFrameNanos { }
                        runCatching { row.requestFocus() }
                    }
                }
            }
        }
    }.focusGroup()
}

@Composable
private fun RowHeading(text: String) {
    BasicText(text, modifier = Modifier.padding(start = 64.dp, bottom = 12.dp), style = MoriviaText.RowTitle.copy(color = Color.White))
}

/** Cast and crew with photos; opening one shows the person's page. */
@Composable
internal fun CreditsRow(people: List<CreditPerson>, memory: FocusMemory) {
    Column {
        RowHeading(stringResource(R.string.detail_cast))
        val sideways = androidx.compose.foundation.lazy.rememberLazyListState()
        LazyRow(
            state = sideways,
            modifier = Modifier.keepSideways(sideways),
            contentPadding = PaddingValues(horizontal = 64.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            items(people, key = { "${it.id}/${it.job ?: ""}" }) { person ->
                val key = "person|${person.id}/${person.job ?: ""}"
                CreditCard(person, Modifier.remembered(key, memory))
            }
        }
    }
}

@Composable
private fun CreditCard(person: CreditPerson, modifier: Modifier) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val scale by animateFloatAsState(focusZoom(focused, 1.08f), focusMotion(), label = "creditScale")
    val role = when (person.job) {
        null -> person.character
        "Director" -> stringResource(R.string.detail_director)
        "Creator" -> stringResource(R.string.detail_creator)
        else -> stringResource(R.string.detail_writer)
    }
    Column(
        modifier
            .width(124.dp)
            .clickable(interactionSource = interaction, indication = null) {
                AppGraph.trail.openEntity(EntityPage.Person(person.id, person.name))
            },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier
                .size(100.dp)
                .graphicsLayer { scaleX = scale; scaleY = scale }
                .clip(CircleShape)
                .background(MoriviaColors.GlassButton)
                .border(2.dp, if (focused) Color.White else Color.Transparent, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            val initials = person.name.split(' ').filter { it.isNotBlank() }.take(2).joinToString("") { it.take(1).uppercase() }
            BasicText(initials, style = MoriviaText.Title.copy(color = Color.White))
            if (person.photo != null) {
                AsyncImage(model = person.photo, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
        }
        Spacer(Modifier.height(10.dp))
        // Under the name, who they are in the title: the character, or the job. One line each, always kept, so
        // every card is as tall as the others and the part sits right under the name.
        BasicText(
            person.name,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MoriviaText.Small.copy(color = if (focused) Color.White else MoriviaColors.TextSecondary, textAlign = TextAlign.Center),
        )
        BasicText(
            role?.takeIf { it.isNotBlank() } ?: " ",
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MoriviaText.Small.copy(color = MoriviaColors.TextTertiary, textAlign = TextAlign.Center),
        )
    }
}

/** A row of related titles. */
@Composable
internal fun TitleRow(heading: String, tag: String, titles: List<MetaPreview>, memory: FocusMemory) {
    Column {
        RowHeading(heading)
        val sideways = androidx.compose.foundation.lazy.rememberLazyListState()
        LazyRow(
            state = sideways,
            modifier = Modifier.keepSideways(sideways),
            contentPadding = PaddingValues(horizontal = 64.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            items(titles, key = { it.id }) { title ->
                PosterCard(title, modifier = Modifier.remembered("$tag|${title.id}", memory), height = RowCardHeight)
            }
        }
    }
}

/** Whether a see-through logo is drawn in white or near white, and so needs a dark card. */
private fun isPale(image: coil3.Image): Boolean {
    val bitmap = image.toBitmap()
    var total = 0.0
    var count = 0
    for (x in 0 until bitmap.width step maxOf(1, bitmap.width / 40)) {
        for (y in 0 until bitmap.height step maxOf(1, bitmap.height / 40)) {
            val pixel = bitmap[x, y]
            if (android.graphics.Color.alpha(pixel) < 128) continue
            total += 0.299 * android.graphics.Color.red(pixel) + 0.587 * android.graphics.Color.green(pixel) + 0.114 * android.graphics.Color.blue(pixel)
            count++
        }
    }
    return count > 0 && total / count > 200
}

/** Production companies and networks on cards light or dark, whichever keeps the logo readable. */
@Composable
internal fun CompanyRow(companies: List<TmdbCompany>, memory: FocusMemory) {
    Column {
        RowHeading(stringResource(R.string.detail_companies))
        val sideways = androidx.compose.foundation.lazy.rememberLazyListState()
        LazyRow(
            state = sideways,
            modifier = Modifier.keepSideways(sideways),
            contentPadding = PaddingValues(horizontal = 64.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            items(companies, key = { "${it.network}/${it.id}" }) { company ->
                val interaction = remember { MutableInteractionSource() }
                val focused by interaction.collectIsFocusedAsState()
                val scale by animateFloatAsState(focusZoom(focused, 1.08f), focusMotion(), label = "companyScale")
                val shape = RoundedCornerShape(12.dp)
                var pale by remember(company.logo) { mutableStateOf(false) }
                val context = LocalContext.current
                Box(
                    Modifier
                        .remembered("company|${company.network}/${company.id}", memory)
                        .size(width = 150.dp, height = 76.dp)
                        .graphicsLayer { scaleX = scale; scaleY = scale }
                        .clip(shape)
                        .background(if (pale) Color(0xFF2A2A30) else Color.White.copy(alpha = if (focused) 1f else 0.82f))
                        .border(2.dp, if (focused) Color.White else Color.Transparent, shape)
                        .clickable(interactionSource = interaction, indication = null) {
                            AppGraph.trail.openEntity(EntityPage.Company(company.id, company.name, company.network))
                        }
                        .padding(14.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    if (company.logo != null) {
                        AsyncImage(
                            model = remember(company.logo) { ImageRequest.Builder(context).data(company.logo).allowHardware(false).build() },
                            contentDescription = company.name,
                            onSuccess = { pale = isPale(it.result.image) },
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        BasicText(
                            company.name,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            style = MoriviaText.Small.copy(color = MoriviaColors.InkDark, textAlign = TextAlign.Center),
                        )
                    }
                }
            }
        }
    }
}
