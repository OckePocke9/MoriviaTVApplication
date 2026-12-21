package com.morivia.tv.main

import com.morivia.tv.data.ROW_TITLES
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.morivia.tv.AppGraph
import com.morivia.tv.HomeRow
import com.morivia.tv.R
import com.morivia.tv.design.MoriviaColors
import com.morivia.tv.design.MoriviaSpinner
import com.morivia.tv.design.MoriviaText

/** The Movies or Series tab: the hero as on Home, then every row of that type that Home shows, in its order. */
@Composable
fun BrowseScreen(type: String, title: String) {
    val rows = remember(type, AppGraph.addons.revision, AppGraph.settings.catalogArrangement, AppGraph.settings.hiddenCatalogs) { AppGraph.browse.rows(type) }
    // The first visit starts on the hero, as Home does; without a hero, on the first title of the first row.
    var focusKey by rememberSaveable { mutableStateOf(BROWSE_HERO) }
    var restoreKey by remember { mutableStateOf(focusKey) }
    // Back from a title shows this page as it was left; focus goes back to the card that had it.
    val returns = com.morivia.tv.design.LocalReturns.current
    LaunchedEffect(returns) {
        if (returns <= 0) return@LaunchedEffect
        val key = focusKey
        restoreKey = key
        holdFocus(key, { focusKey }) { focusKey = it; restoreKey = it }
    }
    BackFromTrailer({ focusKey }) { focusKey = it; restoreKey = it }
    // The hero follows Home's hero settings: shown or not, and from the catalogs chosen for it.
    val today = remember { java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date()) }
    // The hero waits until the catalogs it is drawn from have come in (or given up), so it opens on its real first
    // title instead of showing another one first while the rows arrive in a different order.
    val heroRows = rows.filter { it.title == null }.let { plain ->
        plain.filter { it.source.key in AppGraph.settings.heroCatalogs }.ifEmpty { plain.take(2) }
    }
    var heroWaited by remember(type) { mutableStateOf(false) }
    LaunchedEffect(type) { kotlinx.coroutines.delay(HERO_WAIT_MS); heroWaited = true }
    val heroReady = heroWaited || heroRows.all { it.pager.items.size >= ROW_TITLES || it.pager.ended || it.pager.failed }
    val hero = if (!AppGraph.settings.showHero || !heroReady) emptyList() else {
        val hide = AppGraph.settings.hideUnreleased
        AppGraph.heroOf(
            rows.filter { it.title == null && it.pager.items.isNotEmpty() }.map { row ->
                row.source.key to if (hide) row.pager.items.filterNot { it.unreleased(today) } else row.pager.items
            },
        )
    }
    val heroComing = AppGraph.settings.showHero && !heroReady

    HeroPage(
        hero = hero,
        restoreHero = restoreKey == BROWSE_HERO,
        onHeroFocused = { focusKey = BROWSE_HERO; restoreKey = FOCUS_RESTORED },
        spacing = 28.dp,
        heroComing = heroComing,
        tab = if (type == "movie") MainTab.MOVIES.name else MainTab.SERIES.name,
    ) { rowSpec ->
        if (hero.isEmpty() && !heroComing) {
            item("title") {
                BasicText(title, modifier = Modifier.padding(start = 48.dp), style = MoriviaText.Display.copy(color = Color.White))
            }
        }
        if (rows.isEmpty()) {
            item("none") {
                BasicText(
                    stringResource(R.string.discover_no_sources),
                    modifier = Modifier.padding(horizontal = 48.dp),
                    style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary),
                )
            }
        }
        itemsIndexed(rows, key = { _, row -> row.key }) { index, row ->
            val pager = row.pager
            // A row shows [ROW_TITLES] titles: pages are read until it has them or the catalog ends.
            // A first page the add-on could not give (busy, or slow to answer) is asked for again a few times
            // instead of leaving the row out for good. After those, it is asked for again now and then while the page is open.
            LaunchedEffect(pager) {
                var tries = 0
                // One that failed before the page was left is asked for again when the page is opened again.
                pager.retry()
                while (pager.items.size < ROW_TITLES && !pager.ended) {
                    val before = pager.items.size
                    pager.loadMore()
                    if (pager.failed) {
                        tries++
                        kotlinx.coroutines.delay(if (tries <= ROW_RETRIES) ROW_RETRY_MS * tries else ROW_RETRY_LATER_MS)
                        pager.retry()
                        continue
                    }
                    if (pager.items.size == before) break
                }
            }
            when {
                pager.items.isNotEmpty() -> {
                    val home = HomeRow(row.source.addon, row.source.catalog, pager.items, pager.extras, row.title)
                    val restore = if (restoreKey == BROWSE_HERO && hero.isEmpty() && !heroComing && index == 0) "${home.key}|${pager.items.first().id}" else restoreKey
                    CompositionLocalProvider(LocalBringIntoViewSpec provides rowSpec) {
                        CatalogRow(home, restore, onFocused = { focusKey = it; restoreKey = FOCUS_RESTORED }, showType = false)
                    }
                }
                !pager.ended -> Column {
                    BasicText(
                        row.title ?: row.source.catalog.name,
                        modifier = Modifier.padding(start = 48.dp, bottom = 10.dp),
                        style = MoriviaText.RowTitle.copy(color = Color.White),
                    )
                    Box(Modifier.fillMaxWidth().height(RowCardHeight + 16.dp), contentAlignment = Alignment.Center) {
                        MoriviaSpinner(size = 26.dp)
                    }
                }
            }
        }
    }
}

private const val BROWSE_HERO = "hero"
private const val HERO_WAIT_MS = 4_000L
private const val ROW_RETRIES = 3
private const val ROW_RETRY_MS = 2_000L
private const val ROW_RETRY_LATER_MS = 30_000L
