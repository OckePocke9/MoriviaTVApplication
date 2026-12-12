package com.morivia.tv.data

import android.content.Context
import android.graphics.Typeface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File

/** A subtitle font the viewer sent from their phone. One is kept for the whole TV. */
object SubtitleFont {
    const val MAX_BYTES = 15_000_000

    private var home: File? = null

    /** The family name of the kept font, or null when there is none. */
    var name by mutableStateOf<String?>(null)
        private set

    /** The kept font, ready to draw with. */
    var typeface by mutableStateOf<Typeface?>(null)
        private set

    fun init(context: Context) {
        home = File(context.filesDir, "subtitle-font")
        load()
    }

    /** The folder MPV reads the font from; it holds nothing else. */
    val folder: String? get() = home?.path

    private fun load() {
        val file = home?.let { File(it, FILE) }?.takeIf { it.isFile }
        name = file?.let { runCatching { familyName(it.readBytes()) }.getOrNull() }
        typeface = if (name == null) null else runCatching { Typeface.createFromFile(file) }.getOrNull()
    }

    /** Keeps [bytes] as the font. False when the TV cannot use them. */
    fun save(bytes: ByteArray): Boolean {
        val folder = home ?: return false
        if (familyName(bytes) == null) return false
        folder.mkdirs()
        val temp = File(folder, "$FILE.new")
        return runCatching {
            temp.writeBytes(bytes)
            checkNotNull(Typeface.createFromFile(temp))
            check(temp.renameTo(File(folder, FILE)))
            load()
            name != null
        }.getOrDefault(false).also { temp.delete() }
    }

    fun remove() {
        home?.let { File(it, FILE).delete() }
        load()
    }

    /** The family name written in a TrueType or OpenType file, which MPV asks for. */
    fun familyName(bytes: ByteArray): String? = runCatching {
        fun u16(at: Int) = ((bytes[at].toInt() and 0xFF) shl 8) or (bytes[at + 1].toInt() and 0xFF)
        fun u32(at: Int) = (u16(at).toLong() shl 16) or u16(at + 2).toLong()
        val version = u32(0)
        // TrueType, "OTTO" and the old "true". Collections of several fonts are not taken.
        if (version != 0x00010000L && version != 0x4F54544FL && version != 0x74727565L) return null
        for (table in 0 until u16(4)) {
            val record = 12 + table * 16
            if (u32(record) != 0x6E616D65L) continue // "name"
            val start = u32(record + 8).toInt()
            val strings = start + u16(start + 4)
            var found: String? = null
            for (entry in 0 until u16(start + 2)) {
                val at = start + 6 + entry * 12
                if (u16(at + 6) != 1) continue // The family's name.
                val platform = u16(at)
                val text = String(bytes, strings + u16(at + 10), u16(at + 8), if (platform == 1) Charsets.ISO_8859_1 else Charsets.UTF_16BE).trim()
                if (text.isEmpty()) continue
                // English in the Windows set is what other programs go by.
                if (platform == 3 && u16(at + 4) == 0x409) return text
                if (found == null) found = text
            }
            return found
        }
        null
    }.getOrNull()

    private const val FILE = "font.ttf"
}
