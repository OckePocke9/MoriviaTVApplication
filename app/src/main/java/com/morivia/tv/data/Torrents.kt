package com.morivia.tv.data

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.libtorrent4j.Priority
import org.libtorrent4j.SessionHandle
import org.libtorrent4j.SessionManager
import org.libtorrent4j.SessionParams
import org.libtorrent4j.SettingsPack
import org.libtorrent4j.Sha1Hash
import org.libtorrent4j.TorrentFlags
import org.libtorrent4j.TorrentHandle
import java.io.File
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLEncoder
import java.util.concurrent.Executors
import kotlin.concurrent.thread

class TorrentException(val reason: Reason) : Exception(reason.name) {
    enum class Reason { NoPeers, NoVideo, NoSpace, Engine }
}

/** How the download is going, for the screen shown while a torrent starts. */
data class TorrentStatusLine(val peers: Int, val bytesPerSecond: Int)

/**
 * Plays a torrent (P2P) source: libtorrent fetches the chosen file from the start onwards, and a small
 * server on this device hands it to the player as the pieces arrive. Closing stops all sharing and
 * deletes the downloaded data.
 */
class TorrentPlayback private constructor(
    private val session: SessionManager,
    private val handle: TorrentHandle,
    private val file: File,
    private val fileOffset: Long,
    private val fileSize: Long,
    private val pieceLength: Int,
) {
    private val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
    private val clients = mutableSetOf<Socket>()

    @Volatile
    private var closed = false

    /** The address the player opens. */
    val url: String get() = "http://127.0.0.1:${server.localPort}/${URLEncoder.encode(file.name, "UTF-8").replace("+", "%20")}"

    init {
        thread(name = "torrent-server", isDaemon = true) {
            while (!closed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                synchronized(clients) { clients.add(socket) }
                thread(name = "torrent-client", isDaemon = true) {
                    runCatching { serve(socket) }
                    runCatching { socket.close() }
                    synchronized(clients) { clients.remove(socket) }
                }
            }
        }
    }

    fun status(): TorrentStatusLine? = if (closed) null else runCatching {
        val s = handle.status()
        TorrentStatusLine(s.numPeers(), s.downloadRate())
    }.getOrNull()

    fun close() {
        if (closed) return
        closed = true
        runCatching { server.close() }
        synchronized(clients) { clients.forEach { runCatching { it.close() } } }
        Torrents.engine.execute {
            runCatching { session.remove(handle, SessionHandle.DELETE_FILES) }
            runCatching { session.stop() }
        }
    }

    /** One request from the player: the whole file or a range of it. */
    private fun serve(socket: Socket) {
        val input = socket.getInputStream().bufferedReader(Charsets.ISO_8859_1)
        val head = input.readLine()?.startsWith("HEAD") ?: return
        var from = 0L
        var to = fileSize - 1
        var ranged = false
        while (true) {
            val line = input.readLine()
            if (line.isNullOrEmpty()) break
            if (line.startsWith("Range:", ignoreCase = true)) {
                val spec = line.substringAfter("bytes=", "").trim()
                val first = spec.substringBefore('-').toLongOrNull()
                val second = spec.substringAfter('-').toLongOrNull()
                if (first == null && second != null) {
                    // "bytes=-500": the last 500 bytes.
                    from = maxOf(0L, fileSize - second)
                    ranged = true
                } else {
                    first?.let { from = it; ranged = true }
                    second?.let { to = minOf(it, fileSize - 1) }
                }
            }
        }
        val out = socket.getOutputStream()
        if (from >= fileSize || from > to) {
            out.write("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */$fileSize\r\nConnection: close\r\n\r\n".toByteArray())
            return
        }
        val type = when (file.extension.lowercase()) {
            "mp4", "m4v" -> "video/mp4"
            "mkv" -> "video/x-matroska"
            "webm" -> "video/webm"
            "ts" -> "video/mp2t"
            "avi" -> "video/x-msvideo"
            else -> "application/octet-stream"
        }
        val header = buildString {
            append(if (ranged) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
            append("Content-Type: $type\r\nAccept-Ranges: bytes\r\nContent-Length: ${to - from + 1}\r\n")
            if (ranged) append("Content-Range: bytes $from-$to/$fileSize\r\n")
            append("Connection: close\r\n\r\n")
        }
        out.write(header.toByteArray())
        out.flush()
        if (!head) send(out, from, to)
    }

    private fun send(out: OutputStream, from: Long, to: Long) {
        val buffer = ByteArray(64 * 1024)
        var position = from
        var wantedFrom = -1
        var raf: RandomAccessFile? = null
        try {
            while (position <= to && !closed) {
                val absolute = fileOffset + position
                val piece = (absolute / pieceLength).toInt()
                if (piece != wantedFrom) {
                    wantedFrom = piece
                    prioritise(piece)
                }
                if (!handle.havePiece(piece)) {
                    Thread.sleep(100)
                    continue
                }
                val reader = raf ?: if (file.exists()) RandomAccessFile(file, "r").also { raf = it } else null
                if (reader == null || reader.length() <= position) {
                    Thread.sleep(100)
                    continue
                }
                val pieceEnd = (piece + 1L) * pieceLength - fileOffset
                val count = minOf(buffer.size.toLong(), pieceEnd - position, to - position + 1).toInt()
                reader.seek(position)
                val read = reader.read(buffer, 0, count)
                if (read <= 0) {
                    Thread.sleep(100)
                    continue
                }
                out.write(buffer, 0, read)
                position += read
            }
        } finally {
            runCatching { raf?.close() }
        }
    }

    /** Asks for the pieces the player needs next, soonest first. */
    private fun prioritise(piece: Int) {
        val last = ((fileOffset + fileSize - 1) / pieceLength).toInt()
        for (i in 0 until WINDOW) {
            val next = piece + i
            if (next > last) break
            handle.setPieceDeadline(next, 500 + i * 300)
        }
    }

    companion object {
        private const val WINDOW = 12
        private const val METADATA_WAIT_MS = 60_000L

        /** Finds the torrent's peers and file list and starts fetching the wanted file. */
        suspend fun open(context: Context, stream: Stream, video: Video?): TorrentPlayback = withContext(Dispatchers.IO) {
            val hash = stream.infoHash?.lowercase()?.takeIf { it.matches(Regex("[0-9a-f]{40}")) }
                ?: throw TorrentException(TorrentException.Reason.Engine)
            var session: SessionManager? = null
            var opened = false
            try {
                // Earlier downloads are never kept.
                val folder = File(context.cacheDir, "torrents")
                val running = Torrents.engine.submit<SessionManager> {
                    folder.deleteRecursively()
                    folder.mkdirs()
                    SessionManager().apply {
                        val pack = SettingsPack()
                        pack.connectionsLimit(200)
                        start(SessionParams(pack))
                    }
                }.get()
                session = running
                val magnet = buildString {
                    append("magnet:?xt=urn:btih:$hash")
                    stream.trackers.forEach { append("&tr=").append(URLEncoder.encode(it, "UTF-8")) }
                }
                running.download(magnet, folder, TorrentFlags.SEQUENTIAL_DOWNLOAD)

                val deadline = System.currentTimeMillis() + METADATA_WAIT_MS
                var handle: TorrentHandle? = null
                while (handle == null || !handle.status().hasMetadata() || handle.torrentFile() == null) {
                    if (System.currentTimeMillis() > deadline) throw TorrentException(TorrentException.Reason.NoPeers)
                    delay(250)
                    handle = running.find(Sha1Hash.parseHex(hash))?.takeIf { it.isValid }
                }
                val info = handle.torrentFile()
                val files = info.files()
                // The add-on names the file inside a season pack; otherwise the episode's number or the largest video.
                val listing = (0 until files.numFiles()).map { files.filePath(it) to files.fileSize(it) }
                val index = DebridStore.pickVideo(listing, stream.fileIdx, video)
                    ?: throw TorrentException(TorrentException.Reason.NoVideo)
                val size = files.fileSize(index)
                if (size > freeBytes(context, folder) - SPARE_BYTES) throw TorrentException(TorrentException.Reason.NoSpace)
                handle.prioritizeFiles(Array(files.numFiles()) { if (it == index) Priority.DEFAULT else Priority.IGNORE })

                val pieceLength = info.pieceLength()
                val offset = files.fileOffset(index)
                // The index of a video sits at its start or end, so both are fetched first.
                val first = (offset / pieceLength).toInt()
                val last = ((offset + size - 1) / pieceLength).toInt()
                handle.setPieceDeadline(first, 300)
                handle.setPieceDeadline(last, 600)

                TorrentPlayback(running, handle, File(files.filePath(index, folder.absolutePath)), offset, size, pieceLength)
                    .also { opened = true }
            } catch (e: CancellationException) {
                throw e
            } catch (e: TorrentException) {
                throw e
            } catch (e: Throwable) {
                throw TorrentException(TorrentException.Reason.Engine)
            } finally {
                val unused = session
                if (!opened && unused != null) Torrents.engine.execute { runCatching { unused.stop() } }
            }
        }

        private const val SPARE_BYTES = 300L * 1024 * 1024
    }
}

private object Torrents {
    /** Starting and stopping libtorrent happens one step at a time, away from the screen. */
    val engine = Executors.newSingleThreadExecutor()
}

/** Room the file may take, counting cached data the system can clear for it. */
private fun freeBytes(context: Context, folder: File): Long =
    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
        runCatching {
            val storage = context.getSystemService(android.os.storage.StorageManager::class.java)
            storage.getAllocatableBytes(storage.getUuidForPath(folder))
        }.getOrDefault(folder.usableSpace)
    } else {
        folder.usableSpace
    }
