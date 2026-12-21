package com.morivia.tv.profiles

import androidx.activity.compose.LocalActivity
import com.morivia.tv.design.focusZoom
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.zIndex
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.morivia.tv.AppGraph
import com.morivia.tv.design.AvatarPicture
import com.morivia.tv.design.MORIVIA_AVATARS
import com.morivia.tv.R
import com.morivia.tv.Screen
import com.morivia.tv.data.Profile
import com.morivia.tv.design.Choice
import com.morivia.tv.design.ChoiceDialog
import com.morivia.tv.design.Inter
import com.morivia.tv.design.MoriviaColors
import com.morivia.tv.design.MoriviaIcons
import com.morivia.tv.design.MoriviaStage
import com.morivia.tv.design.MoriviaText
import com.morivia.tv.design.MoriviaTheme
import com.morivia.tv.design.MoriviaWordmark
import com.morivia.tv.design.PinPad
import com.morivia.tv.design.DialogDim
import com.morivia.tv.design.Lingering
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent

/**
 * Who's watching: up to six profiles on glass cards and Add Profile after them, together in the
 * middle of the screen. The stage takes the colour of the profile in focus. OK opens a
 * profile; holding OK (or Menu) opens its menu: edit, delete, PIN code, move.
 */
@Composable
fun WhoIsWatchingScreen() {
    val graph = AppGraph
    val store = graph.profiles
    // A deleted profile's card is taken out of the row here first, so the others glide together; the profile itself
    // is deleted (store, account, its data) once they stand still. Moving a profile reorders the row here, step by
    // step, and the new order is written once, when the move ends.
    var hidden by remember { mutableStateOf(emptySet<String>()) }
    var order by remember { mutableStateOf<List<String>?>(null) }
    val profiles = store.profiles.filter { it.id !in hidden }.let { list ->
        val o = order ?: return@let list
        list.sortedBy { p -> o.indexOf(p.id).let { if (it < 0) Int.MAX_VALUE else it } }
    }
    val activity = LocalActivity.current
    // Add Profile, and the screen with no profile yet, are in Morivia Original: no profile's colour stays behind.
    val homeTheme = MoriviaTheme.ORIGINAL
    var focusedTheme by remember { mutableStateOf(store.active?.theme ?: profiles.firstOrNull()?.theme ?: homeTheme) }
    val canAdd = profiles.size < MAX_PROFILES
    val requesters = remember { mutableMapOf<String, FocusRequester>() }
    val addRequester = remember { FocusRequester() }
    requesters[ADD_KEY] = addRequester
    var focusKey by remember { mutableStateOf(store.activeId ?: profiles.firstOrNull()?.id ?: ADD_KEY) }
    // A locked profile asks for its PIN before it opens (or before its menu opens).
    var pinTarget by remember { mutableStateOf<Pair<Profile, Boolean>?>(null) }
    var pinError by remember { mutableStateOf<String?>(null) }
    var pinAttempt by remember { mutableIntStateOf(0) }
    val wrongPin = stringResource(R.string.pin_wrong)
    val pinMismatch = stringResource(R.string.pin_mismatch)
    val pinScope = androidx.compose.runtime.rememberCoroutineScope()
    var menuFor by remember { mutableStateOf<String?>(null) }
    var deleteFor by remember { mutableStateOf<String?>(null) }
    var movingId by remember { mutableStateOf<String?>(null) }
    // A new PIN is chosen twice: step 1 chooses, step 2 confirms.
    var newPinFor by remember { mutableStateOf<String?>(null) }
    var newPinStep by remember { mutableIntStateOf(1) }
    var firstPin by remember { mutableStateOf("") }
    // Remove PIN lock: the profile whose PIN is asked for before its lock comes off, and the running check.
    var unpinFor by remember { mutableStateOf<String?>(null) }
    var unpinCheck by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val overlay = pinTarget != null || menuFor != null || deleteFor != null || newPinFor != null || unpinFor != null
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    // A deleted profile's card fades out first; the others then glide together.
    var removingId by remember { mutableStateOf<String?>(null) }
    // The page dims behind the menu, the delete question and the PIN pad. The dim is the page's own, not the
    // dialogs', so it fades in with the first, stays while one leads to the next, and fades out with the last card.
    var undim by remember { mutableStateOf(false) }
    // The menu's and the delete question's windows are drawn unseen first; the dim holds still until the card starts
    // to open, then moves with it, so it never moves across that window's first heavy frame.
    var dialogOpening by remember { mutableStateOf(false) }
    LaunchedEffect(menuFor, deleteFor) {
        undim = false
        if (menuFor == null && deleteFor == null) dialogOpening = false
    }
    val heldDim = remember { floatArrayOf(0f) }
    // Read only where it is drawn: read here, every frame of the dim built the whole page anew, the cards too.
    val dim = animateFloatAsState(
        when {
            pinTarget != null || newPinFor != null || unpinFor != null -> com.morivia.tv.design.PIN_DIM
            (menuFor != null || deleteFor != null) && !undim -> if (dialogOpening) com.morivia.tv.design.DIALOG_DIM else heldDim[0]
            else -> 0f
        },
        com.morivia.tv.design.railMotion(),
        label = "whoDim",
    )

    fun find(id: String?) = store.profiles.firstOrNull { it.id == id }

    fun enter(profile: Profile) {
        // Home's big picture is waited for again on the way in (see MainActivity), unless a page other than Home opens.
        if (profile.id != store.activeId || graph.mainTab == com.morivia.tv.main.MainTab.HOME.name) {
            com.morivia.tv.design.SharedStage.homePicture = false
            com.morivia.tv.design.SharedStage.awaitHomePicture = true
        }
        graph.enterProfile(profile)
    }

    // Its own key: removingId goes back to null halfway (the cards answer again during the glide), which must not
    // restart this effect and cancel the delete.
    var deleting by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(deleting) {
        val id = deleting ?: return@LaunchedEffect
        val still = !graph.settings.reduceMotion
        // The card fades out, then leaves the row and the others glide together; only once they stand still is the
        // profile deleted, so that work never falls inside the motion. Leaving the page halfway still finishes it.
        kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
            if (still) kotlinx.coroutines.delay(com.morivia.tv.design.RAIL_MS.toLong())
            hidden = hidden + id
            removingId = null
            if (still) kotlinx.coroutines.delay((MOVE_MS + SETTLE_MS).toLong())
            requesters.remove(id)
            graph.deleteProfile(id)
            hidden = hidden - id
            deleting = null
        }
    }

    // The order a move made is written once, when the move ends (and if the page goes while one is under way).
    fun keepOrder() {
        val o = order ?: return
        order = null
        o.filter { id -> store.profiles.any { it.id == id } }.forEachIndexed { i, id ->
            val at = store.profiles.indexOfFirst { it.id == id }
            if (at != i) store.move(id, i - at)
        }
    }
    LaunchedEffect(movingId) { if (movingId == null) keepOrder() }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { keepOrder() } }

    BackHandler {
        // Opened from Settings with a profile still in use: Back goes back to Settings, where it was.
        if (graph.whoFromSettings && store.active != null) {
            graph.whoFromSettings = false
            graph.screen = com.morivia.tv.Screen.Main
            return@BackHandler
        }
        // Without an account and without a profile there is nothing to open: Back returns to the start menu.
        if (graph.session.mode == com.morivia.tv.data.SessionMode.GUEST && profiles.isEmpty()) graph.signOut() else activity?.finish()
    }
    BackHandler(enabled = movingId != null) { movingId = null }

    // Profiles made on the site or on another device show up here too.
    LaunchedEffect(Unit) { graph.sync.fetchProfiles() }

    // A card always holds focus while the page shows: right after launch (slower after an install) the window
    // may take focus late or drop it again, and OK would then do nothing. Nothing else on the page takes focus.
    val gotFocus = remember { booleanArrayOf(false) }
    LaunchedEffect(profiles.size, overlay) {
        if (!overlay) {
            // From Settings, focus stays where it is until the fade starts: Settings then stands still while this page
            // is built unseen, instead of the setting's light fading out across those first heavy frames.
            if (graph.whoFromSettings && com.morivia.tv.design.RootFade.screen != Screen.WhoIsWatching) {
                com.morivia.tv.design.RootFade.await(com.morivia.tv.design.RootFade.starts) { it == Screen.WhoIsWatching }
            }
            // Only while the page is the one shown: fading out under the next page, it leaves focus to that one.
            while (graph.screen == com.morivia.tv.Screen.WhoIsWatching) {
                if (!gotFocus[0]) {
                    val key = focusKey.takeIf { k -> profiles.any { it.id == k } || (k == ADD_KEY && canAdd) }
                        ?: profiles.firstOrNull()?.id ?: ADD_KEY
                    runCatching { requesters[key]?.requestFocus() }
                }
                kotlinx.coroutines.delay(FOCUS_RETRY_MS)
            }
        }
    }

    // The page is built in two frames: the title first, the cards a frame later. Built all at once (while still
    // unseen under the screen before) it took one frame of almost a tenth of a second, a stop in the loading line.
    var built by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        androidx.compose.runtime.withFrameNanos { }
        built = true
    }

    // The page opens softly: its content rises a little into place while it fades in.
    val opened = remember { androidx.compose.animation.core.Animatable(0f) }
    LaunchedEffect(Unit) {
        opened.animateTo(
            1f,
            androidx.compose.animation.core.tween(OPEN_MS, delayMillis = OPEN_DELAY_MS, easing = androidx.compose.animation.core.FastOutSlowInEasing),
        )
    }
    val rise = with(androidx.compose.ui.platform.LocalDensity.current) { 14.dp.toPx() }

    MoriviaStage(focusedTheme) {
        Column(
            Modifier.fillMaxSize().graphicsLayer {
                alpha = opened.value
                translationY = (1f - opened.value) * rise
                // Each piece drawn at the fade's strength: a whole-screen picture of the page first, made anew every
                // frame of the fade, held the Streamer's graphics chip to about 36 frames a second.
                compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.ModulateAlpha
            },
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.weight(1f))
            MoriviaWordmark(markSize = com.morivia.tv.design.START_MARK_SIZE, textSize = com.morivia.tv.design.START_MARK_TEXT, theme = focusedTheme, markFollowsTheme = graph.settings.iconFollowsTheme)
            Spacer(Modifier.height(8.dp))
            BasicText(stringResource(R.string.who_title), style = MoriviaText.Display.copy(fontSize = 36.sp, color = Color.White))
            Spacer(Modifier.height(8.dp))
            BasicText(
                stringResource(R.string.who_subtitle),
                style = MoriviaText.Body.copy(fontSize = 15.sp, color = MoriviaColors.TextSecondary),
            )
            Spacer(Modifier.height(40.dp))
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                // The profiles and Add Profile stand together in the middle; the profiles get narrower to fit.
                val room = maxWidth - SIDE_MARGIN * 2 - if (canAdd) CARD_WIDTH + CARD_GAP else 0.dp
                val count = profiles.size.coerceAtLeast(1)
                val cardWidth = ((room - CARD_GAP * (count - 1)) / count).coerceIn(MIN_CARD_WIDTH, CARD_WIDTH)
                val density = androidx.compose.ui.platform.LocalDensity.current
                // Where each card starts, from the row's start edge: the cards stand together in the middle.
                val stepPx = with(density) { (cardWidth + CARD_GAP).toPx() }
                val rowWidth = cardWidth * profiles.size + CARD_GAP * (profiles.size - 1).coerceAtLeast(0) +
                    if (canAdd) (if (profiles.isEmpty()) CARD_WIDTH else CARD_GAP + CARD_WIDTH) else 0.dp
                val firstPx = with(density) { ((maxWidth - rowWidth) / 2).toPx() }
                val cards: @Composable () -> Unit = {
                    profiles.forEach { profile ->
                        key(profile.id) {
                            val requester = remember { FocusRequester() }
                            requesters[profile.id] = requester
                            // A moved profile, and the one it changes places with, glide to their new places; so do
                            // the others when a profile is deleted or comes from the account.
                            val index = profiles.indexOf(profile)
                            val slide = glideTo(firstPx + index * stepPx)
                            val leaving by animateFloatAsState(if (removingId == profile.id) 0f else 1f, com.morivia.tv.design.railMotion(), label = "cardLeaving")
                            Box(
                                Modifier
                                    .zIndex(if (movingId == profile.id) 1f else 0f)
                                    .graphicsLayer {
                                        translationX = slide() * if (rtl) -1 else 1
                                        alpha = leaving
                                    },
                            ) {
                            ProfileCard(
                                profile = profile,
                                width = cardWidth,
                                enabled = !overlay && removingId == null,
                                moving = movingId == profile.id,
                                focusRequester = requester,
                                onFocused = { focusedTheme = profile.theme; focusKey = profile.id; if (movingId != profile.id) movingId = null },
                                onSelect = {
                                    when {
                                        movingId == profile.id -> movingId = null
                                        profile.locked -> pinTarget = profile to false
                                        else -> enter(profile)
                                    }
                                },
                                onMenu = { if (profile.locked) pinTarget = profile to true else menuFor = profile.id },
                                onMove = { forward ->
                                    // Only the row's order changes per step; it is written when the move ends.
                                    val ids = (order ?: profiles.map { it.id }).toMutableList()
                                    val from = ids.indexOf(profile.id)
                                    val to = from + if (forward != rtl) 1 else -1
                                    if (from >= 0 && to in ids.indices) {
                                        ids.add(to, ids.removeAt(from))
                                        order = ids
                                    }
                                },
                            )
                            }
                        }
                    }
                }
                Row(
                    Modifier.fillMaxWidth().onFocusChanged { gotFocus[0] = it.hasFocus },
                    horizontalArrangement = Arrangement.spacedBy(CARD_GAP, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (!built) return@Row
                    cards()
                    if (canAdd) {
                        val slide = glideTo(firstPx + profiles.size * stepPx)
                        Box(Modifier.graphicsLayer { translationX = slide() * if (rtl) -1 else 1 }) {
                            AddProfileCard(
                                enabled = !overlay && removingId == null,
                                theme = homeTheme,
                                focusRequester = addRequester,
                                // Add Profile is in Original: the light glides to it as it does between profiles.
                                onFocused = { focusedTheme = homeTheme; focusKey = ADD_KEY; movingId = null },
                                onSelect = { graph.screen = Screen.ProfileEditor(null) },
                            )
                        }
                    }
                }
            }
            // The hint stands halfway between the cards and the bottom of the screen.
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                if (profiles.isNotEmpty()) {
                    // Into and out of moving a profile, the hint fades to the other one.
                    androidx.compose.animation.Crossfade(movingId != null, animationSpec = com.morivia.tv.design.railMotion(), label = "whoHint") { moving ->
                        BasicText(
                            stringResource(if (moving) R.string.who_move_hint else R.string.who_menu_hint),
                            style = MoriviaText.Small.copy(color = MoriviaColors.TextTertiary, textAlign = TextAlign.Center),
                        )
                    }
                }
            }
        }

        // The page's own dim behind the dialogs and the PIN pad (see [dim]); free to draw while nothing is open.
        Box(Modifier.fillMaxSize().drawBehind { val d = dim.value; heldDim[0] = d; if (d > 0f) drawRect(Color.Black, alpha = d) })

        // The menu and the questions after it are opened by holding OK: the held key's repeats and its release pick
        // nothing in them. Their cards fade over the page's dim, which never blinks between one and the next.
        find(menuFor)?.let { profile ->
            val choices = buildList {
                add(Choice(MENU_EDIT, stringResource(R.string.editor_edit_title)))
                add(Choice(MENU_DELETE, stringResource(R.string.editor_delete)))
                add(Choice(MENU_PIN, stringResource(if (profile.locked) R.string.editor_change_pin else R.string.who_add_pin)))
                if (profile.locked) add(Choice(MENU_UNPIN, stringResource(R.string.who_remove_pin)))
                if (profiles.size > 1) add(Choice(MENU_MOVE, stringResource(R.string.who_move)))
            }
            ChoiceDialog(
                title = profile.name,
                choices = choices,
                selected = MENU_EDIT,
                mark = false,
                ignoreHeldKey = true,
                dim = DialogDim.Outside,
                drawnFirst = true,
                onOpening = { dialogOpening = true },
                // Delete and the PIN pads come next over the same dim; anything else lets it fade with the card.
                onClosing = { picked ->
                    if (picked != MENU_DELETE && picked != MENU_PIN && picked != MENU_UNPIN) undim = true
                },
                // Edit: the editor is built and drawn unseen while the card still stands still; the card then closes
                // as the root fade starts, so the page fades out under the closing card and the editor fades in after
                // it, and none of the editor's first heavy frames fall inside the motion.
                beforeClose = { picked ->
                    if (picked == MENU_EDIT) {
                        val after = com.morivia.tv.design.RootFade.starts
                        graph.screen = Screen.ProfileEditor(profile.id)
                        com.morivia.tv.design.RootFade.await(after) { it is Screen.ProfileEditor }
                    }
                    // The PIN pads, the same way: the pad is built and drawn unseen while the card stands still,
                    // then the card fades out as the pad fades in, as they do inside the editor.
                    if (picked == MENU_PIN || picked == MENU_UNPIN) {
                        pinError = null
                        pinAttempt++
                        if (picked == MENU_PIN) {
                            firstPin = ""
                            newPinStep = 1
                            newPinFor = profile.id
                        } else {
                            unpinFor = profile.id
                        }
                        repeat(PAD_BUILT_FRAMES) { androidx.compose.runtime.withFrameNanos { } }
                    }
                },
                onDismiss = { menuFor = null },
                onPick = { picked ->
                    menuFor = null
                    when (picked) {
                        MENU_EDIT, MENU_PIN, MENU_UNPIN -> Unit
                        MENU_DELETE -> deleteFor = profile.id
                        MENU_MOVE -> movingId = profile.id
                    }
                },
            )
        }

        find(deleteFor)?.let { profile ->
            ChoiceDialog(
                title = stringResource(R.string.who_delete_title, profile.name),
                choices = listOf(
                    Choice(MENU_CANCEL, stringResource(R.string.editor_cancel)),
                    Choice(MENU_DELETE, stringResource(R.string.editor_delete)),
                ),
                selected = MENU_CANCEL,
                mark = false,
                ignoreHeldKey = true,
                dim = DialogDim.Outside,
                drawnFirst = true,
                onOpening = { dialogOpening = true },
                onClosing = { undim = true },
                onDismiss = { deleteFor = null },
                onPick = { picked ->
                    deleteFor = null
                    if (picked == MENU_DELETE) { removingId = profile.id; deleting = profile.id }
                },
            )
        }

        // The PIN pads fade out the way they came (see [Lingering]).
        Lingering(find(newPinFor)) { profile, open ->
            PinPad(
                open = open,
                ignoreHeldKey = true,
                scrim = false,
                title = stringResource(if (newPinStep == 1) R.string.pin_choose else R.string.pin_confirm),
                error = pinError,
                resetKey = pinAttempt,
                onComplete = { pin ->
                    if (newPinStep == 1) {
                        firstPin = pin
                        pinError = null
                        newPinStep = 2
                        pinAttempt++
                    } else if (pin == firstPin) {
                        newPinFor = null
                        pinError = null
                        // Stored once the pad has faded out, so that work never falls inside its motion; on the app's
                        // own scope, so leaving the page at once still keeps the PIN.
                        graph.scope.launch {
                            if (!graph.settings.reduceMotion) kotlinx.coroutines.delay((com.morivia.tv.design.RAIL_MS + SETTLE_MS).toLong())
                            val now = find(profile.id) ?: return@launch
                            store.update(now.withPin(pin))
                            // On an account the lock is the account's, so the site and every TV ask for the same PIN.
                            graph.sync.setPin(profile.id, pin)
                        }
                    } else {
                        pinError = pinMismatch
                        newPinStep = 1
                        pinAttempt++
                    }
                },
                onCancel = { newPinFor = null; pinError = null },
            )
        }

        Lingering(pinTarget) { (profile, menu), open ->
            PinPad(
                open = open,
                ignoreHeldKey = true,
                scrim = false,
                title = stringResource(R.string.pin_enter_for, profile.name),
                error = pinError,
                resetKey = pinAttempt,
                onComplete = { pin ->
                    pinScope.launch {
                        // A lock from the account is checked there; offline, the last PIN that was right opens it.
                        val answer = if (profile.accountPin) graph.sync.checkPin(profile, pin) else null
                        if (answer ?: profile.pinMatches(pin)) {
                            if (answer == true && !profile.pinMatches(pin)) store.update(profile.withPin(pin))
                            pinTarget = null
                            pinError = null
                            if (menu) menuFor = profile.id else enter(find(profile.id) ?: profile)
                        } else {
                            pinError = wrongPin
                            pinAttempt++
                        }
                    }
                },
                onCancel = { pinTarget = null; pinError = null },
            )
        }

        // Remove PIN lock asks for the PIN the profile has now, as turning the lock off in the editor does.
        Lingering(find(unpinFor)) { profile, open ->
            PinPad(
                open = open,
                ignoreHeldKey = true,
                scrim = false,
                title = stringResource(R.string.pin_enter_for, profile.name),
                error = pinError,
                resetKey = pinAttempt,
                onComplete = { pin ->
                    if (unpinCheck?.isActive == true) return@PinPad
                    unpinCheck = pinScope.launch {
                        // A lock from the account is checked there; offline, the last PIN that was right.
                        val answer = if (profile.accountPin) graph.sync.checkPin(profile, pin) else null
                        // Closed with Back while the account was asked: the answer changes nothing.
                        if (unpinFor != profile.id) return@launch
                        if (answer ?: profile.pinMatches(pin)) {
                            unpinFor = null
                            pinError = null
                            // As the editor's Save does: the profile, the account's list and the account's lock; once
                            // the pad has faded out, so that work never falls inside its motion.
                            graph.scope.launch {
                                if (!graph.settings.reduceMotion) kotlinx.coroutines.delay((com.morivia.tv.design.RAIL_MS + SETTLE_MS).toLong())
                                val now = find(profile.id) ?: return@launch
                                store.update(now.withPin(null))
                                graph.sync.profilesChanged()
                                graph.sync.setPin(profile.id, null)
                            }
                        } else {
                            pinError = wrongPin
                            pinAttempt++
                        }
                    }
                },
                onCancel = { unpinCheck?.cancel(); unpinFor = null; pinError = null },
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ProfileCard(
    profile: Profile,
    width: Dp,
    enabled: Boolean,
    moving: Boolean,
    focusRequester: FocusRequester,
    onFocused: () -> Unit,
    onSelect: () -> Unit,
    onMenu: () -> Unit,
    /** Left (false) or Right (true) while the profile is being moved. */
    onMove: (Boolean) -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val picture = 84.dp * (width / CARD_WIDTH)
    CardFrame(
        label = profile.name,
        theme = profile.theme,
        focused = focused,
        width = width,
        lifted = moving,
        modifier = Modifier
            .focusRequester(focusRequester)
            .onFocusChanged { if (it.isFocused) onFocused() }
            .onPreviewKeyEvent {
                // While it is being moved, Left and Right carry the profile along instead of the focus.
                if (!moving || (it.key != Key.DirectionLeft && it.key != Key.DirectionRight)) false
                else { if (it.type == KeyEventType.KeyDown) onMove(it.key == Key.DirectionRight); true }
            }
            .onKeyEvent {
                if (!moving && it.type == KeyEventType.KeyUp && it.key == Key.Menu) { onMenu(); true } else false
            }
            .combinedClickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                onLongClick = { if (!moving) onMenu() },
                onClick = onSelect,
            ),
    ) {
        Box(Modifier.size(picture)) {
            ProfileAvatar(profile.theme, profile.initial, picture, profile.avatar)
            if (profile.locked) {
                Box(
                    Modifier.align(Alignment.BottomEnd).size(picture / 3).clip(CircleShape).background(MoriviaColors.Dialog),
                    contentAlignment = Alignment.Center,
                ) {
                    Image(MoriviaIcons.Lock, contentDescription = null, modifier = Modifier.size(picture / 5.6f), colorFilter = ColorFilter.tint(Color.White))
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AddProfileCard(
    enabled: Boolean,
    theme: MoriviaTheme,
    focusRequester: FocusRequester,
    onFocused: () -> Unit,
    onSelect: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    CardFrame(
        label = stringResource(R.string.who_add),
        theme = theme,
        focused = focused,
        width = CARD_WIDTH,
        modifier = Modifier
            .focusRequester(focusRequester)
            .onFocusChanged { if (it.isFocused) onFocused() }
            .combinedClickable(enabled = enabled, interactionSource = interaction, indication = null, onClick = onSelect),
    ) {
        Box(
            Modifier.size(84.dp).clip(CircleShape).background(MoriviaColors.GlassButton),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                MoriviaIcons.Plus,
                contentDescription = null,
                modifier = Modifier.size(34.dp),
                colorFilter = ColorFilter.tint(Color.White),
            )
        }
    }
}

/**
 * One glass card: picture, name and, in focus, a white ring with a mark of the theme colour.
 * A card that is being moved stands a little higher and its ring takes the theme colour.
 */
@Composable
private fun CardFrame(
    label: String,
    theme: MoriviaTheme,
    focused: Boolean,
    width: Dp,
    modifier: Modifier,
    lifted: Boolean = false,
    picture: @Composable () -> Unit,
) {
    val scale by animateFloatAsState(focusZoom(focused, if (lifted) 1.13f else 1.07f), com.morivia.tv.design.railMotion(), label = "cardScale")
    // Glass, ring, name and mark all light up together with the growth, instead of switching at once. The light is
    // read only where it is drawn, so the card is not built or its name laid out anew in every frame of it.
    val light = animateFloatAsState(if (focused) 1f else 0f, com.morivia.tv.design.railMotion(), label = "focusLight")
    val lift by animateFloatAsState(if (lifted) 1f else 0f, com.morivia.tv.design.railMotion(), label = "cardLift")
    val shape = RoundedCornerShape(20.dp)
    val tight = width < CARD_WIDTH
    Column(
        modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .width(width)
            .clip(shape)
            .drawBehind { drawRect(androidx.compose.ui.graphics.lerp(MoriviaColors.GlassRest, MoriviaColors.GlassFocus, light.value)) }
            // Picked up to be moved, the white ring gives way softly to one in the theme's colour, and back.
            .drawWithContent {
                drawContent()
                val inset = 1.dp.toPx()
                if (lift > 0f) {
                    drawRoundRect(
                        theme.swatch,
                        topLeft = androidx.compose.ui.geometry.Offset(inset, inset),
                        size = androidx.compose.ui.geometry.Size(size.width - inset * 2, size.height - inset * 2),
                        cornerRadius = androidx.compose.ui.geometry.CornerRadius(20.dp.toPx() - inset),
                        alpha = lift,
                        style = androidx.compose.ui.graphics.drawscope.Stroke(inset * 2),
                    )
                }
                val ring = light.value * (1f - lift)
                if (ring > 0f) {
                    drawRoundRect(
                        Color.White,
                        topLeft = androidx.compose.ui.geometry.Offset(inset, inset),
                        size = androidx.compose.ui.geometry.Size(size.width - inset * 2, size.height - inset * 2),
                        cornerRadius = androidx.compose.ui.geometry.CornerRadius(20.dp.toPx() - inset),
                        alpha = ring,
                        style = androidx.compose.ui.graphics.drawscope.Stroke(inset * 2),
                    )
                }
            }
            .padding(top = if (tight) 16.dp else 24.dp, bottom = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        picture()
        Spacer(Modifier.height(if (tight) 10.dp else 16.dp))
        BasicText(
            label,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = if (tight) 6.dp else 10.dp),
            style = MoriviaText.RowTitle.copy(
                textAlign = TextAlign.Center,
            ).let { if (tight) it.copy(fontSize = 12.sp) else it },
            color = { androidx.compose.ui.graphics.lerp(MoriviaColors.TextSecondary, Color.White, light.value) },
        )
        Spacer(Modifier.height(10.dp))
        Box(
            Modifier
                .size(width = 26.dp, height = 4.dp)
                .clip(CircleShape)
                .drawBehind { drawRect(theme.swatch, alpha = light.value) },
        )
    }
}

/** A profile picture: a drawing or the initial, on the profile theme's gradient. */
@Composable
fun ProfileAvatar(theme: MoriviaTheme, initial: String, size: Dp, avatar: String = "") {
    Box(
        Modifier.size(size).clip(CircleShape).background(theme.avatarBrush),
        contentAlignment = Alignment.Center,
    ) {
        if (avatar in MORIVIA_AVATARS) {
            AvatarPicture(avatar, theme.ink, Modifier.size(size))
        } else BasicText(
            initial,
            style = TextStyle(
                fontFamily = Inter,
                fontWeight = FontWeight.SemiBold,
                fontSize = (size.value * 0.40f).sp,
                color = theme.ink,
            ),
        )
    }
}

/**
 * How far a card still is from [target], its place in pixels from the row's start edge: when the place changes (a
 * profile moved, deleted or added) the card glides there from where it was instead of jumping.
 */
@Composable
private fun glideTo(target: Float): () -> Float {
    // The card's place itself glides, and the card is drawn that far from where the row lays it out. In the very
    // frame the row changes, the place is still the old one, so the card stays where it was instead of jumping
    // for a frame before the glide starts.
    val place = remember { androidx.compose.animation.core.Animatable(target) }
    LaunchedEffect(target) {
        if (place.targetValue != target) {
            place.animateTo(
                target,
                if (AppGraph.settings.reduceMotion) androidx.compose.animation.core.snap()
                else androidx.compose.animation.core.tween(MOVE_MS, easing = androidx.compose.animation.core.FastOutSlowInEasing),
            )
        }
    }
    return { place.value - target }
}

const val MAX_PROFILES = 6
private const val MOVE_MS = 300
/** A little after a glide ends, before heavy work runs, so its last frames are never held up. */
private const val SETTLE_MS = 80
/** Frames a PIN pad opened from the menu is built and drawn unseen before the menu card starts to close. */
private const val PAD_BUILT_FRAMES = 3
private const val FOCUS_RETRY_MS = 200L

private val CARD_WIDTH = 132.dp
private val MIN_CARD_WIDTH = 64.dp
private val CARD_GAP = 16.dp
private val SIDE_MARGIN = 32.dp
private const val ADD_KEY = "add"
private const val MENU_EDIT = "edit"
private const val MENU_DELETE = "delete"
private const val MENU_PIN = "pin"
private const val MENU_MOVE = "move"
private const val MENU_UNPIN = "unpin"
private const val MENU_CANCEL = "cancel"

private const val OPEN_MS = 340
/** The page before this one is still fading out for the first part of the change. */
private const val OPEN_DELAY_MS = 180
