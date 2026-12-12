package com.morivia.tv.data

import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DolbyVisionTest {
    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    private val slice = bytes(0, 0, 0, 1, 0x26, 0x01, 0xAF, 0x11, 0x00, 0x00, 0x03, 0x01, 0x22)
    private val metadata = bytes(0, 0, 0, 1, 0x7C, 0x01, 0x19, 0x08, 0x09, 0x80)
    private val enhancement = bytes(0, 0, 1, 0x7E, 0x01, 0x02, 0x01, 0x55, 0x66)
    private val hdr10Plus = bytes(0, 0, 0, 1, 0x4E, 0x01, 0x04, 0x08, 0xB5, 0x00, 0x3C, 0x00, 0x01, 0x04, 0x01, 0x40, 0x80)
    private val otherSei = bytes(0, 0, 0, 1, 0x4E, 0x01, 0x90, 0x04, 0x03, 0xE8, 0x00, 0x32, 0x80)

    private fun run(plan: VideoPlan, vararg units: ByteArray, convert: (ByteArray, Int) -> ByteArray? = { _, _ -> null }): ByteArray {
        val input = units.fold(ByteArray(0)) { all, unit -> all + unit }
        val buffer = ByteBuffer.allocateDirect(input.size + 64)
        buffer.put(input)
        buffer.flip()
        HevcRewriter(convert).rewrite(buffer, plan)
        assertEquals(0, buffer.position())
        return ByteArray(buffer.limit()).also { buffer.duplicate().get(it) }
    }

    @Test
    fun baseLayerKeepsOnlyThePicture() {
        val plan = VideoPlan(dropMetadata = true, dropEnhancement = true)
        assertArrayEquals(slice + otherSei, run(plan, slice, otherSei, enhancement, metadata))
    }

    @Test
    fun hdr10PlusAloneIsRemoved() {
        val plan = VideoPlan(dropHdr10Plus = true)
        assertArrayEquals(otherSei + slice, run(plan, otherSei, hdr10Plus, slice))
    }

    @Test
    fun convertedMetadataTakesTheOldPlace() {
        val rewritten = bytes(0x7C, 0x01, 0x19, 0x77, 0x80)
        var seen: ByteArray? = null
        val out = run(VideoPlan(convertMode = 2, dropEnhancement = true), slice, enhancement, metadata) { nal, mode ->
            seen = nal
            assertEquals(2, mode)
            rewritten
        }
        assertArrayEquals(metadata.copyOfRange(4, metadata.size), seen)
        assertArrayEquals(slice + bytes(0, 0, 0, 1) + rewritten, out)
    }

    @Test
    fun unreadableMetadataStays() {
        assertArrayEquals(slice + metadata, run(VideoPlan(convertMode = 2), slice, metadata))
    }

    @Test
    fun otherDataIsLeftAlone() {
        val noStartCode = bytes(1, 2, 3, 4, 5, 6, 7, 8)
        assertArrayEquals(noStartCode, run(VideoPlan(dropMetadata = true), noStartCode))
    }

    @Test
    fun profilesAndDecisions() {
        assertEquals(7, DolbyVision.profileOf("dvhe.07.06"))
        assertEquals("dvhe.08.06", DolbyVision.asProfile8("dvhe.07.06"))
        assertNull(DolbyVision.profileOf("hvc1.2.4.L153"))
        fun plan(profile: Int?, choice: String = DolbyVision.AUTO, tv: Boolean, d7: Boolean = false, d8: Boolean = false, five: Boolean = false) =
            DolbyVision.plan(profile, choice, five, false, tv, d7, d8, true)
        assertEquals(true, plan(7, tv = false).asBaseLayer)
        assertEquals(2, plan(7, tv = true, d8 = true).convertMode)
        assertEquals(true, plan(7, tv = true, d7 = true).changesNothing)
        assertEquals(true, plan(8, tv = true, d8 = true).changesNothing)
        assertEquals(true, plan(8, tv = false).asBaseLayer)
        assertEquals(true, plan(5, tv = false).changesNothing)
        assertEquals(3, plan(5, tv = true, five = true).convertMode)
        assertEquals(true, plan(5, DolbyVision.STRIP, tv = true).asBaseLayer)
        assertEquals(true, plan(7, DolbyVision.PASS, tv = false).changesNothing)
        assertEquals(true, plan(null, tv = false).changesNothing)
    }
}
