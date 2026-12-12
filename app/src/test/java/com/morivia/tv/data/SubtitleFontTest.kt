package com.morivia.tv.data

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SubtitleFontTest {
    /** A font file with nothing but a name table holding the family name. */
    private fun font(family: String): ByteArray {
        val name = family.toByteArray(Charsets.UTF_16BE)
        val out = ByteArrayOutputStream()
        DataOutputStream(out).apply {
            writeInt(0x00010000); writeShort(1); writeShort(0); writeShort(0); writeShort(0)
            writeInt(0x6E616D65); writeInt(0); writeInt(28); writeInt(18 + name.size)
            writeShort(0); writeShort(1); writeShort(18)
            writeShort(3); writeShort(1); writeShort(0x409); writeShort(1); writeShort(name.size); writeShort(0)
            write(name)
        }
        return out.toByteArray()
    }

    @Test
    fun readsTheFamilyName() = assertEquals("Test Sans", SubtitleFont.familyName(font("Test Sans")))

    @Test
    fun refusesOtherFiles() {
        assertNull(SubtitleFont.familyName("<html></html>".toByteArray()))
        assertNull(SubtitleFont.familyName(ByteArray(2)))
        assertNull(SubtitleFont.familyName(font("Cut").copyOf(30)))
    }
}
