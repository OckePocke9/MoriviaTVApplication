package com.morivia.tv.data

import org.json.JSONArray
import org.json.JSONObject

/** For one part of a source: values sorted first, values a source must have, and values that hide it. */
data class Pick(
    val preferred: Set<String> = emptySet(),
    val required: Set<String> = emptySet(),
    val excluded: Set<String> = emptySet(),
) {
    val empty: Boolean get() = preferred.isEmpty() && required.isEmpty() && excluded.isEmpty()

    fun toJson(): JSONObject = JSONObject()
        .put("preferred", JSONArray(preferred.toList()))
        .put("required", JSONArray(required.toList()))
        .put("excluded", JSONArray(excluded.toList()))

    companion object {
        fun parse(o: JSONObject?): Pick {
            if (o == null) return Pick()
            fun set(key: String): Set<String> = o.optJSONArray(key)?.let { a -> List(a.length()) { a.optString(it) }.filter { it.isNotBlank() }.toSet() }.orEmpty()
            return Pick(set("preferred"), set("required"), set("excluded"))
        }
    }
}

/** The profile's rules for which sources are listed, in what order, how they read, and how one is started by itself. */
data class SourceRules(
    /** Prefer, require and hide, by [ReleasePart.key]. */
    val picks: Map<String, Pick> = emptyMap(),
    /** Size limits in gigabytes; 0 means no limit. */
    val maxGb: Int = 0,
    val minGb: Int = 0,
    /** Words that hide a source, separated by commas. */
    val excludeWords: String = "",
    val excludePattern: String = "",
    val sort: String = SORT_SOURCE,
    /** How many sources are listed in all, and of each resolution and quality; 0 means all. */
    val maxResults: Int = 0,
    val perResolution: Int = 0,
    val perQuality: Int = 0,
    /** How a source's name and details read; empty keeps the add-on's own text. */
    val nameTemplate: String = "",
    val detailsTemplate: String = "",
    /** Which sources autoplay may pick from. */
    val scope: String = SCOPE_ALL,
    val allowed: Set<String> = emptySet(),
    val tries: Int = 3,
    val startSeconds: Int = 20,
    val reuseLast: Boolean = false,
    val reuseHours: Int = 24,
    val binge: Boolean = true,
    val preloadNext: Boolean = true,
) {
    fun pick(part: ReleasePart): Pick = picks[part.key] ?: Pick()

    fun withPick(part: ReleasePart, value: Pick): SourceRules =
        copy(picks = if (value.empty) picks - part.key else picks + (part.key to value))

    /** True when the source passes the filters. The viewer's own server files always do. */
    fun allows(stream: Stream): Boolean {
        if (stream.server != null) return true
        for (part in ReleasePart.entries) {
            val pick = picks[part.key] ?: continue
            if (pick.required.isEmpty() && pick.excluded.isEmpty()) continue
            val values = valuesOf(part, stream)
            if (part == ReleasePart.Language) {
                // Most releases name no language at all: they are judged only when they name one.
                if (values.isEmpty()) continue
                if (pick.required.isNotEmpty() && MULTI !in values && values.none { it in pick.required }) return false
                if (pick.excluded.isNotEmpty() && values.all { it in pick.excluded }) return false
            } else {
                if (pick.required.isNotEmpty() && values.none { it in pick.required }) return false
                if (values.any { it in pick.excluded }) return false
            }
        }
        // A source that does not say its size is not judged by it.
        stream.bytes?.let { bytes ->
            if (maxGb > 0 && bytes > maxGb * GIGA) return false
            if (minGb > 0 && bytes < minGb * GIGA) return false
        }
        val text = "${stream.name} ${stream.description}"
        if (excludeWords.split(',').any { it.isNotBlank() && text.contains(it.trim(), ignoreCase = true) }) return false
        if (excludePattern.isNotBlank()) {
            val rule = runCatching { Regex(excludePattern, RegexOption.IGNORE_CASE) }.getOrNull()
            if (rule != null && rule.containsMatchIn(text)) return false
        }
        return true
    }

    /** In the chosen order, with preferred values first; the add-on's own order breaks ties. */
    fun <T> sorted(items: List<T>, stream: (T) -> Stream): List<T> {
        val base = when (sort) {
            SORT_QUALITY -> items.sortedWith(
                compareByDescending<T> { stream(it).qualityRank }.thenByDescending { stream(it).bytes ?: 0L },
            )
            SORT_LARGEST -> items.sortedByDescending { stream(it).bytes ?: 0L }
            SORT_SMALLEST -> items.sortedBy { stream(it).bytes ?: Long.MAX_VALUE }
            else -> items
        }
        val orders = ReleasePart.entries.mapNotNull { part ->
            val preferred = picks[part.key]?.preferred?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val known = part.values.filter { it in preferred }
            part to (known + preferred.filter { it !in known }.sorted())
        }
        if (orders.isEmpty()) return base
        fun rank(item: T, part: ReleasePart, order: List<String>): Int =
            valuesOf(part, stream(item)).minOfOrNull { value -> order.indexOf(value).takeIf { it >= 0 } ?: Int.MAX_VALUE } ?: Int.MAX_VALUE
        return base.sortedWith { a, b ->
            for ((part, order) in orders) {
                val c = rank(a, part, order).compareTo(rank(b, part, order))
                if (c != 0) return@sortedWith c
            }
            0
        }
    }

    /** Leaves at most so many sources of each resolution and quality, and so many in all, keeping the order. */
    fun <T> limited(items: List<T>, stream: (T) -> Stream): List<T> {
        if (maxResults == 0 && perResolution == 0 && perQuality == 0) return items
        val byResolution = HashMap<String, Int>()
        val byQuality = HashMap<String, Int>()
        val kept = ArrayList<T>()
        for (item in items) {
            if (maxResults > 0 && kept.size >= maxResults) break
            val s = stream(item)
            if (s.server == null) {
                val r = s.release
                if (perResolution > 0 && (byResolution[r.resolution] ?: 0) >= perResolution) continue
                if (perQuality > 0 && (byQuality[r.quality] ?: 0) >= perQuality) continue
                byResolution[r.resolution] = (byResolution[r.resolution] ?: 0) + 1
                byQuality[r.quality] = (byQuality[r.quality] ?: 0) + 1
            }
            kept.add(item)
        }
        return kept
    }

    /** The source's name line, from the viewer's template; null keeps the add-on's own. */
    fun nameOf(stream: Stream): String? = nameTemplate.takeIf { it.isNotBlank() }?.let { fill(it, stream) }?.takeIf { it.isNotBlank() }

    /** The source's details, from the viewer's template; null keeps the add-on's own. */
    fun detailsOf(stream: Stream): String? = detailsTemplate.takeIf { it.isNotBlank() }?.let { fill(it, stream) }?.takeIf { it.isNotBlank() }

    fun autoplayFrom(stream: Stream): Boolean = when (scope) {
        SCOPE_ADDONS -> !stream.plugin
        SCOPE_PLUGINS -> stream.plugin
        SCOPE_CHOSEN -> stream.addon in allowed
        else -> true
    }

    fun toJson(): String = JSONObject()
        .put("picks", JSONObject().also { o -> picks.forEach { (k, v) -> o.put(k, v.toJson()) } })
        .put("maxGb", maxGb)
        .put("minGb", minGb)
        .put("excludeWords", excludeWords)
        .put("excludePattern", excludePattern)
        .put("sort", sort)
        .put("maxResults", maxResults)
        .put("perResolution", perResolution)
        .put("perQuality", perQuality)
        .put("nameTemplate", nameTemplate)
        .put("detailsTemplate", detailsTemplate)
        .put("scope", scope)
        .put("allowed", JSONArray(allowed))
        .put("tries", tries)
        .put("startSeconds", startSeconds)
        .put("reuseLast", reuseLast)
        .put("reuseHours", reuseHours)
        .put("binge", binge)
        .put("preloadNext", preloadNext)
        .toString()

    companion object {
        const val ANY = "any"
        const val MULTI = "multi"
        const val SORT_SOURCE = "source"
        const val SORT_QUALITY = "quality"
        const val SORT_LARGEST = "largest"
        const val SORT_SMALLEST = "smallest"
        const val SCOPE_ALL = "all"
        const val SCOPE_ADDONS = "addons"
        const val SCOPE_PLUGINS = "plugins"
        const val SCOPE_CHOSEN = "chosen"
        /** The fields a template can hold. */
        val FIELDS = listOf("name", "addon", "resolution", "quality", "visual", "audio", "channels", "encode", "languages", "group", "size")
        private const val GIGA = 1_000_000_000L

        fun valuesOf(part: ReleasePart, stream: Stream): Set<String> {
            val r = stream.release
            return when (part) {
                ReleasePart.Resolution -> setOf(r.resolution)
                ReleasePart.Quality -> setOf(r.quality)
                ReleasePart.Visual -> r.visual
                ReleasePart.Audio -> r.audio
                ReleasePart.Channels -> r.channels
                ReleasePart.Encode -> setOfNotNull(r.encode)
                ReleasePart.Language -> stream.languages
                ReleasePart.Group -> setOfNotNull(r.group)
            }
        }

        private val FIELD = Regex("\\{(\\w+)\\}")
        private val GAPS = Regex("(\\s*[·|•,-]\\s*){2,}|\\s{2,}")

        private fun fill(template: String, stream: Stream): String {
            val r = stream.release
            val text = FIELD.replace(template) { m ->
                when (m.groupValues[1]) {
                    "name" -> stream.name.replace('\n', ' ')
                    "addon" -> stream.addon
                    "resolution" -> r.resolution.takeIf { it != Release.UNKNOWN }.orEmpty()
                    "quality" -> r.quality.takeIf { it != Release.UNKNOWN }.orEmpty()
                    "visual" -> r.visual.joinToString(" ")
                    "audio" -> r.audio.joinToString(" ")
                    "channels" -> r.channels.joinToString(" ")
                    "encode" -> r.encode.orEmpty()
                    "languages" -> stream.languages.joinToString(" ") { it.uppercase() }
                    "group" -> r.group?.uppercase().orEmpty()
                    "size" -> stream.size.orEmpty()
                    else -> m.value
                }
            }
            // Fields a source does not have leave no empty separators behind.
            return text.replace(GAPS) { m -> if (m.value.isBlank()) " " else m.value.trim().take(1).let { " $it " } }
                .trim().trim('·', '|', '•', ',', '-').trim()
        }

        fun parse(json: String?): SourceRules {
            val o = json?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return SourceRules()
            val d = SourceRules()
            fun set(key: String): Set<String> = o.optJSONArray(key)?.let { a -> List(a.length()) { a.optString(it) }.toSet() }.orEmpty()
            val picks = o.optJSONObject("picks")?.let { all ->
                ReleasePart.entries.mapNotNull { part -> Pick.parse(all.optJSONObject(part.key)).takeIf { !it.empty }?.let { part.key to it } }.toMap()
            } ?: oldPicks(set("hiddenQualities"), set("hiddenTypes"), o.optString("language", ANY))
            return SourceRules(
                picks = picks,
                maxGb = o.optInt("maxGb", d.maxGb),
                minGb = o.optInt("minGb", d.minGb),
                excludeWords = o.optString("excludeWords", d.excludeWords),
                excludePattern = o.optString("excludePattern", d.excludePattern),
                sort = o.optString("sort", d.sort),
                maxResults = o.optInt("maxResults", d.maxResults),
                perResolution = o.optInt("perResolution", d.perResolution),
                perQuality = o.optInt("perQuality", d.perQuality),
                nameTemplate = o.optString("nameTemplate", d.nameTemplate),
                detailsTemplate = o.optString("detailsTemplate", d.detailsTemplate),
                scope = o.optString("scope", d.scope),
                allowed = set("allowed"),
                tries = o.optInt("tries", d.tries),
                startSeconds = o.optInt("startSeconds", d.startSeconds),
                reuseLast = o.optBoolean("reuseLast", d.reuseLast),
                reuseHours = o.optInt("reuseHours", d.reuseHours),
                binge = o.optBoolean("binge", d.binge),
                preloadNext = o.optBoolean("preloadNext", d.preloadNext),
            )
        }

        /** Rules saved before build 39 (hidden qualities and kinds, one language) as the new choices. */
        private fun oldPicks(qualities: Set<String>, types: Set<String>, language: String): Map<String, Pick> {
            val resolutions = qualities.flatMap {
                when (it) {
                    "4K" -> listOf("2160p")
                    "1080p" -> listOf("1080p", "1440p")
                    "720p" -> listOf("720p")
                    "480p" -> listOf("576p", "480p", "360p")
                    else -> listOf(Release.UNKNOWN)
                }
            }.toSet()
            val kinds = types.flatMap {
                when (it) {
                    "REMUX" -> listOf("BluRay REMUX")
                    "BluRay" -> listOf("BluRay")
                    "WEB" -> listOf("WEB-DL", "WEBRip")
                    "HDTV" -> listOf("HDTV")
                    "CAM" -> listOf("CAM", "TS", "TC", "SCR")
                    else -> listOf("HDRip", "HC HD-Rip", "DVDRip", Release.UNKNOWN)
                }
            }.toSet()
            return buildMap {
                if (resolutions.isNotEmpty()) put(ReleasePart.Resolution.key, Pick(excluded = resolutions))
                if (kinds.isNotEmpty()) put(ReleasePart.Quality.key, Pick(excluded = kinds))
                if (language != ANY && language.isNotBlank()) put(ReleasePart.Language.key, Pick(required = setOf(language)))
            }
        }
    }
}

/** How each language shows up in release names: words and flags. */
private val LANGUAGE_MARKS: List<Pair<String, Regex>> = listOf(
    "en" to "\\b(eng|english)\\b|🇬🇧|🇺🇸",
    "sv" to "\\b(swe|swedish|svenska|nordic)\\b|🇸🇪",
    "fi" to "\\b(fin|finnish|nordic)\\b|🇫🇮",
    "no" to "\\b(nor|norwegian|nordic)\\b|🇳🇴",
    "da" to "\\b(dan|danish|nordic)\\b|🇩🇰",
    "de" to "\\b(ger|deu|german)\\b|🇩🇪",
    "fr" to "\\b(fre|fra|french|truefrench|vostfr)\\b|🇫🇷",
    "es" to "\\b(spa|spanish|latino|castellano)\\b|🇪🇸|🇲🇽",
    "it" to "\\b(ita|italian)\\b|🇮🇹",
    "nl" to "\\b(dutch|nld)\\b|🇳🇱",
    "pt" to "\\b(por|portuguese|dublado)\\b|🇵🇹|🇧🇷",
    "pl" to "\\b(pol|polish|lektor)\\b|🇵🇱",
    "ru" to "\\b(rus|russian)\\b|🇷🇺",
    "tr" to "\\b(tur|turkish)\\b|🇹🇷",
    "ar" to "\\b(ara|arabic)\\b|🇸🇦",
    "ja" to "\\b(jpn|japanese)\\b|🇯🇵",
    "ko" to "\\b(kor|korean)\\b|🇰🇷",
    "zh" to "\\b(chi|chinese|mandarin)\\b|🇨🇳",
    "hi" to "\\b(hin|hindi)\\b|🇮🇳",
    SourceRules.MULTI to "\\b(multi|dual[ ._-]?audio)\\b",
).map { it.first to Regex(it.second, RegexOption.IGNORE_CASE) }

val Stream.languages: Set<String>
    get() {
        val text = "$name $description".replace('_', ' ')
        return LANGUAGE_MARKS.filter { it.second.containsMatchIn(text) }.map { it.first }.toSet()
    }

private val SIZE_TEXT = Regex("([\\d.,]+)\\s?([GM])", RegexOption.IGNORE_CASE)

/** The file's size, from the add-on's hint or its text. */
val Stream.bytes: Long?
    get() {
        videoSize?.let { return it }
        val match = size?.let { SIZE_TEXT.find(it) } ?: return null
        val number = match.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return null
        return (number * if (match.groupValues[2].equals("G", ignoreCase = true)) 1e9 else 1e6).toLong()
    }

val Stream.qualityRank: Int
    get() = (Release.RESOLUTIONS.size - Release.RESOLUTIONS.indexOf(release.resolution)).takeIf { release.resolution != Release.UNKNOWN } ?: 0

/** The same source across two answers. */
val Stream.identity: String get() = "$addon|${url ?: infoHash ?: externalUrl ?: ytId ?: nzbUrl}|$fileIdx"
