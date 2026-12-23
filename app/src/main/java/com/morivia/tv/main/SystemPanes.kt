package com.morivia.tv.main

import androidx.compose.runtime.mutableLongStateOf
import com.morivia.tv.design.Reveal
import com.morivia.tv.data.UpdateState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.Image
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import coil3.SingletonImageLoader
import com.morivia.tv.data.AppPrefs
import com.morivia.tv.design.SettingToggle
import com.morivia.tv.AppGraph
import com.morivia.tv.R
import com.morivia.tv.data.Diagnostics
import com.morivia.tv.design.Choice
import com.morivia.tv.design.ChoiceDialog
import com.morivia.tv.design.MoriviaColors
import com.morivia.tv.design.MoriviaText
import com.morivia.tv.design.SettingRow
import kotlinx.coroutines.launch

/**
 * The device's fixed facts that are slow to read (its decoders above all), read once away from the main thread
 * by [warmAdvanced] so Advanced's first build does not stop the screen to ask for them.
 */
private class DeviceFacts(val hdr: List<String>, val decoders: List<Pair<String, Boolean>>, val crash: String?)

@Volatile private var deviceFacts: DeviceFacts? = null

private fun readDeviceFacts(context: android.content.Context): DeviceFacts =
    deviceFacts ?: DeviceFacts(Diagnostics.hdr(context), Diagnostics.decoders(), Diagnostics.lastCrash(context)).also { deviceFacts = it }

/**
 * Opens the picture cache, reads the problem reports and the device's fixed facts once, away from the main thread,
 * so Advanced's first build later reads them at once instead of opening files while the page draws.
 */
internal suspend fun warmAdvanced(context: android.content.Context) {
    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        runCatching { SingletonImageLoader.get(context).diskCache?.size }
        runCatching { Diagnostics.reports(context) }
        runCatching { readDeviceFacts(context) }
    }
}

/** Settings → Advanced: network test, stored data and facts about this device. */
@Composable
internal fun AdvancedPane() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val loader = remember(context) { SingletonImageLoader.get(context) }
    var testing by remember { mutableStateOf(false) }
    var speed by remember { mutableStateOf<String?>(null) }
    var sourceSpeed by remember { mutableStateOf<String?>(null) }
    var testingSource by remember { mutableStateOf(false) }
    var checking by remember { mutableStateOf(false) }
    var reach by remember { mutableStateOf<List<Diagnostics.Reach>?>(null) }
    val delayFormat = stringResource(R.string.advanced_latency)
    var cacheSize by remember { mutableLongStateOf(loader.diskCache?.size ?: 0L) }
    var askClear by remember { mutableStateOf(false) }
    var reports by remember { mutableStateOf(Diagnostics.reports(context)) }
    var openReport by remember { mutableStateOf<Diagnostics.ProblemReport?>(null) }
    var askDeleteReports by remember { mutableStateOf(false) }
    // After the reports are deleted, focus moves to the row that says there are none, not to the menu.
    val noReports = remember { androidx.compose.ui.focus.FocusRequester() }
    var focusNoReports by remember { mutableStateOf(false) }
    val failed = stringResource(R.string.advanced_speed_failed)
    val hardware = stringResource(R.string.advanced_hardware)
    val software = stringResource(R.string.advanced_software)

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        PaneTitle(stringResource(R.string.settings_advanced))
        Heading(stringResource(R.string.advanced_network))
        SettingRow(
            title = stringResource(R.string.advanced_speed),
            subtitle = when {
                testing -> stringResource(R.string.advanced_speed_testing)
                else -> speed ?: stringResource(R.string.advanced_speed_sub)
            },
            onClick = {
                if (!testing) {
                    testing = true
                    scope.launch {
                        speed = runCatching {
                            val wait = Diagnostics.latency()
                            String.format(java.util.Locale.getDefault(), "%.1f Mbit/s · ", Diagnostics.speed()) + String.format(delayFormat, wait.toInt())
                        }.getOrDefault(failed)
                        testing = false
                    }
                }
            },
        )
        val accountName = stringResource(R.string.advanced_check_account)
        SettingRow(
            title = stringResource(R.string.advanced_check),
            subtitle = if (checking) stringResource(R.string.advanced_speed_testing) else stringResource(R.string.advanced_check_sub),
            onClick = {
                if (!checking) {
                    checking = true
                    scope.launch {
                        val places = buildList {
                            if (com.morivia.tv.BuildConfig.ACCOUNT_URL.isNotBlank()) add(accountName to com.morivia.tv.BuildConfig.ACCOUNT_URL.trimEnd('/') + "/auth/v1/health")
                            add("TMDB" to "https://api.themoviedb.org/3/configuration")
                            AppGraph.addons.addons.forEach { add(it.name to it.manifestUrl) }
                        }
                        reach = Diagnostics.reach(places)
                        checking = false
                    }
                }
            },
        )
        reach?.let { results ->
            val ok = stringResource(R.string.advanced_latency)
            val down = stringResource(R.string.advanced_check_down)
            // A list to read: any choice closes it.
            ChoiceDialog(
                title = stringResource(R.string.advanced_check),
                choices = results.mapIndexed { i, r -> Choice(i.toString(), r.name, r.ms?.let { String.format(ok, it.toInt()) } ?: down) },
                selected = "0",
                onPick = { reach = null },
                onDismiss = { reach = null },
                mark = false,
            )
        }
        val last = AppGraph.lastStream
        if (last != null) {
            SettingRow(
                title = stringResource(R.string.advanced_source_speed),
                subtitle = when {
                    testingSource -> stringResource(R.string.advanced_speed_testing)
                    else -> sourceSpeed ?: stringResource(R.string.advanced_source_speed_sub)
                },
                onClick = {
                    if (!testingSource) {
                        testingSource = true
                        scope.launch {
                            sourceSpeed = runCatching { String.format(java.util.Locale.getDefault(), "%.1f Mbit/s", Diagnostics.speed(last.first, last.second)) }
                                .getOrDefault(failed)
                            testingSource = false
                        }
                    }
                },
            )
        }
        Heading(stringResource(R.string.report_heading))
        if (reports.isEmpty()) {
            SettingRow(title = stringResource(R.string.report_none), modifier = Modifier.focusRequester(noReports), subtitle = stringResource(R.string.report_none_sub), onClick = {})
            if (focusNoReports) LaunchedEffect(Unit) {
                runCatching { noReports.requestFocus() }
                focusNoReports = false
            }
        } else {
            val format = remember { java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT) }
            reports.forEach { r ->
                SettingRow(title = r.reason, subtitle = format.format(java.util.Date(r.time)) + "  ·  " + r.title, onClick = { openReport = r })
            }
            SettingRow(
                title = stringResource(R.string.report_export),
                subtitle = stringResource(R.string.report_export_sub),
                onClick = {
                    val saved = saveToDownloads(context, "morivia-reports.txt", reports.joinToString("\n") { it.text() }, "text/plain")
                    AppGraph.showNotice(if (saved) R.string.collections_exported else R.string.collections_export_failed)
                },
            )
            SettingRow(title = stringResource(R.string.report_delete), onClick = { askDeleteReports = true })
        }
        val report = remember(context) { Diagnostics.lastPlayback(context) }
        Reveal(report.isNotEmpty()) {
            Heading(stringResource(R.string.advanced_last_playback))
            report.forEach { (label, value) -> SettingRow(title = label, subtitle = value, onClick = {}) }
        }
        Heading(stringResource(R.string.advanced_storage))
        SettingToggle(
            stringResource(R.string.advanced_hardware_images),
            subtitle = stringResource(R.string.advanced_hardware_images_sub),
            default = true,
            checked = AppPrefs.hardwareImages,
            onChange = AppPrefs::changeHardwareImages,
        )
        SettingRow(
            title = stringResource(R.string.advanced_clear_images),
            subtitle = stringResource(R.string.advanced_images_size, (cacheSize / (1024 * 1024)).toInt()),
            onClick = {
                loader.memoryCache?.clear()
                // Deleting the files can take a moment; the screen keeps moving meanwhile.
                scope.launch {
                    cacheSize = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        loader.diskCache?.clear()
                        loader.diskCache?.size ?: 0L
                    }
                }
            },
        )
        SettingRow(
            title = stringResource(R.string.advanced_clear_continue),
            subtitle = stringResource(R.string.advanced_clear_continue_sub),
            onClick = { askClear = true },
        )
        Heading(stringResource(R.string.advanced_device))
        val facts = remember(context) {
            val known = readDeviceFacts(context)
            listOf(
                R.string.advanced_model to Diagnostics.device(),
                R.string.advanced_screen to Diagnostics.screen(context),
                R.string.advanced_hdr to known.hdr.joinToString(", "),
                R.string.advanced_decoders to known.decoders.joinToString(", ") { (name, fast) -> "$name (${if (fast) hardware else software})" },
                R.string.advanced_crash to known.crash.orEmpty(),
            )
        }
        val none = stringResource(R.string.advanced_none)
        facts.forEach { (label, value) ->
            SettingRow(title = stringResource(label), subtitle = value.ifBlank { none }, onClick = {})
        }
    }

    openReport?.let { ReportDetailsDialog(it) { openReport = null } }
    if (askDeleteReports) {
        ChoiceDialog(
            stringResource(R.string.report_delete),
            listOf(Choice("keep", stringResource(R.string.pin_cancel)), Choice("delete", stringResource(R.string.report_delete_confirm))),
            "keep",
            mark = false,
            onPick = {
                if (it == "delete") {
                    Diagnostics.clearReports(context)
                    reports = emptyList()
                    focusNoReports = true
                }
                askDeleteReports = false
            },
            onDismiss = { askDeleteReports = false },
        )
    }
    if (askClear) {
        ChoiceDialog(
            stringResource(R.string.advanced_clear_continue),
            listOf(Choice("keep", stringResource(R.string.pin_cancel)), Choice("clear", stringResource(R.string.advanced_clear))),
            "keep",
            mark = false,
            onPick = {
                if (it == "clear") {
                    AppGraph.history.clearContinue()
                    AppGraph.showNotice(R.string.advanced_cleared)
                }
                askClear = false
            },
            onDismiss = { askClear = false },
        )
    }
}

/** What Morivia is built with, with each part's licence. */
private val LICENCES = listOf(
    "AndroidX, Jetpack Compose and Media3" to "Apache License 2.0",
    "Kotlin and kotlinx.coroutines" to "Apache License 2.0",
    "Material Icons (side menu icons)" to "Apache License 2.0",
    "OkHttp" to "Apache License 2.0",
    "Coil" to "Apache License 2.0",
    "ZXing" to "Apache License 2.0",
    "libtorrent4j" to "MIT License",
    "libtorrent" to "BSD 3-Clause License",
    "mpv (libmpv)" to "GNU GPL 3.0  ·  github.com/jarnedemeulemeester/libmpv-android",
    "FFmpeg and Nextlib" to "GNU GPL 3.0  ·  github.com/anilbeesetti/nextlib",
    "libass" to "ISC License",
    "libdovi (dovi_tool)" to "MIT License  ·  github.com/quietvoid/dovi_tool",
    "QuickJS (quickjs-kt)" to "Apache License 2.0",
    "jsoup" to "MIT License",
    "ONNX Runtime and Silero VAD" to "MIT License  ·  github.com/snakers4/silero-vad",
    "Inter and Plus Jakarta Sans" to "SIL Open Font License 1.1",
    "IntroDB, AniSkip and Anime-Skip" to "introdb.app  ·  aniskip.com  ·  anime-skip.com",
)

/** Settings → About: the version, privacy and credits. */
@Composable
internal fun AboutPane() {
    val context = LocalContext.current
    // A viewer sees the version only (387); five presses of OK on the row show the build number on this TV.
    val presses = remember { com.morivia.tv.data.VersionPresses() }
    val version = com.morivia.tv.data.VersionPresses.shown(
        com.morivia.tv.BuildConfig.VERSION_NAME, com.morivia.tv.BuildConfig.VERSION_CODE, com.morivia.tv.data.AppPrefs.showBuild,
    )
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        PaneTitle(stringResource(R.string.settings_about))
        // The app itself: a row like every other, with Morivia's mark where a service shows its logo.
        SettingRow(
            title = "Morivia",
            subtitle = stringResource(R.string.about_built) + "  ·  " + stringResource(R.string.settings_version_name, version),
            softSubtitle = true,
            modifier = Modifier.onFocusChanged { if (!it.isFocused) presses.reset() },
            onClick = {
                if (com.morivia.tv.data.VersionPresses.ENABLED && presses.press()) {
                    com.morivia.tv.data.AppPrefs.changeShowBuild(!com.morivia.tv.data.AppPrefs.showBuild)
                }
            },
            leading = { ServiceBadge(MoriviaMark) },
        )
        UpdateRows()
        Heading(stringResource(R.string.about_privacy))
        if (com.morivia.tv.design.paneRow() != null) BasicText(stringResource(R.string.about_privacy_text), style = MoriviaText.Small.copy(color = MoriviaColors.TextSecondary))
        Heading(stringResource(R.string.about_licences))
        // TMDB asks for its logo and this sentence wherever its data is used.
        if (com.morivia.tv.design.paneRow() != null) Image(painterResource(R.drawable.tmdb_logo), contentDescription = "TMDB", modifier = Modifier.height(18.dp))
        if (com.morivia.tv.design.paneRow() != null) BasicText(
            "This product uses the TMDB API but is not endorsed or certified by TMDB.",
            style = MoriviaText.Small.copy(color = MoriviaColors.TextSecondary),
        )
        LICENCES.forEach { (name, licence) -> SettingRow(title = name, subtitle = licence, onClick = {}) }
    }
}

/** Looking for a new version and installing what was downloaded. */
@Composable
private fun UpdateRows() {
    val updates = AppGraph.updates
    val activity = LocalContext.current
    val state = updates.state
    val title = when (state) {
        is UpdateState.Ready -> stringResource(R.string.update_install, state.release.version)
        else -> stringResource(R.string.update_check)
    }
    val status = when (state) {
        UpdateState.Idle -> null
        UpdateState.Checking -> stringResource(R.string.update_checking)
        UpdateState.Current -> stringResource(R.string.update_current)
        UpdateState.Failed -> stringResource(R.string.update_failed)
        is UpdateState.Downloading -> stringResource(R.string.update_downloading, state.release.version, state.percent)
        is UpdateState.Ready -> stringResource(R.string.update_downloaded)
    }
    SettingRow(title = title, subtitle = status, onClick = {
        if (state is UpdateState.Ready) updates.install(activity) else updates.check()
    })
    SettingToggle(
        stringResource(R.string.update_beta),
        subtitle = stringResource(R.string.update_beta_sub),
        default = false,
        checked = com.morivia.tv.data.AppPrefs.betaUpdates,
        onChange = com.morivia.tv.data.AppPrefs::changeBetaUpdates,
    )
    val release = (state as? UpdateState.Ready)?.release ?: (state as? UpdateState.Downloading)?.release
    if (release != null && release.notes.isNotBlank()) {
        BasicText(release.notes.take(1200), style = MoriviaText.Small.copy(color = MoriviaColors.TextSecondary))
    }
}
