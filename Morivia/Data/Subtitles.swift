import Foundation

/// One line (or block of lines) of a subtitle file, with when it shows, in seconds.
struct SubtitleCue: Equatable, Sendable {
    let start: Double
    let end: Double
    let text: String
}

/// A subtitle file read into cues, in time order.
struct SubtitleTrack: Equatable, Sendable {
    let cues: [SubtitleCue]

    /// The words to show at [time], already shifted by the viewer's delay.
    func text(at time: Double) -> String {
        // Cues are sorted by start, so the search stops at the first one that starts later.
        var lines: [String] = []
        var low = 0
        var high = cues.count
        while low < high {
            let mid = (low + high) / 2
            if cues[mid].start <= time { low = mid + 1 } else { high = mid }
        }
        var i = low - 1
        // Overlapping cues: look back a little way for others still showing.
        var looked = 0
        while i >= 0 && looked < 8 {
            let cue = cues[i]
            if cue.end > time { lines.insert(cue.text, at: 0) }
            i -= 1
            looked += 1
        }
        return lines.joined(separator: "\n")
    }
}

/// Reads SRT and WebVTT files (the kinds the add-ons give), and strips their markup.
enum SubtitleParser {
    private static let timing: NSRegularExpression =
        compiledRegex(#"(?:(\d+):)?(\d{1,2}):(\d{2})[,.](\d{1,3})\s*-->\s*(?:(\d+):)?(\d{1,2}):(\d{2})[,.](\d{1,3})"#, ignoreCase: false)
    private static let tags: NSRegularExpression = compiledRegex(#"<[^>]+>|\{\\[^}]*\}"#, ignoreCase: false)

    static func parse(_ text: String) -> SubtitleTrack {
        let clean: String = text.replacingOccurrences(of: "\r\n", with: "\n").replacingOccurrences(of: "\r", with: "\n")
        var cues: [SubtitleCue] = []
        for block in clean.components(separatedBy: "\n\n") {
            let lines: [String] = block.components(separatedBy: "\n")
            guard let timeIndex = lines.firstIndex(where: { $0.contains("-->") }) else { continue }
            guard let when = times(lines[timeIndex]) else { continue }
            let words: [String] = lines[(timeIndex + 1)...].map { stripped($0) }.filter { !$0.trimmed.isEmpty }
            if words.isEmpty { continue }
            cues.append(SubtitleCue(start: when.0, end: when.1, text: words.joined(separator: "\n")))
        }
        cues.sort { $0.start < $1.start }
        return SubtitleTrack(cues: cues)
    }

    private static func times(_ line: String) -> (Double, Double)? {
        let ns = line as NSString
        guard let m = timing.firstMatch(in: line, options: [], range: NSRange(location: 0, length: ns.length)) else { return nil }
        func part(_ i: Int) -> Double {
            let r = m.range(at: i)
            if r.location == NSNotFound { return 0 }
            return Double(ns.substring(with: r)) ?? 0
        }
        func fraction(_ i: Int) -> Double {
            let r = m.range(at: i)
            if r.location == NSNotFound { return 0 }
            let digits: String = ns.substring(with: r)
            let value: Double = Double(digits) ?? 0
            return value / pow(10, Double(digits.count))
        }
        let start: Double = part(1) * 3600 + part(2) * 60 + part(3) + fraction(4)
        let end: Double = part(5) * 3600 + part(6) * 60 + part(7) + fraction(8)
        return (start, end)
    }

    private static func stripped(_ line: String) -> String {
        let ns = line as NSString
        let result: String = tags.stringByReplacingMatches(in: line, options: [], range: NSRange(location: 0, length: ns.length), withTemplate: "")
        return result
            .replacingOccurrences(of: "&amp;", with: "&")
            .replacingOccurrences(of: "&lt;", with: "<")
            .replacingOccurrences(of: "&gt;", with: ">")
            .replacingOccurrences(of: "&nbsp;", with: " ")
            .trimmed
    }
}

/// Turns a downloaded subtitle file into text: UTF-8 or UTF-16 as they are, anything else in the code page most used
/// for the subtitle's language. The port of `SubtitleText`.
enum SubtitleText {
    static func decode(_ data: Data, language: String) -> String {
        let bytes = [UInt8](data.prefix(3))
        if bytes.count >= 2 && ((bytes[0] == 0xFF && bytes[1] == 0xFE) || (bytes[0] == 0xFE && bytes[1] == 0xFF)) {
            return String(data: data, encoding: .utf16) ?? ""
        }
        if let utf8 = String(data: data, encoding: .utf8) { return utf8 }
        let encoding: String.Encoding = codePage(language)
        return String(data: data, encoding: encoding) ?? String(data: data, encoding: .isoLatin1) ?? ""
    }

    private static func cf(_ e: CFStringEncodings) -> String.Encoding {
        String.Encoding(rawValue: CFStringConvertEncodingToNSStringEncoding(CFStringEncoding(e.rawValue)))
    }

    static func codePage(_ language: String) -> String.Encoding {
        func any(_ codes: [String]) -> Bool { codes.contains { Languages.matches(language, $0) } }
        if any(["pl", "cs", "sk", "hu", "hr", "sl", "ro", "bs", "sq", "sr"]) { return .windowsCP1250 }
        if any(["ru", "uk", "bg", "mk", "be"]) { return .windowsCP1251 }
        if any(["el"]) { return .windowsCP1253 }
        if any(["tr", "az"]) { return .windowsCP1254 }
        if any(["he", "yi"]) { return cf(.windowsHebrew) }
        if any(["ar", "fa", "ur"]) { return cf(.windowsArabic) }
        if any(["lt", "lv", "et"]) { return cf(.windowsBalticRim) }
        if any(["vi"]) { return cf(.windowsVietnamese) }
        if any(["th"]) { return cf(.dosThai) }
        if any(["zh"]) { return cf(.GB_18030_2000) }
        if any(["ja"]) { return .shiftJIS }
        if any(["ko"]) { return cf(.EUC_KR) }
        return .windowsCP1252
    }
}

/// Language names for codes such as "swe", "sv", "pob" or "pt-BR", in the app's language. The port of `Languages`.
enum Languages {
    private static let special: [String: String] = [
        "pob": "pt-BR", "pb": "pt-BR", "ze": "zh", "zht": "zh-TW", "zhe": "zh", "spn": "es", "scc": "sr",
        "ger": "de", "fre": "fr", "dut": "nl", "cze": "cs", "gre": "el", "chi": "zh", "rum": "ro",
        "slo": "sk", "ice": "is", "per": "fa", "alb": "sq", "arm": "hy", "baq": "eu", "bur": "my",
        "geo": "ka", "mac": "mk", "may": "ms", "mao": "mi", "tib": "bo", "wel": "cy",
    ]

    /// Three-letter codes of the common languages, for codes given with two letters or three.
    private static let threeOfTwo: [String: String] = [
        "en": "eng", "sv": "swe", "fi": "fin", "no": "nor", "nb": "nor", "nn": "nor", "da": "dan", "de": "deu", "fr": "fra",
        "es": "spa", "it": "ita", "nl": "nld", "pt": "por", "pl": "pol", "ru": "rus", "tr": "tur", "ar": "ara", "ja": "jpn",
        "ko": "kor", "zh": "zho", "hi": "hin", "cs": "ces", "sk": "slk", "hu": "hun", "hr": "hrv", "sl": "slv", "ro": "ron",
        "bs": "bos", "sq": "sqi", "sr": "srp", "uk": "ukr", "bg": "bul", "mk": "mkd", "be": "bel", "el": "ell", "az": "aze",
        "he": "heb", "yi": "yid", "fa": "fas", "ur": "urd", "lt": "lit", "lv": "lav", "et": "est", "vi": "vie", "th": "tha",
        "is": "isl", "hy": "hye", "eu": "eus", "my": "mya", "ka": "kat", "ms": "msa", "mi": "mri", "bo": "bod", "cy": "cym",
        "id": "ind", "ca": "cat", "gl": "glg", "ga": "gle", "mt": "mlt", "lb": "ltz", "bn": "ben", "ta": "tam", "te": "tel",
    ]
    /// Older three-letter codes that name the same languages as the newer ones.
    private static let threeAliases: [String: String] = [
        "nob": "nor", "nno": "nor", "ger": "deu", "fre": "fra", "dut": "nld", "cze": "ces", "gre": "ell", "chi": "zho",
        "rum": "ron", "slo": "slk", "ice": "isl", "per": "fas", "alb": "sqi", "arm": "hye", "baq": "eus", "bur": "mya",
        "geo": "kat", "mac": "mkd", "may": "msa", "mao": "mri", "tib": "bod", "wel": "cym", "scc": "srp", "pob": "por",
        "spn": "spa", "ze": "zho", "zht": "zho", "zhe": "zho", "pb": "por",
    ]

    static func name(_ code: String?, unknown: String) -> String {
        let raw: String = (code ?? "").trimmed
        if unstated(raw) { return unknown }
        let tag: String = (special[raw.lowercased()] ?? raw).replacingOccurrences(of: "_", with: "-")
        let shown: Locale = Strings.locale
        let parts: [String] = tag.components(separatedBy: "-")
        let language: String = shown.localizedString(forLanguageCode: parts[0]) ?? ""
        if language.isEmpty || language.lowercased() == tag.lowercased() { return raw }
        var full: String = language
        if parts.count > 1, let country = shown.localizedString(forRegionCode: parts[1]), !country.isEmpty {
            full += " (" + country + ")"
        }
        return full.prefix(1).uppercased() + full.dropFirst()
    }

    /// No language is stated, as on many home-made files.
    static func unstated(_ code: String?) -> Bool {
        let raw: String = (code ?? "").trimmed.lowercased()
        return raw.isEmpty || raw == "und" || raw == "unk"
    }

    /// True when the code means the same language as the given ISO code.
    static func matches(_ code: String?, _ wanted: String) -> Bool {
        let raw: String = (code ?? "").trimmed
        if raw.isEmpty { return false }
        let a: String = threeLetters(raw)
        return !a.isEmpty && a == threeLetters(wanted.trimmed)
    }

    /// Two tracks' codes mean the same language, or neither track states one.
    static func same(_ a: String?, _ b: String?) -> Bool {
        if unstated(a) || unstated(b) { return unstated(a) && unstated(b) }
        return matches(a, b ?? "")
    }

    private static func threeLetters(_ code: String) -> String {
        let lower: String = code.lowercased().replacingOccurrences(of: "_", with: "-")
        let base: String = lower.components(separatedBy: "-").first ?? lower
        if let alias = threeAliases[base] { return alias }
        if base.count == 2 { return threeOfTwo[base] ?? base }
        return base
    }
}

/// The finer points of how Morivia draws subtitle words, saved as the same JSON as on Android under "subtitle_style".
struct SubtitleStyle: Equatable, Sendable {
    var font = SubtitleStyle.fontApp
    var textAlpha = 100
    var outlineColor = "black"
    /// 1 thin, 2 normal, 3 thick.
    var outlineWidth = 2
    var backColor = "black"
    var backAlpha = 65
    var corner = 8
    var shadow = true
    /// The words' colour over HDR pictures; empty keeps the usual one.
    var hdrColor = ""
    var hdrBrightness = 100

    static let fontApp = "app", fontSerif = "serif", fontMono = "mono", fontOwn = "own"

    static func fromJson(_ text: String?) -> SubtitleStyle {
        guard let text, let o = parseObject(text) else { return SubtitleStyle() }
        var s = SubtitleStyle()
        s.font = o.text("font") ?? s.font
        s.textAlpha = o.int("textAlpha") ?? s.textAlpha
        s.outlineColor = o.text("outlineColor") ?? s.outlineColor
        s.outlineWidth = o.int("outlineWidth") ?? s.outlineWidth
        s.backColor = o.text("backColor") ?? s.backColor
        s.backAlpha = o.int("backAlpha") ?? s.backAlpha
        s.corner = o.int("corner") ?? s.corner
        if o["shadow"] != nil { s.shadow = o.bool("shadow") }
        if o["hdrColor"] != nil { s.hdrColor = o.str("hdrColor") }
        s.hdrBrightness = o.int("hdrBrightness") ?? s.hdrBrightness
        return s
    }
}

private let soundNotes: NSRegularExpression = compiledRegex(#"\[[^\]]*]|\([^)]*\)|♪[^♪\n]*♪"#, ignoreCase: false)
private let speakerLabel: NSRegularExpression = compiledRegex(#"^\s*(-\s*)?\p{Lu}[\p{Lu}0-9 .']{1,20}:\s*"#, ignoreCase: false)

/// Takes out what is written for those who cannot hear: [door slams], (sighs), music notes and NAME: labels.
func withoutSoundDescriptions(_ text: String) -> String {
    let ns = text as NSString
    let noNotes: String = soundNotes.stringByReplacingMatches(in: text, options: [], range: NSRange(location: 0, length: ns.length), withTemplate: "")
    var kept: [String] = []
    for line in noNotes.components(separatedBy: "\n") {
        let lns = line as NSString
        let bare: String = speakerLabel.stringByReplacingMatches(in: line, options: [], range: NSRange(location: 0, length: lns.length), withTemplate: "$1").trimmed
        if bare.contains(where: { $0.isLetter || $0.isNumber }) { kept.append(bare) }
    }
    return kept.joined(separator: "\n")
}

extension ProfileSettings {
    var subtitleStyle: SubtitleStyle { SubtitleStyle.fromJson(string("subtitle_style", "")) }

    /// The language codes the viewer wants subtitles in, first choice first; empty when subtitles are off.
    var wantedSubtitleLanguages: [String] {
        [subtitleLanguage, secondSubtitleLanguage].compactMap { wantedLanguage($0) }
    }

    func wantedLanguage(_ choice: String) -> String? {
        switch choice {
        case Self.languageOff, Self.languageAuto: return nil
        case Self.languageDevice: return Strings.locale.language.languageCode?.identifier ?? "en"
        default: return choice
        }
    }
}

/// Loads add-on subtitle files for the player, the profile's languages first.
enum SubtitleFiles {
    /// Downloads and reads one add-on subtitle file.
    static func load(_ sub: AddonSubtitle) async throws -> SubtitleTrack {
        guard let url = URL(string: sub.url) else { throw HttpError(code: 0, message: "bad address") }
        let (data, _) = try await MoriviaHttp.session.data(from: url)
        let text: String = SubtitleText.decode(data, language: sub.lang)
        return SubtitleParser.parse(text)
    }
}
