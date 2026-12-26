import SwiftUI

/// Home: a rotating hero of featured titles, then one row per add-on catalog. The port of `HomeScreen`.
struct HomeScreen: View {
    @Environment(AppModel.self) private var app

    var body: some View {
        if app.continueAll {
            ContinueAllScreen()
        } else {
            page
        }
    }

    private var page: some View {
        Group {
            switch app.home {
            case .loading:
                MoriviaSpinner().frame(maxWidth: .infinity, maxHeight: .infinity)
            case .failed:
                HomeMessage(text: L("home_load_failed"), button: L("retry")) { app.retryHome() }
            case .noAddons:
                HomeMessage(text: L("home_no_addons"), button: L("home_open_addons")) {
                    app.settingsSection = "CONTENT"
                    app.mainTab = .settings
                }
            case .ready(let hero, let rows, let revision):
                // New content (an add-on was added, removed or moved) starts again from the top.
                HeroPage(hero: app.settings.showHero ? hero : []) {
                    if app.settings.showContinue {
                        let entries: [WatchEntry] = app.history.continueWatching()
                        if !entries.isEmpty { ContinueRow(entries: entries) }
                    }
                    // A series already in Continue Watching is not shown twice.
                    let watchingIds: Set<String> = Set((app.settings.showContinue ? app.history.continueWatching() : []).map(\.title.id))
                    let fresh: [CalendarEpisode] = app.settings.showNewEpisodes
                        ? app.calendar.newEpisodes().filter { !watchingIds.contains($0.series.id) }
                        : []
                    if !fresh.isEmpty { NewEpisodesRow(episodes: fresh) }
                    if app.settings.liveTv && app.settings.showLiveRow && !app.live.sources.isEmpty {
                        LiveChannelsRow()
                    }
                    CollectionHomeRows(above: true)
                    ForEach(rows) { row in CatalogRow(row: row) }
                    CollectionHomeRows(above: false)
                }
                .id(revision)
                .task { if app.settings.showNewEpisodes { await app.calendar.refresh() } }
            }
        }
        // Installing, removing or moving an add-on rebuilds Home.
        .task(id: "\(app.addons.revision)|\(app.settings.catalogArrangement)|\(app.collections.signature)|\(app.tmdb.connected)") { app.loadHome() }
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
        .onAppear { focused = true }
    }
}

// MARK: - Hero

private let heroInterval: Duration = .seconds(9)
/// How long the hero rests in focus before its trailer plays behind it.
private let heroTrailerWait: Duration = .seconds(3)

/**
 * A page that starts with the rotating hero of featured titles, as Home does, and goes on with [content]. The Movies
 * and Series pages use it too, so the hero looks and behaves the same everywhere and follows the same settings.
 */
struct HeroPage<Content: View>: View {
    let hero: [MetaPreview]
    var noHeroTop: CGFloat = dp(36)
    var spacing: CGFloat = dp(26)
    @ViewBuilder let content: () -> Content
    @Environment(AppModel.self) private var app
    @Environment(\.moriviaSurfaces) private var surfaces
    @State private var index = 0
    @State private var heroTop: CGFloat = 0
    @FocusState private var heroFocused: Bool
    /// With background trailers on, the trailer of the title resting in focus; the hero stays on it until it ends.
    @State private var heroTrailer: String?

    /// A page covers this one: a title's page, the source list, the player or a trailer.
    private var covered: Bool { app.detail.item != nil || app.trail.entity != nil || app.seeAll != nil || app.collections.page != nil || app.streams.request != nil || app.playing != nil || app.trailer != nil }

    var body: some View {
        let current = hero.isEmpty ? nil : hero[index % hero.count]
        // The backdrop fades as the page scrolls down past the hero.
        let backdrop = max(0, min(1, 1 + heroTop / dp(550)))
        ZStack(alignment: .top) {
            if let current, backdrop > 0 {
                HeroBackdrop(item: current, next: hero.count > 1 ? hero[(index + 1) % hero.count] : nil,
                             trailer: backdrop >= 1 ? heroTrailer : nil) { ended in
                    heroTrailer = nil
                    if ended { advance() }
                }
                .opacity(backdrop)
            }
            ScrollView(.vertical) {
                LazyVStack(alignment: .leading, spacing: spacing) {
                    if let current {
                        HeroPanel(item: current, index: index % hero.count, count: hero.count,
                                  focus: $heroFocused, onNext: { advance() })
                            .background(GeometryReader { geo in
                                Color.clear.preference(key: HeroTopKey.self, value: geo.frame(in: .named("homePage")).minY)
                            })
                    }
                    content()
                }
                .padding(.top, hero.isEmpty ? noHeroTop : 0)
                // Room under the last row, so every row can come to the same height on screen.
                .padding(.bottom, dp(240))
            }
            .coordinateSpace(name: "homePage")
            .scrollClipDisabled()
            .onPreferenceChange(HeroTopKey.self) { heroTop = $0 }
        }
        .task(id: "\(current?.id ?? "")|\(heroFocused)|\(app.settings.heroTrailers)|\(covered)") {
            heroTrailer = nil
            guard let item = current, !covered, app.settings.heroTrailers, heroFocused, !YouTubeTrailers.trailersPaused else { return }
            try? await Task.sleep(for: heroTrailerWait)
            guard !Task.isCancelled else { return }
            let found: String? = await app.addons.meta(item.type, item.id)?.trailers.first
            if !Task.isCancelled { heroTrailer = found }
        }
        .task(id: "\(index)|\(hero.count)|\(heroTrailer ?? "")|\(covered)") {
            guard hero.count > 1, heroTrailer == nil, !covered else { return }
            try? await Task.sleep(for: heroInterval)
            guard !Task.isCancelled else { return }
            advance()
        }
        .onChange(of: hero.map(\.id)) { _, _ in index = 0 }
        .onAppear {
            if !hero.isEmpty { heroFocused = true }
            PictureCache.shared.prefetch(hero.prefix(3).compactMap(\.background))
        }
    }

    private func advance() {
        guard hero.count > 1 else { return }
        index = (index + 1) % hero.count
    }
}

private struct HeroTopKey: PreferenceKey {
    static let defaultValue: CGFloat = 0
    static func reduce(value: inout CGFloat, nextValue: () -> CGFloat) { value = nextValue() }
}

/// The featured title's picture, shaded into the page on the left and at the bottom.
private struct HeroBackdrop: View {
    let item: MetaPreview
    let next: MetaPreview?
    var trailer: String? = nil
    var onTrailerEnd: (Bool) -> Void = { _ in }
    @Environment(AppModel.self) private var app
    @Environment(\.moriviaSurfaces) private var surfaces
    @Environment(\.layoutDirection) private var direction

    var body: some View {
        let whole = app.settings.fullHero
        let page = surfaces.background
        ZStack {
            // The loading screen waits a moment for the first of these, so Home never shows without it; one that cannot be
            // had is not waited for.
            CachedPicture(url: item.background, onLoaded: { SharedStage.shared.homePicture = true },
                          onFailed: { SharedStage.shared.homePicture = true })
                .id(item.background)
                .transition(.opacity.animation(.easeInOut(duration: 0.6)))
            if let trailer {
                BackgroundTrailer(id: trailer, muted: app.settings.heroTrailersMuted, onEnd: onTrailerEnd)
                    .id(trailer)
            }
            // Dark under the words on the left, open over the picture on the right.
            LinearGradient(stops: [
                .init(color: page.opacity(0.92), location: 0),
                .init(color: page.opacity(0.55), location: 0.42),
                .init(color: page.opacity(0), location: 0.78),
            ], startPoint: direction == .rightToLeft ? .trailing : .leading, endPoint: direction == .rightToLeft ? .leading : .trailing)
            LinearGradient(stops: [
                .init(color: page.opacity(0), location: 0.45),
                .init(color: page.opacity(whole ? 0.85 : 1), location: 1),
            ], startPoint: .top, endPoint: .bottom)
        }
        .frame(maxWidth: .infinity)
        .frame(height: whole ? nil : dp(470))
        .frame(maxHeight: whole ? .infinity : nil)
        .clipped()
        .animation(.easeInOut(duration: 0.6), value: item.id)
        .ignoresSafeArea()
        // The next title's picture is read ahead, so moving on to it does not wait for it.
        .task(id: next?.background) { if let url = next?.background { _ = await PictureCache.shared.load(url) } }
    }
}

private struct HeroPanel: View {
    let item: MetaPreview
    let index: Int
    let count: Int
    var focus: FocusState<Bool>.Binding
    let onNext: () -> Void
    @Environment(AppModel.self) private var app

    private var goTo: String {
        switch item.type {
        case "movie": return L("home_go_to_movie")
        case "series": return L("home_go_to_series")
        default: return L("home_go_to_title")
        }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            // Both titles rest on the same bottom line while they cross.
            ZStack(alignment: .bottomLeading) {
                HeroText(item: item)
                    .id(item.id)
                    .transition(.asymmetric(insertion: .opacity.animation(.easeOut(duration: railMotion).delay(0.14)),
                                            removal: .opacity.animation(.easeIn(duration: 0.14))))
            }
            .frame(minHeight: dp(300), alignment: .bottomLeading)
            Spacer().frame(height: dp(22))
            HStack(spacing: dp(14)) {
                CapsuleButton(goTo, primary: true) { app.openTitle(item) }
                    .focused(focus)
                if count > 1 {
                    IconCapsule(glyph: MoriviaIcons.chevronRight, label: L("home_next"), action: onNext)
                    Spacer().frame(width: dp(10))
                    HeroDots(index: index, count: count)
                }
            }
            .focusSection()
        }
        .padding(.horizontal, dp(48))
        .padding(.top, dp(28))
        .padding(.bottom, dp(4))
        .frame(maxWidth: .infinity, minHeight: dp(392), alignment: .bottomLeading)
    }
}

private struct HeroText: View {
    let item: MetaPreview
    @Environment(AppModel.self) private var app
    @State private var logoFailed = false
    /// The rating sites for the big picture, when Settings → Integrations → MDBList puts them on Home.
    @State private var found: [SiteRating] = []

    private var wanted: Bool { app.mdblist.showsRatings && app.mdblist.ratingsOnHome }

    private var ratings: [SiteRating] { wanted ? app.mdblist.shown(found) : [] }

    private var facts: [String] {
        var parts = [typeLabel(item.type, plural: false)]
        if !item.genres.isEmpty { parts.append(item.genres.prefix(2).joined(separator: ", ")) }
        if let year = item.releaseInfo { parts.append(year) }
        // The sites' row below already says IMDb's; two numbers for it would disagree.
        let imdbShown: Bool = ratings.contains { $0.id == "imdb" }
        if let rating = item.imdbRating, !imdbShown { parts.append("★ \(rating)") }
        return parts
    }

    var body: some View {
        let shown: [SiteRating] = ratings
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
            Spacer().frame(height: dp(14))
            Text(joinFacts(facts)).font(MoriviaText.body).foregroundStyle(Color.white.opacity(0.82))
            if !shown.isEmpty {
                Spacer().frame(height: dp(6))
                Text(shown.map { "\($0.site) \($0.text)" }.joined(separator: "    "))
                    .font(MoriviaText.small)
                    .foregroundStyle(MoriviaColors.textSecondary)
                    .lineLimit(1)
            }
            if let description = item.description {
                Spacer().frame(height: dp(10))
                Text(description)
                    .font(MoriviaText.body)
                    .lineSpacing(dp(3))
                    .foregroundStyle(MoriviaColors.textSecondary)
                    .lineLimit(3)
                    .frame(width: dp(520), alignment: .leading)
            }
        }
        .task(id: "\(item.id)|\(wanted)") {
            found = []
            if wanted { found = await app.mdblist.ratings(item.id, movie: item.type == "movie") }
        }
    }
}

/// A title's logo, fitted into its box from the bottom left; the name shows instead when it cannot be read.
private struct HeroLogo: View {
    let url: String
    let name: String
    @Binding var failed: Bool
    @State private var image: UIImage?

    var body: some View {
        ZStack(alignment: .bottomLeading) {
            if let image { Image(uiImage: image).resizable().scaledToFit().accessibilityLabel(name) }
        }
        .task(id: url) {
            image = PictureCache.shared.cached(url)
            if image != nil { return }
            let loaded = await PictureCache.shared.load(url)
            if loaded == nil { failed = true } else { withAnimation(.easeOut(duration: 0.2)) { image = loaded } }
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
        .animation(.easeOut(duration: railMotion), value: index)
    }
}

// MARK: - Rows

/// One catalog row: its name, then up to [rowTitlesMax] titles and "Show all" at the end.
struct CatalogRow: View {
    let row: HomeRow
    var showType = true
    @Environment(AppModel.self) private var app

    var body: some View {
        let settings = app.settings
        VStack(alignment: .leading, spacing: dp(10)) {
            HStack(alignment: .lastTextBaseline, spacing: dp(10)) {
                Text(row.name).font(MoriviaText.rowTitle).foregroundStyle(.white)
                if settings.showAddonName {
                    Text(row.addon.name).font(MoriviaText.small).foregroundStyle(MoriviaColors.textTertiary)
                }
                if showType && settings.showCatalogType {
                    Text(typeLabel(row.catalog.type)).font(MoriviaText.small).foregroundStyle(MoriviaColors.textTertiary)
                }
            }
            .padding(.leading, dp(48))
            ScrollView(.horizontal) {
                LazyHStack(spacing: dp(16)) {
                    ForEach(row.items.prefix(rowTitlesMax)) { item in
                        PosterCard(item: item) { app.openTitle(item) }
                    }
                    SeeAllCard(height: settings.rowCardHeight) { app.seeAll = row }
                }
                .padding(.horizontal, dp(48))
                .padding(.vertical, dp(8))
            }
            .scrollClipDisabled()
            .focusSection()
        }
        // The first screenful of pictures is asked for at once, so the row fills in together.
        .onAppear { PictureCache.shared.prefetch(row.items.prefix(8).compactMap(\.poster)) }
    }
}
