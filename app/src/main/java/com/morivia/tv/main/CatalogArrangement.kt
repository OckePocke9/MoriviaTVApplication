package com.morivia.tv.main

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.morivia.tv.AppGraph
import com.morivia.tv.R
import com.morivia.tv.design.Choice
import com.morivia.tv.design.ChoiceDialog
import com.morivia.tv.design.MoriviaColors
import com.morivia.tv.design.MoriviaText
import com.morivia.tv.design.SettingRow

/** Every add-on catalog in Home's order: move it, pin it to the top, or keep it off Home. */
@Composable
internal fun CatalogArrangement() {
    val settings = AppGraph.settings
    val all = AppGraph.homeCatalogs()
    if (all.isEmpty()) return
    val ordered = settings.arranged(all) { (addon, catalog) -> AppGraph.catalogKey(addon, catalog) }
    val keys = ordered.map { (addon, catalog) -> AppGraph.catalogKey(addon, catalog) }
    var open by remember { mutableStateOf<String?>(null) }

    Spacer(Modifier.height(14.dp))
    BasicText(stringResource(R.string.catalogs_title), style = MoriviaText.RowTitle.copy(color = Color.White))
    BasicText(stringResource(R.string.catalogs_intro), style = MoriviaText.Small.copy(color = MoriviaColors.TextSecondary))
    ordered.forEach { (addon, catalog) ->
        val key = AppGraph.catalogKey(addon, catalog)
        val hidden = key in settings.hiddenCatalogs
        // Keyed, so the focus moves along with a catalog that is moved.
        androidx.compose.runtime.key(key) {
            SettingRow(
                title = catalog.name + "  ·  " + typeLabel(catalog.type),
                subtitle = if (hidden) addon.name + "  ·  " + stringResource(R.string.catalogs_hidden) else addon.name,
                onClick = { open = key },
            )
        }
    }

    val key = open ?: return
    val index = keys.indexOf(key)
    if (index < 0) return
    val hidden = key in settings.hiddenCatalogs
    val choices = buildList {
        if (index > 0) {
            add(Choice("up", stringResource(R.string.addons_move_up)))
            add(Choice("top", stringResource(R.string.catalogs_pin)))
        }
        if (index < keys.lastIndex) add(Choice("down", stringResource(R.string.addons_move_down)))
        val featured = key in settings.heroCatalogs
        add(Choice("hero", stringResource(if (featured) R.string.catalogs_unfeature else R.string.catalogs_feature)))
        add(Choice("hide", stringResource(if (hidden) R.string.catalogs_show else R.string.catalogs_hide)))
    }
    fun moveTo(target: Int) {
        settings.changeCatalogOrder(keys.toMutableList().also { it.add(target, it.removeAt(index)) })
    }
    ChoiceDialog(
        ordered[index].second.name + "  ·  " + typeLabel(ordered[index].second.type),
        choices,
        "",
        onPick = { picked ->
            open = null
            when (picked) {
                "up" -> moveTo(index - 1)
                "down" -> moveTo(index + 1)
                "top" -> moveTo(0)
                "hide" -> settings.setCatalogHidden(key, !hidden)
                "hero" -> settings.setHeroCatalog(key, key !in settings.heroCatalogs)
            }
        },
        onDismiss = { open = null },
    )
}
