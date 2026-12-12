package com.morivia.tv.data

/** The parts of a source the viewer can prefer, require or hide, with the values each can have. */
enum class ReleasePart(val key: String) {
    Resolution("resolution"),
    Quality("quality"),
    Visual("visual"),
    Audio("audio"),
    Channels("channels"),
    Encode("encode"),
    Language("language"),
    Group("group"),
    ;

    /** The values offered, best first; release groups and languages are listed elsewhere. */
    val values: List<String>
        get() = when (this) {
            Resolution -> Release.RESOLUTIONS
            Quality -> Release.QUALITIES
            Visual -> Release.VISUAL.map { it.first }
            Audio -> Release.AUDIO.map { it.first }
            Channels -> Release.CHANNELS
            Encode -> Release.ENCODES.map { it.first }
            Language, Group -> emptyList()
        }
}

/** What a source's name and description say about the file, read once per source. */
data class Release(
    val resolution: String,
    val quality: String,
    val visual: Set<String>,
    val audio: Set<String>,
    val channels: Set<String>,
    val encode: String?,
    /** The release group, lower case, or null when the name gives none. */
    val group: String?,
) {
    companion object {
        const val UNKNOWN = "unknown"

        val RESOLUTIONS = listOf("2160p", "1440p", "1080p", "720p", "576p", "480p", "360p", UNKNOWN)
        val QUALITIES = listOf("BluRay REMUX", "BluRay", "WEB-DL", "WEBRip", "HDRip", "HC HD-Rip", "DVDRip", "HDTV", "CAM", "TS", "TC", "SCR", UNKNOWN)
        val CHANNELS = listOf("7.1", "6.1", "5.1", "2.0", "1.0")

        private fun marks(vararg pairs: Pair<String, String>) = pairs.map { it.first to Regex(it.second, RegexOption.IGNORE_CASE) }

        private val RESOLUTION_MARKS = marks(
            "2160p" to "2160p|\\b4k\\b|\\buhd\\b",
            "1440p" to "1440p|\\b2k\\b",
            "1080p" to "1080[pi]|\\bfhd\\b",
            "720p" to "720p",
            "576p" to "576p",
            "480p" to "480p|\\bsd\\b",
            "360p" to "360p",
        )
        private val QUALITY_MARKS = marks(
            "BluRay REMUX" to "remux",
            "BluRay" to "blu-?ray|\\bbd-?rip\\b|\\bbr-?rip\\b|\\bbd(25|50|66|100)?\\b",
            "WEBRip" to "web-?rip",
            "WEB-DL" to "web-?dl|\\bweb\\b",
            "HC HD-Rip" to "\\bhc\\b.*hd-?rip|hd-?rip.*\\bhc\\b",
            "HDRip" to "hd-?rip",
            "DVDRip" to "dvd-?rip|\\bdvd(5|9)?\\b",
            "HDTV" to "hdtv|pdtv",
            "SCR" to "\\b(dvd-?)?scr(eener)?\\b",
            "CAM" to "\\b(hd-?)?cam(-?rip)?\\b",
            "TC" to "\\b(hd-?)?tc\\b|telecine",
            "TS" to "\\b(hd-?)?ts\\b|telesync",
        )
        internal val VISUAL = marks(
            "DV" to "dolby ?vision|\\bdv\\b|\\bdovi\\b",
            "HDR10+" to "hdr10(\\+|plus)",
            "HDR10" to "hdr10(?!\\+|plus)",
            "HDR" to "\\bhdr\\b",
            "10bit" to "10[ -]?bit",
            "IMAX" to "imax",
            "SDR" to "\\bsdr\\b",
            "3D" to "\\b3d\\b",
            "H-SBS" to "\\bh-?sbs\\b|half-?sbs",
            "H-OU" to "\\bh-?ou\\b|half-?ou",
            "AI" to "\\bai\\b|upscaled?",
        )
        internal val AUDIO = marks(
            "Atmos" to "atmos",
            "TrueHD" to "true-?hd",
            "DTS-HD MA" to "dts-?hd[ .-]?ma",
            "DTS:X" to "dts[ :.-]?x\\b",
            "DTS-HD" to "dts-?hd(?![ .-]?ma)",
            "DTS-ES" to "dts-?es",
            "DTS" to "\\bdts\\b(?![ :.-]?(hd|x\\b|es))",
            "DD+" to "\\bdd\\+|\\bddp|e-?ac-?3|dolby digital plus",
            "DD" to "\\bdd(?![p+])\\d?|\\bac-?3\\b|dolby digital(?! plus)",
            "FLAC" to "flac",
            "OPUS" to "\\bopus\\b",
            "AAC" to "\\baac",
            "PCM" to "\\bl?pcm\\b",
        )
        internal val ENCODES = marks(
            "AV1" to "\\bav1\\b",
            "HEVC" to "hevc|[xh][ .]?265",
            "AVC" to "\\bavc\\b|[xh][ .]?264",
            "VP9" to "\\bvp9\\b",
            "MPEG-2" to "mpeg-?2",
            "XviD" to "xvid",
            "DivX" to "divx",
        )
        private val CHANNEL_MARK = Regex("(?<!\\d)([1-7])[ .]([01])(?!\\d)(?!\\s?[GMK]i?B)", RegexOption.IGNORE_CASE)
        private val GROUP_MARK = Regex("-([A-Za-z0-9]{2,15})(?:\\.(?:mkv|mp4|avi|m4v|ts|webm))?\\s*$", RegexOption.IGNORE_CASE)
        /** Ends of names that look like a group but are part of a tag. */
        private val NOT_GROUPS = setOf("dl", "rip", "hd", "ma", "es", "x", "sbs", "ou", "bit", "ray", "web", "dts", "aac", "ac3", "hdr", "dv", "sdr")

        fun of(name: String, description: String): Release {
            val text = "$name $description".replace('_', ' ')
            val audio = AUDIO.filter { it.second.containsMatchIn(text) }.map { it.first }.toSet()
            return Release(
                resolution = RESOLUTION_MARKS.firstOrNull { it.second.containsMatchIn(text) }?.first ?: UNKNOWN,
                quality = QUALITY_MARKS.firstOrNull { it.second.containsMatchIn(text) }?.first ?: UNKNOWN,
                visual = VISUAL.filter { it.second.containsMatchIn(text) }.map { it.first }.toSet(),
                audio = audio,
                channels = CHANNEL_MARK.findAll(text).map { "${it.groupValues[1]}.${it.groupValues[2]}" }.filter { it in CHANNELS }.toSet(),
                encode = ENCODES.firstOrNull { it.second.containsMatchIn(text) }?.first,
                group = groupOf(description) ?: groupOf(name),
            )
        }

        /** The group at the end of a file name: "Title.2160p.WEB-DL.DDP5.1.H.265-FLUX" gives "flux". */
        private fun groupOf(text: String): String? = text.lines().asSequence().map { it.trim() }.filter { it.isNotEmpty() }
            .mapNotNull { line -> GROUP_MARK.find(line)?.groupValues?.get(1)?.lowercase() }
            .firstOrNull { it !in NOT_GROUPS && !it.all(Char::isDigit) }
    }
}
