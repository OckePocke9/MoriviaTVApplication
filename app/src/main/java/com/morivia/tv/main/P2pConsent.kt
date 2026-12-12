package com.morivia.tv.main

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.morivia.tv.R
import com.morivia.tv.design.CapsuleButton
import com.morivia.tv.design.MoriviaColors
import com.morivia.tv.design.MoriviaDialog
import com.morivia.tv.design.MoriviaText

/** The notice about peer-to-peer, read before torrent sources are shown. "Not now" has the focus. */
@Composable
internal fun P2pConsentDialog(onAllow: () -> Unit, onDismiss: () -> Unit) {
    val requester = remember { FocusRequester() }
    MoriviaDialog(onDismiss = onDismiss, width = 640.dp) {
        LaunchedEffect(Unit) { runCatching { requester.requestFocus() } }
        BasicText(stringResource(R.string.p2p_title), style = MoriviaText.Title.copy(color = Color.White))
        Spacer(Modifier.height(14.dp))
        BasicText(stringResource(R.string.p2p_body), style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary))
        Spacer(Modifier.height(24.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            CapsuleButton(stringResource(R.string.p2p_not_now), onClick = onDismiss, modifier = Modifier.focusRequester(requester), primary = true)
            CapsuleButton(stringResource(R.string.p2p_allow), onClick = onAllow)
        }
    }
}
