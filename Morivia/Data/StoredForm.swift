import Foundation

/**
 * How the account keeps what a settings set holds: every value with its kind, `{"t": "b", "v": true}`, and which of a
 * profile's settings go there at all. The same form on every Morivia app and on morivia.app.
 *
 * An Apple TV has players, sound and picture outputs of its own. What the other TVs keep about theirs is no use here,
 * but it must not be lost when this TV sends a profile's settings: such an entry lies beside the profile's own ones,
 * untouched, under its name with [besideMark] before it, and goes back up as it came.
 */
enum StoredForm {
    // MARK: Values

    /// [value] in the account's form; nil for a kind it does not keep.
    static func typed(_ value: Any) -> JSONObject? {
        switch value {
        case let n as NSNumber:
            if Prefs.isTruth(n) { return ["t": "b", "v": n.boolValue] }
            if CFNumberIsFloatType(n) { return ["t": "f", "v": n.doubleValue] }
            return Int32(exactly: n.int64Value) != nil ? ["t": "i", "v": n.int64Value] : ["t": "l", "v": n.int64Value]
        case let s as String: return ["t": "s", "v": s]
        case let list as [String]: return ["t": "ss", "v": list.sorted()]
        default: return nil
        }
    }

    /// One value of the account's, or nil when its kind and what it holds do not belong together: it counts as not chosen.
    static func value(_ typed: JSONObject) -> Any? {
        let v = typed["v"]
        switch typed.str("t") {
        case "b":
            if let n = v as? NSNumber { return Prefs.isTruth(n) ? n.boolValue : nil }
            return (v as? String).flatMap(Bool.init)
        case "i": return number(v).map { Int(min(max(whole($0), Int64(Int32.min)), Int64(Int32.max))) }
        case "l": return number(v).map(whole)
        case "f": return number(v)?.doubleValue
        case "s": return v is NSNull || v is JSONObject || v is [Any] || v == nil ? nil : typed.str("v")
        case "ss": return (v as? [Any]).map { Set($0.compactMap { $0 as? String }).sorted() }
        default: return nil
        }
    }

    private static func number(_ v: Any?) -> NSNumber? {
        let found: NSNumber?
        switch v {
        case let n as NSNumber: found = Prefs.isTruth(n) ? nil : n
        case let s as String: found = Int64(s).map { NSNumber(value: $0) } ?? Double(s).map { NSNumber(value: $0) }
        default: found = nil
        }
        return found.flatMap { $0.doubleValue.isFinite ? $0 : nil }
    }

    private static func whole(_ n: NSNumber) -> Int64 {
        CFNumberIsFloatType(n) ? Int64(min(max(n.doubleValue, -9e18), 9e18)) : n.int64Value
    }

    /// The values of a set in the account's form; only the names [keep] allows.
    static func encode(_ values: [String: Any], keep: (String) -> Bool = { _ in true }) -> JSONObject {
        var out: JSONObject = [:]
        for (key, value) in values {
            let name = name(key)
            guard keep(name) else { continue }
            out[name] = name == key ? typed(value) : (value as? String).flatMap(parseObject)
        }
        return out
    }

    /// The account's [data] as values; only the names [keep] allows, never the parts that only the settings row has.
    static func decode(_ data: JSONObject, keep: (String) -> Bool = { _ in true }) -> [String: Any] {
        var out: [String: Any] = [:]
        for (key, raw) in data where keep(key) && !rowParts.contains(key) {
            if let typed = raw as? JSONObject { out[key] = value(typed) }
        }
        return out
    }

    /**
     * Puts the account's [data] in place of what [prefs] holds under the names [keep] allows; everything else stays. A name
     * [stays] speaks for is left alone too. With [settings], what belongs to the other TVs is laid beside.
     */
    static func put(_ data: JSONObject, in prefs: Prefs, settings: Bool, keep: (String) -> Bool = { _ in true },
                    stays: (String) -> Bool = { _ in false }) {
        prefs.edit { e in
            for key in prefs.keys {
                let name = name(key)
                if keep(name) && !stays(name) && (name != key || !(settings && ownHere(name))) { e.remove(key) }
            }
            for (name, value) in decode(data, keep: keep) {
                if settings && ownHere(name) {
                    if let typed = data.obj(name) { e.put(besideMark + name, jsonString(typed)) }
                } else {
                    e.put(name, value)
                }
            }
        }
    }

    // MARK: What lies beside

    static let besideMark = "~"

    /// The setting an entry of a set is about, also when it lies there for the other TVs.
    static func name(_ key: String) -> String { key.hasPrefix(besideMark) ? String(key.dropFirst(besideMark.count)) : key }

    /// Whether this TV keeps a setting of its own under a name the other TVs use for theirs.
    static func ownHere(_ name: String) -> Bool { ownNames.contains(name) || ownStarts.contains { name.hasPrefix($0) } }

    private static let ownNames: Set<String> = [
        "player", "anime_player", "audio_decoders", "downmix", "max_channels", "tunneling", "dolby_passthrough", "volume_boost",
        "night_level", "delay_per_output", "dv5_convert", "dolby_vision", "no_dolby", "drop_hdr10_plus", "match_frame_rate",
        "match_resolution", "external_skip_times", "long_buffer", "trailer_4k",
    ]
    private static let ownStarts = ["audio_delay", "mpv_", "ass_", "mix_", "buffer_"]

    /// The first profile's settings as this TV has them, without what only concerns its own player and outputs.
    private static func shared(_ values: [String: Any]) -> [String: Any] { values.filter { $0.key.hasPrefix(besideMark) || !ownHere($0.key) } }

    // MARK: Which settings go to the account

    /// Settings that never leave this TV: the integrations' keys go with [KeySync], and the last links can hold a debrid
    /// service's link with its token in it.
    static let privateSettings: Set<String> = ["anime_skip_id", "introdb_key", "last_links"]

    /// A profile's recent searches in the settings row: the first profile's at the top, under this name.
    static let searches = "search_history"
    /// The other profiles' own parts of the settings row, by the account's profile number ("2" to "6").
    static let sections = "@p"
    /// Marks a settings row written since 369, which carries [since369] and the recent searches.
    static let format = "@f"
    private static let formatNow = 2
    private static let rowParts: Set<String> = [searches, sections, format]

    /// Where Search keeps a profile's recent searches in its own set.
    static let recentSearches = "recent"
    private static let searchesKept = 20

    /// The order of the series with a remembered release group, newest last, on lines.
    static let bingeOrder = "recent_binge"
    /// The release group remembered per series: only this many of the newest are kept.
    static let bingeMax = 200

    /// Whether a setting of the first profile goes to the account.
    static func sharedSetting(_ name: String) -> Bool { !privateSettings.contains(name) && !rowParts.contains(name) }

    /// Whether a setting of a profile 2 to 6 goes to its row: as the first profile's, but no keys and no Live TV.
    static func ownRowSetting(_ name: String) -> Bool {
        sharedSetting(name) && !OwnSettings.keyEntries.contains(name) && !name.hasPrefix("live_")
    }

    /// The settings that stayed on the TV before 369.
    static func since369(_ name: String) -> Bool {
        name == "poster_pattern" || name == bingeOrder || name.hasPrefix("binge_") || name.hasPrefix("audio_delay_")
    }

    /// A settings set as the account keeps it: of the names [keep] allows, with only the newest release groups.
    static func settings(_ values: [String: Any], keep: (String) -> Bool = sharedSetting) -> JSONObject {
        let order = lines(values[bingeOrder] as? String)
        let binge = newestBinge(values.keys.filter { $0.hasPrefix("binge_") }, order: order)
        return encode(shared(values)) { keep($0) && (!$0.hasPrefix("binge_") || binge.contains($0)) }
    }

    /// The release groups that go to the account: the newest by [order] first, then the rest, [max] in all.
    static func newestBinge(_ names: [String], order: [String], max: Int = bingeMax) -> Set<String> {
        let here = Set(names)
        let newest = order.reversed().map { "binge_" + $0 }.filter(here.contains).distinct { $0 }
        let rest = here.subtracting(newest).sorted()
        return Set((newest + rest).prefix(max))
    }

    /// The order of remembered release groups after one more series: newest last, at most [max]; and the ones dropped.
    static func bingeOrder(_ order: [String], after titleId: String, max: Int = bingeMax) -> (kept: [String], dropped: [String]) {
        let next = order.filter { $0 != titleId } + [titleId]
        return (Array(next.suffix(max)), Array(next.dropLast(max)))
    }

    /// The first profile's settings row, with each profile's recent searches by its place on the account (1 the first one).
    static func settingsRow(_ values: [String: Any], searches recent: [Int: String]) -> JSONObject {
        var out = settings(values)
        var parts: JSONObject = [:]
        for (place, text) in recent {
            let kept = cappedSearches(text)
            if kept.isEmpty { continue }
            let typed: JSONObject = ["t": "s", "v": kept]
            if place == 1 { out[searches] = typed } else if (2...maxProfileNumber).contains(place) { parts[String(place)] = [searches: typed] as JSONObject }
        }
        if !parts.isEmpty { out[sections] = parts }
        if !out.isEmpty { out[format] = formatNow }
        return out
    }

    /// Each place's recent searches in a settings row (missing places have none), or nil for a row written before 369: then
    /// the searches on the TV stay as they are.
    static func searchesIn(_ data: JSONObject) -> [Int: String]? {
        guard data[format] != nil else { return nil }
        var out: [Int: String] = [:]
        for place in 1...maxProfileNumber {
            let part = place == 1 ? data : data.obj(sections)?.obj(String(place))
            let text = part?.obj(searches).flatMap(value) as? String
            let kept = cappedSearches(text ?? "")
            if !kept.isEmpty { out[place] = kept }
        }
        return out
    }

    /// The newest recent searches (newest first), as they are kept: one on each line.
    static func cappedSearches(_ recent: String) -> String {
        lines(recent).filter { !$0.trimmed.isEmpty }.prefix(searchesKept).joined(separator: "\n")
    }

    static func lines(_ text: String?) -> [String] { (text ?? "").split(separator: "\n").map(String.init) }
}

/// What the sync of one of the account's documents does.
enum SharedStep { case nothing, take, send }

/**
 * [seenAt] is 0 when this TV has not agreed with the account since signing in: then the account's copy always wins, so a
 * TV that has just signed in never sends what it happens to hold over the account's. A set that is empty although nothing
 * was changed here since the last agreement was lost, not emptied (395): when the account's copy holds something
 * ([theirsHold]) it comes back from there.
 */
func sharedStep(theirsExist: Bool, theirAt: Int64, seenAt: Int64, changedAt: Int64, localEmpty: Bool, theirsHold: Bool = false) -> SharedStep {
    guard theirsExist else { return localEmpty ? .nothing : .send }
    if seenAt == 0 { return .take }
    if localEmpty && theirsHold && changedAt <= seenAt { return .take }
    if theirAt > seenAt && theirAt >= changedAt { return .take }
    return changedAt > theirAt ? .send : .nothing
}
