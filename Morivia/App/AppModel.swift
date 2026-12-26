import Network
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

    var glyph: MoriviaGlyph {
        switch self {
        case .home: return MenuIcons.home
        case .search: return MenuIcons.search
        case .discover: return MenuIcons.discover
        case .movies: return MenuIcons.movies
        case .series: return MenuIcons.series
        case .live: return MenuIcons.live
        case .library: return MenuIcons.library
        case .settings: return MenuIcons.settings
        }
    }
}

/// What the whole app shares: the stores, the screen on show and the profile in use. The port of `AppGraph.kt`, build 396.
/// What it does with a profile's things is in AppProfiles.swift, the tracking services' part in AppTracking.swift.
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
    /// Which profiles were on the account at sign-in, for their first page (395).
    let welcome = WelcomeBack()
    /// Wrong PIN tries kept on this TV (see [checkPin]).
    let pinGuard = PinGuard()
    /// Looks for newer Apple TV builds on GitHub.
    let updates = UpdateStore()
    /// The profile's tracking accounts.
    let trakt = TraktStore()
    let simkl = SimklStore()
    let mdblist = MdblistStore()
    /// Settings → Tracking → Sources, for the open profile.
    let sources = TrackingSources()
    /// The first profile's settings, plugins, Collections and media servers on the account.
    @ObservationIgnored private(set) lazy var sharedSync = SharedSync(account: account, profiles: profiles)
    /// The settings of profiles 2–6 on the account, each its own (379).
    @ObservationIgnored private(set) lazy var ownSettings = ProfileSettingsSync(account: account, profiles: profiles, clientId: { [weak self] in self?.sync.clientId ?? "" })
    /// The plugins, Collections and media servers profiles 2–6 keep of their own, on the account (382).
    @ObservationIgnored private(set) lazy var ownData = ProfileDataSync(account: account, profiles: profiles, clientId: { [weak self] in self?.sync.clientId ?? "" })
    /// Every profile's choices about its services on the account (395).
    @ObservationIgnored private(set) lazy var ownChoices = ProfileChoicesSync(account: account, profiles: profiles, clientId: { [weak self] in self?.sync.clientId ?? "" })
    /// The API keys that go both ways with the account (Data/KeySync.swift).
    @ObservationIgnored private(set) lazy var keySync = KeySync(account: account, profiles: profiles)
    /// The profile's live TV sources, channels and guide.
    @ObservationIgnored private(set) lazy var live = LiveTvStore(settings: settings)
    /// The watch party this TV is in, if any.
    @ObservationIgnored private(set) lazy var party = WatchParty(account: account)
    /// The title and person pages opened one from another, for Back.
    @ObservationIgnored private(set) lazy var trail = Trail(detail: detail)
    /// The profile's collections and the Home rows built from them.
    let collections = CollectionStore()
    /// Search, with the open profile's recent searches.
    @ObservationIgnored private(set) lazy var search = SearchModel(addons: addons, tmdb: tmdb, media: media) { [weak self] in
        self?.profiles.activeId.map { Prefs.named("morivia_search_\($0)") }
    }
    /// The title page that is open, and the trail of pages back from it.
    @ObservationIgnored private(set) lazy var detail = DetailModel(addons: addons, tmdb: tmdb, simkl: simkl)
    /// The Discover tab: its type, genre and year, kept while other tabs are open.
    @ObservationIgnored private(set) lazy var discover = DiscoverModel(addons: addons, tmdb: tmdb)
    @ObservationIgnored private(set) lazy var browse = BrowseModel(addons: addons, home: { [weak self] in self?.homeCatalogsShown() ?? [] })
    /// The source list that is open.
    @ObservationIgnored private(set) lazy var streams: StreamModel = {
        let model = StreamModel(addons: addons, media: media, plugins: plugins)
        model.found = { [weak self] list in
            guard let debrid = self?.debrid, debrid.resolving else { return }
            await debrid.checkCached(list.compactMap { $0.isTorrent ? $0.infoHash : $0.debridLink?.hash })
        }
        return model
    }()
    /// What the player is playing; nil when no player is open.
    var playing: PlayRequest?
    /// The address and headers of the last video played, for the source speed test in Advanced.
    @ObservationIgnored var lastStream: (String, [String: String])?
    /// Episodes started by Up next in a row, for "Still watching?".
    var autoEpisodes = 0
    @ObservationIgnored let catalogs = CatalogSource()
    @ObservationIgnored private(set) var sync: AccountSync!
    /// Brings the services' titles into the Library and counts Hours watched (389); read only from the services.
    @ObservationIgnored private(set) lazy var importer = ImportRunner(
        history: history, account: account, sync: { [unowned self] in self.sync }, activeId: { [weak self] in self?.profiles.activeId },
        meta: { [weak self] type, id in await self?.addons.meta(type, id) },
        changed: { [weak self] id in if self?.profiles.activeId == id { self?.refreshNumbers() } })
    /// Every title of Continue Watching, as a grid, instead of Home.
    var continueAll = false
    /// The Continue Watching card whose menu is open.
    var entryMenu: WatchEntry?
    /// The title whose card menu is open (a long press on a poster), or nil.
    var titleMenu: MetaPreview?

    // MARK: State

    var screen: Screen = .loading
    /// True until the loading screen the app starts with goes on to its first page (395); later ones are a profile's.
    @ObservationIgnored var startLoading = true
    /// The theme shown while a profile's theme is being picked in the editor; nil otherwise.
    var previewTheme: MoriviaTheme?
    var mainTab: MainTab = .home
    var settingsSection = ""
    /// Set by "Open add-ons" and the like: Settings opens with focus on the section's first setting, not on the list.
    @ObservationIgnored var settingsIntoPane = false
    /// Which button of the start menu has focus when it opens: 0 Sign In, 1 Continue without account.
    var signInFocus = 0
    /// Opened from Settings, Who's watching goes back there with Back.
    var whoFromSettings = false
    /// The profile Who's watching puts focus on when it opens next: the one just edited or added (378).
    @ObservationIgnored var whoFocusId: String?
    /// The Settings row that opened another screen (the code page, a profile, Who's watching): focus goes back to it
    /// when Settings shows again. Android's `SettingsFocus.returnTo`.
    @ObservationIgnored var settingsReturnTo: String?
    /// A short message at the bottom of the screen (a strings key), cleared after a moment.
    private(set) var notice: String?
    /// "You were signed out": the account ended without the viewer signing out. Shown once on the start menu.
    var signedOutNotice = false
    /// Tells the account which TVs use it.
    @ObservationIgnored private(set) lazy var devices = DeviceRegistration(account: account)
    /// The posters of the wall behind the sign-in pages.
    private(set) var wallPosters: [String] = []
    /// A whole catalog opened from "Show all" at the end of its row, or nil.
    var seeAll: HomeRow?
    /// Home's hero and rows.
    var home: HomeState = .loading { didSet { homeChanges += 1 } }
    /// How often [home] has changed.
    private(set) var homeChanges = 0
    @ObservationIgnored var homeTask: Task<Void, Never>?
    /// Asks again, later, for the rows that could not be read.
    @ObservationIgnored var homeRetry: Task<Void, Never>?
    @ObservationIgnored var homeBuilding = false
    @ObservationIgnored var homeBuild = 0
    @ObservationIgnored var homeRevision = -1
    @ObservationIgnored var homeArrangement = ""

    /// The app language chosen in Appearance ("" for the device's own); a change redraws every page.
    var language: String = Strings.chosen
    /// Whether the loading screen shows when the app opens and when a profile is chosen (383); this TV only.
    var startupSplash: Bool = AppPrefs.startupSplash {
        didSet { UserDefaults.standard.set(startupSplash, forKey: AppPrefs.startupSplashKey) }
    }
    /// A morivia:// link from the Top Shelf waiting until a profile is open.
    var pendingLink: URL?
    /// "Exit Morivia?" shows.
    var askExit = false
    /// The app was left with Exit: opened again, it starts where a cold start would (see [reopened]).
    @ObservationIgnored var leftByExit = false

    @ObservationIgnored private var signingOut = false
    /// The sign-out under way leaves an account (not a guest going back to the menu).
    @ObservationIgnored private var leavingAccount = false
    /// The last changes on their way to the account, while Sign out fades.
    @ObservationIgnored private var lastSend: Task<Void, Never>?
    // The sign-in code kept ready while the start menu is up (it stays until the next one has come), the request
    // making one, a count that tells a late answer it is out of date, and codes made while nobody pressed anything.
    @ObservationIgnored private var tvLoginAhead: TvLogin?
    @ObservationIgnored private var tvLoginAheadTask: Task<Void, Never>?
    @ObservationIgnored private var tvLoginAheadRound = 0
    @ObservationIgnored private var tvLoginAheadMade = 0
    @ObservationIgnored private var noticeTask: Task<Void, Never>?
    /// The messages still to be shown.
    @ObservationIgnored private var noticesWaiting: [String] = []
    /// True from the first of some messages until the last has gone, between two of them too: what gives them its place stays
    /// away all that time (397).
    private(set) var noticing = false
    /// The wall's list and pictures on their way.
    @ObservationIgnored private var wallFetch: Task<Void, Never>?
    /// Counts the sign-ins and sign-outs, so an answer to an earlier one changes nothing.
    @ObservationIgnored private var signInRound = 0
    /// The language the app turns to once the page being left is out of sight.
    @ObservationIgnored private var languageNext: String?

    /// The profile whose things (settings, add-ons, history...) are read into the app now.
    @ObservationIgnored var loadedProfile: String?
    /// The open profile's numbers as last counted on this TV, each nil before it was counted once.
    var profileTotals = ProfileTotals()
    @ObservationIgnored var totalsTask: Task<Void, Never>?
    @ObservationIgnored var importTask: Task<Void, Never>?
    @ObservationIgnored var importAgain = false
    /// A theme picked in Settings on its way to the account.
    @ObservationIgnored var themeSend: Task<Void, Never>?
    /// Tells the account's queue when the TV has a network again.
    @ObservationIgnored private var network: NetworkWatch?

    // MARK: The first-time pages

    /// True once the account's profiles are fetched after signing in.
    private(set) var connectedReady = false
    /// The profile whose first-time numbers page was passed (385): it shows once per first entry.
    private(set) var numbersPassedFor: String?
    /// True for the first numbers page after a sign-up: it says Account created (385).
    private(set) var signedUpNumbers = false
    /// The entered profile's numbers for its first-time page (385); nil until known, or when the account cannot be asked.
    private(set) var entryCounts: AccountSync.ProfileCounts?
    /// The entered profile's hours as the account counts them (390), read while its loading screen shows; nil until known.
    private(set) var entryHours: Int?
    /// The guest's titles on their way to the profile's Library when it was opened (395).
    private(set) var entryGuestTitles = 0
    @ObservationIgnored private var entryTasks: [Task<Void, Never>] = []
    /// The profile made for a guest since the app was opened, as it was then (395); only in memory.
    @ObservationIgnored private var guestMadeNow: Profile?

    /// "More like this" from Trakt or Simkl, by source, type and id, and the order they were last used in.
    @ObservationIgnored var relatedCache: [String: [MetaPreview]] = [:]
    @ObservationIgnored var relatedOrder: [String] = []
    /// Counts scores given here, so a read of Trakt that raced one does not overwrite it.
    @ObservationIgnored var ratingChanges = 0
    /// Scores on their way to Trakt: Trakt cannot be read as the whole truth until they arrive.
    @ObservationIgnored var ratingsSending = 0
    @ObservationIgnored var ratingsAt: Int64 = 0
    /// The hourly read of the tracking services and the account for the open profile.
    @ObservationIgnored var hourlyTask: Task<Void, Never>?

    init() {
        Diagnostics.recordCrashes()
        session.load()
        account.load()
        // The sign-in ended while the app was closed: the account is left below as by Sign out (397). Not chosen by the
        // viewer, so the start menu says so.
        let endedWhileClosed = session.mode == .account && !account.signedIn
        if endedWhileClosed { signedOutNotice = true }
        // An account has its own profiles; without one the TV shows those made without an account.
        profiles.use(endedWhileClosed ? AccountSync.lastUser : session.mode == .account ? account.userId : nil)
        addons.tmdb = tmdb
        addons.media = media
        // Add-ons or titles that arrive from the account change what Home shows.
        sync = AccountSync(account: account, profiles: profiles, addons: addons, history: history) { [weak self] in
            if self?.screen == .main { self?.loadHome() }
        }
        wireHistory()
        wireAccount()
        wireProfileSync()
        if endedWhileClosed { leaveAccountHere() }
        // The profiles here at the first start of 391 are left as they are; those arriving later get their own keys.
        recordProfilesOnce()
        // The profile pictures on offer: the kept catalog at once, the server's at most once a day (379), guests too.
        AvatarCatalog.shared.load()
        Task { await AvatarCatalog.shared.refresh(account.server) }
        // Every profile on this TV keeps its own lists (385).
        profiles.profiles.map(\.id).forEach { makeListsOwn($0) }
        // The keys' services, and a key typed, changed or cleared on this TV going to the account a moment later.
        startKeySync()
        network = NetworkWatch { [weak self] in self?.networkIsBack() }
        watchWelcome()
        if let active = profiles.active { loadProfileData(active.id) }
        wallPosters = catalogs.savedWallPosters()
        updates.onFound = { [weak self] in self?.showNotice("update_ready_notice") }
        updates.checkDaily()
        if session.mode == .account {
            Task { await devices.signedIn() }
            // An account deleted elsewhere still has a working access token for a while: back to the sign-in menu at once.
            Task { await checkAccountAtStart() }
        }
        Soft.still = { [weak self] in self?.settings.reduceMotion ?? false }
    }

    /// What the history, the tracking services and the import tell each other.
    private func wireHistory() {
        history.sync = sync
        history.fromFurthest = { [weak self] in self?.settings.nextFromFurthest ?? false }
        history.showUnaired = { [weak self] in self?.settings.showUnaired ?? false }
        // The days count only while a service is really what Continue Watching follows here (395).
        history.progressSince = { [weak self] in self.map { $0.progressFromMorivia ? 0 : $0.sources.progressSince() } ?? 0 }
        // Played to the end here (never a mark set by hand): Hours watched grows (389).
        history.onPlayedToEnd = { [weak self] key, minutes in Task { await self?.importer.played(key, minutes) } }
        simkl.settings = settings
        // A play stopped inside the known end credits reaches Simkl as watched to the end.
        simkl.creditsReached = { videoId, positionMs in EndCredits.reached(videoId, positionMs: positionMs) }
        mdblist.hiddenLists = { [weak self] in self?.sources.mdblistHidden ?? [] }
        // A disconnect lets a new connection copy that service's history once more (390).
        trakt.onDisconnect = { [weak self] in Task { await self?.importer.disconnected(TrackingSources.trakt) } }
        simkl.onDisconnect = { [weak self] in Task { await self?.importer.disconnected(TrackingSources.simkl) } }
        mdblist.onDisconnect = { [weak self] in Task { await self?.importer.disconnected(TrackingSources.mdblist) } }
    }

    /// What the account's sync and session tell the app.
    private func wireAccount() {
        // Watched on another device: the next episode comes into Continue Watching here too, when Morivia is its source (395).
        sync.nextFromMarks = { [weak self] in self?.progressFromMorivia ?? true }
        sync.readRemovals = { [weak self] id in _ = await self?.importer.accountHours(id) }
        sync.nextArrived = { [weak self] in self?.refreshNumbers() }
        sync.listsArrived = { [weak self] in self?.refreshNumbers() }
        sync.historyFetched = { [weak self] id in Task { await self?.importer.sendAgain(id) } }
        sync.awaitStill = { await until { !RootFade.shared.fading } }
        sync.isPlaying = { [weak self] in self?.playing != nil }
        sync.lastInputAt = { ShowcaseClock.shared.pressedAt }
        sync.removeProfile = { [weak self] id in
            // Removed on the account while it was in use here: back to Who's watching. Also while its loading screen
            // shows, which otherwise waited for a profile no longer there and never went (380).
            guard let self else { return }
            let inUse = self.profiles.activeId == id
            self.deleteProfile(id, onAccount: false)
            // Not while signing out, whose start menu is on its way (395), nor behind the app's own loading screen, which
            // goes on to the right page by itself (395).
            if inUse && !self.signingOut
                && removedLeadsToPicker(loading: self.screen == .loading, starting: self.startLoading, inside: self.screen == .main) {
                self.screen = .whoIsWatching
            }
        }
        // A code request says what this TV is called (386).
        account.deviceName = { DeviceRegistration.name }
        // Every sign-in tells the account about this TV.
        account.onSignedIn = { [weak self] in
            guard let self else { return }
            self.dropAheadTvLogin()
            Task { await self.devices.signedIn() }
        }
        // The server ended the session while the app was open (the account deleted, or this TV removed from it on
        // morivia.app): the account is left as by Sign out, and the start menu says so.
        account.onSessionEnded = { [weak self] in
            guard let self else { return }
            self.devices.signedOut()
            Task {
                try? await Task.sleep(for: Self.unexpectedSignOutSettle)
                if self.account.userId == nil && self.session.mode == .account && !self.signingOut { await self.leaveAccountUnexpected() }
            }
        }
    }

    /// [WelcomeBack] watches the session and the profile list; signing in and out know nothing of it.
    private func watchWelcome() {
        let read: @MainActor () -> WelcomeBack.Seen = { [unowned self] in
            WelcomeBack.Seen(account: session.mode == .account, ready: connectedReady, ids: profiles.profiles.map(\.id))
        }
        let see: @MainActor (WelcomeBack.Seen) -> Bool = { [weak self] now in
            guard let self else { return false }
            self.welcome.see(now, onAccount: { self.sync.numberOf($0) != nil }, answered: self.signedUpNumbers || !self.sync.failed)
            return true
        }
        welcome.begin(read())
        _ = see(read())
        _ = follow(read, see)
    }

    // MARK: Theme

    /// The theme on show: the one being picked in the editor, the profile's, or the last one used.
    var theme: MoriviaTheme { previewTheme ?? (signOutLoading ? nil : profiles.active?.theme) ?? themeNoProfile }

    /// The theme on show with no profile chosen.
    var themeNoProfile: MoriviaTheme {
        themeWithoutProfile(session.mode, signingOut: signOutLoading, firstProfile: profiles.profiles.first?.theme)
    }

    /// True while the TV is used without an account.
    var guest: Bool { session.mode == .guest }

    // MARK: Start

    /**
     * Runs while the loading screen shows and returns when the next screen is ready to be seen: the account's profiles
     * are here, Home has its rows, and the sign-in pages have their posters.
     */
    func warmUp() async {
        if session.mode == .signedOut {
            // The list of films, then their pictures: the wall is whole when the sign-in page shows, unless it takes longer
            // than the loading screen may stay (397). What comes later fades in on the wall.
            let wall = Task { await self.fetchWall() }
            _ = await withTimeout(.milliseconds(LoadingDeadline.waitLeftMs)) { await wall.value }
            return
        }
        // Signed in, the wall is not shown now: its list is kept fresh for the next time, and its pictures wait until the
        // app has opened, so they never take from its first moments.
        Task {
            wallPosters = await catalogs.refreshWallPosters()
            try? await Task.sleep(for: Self.wallLater)
            await loadWallPictures()
        }
        // The account's profiles are waited for only until the loading screen's deadline (388): a slow answer carries on
        // behind and the profiles update in place. Until then the TV's own list decides, PIN locks included.
        if session.mode == .account {
            let fetch = Task { _ = await withTimeout(Self.profilesWait) { await self.sync.fetchProfiles() } }
            _ = await withTimeout(.milliseconds(LoadingDeadline.waitLeftMs)) { await fetch.value }
        }
        // Home is only built when a profile opens by itself; otherwise the viewer picks one first.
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
        startLoading = false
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

    /**
     * The app was left with Exit and opened again while it still ran in the background: it lands where a cold start would,
     * Who's watching or Home as the profile used last, and not on the page it was left on.
     */
    func reopened() {
        if playing != nil || (screen != .main && screen != .whoIsWatching) { return }
        // A fresh opening starts on Home, not on the tab or page the app was left on.
        if screen == .main {
            mainTab = .home
            settingsSection = ""
            trail.clear()
        }
        switch startPageNow() {
        case .whoIsWatching: if screen == .main { screen = .whoIsWatching }
        case .home: if screen == .whoIsWatching, let active = profiles.active { enterProfile(active) }
        case .menu: break
        }
    }

    /// Fetches the wall's pictures, a few at a time, so they are there when it is drawn.
    private func loadWallPictures() async { await PictureCache.shared.ready(wallPosters, atOnce: Self.wallAtOnce) }

    /// Reads the wall's list of films and then their pictures; asked for again meanwhile, it is the same one that goes on.
    private func fetchWall() async {
        if let under = wallFetch { return await under.value }
        let work = Task {
            wallPosters = await catalogs.refreshWallPosters()
            await loadWallPictures()
        }
        wallFetch = work
        await work.value
        wallFetch = nil
    }

    /// While a sign-in page shows without a wall (the TV had no network when the app opened), its list is asked for again,
    /// at longer and longer intervals (397); a network that comes back asks at once.
    func keepWall() async {
        var pause = Self.wallAgain
        while wallPosters.isEmpty && !Task.isCancelled {
            try? await Task.sleep(for: pause)
            if Task.isCancelled || !wallPosters.isEmpty { return }
            await fetchWall()
            pause = min(pause * 2, Self.wallAgainMost)
        }
    }

    /// The TV has a network again: what could not be had without one is asked for at once.
    private func networkIsBack() {
        sync.networkBack()
        PictureCache.shared.networkBack()
        guard session.mode == .signedOut || screen.signIn else { return }
        if wallPosters.isEmpty { Task { await fetchWall() } }
        if screen == .signInMenu { prefetchTvLogin() }
    }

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
        let now = TvCode.now()
        let held = tvLoginAhead
        if !TvCodeAhead.wantsNew(held?.expiresAtMs, now: now, made: tvLoginAheadMade) {
            // The idle count is used up and the code held can no longer be shown: it goes; the page makes its own.
            if let held, !TvCodeAhead.usable(held.expiresAtMs, now: now) {
                tvLoginAhead = nil
                dropTvLogin(held)
            }
            return
        }
        tvLoginAheadMade += 1
        tvLoginAheadRound += 1
        let round = tvLoginAheadRound
        tvLoginAheadTask = Task {
            let made: TvLogin? = try? await account.startTvLogin()
            // Signed in, or the request given up, while the answer was on its way: the code is not needed.
            guard round == tvLoginAheadRound else {
                if let made { dropTvLogin(made) }
                return
            }
            tvLoginAheadTask = nil
            guard let made else {
                // No code came: that is not one of the codes made while nobody pressed anything (397).
                tvLoginAheadMade = max(tvLoginAheadMade - 1, 0)
                return
            }
            if account.signedIn {
                dropTvLogin(made)
                return
            }
            // The code it replaces stays usable until this one is here; then it goes from the server.
            let old = tvLoginAhead
            tvLoginAhead = made
            if let old { dropTvLogin(old) }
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
        let now = TvCode.now()
        let held = tvLoginAhead
        tvLoginAhead = nil
        let ready = held.flatMap { TvCodeAhead.usable($0.expiresAtMs, now: now) ? $0 : nil }
        if let held, ready == nil { dropTvLogin(held) }
        prefetchTvLogin(active: true)
        return ready?.shownFrom(now)
    }

    /// True while a code made ahead is on its way from the account server (395).
    var tvLoginComing: Bool { tvLoginAheadTask != nil }

    /// The code on its way when a code page opens before it has come (395); nil when there is none or it fails.
    func comingTvLogin() async -> TvLogin? {
        guard let coming = tvLoginAheadTask else { return nil }
        _ = await withTimeout(TvCodeAhead.comingWait) { await coming.value }
        return tvLoginAhead == nil || Task.isCancelled ? nil : takeTvLogin()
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

    // MARK: Signing in

    func continueAsGuest() {
        finishSignOut()
        signInFocus = 1
        session.markSeen()
        session.set(.guest)
        // Never an account's profiles. Without one the TV gets one profile of its own and goes straight in;
        // with several, or a PIN, the picker asks first.
        profiles.use(nil)
        // Profile 1 of a TV used without an account starts in English (383), unless a language was chosen here. The words
        // change once this page is out of sight (397): under the menu they turned while it was still on the screen.
        if profiles.profiles.isEmpty && Strings.neverChosen { languageNext = "en" }
        // Essential or Advanced is asked when the profile is entered (383; each profile once, 385).
        experience.askAfterEntry()
        numbersPassedFor = nil
        signedUpNumbers = false
        signedOutNotice = false
        enterWithoutAccount()
    }

    /// The language chosen on the way in, from the moment the page left has gone from the screen.
    private func takeNextLanguage() async {
        guard languageNext != nil else { return }
        // Without a cover (no motion) the page left fades out first.
        if !RootFade.shared.coverUp { await until(Self.pageGoneWaitMs) { !RootFade.shared.fading && RootFade.shared.shown?.signIn == false } }
        guard let next = languageNext else { return }
        languageNext = nil
        Strings.choose(next)
        language = next
    }

    /// Gives the TV used without an account its one profile when it has none yet.
    private func ensureGuestProfile() {
        if !profiles.profiles.isEmpty { return }
        guestMadeNow = profiles.create(guestProfileName, .original)
    }

    /// Whether the profile in use has anything saved; true as well while its things are not read yet.
    private func somethingSaved(_ id: String) -> Bool {
        history.loadedProfile != id || !history.library.isEmpty || !history.positions().isEmpty || history.watchedCount > 0
            || !addons.addons.isEmpty || !plugins.repositories.isEmpty
    }

    /// Into the app without an account: one open profile goes straight to Home through Loading, else Who's watching.
    private func enterWithoutAccount() {
        ensureGuestProfile()
        if profiles.profiles.count == 1, let only = profiles.profiles.first, !only.locked {
            enterProfile(only)
        } else {
            screen = .whoIsWatching
        }
    }

    /// Called once the account server has given this TV a session.
    func accountSignedIn() {
        // Signed in on a page for a new account, or on one for an account there is already.
        let signedUp = screen == .signUpQr || screen == .signInEmail(signUp: true)
        connectedReady = false
        signedOutNotice = false
        languageNext = nil
        finishSignOut()
        // A new sign-in takes the account's keys first; a key missing on this TV never removes one there.
        keySync.newSession()
        sharedSync.newSession()
        signInFocus = 0
        signInFromApp = false
        settingsReturnTo = nil
        session.markSeen()
        // What was used without an account goes along to the account's first profile once that is fetched.
        sync.guestCarry = session.mode == .guest && profiles.activeId != nil
            ? GuestCarry.Snapshot(library: history.library, progress: history.positions(), watched: history.moriviaWatched())
            : nil
        session.set(.account)
        profiles.use(account.userId)
        // Every profile has its first-time pages (its numbers, Essential or Advanced) when it is opened next (385).
        experience.askAfterEntry()
        numbersPassedFor = nil
        // The first numbers page after a sign-up says the account was created (385).
        signedUpNumbers = signedUp
        // Who's watching opens straight after the sign-in page, with the account's profiles already on it (385). The
        // account's Essential / Advanced choice is asked for alongside.
        signInRound += 1
        let round = signInRound
        // Signed out, or in anew, while the account answered: this sign-in chooses nothing any more (397).
        func current() -> Bool { round == signInRound && session.mode == .account && account.signedIn }
        // The page of the sign-in is left this long after the approval at the latest (397): a slow answer goes on behind, and
        // the profiles come onto Who's watching as they arrive.
        let latest = Uptime.ms + Self.profilesAtSignInMs
        Task {
            let choice = Task {
                try? await sharedSync.takeExperienceAtSignIn()
                if current() { experience.reload() }
            }
            var asked = false
            let fetch = Task {
                await sync.fetchProfiles()
                asked = true
            }
            _ = await withTimeout(.milliseconds(Self.profilesAtSignInMs)) { await fetch.value }
            let left = min(max(latest - Uptime.ms, 0), Self.experienceAtSignInMs)
            if left > 0 { _ = await withTimeout(.milliseconds(left)) { await choice.value } }
            guard current() else { return }
            // Signing in leads to the account's profiles, in the theme of its first profile; a new account without one
            // shows Add profile there.
            let inTime = asked
            if inTime {
                profiles.rememberTheme(profiles.profiles.first?.theme ?? .original)
                connectedReady = true
            }
            screen = .whoIsWatching
            if inTime { return }
            await fetch.value
            guard current() else { return }
            // Someone may have opened a profile by now: the theme is then theirs.
            if profiles.activeId == nil { profiles.rememberTheme(profiles.profiles.first?.theme ?? .original) }
            connectedReady = true
        }
    }

    /// True while the account has not said which profiles it has and none is here (397): Who's watching is then no page of an
    /// account without profiles.
    var accountUnread: Bool { session.mode == .account && profiles.profiles.isEmpty && !sync.listRead }

    /// True while the sign-in pages were opened from Settings without an account: Back goes back there.
    @ObservationIgnored var signInFromApp = false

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

    /// Back while one page is still on its way to the next (397): the page left comes back, with focus where it was, exactly as
    /// with Back on the page that was coming. A change that nothing leads back from goes on.
    func backOnTheWay() {
        switch screen {
        case .profileEditor(let profileId, let fromSettings):
            if fromSettings {
                screen = .main
            } else {
                whoFocusId = profileId ?? WhoIsWatchingScreen.focusAdd
                screen = .whoIsWatching
            }
        case .whoIsWatching where whoFromSettings && profiles.active != nil:
            whoFromSettings = false
            screen = .main
        default: break
        }
    }

    /// Signed out after the menu was left once: from here the TV is used without an account.
    private func useWithoutAccount() {
        session.set(.guest)
        profiles.use(nil)
        ensureGuestProfile()
    }

    // MARK: The first-time pages of a profile

    /// True while the profile in use shows its numbers page first (385): with an account, in its first-time pages.
    var showsNumbers: Bool {
        FirstEntry.showsNumbers(account: session.mode == .account, firstTime: experience.askOnce)
            && profiles.activeId != nil && numbersPassedFor != profiles.activeId
    }

    /// Continue on the numbers page: Essential or Advanced comes next.
    func numbersDone() {
        numbersPassedFor = profiles.activeId
        signedUpNumbers = false
    }

    /**
     * Back on a profile's first-time pages goes one page back and never closes the app (395): from Essential or Advanced
     * to the numbers page, from the first page to Who's watching. A guest whose one profile was made on the way here, with
     * nothing changed or saved since, comes back to the start menu; that way out clears the guest's profiles, so any other
     * guest goes to Who's watching, where nothing is cleared.
     */
    func firstPagesBack() {
        let numbersBefore = !showsNumbers && profiles.activeId != nil
            && FirstEntry.showsNumbers(account: session.mode == .account, firstTime: experience.askOnce)
        if numbersBefore {
            numbersPassedFor = nil
        } else if guest && FirstEntry.untouchedGuest(profiles.profiles, madeNow: guestMadeNow, somethingSaved: somethingSaved) {
            signOut()
        } else {
            whoFromSettings = false
            screen = .whoIsWatching
        }
    }

    /// Asks the account for [id]'s numbers while its loading screen shows, when its numbers page comes (385).
    private func askEntryCounts(_ id: String) {
        entryTasks.forEach { $0.cancel() }
        entryTasks = []
        entryCounts = nil
        entryHours = nil
        entryGuestTitles = sync.guestTitlesFor(id)
        if !showsNumbers { return }
        entryTasks = [
            Task {
                let hours = await importer.accountHours(id)
                if !Task.isCancelled && profiles.activeId == id { entryHours = hours }
            },
            Task {
                let counts = FirstEntry.countsFor(await sync.overview(), id)
                if !Task.isCancelled && profiles.activeId == id { entryCounts = counts }
            },
        ]
    }

    // MARK: Signing out

    /**
     * Signs this TV out of the account. What the account kept on this TV goes from it: its profiles with their PINs,
     * add-ons, library, progress, settings and sign-ins kept per profile, and what was used here without an account.
     * Nothing on the account itself is removed.
     */
    func signOutHere() {
        if signingOut || session.mode != .account { return }
        signingOut = true
        leavingAccount = true
        signInRound += 1
        signInFocus = 0
        party.leave()
        stopHome()
        // What was changed in the last moments goes to the account first (395): it has the time the pages change in, and
        // a little more behind the start menu, never longer.
        let last = Task {
            _ = await withTimeout(Self.lastSendWait) {
                await withTaskGroup(of: Void.self) { group in
                    for send in self.lastSends { group.addTask { @MainActor in try? await send() } }
                }
            }
        }
        lastSend = last
        Task {
            _ = await withTimeout(Self.signOutWall) { await self.loadWallPictures() }
            screen = .signInMenu
            try? await Task.sleep(for: Self.signOutFade)
            // Someone going on from the start menu ends the wait.
            let goesOn = Task {
                if await until(nil, { self.screen != .signInMenu }) { last.cancel() }
            }
            await last.value
            goesOn.cancel()
            finishSignOut()
            // The start menu could make no code ahead while the account was still here: now it can (395).
            if screen == .signInMenu { prefetchTvLogin() }
        }
    }

    /// What still waits to go to the account, part by part.
    private var lastSends: [@MainActor () async throws -> Void] {
        [
            { await self.sync.sendLast() }, { try await self.sharedSync.sendLast() }, { try await self.ownSettings.sendLast() },
            { try await self.ownData.sendLast() }, { await self.ownChoices.sendLast() },
            { if self.keySync.unsent() { await self.syncKeys() } },
        ]
    }

    /**
     * At every start with an account: the server is asked in the background whether the account still exists. Only a
     * clear "gone" leaves it; no answer (no network, a timeout, a server error) keeps the account.
     */
    private func checkAccountAtStart() async {
        if await account.sessionAlive() == false { await leaveAccountUnexpected() }
    }

    /// The account is gone without the viewer choosing it: after loading and never during a video, left as by Sign out.
    private func leaveAccountUnexpected() async {
        await until { self.screen != .loading && self.playing == nil }
        if session.mode != .account || signingOut { return }
        signedOutNotice = true
        signOutHere()
    }

    /// What the account kept on this TV goes: its profiles, their PINs, data and sign-ins. Nothing on the account goes.
    private func leaveAccountHere() {
        loadedProfile = nil
        let ids = profiles.profiles.map(\.id) + profiles.guestIds()
        account.signOut()
        sync.forgetAccount()
        profiles.clearAll()
        profiles.use(nil)
        profiles.clearGuests()
        profiles.use(nil)
        session.set(.signedOut)
        session.forgetSeen()
        settings.plainText()
        keySync.newSession()
        sharedSync.newSession()
        mainTab = .home
        settingsSection = ""
        home = .loading
        ids.forEach(forgetProfileData)
        profiles.rememberTheme(.original)
        signOutLoading = false
        // The start choices go back to how Morivia starts (394): the language stays as it is.
        startupSplash = true
        AppPrefs.changeRememberLastProfile(false)
        AppPrefs.changeCloseFully(false)
        // The account's Continue Watching cards leave the Apple TV's own home screen too (394).
        HomeScreenRow.publish("", [])
    }

    /// As a guest goes back to where one can sign in. Nothing kept on the TV is removed.
    func signOut(toSignIn: Bool = false) {
        if signingOut { return }
        signingOut = true
        // Focus lands on the way the viewer came in: Sign In for an account, Continue without account for a guest.
        signInFocus = (toSignIn || session.mode == .account) ? 0 : 1
        Task {
            _ = await withTimeout(Self.signOutWall) { await self.loadWallPictures() }
            screen = .signInMenu
            // What is cleared goes once the start menu has fully faded in and settled, never during the fade.
            try? await Task.sleep(for: Self.signOutFade)
            finishSignOut()
        }
    }

    /// True from Sign out of an account until its things are gone from the TV: the app shows Original meanwhile.
    private(set) var signOutLoading = false

    /**
     * The start menu has just taken the screen, still under the page left. Leaving an account, its text is normal size in
     * Morivia's font from now: changed here, unseen, it never changes or moves once the menu shows. Under the same cover
     * the app turns Original.
     */
    func startMenuShown() {
        guard signingOut, leavingAccount else { return }
        settings.plainText()
        signOutLoading = true
        profiles.rememberTheme(.original)
    }

    /// Also called before anyone comes in again, should that happen while the page is still fading.
    private func finishSignOut() {
        guard signingOut else { return }
        signingOut = false
        lastSend?.cancel()
        lastSend = nil
        if leavingAccount {
            leavingAccount = false
            leaveAccountHere()
        } else {
            clearSignedIn()
        }
    }

    private func clearSignedIn() {
        loadedProfile = nil
        party.leave()
        mainTab = .home
        settingsSection = ""
        if session.mode == .account { account.signOut() }
        if guest {
            // A guest who signs out leaves nothing behind: what was saved on this TV goes with them.
            stopHome()
            home = .loading
            profiles.guestIds().forEach(forgetProfileData)
            profiles.clearGuests()
        }
        session.set(.signedOut)
        keySync.newSession()
        sharedSync.newSession()
        profiles.use(nil)
    }

    // MARK: Entering a profile

    func enterProfile(_ profile: Profile, navigate: Bool = true) {
        ownKeysOnArrival(profile.id)
        whoFromSettings = false
        let other = profiles.activeId != profile.id
        if other {
            party.leave()
            leavePages()
        }
        // Chosen on Who's watching, the same profile too lands on the top of Home through the loading screen (385),
        // exactly as another profile does.
        if other || navigate {
            // Another viewer starts on Home, not on the page the last one left open: no See All or Continue Watching page
            // over it, and no setting waiting to take focus back when Settings opens next (382).
            mainTab = .home
            settingsSection = ""
            seeAll = nil
            continueAll = false
            settingsIntoPane = false
            settingsReturnTo = nil
        }
        profiles.select(profile)
        // Its first-time pages (385) are known at once, and its numbers are asked for while the loading screen shows.
        experience.expect(profile.id)
        askEntryCounts(profile.id)
        // Started without a press (navigate false), the same profile's things already here are not read again. Chosen on
        // Who's watching they are, as for another profile, under the loading screen (385).
        let reload = other || navigate || loadedProfile != profile.id
        func load() {
            if reload {
                loadProfileData(profile.id)
            } else {
                Task { await afterEntry(); sync.pull() }
            }
            loadHome()
        }
        trail.clear()
        // The same profile again, its things already read, opens at once where it was left, like Back (382).
        if !navigate || ProfileSwitch.opensAtOnce(otherProfile: other, needsReading: reload) {
            load()
            if !navigate { return }
            // Its first pictures are read while Home is built unseen.
            Task { await loadHomePictures(.all) }
            screen = .main
            return
        }
        // Another profile: the loading screen stays until its Home is ready to use. It comes first, and the profile's
        // things are read once the screen left stands still: under its cover when leaving the sign-in pages (whose wall
        // glides), else while the loading screen is still built unseen.
        let fromSignIn = screen.signIn
        // "Loading screen" off (383): straight to Home, which fills in as its rows come.
        if !startupSplash {
            screen = .main
            Task {
                await stillScreen(fromSignIn)
                if profiles.activeId != profile.id { return }
                load()
                await loadHomePictures(.all)
            }
            return
        }
        if screen != .loading { LoadingEntry.fromProfile = true }
        // The loading screen's deadline counts from the press (388).
        LoadingDeadline.start()
        startLoading = false
        screen = .loading
        Task {
            await stillScreen(fromSignIn)
            if profiles.activeId != profile.id { return }
            load()
            await prepareProfile()
            // No fixed least time (380): only never out before the loading screen is fully in, the start menu's picture gone
            // from over it (397), so it cannot flicker in and out. Home ready sooner leaves as soon as it is.
            await until(Self.loadingInWaitMs) { RootFade.shared.shown == .loading && !RootFade.shared.fading && !RootFade.shared.coverUp }
            // Home is ready: the line keeps sweeping while Home is built, and runs on to its end as the loading screen
            // fades out (387), so it never stands still and grey.
            if screen == .loading && profiles.activeId == profile.id { screen = .main }
        }
    }

    /// Another viewer comes in: nothing the last one had open stays, no player, source list, menu or search.
    private func leavePages() {
        streams.close()
        playing = nil
        entryMenu = nil
        titleMenu = nil
        trailer = nil
    }

    /// Waits a frame, and when leaving the sign-in pages until their cover is on the screen (at most a moment).
    private func stillScreen(_ fromSignIn: Bool) async {
        try? await Task.sleep(for: .milliseconds(Self.frameMs))
        if fromSignIn {
            await until(Self.coverWaitMs) { RootFade.shared.coverUp }
            await takeNextLanguage()
        }
    }

    /**
     * Waits until the open profile is ready to use: what the account has for it is fetched, Home is built and the pictures
     * Home opens with are there. All of it until the loading screen's one deadline (388): Home then opens with what has
     * come and the rest fills in, so the app opens without a network too.
     */
    func prepareProfile() async {
        _ = await withTimeout(.milliseconds(LoadingDeadline.waitLeftMs)) {
            if self.session.mode == .account {
                // The account is asked at once. Home does not wait for it when this TV already has the account's add-on
                // list: Home is built from that, and rebuilt once only if the fetch changes the list. Only the first entry
                // on this TV waits a moment for the list, so Home does not first open empty.
                let wait = AddonWait.forEntry(signedIn: true, listHere: self.sync.addonListHere)
                let round = self.sync.addonRounds
                if (self.sync.pull() || self.sync.addonsPending) && wait > 0 {
                    await until(Int64(wait)) { self.sync.addonRounds > round }
                }
            }
            // Built anew when the add-ons changed meanwhile, never from the list as it was before they came.
            var ready = false
            if case .ready = self.home { ready = true }
            self.loadHome(force: self.homeRevision != self.addons.revision && !ready)
            await until {
                if case .loading = self.home { return false }
                return true
            }
            _ = await withTimeout(Self.picturesWait) { await self.loadHomePictures(.first) }
        }
        Task {
            await homeShown()
            // Once Home's own first motion is over too.
            try? await Task.sleep(for: Self.laterPictures)
            await loadHomePictures(.later)
        }
        // Discover's first page is read once the way into Home is over (380): Home does not show it, and the loading
        // screen no longer waits for it.
        Task {
            await homeShown()
            discover.ensure()
        }
    }

    /// Home is fully in, and the remote has rested a moment after that.
    private func homeShown() async {
        await until(Self.homeWaitMs) { RootFade.shared.shown == .main && !RootFade.shared.fading }
        await afterEntry()
    }

    private enum HomePictures { case first, later, all }

    /**
     * The pictures Home shows first: the featured title and the start of the first rows. Behind the loading screen only
     * what Home's first frame shows is waited for (380): the featured picture, its logo and the first row. The rows below
     * are read once Home is in, before they can be scrolled to.
     */
    private func loadHomePictures(_ which: HomePictures) async {
        guard case .ready(let hero, let rows, _) = home else { return }
        let near = rows.prefix(Self.homeRowsReady)
        let wanted = which == .first ? near.prefix(Self.homeRowsFirst) : (which == .later ? near.dropFirst(Self.homeRowsFirst) : near)
        var urls: [String] = which == .later ? [] : [hero.first?.background, hero.first?.logo].compactMap { $0 }
        for row in wanted { urls += row.items.prefix(Self.homeCardsReady).compactMap(\.poster) }
        await PictureCache.shared.ready(urls)
    }

    /**
     * Returns at once, unless the app is on its way straight into Main: then once Main has fully faded in, or after a while
     * at most. Then until the remote has rested a moment (at most a while): the services' news rebuilds rows, and arriving
     * while the first swipes run right after the app starts, it made them catch.
     */
    func afterEntry() async {
        // Lets the caller finish first: the screen it goes to is set after this is started.
        await Task.yield()
        await until(Self.entryWaitMs) { self.screen != .main || RootFade.shared.mainStill }
        await quiet(Self.entryQuietMs, atMost: Self.entryQuietMaxMs)
    }

    /// Waits until the remote has not been touched for [rest], at most [longest].
    func quiet(_ rest: Int64, atMost longest: Int64) async {
        let end = Uptime.ms + longest
        while !Task.isCancelled && Uptime.ms < end && Uptime.ms - ShowcaseClock.shared.pressedAt < rest {
            try? await Task.sleep(for: Self.quietStep)
        }
    }

    // MARK: Titles

    /// Opens a title's page; a person opens their own.
    func openTitle(_ item: MetaPreview) {
        if item.type == TmdbStore.person {
            if let id = Int(item.id.substringAfter(":")) { trail.openEntity(.person(id: id, name: item.name)) }
            return
        }
        trail.openTitle(item)
    }

    /// A title the viewer rests on (a card, the hero): its page, ratings and logo are read ahead, so the page opens with
    /// everything in place at once (see [DetailModel.readAhead]).
    func readTitleAhead(_ item: MetaPreview) {
        detail.readAhead(item) { [weak self] meta in
            guard let self else { return }
            if self.mdblist.showsRatings { _ = await self.mdblist.ratings(meta.id, movie: meta.type == "movie") }
            if let logo = meta.logo { PictureCache.shared.prefetch([logo]) }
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

    // MARK: Notices

    func showNotice(_ key: String) { showNotices([key]) }

    /// The message showing goes at once, softly (382): a warning is not carried onto the next page.
    func hideNotice() {
        noticeTask?.cancel()
        noticeTask = nil
        noticesWaiting = []
        notice = nil
        noticing = false
    }

    /**
     * Short messages shown one after the other (382). [after] lets a screen's motion end first, so a message never comes in
     * while the page under it is still fading.
     */
    func showNotices(_ keys: [String], after: Duration = .zero) {
        if keys.isEmpty { return }
        noticeTask?.cancel()
        // One that still shows fades out first, never the words changing in it (397).
        let before = notice != nil && notice != keys.first
        if before { notice = nil }
        let wait = max(after, before ? Self.noticeGap : .zero)
        if notice == nil && wait > Self.noticeGap { noticing = false }
        noticesWaiting = keys
        noticeTask = Task {
            if wait > .zero { try? await Task.sleep(for: wait) }
            await sayAll()
        }
    }

    /// Shows [keys] once the notices showing now have had their time, never cutting one off (391).
    func showNoticesAfter(_ keys: [String]) {
        if keys.isEmpty { return }
        noticesWaiting += keys
        if noticeTask == nil { noticeTask = Task { await sayAll() } }
    }

    private func sayAll() async {
        var first = true
        while !Task.isCancelled, !noticesWaiting.isEmpty {
            if !first {
                notice = nil
                try? await Task.sleep(for: Self.noticeGap)
                if Task.isCancelled || noticesWaiting.isEmpty { break }
            }
            first = false
            noticing = true
            notice = noticesWaiting.removeFirst()
            try? await Task.sleep(for: Self.noticeShown)
        }
        // Called off: what called it off says what shows next.
        if Task.isCancelled { return }
        notice = nil
        noticing = false
        noticeTask = nil
    }

    // MARK: Timings (Android's values)

    /// The first and the longest pause before the wall's list is asked for again when it could not be had.
    static let wallAgain: Duration = .seconds(10)
    static let wallAgainMost: Duration = .seconds(60)
    static let wallLater: Duration = .seconds(20)
    static let wallAtOnce = 3
    static let profilesWait: Duration = .seconds(6)
    /// Until the start menu has faded in. Clearing waits for that, so the page left never changes while it fades away.
    static let signOutFade: Duration = .milliseconds(1200)
    /// The longest a sign-out waits for the wall's pictures before the start menu fades in.
    static let signOutWall: Duration = .milliseconds(450)
    /// The longest Sign out waits for the last changes to reach the account.
    static let lastSendWait: Duration = .seconds(4)
    static let unexpectedSignOutSettle: Duration = .milliseconds(500)
    /// How long Who's watching waits for the account's Essential / Advanced choice beyond its profiles at sign-in.
    static let experienceAtSignInMs: Int64 = 2_000
    /// How long the page of a sign-in waits for the account's profiles before Who's watching opens without them.
    static let profilesAtSignInMs: Int64 = 6_000
    /// The longest the words wait for a page that goes without a cover.
    static let pageGoneWaitMs: Int64 = 1_500
    static let homeWaitMs: Int64 = 15_000
    static let entryWaitMs: Int64 = 4_000
    static let picturesWait: Duration = .seconds(6)
    static let laterPictures: Duration = .milliseconds(800)
    static let homeRowsReady = 4
    /// Of those, the rows Home's first frame shows, waited for behind the loading screen.
    static let homeRowsFirst = 1
    static let homeCardsReady = 9
    /// The longest Home waits for the loading screen to be fully in before it may take over.
    static let loadingInWaitMs: Int64 = 1_000
    /// The longest a profile waits for the cover of the sign-in pages before its things are read anyway.
    static let coverWaitMs: Int64 = 300
    static let frameMs = 17
    static let entryQuietMs: Int64 = 1_500
    static let entryQuietMaxMs: Int64 = 20_000
    static let quietStep: Duration = .milliseconds(250)
    static let noticeShown: Duration = .milliseconds(3500)
    static let noticeGap: Duration = .milliseconds(450)
}

/// Choices of this Apple TV's own, for no profile in particular.
enum AppPrefs {
    static let lastThemeKey = "last_theme"
    static let startupSplashKey = "startup_splash"
    /// Whether each opening of the app goes straight to Home as the profile used last, instead of Who's watching.
    static let rememberLastProfileKey = "remember_last_profile"
    static let closeFullyKey = "close_fully"
    static let betaUpdatesKey = "beta_updates"
    static let showBuildKey = "show_build"

    static var startupSplash: Bool { UserDefaults.standard.object(forKey: startupSplashKey) as? Bool ?? true }

    static var rememberLastProfile: Bool { UserDefaults.standard.bool(forKey: rememberLastProfileKey) }

    static func changeRememberLastProfile(_ on: Bool) { UserDefaults.standard.set(on, forKey: rememberLastProfileKey) }

    /// Whether Exit also stops the app in the background.
    static var closeFully: Bool { UserDefaults.standard.bool(forKey: closeFullyKey) }

    static func changeCloseFully(_ on: Bool) { UserDefaults.standard.set(on, forKey: closeFullyKey) }

    /// Whether the look for new versions also takes test versions.
    static var betaUpdates: Bool { UserDefaults.standard.bool(forKey: betaUpdatesKey) }

    static func changeBetaUpdates(_ on: Bool) { UserDefaults.standard.set(on, forKey: betaUpdatesKey) }

    /// Whether About shows the build number beside the version, on this Apple TV only.
    static var showBuild: Bool { UserDefaults.standard.bool(forKey: showBuildKey) }

    static func changeShowBuild(_ on: Bool) { UserDefaults.standard.set(on, forKey: showBuildKey) }
}

/// Runs [work] and gives up on it after [limit]; true when it finished in time. What [work] waits for may go on behind.
@MainActor
func withTimeout(_ limit: Duration, _ work: @escaping @MainActor () async -> Void) async -> Bool {
    let over = SyncSignal()
    let job = Task { @MainActor in
        await work()
        over.send()
    }
    let parts = limit.components
    let inTime = await over.wait(parts.seconds * 1000 + parts.attoseconds / 1_000_000_000_000_000)
    if !inTime { job.cancel() }
    return inTime
}

/// Tells when the TV has a network again (395); a network without a way out does not count.
final class NetworkWatch {
    private let monitor = NWPathMonitor()

    init(_ back: @escaping @MainActor () -> Void) {
        let seen = NetworkSeen()
        monitor.pathUpdateHandler = { path in
            let works = path.status == .satisfied
            Task { @MainActor in if seen.cameBack(works) { back() } }
        }
        monitor.start(queue: DispatchQueue(label: "morivia.network"))
    }

    deinit { monitor.cancel() }
}

/// Whether the network works, and when it began to.
@MainActor
private final class NetworkSeen {
    private var works = false
    nonisolated init() {}

    func cameBack(_ now: Bool) -> Bool {
        defer { works = now }
        return now && !works
    }
}
