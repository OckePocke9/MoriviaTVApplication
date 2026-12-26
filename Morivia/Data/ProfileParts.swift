import Foundation

// The small rules around profiles: what a profile keeps for itself, what is remembered about the account's list, and what
// is said after a save. Each is the port of the file of the same name on Android TV (build 396).

/**
 * What a profile other than the first can keep for itself instead of using the first profile's (382), as add-ons since
 * 379. [key] is the account's name for it (profile_set_own_data, profile_data.kind); [file] is where this TV keeps a
 * profile's copy, the profile's id after it.
 */
enum OwnData: String, CaseIterable {
    case plugins, collections, media = "media_servers"

    var key: String { rawValue }
    var file: String {
        switch self {
        case .plugins: return "morivia_plugins_"
        case .collections: return "morivia_collections_"
        case .media: return "morivia_media_"
        }
    }
    var accountFlag: String { "uses_primary_" + rawValue }

    func prefKey(_ profileId: String) -> String { "own_\(key)_\(profileId)" }

    static func ofKey(_ key: String) -> OwnData? { OwnData(rawValue: key) }

    /// Whose copy a profile reads: its own when it keeps one, otherwise the first profile's. With no first profile known
    /// yet, its own file.
    static func owner(_ profileId: String, primaryId: String?, owns: Bool) -> String {
        guard let primaryId, !owns, profileId != primaryId else { return profileId }
        return primaryId
    }

    /// What a profile still reads from the first profile's lists (385: nothing is shared any more): whether its add-ons,
    /// and which of the other kinds, get their own copy now. Nothing for the first profile itself.
    static func sharedLeft(_ profileId: String, primaryId: String?, ownsAddons: Bool, owns: (OwnData) -> Bool) -> (Bool, [OwnData]) {
        guard let primaryId, profileId != primaryId else { return (false, []) }
        return (!ownsAddons, allCases.filter { !owns($0) })
    }
}

/// A profile's own picture, a link set on morivia.app (382): only an https link of the account's length is drawn.
enum PictureLink {
    static let maxLength = 1000
    static func acceptable(_ link: String) -> Bool {
        link.utf16.count <= maxLength && link.lowercased().hasPrefix("https://") && link.count > "https://".count
            && !link.unicodeScalars.contains { CharacterSet.whitespacesAndNewlines.union(.controlCharacters).contains($0) }
    }
}

/**
 * Settings of each profile's own (379): every profile reads and writes its own settings file, and since 383 a new profile
 * starts with its own (default) settings; Copy settings copies another profile's on request. The API keys and the Live TV
 * sources are not copied: the keys follow each integration's own-login choice, and every profile's Live TV sources stay in
 * the first profile's file as before.
 */
enum OwnSettings {
    static let prefix = "morivia_settings_"

    /// The keys of a settings file that are API keys, kept apart by the own-login choice.
    static let keyEntries: Set<String> = ["anime_skip_id", "introdb_key", "poster_pattern"]

    /**
     * Settings Copy settings leaves as the target has them (391): the order and hiding of the Home catalogs, and the
     * playback settings that follow the TV and what it is connected to (player, sound, picture, buffer).
     */
    static let keptOnCopySet: Set<String> = [
        "catalog_order", "hidden_catalogs",
        "player", "player_appletv", "anime_player", "anime_player_appletv", "mpv_on_fail", "mpv_decoding", "ass_into_video", "ass_styles",
        "audio_decoders", "downmix", "max_channels", "mix_keep_volume", "mix_lfe", "mix_center", "tunneling",
        "dolby_passthrough", "volume_boost", "night_level", "delay_per_output", "audio_delay",
        "dv5_convert", "dolby_vision", "no_dolby", "drop_hdr10_plus", "match_frame_rate", "match_resolution",
        "external_skip_times", "buffer_ahead", "buffer_start", "buffer_memory", "buffer_disk", "buffer_connections",
        "buffer_chunk", "long_buffer", "trailer_4k",
    ]

    /// Whether Copy settings leaves [key] as the target has it; a sound delay of each output too.
    static func keptOnCopy(_ key: String) -> Bool { keptOnCopySet.contains(key) || key.hasPrefix("audio_delay_") }

    /// Copies the settings of [from] to [to], keeping [to]'s own API keys and what [keptOnCopy] names (Edit profile > Copy settings).
    static func copy(from: String, to: String) {
        if from == to { return }
        let target = Prefs.named(prefix + to)
        target.replace(with: copied(Prefs.named(prefix + from).all, target.all, kept: keptOnCopy))
    }

    /**
     * What a profile's settings file holds after a copy: every setting of [source] but its API keys and Live TV sources,
     * plus the API keys and Live TV sources [target] had. What [kept] names stays as [target] had it too.
     */
    static func copied(_ source: [String: Any], _ target: [String: Any], kept: (String) -> Bool = { _ in false }) -> [String: Any] {
        func apart(_ key: String) -> Bool {
            let name = StoredForm.name(key)
            return keyEntries.contains(name) || name.hasPrefix("live_") || kept(name)
        }
        return source.filter { !apart($0.key) }.merging(target.filter { apart($0.key) }) { _, own in own }
    }
}

/**
 * Where the app opens after a profile is picked on Who's watching (382). Another profile always starts on Home. The same
 * profile again, its things already read on this TV, opens at once where it was left, with no loading screen; another
 * profile, or one not read yet (a fresh start), goes through the loading screen.
 */
enum ProfileSwitch {
    static func opensAtOnce(otherProfile: Bool, needsReading: Bool) -> Bool { !otherProfile && !needsReading }
}

/**
 * When the account's profile list was last read and put on this TV (395), so that Who's watching opened again a moment
 * later, or a profile entered from it, does not read the very same list once more. Kept in memory only.
 */
struct ProfileListMemory {
    private var account: String?
    private var at: Int64?
    private var whole = false
    /// The profiles' numbers on the account in that list.
    private(set) var numbers: Set<Int> = []

    static let recentMs: Int64 = 10_000

    /// A read begins: until it is [applied] nothing counts as read.
    mutating func begin() {
        at = nil
        whole = true
    }

    /// The list of [account] is on this TV, at [now] by the clock since the TV started. Not when a part of it [failed].
    mutating func applied(_ account: String?, _ numbers: Set<Int>, now: Int64) {
        guard whole, let account else { return }
        self.account = account
        self.numbers = numbers
        at = now
    }

    /// Something did not reach the account, or the account was left: the next read is a real one.
    mutating func failed() {
        at = nil
        whole = false
    }

    func recent(_ account: String?, now: Int64) -> Bool {
        guard let at, let account, account == self.account else { return false }
        return (0..<Self.recentMs).contains(now - at)
    }
}

/// A profile's name, theme and picture, written as one text to tell whether a side changed them.
struct ProfileParts: Equatable {
    /// Marks a text that holds theme and picture too.
    static let mark = "v2|"

    var name: String
    var theme: String
    var avatar: String

    var text: String { Self.mark + [name, theme, avatar].joined(separator: "|") }

    init(name: String, theme: String, avatar: String) {
        self.name = name
        self.theme = theme
        self.avatar = avatar
    }

    /// Nil for a text of an older Morivia. The name may hold the sign between the parts itself.
    init?(_ text: String?) {
        guard let text, text.hasPrefix(Self.mark) else { return nil }
        let parts = text.dropFirst(Self.mark.count).components(separatedBy: "|")
        guard parts.count >= 3 else { return nil }
        self.init(name: parts.dropLast(2).joined(separator: "|"), theme: parts[parts.count - 2], avatar: parts[parts.count - 1])
    }

    /**
     * What a profile is once this TV and the account meet, when either or both changed it since they last agreed (397): each
     * part as the side that changed it has it, and as this TV has it when both did. [sent] is what this TV last had there,
     * [seen] what it last saw there. Nil when it is not known what was there before: this TV's then counts.
     */
    static func met(here: String, sent: String, there: String, seen: String?) -> ProfileParts? {
        guard let here = Self(here), let sent = Self(sent), let there = Self(there), let seen = Self(seen) else { return nil }
        func part(_ of: KeyPath<Self, String>) -> String {
            here[keyPath: of] == sent[keyPath: of] && there[keyPath: of] != seen[keyPath: of] ? there[keyPath: of] : here[keyPath: of]
        }
        return Self(name: part(\.name), theme: part(\.theme), avatar: part(\.avatar))
    }
}

/// The short confirmations after a profile is saved (382): what was done, in this order, as keys of the texts.
enum ProfileNotices {
    /// [keysMissingNone]: Copy API keys was chosen but the profile had every key already (391), so none was filled in.
    static func afterSave(pinSet: Bool, wasLocked: Bool, pinRemoved: Bool, settingsCopied: Bool, keysCopied: Bool,
                          keysMissingNone: Bool = false) -> [String] {
        var out: [String] = []
        if pinSet { out.append(wasLocked ? "profile_pin_changed" : "profile_pin_saved") } else if pinRemoved { out.append("profile_pin_removed") }
        if settingsCopied { out.append("profile_settings_copied") }
        if keysCopied { out.append("profile_keys_copied") } else if keysMissingNone { out.append("profile_keys_none_missing") }
        return out
    }
}

/**
 * Profiles deleted on this TV whose removal the account has not taken yet (offline, or the call failed). Kept by the
 * account's profile number until the account has them gone, so the next fetch never brings such a profile back and every
 * fetch tries the removal again (380).
 */
enum PendingDeletes {
    /// The stored form: the numbers, comma separated.
    static func decode(_ raw: String?) -> Set<Int> {
        Set((raw ?? "").split(separator: ",").compactMap { Int(String($0).trimmed) }.filter { $0 > 0 })
    }

    static func encode(_ numbers: Set<Int>) -> String { numbers.filter { $0 > 0 }.sorted().map(String.init).joined(separator: ",") }

    /// A removal asked for: the number waits until the account answers.
    static func added(_ pending: Set<Int>, _ number: Int) -> Set<Int> { number > 0 ? pending.union([number]) : pending }

    /// What the account answered: taken (or already gone) clears the number; a failure keeps it for the next try.
    static func answered(_ pending: Set<Int>, _ number: Int, done: Bool) -> Set<Int> { done ? pending.subtracting([number]) : pending }

    /// The account's profile rows without those still being removed from this TV: none of them comes back here.
    static func withoutPending<T>(_ rows: [T], _ pending: Set<Int>, number: (T) -> Int) -> [T] {
        pending.isEmpty ? rows : rows.filter { !pending.contains(number($0)) }
    }
}

/**
 * A profile made here that becomes the account's first one (395). The account keeps its first profile's settings, plugins,
 * Collections and media servers in rows of the account itself, and those stay when the last profile is deleted. A profile
 * just made starts with its own, empty things instead: once the account holds it, and it alone, its copies take the place
 * of what lies there ([SharedSync]).
 *
 * Written down before the profile goes up ([sent]: its name, theme and picture as they were sent), so an app closed or a
 * net gone in between changes nothing: the next fetch sees on the account whether the profile got there.
 */
struct NewFirst: Equatable {
    var profileId: String
    var number: Int
    var taken: Bool
    var sent: String

    var text: String { [profileId, String(number), taken ? Self.takenWord : Self.askedWord, sent].joined(separator: "|") }

    init(profileId: String, number: Int, taken: Bool, sent: String) {
        self.profileId = profileId
        self.number = number
        self.taken = taken
        self.sent = sent
    }

    init?(_ text: String?) {
        let parts = (text ?? "").split(separator: "|", maxSplits: 3, omittingEmptySubsequences: false).map(String.init)
        guard parts.count == 4, !parts[0].isEmpty, let number = Int(parts[1]), number > 0,
              parts[2] == Self.askedWord || parts[2] == Self.takenWord else { return nil }
        self.init(profileId: parts[0], number: number, taken: parts[2] == Self.takenWord, sent: parts[3])
    }

    /// What the account's profiles say about it.
    enum Answer {
        /// Not there: it goes up again.
        case missing
        /// The only profile there, and as this TV sent it.
        case ours
        /// As this TV would have sent it, but there before: perhaps another device's. It is this profile now; nothing of it is replaced.
        case alike
        /// Another device's profile has its number, or the account has others too: what lies there is not touched.
        case notOurs
    }

    /**
     * [onAccount] is every profile there but those this TV is removing, by number, each as [sent] is written. [wasThere]:
     * the account took nothing, since it had a profile with this number already.
     */
    func answer(_ onAccount: [Int: String], wasThere: Bool = false) -> Answer {
        let same = onAccount.count == 1 && onAccount[number] == sent
        if wasThere { return same ? .alike : .notOurs }
        if onAccount.isEmpty { return .missing }
        return same ? .ours : .notOurs
    }

    /**
     * Whether a profile the account never had becomes its first one when it goes up now: it is first here ([first]) and the
     * account has no profile but those this TV is removing.
     */
    static func becomes(first: Bool, onAccount: any Sequence<Int>, removing: Set<Int>) -> Bool {
        first && onAccount.allSatisfy { removing.contains($0) }
    }

    private static let askedWord = "asked"
    private static let takenWord = "taken"
}
