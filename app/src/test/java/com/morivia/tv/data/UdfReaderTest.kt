package com.morivia.tv.data

import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Builds a tiny Blu-ray-style UDF 2.50 image (with a metadata partition) and reads it back. */
class UdfReaderTest {
    private val s = UdfReader.SECTOR
    private val image = ByteBuffer.allocate(400 * s).order(ByteOrder.LITTLE_ENDIAN)

    private fun at(sector: Int) = sector * s
    private fun tag(sector: Int, id: Int) { image.putShort(at(sector), id.toShort()) }

    private fun fid(name: String, directory: Boolean, lbn: Int): ByteArray {
        val raw = byteArrayOf(8) + name.toByteArray(Charsets.ISO_8859_1)
        val size = (38 + raw.size + 3) / 4 * 4
        val b = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
        b.putShort(0, 257)
        b.put(18, if (directory) 2 else 0)
        b.put(19, raw.size.toByte())
        b.putInt(20, s)
        b.putInt(24, lbn)
        b.putShort(28, 1)
        raw.forEachIndexed { i, v -> b.put(38 + i, v) }
        return b.array()
    }

    /** A file entry whose data (directory records) is kept inside it. */
    private fun directory(sector: Int, records: ByteArray) {
        tag(sector, 261)
        image.putShort(at(sector) + 34, 3)
        image.putLong(at(sector) + 56, records.size.toLong())
        image.putInt(at(sector) + 172, records.size)
        records.forEachIndexed { i, v -> image.put(at(sector) + 176 + i, v) }
    }

    /** A file entry (in the metadata partition) with long runs into the physical partition, which starts at sector 300. */
    private fun file(sector: Int, size: Long, runs: List<Pair<Int, Int>>) {
        tag(sector, 261)
        image.putShort(at(sector) + 34, 1)
        image.putLong(at(sector) + 56, size)
        image.putInt(at(sector) + 172, runs.size * 16)
        runs.forEachIndexed { i, (length, lbn) ->
            image.putInt(at(sector) + 176 + i * 16, length)
            image.putInt(at(sector) + 180 + i * 16, lbn)
            image.putShort(at(sector) + 184 + i * 16, 0)
        }
    }

    private fun build() {
        tag(256, 2)
        image.putInt(at(256) + 16, 4 * s)
        image.putInt(at(256) + 20, 32)
        tag(32, 5)
        image.putShort(at(32) + 22, 0)
        image.putInt(at(32) + 188, 300)
        tag(33, 6)
        val lv = at(33)
        image.putInt(lv + 212, s)
        image.putInt(lv + 252, 0)
        image.putShort(lv + 256, 1)
        image.putInt(lv + 268, 2)
        image.put(lv + 440, 1); image.put(lv + 441, 6); image.putShort(lv + 444, 0)
        val m = lv + 446
        image.put(m, 2); image.put(m + 1, 64)
        "*UDF Metadata Partition".toByteArray().forEachIndexed { i, v -> image.put(m + 5 + i, v) }
        image.putShort(m + 38, 0)
        image.putInt(m + 40, 0)
        tag(34, 8)
        // The metadata file (physical block 0) holds metadata blocks 0..5 at physical blocks 1..6.
        tag(300, 266)
        image.putLong(at(300) + 56, 6L * s)
        image.putInt(at(300) + 212, 8)
        image.putInt(at(300) + 216, 6 * s)
        image.putInt(at(300) + 220, 1)
        // Metadata block 0: the file set, whose root is metadata block 1.
        tag(301, 256)
        image.putInt(at(301) + 404, 1)
        image.putShort(at(301) + 408, 1)
        directory(302, fid("BDMV", true, 2))
        directory(303, fid("STREAM", true, 3))
        directory(304, fid("00000.m2ts", false, 4) + fid("00001.m2ts", false, 5))
        file(305, 2048, listOf(2048 to 10))
        file(306, 6144, listOf(4096 to 20, 2048 to 30))
    }

    @Test
    fun findsTheFilmInsideABluRayImage() {
        build()
        val bytes = image.array()
        val reader = UdfReader { offset, length -> bytes.copyOfRange(offset.toInt(), offset.toInt() + length) }
        val files = reader.files()
        assertEquals(listOf("BDMV/STREAM/00000.m2ts", "BDMV/STREAM/00001.m2ts"), files.map { it.path })
        val film = UdfReader.mainTitle(files)!!
        assertEquals("BDMV/STREAM/00001.m2ts", film.path)
        assertEquals(6144L, film.size)
        assertEquals(listOf(Extent(320L * s, 4096), Extent(330L * s, 2048)), film.extents)
    }

    @Test
    fun knowsDiscImages() {
        assertEquals(true, UdfReader.isDiscImage("https://x.test/Movie.2026.BluRay.ISO?token=1"))
        assertEquals(false, UdfReader.isDiscImage("https://x.test/movie.mkv"))
    }
}
