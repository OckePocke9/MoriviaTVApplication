import Foundation

// The account's rows of single profiles: the settings of profiles 2 to 6, the lists such a profile keeps for itself, and
// every profile's service choices. The newer side wins everywhere, as for the first profile's rows ([SharedSync]).

/// The time a row was written, as the account answers a write; now when it cannot be read.
private func answeredAt(_ answer: String) -> Int64 {
    serverTimeMs(answer.trimmed.trimmingCharacters(in: ["\""])) ?? nowMs()
}

/// The rows of an answer.
private func rows(_ text: String) -> [JSONObject] { parseArray(text).compactMap { $0 as? JSONObject } }

/**
 * The settings of profiles 2 to 6, one row each in `profile_settings` (379): a row changed elsewhere since this TV last saw
 * it comes here; a set changed here since goes up; a profile with no row yet sends its settings once.
 */
@MainActor
final class ProfileSettingsSync {
    /// The account's number (from 1) for a profile on this TV, or nil when it has none yet.
    var numberOf: (String) -> Int? = { _ in nil }
    /// Called with the profile whose settings came from the account.
    var applied: (String) -> Void = { _ in }

    private let account: AccountStore
    private let profiles: ProfileStore
    private let clientId: () -> String
    private let marks = SyncMarks(Prefs.named("morivia_sync"), changed: "own_settings_changed_", seen: "own_settings_seen_")
    private let lock = SyncLock()
    private let push = LaterPush()
    private var applying = false

    init(account: AccountStore, profiles: ProfileStore, clientId: @escaping () -> String) {
        self.account = account
        self.profiles = profiles
        self.clientId = clientId
        Prefs.listen { [weak self] name, keys in self?.changed(name, keys) }
    }

    private func changed(_ name: String, _ keys: [String]?) {
        guard !applying, name.hasPrefix(OwnSettings.prefix) else { return }
        let id = String(name.dropFirst(OwnSettings.prefix.count))
        guard id != profiles.primaryId, profiles.profiles.contains(where: { $0.id == id }) else { return }
        if let keys, !keys.contains(where: { StoredForm.ownRowSetting($0) && !StoredForm.ownHere($0) }) { return }
        marks.changed(id)
        guard account.signedIn else { return }
        push.soon { [weak self] in try? await self?.sync() }
    }

    /// Forgets what this TV and the account last agreed on, at every sign-in and sign-out.
    func newSession() {
        push.cancel()
        marks.forgetAll()
    }

    /// Whether a change here was not taken by the account although its moment has come (395).
    func waits() -> Bool { !push.underWay && marks.unsent { numberOf($0) != nil } }

    /// Before Sign out (395): a change still waiting its moment, or not taken by the account before, goes now.
    func sendLast() async throws {
        if !push.underWay && !marks.unsent() { return }
        push.cancel()
        try await sync()
    }

    /// Brings both sides up to date for every profile but the first.
    func sync() async throws {
        guard account.signedIn else { return }
        try await lock.withLock {
            var remote: [Int: JSONObject] = [:]
            for row in rows(try await account.userRpc("sync_pull_profile_settings")) { remote[row.int("profile_index") ?? 0] = row }
            let first = profiles.primaryId
            for id in profiles.profiles.map(\.id) where id != first {
                guard let number = numberOf(id), (2...maxProfileNumber).contains(number) else { continue }
                try await sync(id, number, remote[number])
            }
        }
    }

    private func sync(_ id: String, _ number: Int, _ row: JSONObject?) async throws {
        let prefs = Prefs.named(OwnSettings.prefix + id)
        let theirAt = row.flatMap { serverTimeMs($0.str("updated_at")) } ?? 0
        let theirs = row?.obj("data")
        marks.found(id, theirs, theirAt)
        // Read before the values: a change that comes after them moves it.
        let changedAt = marks.changedAt(id)
        let mine = StoredForm.settings(prefs.all, keep: StoredForm.ownRowSetting)
        let theirsHold = theirs.map { !StoredForm.decode($0, keep: StoredForm.ownRowSetting).isEmpty } ?? false
        switch sharedStep(theirsExist: row != nil, theirAt: theirAt, seenAt: marks.seenAt(id), changedAt: changedAt,
                          localEmpty: mine.isEmpty, theirsHold: theirsHold) {
        case .nothing: return
        case .take:
            // What never goes to the account (keys, Live TV sources, private ones) stays as it is on this TV.
            if let theirs, sameForm(theirs) != sameForm(mine) {
                applying = true
                StoredForm.put(theirs, in: prefs, settings: true, keep: StoredForm.ownRowSetting)
                applying = false
                applied(id)
            }
            marks.taken(id, theirAt)
        case .send:
            marks.sending(id, mine, readAt: changedAt)
            let answer = try await OwnWrites.around {
                try await account.userRpc("sync_push_profile_settings",
                                          ["p_profile_index": number, "p_data": mine, "p_origin_client_id": clientId()])
            }
            marks.sent(id, answeredAt(answer))
        }
    }

    /// A deleted profile's marks go with it; the account removes its row with the profile.
    func forget(_ id: String) { marks.forget(id) }
}

/**
 * The plugins, Collections and media servers a profile 2 to 6 keeps for itself (382), one document per profile and kind in
 * `profile_data`, in the same form as the account's row of that kind. Only the kinds a profile keeps of its own go up and
 * come back. What is in a document is never written down: media servers can hold sign-ins.
 */
@MainActor
final class ProfileDataSync {
    var numberOf: (String) -> Int? = { _ in nil }
    /// Called with the profile and kind whose document came from the account.
    var applied: (String, OwnData) -> Void = { _, _ in }

    private let account: AccountStore
    private let profiles: ProfileStore
    private let clientId: () -> String
    private let marks = SyncMarks(Prefs.named("morivia_sync"), changed: "own_data_changed_", seen: "own_data_seen_")
    private let lock = SyncLock()
    private let push = LaterPush()
    private var applying = false

    init(account: AccountStore, profiles: ProfileStore, clientId: @escaping () -> String) {
        self.account = account
        self.profiles = profiles
        self.clientId = clientId
        Prefs.listen { [weak self] name, _ in self?.changed(name) }
    }

    private func changed(_ name: String) {
        guard !applying, let kind = OwnData.allCases.first(where: { name.hasPrefix($0.file) }) else { return }
        let id = String(name.dropFirst(kind.file.count))
        guard id != profiles.primaryId, profiles.profiles.contains(where: { $0.id == id }), profiles.ownsData(id, kind) else { return }
        marks.changed(mark(id, kind))
        guard account.signedIn else { return }
        push.soon { [weak self] in try? await self?.sync() }
    }

    func newSession() {
        push.cancel()
        marks.forgetAll()
    }

    /// A profile now keeps a kind of its own: its document is brought up to date at once (382).
    func ownChanged() {
        guard account.signedIn else { return }
        Task { try? await sync() }
    }

    /// A profile's own list was just copied from another's (385): it goes to the account with the next sync.
    func markChanged(_ id: String, _ kind: OwnData) { marks.changed(mark(id, kind)) }

    /// Whether a change here was not taken by the account although its moment has come (395).
    func waits() -> Bool {
        !push.underWay && marks.unsent { numberOf(String($0.split(separator: "_").last ?? "")) != nil }
    }

    /// Before Sign out (395): a change still waiting its moment, or not taken by the account before, goes now.
    func sendLast() async throws {
        if !push.underWay && !marks.unsent() { return }
        push.cancel()
        try await sync()
    }

    /// Brings both sides up to date for every list a profile keeps of its own.
    func sync() async throws {
        guard account.signedIn else { return }
        try await lock.withLock {
            var remote: [String: JSONObject] = [:]
            for row in rows(try await account.userRpc("sync_pull_profile_data")) { remote["\(row.int("profile_index") ?? 0)/\(row.str("kind"))"] = row }
            let first = profiles.primaryId
            for id in profiles.profiles.map(\.id) where id != first {
                guard let number = numberOf(id), (2...maxProfileNumber).contains(number) else { continue }
                for kind in OwnData.allCases where profiles.ownsData(id, kind) {
                    try await sync(id, number, kind, remote["\(number)/\(kind.key)"])
                }
            }
        }
    }

    private func sync(_ id: String, _ number: Int, _ kind: OwnData, _ row: JSONObject?) async throws {
        let prefs = Prefs.named(kind.file + id)
        let document = mark(id, kind)
        let theirAt = row.flatMap { serverTimeMs($0.str("updated_at")) } ?? 0
        let theirs = row?.obj("data")
        marks.found(document, theirs, theirAt)
        // Read before the values: a change that comes after them moves it.
        let changedAt = marks.changedAt(document)
        let mine = StoredForm.encode(prefs.all)
        let theirsHold = theirs.map { !StoredForm.decode($0).isEmpty } ?? false
        switch sharedStep(theirsExist: row != nil, theirAt: theirAt, seenAt: marks.seenAt(document), changedAt: changedAt,
                          localEmpty: mine.isEmpty, theirsHold: theirsHold) {
        case .nothing: return
        case .take:
            if let theirs, sameForm(theirs) != sameForm(mine) {
                applying = true
                StoredForm.put(theirs, in: prefs, settings: false)
                applying = false
                applied(id, kind)
            }
            marks.taken(document, theirAt)
        case .send:
            // One that cannot go up now stops none of the others.
            do {
                marks.sending(document, mine, readAt: changedAt)
                let answer = try await OwnWrites.around {
                    try await account.userRpc("sync_push_profile_data", ["p_profile_index": number, "p_kind": kind.key, "p_data": mine,
                                                                         "p_origin_client_id": clientId()])
                }
                marks.sent(document, answeredAt(answer))
            } catch {
                if calledOff(error) { throw error }
            }
        }
    }

    /// A deleted profile's marks go with it; the account removes its documents with the profile.
    func forget(_ id: String) { OwnData.allCases.forEach { marks.forget(mark(id, $0)) } }

    private func mark(_ id: String, _ kind: OwnData) -> String { "\(kind.key)_\(id)" }
}

/**
 * The choices a profile makes about its services (395): where Library and Continue Watching come from, what is taken from
 * TMDB, which rating sites show and how debrid services are used. They stand in the same sets as sign-ins and keys, so only
 * the names listed here ever leave the TV, each with the kind of value it has. Everything else in those sets (keys, tokens,
 * names, sync times, anything added later) stays where it is.
 */
enum ProfileChoices: String, CaseIterable {
    case tracking, tmdb, mdblist, debrid

    /// Where this TV keeps a profile's, the profile's id after it.
    var file: String {
        switch self {
        case .tracking: return "morivia_sources_"
        case .tmdb: return "morivia_tmdb_"
        case .mdblist: return "morivia_mdblist_"
        case .debrid: return "morivia_debrid_"
        }
    }

    /// The choices that go to the account, with the kind of each value ([StoredForm]).
    var kinds: [String: String] {
        switch self {
        case .tracking:
            return ["library": "s", "progress": "s", "similar": "s", "ratings": "s", "trakt_window_days": "i", "trakt_comments": "b",
                    "mdblist_hidden": "ss"]
        case .tmdb: return ["language": "s", "off": "ss", "enriching": "b"]
        case .mdblist: return ["ratings_on": "b", "ratings_home": "b", "sites_off": "ss", "sites_order": "s"]
        case .debrid: return ["resolve": "b", "prepare": "i"]
        }
    }

    /// The choices among a set's [values], in the account's form.
    func encode(_ values: [String: Any]) -> JSONObject {
        StoredForm.encode(values) { kinds[$0] != nil }.filter { ($0.value as? JSONObject)?.str("t") == kinds[$0.key] }
    }

    /// This group's choices in the account's [document]; nil when it does not have the group, which is then left alone.
    func decode(_ document: JSONObject) -> [String: Any]? {
        guard let theirs = document.obj(rawValue) else { return nil }
        return StoredForm.decode(theirs) { kinds[$0] != nil && theirs.obj($0)?.str("t") == kinds[$0] }
    }

    /// Puts [values] in place of the group's choices; one that is not among them is as it starts. Nothing else is touched.
    func write(_ values: [String: Any], to editor: Prefs.Editor) {
        for key in kinds.keys { editor.put(key, values[key]) }
    }

    /// Every group in [sets], also one without any choice made (all of it is as it starts).
    static func document(_ sets: [ProfileChoices: [String: Any]]) -> JSONObject {
        var out: JSONObject = [:]
        for (group, values) in sets { out[group.rawValue] = group.encode(values) }
        return out
    }

    /// Whether no choice was ever made in [document]: then there is nothing to send.
    static func nothingChosen(_ document: JSONObject) -> Bool { allCases.allSatisfy { document.obj($0.rawValue)?.isEmpty ?? true } }
}

/**
 * Every profile's service choices on the account, one document each (395), the first profile's too: after a sign-in the
 * account's document comes here, a choice made here goes up a moment later, and an account without a document takes this
 * TV's once. Sign-ins and keys stay on each TV.
 */
@MainActor
final class ProfileChoicesSync {
    var numberOf: (String) -> Int? = { _ in nil }
    /// Whose set a profile uses for a group: its own, or the first profile's while it uses that one's login.
    var ownerOf: (String, ProfileChoices) -> String = { id, _ in id }
    /// Called with the profile whose choices came from the account, and the groups that changed.
    var applied: (String, Set<ProfileChoices>) -> Void = { _, _ in }

    private let account: AccountStore
    private let profiles: ProfileStore
    private let clientId: () -> String
    private let marks = SyncMarks(Prefs.named("morivia_sync"), changed: "choices_changed_", seen: "choices_seen_")
    private let lock = SyncLock()
    private let push = LaterPush()
    private var applying = false

    init(account: AccountStore, profiles: ProfileStore, clientId: @escaping () -> String) {
        self.account = account
        self.profiles = profiles
        self.clientId = clientId
        Prefs.listen { [weak self] name, keys in self?.changed(name, keys) }
    }

    /// A set emptied as a whole (no keys) is a profile being cleared from this TV, never a choice.
    private func changed(_ name: String, _ keys: [String]?) {
        guard !applying, let keys, let group = ProfileChoices.allCases.first(where: { name.hasPrefix($0.file) }) else { return }
        let id = String(name.dropFirst(group.file.count))
        guard profiles.profiles.contains(where: { $0.id == id }), keys.contains(where: { group.kinds[$0] != nil }) else { return }
        marks.changed(id)
        guard account.signedIn else { return }
        push.soon { [weak self] in await self?.sync() }
    }

    func setOf(_ id: String, _ group: ProfileChoices) -> Prefs { Prefs.named(group.file + id) }

    func newSession() {
        push.cancel()
        marks.forgetAll()
    }

    /// Whether a change here was not taken by the account although its moment has come (395).
    func waits() -> Bool { !push.underWay && marks.unsent { numberOf($0) != nil } }

    /// Before Sign out (395): a choice still waiting its moment, or not taken by the account before, goes now.
    func sendLast() async {
        if !push.underWay && !marks.unsent() { return }
        push.cancel()
        await sync()
    }

    /// Brings both sides up to date for every profile. What fails is tried again at the next fetch, and stops nothing else.
    func sync() async {
        guard account.signedIn else { return }
        try? await lock.withLock {
            var remote: [Int: JSONObject] = [:]
            for row in rows(try await account.userRpc("sync_pull_profile_choices")) { remote[row.int("profile_index") ?? 0] = row }
            for id in profiles.profiles.map(\.id) {
                guard let number = numberOf(id), (1...maxProfileNumber).contains(number) else { continue }
                try await sync(id, number, remote[number])
            }
        }
    }

    private func sync(_ id: String, _ number: Int, _ row: JSONObject?) async throws {
        let own = ProfileChoices.allCases.filter { ownerOf(id, $0) == id }
        let theirAt = row.flatMap { serverTimeMs($0.str("updated_at")) } ?? 0
        let theirs = row?.obj("data")
        marks.found(id, theirs, theirAt)
        // Read before the values: a change that comes after them moves it.
        let changedAt = marks.changedAt(id)
        var sets: [ProfileChoices: [String: Any]] = [:]
        for group in own { sets[group] = setOf(id, group).all }
        let mine = ProfileChoices.document(sets)
        let theirsHold = theirs.map { data in own.contains { !($0.decode(data) ?? [:]).isEmpty } } ?? false
        switch sharedStep(theirsExist: row != nil, theirAt: theirAt, seenAt: marks.seenAt(id), changedAt: changedAt,
                          localEmpty: ProfileChoices.nothingChosen(mine), theirsHold: theirsHold) {
        case .nothing: return
        case .take:
            var changed = Set<ProfileChoices>()
            for group in own {
                guard let values = group.decode(theirs ?? [:]), sameForm(group.encode(values)) != sameForm(mine.obj(group.rawValue) ?? [:]) else { continue }
                applying = true
                setOf(id, group).edit { group.write(values, to: $0) }
                applying = false
                changed.insert(group)
            }
            marks.taken(id, theirAt)
            if !changed.isEmpty { applied(id, changed) }
        case .send:
            marks.sending(id, mine, readAt: changedAt)
            let answer = try await OwnWrites.around {
                try await account.userRpc("sync_push_profile_choices",
                                          ["p_profile_index": number, "p_data": mine, "p_origin_client_id": clientId()])
            }
            marks.sent(id, answeredAt(answer))
        }
    }

    /// A deleted profile's marks go with it; the account removes its document with the profile.
    func forget(_ id: String) { marks.forget(id) }
}
