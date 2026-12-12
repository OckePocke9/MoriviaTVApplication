package com.morivia.tv.main

import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import com.morivia.tv.R
import com.morivia.tv.data.MoriviaHttp
import com.morivia.tv.data.SpeechDetector
import com.morivia.tv.data.SpeechModel
import com.morivia.tv.data.SubtitleSync
import com.morivia.tv.design.MoriviaColors
import com.morivia.tv.design.MoriviaText
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.Request

/** Hands the decoded sound, as mono at 16 kHz with its place in the video, to whoever listens. */
@OptIn(UnstableApi::class)
internal class AudioTap {
    /** Samples, how many of them, and the first one's time in the video. Called on the player's thread. */
    @Volatile
    var listener: ((FloatArray, Int, Double) -> Unit)? = null

    /** False when the sound goes to a receiver undecoded, so there is nothing to listen to. */
    @Volatile
    var decoded = true
        private set
    private var format: Format? = null
    private var lastTimeUs = Long.MIN_VALUE

    fun configure(input: Format) {
        format = input
        decoded = input.sampleMimeType == MimeTypes.AUDIO_RAW
        lastTimeUs = Long.MIN_VALUE
    }

    /** The sink is offered a buffer again until it takes it; each is passed on once. */
    fun take(buffer: ByteBuffer, presentationTimeUs: Long) {
        val to = listener ?: return
        val input = format ?: return
        if (!decoded || presentationTimeUs == lastTimeUs) return
        lastTimeUs = presentationTimeUs
        val bytes = when (input.pcmEncoding) {
            C.ENCODING_PCM_16BIT -> 2
            C.ENCODING_PCM_24BIT -> 3
            C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT -> 4
            else -> return
        }
        val channels = input.channelCount
        val rate = input.sampleRate
        if (channels <= 0 || rate <= 0) return
        val data = buffer.duplicate().order(ByteOrder.nativeOrder())
        val frames = data.remaining() / (bytes * channels)
        val out = FloatArray((frames.toLong() * SpeechDetector.RATE / rate).toInt() + 1)
        var count = 0
        var sum = 0f
        var gathered = 0
        var phase = 0
        val start = data.position()
        fun sample(frame: Int, channel: Int): Float {
            val at = start + (frame * channels + channel) * bytes
            return when {
                input.pcmEncoding == C.ENCODING_PCM_FLOAT -> data.getFloat(at)
                bytes == 2 -> data.getShort(at) / 32768f
                bytes == 4 -> data.getInt(at) / 2147483648f
                else -> ((data.get(at).toInt() and 0xFF) or ((data.get(at + 1).toInt() and 0xFF) shl 8) or (data.get(at + 2).toInt() shl 16)) / 8388608f
            }
        }
        for (frame in 0 until frames) {
            // Surround sound keeps the voices in the centre; otherwise the channels are averaged.
            var mono = 0f
            if (channels >= 6) {
                mono = sample(frame, 2) * 0.7f + (sample(frame, 0) + sample(frame, 1)) * 0.15f
            } else {
                for (channel in 0 until channels) mono += sample(frame, channel)
                mono /= channels
            }
            sum += mono
            gathered++
            phase += SpeechDetector.RATE
            if (phase >= rate) {
                phase -= rate
                if (count < out.size) out[count++] = sum / gathered
                sum = 0f
                gathered = 0
            }
        }
        // The first stream's clock starts a million seconds in.
        val timeUs = if (presentationTimeUs >= STREAM_OFFSET_US) presentationTimeUs - STREAM_OFFSET_US else presentationTimeUs
        to(out, count, timeUs / 1000.0)
    }

    private companion object {
        const val STREAM_OFFSET_US = 1_000_000_000_000L
    }
}

internal enum class SyncKind { Speech, BuiltIn }

internal sealed interface SyncState {
    data object Downloading : SyncState
    /** Gathering the video's side of the comparison; [seconds] gathered so far. */
    data class Listening(val kind: SyncKind, val seconds: Int) : SyncState
    data class Done(val delayMs: Long) : SyncState
    data class Failed(val textRes: Int) : SyncState
}

/** One run of lining an add-on's subtitle file up with the video. */
internal class SubtitleSyncJob(val kind: SyncKind) {
    var state by mutableStateOf<SyncState?>(null)

    /** Set when the viewer picks something else, so that nothing is put back. */
    var abandoned = false

    private val reference = HashMap<Long, Float>()
    private val heard = HashMap<Long, Int>()

    /** Adds a value for the video's step at [timeMs]; several in one step are averaged. */
    fun add(timeMs: Double, value: Float) = synchronized(reference) {
        val step = (timeMs / SubtitleSync.STEP_MS).toLong()
        val count = heard.getOrDefault(step, 0)
        reference[step] = (reference.getOrDefault(step, 0f) * count + value) / (count + 1)
        heard[step] = count + 1
    }

    private fun snapshot(): Map<Long, Float> = synchronized(reference) { HashMap(reference) }

    /** The add-on file's cue times, or null when it cannot be fetched or read. */
    suspend fun cues(url: String): List<LongRange>? = withContext(Dispatchers.IO) {
        runCatching {
            // An unpacked ZIP subtitle is a file on the TV.
            if (url.startsWith("file:")) return@runCatching SubtitleSync.cueTimes(java.io.File(java.net.URI(url)).readText(Charsets.ISO_8859_1))
            MoriviaHttp.client.newCall(Request.Builder().url(url).header("User-Agent", MoriviaHttp.USER_AGENT).build()).execute().use { response ->
                check(response.isSuccessful)
                val bytes = checkNotNull(response.body).bytes()
                val wide = bytes.size > 1 && ((bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) || (bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()))
                // Only the timing lines are read, and they are plain ASCII.
                SubtitleSync.cueTimes(String(bytes, if (wide) Charsets.UTF_16 else Charsets.ISO_8859_1))
            }
        }.getOrNull()?.takeIf { it.isNotEmpty() }
    }

    /**
     * Waits for enough of the reference and compares it with the cues, trying again with more until
     * the answer is clear or [LONGEST_S] has been gathered. Gives the delay to use, or null.
     */
    suspend fun compare(cues: List<LongRange>, stillPossible: () -> Boolean): Long? {
        var next = FIRST_TRY_S
        var waited = 0
        while (true) {
            delay(1000)
            waited++
            val gathered = snapshot()
            val seconds = (gathered.size * SubtitleSync.STEP_MS / 1000).toInt()
            state = SyncState.Listening(kind, seconds)
            val last = seconds >= LONGEST_S || waited >= LONGEST_S * 2 || !stillPossible()
            if (seconds >= next || last) {
                next = seconds + 15
                val result = withContext(Dispatchers.Default) { SubtitleSync.match(gathered, cues) }
                if (result != null && result.certain) return result.delayMs
                if (last) return null
            }
        }
    }

    companion object {
        private const val FIRST_TRY_S = 45
        private const val LONGEST_S = 240
    }
}

/** Runs the speech detector on its own thread, fed from the tap. */
internal class SpeechListener(folder: File, private val job: SubtitleSyncJob) : AutoCloseable {
    private val thread = Executors.newSingleThreadExecutor { Thread(it, "morivia-vad") }
    private val detector = SpeechDetector(SpeechModel.file(folder))
    private var expectedMs = -1.0

    fun feed(samples: FloatArray, count: Int, timeMs: Double) {
        if (thread.isShutdown) return
        // Sound can still arrive from the player's thread while the listener closes; it is let go.
        try {
            thread.execute {
                if (kotlin.math.abs(timeMs - expectedMs) > 500) detector.reset()
                expectedMs = timeMs + count * 1000.0 / SpeechDetector.RATE
                detector.feed(samples, count, timeMs) { at, chance -> job.add(at + 16, chance) }
            }
        } catch (e: java.util.concurrent.RejectedExecutionException) {
            // Closed in the meantime.
        }
    }

    override fun close() {
        if (thread.isShutdown) return
        thread.execute { detector.close() }
        thread.shutdown()
    }
}

/** What the run is doing, in a pill at the top of the picture. */
@Composable
internal fun SyncChip(state: SyncState, modifier: Modifier) {
    val text = when (state) {
        SyncState.Downloading -> stringResource(R.string.sync_sub_downloading, SpeechModel.MEGABYTES)
        is SyncState.Listening -> stringResource(if (state.kind == SyncKind.Speech) R.string.sync_sub_listening else R.string.sync_sub_reading, state.seconds)
        is SyncState.Done -> stringResource(R.string.sync_sub_done, String.format(androidx.compose.ui.platform.LocalConfiguration.current.locales[0], "%+.1f", state.delayMs / 1000.0))
        is SyncState.Failed -> stringResource(state.textRes)
    }
    Box(modifier.padding(top = 24.dp).background(MoriviaColors.Dialog, RoundedCornerShape(50)).padding(horizontal = 20.dp, vertical = 10.dp)) {
        BasicText(text, style = MoriviaText.Body.copy(color = Color.White))
    }
}

/** An add-on file's lines with their times, for picking by eye; empty when it cannot be read. */
internal suspend fun subtitleLines(url: String): List<Pair<Long, String>> = withContext(Dispatchers.IO) {
    runCatching {
        MoriviaHttp.client.newCall(Request.Builder().url(url).header("User-Agent", MoriviaHttp.USER_AGENT).build()).execute().use { response ->
            check(response.isSuccessful)
            val bytes = checkNotNull(response.body).bytes()
            val wide = bytes.size > 1 && ((bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) || (bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()))
            val text = if (wide) {
                String(bytes, Charsets.UTF_16)
            } else {
                // Most files are UTF-8; the rest are usually the old Western Windows set.
                val utf = String(bytes, Charsets.UTF_8)
                if ('\uFFFD' in utf) String(bytes, charset("windows-1252")) else utf
            }
            SubtitleSync.cueLines(text.removePrefix("\uFEFF"))
        }
    }.getOrDefault(emptyList())
}
