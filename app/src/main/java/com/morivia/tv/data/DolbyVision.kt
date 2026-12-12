package com.morivia.tv.data

import java.nio.ByteBuffer

/** libdovi (MIT, github.com/quietvoid/dovi_tool) through Morivia's small library in native/dovi. */
object DoviNative {
    val available: Boolean by lazy { runCatching { System.loadLibrary("morivia_dovi") }.isSuccess }

    /** One metadata unit rewritten in libdovi's mode, or null when it cannot be read. */
    external fun convert(nal: ByteArray, mode: Int): ByteArray?
}

/** What happens to the Dolby Vision and HDR10+ metadata of one video track. */
data class VideoPlan(
    /** libdovi's mode when the metadata is rewritten to profile 8.1, otherwise null. */
    val convertMode: Int? = null,
    val dropMetadata: Boolean = false,
    val dropEnhancement: Boolean = false,
    val dropHdr10Plus: Boolean = false,
) {
    /** The track is played as plain HEVC: the HDR10 (or SDR) picture without Dolby Vision. */
    val asBaseLayer: Boolean get() = dropMetadata
    val changesNothing: Boolean get() = convertMode == null && !dropMetadata && !dropEnhancement && !dropHdr10Plus
}

object DolbyVision {
    const val AUTO = "auto"
    const val BASE = "base"
    const val CONVERT = "convert"
    const val PASS = "pass"
    const val STRIP = "strip"

    /** libdovi's modes: profile 7 to 8.1, and profile 5 to 8.1. */
    private const val FROM_PROFILE_7 = 2
    private const val FROM_PROFILE_5 = 3

    /** The profile in a codecs name such as "dvhe.07.06". */
    fun profileOf(codecs: String?): Int? {
        val parts = codecs?.split('.') ?: return null
        if (parts.size < 2 || !parts[0].startsWith("dv")) return null
        return parts[1].toIntOrNull()
    }

    /** The same codecs name for profile 8, keeping the level. */
    fun asProfile8(codecs: String): String = codecs.split('.').let { parts ->
        (listOf(parts[0], "08") + parts.drop(2)).joinToString(".")
    }

    /**
     * Decides for a track. [profile] is null for video without Dolby Vision. [tvShows] says the
     * screen handles Dolby Vision, [decodes7] and [decodes8] what the device's decoders take.
     */
    fun plan(
        profile: Int?,
        choice: String,
        convert5: Boolean,
        dropHdr10Plus: Boolean,
        tvShows: Boolean,
        decodes7: Boolean,
        decodes8: Boolean,
        canConvert: Boolean,
    ): VideoPlan {
        val base = VideoPlan(dropMetadata = true, dropEnhancement = true)
        val to81 = VideoPlan(convertMode = FROM_PROFILE_7, dropEnhancement = true)
        val dv = when (profile) {
            null -> VideoPlan()
            // Profile 5 has no picture to fall back on, so it is only changed when asked.
            5 -> when {
                choice == STRIP -> base
                convert5 && canConvert && choice != PASS -> VideoPlan(convertMode = FROM_PROFILE_5)
                else -> VideoPlan()
            }
            // Profiles built on H.264 and AV1 are left to the decoder.
            4, 7, 8 -> when (choice) {
                PASS -> VideoPlan()
                BASE, STRIP -> base
                CONVERT -> if (profile != 7) VideoPlan() else if (canConvert) to81 else base
                else -> when {
                    profile == 7 && tvShows && decodes7 -> VideoPlan()
                    profile == 7 && tvShows && decodes8 && canConvert -> to81
                    profile == 8 && tvShows && decodes8 -> VideoPlan()
                    else -> base
                }
            }
            else -> VideoPlan()
        }
        return dv.copy(dropHdr10Plus = dropHdr10Plus)
    }
}

/**
 * Rewrites one HEVC access unit (start codes between the units) where it lies in the decoder's
 * buffer. Dolby Vision keeps its metadata in units of type 62 and a second layer in type 63;
 * HDR10+ is a message in a prefix SEI unit, type 39.
 */
class HevcRewriter(private val convert: (ByteArray, Int) -> ByteArray?) {
    private var source = ByteArray(0)
    private var result = ByteArray(0)

    /** Changes [data] from position 0 to its limit. Leaves it alone when there is nothing to do. */
    fun rewrite(data: ByteBuffer, plan: VideoPlan) {
        val length = data.limit()
        if (length < 5 || plan.changesNothing) return
        if (source.size < length) {
            source = ByteArray(length + length / 4)
            result = ByteArray(source.size + 4096)
        }
        data.duplicate().apply { position(0) }.get(source, 0, length)
        var written = 0
        var changed = false
        var start = nextStart(0, length)
        if (start != 0) return
        while (start < length) {
            val header = headerAt(start)
            val end = nextStart(header, length)
            if (header >= end) return
            val type = (source[header].toInt() and 0x7E) shr 1
            val drop = when (type) {
                METADATA -> plan.dropMetadata
                ENHANCEMENT -> plan.dropEnhancement
                PREFIX_SEI -> plan.dropHdr10Plus && onlyHdr10Plus(header + 2, end)
                else -> false
            }
            val mode = plan.convertMode
            val rewritten = if (!drop && type == METADATA && mode != null) {
                var last = end
                while (last > header && source[last - 1] == 0.toByte()) last--
                convert(source.copyOfRange(header, last), mode)
            } else {
                null
            }
            when {
                drop -> changed = true
                rewritten != null -> {
                    changed = true
                    if (written + 4 + rewritten.size > result.size) return
                    result[written] = 0
                    result[written + 1] = 0
                    result[written + 2] = 0
                    result[written + 3] = 1
                    rewritten.copyInto(result, written + 4)
                    written += 4 + rewritten.size
                }
                else -> {
                    if (written + end - start > result.size) return
                    source.copyInto(result, written, start, end)
                    written += end - start
                }
            }
            start = end
        }
        if (!changed || written > data.capacity()) return
        data.clear()
        data.put(result, 0, written)
        data.flip()
    }

    /** Where the next start code at or after [from] begins, counting a leading zero, or [length]. */
    private fun nextStart(from: Int, length: Int): Int {
        var i = from
        while (i + 2 < length) {
            if (source[i + 2] > 1 || source[i + 2] < 0) {
                i += 3
            } else if (source[i + 2] == 1.toByte() && source[i] == 0.toByte() && source[i + 1] == 0.toByte()) {
                return if (i > from && source[i - 1] == 0.toByte()) i - 1 else i
            } else {
                i++
            }
        }
        return length
    }

    private fun headerAt(start: Int): Int = if (source[start + 2] == 1.toByte()) start + 3 else start + 4

    /** True for an SEI unit whose one message is HDR10+ (ITU-T T.35, Samsung, application 4). */
    private fun onlyHdr10Plus(from: Int, end: Int): Boolean {
        var i = from
        var type = 0
        while (i < end && source[i] == 0xFF.toByte()) { type += 255; i++ }
        if (i >= end) return false
        type += source[i++].toInt() and 0xFF
        if (type != USER_DATA_T35) return false
        var size = 0
        while (i < end && source[i] == 0xFF.toByte()) { size += 255; i++ }
        if (i >= end) return false
        size += source[i++].toInt() and 0xFF
        if (size < HDR10_PLUS.size || i + HDR10_PLUS.size > end) return false
        if (HDR10_PLUS.indices.any { source[i + it] != HDR10_PLUS[it] }) return false
        // Walk the message, not counting the bytes that only guard against false start codes.
        var zeros = 0
        var left = size
        while (left > 0 && i < end) {
            val byte = source[i++].toInt()
            if (zeros >= 2 && byte == 3) {
                zeros = 0
                continue
            }
            zeros = if (byte == 0) zeros + 1 else 0
            left--
        }
        return left == 0 && i < end && source[i] == 0x80.toByte()
    }

    private companion object {
        const val PREFIX_SEI = 39
        const val METADATA = 62
        const val ENHANCEMENT = 63
        const val USER_DATA_T35 = 4
        val HDR10_PLUS = byteArrayOf(0xB5.toByte(), 0x00, 0x3C, 0x00, 0x01, 0x04)
    }
}
