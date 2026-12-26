package com.morivia.tv.design

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp

/**
 * A one-line text field for the remote: glass, a white edge in focus, and Up/Down move
 * to the controls above and below instead of staying in the field.
 */
@Composable
fun MoriviaField(
    value: String,
    onChange: (String) -> Unit,
    hint: String,
    modifier: Modifier = Modifier,
    password: Boolean = false,
    keyboardType: KeyboardType = KeyboardType.Text,
    enabled: Boolean = true,
    up: FocusRequester? = null,
    down: FocusRequester? = null,
    /** The keyboard's key is Done and runs [onDone], even with a control below (the last field of a form). */
    doneKey: Boolean = false,
    onDone: () -> Unit = {},
) {
    val keyboard = LocalSoftwareKeyboardController.current
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val shape = RoundedCornerShape(14.dp)
    BasicTextField(
        value = value,
        onValueChange = onChange,
        singleLine = true,
        enabled = enabled,
        interactionSource = interaction,
        textStyle = MoriviaText.Body.copy(color = Color.White),
        cursorBrush = SolidColor(Color.White),
        visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(
            keyboardType = if (password) KeyboardType.Password else keyboardType,
            imeAction = if (down != null && !doneKey) ImeAction.Next else ImeAction.Done,
            autoCorrectEnabled = false,
        ),
        keyboardActions = KeyboardActions(
            onNext = { runCatching { down?.requestFocus() } },
            onDone = {
                keyboard?.hide()
                onDone()
            },
        ),
        modifier = modifier
            .typedIn()
            .fillMaxWidth()
            .onPreviewKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                val target = when (e.key) {
                    Key.DirectionDown -> down
                    Key.DirectionUp -> up
                    else -> null
                } ?: return@onPreviewKeyEvent false
                keyboard?.hide()
                runCatching { target.requestFocus() }
                true
            }
            .clip(shape)
            .background(MoriviaColors.GlassFocus)
            .border(2.dp, if (focused) Color.White else Color.Transparent, shape)
            .padding(horizontal = 18.dp, vertical = 16.dp),
        decorationBox = { inner ->
            Box {
                if (value.isEmpty()) BasicText(hint, style = MoriviaText.Body.copy(color = MoriviaColors.TextTertiary))
                inner()
            }
        },
    )
}
