package com.morivia.tv.profiles

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.morivia.tv.AppGraph
import com.morivia.tv.R
import com.morivia.tv.Screen
import com.morivia.tv.design.CapsuleButton
import com.morivia.tv.design.LocalMoriviaSurfaces
import com.morivia.tv.design.LocalMoriviaTheme
import com.morivia.tv.design.MORIVIA_AVATARS
import com.morivia.tv.design.MoriviaColors
import com.morivia.tv.design.MoriviaStage
import com.morivia.tv.design.MoriviaText
import com.morivia.tv.design.MoriviaTheme
import com.morivia.tv.design.PinPad
import com.morivia.tv.design.SettingRow
import com.morivia.tv.design.Choice
import com.morivia.tv.design.ChoiceDialog
import com.morivia.tv.design.SettingToggle
import kotlinx.coroutines.launch

/** Profile editor: name and theme; delete for an existing profile. New profiles start in Original. */
@Composable
fun ProfileEditorScreen(profileId: String?, fromSettings: Boolean = false) {
    val graph = AppGraph
    val store = graph.profiles
    val existing = store.profiles.firstOrNull { it.id == profileId }
    var name by remember { mutableStateOf(existing?.name ?: "") }
    var theme by remember { mutableStateOf(existing?.theme ?: MoriviaTheme.ORIGINAL) }
    var avatar by remember { mutableStateOf(existing?.avatar.orEmpty()) }
    var previewTheme by remember { mutableStateOf<MoriviaTheme?>(null) }
    var editingName by remember { mutableStateOf(false) }
    var leaveToPictures by remember { mutableStateOf(false) }
    // The chosen picture, kept for the step out of the name field.
    val pictureAfterName = remember { arrayOfNulls<FocusRequester>(1) }
    var started by remember { mutableStateOf(false) }
    val shownTheme = previewTheme ?: theme

    val nameRowRequester = remember { FocusRequester() }
    val fieldRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current

    // PIN lock: a new PIN is chosen twice (choose, then confirm) and only stored on Save.
    var newPin by remember { mutableStateOf<String?>(null) }
    var pinRemoved by remember { mutableStateOf(false) }
    // Deleting a profile takes two presses.
    var confirmDelete by remember { mutableStateOf(false) }
    // Another profile whose API keys this one takes on Save; null copies nothing.
    var keysFrom by remember { mutableStateOf<String?>(null) }
    var choosingKeys by remember { mutableStateOf(false) }
    // Another profile whose own settings (Live TV, tracking choices) this one takes on Save.
    var settingsFrom by remember { mutableStateOf<String?>(null) }
    var choosingSettings by remember { mutableStateOf(false) }
    val others = store.profiles.filter { it.id != profileId }
    var pinStep by remember { mutableIntStateOf(0) }
    var firstPin by remember { mutableStateOf("") }
    var pinError by remember { mutableStateOf<String?>(null) }
    var pinAttempt by remember { mutableIntStateOf(0) }
    val pinMismatch = stringResource(R.string.pin_mismatch)
    val wrongPin = stringResource(R.string.pin_wrong)
    // Turning a lock off asks for the PIN it has now, so nobody else can take it away.
    var removingPin by remember { mutableStateOf(false) }
    // Changing the PIN of a profile that is already locked asks for the old one first, too.
    var changingPin by remember { mutableStateOf(false) }
    var pinChecked by remember { mutableStateOf(false) }
    val pinScope = androidx.compose.runtime.rememberCoroutineScope()
    // The running check of an entered PIN: one at a time, and stopped when the pad is closed.
    var pinCheck by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val surfaces = LocalMoriviaSurfaces.current
    val lockOn = newPin != null || (!pinRemoved && existing?.locked == true)
    val pinRowRequester = remember { FocusRequester() }
    val saveRequester = remember { FocusRequester() }
    // Up and down in the two grids go straight to the circle above or below, never sideways.
    val avatarFocus = remember { List(MORIVIA_AVATARS.size + 1) { FocusRequester() } }
    val themeFocus = remember { List(MoriviaTheme.entries.size) { FocusRequester() } }

    fun close() {
        graph.screen = if (fromSettings) Screen.Main else Screen.WhoIsWatching
    }

    fun save() {
        if (name.isBlank()) {
            editingName = true
            return
        }
        val saved = if (existing == null) {
            store.create(name, theme, newPin, avatar)
        } else {
            var updated = existing.copy(name = name, theme = theme, avatar = avatar)
            if (newPin != null) updated = updated.withPin(newPin) else if (pinRemoved) updated = updated.withPin(null)
            store.update(updated)
            if (existing.id == store.activeId) graph.refreshLauncherIcon()
            updated
        }
        settingsFrom?.let { graph.copySettings(it, saved.id) }
        keysFrom?.let { graph.copyKeys(it, saved.id) }
        // The account follows a new name or colour, so the site and the other TVs show the same.
        graph.sync.profilesChanged()
        // On an account the lock is the account's, so every TV asks for the same PIN.
        if (newPin != null) graph.sync.setPin(saved.id, newPin) else if (pinRemoved) graph.sync.setPin(saved.id, null)
        close()
    }

    var pinWasOpen by remember { mutableStateOf(false) }

    fun startPinChoice() {
        pinWasOpen = true
        firstPin = ""
        pinError = null
        pinStep = 1
    }

    BackHandler {
        if (editingName) editingName = false else close()
    }

    LaunchedEffect(editingName) {
        if (editingName) {
            runCatching { fieldRequester.requestFocus() }
            keyboard?.show()
        } else if (leaveToPictures) {
            leaveToPictures = false
            kotlinx.coroutines.delay(30)
            runCatching { pictureAfterName[0]?.requestFocus() }
        } else if (started) {
            runCatching { nameRowRequester.requestFocus() }
        } else {
            // The page opens on the name at the top, without the keyboard.
            started = true
            runCatching { nameRowRequester.requestFocus() }
        }
    }

    CompositionLocalProvider(LocalMoriviaTheme provides shownTheme) {
        MoriviaStage(shownTheme) {
            Row(
                Modifier.fillMaxSize().padding(horizontal = 56.dp, vertical = 28.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(24.dp),
            ) {
                Column(
                    Modifier
                        .width(240.dp)
                        .clip(RoundedCornerShape(20.dp))
                        // The profile card keeps its glass on the lit stage, whatever AMOLED black says; only the form
                        // beside it and the menus follow it.
                        .background(MoriviaColors.GlassRest)
                        .padding(vertical = 32.dp, horizontal = 20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    ProfileAvatar(shownTheme, name.trim().firstOrNull()?.uppercase() ?: "?", 136.dp, avatar)
                    Spacer(Modifier.height(18.dp))
                    BasicText(
                        name.ifBlank { " " },
                        maxLines = 1,
                        style = MoriviaText.Title.copy(fontSize = 22.sp, color = Color.White),
                    )
                    Spacer(Modifier.height(6.dp))
                    BasicText(shownTheme.displayName, style = MoriviaText.Small.copy(color = MoriviaColors.TextSecondary))
                }
                Column(
                    Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(20.dp))
                        .background(if (surfaces.black) surfaces.dialog else MoriviaColors.Dialog.copy(alpha = 0.94f))
                        .border(1.dp, surfaces.edge, RoundedCornerShape(20.dp))
                        .verticalScroll(rememberScrollState())
                        .padding(32.dp),
                ) {
                    BasicText(
                        stringResource(if (existing == null) R.string.editor_new_title else R.string.editor_edit_title),
                        style = MoriviaText.Title.copy(color = Color.White),
                    )
                    Spacer(Modifier.height(24.dp))
                    // Down from the name goes to the chosen picture, up from the PIN row to the chosen colour:
                    // the rows are as wide as the panel, so the nearest circle would be one in the middle.
                    val chosenPicture = avatarFocus[(listOf("") + MORIVIA_AVATARS).indexOf(avatar).coerceAtLeast(0)]
                    val chosenTheme = themeFocus[theme.ordinal]
                    pictureAfterName[0] = chosenPicture
                    BasicText(stringResource(R.string.editor_name), style = MoriviaText.Small.copy(color = MoriviaColors.TextSecondary))
                    Spacer(Modifier.height(8.dp))
                    if (editingName) {
                        BasicTextField(
                            value = name,
                            onValueChange = { name = it.take(24) },
                            singleLine = true,
                            textStyle = MoriviaText.Button.copy(color = Color.White),
                            cursorBrush = SolidColor(Color.White),
                            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = {
                                keyboard?.hide()
                                if (name.isNotBlank()) editingName = false
                            }),
                            modifier = Modifier
                                .fillMaxWidth()
                                .focusRequester(fieldRequester)
                                .focusProperties { down = chosenPicture }
                                // With the keyboard closed by Back, Down would only move the cursor and leave
                                // the viewer stuck in the field: it ends the typing and goes on to the pictures.
                                .onPreviewKeyEvent { e ->
                                    if (e.type != androidx.compose.ui.input.key.KeyEventType.KeyDown ||
                                        e.key != androidx.compose.ui.input.key.Key.DirectionDown
                                    ) return@onPreviewKeyEvent false
                                    keyboard?.hide()
                                    editingName = false
                                    leaveToPictures = true
                                    true
                                }
                                .clip(RoundedCornerShape(14.dp))
                                .background(MoriviaColors.GlassFocus)
                                .border(2.dp, Color.White, RoundedCornerShape(14.dp))
                                .padding(horizontal = 18.dp, vertical = 14.dp),
                            decorationBox = { inner ->
                                Box {
                                    if (name.isEmpty()) {
                                        BasicText(
                                            stringResource(R.string.editor_name_hint),
                                            style = MoriviaText.Button.copy(color = MoriviaColors.TextTertiary),
                                        )
                                    }
                                    inner()
                                }
                            },
                        )
                    } else {
                        NameRow(name, Modifier.focusRequester(nameRowRequester).focusProperties { down = chosenPicture }) { editingName = true }
                    }
                    Spacer(Modifier.height(24.dp))
                    AvatarGrid(shownTheme, name.trim().firstOrNull()?.uppercase() ?: "?", avatar, avatarFocus, themeFocus) { avatar = it }
                    Spacer(Modifier.height(24.dp))
                    BasicText(stringResource(R.string.editor_theme), style = MoriviaText.Small.copy(color = MoriviaColors.TextSecondary))
                    Spacer(Modifier.height(10.dp))
                    ThemeGrid(
                        own = themeFocus,
                        above = avatarFocus,
                        selected = theme,
                        onPreview = { previewTheme = it },
                        onSelect = { theme = it; previewTheme = null },
                    )
                    Spacer(Modifier.height(20.dp))
                    if (others.isNotEmpty()) {
                        SettingRow(
                            title = stringResource(R.string.editor_copy_settings),
                            subtitle = others.firstOrNull { it.id == settingsFrom }?.name ?: stringResource(R.string.editor_copy_settings_sub),
                            modifier = Modifier.focusProperties { up = chosenTheme },
                            onClick = { choosingSettings = true },
                        )
                        Spacer(Modifier.height(10.dp))
                        SettingRow(
                            title = stringResource(R.string.editor_copy_keys),
                            subtitle = others.firstOrNull { it.id == keysFrom }?.name ?: stringResource(R.string.editor_copy_keys_sub),
                            onClick = { choosingKeys = true },
                        )
                        Spacer(Modifier.height(10.dp))
                    }
                    SettingToggle(
                        title = stringResource(R.string.editor_pin_lock),
                        subtitle = stringResource(if (lockOn) R.string.editor_pin_lock_on else R.string.editor_pin_lock_off),
                        checked = lockOn,
                        modifier = Modifier.focusRequester(pinRowRequester).let { if (others.isEmpty()) it.focusProperties { up = chosenTheme } else it },
                        onChange = { on ->
                            if (on) {
                                startPinChoice()
                            } else if (existing?.locked == true && !pinRemoved && !pinChecked) {
                                pinWasOpen = true
                                pinError = null
                                pinAttempt++
                                removingPin = true
                            } else {
                                // Off after the old PIN was given: no PIN at all, not back to the old one.
                                newPin = null
                                if (existing?.locked == true) pinRemoved = true
                            }
                        },
                    )
                    // Change PIN slides open under the lock when it is turned on, and away when it is turned off.
                    androidx.compose.animation.AnimatedVisibility(
                        lockOn,
                        enter = androidx.compose.animation.expandVertically(com.morivia.tv.design.railMotion()) + androidx.compose.animation.fadeIn(com.morivia.tv.design.railMotion()),
                        exit = androidx.compose.animation.shrinkVertically(com.morivia.tv.design.railMotion()) + androidx.compose.animation.fadeOut(com.morivia.tv.design.railMotion()),
                    ) {
                        Column {
                            Spacer(Modifier.height(10.dp))
                            SettingRow(
                                title = stringResource(R.string.editor_change_pin),
                                onClick = {
                                    if (existing?.locked == true && !pinRemoved && newPin == null && !pinChecked) {
                                        pinWasOpen = true
                                        pinError = null
                                        pinAttempt++
                                        changingPin = true
                                        removingPin = true
                                    } else {
                                        startPinChoice()
                                    }
                                },
                            )
                        }
                    }
                    Spacer(Modifier.height(20.dp))
                    Row(
                        // Moving down onto the buttons always lands on Save.
                        Modifier.focusProperties { onEnter = { runCatching { saveRequester.requestFocus() } } }.focusGroup(),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        CapsuleButton(
                            stringResource(R.string.editor_save),
                            onClick = ::save,
                            primary = true,
                            modifier = Modifier.focusRequester(saveRequester),
                        )
                        CapsuleButton(stringResource(R.string.editor_cancel), onClick = ::close)
                        // The first profile holds everyone's settings, so it can never be removed.
                        if (existing != null) {
                            CapsuleButton(
                                stringResource(if (confirmDelete) R.string.addons_remove_confirm else R.string.editor_delete),
                                onClick = {
                                    if (confirmDelete) {
                                        val wasActive = existing.id == store.activeId
                                        graph.deleteProfile(existing.id)
                                        // The profile in use is gone: someone picks another before Home opens.
                                        if (wasActive) graph.screen = Screen.WhoIsWatching else close()
                                    } else {
                                        confirmDelete = true
                                    }
                                },
                            )
                        }
                    }
                }
            }
            if (choosingSettings) {
                ChoiceDialog(
                    title = stringResource(R.string.editor_copy_settings),
                    choices = listOf(Choice(NO_COPY, stringResource(R.string.editor_copy_keys_none))) +
                        others.map { Choice(it.id, it.name) },
                    selected = settingsFrom ?: NO_COPY,
                    onPick = { settingsFrom = it.takeIf { k -> k != NO_COPY }; choosingSettings = false },
                    onDismiss = { choosingSettings = false },
                )
            }
            if (choosingKeys) {
                ChoiceDialog(
                    title = stringResource(R.string.editor_copy_keys),
                    choices = listOf(Choice(NO_COPY, stringResource(R.string.editor_copy_keys_none))) +
                        others.map { Choice(it.id, it.name) },
                    selected = keysFrom ?: NO_COPY,
                    onPick = { keysFrom = it.takeIf { k -> k != NO_COPY }; choosingKeys = false },
                    onDismiss = { choosingKeys = false },
                )
            }
            if (pinStep > 0) {
                PinPad(
                    title = stringResource(if (pinStep == 1) R.string.pin_choose else R.string.pin_confirm),
                    error = pinError,
                    resetKey = pinAttempt,
                    onComplete = { pin ->
                        if (pinStep == 1) {
                            firstPin = pin
                            pinError = null
                            pinStep = 2
                            pinAttempt++
                        } else if (pin == firstPin) {
                            newPin = pin
                            pinRemoved = false
                            pinStep = 0
                        } else {
                            pinError = pinMismatch
                            pinStep = 1
                            pinAttempt++
                        }
                    },
                    onCancel = { pinStep = 0 },
                )
            }
            if (removingPin && existing != null) {
                PinPad(
                    title = stringResource(R.string.pin_enter_for, existing.name),
                    error = pinError,
                    resetKey = pinAttempt,
                    onComplete = { pin ->
                        if (pinCheck?.isActive == true) return@PinPad
                        pinCheck = pinScope.launch {
                            // A lock from the account is checked there; offline, the last PIN that was right.
                            val answer = if (existing.accountPin) graph.sync.checkPin(existing, pin) else null
                            // Closed with Back while the account was asked: the answer changes nothing.
                            if (!removingPin) return@launch
                            if (answer ?: existing.pinMatches(pin)) {
                                pinError = null
                                removingPin = false
                                pinChecked = true
                                if (changingPin) {
                                    changingPin = false
                                    startPinChoice()
                                } else {
                                    newPin = null
                                    pinRemoved = true
                                }
                            } else {
                                pinError = wrongPin
                                pinAttempt++
                            }
                        }
                    },
                    onCancel = { pinCheck?.cancel(); removingPin = false; changingPin = false; pinError = null },
                )
            }
        }
    }

    // Back on the PIN row after the PIN pad closes.
    LaunchedEffect(pinStep, removingPin) {
        if (pinStep == 0 && !removingPin && pinWasOpen) {
            pinWasOpen = false
            runCatching { pinRowRequester.requestFocus() }
        }
    }
}

/** The initial on its own, then Morivia's drawings seven to a row. A press chooses; the card on the left shows it. */
@Composable
private fun AvatarGrid(
    theme: MoriviaTheme,
    initial: String,
    selected: String,
    own: List<FocusRequester>,
    below: List<FocusRequester>,
    onSelect: (String) -> Unit,
) {
    val lines = MORIVIA_AVATARS.chunked(AVATAR_COLUMNS)
    Column {
        BasicText(stringResource(R.string.editor_initial), style = MoriviaText.Small.copy(color = MoriviaColors.TextSecondary))
        Spacer(Modifier.height(10.dp))
        AvatarCircle(theme, initial, "", selected, own[0], up = null, down = own.getOrNull(1), onSelect = onSelect)
        Spacer(Modifier.height(24.dp))
        BasicText(stringResource(R.string.editor_pictures), style = MoriviaText.Small.copy(color = MoriviaColors.TextSecondary))
        Spacer(Modifier.height(10.dp))
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            lines.forEachIndexed { lineIndex, line ->
                Row {
                    line.forEachIndexed { column, key ->
                        val index = 1 + lineIndex * AVATAR_COLUMNS + column
                        AvatarCircle(
                            theme, initial, key, selected, own[index],
                            up = if (lineIndex == 0) own[0] else own[index - AVATAR_COLUMNS],
                            // A shorter row below: its last picture. Under the last row: the colour below.
                            down = own.getOrNull(index + AVATAR_COLUMNS)
                                ?: if (lineIndex < lines.lastIndex) own.last() else below.getOrNull(column),
                            onSelect = onSelect,
                            label = key.replaceFirstChar { it.uppercase() },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AvatarCircle(
    theme: MoriviaTheme,
    initial: String,
    key: String,
    selected: String,
    own: FocusRequester,
    up: FocusRequester?,
    down: FocusRequester?,
    onSelect: (String) -> Unit,
    /** The picture's name, shown under it. The initial has none. */
    label: String? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val light = com.morivia.tv.design.focusLight(focused)
    Column(
        if (label != null) Modifier.width(AVATAR_CELL) else Modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
    Box(
        Modifier
            .focusRequester(own)
            .focusProperties {
                up?.let { this.up = it }
                down?.let { this.down = it }
            }
            .graphicsLayer { val z = 1f + 0.08f * light; scaleX = z; scaleY = z }
            .border(2.dp, androidx.compose.ui.graphics.lerp(if (key == selected) theme.accent else Color.Transparent, Color.White, light), CircleShape)
            .padding(4.dp)
            .clip(CircleShape)
            .clickable(interactionSource = interaction, indication = null) { onSelect(key) }
            .semantics { contentDescription = key.ifEmpty { initial } },
    ) {
        ProfileAvatar(theme, initial, 44.dp, key)
    }
    if (label != null) {
        Spacer(Modifier.height(4.dp))
        CircleName(label, focused)
    }
    }
}

/** The small name under a picture or a colour. */
@Composable
private fun CircleName(name: String, focused: Boolean) {
    BasicText(
        name,
        maxLines = 1,
        softWrap = false,
        style = MoriviaText.Small.copy(fontSize = 10.sp, color = if (focused) Color.White else MoriviaColors.TextSecondary),
    )
}

@Composable
private fun NameRow(name: String, modifier: Modifier, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val light = com.morivia.tv.design.focusLight(focused)
    val surfaces = LocalMoriviaSurfaces.current
    val shape = RoundedCornerShape(14.dp)
    Box(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(androidx.compose.ui.graphics.lerp(surfaces.cardRest, MoriviaColors.GlassFocus, light))
            .border(2.dp, androidx.compose.ui.graphics.lerp(surfaces.edge, Color.White, light), shape)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 14.dp),
    ) {
        // No name yet: the same hint as in the field, so the row does not look empty.
        if (name.isBlank()) {
            BasicText(stringResource(R.string.editor_name_hint), style = MoriviaText.Button.copy(color = MoriviaColors.TextTertiary), maxLines = 1)
        } else {
            BasicText(name, style = MoriviaText.Button.copy(color = Color.White), maxLines = 1)
        }
    }
}

@Composable
private fun ThemeGrid(
    own: List<FocusRequester>,
    above: List<FocusRequester>,
    selected: MoriviaTheme,
    onPreview: (MoriviaTheme?) -> Unit,
    onSelect: (MoriviaTheme) -> Unit,
) {
    val rows = MoriviaTheme.entries.chunked(THEME_COLUMNS)
    // The last row of pictures, which may be shorter than a row of colours.
    val lastPictures = above.drop(1).chunked(AVATAR_COLUMNS).lastOrNull().orEmpty()
    Column(
        Modifier.onFocusChanged { if (!it.hasFocus) onPreview(null) },
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        rows.forEachIndexed { rowIndex, row ->
            // Two rows of ten, spread from the left edge of the panel to the right one.
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                row.forEachIndexed { column, t ->
                    val index = rowIndex * THEME_COLUMNS + column
                    val interaction = remember { MutableInteractionSource() }
                    val focused by interaction.collectIsFocusedAsState()
                    val light = com.morivia.tv.design.focusLight(focused)
                    Column(Modifier.width(THEME_CELL), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(
                        Modifier
                            .focusRequester(own[index])
                            .focusProperties {
                                up = own.getOrNull(index - THEME_COLUMNS)
                                    ?: lastPictures.getOrNull(column.coerceAtMost(lastPictures.lastIndex))
                                    ?: FocusRequester.Default
                                own.getOrNull(index + THEME_COLUMNS)?.let { down = it }
                            }
                            .size(42.dp)
                            .graphicsLayer { val z = 1f + 0.08f * light; scaleX = z; scaleY = z }
                            .border(
                                width = 2.dp,
                                color = androidx.compose.ui.graphics.lerp(
                                    if (t == selected) Color.White.copy(alpha = 0.55f) else Color.Transparent,
                                    Color.White,
                                    light,
                                ),
                                shape = CircleShape,
                            )
                            .padding(5.dp)
                            .clip(CircleShape)
                            .background(t.swatch)
                            // Only a press changes the page: resting on a colour shows nothing new.
                            .clickable(interactionSource = interaction, indication = null) { onSelect(t) },
                    )
                    Spacer(Modifier.height(4.dp))
                    CircleName(t.label, focused)
                    }
                }
            }
        }
    }
}

private const val AVATAR_COLUMNS = 7
// 20 themes in two even rows of ten, from edge to edge.
private const val THEME_COLUMNS = 10
private val AVATAR_CELL = 60.dp
private val THEME_CELL = 50.dp

private const val NO_COPY = ""
