import SwiftUI

/// How a service list's titles are sorted; the same choices and names as Morivia's own library.
private enum ServiceListSort: String, CaseIterable {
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

/**
 * A tracking service's lists in the Library: the lists as chips, then the same choices as Morivia's own library
 * (type, order, genre, year, watched or not), worked out here on the list's titles, and the titles below.
 * The port of `ServiceLists`.
 */
struct ServiceLists: View {
    let service: TrackSource
    let sourceName: String
    @Environment(AppModel.self) private var app
    @State private var lists: [TrackList] = []
    @State private var chosen = ""
    @State private var titles: [MetaPreview]?
    @State private var failed = false
    @State private var type = ""
    @State private var sort: ServiceListSort = .added
    @State private var genre = ""
    @State private var year = ""
    @State private var seen = ""
    @State private var choosing = ""
    @State private var filteredFor = ""
    @State private var managing = false
    @State private var revision = 0

    var body: some View {
        let hidden: Set<String> = app.settings.hiddenServiceLists
        let visible: [TrackList] = lists.filter { $0.id == trackWatchlistId || !hidden.contains(serviceListKey(service, $0)) }
        let picked: TrackList? = visible.first(where: { $0.id == chosen })
        let current: TrackList? = picked ?? visible.first
        let ofType: [MetaPreview]? = titles?.filter { type.isEmpty || $0.type == type }
        let shown: [MetaPreview]? = ofType.map { arranged(filtered($0)) }
        VStack(alignment: .leading, spacing: 0) {
            // Laid out as Morivia's own library: which list and the kind of title on the first line; how the titles
            // are sorted and filtered on the second, with managing the lists last.
            ScrollView(.horizontal) {
                HStack(spacing: dp(10)) {
                    SourceLabel(name: sourceName)
                    if let current {
                        SelectChip(text: current.name, selected: false) { choosing = "list" }
                    }
                    SelectChip(text: L("streams_all"), selected: type.isEmpty) { type = "" }
                    SelectChip(text: L("type_movies"), selected: type == "movie") { type = "movie" }
                    SelectChip(text: L("type_series"), selected: type == "series") { type = "series" }
                }
                .padding(.horizontal, dp(48))
            }
            .scrollClipDisabled()
            .focusSection()
            Spacer().frame(height: dp(10))
            ScrollView(.horizontal) {
                HStack(spacing: dp(10)) {
                    SelectChip(text: L(sort.labelKey), selected: false) { choosing = "sort" }
                    SelectChip(text: genre.isEmpty ? L("discover_all_genres") : genre, selected: !genre.isEmpty) { choosing = "genre" }
                    SelectChip(text: year.isEmpty ? L("discover_all_years") : year, selected: !year.isEmpty) { choosing = "year" }
                    SelectChip(text: L(seenKey), selected: !seen.isEmpty) {
                        seen = seen.isEmpty ? "yes" : (seen == "yes" ? "no" : "")
                    }
                    SelectChip(text: L("lists_manage"), selected: false) { managing = true }
                }
                .padding(.horizontal, dp(48))
            }
            .scrollClipDisabled()
            .focusSection()
            content(shown)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .overlay {
            if managing {
                ManageListsDialog(service: service, onChanged: { revision += 1 }) { managing = false }
            } else if !choosing.isEmpty {
                chooser(visible, current, ofType ?? [])
            }
        }
        .task(id: "\(service.label)|\(revision)") { await readLists() }
        .task(id: "\(service.label)|\(current?.id ?? "")") {
            guard let list = current else { return }
            await readTitles(list)
        }
    }

    @ViewBuilder
    private func content(_ shown: [MetaPreview]?) -> some View {
        if failed {
            note(L("tracking_sync_failed"))
        } else if let shown {
            if shown.isEmpty {
                note(L("library_list_empty"))
            } else {
                grid(shown)
            }
        } else {
            MoriviaSpinner(size: dp(28))
                .padding(.leading, dp(48))
                .padding(.top, dp(28))
            Spacer()
        }
    }

    @ViewBuilder
    private func note(_ text: String) -> some View {
        Text(text).font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary)
            .padding(.leading, dp(48)).padding(.top, dp(28))
        Spacer()
    }

    private func grid(_ shown: [MetaPreview]) -> some View {
        let settings = app.settings
        let columns: Int = posterColumnCount(settings)
        return GeometryReader { geo in
            let width: CGFloat = posterGridCardWidth(total: geo.size.width, columns: columns, sidePadding: dp(48))
            ScrollView(.vertical) {
                LazyVGrid(columns: posterGridColumns(settings), alignment: .leading, spacing: dp(22)) {
                    ForEach(shown) { item in PosterCard(item: item, width: width) { app.openTitle(item) } }
                }
                .padding(.horizontal, dp(48))
                .padding(.top, dp(20))
                .padding(.bottom, dp(48))
            }
            .scrollClipDisabled()
        }
    }

    private var seenKey: String {
        switch seen {
        case "yes": return "watched_badge"
        case "no": return "library_unwatched"
        default: return "library_any_watched"
        }
    }

    private func readLists() async {
        do {
            let found: [TrackList] = try await service.lists()
            if !Task.isCancelled { lists = found }
        } catch {
            // The list of lists did not answer; the watchlist may still.
            if !Task.isCancelled { lists = [watchlistList()] }
        }
    }

    private func readTitles(_ list: TrackList) async {
        // Another list or service: a genre or year picked for the last one may not exist here, so they start over.
        let shownFor: String = service.label + "/" + list.id
        if !filteredFor.isEmpty && filteredFor != shownFor {
            genre = ""
            year = ""
        }
        filteredFor = shownFor
        titles = nil
        failed = false
        do {
            let found: [MetaPreview] = try await service.items(list.id)
            if !Task.isCancelled { titles = found }
        } catch {
            if !Task.isCancelled { failed = true }
        }
    }

    private func filtered(_ list: [MetaPreview]) -> [MetaPreview] {
        let history: HistoryStore = app.history
        return list.filter { t in
            if !genre.isEmpty && !t.genres.contains(genre) { return false }
            if !year.isEmpty && !(t.releaseInfo?.hasPrefix(year) ?? false) { return false }
            if !seen.isEmpty && history.isWatched(t.id) != (seen == "yes") { return false }
            return true
        }
    }

    /// The service gives its list newest first, so "Newest" keeps its order; the rest are sorted here.
    private func arranged(_ list: [MetaPreview]) -> [MetaPreview] {
        switch sort {
        case .added: return list
        case .name: return list.sorted { $0.name.lowercased() < $1.name.lowercased() }
        case .nameBack: return list.sorted { $0.name.lowercased() > $1.name.lowercased() }
        case .year:
            return list.sorted { a, b in
                let ya: String = String((a.releaseInfo ?? "").prefix(4))
                let yb: String = String((b.releaseInfo ?? "").prefix(4))
                return ya > yb
            }
        case .rating:
            return list.sorted { a, b in
                let ra: Double = a.imdbRating.flatMap { Double($0) } ?? 0
                let rb: Double = b.imdbRating.flatMap { Double($0) } ?? 0
                return ra > rb
            }
        }
    }

    @ViewBuilder
    private func chooser(_ visible: [TrackList], _ current: TrackList?, _ ofType: [MetaPreview]) -> some View {
        let genres: [String] = Array(Set(ofType.flatMap { $0.genres })).sorted()
        let years: [String] = Array(Set(ofType.compactMap { t -> String? in
            let y: String = String((t.releaseInfo ?? "").prefix(4))
            return Int(y) != nil ? y : nil
        })).sorted(by: >)
        switch choosing {
        case "list":
            ChoiceDialog(title: L("library_choose_list"), choices: visible.map { Choice(id: $0.id, label: $0.name) },
                         selected: current?.id ?? "", onDismiss: { choosing = "" }) { picked in
                chosen = picked
                choosing = ""
            }
        case "sort":
            ChoiceDialog(title: L("library_sort"), choices: ServiceListSort.allCases.map { Choice(id: $0.rawValue, label: L($0.labelKey)) },
                         selected: sort.rawValue, onDismiss: { choosing = "" }) { picked in
                sort = ServiceListSort(rawValue: picked) ?? .added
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
