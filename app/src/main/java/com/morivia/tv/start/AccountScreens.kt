package com.morivia.tv.start

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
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
    val first = remember { FocusRequester() }

    BackHandler { graph.screen = Screen.SignInMenu }

    LaunchedEffect(attempt) {
        var current: TvLogin? = if (attempt == 0) ahead else null
        if (current == null) {
            login = null
            if (!account.server.configured) {
                phase = QrPhase.NotConfigured
                return@LaunchedEffect
            }
            phase = QrPhase.Loading
        }
        // One lost answer must not show an error: the code is asked for again, a new one each time.
        for (round in 1..CODE_TRIES) {
            if (current != null) break
            current = runCatching { account.startTvLogin() }.onFailure { e ->
                if (e is kotlinx.coroutines.CancellationException) throw e
                android.util.Log.w("MoriviaAccount", "No code from the account server, try $round", e)
            }.getOrNull()
            if (current != null) break
            if (round < CODE_TRIES) delay(900)
        }
        if (current == null) {
            phase = QrPhase.Failed
            return@LaunchedEffect
        }
        login = current
        phase = QrPhase.Waiting
        var failures = 0
        while (true) {
            delay(current.pollSeconds * 1000L)
            if (System.currentTimeMillis() >= current.expiresAtMs) {
                phase = QrPhase.Expired
                return@LaunchedEffect
            }
            val status = runCatching { account.pollTvLogin(current) }
            if (status.isFailure) {
                status.exceptionOrNull()?.let { e ->
                    if (e is kotlinx.coroutines.CancellationException) throw e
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
            val approval = status.getOrNull() ?: continue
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
            if (finished.isSuccess) graph.accountSignedIn() else phase = QrPhase.Failed
            return@LaunchedEffect
        }
    }

    LaunchedEffect(login) {
        while (login != null) {
            now = System.currentTimeMillis()
            delay(500)
        }
    }

    LaunchedEffect(phase) { runCatching { first.requestFocus() } }

    val remainingMs = ((login?.expiresAtMs ?: 0L) - now).coerceAtLeast(0L)
    val expired = phase == QrPhase.Expired || (phase == QrPhase.Waiting && login != null && remainingMs == 0L)

    SignInBackdrop {
        Row(
            horizontalArrangement = Arrangement.spacedBy(40.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // The code fades in when it is ready and, once approved on the phone, over to a spinner.
            val code = login?.takeIf { !expired && phase == QrPhase.Waiting }?.let { if (signUp) it.signUpUrl else it.webUrl }
            val inBox = code ?: if (phase == QrPhase.Loading || phase == QrPhase.Approved) BUSY else ""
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
                BasicText(stringResource(if (signUp) R.string.account_signup_qr_title else R.string.account_qr_title), style = MoriviaText.Display.copy(color = Color.White))
                Spacer(Modifier.height(12.dp))
                // The page without its code, for typing on a phone or computer.
                val page = login?.webUrl?.substringAfter("://")?.substringBefore('?')?.substringBefore('#')?.trimEnd('/') ?: "morivia.app"
                BasicText(
                    stringResource(if (signUp) R.string.account_signup_qr_steps else R.string.account_qr_steps, page),
                    style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary),
                )
                Spacer(Modifier.height(22.dp))
                BasicText(
                    if (expired) "— — —" else login?.code ?: " ",
                    // The server's codes can be long; those are set smaller so they stay on one or two lines.
                    style = MoriviaText.Display.copy(
                        color = Color.White,
                        fontSize = when {
                            (login?.code?.length ?: 0) > 24 -> 17.sp
                            (login?.code?.length ?: 0) > 10 -> 20.sp
                            else -> 40.sp
                        },
                        letterSpacing = if ((login?.code?.length ?: 0) > 10) 1.sp else 6.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                )
                Spacer(Modifier.height(10.dp))
                Crossfade(if (expired) QrPhase.Expired else phase, animationSpec = tween(SOFT_MS, easing = FastOutSlowInEasing), label = "qr line") { at ->
                    val line = when (at) {
                        QrPhase.NotConfigured -> stringResource(R.string.account_not_configured)
                        QrPhase.Failed -> stringResource(R.string.account_failed)
                        QrPhase.Expired -> stringResource(R.string.account_qr_expired)
                        QrPhase.Approved -> stringResource(R.string.account_qr_approved)
                        QrPhase.Waiting -> stringResource(R.string.account_qr_valid, clock(remainingMs))
                        else -> " "
                    }
                    val problem = at == QrPhase.NotConfigured || at == QrPhase.Failed
                    BasicText(line, style = MoriviaText.Body.copy(color = if (problem) ErrorColor else MoriviaColors.TextSecondary))
                }
                Spacer(Modifier.height(20.dp))
                val again = expired || phase == QrPhase.Failed
                Column(Modifier.width(320.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (again) {
                        CapsuleButton(
                            stringResource(R.string.account_qr_new),
                            onClick = { attempt++ },
                            height = 44.dp,
                            modifier = Modifier.fillMaxWidth().focusRequester(first),
                        )
                    }
                    CapsuleButton(
                        stringResource(R.string.account_use_email),
                        onClick = { graph.screen = Screen.SignInEmail(signUp) },
                        height = 44.dp,
                        modifier = Modifier.fillMaxWidth().then(if (again) Modifier else Modifier.focusRequester(first)),
                    )
                }
            }
        }
    }
}

private const val BUSY = "busy"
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

    BackHandler(enabled = !busy) { graph.screen = codePage }
    LaunchedEffect(Unit) { runCatching { emailField.requestFocus() } }

    fun submit() {
        if (busy) return
        val address = email.trim()
        when {
            !account.server.configured -> error = R.string.account_not_configured
            !address.contains('@') || address.length < 5 -> error = R.string.account_bad_email
            password.length < 6 -> error = R.string.account_password_short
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
                        error = when {
                            e is AccountException && e.code == 400 && !signUp -> R.string.account_wrong
                            e is AccountException && e.code in 400..499 && signUp -> R.string.account_signup_refused
                            else -> R.string.account_failed
                        }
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
                onDone = { submit() },
            )
            Spacer(Modifier.height(10.dp))
            BasicText(error?.let { stringResource(it) } ?: " ", style = MoriviaText.Small.copy(color = ErrorColor))
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                CapsuleButton(
                    stringResource(if (signUp) R.string.account_create else R.string.account_sign_in),
                    onClick = { submit() },
                    modifier = Modifier.focusRequester(confirm),
                )
                CapsuleButton(stringResource(R.string.player_back), onClick = {
                    if (!busy) graph.screen = codePage
                })
                if (busy) MoriviaSpinner(size = 26.dp)
            }
            }
            }
        }
    }
}
