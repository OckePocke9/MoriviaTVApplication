import SwiftUI

/// The rows of a title's page, by their names in [PagePlaces].
enum TitleRow {
    static let seasons = "seasons", ratings = "ratings", episodes = "episodes"
    static let people = "people", names = "names", collection = "collection", trailers = "trailers"
    static let similar = "similar", comments = "comments", companies = "companies"
    /// The buttons at the top, and the first of them.
    static let play = CardKey(row: PagePlaces.hero, card: "play")
    static let start = dp(64)
}

/// What a visit to a title's page is found again with on the way back to it.
@MainActor
enum TitleVisits {
    static var cards: [Int: CardKey] = [:]
    static var seasons: [Int: Int] = [:]
}

/// A title's page: backdrop, logo, facts, buttons, seasons and episodes, cast and crew. The port of `DetailScreen`.
struct DetailScreen: View {
    @Environment(AppModel.self) private var app
    @State private var visit: Int?

    var body: some View {
        // The visit it was opened for: on the way out the next one's number is there already.
        if let meta = app.detail.meta {
            TitlePage(meta: meta, visit: visit ?? app.trail.visit)
                .onAppear { if visit == nil { visit = app.trail.visit } }
        }
    }
}

private struct TitlePage: View {
    let meta: MetaDetail
    let visit: Int
    @Environment(AppModel.self) private var app
    @Environment(\.moriviaSurfaces) private var surfaces
    @Environment(\.pageCovered) private var covered
    @FocusState private var focus: CardKey?
    @State private var places: PagePlaces
    /// The season picked; nil until one is, see [StartSeason].
    @State private var season: Int?
    @State private var start = StartSeason()
    @State private var reading = false
    @State private var rated = false
    @State private var menu: Video?
    /// Resting on Play for a while plays the title's trailer by itself, once per visit to the page.
    @State private var trailerPlayed = false
    /// With "Play in background" on it plays in place of the backdrop instead, with the page still over it.
    @State private var backgroundTrailer = false
    /// Scrolled past the top: a trailer in the background pauses and fades out.
    @State private var scrolled = false
    /// "More like this" from Trakt or Simkl; TMDB's list comes with the rest of TMDB's details.
    @State private var related: [MetaPreview]
    @State private var comments: [TitleComment] = []

    /// How far the page scrolls before a trailer in the background counts as scrolled past.
    private static let scrolledPast = dp(100)
    /// How long the card the page is opened again on has to take focus, before Play gets it.
    private static let cardWait: Duration = .milliseconds(1100)

    init(meta: MetaDetail, visit: Int) {
        self.meta = meta
        self.visit = visit
        let places = PagePlaces(start: TitleVisits.cards[visit])
        places.home = TitleRow.play
        places.rowsStay = true
        _places = State(initialValue: places)
        _season = State(initialValue: TitleVisits.seasons[visit])
        _related = State(initialValue: [])
    }

    /// Known to the services that go by IMDb's ids.
    private var online: Bool { meta.id.hasPrefix("tt") }
    private var showsComments: Bool { app.sources.traktComments }

    var body: some View {
        let extras = app.detail.extras
        let seasons = meta.seasons
        let shown: Int? = season.flatMap { seasons.contains($0) ? $0 : nil }
            ?? start.season(meta, app.history).flatMap { seasons.contains($0) ? $0 : nil }
            ?? seasons.first { $0 != 0 } ?? seasons.first
        ZStack(alignment: .topLeading) {
            surfaces.background.ignoresSafeArea()
            DetailBackdrop(image: meta.background ?? meta.poster, trailers: backgroundTrailer ? meta.trailers : [], scrolled: scrolled) {
                backgroundTrailer = false
            }
            page(extras, seasons, shown)
            if app.detail.loading {
                MoriviaSpinner(size: dp(26))
                    .frame(maxWidth: .infinity, alignment: .trailing)
                    .padding(dp(32))
            }
        }
        .ignoresSafeArea()
        .cardPage(places, $focus, opens: true)
        .onAppear {
            places.page.moved = { offset in
                let past = offset > Self.scrolledPast
                if past != scrolled { scrolled = past }
            }
        }
        .onChange(of: focus) { _, now in if let now { TitleVisits.cards[visit] = now } }
        .onChange(of: season) { _, now in TitleVisits.seasons[visit] = now }
        .onExitCommand { ScreenLeave.shared.run { app.trail.back() } }
        .overDialog(when: reading) { ReadMoreDialog(meta: meta) { reading = false } }
        .overDialog(when: rated) { EpisodeRatingsDialog(meta: meta) { rated = false } }
        .overDialog(menu) { video in EpisodeMenu(meta: meta, video: video) { menu = nil } }
        // Back from another page the card it was left on takes focus again; gone, Play has it.
        .task(id: covered) {
            guard !covered, places.last != nil, focus == nil else { return }
            try? await Task.sleep(for: Self.cardWait)
            if !Task.isCancelled && focus == nil { focus = TitleRow.play }
        }
        // The episodes are known here: the series' check on its cards follows what is watched of them.
        .task(id: "\(meta.id)|\(meta.videos.count)") { app.history.noteSeries(meta) }
        .task(id: "\(meta.id)|\(shown ?? -1)|\(extras?.tmdbId ?? 0)") { if let shown { app.detail.loadSeason(shown) } }
        .task(id: "\(meta.id)|\(app.similarSource)") { await readRelated() }
        .task(id: "\(meta.id)|\(showsComments)") {
            let found: [TitleComment] = showsComments ? await TraktPublic.comments(meta.type, meta.id) ?? [] : []
            if !Task.isCancelled { comments = found }
        }
        .task(id: TrailerWait(id: meta.id, resting: focus == TitleRow.play, played: trailerPlayed, covered: covered,
                              wanted: app.settings.trailerAutoplay, trailers: meta.trailers)) { await playTrailerLater() }
        // A trailer opened full screen takes over from the one in the background.
        .onChange(of: app.trailer) { _, now in if now != nil { backgroundTrailer = false } }
    }

    // MARK: The rows

    private func page(_ extras: TitleExtras?, _ seasons: [Int], _ shown: Int?) -> some View {
        let hidden = app.settings.hiddenDetail
        let credits: [CreditPerson] = hidden.contains("cast") ? [] : extras?.people ?? []
        let names: [NamedPerson] = credits.isEmpty && !hidden.contains("cast") ? people : []
        let collection: [MetaPreview] = hidden.contains("collection") ? [] : extras?.collection ?? []
        let trailers: [String] = hidden.contains("trailers") ? [] : Array(meta.trailers.prefix(12))
        let similar: [MetaPreview] = hidden.contains("similar") ? [] : app.similarSource == ProfileSettings.similarTmdb ? extras?.similar ?? [] : related
        let talk: [TitleComment] = hidden.contains("comments") ? [] : comments
        let companies: [TmdbCompany] = hidden.contains("companies") ? [] : extras?.companies ?? []
        // What stands on the page: a row that comes after it has opened fades in, and those under it glide to their new place.
        let standing: [String] = [
            shown.map { "\($0)" }, (extras?.seasonPosters.isEmpty ?? true) ? nil : "posters", credits.isEmpty ? nil : TitleRow.people,
            names.isEmpty ? nil : TitleRow.names, collection.count > 1 ? TitleRow.collection : nil, trailers.count > 1 ? TitleRow.trailers : nil,
            similar.isEmpty ? nil : TitleRow.similar, talk.isEmpty ? nil : TitleRow.comments, companies.isEmpty ? nil : TitleRow.companies,
        ].compactMap { $0 }
        return ScrollView(.vertical, showsIndicators: false) {
            VStack(alignment: .leading, spacing: dp(30)) {
                DetailTop(meta: meta, focus: $focus, onRead: { reading = true }, onTrailer: {
                    backgroundTrailer = false
                    trailerPlayed = true
                    app.playTrailers(meta.trailers)
                })
                if let shown {
                    SeasonRow(seasons: seasons, selected: shown, posters: extras?.seasonPosters ?? [:], fallback: meta.poster, focus: $focus,
                              onRatings: online && TraktPublic.available ? { rated = true } : nil) { season = $0 }
                        .transition(.opacity)
                    EpisodeRow(meta: meta, episodes: meta.videos.filter { $0.season == shown }, focus: $focus) { menu = $0 }
                        .id("episodes/\(shown)")
                        .transition(.opacity)
                }
                if !credits.isEmpty {
                    HeadedRow(L("detail_cast"), TitleRow.people, first: credits.first?.cardName, focus: $focus) {
                        ForEach(credits, id: \.cardName) { person in CreditCard(person: person).card(CardKey(row: TitleRow.people, card: person.cardName), $focus) }
                    }
                    .transition(.opacity)
                }
                if !names.isEmpty {
                    HeadedRow(L("detail_cast"), TitleRow.names, first: names.first?.name, focus: $focus) {
                        ForEach(names, id: \.name) { person in NameCard(person: person).card(CardKey(row: TitleRow.names, card: person.name), $focus) }
                    }
                    .transition(.opacity)
                }
                if collection.count > 1 { titles(extras?.collectionName ?? "", TitleRow.collection, collection) }
                if trailers.count > 1 {
                    HeadedRow(L("detail_trailers"), TitleRow.trailers, first: trailers.first, spacing: dp(16), focus: $focus) {
                        ForEach(trailers, id: \.self) { id in
                            TrailerCard(id: id) { app.playTrailers([id] + trailers) }.card(CardKey(row: TitleRow.trailers, card: id), $focus)
                        }
                    }
                    .transition(.opacity)
                }
                if !similar.isEmpty { titles(L("detail_similar"), TitleRow.similar, similar) }
                if !talk.isEmpty { CommentsRow(comments: talk, focus: $focus).transition(.opacity) }
                if !companies.isEmpty {
                    HeadedRow(L("detail_companies"), TitleRow.companies, first: companies.first?.cardName, spacing: dp(16), focus: $focus) {
                        ForEach(companies, id: \.cardName) { company in
                            CompanyCard(company: company).card(CardKey(row: TitleRow.companies, card: company.cardName), $focus)
                        }
                    }
                    .transition(.opacity)
                }
            }
            .padding(.bottom, dp(48))
            .coordinateSpace(name: CardSpace.page)
            .moved(by: places.page)
            .animation(Soft.motion(), value: standing)
        }
        .scrollDisabled(true)
        .scrollClipDisabled()
    }

    private func titles(_ heading: String, _ row: String, _ list: [MetaPreview]) -> some View {
        HeadedRow(heading, row, first: list.first?.id, focus: $focus) {
            ForEach(list) { title in PosterCard(item: title).card(CardKey(row: row, card: title.id), $focus) }
        }
        .transition(.opacity)
    }

    /// One card per person, in the order they first appear; someone who both directed and wrote shows once.
    private var people: [NamedPerson] {
        var order: [String] = []
        var roles: [String: [String]] = [:]
        func add(_ name: String, _ role: String) {
            let key = name.trimmed
            guard !key.isEmpty else { return }
            if roles[key] == nil { order.append(key) }
            if !(roles[key] ?? []).contains(role) { roles[key, default: []].append(role) }
        }
        meta.directors.forEach { add($0, L("detail_director")) }
        meta.writers.forEach { add($0, L("detail_writer")) }
        meta.cast.forEach { add($0, L("detail_actor")) }
        return order.map { NamedPerson(name: $0, roles: roles[$0] ?? []) }
    }

    // MARK: What the page asks for

    /// Trakt's and Simkl's "More like this", remembered so going back finds the same row.
    private func readRelated() async {
        let source: String = app.similarSource
        related = app.knownRelated(source, meta.type, meta.id)
        guard online, source != ProfileSettings.similarTmdb else { return }
        let found = await app.related(source, meta.type, meta.id)
        if !Task.isCancelled { related = found }
    }

    /// What the wait for a trailer that starts by itself depends on.
    private struct TrailerWait: Equatable {
        let id: String
        let resting: Bool
        let played: Bool
        let covered: Bool
        let wanted: Bool
        let trailers: [String]
    }

    /// Plays the title's trailer once Play has rested long enough; every press starts the wait again.
    private func playTrailerLater() async {
        guard !covered, focus == TitleRow.play, !trailerPlayed, app.settings.trailerAutoplay, !meta.trailers.isEmpty,
              !YouTubeTrailers.trailersPaused else { return }
        let came: Int64 = Uptime.ms, rest = Int64(app.settings.trailerDelaySeconds) * 1000
        while true {
            let left: Int64 = max(came, ShowcaseClock.shared.pressedAt) + rest - Uptime.ms
            if left <= 0 { break }
            try? await Task.sleep(for: .milliseconds(left))
            if Task.isCancelled { return }
        }
        guard app.trailer == nil, app.playing == nil else { return }
        trailerPlayed = true
        if app.settings.trailerInBackground { backgroundTrailer = true } else { app.playTrailers(meta.trailers, auto: true) }
    }
}

/**
 * The season shown until one is picked: that of the episode Play would start, the one in progress or else the first not watched.
 * Found once for a title and its episodes, so the page does not turn to the next season as the last episode of one is watched.
 */
@MainActor
private final class StartSeason {
    private var known: (title: String, episodes: Int, season: Int?)?

    func season(_ meta: MetaDetail, _ history: HistoryStore) -> Int? {
        if let known, known.title == meta.id, known.episodes == meta.videos.count { return known.season }
        let current: String? = history.currentFor(meta.id)?.videoId
        let video: Video? = meta.videos.first { $0.id == current } ?? meta.videos.first { ($0.season ?? 1) > 0 && !history.isWatched($0.id) }
        known = (meta.id, meta.videos.count, video?.season)
        return video?.season
    }
}

struct NamedPerson {
    let name: String
    let roles: [String]
}

// MARK: - Backdrop

private struct DetailBackdrop: View {
    let image: String?
    let trailers: [String]
    /// Scrolled past the top: a trailer in the background pauses and fades out (or, with pausing off, dims).
    let scrolled: Bool
    let onTrailerEnd: () -> Void
    @Environment(AppModel.self) private var app
    @Environment(\.moriviaSurfaces) private var surfaces

    var body: some View {
        let page = surfaces.background
        ZStack {
            PictureCrossfade(image, seconds: 0.3) { CachedPicture(url: $0) }
            if let first = trailers.first {
                let pauses: Bool = app.settings.trailerPauseOnScroll
                BackgroundTrailer(id: first, others: Array(trailers.dropFirst()), muted: false, paused: scrolled && pauses) { _ in onTrailerEnd() }
                    .id(first)
                    .opacity(scrolled && !pauses ? 0.15 : 1)
                    .animation(Soft.motion(), value: scrolled)
            }
            startToEnd([.init(color: page, location: 0), .init(color: page.opacity(0.75), location: 0.45), .init(color: page.opacity(0), location: 1)])
            LinearGradient(stops: [.init(color: page.opacity(0), location: 0.4), .init(color: page, location: 1)], startPoint: .top, endPoint: .bottom)
        }
        .frame(maxWidth: .infinity)
        .frame(height: dp(540))
        .clipped()
        .allowsHitTesting(false)
    }
}

// MARK: - Top

private struct DetailTop: View {
    let meta: MetaDetail
    let focus: FocusState<CardKey?>.Binding
    let onRead: () -> Void
    let onTrailer: () -> Void
    @Environment(AppModel.self) private var app
    @State private var logo = Logo.coming
    /// The scores MDBList gathers from the rating sites, when its ratings are on.
    @State private var found: [SiteRating] = []
    @State private var ratingsAsked = false
    @State private var saving = false
    /// With Trakt, Simkl or MDBList connected the title may be saved there and not here; the button says so.
    @State private var savedThere = false
    @State private var rating = false
    /**
     * The page opens with the card's own few facts, and the title's full details (and ratings) come a moment later. The title,
     * its facts, description and buttons wait for them, at most [longestWait], and then fade in once, so no line is swapped for
     * another or pushed aside after it is seen.
     */
    @State private var settled = false

    private enum Logo { case coming, shown, failed }

    private static let longestWait: Duration = .milliseconds(1500)
    private static let fade = 0.22
    /// The space between the facts, the ratings and the description.
    private static let gap = dp(10)
    private static let logoHeight = dp(120), descriptionHeight = dp(62), least = dp(470)

    private var ready: Bool { !app.detail.loading && (!app.mdblist.showsRatings || ratingsAsked) && (logo != .coming || meta.logo == nil) }

    var body: some View {
        let light: Double = settled ? 1 : 0
        VStack(alignment: .leading, spacing: 0) {
            VStack(alignment: .leading, spacing: 0) {
                // Everything keeps its place from the first frame: the title takes the logo's room whether the logo shows or its
                // name stands in, the facts stay on one line and the description keeps its three lines while it is on its way.
                title.frame(height: Self.logoHeight, alignment: .bottomLeading)
                Text(joinFacts(facts))
                    .font(MoriviaText.body).foregroundStyle(Color.white.opacity(0.85)).lineLimit(1)
                    .padding(.top, dp(16))
                if let line = ratingsLine {
                    Text(line).font(MoriviaText.small).foregroundStyle(MoriviaColors.textSecondary).lineLimit(1).padding(.top, Self.gap)
                }
                Text(ownDirection(meta.description ?? ""))
                    .font(MoriviaText.body)
                    .lineSpacing(dp(3))
                    .foregroundStyle(MoriviaColors.textSecondary)
                    .lineLimit(3)
                    .frame(width: dp(560), height: Self.descriptionHeight, alignment: .topLeading)
                    .padding(.top, Self.gap)
            }
            .fadedWhole(light)
            // The buttons take focus from the first moment; only their look comes in with the rest.
            actions(light).padding(.top, dp(22))
        }
        .padding(.leading, TitleRow.start)
        .padding(.top, dp(40))
        .frame(maxWidth: .infinity, minHeight: Self.least, alignment: .bottomLeading)
        .animation(Soft.still() ? nil : .easeInOut(duration: Self.fade), value: settled)
        .onChange(of: ready, initial: true) { _, now in if now { settled = true } }
        .onChange(of: meta.logo) { _, _ in logo = .coming }
        .task(id: meta.id) {
            try? await Task.sleep(for: Self.longestWait)
            if !Task.isCancelled { settled = true }
        }
        .task(id: "\(meta.id)|\(app.mdblist.showsRatings)") {
            let ratings: [SiteRating] = app.mdblist.showsRatings ? await app.mdblist.ratings(meta.id, movie: meta.type == "movie") : []
            if Task.isCancelled { return }
            found = ratings
            ratingsAsked = true
        }
        .task(id: "\(meta.id)|\(saving)") { await checkSavedThere() }
        // The sources are asked for while the viewer reads the page, so Play lists them at once.
        .task(id: "\(meta.id)|\(target?.id ?? "")") { app.streams.preload(meta, target) }
        .overDialog(when: saving) { SaveDialog(title: meta.preview) { saving = false } }
        .overDialog(when: rating) {
            RateDialog(name: meta.name, current: app.history.rating(meta.id), onRate: { stars in
                rating = false
                app.rate(meta.preview, stars: stars)
            }, onDismiss: { rating = false })
        }
    }

    @ViewBuilder
    private var title: some View {
        if let url = meta.logo, logo != .failed {
            LogoPicture(url: url, name: meta.name) { logo = $0 ? .shown : .failed }
                .frame(width: dp(400), height: Self.logoHeight, alignment: .bottomLeading)
        } else {
            Text(meta.name)
                .font(MoriviaText.jakarta(38))
                .foregroundStyle(.white)
                .lineLimit(2)
                .frame(width: dp(600), alignment: .leading)
        }
    }

    // MARK: Facts

    private var siteRatings: [SiteRating] { app.mdblist.shown(found) }

    private var facts: [String] {
        var parts = [typeLabel(meta.type, plural: false)]
        parts += [meta.releaseInfo, meta.runtime, meta.ageRating].compactMap { $0 }
        if !meta.genres.isEmpty { parts.append(meta.genres.prefix(3).joined(separator: ", ")) }
        if let status = statusLabel(meta.status) { parts.append(status) }
        // The row of site ratings below already says IMDb's; two numbers for it would disagree.
        let there: Bool = app.mdblist.showsRatings && siteRatings.contains { $0.site == "IMDb" }
        if let rating = meta.imdbRating, !there { parts.append("★ \(rating)") }
        // A series' progress ends the line of facts instead of having a line of its own.
        if let progress = seriesProgress(meta, app.history) { parts.append(progress) }
        return parts
    }

    /// The site ratings joined into one line, or a space while they are on their way so nothing moves when they come.
    private var ratingsLine: String? {
        guard app.mdblist.showsRatings else { return nil }
        let shown: [SiteRating] = siteRatings
        if shown.isEmpty { return ratingsAsked ? nil : " " }
        return shown.map { "\($0.site) \($0.text)" }.joined(separator: "    ")
    }

    // MARK: Buttons

    /// The actions start at the left, in line with the title and its details. Each is as wide as its own name in focus.
    private func actions(_ light: Double) -> some View {
        HStack(spacing: dp(14)) {
            ActionBall(MenuIcons.playArrow, playLabel, primary: true, light: light) { app.play(meta, target) }.card(TitleRow.play, focus)
            if !meta.trailers.isEmpty && app.settings.trailerButton {
                ActionBall(MenuIcons.trailer, L("detail_trailer"), light: light, action: onTrailer).card(button("trailer"), focus)
            }
            let saved: Bool = app.history.inLibrary(meta.id) || savedThere
            ActionBall(saved ? MenuIcons.bookmark : MenuIcons.bookmarkBorder, libraryLabel, light: light) {
                if app.trackSources.isEmpty { app.history.toggleLibrary(meta.preview) } else { saving = true }
            }
            .card(button("library"), focus)
            if meta.videos.isEmpty || meta.type == "movie" {
                let seen: Bool = app.history.isWatched(meta.id)
                ActionBall(seen ? MenuIcons.doneCircle : MenuIcons.done, L(seen ? "watched_unmark" : "watched_mark"), light: light) {
                    app.history.setWatched(meta, [nil], !seen)
                }
                .card(button("watched"), focus)
            }
            // Rating goes to Trakt or Simkl, so the button is there only with one of them connected.
            if app.trakt.connected || app.simkl.connected {
                let stars: Int? = app.history.rating(meta.id)
                ActionBall(stars != nil ? MenuIcons.star : MenuIcons.starBorder, stars.map { "★ \($0)" } ?? L("detail_rate"), light: light) {
                    rating = true
                }
                .card(button("rate"), focus)
            }
            if meta.description != nil || meta.awards != nil {
                ActionBall(MenuIcons.notes, L("detail_more"), light: light, action: onRead).card(button("more"), focus)
            }
        }
        .padding(.vertical, dp(4))
        .frame(maxWidth: .infinity, alignment: .leading)
        .focusSection()
        .defaultFocus(focus, TitleRow.play, priority: .userInitiated)
        .modifier(FirstInRow(row: PagePlaces.hero, card: TitleRow.play.card))
    }

    private func button(_ name: String) -> CardKey { CardKey(row: PagePlaces.hero, card: name) }

    private var libraryLabel: String {
        let here: Bool = app.history.inLibrary(meta.id)
        if here && app.trackSources.isEmpty { return L("library_remove") }
        return L(here || savedThere ? "library_saved" : "library_add")
    }

    /**
     * Play goes on with what is in progress, else the first aired episode not yet watched. An episode that has not
     * aired yet has no sources, so with every aired one watched Play starts the series over.
     */
    private var target: Video? {
        guard meta.type != "movie" else { return nil }
        let history: HistoryStore = app.history
        let today: String = todayString()
        let current: String? = history.currentFor(meta.id)?.videoId
        if let current, let going = meta.videos.first(where: { $0.id == current }) { return going }
        let regular: [Video] = meta.videos.filter { ($0.season ?? 1) > 0 && ($0.released.map { String($0.prefix(10)) <= today } ?? true) }
        return regular.first { !history.isWatched($0.id) } ?? regular.first ?? meta.videos.first
    }

    /// "Play", or "Resume  S1, E3" when something is in progress.
    private var playLabel: String {
        let current: WatchEntry? = app.history.currentFor(meta.id)
        let resuming: Bool = current.map { !$0.isNextUp } ?? false
        let verb: String = L(resuming ? "detail_resume" : "detail_play")
        guard current != nil, let video = target, let season = video.season, let episode = video.episode else { return verb }
        return verb + "  " + L("continue_episode", season, episode)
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

/// Tells the page which card of a row that is no [CardRow] is its first.
private struct FirstInRow: ViewModifier {
    let row: String
    let card: String
    @Environment(\.pagePlaces) private var places

    func body(content: Content) -> some View { content.onAppear { places?.first(card, of: row) } }
}

/// A series' state from the add-on or TMDB, in the app's language; unknown words are shown as they come.
func statusLabel(_ raw: String?) -> String? {
    guard let raw, !raw.trimmed.isEmpty else { return nil }
    switch raw.trimmed.lowercased() {
    case "continuing", "returning series", "running", "airing": return L("status_running")
    case "ended": return L("status_ended")
    case "canceled", "cancelled": return L("status_canceled")
    case "in production": return L("status_in_production")
    case "planned", "upcoming", "pilot": return L("status_planned")
    default: return raw
    }
}

/// Where the viewer stands in a series they have started: how many aired episodes are left, or, when all are watched, the day
/// the next one comes. Nil for films and series not started yet.
@MainActor
func seriesProgress(_ meta: MetaDetail, _ history: HistoryStore) -> String? {
    guard meta.type == "series" else { return nil }
    let episodes: [Video] = meta.videos.filter { ($0.season ?? 0) > 0 }
    guard episodes.contains(where: { history.isWatched($0.id) }) else { return nil }
    let today: String = todayString()
    let left: Int = episodes.filter { $0.released.map { $0.prefix(10) <= today } ?? false && !history.isWatched($0.id) }.count
    if left > 0 { return L("detail_episodes_left", left) }
    let coming: [String] = episodes.compactMap { $0.released.map { String($0.prefix(10)) } }.filter { $0 > today }
    return formatDay(coming.min()).map { L("detail_next_episode", $0) }
}

private struct LogoPicture: View {
    let url: String
    let name: String
    /// Hears whether the picture came or cannot be had.
    let onCome: (Bool) -> Void
    @State private var image: UIImage?

    var body: some View {
        ZStack(alignment: .bottomLeading) {
            if let image { Image(uiImage: image).resizable().scaledToFit().accessibilityLabel(name) }
        }
        .task(id: url) {
            if image == nil { image = PictureCache.shared.cached(url) }
            if image == nil { image = await PictureCache.shared.load(url) }
            if !Task.isCancelled { onCome(image != nil) }
        }
    }
}

/**
 * A title page's action: a round button that, in focus, widens into a pill with its name beside the icon. Each pill is as wide
 * as its own icon and name with even room on both sides, and only the one in focus is open. Play keeps the theme colour; the
 * others light up white, as the rest of the app does.
 */
struct ActionBall: View {
    let icon: MoriviaGlyph
    let label: String
    let primary: Bool
    /// How strongly it is drawn, while the page's text is still on its way in.
    let light: Double
    let action: () -> Void
    @Environment(\.moriviaTheme) private var theme

    init(_ icon: MoriviaGlyph, _ label: String, primary: Bool = false, light: Double = 1, action: @escaping () -> Void) {
        self.icon = icon
        self.label = label
        self.primary = primary
        self.light = light
        self.action = action
    }

    private static let size = dp(58), iconSize = dp(26), edge = dp(20), between = dp(12), most = dp(240)
    private static let bodySize: CGFloat = 14, leastSize: CGFloat = 11
    private static var nameMost: CGFloat { most - edge * 2 - iconSize - between }

    var body: some View {
        let name: CGFloat = min(textWidth(label, MoriviaFonts.uiFont(MoriviaFonts.inter, size: dp(Self.bodySize), weight: 400)) + 1, Self.nameMost)
        let open: CGFloat = min(max(Self.edge * 2 + Self.iconSize + Self.between + name, Self.size), Self.most)
        // Closed, the icon is in the middle of the circle; open, the icon and the name stand together in the middle of the pill.
        let closedStart: CGFloat = (Self.size - Self.iconSize) / 2
        let openStart: CGFloat = max((open - Self.iconSize - Self.between - name) / 2, closedStart)
        let restInk: Color = primary && theme.isLight ? MoriviaColors.inkDark : .white
        FocusButton(action: action) { focused in
            HStack(spacing: Self.between) {
                MoriviaIcon(icon, size: Self.iconSize)
                Text(label)
                    .font(MoriviaText.body)
                    .fitText(Self.leastSize, of: Self.bodySize)
                    .frame(width: name, alignment: .leading)
                    .opacity(focused ? 1 : 0)
            }
            .foregroundStyle(focused && !primary ? MoriviaColors.inkDark : restInk)
            .padding(.leading, focused ? openStart : closedStart)
            .fixedSize()
            .frame(width: focused ? open : Self.size, height: Self.size, alignment: .leading)
            .background(primary ? theme.accent : focused ? .white : MoriviaColors.glassButton)
            .clipShape(Capsule())
            .fadedWhole(light)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(label)
        }
    }
}

// MARK: - Seasons and episodes

private struct SeasonRow: View {
    let seasons: [Int]
    let selected: Int
    let posters: [Int: String]
    let fallback: String?
    let focus: FocusState<CardKey?>.Binding
    /// Opens the episodes' ratings; nil where there are none to be had.
    let onRatings: (() -> Void)?
    let onSelect: (Int) -> Void
    @Environment(\.pagePlaces) private var places
    @Environment(\.moriviaSurfaces) private var surfaces

    var body: some View {
        VStack(alignment: .leading, spacing: dp(12)) {
            RowHeading(L("detail_episodes"))
                // While the seasons or the episodes have focus, the page shows them from this heading down.
                .background(GeometryReader { place in
                    Color.clear.onChange(of: place.frame(in: .named(CardSpace.page)).minY, initial: true) { _, now in
                        places?.shows([TitleRow.seasons, TitleRow.ratings, TitleRow.episodes], from: now)
                    }
                })
            CardRow(id: TitleRow.seasons, first: seasons.first.map(String.init), focus: focus, spacing: dp(10), above: 0,
                    inset: TitleRow.start, toEdge: true) {
                ForEach(seasons.map(String.init), id: \.self) { name in season(Int(name) ?? 0, CardKey(row: TitleRow.seasons, card: name)) }
            }
            // Episode ratings sits under the seasons, at the start of the row, with no score of its own: the scores are on the
            // page it opens.
            if let onRatings {
                SelectChip(text: L("ratings_title"), selected: false, action: onRatings)
                    .card(CardKey(row: TitleRow.ratings, card: TitleRow.ratings), focus)
                    .padding(.leading, TitleRow.start)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .focusSection()
            }
        }
    }

    private func season(_ number: Int, _ key: CardKey) -> some View {
        VStack(spacing: dp(8)) {
            if !posters.isEmpty {
                CachedPicture(url: posters[number] ?? fallback)
                    .frame(width: dp(96), height: dp(144))
                    .background(surfaces.cardRest)
                    .clipShape(RoundedRectangle(cornerRadius: dp(10)))
                    .transition(.opacity)
            }
            // The name is at least as wide as the poster column, so the first season lines up with the episodes under it.
            SelectChip(text: number == 0 ? L("detail_specials") : L("detail_season", number), selected: number == selected,
                       least: posters.isEmpty ? nil : dp(112)) { onSelect(number) }
                .card(key, focus)
        }
    }
}

private struct EpisodeRow: View {
    let meta: MetaDetail
    let episodes: [Video]
    let focus: FocusState<CardKey?>.Binding
    let onMenu: (Video) -> Void
    @Environment(AppModel.self) private var app

    var body: some View {
        CardRow(id: TitleRow.episodes, first: episodes.first?.id, focus: focus, spacing: dp(18), inset: TitleRow.start, toEdge: true) {
            ForEach(episodes) { video in
                EpisodeCard(meta: meta, video: video, onClick: { app.play(meta, video) }, onHold: { onMenu(video) })
                    .card(CardKey(row: TitleRow.episodes, card: video.id), focus)
            }
        }
    }
}

private struct EpisodeCard: View {
    let meta: MetaDetail
    let video: Video
    let onClick: () -> Void
    let onHold: () -> Void
    @Environment(AppModel.self) private var app
    @Environment(\.moriviaSurfaces) private var surfaces
    /// The episode's own picture cannot be had.
    @State private var stillFailed = false

    private static let width = dp(232)

    private var facts: String {
        [formatDay(video.released), video.runtime.map { "\($0) min" }, video.rating.map { "★ " + String(format: "%.1f", $0) }]
            .compactMap { $0 }.joined(separator: "  ·  ")
    }

    var body: some View {
        let seen: Bool = app.history.isWatched(video.id)
        let shape = RoundedRectangle(cornerRadius: dp(12))
        FocusButton(action: onClick, onLongPress: onHold) { focused in
            VStack(alignment: .leading, spacing: 0) {
                picture(hidden: app.settings.blurUnwatched && !seen)
                    .frame(width: Self.width, height: Self.width * 9 / 16)
                    .background(surfaces.cardRest)
                    .overlay(alignment: .topTrailing) { if seen { ArtBadge(text: L("watched_badge")).padding(dp(8)) } }
                    .overlay(alignment: .bottom) {
                        if let entry = app.history.entry(video.id), !entry.isNextUp { WatchBar(fraction: entry.fraction).padding(dp(8)) }
                    }
                    .clipShape(shape)
                    .overlay(shape.strokeBorder(Color.white.opacity(focused ? 1 : 0), lineWidth: dp(2)))
                    .scaleEffect(focusZoom(focused, 1.06, reduce: app.settings.reduceMotion))
                Text([video.episode.map { L("detail_episode", $0) }, video.title.trimmed.isEmpty ? nil : video.title]
                    .compactMap { $0 }.joined(separator: "  ·  "))
                    .font(MoriviaText.body)
                    .foregroundStyle(focused ? Color.white : MoriviaColors.textSecondary)
                    .lineLimit(1)
                    .padding(.top, dp(10))
                // The line stands also where there is nothing to say, so the row is as high whichever cards are in view.
                Text(facts.isEmpty ? " " : facts).font(MoriviaText.small).foregroundStyle(MoriviaColors.textTertiary).lineLimit(1)
            }
            .frame(width: Self.width, alignment: .leading)
        }
        .onChange(of: video.thumbnail) { _, _ in stillFailed = false }
    }

    /// An episode not shown yet often has no picture, or one that does not load: the series' picture stands in. Out of sight
    /// until watched, when the viewer has asked to avoid spoilers.
    @ViewBuilder
    private func picture(hidden: Bool) -> some View {
        let own: String? = stillFailed ? nil : video.thumbnail
        let shown = CachedPicture(url: own ?? meta.background, onFailed: { if own != nil { stillFailed = true } })
        if hidden { shown.blur(radius: dp(10.5), opaque: true) } else { shown }
    }
}

/// "2008-01-21" as the device's own medium date, such as "21 Jan 2008".
func formatDay(_ day: String?) -> String? {
    guard let day, day.count >= 10, let date = DayFormat.read.date(from: String(day.prefix(10))) else { return nil }
    return DayFormat.show(date)
}

private enum DayFormat {
    static let read: DateFormatter = {
        let made = DateFormatter()
        made.locale = Locale(identifier: "en_US_POSIX")
        made.dateFormat = "yyyy-MM-dd"
        return made
    }()
    /// In the app's own language, which can change while it is open.
    static func show(_ date: Date) -> String {
        let made = DateFormatter()
        made.locale = Strings.locale
        made.dateStyle = .medium
        made.timeStyle = .none
        return made.string(from: date)
    }
}

/// Held OK on an episode: play it, or mark it, its season or the episodes before it.
private struct EpisodeMenu: View {
    let meta: MetaDetail
    let video: Video
    let onDone: () -> Void
    @Environment(AppModel.self) private var app
    @State private var comments = false

    var body: some View {
        if comments { EpisodeCommentsDialog(meta: meta, video: video, onDismiss: onDone) } else { choices }
    }

    private var choices: some View {
        let seen: Bool = app.history.isWatched(video.id)
        var list: [Choice] = [
            Choice(id: "play", label: L("detail_play")),
            Choice(id: "manual", label: L("continue_manual")),
            Choice(id: "mark", label: L(seen ? "watched_unmark" : "watched_mark")),
            Choice(id: "season", label: L("watched_season")),
            Choice(id: "unseason", label: L("watched_season_clear")),
            Choice(id: "previous", label: L("watched_previous")),
        ]
        if meta.id.hasPrefix("tt") && TraktPublic.available && app.sources.traktComments && video.season != nil {
            list.append(Choice(id: "comments", label: L("detail_comments")))
        }
        return ChoiceDialog(title: video.title.trimmed.isEmpty ? meta.name : video.title, choices: list, mark: false, ignoreHeldKey: true,
                            onDismiss: onDone) { pick($0, seen) }
    }

    private func pick(_ picked: String, _ seen: Bool) {
        if picked == "comments" {
            comments = true
            return
        }
        onDone()
        let history: HistoryStore = app.history
        func season(_ value: Bool) { history.setWatched(meta, meta.videos.filter { $0.season == video.season }.sorted { ($0.episode ?? 0) < ($1.episode ?? 0) }, value) }
        switch picked {
        case "play": app.play(meta, video)
        case "manual":
            app.play(meta, video)
            app.streams.autoplayHandled = true
        case "mark": history.setWatched(meta, [video], !seen)
        case "season": season(true)
        case "unseason": season(false)
        case "previous":
            history.setWatched(meta, Array(meta.videos.filter { ($0.season ?? 0) > 0 }.sorted(by: Video.inOrder).prefix { $0.id != video.id }), true)
        default: break
        }
    }
}

// MARK: - Read more

private struct ReadMoreDialog: View {
    let meta: MetaDetail
    let onDismiss: () -> Void
    @FocusState private var close: Bool

    var body: some View {
        MoriviaDialog(width: dp(680), spacing: 0, onDismiss: onDismiss) {
            Text(meta.name).font(MoriviaText.title).foregroundStyle(.white)
            ScrollArea(most: dp(300)) {
                if let description = meta.description {
                    Text(ownDirection(description)).font(MoriviaText.body).lineSpacing(dp(4)).foregroundStyle(MoriviaColors.textSecondary)
                }
                if let awards = meta.awards { fact(L("detail_awards"), awards) }
                if let country = meta.country { fact(L("detail_country"), country) }
            }
            .padding(.top, dp(14))
            ClosingButton(L("addons_close"), action: onDismiss).focused($close).padding(.top, dp(22))
        }
        .onAppear { close = true }
    }

    private func fact(_ label: String, _ value: String) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            Text(label).font(MoriviaText.small).foregroundStyle(MoriviaColors.textTertiary)
            Text(value).font(MoriviaText.body).foregroundStyle(.white)
        }
        .padding(.top, dp(14))
    }
}
