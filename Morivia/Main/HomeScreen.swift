import SwiftUI

/// A value a page holds on to while it is on its way in, without being drawn again for it.
private final class Kept<Value> {
    var value: Value?
}

/// True while the app fades into its pages: what Home shows then stays as it was built, so nothing is rebuilt in the fade.
@MainActor
private var enteringMain: Bool { RootFade.shared.fading && RootFade.shared.coming == .main }

/// Home: a rotating hero of featured titles, then one row per add-on catalog.
struct HomeScreen: View {
    @Environment(AppModel.self) private var app
    /// Behind another page, the rows last taken in: new ones wait until that page stands still.
    @State private var quiet: HomeState?
    @State private var kept = Kept<HomeState>()

    /// How long the remote must have rested before a hidden Home is built again, and the longest that is waited for.
    private static let stillFor: Int64 = 250, stillMost: Int64 = 3_000

    private struct Build: Equatable {
        let revision: Int
        let arrangement: String
        let hidden: Bool
    }

    private struct Change: Equatable {
        let number: Int
        let hidden: Bool
    }

    /// While the app fades into its pages, Home stays as it was built before the fade; new rows wait until it has ended.
    private func now(_ hidden: Bool) -> HomeState {
        let live = app.home
        let shown = hidden ? quiet ?? live : live
        let state = enteringMain ? kept.value ?? shown : shown
        kept.value = state
        return state
    }

    var body: some View {
        let hidden = app.mainTab != .home
        HomeStages(state: now(hidden), atOnce: hidden) { state, spinner in
            switch state {
            case .loading:
                HomeWait(spinner: spinner)
            case .failed:
                // While the message fades away its button does nothing more.
                HomeMessage(text: L("home_load_failed"), button: L("retry")) { if app.home == .failed { app.retryHome() } }
            case .noAddons:
                HomeMessage(text: L("home_no_addons"), button: L("home_open_addons")) {
                    app.settingsSection = "CONTENT"
                    app.settingsIntoPane = true
                    app.mainTab = .settings
                }
            case .ready(let hero, let rows, let revision):
                // New content (an add-on was added, removed or moved) starts again from the top.
                HomeContent(hero: app.settings.showHero ? hero : [], rows: rows).id(revision)
            }
        }
        // Installing, removing or moving an add-on rebuilds Home. Hidden behind another page it waits until that page has
        // stood still, so Home's heavy frames never fall inside a fade there.
        .task(id: Build(revision: app.addons.revision, arrangement: app.homeArrangementNow, hidden: hidden)) {
            if hidden { await app.quiet(Self.stillFor, atMost: Self.stillMost) }
            if !Task.isCancelled { app.loadHome() }
        }
        .task(id: Change(number: app.homeChanges, hidden: hidden)) {
            if hidden && quiet != nil { await app.quiet(Self.stillFor, atMost: Self.stillMost) }
            if !Task.isCancelled { quiet = app.home }
        }
    }
}

private extension HomeState {
    /// Rows that fill in stay on the page; anything else is a new page.
    var stage: String {
        switch self {
        case .loading: "loading"
        case .failed: "failed"
        case .noAddons: "no_addons"
        case .ready(_, _, let revision): "ready/\(revision)"
        }
    }
}

/**
 * The wait, a message and the rows give way to each other softly: a cover of the page's colour comes in over the old one, the
 * next is built under it, and the cover fades away. Rows that are ready when the page opens have no cover at all, and with
 * [atOnce] (Home behind another page) nothing fades.
 */
private struct HomeStages<Page: View>: View {
    let state: HomeState
    let atOnce: Bool
    @ViewBuilder let content: (HomeState, Kept<Bool>) -> Page
    @Environment(\.moriviaSurfaces) private var surfaces
    @State private var shown: HomeState?
    @State private var cover = 0.0
    /// The newest rows of the stage shown, for while its cover comes in.
    @State private var newest = Kept<HomeState>()
    /// Whether the wait's spinner has come yet: before that the page is empty and there is nothing to fade out.
    @State private var spinner = Kept<Bool>()

    private struct Ask: Equatable {
        let stage: String
        let atOnce: Bool
    }

    private var same: Bool { atOnce || shown == nil || shown?.stage == state.stage }

    private func page() -> HomeState {
        if same { newest.value = state }
        return same ? state : newest.value ?? state
    }

    var body: some View {
        content(page(), spinner)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .overlay { surfaces.background.opacity(cover).ignoresSafeArea().allowsHitTesting(false) }
            .task(id: Ask(stage: state.stage, atOnce: atOnce)) { await turn() }
    }

    private func turn() async {
        let motion: Animation? = Soft.still() ? nil : Soft.steady(railMotion)
        if !same {
            if shown == .loading && spinner.value != true { cover = 1 } else { await moving(motion) { cover = 1 } }
            if Task.isCancelled { return }
            spinner.value = false
            shown = state
            // The next one's first frames are its heaviest: the cover moves once they come on time again.
            await Frames.settle()
            if Task.isCancelled { return }
        } else {
            shown = state
        }
        if cover > 0 { if atOnce { cover = 0 } else { await moving(motion) { cover = 0 } } }
    }
}

/// The wait for Home's rows: a short one shows nothing, a longer one a spinner that comes in softly.
private struct HomeWait: View {
    let spinner: Kept<Bool>
    @State private var spins = false

    private static let shortWait: Duration = .milliseconds(300)

    var body: some View {
        MoriviaSpinner()
            .opacity(spins ? 1 : 0)
            .animation(Soft.motion(), value: spins)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .task {
                try? await Task.sleep(for: Self.shortWait)
                if Task.isCancelled { return }
                spins = true
                spinner.value = true
            }
    }
}

private struct HomeMessage: View {
    let text: String
    let button: String
    let onClick: () -> Void
    @FocusState private var focused: Bool

    var body: some View {
        VStack(spacing: dp(18)) {
            Text(text).font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary).multilineTextAlignment(.center)
            CapsuleButton(button, action: onClick).focused($focused)
        }
        .padding(dp(48))
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .firstFocus({ focused }, { focused = true })
    }
}

/// Home with its rows.
private struct HomeContent: View {
    let hero: [MetaPreview]
    let rows: [HomeRow]
    @Environment(AppModel.self) private var app
    @State private var watching = Kept<[WatchEntry]>()
    /// How much of the page is built: the hero first, then one row more each frame.
    @State private var built: Int

    /// Arriving, Home is built in this many pieces, one a frame, and then whole.
    private static let pieces = 6
    /// The pieces Continue Watching and the live channels come with, and the one the add-ons' rows come after.
    private static let continuePiece = 1, livePiece = 3

    init(hero: [MetaPreview], rows: [HomeRow]) {
        self.hero = hero
        self.rows = rows
        // From the loading screen or Who's watching Home is built unseen, so no single frame builds the whole page before
        // the fade starts.
        let arriving = RootFade.shared.fading || RootFade.shared.shown != .main
        _built = State(initialValue: arriving ? 0 : .max)
    }

    /// While the app fades into Home, Continue Watching stays as it was when Home was built: what the account and the services
    /// bring meanwhile shows once the fade has ended.
    private func entries() -> [WatchEntry] {
        let live = app.settings.showContinue ? app.history.continueWatching() : []
        let shown = enteringMain ? watching.value ?? live : live
        watching.value = shown
        return shown
    }

    /// The first card of the first row, where focus starts without a hero.
    private var first: CardKey? {
        guard let row = rows.first else { return nil }
        return (row.items.first?.id ?? app.folderIds(row).first).map { CardKey(row: row.id, card: $0) }
    }

    var body: some View {
        HeroPage(hero: hero, tab: .home, start: first) { focus in
            let entries = entries()
            if !entries.isEmpty && built >= Self.continuePiece { ContinueRow(entries: entries, focus: focus) }
            // Favourite live channels, when the profile has live sources.
            if app.settings.liveTv && app.settings.showLiveRow && !app.live.sources.isEmpty && built >= Self.livePiece { LiveChannelsRow(focus: focus) }
            ForEach(built >= Self.pieces ? rows : Array(rows.prefix(max(0, built - Self.livePiece)))) { row in
                if app.folderIds(row).isEmpty { CatalogRow(row: row, focus: focus) } else { FolderRow(row: row, focus: focus) }
            }
        }
        .task {
            while built < Self.pieces {
                await Frames.next()
                if Task.isCancelled { return }
                built += 1
            }
            built = .max
        }
    }
}

// MARK: - Hero

/// The full facts of the featured titles, read once per title while the app runs.
@MainActor @Observable
final class HeroFacts {
    static let shared = HeroFacts()
    private var facts: [String: MetaDetail] = [:]

    private func key(_ item: MetaPreview) -> String { item.type + "/" + item.id }

    func of(_ item: MetaPreview) -> MetaDetail? { facts[key(item)] }

    func read(_ item: MetaPreview, from detail: DetailModel) async {
        let meta = await detail.full(item)
        if !Task.isCancelled { facts[key(item)] = meta }
    }
}

/// How strongly the hero's picture shows: it fades as the page goes down past the hero.
@MainActor @Observable
private final class BackdropLight {
    private(set) var strength = 1.0

    func page(at offset: CGFloat) {
        let now = 1 - min(max(offset / dp(550), 0), 1)
        if now != strength { strength = now }
    }
}

/**
 * A page that starts with the rotating hero of featured titles, as Home does, and goes on with [content]. The Movies and Series
 * pages use it too, so the hero looks and behaves the same everywhere and follows the same settings.
 */
struct HeroPage<Content: View>: View {
    let hero: [MetaPreview]
    /// The tab this page is: when another one is shown, the hero goes back to its first title.
    let tab: MainTab
    var noHeroTop: CGFloat = dp(36)
    var spacing: CGFloat = dp(26)
    /// The featured titles are still on their way: their place is kept empty instead of showing others first.
    var heroComing = false
    /// The card focus starts on without a hero.
    var start: CardKey? = nil
    @ViewBuilder let content: (FocusState<CardKey?>.Binding) -> Content
    @Environment(AppModel.self) private var app
    /// A page covers this one: a title's page, the source list, the player or a trailer.
    @Environment(\.pageCovered) private var covered
    @State private var index = 0
    @State private var places = PagePlaces()
    @State private var light = BackdropLight()
    /// With background trailers on, the trailer of the title resting in focus; the hero stays on it until it ends.
    @State private var trailer: String?
    @FocusState private var focus: CardKey?

    /// How long a featured title shows before the next one takes over.
    private static var turnEvery: Duration { .seconds(9) }
    /// How long the hero rests in focus before its trailer plays behind it.
    private static var trailerWait: Duration { .seconds(3) }
    /// How long the page rests before the next featured title's facts are read, so swipes come first.
    private static var nextFactsWait: Duration { .milliseconds(2_500) }
    /// A page left has faded out by then.
    private static var outOfSight: Duration { .milliseconds(600) }

    private var current: MetaPreview? { hero.isEmpty ? nil : hero[index % hero.count] }
    private var next: MetaPreview? { hero.count > 1 ? hero[(index + 1) % hero.count] : nil }
    private var heroFocused: Bool { focus?.row == PagePlaces.hero }
    private var goal: CardKey? { current != nil ? HeroPanel.goTo : (heroComing ? nil : start) }

    private struct Facts: Equatable {
        let titles: [String]
        let index: Int
        let front: Bool
    }

    private struct Rest: Equatable {
        let title: String?
        let focused, wanted, covered: Bool
    }

    private struct Turn: Equatable {
        let index, count: Int
        let trailer: String?
        let covered: Bool
    }

    var body: some View {
        let front = app.mainTab == tab
        ZStack(alignment: .top) {
            if let current { backdrop(current) }
            RowsPage(places: places, spacing: spacing, top: current == nil && !heroComing ? noHeroTop : 0) {
                if let current {
                    HeroPanel(item: current, index: index % hero.count, count: hero.count, focus: $focus, onNext: turn)
                } else if heroComing {
                    Color.clear.frame(height: HeroPanel.height)
                }
                content($focus)
            }
        }
        .cardPage(places, $focus)
        .onAppear { places.page.moved = { [light] in light.page(at: $0) } }
        .onChange(of: goal, initial: true) { _, now in places.home = now }
        // The first visit starts on the hero, or on the first card without one; it comes when what it is drawn from has.
        .task(id: goal) {
            guard goal != nil, places.last == nil, !covered else { return }
            await takeFocus({ focus != nil }, { focus = goal })
        }
        // A new set of featured titles starts again from its first.
        .onChange(of: hero.map(\.id)) { _, _ in index = 0 }
        .task(id: front) {
            // Back on the page its first title shows at once, instead of the one it was left on changing over as it appears.
            guard !front else { return }
            try? await Task.sleep(for: Self.outOfSight)
            if !Task.isCancelled { atOnce { index = 0 } }
        }
        // Only the page in front reads, and only the title shown and the next one.
        .task(id: Facts(titles: hero.map(\.id), index: index, front: front)) {
            guard front else { return }
            for (step, item) in [current, next].compactMap({ $0 }).enumerated() where HeroFacts.shared.of(item) == nil {
                if step > 0 { try? await Task.sleep(for: Self.nextFactsWait) }
                if Task.isCancelled { return }
                await HeroFacts.shared.read(item, from: app.detail)
            }
        }
        .task(id: Rest(title: current?.id, focused: heroFocused, wanted: app.settings.heroTrailers, covered: covered)) {
            trailer = nil
            guard let item = current, !covered, app.settings.heroTrailers, heroFocused, !YouTubeTrailers.trailersPaused else { return }
            try? await Task.sleep(for: Self.trailerWait)
            if Task.isCancelled { return }
            let found = await app.addons.meta(item.type, item.id)?.trailers.first
            if !Task.isCancelled { trailer = found }
        }
        .task(id: Turn(index: index, count: hero.count, trailer: trailer, covered: covered)) {
            guard hero.count > 1, trailer == nil, !covered else { return }
            try? await Task.sleep(for: Self.turnEvery)
            if !Task.isCancelled { turn() }
        }
        .onChange(of: heroFocused ? current : nil) { _, now in if let now { app.readTitleAhead(now) } }
    }

    private func turn() {
        guard hero.count > 1 else { return }
        index = (index + 1) % hero.count
    }

    private func backdrop(_ item: MetaPreview) -> some View {
        HeroBackdrop(item: item, next: next, light: light, trailer: trailer) { ended in
            trailer = nil
            if ended { turn() }
        }
    }
}

/// The featured title's picture, shaded into the page on the starting side and at the bottom.
private struct HeroBackdrop: View {
    let item: MetaPreview
    let next: MetaPreview?
    let light: BackdropLight
    let trailer: String?
    let onTrailerEnd: (Bool) -> Void
    @Environment(AppModel.self) private var app
    @Environment(\.moriviaSurfaces) private var surfaces

    private static let height = dp(470)

    var body: some View {
        let whole = app.settings.fullHero
        ZStack {
            ZStack {
                PictureCrossfade(item.background) { url in
                    // The loading screen waits a moment for the first of these, so Home never shows without it; one that cannot
                    // be had is not waited for.
                    CachedPicture(url: url, alignment: .top, onLoaded: { SharedStage.shared.homePicture = true },
                                  onFailed: { SharedStage.shared.homePicture = true })
                }
                if let trailer, light.strength >= 1 {
                    BackgroundTrailer(id: trailer, muted: app.settings.heroTrailersMuted, onEnd: onTrailerEnd).id(trailer)
                }
            }
            // The picture fades under its shade, which stays whole: fading the two together lets the picture's edges show.
            .opacity(light.strength)
            shade(whole)
        }
        .frame(maxWidth: .infinity)
        .frame(height: whole ? nil : Self.height)
        .frame(maxHeight: whole ? .infinity : nil)
        .clipped()
        .ignoresSafeArea()
        .accessibilityHidden(true)
        // The next title's picture is read ahead, so moving on to it does not wait for it.
        .task(id: next?.background) { if let url = next?.background { _ = await PictureCache.shared.load(url) } }
    }

    /// Dark under the words at the start, open over the picture at the end, and into the page at the bottom.
    private func shade(_ whole: Bool) -> some View {
        let page = surfaces.background
        return ZStack {
            startToEnd([
                .init(color: page, location: 0),
                .init(color: page.opacity(0.86), location: 0.28),
                .init(color: page.opacity(0.2), location: 0.62),
                .init(color: page.opacity(0), location: 1),
            ])
            LinearGradient(stops: [
                .init(color: page.opacity(0), location: 0.45),
                .init(color: page.opacity(whole ? 0.85 : 1), location: 1),
            ], startPoint: .top, endPoint: .bottom)
        }
    }
}

private struct HeroPanel: View {
    let item: MetaPreview
    let index: Int
    let count: Int
    let focus: FocusState<CardKey?>.Binding
    let onNext: () -> Void
    @Environment(AppModel.self) private var app
    @Environment(\.pageCovered) private var covered
    @Environment(\.pagePlaces) private var places
    /// A long name or description lets the hero grow instead of being cut off, but it never shrinks back: the rows under it
    /// stay where they are while the featured titles change.
    @State private var tallest = Self.height
    /// The type the button speaks of: its words change when the new title shows, not while the old one still fades out.
    @State private var spoken = ""

    static let height = dp(392)
    static let goTo = CardKey(row: PagePlaces.hero, card: "go")
    private static let sources = CardKey(row: PagePlaces.hero, card: "sources")
    private static let onward = CardKey(row: PagePlaces.hero, card: "next")
    /// How long the old title's words take to go; the new one's come after that.
    private static let wordsOut = 0.14

    private static func goToKey(_ type: String) -> String {
        switch type {
        case "movie": "home_go_to_movie"
        case "series": "home_go_to_series"
        default: "home_go_to_title"
        }
    }

    /// As wide as its longest words, so the buttons beside it never move when a film gives way to a series.
    private var goToWidth: CGFloat {
        let widest = ["movie", "series", ""].map { textWidth(L(Self.goToKey($0)), MoriviaFonts.uiFont(MoriviaFonts.inter, size: dp(16), weight: 600)) }.max() ?? 0
        return widest + dp(56)
    }

    var body: some View {
        VStack(alignment: .leading, spacing: dp(22)) {
            // Both titles rest on the same bottom line while they cross. Facts arriving for the title on show fill in where
            // they are; only another title fades.
            ZStack(alignment: .bottomLeading) {
                HeroText(item: item)
                    .id(item.id)
                    .transition(.asymmetric(insertion: .opacity.animation(Soft.eased(railMotion).delay(Self.wordsOut)),
                                            removal: .opacity.animation(Soft.eased(Self.wordsOut))))
            }
            .animation(Soft.eased(railMotion), value: item.id)
            // A page that opens over this one brings its own title where the hero's is: the hero's words step aside at once.
            .opacity(covered ? 0 : 1)
            .animation(covered ? Soft.eased(0.09) : Soft.eased(0.22).delay(0.12), value: covered)
            buttons
        }
        .padding(.horizontal, dp(48))
        .padding(.top, dp(28))
        .padding(.bottom, dp(4))
        .frame(maxWidth: .infinity, minHeight: tallest, alignment: .bottomLeading)
        .background(GeometryReader { room in
            Color.clear.onChange(of: room.size.height, initial: true) { _, now in if now > tallest { tallest = now } }
        })
        .task(id: item.type) {
            if !spoken.isEmpty { try? await Task.sleep(for: .seconds(Self.wordsOut)) }
            if !Task.isCancelled { spoken = item.type }
        }
    }

    private var buttons: some View {
        HStack(spacing: dp(14)) {
            CapsuleButton(L(Self.goToKey(spoken.isEmpty ? item.type : spoken)), primary: true, width: goToWidth) { app.openTitle(item) }
                .card(Self.goTo, focus)
            // The title's source list, for the episode its page's Play would start; Back from it lands here again.
            IconCapsule(glyph: MoriviaIcons.sources, label: L("player_sources"), action: openSources)
                .card(Self.sources, focus)
            if count > 1 {
                IconCapsule(glyph: MoriviaIcons.chevronRight, label: L("home_next"), action: onNext).card(Self.onward, focus)
                Spacer().frame(width: dp(10))
                HeroDots(index: index, count: count)
            }
        }
        .focusSection()
        .defaultFocus(focus, Self.goTo, priority: .userInitiated)
        .onAppear { places?.first(Self.goTo.card, of: PagePlaces.hero) }
        // While Sources has focus its list is looked for ahead, so pressing it shows what came in at once.
        .onChange(of: focus.wrappedValue == Self.sources) { _, on in
            if on, let meta = HeroFacts.shared.of(item) { app.streams.preload(meta, app.heroEpisode(meta)) }
        }
    }

    private func openSources() {
        let item = item
        Task {
            var meta = HeroFacts.shared.of(item)
            if meta == nil { meta = await app.detail.full(item) }
            if let meta { app.streams.open(meta, app.heroEpisode(meta)) }
        }
    }
}

extension AppModel {
    /// The episode a title page's Play starts: the one in progress, else the first aired one not watched, else the first.
    func heroEpisode(_ meta: MetaDetail) -> Video? {
        if meta.type == "movie" { return nil }
        let now = history.currentFor(meta.id)
        let aired = meta.airedEpisodes(Self.dayNow())
        return meta.videos.first { $0.id == now?.videoId } ?? aired.first { !history.isWatched($0.id) } ?? aired.first ?? meta.videos.first
    }
}

private struct HeroText: View {
    let item: MetaPreview
    @Environment(AppModel.self) private var app
    @State private var logoFailed = false
    /// The rating sites for the big picture, when Settings → Integrations → MDBList puts them on Home.
    @State private var found: [SiteRating] = []

    private var wanted: Bool { app.mdblist.showsRatings && app.mdblist.ratingsOnHome }

    private func words(_ more: MetaDetail?, _ ratings: [SiteRating]) -> [String] {
        var parts = [typeLabel(item.type, plural: false)]
        let genres = item.genres.isEmpty ? more?.genres ?? [] : item.genres
        if !genres.isEmpty { parts.append(genres.prefix(2).joined(separator: ", ")) }
        parts += [item.releaseInfo ?? more?.releaseInfo, more?.runtime, more?.ageRating, item.type == "series" ? more?.status : nil].compactMap(Self.said)
        // The sites' row below already says IMDb's; two numbers for it would disagree.
        if !ratings.contains(where: { $0.id == "imdb" }), let score = Self.said(item.imdbRating ?? more?.imdbRating) { parts.append("★ \(score)") }
        return parts
    }

    private static func said(_ text: String?) -> String? { text.flatMap { $0.trimmed.isEmpty ? nil : $0 } }

    var body: some View {
        let more = HeroFacts.shared.of(item)
        let ratings = wanted ? app.mdblist.shown(found) : []
        VStack(alignment: .leading, spacing: 0) {
            if let logo = item.logo, !logoFailed {
                HeroLogo(url: logo, name: item.name, failed: $logoFailed)
                    .frame(width: dp(360), height: dp(104), alignment: .bottomLeading)
            } else {
                Text(item.name)
                    .font(MoriviaText.jakarta(36))
                    .foregroundStyle(.white)
                    .lineLimit(2)
                    .frame(width: dp(560), alignment: .leading)
            }
            Text(joinFacts(words(more, ratings)))
                .font(MoriviaText.body)
                .foregroundStyle(Color.white.opacity(0.82))
                .padding(.top, dp(14))
            HeroRatings(ratings: ratings)
            if let description = Self.said(item.description) ?? Self.said(more?.description) {
                Text(description)
                    .font(MoriviaText.body)
                    .lineSpacing(dp(3))
                    .foregroundStyle(MoriviaColors.textSecondary)
                    .lineLimit(3)
                    .frame(width: dp(520), alignment: .leading)
                    .padding(.top, dp(10))
            }
        }
        .task(id: wanted) { found = wanted ? await app.mdblist.ratings(item.id, movie: item.type == "movie") : [] }
    }
}

/// What the rating sites say, in one line; nothing without any.
struct HeroRatings: View {
    let ratings: [SiteRating]

    var body: some View {
        if !ratings.isEmpty {
            Text(ratings.map { "\($0.site) \($0.text)" }.joined(separator: "    "))
                .font(MoriviaText.small)
                .foregroundStyle(MoriviaColors.textSecondary)
                .padding(.top, dp(6))
        }
    }
}

/// A title's logo, fitted into its box from the bottom at the start; the name shows instead when it cannot be read.
private struct HeroLogo: View {
    let url: String
    let name: String
    @Binding var failed: Bool
    @State private var image: UIImage?

    var body: some View {
        ZStack(alignment: .bottomLeading) {
            Color.clear
            if let image { Image(uiImage: image).resizable().scaledToFit().accessibilityLabel(name) }
        }
        .task(id: url) {
            image = PictureCache.shared.cached(url)
            if image != nil { return }
            let loaded = await PictureCache.shared.load(url)
            if Task.isCancelled { return }
            if loaded == nil { failed = true } else { withAnimation(Soft.eased(0.2)) { image = loaded } }
        }
    }
}

private struct HeroDots: View {
    let index: Int
    let count: Int

    var body: some View {
        HStack(spacing: dp(6)) {
            ForEach(0..<count, id: \.self) { i in
                Capsule()
                    .fill(i == index ? Color.white : Color.white.opacity(0.35))
                    .frame(width: i == index ? dp(18) : dp(6), height: dp(6))
            }
        }
        .animation(Soft.motion(), value: index)
        .accessibilityHidden(true)
    }
}

// MARK: - Rows

/// One catalog row: its name, then up to [rowTitlesMax] titles and "Show all" at the end, which opens the whole catalog.
struct CatalogRow: View {
    let row: HomeRow
    let focus: FocusState<CardKey?>.Binding
    var showType = true
    @Environment(AppModel.self) private var app

    /// So many cards' pictures are asked for as the row comes, so it fills in together and a step along never waits.
    private static let ahead = 14

    var body: some View {
        let settings = app.settings
        let titles = Array(row.items.prefix(rowTitlesMax))
        VStack(alignment: .leading, spacing: dp(10)) {
            HStack(alignment: .lastTextBaseline, spacing: dp(10)) {
                Text(row.name).font(MoriviaText.rowTitle).foregroundStyle(.white)
                if row.collectionId == nil {
                    Group {
                        if settings.showAddonName { Text(row.addon.name) }
                        if showType && settings.showCatalogType { Text(typeLabel(row.catalog.type)) }
                    }
                    .font(MoriviaText.small)
                    .foregroundStyle(MoriviaColors.textTertiary)
                }
            }
            .padding(.leading, dp(48))
            CardRow(id: row.id, first: titles.first?.id, focus: focus) {
                ForEach(titles) { item in
                    PosterCard(item: item).card(CardKey(row: row.id, card: item.id), focus)
                }
                SeeAllCard(height: settings.rowCardHeight) { app.seeAll = row }.card(CardKey(row: row.id, card: seeAllCard), focus)
            }
        }
        .onAppear { PictureCache.shared.prefetch(titles.prefix(Self.ahead).compactMap { settings.landscapeCards ? $0.background ?? $0.poster : settings.posterFor($0.id) ?? $0.poster }) }
    }
}
