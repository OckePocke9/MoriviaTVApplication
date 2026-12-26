import Foundation

/// Sends what was changed here a moment after the last change of several, and tells whether that moment is still to come.
@MainActor
final class LaterPush {
    private var task: Task<Void, Never>?
    private var number = 0

    private static let afterMs: Int64 = 2_000

    /// A change waits its moment, or is on its way right now.
    private(set) var underWay = false

    func soon(_ send: @escaping @MainActor () async -> Void) {
        task?.cancel()
        number += 1
        let mine = number
        underWay = true
        task = Task { @MainActor in
            try? await Task.sleep(for: .milliseconds(Self.afterMs))
            if !Task.isCancelled { await send() }
            if mine == number { underWay = false }
        }
    }

    func cancel() {
        task?.cancel()
        number += 1
        underWay = false
    }
}

/**
 * What the first profile has goes to the account and comes back on every TV: its settings, plugin repositories,
 * Collections and media servers (with their sign-ins), and the Essential/Advanced choice, one row each in `account_data`.
 * The newest change wins, kind by kind. The other profiles have rows of their own: [ProfileSettingsSync] and
 * [ProfileDataSync].
 *
 * The settings row also carries each profile's recent searches: the first profile's at the top, the others' in parts by
 * the account's profile number, so they all come back after signing out. Which settings go, and which stay on this TV,
 * says [StoredForm].
 */
@MainActor
final class SharedSync {
    enum Kind: String, CaseIterable {
        case settings, plugins, collections, experience, media = "media_servers"
    }

    /// Called after the account's copy of a kind was put on this TV.
    var applied: (Kind) -> Void = { _ in }
    /// The account's number (from 1) for a profile on this TV, or nil when it has none yet.
    var numberOf: (String) -> Int? = { _ in nil }
    /// Whether the account holds this profile (395): until it holds the first one, its rows are neither read nor written for it.
    var onAccount: (String) -> Bool = { _ in true }
    /// Whether this first profile was just made here (395, [NewFirst]): its own copies take the place of the account's rows.
    var replacesRows: (String) -> Bool = { _ in false }
    /// Called once those copies are on the account.
    var rowsReplaced: (String) -> Void = { _ in }
    /// Run with [newSession]: the other profiles' own settings start again too (379).
    var alsoNewSession: () -> Void = {}

    private let account: AccountStore
    private let profiles: ProfileStore
    private let marks = SyncMarks(Prefs.named("morivia_sync"), changed: "data_changed_", seen: "data_seen_")
    private let lock = SyncLock()
    private let push = LaterPush()
    /// The account's copy is being written here: that is no change of the viewer's.
    private var applying = false
    /// The first profile when the sets were last followed.
    private var followedFirst: String?

    static let experienceSet = "morivia_experience"
    static let searchSet = "morivia_search_"

    init(account: AccountStore, profiles: ProfileStore) {
        self.account = account
        self.profiles = profiles
        Prefs.listen { [weak self] name, keys in self?.changed(name, keys) }
    }

    private func setOf(_ kind: Kind) -> String? {
        guard let first = profiles.primaryId else { return nil }
        switch kind {
        case .settings: return OwnSettings.prefix + first
        case .plugins: return OwnData.plugins.file + first
        case .collections: return OwnData.collections.file + first
        case .media: return OwnData.media.file + first
        case .experience: return Self.experienceSet
        }
    }

    private func shared(_ kind: Kind, _ name: String) -> Bool { kind != .settings || StoredForm.sharedSetting(name) }

    private func changed(_ name: String, _ keys: [String]?) {
        if applying { return }
        if name.hasPrefix(Self.searchSet) {
            // A profile's recent searches travel in the settings row.
            guard profiles.profiles.contains(where: { Self.searchSet + $0.id == name }), keys?.contains(StoredForm.recentSearches) ?? true else { return }
            marks.changed(Kind.settings.rawValue)
        } else {
            guard let kind = Kind.allCases.first(where: { setOf($0) == name }) else { return }
            if let keys {
                guard keys.contains(where: { shared(kind, $0) && !(kind == .settings && StoredForm.ownHere($0)) }) else { return }
            }
            marks.changed(kind.rawValue)
        }
        sendSoon()
    }

    private func sendSoon() {
        guard account.signedIn else { return }
        push.soon { [weak self] in try? await self?.sync() }
    }

    /**
     * Forgets what this TV and the account last agreed on, at every sign-in and sign-out. The first sync after a sign-in
     * then always takes the account's copy: what this TV happens to hold never goes over the account's.
     */
    func newSession() {
        push.cancel()
        marks.forgetAll()
        alsoNewSession()
    }

    /// Another device made the account's first profile (395): the account's copies are its, and come here first.
    func firstElsewhere() {
        push.cancel()
        marks.forgetAll()
        watch()
    }

    /**
     * Called whenever profiles are loaded or changed. When the first profile was deleted and the next one is first now
     * (379), its own settings become the account's settings row, so the account follows this TV instead of handing it the
     * deleted profile's. The same for the plugins, Collections and media servers it kept for itself (395).
     */
    func watch() {
        let first = profiles.primaryId
        if let before = followedFirst, let first, first != before, !profiles.profiles.contains(where: { $0.id == before }) {
            marks.changed(Kind.settings.rawValue)
            for kind in OwnData.allCases where profiles.ownedDataBefore(first, kind) { marks.changed(kind.key) }
            sendSoon()
        }
        followedFirst = first
    }

    /// Whether a change here was not taken by the account although its moment has come (395).
    func waits() -> Bool {
        guard !push.underWay, let first = profiles.primaryId, onAccount(first) else { return false }
        return replacesRows(first) || marks.unsent()
    }

    /// Before Sign out (395): a change still waiting its moment, or not taken by the account before, goes now.
    func sendLast() async throws {
        let replacing = profiles.primaryId.map(replacesRows) ?? false
        if !push.underWay && !marks.unsent() && !replacing { return }
        push.cancel()
        try await sync()
    }

    /// Brings both sides up to date: the newer copy of each kind wins.
    func sync() async throws {
        guard account.signedIn, let user = account.userId else { return }
        try await lock.withLock {
            guard let first = profiles.primaryId, onAccount(first) else { return }
            let replacing = replacesRows(first)
            var theirs: [String: JSONObject] = [:]
            for case let row as JSONObject in parseArray(try await account.userGet("/rest/v1/account_data?user_id=eq.\(user)&select=kind,data,updated_at")) {
                theirs[row.str("kind")] = row
            }
            for kind in Kind.allCases {
                guard let set = setOf(kind) else { continue }
                try await sync(kind, Prefs.named(set), theirs[kind.rawValue], replacing: replacing && kind != .experience)
            }
            if replacing && profiles.primaryId == first { rowsReplaced(first) }
        }
    }

    private func sync(_ kind: Kind, _ prefs: Prefs, _ row: JSONObject?, replacing: Bool) async throws {
        let theirAt = row?.long("updated_at") ?? 0
        let theirs = row?.obj("data")
        marks.found(kind.rawValue, theirs, theirAt)
        // Read before the values: a change that comes after them moves it.
        let changedAt = marks.changedAt(kind.rawValue)
        let mine = encode(kind, prefs)
        let theirsHold = theirs.map { !StoredForm.decode($0) { shared(kind, $0) }.isEmpty } ?? false
        // What lies there is a deleted profile's: a first profile just made sends its own over it, empty or not.
        let step = replacing && row != nil ? SharedStep.send
            : sharedStep(theirsExist: row != nil, theirAt: theirAt, seenAt: marks.seenAt(kind.rawValue), changedAt: changedAt,
                         localEmpty: mine.isEmpty, theirsHold: theirsHold)
        switch step {
        case .nothing: return
        case .take:
            // Changed on another TV or the site since this TV last agreed with the account, or the first sync since signing
            // in: the account's copy comes here. A row this app cannot read changes nothing.
            if let theirs, sameForm(theirs) != sameForm(mine) {
                put(kind, prefs, theirs)
                applied(kind)
            }
            marks.taken(kind.rawValue, theirAt)
        case .send:
            // Changed here since: the account follows. The account had nothing yet: this TV's copy goes up.
            let at = marks.sendTime(readAt: changedAt, theirAt: theirAt)
            let body: JSONObject = ["kind": kind.rawValue, "data": mine, "updated_at": at]
            OwnWrites.sends(OwnWrites.rowOf("account_data", body))
            marks.sending(kind.rawValue, mine, readAt: changedAt)
            try await OwnWrites.around {
                try await account.userSend("POST", "/rest/v1/account_data?on_conflict=user_id,kind", body: jsonString([body]),
                                           prefer: "resolution=merge-duplicates,return=minimal")
            }
            marks.sent(kind.rawValue, at)
        }
    }

    /**
     * At every sign-in, before Who's watching (Sign in and Sign up also ask Essential or Advanced, 376): the account's own
     * choice comes to this TV; an account without one leaves this TV with none, so the choice is asked after the profile is
     * entered and then goes up to the account. No answer keeps this TV's choice as it is.
     */
    func takeExperienceAtSignIn() async throws {
        guard let user = account.userId else { return }
        let kind = Kind.experience
        try await lock.withLock {
            let rows = parseArray(try await account.userGet(
                "/rest/v1/account_data?user_id=eq.\(user)&kind=eq.\(kind.rawValue)&select=data,updated_at"))
            let prefs = Prefs.named(Self.experienceSet)
            if let theirs = rows.first as? JSONObject {
                put(kind, prefs, theirs.obj("data") ?? [:])
                marks.taken(kind.rawValue, theirs.long("updated_at") ?? 0)
            } else {
                applying = true
                prefs.clear()
                applying = false
            }
        }
    }

    // MARK: Sets to and from the account's form

    /// 1 for the first profile, the account's number (from 2) for another, nil while it has none.
    private func placeOf(_ id: String) -> Int? {
        if id == profiles.primaryId { return 1 }
        return numberOf(id).flatMap { (2...maxProfileNumber).contains($0) ? $0 : nil }
    }

    private func encode(_ kind: Kind, _ prefs: Prefs) -> JSONObject {
        guard kind == .settings else { return StoredForm.encode(prefs.all) }
        var searches: [Int: String] = [:]
        for profile in profiles.profiles {
            if let place = placeOf(profile.id) { searches[place] = Prefs.named(Self.searchSet + profile.id).string(StoredForm.recentSearches) ?? "" }
        }
        return StoredForm.settingsRow(prefs.all, searches: searches)
    }

    private func put(_ kind: Kind, _ prefs: Prefs, _ data: JSONObject) {
        applying = true
        defer { applying = false }
        if kind == .settings, let searches = StoredForm.searchesIn(data) {
            // The account's recent searches go to each profile here, by its place on the account.
            for profile in profiles.profiles {
                if let place = placeOf(profile.id) { Prefs.named(Self.searchSet + profile.id).put(StoredForm.recentSearches, searches[place]) }
            }
        }
        // A row written before 369 never had the poster address, sound delays and release groups: those stay here.
        let older = kind == .settings && data[StoredForm.format] == nil
        StoredForm.put(data, in: prefs, settings: kind == .settings, keep: { shared(kind, $0) }, stays: { older && StoredForm.since369($0) })
    }
}
