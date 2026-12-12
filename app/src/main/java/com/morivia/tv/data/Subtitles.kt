package com.morivia.tv.data

import androidx.media3.common.MimeTypes
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import org.json.JSONObject
import java.util.Locale

/** A subtitle file an add-on offers for a movie or an episode. */
data class AddonSubtitle(val id: String, val url: String, val lang: String, val addon: String) {
    /** The file type, read from the address; add-on subtitles without an ending are SubRip. */
    val mimeType: String
        get() {
            val path = url.substringBefore('?').lowercase(Locale.ROOT)
            return when {
                path.endsWith(".vtt") -> MimeTypes.TEXT_VTT
                path.endsWith(".ass") || path.endsWith(".ssa") -> MimeTypes.TEXT_SSA
                path.endsWith(".ttml") || path.endsWith(".dfxp") -> MimeTypes.APPLICATION_TTML
                else -> MimeTypes.APPLICATION_SUBRIP
            }
        }

    companion object {
        fun parse(s: JSONObject, addon: String, index: Int): AddonSubtitle? {
            val url = s.optString("url").takeIf { it.startsWith("http") } ?: return null
            return AddonSubtitle(
                id = s.optString("id").ifBlank { "$addon-$index" },
                url = url,
                lang = s.optString("lang").ifBlank { "und" },
                addon = addon,
            )
        }
    }
}

/**
 * Add-on subtitles made ready for both players: files packed in a ZIP are unpacked, and files in the profile's
 * subtitle languages that were saved in an older code page (common for Polish, Czech, Russian, Greek and more)
 * are turned into UTF-8, so their letters show right.
 */
object SubtitleArchives {
    private val endings = listOf(".srt", ".vtt", ".ass", ".ssa", ".ttml", ".dfxp")

    private fun packed(sub: AddonSubtitle): Boolean = sub.url.substringBefore('?').lowercase(Locale.ROOT).endsWith(".zip")

    /**
     * The list with every ZIP file swapped for the subtitle inside it (a file that cannot be read is left out), and
     * the first few files in [languages] saved again as UTF-8 when they were not.
     */
    suspend fun unpack(
        context: android.content.Context,
        list: List<AddonSubtitle>,
        languages: List<String> = wantedLanguages(),
    ): List<AddonSubtitle> {
        val recode = list.filter { sub -> !packed(sub) && languages.any { Languages.matches(sub.lang, it) } }.take(MAX_RECODED).toSet()
        if (list.none(::packed) && recode.isEmpty()) return list
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val folder = java.io.File(context.cacheDir, "subtitles").apply { mkdirs() }
            list.map { sub ->
                async {
                    when {
                        packed(sub) -> runCatching { unpackOne(sub, folder) }.getOrNull()
                        sub in recode -> runCatching { recodeOne(sub, folder) }.getOrNull() ?: sub
                        else -> sub
                    }
                }
            }.awaitAll().filterNotNull()
        }
    }

    /** The profile's subtitle languages as codes. */
    private fun wantedLanguages(): List<String> {
        val s = com.morivia.tv.AppGraph.settings
        return listOf(s.subtitleLanguage, s.secondSubtitleLanguage).mapNotNull {
            when (it) {
                ProfileSettings.LANGUAGE_OFF, ProfileSettings.LANGUAGE_AUTO -> null
                ProfileSettings.LANGUAGE_DEVICE -> Locale.getDefault().language
                else -> it
            }
        }
    }

    /** A plain subtitle file: kept at its address when it is UTF-8 already, else saved again as UTF-8. */
    private fun recodeOne(sub: AddonSubtitle, folder: java.io.File): AddonSubtitle? {
        val request = okhttp3.Request.Builder().url(sub.url).header("User-Agent", MoriviaHttp.USER_AGENT).build()
        val bytes = MoriviaHttp.client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            val out = java.io.ByteArrayOutputStream()
            copyAtMost(checkNotNull(response.body).byteStream(), out, MAX_BYTES)
            out.toByteArray()
        }
        val text = SubtitleText.decode(bytes, sub.lang) ?: return null
        val ending = sub.url.substringBefore('?').substringAfterLast('.', "srt").lowercase(Locale.ROOT).takeIf { ".$it" in endings } ?: "srt"
        val file = java.io.File(folder, "${sub.url.hashCode().toUInt()}-utf8.$ending")
        file.writeText(text, Charsets.UTF_8)
        return sub.copy(url = android.net.Uri.fromFile(file).toString())
    }

    private fun unpackOne(sub: AddonSubtitle, folder: java.io.File): AddonSubtitle? {
        val request = okhttp3.Request.Builder().url(sub.url).header("User-Agent", MoriviaHttp.USER_AGENT).build()
        MoriviaHttp.client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            java.util.zip.ZipInputStream(checkNotNull(response.body).byteStream()).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: return null
                    val name = entry.name.lowercase(Locale.ROOT)
                    val ending = endings.firstOrNull { name.endsWith(it) }
                    if (entry.isDirectory || ending == null) continue
                    val file = java.io.File(folder, "${sub.url.hashCode().toUInt()}$ending")
                    // A subtitle is small; anything far larger is not one.
                    file.outputStream().use { out -> copyAtMost(zip, out, MAX_BYTES) }
                    SubtitleText.decode(file.readBytes(), sub.lang)?.let { file.writeText(it, Charsets.UTF_8) }
                    return sub.copy(url = android.net.Uri.fromFile(file).toString())
                }
            }
        }
    }

    private fun copyAtMost(input: java.io.InputStream, out: java.io.OutputStream, limit: Long) {
        val buffer = ByteArray(16 * 1024)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) return
            total += read
            check(total <= limit)
            out.write(buffer, 0, read)
        }
    }

    private const val MAX_BYTES = 8L * 1024 * 1024
    private const val MAX_RECODED = 6
}

/** Reads subtitle text that may not be UTF-8. */
object SubtitleText {
    /**
     * The text, when [bytes] are not UTF-8 (nor UTF-16 with a byte-order mark) and so need saving again; null when
     * they can be read as they are. The code page is the one most used for the subtitle's language.
     */
    fun decode(bytes: ByteArray, language: String): String? {
        if (bytes.size >= 2 && ((bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) || (bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()))) return null
        if (isUtf8(bytes)) return null
        val charset = runCatching { java.nio.charset.Charset.forName(codePage(language)) }.getOrNull() ?: Charsets.ISO_8859_1
        return String(bytes, charset)
    }

    fun isUtf8(bytes: ByteArray): Boolean = runCatching {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
            .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
            .decode(java.nio.ByteBuffer.wrap(bytes))
    }.isSuccess

    fun codePage(language: String): String {
        fun any(vararg codes: String) = codes.any { Languages.matches(language, it) }
        return when {
            any("pl", "cs", "sk", "hu", "hr", "sl", "ro", "bs", "sq", "sr") -> "windows-1250"
            any("ru", "uk", "bg", "mk", "be") -> "windows-1251"
            any("el") -> "windows-1253"
            any("tr", "az") -> "windows-1254"
            any("he", "yi") -> "windows-1255"
            any("ar", "fa", "ur") -> "windows-1256"
            any("lt", "lv", "et") -> "windows-1257"
            any("vi") -> "windows-1258"
            any("th") -> "x-windows-874"
            any("zh") -> "GBK"
            any("ja") -> "Shift_JIS"
            any("ko") -> "EUC-KR"
            else -> "windows-1252"
        }
    }
}

/** Only the add-on subtitles in the profile's subtitle languages, when the viewer has asked for that. */
fun preferredSubtitles(list: List<AddonSubtitle>, settings: ProfileSettings): List<AddonSubtitle> {
    if (!settings.subtitlesPreferredOnly) return list
    fun code(choice: String): String? = when (choice) {
        ProfileSettings.LANGUAGE_OFF, ProfileSettings.LANGUAGE_AUTO -> null
        ProfileSettings.LANGUAGE_DEVICE -> Locale.getDefault().language
        else -> choice
    }
    val wanted = listOfNotNull(code(settings.subtitleLanguage), code(settings.secondSubtitleLanguage))
    if (wanted.isEmpty()) return list
    return list.filter { sub -> wanted.any { Languages.matches(sub.lang, it) } }
}

/** Language names for codes such as "swe", "sv", "pob" or "pt-BR", in the device's language. */
object Languages {
    private val special = mapOf(
        "pob" to "pt-BR", "pb" to "pt-BR", "ze" to "zh", "zht" to "zh-TW", "zhe" to "zh", "spn" to "es", "scc" to "sr",
        // The older three-letter codes many video files use, which name the same languages as the newer ones.
        "ger" to "de", "fre" to "fr", "dut" to "nl", "cze" to "cs", "gre" to "el", "chi" to "zh", "rum" to "ro",
        "slo" to "sk", "ice" to "is", "per" to "fa", "alb" to "sq", "arm" to "hy", "baq" to "eu", "bur" to "my",
        "geo" to "ka", "mac" to "mk", "may" to "ms", "mao" to "mi", "tib" to "bo", "wel" to "cy",
    )

    fun name(code: String?, unknown: String): String {
        val raw = code?.trim().orEmpty()
        if (raw.isEmpty() || raw.equals("und", true) || raw.equals("unk", true)) return unknown
        val tag = special[raw.lowercase(Locale.ROOT)] ?: raw
        val locale = Locale.forLanguageTag(tag.replace('_', '-'))
        val language = locale.getDisplayLanguage(Locale.getDefault())
        if (language.isBlank() || language.equals(tag, true)) return raw
        val country = locale.getDisplayCountry(Locale.getDefault())
        val full = if (country.isNotBlank()) "$language ($country)" else language
        return full.replaceFirstChar { it.titlecase(Locale.getDefault()) }
    }

    /** No language is stated, as on many home-made files. */
    fun unstated(code: String?): Boolean {
        val raw = code?.trim().orEmpty()
        return raw.isEmpty() || raw.equals("und", true) || raw.equals("unk", true)
    }

    /** True when the code means the same language as the device language or the given ISO code. */
    fun matches(code: String?, wanted: String): Boolean {
        val raw = code?.trim().orEmpty()
        if (raw.isEmpty()) return false
        val a = threeLetters(raw)
        return a.isNotEmpty() && a.equals(threeLetters(wanted.trim()), ignoreCase = true)
    }

    private fun threeLetters(code: String): String =
        runCatching { Locale.forLanguageTag((special[code.lowercase(Locale.ROOT)] ?: code).replace('_', '-')).isO3Language }.getOrDefault(code)

    /** Two tracks' codes mean the same language, or neither track states one. */
    fun same(a: String?, b: String?): Boolean = if (unstated(a) || unstated(b)) unstated(a) && unstated(b) else matches(a, b.orEmpty())
}

/**
 * One of a video's own subtitle tracks, told so that the other player finds the same one: its language, whether it
 * is made of pictures (as on discs) or of text, and which of the tracks alike it is, counted from 0.
 */
data class SubtitlePick(val language: String?, val picture: Boolean, val number: Int) {
    /** Where the track is among a video's own subtitle tracks, each given as its language and whether it is pictures. */
    fun among(tracks: List<Pair<String?, Boolean>>): Int? {
        val alike = tracks.indices.filter { tracks[it].second == picture && Languages.same(tracks[it].first, language) }
        return alike.getOrNull(number) ?: alike.firstOrNull()
    }

    companion object {
        /** The track at [chosen] among a video's own subtitle tracks. */
        fun of(tracks: List<Pair<String?, Boolean>>, chosen: Int): SubtitlePick? {
            val (language, picture) = tracks.getOrNull(chosen) ?: return null
            val before = (0 until chosen).count { tracks[it].second == picture && Languages.same(tracks[it].first, language) }
            return SubtitlePick(language, picture, before)
        }
    }
}
