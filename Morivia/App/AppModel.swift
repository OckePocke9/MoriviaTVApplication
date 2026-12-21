import SwiftUI

/// The screens the app moves between.
enum Screen: Equatable {
    case loading
    case signInMenu
    case signInQr
    /// Sign Up: the same code page, with a QR code that opens the site's page for a new account.
    case signUpQr
    case signInEmail(signUp: Bool)
    case whoIsWatching
    case profileEditor(profileId: String?, fromSettings: Bool = false)
    case main

    /// The start menu and the pages behind it share one moving wall of posters.
    var signIn: Bool {
        switch self {
        case .signInMenu, .signInQr, .signUpQr, .signInEmail: return true
        default: return false
        }
    }
}

/// The tabs of the side menu, with the keys every Morivia TV keeps (`mainTab`).
enum MainTab: String, CaseIterable {
    case home = "HOME", search = "SEARCH", discover = "DISCOVER", movies = "MOVIES", series = "SERIES"
    case live = "LIVE", library = "LIBRARY", settings = "SETTINGS"

    var labelKey: String { "tab_" + rawValue.lowercased() }

    /// The tab's icon (SF Symbols for now; Morivia's own menu icons come with the design pass).
    var symbol: String {
        switch self {
        case .home: return "house"
        case .search: return "magnifyingglass"
        case .discover: return "safari"
        case .movies: return "film"
        case .series: return "tv"
        case .live: return "dot.radiowaves.left.and.right"
        case .library: return "books.vertical"
        case .settings: return "gearshape"
        }
    }
}

/// What the whole app shares: the stores, the screen on show and the profile in use. The port of `AppGraph.kt`;
/// Home, the players and the services join it in the later build steps.
@MainActor @Observable
final class AppModel {
    // MARK: Stores

    let session = SessionStore()
    let account = AccountStore()
    let profiles = ProfileStore()
    let settings = ProfileSettings()
    /// The profile's debrid accounts, which turn torrent sources into links.
    let debrid = DebridStore()
    let tmdb = TmdbStore()
    let addons = AddonStore()
    /// The viewer's own media servers (Plex, Jellyfin, Emby): libraries as rows and files as sources.
    let media = MediaStore()
    /// The plugin repositories and which of their providers are on.
    let plugins = PluginStore()
    /// The profile's library, watched marks and Continue Watching.
    let history = HistoryStore()
    /// Essential or Advanced: how much of Settings shows.
    let experience = ExperienceStore()
    /// Looks for newer Apple TV builds on GitHub.
    let updates = UpdateStore()
    /// The profile's tracking accounts.
    let trakt = TraktStore()
    let simkl = SimklStore()
    let mdblist = MdblistStore()
    /// Settings → Tracking → Sources, for the open profile.
    let sources = TrackingSources()
    @ObservationIgnored private(set) lazy var sharedSync = SharedSync(account: account, profiles: profiles)
    /// The API keys that go both ways with the account (Data/KeySync.swift).
    @ObservationIgnored private(set) lazy var keySync = KeySync(account: account, profiles: profiles)
    /// The profile's live TV sources, channels and guide.
    @ObservationIgnored private(set) lazy var live = LiveTvStore(settings: settings)
    /// The watch party this TV is in, if any.
    @ObservationIgnored private(set) lazy var party = WatchParty(account: account)
    /// The title and person pages opened one from another, for Back.
    @ObservationIgnored private(set) lazy var trail = Trail(detail: detail)
    /// New episodes of the series being watched, for Home.
    @ObservationIgnored private(set) lazy var calendar: EpisodeCalendar = {
        let made = EpisodeCalendar(addons: addons, history: history)
        made.watchingTitles = { [weak self] in self?.history.watchingTitles() ?? [] }
        return made
    }()
    /// The profile's collections and the Home rows built from them.
    let collections = CollectionStore()
    /// Search, with the open profile's recent searches.
    @ObservationIgnored private(set) lazy var search = SearchModel(addons: addons, tmdb: tmdb) { [weak self] in
        self?.profiles.activeId.map { Prefs.named("morivia_search_\($0)") }
    }
    /// The title page that is open, and the trail of pages back from it.
    @ObservationIgnored private(set) lazy var detail = DetailModel(addons: addons, tmdb: tmdb)
    /// The Discover tab: its type, genre and year, kept while other tabs are open.
    @ObservationIgnored private(set) lazy var discover = DiscoverModel(addons: addons, tmdb: tmdb)
    /// The source list that is open.
    @ObservationIgnored private(set) lazy var streams = StreamModel(addons: addons, media: media, plugins: plugins)
    /// What the player is playing; nil when no player is open.
    var playing: PlayRequest?
    /// The address and headers of the last video played, for the source speed test in Advanced.
    @ObservationIgnored var lastStream: (String, [String: String])?
    /// Episodes started by Up next in a row, for "Still watching?".
    var autoEpisodes = 0
    @ObservationIgnored let catalogs = CatalogSource()
    @ObservationIgnored private(set) var sync: AccountSync!
    @ObservationIgnored private(set) var historySync: HistorySync!
    /// Every title of Continue Watching, as a grid, instead of Home.
    var continueAll = false
    /// The Continue Watching card whose menu is open.
    var entryMenu: WatchEntry?
    /// The title whose card menu is open (a long press on a poster), or nil.
    var titleMenu: MetaPreview?

    // MARK: State

    var screen: Screen = .loading
    /// The theme shown while a profile's theme is being picked in the editor; nil otherwise.
    var previewTheme: MoriviaTheme?
    var mainTab: MainTab = LockedScope.landing
    var settingsSection = ""
    /// Which button of the start menu has focus when it opens: 0 Sign In, 1 Continue without account.
    var signInFocus = 0
    /// Opened from Settings, Who's watching goes back there with Back.
    var whoFromSettings = false
    /// The Settings row that opened another screen (the code page, a profile, Who's watching): focus goes back to it
    /// when Settings shows again. Android's `SettingsFocus.returnTo`.
    @ObservationIgnored var settingsReturnTo: String?
    /// A short message at the bottom of the screen (a strings key), cleared after a moment.
    var notice: String?
    /// "You were signed out": the account ended without the viewer signing out. Shown once on the start menu.
    var signedOutNotice = false
    /// Tells the account which TVs use it.
    @ObservationIgnored private(set) lazy var devices = DeviceRegistration(account: account)
    /// The posters of the wall behind the sign-in pages.
    var wallPosters: [String] = []
    /// A whole catalog opened from "Show all" at the end of its row, or nil.
    var seeAll: HomeRow?
    /// Home's hero and rows.
    var home: HomeState = .loading
    @ObservationIgnored var homeTask: Task<Void, Never>?
    @ObservationIgnored var homeBuilding = false
    @ObservationIgnored var homeRevision = -1
    @ObservationIgnored var homeArrangement = ""

    /// Whether the loading screen stays up for a moment when the app opens.
    /// The app language chosen in Appearance ("" for the device's own); a change redraws every page.
    var language: String = Strings.chosen
    var startupSplash: Bool = UserDefaults.standard.object(forKey: AppPrefs.startupSplashKey) as? Bool ?? true
    /// A morivia:// link from the Top Shelf waiting until a profile is open.
    var pendingLink: URL?

    @ObservationIgnored private var signingOut = false
    // The sign-in code kept ready while the start menu is up (it stays until the next one has come), the request
    // making one, a count that tells a late answer it is out of date, and codes made while nobody pressed anything.
    @ObservationIgnored private var tvLoginAhead: TvLogin?
    @ObservationIgnored private var tvLoginAheadTask: Task<Void, Never>?
    @ObservationIgnored private var tvLoginAheadRound = 0
    @ObservationIgnored private var tvLoginAheadMade = 0
    @ObservationIgnored private var noticeTask: Task<Void, Never>?

    /// "More like this" from Trakt or Simkl, by source, type and id, and the order they were last used in.
    @ObservationIgnored private var relatedCache: [String: [MetaPreview]] = [:]
    @ObservationIgnored private var relatedOrder: [String] = []
    /// Counts scores given here, so a read of Trakt that raced one does not overwrite it.
    @ObservationIgnored private var ratingChanges = 0
    /// Scores on their way to Trakt: Trakt cannot be read as the whole truth until they arrive.
    @ObservationIgnored private var ratingsSending = 0
    @ObservationIgnored private var ratingsAt: Int64 = 0
    /// The hourly read of the tracking services and the account for the open profile.
    @ObservationIgnored private var hourlyTask: Task<Void, Never>?

    init() {
        Diagnostics.recordCrashes()
        session.load()
        account.load()
        // The session ended on the server or was cleared: back to the sign-in menu.
        if session.mode == .account && !account.signedIn { session.set(.signedOut) }
        // An account has its own profiles; without one the TV shows those made without an account.
        profiles.use(session.mode == .account ? account.userId : nil)
        addons.tmdb = tmdb
        addons.media = media
        sync = AccountSync(account: account, profiles: profiles, addons: addons) { [weak self] in
            // Add-ons or titles that arrive from the account change what Home shows.
            guard let self, self.screen == .main else { return }
            self.loadHome()
        }
        sync.removeProfile = { [weak self] id in
            // Removed on the account while it was in use here: back to Who's watching.
            guard let self else { return }
            let inUse = self.profiles.activeId == id
            self.deleteProfile(id, onAccount: false)
            if inUse && self.screen == .main { self.screen = .whoIsWatching }
        }
        historySync = HistorySync(account: account, profiles: profiles, addons: addons, history: history,
                                  number: { [weak self] in self?.sync.number() },
                                  clientId: { [weak self] in self?.sync.clientId ?? "" })
        history.sync = historySync
        history.fromFurthest = { [weak self] in self?.settings.nextFromFurthest ?? false }
        history.showUnaired = { [weak self] in self?.settings.showUnaired ?? false }
        history.progressSince = { [weak self] in self?.sources.progressSince() ?? 0 }
        simkl.settings = settings
        // A play stopped inside the known end credits reaches Simkl as watched to the end.
        simkl.creditsReached = { videoId, positionMs in EndCredits.reached(videoId, positionMs: positionMs) }
        mdblist.hiddenLists = { [weak self] in self?.sources.mdblistHidden ?? [] }
        sharedSync.applied = { [weak self] kind in
            guard let self, let id = self.profiles.activeId else { return }
            switch kind {
            case .settings: self.settings.loadFor(self.profiles.primaryId ?? id, keysFrom: self.loginsOf(id, .skipTimes))
            case .plugins:
                self.plugins.loadFor(self.profiles.primaryId ?? id)
                // Plugin scripts are fetched only where their pages show: not in the locked-only app.
                if !LockedScope.lockedOnly { Task { await self.plugins.fetchMissing() } }
            case .experience: self.experience.reload()
            case .collections: self.collections.loadFor(self.profiles.primaryId ?? id)
            case .media: self.media.loadFor(self.profiles.primaryId ?? id)
            }
            if self.screen == .main { self.loadHome() }
        }
        // A failure here (an older account database without this table) never marks the account sync as failed.
        sync.alsoPull = { [weak self] in
            try? await self?.sharedSync.sync()
            await self?.syncKeys()
        }
        sync.pullHistory = { [weak self] n, profile in
            guard let self else { return }
            try await self.historySync.pull(n, profile)
            // The account's first profile has its library, progress and watched marks here now: what was used
            // without an account and the account lacks is added and sent up.
            if profile == self.profiles.primaryId { await self.carryGuest() }
        }
        if let active = profiles.active { loadProfileData(active.id) }
        // The keys' services, and a key typed, changed or cleared on this TV going to the account a moment later.
        startKeySync()
        wallPosters = catalogs.savedWallPosters()
        updates.onFound = { [weak self] in self?.showNotice("update_ready_notice") }
        // The daily look for a newer build belongs to the hidden About page: off in the locked-only app.
        if !LockedScope.lockedOnly { updates.checkDaily() }
        // A session the server ends while the app is open (its refresh refused) leaves the account the same soft way.
        account.onSessionEnded = { [weak self] in
            self?.devices.signedOut()
            self?.leaveAccountUnexpected()
        }
        // Every sign-in tells the account about this TV.
        account.onSignedIn = { [weak self] in
            guard let self else { return }
            self.dropAheadTvLogin()
            Task { await self.devices.signedIn() }
        }
        if session.mode == .account {
            Task {
                await self.devices.signedIn()
                await self.checkAccountAtStart()
            }
        }
    }

    // MARK: Theme

    /// The theme on show: the one being picked in the editor, the profile's, or the last one used.
    var theme: MoriviaTheme { previewTheme ?? (signOutLoading ? nil : profiles.active?.theme) ?? themeNoProfile }

    /// True while the TV is used without an account.
    var guest: Bool { session.mode == .guest }

    // MARK: Start

    /**
     * Runs while the loading screen shows and returns when the next screen is ready to be seen: the account's
     * profiles are here, and Home has started when a profile opens by itself.
     */
    func warmUp() async {
        if session.mode == .signedOut {
            // The list of films first: the wall is whole when the sign-in page shows.
            _ = await withTimeout(Self.wallWait) { self.wallPosters = await self.catalogs.refreshWallPosters() }
            return
        }
        // Signed in, the wall is not shown now: its list is kept fresh for the next time.
        Task { self.wallPosters = await self.catalogs.refreshWallPosters() }
        if session.mode == .account {
            _ = await withTimeout(Self.profilesWait) { await self.sync.fetchProfiles() }
        }
        // The profile's things are read only when a profile opens by itself; otherwise the viewer picks one first.
        if startPageNow() == .home {
            if profiles.activeId == nil, let first = profiles.profiles.first {
                enterProfile(first, navigate: false)
            } else {
                loadHome()
            }
            await prepareProfile()
        }
    }

    func screenAfterLoading() -> Screen {
        // Signed out after the menu was left once: the TV is used without an account, as a guest is.
        if session.mode == .signedOut && session.seenStart { useWithoutAccount() }
        switch startPageNow() {
        case .menu: return .signInMenu
        case .home:
            if profiles.activeId == nil, let first = profiles.profiles.first { enterProfile(first, navigate: false) }
            return .main
        case .whoIsWatching: return .whoIsWatching
        }
    }

    func startPageNow() -> StartPage {
        startPage(mode: session.mode, seenStart: session.seenStart, profileCount: profiles.profiles.count,
                  onlyLocked: profiles.profiles.first?.locked == true,
                  rememberLast: AppPrefs.rememberLastProfile, lastLocked: profiles.active?.locked)
    }

    /// True when opening the app again may carry on as the profile used last.
    var staysOnReturn: Bool { AppPrefs.rememberLastProfile && profiles.active?.locked == false }

    /**
     * The app was left and opened again while it still ran: it lands where a cold start would, Who's watching or the
     * landing page as the profile used last, and not on the page it was left on.
     */
    func reopened() {
        if playing != nil || (screen != .main && screen != .whoIsWatching) { return }
        if screen == .main {
            mainTab = LockedScope.landing
            settingsSection = ""
            trail.clear()
        }
        switch startPageNow() {
        case .whoIsWatching: if screen == .main { screen = .whoIsWatching }
        case .home: if screen == .whoIsWatching, let active = profiles.active { enterProfile(active) }
        case .menu: break
        }
    }

    /// The theme on show with no profile chosen.
    var themeNoProfile: MoriviaTheme {
        themeWithoutProfile(session.mode, signingOut: signOutLoading, firstProfile: profiles.profiles.first?.theme)
    }

    // MARK: Signing in and out

    // MARK: A sign-in code made ahead

    /**
     * Keeps a sign-in code ready while the start menu is up (`TvCodeAhead`): a new one a little before the one held
     * could no longer be shown for five minutes, which is then dropped; seven in a row at most while nobody presses
     * anything. [active]: the viewer did something on the menu (opened it, moved on it, opened a page), which starts
     * that count again.
     */
    func prefetchTvLogin(active: Bool = false) {
        guard account.server.configured, !account.signedIn else { return }
        if active { tvLoginAheadMade = 0 }
        if tvLoginAheadTask != nil { return }
        let now = Date()
        let held: TvLogin? = tvLoginAhead
        if !TvCodeAhead.wantsNew(held?.expiresAt, now: now, made: tvLoginAheadMade) {
            // The idle count is used up and the code held can no longer be shown: it goes; the page makes its own.
            if let held, !TvCodeAhead.usable(held.expiresAt, now: now) {
                tvLoginAhead = nil
                dropTvLogin(held)
            }
            return
        }
        tvLoginAheadMade += 1
        tvLoginAheadRound += 1
        let round = tvLoginAheadRound
        let account = self.account
        tvLoginAheadTask = Task {
            let made: TvLogin? = try? await account.startTvLogin()
            // Signed in, or the request given up, while the answer was on its way: the code is not needed.
            guard round == self.tvLoginAheadRound else {
                if let made { self.dropTvLogin(made) }
                return
            }
            self.tvLoginAheadTask = nil
            guard let made else { return }
            if self.account.signedIn {
                self.dropTvLogin(made)
                return
            }
            // The code it replaces stays usable until this one is here; then it goes from the server.
            let old: TvLogin? = self.tvLoginAhead
            self.tvLoginAhead = made
            if let old { self.dropTvLogin(old) }
            // Its QR codes are drawn now too, so the page shows the code the moment it opens.
            await QrPictures.shared.prepare(made.webUrl)
            await QrPictures.shared.prepare(made.signUpUrl)
        }
    }

    /**
     * The code made ahead, if the server still gives it five minutes and the margin; on screen it counts down from a
     * full five minutes. The next one is made at once for the time after. Nil when there is none; the page then asks
     * itself.
     */
    func takeTvLogin() -> TvLogin? {
        let now = Date()
        let held: TvLogin? = tvLoginAhead
        tvLoginAhead = nil
        let ready: TvLogin? = held.flatMap { TvCodeAhead.usable($0.expiresAt, now: now) ? $0 : nil }
        if let held, ready == nil { dropTvLogin(held) }
        prefetchTvLogin(active: true)
        return ready?.shownFrom(now)
    }

    /// A code the TV no longer shows goes from the server, so it can no longer be approved. Never waited for.
    func dropTvLogin(_ login: TvLogin) {
        let account = self.account
        Task { try? await account.dropTvLogin(login) }
    }

    /// Signed in by any route: the code kept ready is not needed any more.
    private func dropAheadTvLogin() {
        tvLoginAheadRound += 1
        tvLoginAheadTask?.cancel()
        tvLoginAheadTask = nil
        if let held = tvLoginAhead { dropTvLogin(held) }
        tvLoginAhead = nil
    }

    func continueAsGuest() {
        finishSignOut()
        signInFocus = 1
        session.markSeen()
        session.set(.guest)
        // Never an account's profiles. Without one the TV gets one profile of its own and goes straight in;
        // with several, or a PIN, the picker asks first.
        profiles.use(nil)
        enterWithoutAccount()
    }

    /// Gives the TV used without an account its one profile when it has none yet.
    private func ensureGuestProfile() {
        if !profiles.profiles.isEmpty { return }
        profiles.create(guestProfileName, .original)
    }

    /// Into the app without an account: one open profile goes straight in through Loading, else Who's watching.
    private func enterWithoutAccount() {
        ensureGuestProfile()
        if profiles.profiles.count == 1, let only = profiles.profiles.first, !only.locked {
            enterProfile(only)
        } else {
            screen = .whoIsWatching
        }
    }

    /**
     * As Nuvio TV at every start: an account deleted elsewhere still has a working access token for a while, so the
     * server is asked whether it is still this account. Only a clear "gone" leaves it; no answer keeps the session.
     */
    private func checkAccountAtStart() async {
        if await account.sessionAlive() != false { return }
        leaveAccountUnexpected()
    }

    /// The account ended without the viewer signing out: it is left by Sign out's own soft way, once Loading is over
    /// and never during playback, and the start menu says so.
    private func leaveAccountUnexpected() {
        Task {
            while screen == .loading || playing != nil { try? await Task.sleep(for: .milliseconds(500)) }
            guard session.mode == .account, !signingOut else { return }
            signedOutNotice = true
            signOutHere()
        }
    }

    /// Called once the account server has given this TV a session.
    func accountSignedIn() {
        finishSignOut()
        // A new sign-in takes the account's keys first; a key missing on this TV never removes one there.
        keySync.newSession()
        signInFocus = 0
        signInFromApp = false
        settingsReturnTo = nil
        session.markSeen()
        // What was used without an account goes along to the account's first profile once that is fetched.
        guestCarry = (session.mode == .guest && profiles.activeId != nil)
            ? GuestCarry.Snapshot(library: history.library, progress: history.positions(), watched: history.moriviaWatched())
            : nil
        session.set(.account)
        profiles.use(account.userId)
        // Who's watching opens with the account's profiles already on it, in the theme of its first profile. The
        // account's Essential / Advanced choice is asked for alongside, so the first-time choice shows after Loading
        // only when the account has none; it is waited for at most a moment beyond the profiles.
        Task {
            let choice = Task { @MainActor in
                try? await self.sharedSync.takeExperienceAtSignIn()
                self.experience.reload()
            }
            await sync.fetchProfiles()
            _ = await withTimeout(Self.experienceAtSignIn) { await choice.value }
            profiles.rememberTheme(profiles.profiles.first?.theme ?? .original)
            screen = .whoIsWatching
        }
    }

    /// What was used here without an account, waiting for the account's first profile to be fetched ([GuestCarry]).
    @ObservationIgnored private var guestCarry: GuestCarry.Snapshot?

    /**
     * Once the account's first profile has its library, progress and watched marks here, what was saved without an
     * account and the account lacks is added here and sent up; the account wins every overlap ([GuestCarry]).
     */
    private func carryGuest() {
        guard let guest = guestCarry else { return }
        guestCarry = nil
        guard GuestCarry.on, !guest.isEmpty else { return }
        let plan = GuestCarry.plan(
            guest,
            accountLibrary: Set(history.library.map { "\($0.title.type):\($0.title.id)" }),
            accountProgress: Dictionary(history.positions().map { ($0.videoId, $0.updatedAt) }, uniquingKeysWith: { max($0, $1) }),
            accountWatched: history.moriviaWatched())
        history.adoptGuest(plan)
        if !plan.library.isEmpty { historySync.pushLibrary() }
        plan.progress.forEach { historySync.progress($0) }
        // Watched marks go up per title, with its kind and name where the guest had them.
        var titles: [String: MetaPreview] = [:]
        for title in guest.library.map(\.title) + guest.progress.map(\.title) where titles[title.id] == nil { titles[title.id] = title }
        let byTitle = Dictionary(grouping: plan.watched.map(GuestCarry.parts), by: { $0.0 })
        for (id, videos) in byTitle {
            let title = titles[id]
            let type = title?.type ?? (videos.contains { $0.1 != nil } ? "series" : "movie")
            historySync.sendWatched(id, type, title?.name ?? "", videos.map { ($0.1, $0.2) })
        }
    }

    /// True while the sign-in pages were opened from Settings without an account: Back goes back there.
    var signInFromApp = false

    /// Without an account, Settings > Account opens the code page; nothing saved on this TV is removed first.
    func signInFromSettings() {
        signInFromApp = true
        screen = .signInQr
    }

    /// Leaves the sign-in pages opened from Settings, back where they were opened.
    func backFromSignIn() {
        signInFromApp = false
        screen = .main
    }

    /// Signed out after the menu was left once: from here the TV is used without an account.
    private func useWithoutAccount() {
        session.set(.guest)
        profiles.use(nil)
        ensureGuestProfile()
    }

    /**
     * Signs this TV out of the account. What the account kept on this TV goes from it: its profiles with their PINs,
     * add-ons, library, progress, settings and sign-ins kept per profile. Nothing on the account itself is removed.
     */
    func signOutHere() {
        if signingOut || session.mode != .account { return }
        signingOut = true
        leavingAccount = true
        signInFocus = 0
        party.leave()
        homeTask?.cancel()
        Task {
            _ = await withTimeout(Self.signOutWall) { self.wallPosters = await self.catalogs.refreshWallPosters() }
            screen = .signInMenu
            // The page left keeps its theme while it fades away over the start menu (the root keeps it on that page);
            // only under it, once the change has begun, does the app turn Original.
            try? await Task.sleep(for: .milliseconds(Self.coverMs))
            signOutLoading = true
            profiles.rememberTheme(.original)
            try? await Task.sleep(for: Self.signOutFade)
            finishSignOut()
        }
    }

    /// What the account kept on this TV goes: its profiles, their PINs, data and sign-ins. Nothing on the account goes.
    private func leaveAccountHere() {
        let ids: [String] = profiles.profiles.map(\.id) + profiles.guestIds()
        account.signOut()
        sync.forgetAccount()
        profiles.clearAll()
        profiles.use(nil)
        profiles.clearGuests()
        profiles.use(nil)
        session.set(.signedOut)
        session.forgetSeen()
        keySync.newSession()
        mainTab = LockedScope.landing
        settingsSection = ""
        home = .loading
        ids.forEach(forgetProfileData)
        profiles.rememberTheme(.original)
        signOutLoading = false
    }

    /// As a guest goes back to where one can sign in. Nothing kept on the TV is removed.
    func signOut(toSignIn: Bool = false) {
        if signingOut { return }
        signingOut = true
        // Focus lands on the way the viewer came in: Sign In for an account, Continue without account for a guest.
        signInFocus = (toSignIn || session.mode == .account) ? 0 : 1
        Task {
            _ = await withTimeout(Self.signOutWall) { self.wallPosters = await self.catalogs.refreshWallPosters() }
            screen = .signInMenu
            // What is cleared goes once the start menu has fully faded in and settled, never during the fade.
            try? await Task.sleep(for: Self.signOutFade)
            finishSignOut()
        }
    }

    /// True from Sign out of an account until its things are gone from the TV: the app shows Original meanwhile.
    private(set) var signOutLoading = false
    /// The sign-out under way leaves an account (not a guest going back to the menu).
    @ObservationIgnored private var leavingAccount = false

    /// Also called before anyone comes in again, should that happen while the page is still fading.
    private func finishSignOut() {
        guard signingOut else { return }
        signingOut = false
        if leavingAccount {
            leavingAccount = false
            leaveAccountHere()
            return
        }
        party.leave()
        mainTab = LockedScope.landing
        settingsSection = ""
        if session.mode == .account { account.signOut() }
        if guest {
            // A guest who signs out leaves nothing behind: what was saved on this TV goes with them.
            homeTask?.cancel()
            home = .loading
            profiles.guestIds().forEach(forgetProfileData)
            profiles.clearGuests()
        }
        session.set(.signedOut)
        keySync.newSession()
        profiles.use(nil)
    }

    // MARK: Profiles

    func enterProfile(_ profile: Profile, navigate: Bool = true) {
        whoFromSettings = false
        let other = profiles.activeId != profile.id
        if other {
            party.leave()
            // Another viewer starts on the landing page, not on the page the last one left open.
            mainTab = LockedScope.landing
            settingsSection = ""
            search.reset()
            seeAll = nil
            collections.page = nil
            streams.close()
            playing = nil
            continueAll = false
            entryMenu = nil
            titleMenu = nil
            trailer = nil
        }
        profiles.select(profile)
        // The same profile again, its things already here: nothing is read again; the account is still asked for news.
        let reload = other || loadedProfile != profile.id
        func load() {
            if reload {
                loadedProfile = profile.id
                loadProfileData(profile.id)
            } else {
                sync.pull()
            }
            loadHome()
        }
        trail.clear()
        // The same profile again opens at once.
        if !navigate || (!other && !reload) {
            load()
            if navigate { screen = .main }
            return
        }
        // Another profile: the loading screen comes first and stays until the profile is ready to use, never shorter
        // than a moment, and goes only once its line has finished its sweep.
        screen = .loading
        Task {
            let started = Date()
            // A frame first, so reading the profile's things is never part of the change of screen.
            try? await Task.sleep(for: .milliseconds(Self.frameMs))
            guard profiles.activeId == profile.id else { return }
            load()
            await prepareProfile()
            let left = Self.profileLoadingMinimumMs - Int(Date().timeIntervalSince(started) * 1000)
            if left > 0 { try? await Task.sleep(for: .milliseconds(left)) }
            if screen == .loading && profiles.activeId == profile.id { await LoadingSweep.shared.awaitEnd() }
            if screen == .loading && profiles.activeId == profile.id { screen = .main }
        }
    }

    /// The profile whose things are read now, so entering it again reads nothing twice.
    @ObservationIgnored private var loadedProfile: String?

    /**
     * Waits until the open profile is ready to use. As Nuvio TV, entering does not wait for the account when this TV
     * already has the account's add-on list; only the first entry on this TV waits a moment for it.
     */
    func prepareProfile() async {
        guard session.mode == .account else { return }
        let wait: Int = AddonWait.forEntry(signedIn: true, listHere: sync.addonListHere)
        let asked: Bool = sync.pull()
        guard asked && wait > 0 else { return }
        _ = await withTimeout(.milliseconds(wait)) {
            try? await Task.sleep(for: .milliseconds(100))
            while self.sync.syncing { try? await Task.sleep(for: .milliseconds(100)) }
        }
    }

    /// Points every store at the profile's own data.
    /// The profile whose copy of an integration [id] uses: its own, or the first profile's.
    func loginsOf(_ id: String, _ login: SharedLogin) -> String {
        profiles.ownsLogin(id, login) ? id : (profiles.primaryId ?? id)
    }

    /// Every profile uses the first profile's settings, add-ons and services, so a change in any profile is a change for
    /// all. History, library and the tracking accounts stay personal, and each integration can be given a login of the
    /// profile's own.
    func loadProfileData(_ id: String) {
        let shared: String = profiles.primaryId ?? id
        settings.loadFor(shared, keysFrom: loginsOf(id, .skipTimes))
        live.loadFor(id)
        tmdb.loadFor(loginsOf(id, .tmdb))
        addons.loadFor(shared)
        media.loadFor(shared)
        collections.loadFor(shared)
        plugins.loadFor(shared)
        debrid.loadFor(loginsOf(id, .debrid))
        history.loadFor(id)
        // One viewer's search is not left on the screen for the next.
        search.reset()
        calendar.clear()
        experience.reload()
        simkl.loadFor(id)
        trakt.loadFor(id)
        mdblist.loadFor(id, keyFrom: loginsOf(id, .mdblistKey))
        sources.loadFor(id, oldSimilar: settings.similarSource, traktConnected: trakt.connected, simklConnected: simkl.connected)
        sharedSync.watch()
        sync.showProfile()
        // The hidden pages' background work (plugins, tracking services, hourly refresh) stays off in the locked-only app.
        guard !LockedScope.lockedOnly else { return }
        Task { await self.plugins.refresh() }
        // Every connected service brings its watched marks; only the Watch Progress source brings positions.
        Task { _ = await self.syncTrakt() }
        Task { _ = await self.syncSimkl() }
        Task { _ = await self.syncMdblist() }
        refreshHourly()
    }

    /**
     * Gives the profile in use a login of its own for an integration (empty the first time), or takes it back to the
     * first profile's. The first profile's logins are never touched by this.
     */
    func changeOwnLogin(_ login: SharedLogin, own: Bool) {
        guard let id = profiles.activeId else { return }
        if id == profiles.primaryId || profiles.ownsLogin(id, login) == own { return }
        if own && profiles.startsOwnLogin(id, login) {
            switch login {
            case .debrid: debrid.deleteFor(id)
            case .tmdb: tmdb.deleteFor(id)
            case .skipTimes: settings.clearKeysOf(id)
            case .mdblistKey: mdblist.deleteKeyFor(id)
            }
        }
        profiles.setOwnLogin(id, login, own)
        let from: String = loginsOf(id, login)
        switch login {
        case .debrid: debrid.loadFor(from)
        case .tmdb: tmdb.loadFor(from)
        case .skipTimes: settings.loadFor(profiles.primaryId ?? id, keysFrom: from)
        case .mdblistKey: mdblist.loadFor(id, keyFrom: from)
        }
    }

    /// Removes what a profile kept on this TV.
    func forgetProfileData(_ id: String) {
        settings.deleteFor(id)
        collections.deleteFor(id)
        plugins.deleteFor(id)
        media.deleteFor(id)
        debrid.deleteFor(id)
        history.deleteFor(id)
        simkl.deleteFor(id)
        trakt.deleteFor(id)
        mdblist.deleteFor(id)
        sources.deleteFor(id)
        Prefs.named("morivia_search_\(id)").clear()
        Prefs.named("morivia_tmdb_\(id)").clear()
        Prefs.named("morivia_addons_\(id)", .file).clear()
    }

    func deleteProfile(_ id: String, onAccount: Bool = true) {
        if onAccount { sync.profileDeleted(id) }
        profiles.delete(id)
        forgetProfileData(id)
    }

    // MARK: Copying between profiles

    /// Copies one Prefs set of profile [from] to profile [to]: all of it, or only the keys in [only].
    private func copyPrefs(_ name: String, from: String, to: String, only: Set<String>? = nil) {
        let values = Prefs.named(name + from).all.filter { only == nil || only!.contains($0.key) }
        Prefs.named(name + to).edit { e in
            if let only { only.forEach { e.remove($0) } } else { e.clear() }
            values.forEach { e.put($0.key, $0.value) }
        }
    }

    /// Gives profile [to] the own settings of profile [from]: its Live TV sources and their choices.
    func copySettings(from: String, to: String) {
        guard from != to else { return }
        copyPrefs("morivia_sources_", from: from, to: to)
        if profiles.activeId == to { loadProfileData(to) }
    }

    /**
     * Gives profile [to] the same API keys as profile [from]: TMDB, MDBList, IntroDB and Anime-Skip, and the debrid
     * services. Keys [from] shares with the first profile are shared by [to] too; keys of its own are copied as [to]'s
     * own. Sign-ins to Trakt, Simkl and MDBList lists stay with each profile. Nothing leaves this TV for it.
     */
    func copyKeys(from: String, to: String) {
        guard from != to, let first = profiles.primaryId else { return }
        for login in SharedLogin.allCases {
            let source = profiles.ownsLogin(from, login) ? from : first
            if to != first && source == first {
                // [from] uses the shared keys: so does [to] from now on.
                profiles.setOwnLogin(to, login, false)
                continue
            }
            if source == to { continue }
            if to != first {
                _ = profiles.startsOwnLogin(to, login)
                profiles.setOwnLogin(to, login, true)
            }
            switch login {
            case .debrid: copyPrefs("morivia_debrid_", from: source, to: to)
            case .tmdb: copyPrefs("morivia_tmdb_", from: source, to: to)
            case .skipTimes: copyPrefs("morivia_settings_", from: source, to: to, only: ["anime_skip_id", "introdb_key", "poster_pattern"])
            case .mdblistKey: copyPrefs("morivia_mdblist_", from: source, to: to, only: ["key", "user"])
            }
        }
        // The profile in use takes up its new keys at once; the account gets them as every key change does.
        if profiles.activeId == to || to == first, let active = profiles.activeId { loadProfileData(active) }
        Task { await self.syncKeys() }
    }

    // MARK: Titles

    /// Opens a title's page. A title known only by its Simkl id (from Simkl's "More like this") is looked up by its
    /// IMDb id first, so the add-ons understand it.
    func openTitle(_ item: MetaPreview) {
        // A person in search results opens their page.
        if item.type == TmdbStore.person {
            if let id = Int(item.id.substringAfter(":")) { trail.openEntity(.person(id: id, name: item.name)) }
            return
        }
        guard item.id.hasPrefix("simkl:") else {
            trail.openTitle(item)
            return
        }
        Task {
            guard let imdb = await simkl.imdbId(item.type, item.id) else {
                showNotice("notice_no_details")
                return
            }
            var found: MetaPreview = item
            found.id = imdb
            trail.openTitle(found)
        }
    }

    /// Plays a film, or an episode of a series: opens its source list.
    func play(_ meta: MetaDetail, _ video: Video?) { streams.open(meta, video) }

    /// Plays what a Continue Watching card points at; "Play manually" shows the source list instead of starting one.
    func playEntry(_ entry: WatchEntry, manual: Bool = false) {
        Task {
            guard let meta = await addons.meta(entry.title.type, entry.title.id) else {
                showNotice("notice_no_details")
                return
            }
            let video: Video? = meta.videos.first { $0.id == entry.videoId }
            streams.open(meta, video)
            if manual { streams.autoplayHandled = true }
        }
    }

    /// The YouTube id of the trailer playing over everything, or nil.
    var trailer: String?
    /// The title's other trailers, tried in turn when the one playing cannot play here.
    @ObservationIgnored var trailerOthers: [String] = []
    /// True while the trailer playing started by itself: only Back is taken, and it stops it.
    var trailerAuto = false

    /// Plays the first of [ids]; the rest wait in case it cannot play. [auto]: started by itself, without controls.
    func playTrailers(_ ids: [String], auto: Bool = false) {
        if YouTubeTrailers.trailersPaused {
            if !auto { showNotice("trailers_paused") }
            return
        }
        var seen: Set<String> = []
        let list: [String] = ids.filter { seen.insert($0).inserted }
        guard let first = list.first else { return }
        trailerOthers = Array(list.dropFirst())
        trailerAuto = auto
        trailer = first
    }

    /// Plays the first trailer of a title known only from its card, reading its page first.
    func playTrailerOf(_ item: MetaPreview, auto: Bool = false) {
        if YouTubeTrailers.trailersPaused {
            if !auto { showNotice("trailers_paused") }
            return
        }
        Task {
            let ids: [String] = await addons.meta(item.type, item.id)?.trailers ?? []
            if !ids.isEmpty { playTrailers(ids, auto: auto) } else if !auto { showNotice("trailer_none") }
        }
    }

    // MARK: Home

    /// Builds Home for the profile in use.
    func loadHome() {
        // Home is hidden in the locked-only app: no catalogs are fetched for it.
        guard !LockedScope.lockedOnly else { return }
        buildHome()
        buildCollectionRows()
    }

    // MARK: Tracking

    /// The connected tracking services, for the Library and watchlists.
    var trackSources: [TrackSource] {
        let all: [TrackSource] = [trakt, simkl, mdblist]
        return all.filter { $0.connected }
    }

    /// "More like this" from Trakt or Simkl, remembered so going back finds the same row. The last pages visited are
    /// kept, not every one since the app opened.
    func related(_ source: String, _ type: String, _ id: String) async -> [MetaPreview] {
        let key = "\(source)/\(type)/\(id)"
        if let kept = relatedCache[key] {
            relatedOrder.removeAll { $0 == key }
            relatedOrder.append(key)
            return kept
        }
        let found: [MetaPreview]
        if !id.hasPrefix("tt") {
            found = []
        } else if source == ProfileSettings.similarSimkl {
            found = await simkl.related(type, id)
        } else {
            found = await traktRelated(type, id)
        }
        if !found.isEmpty {
            relatedCache[key] = found
            relatedOrder.removeAll { $0 == key }
            relatedOrder.append(key)
            if relatedOrder.count > Self.relatedKept { relatedCache[relatedOrder.removeFirst()] = nil }
        }
        return found
    }

    func knownRelated(_ source: String, _ type: String, _ id: String) -> [MetaPreview] {
        relatedCache["\(source)/\(type)/\(id)"] ?? []
    }

    /// What Trakt tells anyone about related titles, without an account.
    private func traktRelated(_ type: String, _ imdb: String) async -> [MetaPreview] {
        if TrackingKeys.traktId.isEmpty || !imdb.hasPrefix("tt") { return [] }
        let kind: String = type == "movie" ? "movies" : "shows"
        let headers: [String: String] = ["trakt-api-version": "2", "trakt-api-key": TrackingKeys.traktId]
        let url = "https://api.trakt.tv/\(kind)/\(imdb)/related?limit=20"
        guard let answer = try? await MoriviaHttp.send("GET", url, headers: headers) else { return [] }
        if !(200..<300).contains(answer.code) { return [] }
        let movie: Bool = type == "movie"
        return trackObjects(parseJSON(answer.text)).compactMap { o -> MetaPreview? in
            let id: String = o.obj("ids")?.str("imdb") ?? ""
            if !id.hasPrefix("tt") { return nil }
            return trackedTitle(id, movie: movie, name: o.str("title"), year: o.int("year") ?? 0)
        }
    }

    /// Keeps the viewer's score here and sends it to the connected services.
    func rate(_ title: MetaPreview, stars: Int?) {
        history.setRating(title.id, stars)
        ratingChanges += 1
        guard title.id.hasPrefix("tt") else { return }
        ratingsSending += 1
        Task {
            // Trakt keeps every TV's scores the same; Settings → Tracking → Ratings adds Simkl or MDBList.
            let to: String = sources.ratings
            var failed = false
            if trakt.connected {
                do { try await trakt.rate(title, stars: stars) } catch { failed = true }
            }
            if to == TrackingSources.simkl && simkl.connected {
                do { try await simkl.rate(title, stars: stars) } catch { failed = true }
            }
            if to == TrackingSources.mdblist && mdblist.connected {
                do { try await mdblist.rate(title, stars: stars) } catch { failed = true }
            }
            ratingsSending -= 1
            ratingChanges += 1
            if failed { showNotice("tracking_sync_failed") }
        }
    }

    /// Takes a title out of Continue Watching here and in Trakt's paused list.
    func removeFromContinue(_ titleId: String) {
        history.removeFromContinue(titleId)
        guard trakt.connected && titleId.hasPrefix("tt") else { return }
        Task {
            do { try await trakt.removePlayback(titleId) } catch { showNotice("tracking_sync_failed") }
        }
    }

    /// Copies Trakt's watched marks and positions onto this device.
    @discardableResult
    func syncTrakt() async -> Bool {
        if !trakt.connected { return false }
        let profile: String? = profiles.activeId
        guard let found = try? await trakt.history() else { return false }
        if profiles.activeId != profile { return false }
        let days: Int = settings.continueDays
        let since: Int64 = nowMs() - Int64(days) * 86_400_000
        let progress: [WatchEntry] = days > 0 ? found.progress.filter { $0.updatedAt >= since } : found.progress
        importTracked(TrackingSources.trakt, TrackHistory(watched: found.watched, progress: progress))
        await noteWatchedSeries(profile)
        try? await trakt.refreshName()
        await pullRatings()
        return true
    }

    /**
     * Every series with a watched episode is held against its aired episodes, so one seen to the end gets its mark on
     * the poster without its page being opened first. A few at a time; one that cannot be read is skipped.
     */
    private func noteWatchedSeries(_ profile: String?) async {
        let ids: [String] = Array(history.seriesWithWatchedEpisodes())
        if ids.isEmpty { return }
        let store: AddonStore = addons
        var start = 0
        while start < ids.count {
            let end: Int = min(start + Self.seriesCheckAtOnce, ids.count)
            let batch: [String] = Array(ids[start..<end])
            start = end
            await withTaskGroup(of: MetaDetail?.self) { group in
                for id in batch {
                    group.addTask { @MainActor in await store.meta("series", id) }
                }
                for await meta in group {
                    if let meta, profiles.activeId == profile { history.noteSeries(meta) }
                }
            }
        }
    }

    /**
     * Takes a service's watched marks onto this device, and its positions only when it is the profile's Watch Progress
     * source: Continue Watching follows one service at a time.
     */
    private func importTracked(_ service: String, _ found: TrackHistory) {
        let taken: TrackHistory = sources.progress == service ? found : TrackHistory(watched: found.watched, progress: [])
        history.`import`(taken)
        sources.markSynced(service)
    }

    /// Copies MDBList's watched marks and positions onto this device.
    @discardableResult
    func syncMdblist() async -> Bool {
        if !mdblist.connected { return false }
        let profile: String? = profiles.activeId
        guard let found = try? await mdblist.history() else { return false }
        if profiles.activeId != profile { return false }
        importTracked(TrackingSources.mdblist, found)
        return true
    }

    /// Copies Simkl's watched marks onto this device.
    @discardableResult
    func syncSimkl() async -> Bool {
        if !simkl.connected { return false }
        let profile: String? = profiles.activeId
        guard let found = try? await simkl.history() else { return false }
        if profiles.activeId != profile { return false }
        var positions: [WatchEntry] = []
        if sources.progress == TrackingSources.simkl {
            positions = (try? await simkl.playback()) ?? []
        }
        importTracked(TrackingSources.simkl, TrackHistory(watched: found.watched, progress: positions))
        try? await simkl.refreshName()
        return true
    }

    /// Morivia's own history: fetched from the account again (a guest keeps it on this TV only).
    @discardableResult
    func syncMorivia() async -> Bool {
        if account.signedIn {
            sync.pull(force: true)
            try? await Task.sleep(for: .milliseconds(150))
            while sync.syncing { try? await Task.sleep(for: .milliseconds(200)) }
        }
        sources.markSynced(TrackingSources.morivia)
        return !sync.failed
    }

    /// Syncs one service by its key in [TrackingSources].
    @discardableResult
    func syncService(_ service: String) async -> Bool {
        switch service {
        case TrackingSources.trakt: return await syncTrakt()
        case TrackingSources.simkl: return await syncSimkl()
        case TrackingSources.mdblist: return await syncMdblist()
        case TrackingSources.morivia: return await syncMorivia()
        default: return false
        }
    }

    /**
     * What Simkl and MDBList have marked watched that Trakt has not: films ("tt…") and episodes ("tt…:season:episode").
     * Titles without an IMDb id are left out, Trakt could not place them.
     */
    func missingOnTrakt() async throws -> Set<String> {
        let onTrakt: Set<String> = try await trakt.history().watched
        var elsewhere = Set<String>()
        if simkl.connected { elsewhere.formUnion(try await simkl.history().watched) }
        if mdblist.connected { elsewhere.formUnion(try await mdblist.history().watched) }
        elsewhere.formUnion(importedWatched().keys)
        return elsewhere.filter { $0.hasPrefix("tt") && !onTrakt.contains($0) }
    }

    /// Counts repeated plays in Trakt's history; removes nothing.
    func traktDuplicates() async throws -> TraktDuplicates { try await trakt.duplicates() }

    /// Watched marks handed to the TV as a file, used once by Copy history to Trakt. Apple TV has no folder the
    /// viewer can put such a file in, so there are none.
    private func importedWatched() -> [String: String] { [:] }

    /// Removes the given plays from Trakt's history and reads it back; returns how many went.
    func removeTraktRepeats(_ ids: [Int64]) async throws -> Int {
        let removed: Int = try await trakt.removePlays(ids)
        await syncTrakt()
        return removed
    }

    /// Adds [keys] to Trakt and reads Trakt's history back; returns the films and episodes Trakt took.
    func copyToTrakt(_ keys: Set<String>) async throws -> (films: Int, episodes: Int) {
        let added = try await trakt.addHistory(Array(keys), dates: importedWatched())
        await syncTrakt()
        return added
    }

    /// Picks where Continue Watching and resume positions come from, and fetches them at once.
    func changeProgressSource(_ service: String) {
        sources.changeProgress(service)
        Task { await syncService(service) }
    }

    /**
     * How much the profile has watched: on Morivia (this profile's marks) and on each connected service, read from the
     * service itself. A service that is not connected or cannot be read is missing from the answer.
     */
    func watchCounts(_ services: [String]) async -> [String: WatchCounts] {
        var counts: [String: WatchCounts] = [:]
        counts[TrackingSources.morivia] = WatchCounts.of(history.moriviaWatched())
        if services.contains(TrackingSources.trakt) && trakt.connected {
            if let found = try? await trakt.history() { counts[TrackingSources.trakt] = WatchCounts.of(found.watched) }
        }
        // Leaving the page cancels the read: that is no failure and must not go on to the next service.
        if Task.isCancelled { return counts }
        if services.contains(TrackingSources.simkl) && simkl.connected {
            if let found = try? await simkl.history() { counts[TrackingSources.simkl] = WatchCounts.of(found.watched) }
        }
        if Task.isCancelled { return counts }
        if services.contains(TrackingSources.mdblist) && mdblist.connected {
            if let found = try? await mdblist.history() { counts[TrackingSources.mdblist] = WatchCounts.of(found.watched) }
        }
        return counts
    }

    /// Where "More like this" is read from, as the title page and the end of a video ask for it.
    var similarSource: String {
        // TMDB needs its key and Simkl its sign-in; without them Trakt's public list stands in.
        switch sources.similar {
        case TrackingSources.tmdb: return tmdb.connected ? ProfileSettings.similarTmdb : ProfileSettings.similarTrakt
        case TrackingSources.simkl: return simkl.connected ? ProfileSettings.similarSimkl : ProfileSettings.similarTrakt
        default: return ProfileSettings.similarTrakt
        }
    }

    /// A quick look for scores given on other devices, at most every two minutes.
    func refreshRatings() {
        // Scores show only on the hidden title pages: Trakt is not asked in the locked-only app.
        if LockedScope.lockedOnly { return }
        if !trakt.connected || nowMs() - ratingsAt < 2 * 60_000 { return }
        ratingsAt = nowMs()
        Task { await pullRatings() }
    }

    /**
     * Scores live in Trakt, so every TV shows the same ones. Scores given on this TV that Trakt does not have yet are
     * sent up once per profile first.
     */
    private func pullRatings() async {
        if !trakt.connected { return }
        guard let profile = profiles.activeId else { return }
        if ratingsSending > 0 { return }
        let before: Int = ratingChanges
        guard var scores = try? await trakt.myRatings() else { return }
        let prefs: Prefs = Prefs.named("morivia_sync")
        let sentKey = "ratings_sent_\(profile)"
        if !prefs.bool(sentKey) {
            var missing: [String: Int] = [:]
            for (id, stars) in history.allRatings() where id.hasPrefix("tt") && scores[id] == nil { missing[id] = stars }
            if !missing.isEmpty {
                do { try await trakt.rateAll(missing) } catch { return }
            }
            prefs.put(sentKey, true)
            for (id, stars) in missing { scores[id] = stars }
        }
        ratingsAt = nowMs()
        // A score given here while Trakt was being read wins; the next look picks it up.
        if profiles.activeId != profile || ratingChanges != before || ratingsSending > 0 { return }
        for (id, stars) in history.allRatings() where !id.hasPrefix("tt") { scores[id] = stars }
        history.replaceRatings(profile, scores)
    }

    /// Tells the connected tracking accounts what is playing and how far it has come: action is "start", "pause" or
    /// "stop". Live channels and short clips are not reported.
    func reportPlayback(_ action: String, _ request: PlayRequest, positionMs: Int64, lengthMs: Int64, live: Bool = false) {
        guard let meta = request.meta else { return }
        if lengthMs < PlayerEngine.clipBelowMs || live { return }
        // A file from one of the viewer's media servers tells that server too.
        if let item = ServerFiles.shared.item(request.stream) {
            media.report(item, action, positionMs: positionMs, durationMs: lengthMs)
        }
        let percent: Float = Float(positionMs) * 100 / Float(lengthMs)
        simkl.scrobble(action, meta: meta, video: request.video, positionMs: positionMs, lengthMs: lengthMs)
        trakt.scrobble(action, meta: meta, video: request.video, percent: percent)
        if action == "stop" && percent >= 80 { mdblist.finished(meta, video: request.video) }
    }

    /**
     * Next Up and Continue Watching stay current while the app stays open: every hour the tracking services and the
     * account are read again, so newly aired episodes and plays on other devices show up. Skipped while something plays.
     */
    private func refreshHourly() {
        hourlyTask?.cancel()
        let profile: String? = profiles.activeId
        hourlyTask = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(for: .milliseconds(Self.hourlyMs))
                guard let self, !Task.isCancelled else { return }
                if self.profiles.activeId != profile { return }
                if self.playing != nil { continue }
                await self.syncTrakt()
                await self.syncSimkl()
                await self.syncMdblist()
                self.sync.pull()
            }
        }
    }

    // MARK: Notices

    func showNotice(_ key: String) {
        notice = key
        noticeTask?.cancel()
        noticeTask = Task {
            try? await Task.sleep(for: Self.noticeShown)
            if !Task.isCancelled { notice = nil }
        }
    }

    // MARK: Timings (the shared values)

    static let wallWait: Duration = .milliseconds(8000)
    static let profilesWait: Duration = .milliseconds(6000)
    /// Until the start menu has crossed in and settled. Clearing waits for that, so the screen left never changes
    /// while it fades away over the start menu.
    static let signOutFade: Duration = .milliseconds(1200)
    /// The longest a sign-out waits for the wall before the start menu fades in.
    static let signOutWall: Duration = .milliseconds(450)
    /// How long Who's watching waits for the account's Essential / Advanced choice beyond its profiles at sign-in.
    static let experienceAtSignIn: Duration = .milliseconds(2000)
    static let profileLoadingMinimum: Duration = .milliseconds(700)
    static let profileLoadingMinimumMs = 700
    static let frameMs = 17
    /// A moment after the start menu was asked for: the page left is then covering it.
    static let coverMs = 60
    static let noticeShown: Duration = .milliseconds(3000)
    static let hourlyMs: Int64 = 3_600_000
    static let seriesCheckAtOnce = 4
    static let relatedKept = 60
}

enum AppPrefs {
    static let lastThemeKey = "last_theme"
    static let startupSplashKey = "startup_splash"
    /// Whether each opening of the app goes straight in as the profile used last, instead of Who's watching.
    static let rememberLastProfileKey = "remember_last_profile"

    static var rememberLastProfile: Bool { UserDefaults.standard.bool(forKey: rememberLastProfileKey) }

    static func changeRememberLastProfile(_ on: Bool) { UserDefaults.standard.set(on, forKey: rememberLastProfileKey) }
}

/// Runs [work] and gives up after [limit]; true when it finished in time.
@MainActor
func withTimeout(_ limit: Duration, _ work: @escaping @MainActor () async -> Void) async -> Bool {
    await withTaskGroup(of: Bool.self) { group in
        group.addTask { @MainActor in await work(); return true }
        group.addTask { try? await Task.sleep(for: limit); return false }
        let first = await group.next() ?? false
        group.cancelAll()
        return first
    }
}
