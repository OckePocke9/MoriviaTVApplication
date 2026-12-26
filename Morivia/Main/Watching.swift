import SwiftUI

/// A thin bar showing how far a video has been watched.
struct WatchBar: View {
    let fraction: Double
    @Environment(\.moriviaTheme) private var theme

    var body: some View {
        GeometryReader { geo in
            ZStack(alignment: .leading) {
                Capsule().fill(Color.black.opacity(0.6))
                Rectangle().fill(theme.accent).frame(width: geo.size.width * fraction)
            }
            .clipShape(Capsule())
        }
        .frame(height: dp(4))
    }
}

/// A small dark label on artwork, such as "S2, E6" or "Watched".
struct ArtBadge: View {
    let text: String

    var body: some View {
        Text(text)
            .font(MoriviaText.small)
            .foregroundStyle(.white)
            .padding(.horizontal, dp(10))
            .padding(.vertical, dp(4))
            .background(Capsule().fill(Color.black.opacity(0.72)))
    }
}

/// Home's first row: titles in progress and next episodes.
struct ContinueRow: View {
    let entries: [WatchEntry]
    let focus: FocusState<CardKey?>.Binding
    @Environment(AppModel.self) private var app

    static let id = "continue"
    /// Ten in the row; See all at its end shows every one.
    private static let most = 10

    var body: some View {
        let shown = Array(entries.prefix(Self.most))
        let titles = shown.map(\.title.id)
        VStack(alignment: .leading, spacing: dp(10)) {
            Text(L("continue_title")).font(MoriviaText.rowTitle).foregroundStyle(.white).padding(.leading, dp(48))
            CardRow(id: Self.id, first: titles.first, focus: focus, spacing: dp(18)) {
                ForEach(shown, id: \.title.id) { entry in
                    ContinueCard(entry: entry)
                        .frame(width: dp(260))
                        .card(CardKey(row: Self.id, card: entry.title.id), focus)
                        .transition(.identity)
                }
                SeeAllCard(height: dp(146)) { app.continueAll = true }.card(CardKey(row: Self.id, card: seeAllCard), focus)
            }
            // A card taken away lets the ones after it glide into its place.
            .animation(Soft.motion(), value: titles)
        }
        .neighbourTakesOver(titles, row: Self.id, focus)
        .onAppear { PictureCache.shared.prefetch(shown.prefix(6).compactMap { $0.title.background ?? $0.title.poster }) }
    }
}

/// Every title in progress and every next episode, as the row's landscape cards, in a grid.
struct ContinueAllScreen: View {
    @Environment(AppModel.self) private var app
    @State private var places = PagePlaces()
    @FocusState private var focus: CardKey?

    /// A card, named by its title: the episode in it changes as the series goes on.
    private struct Entry: Identifiable {
        let entry: WatchEntry
        var id: String { entry.title.id }
    }

    var body: some View {
        let entries = app.history.continueWatching().map(Entry.init)
        VStack(alignment: .leading, spacing: 0) {
            Text(L("continue_title")).font(MoriviaText.display).foregroundStyle(.white)
                .padding(.horizontal, dp(48))
                .padding(.top, dp(36))
                .padding(.bottom, dp(12))
            CardGrid(items: entries, columns: 3, places: places, focus: $focus) { one, width in
                ContinueCard(entry: one.entry).frame(width: width)
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .neighbourTakesOver(entries.map(\.id), row: gridRow, $focus)
        .cardPage(places, $focus)
        .task {
            guard let first = entries.first else { return }
            let goal = CardKey(row: gridRow, card: first.id)
            places.home = goal
            await takeFocus({ focus != nil }, { focus = goal })
        }
    }
}

/// One card of Continue Watching: the wide picture with the episode and how far it has come; OK plays, holding OK opens
/// the card's menu.
struct ContinueCard: View {
    let entry: WatchEntry
    @Environment(AppModel.self) private var app
    @Environment(\.moriviaSurfaces) private var surfaces

    var body: some View {
        let number: String? = entry.season.flatMap { season in entry.episode.map { L("continue_episode", season, $0) } }
        FocusButton(action: { app.playEntry(entry) }, onLongPress: { app.entryMenu = entry }) { focused in
            VStack(alignment: .leading, spacing: 0) {
                picture(number, focused)
                Spacer().frame(height: dp(10))
                Text(entry.title.name).font(MoriviaText.body)
                    .foregroundStyle(focused ? Color.white : MoriviaColors.textSecondary).lineLimit(1)
                Text(number != nil ? (entry.videoTitle ?? " ") : " ").font(MoriviaText.small)
                    .foregroundStyle(MoriviaColors.textTertiary).lineLimit(1)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
    }

    private func picture(_ number: String?, _ focused: Bool) -> some View {
        let shape = RoundedRectangle(cornerRadius: dp(12))
        let badge = [number, entry.isNextUp ? L(nextUpLabel(entry)) : nil].compactMap { $0 }.joined(separator: "  ·  ")
        return Color.clear
            .aspectRatio(16.0 / 9.0, contentMode: .fit)
            .overlay { CachedPicture(url: entry.title.background ?? entry.title.poster) }
            .overlay(alignment: .topLeading) { if !badge.isEmpty { ArtBadge(text: badge).padding(dp(8)) } }
            .overlay(alignment: .bottom) { if !entry.isNextUp { WatchBar(fraction: entry.fraction).padding(dp(8)) } }
            .background(surfaces.cardRest)
            .clipShape(shape)
            .overlay(shape.strokeBorder(focused ? Color.white : .clear, lineWidth: dp(2)))
            .scaleEffect(focusZoom(focused, 1.06, reduce: app.settings.reduceMotion))
    }
}

/// The libraries in the order the next one is looked for when the chosen one is not connected.
let libraryOrder = [TrackingSources.trakt, TrackingSources.simkl, TrackingSources.mdblist, TrackingSources.morivia]

/// The libraries offered: the connected services, and Morivia's own last.
func libraryChoices(_ connected: Set<String>) -> [String] {
    libraryOrder.filter { $0 == TrackingSources.morivia || connected.contains($0) }
}

/// The library shown for [chosen]: itself while it is connected, else the next connected one after it, else Morivia's.
func libraryShownSource(_ chosen: String, _ connected: Set<String>) -> String {
    let choices = libraryChoices(connected)
    if choices.contains(chosen) { return chosen }
    let from = libraryOrder.firstIndex(of: chosen) ?? 0
    return libraryOrder[(from + 1)...].first(where: choices.contains) ?? TrackingSources.morivia
}

extension AppModel {
    /// The connected services with a library, by name.
    var libraryServices: [String: TrackSource] {
        let all: [String: TrackSource] = [TrackingSources.trakt: trakt, TrackingSources.simkl: simkl, TrackingSources.mdblist: mdblist]
        return all.filter { $0.value.connected }
    }

    /// The service whose library the Library page shows; nil for Morivia's own.
    var libraryService: TrackSource? {
        let services = libraryServices
        return services[libraryShownSource(sources.library, Set(services.keys))]
    }
}

/// Long press on a poster: open it, watch its trailer, keep it in the library, or mark it watched. Library and watched act in
/// place: the menu stays and the line turns into its opposite at once.
struct TitleMenu: View {
    let item: MetaPreview
    @Environment(AppModel.self) private var app
    /// Whether the title is on the service's list; nil until it has answered.
    @State private var savedThere: Bool?
    /// What a line was just turned to. The service is told in the background, and the line turns back, with a short message,
    /// only if it refuses.
    @State private var savedNow: Bool?
    @State private var seenNow: Bool?

    private var series: Bool { item.type == "series" }

    private var saved: Bool {
        savedNow ?? (app.libraryService == nil ? nil : savedThere) ?? app.history.inLibrary(item.id)
    }

    private var seen: Bool {
        seenNow ?? (series ? app.history.isFinished(item.id, "series") : app.history.isWatched(item.id))
    }

    private var choices: [Choice] {
        var all = [
            Choice(id: "details", label: L("continue_details")),
            Choice(id: "trailer", label: L("detail_trailer")),
            Choice(id: "library", label: L(saved ? "library_remove" : "library_add")),
        ]
        if series || item.type == "movie" { all.append(Choice(id: "watched", label: L(seen ? "watched_unmark" : "watched_mark"))) }
        return all
    }

    var body: some View {
        let service = app.libraryService
        // While trailers are paused Trailer only shows its notice, so the menu stays up as well.
        let stays: Set<String> = YouTubeTrailers.trailersPaused ? ["library", "watched", "trailer"] : ["library", "watched"]
        ChoiceDialog(title: item.name, choices: choices, selected: nil, mark: false, ignoreHeldKey: true, stays: stays,
                     onDismiss: { app.titleMenu = nil }) { picked in
            if !stays.contains(picked) { app.titleMenu = nil }
            switch picked {
            case "details": app.openTitle(item)
            case "trailer": app.playTrailerOf(item)
            case "library": keep(in: service)
            case "watched": mark(!seen)
            default: break
            }
        }
        .task(id: service?.label) {
            guard let service else { return }
            let list = service === app.simkl ? "plantowatch" : trackWatchlistId
            guard let titles = try? await service.items(list), !Task.isCancelled else { return }
            savedThere = titles.contains { $0.id == item.id }
        }
    }

    /// Straight into the library the profile uses, or out of it, with no question in between.
    private func keep(in service: TrackSource?) {
        let inside = saved
        guard let service else {
            savedNow = !inside
            app.history.toggleLibrary(item)
            return
        }
        // Simkl keeps one status per title; taking it off would erase its history, so it is only added.
        if inside && service === app.simkl { return app.showNotice("simkl_one_status") }
        savedNow = !inside
        Task {
            do {
                try await service.watchlist(item, add: !inside)
                savedThere = !inside
            } catch {
                savedNow = inside
                app.showNotice("tracking_sync_failed")
            }
        }
    }

    /// Shown at once; then, as on the title's page, told to the tracking services in use too. A series is marked episode by
    /// episode, every one out so far.
    private func mark(_ value: Bool) {
        seenNow = value
        let history = app.history, detail = app.detail, item = item, series = series
        if !series { history.setWatchedTitle(item, value) }
        Task {
            let meta = await detail.full(item)
            let aired: [Video?] = series ? meta.airedEpisodes(AppModel.dayNow()) : []
            history.setWatched(meta, aired.isEmpty ? [nil] : aired, value)
        }
    }
}

extension MetaDetail {
    /// The episodes out on [today], without the specials.
    func airedEpisodes(_ today: String) -> [Video] {
        videos.filter { video in
            guard (video.season ?? 1) > 0 else { return false }
            guard let released = video.released else { return true }
            return String(released.prefix(10)) <= today
        }
    }
}

/// The menu of a Continue Watching card, over the whole screen: play manually, details, start over, watched, remove.
struct EntryMenu: View {
    let entry: WatchEntry
    @Environment(AppModel.self) private var app

    var body: some View {
        // The OK still held from the long press neither picks nor closes: the menu stays until a choice or Back.
        ChoiceDialog(title: entry.title.name, choices: [
            Choice(id: "manual", label: L("continue_manual")),
            Choice(id: "details", label: L("continue_details")),
            Choice(id: "restart", label: L("continue_restart")),
            Choice(id: "watched", label: L("watched_mark")),
            Choice(id: "remove", label: L("continue_remove")),
        ], selected: nil, mark: false, ignoreHeldKey: true, onDismiss: { app.entryMenu = nil }) { picked in
            app.entryMenu = nil
            pick(picked)
        }
    }

    private func pick(_ picked: String) {
        switch picked {
        case "manual": app.playEntry(entry, manual: true)
        case "details": app.openTitle(entry.title)
        case "restart":
            app.history.forgetProgress(entry.videoId)
            app.playEntry(entry)
        case "watched":
            let history: HistoryStore = app.history
            let addons: AddonStore = app.addons
            Task { await history.markEntryWatched(entry, addons: addons) }
        // Taken out here and in Trakt's paused list.
        case "remove": app.removeFromContinue(entry.title.id)
        default: break
        }
    }
}

/// What to say about the episode that is next: new, on its way, or simply next.
func nextUpLabel(_ entry: WatchEntry) -> String {
    guard let released = entry.released else { return "continue_next" }
    func day(_ offset: Int) -> String {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.dateFormat = "yyyy-MM-dd"
        return formatter.string(from: Date().addingTimeInterval(Double(offset) * 86_400))
    }
    if released == day(0) { return "continue_airs_today" }
    if released == day(1) { return "continue_airs_tomorrow" }
    if released > day(1) { return "continue_upcoming" }
    if released >= day(-14) {
        let newSeason: Bool = entry.episode == 1 && (entry.season ?? 0) > 1
        return newSeason ? "continue_new_season" : "continue_new_episode"
    }
    return "continue_next"
}
