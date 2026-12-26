import Foundation

/// The app's texts, read from Localizable.xcstrings (made from the Android strings.xml files, same keys).
/// The language is the device's own, or one chosen in Appearance; texts follow a change at once.
enum Strings {
    /// Morivia's languages: English and the languages of Europe.
    private static let allTags: [String] = [
        "en", "sr-Latn", "be", "bg", "br", "bs", "ca", "cs", "cy", "da", "de", "el", "es", "et", "eu", "fi", "fo", "fr", "fy",
        "ga", "gd", "gl", "hr", "hu", "is", "it", "lb", "lt", "lv", "mk", "mt", "nl", "nn", "no", "pl", "pt-PT", "rm", "ro",
        "ru", "se", "sk", "sl", "sq", "sr", "sv", "uk", "smn", "an", "smj", "sms", "cv", "ba", "kw", "gv", "csb", "wa", "sma",
        "li", "yi", "ka", "hy", "fur", "la", "dsb", "hsb", "ast", "sc", "gsw", "nds", "co", "oc", "tt", "kk", "az", "tr",
    ]

    /// The languages the texts catalog has, so a language without texts here is never offered.
    private static let builtIn: Set<String> = [
        "en", "sr-Latn", "be", "bg", "br", "bs", "ca", "cs", "cy", "da", "de", "el", "es", "et", "eu", "fi", "fo", "fr", "fy",
        "ga", "gd", "gl", "hr", "hu", "is", "it", "lb", "lt", "lv", "mk", "mt", "nl", "nn", "no", "pl", "pt-PT", "rm", "ro",
        "ru", "se", "sk", "sl", "sq", "sr", "sv", "uk",
    ]

    /// The languages that can be picked: the shared list, as far as this build has texts for them.
    static let tags: [String] = {
        let bundled: Set<String> = Set(Bundle.main.localizations)
        return allTags.filter { builtIn.contains($0) || bundled.contains($0) }
    }()

    /// Names the device may not know in their own language (it would show the code or the English name).
    private static let ownNames: [String: String] = [
        "smn": "Anarâškielâ",
        "an": "Aragonés",
        "smj": "Julevsámegiella",
        "sms": "Sääʹmǩiõll",
        "cv": "Чӑвашла",
        "ba": "Башҡорт теле",
        "kw": "Kernewek",
        "gv": "Gaelg",
        "csb": "Kaszëbsczi",
        "wa": "Walon",
        "sma": "Åarjelsaemien gïele",
        "li": "Limburgs",
        "yi": "ייִדיש",
        "ka": "ქართული",
        "hy": "Հայերեն",
        "fur": "Furlan",
        "la": "Latina",
        "dsb": "Dolnoserbšćina",
        "hsb": "Hornjoserbšćina",
        "ast": "Asturianu",
        "sc": "Sardu",
        "gsw": "Schwiizertüütsch",
        "nds": "Plattdüütsch",
        "co": "Corsu",
        "oc": "Occitan",
        "tt": "Татар теле",
        "kk": "Қазақ тілі",
        "az": "Azərbaycan dili",
        "tr": "Türkçe",
    ]

    private static let prefsKey = "app_language"
    private static var cachedBundle: (String, Bundle)?

    /// The chosen language, or "" for the device's own.
    static var chosen: String {
        let tag = UserDefaults.standard.string(forKey: prefsKey) ?? ""
        return tags.contains(tag) ? tag : ""
    }

    /// True while no language was ever picked on this TV, not even the device's own (383).
    static var neverChosen: Bool { UserDefaults.standard.object(forKey: prefsKey) == nil }

    static func choose(_ tag: String) {
        UserDefaults.standard.set(tag, forKey: prefsKey)
        cachedBundle = nil
    }

    /// The bundle texts are read from.
    static var bundle: Bundle {
        let tag = chosen
        if let cached = cachedBundle, cached.0 == tag { return cached.1 }
        var b = Bundle.main
        if !tag.isEmpty, let path = Bundle.main.path(forResource: tag, ofType: "lproj"), let found = Bundle(path: path) { b = found }
        cachedBundle = (tag, b)
        return b
    }

    /// The language texts are shown in, for dates and names.
    static var locale: Locale {
        let tag = chosen
        if tag.isEmpty { return Locale(identifier: Bundle.main.preferredLocalizations.first ?? "en") }
        return Locale(identifier: tag)
    }

    /// A language's name in that language.
    static func name(_ tag: String) -> String {
        if let own = ownNames[tag] { return own }
        let locale = Locale(identifier: tag)
        let n = locale.localizedString(forIdentifier: tag) ?? tag
        return n.prefix(1).uppercased(with: locale) + n.dropFirst()
    }
}

/// The text for a string key, with its %1$s / %1$d placeholders filled in.
func L(_ key: String, _ args: CVarArg...) -> String {
    let raw = Strings.bundle.localizedString(forKey: key, value: nil, table: nil)
    let text = raw == key ? Bundle.main.localizedString(forKey: key, value: key, table: nil) : raw
    return fillPlaceholders(text, args.map { "\($0)" })
}

/// A plural text, chosen by [count] with the language's own plural rules.
func Lp(_ key: String, _ count: Int) -> String {
    let format = Strings.bundle.localizedString(forKey: key, value: nil, table: nil)
    return String(format: format, locale: Strings.locale, arguments: [count])
}

/// Placeholders: %1$s and %1$d by number, %s and %d in turn, %% for a percent sign.
func fillPlaceholders(_ text: String, _ args: [String]) -> String {
    guard text.contains("%") else { return text }
    var out = ""
    var next = 0
    var i = text.startIndex
    while i < text.endIndex {
        let c = text[i]
        guard c == "%" else { out.append(c); i = text.index(after: i); continue }
        let rest = text[text.index(after: i)...]
        if rest.hasPrefix("%") { out.append("%"); i = text.index(i, offsetBy: 2); continue }
        // %<n>$s or %<n>$d
        var j = rest.startIndex
        var digits = ""
        while j < rest.endIndex, rest[j].isNumber { digits.append(rest[j]); j = rest.index(after: j) }
        if !digits.isEmpty, j < rest.endIndex, rest[j] == "$" {
            let k = rest.index(after: j)
            if k < rest.endIndex, "sdf".contains(rest[k]) {
                out += args[safe: (Int(digits) ?? 1) - 1] ?? ""
                i = rest.index(after: k)
                continue
            }
        }
        if let first = rest.first, "sdf".contains(first) {
            out += args[safe: next] ?? ""
            next += 1
            i = text.index(i, offsetBy: 2)
            continue
        }
        out.append(c)
        i = text.index(after: i)
    }
    return out
}
