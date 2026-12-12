package com.morivia.tv.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/**
 * Plays one file from inside a disc image on a web server. The image is never downloaded: a small web server on
 * the TV (reachable only from the TV itself) answers the player's requests for the file with the matching bytes
 * of the image, read from the server as they are needed.
 */
class DiscProxy private constructor(
    private val url: String,
    private val headers: Map<String, String>,
    val file: DiscFile,
) : AutoCloseable {
    private val server = ServerSocket(0, 8, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
    @Volatile private var closed = false

    /** The address the player opens. */
    val address: String = "http://127.0.0.1:${server.localPort}/${file.path.substringAfterLast('/')}"

    init {
        thread(name = "morivia-disc", isDaemon = true) {
            while (!closed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                thread(name = "morivia-disc-read", isDaemon = true) { runCatching { answer(socket) } }
            }
        }
    }

    private fun answer(socket: Socket) = socket.use { s ->
        val input = s.getInputStream().bufferedReader(Charsets.ISO_8859_1)
        val first = input.readLine() ?: return
        var range: String? = null
        while (true) {
            val line = input.readLine() ?: break
            if (line.isEmpty()) break
            if (line.startsWith("range:", ignoreCase = true)) range = line.substringAfter(':').trim()
        }
        val head = first.startsWith("HEAD")
        val size = file.size
        val (from, to) = range?.removePrefix("bytes=")?.split('-', limit = 2)?.let { parts ->
            val a = parts[0].toLongOrNull()
            val b = parts.getOrNull(1)?.toLongOrNull()
            if (a == null && b != null) (size - b).coerceAtLeast(0) to size - 1 else (a ?: 0L) to (b ?: (size - 1)).coerceAtMost(size - 1)
        } ?: (0L to size - 1)
        val out = s.getOutputStream()
        if (from >= size || from > to) {
            out.write("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */$size\r\nContent-Length: 0\r\n\r\n".toByteArray())
            return
        }
        val partial = range != null
        val status = if (partial) "206 Partial Content" else "200 OK"
        out.write(
            buildString {
                append("HTTP/1.1 $status\r\n")
                append("Content-Type: video/mp2t\r\n")
                append("Accept-Ranges: bytes\r\n")
                append("Content-Length: ${to - from + 1}\r\n")
                if (partial) append("Content-Range: bytes $from-$to/$size\r\n")
                append("Connection: close\r\n\r\n")
            }.toByteArray(),
        )
        if (!head) copy(from, to, out)
        out.flush()
    }

    /** Sends bytes [from]..[to] of the file, run by run, each read from the image with one request. */
    private fun copy(from: Long, to: Long, out: OutputStream) {
        var fileAt = 0L
        for (run in file.extents) {
            val runEnd = fileAt + run.length - 1
            if (runEnd >= from && fileAt <= to) {
                val start = run.offset + (maxOf(from, fileAt) - fileAt)
                val end = run.offset + (minOf(to, runEnd) - fileAt)
                val request = Request.Builder().url(url).header("Range", "bytes=$start-$end")
                    .apply { headers.forEach { (k, v) -> header(k, v) } }.build()
                MoriviaHttp.client.newCall(request).execute().use { response ->
                    if (response.code != 206) throw IOException("range ${response.code}")
                    response.body?.byteStream()?.copyTo(out, 64 * 1024)
                }
            }
            if (closed || fileAt > to) return
            fileAt += run.length
        }
    }

    override fun close() {
        closed = true
        runCatching { server.close() }
    }

    companion object {
        private const val CHUNK = 64 * 1024

        /** Reads the image's file list and starts serving its film, or returns null when no film is found. */
        suspend fun open(url: String, headers: Map<String, String>): DiscProxy? = withContext(Dispatchers.IO) {
            val chunks = HashMap<Long, ByteArray>()
            fun chunk(index: Long): ByteArray = chunks.getOrPut(index) {
                val start = index * CHUNK
                val request = Request.Builder().url(url).header("Range", "bytes=$start-${start + CHUNK - 1}")
                    .apply { headers.forEach { (k, v) -> header(k, v) } }.build()
                MoriviaHttp.client.newCall(request).execute().use { response ->
                    if (response.code != 206) throw IOException("range ${response.code}")
                    response.body?.bytes() ?: ByteArray(0)
                }
            }
            // Small reads are served from 64 KB pieces, so reading the file list takes a few dozen requests.
            val reader = UdfReader { offset, length ->
                val out = ByteArray(length)
                var done = 0
                while (done < length) {
                    val at = offset + done
                    val piece = chunk(at / CHUNK)
                    val inside = (at % CHUNK).toInt()
                    val n = minOf(length - done, piece.size - inside)
                    if (n <= 0) break
                    System.arraycopy(piece, inside, out, done, n)
                    done += n
                }
                out
            }
            val film = UdfReader.mainTitle(reader.files()) ?: return@withContext null
            DiscProxy(url, headers, film)
        }
    }
}
