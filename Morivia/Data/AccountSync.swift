import Foundation
import Observation

/**
 * Keeps a profile in step with the account: add-ons, library, watched marks and Continue Watching
 * are fetched from the account, and what the viewer does on this TV is sent back one change at a
 * time. Same tables, functions and rules as the account's other TVs, so they all share one account.
 *
 * This file holds the fetching and what starts it; the profiles are in AccountSyncProfiles, the add-ons in
 * AccountSyncAddons, and what is watched and the Library in AccountSyncHistory.
 */
@MainActor @Observable
final class AccountSync {
    @ObservationIgnored let account: AccountStore
    @ObservationIgnored let profiles: ProfileStore
    @ObservationIgnored let addons: AddonStore
    @ObservationIgnored let history: HistoryStore
    @ObservationIgnored private let changed: () -> Void
    @ObservationIgnored let prefs = Prefs.named("morivia_sync")
    @ObservationIgnored let lock = SyncLock()

    // MARK: What the app tells it, and is told

    /// Removes a profile and everything it kept on this TV; set by the app.
    @ObservationIgnored var removeProfile: (String) -> Void = { _ in }
    /// Runs at every fetch, after the profile's own data: shared settings and the rest ([SharedSync]).
    @ObservationIgnored var alsoPull: () async throws -> Void = {}
    /// Whether a film or episode is playing; set by the app. Nothing is fetched on its own meanwhile.
    @ObservationIgnored var isPlaying: () -> Bool = { false }
    /// When the viewer last pressed a key ([Uptime.ms]), so heard changes wait for a still moment.
    @ObservationIgnored var lastInputAt: () -> Int64 = { 0 }
    /// What was used here without an account, waiting for the account's first profile to be fetched ([GuestCarry]).
    @ObservationIgnored var guestCarry: GuestCarry.Snapshot?
    /// Told each time lists of the profile in use have come from the account, so its numbers are counted again (395).
    @ObservationIgnored var listsArrived: () -> Void = {}
    /// Called when the account switched a profile on this TV to add-ons of its own, or back to the shared ones.
    @ObservationIgnored var ownAddonsChanged: (String) -> Void = { _ in }
    /// Called when the account says a profile here uses the first profile's lists (385): it is given its own.
    @ObservationIgnored var sharedOnAccount: (String) -> Void = { _ in }
    /// Called when the account switched a profile on this TV to its own plugins, Collections or media servers, or back (382).
    @ObservationIgnored var ownDataChanged: (String, OwnData) -> Void = { _, _ in }
    /// Run after an own-list choice went up: the lists themselves follow (382).
    @ObservationIgnored var ownDataSent: () async -> Void = {}
    /// Called when the account changed a profile's own picture link, or whether it is shown (382).
    @ObservationIgnored var pictureChanged: (String) -> Void = { _ in }
    /// Told when the account's first profile is settled: a new one's own copies go up in place of what lies there, one met is fetched.
    @ObservationIgnored var firstMade: () -> Void = {}
    /// Told when another device turned out to have made the account's first profile: that one is first here too.
    @ObservationIgnored var firstElsewhere: () -> Void = {}
    /// Whether Continue Watching follows Morivia's own marks; with a service as its source that service says what is next.
    @ObservationIgnored var nextFromMarks: () -> Bool = { true }
    /// Reads which titles were taken out of Continue Watching on the account's other devices, unless just read.
    @ObservationIgnored var readRemovals: (String) async -> Void = { _ in }
    /// Returns once no page is fading, so a card never comes in the middle of a fade.
    @ObservationIgnored var awaitStill: () async -> Void = {}
    /// Told at every fetch of the history, so what else waits for the account can go too.
    @ObservationIgnored var historyFetched: (String) -> Void = { _ in }
    /// Told when next episodes came into Continue Watching; its row on Home follows the list by itself.
    @ObservationIgnored var nextArrived: () -> Void = {}
    /// The other kinds ([SharedSync], own settings, lists and choices, keys, hours): whether any waits, and sending them.
    @ObservationIgnored var othersWait: () -> Bool = { false }
    @ObservationIgnored var sendOthers: () async -> Void = {}

    // MARK: What the pages show

    private(set) var syncing = false
    var failed = false
    /// Whether the account has said which profiles it has since the app was opened or signed in, and whether it was asked in
    /// vain meanwhile (397).
    private(set) var listRead = false
    private(set) var listMissed = false
    /// Counts the times the TV got a network, for a page that waits for one.
    private(set) var networks = 0
    /// How many add-ons of the profile in use stay on this TV only, as the account has no room for them (397).
    private(set) var addonsOver = 0
    /// When the active profile was last fetched, or 0.
    private(set) var lastSynced: Int64 = 0
    /**
     * Counts the fetches whose add-on step is over (done, failed or skipped). The loading screen waits for the next
     * one before Home is built, so Home never opens on this TV's list while the account's is still to come.
     */
    private(set) var addonRounds = 0
    /// True from a fetch's start until its add-on step is over.
    @ObservationIgnored private(set) var addonsPending = false

    // MARK: Kept while the app is open

    /// Marks and positions the account does not have yet, by profile (395); kept with the rest of what belongs to the account.
    @ObservationIgnored var waiting: [String: SyncWaiting] = [:]
    @ObservationIgnored var writingDown: Set<String> = []
    @ObservationIgnored var flushing: Task<Void, Never>?
    /// One batch at a time, so two changes to a video reach the account in the order they were made.
    @ObservationIgnored let sending = SyncLock()
    /// True while the account's add-ons are being put on this TV, so those changes are not sent back.
    @ObservationIgnored var applying = false
    @ObservationIgnored var addonsJob: Task<Void, Never>?
    /// A change to the add-ons here that the account could not take when it was made (395).
    @ObservationIgnored var addonsLeft = false
    /// When the list of profiles was last read and applied here (395).
    @ObservationIgnored var listMemory = ProfileListMemory()
    @ObservationIgnored var firstMet = false
    /// The numbers of the account's profiles that have a PIN, as last read.
    @ObservationIgnored var locksRead: Set<Int> = []
    /// Profiles whose PIN change made here the account has not answered yet, with how many are under way (381).
    @ObservationIgnored var pinsChanging: [String: Int] = [:]
    @ObservationIgnored var nextJob: Task<Void, Never>?
    @ObservationIgnored let pacing = SyncPacing()
    @ObservationIgnored private var entryFetch = EntryFetch()
    @ObservationIgnored private var watching: Task<Void, Never>?
    @ObservationIgnored private var nudge: Task<Void, Never>?
    @ObservationIgnored private var ticking: Task<Void, Never>?
    @ObservationIgnored private var live: AccountLive!
    @ObservationIgnored private var again: SendAgain!
    @ObservationIgnored private var hearing: Task<Void, Never>?
    /// The fetch that ends the moment after an own write, when something was heard in it that may be another device's (395).
    @ObservationIgnored private var afterOwn: Task<Void, Never>?
    @ObservationIgnored private var afterOwnAt: Int64 = 0

    init(account: AccountStore, profiles: ProfileStore, addons: AddonStore, history: HistoryStore, changed: @escaping () -> Void) {
        self.account = account
        self.profiles = profiles
        self.addons = addons
        self.history = history
        self.changed = changed
        addons.onChanged = { [weak self] in
            if let self, !self.applying { self.addonsChanged() }
        }
        live = AccountLive(account: account, ownClient: { [weak self] in self?.clientId ?? "" }) { [weak self] elsewhere, row in
            self?.heard(OwnWrites.hear(elsewhere: elsewhere, row: row))
        }
        again = SendAgain(
            waits: { [weak self] in self.map { $0.active && $0.leftOver() } ?? false },
            mayTry: { [weak self] in self?.active == true && !AccountCooldown.turnsAway() },
            send: { [weak self] in await self?.sendLeftAgain() })
        AccountChanges.shared.callFailed = { [weak self] in self?.again.failed() }
    }

    var active: Bool { account.signedIn }

    /// The uptime clock, with what plays now told to [pacing].
    private func upNow() -> Int64 {
        pacing.playing = isPlaying()
        return Uptime.ms
    }

    /// This TV's id on the account.
    var clientId: String {
        if let id = prefs.string("client") { return id }
        let id = UUID().uuidString.lowercased()
        prefs.put("client", id)
        return id
    }

    func showProfile() {
        lastSynced = profiles.activeId.map { prefs.long("at_\($0)") } ?? 0
        failed = false
        roomChanged()
    }

    /// What the account had no room for may be another number now.
    func roomChanged() {
        let over = profiles.activeId.map { prefs.int("addons_over_\($0)") } ?? 0
        if addonsOver != over { addonsOver = over }
    }

    /// The account's number for the active profile, or nil when the account has none for it yet.
    func number() -> Int? { numberOf(profiles.activeId) }

    func numberOf(_ id: String?) -> Int? {
        guard let id else { return nil }
        let n = prefs.int("number_\(id)")
        return n > 0 ? n : nil
    }

    /// The rows of an answer of the account's.
    func rows(_ text: String) -> [JSONObject] { parseArray(text).compactMap { $0 as? JSONObject } }

    /// One piece of work on the account, alone. A failure shows in Settings and is told to [onFailure]; a wait called off does not.
    func alone(onFailure: @escaping () -> Void = {}, _ work: @escaping () async throws -> Void) {
        Task { @MainActor in
            await lock.withLock {
                do { try await work() } catch {
                    if calledOff(error) { return }
                    failed = true
                    onFailure()
                }
            }
        }
    }

    // MARK: Which account

    /// What is remembered here belongs to one account on one server. When another one signs in,
    /// it is forgotten, so nothing from the last account is taken for this one's.
    func followAccount() {
        guard let user = account.userId else { return }
        let owner = account.server.host + "|" + user
        if prefs.string("owner") == owner { return }
        let client = clientId
        // What a guest set up on this TV goes with them to their account; what another account left here does not.
        let carry = prefs.string("owner") == nil
        prefs.edit { $0.clear().put("client", client).put("owner", owner).put("carry", carry) }
        history.leaveAccount(profiles.profiles.map(\.id))
        startOver()
    }

    /// Signed out here: what this TV remembered of the account goes, so a later sign-in starts afresh.
    func forgetAccount() {
        entryFetch.forget()
        let client = clientId
        prefs.edit { $0.clear().put("client", client) }
        startOver()
    }

    /// The account this TV was last in step with, as its user; the profiles it left here are under that name.
    static var lastUser: String? {
        Prefs.named("morivia_sync").string("owner")?.components(separatedBy: "|").last
    }

    /// The list of profiles was read, or asked for in vain.
    func listAsked(_ answered: Bool) {
        if answered {
            listRead = true
            listMissed = false
        } else if !listRead {
            listMissed = true
        }
    }

    private func startOver() {
        waiting = [:]
        listRead = false
        listMissed = false
        addonsLeft = false
        listMemory.failed()
        lastSynced = 0
    }

    // MARK: Fetching

    /// The account and profile a full fetch is for.
    private func fetchKey(_ profile: String) -> String { (account.userId ?? "") + "|" + profile }

    /**
     * Fetches the account's copy. Without [force] (a profile was entered) it is skipped only when a full fetch of the
     * same profile succeeded less than half a minute ago, and while one runs no second one starts ([EntryFetch]).
     * With [force] (Sync now, a sign-in), at most every half minute ([SyncPacing]).
     */
    @discardableResult
    func pull(force: Bool = false) -> Bool {
        guard active, let profile = profiles.activeId else { return false }
        let key = fetchKey(profile)
        if force {
            // Turned away, the row goes on saying what it said, a failure too.
            if !pacing.forced(profile, upNow()) { return false }
            showProfile()
            entryFetch.started(key)
        } else {
            showProfile()
            guard entryFetch.ask(key, now: upNow()) == .start else { return false }
            pacing.entry(profile, upNow())
        }
        addonsPending = true
        pullEverything(profile, key, listMayRest: !force)
        return true
    }

    /**
     * Fetches everything for [profile]. [full]: a profile was entered or Sync now was chosen, which also read the whole
     * history; the other fetches (back after fifteen minutes, a heard change) read only its changes. [listMayRest]: a
     * profile was entered, usually right after its list was read ([ProfileListMemory]).
     */
    private func pullEverything(_ profile: String, _ key: String, full: Bool = true, listMayRest: Bool = false) {
        entryFetch.started(key)
        Task { @MainActor in
            let ok = await lock.withLock { await fetchAll(profile, full: full, listMayRest: listMayRest) }
            // The next press of Sync now fetches again at once.
            if !ok { pacing.forcedFailed() }
            // One more after it, when it failed or was for another profile than the one entered since.
            if let next = entryFetch.ended(key, ok: ok, now: upNow()) {
                addonsPending = true
                pullEverything(next.components(separatedBy: "|").last ?? "", next, listMayRest: true)
            }
        }
    }

    private func addonStepOver() {
        addonsPending = false
        addonRounds += 1
    }

    private func fetchAll(_ profile: String, full: Bool, listMayRest: Bool) async -> Bool {
        guard profiles.activeId == profile else {
            addonStepOver()
            return false
        }
        syncing = true
        failed = false
        var addonsOver = false
        defer {
            if !addonsOver { addonStepOver() }
            syncing = false
        }
        // The profile list first: when it cannot be had the whole fetch is tried again, three times, three seconds
        // apart, unless the profile in use changed or the account is gone (385).
        let listed = (try? await tryWhole(attempts: Self.profileTries, gapMs: Self.profileRetryMs,
                                          keepOn: { active && profiles.activeId == profile }) {
            followAccount()
            try await pullProfiles(mayRest: listMayRest)
        }) ?? false
        guard listed else {
            failed = true
            return false
        }
        // Every other part fails on its own: what this TV has stays, and the parts after it still run.
        // Another profile or account meanwhile: nothing more of this one's is asked for or put in, and the fetch does not count
        // as done, so the next entry into the profile makes it whole.
        let user = account.userId
        func still() -> Bool { profiles.activeId == profile && account.userId == user }
        let parts = FetchParts()
        if still(), let n = numberOf(profile) {
            // Add-ons follow the first profile's on the account, or the profile's own when it has them (379).
            await parts.run { try await syncAddonsInUse() }
            addonsOver = true
            addonStepOver()
            guard still() else { return false }
            await parts.run { try await syncLibrary(n, profile) }
            guard still() else { return false }
            // Its numbers are counted as its lists come (395), so a slow one holds up no other.
            listsArrived()
            await parts.run { try await pullHistory(n, profile, full: full) }
            guard still() else { return false }
            if profile == profiles.primaryId { carryGuest() }
            listsArrived()
            changed()
        }
        guard still() else { return false }
        await parts.run {
            try await alsoPull()
            if still() { prefs.put(Self.pluginsCome + profile, true) }
        }
        guard still() else { return false }
        listsArrived()
        lastSynced = nowMs()
        prefs.put("at_\(profile)", lastSynced)
        failed = parts.failed
        return !parts.failed
    }

    /**
     * Fetches the account's profiles on their own, so Who's watching has them straight after sign-in. Without an answer it
     * is tried again while the page stays open, four times in all with longer and longer pauses, before it counts as failed;
     * between the tries the account is free for what the viewer does meanwhile, such as a PIN (395).
     */
    func fetchProfiles() async {
        guard active else { return }
        let fetched = await tryAfter(Self.profileGaps) {
            try await self.lock.withLock {
                guard self.active else { return }
                self.followAccount()
                do { try await self.pullProfiles(mayRest: true) } catch {
                    if !calledOff(error) { self.listAsked(false) }
                    throw error
                }
            }
        }
        if !fetched { failed = true }
    }

    // MARK: What a guest brought

    /**
     * Once the account's first profile has its library, progress and watched marks here, what was saved without an
     * account and the account lacks is added here and sent up; the account wins every overlap ([GuestCarry]).
     */
    private func carryGuest() {
        guard let guest = guestCarry else { return }
        guestCarry = nil
        guard GuestCarry.on, !guest.isEmpty else { return }
        var positions: [String: Int64] = [:]
        for e in history.positions() { positions[e.videoId] = e.updatedAt }
        let plan = GuestCarry.plan(guest, accountLibrary: history.libraryKeys(), accountProgress: positions, accountWatched: history.moriviaWatched())
        history.adoptGuest(plan)
        if !plan.library.isEmpty { pushLibrary() }
        plan.progress.forEach(progress)
        // Watched marks go up per title, with its kind and name where the guest had them.
        var titles: [String: MetaPreview] = [:]
        for title in guest.library.map(\.title) + guest.progress.map(\.title) { titles[title.id] = title }
        for (id, videos) in Dictionary(grouping: plan.watched.map(GuestCarry.parts), by: { $0.0 }) {
            let kind = videos.contains { $0.1 != nil } ? "series" : "movie"
            sendWatched(id, titles[id]?.type ?? kind, titles[id]?.name ?? "", videos.map { ($0.1, $0.2) })
        }
    }

    /// What a guest saved here that is still on its way to profile [id]: only the account's first profile gets it.
    private func guestFor(_ id: String) -> GuestCarry.Snapshot? {
        guard GuestCarry.on, let guest = guestCarry, !guest.isEmpty, id == profiles.primaryId else { return nil }
        return guest
    }

    /// How many of a guest's titles are on their way to profile [id]'s Library (395).
    func guestTitlesFor(_ id: String) -> Int { guestFor(id)?.library.count ?? 0 }

    /// Which lists of [id], the profile in use, have come from the account since the sign-in; a guest's things join them first (395).
    func listsCome(_ id: String) -> ListsCome {
        let joined = guestFor(id) == nil
        return ListsCome(addons: addonListHere, plugins: prefs.bool(Self.pluginsCome + id),
                         library: joined && history.loadedProfile == id && history.libraryJoined,
                         progress: joined && prefs.contains("progress_\(id)"))
    }

    // MARK: What the account keeps

    /// What the account keeps for one profile, as Settings > Account shows it (383).
    struct ProfileCounts: Equatable {
        let addons: Int
        let plugins: Int
        let library: Int
        let progress: Int
        let watched: Int

        static let zero = ProfileCounts(addons: 0, plugins: 0, library: 0, progress: 0, watched: 0)
    }

    /**
     * What the account keeps for each profile on this TV, by profile id, from the account server (383); nil when
     * it cannot be asked (offline, or a server without the overview). Only counts come back, never what is in them.
     */
    func overview() async -> [String: ProfileCounts]? {
        guard active, let text = try? await account.userRpc("get_sync_overview"), let o = parseObject(text) else { return nil }
        var out: [String: ProfileCounts] = [:]
        for p in profiles.profiles {
            guard let n = numberOf(p.id) else { continue }
            func count(_ map: String) -> Int { o.obj(map)?.int(String(n)) ?? 0 }
            // Of a first profile just made here the account may still count what lies there from before (395).
            out[p.id] = ProfileCounts(addons: count("addons"), plugins: newFirst?.profileId == p.id ? 0 : count("plugins"),
                                      library: count("library_items"), progress: count("watch_progress"), watched: count("watched_items"))
        }
        return out
    }

    /**
     * The same while someone looks at it (395): read at once, and again when something changed here or was heard from
     * another device, at most every four seconds. When it cannot be read, what was read before stands.
     */
    func followOverview(_ show: ([String: ProfileCounts]) -> Void) async {
        var last: String?
        while !Task.isCancelled {
            let here = "\(AccountChanges.shared.count)|\(lastSynced)|" + profiles.profiles.map(\.id).joined(separator: ",")
            if here != last {
                last = here
                if let counts = await overview() { show(counts) }
                try? await pause(Self.overviewEveryMs)
            } else {
                try? await pause(250)
            }
        }
    }

    // MARK: In front and in the background

    /**
     * What is watched and the library, on their own: on another page, back in front and every fifteen minutes
     * ([SyncPacing]). One at a time; a look asked for while one runs is not repeated.
     */
    private func watchState() {
        guard active, watching == nil, let profile = profiles.activeId else { return }
        watching = Task { @MainActor in
            defer { watching = nil }
            await lock.withLock {
                guard let n = number(), profiles.activeId == profile else { return }
                do {
                    followAccount()
                    try await syncLibrary(n, profile)
                    try await pullHistory(n, profile)
                    changed()
                } catch {}
            }
        }
    }

    /// The viewer moved to another page or came back to the app: a quick look, at most every two minutes.
    func nudgeLibrary() {
        guard active, nudge == nil, let profile = profiles.activeId, pacing.activity(profile, upNow()) else { return }
        look { self.watchState() }
    }

    /// Does [work] a moment from now.
    private func look(_ work: @escaping () -> Void) {
        nudge?.cancel()
        nudge = Task { @MainActor in
            guard (try? await pause(SyncPacing.activityDelayMs)) != nil else { return }
            nudge = nil
            work()
        }
    }

    /**
     * The app came to the front or went to the background. In front: everything when the last full fetch is fifteen
     * minutes old, else what is watched, and a look every fifteen minutes; the live channel on top of that says at once
     * when the account changed elsewhere, and when it is refused or down nothing else changes (379). Nothing runs in the
     * background.
     */
    func foreground(_ open: Bool) {
        ticking?.cancel()
        ticking = nil
        pacing.inFront = open
        guard open else {
            again.stop()
            live.stop()
            return
        }
        again.start()
        live.start()
        if active, let profile = profiles.activeId, pacing.panel(profile, upNow()) {
            look {
                if self.profiles.activeId == profile { self.pullEverything(profile, self.fetchKey(profile), full: false) }
            }
        } else {
            nudgeLibrary()
        }
        ticking = Task { @MainActor in
            while (try? await pause(SyncPacing.periodicMs)) != nil {
                if active, let now = profiles.activeId, pacing.periodic(now, upNow()) { watchState() }
            }
        }
    }

    // MARK: Changes heard over the live channel

    /**
     * A change was heard: fetched once the burst of changes is over, while nobody is pressing keys and nothing plays
     * (a change heard during playback waits for its end). This TV's own writes coming back are left alone (379); what
     * may be its own or another device's is fetched once, when this TV has written nothing for a moment (395).
     */
    private func heard(_ what: OwnWrites.Hear) {
        switch what {
        case .own: return
        case .now: putIn()
        case .after:
            if afterOwn != nil { return }
            afterOwn = Task { @MainActor in
                defer { afterOwn = nil }
                while OwnWrites.left > 0 { try? await pause(OwnWrites.left) }
                // Should such a fetch send something itself, the next one is not on its heels.
                try? await pause(afterOwnAt + Self.afterOwnEveryMs - Uptime.ms)
                afterOwnAt = Uptime.ms
                putIn()
            }
        }
    }

    private func putIn() {
        hearing?.cancel()
        hearing = Task { @MainActor in
            do {
                try await pause(Self.heardAfterMs)
                while !Self.stillNow(playing: isPlaying(), sinceKeyMs: Uptime.ms - lastInputAt()) { try await pause(Self.stillLookMs) }
            } catch { return }
            guard active, pacing.inFront else { return }
            guard let profile = profiles.activeId else {
                // No profile chosen yet, so Who's watching is open: its profiles follow the account (395).
                await lock.withLock {
                    if active && profiles.activeId == nil {
                        followAccount()
                        try? await pullProfiles()
                    }
                }
                return
            }
            addonsPending = true
            pullEverything(profile, fetchKey(profile), full: false)
        }
    }

    /// Whether a heard change can be put in now: nothing plays and no key was pressed for [stillAfterMs].
    nonisolated static func stillNow(playing: Bool, sinceKeyMs: Int64) -> Bool { !playing && sinceKeyMs >= stillAfterMs }

    // MARK: Again by itself

    /**
     * Before Sign out (395): what still waits its moment to be sent goes now, positions too, and so does what the account
     * could not take before. What was just watched goes first; one part that fails does not stop the others.
     */
    func sendLast() async {
        guard active else { return }
        flushing?.cancel()
        flushing = nil
        for profile in Array(waiting.keys) { await sendNew(profile, withPlaces: true) }
        if addonsJob != nil { addonsLeft = true }
        addonsJob?.cancel()
        addonsJob = nil
        _ = await sendLeft(lists: true)
    }

    /// Sends what the account could not take before; [lists]: also what is more than history, which reads the account's lists.
    private func sendLeft(lists: Bool) async -> Bool {
        let parts = FetchParts()
        if lists {
            await lock.withLock {
                if addonsLeft || profilesWait() {
                    await parts.run {
                        followAccount()
                        try await pullProfiles()
                    }
                }
                if addonsLeft { await parts.run { try await syncAddonsInUse() } }
                if libraryWaits(), let profile = profiles.activeId, let n = number() { await parts.run { try await syncLibrary(n, profile) } }
            }
        }
        for profile in profiles.profiles.map(\.id) {
            guard let n = numberOf(profile), !waitingOf(profile).all().isEmpty else { continue }
            await sendOld(n, profile)
        }
        return !parts.failed
    }

    private func sendLeftAgain() async {
        // While something plays only what was watched goes; what reads the account's lists waits for the end.
        let playing = isPlaying()
        let sent = await sendLeft(lists: !playing)
        if playing { return }
        await sendOthers()
        if sent && active && !leftOver() { failed = false }
    }

    /// The TV has a network again (395): what waits goes at once.
    func networkBack() {
        networks += 1
        again.networkBack()
    }

    private func libraryWaits() -> Bool {
        guard number() != nil else { return false }
        let waits = history.pendingLibrary()
        return waits.profileId == profiles.activeId && !(waits.saved.isEmpty && waits.removed.isEmpty)
    }

    /// Whether anything tried before is still not on the account. A profile the account has no number for is not waited for.
    private func leftOver() -> Bool {
        profiles.profiles.contains { numberOf($0.id) != nil && waitingOf($0.id).leftOver } || addonsLeft || libraryWaits()
            || profilesWait(numbered: true) || othersWait()
    }

    // MARK: Numbers

    /// Tries at fetching the account's profiles, and the time between them (three, three seconds apart).
    private static let profileTries = 3
    private static let profileRetryMs: Int64 = 3_000
    private static let profileGaps: [Duration] = [.seconds(2), .seconds(4), .seconds(6)]
    /// The numbers in Settings > Account are read again at most this often while they are seen (395).
    private static let overviewEveryMs: Int64 = 4_000
    private static let heardAfterMs: Int64 = 1_000
    private static let stillLookMs: Int64 = 1_000
    /// Fetches after own writes are at least this far apart (395).
    private static let afterOwnEveryMs: Int64 = 15_000
    /// How long no key may have been pressed before a heard change is put in.
    nonisolated static let stillAfterMs: Int64 = 1_500
    /// Set once a profile's settings, plugins among them, were fetched (395).
    private static let pluginsCome = "plugins_come_"
}
