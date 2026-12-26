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
import androidx.compose.foundation.layout.wrapContentHeight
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
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.morivia.tv.AppGraph
import com.morivia.tv.design.AvatarPicture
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
    // Its text stays as it was drawn while a profile is entered and the next one's settings come in (384).
    com.morivia.tv.design.HoldText { WhoIsWatchingPage() }
}

@Composable
private fun WhoIsWatchingPage() {
    val graph = AppGraph
    val store = graph.profiles
    // A deleted profile's card is taken out of the row here first, so the others glide together; the profile itself
    // is deleted (store, account, its data) once they stand still. Moving a profile reorders the row here, step by
    // step, and the new order is written once, when the move ends.
    var hidden by remember { mutableStateOf(emptySet<String>()) }
    var order by remember { mutableStateOf<List<String>?>(null) }
    // A profile removed on the account or another TV while the page shows (395): its card fades out where it stands
    // before the others glide together, as for one deleted here. What was open for it closes softly, with its name.
    val going = remember { androidx.compose.runtime.mutableStateMapOf<String, Pair<Int, Profile>>() }
    val deletedHere = remember { HashSet<String>() }
    val lastSeen = remember { HashMap<String, Profile>() }
    val before = remember { arrayOf(store.profiles.toList()) }
    val stored = store.profiles.toList()
    before[0].forEachIndexed { i, p -> if (p.id !in deletedHere && stored.none { it.id == p.id }) going[p.id] = i to p }
    before[0] = stored
    stored.forEach { lastSeen[it.id] = it }
    LaunchedEffect(going.size) {
        if (going.isEmpty()) return@LaunchedEffect
        if (!graph.settings.reduceMotion) kotlinx.coroutines.delay(com.morivia.tv.design.RAIL_MS.toLong())
        going.clear()
    }
    val shown = if (going.isEmpty()) stored else stored.toMutableList().apply {
        going.values.sortedBy { it.first }.forEach { (at, p) -> if (none { it.id == p.id }) add(at.coerceAtMost(size), p) }
    }
    val profiles = shown.filter { it.id !in hidden }.let { list ->
        val o = order ?: return@let list
        list.sortedBy { p -> o.indexOf(p.id).let { if (it < 0) Int.MAX_VALUE else it } }
    }
    val activity = LocalActivity.current
    // Add Profile, and the screen with no profile yet, are in Morivia Original: no profile's colour stays behind.
    val homeTheme = MoriviaTheme.ORIGINAL
    // Back from Edit profile (Save or Back), focus comes to the profile just edited; after Add profile, to the new one
    // (378). Otherwise to the profile in use, as before.
    val canAdd = profiles.size < MAX_PROFILES
    // Add profile left without saving: focus goes back to the Add profile card it was opened from (380).
    val backToAdd = remember { graph.whoFocusId == WHO_FOCUS_ADD && canAdd }
    val startId = remember {
        graph.whoFocusId?.takeIf { id -> store.profiles.any { it.id == id } }.also { graph.whoFocusId = null }
    }
    var focusedTheme by remember {
        mutableStateOf(if (backToAdd) homeTheme else find0(store, startId)?.theme ?: store.active?.theme ?: profiles.firstOrNull()?.theme ?: homeTheme)
    }
    val requesters = remember { mutableMapOf<String, FocusRequester>() }
    val addRequester = remember { FocusRequester() }
    requesters[ADD_KEY] = addRequester
    var focusKey by remember { mutableStateOf(startId ?: ADD_KEY.takeIf { backToAdd } ?: store.activeId ?: profiles.firstOrNull()?.id ?: ADD_KEY) }
    // A locked profile asks for its PIN before it opens (null), before it is deleted (MENU_DELETE) and before settings are
    // copied into it (MENU_COPY, 386); its menu opens without one (378).
    var pinTarget by remember { mutableStateOf<Pair<Profile, String?>?>(null) }
    var pinError by remember { mutableStateOf<String?>(null) }
    var pinAttempt by remember { mutableIntStateOf(0) }
    val wrongPin = stringResource(R.string.pin_wrong)
    val cantCheckPin = stringResource(R.string.pin_cant_check)
    val pinMismatch = stringResource(R.string.pin_mismatch)
    val pinScope = androidx.compose.runtime.rememberCoroutineScope()
    var menuFor by remember { mutableStateOf<String?>(null) }
    var deleteFor by remember { mutableStateOf<String?>(null) }
    // Copy settings from the menu (386): the held profile, and the step: 1 which profile's settings, 2 which one's API keys.
    var copyFor by remember { mutableStateOf<String?>(null) }
    var copyStep by remember { mutableIntStateOf(0) }
    var copySettingsFrom by remember { mutableStateOf<String?>(null) }
    var movingId by remember { mutableStateOf<String?>(null) }
    // A new PIN is chosen twice: step 1 chooses, step 2 confirms.
    var newPinFor by remember { mutableStateOf<String?>(null) }
    var newPinStep by remember { mutableIntStateOf(1) }
    var firstPin by remember { mutableStateOf("") }
    // Remove PIN lock: the profile whose PIN is asked for before its lock comes off, and the running check.
    var unpinFor by remember { mutableStateOf<String?>(null) }
    var unpinCheck by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    // True while a typed PIN is checked, so the pad can say so if it takes a while (391).
    var pinWaiting by remember { mutableStateOf(false) }
    // Change PIN asks for the PIN the profile has now first (the same pad as Remove PIN lock), then a new one twice;
    // the account checks the old one again when the new one goes up (378).
    var changeAfter by remember { mutableStateOf(false) }
    val currentPin = remember { arrayOfNulls<String>(1) }
    // A first PIN chosen here while the profile got one on another TV (395): kept while the pad asks for that one.
    val chosenPin = remember { arrayOfNulls<String>(1) }
    val lockAsked = remember { arrayOfNulls<kotlinx.coroutines.Deferred<Boolean>>(1) }
    val pinAlready = stringResource(R.string.pin_already)
    var pinCheck by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val overlay = pinTarget != null || menuFor != null || deleteFor != null || newPinFor != null || unpinFor != null || copyFor != null
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    // A deleted profile's card fades out first; the others then glide together.
    var removingId by remember { mutableStateOf<String?>(null) }
    // The page dims behind the menu, the delete question and the PIN pad. The dim is the page's own, not the
    // dialogs', so it fades in with the first, stays while one leads to the next, and fades out with the last card.
    var undim by remember { mutableStateOf(false) }
    // The menu's and the delete question's windows are drawn unseen first; the dim holds still until the card starts
    // to open, then moves with it, so it never moves across that window's first heavy frame.
    var dialogOpening by remember { mutableStateOf(false) }
    LaunchedEffect(menuFor, deleteFor, copyStep) {
        undim = false
        if (menuFor == null && deleteFor == null && copyFor == null) dialogOpening = false
    }
    val heldDim = remember { floatArrayOf(0f) }
    // Read only where it is drawn: read here, every frame of the dim built the whole page anew, the cards too.
    val dim = animateFloatAsState(
        when {
            pinTarget != null || newPinFor != null || unpinFor != null -> com.morivia.tv.design.PIN_DIM
            (menuFor != null || deleteFor != null || copyFor != null) && !undim -> if (dialogOpening) com.morivia.tv.design.DIALOG_DIM else heldDim[0]
            else -> 0f
        },
        com.morivia.tv.design.railMotion(),
        label = "whoDim",
    )

    fun find(id: String?) = store.profiles.firstOrNull { it.id == id }

    /** The profile something is open for; one that is gone as it last was, so that can close softly (395). */
    fun findOrLast(id: String?) = find(id) ?: id?.let { lastSeen[it] }

    // Nothing stays open, or waits, for a profile that is gone (395): the menu and the questions close themselves (gone).
    LaunchedEffect(stored.map { it.id }) {
        fun isGone(id: String?) = id != null && find(id) == null
        if (isGone(pinTarget?.first?.id)) { pinCheck?.cancel(); pinTarget = null; pinError = null }
        if (isGone(unpinFor) || isGone(newPinFor)) {
            unpinCheck?.cancel()
            unpinFor = null
            newPinFor = null
            changeAfter = false
            currentPin[0] = null
            chosenPin[0] = null
            pinError = null
        }
        if (isGone(movingId)) movingId = null
    }

    fun enter(profile: Profile) {
        if (find(profile.id) == null) return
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
            deletedHere += id
            graph.deleteProfile(id)
            hidden = hidden - id
            deleting = null
        }
    }

    // The order a move made is written once, when the move ends (and if the page goes while one is under way).
    fun keepOrder() {
        val o = order ?: return
        order = null
        var moved = false
        o.filter { id -> store.profiles.any { it.id == id } }.forEachIndexed { i, id ->
            val at = store.profiles.indexOfFirst { it.id == id }
            if (at != i) { store.move(id, i - at); moved = true }
        }
        // The order is the account's too, so every TV and the site show the profiles the same way (378).
        if (moved) graph.sync.orderChanged()
    }
    LaunchedEffect(movingId) { if (movingId == null) keepOrder() }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { keepOrder() } }

    BackHandler {
        graph.pendingLink = null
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
    // Where the card in focus stands: when its profile is removed elsewhere, focus goes to the one beside it (395).
    val focusAt = remember { intArrayOf(0) }
    if (focusKey !in going) profiles.indexOfFirst { it.id == focusKey }.let { if (it >= 0) focusAt[0] = it }
    /** When a held Left or Right last took a step (see the row). */
    val heldStep = remember { longArrayOf(0L) }
    LaunchedEffect(profiles.size, stored.size, overlay) {
        if (!overlay) {
            // From Settings, focus stays where it is until the fade starts: Settings then stands still while this page
            // is built unseen, instead of the setting's light fading out across those first heavy frames.
            if (graph.whoFromSettings && com.morivia.tv.design.RootFade.screen != Screen.WhoIsWatching) {
                com.morivia.tv.design.RootFade.await(com.morivia.tv.design.RootFade.starts) { it == Screen.WhoIsWatching }
            }
            // Only while the page is the one shown: fading out under the next page, it leaves focus to that one.
            while (graph.screen == com.morivia.tv.Screen.WhoIsWatching) {
                if (!gotFocus[0]) {
                    val key = focusKey.takeIf { k -> stored.any { it.id == k && it.id !in hidden } || (k == ADD_KEY && canAdd) }
                        ?: stored.getOrNull(focusAt[0].coerceAtMost(stored.lastIndex)).takeIf { focusKey !in deletedHere && focusKey !in hidden }?.id
                        ?: stored.firstOrNull { it.id !in hidden }?.id ?: ADD_KEY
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
            MoriviaWordmark(markSize = com.morivia.tv.design.START_MARK_SIZE, textSize = com.morivia.tv.design.START_MARK_TEXT, theme = focusedTheme, markFollowsTheme = graph.settings.iconFollowsTheme, fontFamily = com.morivia.tv.design.heldFamily(com.morivia.tv.design.JakartaSans, heading = true))
            Spacer(Modifier.height(8.dp))
            BasicText(stringResource(R.string.who_title), style = com.morivia.tv.design.heldStyle(MoriviaText.Display, heading = true).copy(fontSize = 36.sp, color = Color.White))
            Spacer(Modifier.height(8.dp))
            // With profiles the viewer picks one; with none, one is made first. A change while the page shows crossfades
            // in the same line, which keeps the room of the longer of the two.
            val subtitleStyle = com.morivia.tv.design.heldStyle(MoriviaText.Body, heading = false).copy(fontSize = 15.sp, color = MoriviaColors.TextSecondary, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            Box(contentAlignment = Alignment.Center) {
                listOf(R.string.who_subtitle, R.string.who_subtitle_none).forEach { room ->
                    BasicText(stringResource(room), style = subtitleStyle, modifier = Modifier.graphicsLayer { alpha = 0f })
                }
                androidx.compose.animation.Crossfade(
                    if (profiles.isEmpty()) R.string.who_subtitle_none else R.string.who_subtitle,
                    animationSpec = com.morivia.tv.design.railMotion(),
                    label = "whoSubtitle",
                ) { text ->
                    BasicText(stringResource(text), style = subtitleStyle)
                }
            }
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
                // What comes while the page is seen fades in where it stands; what was there from the start does not (395).
                val rowSeen = remember { booleanArrayOf(false) }
                LaunchedEffect(built) {
                    if (!built) return@LaunchedEffect
                    repeat(2) { androidx.compose.runtime.withFrameNanos { } }
                    rowSeen[0] = true
                }
                val cards: @Composable () -> Unit = {
                    profiles.forEach { profile ->
                        key(profile.id) {
                            val requester = remember { FocusRequester() }
                            requesters[profile.id] = requester
                            // A moved profile, and the one it changes places with, glide to their new places; so do
                            // the others when a profile is deleted or comes from the account.
                            val index = profiles.indexOf(profile)
                            val slide = glideTo(firstPx + index * stepPx)
                            val leaving by animateFloatAsState(if (removingId == profile.id || profile.id in going) 0f else 1f, com.morivia.tv.design.railMotion(), label = "cardLeaving")
                            val coming = comingIn(late = rowSeen[0])
                            Box(
                                Modifier
                                    .zIndex(if (movingId == profile.id) 1f else 0f)
                                    .graphicsLayer {
                                        translationX = slide() * if (rtl) -1 else 1
                                        alpha = leaving * coming()
                                    },
                            ) {
                            ProfileCard(
                                profile = profile,
                                width = cardWidth,
                                enabled = !overlay && removingId == null && profile.id !in going,
                                moving = movingId == profile.id,
                                focusRequester = requester,
                                onFocused = { focusedTheme = profile.theme; focusKey = profile.id; if (movingId != profile.id) movingId = null },
                                onSelect = {
                                    when {
                                        movingId == profile.id -> movingId = null
                                        profile.locked -> pinTarget = profile to null
                                        else -> enter(profile)
                                    }
                                },
                                onMenu = { menuFor = profile.id },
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
                    Modifier
                        .fillMaxWidth()
                        .onFocusChanged { gotFocus[0] = it.hasFocus }
                        // A held key walks the profiles at the even pace a held key walks Add and Edit profile's lines:
                        // one profile per step, the repeats between steps let go, so the focus never runs ahead and
                        // stops the moment the key is let go. A single press, and moving a profile, are as before.
                        .onPreviewKeyEvent { e ->
                            val k = e.nativeKeyEvent
                            if (movingId != null || k.action != android.view.KeyEvent.ACTION_DOWN || k.repeatCount == 0) return@onPreviewKeyEvent false
                            if (k.keyCode != android.view.KeyEvent.KEYCODE_DPAD_LEFT && k.keyCode != android.view.KeyEvent.KEYCODE_DPAD_RIGHT) return@onPreviewKeyEvent false
                            if (k.eventTime - heldStep[0] < com.morivia.tv.main.ROW_STEP_MS) true else { heldStep[0] = k.eventTime; false }
                        },
                    horizontalArrangement = Arrangement.spacedBy(CARD_GAP, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (!built) return@Row
                    cards()
                    if (canAdd) {
                        val slide = glideTo(firstPx + profiles.size * stepPx)
                        val coming = comingIn(late = rowSeen[0])
                        Box(Modifier.graphicsLayer { translationX = slide() * if (rtl) -1 else 1; alpha = coming() }) {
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
                // The last place taken by a profile from another device: Add Profile fades out where it stood (395).
                val addPlace = remember { floatArrayOf(0f) }
                if (canAdd) addPlace[0] = firstPx + profiles.size * stepPx
                // Whole in the very frame it leaves the row, so nothing blinks.
                val addLight = remember(canAdd) {
                    androidx.compose.animation.core.Animatable(if (!canAdd && rowSeen[0] && !graph.settings.reduceMotion) 1f else 0f)
                }
                LaunchedEffect(addLight) { if (addLight.value > 0f) addLight.animateTo(0f, com.morivia.tv.design.railMotion()) }
                val addGoes by remember(addLight) { androidx.compose.runtime.derivedStateOf { addLight.value > 0f } }
                if (addGoes) {
                    Box(
                        Modifier.align(Alignment.CenterStart)
                            .graphicsLayer { translationX = addPlace[0] * if (rtl) -1 else 1; alpha = addLight.value }
                            .clearAndSetSemantics { },
                    ) {
                        AddProfileCard(enabled = false, theme = homeTheme, focusRequester = remember { FocusRequester() }, onFocused = {}, onSelect = {})
                    }
                }
            }
            // The hint stands halfway between the cards and the bottom of the screen.
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                // A confirmation (PIN saved, changed or removed) shows in the hint's place for a moment: the hint
                // fades out under it and back after it, and nothing else moves (382).
                val hintLight by androidx.compose.animation.core.animateFloatAsState(
                    if (graph.notice != null) 0f else 1f,
                    com.morivia.tv.design.railMotion(),
                    label = "whoHintUnderNotice",
                )
                if (profiles.isNotEmpty()) {
                    // Into and out of moving a profile, the hint fades to the other one.
                    androidx.compose.animation.Crossfade(movingId != null, modifier = Modifier.graphicsLayer { alpha = hintLight }, animationSpec = com.morivia.tv.design.railMotion(), label = "whoHint") { moving ->
                        BasicText(
                            stringResource(if (moving) R.string.who_move_hint else R.string.who_menu_hint),
                            style = com.morivia.tv.design.heldStyle(MoriviaText.Small, heading = false).copy(color = MoriviaColors.TextTertiary, textAlign = TextAlign.Center),
                        )
                    }
                }
                com.morivia.tv.main.Notice(Modifier, bottom = 0.dp)
            }
        }

        // The page's own dim behind the dialogs and the PIN pad (see [dim]); free to draw while nothing is open.
        Box(Modifier.fillMaxSize().drawBehind { val d = dim.value; heldDim[0] = d; if (d > 0f) drawRect(Color.Black, alpha = d) })

        // The menu and the questions after it are opened by holding OK: the held key's repeats and its release pick
        // nothing in them. Their cards fade over the page's dim, which never blinks between one and the next.
        findOrLast(menuFor)?.let { profile ->
            val choices = buildList {
                add(Choice(MENU_EDIT, stringResource(R.string.editor_edit_title)))
                // As in the editor, from another profile (386); only when there is one to copy from.
                if (profiles.size > 1) add(Choice(MENU_COPY, stringResource(R.string.editor_copy_settings)))
                add(Choice(MENU_DELETE, stringResource(R.string.editor_delete)))
                add(Choice(MENU_PIN, stringResource(if (profile.locked) R.string.editor_change_pin else R.string.who_add_pin)))
                if (profile.locked) add(Choice(MENU_UNPIN, stringResource(R.string.who_remove_pin)))
                if (profiles.size > 1) add(Choice(MENU_MOVE, stringResource(R.string.who_move)))
            }
            ChoiceDialog(
                title = com.morivia.tv.design.ownDirection(profile.name),
                choices = choices,
                selected = MENU_EDIT,
                mark = false,
                ignoreHeldKey = true,
                dim = DialogDim.Outside,
                drawnFirst = true,
                onOpening = { dialogOpening = true },
                // Delete and the PIN pads come next over the same dim; anything else lets it fade with the card.
                onClosing = { picked ->
                    if (picked != MENU_DELETE && picked != MENU_PIN && picked != MENU_UNPIN && picked != MENU_COPY) undim = true
                    // Edit (390): the editor's fade is let go halfway through the card's fade, so the page goes out as
                    // the card goes and the editor comes in as it is gone, with no still frame between.
                    if (picked == MENU_EDIT) pinScope.launch {
                        kotlinx.coroutines.delay(com.morivia.tv.design.RAIL_MS / 2L)
                        com.morivia.tv.profiles.EditorBuild.hold?.complete(Unit)
                    }
                },
                // Edit (390): while the card stands still the editor is built unseen, as for Add profile; then the card
                // and the dim fade out as when the menu is closed with Back, and the editor's fade starts the moment they
                // are gone (onPick), with no wait between and the card never over the editor. Built while the card
                // faded, the card dropped frames; opened with the card standing, it showed over the editor.
                beforeClose = { picked ->
                    if (picked == MENU_EDIT) {
                        val built = com.morivia.tv.profiles.EditorBuild.wholeCount
                        com.morivia.tv.profiles.EditorBuild.hold = kotlinx.coroutines.CompletableDeferred()
                        graph.screen = Screen.ProfileEditor(profile.id)
                        com.morivia.tv.profiles.EditorBuild.awaitBuiltAfter(built)
                    }
                    // The PIN pads, the same way: the pad is built and drawn unseen while the card stands still,
                    // then the card fades out as the pad fades in, as they do inside the editor.
                    // A locked profile's Delete asks for its PIN first, on the same kind of pad.
                    // So does Copy settings, since it changes the locked profile (386).
                    val deleteLocked = (picked == MENU_DELETE || picked == MENU_COPY) && profile.locked
                    if (picked == MENU_PIN || picked == MENU_UNPIN || deleteLocked) {
                        pinError = null
                        pinAttempt++
                        when {
                            deleteLocked -> pinTarget = profile to picked
                            picked == MENU_PIN && !profile.locked -> {
                                currentPin[0] = null
                                lockAsked[0] = graph.askLock(profile.id)
                                firstPin = ""
                                newPinStep = 1
                                newPinFor = profile.id
                            }
                            else -> {
                                changeAfter = picked == MENU_PIN
                                unpinFor = profile.id
                            }
                        }
                        repeat(PAD_BUILT_FRAMES) { androidx.compose.runtime.withFrameNanos { } }
                    }
                },
                onDismiss = { menuFor = null },
                gone = find(profile.id) == null,
                onPick = { picked ->
                    menuFor = null
                    // Gone while the card faded (395): Edit, whose page is there already, closes itself.
                    if (find(profile.id) == null && picked != MENU_EDIT) { undim = true; return@ChoiceDialog }
                    when (picked) {
                        MENU_EDIT -> com.morivia.tv.profiles.EditorBuild.hold?.complete(Unit)
                        MENU_PIN, MENU_UNPIN -> Unit
                        MENU_DELETE -> if (!profile.locked) deleteFor = profile.id
                        MENU_MOVE -> movingId = profile.id
                        MENU_COPY -> if (!profile.locked) {
                            copySettingsFrom = null
                            copyFor = profile.id
                            copyStep = 1
                        }
                    }
                },
            )
        }

        // Copy settings (386): the editor's two questions, one after the other over the same dim, then the copy is made
        // exactly as the editor's Save makes it, with the same notices.
        findOrLast(copyFor)?.let { profile ->
            val others = store.profiles.filter { it.id != profile.id }
            val gone = find(profile.id) == null
            if (copyStep == 1) {
                CopyFromDialog(
                    keys = false,
                    others = others,
                    selected = null,
                    dim = DialogDim.Outside,
                    ignoreHeldKey = true,
                    onOpening = { dialogOpening = true },
                    onClosing = { picked -> if (picked == null) undim = true },
                    onPick = { from -> copySettingsFrom = from; copyStep = 2 },
                    onDismiss = { copyFor = null; copyStep = 0 },
                    gone = gone,
                )
            } else if (copyStep == 2) {
                CopyFromDialog(
                    keys = true,
                    others = others,
                    selected = null,
                    dim = DialogDim.Outside,
                    onOpening = { dialogOpening = true },
                    onClosing = { undim = true },
                    onPick = { picked ->
                        // A profile picked to copy from that is gone since gives nothing (395).
                        val settingsFrom = find(copySettingsFrom)?.id
                        val keysFrom = find(picked)?.id
                        copyFor = null
                        copyStep = 0
                        copySettingsFrom = null
                        if (settingsFrom == null && keysFrom == null || find(profile.id) == null) return@CopyFromDialog
                        // Once the card has faded out, so that work never falls inside its motion.
                        graph.scope.launch {
                            if (!graph.settings.reduceMotion) kotlinx.coroutines.delay((com.morivia.tv.design.RAIL_MS + SETTLE_MS).toLong())
                            settingsFrom?.let { graph.copySettings(it, profile.id) }
                            val keysFilled = keysFrom?.let { graph.copyKeys(it, profile.id) }
                            graph.sync.profilesChanged()
                            graph.showNotices(
                                com.morivia.tv.data.ProfileNotices.afterSave(
                                    pinSet = false, wasLocked = false, pinRemoved = false,
                                    settingsCopied = settingsFrom != null, keysCopied = (keysFilled ?: 0) > 0,
                                    keysMissingNone = keysFilled == 0,
                                ).map { notice ->
                                    when (notice) {
                                        com.morivia.tv.data.ProfileNotices.Notice.KEYS_COPIED -> R.string.profile_keys_copied
                                        com.morivia.tv.data.ProfileNotices.Notice.NO_KEYS_MISSING -> R.string.profile_keys_none_missing
                                        else -> R.string.profile_settings_copied
                                    }
                                },
                            )
                        }
                    },
                    onDismiss = { copyFor = null; copyStep = 0; copySettingsFrom = null },
                    gone = gone,
                )
            }
        }

        findOrLast(deleteFor)?.let { profile ->
            ChoiceDialog(
                title = stringResource(R.string.who_delete_title, com.morivia.tv.design.ownDirection(profile.name)),
                // What goes with it, and, for the first profile, that what everyone shares stays for the next one (382).
                message = stringResource(R.string.profile_delete_body) +
                    if (profile.id == store.primaryId && store.profiles.size > 1) "\n" + stringResource(R.string.profile_delete_first) else "",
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
                gone = find(profile.id) == null,
                onPick = { picked ->
                    deleteFor = null
                    if (picked == MENU_DELETE && find(profile.id) != null) { removingId = profile.id; deleting = profile.id }
                },
            )
        }

        // One PIN pad for Add PIN code, Change PIN and Remove PIN lock: asking the PIN the profile has, choosing a new one
        // and confirming it change softly inside the same card (387); it fades out the way it came (see [Lingering]).
        val padMode: Int? = when {
            newPinFor != null -> newPinStep
            unpinFor != null -> PAD_CHECK_STEP
            else -> null
        }
        val padKey = padMode?.let { mode -> find(newPinFor ?: unpinFor)?.let { it to mode } }
        // The pad began by asking the PIN the profile has: the note under it keeps its room for the steps after.
        val padWithCheck = remember { booleanArrayOf(false) }
        val padWasOpen = remember { booleanArrayOf(false) }
        if (padKey != null) {
            if (padKey.second == PAD_CHECK_STEP) padWithCheck[0] = true else if (!padWasOpen[0]) padWithCheck[0] = false
        }
        padWasOpen[0] = padKey != null
        // The PIN is stored once the pad has faded out, so that work never falls inside its motion; on the app's own scope,
        // so leaving the page at once still keeps it. On an account the lock is the account's, so the site and every TV ask
        // for the same PIN; a PIN changed there needs the one it had, which the account checks. The lock here changes only
        // once the account has said yes (391).
        fun keepPin(profileId: String, pin: String, current: String?) {
            graph.scope.launch {
                if (!graph.settings.reduceMotion) kotlinx.coroutines.delay((com.morivia.tv.design.RAIL_MS + SETTLE_MS).toLong())
                find(profileId) ?: return@launch
                val notSaved = graph.changePin(profileId, pin, current = current)
                graph.showNotices(listOf(notSaved ?: if (current != null) R.string.profile_pin_changed else R.string.profile_pin_saved))
            }
        }
        Lingering(padKey) { (profile, mode), open ->
            val checking = mode == PAD_CHECK_STEP
            PinPad(
                open = open,
                ignoreHeldKey = true,
                scrim = false,
                title = when (mode) {
                    PAD_CHECK_STEP -> stringResource(R.string.pin_enter_for, com.morivia.tv.design.ownDirection(profile.name))
                    1 -> stringResource(R.string.pin_choose)
                    else -> stringResource(R.string.pin_confirm)
                },
                error = pinError,
                resetKey = pinAttempt,
                blockedUntil = if (checking) graph.pinGuard.blockedUntil(profile.id) else 0L,
                note = if (checking || padWithCheck[0]) stringResource(R.string.pin_forgot) else null,
                // A guest has no account to reset the PIN on, so the line stays hidden in its kept room (388).
                noteShown = checking && !graph.guest,
                checking = pinWaiting,
                onComplete = { pin ->
                    if (checking) {
                        if (unpinCheck?.isActive == true) return@PinPad
                        unpinCheck = pinScope.launch {
                            // A lock from the account is checked there; offline, the last PIN that was right.
                            pinWaiting = true
                            val answer = try { graph.checkPin(profile, pin) } finally { pinWaiting = false }
                            // Closed with Back while the account was asked: the answer changes nothing.
                            if (unpinFor != profile.id) return@launch
                            val chosen = chosenPin[0]
                            if (answer.ok && chosen != null) {
                                // The PIN set elsewhere was right: the one chosen before takes its place.
                                chosenPin[0] = null
                                unpinFor = null
                                pinError = null
                                keepPin(profile.id, chosen, current = pin)
                            } else if (answer.ok && changeAfter) {
                                // Change PIN: the old one was right, now a new one, chosen twice.
                                currentPin[0] = pin
                                changeAfter = false
                                unpinFor = null
                                pinError = null
                                firstPin = ""
                                newPinStep = 1
                                pinAttempt++
                                newPinFor = profile.id
                            } else if (answer.ok) {
                                unpinFor = null
                                pinError = null
                                // As the editor's Save does: the profile, the account's list and the account's lock; once
                                // the pad has faded out, so that work never falls inside its motion.
                                graph.scope.launch {
                                    if (!graph.settings.reduceMotion) kotlinx.coroutines.delay((com.morivia.tv.design.RAIL_MS + SETTLE_MS).toLong())
                                    find(profile.id) ?: return@launch
                                    graph.sync.profilesChanged()
                                    // On an account the lock goes only once the account has said yes (391).
                                    val notSaved = graph.changePin(profile.id, null, current = pin)
                                    graph.showNotices(listOf(notSaved ?: R.string.profile_pin_removed))
                                }
                            } else {
                                pinError = if (answer.blockedUntil > 0L) null else if (answer.unchecked) cantCheckPin else wrongPin
                                pinAttempt++
                            }
                        }
                    } else {
                        if (newPinStep == 1) {
                            firstPin = pin
                            pinError = null
                            newPinStep = 2
                            pinAttempt++
                        } else if (pin == firstPin) {
                            if (unpinCheck?.isActive == true) return@PinPad
                            unpinCheck = pinScope.launch {
                                val current = currentPin[0]
                                // A first PIN, while the profile got one on another TV meanwhile (395): the pad asks for that
                                // one, and the PIN just chosen takes its place after.
                                pinWaiting = true
                                val elsewhere = try { current == null && graph.lockedElsewhere(lockAsked[0]) } finally { pinWaiting = false }
                                // Closed with Back meanwhile: nothing is stored.
                                if (newPinFor != profile.id) return@launch
                                currentPin[0] = null
                                if (elsewhere) {
                                    chosenPin[0] = pin
                                    pinError = pinAlready
                                    pinAttempt++
                                    unpinFor = profile.id
                                    newPinFor = null
                                } else {
                                    newPinFor = null
                                    pinError = null
                                    keepPin(profile.id, pin, current)
                                }
                            }
                        } else {
                            pinError = pinMismatch
                            newPinStep = 1
                            pinAttempt++
                        }
                    }
                },
                onCancel = {
                    unpinCheck?.cancel()
                    if (checking) { unpinFor = null; changeAfter = false; chosenPin[0] = null; pinError = null }
                    else { newPinFor = null; pinError = null; currentPin[0] = null }
                },
            )
        }

        Lingering(pinTarget) { (profile, then), open ->
            PinPad(
                open = open,
                ignoreHeldKey = true,
                scrim = false,
                title = stringResource(R.string.pin_enter_for, com.morivia.tv.design.ownDirection(profile.name)),
                error = pinError,
                resetKey = pinAttempt,
                blockedUntil = graph.pinGuard.blockedUntil(profile.id),
                note = stringResource(R.string.pin_forgot),
                // A guest has no account to reset the PIN on, so the line stays hidden in its kept room (388).
                noteShown = !graph.guest,
                checking = pinWaiting,
                onComplete = { pin ->
                    if (pinCheck?.isActive == true) return@PinPad
                    pinCheck = pinScope.launch {
                        // A lock from the account is checked there (five wrong tries lock it for three minutes, 386);
                        // offline, the last PIN that was right opens it, under the same rule.
                        pinWaiting = true
                        val answer = try { graph.checkPin(profile, pin) } finally { pinWaiting = false }
                        if (pinTarget?.first?.id != profile.id) return@launch
                        if (answer.ok) {
                            pinTarget = null
                            pinError = null
                            when (then) {
                                MENU_DELETE -> deleteFor = profile.id
                                MENU_COPY -> {
                                    copySettingsFrom = null
                                    copyFor = profile.id
                                    copyStep = 1
                                }
                                else -> enter(find(profile.id) ?: profile)
                            }
                        } else {
                            pinError = if (answer.blockedUntil > 0L) null else if (answer.unchecked) cantCheckPin else wrongPin
                            pinAttempt++
                        }
                    }
                },
                onCancel = { pinCheck?.cancel(); pinTarget = null; pinError = null },
            )
        }

    }
}

/** The step of the shared PIN pad that asks the PIN the profile has (387); 1 and 2 choose and confirm a new one. */
private const val PAD_CHECK_STEP = 0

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
    // A held key carries the profile at the even pace a held Left or Right has in Add and Edit profile (390).
    val heldMove = remember { longArrayOf(0L) }
    // When OK went down on the card, by the key's own clock.
    val okDown = remember { longArrayOf(0L) }
    val holdMs = androidx.compose.ui.platform.LocalViewConfiguration.current.longPressTimeoutMillis
    val picture = 84.dp * (width / CARD_WIDTH)
    val lockedText = stringResource(R.string.settings_locked)
    CardFrame(
        label = com.morivia.tv.design.ownDirection(profile.name),
        theme = profile.theme,
        focused = focused,
        width = width,
        lifted = moving,
        modifier = Modifier
            .focusRequester(focusRequester)
            .onFocusChanged { if (it.isFocused) onFocused() }
            .onPreviewKeyEvent {
                // OK held long enough opens the menu even when the TV was busy as the key went down (395): counted from
                // when the app got to it, such a hold passed for a press and opened the profile. The press is not told
                // that the key was let go, so the hold it is waiting for comes true.
                if (it.key != Key.DirectionCenter && it.key != Key.Enter && it.key != Key.NumPadEnter) return@onPreviewKeyEvent false
                val k = it.nativeKeyEvent
                if (it.type == KeyEventType.KeyDown && k.repeatCount == 0) okDown[0] = k.eventTime
                it.type == KeyEventType.KeyUp && !moving && okDown[0] > 0L && k.eventTime - okDown[0] >= holdMs
            }
            .onPreviewKeyEvent {
                // While it is being moved, Left and Right carry the profile along instead of the focus.
                if (!moving || (it.key != Key.DirectionLeft && it.key != Key.DirectionRight)) false
                else {
                    val k = it.nativeKeyEvent
                    if (it.type == KeyEventType.KeyDown) {
                        if (k.repeatCount == 0) { heldMove[0] = k.eventTime; onMove(it.key == Key.DirectionRight) }
                        else if (k.eventTime - heldMove[0] >= com.morivia.tv.main.CARD_STEP_MS) { heldMove[0] = k.eventTime; onMove(it.key == Key.DirectionRight) }
                    }
                    true
                }
            }
            .onKeyEvent {
                if (!moving && it.type == KeyEventType.KeyUp && it.key == Key.Menu) { onMenu(); true } else false
            }
            // A screen reader says that the profile is locked, with its name (395).
            .semantics { if (profile.locked) stateDescription = lockedText }
            .combinedClickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = androidx.compose.ui.semantics.Role.Button,
                onLongClick = { if (!moving) onMenu() },
                onClick = onSelect,
            ),
    ) {
        Box(Modifier.size(picture)) {
            ProfileAvatar(profile.theme, profile.initial, picture, profile.avatar, profile.shownLink)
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
        fit = true,
        theme = theme,
        focused = focused,
        width = CARD_WIDTH,
        modifier = Modifier
            .focusRequester(focusRequester)
            .onFocusChanged { if (it.isFocused) onFocused() }
            .combinedClickable(enabled = enabled, interactionSource = interaction, indication = null, role = androidx.compose.ui.semantics.Role.Button, onClick = onSelect),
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
    /** Words of the app's own, too long for the card in some languages, get smaller instead of being cut (395). */
    fit: Boolean = false,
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
        val labelStyle = com.morivia.tv.design.heldStyle(MoriviaText.RowTitle, heading = false).copy(
            textAlign = TextAlign.Center,
        ).let { if (tight) it.copy(fontSize = 12.sp) else it }
        val side = if (tight) 6.dp else 10.dp
        val smallest = labelStyle.copy(fontSize = 9.sp, lineHeight = 10.5.sp)
        val measurer = androidx.compose.ui.text.rememberTextMeasurer()
        val room = with(androidx.compose.ui.platform.LocalDensity.current) { (width - side * 2).roundToPx() }
        // Words that do not fit on one line even then stand on two, in the height of the one.
        val two = fit && measurer.measure(label, smallest, softWrap = false, maxLines = 1).size.width > room
        Box(contentAlignment = Alignment.Center) {
            // An empty line at the full size: the card stays as high as the ones beside it.
            if (fit) BasicText("", if (two) Modifier.fillMaxWidth() else Modifier, style = labelStyle)
            if (two) BasicText(
                label,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.matchParentSize().wrapContentHeight(unbounded = true).padding(horizontal = side),
                style = smallest,
                color = { androidx.compose.ui.graphics.lerp(MoriviaColors.TextSecondary, Color.White, light.value) },
            ) else BasicText(
                label,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = side),
                style = labelStyle,
                color = { androidx.compose.ui.graphics.lerp(MoriviaColors.TextSecondary, Color.White, light.value) },
                autoSize = if (fit) com.morivia.tv.design.fitText(9.sp, labelStyle.fontSize) else null,
            )
        }
        Spacer(Modifier.height(10.dp))
        Box(
            Modifier
                .size(width = 26.dp, height = 4.dp)
                .clip(CircleShape)
                .drawBehind { drawRect(theme.swatch, alpha = light.value) },
        )
    }
}

/**
 * A profile picture: a drawing or the initial, on the profile theme's gradient. With [link] (the profile's own picture,
 * 382) that picture lies over it once it has loaded: until then, or when it cannot be read, the drawing stays.
 */
@Composable
fun ProfileAvatar(theme: MoriviaTheme, initial: String, size: Dp, avatar: String = "", link: String? = null) {
    Box(
        Modifier.size(size)
            // A page that fades draws its parts with the alpha one by one: with its own picture the circle is put
            // together first, so the drawing under the picture never shows through while the page fades.
            .then(
                if (link != null) Modifier.graphicsLayer { compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen }
                else Modifier,
            )
            .clip(CircleShape).background(theme.avatarBrush),
        contentAlignment = Alignment.Center,
    ) {
        if (com.morivia.tv.data.AvatarCatalog.knows(avatar)) {
            AvatarPicture(avatar, theme.ink, Modifier.size(size))
        } else BasicText(
            initial,
            style = TextStyle(
                fontFamily = com.morivia.tv.design.heldFamily(Inter, heading = false),
                fontWeight = FontWeight.SemiBold,
                fontSize = (size.value * 0.40f).sp,
                color = theme.ink,
            ),
        )
        if (link != null) LinkedPicture(link, size, theme.avatarBrush)
    }
}

/**
 * The profile's own picture (382), decoded at the size it is drawn, faded in only when it had to be fetched. It lies on
 * a full circle of the theme's own picture background, so where the picture is see-through nothing of the drawing or
 * the initial underneath shows; that circle comes and goes with the picture, so until it is ready, or when it cannot be
 * read, the drawing stays.
 */
@Composable
private fun LinkedPicture(link: String, size: Dp, backdrop: androidx.compose.ui.graphics.Brush) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val px = with(androidx.compose.ui.platform.LocalDensity.current) { size.roundToPx() }
    val request = remember(link, px) {
        coil3.request.ImageRequest.Builder(context).data(link).size(px, px).build()
    }
    val shown = remember(link) { androidx.compose.animation.core.Animatable(0f) }
    var fetched by remember(link) { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(fetched) {
        when (fetched) {
            null -> Unit
            false -> Unit
            true -> if (AppGraph.settings.reduceMotion) shown.snapTo(1f)
                else shown.animateTo(1f, androidx.compose.animation.core.tween(LINK_FADE_MS))
        }
    }
    coil3.compose.AsyncImage(
        model = request,
        contentDescription = null,
        contentScale = androidx.compose.ui.layout.ContentScale.Crop,
        onSuccess = { fetched = it.result.dataSource != coil3.decode.DataSource.MEMORY_CACHE },
        // A picture already in memory shows in its first frame; one fetched just now fades in.
        modifier = Modifier.size(size).graphicsLayer { alpha = if (fetched == false) 1f else shown.value }.background(backdrop, CircleShape),
    )
}

private const val LINK_FADE_MS = 240

/** How strong a card is drawn: whole when it was there from the start; one that came [late] fades in (395). */
@Composable
private fun comingIn(late: Boolean): () -> Float {
    val light = remember { androidx.compose.animation.core.Animatable(if (late && !AppGraph.settings.reduceMotion) 0f else 1f) }
    LaunchedEffect(Unit) { if (light.value < 1f) light.animateTo(1f, com.morivia.tv.design.railMotion()) }
    return { light.value }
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
                when {
                    AppGraph.settings.reduceMotion -> androidx.compose.animation.core.snap()
                    // A new place while the card still glides (a held key): the glide carries on at the speed it has
                    // towards the new end, as the panel of Add and Edit profile does, instead of starting again (390).
                    place.isRunning || place.velocity != 0f -> androidx.compose.animation.core.spring(stiffness = HELD_STIFFNESS)
                    else -> androidx.compose.animation.core.tween(MOVE_MS, easing = androidx.compose.animation.core.FastOutSlowInEasing)
                },
            )
        }
    }
    return { place.value - target }
}

private fun find0(store: com.morivia.tv.data.ProfileStore, id: String?) = store.profiles.firstOrNull { it.id == id }

const val MAX_PROFILES = 6
private const val MOVE_MS = 300
/** The held glide: about as long as a single step's 300 ms, without its start and stop. */
private const val HELD_STIFFNESS = 120f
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
/** [com.morivia.tv.AppGraph.whoFocusId] after Add profile was left without saving: focus goes back to the Add card (380). */
internal const val WHO_FOCUS_ADD = "\u0000add"
private const val MENU_EDIT = "edit"
private const val MENU_DELETE = "delete"
private const val MENU_PIN = "pin"
private const val MENU_MOVE = "move"
private const val MENU_UNPIN = "unpin"
private const val MENU_CANCEL = "cancel"
private const val MENU_COPY = "copy"

private const val OPEN_MS = 340
/** The page before this one is still fading out for the first part of the change. */
private const val OPEN_DELAY_MS = 180
