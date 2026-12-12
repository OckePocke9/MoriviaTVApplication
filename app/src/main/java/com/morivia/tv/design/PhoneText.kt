package com.morivia.tv.design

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
import com.morivia.tv.R
import com.morivia.tv.data.KeyAnswer
import com.morivia.tv.data.PhonePageTexts
import com.morivia.tv.data.PhoneServer

/**
 * Typing a field on the phone: a page on the TV's own network, opened with the QR code, with one
 * field. What is sent fills the TV's field; nothing leaves the home network.
 */
@Composable
internal fun PhoneTextDialog(title: String, onText: (String) -> Unit, onDismiss: () -> Unit) {
    val sent = stringResource(R.string.phone_text_sent)
    val texts = PhonePageTexts(
        title = title, addons = "", address = "", add = "", collections = "", import = "",
        send = stringResource(R.string.phone_page_send), sent = sent, plugins = "", key = title,
    )
    val server = remember {
        PhoneServer(texts, emptyList(), emptyList(), emptyList(), onKey = { typed -> onText(typed); KeyAnswer(true, sent) }) {}
    }
    DisposableEffect(server) { onDispose { server.close() } }
    val button = remember { FocusRequester() }
    MoriviaDialog(onDismiss = onDismiss, width = 640.dp) {
        LaunchedEffect(Unit) { runCatching { button.requestFocus() } }
        BasicText(stringResource(R.string.phone_text_title), style = MoriviaText.Title.copy(color = Color.White))
        Spacer(Modifier.height(18.dp))
        val url = server.url
        if (url == null) {
            BasicText(stringResource(R.string.phone_no_network), style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary))
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(190.dp).clip(RoundedCornerShape(14.dp)).background(Color.White).padding(14.dp)) {
                    QrCode(url, Modifier.fillMaxSize())
                }
                Spacer(Modifier.width(24.dp))
                Column {
                    BasicText(stringResource(R.string.phone_text_scan), style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary))
                    Spacer(Modifier.height(12.dp))
                    BasicText(url, style = MoriviaText.Small.copy(color = Color.White))
                }
            }
        }
        Spacer(Modifier.height(22.dp))
        CapsuleButton(stringResource(R.string.addons_close), onClick = onDismiss, modifier = Modifier.focusRequester(button))
    }
}
