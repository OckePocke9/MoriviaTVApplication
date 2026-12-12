package com.morivia.tv.data

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Silero VAD (MIT, github.com/snakers4/silero-vad) on ONNX Runtime: tells how likely each piece of
 * sound is speech. The model is downloaded the first time it is needed and checked before use.
 */
object SpeechModel {
    private const val URL = "https://github.com/snakers4/silero-vad/raw/v6.0/src/silero_vad/data/silero_vad.onnx"
    private const val SHA256 = "597d30b3ec076608d059477bb14cfeffdf951bf5cae370d38f65d33bbfe82004"
    private const val NAME = "silero_vad_6.onnx"

    /** About how large the download is, for the screen that offers it. */
    const val MEGABYTES = 2

    fun file(folder: File): File = File(folder, NAME)

    fun ready(folder: File): Boolean = file(folder).let { it.exists() && it.length() > 0 }

    /** Fetches the model when it is not there yet. False when that did not work. */
    suspend fun fetch(folder: File, http: OkHttpClient): Boolean = withContext(Dispatchers.IO) {
        if (ready(folder)) return@withContext true
        runCatching {
            http.newCall(Request.Builder().url(URL).build()).execute().use { response ->
                check(response.isSuccessful)
                val bytes = checkNotNull(response.body).bytes()
                val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
                check(digest == SHA256) { "The model is not the expected file" }
                val part = File(folder, "$NAME.part")
                part.writeBytes(bytes)
                check(part.renameTo(file(folder)))
            }
        }.isSuccess
    }
}

/** Takes mono sound at 16 kHz in pieces of any size; use from one thread. */
class SpeechDetector(model: File) : AutoCloseable {
    private val environment = OrtEnvironment.getEnvironment().apply { setTelemetry(false) }
    private val session: OrtSession = OrtSession.SessionOptions().use { options ->
        options.setIntraOpNumThreads(1)
        environment.createSession(model.absolutePath, options)
    }
    private var state = FloatArray(2 * 128)
    /** The last samples of the window before, then the window being filled. */
    private val window = FloatArray(CONTEXT + WINDOW)
    private var filled = 0
    private var startMs = 0.0

    /** Forgets what came before, after a jump in the video. */
    fun reset() {
        state = FloatArray(2 * 128)
        window.fill(0f)
        filled = 0
    }

    /** [timeMs] is where the first of [samples] is in the video. [heard] gets each window's time and chance of speech. */
    fun feed(samples: FloatArray, count: Int, timeMs: Double, heard: (Double, Float) -> Unit) {
        for (i in 0 until count) {
            if (filled == 0) startMs = timeMs + i * 1000.0 / RATE
            window[CONTEXT + filled] = samples[i]
            if (++filled == WINDOW) {
                heard(startMs, run())
                window.copyInto(window, 0, WINDOW, WINDOW + CONTEXT)
                filled = 0
            }
        }
    }

    private fun run(): Float {
        OnnxTensor.createTensor(environment, FloatBuffer.wrap(window), longArrayOf(1, window.size.toLong())).use { input ->
            OnnxTensor.createTensor(environment, FloatBuffer.wrap(state), longArrayOf(2, 1, 128)).use { before ->
                OnnxTensor.createTensor(environment, LongBuffer.wrap(longArrayOf(RATE.toLong())), longArrayOf()).use { rate ->
                    session.run(mapOf("input" to input, "state" to before, "sr" to rate)).use { result ->
                        val probability = (result[0] as OnnxTensor).floatBuffer.get(0)
                        (result[1] as OnnxTensor).floatBuffer.get(state)
                        return probability
                    }
                }
            }
        }
    }

    override fun close() {
        session.close()
    }

    companion object {
        const val RATE = 16_000
        private const val WINDOW = 512
        private const val CONTEXT = 64
    }
}
