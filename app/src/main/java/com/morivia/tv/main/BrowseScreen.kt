package com.morivia.tv.main

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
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

/** The Movies or Series tab: one row per catalog of that type, then one row per genre. */
@Composable
fun BrowseScreen(type: String, title: String) {
    val rows = remember(type, AppGraph.addons.revision) { AppGraph.browse.rows(type) }
    var focusKey by rememberSaveable { mutableStateOf("") }
    var restoreKey by remember { mutableStateOf(focusKey) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 36.dp, bottom = 48.dp),
        verticalArrangement = Arrangement.spacedBy(28.dp),
    ) {
        item("title") {
            BasicText(title, modifier = Modifier.padding(start = 48.dp), style = MoriviaText.Display.copy(color = Color.White))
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
            LaunchedEffect(pager) { if (pager.items.isEmpty()) pager.loadMore() }
            when {
                pager.items.isNotEmpty() -> {
                    val home = HomeRow(row.source.addon, row.source.catalog, pager.items, pager.extras, row.title)
                    // The first visit starts on the first title of the first row.
                    val restore = if (restoreKey.isEmpty() && index == 0) "${home.key}|${pager.items.first().id}" else restoreKey
                    CatalogRow(home, restore, onFocused = { focusKey = it; restoreKey = FOCUS_RESTORED }, showType = false)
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
