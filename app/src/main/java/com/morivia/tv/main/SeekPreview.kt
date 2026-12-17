package com.morivia.tv.main

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.core.graphics.get
import androidx.core.graphics.scale
import com.morivia.tv.design.MoriviaText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Pictures from the film itself for the place being jumped to, read from the file in the background.
 * Only for films that are one file on the web; one reader per player, kept until the player closes.
 */
internal class FrameReader(private val url: String, private val headers: Map<String, String>) {
    private var reader: MediaMetadataRetriever? = null
    private var broken = false
    private val lock = Mutex()
    // Pictures already read, by ten-second step.
    private val kept = LinkedHashMap<Long, Bitmap>()

    suspend fun frameAt(ms: Long): Bitmap? = lock.withLock {
        if (broken) return null
        val step = ms / STEP_MS
        kept[step]?.let { return it }
        withContext(Dispatchers.IO) {
            runCatching {
                val r = reader ?: MediaMetadataRetriever().also { it.setDataSource(url, headers); reader = it }
                val at = step * STEP_MS * 1000
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                    r.getScaledFrameAtTime(at, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, WIDTH, HEIGHT)
                } else {
                    r.getFrameAtTime(at, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)?.scale(WIDTH, HEIGHT)
                }
            }.onFailure { broken = true }.getOrNull()
        }?.let { frame ->
            // Some decoders (AV1 10-bit on the Google TV Streamer) hand back one flat colour instead of a picture:
            // then no picture is shown, and the reader stops trying for this file.
            // A black frame, as at a fade, is real: it is only left out.
            if (flat(frame)) {
                val c = frame[0, 0]
                if (android.graphics.Color.red(c) + android.graphics.Color.green(c) + android.graphics.Color.blue(c) > 48) broken = true
                null
            } else frame
        }?.also {
            kept[step] = it
            if (kept.size > KEEP) kept.remove(kept.keys.first())
        }
    }

    /** Lets the file go once any picture being read is done; reading after this gives nothing. */
    fun close() {
        broken = true
        @OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class)
        kotlinx.coroutines.GlobalScope.launch(Dispatchers.IO) {
            lock.withLock {
                runCatching { reader?.release() }
                reader = null
            }
        }
    }

    companion object {
        /** Whether the picture is one colour throughout, as a decoder that could not read the frame leaves it. */
        internal fun flat(frame: Bitmap): Boolean {
            val first = frame[0, 0]
            for (y in 0 until frame.height step frame.height.coerceAtLeast(8) / 8) {
                for (x in 0 until frame.width step frame.width.coerceAtLeast(8) / 8) {
                    if (frame[x, y] != first) return false
                }
            }
            return true
        }

        private const val STEP_MS = 10_000L
        private const val WIDTH = 320
        private const val HEIGHT = 180
        private const val KEEP = 60

        /** A reader for this address, or null when it is not one file that can be read from here. */
        fun forUrl(url: String, headers: Map<String, String>): FrameReader? {
            val path = url.substringBefore('?').lowercase()
            if (!url.startsWith("http") || path.endsWith(".m3u8") || path.endsWith(".mpd") || path.endsWith(".ts")) return null
            return FrameReader(url, headers)
        }
    }
}

/**
 * The picture at [targetMs] above the timeline, placed over its point on the bar, while the player
 * is still loading after a jump. Nothing shows when the file gives no picture there.
 */
@Composable
internal fun SeekPreview(reader: FrameReader?, targetMs: Long, durationMs: Long, waiting: Boolean) {
    if (reader == null || durationMs <= 0) return
    var frame by remember { mutableStateOf<Pair<Long, Bitmap>?>(null) }
    LaunchedEffect(targetMs, waiting) {
        if (!waiting) return@LaunchedEffect
        // Waits for the jumping to settle before reading.
        delay(250)
        reader.frameAt(targetMs)?.let { frame = targetMs to it }
    }
    val shown = frame?.takeIf { waiting && kotlin.math.abs(it.first - targetMs) < 15_000 } ?: return
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val width = 240.dp
        val x = (maxWidth * (targetMs.toFloat() / durationMs).coerceIn(0f, 1f) - width / 2).coerceIn(0.dp, maxWidth - width)
        Column(Modifier.offset(x = x).padding(bottom = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Image(
                shown.second.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(width, 135.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .border(2.dp, Color.White, RoundedCornerShape(10.dp))
                    .background(Color.Black),
            )
            Spacer(Modifier.height(6.dp))
            BasicText(clock(targetMs), style = MoriviaText.Small.copy(color = Color.White))
        }
    }
}
