package com.morivia.tv.main

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.morivia.tv.AppGraph
import com.morivia.tv.R
import com.morivia.tv.data.KeyAnswer
import com.morivia.tv.data.PhonePageTexts
import com.morivia.tv.data.PhoneServer
import com.morivia.tv.design.CapsuleButton
import com.morivia.tv.design.MoriviaColors
import com.morivia.tv.design.MoriviaDialog
import com.morivia.tv.design.MoriviaText
import com.morivia.tv.design.QrCode
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The add-ons page on morivia.app, where a signed-in viewer manages a profile's add-ons from a phone or computer. */
object AddonsWeb {
    /** The page; the profile's number on the account follows as `?profile=`, and nothing else. */
    const val ADDRESS = "https://morivia.app/addons"

    /** The address as a person types it. */
    const val SHORT = "morivia.app/addons"

    /** How often the TV reads its add-on list while the page may be open on a phone, and for how long at most. */
    const val REFRESH_MS = 4_000L
    const val REFRESH_FOR_MS = 10 * 60_000L

    fun address(profile: Int): String = "$ADDRESS?profile=$profile"
}

/**
 * Add from your phone, on Set up add-ons (388). With an account the phone goes to the add-ons page on morivia.app for
 * this profile, and the TV reads its add-on list every few seconds while this is open (and once as it closes), so a new
 * add-on comes in by itself. Without an account it is a page on the TV itself, for one add-on address at a time; it
 * shows nothing that is already on the TV. Nothing is ever suggested or filled in for the viewer.
 *
 * Every text stands under the heading and keeps its place: the count of add-ons has its line from the start.
 */
@Composable
internal fun AddonPhoneDialog(title: String = stringResource(R.string.experience_addons_phone), onDone: () -> Unit) {
    val profile = remember { AppGraph.sync.addonPageNumber() }
    val button = remember { FocusRequester() }
    MoriviaDialog(onDismiss = onDone, width = 720.dp) {
        LaunchedEffect(Unit) { runCatching { button.requestFocus() } }
        BasicText(title, style = MoriviaText.Title.copy(color = Color.White))
        Spacer(Modifier.height(18.dp))
        if (profile != null) AccountPage(profile) else TvPage()
        Spacer(Modifier.height(14.dp))
        AddonCount()
        Spacer(Modifier.height(18.dp))
        CapsuleButton(stringResource(R.string.addons_close), onClick = onDone, modifier = Modifier.focusRequester(button))
    }
}

@Composable
private fun AccountPage(profile: Int) {
    // The account's list, read now and then while the phone may be on the page, and once more as this closes.
    LaunchedEffect(Unit) {
        val until = System.currentTimeMillis() + AddonsWeb.REFRESH_FOR_MS
        while (System.currentTimeMillis() < until) {
            delay(AddonsWeb.REFRESH_MS)
            AppGraph.sync.refreshAddons()
        }
    }
    DisposableEffect(Unit) { onDispose { AppGraph.scope.launch { AppGraph.sync.refreshAddons() } } }
    val name = AppGraph.profiles.active?.name.orEmpty()
    Row(verticalAlignment = Alignment.CenterVertically) {
        Code(AddonsWeb.address(profile))
        Spacer(Modifier.width(28.dp))
        Column {
            BasicText(stringResource(R.string.addons_web_where, AddonsWeb.SHORT, name), style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary))
            Spacer(Modifier.height(12.dp))
            BasicText(stringResource(R.string.addons_web_account), style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary))
        }
    }
}

@Composable
private fun TvPage() {
    val texts = PhonePageTexts(
        title = stringResource(R.string.addons_tv_page_title),
        addons = "",
        address = "",
        add = "",
        collections = "",
        import = "",
        send = stringResource(R.string.phone_page_add),
        sent = "",
        plugins = "",
        key = stringResource(R.string.phone_page_url),
    )
    val failed = stringResource(R.string.addons_install_failed)
    // The add-on's name goes where the mark is once it is known.
    val added = stringResource(R.string.addons_tv_page_added, NAME_MARK)
    // One address at a time from the phone; the phone is told at once whether it worked. Nothing on the TV is shown there.
    val server = remember {
        PhoneServer(texts, emptyList(), emptyList(), emptyList(), onKey = { typed ->
            val addon = kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.Main) {
                runCatching { AppGraph.addons.install(typed, byUser = true) }.getOrNull()
            }
            if (addon != null) {
                AppGraph.showNotice(R.string.addons_installed)
                KeyAnswer(true, added.replace(NAME_MARK, addon.name))
            } else {
                KeyAnswer(false, failed)
            }
        }) {}
    }
    DisposableEffect(server) { onDispose { server.close() } }
    BasicText(stringResource(R.string.addons_tv_page_here), style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary))
    Spacer(Modifier.height(18.dp))
    val url = server.url
    if (url == null) {
        BasicText(stringResource(R.string.phone_no_network), style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary))
    } else {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Code(url)
            Spacer(Modifier.width(28.dp))
            BasicText(url, style = MoriviaText.Small.copy(color = Color.White))
        }
    }
    Spacer(Modifier.height(18.dp))
    BasicText(stringResource(R.string.addons_tv_page_account), style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary))
}

@Composable
private fun Code(text: String) {
    Box(Modifier.size(190.dp).clip(RoundedCornerShape(14.dp)).background(Color.White).padding(14.dp)) {
        QrCode(text, Modifier.fillMaxSize())
    }
}

/** How many add-ons the profile has, on a line kept from the start; a new one comes in softly. */
@Composable
private fun AddonCount() {
    val n = AppGraph.addons.addons.size
    androidx.compose.animation.Crossfade(n, animationSpec = com.morivia.tv.design.railMotion(), label = "phoneAddonCount") { count ->
        BasicText(
            if (count > 0) stringResource(R.string.experience_addons_count, count) else " ",
            style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary),
        )
    }
}

private const val NAME_MARK = "\u0000"
