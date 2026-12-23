package com.morivia.tv.start

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.morivia.tv.AppGraph
import com.morivia.tv.R
import com.morivia.tv.Screen
import com.morivia.tv.data.AccountException
import com.morivia.tv.data.TvLogin
import com.morivia.tv.design.CapsuleButton
import com.morivia.tv.design.MoriviaColors
import com.morivia.tv.design.MoriviaField
import com.morivia.tv.design.MoriviaSpinner
import com.morivia.tv.design.MoriviaText
import com.morivia.tv.design.QrCode
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val ErrorColor = Color(0xFFFF8A8A)

/** Every sign-in page is a dialog over the dimmed poster wall; the dialog grows softly into place. */
@Composable
private fun AnimatedVisibilityScope.SignInBackdrop(content: @Composable BoxScope.() -> Unit) {
    // The dim over the wall is [SignInPages]'s, shared by every dialog, so it stays put while one dialog gives way to another.
    Box(Modifier.fillMaxSize().then(pageFade())) {
        Box(
            Modifier
                .align(Alignment.Center)
                .animateEnterExit(
                    enter = scaleIn(tween(PAGE_IN_MS, delayMillis = PAGE_IN_DELAY_MS, easing = FastOutSlowInEasing), initialScale = 0.94f) +
                        slideInVertically(tween(PAGE_IN_MS, delayMillis = PAGE_IN_DELAY_MS, easing = FastOutSlowInEasing)) { it / 14 },
                    exit = scaleOut(tween(PAGE_OUT_MS, easing = FastOutSlowInEasing), targetScale = 0.97f),
                )
                .clip(RoundedCornerShape(24.dp))
                .background(MoriviaColors.Dialog.copy(alpha = 0.97f))
                .padding(36.dp),
        ) {
            content()
        }
    }
}

private enum class QrPhase { Loading, Waiting, Approved, Expired, Failed, NotConfigured }

/**
 * Sign In: a QR code and a short code the viewer approves on morivia.app, with a five-minute countdown.
 * Sign Up is the same page; its QR code opens the site's page for a new account, with the code along.
 */
@Composable
internal fun AnimatedVisibilityScope.SignInQrScreen(signUp: Boolean) {
    val graph = AppGraph
    val account = graph.account
    var attempt by remember { mutableIntStateOf(0) }
    // A code made while the menu was up is shown at once, its five minutes counting from now.
    val ahead = remember { graph.takeTvLogin() }
    var login by remember { mutableStateOf(ahead) }
    var phase by remember { mutableStateOf(if (ahead != null) QrPhase.Waiting else QrPhase.Loading) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    // What the last failure was (386): the page says it in its own words instead of one general error.
    var problem by remember { mutableStateOf<com.morivia.tv.data.SignInError?>(null) }
    // Focus starts on New code (the owner's choice); Email and password is one step down.
    val newCode = remember { FocusRequester() }
    val email = remember { FocusRequester() }
    var focusedOnce by remember { mutableStateOf(false) }
    // Back from Email and password lands on Email and password, not on New code (387).
    val fromEmail = remember { backFromEmail.also { backFromEmail = false } }
    // A code that runs out is swapped for a new one by itself, and focus stays where the viewer left it.
    val renewal = remember { com.morivia.tv.data.CodeRenewal() }
    var keepFocus by remember { mutableStateOf(false) }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    // The code on screen: when the page stops showing it (a new code, Back, Email and password, the page closing) it
    // goes from the server, unless it was just approved.
    val shown = remember { arrayOf<TvLogin?>(null) }
    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose {
            val left = shown[0]
            shown[0] = null
            if (left != null && com.morivia.tv.data.TvCodeAhead.dropOnLeave(phase == QrPhase.Approved)) graph.dropTvLogin(left)
        }
    }

    BackHandler { if (graph.signInFromApp) graph.backFromSignIn() else graph.screen = Screen.SignInMenu }

    LaunchedEffect(attempt) {
        // A new code (pressed, or the one before ran out) is the one kept ready when there is one, so the change is at
        // once (387); the next is then made ahead for the time after, one request per code as before.
        var current: TvLogin? = if (attempt == 0) ahead else graph.takeTvLogin()
        // A code on screen stays there until the next one has come, and then the two cross softly: the QR, the
        // code and its time change once, with no empty box or spinner in between.
        val swapping = current == null && login != null && phase == QrPhase.Waiting
        if (current == null && !swapping) {
            login = null
            if (!account.server.configured) {
                phase = QrPhase.NotConfigured
                return@LaunchedEffect
            }
            phase = QrPhase.Loading
        }
        problem = null
        // One lost answer must not show an error: the code is asked for again, a new one each time. Asked to slow
        // down, the page asks no more (386).
        for (round in 1..CODE_TRIES) {
            if (current != null) break
            current = runCatching { account.startTvLogin() }.onFailure { e ->
                if (e is kotlinx.coroutines.CancellationException) throw e
                problem = codePageError(e)
                android.util.Log.w("MoriviaAccount", "No code from the account server, try $round", e)
            }.getOrNull()
            if (current != null || problem == com.morivia.tv.data.SignInError.TOO_MANY) break
            if (round < CODE_TRIES) delay(900)
        }
        if (current == null) {
            renewal.onFetchFailed()
            phase = QrPhase.Failed
            return@LaunchedEffect
        }
        // On screen a code always counts down from a full five minutes (the server gives it ten).
        if (attempt != 0 || current !== ahead) {
            current = current.copy(expiresAtMs = com.morivia.tv.data.TvCodeAhead.shownUntil(current.expiresAtMs, System.currentTimeMillis()))
        }
        shown[0]?.takeIf { it.code != current.code }?.let(graph::dropTvLogin)
        shown[0] = current
        login = current
        phase = QrPhase.Waiting
        var failures = 0
        while (true) {
            // Asked no more often than the server allows, and never more often than every two seconds.
            delay(current.pollMs.coerceAtLeast(com.morivia.tv.data.TvCode.POLL_FLOOR_MS))
            if (System.currentTimeMillis() >= current.expiresAtMs) {
                // On screen, the next code comes by itself with the same soft change as "New code"; this one's
                // questions to the server end here, before the next code is made.
                if (renewal.onExpired(lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED))) {
                    keepFocus = true
                    attempt++
                } else {
                    // The last code of the row: it goes from the server and the page says so.
                    shown[0]?.let(graph::dropTvLogin)
                    shown[0] = null
                    phase = QrPhase.Expired
                }
                return@LaunchedEffect
            }
            val status = runCatching { account.pollTvLogin(current) }
            if (status.isFailure) {
                status.exceptionOrNull()?.let { e ->
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    // Asked to slow down: the next question waits for the time the server named (AccountCooldown).
                    problem = codePageError(e)
                    android.util.Log.w("MoriviaAccount", "No answer about the code", e)
                }
                // One dropped answer must not end the sign-in; several in a row do.
                if (++failures >= POLL_FAILURES) {
                    phase = QrPhase.Failed
                    return@LaunchedEffect
                }
                continue
            }
            failures = 0
            problem = null
            val approval = when (val said = status.getOrNull()) {
                is com.morivia.tv.data.TvCode.Status.Approved -> said.ticket
                // The server says the code is over: the next one comes by itself as at 00:00, while renewals are left.
                com.morivia.tv.data.TvCode.Status.Expired -> {
                    if (renewal.onExpired(lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED))) {
                        keepFocus = true
                        attempt++
                    } else {
                        shown[0]?.let(graph::dropTvLogin)
                        shown[0] = null
                        phase = QrPhase.Expired
                    }
                    return@LaunchedEffect
                }
                else -> continue
            }
            phase = QrPhase.Approved
            // The approval is handed out once, so a lost answer here is asked for again, not given up on.
            var finished = runCatching { account.finishTvLogin(approval) }
            for (round in 2..CODE_TRIES) {
                val e = finished.exceptionOrNull() ?: break
                if (e is kotlinx.coroutines.CancellationException) throw e
                android.util.Log.w("MoriviaAccount", "The approved code gave no session, try ${round - 1}", e)
                // The server said no: asking again changes nothing.
                if (e is AccountException) break
                delay(900)
                finished = runCatching { account.finishTvLogin(approval) }
            }
            if (finished.isSuccess) graph.accountSignedIn() else {
                problem = finished.exceptionOrNull()?.let { codePageError(it) }
                phase = QrPhase.Failed
            }
            return@LaunchedEffect
        }
    }

    LaunchedEffect(login) {
        while (login != null) {
            now = System.currentTimeMillis()
            delay(500)
        }
    }

    LaunchedEffect(phase) {
        if (keepFocus) return@LaunchedEffect
        // On opening, and when the code could not be made or ran out, focus goes to New code; otherwise it stays
        // where the viewer has it. Without a server there is no code to ask for, so Email and password.
        if (phase == QrPhase.NotConfigured) runCatching { email.requestFocus() }
        else if (!focusedOnce && fromEmail) runCatching { email.requestFocus() }
        else if (!focusedOnce || phase == QrPhase.Failed || phase == QrPhase.Expired) runCatching { newCode.requestFocus() }
        focusedOnce = true
    }

    val remainingMs = ((login?.expiresAtMs ?: 0L) - now).coerceAtLeast(0L)
    // The time each code last showed, so the line of a code going away keeps its own time while the new one fades in
    // at its full five minutes (387): the countdown starts again in one soft change, not with a jump.
    val shownTimes = remember { HashMap<String, Long>() }
    login?.code?.let { shownTimes[it] = remainingMs }
    // At 00:00 the page waits a moment for the next code instead of saying it ran out, while one comes by itself.
    val expired = phase == QrPhase.Expired ||
        (phase == QrPhase.Waiting && login != null && remainingMs == 0L && renewal.count >= com.morivia.tv.data.CodeRenewal.MAX)

    SignInBackdrop {
        Row(
            horizontalArrangement = Arrangement.spacedBy(40.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // The code fades in when it is ready. Approved on the phone, nothing on the page changes (the owner, 390): the
            // code, its time and the buttons stand as they are until the page goes softly on to Who's watching.
            val quiet = phase == QrPhase.Waiting || phase == QrPhase.Approved
            val code = login?.takeIf { !expired && quiet }?.let { if (signUp) it.signUpUrl else it.webUrl }
            val inBox = code ?: if (phase == QrPhase.Loading) BUSY else ""
            val paper by animateColorAsState(
                if (code != null) Color.White else MoriviaColors.GlassRest, tween(SOFT_MS, easing = FastOutSlowInEasing), label = "qr paper",
            )
            Box(Modifier.size(264.dp).clip(RoundedCornerShape(18.dp)).background(paper).padding(18.dp)) {
                Crossfade(inBox, Modifier.fillMaxSize(), tween(SOFT_MS, easing = FastOutSlowInEasing), label = "qr") { shown ->
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        when (shown) {
                            "" -> Unit
                            BUSY -> MoriviaSpinner()
                            else -> QrCode(shown, Modifier.fillMaxSize())
                        }
                    }
                }
            }
            Column(Modifier.width(400.dp)) {
                // As in 383 (the owner, 390): the title alone, no slogan and no status line.
                BasicText(stringResource(if (signUp) R.string.account_signup_qr_title else R.string.account_qr_title), style = MoriviaText.Display.copy(color = Color.White))
                Spacer(Modifier.height(12.dp))
                // The page without its code, for typing on a phone or computer.
                val page = login?.webUrl?.substringAfter("://")?.substringBefore('?')?.substringBefore('#')?.trimEnd('/') ?: "morivia.app"
                BasicText(
                    stringResource(if (signUp) R.string.account_signup_qr_steps else R.string.account_qr_steps, page),
                    style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary),
                )
                Spacer(Modifier.height(22.dp))
                Crossfade(if (expired) "— — —" else login?.code ?: " ", animationSpec = tween(SOFT_MS, easing = FastOutSlowInEasing), label = "code") { shownCode ->
                BasicText(
                    shownCode,
                    // The server's codes can be long; those are set smaller so they stay on one or two lines.
                    style = MoriviaText.Display.copy(
                        color = Color.White,
                        fontSize = when {
                            shownCode.length > 24 -> 17.sp
                            shownCode.length > 10 -> 20.sp
                            else -> 40.sp
                        },
                        letterSpacing = if (shownCode.length > 10) 1.sp else 6.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                )
                }
                Spacer(Modifier.height(10.dp))
                // The validity time while the code is valid, what went wrong, or that it was approved (as in 383).
                val lineAt = if (expired) QrPhase.Expired else if (phase == QrPhase.Approved) QrPhase.Waiting else phase
                // One line of room; a longer message (some languages) runs on into the gap below it, so nothing under
                // it moves (386).
                OneLineRoom(MoriviaText.Body) {
                val lineKey: Any = when (lineAt) {
                    QrPhase.Failed -> problem ?: lineAt
                    QrPhase.Waiting -> CodeLine(login?.code)
                    else -> lineAt
                }
                Crossfade(lineKey, animationSpec = tween(SOFT_MS, easing = FastOutSlowInEasing), label = "qr line") { at ->
                    val line = when (at) {
                        is CodeLine -> stringResource(R.string.account_qr_valid, clock(if (at.code == login?.code) remainingMs else shownTimes[at.code] ?: 0L))
                        QrPhase.NotConfigured -> stringResource(R.string.account_not_configured)
                        is com.morivia.tv.data.SignInError -> stringResource(errorText(at))
                        QrPhase.Failed -> stringResource(R.string.account_failed)
                        QrPhase.Expired -> stringResource(R.string.account_qr_expired)
                        QrPhase.Waiting -> stringResource(R.string.account_qr_valid, clock(remainingMs))
                        else -> " "
                    }
                    val wrong = at == QrPhase.NotConfigured || at == QrPhase.Failed || at is com.morivia.tv.data.SignInError
                    BasicText(
                        line,
                        style = MoriviaText.Body.copy(color = if (wrong) ErrorColor else MoriviaColors.TextSecondary),
                        maxLines = 2,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    )
                }
                }
                Spacer(Modifier.height(20.dp))
                // A new code can be asked for at any time, also while this one still counts down.
                val again = expired || phase == QrPhase.Failed
                val renew = again || quiet || phase == QrPhase.Loading
                // The button keeps its place while there is no code to replace and fades in and out there, so the
                // card and the button under it never jump.
                val renewShown by androidx.compose.animation.core.animateFloatAsState(
                    if (renew) 1f else 0f, tween(SOFT_MS, easing = FastOutSlowInEasing), label = "new code",
                )
                Column(Modifier.width(320.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    CapsuleButton(
                        stringResource(R.string.account_qr_new),
                        onClick = {
                            // Approved, the sign-in goes on: the button stays as it was but asks for nothing.
                            if (!renew || phase == QrPhase.Approved) return@CapsuleButton
                            renewal.onManual()
                            keepFocus = false
                            attempt++
                        },
                        height = 44.dp,
                        modifier = Modifier.fillMaxWidth()
                            .graphicsLayer { alpha = renewShown }
                            .focusProperties { canFocus = renew }
                            .focusRequester(newCode),
                    )
                    CapsuleButton(
                        stringResource(R.string.account_use_email),
                        onClick = { graph.screen = Screen.SignInEmail(signUp) },
                        height = 44.dp,
                        modifier = Modifier.fillMaxWidth().focusRequester(email),
                    )
                }
            }
        }
    }
}

private const val BUSY = "busy"
/** The time line of one code (387): a new code gives it a new key, so the line crosses softly to the new time. */
private data class CodeLine(val code: String?)
/** Set when Email and password goes back to its code page, which then puts focus on Email and password (387). */
private var backFromEmail = false
/**
 * Takes the room of one line of [style] whatever [content] needs: a second line of it is drawn on below, over room that
 * is empty then, so nothing after it moves (386).
 */
@Composable
private fun OneLineRoom(style: androidx.compose.ui.text.TextStyle, content: @Composable () -> Unit) {
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    val height = with(androidx.compose.ui.platform.LocalDensity.current) { measurer.measure(" ", style).size.height.toDp() }
    Box(Modifier.fillMaxWidth().height(height)) {
        Box(Modifier.fillMaxWidth().wrapContentHeight(Alignment.Top, unbounded = true)) { content() }
    }
}

/**
 * What went wrong on a code page (388): no email or password is typed there, so a refusal never says they were wrong;
 * it says the sign-in did not work instead.
 */
internal fun codePageError(e: Throwable): com.morivia.tv.data.SignInError =
    com.morivia.tv.data.SignInError.of(e, signUp = false).let { if (it == com.morivia.tv.data.SignInError.WRONG) com.morivia.tv.data.SignInError.FAILED else it }

/** The words a sign-in page shows for what went wrong (386). */
internal fun errorText(error: com.morivia.tv.data.SignInError): Int = when (error) {
    com.morivia.tv.data.SignInError.NO_NETWORK -> R.string.account_no_network
    com.morivia.tv.data.SignInError.TIMED_OUT -> R.string.account_timed_out
    com.morivia.tv.data.SignInError.TOO_MANY -> R.string.account_too_many
    com.morivia.tv.data.SignInError.NOT_CONFIRMED -> R.string.account_not_confirmed
    com.morivia.tv.data.SignInError.EXISTS -> R.string.account_exists
    com.morivia.tv.data.SignInError.WEAK_PASSWORD -> R.string.account_weak_password
    com.morivia.tv.data.SignInError.SIGNUP_CLOSED -> R.string.account_signup_closed
    com.morivia.tv.data.SignInError.WRONG -> R.string.account_wrong
    com.morivia.tv.data.SignInError.SIGNUP_REFUSED -> R.string.account_signup_refused
    com.morivia.tv.data.SignInError.FAILED -> R.string.account_failed
}

private const val SIGN_UP_PASSWORD = 8
private const val CODE_TRIES = 3
/** Unanswered questions about the code in a row before the page says the server cannot be reached. */
private const val POLL_FAILURES = 20
private const val SOFT_MS = 340

private fun clock(ms: Long): String {
    val seconds = (ms + 999) / 1000
    return "%02d:%02d".format(seconds / 60, seconds % 60)
}

/** Sign in, or create an account, with email and password. */
@Composable
internal fun AnimatedVisibilityScope.EmailSignInScreen(signUp: Boolean) {
    val graph = AppGraph
    val account = graph.account
    val scope = rememberCoroutineScope()
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<Int?>(null) }
    var done by remember { mutableStateOf(false) }
    val emailField = remember { FocusRequester() }
    val passwordField = remember { FocusRequester() }
    val confirm = remember { FocusRequester() }
    val after = remember { FocusRequester() }
    val codePage = if (signUp) Screen.SignUpQr else Screen.SignInQr

    BackHandler(enabled = !busy) {
        backFromEmail = true
        graph.screen = codePage
    }
    LaunchedEffect(Unit) { runCatching { emailField.requestFocus() } }

    fun submit() {
        if (busy) return
        val address = email.trim()
        when {
            !account.server.configured -> error = R.string.account_not_configured
            !address.contains('@') || address.length < 5 -> error = R.string.account_bad_email
            // As on morivia.app: a new account's password has at least eight characters; signing in asks only for one.
            signUp && password.length < SIGN_UP_PASSWORD -> error = R.string.account_password_short
            password.isEmpty() -> return
            else -> {
                busy = true
                error = null
                scope.launch {
                    val result = runCatching {
                        if (signUp) account.signUp(address, password) else account.signIn(address, password).let { true }
                    }
                    busy = false
                    result.onSuccess { signedIn ->
                        if (signedIn) graph.accountSignedIn() else done = true
                    }.onFailure { e ->
                        error = errorText(com.morivia.tv.data.SignInError.of(e, signUp))
                    }
                }
            }
        }
    }

    SignInBackdrop {
        Column(Modifier.width(440.dp)) {
            BasicText(
                stringResource(if (signUp) R.string.account_signup_title else R.string.account_email_title),
                style = MoriviaText.Display.copy(color = Color.White),
            )
            Spacer(Modifier.height(24.dp))
            // Created: the form fades over to what happens next.
            AnimatedContent(
                done,
                transitionSpec = {
                    fadeIn(tween(SOFT_MS, delayMillis = 120, easing = FastOutSlowInEasing)) togetherWith
                        fadeOut(tween(200, easing = FastOutSlowInEasing))
                },
                label = "account made",
            ) { made ->
            Column {
            if (made) {
                BasicText(stringResource(R.string.account_check_email), style = MoriviaText.Body.copy(color = Color.White))
                Spacer(Modifier.height(24.dp))
                CapsuleButton(
                    stringResource(R.string.account_sign_in),
                    onClick = { graph.screen = Screen.SignInEmail(signUp = false) },
                    modifier = Modifier.focusRequester(after),
                )
                LaunchedEffect(Unit) { runCatching { after.requestFocus() } }
                return@Column
            }
            MoriviaField(
                email, { email = it }, stringResource(R.string.account_email),
                modifier = Modifier.focusRequester(emailField),
                keyboardType = KeyboardType.Email,
                enabled = !busy,
                down = passwordField,
            )
            Spacer(Modifier.height(12.dp))
            MoriviaField(
                password, { password = it }, stringResource(R.string.account_password),
                modifier = Modifier.focusRequester(passwordField),
                password = true,
                enabled = !busy,
                up = emailField,
                down = confirm,
                // The keyboard's Enter signs in, or creates the account, as the button does.
                doneKey = true,
                onDone = { submit() },
            )
            Spacer(Modifier.height(10.dp))
            // A message fades in and out in its own line, which is always there.
            // A longer message (some languages) runs on into the room under its line, so the buttons never move (386).
            OneLineRoom(MoriviaText.Small) {
                Crossfade(error, animationSpec = tween(SOFT_MS, easing = FastOutSlowInEasing), label = "form error") { shown ->
                    BasicText(
                        shown?.let { stringResource(it) } ?: " ",
                        style = MoriviaText.Small.copy(color = ErrorColor),
                        maxLines = 2,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                CapsuleButton(
                    stringResource(if (signUp) R.string.account_create else R.string.account_sign_in),
                    onClick = { submit() },
                    modifier = Modifier.focusRequester(confirm),
                )
                CapsuleButton(stringResource(R.string.player_back), onClick = {
                    if (!busy) {
                        backFromEmail = true
                        graph.screen = codePage
                    }
                })
                androidx.compose.animation.AnimatedVisibility(
                    busy,
                    enter = fadeIn(tween(SOFT_MS, easing = FastOutSlowInEasing)),
                    exit = androidx.compose.animation.fadeOut(tween(SOFT_MS, easing = FastOutSlowInEasing)),
                ) { MoriviaSpinner(size = 26.dp) }
            }
            }
            }
        }
    }
}

/**
 * After signing in or up, on the TV or with a code (383): the account is connected on this TV and what
 * comes along from it is named. Continue (or Back) opens Who's watching with the account's profiles, or Add profile.
 */
@Composable
internal fun AnimatedVisibilityScope.ConnectedScreen(signUp: Boolean) {
    val graph = AppGraph
    val go = remember { FocusRequester() }
    BackHandler { graph.continueAfterConnected() }
    var focused by remember { mutableStateOf(false) }
    // The page may come in while the page before still holds focus: Continue asks again until it has it.
    LaunchedEffect(Unit) {
        repeat(20) {
            if (focused) return@LaunchedEffect
            runCatching { go.requestFocus() }
            kotlinx.coroutines.delay(50)
        }
    }
    SignInBackdrop {
        Column(Modifier.width(440.dp)) {
            BasicText(
                stringResource(if (signUp) R.string.account_connected_new else R.string.account_connected_title),
                style = MoriviaText.Display.copy(color = Color.White),
            )
            Spacer(Modifier.height(12.dp))
            BasicText(stringResource(R.string.account_connected_body), style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary))
            Spacer(Modifier.height(22.dp))
            // What came along: room for the four numbers from the first frame, each fading in when known; Continue
            // works before they arrive.
            val counts = graph.connectedCounts
            androidx.compose.foundation.layout.Row(Modifier.fillMaxWidth()) {
                listOf(
                    R.string.addons_title to counts?.addons,
                    R.string.plugins_title to counts?.plugins,
                    R.string.tab_library to counts?.library,
                    R.string.account_connected_in_progress to counts?.progress,
                ).forEach { (label, number) ->
                    Column(Modifier.weight(1f)) {
                        androidx.compose.animation.Crossfade(number, animationSpec = com.morivia.tv.design.railMotion(), label = "connectedCount") { shown ->
                            BasicText(
                                shown?.toString() ?: "–",
                                style = MoriviaText.Title.copy(color = if (shown == null) MoriviaColors.TextTertiary else Color.White),
                            )
                        }
                        Spacer(Modifier.height(2.dp))
                        BasicText(stringResource(label), style = MoriviaText.Small.copy(color = MoriviaColors.TextSecondary), maxLines = 1)
                    }
                }
            }
            Spacer(Modifier.height(28.dp))
            CapsuleButton(
                stringResource(R.string.account_continue),
                onClick = { graph.continueAfterConnected() },
                height = 44.dp,
                modifier = Modifier.width(320.dp).focusRequester(go)
                    .onFocusChanged { focused = it.isFocused },
            )
        }
    }
}
