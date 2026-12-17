package com.morivia.tv.main

import com.morivia.tv.design.focusMotion
import com.morivia.tv.design.focusZoom
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.morivia.tv.AppGraph
import com.morivia.tv.HomeRow
import com.morivia.tv.R
import com.morivia.tv.data.MetaPreview
import com.morivia.tv.data.rowTitles
import com.morivia.tv.data.TitleCollection
import com.morivia.tv.design.LocalMoriviaSurfaces
import com.morivia.tv.design.LocalMoriviaTheme
import com.morivia.tv.design.MoriviaColors
import com.morivia.tv.design.MoriviaSpinner
import com.morivia.tv.design.MoriviaText
import com.morivia.tv.design.SelectChip
import com.morivia.tv.design.startToEnd
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/** The folder card that opens the collection's own catalogs, beside its folders. */
private const val ALL_FOLDER = "all"

/** Lists already loaded, so Back from a title shows the page again at once. */
private val loadedLists = mutableMapOf<String, List<HomeRow>>()

private fun collectionOf(row: HomeRow): TitleCollection? =
    row.collectionId?.let { id -> AppGraph.collections.collections.firstOrNull { it.id == id } }

/** The folder cards of a collection's Home row; empty when it is an ordinary row of titles. */
internal fun folderIds(row: HomeRow): List<String> {
    val c = collectionOf(row) ?: return emptyList()
    if (c.folders.isEmpty() || row.folderId != null) return emptyList()
    return (if (c.catalogs.isEmpty()) emptyList() else listOf(ALL_FOLDER)) + c.folders.map { it.id }
}

/** A collection with folders on Home: one card per folder. */
@Composable
internal fun FolderRow(row: HomeRow, restoreKey: String, onFocused: (String) -> Unit) {
    val c = collectionOf(row) ?: return
    val all = stringResource(R.string.collections_all)
    Column {
        BasicText(row.name, style = MoriviaText.RowTitle.copy(color = Color.White), modifier = Modifier.padding(start = 48.dp, bottom = 2.dp))
        val entry96 = androidx.compose.foundation.lazy.rememberLazyListState()
        LazyRow(
            state = entry96,
            modifier = Modifier.enterAtStart(entry96),
            contentPadding = PaddingValues(horizontal = 48.dp, vertical = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            items(folderIds(row), key = { it }) { id ->
                val folder = c.folders.firstOrNull { it.id == id }
                val name = folder?.title ?: all
                val key = "${row.key}|$id"
                val requester = remember { FocusRequester() }
                if (key == restoreKey) LaunchedEffect(Unit) { runCatching { requester.requestFocus() } }
                FolderCard(
                    name = name,
                    detail = countLabel(R.string.collections_catalogs, (folder?.catalogs ?: c.catalogs).size),
                    picture = c.backdrop,
                    glow = c.glow,
                    modifier = Modifier.focusRequester(requester),
                    onFocused = { onFocused(key) },
                    onClick = { AppGraph.seeAll = row.copy(folderId = id, title = name) },
                )
            }
        }
    }
}

@Composable
private fun FolderCard(
    name: String,
    detail: String,
    picture: String?,
    glow: Boolean,
    modifier: Modifier,
    onFocused: () -> Unit,
    onClick: () -> Unit,
) {
    val theme = LocalMoriviaTheme.current
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val scale by animateFloatAsState(focusZoom(focused, 1.06f), focusMotion(), label = "folderScale")
    val shape = RoundedCornerShape(14.dp)
    Box(
        modifier
            .size(width = 236.dp, height = 132.dp)
            // Focus sits outside the zoom, so the page scrolls to the card's resting size and does not move with it.
            .onFocusChanged { if (it.isFocused) onFocused() }
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .drawBehind {
                if (focused && glow) {
                    // Soft rings that fade outwards.
                    for (i in 1..9) {
                        val spread = (i * 1.6f).dp.toPx()
                        drawRoundRect(
                            theme.accent.copy(alpha = 0.075f),
                            topLeft = Offset(-spread, -spread),
                            size = Size(size.width + spread * 2, size.height + spread * 2),
                            cornerRadius = CornerRadius(14.dp.toPx() + spread),
                        )
                    }
                }
            }
            .clip(shape)
            .background(if (focused) MoriviaColors.GlassFocus else LocalMoriviaSurfaces.current.cardRest)
            .border(2.dp, if (focused) Color.White else Color.Transparent, shape),
    ) {
        if (picture != null) {
            AsyncImage(model = picture, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.3f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.85f))))
        } else {
            Box(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(theme.accent.copy(alpha = 0.28f), Color.Transparent))))
        }
        Column(Modifier.align(Alignment.BottomStart).padding(14.dp)) {
            BasicText(name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MoriviaText.Heading.copy(color = Color.White))
            BasicText(detail, maxLines = 1, style = MoriviaText.Small.copy(color = Color.White.copy(alpha = 0.7f)))
        }
        // The border stays visible above the picture.
        Box(Modifier.fillMaxSize().border(2.dp, if (focused) Color.White else Color.Transparent, shape))
    }
}

/** A collection or one of its folders, shown as a grid, rows or tabs. */
@Composable
internal fun CollectionScreen(row: HomeRow) {
    val c = collectionOf(row)
    if (c == null) {
        LaunchedEffect(Unit) { AppGraph.seeAll = null }
        return
    }
    val keys = c.folders.firstOrNull { it.id == row.folderId }?.catalogs ?: c.catalogs
    val cacheKey = row.key + "|" + keys.joinToString(",")
    var lists by remember(cacheKey) { mutableStateOf(loadedLists[cacheKey]) }
    LaunchedEffect(cacheKey) {
        if (lists != null) return@LaunchedEffect
        val all = AppGraph.collectionCatalogs()
        val loaded = coroutineScope {
            keys.mapNotNull { key -> all.firstOrNull { AppGraph.catalogKey(it.first, it.second) == key } }
                .map { (addon, catalog) ->
                    async { runCatching { HomeRow(addon, catalog, AppGraph.addons.rowTitles(addon, catalog), parent = row) }.getOrNull() }
                }
                .awaitAll()
                .filterNotNull()
                .filter { it.items.isNotEmpty() }
        }
        if (loaded.isNotEmpty()) loadedLists[cacheKey] = loaded
        lists = loaded
    }

    val background = LocalMoriviaSurfaces.current.background
    Box(Modifier.fillMaxSize()) {
        if (c.backdrop != null) {
            Box(Modifier.fillMaxWidth().height(250.dp)) {
                AsyncImage(model = c.backdrop, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to background.copy(alpha = 0.35f), 1f to background)))
                // Melts into the side menu instead of ending in a hard edge.
                Box(Modifier.fillMaxSize().background(startToEnd(0f to background, 0.2f to Color.Transparent)))
            }
        }
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.padding(start = 48.dp, top = if (c.backdrop != null) 76.dp else 36.dp, end = 48.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                BasicText(row.name, style = MoriviaText.Display.copy(color = Color.White))
                if (row.folderId != null) {
                    Spacer(Modifier.width(14.dp))
                    BasicText(c.title, style = MoriviaText.Body.copy(color = MoriviaColors.TextTertiary), modifier = Modifier.padding(bottom = 4.dp))
                }
            }
            Spacer(Modifier.height(12.dp))
            val shown = lists
            when {
                shown == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { MoriviaSpinner() }
                shown.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    BasicText(stringResource(R.string.collections_empty), style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary))
                }
                c.view == TitleCollection.VIEW_ROWS -> CollectionRows(row.key, shown)
                c.view == TitleCollection.VIEW_TABS -> CollectionTabs(row, shown, c.combine)
                else -> CatalogGrid(row.copy(items = together(shown)), fixed = true)
            }
        }
    }
}

/** Titles from each list in turn, each title once. */
private fun together(lists: List<HomeRow>): List<MetaPreview> = buildList {
    for (i in 0 until (lists.maxOfOrNull { it.items.size } ?: 0)) lists.forEach { list -> list.items.getOrNull(i)?.let(::add) }
}.distinctBy { it.id }

@Composable
private fun CollectionRows(pageKey: String, lists: List<HomeRow>) {
    var focusKey by rememberSaveable(pageKey) { mutableStateOf("${lists.first().key}|${lists.first().items.first().id}") }
    var restoreKey by remember { mutableStateOf(focusKey) }
    // Back from a title shows this page as it was left; focus goes back to the card that had it.
    val returns = com.morivia.tv.design.LocalReturns.current
    LaunchedEffect(returns) { if (returns > 0) restoreKey = focusKey }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 8.dp, bottom = 48.dp),
        verticalArrangement = Arrangement.spacedBy(26.dp),
    ) {
        items(lists, key = { it.key }) { list -> CatalogRow(list, restoreKey, onFocused = { focusKey = it; restoreKey = FOCUS_RESTORED }) }
    }
}

@Composable
private fun CollectionTabs(row: HomeRow, lists: List<HomeRow>, combine: Boolean) {
    val all = stringResource(R.string.collections_all)
    val tabs = remember(row.key, lists, combine) {
        val everything = if (combine && lists.size > 1) listOf(row.copy(items = together(lists), title = all)) else emptyList()
        everything + lists
    }
    val combined = combine && lists.size > 1
    var picked by rememberSaveable(row.key) { mutableIntStateOf(0) }
    // Only the first showing moves focus into the grid; picking a tab keeps focus on the tab.
    var changed by remember { mutableStateOf(false) }
    val index = picked.coerceIn(0, tabs.lastIndex)
    val shown = tabs[index]
    val entry272 = androidx.compose.foundation.lazy.rememberLazyListState()
    LazyRow(
        state = entry272,
        modifier = Modifier.enterAtStart(entry272),
        contentPadding = PaddingValues(horizontal = 48.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        itemsIndexed(tabs, key = { _, t -> t.key }) { i, tab ->
            val repeated = tabs.count { it.name == tab.name } > 1
            SelectChip(
                if (repeated) "${tab.name} · ${typeLabel(tab.catalog.type)}" else tab.name,
                selected = i == index,
                onClick = { changed = true; picked = i },
            )
        }
    }
    key(shown.key) { CatalogGrid(shown, fixed = combined && index == 0, takeFocus = !changed) }
}
