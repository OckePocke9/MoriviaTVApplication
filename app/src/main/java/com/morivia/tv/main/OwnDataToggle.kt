package com.morivia.tv.main

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.morivia.tv.AppGraph
import com.morivia.tv.data.OwnData
import com.morivia.tv.design.SettingToggle

/**
 * Profiles 2–6 only: plugins, Collections or media servers of the profile's own, or the first profile's (382), in
 * the very form of Own add-ons.
 */
@Composable
internal fun OwnDataToggle(kind: OwnData, title: Int, on: Int, off: Int) {
    val profiles = AppGraph.profiles
    val profileId = profiles.activeId ?: return
    if (profileId == profiles.primaryId) return
    val own = profiles.ownsData(profileId, kind)
    SettingToggle(
        title = stringResource(title),
        checked = own,
        onChange = { AppGraph.changeOwnData(kind, it) },
        subtitle = if (own) stringResource(on) else stringResource(off, profiles.profiles.firstOrNull()?.name.orEmpty()),
        softSubtitle = true,
    )
}
