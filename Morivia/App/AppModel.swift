import SwiftUI

/// The screens the app moves between, as in the Android app (`AppGraph.kt`, `Screen`).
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

/// The tabs of the side menu, with the keys the Android app keeps (`mainTab`).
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
    /// The profile's library, watched marks and Continue Watching.
    let history = HistoryStore()
    /// Essential or Advanced: how much of Settings shows.
    let experience = ExperienceStore()
    @ObservationIgnored private(set) lazy var sharedSync = SharedSync(account: account, profiles: profiles)
    /// The profile's live TV sources, channels and guide.
    @ObservationIgnored private(set) lazy var live = LiveTvStore(settings: settings)
    /// The watch party this TV is in, if any.
    @ObservationIgnored private(set) lazy var party = WatchParty(account: account)
    /// Search, with the open profile's recent searches.
    @ObservationIgnored private(set) lazy var search = SearchModel(addons: addons, tmdb: tmdb) { [weak self] in
        self?.profiles.activeId.map { Prefs.named("morivia_search_\($0)") }
    }
    /// The title page that is open, and the trail of pages back from it.
    @ObservationIgnored private(set) lazy var detail = DetailModel(addons: addons, tmdb: tmdb)
    /// The Discover tab: its type, genre and year, kept while other tabs are open.
    @ObservationIgnored private(set) lazy var discover = DiscoverModel(addons: addons, tmdb: tmdb)
    /// The source list that is open.
    @ObservationIgnored private(set) lazy var streams = StreamModel(addons: addons)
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
    var mainTab: MainTab = .home
    var settingsSection = ""
    /// Which button of the start menu has focus when it opens: 0 Sign In, 1 Continue without account.
    var signInFocus = 0
    /// Opened from Settings, Who's watching goes back there with Back.
    var whoFromSettings = false
    /// A short message at the bottom of the screen (a strings key), cleared after a moment.
    var notice: String?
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

    @ObservationIgnored private var signingOut = false
    @ObservationIgnored private var noticeTask: Task<Void, Never>?

    init() {
        Diagnostics.recordCrashes()
        session.load()
        account.load()
        // The session ended on the server or was cleared: back to the sign-in menu.
        if session.mode == .account && !account.signedIn { session.set(.signedOut) }
        // An account has its own profiles; without one the TV shows those made without an account.
        profiles.use(session.mode == .account ? account.userId : nil)
        addons.tmdb = tmdb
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
        sharedSync.applied = { [weak self] kind in
            guard let self, let id = self.profiles.activeId else { return }
            switch kind {
            case .settings: self.settings.loadFor(self.profiles.primaryId ?? id, keysFrom: self.loginsOf(id, .skipTimes))
            case .experience: self.experience.reload()
            }
            if self.screen == .main { self.loadHome() }
        }
        // A failure here (an older account database without this table) never marks the account sync as failed.
        sync.alsoPull = { [weak self] in try? await self?.sharedSync.sync() }
        sync.pullHistory = { [weak self] n, profile in
            guard let self else { return }
            try await self.historySync.pull(n, profile)
        }
        if let active = profiles.active { loadProfileData(active.id) }
        wallPosters = catalogs.savedWallPosters()
        // An account deleted elsewhere still has a working access token for a while: back to the sign-in menu at once.
        if session.mode == .account {
            Task { if await self.account.sessionAlive() == false { self.signOut(toSignIn: true) } }
        }
    }

    // MARK: Theme

    /// The theme on show: the one being picked in the editor, the profile's, or the last one used.
    var theme: MoriviaTheme { previewTheme ?? profiles.active?.theme ?? profiles.lastTheme }

    /// True while the TV is used without an account.
    var guest: Bool { session.mode == .guest }

    // MARK: Start

    /**
     * Runs while the loading screen shows and returns when the next screen is ready to be seen: the account's
     * profiles are here, and Home has started when a profile opens by itself.
     */
    func warmUp() async {
        if session.mode == .signedOut {
            _ = await withTimeout(Self.wallWait) { self.wallPosters = await self.catalogs.refreshWallPosters() }
            return
        }
        // Signed in, the wall is not shown now: its list is kept fresh for the next time.
        Task { self.wallPosters = await self.catalogs.refreshWallPosters() }
        if session.mode == .account {
            _ = await withTimeout(Self.profilesWait) { await self.sync.fetchProfiles() }
        }
        // Home is only built when a profile opens by itself; otherwise the viewer picks one first.
        if profiles.profiles.count == 1, let only = profiles.profiles.first, !only.locked {
            if profiles.activeId == nil {
                enterProfile(only, navigate: false)
            } else {
                loadHome()
                sync.pull(force: true)
            }
        }
    }

    func screenAfterLoading() -> Screen {
        if session.mode == .signedOut { return .signInMenu }
        if profiles.profiles.count == 1, let only = profiles.profiles.first, !only.locked {
            if profiles.activeId == nil { enterProfile(only, navigate: false) }
            return .main
        }
        return .whoIsWatching
    }

    // MARK: Signing in and out

    func continueAsGuest() {
        finishSignOut()
        signInFocus = 1
        session.set(.guest)
        // Never an account's profiles. A guest makes a profile first, as a new account does.
        profiles.use(nil)
        screen = .whoIsWatching
    }

    /// Called once the account server has given this TV a session.
    func accountSignedIn() {
        finishSignOut()
        signInFocus = 0
        session.set(.account)
        profiles.use(account.userId)
        // Who's watching opens with the account's profiles already on it.
        Task {
            await sync.fetchProfiles()
            screen = .whoIsWatching
        }
    }

    /// Signs this TV out of the account, or as a guest goes back to where one can sign in.
    func signOut(toSignIn: Bool = false) {
        if signingOut { return }
        signingOut = true
        // Focus lands on the way the viewer came in: Sign In for an account, Continue without account for a guest.
        signInFocus = (toSignIn || session.mode == .account) ? 0 : 1
        screen = .signInMenu
        // What is cleared goes once the page being left has faded out, so it does not change while it leaves.
        Task {
            try? await Task.sleep(for: Self.signOutFade)
            finishSignOut()
        }
    }

    /// Also called before anyone comes in again, should that happen while the page is still fading.
    private func finishSignOut() {
        guard signingOut else { return }
        signingOut = false
        party.leave()
        mainTab = .home
        settingsSection = ""
        if session.mode == .account { account.signOut() }
        if guest {
            // A guest who signs out leaves nothing behind: what was saved on this TV goes with them.
            profiles.guestIds().forEach(forgetProfileData)
            profiles.clearGuests()
        }
        session.set(.signedOut)
        profiles.use(nil)
    }

    // MARK: Profiles

    func enterProfile(_ profile: Profile, navigate: Bool = true) {
        whoFromSettings = false
        let other = profiles.activeId != profile.id
        if other {
            party.leave()
            // Another viewer starts on Home, not on the page the last one left open.
            mainTab = .home
            settingsSection = ""
            search.reset()
            detail.clear()
            streams.close()
            playing = nil
            continueAll = false
            entryMenu = nil
            titleMenu = nil
            trailer = nil
        }
        profiles.select(profile)
        UserDefaults.standard.set(profile.theme.key, forKey: AppPrefs.lastThemeKey)
        loadProfileData(profile.id)
        loadHome()
        // The account's library, watched marks and Continue Watching come in as Home builds.
        sync.pull(force: true)
        guard navigate else { return }
        if !other {
            screen = .main
            return
        }
        // Another profile: the loading screen stays a moment, so it never just flashes by.
        screen = .loading
        Task {
            try? await Task.sleep(for: Self.profileLoadingMinimum)
            if screen == .loading && profiles.activeId == profile.id { screen = .main }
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
        debrid.loadFor(loginsOf(id, .debrid))
        history.loadFor(id)
        // One viewer's search is not left on the screen for the next.
        search.reset()
        experience.reload()
        sharedSync.watch()
        sync.showProfile()
    }

    /// Removes what a profile kept on this TV.
    func forgetProfileData(_ id: String) {
        settings.deleteFor(id)
        debrid.deleteFor(id)
        history.deleteFor(id)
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
        // The profile in use takes up its new keys at once.
        if profiles.activeId == to || to == first, let active = profiles.activeId { loadProfileData(active) }
    }

    // MARK: Titles

    /// Opens a title's page.
    func openTitle(_ item: MetaPreview) { detail.openTitle(item) }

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
        var seen: Set<String> = []
        let list: [String] = ids.filter { seen.insert($0).inserted }
        guard let first = list.first else { return }
        trailerOthers = Array(list.dropFirst())
        trailerAuto = auto
        trailer = first
    }

    /// Plays the first trailer of a title known only from its card, reading its page first.
    func playTrailerOf(_ item: MetaPreview, auto: Bool = false) {
        Task {
            let ids: [String] = await addons.meta(item.type, item.id)?.trailers ?? []
            if !ids.isEmpty { playTrailers(ids, auto: auto) } else if !auto { showNotice("trailer_none") }
        }
    }

    // MARK: Home

    /// Builds Home for the profile in use.
    func loadHome() { buildHome() }

    // MARK: Notices

    func showNotice(_ key: String) {
        notice = key
        noticeTask?.cancel()
        noticeTask = Task {
            try? await Task.sleep(for: Self.noticeShown)
            if !Task.isCancelled { notice = nil }
        }
    }

    // MARK: Timings (the Android values)

    static let wallWait: Duration = .milliseconds(8000)
    static let profilesWait: Duration = .milliseconds(6000)
    static let signOutFade: Duration = .milliseconds(560)
    static let profileLoadingMinimum: Duration = .milliseconds(700)
    static let noticeShown: Duration = .milliseconds(3000)
}

enum AppPrefs {
    static let lastThemeKey = "last_theme"
    static let startupSplashKey = "startup_splash"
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
