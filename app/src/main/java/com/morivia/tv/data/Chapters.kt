package com.morivia.tv.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.ByteArrayOutputStream

/** A named point in a file. */
data class Chapter(val startMs: Long, val title: String?)

/**
 * Reads the chapter list of a Matroska or MP4 file over HTTP. Only the parts that describe the
 * file are fetched, with range requests.
 */
object Chapters {
    suspend fun read(url: String, headers: Map<String, String>): List<Chapter> = withContext(Dispatchers.IO) {
        if (!url.startsWith("http")) return@withContext emptyList()
        runCatching {
            parse { offset, length -> fetch(url, headers, offset, length) }
        }.getOrDefault(emptyList())
    }

    /** [read] gives up to `length` bytes of the file from `offset`, or null if it cannot. */
    internal fun parse(read: (offset: Long, length: Int) -> ByteArray?): List<Chapter> {
        val head = read(0, HEAD) ?: return emptyList()
        val chapters = when {
            head.size > 4 && head.uint(0, 4) == EBML -> matroska(head, read)
            head.size > 8 && String(head, 4, 4, Charsets.ISO_8859_1) == "ftyp" -> mp4(read)
            else -> emptyList()
        }
        // One chapter at the start is the same as having none.
        return chapters.sortedBy { it.startMs }.distinctBy { it.startMs }.takeIf { it.size > 1 }.orEmpty()
    }

    private fun fetch(url: String, headers: Map<String, String>, offset: Long, length: Int): ByteArray? {
        val request = Request.Builder().url(url).header("User-Agent", MoriviaHttp.USER_AGENT)
        headers.forEach { (name, value) -> request.header(name, value) }
        request.header("Range", "bytes=$offset-${offset + length - 1}")
        MoriviaHttp.client.newCall(request.build()).execute().use { response ->
            // A server that ignores the range sends the whole file; its start is still usable.
            if (response.code != 206 && !(response.code == 200 && offset == 0L)) return null
            val stream = response.body?.byteStream() ?: return null
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            while (out.size() < length) {
                val count = stream.read(buffer, 0, minOf(buffer.size, length - out.size()))
                if (count < 0) break
                out.write(buffer, 0, count)
            }
            return out.toByteArray()
        }
    }

    // ---- Matroska ----

    /** An element's id, where its content starts and how long it is (-1 when not stated). */
    private class Element(val id: Long, val data: Int, val size: Long)

    private fun element(bytes: ByteArray, at: Int): Element? {
        if (at >= bytes.size) return null
        val idLength = Integer.numberOfLeadingZeros(bytes[at].toInt() and 255) - 23
        if (idLength !in 1..4 || at + idLength >= bytes.size) return null
        val id = bytes.uint(at, idLength)
        val sizeAt = at + idLength
        val sizeLength = Integer.numberOfLeadingZeros(bytes[sizeAt].toInt() and 255) - 23
        if (sizeLength !in 1..8 || sizeAt + sizeLength > bytes.size) return null
        val mask = (1L shl (7 * sizeLength)) - 1
        val size = bytes.uint(sizeAt, sizeLength) and mask
        return Element(id, sizeAt + sizeLength, if (size == mask) -1 else size)
    }

    private fun children(bytes: ByteArray, from: Int, to: Int): Sequence<Element> = sequence {
        var at = from
        while (at < to) {
            val child = element(bytes, at) ?: break
            yield(child)
            if (child.size < 0 || child.data + child.size > to) break
            at = (child.data + child.size).toInt()
        }
    }

    private fun Element.end(bytes: ByteArray): Int =
        if (size < 0) bytes.size else minOf(bytes.size.toLong(), data + size).toInt()

    private fun matroska(head: ByteArray, read: (Long, Int) -> ByteArray?): List<Chapter> {
        val header = element(head, 0) ?: return emptyList()
        if (header.size < 0) return emptyList()
        val segment = element(head, (header.data + header.size).toInt()) ?: return emptyList()
        if (segment.id != SEGMENT) return emptyList()
        var at: Long? = null
        for (child in children(head, segment.data, head.size)) {
            if (child.id == CHAPTERS && child.size >= 0 && child.data + child.size <= head.size) {
                return editions(head, child)
            }
            // The index at the start says where the chapters are, counted from the segment's content.
            if (child.id == SEEK_HEAD) {
                for (seek in children(head, child.data, child.end(head)).filter { it.id == SEEK }) {
                    val parts = children(head, seek.data, seek.end(head)).toList()
                    val target = parts.firstOrNull { it.id == SEEK_ID } ?: continue
                    val position = parts.firstOrNull { it.id == SEEK_POSITION } ?: continue
                    if (head.uint(target.data, target.size.toInt()) == CHAPTERS) {
                        at = segment.data + head.uint(position.data, position.size.toInt())
                    }
                }
            }
            if (child.id == CLUSTER) break
        }
        val offset = at ?: return emptyList()
        var bytes = read(offset, PART) ?: return emptyList()
        var found = element(bytes, 0) ?: return emptyList()
        if (found.id != CHAPTERS || found.size < 0 || found.size > LIMIT) return emptyList()
        val whole = found.data + found.size.toInt()
        if (whole > bytes.size) {
            bytes = read(offset, whole) ?: return emptyList()
            found = element(bytes, 0) ?: return emptyList()
        }
        return editions(bytes, found)
    }

    /** The chapters of the default edition, or of the first. */
    private fun editions(bytes: ByteArray, chapters: Element): List<Chapter> {
        val editions = children(bytes, chapters.data, chapters.end(bytes)).filter { it.id == EDITION }.toList()
        val edition = editions.firstOrNull { e ->
            children(bytes, e.data, e.end(bytes)).any { it.id == EDITION_DEFAULT && bytes.uint(it.data, it.size.toInt()) == 1L }
        } ?: editions.firstOrNull() ?: return emptyList()
        return children(bytes, edition.data, edition.end(bytes)).filter { it.id == ATOM }.mapNotNull { atom ->
            var start: Long? = null
            var title: String? = null
            var hidden = false
            for (part in children(bytes, atom.data, atom.end(bytes))) {
                val length = (part.end(bytes) - part.data)
                when (part.id) {
                    TIME_START -> start = bytes.uint(part.data, length) / 1_000_000
                    HIDDEN -> hidden = bytes.uint(part.data, length) == 1L
                    DISPLAY -> if (title == null) {
                        title = children(bytes, part.data, part.end(bytes)).firstOrNull { it.id == STRING }
                            ?.let { String(bytes, it.data, it.end(bytes) - it.data, Charsets.UTF_8).trim('\u0000', ' ') }
                    }
                }
            }
            start?.takeIf { !hidden }?.let { Chapter(it, title?.ifBlank { null }) }
        }.toList()
    }

    // ---- MP4 ----

    /** The chapter list some tools put in moov/udta/chpl. */
    private fun mp4(read: (Long, Int) -> ByteArray?): List<Chapter> {
        var offset = 0L
        repeat(MAX_BOXES) {
            val header = read(offset, 16) ?: return emptyList()
            if (header.size < 8) return emptyList()
            var size = header.uint(0, 4)
            var skip = 8
            if (size == 1L && header.size >= 16) {
                size = header.uint(8, 8)
                skip = 16
            }
            if (size < skip) return emptyList()
            if (String(header, 4, 4, Charsets.ISO_8859_1) == "moov") {
                if (size > LIMIT) return emptyList()
                val moov = read(offset, size.toInt()) ?: return emptyList()
                val udta = box(moov, skip, moov.size, "udta") ?: return emptyList()
                val chpl = box(moov, udta.first, udta.second, "chpl") ?: return emptyList()
                return neroChapters(moov, chpl.first, chpl.second)
            }
            offset += size
        }
        return emptyList()
    }

    /** Where the named box's content starts and ends. */
    private fun box(bytes: ByteArray, from: Int, to: Int, name: String): Pair<Int, Int>? {
        var at = from
        while (at + 8 <= to) {
            val size = bytes.uint(at, 4)
            if (size < 8 || at + size > to) return null
            if (String(bytes, at + 4, 4, Charsets.ISO_8859_1) == name) return (at + 8) to (at + size).toInt()
            at += size.toInt()
        }
        return null
    }

    private fun neroChapters(bytes: ByteArray, from: Int, to: Int): List<Chapter> {
        val version = bytes[from].toInt()
        var at = from + 4 + if (version == 1) 4 else 0
        if (at >= to) return emptyList()
        val count = bytes[at].toInt() and 255
        at++
        val found = ArrayList<Chapter>()
        repeat(count) {
            if (at + 9 > to) return found
            val start = bytes.uint(at, 8) / 10_000
            val length = bytes[at + 8].toInt() and 255
            at += 9
            if (at + length > to) return found
            found += Chapter(start, String(bytes, at, length, Charsets.UTF_8).trim().ifBlank { null })
            at += length
        }
        return found
    }

    private fun ByteArray.uint(at: Int, length: Int): Long {
        var value = 0L
        for (i in at until minOf(size, at + length)) value = (value shl 8) or (this[i].toLong() and 255)
        return value
    }

    private const val HEAD = 256 * 1024
    private const val PART = 32 * 1024
    private const val LIMIT = 24 * 1024 * 1024
    private const val MAX_BOXES = 24

    private const val EBML = 0x1A45DFA3L
    private const val SEGMENT = 0x18538067L
    private const val SEEK_HEAD = 0x114D9B74L
    private const val SEEK = 0x4DBBL
    private const val SEEK_ID = 0x53ABL
    private const val SEEK_POSITION = 0x53ACL
    private const val CLUSTER = 0x1F43B675L
    private const val CHAPTERS = 0x1043A770L
    private const val EDITION = 0x45B9L
    private const val EDITION_DEFAULT = 0x45DBL
    private const val ATOM = 0xB6L
    private const val TIME_START = 0x91L
    private const val HIDDEN = 0x98L
    private const val DISPLAY = 0x80L
    private const val STRING = 0x85L
}

/** Intro, recap and credits found from the names a file gives its chapters. */
fun chapterSegments(chapters: List<Chapter>, durationMs: Long): List<SkipSegment> = chapters.mapIndexedNotNull { i, chapter ->
    val name = chapter.title?.lowercase() ?: return@mapIndexedNotNull null
    val kind = when {
        RECAP.containsMatchIn(name) -> SkipSegment.Kind.Recap
        INTRO.containsMatchIn(name) -> SkipSegment.Kind.Intro
        OUTRO.containsMatchIn(name) -> SkipSegment.Kind.Outro
        else -> return@mapIndexedNotNull null
    }
    val end = chapters.getOrNull(i + 1)?.startMs ?: durationMs
    // A long "intro" is a first act, not a title sequence.
    if (end - chapter.startMs !in 1..MAX_SEGMENT_MS) null else SkipSegment(kind, chapter.startMs, end)
}

private val INTRO = Regex("\\b(intro|opening( credits| theme)?|title sequence|op)\\b")
private val RECAP = Regex("\\b(recap|previously)\\b")
private val OUTRO = Regex("\\b(outro|ending|(end |closing )?credits|ed)\\b")
private const val MAX_SEGMENT_MS = 5 * 60_000L
