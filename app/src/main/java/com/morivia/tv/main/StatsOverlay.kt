package com.morivia.tv.main

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.exoplayer.ExoPlayer
import com.morivia.tv.R
import com.morivia.tv.data.PlaybackStats
import com.morivia.tv.design.MoriviaColors
import com.morivia.tv.design.MoriviaText
import kotlinx.coroutines.delay

/** Numbers about the playing video, in the corner, refreshed every second. */
@Composable
internal fun StatsOverlay(player: ExoPlayer, stats: PlaybackStats, modifier: Modifier) {
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(player) {
        while (true) {
            delay(1000)
            tick++
        }
    }
    val lines = remember(tick) {
        listOf(
            R.string.stats_video to PlaybackStats.describeVideo(stats.video),
            R.string.stats_video_decoder to stats.videoDecoder,
            R.string.stats_audio to PlaybackStats.describeAudio(stats.audio),
            R.string.stats_audio_decoder to stats.audioDecoder,
            R.string.stats_buffer to PlaybackStats.seconds(player.totalBufferedDuration),
            R.string.stats_network to if (stats.bandwidth > 0) PlaybackStats.megabits(stats.bandwidth) else "",
            R.string.stats_dropped to stats.droppedFrames.toString(),
            R.string.stats_stalls to "${stats.rebuffers} · ${PlaybackStats.seconds(stats.rebufferMs)}",
        )
    }
    Column(modifier.widthIn(max = 480.dp).clip(RoundedCornerShape(16.dp)).background(Color.Black.copy(alpha = 0.72f)).padding(16.dp)) {
        lines.forEach { (label, value) ->
            Row {
                BasicText(stringResource(label), modifier = Modifier.width(132.dp), style = MoriviaText.Small.copy(color = MoriviaColors.TextTertiary))
                BasicText(value.ifBlank { "—" }, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MoriviaText.Small.copy(color = Color.White))
            }
        }
    }
}
