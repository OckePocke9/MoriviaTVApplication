package com.morivia.tv.data

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** One run of bytes inside the disc image. */
data class Extent(val offset: Long, val length: Long)

/** A file inside a disc image: its name, size and where its bytes lie in the image. */
data class DiscFile(val path: String, val size: Long, val extents: List<Extent>)

/**
 * Reads the UDF file system of a Blu-ray (or other UDF) disc image without downloading it: only the few
 * sectors that describe the files are read. Handles UDF 1.02 to 2.60, including the metadata partition
 * Blu-ray discs use. The film is then played straight from the image by reading the bytes of its stream file.
 */
class UdfReader(private val read: (offset: Long, length: Int) -> ByteArray) {

    private class Partition(val number: Int, val start: Long)

    private var blockSize = SECTOR
    private val partitions = mutableListOf<Partition>()
    /** Partition maps in order: the physical partition each refers to, and the metadata file's runs for a metadata map. */
    private val maps = mutableListOf<Pair<Partition, List<Extent>?>>()

    private fun sector(n: Long, count: Int = 1): ByteBuffer =
        ByteBuffer.wrap(read(n * SECTOR, count * SECTOR)).order(ByteOrder.LITTLE_ENDIAN)

    private fun tag(b: ByteBuffer, at: Int = 0): Int = b.getShort(at).toInt() and 0xffff
    private fun u32(b: ByteBuffer, at: Int): Long = b.getInt(at).toLong() and 0xffffffffL
    private fun u16(b: ByteBuffer, at: Int): Int = b.getShort(at).toInt() and 0xffff

    /** Where logical block [lbn] of partition map [ref] lies in the image. */
    private fun position(ref: Int, lbn: Long): Long {
        val (partition, metadata) = maps.getOrNull(ref) ?: error("partition $ref")
        if (metadata == null) return (partition.start + lbn) * blockSize
        // Inside the metadata partition: walk the metadata file's runs.
        var skip = lbn * blockSize
        for (run in metadata) {
            if (skip < run.length) return run.offset + skip
            skip -= run.length
        }
        error("metadata block $lbn")
    }

    private fun block(ref: Int, lbn: Long, bytes: Int = blockSize): ByteBuffer =
        ByteBuffer.wrap(read(position(ref, lbn), bytes)).order(ByteOrder.LITTLE_ENDIAN)

    /** All files in the image, with their paths from the root. */
    fun files(): List<DiscFile> {
        val anchor = sector(ANCHOR)
        check(tag(anchor) == TAG_ANCHOR) { "not UDF" }
        val vdsLength = u32(anchor, 16)
        val vdsStart = u32(anchor, 20)
        val vds = sector(vdsStart, (vdsLength / SECTOR).toInt().coerceIn(1, 64))
        var volume: ByteBuffer? = null
        for (i in 0 until vds.capacity() / SECTOR) {
            val at = i * SECTOR
            when (tag(vds, at)) {
                TAG_PARTITION -> partitions += Partition(u16(vds, at + 22), u32(vds, at + 188))
                TAG_VOLUME -> volume = ByteBuffer.wrap(vds.array(), at, SECTOR).slice().order(ByteOrder.LITTLE_ENDIAN)
                TAG_TERMINATOR -> break
            }
        }
        val lv = checkNotNull(volume) { "no volume" }
        blockSize = lv.getInt(212).takeIf { it in 512..65536 } ?: SECTOR
        val mapCount = lv.getInt(268)
        var at = 440
        val metadataMaps = mutableListOf<Pair<Int, Long>>()
        repeat(mapCount) {
            val type = lv.get(at).toInt() and 0xff
            val length = lv.get(at + 1).toInt() and 0xff
            if (type == 1) {
                val number = u16(lv, at + 4)
                maps += (partitions.first { it.number == number } to null)
            } else {
                val id = String(ByteArray(23) { lv.get(at + 5 + it) }, Charsets.ISO_8859_1).trimEnd('\u0000')
                val number = u16(lv, at + 38)
                val partition = partitions.first { it.number == number }
                if (id.startsWith("*UDF Metadata Partition")) metadataMaps += maps.size to u32(lv, at + 40)
                maps += (partition to null)
            }
            at += length.coerceAtLeast(6)
        }
        // The metadata file is a normal file entry in the physical partition; its runs hold the metadata partition.
        for ((index, location) in metadataMaps) {
            val partition = maps[index].first
            val physical = maps.indexOfFirst { it.first === partition && it.second == null }
            val entry = ByteBuffer.wrap(read((partition.start + location) * blockSize, blockSize)).order(ByteOrder.LITTLE_ENDIAN)
            maps[index] = partition to runs(entry, physical)
        }
        // The file set descriptor, from the volume's contents use.
        val fsdLbn = u32(lv, 252)
        val fsdRef = u16(lv, 256)
        val fsd = block(fsdRef, fsdLbn)
        check(tag(fsd) == TAG_FILE_SET) { "no file set" }
        val rootLbn = u32(fsd, 404)
        val rootRef = u16(fsd, 408)
        val out = mutableListOf<DiscFile>()
        walk(rootRef, rootLbn, "", out, 0)
        return out
    }

    /** The runs of a file entry's data, or for small entries the place its data is kept inside the entry. */
    private fun runs(entry: ByteBuffer, ref: Int, entryAt: Long = -1): List<Extent> {
        val extended = tag(entry) == TAG_EXTENDED_ENTRY
        val eaLength = entry.getInt(if (extended) 208 else 168)
        val adLength = entry.getInt(if (extended) 212 else 172)
        val adStart = (if (extended) 216 else 176) + eaLength
        val kind = u16(entry, 34) and 7
        val size = entry.getLong(56)
        if (kind == AD_EMBEDDED) return listOf(Extent(entryAt + adStart, size))
        val out = mutableListOf<Extent>()
        var at = adStart
        val end = adStart + adLength
        while (at < end) {
            val raw = u32(entry, at)
            val length = raw and 0x3fffffff
            val type = (raw ushr 30).toInt()
            if (length == 0L) break
            val lbn = u32(entry, at + 4)
            val partRef = if (kind == AD_LONG) u16(entry, at + 8) else ref
            // Type 1 and 2 are space set aside but never written; only recorded runs hold data.
            if (type == 0) out += Extent(position(partRef, lbn), length)
            at += if (kind == AD_LONG) 16 else 8
        }
        return out
    }

    private fun walk(ref: Int, lbn: Long, path: String, out: MutableList<DiscFile>, depth: Int) {
        if (depth > 8) return
        val entryAt = position(ref, lbn)
        val entry = ByteBuffer.wrap(read(entryAt, blockSize)).order(ByteOrder.LITTLE_ENDIAN)
        val size = entry.getLong(56)
        val data = runs(entry, ref, entryAt).let { runs ->
            val bytes = java.io.ByteArrayOutputStream()
            runs.forEach { bytes.write(read(it.offset, it.length.toInt().coerceAtMost(MAX_DIRECTORY))) }
            ByteBuffer.wrap(bytes.toByteArray(), 0, size.toInt().coerceAtMost(bytes.size())).slice().order(ByteOrder.LITTLE_ENDIAN)
        }
        var at = 0
        while (at + 38 <= data.capacity()) {
            if (tag(data, at) != TAG_FILE_ID) break
            val characteristics = data.get(at + 18).toInt()
            val nameLength = data.get(at + 19).toInt() and 0xff
            val childLength = data.getInt(at + 20)
            val childLbn = u32(data, at + 24)
            val childRef = u16(data, at + 28)
            val iuLength = u16(data, at + 36)
            val nameAt = at + 38 + iuLength
            val parent = characteristics and 8 != 0
            val directory = characteristics and 2 != 0
            if (!parent && nameLength > 0 && childLength != 0) {
                val name = name(ByteArray(nameLength) { data.get(nameAt + it) })
                val full = if (path.isEmpty()) name else "$path/$name"
                if (directory) {
                    walk(childRef, childLbn, full, out, depth + 1)
                } else {
                    val childAt = position(childRef, childLbn)
                    val child = ByteBuffer.wrap(read(childAt, blockSize)).order(ByteOrder.LITTLE_ENDIAN)
                    out += DiscFile(full, child.getLong(56), runs(child, childRef, childAt))
                }
            }
            at += (38 + iuLength + nameLength + 3) / 4 * 4
        }
    }

    /** A UDF name: 8-bit or 16-bit characters after a byte that says which. */
    private fun name(raw: ByteArray): String = when (raw.firstOrNull()?.toInt()) {
        8 -> String(raw, 1, raw.size - 1, Charsets.ISO_8859_1)
        16 -> String(raw, 1, raw.size - 1, Charsets.UTF_16BE)
        else -> String(raw, Charsets.ISO_8859_1)
    }

    companion object {
        const val SECTOR = 2048
        private const val ANCHOR = 256L
        private const val TAG_PARTITION = 5
        private const val TAG_VOLUME = 6
        private const val TAG_TERMINATOR = 8
        private const val TAG_ANCHOR = 2
        private const val TAG_FILE_SET = 256
        private const val TAG_FILE_ID = 257
        private const val TAG_EXTENDED_ENTRY = 266
        private const val AD_LONG = 1
        private const val AD_EMBEDDED = 3
        private const val MAX_DIRECTORY = 1 shl 20

        /** The film on a Blu-ray image: the largest stream file. Other UDF images give their largest video. */
        fun mainTitle(files: List<DiscFile>): DiscFile? {
            val streams = files.filter { it.path.uppercase().let { p -> "BDMV/STREAM/" in p && p.endsWith(".M2TS") } }
            return streams.maxByOrNull { it.size }
                ?: files.filter { DiscNames.isVideoName(it.path) }.maxByOrNull { it.size }
        }

        fun isDiscImage(url: String): Boolean = url.substringBefore('?').lowercase().endsWith(".iso")
    }
}

private object DiscNames {
    private val VIDEO = setOf("mkv", "mp4", "m2ts", "ts", "vob", "avi", "mov")
    fun isVideoName(path: String) = path.substringAfterLast('.').lowercase() in VIDEO
}
