import Foundation
import Observation

/**
 * How much of Settings is shown: Essential or Advanced. Switching only hides or shows pages; no value changes.
 *
 * Each profile has its own choice (383), kept in its own settings (which go to the account with them); a profile without
 * one is asked. The account-wide copy ("morivia_experience", kept on the account as 'experience') follows the last choice
 * made on this TV.
 */
@MainActor @Observable
final class ExperienceStore {
    static let essentialMode = "essential"
    static let advancedMode = "advanced"

    /// How Home can look (388), in the order shown. Only Classic, today's Home, can be chosen in this build.
    static let layoutClassic = "classic"
    static let layouts = [layoutClassic, "grid", "modern"]
    static func canChoose(_ layout: String) -> Bool { layout == layoutClassic }

    @ObservationIgnored private let accountWide = Prefs.named(SharedSync.experienceSet)
    // Kept apart from the account-wide copy, which goes to the account whole.
    @ObservationIgnored private let asking = Prefs.named("morivia_experience_ask")
    @ObservationIgnored private var profileId: String?

    /// The profile in use's choice; nil until it has chosen.
    private(set) var mode: String?
    /// True while the profile in use has not had its first-time pages yet (385): its numbers (with an account), then the
    /// question, with the choice it has (if any) in focus.
    private(set) var askOnce = false

    var essential: Bool { mode == Self.essentialMode }

    private static let keyMode = "experience"
    private static let keyLayout = "home_layout"
    private static let keyDone = "done_385"

    /// The profiles on this TV that have had their first-time pages since the last sign-in, sign-up or Without an account.
    private var done: Set<String> {
        get { asking.stringSet(Self.keyDone) }
        set { asking.put(Self.keyDone, newValue) }
    }

    private var own: Prefs? { profileId.map { Prefs.named(OwnSettings.prefix + $0) } }

    /// Reads the choice of profile [id] (nil: no profile in use).
    func loadFor(_ id: String?) {
        expect(id)
        reload()
    }

    /// The profile about to be entered (385): whether its first-time pages come is known at once, before its settings are
    /// read, so the page shown first is the right one.
    func expect(_ id: String?) {
        profileId = id
        askOnce = FirstEntry.pending(id, done)
    }

    /// Takes the choice again after the profile's settings changed (from the account, or a copy).
    func reload() {
        let kept = own?.string(Self.keyMode)
        mode = kept == Self.essentialMode || kept == Self.advancedMode ? kept : nil
    }

    func choose(_ value: String) {
        mode = value
        own?.put(Self.keyMode, value)
        accountWide.put("mode", value)
        askOnce = false
        if let profileId { done.insert(profileId) }
    }

    /// How Home looks for the profile in use (388), kept in its own settings. Whatever is kept there is Classic in this build.
    func chooseHomeLayout(_ value: String) { own?.put(Self.keyLayout, value) }

    /// Every profile has its first-time pages again, each the first time it is opened on this TV (385).
    func askAfterEntry() {
        done = []
        askOnce = profileId != nil
    }

    /// A profile deleted on this TV leaves the list.
    func forget(_ id: String) {
        if done.contains(id) { done.remove(id) }
    }
}

/**
 * The first time a profile is opened on this TV (385): the loading screen, then that profile's numbers (with an account),
 * then Essential or Advanced, then Home. Each profile has it once after every sign-in, sign-up or Without an account, and a
 * profile made later has it at its first opening.
 */
enum FirstEntry {
    /// The loading screen waits at most this long for Home; after it Home opens with what has come.
    static let homeReadyMs: Int64 = 5_000

    /// True while [id] has not had its first-time pages since the last sign-in.
    static func pending(_ id: String?, _ done: Set<String>) -> Bool { id.map { !done.contains($0) } ?? false }

    /// The numbers page: only with an account, and only in the first-time pages.
    static func showsNumbers(account: Bool, firstTime: Bool) -> Bool { account && firstTime }

    /// Whether the guest's profiles are only the one made in this visit ([madeNow]), exactly as it was made and with nothing
    /// saved in it: then leaving by the start menu loses nothing (395).
    static func untouchedGuest(_ profiles: [Profile], madeNow: Profile?, somethingSaved: (String) -> Bool) -> Bool {
        guard profiles.count == 1, let only = profiles.first, only == madeNow else { return false }
        return !only.locked && !somethingSaved(only.id)
    }

    /// One profile's numbers from the account's overview: nil when the account could not be asked (dashes stay); a profile
    /// the account has nothing for yet shows zeros.
    static func countsFor(_ overview: [String: AccountSync.ProfileCounts]?, _ id: String) -> AccountSync.ProfileCounts? {
        overview.map { $0[id] ?? .zero }
    }

    /// Hours watched on the numbers page (389): the hours counted on this TV; 0 once the account has answered and there is
    /// truly nothing to count (nothing watched there or here, no service connected); else nil, a dash, until counted.
    static func hoursShown(counted: Int?, accountWatched: Int?, watchedHere: Int, anyService: Bool) -> Int? {
        counted ?? (accountWatched == 0 && watchedHere == 0 && !anyService ? 0 : nil)
    }

    /// Settings > Account's Total row: the sums over every profile shown.
    static func total(_ counts: [AccountSync.ProfileCounts]) -> AccountSync.ProfileCounts {
        func sum(_ number: (AccountSync.ProfileCounts) -> Int) -> Int { counts.reduce(0) { $0 + number($1) } }
        return AccountSync.ProfileCounts(addons: sum { $0.addons }, plugins: sum { $0.plugins }, library: sum { $0.library },
                                         progress: sum { $0.progress }, watched: sum { $0.watched })
    }
}

/**
 * One deadline for the loading screen (388): Home opens at most [ms] after the loading screen starts, at the start of the
 * app or at the press on a profile, whatever the network does. What is still on its way then carries on behind Home and
 * fills it in. The waits under the loading screen share what is left of it; [outMs] of it is kept for the line's run to its
 * end, so the fade has started by then.
 */
@MainActor
enum LoadingDeadline {
    nonisolated static let ms: Int64 = 5_000
    nonisolated static let outMs: Int64 = 1_500
    private static var startedAt: Int64 = 0

    /// The loading screen starts now.
    static func start() { startedAt = Uptime.ms }

    /// How long the waits may still take: 0 once past; the old cap when no loading screen started.
    static var waitLeftMs: Int64 { left(startedAt, Uptime.ms) }
    /// True once the waits' share of the deadline is over.
    static var passed: Bool { startedAt != 0 && waitLeftMs == 0 }

    nonisolated static func left(_ started: Int64, _ now: Int64) -> Int64 {
        started == 0 ? FirstEntry.homeReadyMs : max(started + ms - outMs - now, 0)
    }
}

/**
 * Which profiles were on the account when this TV signed in (395): their first page says "Welcome back", a profile made
 * later (also the first one after a sign-up) is greeted with "Welcome". Kept on this TV, so a restart changes nothing, and
 * forgotten at sign out. It only watches the session and the profile list; signing in and out know nothing of it.
 */
@MainActor @Observable
final class WelcomeBack {
    /// What is watched: whether the TV uses an account, whether its list was asked for after a sign-in, the profiles here.
    struct Seen: Equatable {
        var account: Bool
        var ready: Bool
        var ids: [String]
    }

    @ObservationIgnored private let prefs = Prefs.named("morivia_welcome")
    /// The profiles that were there; nil until the account's first list is here.
    private var back: Set<String>?
    @ObservationIgnored private var atStart = false
    @ObservationIgnored private var wasReady = false
    /// Made on this TV before the account's list was here.
    @ObservationIgnored private var made = Set<String>()
    @ObservationIgnored private var last: Seen?

    private static let keyBack = "back"

    init() { back = prefs.contains(Self.keyBack) ? prefs.stringSet(Self.keyBack) : nil }

    func isBack(_ id: String?) -> Bool { id.map { back?.contains($0) == true } ?? false }

    /// The app starts with [now]: signed in already, as after an update from a build without this, what is here was there.
    func begin(_ now: Seen) {
        atStart = now.account
        if atStart && back == nil && !now.ids.isEmpty { keep(Set(now.ids)) }
    }

    /// Called at every change of [now]. [onAccount]: whether the account has the profile; [answered]: it gave its list.
    func see(_ now: Seen, onAccount: (String) -> Bool, answered: Bool) {
        if now == last { return }
        last = now
        // Signed out, or a new sign-in has begun: what was known is not this session's.
        if !now.account || (wasReady && !now.ready) {
            atStart = false
            made = []
            if back != nil {
                back = nil
                prefs.remove(Self.keyBack)
            }
        }
        wasReady = now.account && now.ready
        if !now.account || back != nil { return }
        made.formUnion(now.ids.filter { !onAccount($0) })
        let known = now.ids.filter { onAccount($0) && !made.contains($0) }
        if let first = Self.firstList(known, ready: now.ready, atStart: atStart, answered: answered) { keep(first) }
    }

    private func keep(_ ids: Set<String>) {
        back = ids
        prefs.put(Self.keyBack, ids)
    }

    /**
     * The profiles that were there at sign-in, or nil while that is not known yet. [onAccount]: the ones the account has.
     * [ready]: the list was asked for after a sign-in. [atStart]: the app started signed in, so an empty list says nothing
     * until it was asked for. [answered]: the account gave the list, so an empty one is truly empty.
     */
    nonisolated static func firstList(_ onAccount: [String], ready: Bool, atStart: Bool, answered: Bool) -> Set<String>? {
        if !ready && !atStart { return nil }
        if !onAccount.isEmpty { return Set(onAccount) }
        return ready && answered ? [] : nil
    }
}
