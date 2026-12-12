package com.morivia.tv.data

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.core.net.toUri
import androidx.media3.exoplayer.DefaultLoadControl
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future

/** The profile's choices about buffering and the network. */
data class BufferChoices(
    /** How many seconds are kept ready ahead of the picture. */
    val aheadSeconds: Int = STANDARD_AHEAD,
    /** How much has to be ready before the picture starts, 0 for the player's own choice. */
    val startMs: Int = 0,
    /** Most memory the buffer may take, in MB, 0 to let Morivia decide. */
    val memoryMb: Int = 0,
    /** Room on the TV's storage for what has been downloaded of the film, in MB, 0 for none. */
    val diskMb: Int = 0,
    /** How many pieces of a file are downloaded at the same time. */
    val connections: Int = 1,
    val chunkMb: Int = 8,
) {
    companion object {
        const val STANDARD_AHEAD = 50
    }
}

@OptIn(UnstableApi::class)
object Buffering {
    private var cache: SimpleCache? = null
    private var cacheMb = 0

    private fun memoryClass(context: Context): Int = (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).memoryClass

    /** The most memory the buffer may use, in MB, or null to leave it to the player. */
    fun memoryMb(context: Context, choices: BufferChoices): Int? = when {
        choices.memoryMb > 0 -> minOf(choices.memoryMb, memoryClass(context) / 2)
        choices.aheadSeconds > BufferChoices.STANDARD_AHEAD -> minOf(memoryClass(context) / 3, 160)
        else -> null
    }

    /** The player's buffer rules, or null when the profile keeps the player's own. */
    fun loadControl(context: Context, choices: BufferChoices): DefaultLoadControl? {
        val memory = memoryMb(context, choices)
        if (choices.aheadSeconds == BufferChoices.STANDARD_AHEAD && choices.startMs == 0 && memory == null) return null
        val start = if (choices.startMs > 0) choices.startMs else DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_MS
        val again = if (choices.startMs > 0) choices.startMs * 2 else DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS
        val most = maxOf(choices.aheadSeconds * 1000, again)
        val least = maxOf(minOf(DefaultLoadControl.DEFAULT_MIN_BUFFER_MS, most), again)
        return DefaultLoadControl.Builder()
            .setBufferDurationsMs(least, most, start, again)
            .apply { if (memory != null) setTargetBufferBytes(memory * 1024 * 1024) }
            .build()
    }

    /**
     * The data source for a film or episode: several connections and a store on disk when the profile
     * asks for them. Segmented streams are always read directly.
     */
    fun source(context: Context, choices: BufferChoices, url: String, onDemand: Boolean, http: DataSource.Factory): DataSource.Factory {
        val path = url.substringBefore('?').lowercase()
        if (!onDemand || path.endsWith(".m3u8") || path.endsWith(".mpd") || !url.startsWith("http")) return http
        var factory = http
        if (choices.connections > 1) {
            // Everything in flight at once has to fit comfortably in memory.
            val chunk = minOf(choices.chunkMb, maxOf(1, memoryClass(context) / 4 / choices.connections))
            val direct = factory
            factory = DataSource.Factory { ParallelDataSource(direct, choices.connections, chunk * 1024 * 1024) }
        }
        val store = store(context, choices.diskMb) ?: return factory
        return CacheDataSource.Factory()
            .setCache(store)
            .setUpstreamDataSourceFactory(factory)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }

    internal fun diskStore(context: Context, mb: Int): SimpleCache? = store(context, mb)

    @Synchronized
    private fun store(context: Context, mb: Int): SimpleCache? {
        val folder = File(context.cacheDir, "stream")
        if (mb != cacheMb) {
            runCatching { cache?.release() }
            cache = null
            cacheMb = mb
            if (mb == 0) folder.deleteRecursively()
        }
        if (mb == 0) return null
        cache?.let { return it }
        // Never more than half of what is free.
        val kept = folder.walkBottomUp().filter { it.isFile }.sumOf { it.length() }
        val room = minOf(mb * 1024L * 1024L, (freeSpace(context) + kept) / 2)
        return runCatching { SimpleCache(folder, LeastRecentlyUsedCacheEvictor(room), StandaloneDatabaseProvider(context)) }
            .getOrNull()
            .also { cache = it }
    }

    /** What the cache folder can still take; from Android 8 this counts cached data the system can clear too. */
    @android.annotation.SuppressLint("UsableSpace") // Android 7 has no getAllocatableBytes.
    private fun freeSpace(context: Context): Long {
        val dir = context.cacheDir
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.O) return dir.usableSpace
        return runCatching {
            val storage = context.getSystemService(android.os.storage.StorageManager::class.java)
            storage.getAllocatableBytes(storage.getUuidForPath(dir))
        }.getOrElse { dir.usableSpace }
    }
}

/**
 * Reads one file over several connections: the file is asked for in pieces, a few at a time, and
 * handed on in order. A server that does not serve pieces is read the ordinary way.
 */
@OptIn(UnstableApi::class)
class ParallelDataSource(
    private val factory: DataSource.Factory,
    private val connections: Int,
    private val chunkBytes: Int,
) : BaseDataSource(true) {
    private var plain: DataSource? = null
    private var workers: ExecutorService? = null
    private val ahead = ArrayDeque<Future<ByteArray>>()
    private var spec: DataSpec? = null
    private var chunk = ByteArray(0)
    private var chunkAt = 0
    private var next = 0L
    private var end = 0L
    private var remaining = 0L
    private var uri: Uri? = null
    private var headers: Map<String, List<String>> = emptyMap()

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        spec = dataSpec
        val wanted = dataSpec.length
        val firstLength = if (wanted == C.LENGTH_UNSET.toLong()) chunkBytes.toLong() else minOf(wanted, chunkBytes.toLong())
        val first = factory.createDataSource()
        first.open(dataSpec.buildUpon().setLength(firstLength).build())
        val total = first.responseHeaders.entries
            .firstOrNull { it.key.equals("Content-Range", ignoreCase = true) }
            ?.value?.firstOrNull()?.substringAfterLast('/')?.toLongOrNull()
        if (total == null) {
            first.close()
            val direct = factory.createDataSource()
            plain = direct
            val length = direct.open(dataSpec)
            uri = direct.uri
            headers = direct.responseHeaders
            transferStarted(dataSpec)
            return length
        }
        uri = first.uri
        headers = first.responseHeaders
        end = if (wanted == C.LENGTH_UNSET.toLong()) total else minOf(total, dataSpec.position + wanted)
        remaining = end - dataSpec.position
        val pool = Executors.newFixedThreadPool(connections)
        workers = pool
        val size = minOf(firstLength, remaining).toInt()
        ahead.add(pool.submit<ByteArray> { first.readPiece(size) })
        next = dataSpec.position + size
        fill()
        transferStarted(dataSpec)
        return remaining
    }

    /** Reads [size] bytes from an opened source and closes it. */
    private fun DataSource.readPiece(size: Int): ByteArray = try {
        val bytes = ByteArray(size)
        var at = 0
        while (at < size) {
            if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
            val read = read(bytes, at, minOf(size - at, 64 * 1024))
            if (read == C.RESULT_END_OF_INPUT) throw IOException("short piece")
            at += read
        }
        bytes
    } finally {
        runCatching { close() }
    }

    private fun fetch(from: Long, size: Int): ByteArray {
        val part = checkNotNull(spec).buildUpon().setPosition(from).setLength(size.toLong()).build()
        var problem: IOException? = null
        repeat(2) {
            val source = factory.createDataSource()
            try {
                source.open(part)
                return source.readPiece(size)
            } catch (e: IOException) {
                runCatching { source.close() }
                if (e is InterruptedIOException && Thread.currentThread().isInterrupted) throw e
                problem = e
            }
        }
        throw problem ?: IOException("piece")
    }

    private fun fill() {
        val pool = workers ?: return
        while (ahead.size < connections && next < end) {
            val from = next
            val size = minOf(chunkBytes.toLong(), end - from).toInt()
            ahead.add(pool.submit<ByteArray> { fetch(from, size) })
            next = from + size
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        plain?.let { source ->
            val read = source.read(buffer, offset, length)
            if (read > 0) bytesTransferred(read)
            return read
        }
        if (length == 0) return 0
        if (remaining <= 0) return C.RESULT_END_OF_INPUT
        if (chunkAt == chunk.size) {
            val piece = ahead.removeFirstOrNull() ?: return C.RESULT_END_OF_INPUT
            chunk = try {
                piece.get()
            } catch (e: ExecutionException) {
                throw e.cause as? IOException ?: IOException(e.cause)
            } catch (e: InterruptedException) {
                // The player is stopping this load.
                ahead.addFirst(piece)
                Thread.currentThread().interrupt()
                throw InterruptedIOException()
            }
            chunkAt = 0
            fill()
        }
        val count = minOf(length, chunk.size - chunkAt)
        System.arraycopy(chunk, chunkAt, buffer, offset, count)
        chunkAt += count
        remaining -= count
        bytesTransferred(count)
        return count
    }

    override fun getUri(): Uri? = uri

    override fun getResponseHeaders(): Map<String, List<String>> = headers

    override fun close() {
        ahead.forEach { it.cancel(true) }
        ahead.clear()
        workers?.shutdownNow()
        workers = null
        chunk = ByteArray(0)
        chunkAt = 0
        val direct = plain
        plain = null
        val opened = uri != null
        uri = null
        try {
            direct?.close()
        } finally {
            if (opened) transferEnded()
        }
    }
}

/**
 * Downloads the film to the disk store ahead of the picture, from where it is playing, so a network
 * that drops for a while does not stop it. Restarted after each jump; stops when closed.
 */
@OptIn(UnstableApi::class)
class ReadAhead internal constructor(private val store: SimpleCache, private val upstream: DataSource.Factory, private val uri: Uri, private val budget: Long) {
    private val worker: ExecutorService = Executors.newSingleThreadExecutor { Thread(it, "morivia-read-ahead").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }
    @Volatile private var writer: androidx.media3.datasource.cache.CacheWriter? = null
    @Volatile private var closed = false

    /** Starts reading ahead from this share of the file (0 to 1); the file's length is known once it has been opened. */
    fun from(share: Float) {
        if (closed) return
        writer?.cancel()
        val length = androidx.media3.datasource.cache.ContentMetadata.getContentLength(store.getContentMetadata(uri.toString()))
        if (length <= 0) return
        val start = (length * share.coerceIn(0f, 1f)).toLong()
        val size = minOf(budget, length - start)
        if (size <= 0) return
        val source = CacheDataSource.Factory().setCache(store).setUpstreamDataSourceFactory(upstream).createDataSourceForDownloading()
        val next = androidx.media3.datasource.cache.CacheWriter(source, DataSpec.Builder().setUri(uri).setPosition(start).setLength(size).build(), null, null)
        writer = next
        worker.execute { runCatching { next.cache() } }
    }

    fun close() {
        closed = true
        writer?.cancel()
        worker.shutdownNow()
    }
}

/** A [ReadAhead] when the profile keeps films on disk; null for streams that are not one file. */
@OptIn(UnstableApi::class)
fun Buffering.readAhead(context: Context, choices: BufferChoices, url: String, onDemand: Boolean, http: DataSource.Factory): ReadAhead? {
    val path = url.substringBefore('?').lowercase()
    if (!onDemand || choices.diskMb <= 0 || path.endsWith(".m3u8") || path.endsWith(".mpd") || !url.startsWith("http")) return null
    val store = diskStore(context, choices.diskMb) ?: return null
    // Leaves room for what has just been watched, so reading ahead never pushes out the part playing now.
    return ReadAhead(store, http, url.toUri(), choices.diskMb * 1024L * 1024L * 6 / 10)
}
