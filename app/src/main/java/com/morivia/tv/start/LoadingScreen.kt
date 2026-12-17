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
    val shown = remember { androidx.compose.animation.core.Animatable(0f) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        shown.animateTo(1f, androidx.compose.animation.core.tween(520, easing = androidx.compose.animation.core.FastOutSlowInEasing))
    }
    val page: @Composable (@Composable androidx.compose.foundation.layout.BoxScope.() -> Unit) -> Unit = { body ->
        if (lit) MoriviaStage(theme, content = body)
        else androidx.compose.foundation.layout.Box(Modifier.fillMaxSize(), content = body)
    }
    page {
        Column(
            Modifier.align(Alignment.Center).graphicsLayer { alpha = shown.value },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(40.dp),
        ) {
            MoriviaWordmark(markSize = com.morivia.tv.design.START_MARK_SIZE, textSize = com.morivia.tv.design.START_MARK_TEXT, theme = theme, markFollowsTheme = com.morivia.tv.AppGraph.settings.iconFollowsTheme)
            MoriviaLoadingLine(theme)
        }
    }
}
