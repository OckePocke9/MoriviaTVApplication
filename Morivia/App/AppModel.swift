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
    /// A morivia:// link from the Top Shelf waiting until a profile is open.
    var pendingLink: URL?

    @ObservationIgnored private var signingOut = false
    // A sign-in code made while the start menu is up.
    @ObservationIgnored private var tvLoginAhead: TvLogin?
    @ObservationIgnored private var tvLoginAheadAt: Date = .distantPast
    @ObservationIgnored private var tvLoginAheadBusy = false
    @ObservationIgnored private var tvLoginAheadRound = 0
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
                Task { await self.plugins.fetchMissing() }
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
        }
        if let active = profiles.active { loadProfileData(active.id) }
        // The keys' services, and a key typed, changed or cleared on this TV going to the account a moment later.
        startKeySync()
        wallPosters = catalogs.savedWallPosters()
        updates.onFound = { [weak self] in self?.showNotice("update_ready_notice") }
        updates.checkDaily()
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

    // MARK: A sign-in code made ahead

    /// Makes a sign-in code in the background, unless a young one is already there or on its way.
    func prefetchTvLogin() {
        guard account.server.configured, !account.signedIn else { return }
        let young = Date().timeIntervalSince(tvLoginAheadAt) < Self.tvLoginAheadAge
        if young && (tvLoginAheadBusy || tvLoginAhead != nil) { return }
        tvLoginAheadAt = Date()
        tvLoginAhead = nil
        tvLoginAheadBusy = true
        tvLoginAheadRound += 1
        let round = tvLoginAheadRound
        let account = self.account
        Task {
            let made: TvLogin? = try? await account.startTvLogin()
            guard round == self.tvLoginAheadRound else { return }
            self.tvLoginAhead = made
            self.tvLoginAheadBusy = false
            // Its QR codes are drawn now too, so the page shows the code the moment it opens.
            if let made {
                await QrPictures.shared.prepare(made.webUrl)
                await QrPictures.shared.prepare(made.signUpUrl)
            }
        }
    }

    /**
     * The code made ahead, if it is ready and young enough: its five minutes start now (the server keeps a code for
     * ten). The next one is made at once for the time after. Nil when there is none yet; the page then asks itself.
     */
    func takeTvLogin() -> TvLogin? {
        let young = Date().timeIntervalSince(tvLoginAheadAt) < Self.tvLoginAheadAge
        let ready: TvLogin? = young ? tvLoginAhead : nil
        // A code still on its way is left to arrive; one that is done (made or not) is used up.
        if !tvLoginAheadBusy {
            tvLoginAhead = nil
        }
        prefetchTvLogin()
        guard let ready else { return nil }
        let expires = Date().addingTimeInterval(AccountStore.codeValid)
        return TvLogin(code: ready.code, secret: ready.secret, webUrl: ready.webUrl,
                       expiresAt: expires, pollSeconds: ready.pollSeconds)
    }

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
        // A new sign-in takes the account's keys first; a key missing on this TV never removes one there.
        keySync.newSession()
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
        keySync.newSession()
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
            trail.clear()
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
        Task { await self.plugins.refresh() }
        sync.showProfile()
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
    func loadHome() {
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

    // MARK: Timings (the Android values)

    static let wallWait: Duration = .milliseconds(8000)
    static let profilesWait: Duration = .milliseconds(6000)
    /// Until the start menu has crossed in and settled. Clearing waits for that, so the screen left never changes
    /// while it fades away over the start menu.
    static let signOutFade: Duration = .milliseconds(1200)
    /// A sign-in code made ahead is used only this young, so its five minutes on screen end well inside the
    /// server's ten.
    static let tvLoginAheadAge: TimeInterval = 4 * 60
    static let profileLoadingMinimum: Duration = .milliseconds(700)
    static let noticeShown: Duration = .milliseconds(3000)
    static let hourlyMs: Int64 = 3_600_000
    static let seriesCheckAtOnce = 4
    static let relatedKept = 60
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
