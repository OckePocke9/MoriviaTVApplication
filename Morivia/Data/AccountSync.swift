import Foundation
import Observation

/// Runs pieces of async work one after another, never two at once (Kotlin's Mutex.withLock).
@MainActor
final class SerialWork {
    private var tail: Task<Void, Never>?

    func run(_ work: @escaping @MainActor () async -> Void) async {
        let previous = tail
        let task = Task { @MainActor in
            await previous?.value
            await work()
        }
        tail = task
        await task.value
    }
}

/// Keeps a profile in step with the account: profiles, add-ons, library, watched marks and Continue Watching
/// are fetched from the account, and what the viewer does on this TV is sent back. Same tables, functions and
/// rules as the account's other TVs, so they all share one account.
@MainActor @Observable
final class AccountSync {
    @ObservationIgnored private let account: AccountStore
    @ObservationIgnored private let profiles: ProfileStore
    @ObservationIgnored private let addons: AddonStore
    @ObservationIgnored private let changed: () -> Void
    @ObservationIgnored private let prefs = Prefs.named("morivia_sync")
    @ObservationIgnored private let lock = SerialWork()

    /// Removes a profile and everything it kept on this TV; set by the app.
    @ObservationIgnored var removeProfile: (String) -> Void = { _ in }
    /// Runs at every fetch, after the profile's own data: shared settings and the library.
    @ObservationIgnored var alsoPull: () async -> Void = {}
    /// The library, watched marks and positions of a profile, by its account number; set by the history store.
    @ObservationIgnored var pullHistory: (Int, String) async throws -> Void = { _, _ in }

    private(set) var syncing = false
    private(set) var failed = false
    /// When the active profile was last fetched, or 0.
    private(set) var lastSynced: Int64 = 0

    // True while the account's add-ons are being put on this TV, so those changes are not sent back.
    @ObservationIgnored private var applying = false
    @ObservationIgnored private var addonsJob: Task<Void, Never>?

    init(account: AccountStore, profiles: ProfileStore, addons: AddonStore, changed: @escaping () -> Void) {
        self.account = account
        self.profiles = profiles
        self.addons = addons
        self.changed = changed
        addons.onChanged = { [weak self] in
            guard let self, !self.applying else { return }
            self.addonsChanged()
        }
    }

    /// This TV's id on the account.
    var clientId: String {
        if let id = prefs.string("client") { return id }
        let id = UUID().uuidString.lowercased()
        prefs.put("client", id)
        return id
    }

    private var active: Bool { account.signedIn }

    /// The add-on list changed on this TV: the account follows a moment later.
    private func addonsChanged() {
        guard AccountScope.sendsSetup, active, let profile = profiles.activeId else { return }
        addonsJob?.cancel()
        addonsJob = Task { @MainActor in
            try? await Task.sleep(for: .milliseconds(Self.addonsAfterMs))
            if Task.isCancelled { return }
            await lock.run { [self] in
                guard profiles.activeId == profile else { return }
                do {
                    followAccount()
                    try await pullProfiles()
                    guard let n = numberOf(profiles.primaryId) else { return }
                    try await syncAddons(n, profiles.primaryId ?? profile)
                } catch {
                    failed = true
                }
            }
        }
    }

    func showProfile() {
        lastSynced = profiles.activeId.map { prefs.long("at_\($0)") } ?? 0
        failed = false
    }

    /// The account's number for the active profile, or nil when the account has none for it yet.
    func number() -> Int? { numberOf(profiles.activeId) }

    func numberOf(_ id: String?) -> Int? {
        guard let id else { return nil }
        let n = prefs.int("number_\(id)")
        return n > 0 ? n : nil
    }

    /// What is remembered here belongs to one account on one server. When another one signs in,
    /// it is forgotten, so nothing from the last account is taken for this one's.
    private func followAccount() {
        guard let user = account.userId else { return }
        let owner = account.server.host + "|" + user
        if prefs.string("owner") == owner { return }
        let client = clientId
        // What a guest set up on this TV goes with them to their account; what another account left here does not.
        let carry = prefs.string("owner") == nil
        prefs.edit { $0.clear().put("client", client).put("owner", owner).put("carry", carry) }
        lastSynced = 0
    }

    // MARK: Fetching

    /// Fetches the account's copy. Without [force], not more often than every few minutes.
    @discardableResult
    func pull(force: Bool = false) -> Bool {
        guard active, let profile = profiles.activeId else { return false }
        showProfile()
        if !force && nowMs() - lastSynced < Self.pullEveryMs { return false }
        // Paced, never more often than its rules allow (`SyncPacing`).
        let now = SyncPacing.upNow()
        if !(force ? pacing.forced(profile, now) : pacing.entry(profile, now)) { return false }
        pullEverything(profile)
        return true
    }

    /// The app came to the front or went to the background. In front: everything when the last full fetch is
    /// fifteen minutes old, else what is watched (at most every two minutes), and a look every fifteen minutes.
    func foreground(_ open: Bool) {
        ticking?.cancel()
        ticking = nil
        pacing.inFront = open
        guard open else { return }
        if active, let profile = profiles.activeId,
           pacing.panel(profile, SyncPacing.upNow()) || pacing.activity(profile, SyncPacing.upNow()) {
            nudge?.cancel()
            nudge = Task { @MainActor in
                try? await Task.sleep(for: .milliseconds(SyncPacing.activityDelayMs))
                if Task.isCancelled || profiles.activeId != profile { return }
                pullEverything(profile)
            }
        }
        ticking = Task { @MainActor in
            while !Task.isCancelled {
                try? await Task.sleep(for: .milliseconds(SyncPacing.periodicMs))
                if Task.isCancelled { return }
                guard let now = profiles.activeId else { continue }
                if active && pacing.periodic(now, SyncPacing.upNow()) { pullEverything(now) }
            }
        }
    }

    /// True once this TV has had the open profile's add-on list from the account at least once.
    var addonListHere: Bool {
        guard AccountScope.sendsSetup else { return profiles.activeId.map { prefs.bool(Self.ownJoined + $0) } ?? false }
        guard let id = profiles.primaryId ?? profiles.activeId else { return false }
        return prefs.bool("addons_joined_\(id)")
    }

    @ObservationIgnored private let pacing = SyncPacing()
    @ObservationIgnored private var nudge: Task<Void, Never>?
    @ObservationIgnored private var ticking: Task<Void, Never>?

    /// What the account has forgotten on this TV after a sign-out: only this TV's id stays.
    func forgetAccount() {
        let client = clientId
        prefs.edit { $0.clear().put("client", client) }
        lastSynced = 0
    }

    private func pullEverything(_ profile: String) {
        Task { @MainActor in
            await lock.run { [self] in
                guard profiles.activeId == profile else { return }
                syncing = true
                failed = false
                defer { syncing = false }
                do {
                    followAccount()
                    try await pullProfiles()
                    if let n = number() {
                        if AccountScope.sendsSetup {
                            // Add-ons are shared by every profile here, so they follow the primary profile's on the account.
                            if let first = numberOf(profiles.primaryId) { try await syncAddons(first, profiles.primaryId ?? profile) }
                        } else {
                            try await takeAddons(n, profile)
                        }
                        try await pullHistory(n, profile)
                        changed()
                    }
                    await alsoPull()
                    if profiles.activeId == profile {
                        lastSynced = nowMs()
                        prefs.put("at_\(profile)", lastSynced)
                    }
                } catch {
                    failed = true
                }
            }
        }
    }

    /// Fetches the account's profiles on their own, so Who's watching has them straight after sign-in.
    func fetchProfiles() async {
        guard active else { return }
        await lock.run { [self] in
            // Start-up fetch: three tries, a few seconds apart, before it counts as failed.
            let fetched = await tryTimes(Self.profileTries, gap: .seconds(3)) {
                followAccount()
                try await pullProfiles()
            }
            if !fetched { failed = true }
        }
    }

    /// A TV with no profile yet takes the account's first one as its primary profile. The others are
    /// paired by name, and those the TV does not have are added.
    private func pullProfiles() async throws {
        let rows = parseArray(try await account.userRpc("sync_pull_profiles")).compactMap { $0 as? JSONObject }
        let locked = Set(parseArray(try await account.userRpc("sync_pull_profile_locks")).compactMap { $0 as? JSONObject }
            .filter { $0.bool("pin_enabled") }.compactMap { $0.int("profile_index") })
        for row in rows.sorted(by: { ($0.int("profile_index") ?? 0) < ($1.int("profile_index") ?? 0) }) {
            let n = row.int("profile_index") ?? 0
            let name = row.str("name").trimmed
            if n < 1 || name.isEmpty { continue }
            var local = profiles.profiles.first { prefs.int("number_\($0.id)") == n }
                ?? profiles.profiles.first { prefs.int("number_\($0.id)") == 0 && $0.name.caseInsensitiveCompare(name) == .orderedSame }
            // Added once only: a profile removed on this TV stays removed.
            if local == nil, !prefs.bool("added_\(n)"), profiles.profiles.count < maxProfiles {
                local = profiles.create(name, accountTheme(row) ?? themeFor(row.str("avatar_color_hex")), avatar: accountAvatar(row) ?? "")
            }
            if let local { prefs.edit { $0.put("number_\(local.id)", n).put("added_\(n)", true) } }
        }
        var byIndex: [Int: JSONObject] = [:]
        for row in rows { byIndex[row.int("profile_index") ?? 0] = row }
        if AccountScope.sendsSetup { try await sendProfiles(byIndex) } else { takeProfiles(byIndex) }
        // A lock set on the account locks the profile here, and one taken away there opens it here.
        let onAccount = Set(rows.compactMap { $0.int("profile_index") })
        for local in profiles.profiles {
            guard let n = numberOf(local.id), onAccount.contains(n) else { continue }
            if locked.contains(n) && !local.accountPin {
                var p = local; p.accountPin = true; profiles.update(p)
            } else if !locked.contains(n) && local.accountPin {
                var p = local; p.accountPin = false; p.pinHash = nil; profiles.update(p)
            }
        }
    }

    /// Asks the account whether [pin] opens the profile. Nil when the account could not be asked
    /// (offline, or the profile is not on the account): the TV then goes by the last PIN that was right.
    func checkPin(_ profile: Profile, _ pin: String) async -> Bool? {
        guard active, let n = numberOf(profile.id) else { return nil }
        guard let answer = try? await account.userRpc("verify_profile_pin", ["p_profile_id": n, "p_pin": pin]) else { return nil }
        return answer.trimmed == "true"
    }

    /// A profile changed on this TV (name or colour): the account follows straight away.
    func profilesChanged() {
        guard active else { return }
        Task { @MainActor in
            await lock.run { [self] in
                do { followAccount(); try await pullProfiles() } catch { failed = true }
            }
        }
    }

    /// A profile removed on this TV goes from the account too, with what the account kept for it.
    func profileDeleted(_ profileId: String) {
        guard let n = numberOf(profileId) else { return }
        if !AccountScope.sendsSetup {
            // The account keeps the profile. That it was here once stays remembered, so it does not come back by itself.
            forgetLinks(profileId)
            return
        }
        prefs.edit { $0.remove("number_\(profileId)").remove("sent_\(profileId)").remove("seen_\(profileId)").remove("added_\(n)") }
        guard active, let user = account.userId else { return }
        Task { @MainActor in
            do { try await account.userSend("DELETE", "/rest/v1/profiles?user_id=eq.\(user)&profile_index=eq.\(n)") } catch { failed = true }
        }
    }

    /// A PIN chosen or taken away on this TV goes to the account, so every TV asks for the same one.
    func setPin(_ profileId: String, _ pin: String?) {
        guard AccountScope.sendsSetup, active else { return }
        Task { @MainActor in
            await lock.run { [self] in
                do {
                    followAccount()
                    try await pullProfiles()
                    guard let n = numberOf(profileId) else { return }
                    _ = try await account.userRpc("set_profile_pin", ["p_profile_id": n, "p_pin": pin ?? ""])
                    if var p = profiles.profiles.first(where: { $0.id == profileId }) { p.accountPin = pin != nil; profiles.update(p) }
                } catch {
                    failed = true
                }
            }
        }
    }

    /// The other way: a profile made or renamed on this TV goes to the account, so a new account
    /// gets the profile its owner makes here. A name changed on the account comes to the TV, unless
    /// the profile was changed here since the two last agreed.
    private func sendProfiles(_ onAccount: [Int: JSONObject]) async throws {
        var taken = Set(onAccount.keys)
        for p in profiles.profiles { taken.insert(prefs.int("number_\(p.id)")) }
        for local in profiles.profiles {
            var n = prefs.int("number_\(local.id)")
            if n == 0 {
                guard let free = (1...maxProfiles).first(where: { !taken.contains($0) }) else { continue }
                n = free
                taken.insert(n)
                prefs.edit { $0.put("number_\(local.id)", n).put("added_\(n)", true) }
            }
            let row = onAccount[n]
            // Name, theme and picture: what this TV last sent, and what it last saw on the account.
            let here = profileState(local.name, local.theme.key, local.avatar)
            let sent = prefs.string("sent_\(local.id)")
            let seen = prefs.string("seen_\(local.id)")
            let theirs = row?.str("name").trimmed ?? ""
            let theirTheme = row.flatMap(accountTheme)
            let theirAvatar = row.flatMap(accountAvatar)
            let there = profileState(theirs.isEmpty ? local.name : theirs, theirTheme?.key ?? local.theme.key, theirAvatar ?? local.avatar)
            let push: () async throws -> Void = { [self] in
                _ = try await account.userRpc("sync_push_profile", [
                    "p_profile_id": n, "p_name": local.name, "p_avatar_color_hex": String(format: "#%06X", local.theme.accentHex),
                    "p_theme": local.theme.key, "p_avatar": local.avatar])
                prefs.edit { $0.put("sent_\(local.id)", here).put("seen_\(local.id)", here) }
            }
            if row == nil && sent != nil {
                // It was on the account and is there no longer: removed on the site or on another TV, so it goes
                // from this one too. The account decides which profiles there are, also when none is left.
                prefs.edit { $0.remove("number_\(local.id)").remove("sent_\(local.id)").remove("seen_\(local.id)").remove("added_\(n)") }
                removeProfile(local.id)
            } else if row == nil {
                // Not on the account yet.
                try await push()
            } else if sent == nil {
                // The two met for the first time: nothing is overwritten on either side.
                prefs.edit { $0.put("sent_\(local.id)", here).put("seen_\(local.id)", there) }
            } else if !sent!.hasPrefix(Self.stateV2) || sent != here {
                // Last sent by an older Morivia, or changed here since it was last sent.
                try await push()
            } else if seen != there {
                // Changed on the account (the site or another TV), and untouched here.
                var p = local
                p.name = theirs.isEmpty ? local.name : theirs
                p.theme = theirTheme ?? local.theme
                p.avatar = theirAvatar ?? local.avatar
                profiles.update(p)
                prefs.edit { $0.put("sent_\(local.id)", there).put("seen_\(local.id)", there) }
            } else if row!.isNull("theme") || row!.isNull("avatar") {
                // The account has no theme or picture yet (set from the site, or by an older Morivia).
                try await push()
            }
        }
    }

    /// The account's name, theme and picture for each profile it has here. Nothing goes the other way: a profile made
    /// on this TV stays on it, and one changed here keeps the change until the account's copy changes.
    private func takeProfiles(_ onAccount: [Int: JSONObject]) {
        for local in profiles.profiles {
            guard let n = numberOf(local.id) else { continue }
            guard let row = onAccount[n] else {
                // It was on the account and is there no longer: it goes from this TV too. One that never reached the
                // account is this TV's own.
                let wasThere: Bool = prefs.string("sent_\(local.id)") != nil
                forgetLinks(local.id)
                prefs.remove("added_\(n)")
                if wasThere { removeProfile(local.id) }
                continue
            }
            let name: String = row.str("name").trimmed
            var p = local
            if !name.isEmpty { p.name = name }
            if let theme = accountTheme(row) { p.theme = theme }
            if let avatar = accountAvatar(row) { p.avatar = avatar }
            let there = profileState(p.name, p.theme.key, p.avatar)
            if prefs.string("sent_\(local.id)") != nil && prefs.string("seen_\(local.id)") == there { continue }
            if p != local { profiles.update(p) }
            prefs.edit { $0.put("sent_\(local.id)", there).put("seen_\(local.id)", there) }
        }
    }

    /// What ties a profile here to the account's.
    private func forgetLinks(_ id: String) {
        prefs.edit { e in
            for key in ["number_", "sent_", "seen_", Self.ownJoined, Self.ownKnown, Self.ownOrder] { e.remove(key + id) }
        }
    }

    private func profileState(_ name: String, _ theme: String, _ avatar: String) -> String { "\(Self.stateV2)\(name)|\(theme)|\(avatar)" }

    /// The profile's theme on the account, or nil when it has none or one this Morivia does not know.
    private func accountTheme(_ row: JSONObject) -> MoriviaTheme? {
        row.isNull("theme") ? nil : MoriviaTheme(rawValue: row.str("theme"))
    }

    /// The profile's picture on the account ("" for the initial), or nil when it has none or one this Morivia does not draw.
    private func accountAvatar(_ row: JSONObject) -> String? {
        guard !row.isNull("avatar") else { return nil }
        let a = row.str("avatar")
        return a.isEmpty || moriviaAvatars.contains(a) ? a : nil
    }

    private func themeFor(_ hex: String) -> MoriviaTheme {
        guard let wanted = UInt32(hex.removingPrefix("#"), radix: 16) else { return .original }
        func distance(_ c: UInt32) -> Int {
            let r = Int((c >> 16) & 255) - Int((wanted >> 16) & 255)
            let g = Int((c >> 8) & 255) - Int((wanted >> 8) & 255)
            let b = Int(c & 255) - Int(wanted & 255)
            return r * r + g * g + b * b
        }
        return MoriviaTheme.allCases.min { distance($0.accentHex) < distance($1.accentHex) } ?? .original
    }

    /// Keeps the add-on list the same on this TV and on the account, both ways: an add-on added,
    /// taken away, switched off or moved on one side is added, taken away or moved on the other.
    private func syncAddons(_ n: Int, _ profile: String) async throws {
        guard let user = account.userId else { return }
        // [profile] is the first profile, whose list every profile shares; the one in use may be another.
        let inUse = profiles.activeId
        let rows = parseArray(try await account.userGet("/rest/v1/addons?user_id=eq.\(user)&profile_id=eq.\(n)&select=url,sort_order,enabled"))
            .compactMap { $0 as? JSONObject }.sorted { ($0.int("sort_order") ?? 0) < ($1.int("sort_order") ?? 0) }
        // By the address the TV knows an add-on by; the account's own spelling is kept for writing back.
        var remote: [(String, JSONObject)] = []
        for row in rows {
            let url = AddonStore.normalize(row.str("url"))
            if !remote.contains(where: { $0.0 == url }) { remote.append((url, row)) }
        }
        let remoteUrls = Set(remote.map { $0.0 })
        func remoteRow(_ url: String) -> JSONObject? { remote.first { $0.0 == url }?.1 }
        let on = remote.filter { $0.1["enabled"] == nil || $0.1.bool("enabled") }.map { $0.0 }
        var known = Set(prefs.stringSet("addons_\(profile)").map(AddonStore.normalize))
        var skip = prefs.stringSet("addons_skip_\(profile)")
        func here() -> [String] { addons.addons.map(\.manifestUrl) }
        // An account with nothing where this TV knew several: its list was started over, so this TV fills it again.
        if remote.isEmpty && known.count >= 2 { known.removeAll() }
        var firstJoin = false
        if !prefs.bool("addons_joined_\(profile)") {
            firstJoin = true
            // Add-ons another account left on this TV stay on the TV only.
            if !prefs.bool("carry", true) { skip.formUnion(here().filter { !remoteUrls.contains($0) }) }
            prefs.edit { $0.put("addons_joined_\(profile)", true).put("addons_skip_\(profile)", skip) }
        }
        applying = true
        defer { applying = false }
        if firstJoin {
            // Defaults a guest was given by an earlier build leave this TV unless the account has them itself: nothing
            // goes up to an account because it was a default.
            let drop = guestDefaultsToDrop(remote: remoteUrls, here: addons.guestDefaults)
            for a in addons.addons where drop.contains(a.manifestUrl) { addons.remove(a) }
            addons.forgetGuestDefaults()
        }
        // Taken away or switched off on the account: goes from this TV too.
        let gone = addons.addons.filter { (known.contains($0.manifestUrl) && !remoteUrls.contains($0.manifestUrl))
            || (remoteUrls.contains($0.manifestUrl) && !on.contains($0.manifestUrl)) }
        for a in gone { addons.remove(a) }
        known.formIntersection(Set(on))
        // New on the account: installed here.
        for url in on where !known.contains(url) {
            var installed = here().contains(url)
            if !installed { installed = (try? await addons.install(url)) != nil }
            if installed { known.insert(url) }
        }
        guard profiles.activeId == inUse else { return }
        // Taken away here: goes from the account.
        for url in known.filter({ !here().contains($0) }) {
            let theirs = remoteRow(url)?.str("url") ?? url
            try await account.userSend("DELETE", "/rest/v1/addons?user_id=eq.\(user)&profile_id=eq.\(n)&url=eq." + urlEncode(theirs))
            known.remove(url)
        }
        let mine = here().filter { !skip.contains($0) && (!remoteUrls.contains($0) || on.contains($0)) }
        let theirs = on.filter { mine.contains($0) }
        let last = prefs.string("addons_order_\(profile)")
        if let last, mine.joined(separator: "\n") == last, theirs.count == mine.count, theirs != mine {
            // Only the order changed, and it changed on the account.
            _ = await addons.arrange(theirs + here().filter { !theirs.contains($0) }, silently: true)
        } else if mine != theirs {
            // Added or moved here: the account takes this TV's list.
            let body: [JSONObject] = mine.enumerated().compactMap { i, url in
                guard let addon = addons.addons.first(where: { $0.manifestUrl == url }) else { return nil }
                return ["profile_id": n, "url": remoteRow(url)?.str("url") ?? url, "name": addon.name, "sort_order": i, "enabled": true]
            }
            if !body.isEmpty {
                try await account.userSend("POST", "/rest/v1/addons?on_conflict=user_id,profile_id,url", body: jsonString(body),
                                           prefer: "resolution=merge-duplicates,return=minimal")
            }
        }
        let now = here().filter { !skip.contains($0) }
        known.formUnion(now)
        prefs.edit { $0.put("addons_\(profile)", known).put("addons_order_\(profile)", now.joined(separator: "\n")) }
    }

    /**
     * The profile's own add-ons as the account has them: new ones are installed here, ones taken away or switched off
     * there go from here, and a changed order is followed. An add-on added or taken away on this TV stays so on this TV.
     * Nothing is sent.
     */
    private func takeAddons(_ n: Int, _ profile: String) async throws {
        guard let user = account.userId else { return }
        let rows: [JSONObject] = parseArray(try await account.userGet("/rest/v1/addons?user_id=eq.\(user)&profile_id=eq.\(n)&select=url,sort_order,enabled"))
            .compactMap { $0 as? JSONObject }
            .sorted { ($0.int("sort_order") ?? 0) < ($1.int("sort_order") ?? 0) }
        var on: [String] = []
        for row in rows where row["enabled"] == nil || row.bool("enabled") {
            let url: String = AddonStore.normalize(row.str("url"))
            if !url.isEmpty && !on.contains(url) { on.append(url) }
        }
        guard profiles.activeId == profile else { return }
        // What this TV took before; an earlier build kept the first profile's under another name.
        let joined: Bool = prefs.bool(Self.ownJoined + profile)
        let known: Set<String> = joined
            ? prefs.stringSet(Self.ownKnown + profile)
            : Set(prefs.stringSet("addons_\(profile)").map(AddonStore.normalize))
        let before: [String] = addons.addons.map(\.manifestUrl)
        let wanted: [String] = on.filter { !known.contains($0) && !before.contains($0) }
        let fetched: [String: Addon] = await Self.manifests(wanted)
        guard profiles.activeId == profile else { return }
        let here: [Addon] = addons.addons
        // Taken away or switched off on the account: goes from this TV too.
        let kept: [Addon] = here.filter { on.contains($0.manifestUrl) || !known.contains($0.manifestUrl) }
        let order: String = on.joined(separator: "\n")
        var next: [Addon]
        if prefs.string(Self.ownOrder + profile) == order {
            next = kept + wanted.compactMap { fetched[$0] }
        } else {
            next = on.compactMap { url in kept.first { $0.manifestUrl == url } ?? fetched[url] }
            next += kept.filter { !on.contains($0.manifestUrl) }
        }
        next = next.distinct { $0.id }
        if next.map(\.manifestUrl) != here.map(\.manifestUrl) {
            applying = true
            addons.replace(next, for: profile)
            applying = false
        }
        // One that did not answer is not known yet: it is asked for again at the next fetch.
        let taken: [String] = on.filter { known.contains($0) || before.contains($0) || fetched[$0] != nil }
        let whole: Bool = taken.count == on.count
        prefs.edit { e in
            e.put(Self.ownKnown + profile, taken)
            e.put(Self.ownJoined + profile, true)
            e.put(Self.ownOrder + profile, whole ? order : nil)
        }
    }

    /// The manifests of several add-ons, asked for at the same time; one that does not answer is left out.
    private static func manifests(_ urls: [String]) async -> [String: Addon] {
        if urls.isEmpty { return [:] }
        return await withTaskGroup(of: (String, Addon?).self) { group -> [String: Addon] in
            for url in urls {
                group.addTask { (url, try? await AddonStore.fetchManifest(url)) }
            }
            var out: [String: Addon] = [:]
            for await (url, addon) in group { if let addon { out[url] = addon } }
            return out
        }
    }

    /// The profile's own list has been taken from the account; its addresses then, and the account's order.
    private static let ownJoined = "own_addons_joined_"
    private static let ownKnown = "own_addons_known_"
    private static let ownOrder = "own_addons_order_"
    /// Marks a profile state that holds theme and picture too.
    private static let stateV2 = "v2|"
    private static let pullEveryMs: Int64 = 5 * 60_000
    /// Tries at fetching the account's profiles (three, three seconds apart).
    private static let profileTries = 3
    private static let addonsAfterMs = 3_000
}

/// The guest defaults given by an earlier build that leave this TV when a profile first joins an account: every one
/// the account does not have itself, also when the account has no add-ons. Nothing goes up because it was a default.
func guestDefaultsToDrop(remote: Set<String>, here defaults: [String]) -> [String] {
    defaults.filter { !remote.contains($0) }
}
