package com.morivia.tv.profiles

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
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
import kotlinx.coroutines.flow.first
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusProperties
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
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.morivia.tv.AppGraph
import com.morivia.tv.R
import com.morivia.tv.Screen
import com.morivia.tv.design.CapsuleButton
import com.morivia.tv.design.DialogDim
import com.morivia.tv.design.Lingering
import com.morivia.tv.design.LocalMoriviaSurfaces
import com.morivia.tv.design.LocalMoriviaTheme
import com.morivia.tv.design.MoriviaColors
import com.morivia.tv.design.MoriviaStage
import com.morivia.tv.design.MoriviaText
import com.morivia.tv.design.ownDirection
import com.morivia.tv.design.MoriviaTheme
import com.morivia.tv.design.PinPad
import com.morivia.tv.design.Reveal
import com.morivia.tv.design.SettingRow
import com.morivia.tv.design.Choice
import com.morivia.tv.design.ChoiceDialog
import com.morivia.tv.design.SettingToggle
import com.morivia.tv.design.railMotion
import com.morivia.tv.design.typedIn
import com.morivia.tv.profiles.EditorNavigation.Section
import kotlinx.coroutines.async
import kotlinx.coroutines.launch

/** Profile editor: name and theme; delete for an existing profile. New profiles start in Original. */
@Composable
fun ProfileEditorScreen(profileId: String?, fromSettings: Boolean = false) {
    val graph = AppGraph
    val store = graph.profiles
    // Once deleted, the profile is kept here while the editor fades out, so the page does not turn into Add profile
    // (another title, no Delete button) on its way out.
    val kept = remember(profileId) { arrayOfNulls<com.morivia.tv.data.Profile>(1) }
    val existing = store.profiles.firstOrNull { it.id == profileId }?.also { kept[0] = it } ?: kept[0]
    var name by remember { mutableStateOf(existing?.name ?: "") }
    var theme by remember { mutableStateOf(existing?.theme ?: MoriviaTheme.ORIGINAL) }
    var avatar by remember { mutableStateOf(existing?.avatar.orEmpty()) }
    // The profile's own picture, a link set on morivia.app (382): offered first when there is one; kept either way.
    val pictureLink = existing?.pictureUrl?.takeIf { com.morivia.tv.data.PictureLink.acceptable(it) }
    var useLink by remember { mutableStateOf(existing?.shownLink != null) }
    val linkFocus = remember { FocusRequester() }
    var previewTheme by remember { mutableStateOf<MoriviaTheme?>(null) }
    var editingName by remember { mutableStateOf(false) }
    var leaveToInitial by remember { mutableStateOf(false) }
    var started by remember { mutableStateOf(false) }
    val shownTheme = previewTheme ?: theme
    // The page is built a few sections a frame while it is still unseen under the screen it replaces: built at once it
    // took one frame of about a tenth of a second on the Streamer. See [rememberBuiltSections].
    val built = rememberBuiltSections()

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
    // The theme the profile has or was last given by hand (395): back again when copying is set to none.
    var ownTheme by remember { mutableStateOf(theme) }
    // The profile Save just made (387): it is no other profile to copy from, so the Copy rows do not show up while the
    // editor fades out after the first profile is saved.
    var savedAs by remember { mutableStateOf<String?>(null) }
    val others = store.profiles.filter { it.id != profileId && it.id != savedAs }
    val canCopy = others.isNotEmpty()
    var pinStep by remember { mutableIntStateOf(0) }
    var firstPin by remember { mutableStateOf("") }
    var pinError by remember { mutableStateOf<String?>(null) }
    var pinAttempt by remember { mutableIntStateOf(0) }
    val pinMismatch = stringResource(R.string.pin_mismatch)
    val wrongPin = stringResource(R.string.pin_wrong)
    val cantCheckPin = stringResource(R.string.pin_cant_check)
    // Turning a lock off asks for the PIN it has now, so nobody else can take it away.
    var removingPin by remember { mutableStateOf(false) }
    // Changing the PIN of a profile that is already locked asks for the old one first, too.
    var changingPin by remember { mutableStateOf(false) }
    var pinChecked by remember { mutableStateOf(false) }
    // The PIN the profile had, once it was given here: the account checks it again when the new one goes up (378).
    val checkedPin = remember { arrayOfNulls<String>(1) }
    // A first PIN chosen here while the profile got one on another TV (395): kept while the pad asks for that one.
    val chosenPin = remember { arrayOfNulls<String>(1) }
    val lockAsked = remember { arrayOfNulls<kotlinx.coroutines.Deferred<Boolean>>(1) }
    val pinAlready = stringResource(R.string.pin_already)
    // Delete of a locked profile asks for its PIN first, as on Who's watching (378).
    var deleteAfterCheck by remember { mutableStateOf(false) }
    val deleteRequester = remember { FocusRequester() }
    val pinScope = androidx.compose.runtime.rememberCoroutineScope()
    // The running check of an entered PIN: one at a time, and stopped when the pad is closed.
    var pinCheck by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    // True while a typed PIN is checked, so the pad can say so if it takes a while (391).
    var pinWaiting by remember { mutableStateOf(false) }
    val surfaces = LocalMoriviaSurfaces.current
    val lockOn = newPin != null || (!pinRemoved && existing?.locked == true)
    val pinRowRequester = remember { FocusRequester() }
    // After a PIN is changed, focus lands on Change PIN (387); after the lock is turned on it stays on PIN lock (390).
    val changePinRequester = remember { FocusRequester() }
    var focusChangePin by remember { mutableStateOf(false) }
    // The pad began by asking the PIN the profile has (a change): its note keeps its room for the steps after (387).
    val padWithCheck = remember { booleanArrayOf(false) }
    val saveRequester = remember { FocusRequester() }
    val cancelRequester = remember { FocusRequester() }
    // With no name Save is off and cannot take focus (394): the way onto the buttons lands on Cancel instead.
    val buttonsRequester = if (name.isBlank()) cancelRequester else saveRequester
    val copySettingsRequester = remember { FocusRequester() }
    val copyKeysRequester = remember { FocusRequester() }
    // The initial first, then the pictures; then the colours.
    // The pictures on offer (379: the account server's catalog, or the built-in ones), fixed while the editor is open.
    val pictures = remember { com.morivia.tv.data.AvatarCatalog.ids }
    val avatarFocus = remember { List(pictures.size + 1) { FocusRequester() } }
    val themeFocus = remember { List(MoriviaTheme.entries.size) { FocusRequester() } }
    // The picture and the colour last in focus on this visit (-1 for none yet): Up or Down back into the grid lands
    // there, even if it was not chosen.
    val pictureFocusAt = remember { intArrayOf(-1) }
    val themeFocusAt = remember { intArrayOf(-1) }

    // Up and Down go through the sections and, in the two grids, row by row in the same column (see
    // [EditorNavigation]). Read when focus moves, so a grid is entered in the column of the item in focus or chosen
    // there last: on its first row from above, on its last row from below.
    fun requesterOf(section: Section, fromAbove: Boolean): FocusRequester = when (section) {
        Section.NAME -> if (editingName) fieldRequester else nameRowRequester
        Section.INITIAL -> avatarFocus[0]
        Section.PICTURES -> {
            val chosen = pictures.indexOf(avatar)
            avatarFocus[1 + if (fromAbove) EditorNavigation.enterFromAbove(pictureFocusAt[0], chosen, pictures.size, AVATAR_COLUMNS)
            else EditorNavigation.enterFromBelow(pictureFocusAt[0], chosen, pictures.size, AVATAR_COLUMNS)]
        }
        Section.THEME -> themeFocus[
            if (fromAbove) EditorNavigation.enterFromAbove(themeFocusAt[0], theme.ordinal, themeFocus.size, THEME_COLUMNS)
            else EditorNavigation.enterFromBelow(themeFocusAt[0], theme.ordinal, themeFocus.size, THEME_COLUMNS)
        ]
        Section.COPY_SETTINGS -> copySettingsRequester
        Section.COPY_KEYS -> copyKeysRequester
        Section.PIN_LOCK -> pinRowRequester
        Section.BUTTONS -> buttonsRequester
    }

    fun below(section: Section): FocusRequester =
        EditorNavigation.below(section, canCopy)?.let { requesterOf(it, fromAbove = true) } ?: FocusRequester.Cancel

    fun above(section: Section): FocusRequester =
        EditorNavigation.above(section, canCopy)?.let { requesterOf(it, fromAbove = false) } ?: FocusRequester.Cancel

    val placeAtOpen = remember { store.profiles.indexOfFirst { it.id == profileId } }
    fun close(focusOn: String? = profileId ?: WHO_FOCUS_ADD.takeIf { !fromSettings }) {
        // Settings puts focus back on the profile's row, whatever it is called now; on the nearest one when it is gone,
        // and on the new profile when it was the last there is room for, as Add profile is gone then (395).
        if (fromSettings) {
            val all = store.profiles
            val row = when {
                profileId != null -> all.firstOrNull { it.id == profileId } ?: all.getOrNull(placeAtOpen.coerceIn(0, maxOf(0, all.lastIndex)))
                all.size >= MAX_PROFILES -> all.firstOrNull { it.id == focusOn }
                else -> null
            }
            row?.let { com.morivia.tv.design.SettingsFocus.returnToRow(ownDirection(it.name)) }
        }
        // Who's watching puts focus back on the profile just edited, or on the new one (378); Add profile left
        // without saving puts it back on the Add profile card it was opened from (380).
        graph.whoFocusId = focusOn
        graph.screen = if (fromSettings) Screen.Main else Screen.WhoIsWatching
    }

    // The profile was removed on the account or another TV while it is edited here (395): the page and whatever is open on
    // it close softly, and nothing is saved. As after Delete here, someone picks another when it was the one in use.
    val removedElsewhere = profileId != null && store.profiles.none { it.id == profileId }
    LaunchedEffect(removedElsewhere) {
        if (!removedElsewhere || graph.screen !is Screen.ProfileEditor) return@LaunchedEffect
        pinCheck?.cancel()
        removingPin = false
        pinStep = 0
        keyboard?.hide()
        graph.hideNotice()
        if (store.active == null) graph.screen = Screen.WhoIsWatching else close()
    }

    fun save() {
        // Already saved and fading out: a second press of Save adds nothing twice.
        if (graph.screen !is Screen.ProfileEditor) return
        // Gone meanwhile: the page is about to close (395).
        if (removedElsewhere) return
        // Save is off while the name is blank (394); nothing happens, should a press still arrive.
        if (name.isBlank()) return
        // On an account the PIN is the account's: it goes to the account at Save (393), and the lock comes here with
        // the account's yes (391). Without an account it is stored at once, as before.
        val pinOnAccount = graph.pinsOnAccount && (newPin != null || pinRemoved)
        // The PIN is asked of the account first and alone (393): its call starts now, ahead of the profile's other
        // messages to the account, which queue behind it and go once it has its answer, whatever it is.
        val savedAt = android.os.SystemClock.elapsedRealtime()
        var pinAnswer: kotlinx.coroutines.Deferred<Int?>? = null
        fun sendPin(id: String) {
            if (!pinOnAccount) return
            val pin = newPin
            val current = checkedPin[0]
            pinAnswer = graph.scope.async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { graph.changePin(id, pin, current) }
        }
        val saved = if (existing == null) {
            store.create(name, theme, newPin.takeUnless { pinOnAccount }, avatar).also {
                savedAs = it.id
                sendPin(it.id)
                graph.startOwnAddons(it.id)
                graph.startOwnData(it.id)
                graph.startOwnKeys(it.id)
            }
        } else {
            var updated = existing.copy(name = name, theme = theme, avatar = avatar)
            // Your picture, or a built-in one again (382): the link itself stays on the account.
            val linkChanged = pictureLink != null && useLink != existing.usesPictureLink
            if (linkChanged) updated = updated.copy(usesPictureLink = useLink)
            if (!pinOnAccount) {
                if (newPin != null) updated = updated.withPin(newPin) else if (pinRemoved) updated = updated.withPin(null)
            }
            store.update(updated)
            sendPin(existing.id)
            if (existing.id == store.activeId) graph.refreshLauncherIcon()
            if (linkChanged) graph.sync.usePictureLink(existing.id, useLink)
            updated
        }
        // Its theme is on the page already, unless another was chosen by hand after it (395).
        // A profile chosen to copy from that is gone since gives nothing (395).
        val settingsSource = settingsFrom?.takeIf { id -> others.any { it.id == id } }
        settingsSource?.let { graph.copySettings(it, saved.id, withTheme = false) }
        val keysFilled = keysFrom?.takeIf { id -> others.any { it.id == id } }?.let { graph.copyKeys(it, saved.id) }
        // The account follows a new name or colour, so the site and the other TVs show the same.
        graph.sync.profilesChanged()
        // On an account the lock is the account's, so every TV asks for the same PIN. Its notice comes with the
        // account's answer, after the others.
        pinAnswer?.let { answer ->
            val pin = newPin
            val wasLocked = existing?.locked == true
            graph.scope.launch {
                val notSaved = answer.await()
                // Never over the closing editor: the notice still waits until it has gone.
                val left = NOTICE_AFTER_CLOSE_MS - (android.os.SystemClock.elapsedRealtime() - savedAt)
                if (!graph.settings.reduceMotion && left > 0L) kotlinx.coroutines.delay(left)
                graph.showNoticesAfter(
                    listOf(
                        notSaved ?: when {
                            pin == null -> R.string.profile_pin_removed
                            wasLocked -> R.string.profile_pin_changed
                            else -> R.string.profile_pin_saved
                        },
                    ),
                )
            }
        }
        // What was done, once the editor has faded out (382).
        graph.showNotices(
            com.morivia.tv.data.ProfileNotices.afterSave(
                pinSet = newPin != null && !pinOnAccount,
                wasLocked = existing?.locked == true,
                pinRemoved = pinRemoved && !pinOnAccount,
                settingsCopied = settingsSource != null,
                keysCopied = (keysFilled ?: 0) > 0,
                keysMissingNone = keysFilled == 0,
            ).map { notice ->
                when (notice) {
                    com.morivia.tv.data.ProfileNotices.Notice.PIN_SAVED -> R.string.profile_pin_saved
                    com.morivia.tv.data.ProfileNotices.Notice.PIN_CHANGED -> R.string.profile_pin_changed
                    com.morivia.tv.data.ProfileNotices.Notice.PIN_REMOVED -> R.string.profile_pin_removed
                    com.morivia.tv.data.ProfileNotices.Notice.SETTINGS_COPIED -> R.string.profile_settings_copied
                    com.morivia.tv.data.ProfileNotices.Notice.KEYS_COPIED -> R.string.profile_keys_copied
                    com.morivia.tv.data.ProfileNotices.Notice.NO_KEYS_MISSING -> R.string.profile_keys_none_missing
                }
            },
            after = if (graph.settings.reduceMotion) 0L else NOTICE_AFTER_CLOSE_MS,
        )
        close(saved.id)
    }

    var pinWasOpen by remember { mutableStateOf(false) }

    fun startPinChoice(afterCheck: Boolean = false) {
        pinWasOpen = true
        padWithCheck[0] = afterCheck
        lockAsked[0] = existing?.takeIf { !it.locked && !afterCheck }?.let { graph.askLock(it.id) }
        firstPin = ""
        pinError = null
        // A change goes on in the same pad: the digits clear for the new PIN (387).
        pinAttempt++
        pinStep = 1
    }

    // The PIN the profile has, given on the pad: one check at a time, stopped when the pad is closed.
    fun checkPin(pin: String) {
        val profile = existing ?: return
        if (pinCheck?.isActive == true) return
        pinCheck = pinScope.launch {
            // A lock from the account is checked there (five wrong tries lock it for three minutes, 386);
            // offline, the last PIN that was right, under the same rule.
            pinWaiting = true
            val answer = try { graph.checkPin(profile, pin) } finally { pinWaiting = false }
            // Closed with Back while the account was asked: the answer changes nothing.
            if (!removingPin) return@launch
            if (answer.ok) {
                pinError = null
                removingPin = false
                pinChecked = true
                checkedPin[0] = pin
                val chosen = chosenPin[0]
                if (chosen != null) {
                    // The PIN set elsewhere was right: the one chosen before takes its place at Save (395).
                    chosenPin[0] = null
                    newPin = chosen
                    pinRemoved = false
                } else if (deleteAfterCheck) {
                    // Delete: the PIN was right, the button now asks to press again.
                    deleteAfterCheck = false
                    confirmDelete = true
                    graph.showNotice(R.string.profile_delete_body)
                } else if (changingPin) {
                    // Change PIN: the same pad goes on to the new PIN (387).
                    changingPin = false
                    startPinChoice(afterCheck = true)
                } else {
                    newPin = null
                    pinRemoved = true
                }
            } else {
                pinError = if (answer.blockedUntil > 0L) null else if (answer.unchecked) cantCheckPin else wrongPin
                pinAttempt++
            }
        }
    }

    // The keyboard takes the first Back for itself; the next one leaves the page (395).
    BackHandler { close() }

    // Whether the name holds focus: nobody has gone on to something else while the page was opening.
    val nameFocused = remember { booleanArrayOf(false) }

    LaunchedEffect(editingName) {
        if (editingName) {
            runCatching { fieldRequester.requestFocus() }
            keyboard?.show()
        } else if (leaveToInitial) {
            leaveToInitial = false
            kotlinx.coroutines.delay(30)
            runCatching { avatarFocus[0].requestFocus() }
        } else if (started) {
            runCatching { nameRowRequester.requestFocus() }
        } else {
            // The page opens on the name at the top, without the keyboard.
            started = true
            // Focus comes once every part of the page is there. Given while only the top was built, the panel was still
            // short: the room the soft scroll keeps around a focused row did not fit, and the page then slid down
            // under its title as the parts below arrived.
            EditorBuild.awaitWhole()
            // From Settings, focus stays where it is until the fade starts: Settings then stands still while this page
            // is built unseen, instead of the setting's light fading out across those first heavy frames.
            if (fromSettings && com.morivia.tv.design.RootFade.screen !is Screen.ProfileEditor) {
                com.morivia.tv.design.RootFade.await(com.morivia.tv.design.RootFade.starts) { it is Screen.ProfileEditor }
            }
            runCatching { nameRowRequester.requestFocus() }
            // The page is in and stands still: typing begins and the keyboard comes, this once (395). Not when the page
            // was left meanwhile, or something else on it is in focus.
            androidx.compose.runtime.snapshotFlow {
                graph.screen !is Screen.ProfileEditor ||
                    (com.morivia.tv.design.RootFade.shown is Screen.ProfileEditor && !com.morivia.tv.design.RootFade.fading)
            }.first { it }
            if (graph.screen is Screen.ProfileEditor && nameFocused[0]) editingName = true
        }
    }

    // A theme or a picture chosen here changes the whole page in the light's one glide (387): the card, the pictures, the
    // buttons and the switch, nothing after.
    CompositionLocalProvider(LocalMoriviaTheme provides shownTheme, com.morivia.tv.design.LocalThemeGlide provides true) {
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
                    // A new picture or colour fades in over the old one, as softly as the light behind glides.
                    val initial = com.morivia.tv.data.Profile.initialOf(name)
                    androidx.compose.animation.Crossfade(shownTheme to (if (useLink) LINK_MARK + avatar else avatar), animationSpec = com.morivia.tv.design.themeGlide(), label = "editorAvatar") { (t, a) ->
                        ProfileAvatar(t, initial, 136.dp, a.removePrefix(LINK_MARK), pictureLink?.takeIf { a.startsWith(LINK_MARK) })
                    }
                    Spacer(Modifier.height(18.dp))
                    // A name wider than the card gets smaller instead of being cut in the middle of a letter; the line
                    // keeps its height, so nothing under it moves while the name is typed (395).
                    Box(contentAlignment = Alignment.Center) {
                        val nameStyle = MoriviaText.Title.copy(fontSize = 22.sp, color = Color.White)
                        BasicText(" ", maxLines = 1, style = nameStyle)
                        BasicText(
                            ownDirection(name).ifBlank { " " },
                            maxLines = 1,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            style = nameStyle,
                            autoSize = com.morivia.tv.design.fitText(12.sp, 22.sp),
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    // The card's whole width, each name centred in it: the old and the new name only fade, neither moves
                    // sideways while the two are drawn together (390).
                    androidx.compose.animation.Crossfade(shownTheme.displayName, modifier = Modifier.fillMaxWidth(), animationSpec = com.morivia.tv.design.themeGlide(), label = "editorThemeName") { shown ->
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            BasicText(shown, maxLines = 1, style = MoriviaText.Small.copy(color = MoriviaColors.TextSecondary))
                        }
                    }
                }
                // Every step up or down glides the panel on as Show all's grid does: one scroll that takes each new
                // step as its new end, so quick presses carry on in one movement instead of stopping and starting.
                val scroll = rememberScrollState()
                val lastStep = remember { longArrayOf(0L, 0L) }
                CompositionLocalProvider(LocalBringIntoViewSpec provides rememberRoomScroll(scroll, SCROLL_ROOM)) {
                Column(
                    Modifier
                        .weight(1f)
                        // A held key moves at the same even pace as Show all: one line, or one choice, per step.
                        .onPreviewKeyEvent { e ->
                            val k = e.nativeKeyEvent
                            if (editingName || k.action != android.view.KeyEvent.ACTION_DOWN || k.repeatCount == 0) return@onPreviewKeyEvent false
                            val (slot, gap) = when (k.keyCode) {
                                android.view.KeyEvent.KEYCODE_DPAD_UP, android.view.KeyEvent.KEYCODE_DPAD_DOWN -> 0 to com.morivia.tv.main.ROW_STEP_MS
                                android.view.KeyEvent.KEYCODE_DPAD_LEFT, android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> 1 to com.morivia.tv.main.CARD_STEP_MS
                                else -> return@onPreviewKeyEvent false
                            }
                            if (k.eventTime - lastStep[slot] < gap) true else { lastStep[slot] = k.eventTime; false }
                        }
                        .clip(RoundedCornerShape(20.dp))
                        .background(if (surfaces.black) surfaces.dialog else MoriviaColors.Dialog.copy(alpha = 0.94f))
                        .border(1.dp, surfaces.edge, RoundedCornerShape(20.dp))
                        .verticalScroll(scroll)
                        .padding(32.dp),
                ) {
                    BasicText(
                        stringResource(if (existing == null) R.string.editor_new_title else R.string.editor_edit_title),
                        style = MoriviaText.Title.copy(color = Color.White),
                    )
                    Spacer(Modifier.height(24.dp))
                    BasicText(stringResource(R.string.editor_name), style = MoriviaText.Small.copy(color = MoriviaColors.TextSecondary))
                    Spacer(Modifier.height(8.dp))
                    if (editingName) {
                        // Typing goes on where the name ends (395).
                        var typed by remember { mutableStateOf(TextFieldValue(name, TextRange(name.length))) }
                        val rightToLeft = androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl
                        BasicTextField(
                            value = typed,
                            onValueChange = {
                                typed = it.copy(text = com.morivia.tv.data.VisibleSigns.take(it.text, NAME_MAX_LENGTH))
                                name = typed.text
                            },
                            singleLine = true,
                            // The name reads its own way and stands at the page's own edge, as the row does (395).
                            textStyle = MoriviaText.Button.copy(
                                color = Color.White,
                                textDirection = androidx.compose.ui.text.style.TextDirection.Content,
                                textAlign = if (rightToLeft) androidx.compose.ui.text.style.TextAlign.Right else androidx.compose.ui.text.style.TextAlign.Left,
                            ),
                            cursorBrush = SolidColor(Color.White),
                            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = {
                                keyboard?.hide()
                                if (name.isNotBlank()) editingName = false
                            }),
                            modifier = Modifier
                                .fillMaxWidth()
                                .focusRequester(fieldRequester)
                                .typedIn()
                                .focusProperties { down = below(Section.NAME) }
                                // With the keyboard closed by Back, Down would only move the cursor and leave
                                // the viewer stuck in the field: it ends the typing and goes on to the initial.
                                .onPreviewKeyEvent { e ->
                                    if (e.type != androidx.compose.ui.input.key.KeyEventType.KeyDown ||
                                        e.key != androidx.compose.ui.input.key.Key.DirectionDown
                                    ) return@onPreviewKeyEvent false
                                    keyboard?.hide()
                                    editingName = false
                                    leaveToInitial = true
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
                        NameRow(
                            name,
                            Modifier.focusRequester(nameRowRequester).focusProperties { down = below(Section.NAME) }
                                .onFocusChanged { nameFocused[0] = it.hasFocus },
                        ) { editingName = true }
                    }
                    if (built >= 2) {
                    Spacer(Modifier.height(24.dp))
                    AvatarGrid(
                        pictures = pictures,
                        shownLines = if (built >= 3) Int.MAX_VALUE else 1,
                        theme = shownTheme,
                        initial = com.morivia.tv.data.Profile.initialOf(name),
                        selected = if (useLink) LINK_MARK else avatar,
                        own = avatarFocus,
                        initialNav = {
                            up = above(Section.INITIAL)
                            down = below(Section.INITIAL)
                            // The initial is a section of its own: Left and Right stay in it (with Your picture, 382);
                            // start and end, so they go the way the page looks when it is mirrored too (395).
                            start = FocusRequester.Cancel
                            end = if (pictureLink != null) linkFocus else FocusRequester.Cancel
                        },
                        link = pictureLink,
                        linkFocus = linkFocus,
                        linkNav = {
                            up = above(Section.INITIAL)
                            down = below(Section.INITIAL)
                            start = avatarFocus[0]
                            end = FocusRequester.Cancel
                        },
                        onLink = { useLink = true },
                        picturesNav = { picture ->
                            val count = pictures.size
                            up = EditorNavigation.up(picture, count, AVATAR_COLUMNS)?.let { avatarFocus[1 + it] } ?: above(Section.PICTURES)
                            down = EditorNavigation.down(picture, count, AVATAR_COLUMNS)?.let { avatarFocus[1 + it] } ?: below(Section.PICTURES)
                            start = EditorNavigation.before(picture, AVATAR_COLUMNS)?.let { avatarFocus[1 + it] } ?: FocusRequester.Cancel
                            end = EditorNavigation.after(picture, count, AVATAR_COLUMNS)?.let { avatarFocus[1 + it] } ?: FocusRequester.Cancel
                        },
                        onPictureFocused = { pictureFocusAt[0] = it },
                    ) {
                        avatar = it
                        useLink = false
                    }
                    }
                    if (built >= 4) {
                    Spacer(Modifier.height(24.dp))
                    BasicText(stringResource(R.string.editor_theme), style = MoriviaText.Small.copy(color = MoriviaColors.TextSecondary))
                    Spacer(Modifier.height(10.dp))
                    ThemeGrid(
                        shownRows = if (built >= 5) Int.MAX_VALUE else 1,
                        own = themeFocus,
                        nav = { index ->
                            val count = themeFocus.size
                            up = EditorNavigation.up(index, count, THEME_COLUMNS)?.let { themeFocus[it] } ?: above(Section.THEME)
                            down = EditorNavigation.down(index, count, THEME_COLUMNS)?.let { themeFocus[it] } ?: below(Section.THEME)
                            start = EditorNavigation.before(index, THEME_COLUMNS)?.let { themeFocus[it] } ?: FocusRequester.Cancel
                            end = EditorNavigation.after(index, count, THEME_COLUMNS)?.let { themeFocus[it] } ?: FocusRequester.Cancel
                        },
                        onFocused = { themeFocusAt[0] = it },
                        selected = theme,
                        onPreview = { previewTheme = it },
                        onSelect = { theme = it; ownTheme = it; previewTheme = null },
                    )
                    }
                    if (built >= 6) {
                    Spacer(Modifier.height(20.dp))
                    // Copying is offered while another profile exists to copy from; if that changes, the rows slide.
                    Reveal(canCopy) {
                        SettingRow(
                            title = stringResource(R.string.editor_copy_settings),
                            subtitle = others.firstOrNull { it.id == settingsFrom }?.name?.let(::ownDirection) ?: stringResource(R.string.editor_copy_settings_sub),
                            modifier = Modifier.semantics { role = androidx.compose.ui.semantics.Role.Button }.focusRequester(copySettingsRequester).focusProperties {
                                up = above(Section.COPY_SETTINGS)
                                down = below(Section.COPY_SETTINGS)
                            },
                            softSubtitle = true,
                            onClick = { choosingSettings = true },
                        )
                        Spacer(Modifier.height(10.dp))
                        SettingRow(
                            title = stringResource(R.string.editor_copy_keys),
                            subtitle = others.firstOrNull { it.id == keysFrom }?.name?.let(::ownDirection) ?: stringResource(R.string.editor_copy_keys_sub),
                            modifier = Modifier.semantics { role = androidx.compose.ui.semantics.Role.Button }.focusRequester(copyKeysRequester).focusProperties {
                                up = above(Section.COPY_KEYS)
                                down = below(Section.COPY_KEYS)
                            },
                            softSubtitle = true,
                            onClick = { choosingKeys = true },
                        )
                        Spacer(Modifier.height(10.dp))
                    }
                    SettingToggle(
                        title = stringResource(R.string.editor_pin_lock),
                        subtitle = stringResource(if (lockOn) R.string.editor_pin_lock_on else R.string.editor_pin_lock_off),
                        checked = lockOn,
                        softSubtitle = true,
                        modifier = Modifier.focusRequester(pinRowRequester).focusProperties { up = above(Section.PIN_LOCK) },
                        onChange = { on ->
                            focusChangePin = false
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
                        enter = androidx.compose.animation.expandVertically(railMotion()) + androidx.compose.animation.fadeIn(railMotion()),
                        exit = androidx.compose.animation.shrinkVertically(railMotion()) + androidx.compose.animation.fadeOut(railMotion()),
                    ) {
                        Column {
                            Spacer(Modifier.height(10.dp))
                            SettingRow(
                                title = stringResource(R.string.editor_change_pin),
                                modifier = Modifier.focusRequester(changePinRequester),
                                onClick = {
                                    focusChangePin = true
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
                            Spacer(Modifier.height(10.dp))
                            // Remove PIN lock, as turning the lock off does: a saved PIN is asked for first; one
                            // only chosen on this visit simply goes.
                            SettingRow(
                                title = stringResource(R.string.who_remove_pin),
                                onClick = {
                                    if (existing?.locked == true && !pinRemoved && !pinChecked) {
                                        pinWasOpen = true
                                        pinError = null
                                        pinAttempt++
                                        removingPin = true
                                    } else {
                                        newPin = null
                                        if (existing?.locked == true) pinRemoved = true
                                        runCatching { pinRowRequester.requestFocus() }
                                    }
                                },
                            )
                        }
                    }
                    }
                    if (built >= EDITOR_SECTIONS) {
                    Spacer(Modifier.height(20.dp))
                    Row(
                        // Moving down onto the buttons always lands on Save, or on Cancel while Save is off.
                        Modifier.focusProperties { onEnter = { runCatching { buttonsRequester.requestFocus() } } }.focusGroup(),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        CapsuleButton(
                            stringResource(R.string.editor_save),
                            onClick = ::save,
                            primary = true,
                            modifier = Modifier.focusRequester(saveRequester),
                            enabled = name.isNotBlank(),
                        )
                        CapsuleButton(stringResource(R.string.editor_cancel), onClick = { close() }, modifier = Modifier.focusRequester(cancelRequester)
                            // Save is off with no name (394): Left stays here instead of jumping up into the colours.
                            .focusProperties { if (name.isBlank()) start = FocusRequester.Cancel })
                        // The first profile holds everyone's settings, so it can never be removed.
                        if (existing != null) {
                            CapsuleButton(
                                stringResource(if (confirmDelete) R.string.addons_remove_confirm else R.string.editor_delete),
                                modifier = Modifier.focusRequester(deleteRequester),
                                // The question fades in over Delete, and the button glides to its new width.
                                softText = true,
                                // In a long language the words get smaller instead of being cut.
                                fit = true,
                                onClick = {
                                    if (!confirmDelete && existing.locked && !pinChecked) {
                                        pinError = null
                                        pinAttempt++
                                        deleteAfterCheck = true
                                        removingPin = true
                                        return@CapsuleButton
                                    }
                                    // Already deleted (the editor is fading out), a second press does nothing.
                                    val stillThere = store.profiles.any { it.id == existing.id }
                                    if (confirmDelete && stillThere) {
                                        val wasActive = existing.id == store.activeId
                                        graph.hideNotice()
                                        graph.deleteProfile(existing.id)
                                        // The profile in use is gone: someone picks another before Home opens.
                                        if (wasActive) graph.screen = Screen.WhoIsWatching else close()
                                    } else if (!confirmDelete) {
                                        confirmDelete = true
                                        graph.showNotice(R.string.profile_delete_body)
                                    }
                                },
                            )
                        }
                    }
                    }
                }
                }
            }
            // What a deletion takes with it (382) lies over the top of the page, away from the buttons at the bottom, and
            // takes no room.
            com.morivia.tv.main.Notice(Modifier.align(Alignment.TopCenter).padding(top = 28.dp), bottom = 0.dp)
            if (choosingSettings) {
                CopyFromDialog(
                    keys = false,
                    others = others,
                    selected = settingsFrom,
                    onPick = { from ->
                        // The other profile's theme comes along with its settings, on the page at once (395).
                        if (from != settingsFrom) theme = others.firstOrNull { it.id == from }?.theme ?: ownTheme
                        settingsFrom = from
                        choosingSettings = false
                    },
                    onDismiss = { choosingSettings = false },
                    gone = removedElsewhere,
                )
            }
            if (choosingKeys) {
                CopyFromDialog(
                    keys = true,
                    others = others,
                    selected = keysFrom,
                    onPick = { keysFrom = it; choosingKeys = false },
                    onDismiss = { choosingKeys = false },
                    gone = removedElsewhere,
                )
            }
            // One PIN pad for every step of a visit, so asking the PIN it has, choosing a new one and confirming it change
            // softly inside the same card (387), and it fades out the way it came (see [Lingering]).
            val padStep: Any? = if (removingPin && existing != null) PAD_CHECK else pinStep.takeIf { it > 0 }
            if (removingPin) padWithCheck[0] = true
            Lingering(padStep) { step, open ->
                val checking = step == PAD_CHECK
                PinPad(
                    open = open,
                    title = when (step) {
                        PAD_CHECK -> stringResource(R.string.pin_enter_for, ownDirection(existing?.name.orEmpty()))
                        1 -> stringResource(R.string.pin_choose)
                        else -> stringResource(R.string.pin_confirm)
                    },
                    error = pinError,
                    resetKey = pinAttempt,
                    blockedUntil = if (checking && existing != null) graph.pinGuard.blockedUntil(existing.id) else 0L,
                    note = if (checking || padWithCheck[0]) stringResource(R.string.pin_forgot) else null,
                    // A guest has no account to reset the PIN on, so the line stays hidden in its kept room (388).
                    noteShown = checking && !graph.guest,
                    checking = pinWaiting,
                    onComplete = { pin -> if (checking) checkPin(pin) else if (pinStep == 1) {
                            firstPin = pin
                            pinError = null
                            pinStep = 2
                            pinAttempt++
                        } else if (pin == firstPin) {
                            if (pinCheck?.isActive == true) return@PinPad
                            pinCheck = pinScope.launch {
                                pinWaiting = true
                                val elsewhere = try { graph.lockedElsewhere(lockAsked[0]) } finally { pinWaiting = false }
                                // Closed with Back meanwhile: nothing is chosen.
                                if (pinStep == 0) return@launch
                                if (elsewhere) {
                                    chosenPin[0] = pin
                                    pinError = pinAlready
                                    pinAttempt++
                                    removingPin = true
                                } else {
                                    newPin = pin
                                    pinRemoved = false
                                }
                                // Focus goes back where the pad was opened from (390): on PIN lock after the lock was turned
                                // on, on Change PIN after a change (that row asked for it when it was pressed).
                                pinStep = 0
                            }
                        } else {
                            pinError = pinMismatch
                            pinStep = 1
                            pinAttempt++
                        }
                    },
                    onCancel = {
                        pinCheck?.cancel()
                        if (checking) { removingPin = false; changingPin = false; deleteAfterCheck = false; chosenPin[0] = null; pinError = null }
                        else pinStep = 0
                    },
                )
            }
        }
    }

    // Back on the PIN row after the PIN pad closes; on Change PIN after a PIN was made or changed (387).
    LaunchedEffect(pinStep, removingPin) {
        if (pinStep == 0 && !removingPin && pinWasOpen) {
            pinWasOpen = false
            if (focusChangePin && lockOn) {
                // Change PIN is sliding open under the lock: it takes focus once it is laid out.
                androidx.compose.runtime.withFrameNanos { }
                runCatching { changePinRequester.requestFocus() }
            } else {
                runCatching { pinRowRequester.requestFocus() }
            }
        }
    }
    // Back on Delete after its PIN pad closes.
    val deleteAsked = remember { booleanArrayOf(false) }
    LaunchedEffect(removingPin) {
        if (removingPin && deleteAfterCheck) deleteAsked[0] = true
        else if (!removingPin && deleteAsked[0]) {
            deleteAsked[0] = false
            runCatching { deleteRequester.requestFocus() }
        }
    }
}

// The PIN the profile has is asked for (turning the lock off or changing it, or before Delete).
private const val PAD_CHECK = "check"

/** The initial on its own, then Morivia's drawings seven to a row. A press chooses; the card on the left shows it. */
@Composable
private fun AvatarGrid(
    pictures: List<String>,
    /** How many lines of pictures are built yet (see [rememberBuiltSections]). */
    shownLines: Int,
    theme: MoriviaTheme,
    initial: String,
    selected: String,
    own: List<FocusRequester>,
    initialNav: FocusProperties.() -> Unit,
    /** Where Up, Down, Left and Right go from a picture, by its place among the pictures. */
    picturesNav: FocusProperties.(picture: Int) -> Unit,
    /** The profile's own picture (382), or null; with it, Your picture stands beside the initial. */
    link: String?,
    linkFocus: FocusRequester,
    linkNav: FocusProperties.() -> Unit,
    onLink: () -> Unit,
    onPictureFocused: (Int) -> Unit,
    onSelect: (String) -> Unit,
) {
    val lines = pictures.chunked(AVATAR_COLUMNS)
    Column {
        BasicText(stringResource(R.string.editor_initial), style = MoriviaText.Small.copy(color = MoriviaColors.TextSecondary))
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.Top) {
            AvatarCircle(theme, initial, "", selected, own[0], nav = initialNav, onFocused = {}, onSelect = onSelect)
            if (link != null) {
                Spacer(Modifier.width(12.dp))
                AvatarCircle(
                    theme, initial, LINK_MARK, selected, linkFocus,
                    nav = linkNav,
                    onFocused = {},
                    onSelect = { onLink() },
                    label = stringResource(R.string.editor_your_picture),
                    link = link,
                )
            } else if (AppGraph.account.signedIn) {
                // Where a picture of the profile's own is added: quietly, beside the initial.
                Spacer(Modifier.width(16.dp))
                BasicText(
                    stringResource(R.string.editor_picture_on_site),
                    style = MoriviaText.Small.copy(color = MoriviaColors.TextSecondary),
                    modifier = Modifier.align(Alignment.CenterVertically),
                )
            }
        }
        Spacer(Modifier.height(24.dp))
        BasicText(stringResource(R.string.editor_pictures), style = MoriviaText.Small.copy(color = MoriviaColors.TextSecondary))
        Spacer(Modifier.height(10.dp))
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            lines.take(shownLines).forEachIndexed { lineIndex, line ->
                Row {
                    line.forEachIndexed { column, key ->
                        val picture = lineIndex * AVATAR_COLUMNS + column
                        AvatarCircle(
                            theme, initial, key, selected, own[1 + picture],
                            nav = { picturesNav(picture) },
                            onFocused = { onPictureFocused(picture) },
                            onSelect = onSelect,
                            label = com.morivia.tv.data.AvatarCatalog.title(key) ?: key.replaceFirstChar { it.uppercase() },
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
    nav: FocusProperties.() -> Unit,
    onFocused: () -> Unit,
    onSelect: (String) -> Unit,
    /** The picture's name, shown under it. The initial has none. */
    label: String? = null,
    /** Your picture's link (382): drawn over the initial once loaded. */
    link: String? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val light = com.morivia.tv.design.focusLight(focused)
    // The ring of the chosen picture comes and goes as softly as focus does.
    val chosen by animateFloatAsState(if (key == selected) 1f else 0f, com.morivia.tv.design.themeGlide(), label = "pictureChosen")
    val accent = com.morivia.tv.design.themeColor(theme.accent, "pictureRing")
    Column(
        // Your picture's name is longer than the drawings' names: its cell grows to the whole name, never cutting it.
        when {
            label == null -> Modifier
            link != null -> Modifier.widthIn(min = AVATAR_CELL)
            else -> Modifier.width(AVATAR_CELL)
        },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
    Box(
        Modifier
            .focusRequester(own)
            .focusProperties(nav)
            .onFocusChanged { if (it.isFocused) onFocused() }
            .graphicsLayer { val z = 1f + 0.08f * light; scaleX = z; scaleY = z }
            .border(2.dp, androidx.compose.ui.graphics.lerp(accent.copy(alpha = chosen), Color.White, light), CircleShape)
            .padding(4.dp)
            .clip(CircleShape)
            .clickable(interactionSource = interaction, indication = null) { onSelect(key) }
            .semantics { contentDescription = label ?: key.ifEmpty { initial }; this.selected = key == selected },
    ) {
        // A new theme fades in over the old one in the light's glide (387).
        androidx.compose.animation.Crossfade(theme, animationSpec = com.morivia.tv.design.themeGlide(), label = "pictureTheme") { t ->
            ProfileAvatar(t, initial, 44.dp, if (link != null) "" else key, link)
        }
    }
    if (label != null) {
        Spacer(Modifier.height(4.dp))
        CircleName(label, light)
    }
    }
}

/** The small name under a picture or a colour, lighting up with it. */
@Composable
private fun CircleName(name: String, light: Float) {
    BasicText(
        name,
        maxLines = 1,
        softWrap = false,
        style = MoriviaText.Small.copy(fontSize = 10.sp, color = androidx.compose.ui.graphics.lerp(MoriviaColors.TextSecondary, Color.White, light)),
        // In large text a long name gets smaller instead of losing its last letter (395).
        autoSize = com.morivia.tv.design.fitText(7.sp, 10.sp),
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
            BasicText(ownDirection(name), style = MoriviaText.Button.copy(color = Color.White), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
    }
}

/** The colours, six to a row. */
@Composable
private fun ThemeGrid(
    /** How many rows of colours are built yet (see [rememberBuiltSections]). */
    shownRows: Int,
    own: List<FocusRequester>,
    /** Where Up, Down, Left and Right go from a colour, by its place. */
    nav: FocusProperties.(index: Int) -> Unit,
    onFocused: (Int) -> Unit,
    selected: MoriviaTheme,
    onPreview: (MoriviaTheme?) -> Unit,
    onSelect: (MoriviaTheme) -> Unit,
) {
    val rows = MoriviaTheme.entries.chunked(THEME_COLUMNS)
    Column(
        Modifier.onFocusChanged { if (!it.hasFocus) onPreview(null) },
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        rows.take(shownRows).forEachIndexed { rowIndex, row ->
            // Two rows of six, spread from the left edge of the panel to the right one.
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                row.forEachIndexed { column, t ->
                    val index = rowIndex * THEME_COLUMNS + column
                    val interaction = remember { MutableInteractionSource() }
                    val focused by interaction.collectIsFocusedAsState()
                    val light = com.morivia.tv.design.focusLight(focused)
                    // The ring of the chosen colour comes and goes as softly as focus does.
                    val chosen by animateFloatAsState(if (t == selected) 1f else 0f, com.morivia.tv.design.themeGlide(), label = "themeChosen")
                    Column(Modifier.width(THEME_CELL), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(
                        Modifier
                            .focusRequester(own[index])
                            .focusProperties { nav(index) }
                            .onFocusChanged { if (it.isFocused) onFocused(index) }
                            .size(42.dp)
                            .graphicsLayer { val z = 1f + 0.08f * light; scaleX = z; scaleY = z }
                            .border(
                                width = 2.dp,
                                color = androidx.compose.ui.graphics.lerp(Color.White.copy(alpha = 0.55f * chosen), Color.White, light),
                                shape = CircleShape,
                            )
                            .padding(5.dp)
                            .clip(CircleShape)
                            .background(t.swatch)
                            // Only a press changes the page: resting on a colour shows nothing new.
                            .clickable(interactionSource = interaction, indication = null) { onSelect(t) }
                            .semantics { contentDescription = t.label; this.selected = t == selected },
                    )
                    Spacer(Modifier.height(4.dp))
                    CircleName(t.label, light)
                    }
                }
            }
        }
    }
}

/** Since 378, an existing longer name stays as it is until it is edited. */
const val NAME_MAX_LENGTH = 20
private const val AVATAR_COLUMNS = 7
// 12 themes in two even rows of six, from edge to edge.
private const val THEME_COLUMNS = 6
private val AVATAR_CELL = 60.dp
private val THEME_CELL = 50.dp
/** Room kept above and below what has focus when the panel scrolls, so the heading over a row shows with it. */
private val SCROLL_ROOM = 72.dp

/**
 * Keeps [margin] of room around the focused row, as before, but leaves the scrolling itself to Compose, as in Show all:
 * a step that comes while the panel still moves only moves the end of that same movement, at the speed it already has.
 * A row in the panel's first half glides the panel all the way back to its top, so the heading shows whole again.
 */
@Composable
private fun rememberRoomScroll(state: androidx.compose.foundation.ScrollState, margin: androidx.compose.ui.unit.Dp): androidx.compose.foundation.gestures.BringIntoViewSpec {
    val px = with(androidx.compose.ui.platform.LocalDensity.current) { margin.toPx() }
    return remember(state, px) {
        object : androidx.compose.foundation.gestures.BringIntoViewSpec {
            override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float =
                if (state.value > 0 && offset + state.value + size <= containerSize / 2f) -state.value.toFloat()
                else com.morivia.tv.design.softScrollDistance(offset, size, containerSize, px)
        }
    }
}

private const val NO_COPY = ""

/**
 * Which profile to copy settings ([keys] false) or API keys ([keys] true) from, or none: the editor's rows and, since
 * 386, Copy settings in the hold-OK menu on Who's watching. [onPick] gets the profile's id, or null for none.
 */
@Composable
internal fun CopyFromDialog(
    keys: Boolean,
    others: List<com.morivia.tv.data.Profile>,
    selected: String?,
    onPick: (String?) -> Unit,
    onDismiss: () -> Unit,
    dim: DialogDim = DialogDim.Soft,
    ignoreHeldKey: Boolean = false,
    onOpening: (() -> Unit)? = null,
    onClosing: ((picked: String?) -> Unit)? = null,
    gone: Boolean = false,
) {
    ChoiceDialog(
        title = stringResource(if (keys) R.string.editor_copy_keys else R.string.editor_copy_settings),
        choices = listOf(Choice(NO_COPY, stringResource(R.string.editor_copy_keys_none))) +
            others.map { Choice(it.id, ownDirection(it.name)) },
        selected = selected ?: NO_COPY,
        dim = dim,
        drawnFirst = true,
        ignoreHeldKey = ignoreHeldKey,
        onOpening = onOpening,
        onClosing = onClosing,
        onPick = { onPick(it.takeIf { k -> k != NO_COPY }) },
        onDismiss = onDismiss,
        gone = gone,
    )
}

/**
 * How many of the editor's sections are built: one more each frame, from the top, until all [EDITOR_SECTIONS] are.
 * The root fade builds and draws the next screen unseen and starts its motion only once frames come on time, so the
 * page is whole before it shows. Shown at once instead (its fade already under way, as after signing up), it is
 * built whole.
 */
@Composable
private fun rememberBuiltSections(): Int {
    val whole = remember { com.morivia.tv.design.RootFade.screen is Screen.ProfileEditor }
    var built by remember { mutableIntStateOf(if (whole) EDITOR_SECTIONS else 1) }
    LaunchedEffect(Unit) {
        while (built < EDITOR_SECTIONS) {
            EditorBuild.building = true
            androidx.compose.runtime.withFrameNanos { }
            built++
        }
        EditorBuild.building = false
        EditorBuild.wholeCount++
    }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { EditorBuild.building = false } }
    return built
}

/** Whether the editor is still being built, a section a frame (see [rememberBuiltSections]). */
object EditorBuild {
    var building by mutableStateOf(false)
        internal set

    /** How many times an editor was built whole (390): Who's watching's menu waits for the next one. */
    var wholeCount by androidx.compose.runtime.mutableIntStateOf(0)
        internal set

    /**
     * Set by Who's watching's menu while its card is still on screen (390): the editor is built unseen under it, and its
     * fade starts only when this is done, right as the card has faded, so the two never show together and nothing waits.
     */
    var hold: kotlinx.coroutines.CompletableDeferred<Unit>? = null

    /** Waits for [hold], at most [EDITOR_HOLD_MS], then lets it go. */
    suspend fun awaitHold() {
        val h = hold ?: return
        kotlinx.coroutines.withTimeoutOrNull(EDITOR_HOLD_MS) { h.await() }
        if (hold === h) hold = null
    }

    /** Waits, at most [EDITOR_BUILD_WAIT_MS] past [after], until an editor has been built whole after it. */
    suspend fun awaitBuiltAfter(after: Int) {
        kotlinx.coroutines.withTimeoutOrNull(EDITOR_BUILD_WAIT_MS * 2) {
            androidx.compose.runtime.snapshotFlow { wholeCount }.first { it > after }
        }
    }

    /** Waits, at most [EDITOR_BUILD_WAIT_MS], until the editor is whole, so none of its building falls in a fade. */
    suspend fun awaitWhole() {
        kotlinx.coroutines.withTimeoutOrNull(EDITOR_BUILD_WAIT_MS) {
            androidx.compose.runtime.snapshotFlow { building }.first { !it }
        }
    }
}

private const val EDITOR_BUILD_WAIT_MS = 400L

/** The longest the editor waits for the menu's card to fade (390); the card takes [com.morivia.tv.design.RAIL_MS]. */
private const val EDITOR_HOLD_MS = 1200L

private const val EDITOR_SECTIONS = 7

/** After Save, the confirmations wait until the editor has faded out and the page under it stands still (382). */
private const val NOTICE_AFTER_CLOSE_MS = 700L
private const val LINK_MARK = "\u0000link"
