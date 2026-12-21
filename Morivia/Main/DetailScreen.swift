import SwiftUI

/// The title page: backdrop, title and facts, the actions, then seasons and episodes, the people, the collection and
/// related titles. The port of `DetailScreen`. The players, the library and ratings join it in later build steps.
struct DetailScreen: View {
    @Environment(AppModel.self) private var app
    @Environment(\.moriviaSurfaces) private var surfaces
    @State private var season = -1
    @State private var reading = false
    @FocusState private var playFocused: Bool
    /// Resting on Play for a while plays the title's trailer by itself, once per visit to the page.
    @State private var trailerPlayed = false
    /// With "Play in background" on it plays in place of the backdrop instead, with the page still over it.
    @State private var backgroundTrailer = false
    @State private var topY: CGFloat = 0
    /// "More like this" from Trakt or Simkl; TMDB's list comes with the rest of TMDB's details.
    @State private var related: [MetaPreview] = []

    var body: some View {
        let model = app.detail
        if let meta = model.meta {
            let extras = model.extras
            let similarSource: String = app.similarSource
            let similar: [MetaPreview] = similarSource == ProfileSettings.similarTmdb ? (extras?.similar ?? []) : related
            let seasons = meta.seasons
            let shownSeason = seasons.contains(season) ? season : (seasons.first { $0 != 0 } ?? seasons.first)
            let hidden = app.settings.hiddenDetail
            ZStack(alignment: .topLeading) {
                surfaces.background.ignoresSafeArea()
                DetailBackdrop(image: meta.background ?? meta.poster, trailers: backgroundTrailer ? meta.trailers : [],
                               scrolled: topY < -dp(100)) { backgroundTrailer = false }
                ScrollView(.vertical) {
                    LazyVStack(alignment: .leading, spacing: dp(30)) {
                        DetailTop(meta: meta, playFocus: $playFocused, onRead: { reading = true })
                            .background(GeometryReader { geo in
                                Color.clear.preference(key: DetailTopKey.self, value: geo.frame(in: .named("detailPage")).minY)
                            })
                        if let shownSeason {
                            SeasonRow(seasons: seasons, selected: shownSeason, posters: extras?.seasonPosters ?? [:], fallback: meta.poster) {
                                season = $0
                            }
                            EpisodeRow(meta: meta, episodes: meta.videos.filter { $0.season == shownSeason })
                                .id("episodes/\(shownSeason)")
                        }
                        let credits = hidden.contains("cast") ? [] : (extras?.people ?? [])
                        if !credits.isEmpty {
                            DetailRow(heading: L("detail_cast")) {
                                ForEach(credits) { CreditCard(person: $0) }
                            }
                        } else if !hidden.contains("cast") {
                            let names = people(meta)
                            if !names.isEmpty {
                                DetailRow(heading: L("detail_cast")) {
                                    ForEach(names, id: \.name) { NameCard(person: $0) }
                                }
                            }
                        }
                        if let extras, extras.collection.count > 1, !hidden.contains("collection") {
                            DetailRow(heading: extras.collectionName ?? "") {
                                ForEach(extras.collection) { title in PosterCard(item: title) { app.openTitle(title) } }
                            }
                        }
                        if meta.trailers.count > 1 && !hidden.contains("trailers") {
                            DetailRow(heading: L("detail_trailers")) {
                                ForEach(Array(meta.trailers.prefix(12)), id: \.self) { id in
                                    TrailerCard(id: id) { app.playTrailers([id] + meta.trailers) }
                                }
                            }
                        }
                        if !similar.isEmpty, !hidden.contains("similar") {
                            DetailRow(heading: L("detail_similar")) {
                                ForEach(similar) { title in PosterCard(item: title) { app.openTitle(title) } }
                            }
                        }
                        if let extras, !extras.companies.isEmpty, !hidden.contains("companies") {
                            DetailRow(heading: L("detail_companies")) {
                                ForEach(extras.companies) { CompanyCard(company: $0) }
                            }
                        }
                    }
                    .padding(.bottom, dp(48))
                }
                .coordinateSpace(name: "detailPage")
                .scrollClipDisabled()
                .onPreferenceChange(DetailTopKey.self) { topY = $0 }
                if model.loading {
                    MoriviaSpinner(size: dp(26))
                        .frame(maxWidth: .infinity, alignment: .trailing)
                        .padding(dp(32))
                }
                if reading {
                    ReadMoreDialog(meta: meta) { reading = false }
                }
            }
            .onExitCommand(perform: reading ? nil : { app.trail.back() })
            .task(id: meta.id) {
                season = -1
                trailerPlayed = false
                backgroundTrailer = false
                playFocused = true
            }
            .task(id: "\(meta.id)|\(playFocused)|\(trailerPlayed)|\(covered)|\(app.settings.trailerAutoplay)") {
                guard !covered, playFocused, !trailerPlayed, app.settings.trailerAutoplay, !meta.trailers.isEmpty,
                      !YouTubeTrailers.trailersPaused else { return }
                try? await Task.sleep(for: .seconds(app.settings.trailerDelaySeconds))
                guard !Task.isCancelled, app.trailer == nil, app.playing == nil else { return }
                trailerPlayed = true
                if app.settings.trailerInBackground { backgroundTrailer = true } else { app.playTrailers(meta.trailers, auto: true) }
            }
            // A trailer opened full screen takes over from the one in the background.
            .onChange(of: app.trailer) { _, now in if now != nil { backgroundTrailer = false } }
            .task(id: "\(meta.id)|\(shownSeason ?? -1)|\(extras?.tmdbId ?? 0)") {
                if let shownSeason { app.detail.loadSeason(shownSeason) }
            }
            // Trakt's and Simkl's "More like this" are asked for here, remembered so going back finds the same row.
            .task(id: "\(meta.type)|\(meta.id)|\(similarSource)") {
                related = app.knownRelated(similarSource, meta.type, meta.id)
                guard meta.id.hasPrefix("tt"), similarSource != ProfileSettings.similarTmdb else { return }
                related = await app.related(similarSource, meta.type, meta.id)
            }
        }
    }

    /// Another page covers this one: the source list, the player or a trailer.
    private var covered: Bool { app.streams.request != nil || app.playing != nil || app.trailer != nil }

    /// One card per person, in the order they first appear; someone who both directed and wrote shows once.
    private func people(_ meta: MetaDetail) -> [NamedPerson] {
        var order: [String] = []
        var roles: [String: [String]] = [:]
        func add(_ name: String, _ role: String) {
            let key = name.trimmed
            guard !key.isEmpty else { return }
            if roles[key] == nil { order.append(key); roles[key] = [] }
            if !roles[key]!.contains(role) { roles[key]!.append(role) }
        }
        meta.directors.forEach { add($0, L("detail_director")) }
        meta.writers.forEach { add($0, L("detail_writer")) }
        meta.cast.forEach { add($0, L("detail_actor")) }
        return order.map { NamedPerson(name: $0, roles: roles[$0] ?? []) }
    }
}

struct NamedPerson {
    let name: String
    let roles: [String]
}

// MARK: - Top

private struct DetailTopKey: PreferenceKey {
    static let defaultValue: CGFloat = 0
    static func reduce(value: inout CGFloat, nextValue: () -> CGFloat) { value = nextValue() }
}

private struct DetailBackdrop: View {
    let image: String?
    var trailers: [String] = []
    /// Scrolled past the top: a trailer in the background pauses and fades out (or, with pausing off, dims).
    var scrolled = false
    var onTrailerEnd: () -> Void = {}
    @Environment(AppModel.self) private var app
    @Environment(\.moriviaSurfaces) private var surfaces
    @Environment(\.layoutDirection) private var direction

    var body: some View {
        let page = surfaces.background
        ZStack {
            CachedPicture(url: image)
                .id(image)
                .transition(.opacity.animation(.easeInOut(duration: 0.3)))
            if let first = trailers.first {
                let pauseOnScroll: Bool = app.settings.trailerPauseOnScroll
                BackgroundTrailer(id: first, others: Array(trailers.dropFirst()), muted: false,
                                  paused: scrolled && pauseOnScroll) { _ in onTrailerEnd() }
                    .id(first)
                    .opacity(scrolled && !pauseOnScroll ? 0.15 : 1)
                    .animation(.easeOut(duration: railMotion), value: scrolled)
            }
            LinearGradient(stops: [
                .init(color: page.opacity(1), location: 0),
                .init(color: page.opacity(0.75), location: 0.45),
                .init(color: page.opacity(0), location: 1),
            ], startPoint: direction == .rightToLeft ? .trailing : .leading, endPoint: direction == .rightToLeft ? .leading : .trailing)
            LinearGradient(stops: [
                .init(color: page.opacity(0), location: 0.4),
                .init(color: page, location: 1),
            ], startPoint: .top, endPoint: .bottom)
        }
        .frame(maxWidth: .infinity)
        .frame(height: dp(540))
        .clipped()
        .ignoresSafeArea()
    }
}

private struct DetailTop: View {
    let meta: MetaDetail
    var playFocus: FocusState<Bool>.Binding
    let onRead: () -> Void
    @Environment(AppModel.self) private var app
    @State private var logoFailed = false
    /// The scores MDBList gathers from the rating sites, when its ratings are on.
    @State private var found: [SiteRating] = []
    @State private var ratingsAsked = false
    @State private var saving = false
    // With Trakt, Simkl or MDBList connected the title may be saved there and not here; the button says so.
    @State private var savedThere = false
    @State private var rating = false

    private var siteRatings: [SiteRating] { app.mdblist.shown(found) }

    private var facts: [String] {
        var parts = [typeLabel(meta.type, plural: false)]
        if let year = meta.releaseInfo { parts.append(year) }
        if let runtime = meta.runtime { parts.append(runtime) }
        if let age = meta.ageRating { parts.append(age) }
        if !meta.genres.isEmpty { parts.append(meta.genres.prefix(3).joined(separator: ", ")) }
        // The row of site ratings below already says IMDb's; two numbers for it would disagree.
        let imdbShown: Bool = app.mdblist.showsRatings && siteRatings.contains { $0.site == "IMDb" }
        if let rating = meta.imdbRating, !imdbShown { parts.append("★ \(rating)") }
        return parts
    }

    /// The site ratings joined into one line, or a space while they are on their way so nothing moves when they come.
    private var ratingsLine: String? {
        guard app.mdblist.showsRatings else { return nil }
        let shown: [SiteRating] = siteRatings
        if shown.isEmpty && ratingsAsked { return nil }
        let line: String = shown.map { "\($0.site) \($0.text)" }.joined(separator: "    ")
        return line.isEmpty ? " " : line
    }

    private var libraryLabel: String {
        let here: Bool = app.history.inLibrary(meta.id)
        if here && app.trackSources.isEmpty { return L("library_remove") }
        if here || savedThere { return L("library_saved") }
        return L("library_add")
    }

    /**
     * Play goes on with what is in progress, else the first aired episode not yet watched. An episode that has not
     * aired yet has no sources, so with every aired one watched Play starts the series over.
     */
    private var target: Video? {
        guard meta.type != "movie" else { return nil }
        let history: HistoryStore = app.history
        let today: String = todayString()
        let regular: [Video] = meta.videos.filter { ($0.season ?? 1) > 0 && ($0.released.map { String($0.prefix(10)) <= today } ?? true) }
        let currentId: String? = history.currentFor(meta.id)?.videoId
        if let currentId, let going = meta.videos.first(where: { $0.id == currentId }) { return going }
        if let unseen = regular.first(where: { !history.isWatched($0.id) }) { return unseen }
        return regular.first ?? meta.videos.first
    }

    /// "Play", or "Resume S1, E3" when something is in progress.
    private var playLabel: String {
        let current: WatchEntry? = app.history.currentFor(meta.id)
        let resuming: Bool = current != nil && !(current?.isNextUp ?? true)
        let verb: String = L(resuming ? "detail_resume" : "detail_play")
        guard current != nil, let video = target, let season = video.season, let episode = video.episode else { return verb }
        return verb + "  " + L("continue_episode", season, episode)
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            if let logo = meta.logo, !logoFailed {
                LogoPicture(url: logo, name: meta.name, failed: $logoFailed)
                    .frame(width: dp(400), height: dp(120), alignment: .bottomLeading)
            } else {
                Text(meta.name)
                    .font(MoriviaText.jakarta(38))
                    .foregroundStyle(.white)
                    .lineLimit(2)
                    .frame(width: dp(600), alignment: .leading)
            }
            Spacer().frame(height: dp(16))
            Text(joinFacts(facts)).font(MoriviaText.body).foregroundStyle(Color.white.opacity(0.85))
            if let line = ratingsLine {
                Spacer().frame(height: dp(10))
                Text(line).font(MoriviaText.body).foregroundStyle(Color.white.opacity(0.85)).lineLimit(1)
            }
            if let description = meta.description {
                Spacer().frame(height: dp(10))
                Text(description)
                    .font(MoriviaText.body)
                    .lineSpacing(dp(3))
                    .foregroundStyle(MoriviaColors.textSecondary)
                    .lineLimit(3)
                    .frame(width: dp(560), alignment: .leading)
            }
            Spacer().frame(height: dp(22))
            // The actions start at the left, in line with the title and its details.
            HStack(spacing: dp(14)) {
                ActionBall(symbol: "play.fill", label: playLabel, primary: true) { app.play(meta, target) }
                    .focused(playFocus)
                if !meta.trailers.isEmpty && app.settings.trailerButton {
                    ActionBall(symbol: "film", label: L("detail_trailer")) { app.playTrailers(meta.trailers) }
                }
                let saved: Bool = app.history.inLibrary(meta.id) || savedThere
                ActionBall(symbol: saved ? "bookmark.fill" : "bookmark", label: libraryLabel) {
                    if app.trackSources.isEmpty { app.history.toggleLibrary(meta.preview) } else { saving = true }
                }
                if meta.videos.isEmpty || meta.type == "movie" {
                    let seen: Bool = app.history.isWatched(meta.id)
                    ActionBall(symbol: seen ? "checkmark.circle.fill" : "checkmark", label: L(seen ? "watched_unmark" : "watched_mark")) {
                        app.history.setWatched(meta, [nil], !seen)
                    }
                }
                // Rating goes to Trakt or Simkl, so the button is there only with one of them connected.
                if app.trakt.connected || app.simkl.connected {
                    let stars: Int? = app.history.rating(meta.id)
                    ActionBall(symbol: stars != nil ? "star.fill" : "star", label: stars.map { "★ \($0)" } ?? L("detail_rate")) {
                        rating = true
                    }
                }
                if meta.description != nil || meta.awards != nil {
                    ActionBall(symbol: "text.alignleft", label: L("detail_more"), action: onRead)
                }
            }
            .padding(.vertical, dp(4))
            .focusSection()
        }
        .padding(.leading, dp(64))
        .padding(.top, dp(40))
        .frame(maxWidth: .infinity, minHeight: dp(470), alignment: .bottomLeading)
        .task(id: "\(meta.id)|\(app.mdblist.showsRatings)") {
            ratingsAsked = false
            found = []
            if app.mdblist.showsRatings { found = await app.mdblist.ratings(meta.id, movie: meta.type == "movie") }
            ratingsAsked = true
        }
        .task(id: "\(meta.id)|\(saving)") { await checkSavedThere() }
        .fullScreenCover(isPresented: $saving) {
            SaveDialog(title: meta.preview) { saving = false }.presentationBackground(.clear)
        }
        .fullScreenCover(isPresented: $rating) {
            RateDialog(name: meta.name, current: app.history.rating(meta.id), onRate: { stars in
                rating = false
                app.rate(meta.preview, stars: stars)
            }, onDismiss: { rating = false })
            .presentationBackground(.clear)
        }
    }

    /// Whether the title is on a connected service's watchlist (Simkl's Plan to Watch).
    private func checkSavedThere() async {
        if saving { return }
        var there = false
        for service in app.trackSources where !there {
            let list: String = service === app.simkl ? "plantowatch" : trackWatchlistId
            let items: [MetaPreview] = (try? await service.items(list)) ?? []
            there = items.contains { $0.id == meta.id }
        }
        if !Task.isCancelled { savedThere = there }
    }
}

/// A trailer's YouTube picture; OK plays it, with the title's other trailers after it.
private struct TrailerCard: View {
    let id: String
    let onPlay: () -> Void
    @Environment(\.moriviaSurfaces) private var surfaces

    var body: some View {
        FocusButton(action: onPlay) { focused in
            let shape = RoundedRectangle(cornerRadius: dp(12))
            ZStack {
                shape.fill(surfaces.cardRest)
                // No YouTube picture while trailers are paused (see YouTubeTrailers.trailersPaused).
                if !YouTubeTrailers.trailersPaused {
                    CachedPicture(url: "https://i.ytimg.com/vi/\(id)/mqdefault.jpg")
                }
                ArtBadge(text: "▶")
            }
            .frame(width: dp(224), height: dp(126))
            .clipShape(shape)
            .overlay(shape.stroke(focused ? Color.white : Color.clear, lineWidth: dp(2)))
            .scaleEffect(focused ? 1.06 : 1)
            .animation(.easeOut(duration: focusDuration), value: focused)
        }
    }
}

/// A round action button; the one in focus widens to show its name.
struct ActionBall: View {
    let symbol: String
    let label: String
    var primary = false
    let action: () -> Void
    @Environment(\.moriviaTheme) private var theme

    var body: some View {
        FocusButton(action: action) { focused in
            let fill: Color = primary ? theme.accent : (focused ? .white : MoriviaColors.glassButton)
            let ink: Color = primary ? (theme.isLight ? MoriviaColors.inkDark : .white) : (focused ? MoriviaColors.inkDark : .white)
            HStack(spacing: dp(12)) {
                Image(systemName: symbol)
                    .font(.system(size: dp(20), weight: .semibold))
                    .frame(width: dp(26), height: dp(26))
                if focused {
                    Text(label)
                        .font(MoriviaText.body)
                        .lineLimit(1)
                        .minimumScaleFactor(0.8)
                        .transition(.opacity)
                }
            }
            .foregroundStyle(ink)
            .padding(.horizontal, focused ? dp(20) : (dp(58) - dp(26)) / 2)
            .frame(minWidth: dp(58), maxWidth: dp(240), minHeight: dp(58), maxHeight: dp(58))
            .background(Capsule().fill(fill))
            .animation(.easeOut(duration: railMotion), value: focused)
            .accessibilityLabel(label)
        }
    }
}

private struct LogoPicture: View {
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

// MARK: - Seasons and episodes

private struct SeasonRow: View {
    let seasons: [Int]
    let selected: Int
    let posters: [Int: String]
    let fallback: String?
    let onSelect: (Int) -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: dp(12)) {
            Text(L("detail_episodes")).font(MoriviaText.rowTitle).foregroundStyle(.white).padding(.leading, dp(64))
            ScrollView(.horizontal) {
                LazyHStack(alignment: .bottom, spacing: dp(10)) {
                    ForEach(seasons, id: \.self) { s in
                        let label = s == 0 ? L("detail_specials") : L("detail_season", s)
                        VStack(spacing: dp(8)) {
                            if !posters.isEmpty {
                                CachedPicture(url: posters[s] ?? fallback)
                                    .frame(width: dp(96), height: dp(144))
                                    .clipShape(RoundedRectangle(cornerRadius: dp(10)))
                            }
                            SelectChip(text: label, selected: s == selected) { onSelect(s) }
                                .frame(minWidth: posters.isEmpty ? nil : dp(112))
                        }
                    }
                }
                .padding(.horizontal, dp(64))
            }
            .scrollClipDisabled()
            .focusSection()
        }
    }
}

/// A chip in a row of choices; the chosen one has the theme colour, the one in focus is white.
struct SelectChip: View {
    let text: String
    let selected: Bool
    let onClick: () -> Void
    @Environment(\.moriviaTheme) private var theme

    var body: some View {
        FocusButton(action: onClick) { focused in
            let fill: Color = focused ? .white : (selected ? theme.accent : MoriviaColors.glassButton)
            let ink: Color = focused || (selected && theme.isLight) ? MoriviaColors.inkDark : .white
            Text(text)
                .font(MoriviaText.body)
                .foregroundStyle(ink)
                .lineLimit(1)
                .padding(.horizontal, dp(22))
                .frame(height: dp(44))
                .background(Capsule().fill(fill))
                .animation(.easeOut(duration: focusDuration), value: focused)
        }
    }
}

private struct EpisodeRow: View {
    let meta: MetaDetail
    let episodes: [Video]
    @Environment(AppModel.self) private var app

    var body: some View {
        ScrollView(.horizontal) {
            LazyHStack(alignment: .top, spacing: dp(18)) {
                ForEach(episodes) { video in
                    EpisodeCard(meta: meta, video: video) { app.play(meta, video) }
                }
            }
            .padding(.horizontal, dp(64))
            .padding(.vertical, dp(8))
        }
        .scrollClipDisabled()
        .focusSection()
    }
}

private struct EpisodeCard: View {
    let meta: MetaDetail
    let video: Video
    let onClick: () -> Void
    @Environment(AppModel.self) private var app
    @Environment(\.moriviaSurfaces) private var surfaces

    var body: some View {
        FocusButton(action: onClick) { focused in
            VStack(alignment: .leading, spacing: 0) {
                // An episode not shown yet often has no picture: the series picture stands in.
                CachedPicture(url: video.thumbnail ?? meta.background)
                    .frame(width: dp(232), height: dp(232) * 9 / 16)
                    .overlay(alignment: .topTrailing) {
                        if app.history.isWatched(video.id) { ArtBadge(text: L("watched_badge")).padding(dp(8)) }
                    }
                    .overlay(alignment: .bottom) {
                        if let entry = app.history.entry(video.id), !entry.isNextUp {
                            WatchBar(fraction: entry.fraction).padding(dp(8))
                        }
                    }
                    .background(surfaces.cardRest)
                    .clipShape(RoundedRectangle(cornerRadius: dp(12)))
                    .overlay(RoundedRectangle(cornerRadius: dp(12)).strokeBorder(focused ? Color.white : .clear, lineWidth: dp(2)))
                    .scaleEffect(focusZoom(focused, 1.06, reduce: app.settings.reduceMotion))
                Spacer().frame(height: dp(10))
                Text([video.episode.map { L("detail_episode", $0) }, video.title.trimmed.isEmpty ? nil : video.title]
                    .compactMap { $0 }.joined(separator: "  ·  "))
                    .font(MoriviaText.body)
                    .foregroundStyle(focused ? Color.white : MoriviaColors.textSecondary)
                    .lineLimit(1)
                let facts = [formatDay(video.released), video.rating.map { "★ " + String(format: "%.1f", $0) }].compactMap { $0 }
                if !facts.isEmpty {
                    Text(facts.joined(separator: "  ·  ")).font(MoriviaText.small).foregroundStyle(MoriviaColors.textTertiary).lineLimit(1)
                }
            }
            .frame(width: dp(232), alignment: .leading)
            .animation(.easeOut(duration: focusDuration), value: focused)
        }
    }
}

/// "2008-01-21" as the device's own medium date, such as "21 Jan 2008".
func formatDay(_ day: String?) -> String? {
    guard let day, day.count >= 10 else { return nil }
    let parser = DateFormatter()
    parser.locale = Locale(identifier: "en_US_POSIX")
    parser.dateFormat = "yyyy-MM-dd"
    guard let date = parser.date(from: String(day.prefix(10))) else { return nil }
    return DateFormatter.localizedString(from: date, dateStyle: .medium, timeStyle: .none)
}

// MARK: - Rows of people and titles

private struct DetailRow<Cards: View>: View {
    let heading: String
    @ViewBuilder let cards: () -> Cards

    var body: some View {
        VStack(alignment: .leading, spacing: dp(12)) {
            Text(heading).font(MoriviaText.rowTitle).foregroundStyle(.white).padding(.leading, dp(64))
            ScrollView(.horizontal) {
                LazyHStack(alignment: .top, spacing: dp(16)) { cards() }
                    .padding(.horizontal, dp(64))
                    .padding(.vertical, dp(8))
            }
            .scrollClipDisabled()
            .focusSection()
        }
    }
}

private struct CreditCard: View {
    let person: CreditPerson
    @Environment(AppModel.self) private var app

    private var role: String? {
        switch person.job {
        case nil: return person.character
        case "Director": return L("detail_director")
        case "Creator": return L("detail_creator")
        default: return L("detail_writer")
        }
    }

    var body: some View {
        FocusButton(action: { app.trail.openEntity(.person(id: person.id, name: person.name)) }) { focused in
            VStack(spacing: 0) {
                ZStack {
                    Circle().fill(MoriviaColors.glassButton)
                    Text(initials(person.name)).font(MoriviaText.title).foregroundStyle(.white)
                    if let photo = person.photo { CachedPicture(url: photo).clipShape(Circle()) }
                }
                .frame(width: dp(100), height: dp(100))
                .overlay(Circle().strokeBorder(focused ? Color.white : .clear, lineWidth: dp(2)))
                .scaleEffect(focusZoom(focused, 1.08, reduce: app.settings.reduceMotion))
                Spacer().frame(height: dp(10))
                // Under the name, who they are in the title: one line each, always kept, so every card is as tall.
                Text(person.name).font(MoriviaText.small).foregroundStyle(focused ? Color.white : MoriviaColors.textSecondary).lineLimit(1)
                Text(role?.trimmed.isEmpty == false ? role! : " ").font(MoriviaText.small).foregroundStyle(MoriviaColors.textTertiary).lineLimit(1)
            }
            .frame(width: dp(124))
            .animation(.easeOut(duration: focusDuration), value: focused)
        }
    }
}

/// A person known only by name (no TMDB key): the initials and what they did.
private struct NameCard: View {
    let person: NamedPerson
    @Environment(AppModel.self) private var app

    var body: some View {
        FocusButton(action: {}) { focused in
            VStack(spacing: 0) {
                Text(initials(person.name))
                    .font(MoriviaText.title)
                    .foregroundStyle(focused ? MoriviaColors.inkDark : .white)
                    .frame(width: dp(100), height: dp(100))
                    .background(Circle().fill(focused ? Color.white : MoriviaColors.glassButton))
                    .scaleEffect(focusZoom(focused, 1.08, reduce: app.settings.reduceMotion))
                Spacer().frame(height: dp(10))
                Text(person.name).font(MoriviaText.small).foregroundStyle(focused ? Color.white : MoriviaColors.textSecondary).lineLimit(1)
                Text(person.roles.joined(separator: ", ")).font(MoriviaText.small).foregroundStyle(MoriviaColors.textTertiary).lineLimit(1)
            }
            .frame(width: dp(124))
            .animation(.easeOut(duration: focusDuration), value: focused)
        }
    }
}

private struct CompanyCard: View {
    let company: TmdbCompany
    @Environment(AppModel.self) private var app

    var body: some View {
        FocusButton(action: { app.trail.openEntity(.company(id: company.id, name: company.name, network: company.network)) }) { focused in
            ZStack {
                RoundedRectangle(cornerRadius: dp(12)).fill(focused ? Color.white : Color.white.opacity(0.9))
                if let logo = company.logo {
                    CachedPicture(url: logo).scaledToFit().padding(dp(16))
                } else {
                    Text(company.name).font(MoriviaText.small).foregroundStyle(MoriviaColors.inkDark).multilineTextAlignment(.center).padding(dp(10))
                }
            }
            .frame(width: dp(160), height: dp(90))
            .scaleEffect(focused ? 1.06 : 1)
            .animation(.easeOut(duration: focusDuration), value: focused)
        }
    }
}

private func initials(_ name: String) -> String {
    name.split(separator: " ").prefix(2).compactMap { $0.first.map { String($0).uppercased() } }.joined()
}

// MARK: - Read more

private struct ReadMoreDialog: View {
    let meta: MetaDetail
    let onDismiss: () -> Void
    @FocusState private var close: Bool

    var body: some View {
        MoriviaDialog(width: dp(680), onDismiss: onDismiss) {
            Text(meta.name).font(MoriviaText.title).foregroundStyle(.white)
            ScrollView {
                VStack(alignment: .leading, spacing: dp(14)) {
                    if let description = meta.description {
                        Text(description).font(MoriviaText.body).lineSpacing(dp(4)).foregroundStyle(MoriviaColors.textSecondary)
                    }
                    if let awards = meta.awards { fact(L("detail_awards"), awards) }
                    if let country = meta.country { fact(L("detail_country"), country) }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            .frame(maxHeight: dp(300))
            CapsuleButton(L("addons_close"), action: onDismiss).focused($close)
        }
        .onAppear { close = true }
    }

    private func fact(_ label: String, _ value: String) -> some View {
        VStack(alignment: .leading, spacing: dp(2)) {
            Text(label).font(MoriviaText.small).foregroundStyle(MoriviaColors.textTertiary)
            Text(value).font(MoriviaText.body).foregroundStyle(.white)
        }
    }
}
