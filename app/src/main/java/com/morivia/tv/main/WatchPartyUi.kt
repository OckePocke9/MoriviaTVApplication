package com.morivia.tv.main

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.Player
import com.morivia.tv.AppGraph
import com.morivia.tv.R
import com.morivia.tv.Screen
import com.morivia.tv.data.PartyMember
import com.morivia.tv.data.PartyProblem
import com.morivia.tv.data.PartyTitle
import com.morivia.tv.data.PlayRequest
import com.morivia.tv.data.WatchParty
import com.morivia.tv.design.CapsuleButton
import com.morivia.tv.design.Choice
import com.morivia.tv.design.MoriviaColors
import com.morivia.tv.design.MoriviaDialog
import com.morivia.tv.design.MoriviaText
import com.morivia.tv.design.SettingRow
import com.morivia.tv.design.SettingToggle
import com.morivia.tv.design.TextEntryDialog
import com.morivia.tv.design.LocalMoriviaTheme
import com.morivia.tv.data.PartyMessage
import androidx.compose.foundation.layout.widthIn
import com.morivia.tv.design.QrCode
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs

private const val DRIFT_MS = 3_000L
private const val SEEK_TOLERANCE_MS = 1_500L
private const val PAUSE_TOLERANCE_MS = 750L
private const val SYNC_EVERY_MS = 3_000L

private fun myName(): String = AppGraph.profiles.active?.name?.takeIf { it.isNotBlank() } ?: "TV"

/** The profile's colour, which the party shows beside the name on apps that draw one. */
private fun myColor(): String = "#%06X".format((AppGraph.profiles.active?.theme?.accent?.toArgb() ?: 0) and 0xFFFFFF)

/** What the others are told this TV is playing. */
private fun partyTitle(request: PlayRequest): PartyTitle? {
    val meta = request.meta ?: return null
    val video = request.video
    return PartyTitle(
        type = meta.type,
        titleId = meta.id,
        videoId = request.videoId ?: return null,
        name = WatchParty.displayName(meta.name, video?.season, video?.episode),
        hint = if (AppGraph.party.shareStream) WatchParty.hintFor(request.stream) else null,
        heading = meta.name,
        season = video?.season,
        episode = video?.episode,
        episodeTitle = video?.title,
        poster = meta.poster,
        background = meta.background,
        logo = meta.logo,
    )
}

private fun problemText(problem: PartyProblem): Int = when (problem) {
    PartyProblem.NOT_FOUND, PartyProblem.BAD_CODE -> R.string.party_error_not_found
    PartyProblem.FULL -> R.string.party_error_full
    PartyProblem.ENDED -> R.string.party_ended
    PartyProblem.REMOVED -> R.string.party_error_removed
    PartyProblem.BUSY -> R.string.party_error_busy
    PartyProblem.UNAVAILABLE -> R.string.party_unavailable
    PartyProblem.NETWORK -> R.string.party_error_network
}

@Composable
private fun memberName(member: PartyMember): String =
    if (member.id == AppGraph.party.myId) stringResource(R.string.party_you, member.name) else member.name

@Composable
private fun memberLine(member: PartyMember): String? = if (member.host) stringResource(R.string.party_host) else null

/** True while a joiner does not see the host. */
private fun waitingForHost(): Boolean = AppGraph.party.let { !it.isHost && it.members.none { m -> m.host } }

/** A party code is six digits, typed on the same number pad as a profile's PIN. */
@Composable
private fun JoinDialog(onDone: () -> Unit) {
    var error by remember { mutableStateOf(false) }
    var tries by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    com.morivia.tv.design.PinPad(
        title = stringResource(R.string.party_join_title),
        error = if (error) stringResource(R.string.party_join_wrong) else null,
        resetKey = tries,
        onComplete = { code -> if (AppGraph.party.join(code, myName(), myColor())) onDone() else { error = true; tries++ } },
        onCancel = onDone,
        length = com.morivia.tv.data.WatchParty.CODE_LENGTH,
        shown = true,
    )
}

/** The party code, large enough to read across the room, with a QR code a phone can read and pass on. */
@Composable
private fun PartyCode(code: String) {
    val party = AppGraph.party
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column {
            BasicText(stringResource(R.string.party_code), style = MoriviaText.Small.copy(color = MoriviaColors.TextTertiary))
            BasicText(code, style = MoriviaText.Display.copy(color = Color.White, fontSize = 36.sp, letterSpacing = 6.sp))
            val status = when {
                !party.connected -> stringResource(R.string.party_connecting)
                waitingForHost() -> stringResource(R.string.party_waiting_host)
                else -> null
            }
            status?.let { BasicText(it, style = MoriviaText.Small.copy(color = MoriviaColors.TextSecondary)) }
        }
        Spacer(Modifier.width(24.dp))
        Box(Modifier.clip(RoundedCornerShape(10.dp)).background(Color.White).padding(8.dp)) {
            QrCode("Morivia watch party: $code", Modifier.size(88.dp))
        }
    }
}

/** Settings → Watch party: join, see who is there, and choose who controls. */
@Composable
internal fun WatchPartyPane() {
    val party = AppGraph.party
    var joining by remember { mutableStateOf(false) }
    val first = remember { FocusRequester() }
    var takeFocus by remember { mutableStateOf(false) }
    val code = party.code

    LaunchedEffect(Unit) { party.refresh() }
    // The rows change when a party starts or ends; the first new one takes the focus.
    LaunchedEffect(code == null, joining, party.busy) {
        if (!takeFocus || joining || party.busy) return@LaunchedEffect
        takeFocus = false
        withFrameNanos { }
        withFrameNanos { }
        runCatching { first.requestFocus() }
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        PaneTitle(stringResource(R.string.party_title))
        BasicText(stringResource(R.string.party_intro), style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary))
        Spacer(Modifier.height(6.dp))
        if (!party.available) {
            val why = if (AppGraph.account.signedIn) R.string.party_unavailable else R.string.party_sign_in
            BasicText(stringResource(why), style = MoriviaText.Body.copy(color = Color.White))
            return@Column
        }
        if (code == null) {
            SettingRow(
                stringResource(R.string.party_join),
                subtitle = if (party.busy) stringResource(R.string.party_connecting) else null,
                modifier = Modifier.focusRequester(first),
                onClick = {
                    takeFocus = true
                    joining = true
                },
            )
            BasicText(stringResource(R.string.party_start_from_player), style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary))
        } else {
            PartyCode(code)
            if (party.isHost) {
                BasicText(stringResource(R.string.party_code_hint), style = MoriviaText.Small.copy(color = MoriviaColors.TextSecondary))
            }
            party.title?.let { title ->
                BasicText(stringResource(R.string.party_now, title.name), style = MoriviaText.Body.copy(color = Color.White))
                if (!party.isHost) SettingRow(stringResource(R.string.party_watch), onClick = { party.invitation = title })
            }
            SettingRow(
                stringResource(if (party.isHost) R.string.party_end else R.string.party_leave),
                modifier = Modifier.focusRequester(first),
                onClick = {
                    takeFocus = true
                    if (party.isHost) party.endForAll() else party.leave()
                },
            )
        }
        SettingToggle(
            title = stringResource(R.string.party_share_stream),
            subtitle = stringResource(R.string.party_share_stream_sub),
            checked = party.shareStream,
            default = false,
            onChange = party::changeShareStream,
        )
        if (code != null && party.members.isNotEmpty()) {
            Heading(stringResource(R.string.party_members))
            party.members.forEach { member ->
                key(member.id) {
                    SettingRow(title = memberName(member), subtitle = memberLine(member), onClick = {})
                }
            }
        }
    }
    if (joining) JoinDialog { joining = false }
}

/** One press answers: the quick replies in the party chat. */
private val QUICK = listOf("👍", "😂", "😮", "❤️", "⏸️?")

/** The player's party panel. */
@Composable
internal fun PartyPanel(request: PlayRequest, player: Player, onClose: () -> Unit) {
    val party = AppGraph.party
    var joining by remember { mutableStateOf(false) }
    var saying by remember { mutableStateOf(false) }
    val code = party.code

    val sections = if (code == null) {
        listOf(
            PanelSection(
                null,
                listOf(Choice("start", stringResource(R.string.party_start)), Choice("join", stringResource(R.string.party_join))),
            ),
        )
    } else {
        val actions = buildList {
            if (party.connected && party.isHost && party.title?.videoId != request.videoId) {
                add(Choice("move", stringResource(R.string.party_move_here)))
            }
            add(Choice("leave", stringResource(if (party.isHost) R.string.party_end else R.string.party_leave)))
        }
        val people = party.members.map { Choice("m:" + it.id, memberName(it), memberLine(it)) }
        val chat = if (!party.chat || !party.connected) emptyList() else {
            val talk = buildList {
                add(Choice("say", stringResource(R.string.party_say)))
                QUICK.forEach { add(Choice("q:$it", it)) }
                party.messages.takeLast(6).reversed().forEach { add(Choice("t:${it.id}", it.text, if (it.mine) stringResource(R.string.party_you) else it.name)) }
            }
            listOf(PanelSection(stringResource(R.string.party_chat), talk))
        }
        listOf(PanelSection(null, actions)) + chat + PanelSection(stringResource(R.string.party_members), people)
    }
    key(code == null) {
        SidePanel(
            title = stringResource(R.string.party_title),
            sections = sections,
            // Matches no row; the focus goes to the chat, so one stray OK cannot end the party.
            selected = "",
            focusOn = if (code != null && party.chat && party.connected) "say" else null,
            onPick = { picked ->
                when (picked) {
                    "start" -> partyTitle(request)?.let {
                        party.create(myName(), myColor(), it, player.playWhenReady, player.currentPosition, player.playbackParameters.speed)
                    }
                    "join" -> joining = true
                    "say" -> saying = true
                    "move" -> {
                        shareWithParty(request, player)
                        onClose()
                    }
                    "leave" -> {
                        if (party.isHost) party.endForAll() else party.leave()
                        onClose()
                    }
                }
                if (picked.startsWith("q:")) party.say(picked.removePrefix("q:"))
            },
            note = when {
                party.busy -> stringResource(R.string.party_connecting)
                code != null && party.isHost -> stringResource(R.string.party_code_hint)
                else -> null
            },
            top = code?.let { { PartyCode(it) } },
        )
    }
    if (joining) JoinDialog { joining = false }
    if (saying) {
        TextEntryDialog(
            title = stringResource(R.string.party_say),
            hint = "",
            confirmLabel = stringResource(R.string.party_send),
            busy = false,
            error = null,
            words = true,
            onConfirm = { party.say(it); saying = false },
            onDismiss = { saying = false },
        )
    }
}

/** Moves the party to what this TV is playing. */
internal fun shareWithParty(request: PlayRequest, player: Player) {
    val next = partyTitle(request) ?: return
    AppGraph.party.share(next, player.playWhenReady, player.currentPosition, player.playbackParameters.speed)
}

/** Called after the viewer plays, pauses, seeks or changes speed, so the others follow. */
internal fun announceToParty(request: PlayRequest, player: Player) {
    val videoId = request.videoId ?: return
    AppGraph.party.sync(videoId, player.playWhenReady, player.currentPosition, player.playbackParameters.speed, true)
}

/**
 * Keeps the player together with the party: sends where it is when this TV leads, follows when
 * someone else does, and shows the party's messages over the picture.
 * [quiet] is true when nothing else is on screen, so Catch up may take the focus.
 */
@Composable
internal fun BoxScope.PartyPlayback(
    player: Player,
    request: PlayRequest,
    started: Boolean,
    controls: Boolean,
    quiet: Boolean,
    restoreFocus: () -> Unit,
) {
    val party = AppGraph.party
    if (party.code == null) return
    val videoId = request.videoId ?: return
    val together = party.title?.videoId == videoId

    // A new video on the host's TV: ask before moving everyone.
    var asked by remember(videoId) { mutableStateOf(false) }
    var asking by remember(videoId) { mutableStateOf(false) }
    LaunchedEffect(started, party.connected, together) {
        if (together) asking = false
        if (!started || !party.connected || !party.isHost || together || asked) return@LaunchedEffect
        val current = party.title ?: return@LaunchedEffect
        // Going on to the next episode while leading needs no question.
        if (party.driving && current.titleId == request.meta?.id) shareWithParty(request, player) else asking = true
        asked = true
    }

    // The one leading checks now and then that the others still know where it is.
    LaunchedEffect(together, started) {
        while (together && started) {
            delay(SYNC_EVERY_MS)
            if (party.driving) party.sync(videoId, player.playWhenReady, player.currentPosition, player.playbackParameters.speed, false)
        }
    }

    // Leaving the video while leading pauses the others.
    DisposableEffect(videoId) {
        onDispose {
            if (party.driving && party.title?.videoId == videoId && player.playWhenReady) {
                party.sync(videoId, false, player.currentPosition, player.playbackParameters.speed, true)
            }
        }
    }

    // Following: each new press from the one leading is copied at once.
    val latest = party.latest
    LaunchedEffect(latest, started, together) {
        if (!together || !started) return@LaunchedEffect
        val s = latest?.takeIf { it.videoId == videoId } ?: return@LaunchedEffect
        val target = party.expected(videoId) ?: return@LaunchedEffect
        val tolerance = if (s.playing) SEEK_TOLERANCE_MS else PAUSE_TOLERANCE_MS
        if (abs(player.currentPosition - target) > tolerance) player.seekTo(target)
        if (abs(player.playbackParameters.speed - s.rate) > 0.01f) player.setPlaybackSpeed(s.rate)
        player.playWhenReady = s.playing
    }

    var behind by remember(videoId) { mutableLongStateOf(0L) }
    LaunchedEffect(together, started) {
        while (together && started) {
            delay(1000)
            behind = if (party.driving) 0L else party.expected(videoId)?.let { it - player.currentPosition } ?: 0L
        }
        behind = 0L
    }
    val off = abs(behind) > DRIFT_MS
    var wasOff by remember(videoId) { mutableStateOf(false) }
    var backInSync by remember(videoId) { mutableStateOf(false) }
    LaunchedEffect(off) {
        if (off) {
            wasOff = true
            backInSync = false
        } else if (wasOff) {
            wasOff = false
            backInSync = true
            delay(2500)
            backInSync = false
        }
    }

    val message = when {
        !party.connected -> stringResource(R.string.party_reconnecting)
        off && behind > 0 -> stringResource(R.string.party_behind, (behind / 1000).toInt())
        off -> stringResource(R.string.party_ahead, (-behind / 1000).toInt())
        backInSync -> stringResource(R.string.party_in_sync)
        else -> null
    }
    if (message != null && quiet) {
        val catchUp = remember { FocusRequester() }
        Row(
            Modifier
                .align(Alignment.TopCenter)
                .padding(top = if (controls) 124.dp else 36.dp)
                .clip(RoundedCornerShape(50))
                .background(MoriviaColors.Dialog.copy(alpha = 0.94f))
                .padding(start = 24.dp, end = if (off) 8.dp else 24.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BasicText(message, style = MoriviaText.Body.copy(color = Color.White), modifier = Modifier.padding(vertical = 6.dp))
            if (off && party.connected) {
                Spacer(Modifier.width(16.dp))
                CapsuleButton(
                    stringResource(R.string.party_catch_up),
                    onClick = {
                        val target = party.expected(videoId) ?: return@CapsuleButton
                        player.seekTo(target)
                        player.playWhenReady = party.latest?.playing ?: true
                        behind = 0L
                        restoreFocus()
                    },
                    modifier = Modifier.focusRequester(catchUp),
                    primary = true,
                    height = 40.dp,
                )
                LaunchedEffect(controls) { if (!controls) runCatching { catchUp.requestFocus() } }
            }
        }
    }

    // Something someone else said shows over the picture for a few seconds.
    var heard by remember { mutableStateOf<PartyMessage?>(null) }
    val newest = party.messages.lastOrNull()
    var seen by remember { mutableLongStateOf(newest?.id ?: 0L) }
    LaunchedEffect(newest?.id) {
        if (newest == null || newest.id <= seen) return@LaunchedEffect
        seen = newest.id
        if (newest.mine) return@LaunchedEffect
        heard = newest
        delay(6000)
        heard = null
    }
    heard?.let { m ->
        Row(
            Modifier
                .align(Alignment.TopEnd)
                .padding(top = 36.dp, end = 48.dp)
                .widthIn(max = 520.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(MoriviaColors.Dialog.copy(alpha = 0.94f))
                .padding(horizontal = 20.dp, vertical = 12.dp),
        ) {
            BasicText(m.name + "  ", style = MoriviaText.Body.copy(color = LocalMoriviaTheme.current.accent))
            BasicText(m.text, style = MoriviaText.Body.copy(color = Color.White))
        }
    }

    if (asking && !together) {
        val next = partyTitle(request) ?: return
        PartyQuestion(
            title = stringResource(R.string.party_switch_title),
            body = stringResource(R.string.party_switch_body, next.name),
            yes = stringResource(R.string.party_switch),
            onYes = {
                asking = false
                shareWithParty(request, player)
            },
            onNo = { asking = false },
        )
    }
}

/** A short yes or no question about the party. "Not now" has the focus. */
@Composable
private fun PartyQuestion(title: String, body: String, yes: String, onYes: () -> Unit, onNo: () -> Unit) {
    val requester = remember { FocusRequester() }
    MoriviaDialog(onDismiss = onNo, width = 600.dp) {
        LaunchedEffect(Unit) { runCatching { requester.requestFocus() } }
        BasicText(title, style = MoriviaText.Title.copy(color = Color.White))
        Spacer(Modifier.height(10.dp))
        BasicText(body, style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary))
        Spacer(Modifier.height(24.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            CapsuleButton(yes, onClick = onYes, primary = true)
            CapsuleButton(stringResource(R.string.party_not_now), onClick = onNo, modifier = Modifier.focusRequester(requester))
        }
    }
}

/** Watches the party from every screen: invitations and anything that went wrong. */
@Composable
fun PartyHost() {
    val graph = AppGraph
    val party = graph.party
    val choosing = graph.streams.request?.videoId

    LaunchedEffect(party.problem) {
        party.problem?.let {
            graph.showNotice(problemText(it))
            party.problem = null
        }
    }

    val invitation = party.invitation ?: return
    if (invitation.videoId == graph.playing?.videoId || invitation.videoId == choosing) {
        LaunchedEffect(invitation) { party.invitation = null }
        return
    }
    if (graph.screen != Screen.Main) return
    PartyQuestion(
        title = stringResource(R.string.party_invite_title),
        body = stringResource(R.string.party_now, invitation.name),
        yes = stringResource(R.string.party_watch),
        onYes = {
            party.invitation = null
            graph.scope.launch {
                val meta = runCatching { graph.addons.meta(invitation.type, invitation.titleId) }.getOrNull()
                if (meta == null) {
                    graph.showNotice(R.string.notice_no_details)
                } else {
                    graph.playing = null
                    graph.streams.open(meta, meta.videos.firstOrNull { it.id == invitation.videoId })
                }
            }
        },
        onNo = { party.invitation = null },
    )
}
