import Foundation

/// A word or tag in a release name, and how to find it. Port of the marks in `ReleaseInfo.kt`.
struct ReleaseMark {
    let value: String
    let regex: NSRegularExpression

    init(_ value: String, _ pattern: String) {
        self.value = value
        // The patterns are fixed in the app; one that does not compile simply never matches.
        self.regex = compiledRegex(pattern)
    }

    func found(in text: String) -> Bool { releaseFound(regex, text) }
}

/// A pattern that never matches, for a pattern that does not compile.
private let neverMatch: NSRegularExpression = try! NSRegularExpression(pattern: "(?!)")

/// [pattern] compiled, ignoring case; one that does not compile simply never matches.
func compiledRegex(_ pattern: String, ignoreCase: Bool = true) -> NSRegularExpression {
    let options: NSRegularExpression.Options = ignoreCase ? [.caseInsensitive] : []
    return (try? NSRegularExpression(pattern: pattern, options: options)) ?? neverMatch
}

/// True when [regex] matches somewhere in [text].
func releaseFound(_ regex: NSRegularExpression, _ text: String) -> Bool {
    let range = NSRange(text.startIndex..., in: text)
    return regex.firstMatch(in: text, options: [], range: range) != nil
}

/// The parts of a source the viewer can prefer, require or hide, with the values each can have.
enum ReleasePart: String, CaseIterable, Sendable {
    case resolution, quality, visual, audio, channels, encode, language, group

    var key: String { rawValue }

    /// The values offered, best first; release groups and languages are listed elsewhere.
    var values: [String] {
        switch self {
        case .resolution: return Release.resolutions
        case .quality: return Release.qualities
        case .visual: return Release.visualMarks.map { $0.value }
        case .audio: return Release.audioMarks.map { $0.value }
        case .channels: return Release.channelValues
        case .encode: return Release.encodeMarks.map { $0.value }
        case .language, .group: return []
        }
    }
}

/// What a source's name and description say about the file.
struct Release: Equatable, Sendable {
    let resolution: String
    let quality: String
    let visual: Set<String>
    let audio: Set<String>
    let channels: Set<String>
    let encode: String?
    /// The release group, lower case, or nil when the name gives none.
    let group: String?

    static let unknown = "unknown"
    static let resolutions: [String] = ["2160p", "1440p", "1080p", "720p", "576p", "480p", "360p", unknown]
    static let qualities: [String] = ["BluRay REMUX", "BluRay", "WEB-DL", "WEBRip", "HDRip", "HC HD-Rip", "DVDRip", "HDTV",
                                      "CAM", "TS", "TC", "SCR", unknown]
    static let channelValues: [String] = ["7.1", "6.1", "5.1", "2.0", "1.0"]

    static let resolutionMarks: [ReleaseMark] = [
        ReleaseMark("2160p", #"2160p|\b4k\b|\buhd\b"#),
        ReleaseMark("1440p", #"1440p|\b2k\b"#),
        ReleaseMark("1080p", #"1080[pi]|\bfhd\b"#),
        ReleaseMark("720p", #"720p"#),
        ReleaseMark("576p", #"576p"#),
        ReleaseMark("480p", #"480p|\bsd\b"#),
        ReleaseMark("360p", #"360p"#),
    ]
    static let qualityMarks: [ReleaseMark] = [
        ReleaseMark("BluRay REMUX", #"remux"#),
        ReleaseMark("BluRay", #"blu-?ray|\bbd-?rip\b|\bbr-?rip\b|\bbd(25|50|66|100)?\b"#),
        ReleaseMark("WEBRip", #"web-?rip"#),
        ReleaseMark("WEB-DL", #"web-?dl|\bweb\b"#),
        ReleaseMark("HC HD-Rip", #"\bhc\b.*hd-?rip|hd-?rip.*\bhc\b"#),
        ReleaseMark("HDRip", #"hd-?rip"#),
        ReleaseMark("DVDRip", #"dvd-?rip|\bdvd(5|9)?\b"#),
        ReleaseMark("HDTV", #"hdtv|pdtv"#),
        ReleaseMark("SCR", #"\b(dvd-?)?scr(eener)?\b"#),
        ReleaseMark("CAM", #"\b(hd-?)?cam(-?rip)?\b"#),
        ReleaseMark("TC", #"\b(hd-?)?tc\b|telecine"#),
        ReleaseMark("TS", #"\b(hd-?)?ts\b|telesync"#),
    ]
    static let visualMarks: [ReleaseMark] = [
        ReleaseMark("DV", #"dolby ?vision|\bdv\b|\bdovi\b"#),
        ReleaseMark("HDR10+", #"hdr10(\+|plus)"#),
        ReleaseMark("HDR10", #"hdr10(?!\+|plus)"#),
        ReleaseMark("HDR", #"\bhdr\b"#),
        ReleaseMark("10bit", #"10[ -]?bit"#),
        ReleaseMark("IMAX", #"imax"#),
        ReleaseMark("SDR", #"\bsdr\b"#),
        ReleaseMark("3D", #"\b3d\b"#),
        ReleaseMark("H-SBS", #"\bh-?sbs\b|half-?sbs"#),
        ReleaseMark("H-OU", #"\bh-?ou\b|half-?ou"#),
        ReleaseMark("AI", #"\bai\b|upscaled?"#),
    ]
    static let audioMarks: [ReleaseMark] = [
        ReleaseMark("Atmos", #"atmos"#),
        ReleaseMark("TrueHD", #"true-?hd"#),
        ReleaseMark("DTS-HD MA", #"dts-?hd[ .-]?ma"#),
        ReleaseMark("DTS:X", #"dts[ :.-]?x\b"#),
        ReleaseMark("DTS-HD", #"dts-?hd(?![ .-]?ma)"#),
        ReleaseMark("DTS-ES", #"dts-?es"#),
        ReleaseMark("DTS", #"\bdts\b(?![ :.-]?(hd|x\b|es))"#),
        ReleaseMark("DD+", #"\bdd\+|\bddp|e-?ac-?3|dolby digital plus"#),
        ReleaseMark("DD", #"\bdd(?![p+])\d?|\bac-?3\b|dolby digital(?! plus)"#),
        ReleaseMark("FLAC", #"flac"#),
        ReleaseMark("OPUS", #"\bopus\b"#),
        ReleaseMark("AAC", #"\baac"#),
        ReleaseMark("PCM", #"\bl?pcm\b"#),
    ]
    static let encodeMarks: [ReleaseMark] = [
        ReleaseMark("AV1", #"\bav1\b"#),
        ReleaseMark("HEVC", #"hevc|[xh][ .]?265"#),
        ReleaseMark("AVC", #"\bavc\b|[xh][ .]?264"#),
        ReleaseMark("VP9", #"\bvp9\b"#),
        ReleaseMark("MPEG-2", #"mpeg-?2"#),
        ReleaseMark("XviD", #"xvid"#),
        ReleaseMark("DivX", #"divx"#),
    ]
    static let channelMark: NSRegularExpression = compiledRegex(#"(?<!\d)([1-7])[ .]([01])(?!\d)(?!\s?[GMK]i?B)"#)
    static let groupMark: NSRegularExpression = compiledRegex(#"-([A-Za-z0-9]{2,15})(?:\.(?:mkv|mp4|avi|m4v|ts|webm))?\s*$"#)
    /// Ends of names that look like a group but are part of a tag.
    static let notGroups: Set<String> = ["dl", "rip", "hd", "ma", "es", "x", "sbs", "ou", "bit", "ray", "web", "dts", "aac", "ac3", "hdr", "dv", "sdr"]

    static func of(_ name: String, _ description: String) -> Release {
        let text: String = (name + " " + description).replacingOccurrences(of: "_", with: " ")
        let resolution: String = resolutionMarks.first { $0.found(in: text) }?.value ?? unknown
        let quality: String = qualityMarks.first { $0.found(in: text) }?.value ?? unknown
        let visual: Set<String> = Set(visualMarks.filter { $0.found(in: text) }.map { $0.value })
        let audio: Set<String> = Set(audioMarks.filter { $0.found(in: text) }.map { $0.value })
        let encode: String? = encodeMarks.first { $0.found(in: text) }?.value
        let group: String? = groupOf(description) ?? groupOf(name)
        return Release(resolution: resolution, quality: quality, visual: visual, audio: audio,
                       channels: channelsOf(text), encode: encode, group: group)
    }

    private static func channelsOf(_ text: String) -> Set<String> {
        let ns = text as NSString
        var found: Set<String> = []
        for m in channelMark.matches(in: text, options: [], range: NSRange(location: 0, length: ns.length)) {
            let value: String = ns.substring(with: m.range(at: 1)) + "." + ns.substring(with: m.range(at: 2))
            if channelValues.contains(value) { found.insert(value) }
        }
        return found
    }

    /// The group at the end of a file name: "Title.2160p.WEB-DL.DDP5.1.H.265-FLUX" gives "flux".
    private static func groupOf(_ text: String) -> String? {
        for raw in text.components(separatedBy: .newlines) {
            let line: String = raw.trimmed
            if line.isEmpty { continue }
            let ns = line as NSString
            guard let m = groupMark.firstMatch(in: line, options: [], range: NSRange(location: 0, length: ns.length)) else { continue }
            let group: String = ns.substring(with: m.range(at: 1)).lowercased()
            if notGroups.contains(group) || group.allSatisfy({ $0.isNumber }) { continue }
            return group
        }
        return nil
    }
}

/// How each language shows up in release names: words and flags.
private let languageMarks: [ReleaseMark] = [
    ReleaseMark("en", #"\b(eng|english)\b|🇬🇧|🇺🇸"#),
    ReleaseMark("sv", #"\b(swe|swedish|svenska|nordic)\b|🇸🇪"#),
    ReleaseMark("fi", #"\b(fin|finnish|nordic)\b|🇫🇮"#),
    ReleaseMark("no", #"\b(nor|norwegian|nordic)\b|🇳🇴"#),
    ReleaseMark("da", #"\b(dan|danish|nordic)\b|🇩🇰"#),
    ReleaseMark("de", #"\b(ger|deu|german)\b|🇩🇪"#),
    ReleaseMark("fr", #"\b(fre|fra|french|truefrench|vostfr)\b|🇫🇷"#),
    ReleaseMark("es", #"\b(spa|spanish|latino|castellano)\b|🇪🇸|🇲🇽"#),
    ReleaseMark("it", #"\b(ita|italian)\b|🇮🇹"#),
    ReleaseMark("nl", #"\b(dutch|nld)\b|🇳🇱"#),
    ReleaseMark("pt", #"\b(por|portuguese|dublado)\b|🇵🇹|🇧🇷"#),
    ReleaseMark("pl", #"\b(pol|polish|lektor)\b|🇵🇱"#),
    ReleaseMark("ru", #"\b(rus|russian)\b|🇷🇺"#),
    ReleaseMark("tr", #"\b(tur|turkish)\b|🇹🇷"#),
    ReleaseMark("ar", #"\b(ara|arabic)\b|🇸🇦"#),
    ReleaseMark("ja", #"\b(jpn|japanese)\b|🇯🇵"#),
    ReleaseMark("ko", #"\b(kor|korean)\b|🇰🇷"#),
    ReleaseMark("zh", #"\b(chi|chinese|mandarin)\b|🇨🇳"#),
    ReleaseMark("hi", #"\b(hin|hindi)\b|🇮🇳"#),
    ReleaseMark(SourceRules.multi, #"\b(multi|dual[ ._-]?audio)\b"#),
]

private let sizeText: NSRegularExpression = compiledRegex(#"([\d.,]+)\s?([GM])"#)

extension Stream {
    var release: Release { Release.of(name, description) }

    var languages: Set<String> {
        let text: String = (name + " " + description).replacingOccurrences(of: "_", with: " ")
        return Set(languageMarks.filter { $0.found(in: text) }.map { $0.value })
    }

    /// The file's size, from the add-on's hint or its text.
    var bytes: Int64? {
        if let videoSize { return videoSize }
        guard let size else { return nil }
        let ns = size as NSString
        guard let m = sizeText.firstMatch(in: size, options: [], range: NSRange(location: 0, length: ns.length)) else { return nil }
        let digits: String = ns.substring(with: m.range(at: 1)).replacingOccurrences(of: ",", with: ".")
        guard let number = Double(digits) else { return nil }
        let unit: Double = ns.substring(with: m.range(at: 2)).lowercased() == "g" ? 1e9 : 1e6
        return Int64(number * unit)
    }

    var qualityRank: Int {
        let resolution: String = release.resolution
        guard resolution != Release.unknown, let index = Release.resolutions.firstIndex(of: resolution) else { return 0 }
        return Release.resolutions.count - index
    }

    /// The same source across two answers.
    var identity: String {
        let link: String = [url, infoHash, externalUrl, ytId, nzbUrl].compactMap { $0 }.first ?? "null"
        let file: String = fileIdx.map { String($0) } ?? "null"
        return addon + "|" + link + "|" + file
    }
}

/// For one part of a source: values sorted first, values a source must have, and values that hide it.
struct Pick: Equatable, Sendable {
    var preferred: Set<String> = []
    var required: Set<String> = []
    var excluded: Set<String> = []

    var empty: Bool { preferred.isEmpty && required.isEmpty && excluded.isEmpty }

    func toJson() -> JSONObject {
        ["preferred": Array(preferred), "required": Array(required), "excluded": Array(excluded)]
    }

    static func parse(_ o: JSONObject?) -> Pick {
        guard let o else { return Pick() }
        func set(_ key: String) -> Set<String> { Set(o.strings(key).filter { !$0.trimmed.isEmpty }) }
        return Pick(preferred: set("preferred"), required: set("required"), excluded: set("excluded"))
    }
}

/// The profile's rules for which sources are listed, in what order, how they read, and how one is started by itself.
/// The port of `SourceRules`, saved as the same JSON under "source_rules".
struct SourceRules: Equatable, Sendable {
    var picks: [String: Pick] = [:]
    var maxGb = 0
    var minGb = 0
    var excludeWords = ""
    var excludePattern = ""
    var sort = SourceRules.sortSource
    var maxResults = 0
    var perResolution = 0
    var perQuality = 0
    var nameTemplate = ""
    var detailsTemplate = ""
    var scope = SourceRules.scopeAll
    var allowed: Set<String> = []
    var tries = 3
    var startSeconds = 20
    var reuseLast = false
    var reuseHours = 24
    var binge = true
    var preloadNext = true

    static let any = "any", multi = "multi"
    static let sortSource = "source", sortQuality = "quality", sortLargest = "largest", sortSmallest = "smallest"
    static let scopeAll = "all", scopeAddons = "addons", scopePlugins = "plugins", scopeChosen = "chosen"
    private static let giga: Int64 = 1_000_000_000

    func pick(_ part: ReleasePart) -> Pick { picks[part.key] ?? Pick() }

    /// These rules with [pick] for [part]; one that says nothing is not kept.
    func with(_ part: ReleasePart, _ pick: Pick) -> SourceRules {
        var made = self
        made.picks[part.key] = pick.empty ? nil : pick
        return made
    }

    static func valuesOf(_ part: ReleasePart, _ stream: Stream, _ r: Release) -> Set<String> {
        switch part {
        case .resolution: return [r.resolution]
        case .quality: return [r.quality]
        case .visual: return r.visual
        case .audio: return r.audio
        case .channels: return r.channels
        case .encode: return r.encode.map { [$0] } ?? []
        case .language: return stream.languages
        case .group: return r.group.map { [$0] } ?? []
        }
    }

    /// True when the source passes the filters.
    func allows(_ stream: Stream) -> Bool {
        // The viewer's own server files always pass.
        if ServerFiles.shared.item(stream) != nil { return true }
        let r: Release = stream.release
        for part in ReleasePart.allCases {
            guard let pick = picks[part.key] else { continue }
            if pick.required.isEmpty && pick.excluded.isEmpty { continue }
            let values: Set<String> = Self.valuesOf(part, stream, r)
            if part == .language {
                // Most releases name no language at all: they are judged only when they name one.
                if values.isEmpty { continue }
                if !pick.required.isEmpty && !values.contains(Self.multi) && values.isDisjoint(with: pick.required) { return false }
                if !pick.excluded.isEmpty && values.isSubset(of: pick.excluded) { return false }
            } else {
                if !pick.required.isEmpty && values.isDisjoint(with: pick.required) { return false }
                if !values.isDisjoint(with: pick.excluded) { return false }
            }
        }
        // A source that does not say its size is not judged by it.
        if let bytes = stream.bytes {
            if maxGb > 0 && bytes > Int64(maxGb) * Self.giga { return false }
            if minGb > 0 && bytes < Int64(minGb) * Self.giga { return false }
        }
        let text: String = stream.name + " " + stream.description
        for word in excludeWords.split(separator: ",") {
            let w: String = String(word).trimmed
            if !w.isEmpty && text.range(of: w, options: .caseInsensitive) != nil { return false }
        }
        if !excludePattern.trimmed.isEmpty,
           let rule = try? NSRegularExpression(pattern: excludePattern, options: [.caseInsensitive]),
           releaseFound(rule, text) {
            return false
        }
        return true
    }

    /// In the chosen order, with preferred values first; the add-on's own order breaks ties.
    func sorted(_ items: [Stream]) -> [Stream] {
        let indexed: [(Int, Stream)] = Array(items.enumerated())
        var base: [(Int, Stream)]
        switch sort {
        case Self.sortQuality:
            base = indexed.sorted { a, b in
                let ra: Int = a.1.qualityRank, rb: Int = b.1.qualityRank
                if ra != rb { return ra > rb }
                let sa: Int64 = a.1.bytes ?? 0, sb: Int64 = b.1.bytes ?? 0
                if sa != sb { return sa > sb }
                return a.0 < b.0
            }
        case Self.sortLargest:
            base = indexed.sorted { a, b in
                let sa: Int64 = a.1.bytes ?? 0, sb: Int64 = b.1.bytes ?? 0
                return sa != sb ? sa > sb : a.0 < b.0
            }
        case Self.sortSmallest:
            base = indexed.sorted { a, b in
                let sa: Int64 = a.1.bytes ?? Int64.max, sb: Int64 = b.1.bytes ?? Int64.max
                return sa != sb ? sa < sb : a.0 < b.0
            }
        default:
            base = indexed
        }
        var orders: [(ReleasePart, [String])] = []
        for part in ReleasePart.allCases {
            guard let preferred = picks[part.key]?.preferred, !preferred.isEmpty else { continue }
            let known: [String] = part.values.filter { preferred.contains($0) }
            let rest: [String] = preferred.filter { !known.contains($0) }.sorted()
            orders.append((part, known + rest))
        }
        if orders.isEmpty { return base.map { $0.1 } }
        // Ranks are worked out once per source, then compared.
        let ranked: [(Int, [Int], Stream)] = base.enumerated().map { place, entry in
            let r: Release = entry.1.release
            let ranks: [Int] = orders.map { part, order in
                let values: Set<String> = Self.valuesOf(part, entry.1, r)
                let positions: [Int] = values.compactMap { order.firstIndex(of: $0) }
                return positions.min() ?? Int.max
            }
            return (place, ranks, entry.1)
        }
        let ordered: [(Int, [Int], Stream)] = ranked.sorted { a, b in
            for i in 0..<a.1.count where a.1[i] != b.1[i] { return a.1[i] < b.1[i] }
            return a.0 < b.0
        }
        return ordered.map { $0.2 }
    }

    /// Leaves at most so many sources of each resolution and quality, and so many in all, keeping the order.
    func limited(_ items: [Stream]) -> [Stream] {
        if maxResults == 0 && perResolution == 0 && perQuality == 0 { return items }
        var byResolution: [String: Int] = [:]
        var byQuality: [String: Int] = [:]
        var kept: [Stream] = []
        for s in items {
            if maxResults > 0 && kept.count >= maxResults { break }
            // The viewer's own server files are never thinned out by resolution or quality.
            if ServerFiles.shared.item(s) == nil {
                let r: Release = s.release
                if perResolution > 0 && (byResolution[r.resolution] ?? 0) >= perResolution { continue }
                if perQuality > 0 && (byQuality[r.quality] ?? 0) >= perQuality { continue }
                byResolution[r.resolution, default: 0] += 1
                byQuality[r.quality, default: 0] += 1
            }
            kept.append(s)
        }
        return kept
    }

    /// The source's name line, from the viewer's template; nil keeps the add-on's own.
    func nameOf(_ stream: Stream) -> String? {
        guard !nameTemplate.trimmed.isEmpty else { return nil }
        let text: String = Self.fill(nameTemplate, stream)
        return text.trimmed.isEmpty ? nil : text
    }

    /// The source's details, from the viewer's template; nil keeps the add-on's own.
    func detailsOf(_ stream: Stream) -> String? {
        guard !detailsTemplate.trimmed.isEmpty else { return nil }
        let text: String = Self.fill(detailsTemplate, stream)
        return text.trimmed.isEmpty ? nil : text
    }

    func autoplayFrom(_ stream: Stream) -> Bool {
        switch scope {
        case Self.scopeAddons: return !stream.plugin
        case Self.scopePlugins: return stream.plugin
        case Self.scopeChosen: return allowed.contains(stream.addon)
        default: return true
        }
    }

    /// What a line can be written with.
    static let fields = ["name", "addon", "resolution", "quality", "visual", "audio", "channels", "encode", "languages", "group", "size"]

    private static let field: NSRegularExpression = compiledRegex(#"\{(\w+)\}"#, ignoreCase: false)
    private static let gaps: NSRegularExpression = compiledRegex(#"(\s*[·|•,-]\s*){2,}|\s{2,}"#, ignoreCase: false)

    private static func fieldValue(_ key: String, _ stream: Stream, _ r: Release) -> String? {
        switch key {
        case "name": return stream.name.replacingOccurrences(of: "\n", with: " ")
        case "addon": return stream.addon
        case "resolution": return r.resolution == Release.unknown ? "" : r.resolution
        case "quality": return r.quality == Release.unknown ? "" : r.quality
        case "visual": return r.visual.sorted().joined(separator: " ")
        case "audio": return r.audio.sorted().joined(separator: " ")
        case "channels": return r.channels.sorted().joined(separator: " ")
        case "encode": return r.encode ?? ""
        case "languages": return stream.languages.sorted().map { $0.uppercased() }.joined(separator: " ")
        case "group": return r.group?.uppercased() ?? ""
        case "size": return stream.size ?? ""
        default: return nil
        }
    }

    private static func fill(_ template: String, _ stream: Stream) -> String {
        let r: Release = stream.release
        var text: String = template
        let ns = template as NSString
        // Replaced from the end, so earlier ranges stay right.
        let matches = field.matches(in: template, options: [], range: NSRange(location: 0, length: ns.length))
        for m in matches.reversed() {
            let key: String = ns.substring(with: m.range(at: 1))
            guard let value = fieldValue(key, stream, r), let range = Range(m.range, in: text) else { continue }
            text.replaceSubrange(range, with: value)
        }
        // Fields a source does not have leave no empty separators behind.
        let tns = text as NSString
        var out: String = text
        for m in gaps.matches(in: text, options: [], range: NSRange(location: 0, length: tns.length)).reversed() {
            let piece: String = tns.substring(with: m.range)
            let kept: String = piece.trimmed.isEmpty ? " " : " " + String(piece.trimmed.prefix(1)) + " "
            if let range = Range(m.range, in: out) { out.replaceSubrange(range, with: kept) }
        }
        let marks = CharacterSet(charactersIn: "·|•,-").union(.whitespaces)
        return out.trimmingCharacters(in: marks)
    }

    func toJson() -> String {
        var picksJson: JSONObject = [:]
        for (key, value) in picks { picksJson[key] = value.toJson() }
        let o: JSONObject = [
            "picks": picksJson, "maxGb": maxGb, "minGb": minGb, "excludeWords": excludeWords, "excludePattern": excludePattern,
            "sort": sort, "maxResults": maxResults, "perResolution": perResolution, "perQuality": perQuality,
            "nameTemplate": nameTemplate, "detailsTemplate": detailsTemplate, "scope": scope, "allowed": Array(allowed),
            "tries": tries, "startSeconds": startSeconds, "reuseLast": reuseLast, "reuseHours": reuseHours,
            "binge": binge, "preloadNext": preloadNext,
        ]
        return jsonString(o)
    }

    static func parse(_ json: String?) -> SourceRules {
        guard let json, let o = parseObject(json) else { return SourceRules() }
        var r = SourceRules()
        if let all = o.obj("picks") {
            for part in ReleasePart.allCases {
                let p: Pick = Pick.parse(all.obj(part.key))
                if !p.empty { r.picks[part.key] = p }
            }
        }
        r.maxGb = o.int("maxGb") ?? r.maxGb
        r.minGb = o.int("minGb") ?? r.minGb
        r.excludeWords = o.text("excludeWords") ?? r.excludeWords
        r.excludePattern = o.text("excludePattern") ?? r.excludePattern
        r.sort = o.text("sort") ?? r.sort
        r.maxResults = o.int("maxResults") ?? r.maxResults
        r.perResolution = o.int("perResolution") ?? r.perResolution
        r.perQuality = o.int("perQuality") ?? r.perQuality
        r.nameTemplate = o.text("nameTemplate") ?? r.nameTemplate
        r.detailsTemplate = o.text("detailsTemplate") ?? r.detailsTemplate
        r.scope = o.text("scope") ?? r.scope
        r.allowed = Set(o.strings("allowed"))
        r.tries = o.int("tries") ?? r.tries
        r.startSeconds = o.int("startSeconds") ?? r.startSeconds
        if o["reuseLast"] != nil { r.reuseLast = o.bool("reuseLast") }
        r.reuseHours = o.int("reuseHours") ?? r.reuseHours
        if o["binge"] != nil { r.binge = o.bool("binge") }
        if o["preloadNext"] != nil { r.preloadNext = o.bool("preloadNext") }
        return r
    }
}
