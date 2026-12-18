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

/// Ten cards in the row; See all at its end shows every one.
private let continueRowCount = 10

/// Home's first row: titles in progress and next episodes.
struct ContinueRow: View {
    let entries: [WatchEntry]
    @Environment(AppModel.self) private var app

    var body: some View {
        VStack(alignment: .leading, spacing: dp(10)) {
            Text(L("continue_title")).font(MoriviaText.rowTitle).foregroundStyle(.white)
                .padding(.leading, dp(48))
            ScrollView(.horizontal) {
                LazyHStack(spacing: dp(18)) {
                    ForEach(entries.prefix(continueRowCount)) { entry in
                        ContinueCard(entry: entry, width: dp(260))
                    }
                    SeeAllCard(height: dp(146)) { app.continueAll = true }
                }
                .padding(.horizontal, dp(48))
                .padding(.vertical, dp(8))
            }
            .scrollClipDisabled()
            .focusSection()
        }
        .onAppear { PictureCache.shared.prefetch(entries.prefix(6).compactMap { $0.title.background ?? $0.title.poster }) }
    }
}

/// Every title in progress and every next episode, as the row's landscape cards, in a grid.
struct ContinueAllScreen: View {
    @Environment(AppModel.self) private var app

    var body: some View {
        let entries: [WatchEntry] = app.history.continueWatching()
        VStack(alignment: .leading, spacing: dp(12)) {
            Text(L("continue_title")).font(MoriviaText.display).foregroundStyle(.white)
                .padding(.horizontal, dp(48)).padding(.top, dp(36))
            ScrollView(.vertical) {
                LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: dp(18)), count: 3), spacing: dp(22)) {
                    ForEach(entries) { entry in ContinueCard(entry: entry, width: nil) }
                }
                .padding(.horizontal, dp(48))
                .padding(.top, dp(12))
                .padding(.bottom, dp(48))
            }
            .scrollClipDisabled()
        }
        .onExitCommand { app.continueAll = false }
    }
}

/// One card of Continue Watching: the wide picture with the episode and how far it has come; OK plays, holding OK opens
/// the card's menu.
struct ContinueCard: View {
    let entry: WatchEntry
    /// The card's width in a row; nil fills a grid cell.
    let width: CGFloat?
    @Environment(AppModel.self) private var app
    @Environment(\.moriviaSurfaces) private var surfaces

    var body: some View {
        let number: String? = entry.season.flatMap { s in entry.episode.map { L("continue_episode", s, $0) } }
        FocusButton(action: { app.playEntry(entry) }, onLongPress: { app.entryMenu = entry }) { focused in
            VStack(alignment: .leading, spacing: 0) {
                ZStack {
                    CachedPicture(url: entry.title.background ?? entry.title.poster)
                    VStack(alignment: .leading) {
                        let badge: String = [number, entry.isNextUp ? L(nextUpLabel(entry)) : nil].compactMap { $0 }.joined(separator: "  ·  ")
                        if !badge.isEmpty { ArtBadge(text: badge) }
                        Spacer()
                        if !entry.isNextUp { WatchBar(fraction: entry.fraction) }
                    }
                    .padding(dp(8))
                    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
                }
                .aspectRatio(16.0 / 9.0, contentMode: .fit)
                .background(surfaces.cardRest)
                .clipShape(RoundedRectangle(cornerRadius: dp(12)))
                .overlay(RoundedRectangle(cornerRadius: dp(12)).strokeBorder(focused ? Color.white : .clear, lineWidth: dp(2)))
                .scaleEffect(focusZoom(focused, 1.06, reduce: app.settings.reduceMotion))
                Spacer().frame(height: dp(10))
                Text(entry.title.name).font(MoriviaText.body)
                    .foregroundStyle(focused ? Color.white : MoriviaColors.textSecondary).lineLimit(1)
                Text(number != nil ? (entry.videoTitle ?? " ") : " ").font(MoriviaText.small)
                    .foregroundStyle(MoriviaColors.textTertiary).lineLimit(1)
            }
            .frame(width: width, alignment: .leading)
            .frame(maxWidth: width == nil ? .infinity : nil, alignment: .leading)
            .animation(.easeOut(duration: focusDuration), value: focused)
        }
    }
}

/// Long press on a poster: open it, watch its trailer, keep it in the library, or mark a film watched.
struct TitleMenu: View {
    let item: MetaPreview
    @Environment(AppModel.self) private var app

    var body: some View {
        let history: HistoryStore = app.history
        let saved: Bool = history.inLibrary(item.id)
        let seen: Bool = history.isWatched(item.id)
        var choices: [Choice] = [
            Choice(id: "details", label: L("continue_details")),
            Choice(id: "trailer", label: L("detail_trailer")),
            Choice(id: "library", label: L(saved ? "library_remove" : "library_add")),
        ]
        if item.type == "movie" { choices.append(Choice(id: "watched", label: L(seen ? "watched_unmark" : "watched_mark"))) }
        return ChoiceDialog(title: item.name, choices: choices, selected: nil, mark: false, onDismiss: { app.titleMenu = nil }) { picked in
            app.titleMenu = nil
            switch picked {
            case "details": app.openTitle(item)
            case "trailer": app.playTrailerOf(item)
            case "library": history.toggleLibrary(item)
            case "watched": history.setWatchedTitle(item, !seen)
            default: break
            }
        }
    }
}

/// The menu of a Continue Watching card, over the whole screen: play manually, details, start over, watched, remove.
struct EntryMenu: View {
    let entry: WatchEntry
    @Environment(AppModel.self) private var app

    var body: some View {
        ChoiceDialog(title: entry.title.name, choices: [
            Choice(id: "manual", label: L("continue_manual")),
            Choice(id: "details", label: L("continue_details")),
            Choice(id: "restart", label: L("continue_restart")),
            Choice(id: "watched", label: L("watched_mark")),
            Choice(id: "remove", label: L("continue_remove")),
        ], selected: nil, mark: false, onDismiss: { app.entryMenu = nil }) { picked in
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

// MARK: - Library

private enum LibrarySort: String, CaseIterable {
    case added, name, nameBack, year, rating

    var labelKey: String {
        switch self {
        case .added: return "library_newest"
        case .name: return "library_name"
        case .nameBack: return "library_name_back"
        case .year: return "library_by_year"
        case .rating: return "library_by_rating"
        }
    }
}

/// The name of Morivia's own library; a name, so it is not translated.
let moriviaLibrary = "Morivia"

/// The Library tab: everything the profile has saved, by type, newest or A–Z, with genre, year and watched filters.
struct LibraryScreen: View {
    @Environment(AppModel.self) private var app
    @State private var type: String = ""
    @State private var sort: LibrarySort = .added
    @State private var genre = ""
    @State private var year = ""
    @State private var seen = ""
    @State private var choosing = ""

    /**
     * There is no switching between libraries on the page: it shows the profile's Library Source (Settings → Tracking →
     * Sources) while that is connected, else the first connected tracking service, else Morivia's own.
     */
    private var service: TrackSource? {
        let services: [TrackSource] = app.trackSources
        let wanted: TrackSource?
        switch app.sources.library {
        case TrackingSources.trakt: wanted = app.trakt
        case TrackingSources.simkl: wanted = app.simkl
        case TrackingSources.mdblist: wanted = app.mdblist
        default: wanted = nil
        }
        if let wanted, services.contains(where: { $0 === wanted }) { return wanted }
        return services.first
    }

    var body: some View {
        if let service {
            VStack(alignment: .leading, spacing: 0) {
                Text(L("tab_library")).font(MoriviaText.display).foregroundStyle(.white)
                    .padding(.leading, dp(48)).padding(.top, dp(36))
                Spacer().frame(height: dp(16))
                ServiceLists(service: service, sourceName: service.label)
                    .id(service.label)
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        } else {
            ownLibrary
        }
    }

    /// Morivia's own library.
    @ViewBuilder
    private var ownLibrary: some View {
        let history = app.history
        let ofType: [SavedTitle] = history.library.filter { type.isEmpty || $0.title.type == type }
        let items: [MetaPreview] = sorted(filtered(ofType, history)).map(\.title)
        VStack(alignment: .leading, spacing: 0) {
            Text(L("tab_library")).font(MoriviaText.display).foregroundStyle(.white)
                .padding(.leading, dp(48)).padding(.top, dp(36))
            Spacer().frame(height: dp(16))
            HStack(spacing: dp(10)) {
                SourceLabel(name: moriviaLibrary)
                SelectChip(text: L("streams_all"), selected: type.isEmpty) { type = "" }
                SelectChip(text: L("type_movies"), selected: type == "movie") { type = "movie" }
                SelectChip(text: L("type_series"), selected: type == "series") { type = "series" }
            }
            .padding(.leading, dp(48))
            .focusSection()
            Spacer().frame(height: dp(10))
            HStack(spacing: dp(10)) {
                SelectChip(text: L(sort.labelKey), selected: false) { choosing = "sort" }
                SelectChip(text: genre.isEmpty ? L("discover_all_genres") : genre, selected: !genre.isEmpty) { choosing = "genre" }
                SelectChip(text: year.isEmpty ? L("discover_all_years") : year, selected: !year.isEmpty) { choosing = "year" }
                SelectChip(text: L(seenKey), selected: !seen.isEmpty) {
                    seen = seen.isEmpty ? "yes" : (seen == "yes" ? "no" : "")
                }
            }
            .padding(.leading, dp(48))
            .focusSection()
            if items.isEmpty {
                Text(L("library_empty")).font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary)
                    .padding(.leading, dp(48)).padding(.top, dp(28))
                Spacer()
            } else {
                let height: CGFloat = app.settings.rowCardHeight
                let wide: Bool = app.settings.landscapeCards
                ScrollView(.vertical) {
                    LazyVGrid(columns: [GridItem(.adaptive(minimum: wide ? height * 16 / 9 : height * 2 / 3), spacing: dp(18))],
                              alignment: .leading, spacing: dp(22)) {
                        ForEach(items) { item in PosterCard(item: item, height: height) { app.openTitle(item) } }
                    }
                    .padding(.horizontal, dp(48))
                    .padding(.top, dp(20))
                    .padding(.bottom, dp(48))
                }
                .scrollClipDisabled()
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .overlay {
            if !choosing.isEmpty { chooser(ofType) }
        }
    }

    private var seenKey: String {
        switch seen {
        case "yes": return "watched_badge"
        case "no": return "library_unwatched"
        default: return "library_any_watched"
        }
    }

    private func filtered(_ list: [SavedTitle], _ history: HistoryStore) -> [SavedTitle] {
        list.filter { saved in
            let t: MetaPreview = saved.title
            if !genre.isEmpty && !t.genres.contains(genre) { return false }
            if !year.isEmpty && !(t.releaseInfo?.hasPrefix(year) ?? false) { return false }
            if !seen.isEmpty && history.isWatched(t.id) != (seen == "yes") { return false }
            return true
        }
    }

    private func sorted(_ list: [SavedTitle]) -> [SavedTitle] {
        switch sort {
        case .added: return list.sorted { $0.addedAt > $1.addedAt }
        case .name: return list.sorted { $0.title.name.lowercased() < $1.title.name.lowercased() }
        case .nameBack: return list.sorted { $0.title.name.lowercased() > $1.title.name.lowercased() }
        case .year:
            return list.sorted { a, b in
                let ya: String = String((a.title.releaseInfo ?? "").prefix(4))
                let yb: String = String((b.title.releaseInfo ?? "").prefix(4))
                return ya > yb
            }
        case .rating:
            return list.sorted { a, b in
                let ra: Double = a.title.imdbRating.flatMap(Double.init) ?? 0
                let rb: Double = b.title.imdbRating.flatMap(Double.init) ?? 0
                return ra > rb
            }
        }
    }

    @ViewBuilder
    private func chooser(_ ofType: [SavedTitle]) -> some View {
        let genres: [String] = Array(Set(ofType.flatMap { $0.title.genres })).sorted()
        let years: [String] = Array(Set(ofType.compactMap { saved -> String? in
            let y: String = String((saved.title.releaseInfo ?? "").prefix(4))
            return Int(y) != nil ? y : nil
        })).sorted(by: >)
        switch choosing {
        case "sort":
            ChoiceDialog(title: L("library_sort"), choices: LibrarySort.allCases.map { Choice(id: $0.rawValue, label: L($0.labelKey)) },
                         selected: sort.rawValue, onDismiss: { choosing = "" }) { picked in
                sort = LibrarySort(rawValue: picked) ?? .added
                choosing = ""
            }
        case "genre":
            ChoiceDialog(title: L("discover_genre"), choices: [Choice(id: "", label: L("discover_all_genres"))] + genres.map { Choice(id: $0, label: $0) },
                         selected: genre, onDismiss: { choosing = "" }) { picked in
                genre = picked
                choosing = ""
            }
        default:
            ChoiceDialog(title: L("discover_year"), choices: [Choice(id: "", label: L("discover_all_years"))] + years.map { Choice(id: $0, label: $0) },
                         selected: year, onDismiss: { choosing = "" }) { picked in
                year = picked
                choosing = ""
            }
        }
    }
}

/// Whose library the page shows: a label in the accent colour, not a button.
struct SourceLabel: View {
    let name: String
    @Environment(\.moriviaTheme) private var theme

    var body: some View {
        Text(name)
            .font(MoriviaText.body)
            .foregroundStyle(theme.isLight ? MoriviaColors.inkDark : .white)
            .lineLimit(1)
            .padding(.horizontal, dp(22))
            .frame(height: dp(44))
            .background(Capsule().fill(theme.accent))
    }
}
