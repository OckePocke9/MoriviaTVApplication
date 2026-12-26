package com.morivia.tv.design

import androidx.activity.compose.BackHandler
import kotlinx.coroutines.launch
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.lerp
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.morivia.tv.R

private val RowSide = 20.dp


/**
 * Which setting had focus, so Settings can give it back after a dialog, another screen (a profile, Who's
 * watching) or a new theme took it away, instead of starting over at the list of sections.
 */
object SettingsFocus {
    /** The setting last in focus. */
    var last: String? = null

    /** The setting to come back to after another screen (a profile, Who's watching) that it opened. */
    var returnTo: String? = null

    /** The setting to come back to has another name now, or [name] is the one nearest to it (395). */
    fun returnToRow(name: String) {
        returnTo = returnTo?.let { it.substringBefore('/') + "/" + name }
    }

    /** Until when (uptime) [returnTo] holds; 0 for as long as it takes. */
    var returnBy = 0L

    /** The setting that should take focus again as soon as it is on screen. */
    var pending by mutableStateOf<String?>(null)

    /**
     * A direction pressed while the sign-in pages faded out on the way back here (the owner, 377): it moves one step from
     * the setting that takes focus back, once that has it. Held only until [moveBy] (uptime).
     */
    var moveAfter: androidx.compose.ui.focus.FocusDirection? = null
    var moveBy = 0L

    /** Until when (uptime) a setting coming back has not got focus yet: a direction pressed meanwhile waits in [moveAfter]. */
    @Volatile var holdUntil = 0L
    val holding: Boolean get() = android.os.SystemClock.uptimeMillis() < holdUntil

    /** Holds the directions from now until the setting coming back has focus, for a moment at most. */
    fun holdForReturn() {
        holdUntil = android.os.SystemClock.uptimeMillis() + HOLD_MS
    }

    private const val HOLD_MS = 1_200L
}

/** Remembers this setting as the one in focus, and takes focus back when Settings asks for it ([SettingsFocus]). */
fun Modifier.settingsFocus(name: String): Modifier = composed {
    // Only the settings on Settings' own page: not a profile editor's rows, nor a dialog's.
    val section = LocalSettingsSection.current
    if (section == null || LocalInDialog.current) return@composed Modifier
    val key = "$section/$name"
    val requester = remember { FocusRequester() }
    val focused = remember { booleanArrayOf(false) }
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    if (SettingsFocus.pending == key) {
        LaunchedEffect(Unit) {
            // Coming back from another screen, the page may still be fading in, or the screen that is going may
            // still clear focus: ask again each frame, for at most a second, until focus has stayed a few frames.
            // Once the viewer presses a key with focus here, it is theirs: it is never taken back behind them (377).
            var kept = 0
            var heldSince = 0L
            SettingsFocus.holdForReturn()
            try {
            repeat(60) {
                androidx.compose.runtime.withFrameNanos { }
                if (SettingsFocus.pending != key) return@LaunchedEffect
                // Moved on from here by the viewer: focus is theirs, wherever it went.
                if (heldSince != 0L && com.morivia.tv.AppGraph.lastMoveAt > heldSince) { SettingsFocus.pending = null; return@LaunchedEffect }
                if (focused[0]) {
                    if (heldSince == 0L) {
                        heldSince = android.os.SystemClock.uptimeMillis()
                        SettingsFocus.holdUntil = 0L
                    }
                    val move = SettingsFocus.moveAfter
                    SettingsFocus.moveAfter = null
                    if (move != null && android.os.SystemClock.uptimeMillis() <= SettingsFocus.moveBy) {
                        SettingsFocus.pending = null
                        focusManager.moveFocus(move)
                        return@LaunchedEffect
                    }
                    if (++kept >= 4) { SettingsFocus.pending = null; return@LaunchedEffect }
                } else {
                    kept = 0
                    runCatching { requester.requestFocus() }
                }
            }
            } finally {
                SettingsFocus.holdUntil = 0L
            }
        }
    }
    focusRequester(requester).onFocusChanged {
        focused[0] = it.isFocused
        if (it.isFocused) SettingsFocus.last = key
    }
}

/** A settings row with a title, optional subtitle and something on the right (a switch or a value). */
@Composable
fun SettingRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    onClick: () -> Unit,
    leading: (@Composable () -> Unit)? = null,
    /** Whether the setting is as Morivia starts with it; null for rows that have no such choice. */
    isDefault: Boolean? = null,
    /** The row's colour when it is not focused; by default the theme's card colour. */
    restColor: Color? = null,
    /** A new subtitle fades in over the old one instead of switching at once. */
    softSubtitle: Boolean = false,
    trailing: @Composable (focused: Boolean) -> Unit = {},
) {
    // In a section being built row by row, the row waits for its frame.
    val staged = paneRow() ?: return
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val surfaces = LocalMoriviaSurfaces.current
    val shape = RoundedCornerShape(16.dp)
    // Focus lights the row up as softly as the side menu does.
    val light = focusLight(focused)
    val rest = restColor ?: surfaces.cardRest
    Row(
        modifier
            .then(staged)
            .settingsFocus(title)
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .clip(shape)
            .drawBehind { drawRect(if (light >= 1f) Color.White else androidx.compose.ui.graphics.lerp(rest, Color.White, light)) }
            .border(1.dp, if (focused || restColor != null || surfaces.cardRest != Color.Black) Color.Transparent else Color.White.copy(alpha = 0.08f), shape)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = RowSide, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) {
            leading()
            Spacer(Modifier.width(16.dp))
        }
        Column(Modifier.weight(1f)) {
            BasicText(title, style = MoriviaText.RowTitle.copy(color = androidx.compose.ui.graphics.lerp(Color.White, MoriviaColors.InkDark, light)))
            if (subtitle != null) {
                Spacer(Modifier.height(3.dp))
                val subtitleStyle = MoriviaText.Small.copy(color = androidx.compose.ui.graphics.lerp(MoriviaColors.TextSecondary, MoriviaColors.InkDark.copy(alpha = 0.7f), light))
                if (softSubtitle) {
                    androidx.compose.animation.Crossfade(subtitle, animationSpec = railMotion(), label = "rowSubtitle") { shown ->
                        BasicText(shown, style = subtitleStyle)
                    }
                } else {
                    BasicText(subtitle, style = subtitleStyle)
                }
            }
        }
        Spacer(Modifier.width(16.dp))
        // What sits on the right turns dark halfway through the row lighting up, when it would show either way.
        trailing(light >= 0.5f)
    }
}

@Composable
fun SettingToggle(
    title: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    /** How the switch is out of the box. */
    default: Boolean? = null,
    /** A new subtitle fades in over the old one instead of switching at once. */
    softSubtitle: Boolean = false,
) {
    // TalkBack hears the row as a switch that is on or off.
    val described = modifier.semantics { role = Role.Switch; toggleableState = ToggleableState(checked) }
    SettingRow(title, described, subtitle, onClick = { onChange(!checked) }, isDefault = default?.let { checked == it }, softSubtitle = softSubtitle) { focused ->
        MoriviaSwitch(checked, focused)
    }
}

@Composable
fun MoriviaSwitch(checked: Boolean, focused: Boolean) {
    val theme = LocalMoriviaTheme.current
    // One movement drives the switch: thumb position and colours go together, so it never looks "on"
    // while the thumb is still at "off". Focus changes as softly as the row behind it.
    val on by animateFloatAsState(if (checked) 1f else 0f, focusMotion(), label = "switchOn")
    val off = androidx.compose.ui.graphics.lerp(Color.White.copy(alpha = 0.18f), MoriviaColors.InkDark.copy(alpha = 0.18f), focusLight(focused))
    // The theme's colour glides with the light where the page asks for it (387).
    val track = lerp(off, themeColor(theme.accent, "switchAccent"), on)
    val thumb = lerp(Color.White, themeColor(if (theme.isLight) MoriviaColors.InkDark else Color.White, "switchInk"), on)
    val thumbX = lerp(2.dp, 20.dp, on)
    Box(
        Modifier.size(width = 44.dp, height = 26.dp).clip(RoundedCornerShape(50)).background(track),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            Modifier
                .offset(x = thumbX)
                .size(22.dp)
                .clip(CircleShape)
                .background(thumb),
        )
    }
}

/**
 * Four-digit PIN entry over a dimmed page: on-screen digits for the D-pad, and the remote's number keys also work.
 * [onComplete] gets the four digits; the pad clears itself whenever [resetKey] changes. With [length] and
 * [shown] it also takes a code to be read back, such as a watch party's six digits.
 */
@Composable
fun PinPad(
    title: String,
    error: String?,
    resetKey: Any,
    onComplete: (String) -> Unit,
    onCancel: () -> Unit,
    length: Int = 4,
    /** The digits are shown as typed, not hidden behind dots. */
    shown: Boolean = false,
    /** False while the pad closes: it fades out the way it came, takes no more keys and lets focus go. */
    open: Boolean = true,
    /** Opened by a key that may still be held: OK does nothing here until it is pressed anew (see [ignoreHeldEnter]). */
    ignoreHeldKey: Boolean = false,
    /** False when the screen behind dims itself, so a dialog before the pad and the pad share one dim that never blinks. */
    scrim: Boolean = true,
    /** Until when (wall clock, ms) the PIN takes no tries after too many wrong ones: the pad counts down meanwhile (378). */
    blockedUntil: Long = 0L,
    /** A quiet line under the keys, such as where a forgotten PIN is reset (382); none when null. */
    note: String? = null,
    /** False hides [note] softly but keeps its room, so a pad that goes on to other steps keeps its size (387). */
    noteShown: Boolean = true,
    /** True while the typed PIN is being checked (391): a quiet "Checking…" comes in the message line if it takes a while. */
    checking: Boolean = false,
) {
    val padFocused = remember { booleanArrayOf(false) }
    // The lockout's countdown, once a second; the digits take no presses until it ends.
    // Read anew the moment a lockout starts: the first line shown and said is the whole wait, not counted from when the pad opened.
    var clock by remember(blockedUntil) { androidx.compose.runtime.mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(blockedUntil) {
        clock = System.currentTimeMillis()
        while (blockedUntil > clock) {
            kotlinx.coroutines.delay(((blockedUntil - clock) % 1000L).let { if (it == 0L) 1000L else it })
            clock = System.currentTimeMillis()
        }
    }
    val blocked = blockedUntil > clock
    // A quick answer shows nothing; only a check that takes longer than a moment says it is still going.
    var checkingShown by remember { mutableStateOf(false) }
    LaunchedEffect(checking) {
        if (checking) {
            kotlinx.coroutines.delay(CHECKING_AFTER_MS)
            checkingShown = true
        } else {
            checkingShown = false
        }
    }
    var digits by remember(resetKey) { mutableStateOf("") }
    // The last digit's dot is let grow in fully before the pad answers: the next step (confirm, or a wrong PIN) then
    // clears every dot and changes the words together, instead of the last dot flicking in and out at once.
    var answering by remember(resetKey) { mutableStateOf(false) }
    val first = remember { FocusRequester() }
    val surfaces = LocalMoriviaSurfaces.current
    // The pad opens softly, like the dialogs: the page dims while the card fades in and grows the last bit. Closing
    // plays it backwards. It is built and drawn unseen for a couple of frames first, so its first heavy frame is over
    // before it starts to move.
    val opened = remember { androidx.compose.animation.core.Animatable(0f) }
    var drawn by remember { mutableStateOf(false) }
    LaunchedEffect(open) {
        if (open && !drawn) {
            repeat(PAD_DRAWN_FRAMES) { androidx.compose.runtime.withFrameNanos { } }
            drawn = true
        }
        opened.animateTo(if (open) 1f else 0f, railMotion())
        // Opened while a dialog's window still had focus: focus comes to the pad once it is in.
        if (open && !padFocused[0]) runCatching { first.requestFocus() }
    }
    BackHandler(enabled = open, onBack = onCancel)
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    val answer = androidx.compose.runtime.rememberUpdatedState(onComplete)
    val stillOpen = androidx.compose.runtime.rememberUpdatedState(open)
    val scope = androidx.compose.runtime.rememberCoroutineScope()

    fun press(d: Char) {
        if (!open || answering || blocked || digits.length >= length) return
        digits += d
        if (digits.length == length) {
            val typed = digits
            answering = true
            scope.launch {
                if (!com.morivia.tv.AppGraph.settings.reduceMotion) kotlinx.coroutines.delay(RAIL_MS.toLong())
                answering = false
                if (stillOpen.value) answer.value(typed)
            }
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .drawBehind { if (scrim) drawRect(Color.Black, alpha = PIN_DIM * opened.value) }
            .ignoreHeldEnter(ignoreHeldKey)
            .onPreviewKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown || !open) return@onPreviewKeyEvent false
                val n = NUMBER_KEYS.indexOf(e.key).takeIf { it >= 0 } ?: KEYPAD_KEYS.indexOf(e.key)
                when {
                    n >= 0 -> { press('0' + n); true }
                    e.key == Key.Backspace || e.key == Key.Delete || e.key == Key.Clear -> { if (!answering) digits = digits.dropLast(1); true }
                    else -> false
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier
                .wholeOnScreen()
                .width(420.dp)
                .graphicsLayer {
                    val p = opened.value
                    // Unseen but drawn while it is first built (alpha 0 would not be drawn at all).
                    alpha = if (open && !drawn) PAD_UNSEEN else p
                    scaleX = 0.94f + 0.06f * p
                    scaleY = 0.94f + 0.06f * p
                }
                .onFocusChanged { padFocused[0] = it.hasFocus }
                // Focus stays inside the PIN pad until it closes.
                .focusProperties { onExit = { if (open) cancelFocusChange() } }
                .focusGroup()
                .clip(RoundedCornerShape(20.dp))
                .background(surfaces.dialog)
                .border(1.dp, surfaces.edge, RoundedCornerShape(20.dp))
                // A step that needs a line more (a PIN set elsewhere is asked for, 395) lets the card grow softly.
                .animateContentSize(railMotion())
                .padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // Choose, then confirm: the old words fade out and lift away, then the new ones settle in. The two are
            // never half-seen on top of each other (that read as a blink), and the motion starts only once the new
            // words are laid out, so their first frame is not part of it.
            PinTitle(title)
            Spacer(Modifier.height(22.dp))
            // Six boxes (a party code) are a little narrower than a PIN's four, so they fit the card.
            val wide = length <= 4
            // How many digits are in is said, never which (395).
            LeftToRight {
                Row(Modifier.announced("${digits.length} / $length".takeIf { digits.isNotEmpty() }), horizontalArrangement = Arrangement.spacedBy(if (wide) 14.dp else 10.dp)) {
                    repeat(length) { i ->
                        val filled = i < digits.length
                        // A digit's dot grows and fades in, and the box waiting for the next digit lights up, as softly
                        // as focus moves; cleared for the next step (choose, then confirm) they fade away together.
                        val fill by animateFloatAsState(if (filled) 1f else 0f, railMotion(), label = "pinDot")
                        val next by animateFloatAsState(if (i == digits.length) 1f else 0f, railMotion(), label = "pinNext")
                        // The last digit typed stays shown while its dot fades out.
                        val keptDigit = remember { charArrayOf(' ') }
                        if (filled) keptDigit[0] = digits[i]
                        Box(
                            Modifier
                                .size(width = if (wide) 52.dp else 44.dp, height = 60.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (surfaces.black) Color.Black else MoriviaColors.GlassRest)
                                .border(2.dp, Color.White.copy(alpha = 0.12f + 0.88f * next), RoundedCornerShape(12.dp)),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (fill > 0f) {
                                if (shown) {
                                    BasicText(
                                        keptDigit[0].toString(),
                                        style = heldStyle(MoriviaText.Heading, heading = true).copy(color = Color.White),
                                        modifier = Modifier.graphicsLayer { alpha = fill },
                                    )
                                } else {
                                    Box(
                                        Modifier
                                            .size(14.dp)
                                            .graphicsLayer { alpha = fill; scaleX = 0.4f + 0.6f * fill; scaleY = 0.4f + 0.6f * fill }
                                            .clip(CircleShape)
                                            .background(Color.White),
                                    )
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            // A wrong PIN's message fades in and out instead of switching; the lockout's line counts down in its place,
            // its seconds changing without a fade.
            val waitLeft = ((blockedUntil - clock + 999L) / 1000L).coerceAtLeast(0L)
            val waitText = stringResource(com.morivia.tv.R.string.pin_blocked, "%d:%02d".format(waitLeft / 60, waitLeft % 60))
            // Even-width digits, so the countdown does not shift as it counts (382); the line keeps the room of the
            // longest message it can show, unseen beneath it, so nothing below moves when one wraps.
            val errorStyle = heldStyle(MoriviaText.Small, heading = false).copy(color = Color(0xFFFF8A8A), textAlign = TextAlign.Center, fontFeatureSettings = "tnum")
            // A screen reader hears the line once when it comes: the wait as long as it is then, not its countdown (395).
            val blockedSaid = remember(blockedUntil, blocked) { waitText }
            Box(Modifier.fillMaxWidth().announced(if (blocked) blockedSaid else if (checkingShown) stringResource(com.morivia.tv.R.string.pin_checking) else error)) {
                listOfNotNull(
                    stringResource(com.morivia.tv.R.string.pin_blocked, "0:00"),
                    stringResource(com.morivia.tv.R.string.pin_wrong),
                    stringResource(com.morivia.tv.R.string.pin_mismatch),
                    stringResource(com.morivia.tv.R.string.pin_cant_check),
                    stringResource(com.morivia.tv.R.string.pin_checking),
                    error,
                ).forEach { room ->
                    BasicText(room, style = errorStyle, modifier = Modifier.fillMaxWidth().graphicsLayer { alpha = 0f })
                }
                androidx.compose.animation.Crossfade(if (blocked) BLOCKED_LINE else if (checkingShown) CHECKING_LINE else error ?: " ", animationSpec = railMotion(), label = "pinError") { message ->
                    BasicText(
                        when (message) {
                            BLOCKED_LINE -> waitText
                            CHECKING_LINE -> stringResource(com.morivia.tv.R.string.pin_checking)
                            else -> message
                        },
                        style = if (message == CHECKING_LINE) errorStyle.copy(color = MoriviaColors.TextSecondary) else errorStyle,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            val keys = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "cancel", "0", "back")
            LeftToRight {
                keys.chunked(3).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        row.forEach { key ->
                            PadKey(
                                key = key,
                                modifier = if (key == "1") Modifier.focusRequester(first) else Modifier,
                                onClick = {
                                    if (open) when (key) {
                                        "cancel" -> onCancel()
                                        "back" -> if (!answering) digits = digits.dropLast(1)
                                        else -> press(key[0])
                                    }
                                },
                            )
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                }
            }
            if (note != null) {
                val noteAlpha by animateFloatAsState(if (noteShown) 1f else 0f, railMotion(), label = "pinNote")
                BasicText(
                    note,
                    style = heldStyle(MoriviaText.Small, heading = false).copy(color = MoriviaColors.TextSecondary, textAlign = TextAlign.Center),
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp).graphicsLayer { alpha = noteAlpha },
                )
            }
        }
    }
}

/**
 * A card or page too high for the screen (long words in large text) is drawn a little smaller, all of it, so nothing at
 * its end is cut off (395), with [edge] free above and below it together twice; one that fits is as it was.
 */
internal fun Modifier.wholeOnScreen(edge: androidx.compose.ui.unit.Dp = CARD_EDGE): Modifier = layout { measurable, constraints ->
    val card = measurable.measure(constraints.copy(minHeight = 0, maxHeight = androidx.compose.ui.unit.Constraints.Infinity))
    val room = constraints.maxHeight - 2 * edge.roundToPx()
    val fit = if (constraints.hasBoundedHeight && card.height > room) room.toFloat() / card.height else 1f
    val height = (card.height * fit).toInt()
    layout(card.width, height) {
        if (fit == 1f) card.place(0, 0)
        else card.placeWithLayer(0, (height - card.height) / 2) { scaleX = fit; scaleY = fit }
    }
}

/** The least room between such a card and the edge of the screen. */
private val CARD_EDGE = 6.dp

/**
 * Has a screen reader say [words] once each time they change, after what it is saying (395). Nothing is drawn for it, and
 * the texts inside stay as they are.
 */
internal fun Modifier.announced(words: String?): Modifier = semantics {
    contentDescription = words.orEmpty()
    liveRegion = LiveRegionMode.Polite
}

/** The digits' boxes and keys stand from left to right in every language, 1 2 3, also where the words around them do not (395). */
@Composable
private fun LeftToRight(content: @Composable () -> Unit) =
    androidx.compose.runtime.CompositionLocalProvider(
        androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Ltr,
        content = content,
    )

/** The pad's heading; a new one comes in with a soft fade-through (see [PinPad]). */
@Composable
private fun PinTitle(title: String) {
    val style = heldStyle(MoriviaText.Heading, heading = true).copy(color = Color.White, textAlign = TextAlign.Center)
    var current by remember { mutableStateOf(title) }
    var previous by remember { mutableStateOf<String?>(null) }
    val progress = remember { androidx.compose.animation.core.Animatable(1f) }
    LaunchedEffect(title) {
        if (title == current) return@LaunchedEffect
        previous = current
        current = title
        progress.snapTo(0f)
        if (com.morivia.tv.AppGraph.settings.reduceMotion) {
            progress.snapTo(1f)
        } else {
            androidx.compose.runtime.withFrameNanos { }
            progress.animateTo(1f, tween(PIN_TITLE_MS, easing = androidx.compose.animation.core.LinearEasing))
        }
        previous = null
    }
    val lift = with(androidx.compose.ui.platform.LocalDensity.current) { 8.dp.toPx() }
    Box(contentAlignment = Alignment.Center) {
        previous?.let { old ->
            BasicText(
                old,
                style = style,
                modifier = Modifier.graphicsLayer {
                    // Out over the first 40 %, eased.
                    val t = (progress.value / 0.4f).coerceIn(0f, 1f)
                    val e = androidx.compose.animation.core.FastOutSlowInEasing.transform(t)
                    alpha = 1f - e
                    translationY = -lift * e
                },
            )
        }
        BasicText(
            current,
            style = style,
            modifier = Modifier.graphicsLayer {
                // In over the last 65 %, eased, from a little below.
                val t = ((progress.value - 0.35f) / 0.65f).coerceIn(0f, 1f)
                val e = androidx.compose.animation.core.LinearOutSlowInEasing.transform(t)
                alpha = if (previous == null) 1f else e
                translationY = lift * (1f - e)
            },
        )
    }
}

private const val PIN_TITLE_MS = 380

@Composable
private fun PadKey(key: String, modifier: Modifier, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    // Focus moves over the keys as softly as over every other button.
    val light = focusLight(focused)
    val ink = lerp(Color.White, MoriviaColors.InkDark, light)
    Box(
        modifier
            .size(width = 104.dp, height = 52.dp)
            .clip(RoundedCornerShape(50))
            .drawBehind { drawRect(lerp(MoriviaColors.GlassButton, Color.White, light)) }
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        when (key) {
            "back" -> Image(
                MoriviaIcons.Backspace,
                contentDescription = stringResource(R.string.pin_delete),
                modifier = Modifier.size(22.dp),
                colorFilter = ColorFilter.tint(ink),
            )
            // A long word in large text gets smaller instead of being cut (395).
            "cancel" -> BasicText(
                stringResource(R.string.pin_cancel),
                Modifier.padding(horizontal = 8.dp),
                style = heldStyle(MoriviaText.Body, heading = false).copy(color = ink),
                maxLines = 1,
                autoSize = fitText(8.sp, MoriviaText.Body.fontSize),
            )
            else -> BasicText(key, style = heldStyle(MoriviaText.Button, heading = false).copy(color = ink))
        }
    }
}

/** Morivia's dialog: a dark rounded card in its own window, so focus and Back stay inside it. */
@Composable
fun MoriviaDialog(
    onDismiss: () -> Unit,
    width: androidx.compose.ui.unit.Dp = 520.dp,
    /** A colour to edge the card with, such as a service's own colour; none by default. */
    accent: Color? = null,
    /** Opened by a key that may still be held: OK does nothing here until it is pressed anew (see [ignoreHeldEnter]). */
    ignoreHeldKey: Boolean = false,
    /** How the page behind is dimmed; by default Android's own dim, which comes and goes at once. */
    dim: DialogDim = DialogDim.Window,
    /** Called as the card starts to fade out, whatever closes it, so the screen behind can fade its dim with it. */
    onClosing: (() -> Unit)? = null,
    /**
     * Runs once a close is asked for, while the card still stands still, before it starts to fade: what comes next
     * can be built and drawn first, so the card's motion never shares frames with that work.
     */
    beforeClose: (suspend () -> Unit)? = null,
    /**
     * The new window is built and drawn unseen for a couple of frames before the card starts to open, so its first
     * heavy frame is over before anything moves. Off by default, where the card starts opening at once.
     */
    drawnFirst: Boolean = false,
    /** Called as the card starts to open (with [drawnFirst], once the window is drawn), so a page's own dim can start with it. */
    onOpening: (() -> Unit)? = null,
    /**
     * Where the card stands from the top, for a card with a keyboard: it stays there whether the keyboard is up or not,
     * and moves only if the keyboard would cover it. Null: in the middle of the screen.
     */
    top: androidx.compose.ui.unit.Dp? = null,
    /** What the dialog is about is gone (395): it closes by itself, as softly as with Back. */
    gone: Boolean = false,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
) {
    val theme = LocalMoriviaTheme.current
    val surfaces = LocalMoriviaSurfaces.current
    // Closing plays the opening backwards before the dialog goes: Back here, and a pick in the dialogs that close
    // on one (see [LocalDialogClose]). Whatever closes it runs once the card has faded out.
    val opened = remember { androidx.compose.animation.core.Animatable(0f) }
    var closing by remember { mutableStateOf<(() -> Unit)?>(null) }
    val close: (() -> Unit) -> Unit = { then ->
        if (closing == null) {
            closing = then
            if (beforeClose == null) onClosing?.invoke()
        }
    }
    androidx.compose.runtime.LaunchedEffect(closing) {
        val then = closing ?: return@LaunchedEffect
        if (beforeClose != null) {
            beforeClose()
            onClosing?.invoke()
        }
        opened.animateTo(0f, railMotion())
        closing = null
        then()
        // Still here (what ran kept the dialog open): it comes back.
        opened.animateTo(1f, railMotion())
    }
    androidx.compose.runtime.LaunchedEffect(gone) { if (gone) close(onDismiss) }
    androidx.compose.ui.window.Dialog(
        onDismissRequest = { close(onDismiss) },
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
    ) {
        androidx.compose.runtime.CompositionLocalProvider(
            LocalMoriviaTheme provides theme,
            LocalMoriviaSurfaces provides surfaces,
            LocalDialogClose provides close,
            LocalInDialog provides true,
        ) {
            // Dialog windows wrap their height by default; make it the whole screen before the first frame.
            val view = androidx.compose.ui.platform.LocalView.current
            androidx.compose.runtime.SideEffect {
                (view.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window?.let { window ->
                    NavigationSounds.attach(window)
                    window.setLayout(
                        android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                        android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                    )
                    // Android's dim behind the window comes at once, a hard step to dark; the soft dims draw their own.
                    if (dim != DialogDim.Window) {
                        window.setDimAmount(0f)
                        window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                    }
                    // With a keyboard up the card centres in the space above it, so its buttons stay in sight.
                    @Suppress("DEPRECATION")
                    window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
                }
            }
            // Some GPUs keep a stale first frame in the new window, which leaves the lower part of the card
            // unpainted until something else changes. Redraw the whole window once it is on screen.
            androidx.compose.runtime.LaunchedEffect(Unit) {
                repeat(2) {
                    androidx.compose.runtime.withFrameNanos { }
                    view.rootView.invalidate()
                }
                kotlinx.coroutines.delay(250)
                view.rootView.invalidate()
            }
            // The window fills the screen and the card sits in its middle. A window that wraps its card
            // grows after the first frame, and some TVs then leave the lower part of a long list unpainted.
            // The card opens softly: it fades in and grows the last bit into place.
            // With [drawnFirst], the window is first built and drawn unseen, and the card opens once that is done.
            var drawn by remember { mutableStateOf(!drawnFirst) }
            val room = remember { androidx.compose.runtime.mutableIntStateOf(0) }
            val cardHeight = remember { androidx.compose.runtime.mutableIntStateOf(0) }
            androidx.compose.runtime.LaunchedEffect(Unit) {
                if (!drawn) {
                    // The window gets its whole height only after its first frames, and the card then moves to its new
                    // middle: that too is over before it opens (395).
                    var stood = 0
                    var before = 0 to 0
                    for (frame in 1..DIALOG_PLACED_FRAMES) {
                        androidx.compose.runtime.withFrameNanos { }
                        val now = room.intValue to cardHeight.intValue
                        stood = if (now == before && now.first > 0 && now.second > 0) stood + 1 else 0
                        before = now
                        if (frame >= DIALOG_DRAWN_FRAMES && stood >= DIALOG_STILL_FRAMES) break
                    }
                    drawn = true
                    // Closed (Back) before it was drawn: it does not open any more.
                    if (closing != null) return@LaunchedEffect
                }
                onOpening?.invoke()
                opened.animateTo(1f, railMotion())
            }
            Box(
                Modifier
                    .fillMaxSize()
                    .keysAfterTyping()
                    // As dark as Android's dim, but fading in and out together with the card.
                    .drawBehind { if (dim == DialogDim.Soft) drawRect(Color.Black, alpha = DIALOG_DIM * opened.value) }
                    .ignoreHeldEnter(ignoreHeldKey),
                contentAlignment = Alignment.TopCenter,
            ) {
                // The card stands in the middle of the room the window has. When a keyboard comes up or goes (the
                // window then grows or shrinks) or the card itself grows, it glides to its new middle instead of
                // jumping there (388).
                val topPx = top?.let { with(androidx.compose.ui.platform.LocalDensity.current) { it.roundToPx() } }
                val middle = (if (topPx != null) minOf(topPx, room.intValue - cardHeight.intValue) else (room.intValue - cardHeight.intValue) / 2).coerceAtLeast(0)
                val glide = androidx.compose.runtime.remember { androidx.compose.animation.core.Animatable(-1f) }
                androidx.compose.runtime.LaunchedEffect(middle, room.intValue > 0 && cardHeight.intValue > 0) {
                    if (room.intValue == 0 || cardHeight.intValue == 0) return@LaunchedEffect
                    if (glide.value < 0f || !drawn) glide.snapTo(middle.toFloat()) else glide.animateTo(middle.toFloat(), railMotion())
                }
                Box(Modifier.fillMaxSize().onSizeChanged { room.intValue = it.height })
                Column(
                    Modifier
                        .offset { androidx.compose.ui.unit.IntOffset(0, (if (glide.value < 0f) middle.toFloat() else glide.value).toInt()) }
                        .onSizeChanged { cardHeight.intValue = it.height }
                        .width(width)
                        .graphicsLayer {
                            val p = opened.value
                            // Unseen but drawn while the window is first built (alpha 0 would not be drawn at all).
                            alpha = if (cardHeight.intValue == 0) 0f else if (drawn) p else PAD_UNSEEN
                            scaleX = 0.94f + 0.06f * p
                            scaleY = 0.94f + 0.06f * p
                        }
                        .clip(RoundedCornerShape(20.dp))
                        .background(surfaces.dialog)
                        .then(
                            if (accent != null) Modifier.border(2.dp, accent, RoundedCornerShape(20.dp))
                            else if (surfaces.black) Modifier.border(1.dp, surfaces.edge, RoundedCornerShape(20.dp))
                            else Modifier,
                        )
                        .padding(32.dp),
                    content = content,
                )
            }
        }
    }
}

/** How a [MoriviaDialog] dims the page behind it. */
enum class DialogDim {
    /** Android's own dim behind the dialog's window, which comes and goes at once. */
    Window,

    /** The dialog draws a dim as dark as Android's, fading in and out together with its card. */
    Soft,

    /** No dim of the dialog's own: the screen behind draws it, so it can stay while one dialog leads to the next. */
    Outside,
}

/** How dark the page behind a dialog gets: as dark as Android's own dim in the app's theme. */
const val DIALOG_DIM = 0.6f

/** How dark the page behind the PIN pad gets. */
const val PIN_DIM = 0.72f

private val ENTER_KEYS = setOf(Key.Enter, Key.DirectionCenter, Key.NumPadEnter)

/**
 * With [enabled], OK (Enter, the D-pad's centre, the number pad's Enter) is swallowed until it is pressed anew: a
 * dialog opened by holding OK would otherwise get the held key's repeats and its release, and pick its first row at
 * once. The hold is over at the first fresh press, which then works as usual.
 */
fun Modifier.ignoreHeldEnter(enabled: Boolean): Modifier = if (!enabled) this else composed {
    val held = remember { booleanArrayOf(true) }
    // A press is fresh only if it began after this opened: whatever a remote sends for a held key (repeats, a
    // long-press event, a second down, the release), it carries the time the held press began, before this opened.
    val openedAt = remember { android.os.SystemClock.uptimeMillis() }
    onPreviewKeyEvent { e ->
        if (!held[0] || e.key !in ENTER_KEYS) return@onPreviewKeyEvent false
        if (isFreshPress(e.type == KeyEventType.KeyDown, e.nativeKeyEvent.repeatCount, e.nativeKeyEvent.downTime, openedAt)) {
            held[0] = false
            false
        } else {
            true
        }
    }
}

/**
 * Keeps showing what [value] last was for as long as a closing motion takes after it turns null, so a pad or a card
 * can fade out instead of vanishing. [content] gets that value and whether it is still open.
 */
@Composable
fun <T : Any> Lingering(value: T?, content: @Composable (shown: T, open: Boolean) -> Unit) {
    val kept = remember { arrayOfNulls<Any>(1) }
    if (value != null) kept[0] = value
    var gone by remember { mutableStateOf(value == null) }
    LaunchedEffect(value == null) {
        if (value != null) {
            gone = false
        } else {
            kotlinx.coroutines.delay(RAIL_MS + LINGER_EXTRA_MS)
            gone = true
            kept[0] = null
        }
    }
    @Suppress("UNCHECKED_CAST")
    val shown = (value ?: kept[0].takeIf { !gone }) as T?
    if (shown != null) content(shown, value != null)
}

private const val LINGER_EXTRA_MS = 40L

/** Closes the dialog around it softly, then runs what is given (such as the pick that closes it). */
/** The Settings section whose page this is drawn in; null anywhere else. */
val LocalSettingsSection = androidx.compose.runtime.staticCompositionLocalOf<String?> { null }

/** True inside a [MoriviaDialog]: its rows are not the settings that Settings gives focus back to. */
val LocalInDialog = androidx.compose.runtime.staticCompositionLocalOf { false }

val LocalDialogClose = androidx.compose.runtime.staticCompositionLocalOf<(() -> Unit) -> Unit> { { it() } }

/**
 * A dialog with one text field, such as an add-on address. The keyboard opens at once;
 * Done on the keyboard or the main button confirms.
 */
@Composable
fun TextEntryDialog(
    title: String,
    hint: String,
    confirmLabel: String,
    busy: Boolean,
    error: String?,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
    initial: String = "",
    message: String? = null,
    password: Boolean = false,
    words: Boolean = false,
    /** Set when confirming an empty field means something, such as taking an address away. */
    allowBlank: Boolean = false,
) {
    var text by remember { mutableStateOf(initial) }
    var phone by remember { mutableStateOf(false) }
    // An error belongs to what was sent: once the text changes it is no longer shown.
    var sent by remember { mutableStateOf<String?>(null) }
    val send = { value: String -> sent = value; onConfirm(value) }
    val shownError = error?.takeIf { sent == null || sent == text.trim() }
    val field = remember { FocusRequester() }
    val confirm = remember { FocusRequester() }
    // Near the top, where the keyboard leaves it be: nothing moves as the keyboard comes and goes (388).
    MoriviaDialog(onDismiss = { if (!busy) onDismiss() }, width = 600.dp, top = 40.dp) {
        // Read inside the dialog: the dialog is its own window with its own focus and keyboard.
        val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
        LaunchedEffect(Unit) {
            runCatching { field.requestFocus() }
            keyboard?.show()
        }
        BasicText(title, style = MoriviaText.Title.copy(color = Color.White))
        if (message != null) {
            Spacer(Modifier.height(8.dp))
            BasicText(message, style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary))
        }
        Spacer(Modifier.height(20.dp))
        val fieldInteraction = remember { MutableInteractionSource() }
        val fieldFocused by fieldInteraction.collectIsFocusedAsState()
        androidx.compose.foundation.text.BasicTextField(
            value = text,
            onValueChange = { text = it },
            singleLine = true,
            enabled = !busy,
            interactionSource = fieldInteraction,
            textStyle = MoriviaText.Body.copy(color = Color.White),
            visualTransformation = if (password) {
                androidx.compose.ui.text.input.PasswordVisualTransformation()
            } else {
                androidx.compose.ui.text.input.VisualTransformation.None
            },
            cursorBrush = androidx.compose.ui.graphics.SolidColor(Color.White),
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                keyboardType = when {
                    password -> androidx.compose.ui.text.input.KeyboardType.Password
                    words -> androidx.compose.ui.text.input.KeyboardType.Text
                    else -> androidx.compose.ui.text.input.KeyboardType.Uri
                },
                imeAction = androidx.compose.ui.text.input.ImeAction.Done,
                autoCorrectEnabled = false,
            ),
            keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = {
                keyboard?.hide()
                if (allowBlank || text.isNotBlank()) send(text.trim())
            }),
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(field)
                .typedIn()
                // A single-line field keeps Down for itself; on a remote, Down should reach the buttons.
                .onPreviewKeyEvent { e ->
                    if (e.type == KeyEventType.KeyDown && e.key == Key.DirectionDown) {
                        keyboard?.hide()
                        runCatching { confirm.requestFocus() }
                        true
                    } else {
                        false
                    }
                }
                .clip(RoundedCornerShape(14.dp))
                .background(MoriviaColors.GlassFocus)
                .border(2.dp, if (fieldFocused) Color.White else Color.Transparent, RoundedCornerShape(14.dp))
                .padding(horizontal = 18.dp, vertical = 16.dp),
            decorationBox = { inner ->
                Box {
                    if (text.isEmpty()) BasicText(hint, style = MoriviaText.Body.copy(color = MoriviaColors.TextTertiary))
                    inner()
                }
            },
        )
        Spacer(Modifier.height(10.dp))
        BasicText(shownError ?: " ", style = MoriviaText.Small.copy(color = Color(0xFFFF8A8A)))
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            CapsuleButton(confirmLabel, onClick = { if (!busy && (allowBlank || text.isNotBlank())) send(text.trim()) }, primary = true, modifier = Modifier.focusRequester(confirm).alpha(if (allowBlank || text.isNotBlank()) 1f else 0.45f))
            CapsuleButton(stringResource(R.string.pin_cancel), onClick = { if (!busy) onDismiss() })
            // Long text is easier on a phone; not for passwords, which stay on the remote.
            if (!password) CapsuleButton(stringResource(R.string.phone_text_button), onClick = { if (!busy) phone = true })
            if (busy) MoriviaSpinner(size = 26.dp)
        }
    }
    if (phone) {
        PhoneTextDialog(title, onText = { typed -> text = typed.take(2_000); phone = false }, onDismiss = { phone = false })
    }
}

private val NUMBER_KEYS = listOf(
    Key.Zero, Key.One, Key.Two, Key.Three, Key.Four, Key.Five, Key.Six, Key.Seven, Key.Eight, Key.Nine,
)

/** The same on the number block of a keyboard (395). */
private val KEYPAD_KEYS = listOf(
    Key.NumPad0, Key.NumPad1, Key.NumPad2, Key.NumPad3, Key.NumPad4, Key.NumPad5, Key.NumPad6, Key.NumPad7, Key.NumPad8, Key.NumPad9,
)

/**
 * Settings that only count while another one is on: they open and close with the side menu's motion as that
 * one is switched, so the rows under them slide instead of jumping.
 */
@Composable
fun Reveal(visible: Boolean, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    // In a section being built row by row, it waits for its frame like a row (see PaneBuild).
    if (paneRow() == null) return
    androidx.compose.animation.AnimatedVisibility(
        visible = visible,
        enter = androidx.compose.animation.expandVertically(railMotion(), expandFrom = Alignment.Top) +
            androidx.compose.animation.fadeIn(railMotion()),
        exit = androidx.compose.animation.shrinkVertically(railMotion(), shrinkTowards = Alignment.Top) +
            androidx.compose.animation.fadeOut(railMotion()),
    ) {
        androidx.compose.foundation.layout.Column(content = content)
    }
}

/** Frames the PIN pad is drawn unseen before it starts to open. */
private const val PAD_DRAWN_FRAMES = 2
/** Marks the lockout's countdown line in the PIN pad's message place. */
private const val BLOCKED_LINE = "\u0000blocked"
private const val CHECKING_LINE = "\u0000checking"
/** How long a PIN check may take before the pad says it is checking (391). */
private const val CHECKING_AFTER_MS = 300L

/** The PIN pad's strength while it is drawn unseen: too faint to see, but drawn. */
private const val PAD_UNSEEN = 0.002f

/** Frames a dialog's new window is drawn unseen before its card starts to open (see [MoriviaDialog]'s drawnFirst). */
private const val DIALOG_DRAWN_FRAMES = 2
/** So many frames in a row a card stands still, unseen, before it opens, and the most it waits for that. */
private const val DIALOG_STILL_FRAMES = 2
private const val DIALOG_PLACED_FRAMES = 12

/**
 * Whether an OK key event starts a new press in a dialog opened by holding OK (see [ignoreHeldEnter]): a first key
 * down whose press began after the dialog opened. The held key's own events, whatever form they take, began before.
 */
internal fun isFreshPress(down: Boolean, repeatCount: Int, downTime: Long, openedAt: Long): Boolean =
    down && repeatCount == 0 && downTime >= openedAt

/**
 * Builds a Settings section a few rows a frame while it is still unseen (faded out, or under the still picture of
 * the screen left), so no single frame lays out a whole section and the Streamer never stalls on it. Rows come in
 * from the top, so what is on screen is whole before the section shows; the rest is added below the bottom edge.
 */
@androidx.compose.runtime.Stable
class PaneBuild {
    /** Rows numbered below this are built. */
    internal var limit by androidx.compose.runtime.mutableIntStateOf(PANE_FIRST_ROWS)
        private set
    internal var next = 0
    private var done by mutableStateOf(false)
    /** The rows built reach the bottom of the screen. */
    internal var filled by mutableStateOf(false)
    /** What can be seen of the section is whole: it may show. */
    val ready: Boolean get() = done || filled

    /** Adds rows each frame until every row is built. */
    suspend fun run() {
        while (true) {
            androidx.compose.runtime.withFrameNanos { }
            if (limit >= next) {
                limit = Int.MAX_VALUE
                done = true
                return
            }
            limit += PANE_ROWS_PER_FRAME
        }
    }
}

/** The section being built row by row; null where everything is built at once. */
val LocalPaneBuild = androidx.compose.runtime.staticCompositionLocalOf<PaneBuild?> { null }

/**
 * A row of a section built by [PaneBuild]: null while it waits for its frame, else a modifier for the row (it tells
 * the build once the rows reach the bottom of the screen). Outside such a build, always built.
 */
@Composable
fun paneRow(): Modifier? {
    val build = LocalPaneBuild.current ?: return Modifier
    val index = remember(build) { build.next++ }
    val built by remember(build) { androidx.compose.runtime.derivedStateOf { index < build.limit } }
    if (!built) return null
    return Modifier.onGloballyPositioned { c ->
        if (!build.filled && c.positionInRoot().y + c.size.height >= c.findRootCoordinates().size.height) build.filled = true
    }
}

/** A larger piece of a section, such as a card: it takes two rows' places in [PaneBuild], so it gets more of a frame. */
@Composable
fun paneCard(): Boolean {
    val first = paneRow()
    val second = paneRow()
    return first != null && second != null
}

private const val PANE_FIRST_ROWS = 3
private const val PANE_ROWS_PER_FRAME = 2
