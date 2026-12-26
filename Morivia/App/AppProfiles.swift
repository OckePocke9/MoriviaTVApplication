import Foundation

/// What the app does with a profile's things: reading them, its own lists and logins, copying between profiles, its PIN
/// and its removal. The port of those parts of `AppGraph.kt`, build 396.
extension AppModel {
    // MARK: Following the account

    /// What the profiles' settings, lists, choices and keys on the account tell the app, and what still waits to go there.
    func wireProfileSync() {
        sharedSync.applied = { [weak self] kind in self?.sharedArrived(kind) }
        sharedSync.numberOf = { [weak self] id in self?.sync.numberOf(id) }
        sharedSync.onAccount = { [weak self] id in self?.sync.onAccount(id) ?? true }
        sharedSync.replacesRows = { [weak self] id in self?.sync.replacesRows(id) ?? false }
        sharedSync.rowsReplaced = { [weak self] id in self?.sync.rowsReplaced(id) }
        sharedSync.alsoNewSession = { [weak self] in
            self?.ownSettings.newSession()
            self?.ownData.newSession()
            self?.ownChoices.newSession()
        }
        sync.firstMade = { [weak self] in Task { try? await self?.sharedSync.sync() } }
        sync.firstElsewhere = { [weak self] in self?.sharedSync.firstElsewhere() }
        ownSettings.numberOf = { [weak self] id in self?.sync.numberOf(id) }
        ownSettings.applied = { [weak self] id in
            guard let self, self.profiles.activeId == id else { return }
            self.loadSettings(id)
            if self.screen == .main { self.loadHome() }
        }
        ownData.numberOf = { [weak self] id in self?.sync.numberOf(id) }
        ownData.applied = { [weak self] id, kind in
            guard let self, self.profiles.activeId == id, self.profiles.ownsData(id, kind) else { return }
            self.reloadOwnData(id, kind)
        }
        ownChoices.numberOf = { [weak self] id in self?.sync.numberOf(id) }
        ownChoices.ownerOf = { [weak self] id, group in self?.choicesOwner(id, group) ?? id }
        ownChoices.applied = { [weak self] id, groups in self?.choicesArrived(id, groups) }
        sync.ownDataChanged = { [weak self] id, kind in
            guard let self else { return }
            if self.profiles.activeId == id { self.reloadOwnData(id, kind) }
            self.ownData.ownChanged()
        }
        sync.ownDataSent = { [weak self] in try? await self?.ownData.sync() }
        sync.ownAddonsChanged = { [weak self] id in if self?.profiles.activeId == id { self?.reloadAddons(id) } }
        sync.sharedOnAccount = { [weak self] id in self?.sharedOnAccount(id) }
        sync.othersWait = { [weak self] in self?.othersWait() ?? false }
        sync.sendOthers = { [weak self] in await self?.sendOthers() }
        sync.alsoPull = { [weak self] in try await self?.pullOthers() }
    }

    private func othersWait() -> Bool {
        if sharedSync.waits() || ownSettings.waits() || ownData.waits() || ownChoices.waits() { return true }
        guard let id = profiles.activeId, sync.numberOf(id) != nil else { return false }
        return keySync.unsent() || importer.hoursWait(id)
    }

    /// Each part on its own: one that fails leaves the others going.
    private func sendOthers() async {
        if sharedSync.waits() { try? await sharedSync.sendLast() }
        if ownSettings.waits() { try? await ownSettings.sendLast() }
        if ownData.waits() { try? await ownData.sendLast() }
        if ownChoices.waits() { await ownChoices.sendLast() }
        if keySync.unsent() { await syncKeys() }
        if let id = profiles.activeId { await importer.sendAgain(id) }
    }

    /// Each part on its own (385): one that fails keeps what this TV has, the others still run, and the fetch tells it
    /// failed once all have run.
    private func pullOthers() async throws {
        let parts = FetchParts()
        await parts.run { try await self.sharedSync.sync() }
        await parts.run { try await self.ownSettings.sync() }
        await parts.run { try await self.ownData.sync() }
        await parts.run { await self.ownChoices.sync() }
        await syncKeys()
        try Task.checkCancellation()
        if parts.failed { throw AccountError(message: "part not read") }
    }

    /// The account's copy of something every profile shares was put on this TV: the stores take it up.
    private func sharedArrived(_ kind: SharedSync.Kind) {
        guard let id = profiles.activeId else { return }
        let first = profiles.primaryId ?? id
        switch kind {
        case .settings: loadSettings(id)
        // A profile that keeps its own plugins, Collections or media servers is not changed by the first one's (382).
        case .plugins:
            if !profiles.ownsData(id, .plugins) {
                plugins.loadFor(first)
                Task { await plugins.fetchMissing() }
            }
        case .collections: if !profiles.ownsData(id, .collections) { collections.loadFor(first) }
        case .experience: experience.reload()
        case .media: if !profiles.ownsData(id, .media) { media.loadFor(first) }
        }
        if screen == .main { loadHome() }
    }

    /// Whether Continue Watching follows Morivia: chosen, or the service chosen for it is not connected on this TV (395).
    var progressFromMorivia: Bool {
        switch sources.progress {
        case TrackingSources.trakt: return !trakt.connected
        case TrackingSources.simkl: return !simkl.connected
        case TrackingSources.mdblist: return !mdblist.connected
        default: return true
        }
    }

    /// Whose set holds a profile's choices of one kind: TMDB's and the debrid services' stand with the login it uses.
    private func choicesOwner(_ id: String, _ group: ProfileChoices) -> String {
        switch group {
        case .tmdb: return loginsOf(id, .tmdb)
        case .debrid: return loginsOf(id, .debrid)
        default: return id
        }
    }

    /**
     * Choices of profile [id] came from the account (395). The profile in use reads them at a quiet moment, never in a
     * fade or while something plays; Home's rows do not depend on them, and what does shows it by itself.
     */
    private func choicesArrived(_ id: String, _ groups: Set<ProfileChoices>) {
        Task {
            await until { self.playing == nil && !RootFade.shared.fading }
            guard let active = profiles.activeId else { return }
            for group in groups where choicesOwner(active, group) == id {
                switch group {
                case .tracking:
                    let before = sources.progress
                    loadSources(id)
                    // As when it is chosen here: the service now followed brings its positions.
                    if sources.progress != before && !progressFromMorivia {
                        let service = sources.progress
                        Task { await syncService(service) }
                    }
                case .tmdb: tmdb.readChoices()
                case .mdblist: mdblist.readChoices()
                case .debrid: debrid.readChoices()
                }
            }
            refreshNumbers()
        }
    }

    // MARK: Reading a profile's things

    /**
     * The profile's own settings (379), with the API keys of whoever's keys it uses and every profile's Live TV sources
     * from the first profile's set.
     */
    private func loadSettings(_ id: String) {
        settings.loadFor(id, keysFrom: loginsOf(id, .skipTimes), liveFrom: profiles.primaryId ?? id)
        experience.loadFor(id)
    }

    private func loadSources(_ id: String) {
        sources.loadFor(id, oldSimilar: settings.similarSource, traktConnected: trakt.connected, simklConnected: simkl.connected)
    }

    /// Points every store at the profile's own things and starts its background syncs. Nothing is shared between profiles;
    /// only an integration can still take the first profile's login (a debrid code sign-in, which can't be copied).
    func loadProfileData(_ id: String) {
        loadedProfile = id
        makeListsOwn(id)
        loadSettings(id)
        addons.loadFor(profiles.ownsAddons(id) ? id : profiles.primaryId ?? id)
        debrid.loadFor(loginsOf(id, .debrid))
        history.loadFor(id)
        profileTotals = readTotals(id)
        Task { await importer.open(id) }
        // One viewer's search is not left on the screen for the next.
        search.reset()
        calendar.clear()
        live.loadFor(id)
        collections.loadFor(ownerOf(id, .collections))
        simkl.loadFor(id)
        trakt.loadFor(id)
        mdblist.loadFor(id, keyFrom: loginsOf(id, .mdblistKey))
        loadSources(id)
        tmdb.loadFor(loginsOf(id, .tmdb))
        media.loadFor(ownerOf(id, .media))
        plugins.loadFor(ownerOf(id, .plugins))
        sharedSync.watch()
        // The services' and the account's news (watched marks, progress, plugins) change what Home shows. On the way
        // straight into Home they are asked for once that fade has ended, so the rows they change are not rebuilt inside it.
        Task { await afterEntry(); await plugins.refresh() }
        // Every connected service brings its watched marks; only the Watch Progress source brings positions.
        Task { await afterEntry(); await syncTrakt() }
        Task { await afterEntry(); await syncSimkl() }
        Task { await afterEntry(); await syncMdblist() }
        Task { await afterEntry(); sync.pull() }
        // Morivia's own history counts in Hours watched once the account has brought it (389).
        Task {
            await afterEntry()
            // After the account's fetch started above has ended (at most a minute), so Morivia's own history is here.
            try? await Task.sleep(for: .seconds(1))
            await until(60_000) { !self.sync.syncing }
            requestImport()
        }
        refreshHourly()
    }

    /// The profile in use reads its add-ons again; Home follows.
    private func reloadAddons(_ id: String) {
        addons.loadFor(profiles.ownsAddons(id) ? id : profiles.primaryId ?? id)
        reloadHomeOnHome()
    }

    /// On another page Home follows a moment later from its own reload (380).
    private func reloadHomeOnHome() { if screen == .main && mainTab == .home { loadHome() } }

    /// Whose plugins, Collections or media servers a profile reads: its own, or the first profile's (382).
    private func ownerOf(_ id: String, _ kind: OwnData) -> String {
        OwnData.owner(id, primaryId: profiles.primaryId, owns: profiles.ownsData(id, kind))
    }

    /// The profile in use reads its list of [kind] again; Home follows.
    private func reloadOwnData(_ id: String, _ kind: OwnData) {
        let owner = ownerOf(id, kind)
        switch kind {
        case .plugins:
            plugins.loadFor(owner)
            Task { await plugins.fetchMissing() }
        case .collections: collections.loadFor(owner)
        case .media: media.loadFor(owner)
        }
        reloadHomeOnHome()
    }

    // MARK: Lists of its own

    /// A profile just made on this TV (379): any but the first starts with an add-on list of its own, empty; nothing is
    /// added or copied. The account is told once the profile is there.
    func startOwnAddons(_ id: String) {
        if id == profiles.primaryId { return }
        if profiles.startsOwnAddons(id) {
            addons.startEmpty(id)
            sync.ownListStarted(id)
        }
        profiles.setOwnAddons(id, true)
        sync.setOwnAddons(id)
    }

    /// The same for its plugins, Collections and media servers (382).
    func startOwnData(_ id: String) {
        if id == profiles.primaryId { return }
        for kind in OwnData.allCases {
            if profiles.startsOwnData(id, kind) { Prefs.named(kind.file + id).clear() }
            profiles.setOwnData(id, kind, true)
        }
        sync.setOwnData(id, OwnData.allCases)
    }

    /**
     * Every profile keeps its own add-ons, plugins, Collections and media servers (385: lists are no longer shared between
     * profiles). A profile that still used the first profile's gets its own copy of them once, and is kept as its own from
     * then on, here and on the account, so nobody loses a list. Returns true when something was copied.
     */
    @discardableResult
    func makeListsOwn(_ id: String) -> Bool {
        guard let first = profiles.primaryId, id != first, profiles.profiles.contains(where: { $0.id == id }) else { return false }
        let (addonsLeft, data) = OwnData.sharedLeft(id, primaryId: first, ownsAddons: profiles.ownsAddons(id)) { profiles.ownsData(id, $0) }
        if addonsLeft {
            _ = profiles.startsOwnAddons(id)
            Prefs.named("morivia_addons_\(id)", .file).replace(with: Prefs.named("morivia_addons_\(first)", .file).all)
            profiles.setOwnAddons(id, true)
            sync.setOwnAddons(id)
        }
        for kind in data {
            _ = profiles.startsOwnData(id, kind)
            Prefs.named(kind.file + id).replace(with: Prefs.named(kind.file + first).all)
            profiles.setOwnData(id, kind, true)
            ownData.markChanged(id, kind)
        }
        if !data.isEmpty { sync.setOwnData(id, data) }
        return addonsLeft || !data.isEmpty
    }

    /// The account says a profile here uses the first profile's lists (385): it keeps, or once makes, its own.
    private func sharedOnAccount(_ id: String) {
        guard makeListsOwn(id), profiles.activeId == id else { return }
        reloadAddons(id)
        OwnData.allCases.forEach { reloadOwnData(id, $0) }
    }

    // MARK: Logins of its own

    /// Whose login a profile uses for an integration: its own, or the first profile's.
    private func loginsOf(_ id: String, _ login: SharedLogin) -> String {
        profiles.ownsLogin(id, login) ? id : profiles.primaryId ?? id
    }

    private func emptyLogin(_ id: String, _ login: SharedLogin) {
        switch login {
        case .debrid: debrid.deleteFor(id)
        case .tmdb: tmdb.deleteFor(id)
        case .skipTimes: settings.clearKeysOf(id)
        case .mdblistKey: mdblist.deleteKeyFor(id)
        }
    }

    /// Gives the profile in use a login of its own for an integration (empty the first time), or takes it back to the first
    /// profile's. The first profile's logins are never touched by this.
    func changeOwnLogin(_ login: SharedLogin, _ own: Bool) {
        guard let id = profiles.activeId, id != profiles.primaryId, profiles.ownsLogin(id, login) != own else { return }
        if own && profiles.startsOwnLogin(id, login) { emptyLogin(id, login) }
        profiles.setOwnLogin(id, login, own)
        let from = loginsOf(id, login)
        switch login {
        case .debrid: debrid.loadFor(from)
        case .tmdb: tmdb.loadFor(from)
        case .skipTimes: loadSettings(id)
        case .mdblistKey: mdblist.loadFor(id, keyFrom: from)
        }
    }

    /// A new profile starts with no keys of its own (383): every integration is its own and empty, unless Copy API keys
    /// gives it another profile's.
    func startOwnKeys(_ id: String) {
        markKeysStarted(id)
        if id == profiles.primaryId { return }
        for login in SharedLogin.allCases {
            if profiles.startsOwnLogin(id, login) { emptyLogin(id, login) }
            profiles.setOwnLogin(id, login, true)
        }
    }

    private var arrivedMarks: Prefs { Prefs.named("morivia_profiles_391") }

    /// Once, at the first start of 391: the profiles already on this TV keep their keys exactly as they are.
    func recordProfilesOnce() {
        let marks = arrivedMarks
        if marks.bool("recorded") { return }
        let known = ArrivedKeys.firstRecord(alreadyRecorded: false, known: marks.stringSet("known"), here: profiles.profiles.map(\.id))
        marks.edit { $0.put("known", known).put("recorded", true) }
    }

    private func markKeysStarted(_ id: String) {
        let known = arrivedMarks.stringSet("known")
        if !known.contains(id) { arrivedMarks.put("known", known.union([id])) }
    }

    /// A profile that arrived from the account starts with its own empty keys, as one made in the editor (391): once, so a
    /// later choice on the Sign-in row in Settings > Integrations stays as chosen.
    func ownKeysOnArrival(_ id: String) {
        let marks = arrivedMarks
        if ArrivedKeys.needsOwnKeys(id, primaryId: profiles.primaryId, recorded: marks.bool("recorded"), known: marks.stringSet("known")) {
            startOwnKeys(id)
        }
    }

    // MARK: Its PIN

    /// Whether a PIN change goes to the account first (391): while signed in, the lock is the account's.
    var pinsOnAccount: Bool { account.signedIn }

    /**
     * Sets or takes away profile [id]'s PIN (391). On an account the account is asked first and the lock on this TV changes
     * only at its yes; without one it is stored here at once. Nil when the change was saved, else the notice (a strings key)
     * that says why it was not.
     */
    func changePin(_ id: String, _ pin: String?, current: String?) async -> String? {
        switch await sync.setPin(id, pin, current: current) {
        case .saved: return nil
        case .noAccount:
            if let profile = profiles.profiles.first(where: { $0.id == id }) { profiles.update(profile.withPin(pin)) }
            return nil
        case .lockedElsewhere: return "pin_already"
        case .refused: return "pin_wrong"
        case .notSent: return "profile_pin_not_saved"
        }
    }

    /// Asks the account, as the pad for a first PIN opens on profile [id], whether it got one elsewhere meanwhile (395).
    /// The answer is there long before two PINs are typed, see [lockedElsewhere].
    func askLock(_ id: String) -> Task<Bool, Never>? {
        guard pinsOnAccount else { return nil }
        return Task { await sync.lockedElsewhere(id) }
    }

    /// What [askLock] heard, waited for a moment at most; without an answer the change itself tells.
    func lockedElsewhere(_ asked: Task<Bool, Never>?) async -> Bool {
        guard let asked else { return false }
        var locked = false
        _ = await withTimeout(Self.lockAsked) { locked = await asked.value }
        return locked
    }

    /**
     * Checks a profile's PIN (378): an account's lock is checked by the account, which locks the PIN for three minutes after
     * five wrong tries in a row (386). A profile without an account, or an account's profile while the account cannot be
     * asked (then the last PIN that was right), keeps the same rule on this TV.
     */
    func checkPin(_ profile: Profile, _ pin: String) async -> PinAnswer {
        let until = pinGuard.blockedUntil(profile.id)
        if until > 0 { return PinAnswer(ok: false, blockedUntil: until) }
        if profile.accountPin, let said = await sync.checkPin(profile, pin) {
            let answer = pinGuard.fromAccount(profile.id, ok: said.ok, retryAfterSeconds: said.retryAfterSeconds)
            // The last PIN that was right is kept, for when the account cannot be asked.
            if answer.ok, let here = profiles.profiles.first(where: { $0.id == profile.id }), !here.pinMatches(pin) {
                profiles.update(here.withPin(pin))
            }
            return answer
        }
        // Given up with Back while the account was asked: no answer, and no try either.
        if Task.isCancelled { return PinAnswer(ok: false, unchecked: true) }
        // The account could not be asked and this TV never saw the PIN right: nothing to check against, and no try counts.
        if !PinAnswer.checkableHere(accountPin: profile.accountPin, keptHash: profile.pinHash) { return PinAnswer(ok: false, unchecked: true) }
        return pinGuard.local(profile.id, right: profile.pinMatches(pin)).withoutAccount(accountPin: profile.accountPin)
    }

    // MARK: Its theme

    /// Keeps the chosen theme for the active profile.
    func setActiveTheme(_ theme: MoriviaTheme) {
        guard var profile = profiles.active else { return }
        profile.theme = theme
        profiles.update(profile)
        // The account follows at once, as after the profile editor's Save: once the viewer has stopped on a theme, so
        // stepping through several sends only the last one.
        themeSend?.cancel()
        themeSend = Task {
            try? await Task.sleep(for: Self.themeSendAfter)
            if !Task.isCancelled { sync.profilesChanged() }
        }
    }

    // MARK: Copying between profiles

    /// Whether the profiles are all still in the list: one may have been removed on another TV meanwhile (395).
    private func stillHere(_ ids: String...) -> Bool { ids.allSatisfy { id in profiles.profiles.contains { $0.id == id } } }

    /**
     * Gives profile [to] the settings of profile [from], with its Live TV sources, its choices about tracking, TMDB, ratings
     * and debrid services, and its theme (395). Never a sign-in, a key or when a service was last synced. The theme does not
     * go along from the editor ([withTheme] false), whose page shows it before Save and may have another one chosen by hand.
     */
    func copySettings(from: String, to: String, withTheme: Bool = true) {
        if from == to || !stillHere(from, to) { return }
        // With no profile opened since the start the first profile's sets are not followed yet: followed now, so the copy
        // goes to the account as soon as it is written.
        sharedSync.watch()
        OwnSettings.copy(from: from, to: to)
        settings.copyLiveData(from: from, to: to, first: profiles.primaryId ?? from)
        // A set the receiving profile takes from the first profile is not its own to change.
        for group in ProfileChoices.allCases {
            let source = choicesOwner(from, group)
            if choicesOwner(to, group) != to || source == to { continue }
            let values = ownChoices.setOf(source, group).all
            ownChoices.setOf(to, group).edit { group.write(values, to: $0) }
        }
        if withTheme, let theme = profiles.profiles.first(where: { $0.id == from })?.theme,
           var target = profiles.profiles.first(where: { $0.id == to }), target.theme != theme {
            target.theme = theme
            profiles.update(target)
        }
        if profiles.activeId == to { loadProfileData(to) }
    }

    /**
     * Gives profile [to] the API keys of profile [from] it is missing: TMDB, MDBList, IntroDB and Anime-Skip, and the debrid
     * services (391). A key [to] has stays as it is; only where it has none does [from]'s go in. A debrid code sign-in is
     * never copied, and an integration [to] takes from the first profile is left alone. Sign-ins to Trakt, Simkl and MDBList
     * lists stay with each profile. Answers how many keys were filled in.
     */
    @discardableResult
    func copyKeys(from: String, to: String) -> Int {
        if from == to || !stillHere(from, to) { return 0 }
        ownKeysOnArrival(from)
        ownKeysOnArrival(to)
        guard let first = profiles.primaryId else { return 0 }
        var filled = 0
        for login in SharedLogin.allCases {
            let source = loginsOf(from, login)
            // [to] takes this integration from the first profile: left as it is, and nothing goes into another profile's set.
            if source == to || (to != first && !profiles.ownsLogin(to, login)) { continue }
            let set = Self.setOf(login)
            let target = Prefs.named(set + to)
            // The first profile's debrid code sign-in can't be copied: a target with no debrid of its own uses it, and that
            // counts as filled in.
            if to != first && login == .debrid && KeyFill.takesFirstDebrid(sourceIsFirst: source == first,
                                                                          sourceHasCodeSignIn: debrid.hasCodeSignIn(source), target: target.all) {
                profiles.setOwnLogin(to, login, false)
                filled += 1
                continue
            }
            let values = Prefs.named(set + source).all
            let fill: KeyFill.Fill
            switch login {
            case .debrid: fill = KeyFill.debrid(values, target.all)
            case .tmdb: fill = KeyFill.tmdb(values, target.all)
            case .skipTimes: fill = KeyFill.single(values, target.all, keys: OwnSettings.keyEntries)
            case .mdblistKey: fill = KeyFill.mdblist(values, target.all)
            }
            if fill.put.isEmpty { continue }
            target.edit { e in fill.put.forEach { e.put($0.key, $0.value) } }
            filled += fill.filled
        }
        if filled == 0 { return 0 }
        // The profile in use takes up its new keys at once; the account gets them as every key change does.
        if profiles.activeId == to || to == first, let active = profiles.activeId { loadProfileData(active) }
        Task { await syncKeys() }
        return filled
    }

    /// Where a profile's login for an integration is kept.
    private static func setOf(_ login: SharedLogin) -> String {
        switch login {
        case .debrid: return "morivia_debrid_"
        case .tmdb: return "morivia_tmdb_"
        case .skipTimes: return OwnSettings.prefix
        case .mdblistKey: return "morivia_mdblist_"
        }
    }

    // MARK: Removing a profile

    /// Removes a profile from this TV and, unless the account removed it first, from the account.
    func deleteProfile(_ id: String, onAccount: Bool = true) {
        pinGuard.forget(id)
        experience.forget(id)
        // Any profile can go, the first one too. What everyone shared then belongs to the next profile: the one with the
        // lowest number on the account, as on every other TV (379); a profile moved first on Who's watching is not the first
        // one for that.
        let wasPrimary = id == profiles.primaryId
        let choice = wasPrimary ? heirOf(profiles.profiles.map(\.id).filter { $0 != id }) { sync.numberOf($0) } : nil
        if onAccount { sync.profileDeleted(id) }
        profiles.delete(id)
        if let choice { profiles.makePrimary(choice) }
        let heir = profiles.primaryId
        if wasPrimary, let heir { inheritShared(from: id, to: heir) }
        // Its Live TV sources are kept in the first profile's set, and the account's settings row with it: they go too (392),
        // after the takeover above, which brought every entry over to the new first profile. The first profile's sets are
        // followed first (394), so the removal goes to the account also when no profile was opened since the start.
        sharedSync.watch()
        if let heir { settings.forgetLiveData(id, first: heir) }
        forgetProfileData(id)
        if wasPrimary, let heir, profiles.activeId == heir { loadProfileData(heir) }
    }

    /**
     * The first profile was removed: the lists it shared and the logins it shared move to the profile that is first now, so
     * nobody loses them. A list or login the new first profile had of its own stays its own.
     */
    private func inheritShared(from: String, to: String) {
        func copy(_ set: String, _ backing: Prefs.Backing = .defaults) {
            let source = Prefs.named(set + from, backing).all
            if !source.isEmpty { Prefs.named(set + to, backing).replace(with: source) }
        }
        // While it was not first, these logins were read from its own sets only when it owned them.
        let owned = Set(SharedLogin.allCases.filter { profiles.ownedBefore(to, $0) })
        // Settings are each profile's own since 379: the new first profile keeps its own, and takes over every profile's Live
        // TV sources and, unless it had keys of its own, the shared keys.
        let oldFirst = Prefs.named(OwnSettings.prefix + from).all
        Prefs.named(OwnSettings.prefix + to).edit { e in
            for (key, value) in oldFirst {
                if key.hasPrefix("live_") || (!owned.contains(.skipTimes) && OwnSettings.keyEntries.contains(key)) { e.put(key, value) }
            }
        }
        if !profiles.ownedAddonsBefore(to) { copy("morivia_addons_", .file) }
        for kind in OwnData.allCases where !profiles.ownedDataBefore(to, kind) { copy(kind.file) }
        if !owned.contains(.debrid) { copy(Self.setOf(.debrid)) }
        if !owned.contains(.tmdb) { copy(Self.setOf(.tmdb)) }
        if !owned.contains(.mdblistKey) {
            let old = Prefs.named(Self.setOf(.mdblistKey) + from)
            if let key = old.string("key") {
                Prefs.named(Self.setOf(.mdblistKey) + to).edit { $0.put("key", key).put("user", old.string("user", "")) }
            }
        }
    }

    /// Removes what a profile kept on this TV.
    func forgetProfileData(_ id: String) {
        Prefs.named(SharedSync.searchSet + id).clear()
        settings.deleteFor(id)
        ownSettings.forget(id)
        ownData.forget(id)
        ownChoices.forget(id)
        addons.deleteFor(id)
        debrid.deleteFor(id)
        history.deleteFor(id)
        importer.deleteFor(id)
        numbersSet(id).clear()
        collections.deleteFor(id)
        simkl.deleteFor(id)
        trakt.deleteFor(id)
        mdblist.deleteFor(id)
        sources.deleteFor(id)
        tmdb.deleteFor(id)
        media.deleteFor(id)
        plugins.deleteFor(id)
    }

    /// How long two PINs just chosen wait for the account to say whether the profile got one elsewhere (395).
    private static let lockAsked: Duration = .seconds(3)
    /// A theme picked in Settings goes to the account this long after the last pick.
    private static let themeSendAfter: Duration = .milliseconds(1500)
}
