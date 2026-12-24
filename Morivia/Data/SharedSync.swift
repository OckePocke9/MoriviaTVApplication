import Foundation
import Observation

/**
 * A profile's settings, plugin repositories, Collections and media servers (with their sign-ins) as the account has
 * them. Every profile has its own: the first profile's are in the account's `account_data`, the others' in rows with
 * their number. Same kinds and value format on every TV, so all apps share one account. This app takes them and, while
 * [AccountScope.sendsSetup] is off, sends none.
 *
 * Kept out: the keys of integrations (KeySync), Live TV sources, sound delays per output, caches of the last links and
 * release groups, and what belongs to the Apple TV alone, such as which player opens a source.
 */
@MainActor
final class SharedSync {
    enum Kind: String, CaseIterable {
        case settings
        case plugins
        case collections
        case experience
        case media = "media_servers"
    }

    private let account: AccountStore
    private let profiles: ProfileStore
    private let state = Prefs.named("morivia_sync")
    private let lock = SerialWork()
    /// Sets just written from the account: their change is not sent back.
    private var quiet: Set<String> = []
    private var pushTask: Task<Void, Never>?

    /// Called after the account's copy of a kind was put on this TV.
    var applied: (Kind) -> Void = { _ in }

    private static let pushAfter: Duration = .seconds(2)
    /// The account's number (1 to 6) for a profile on this TV; set by the app.
    var numberOf: (String?) -> Int? = { _ in nil }

    private static let privateKeys: Set<String> = [
        "anime_skip_id", "introdb_key", "last_links", "poster_pattern", "recent_binge", "search_history",
        // The Apple TV has players of its own, and its own picture and sound output.
        "player", "anime_player", ProfileSettings.playerKey, ProfileSettings.animePlayerKey, "audio_decoders", "downmix",
        "max_channels", "tunneling", "dolby_passthrough", "volume_boost", "night_level", "delay_per_output", "dv5_convert",
        "dolby_vision", "no_dolby", "drop_hdr10_plus", "match_frame_rate", "match_resolution", "external_skip_times",
        "long_buffer", "trailer_4k",
    ]
    private static let privatePrefixes = ["binge_", "audio_delay", "live_", "mpv_", "ass_", "mix_", "buffer_", "@"]

    init(account: AccountStore, profiles: ProfileStore) {
        self.account = account
        self.profiles = profiles
        Prefs.changed = { [weak self] name, keys in
            Task { @MainActor in self?.changed(name, keys) }
        }
    }

    private func fileOf(_ kind: Kind) -> String? {
        profiles.primaryId.map { Self.file(kind, $0) }
    }

    /// Where profile [id] keeps a kind on this TV.
    private static func file(_ kind: Kind, _ id: String) -> String {
        switch kind {
        case .settings: return "morivia_settings_\(id)"
        case .plugins: return "morivia_plugins_\(id)"
        case .collections: return "morivia_collections_\(id)"
        case .experience: return "morivia_experience"
        case .media: return "morivia_media_\(id)"
        }
    }

    /// Follows the first profile's sets; called whenever profiles are loaded or changed.
    func watch() {}

    private func shared(_ kind: Kind, _ key: String) -> Bool {
        kind != .settings || (!Self.privateKeys.contains(key) && !Self.privatePrefixes.contains { key.hasPrefix($0) })
    }

    private func changedKey(_ kind: Kind) -> String { "data_changed_\(kind.rawValue)" }
    private func seenKey(_ kind: Kind) -> String { "data_seen_\(kind.rawValue)" }

    private func changed(_ name: String, _ keys: [String]?) {
        guard AccountScope.sendsSetup else { return }
        if quiet.remove(name) != nil { return }
        guard let kind = Kind.allCases.first(where: { fileOf($0) == name }) else { return }
        if let keys, !keys.contains(where: { shared(kind, $0) }) { return }
        state.put(changedKey(kind), nowMs())
        schedulePush()
    }

    private func schedulePush() {
        guard account.signedIn else { return }
        pushTask?.cancel()
        pushTask = Task { @MainActor in
            try? await Task.sleep(for: Self.pushAfter)
            if Task.isCancelled { return }
            try? await sync()
        }
    }

    /**
     * The open profile's own copy of each kind from the account, whenever it has changed there since this TV last took
     * it. A change made on this TV stays until then. Nothing is sent.
     */
    private func takeOwn() async throws {
        guard account.signedIn, let user = account.userId, let id = profiles.activeId else { return }
        let first: Bool = id == profiles.primaryId
        let number: Int? = numberOf(id)
        // A profile made on this TV only has nothing on the account.
        guard first || number != nil else { return }
        var failure: Error?
        await lock.run { [self] in
            do {
                var rows: [(Kind, JSONObject)] = []
                if first {
                    let text: String = try await account.userGet("/rest/v1/account_data?user_id=eq.\(user)&select=kind,data,updated_at")
                    for row in Self.objects(text) {
                        guard let kind = Kind(rawValue: row.str("kind")), kind != .experience else { continue }
                        rows.append((kind, row))
                    }
                } else {
                    let settings: String = try await account.userRpc("sync_pull_profile_settings")
                    for row in Self.objects(settings) where row.int("profile_index") == number { rows.append((.settings, row)) }
                    let data: String = try await account.userRpc("sync_pull_profile_data")
                    for row in Self.objects(data) where row.int("profile_index") == number {
                        guard let kind = Kind(rawValue: row.str("kind")), kind != .experience else { continue }
                        rows.append((kind, row))
                    }
                }
                guard profiles.activeId == id else { return }
                for (kind, row) in rows {
                    guard let data = row.obj("data") else { continue }
                    // The row's own time, as it stands: another one means the account's copy has changed.
                    let stamp: String = "\(row["updated_at"] ?? "")"
                    let seen: String = Self.ownSeen + kind.rawValue + "_" + id
                    if state.string(seen) == stamp { continue }
                    decode(kind, Prefs.named(Self.file(kind, id)), data)
                    state.put(seen, stamp)
                    applied(kind)
                }
            } catch {
                failure = error
            }
        }
        if let failure { throw failure }
    }

    private static func objects(_ text: String) -> [JSONObject] { parseArray(text).compactMap { $0 as? JSONObject } }

    /// The time of the account's copy a profile last took, by kind and profile.
    private static let ownSeen = "own_seen_"

    /// Forgets what profile [id] took from the account, when it goes from this TV.
    func forget(_ id: String) {
        state.edit { e in
            for kind in Kind.allCases { e.remove(Self.ownSeen + kind.rawValue + "_" + id) }
        }
    }

    /// Brings both sides up to date: the newer copy of each kind wins.
    func sync() async throws {
        guard AccountScope.sendsSetup else {
            try await takeOwn()
            return
        }
        guard account.signedIn, let user = account.userId else { return }
        var failure: Error?
        await lock.run { [self] in
            do {
                let rows: [JSONObject] = parseArray(try await account.userGet("/rest/v1/account_data?user_id=eq.\(user)&select=kind,data,updated_at"))
                    .compactMap { $0 as? JSONObject }
                var remote: [String: JSONObject] = [:]
                for row in rows { remote[row.str("kind")] = row }
                for kind in Kind.allCases {
                    guard let file = fileOf(kind) else { continue }
                    let prefs = Prefs.named(file)
                    let theirs: JSONObject? = remote[kind.rawValue]
                    let theirAt: Int64 = theirs?.long("updated_at") ?? 0
                    let changedAt: Int64 = state.long(changedKey(kind))
                    let seenAt: Int64 = state.long(seenKey(kind))
                    let mine: JSONObject = encode(kind, prefs)
                    if let theirs, theirAt > seenAt, theirAt >= changedAt {
                        // Changed on another TV or the site since this TV last agreed with the account.
                        let data: JSONObject = theirs.obj("data") ?? [:]
                        if jsonString(data) != jsonString(mine) {
                            quiet.insert(file)
                            decode(kind, prefs, data)
                            applied(kind)
                        }
                        state.edit { $0.put(seenKey(kind), theirAt).put(changedKey(kind), theirAt) }
                    } else if changedAt > theirAt || (theirs == nil && !mine.isEmpty) {
                        // Changed here since: the account follows. The account had nothing yet: this TV's copy goes up.
                        let at: Int64 = changedAt > 0 ? changedAt : nowMs()
                        let body: [JSONObject] = [["kind": kind.rawValue, "data": mine, "updated_at": at]]
                        try await account.userSend("POST", "/rest/v1/account_data?on_conflict=user_id,kind", body: jsonString(body),
                                                   prefer: "resolution=merge-duplicates,return=minimal")
                        state.edit { $0.put(seenKey(kind), at).put(changedKey(kind), at) }
                    }
                }
            } catch {
                failure = error
            }
        }
        if let failure { throw failure }
    }

    /**
     * At every sign-in, before Who's watching (Android build 376: Sign in and Sign up also ask Essential or Advanced):
     * the account's own choice comes to this TV and counts as seen; an account without one leaves this TV with none,
     * without anything going up, so the choice is asked after the profile is entered and then goes up to the account.
     * No answer keeps this TV's choice as it is.
     */
    func takeExperienceAtSignIn() async throws {
        guard let user = account.userId else { return }
        var failure: Error?
        await lock.run { [self] in
            do {
                let kind: Kind = .experience
                let rows: [JSONObject] = parseArray(try await account.userGet(
                    "/rest/v1/account_data?user_id=eq.\(user)&kind=eq.\(kind.rawValue)&select=data,updated_at"))
                    .compactMap { $0 as? JSONObject }
                let theirs: JSONObject? = rows.first
                let file = "morivia_experience"
                let prefs = Prefs.named(file)
                // Written from the account: the change this makes is not sent back.
                quiet.insert(file)
                if let theirs {
                    decode(kind, prefs, theirs.obj("data") ?? [:])
                    let at: Int64 = theirs.long("updated_at") ?? 0
                    state.edit { $0.put(seenKey(kind), at).put(changedKey(kind), at) }
                } else {
                    prefs.clear()
                }
            } catch {
                failure = error
            }
        }
        if let failure { throw failure }
    }

    // MARK: Sets to and from JSON (the shared typed format: b, i, l, f, s, ss)

    private func encode(_ kind: Kind, _ prefs: Prefs) -> JSONObject {
        var out: JSONObject = [:]
        for (key, value) in prefs.all where shared(kind, key) {
            switch value {
            case let n as NSNumber:
                if CFGetTypeID(n) == CFBooleanGetTypeID() {
                    out[key] = ["t": "b", "v": n.boolValue]
                } else if CFNumberIsFloatType(n) {
                    out[key] = ["t": "f", "v": n.doubleValue]
                } else {
                    out[key] = ["t": "i", "v": n.intValue]
                }
            case let s as String: out[key] = ["t": "s", "v": s]
            case let list as [String]: out[key] = ["t": "ss", "v": list.sorted()]
            default: continue
            }
        }
        return out
    }

    private func decode(_ kind: Kind, _ prefs: Prefs, _ data: JSONObject) {
        prefs.edit { e in
            // What is not shared stays as it is on this TV.
            for key in prefs.keys where shared(kind, key) { e.remove(key) }
            for (key, raw) in data where shared(kind, key) {
                guard let o = raw as? JSONObject else { continue }
                switch o.str("t") {
                case "b": e.put(key, o.bool("v"))
                case "i": e.put(key, o.int("v") ?? 0)
                case "l": e.put(key, o.long("v") ?? 0)
                case "f": e.put(key, o.double("v") ?? 0)
                case "s": e.put(key, o.str("v"))
                case "ss": e.put(key, Set(o.strings("v")))
                default: break
                }
            }
        }
    }
}
