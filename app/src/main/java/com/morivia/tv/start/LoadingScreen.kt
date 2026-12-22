package com.morivia.tv.start

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.fillMaxSize
import com.morivia.tv.design.MoriviaLoadingLine
import com.morivia.tv.design.MoriviaStage
import com.morivia.tv.design.MoriviaTheme
import com.morivia.tv.design.MoriviaWordmark

/**
 * Loading screen: the Morivia name with a loading line under it, on the same lit stage as Who's watching, in the
 * colour of the profile used last (or just chosen), so nothing changes colour or place from one to the other.
 */
@Composable
fun LoadingScreen(theme: MoriviaTheme, lit: Boolean = true) {
    // After a profile is chosen it is up at once (380): the root's fade from Who's watching
    // already brings it in, and a second fade of its own after that only held it back. As the app's first screen it
    // still fades in out of the dark.
    val first = remember { !LoadingEntry.fromProfile.also { LoadingEntry.fromProfile = false } }
    val shown = remember { androidx.compose.animation.core.Animatable(if (first) 0f else 1f) }
    // The name keeps the look it had on the first frame to the last: a profile's settings landing while this screen
    // shows (its typeface, its App icon choice, or what the account sync brings) never restyle it mid-way.
    val font = remember { com.morivia.tv.design.JakartaSans }
    val markFollows = remember { com.morivia.tv.AppGraph.settings.iconFollowsTheme }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        // The fade starts once the first heavy frames are over (fonts, the mark, the stage), so every step of it shows.
        if (!first) return@LaunchedEffect
        com.morivia.tv.design.settle()
        shown.animateTo(1f, androidx.compose.animation.core.tween(520, easing = androidx.compose.animation.core.FastOutSlowInEasing))
    }
    val page: @Composable (@Composable androidx.compose.foundation.layout.BoxScope.() -> Unit) -> Unit = { body ->
        if (lit) MoriviaStage(theme, content = body)
        else androidx.compose.foundation.layout.Box(Modifier.fillMaxSize(), content = body)
    }
    page {
        Column(
            // Each piece is drawn at the fade's strength, without a picture of the whole first (cheaper on a TV's chip).
            Modifier.align(Alignment.Center).graphicsLayer { alpha = shown.value; compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.ModulateAlpha },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(40.dp),
        ) {
            MoriviaWordmark(markSize = com.morivia.tv.design.START_MARK_SIZE, textSize = com.morivia.tv.design.START_MARK_TEXT, theme = theme, markFollowsTheme = markFollows, fontFamily = font)
            MoriviaLoadingLine(theme)
        }
    }
}

/** How the next loading screen comes (380). */
object LoadingEntry {
    /** Set as a profile is chosen: that loading screen is up at once, with no fade of its own. */
    @Volatile var fromProfile = false
}
