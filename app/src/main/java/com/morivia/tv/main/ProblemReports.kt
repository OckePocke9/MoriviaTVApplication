package com.morivia.tv.main

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.morivia.tv.AppGraph
import com.morivia.tv.BuildConfig
import com.morivia.tv.R
import com.morivia.tv.data.Diagnostics
import com.morivia.tv.data.PlayRequest
import com.morivia.tv.design.CapsuleButton
import com.morivia.tv.design.Choice
import com.morivia.tv.design.ChoiceDialog
import com.morivia.tv.design.MoriviaColors
import com.morivia.tv.design.MoriviaDialog
import com.morivia.tv.design.MoriviaText
import java.text.DateFormat
import java.util.Date

/** What can go wrong with a video, in the order the report dialog lists it. */
private val REASONS = listOf(
    R.string.report_reason_start,
    R.string.report_reason_stutter,
    R.string.report_reason_picture,
    R.string.report_reason_sound,
    R.string.report_reason_subtitles,
    R.string.report_reason_wrong,
    R.string.report_reason_other,
)

/**
 * "Report issue" from the player: the viewer picks what went wrong, and the report is kept on this device
 * for Settings → Advanced. It names the title, source, player and device, never an address.
 */
@Composable
internal fun ReportIssueDialog(
    request: PlayRequest,
    positionMs: Long,
    mpv: Boolean,
    error: String?,
    onDone: () -> Unit,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    ChoiceDialog(
        stringResource(R.string.report_title),
        REASONS.map { Choice(it.toString(), stringResource(it)) },
        "",
        mark = false,
        onPick = { picked ->
            fun text(id: Int) = resources.getString(id)
            val reason = text(picked.toInt())
            val lines = listOf(
                text(R.string.report_reason) to reason,
                text(R.string.info_source) to listOf(request.stream.addon, request.stream.name).filter { it.isNotBlank() }.distinct().joinToString("  ·  "),
                text(R.string.playback_player) to text(if (mpv) R.string.playback_player_mpv else R.string.playback_player_internal),
                text(R.string.report_position) to clock(positionMs),
                text(R.string.report_error) to error.orEmpty(),
                // The version as the viewer sees it in Settings > About (387): the build number only where it is turned on.
                text(R.string.report_app) to "Morivia " + com.morivia.tv.data.VersionPresses.shown(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE, com.morivia.tv.data.AppPrefs.showBuild),
                text(R.string.advanced_model) to Diagnostics.device(),
                text(R.string.advanced_screen) to Diagnostics.screen(context),
            ).map { (label, value) -> label to value.replace(Regex("\\s*\n\\s*"), "  ·  ") }.filter { it.second.isNotBlank() }
            val title = listOfNotNull(request.title, request.subtitle?.takeIf { it.isNotBlank() }).joinToString("  ·  ")
            val saved = Diagnostics.saveReport(context, Diagnostics.ProblemReport(System.currentTimeMillis(), reason, title, lines))
            AppGraph.showNotice(if (saved) R.string.report_saved else R.string.report_save_failed)
            onDone()
        },
        onDismiss = onDone,
    )
}

/** One saved report in full, with a button to close it. */
@Composable
internal fun ReportDetailsDialog(report: Diagnostics.ProblemReport, onDismiss: () -> Unit) {
    val close = remember { FocusRequester() }
    MoriviaDialog(onDismiss = onDismiss, width = 640.dp) {
        LaunchedEffect(Unit) { runCatching { close.requestFocus() } }
        BasicText(report.reason, style = MoriviaText.Title.copy(color = Color.White))
        Spacer(Modifier.height(4.dp))
        BasicText(
            DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(report.time)) + "  ·  " + report.title,
            style = MoriviaText.Small.copy(color = MoriviaColors.TextSecondary),
        )
        Spacer(Modifier.height(18.dp))
        // Label and value side by side, so a whole report fits on the screen without scrolling.
        // The reason is already the heading.
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            report.lines.drop(1).forEach { (label, value) ->
                Row {
                    BasicText(label, Modifier.width(170.dp), style = MoriviaText.Small.copy(color = MoriviaColors.TextTertiary))
                    BasicText(value, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis, style = MoriviaText.Small.copy(color = Color.White))
                }
            }
        }
        Spacer(Modifier.height(22.dp))
        CapsuleButton(stringResource(R.string.report_close), onClick = onDismiss, modifier = Modifier.focusRequester(close), primary = true)
    }
}
