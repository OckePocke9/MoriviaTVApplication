package com.morivia.tv.main

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.morivia.tv.AppGraph
import com.morivia.tv.R
import com.morivia.tv.data.ProfileSettings
import com.morivia.tv.design.Choice
import com.morivia.tv.design.ChoiceDialog
import com.morivia.tv.design.SettingRow
import com.morivia.tv.design.TextEntryDialog
import com.morivia.tv.design.SettingToggle

/** Settings → Layout: how Home, its rows and cards look for this profile. */
@Composable
internal fun LayoutPane() {
    val s = AppGraph.settings
    val d = AppGraph.defaults
    var choosingSize by remember { mutableStateOf(false) }
    var choosingShowcase by remember { mutableStateOf(false) }
    var editingPosters by remember { mutableStateOf(false) }
    val showcaseTimes = listOf(0, 1, 2, 5, 10, 20).map { minutes ->
        Choice(
            minutes.toString(),
            if (minutes == 0) stringResource(R.string.plugins_off) else pluralStringResource(R.plurals.layout_showcase_after, minutes, minutes),
        )
    }
    val sizes = listOf(
        Choice(ProfileSettings.CARD_SMALL, stringResource(R.string.layout_small)),
        Choice(ProfileSettings.CARD_MEDIUM, stringResource(R.string.layout_medium)),
        Choice(ProfileSettings.CARD_LARGE, stringResource(R.string.layout_large)),
    )
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        PaneTitle(stringResource(R.string.settings_layout))
        SettingRow(
            stringResource(R.string.layout_card_size),
            subtitle = when (s.cardSize) {
                    ProfileSettings.CARD_SMALL -> stringResource(R.string.layout_small)
                    ProfileSettings.CARD_LARGE -> stringResource(R.string.layout_large)
                    else -> stringResource(R.string.layout_medium)
                },
            isDefault = s.cardSize == d.cardSize,
            onClick = { choosingSize = true },
        )
        SettingToggle(stringResource(R.string.layout_landscape), default = d.landscapeCards, checked = s.landscapeCards, onChange = s::changeLandscapeCards)
        SettingToggle(stringResource(R.string.layout_labels), default = d.posterLabels, checked = s.posterLabels, onChange = s::changePosterLabels)
        SettingToggle(stringResource(R.string.layout_library_marks), subtitle = stringResource(R.string.layout_library_marks_sub), default = d.libraryMarks, checked = s.libraryMarks, onChange = s::changeLibraryMarks)
        SettingToggle(stringResource(R.string.layout_hero), default = d.showHero, checked = s.showHero, onChange = s::changeShowHero)
        SettingToggle(stringResource(R.string.layout_full_hero), default = d.fullHero, checked = s.fullHero, onChange = s::changeFullHero)
        SettingToggle(stringResource(R.string.layout_hero_trailers), subtitle = stringResource(R.string.layout_hero_trailers_sub), default = d.heroTrailers, checked = s.heroTrailers, onChange = s::changeHeroTrailers)
        SettingToggle(stringResource(R.string.layout_continue), default = d.showContinue, checked = s.showContinue, onChange = s::changeShowContinue)
        SettingToggle(stringResource(R.string.layout_new_episodes), subtitle = stringResource(R.string.layout_new_episodes_sub), default = d.showNewEpisodes, checked = s.showNewEpisodes, onChange = s::changeShowNewEpisodes)
        SettingToggle(stringResource(R.string.layout_live_row), subtitle = stringResource(R.string.layout_live_row_sub), default = d.showLiveRow, checked = s.showLiveRow, onChange = s::changeShowLiveRow)
        SettingToggle(stringResource(R.string.layout_home_row), subtitle = stringResource(R.string.layout_home_row_sub), default = d.homeScreenRow, checked = s.homeScreenRow, onChange = s::changeHomeScreenRow)
        SettingToggle(stringResource(R.string.layout_furthest), subtitle = stringResource(R.string.layout_furthest_sub), default = d.nextFromFurthest, checked = s.nextFromFurthest, onChange = s::changeNextFromFurthest)
        SettingToggle(stringResource(R.string.layout_unaired), default = d.showUnaired, checked = s.showUnaired, onChange = s::changeShowUnaired)
        SettingToggle(stringResource(R.string.layout_hide_unreleased), default = d.hideUnreleased, checked = s.hideUnreleased, onChange = s::changeHideUnreleased)
        SettingToggle(stringResource(R.string.layout_type), default = d.showCatalogType, checked = s.showCatalogType, onChange = s::changeShowCatalogType)
        SettingToggle(stringResource(R.string.layout_addon), default = d.showAddonName, checked = s.showAddonName, onChange = s::changeShowAddonName)
        SettingToggle(
            stringResource(R.string.layout_blur),
            subtitle = stringResource(R.string.layout_blur_sub),
            default = d.blurUnwatched, checked = s.blurUnwatched,
            onChange = s::changeBlurUnwatched,
        )
        SettingToggle(stringResource(R.string.layout_glow), default = d.focusGlow, checked = s.focusGlow, onChange = s::changeFocusGlow)
        SettingToggle(stringResource(R.string.layout_sidebar_names), default = d.sidebarNames, checked = s.sidebarNames, onChange = s::changeSidebarNames)
        SettingToggle(stringResource(R.string.layout_reduce_motion), subtitle = stringResource(R.string.layout_reduce_motion_sub), default = d.reduceMotion, checked = s.reduceMotion, onChange = s::changeReduceMotion)
        SettingRow(
            stringResource(R.string.layout_showcase),
            subtitle = stringResource(R.string.layout_showcase_sub) + "  ·  " + (showcaseTimes.firstOrNull { it.key == s.showcaseMinutes.toString() }?.label ?: pluralStringResource(R.plurals.layout_showcase_after, s.showcaseMinutes, s.showcaseMinutes)),
            isDefault = s.showcaseMinutes == d.showcaseMinutes,
            onClick = { choosingShowcase = true },
        )
        SettingRow(
            stringResource(R.string.layout_poster_pattern),
            subtitle = s.posterPattern.ifBlank { stringResource(R.string.layout_poster_pattern_sub) },
            isDefault = s.posterPattern.isBlank(),
            onClick = { editingPosters = true },
        )
        Heading(stringResource(R.string.layout_detail_page))
        listOf(
            "cast" to R.string.detail_cast,
            "collection" to R.string.layout_detail_collection,
            "trailers" to R.string.detail_trailers,
            "similar" to R.string.detail_similar,
            "comments" to R.string.detail_comments,
            "companies" to R.string.detail_companies,
        ).forEach { (section, name) ->
            SettingToggle(stringResource(name), default = true, checked = section !in s.hiddenDetail, onChange = { s.showDetail(section, it) })
        }
    }
    if (editingPosters) {
        TextEntryDialog(
            title = stringResource(R.string.layout_poster_pattern),
            hint = "https://…/{imdb}.jpg",
            confirmLabel = stringResource(R.string.editor_save),
            busy = false,
            error = null,
            message = stringResource(R.string.layout_poster_pattern_help),
            initial = s.posterPattern,
            allowBlank = true,
            onConfirm = { s.changePosterPattern(it); editingPosters = false },
            onDismiss = { editingPosters = false },
        )
    }
    if (choosingShowcase) {
        ChoiceDialog(
            stringResource(R.string.layout_showcase),
            showcaseTimes,
            s.showcaseMinutes.toString(),
            default = d.showcaseMinutes.toString(),
            onPick = { s.changeShowcaseMinutes(it.toInt()); choosingShowcase = false },
            onDismiss = { choosingShowcase = false },
        )
    }
    if (choosingSize) {
        ChoiceDialog(
            stringResource(R.string.layout_card_size),
            sizes,
            s.cardSize,
            default = d.cardSize,
            onPick = { s.changeCardSize(it); choosingSize = false },
            onDismiss = { choosingSize = false },
        )
    }
}
