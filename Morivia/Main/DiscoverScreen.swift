import SwiftUI

private enum DiscoverFilter: String {
    case type, genre, year

    /// Focus is on a filter in this row, over the grid.
    static let row = "filters"
    var key: CardKey { CardKey(row: Self.row, card: rawValue) }

    var name: String {
        switch self {
        case .type: L("discover_type")
        case .genre: L("discover_genre")
        case .year: L("discover_year")
        }
    }
}

/// The Discover tab: any number of types, genres and years, and the titles of every catalog that has them in one grid.
struct DiscoverScreen: View {
    @Environment(AppModel.self) private var app
    @State private var picker: DiscoverFilter?
    @State private var places = PagePlaces(start: DiscoverFilter.type.key)
    @FocusState private var focus: CardKey?
    /// How strongly the grid is drawn while it gives way to the titles of a new choice.
    @State private var shade = 1.0
    @State private var swap: Task<Void, Never>?
    /// New titles fade in only while the page comes in after an opening, never on a later change.
    @State private var fadesNew = true
    /// The ticks in the open list, before it closes.
    @State private var draft: [String]?

    /// How long a new choice's first titles are waited for before the grid fades over anyway (it shows its spinner).
    private static let firstPageWait: Int64 = 2_500
    /// How long the first lines' posters are waited for before the grid fades over, how many lines, and how many at once.
    private static let picturesWait: Duration = .milliseconds(900), pictureLines = 3, picturesAtOnce = 4

    private struct Installed: Equatable {
        let addons, tmdb: Int
    }

    var body: some View {
        let model = app.discover
        let sources = model.sources
        let pager = model.pager
        CardGrid(items: pager?.items ?? [], columns: posterColumnCount(app.settings), places: places, focus: $focus, top: dp(36),
                 seed: pager.map(ObjectIdentifier.init), strength: shade, more: pager.flatMap(readOn)) { item, width in
            PosterCard(item: item, width: width).transition(.opacity)
        } head: {
            VStack(alignment: .leading, spacing: dp(18)) {
                Text(L("tab_discover")).font(MoriviaText.display).foregroundStyle(.white)
                if !model.types.isEmpty {
                    filters(model, sources)
                } else if sources.isEmpty {
                    Text(L("discover_no_sources")).font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary)
                }
            }
            .padding(.bottom, dp(8))
        } foot: {
            if let pager { state(of: pager) }
        }
        .animation(fadesNew ? Soft.eased(railMotion) : nil, value: pager?.items.isEmpty)
        .cardPage(places, $focus)
        .overDialog(picker) { list($0, model, sources) }
        .task(id: Installed(addons: app.addons.revision, tmdb: app.tmdb.revision)) { model.ensure() }
        .onAppear { opened(model) }
        .onChange(of: app.mainTab) { _, now in if now == .discover { opened(model) } }
        .task(id: fadesNew && pager?.items.isEmpty == false) {
            guard fadesNew, pager?.items.isEmpty == false else { return }
            try? await Task.sleep(for: .seconds(railMotion * 2))
            if !Task.isCancelled { fadesNew = false }
        }
    }

    /**
     * Every opening of Discover from the side menu starts on Movies, from the top, with focus on Type. It happens while the
     * page is still drawn unseen, so the old choice is never seen. Coming back from a title or a list is no opening: the page
     * stays as it was left.
     */
    private func opened(_ model: DiscoverModel) {
        swap?.cancel()
        shade = 1
        fadesNew = true
        model.openOnMovies()
        places.page.jump(to: 0)
        places.remember(DiscoverFilter.type.key)
        places.first(DiscoverFilter.type.rawValue, of: DiscoverFilter.row)
        if focus == nil { Task { await takeFocus({ focus != nil }, { focus = DiscoverFilter.type.key }) } }
    }

    /// Reads on; the reading goes on whatever becomes of this page.
    private func readOn(_ pager: DiscoverPager) -> (() async -> Bool)? {
        if pager.ended { return nil }
        return {
            let before = pager.items.count
            if pager.loading { await until { !pager.loading } } else { await Task { await pager.loadMore() }.value }
            return pager.items.count > before
        }
    }

    @ViewBuilder
    private func state(of pager: DiscoverPager) -> some View {
        if pager.loading {
            MoriviaSpinner(size: dp(30)).padding(dp(24)).frame(maxWidth: .infinity)
        } else if pager.items.isEmpty {
            Text(L(pager.failed ? "discover_failed" : "discover_empty")).font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary)
        }
    }

    // MARK: Filters

    private func filters(_ model: DiscoverModel, _ sources: [BrowseSource]) -> some View {
        let genres = model.genreChoices(sources), years = model.yearChoices(sources)
        // A filter grows and shrinks softly as its value changes, so the ones beside it glide along.
        return HStack(spacing: dp(14)) {
            filter(.type, BrowseSource.types(sources).filter(model.types.contains).map { typeLabel($0) }.joined(separator: ", ")) { model.readyTypes() }
            if !genres.isEmpty { filter(.genre, genreValue(model, genres)) }
            if !years.isEmpty { filter(.year, yearValue(model, years)) }
        }
        .animation(Soft.motion(), value: [model.types, model.genres, model.years])
        .focusSection()
    }

    private func filter(_ which: DiscoverFilter, _ value: String, before: @escaping () -> Void = {}) -> some View {
        FilterChip(label: which.name, value: value) {
            before()
            draft = nil
            picker = which
        }
        .card(which.key, $focus)
    }

    private func genreValue(_ model: DiscoverModel, _ genres: [String]) -> String {
        if isAll(model.genres, genres) { return L("discover_all_genres") }
        let picked = genres.filter(model.genres.contains)
        return filterValue(picked.map(genreLabel), "discover_genres_count", picked.count)
    }

    /// Years in a row read as one span.
    private func yearValue(_ model: DiscoverModel, _ years: [String]) -> String {
        if isAll(model.years, years) { return L("discover_all_years") }
        let picked = years.filter(model.years.contains)
        return filterValue(yearSpans(picked), "discover_years_count", picked.count)
    }

    /// Genres Morivia knows are shown in the app's language; any other genre as the add-on names it.
    private func genreLabel(_ genre: String) -> String { TmdbStore.genreNames[genre].map { L($0) } ?? genre }

    // MARK: The lists

    /**
     * A list holds its own ticks while it is open; the grid behind holds still. Each tick readies the new titles. When the list
     * has closed, the grid fades over to them in one step.
     */
    private func list(_ which: DiscoverFilter, _ model: DiscoverModel, _ sources: [BrowseSource]) -> some View {
        let offered: [String], start: [String], label: (String) -> String
        switch which {
        case .type: (offered, start, label) = (BrowseSource.types(sources), model.types, { typeLabel($0) })
        case .genre: (offered, start, label) = (model.genreChoices(sources), model.genres, genreLabel)
        case .year: (offered, start, label) = (model.yearChoices(sources), model.years, { $0 })
        }
        let every: [Choice] = which == .type ? [] : [Choice(id: everyOne, label: L(which == .genre ? "discover_all_genres" : "discover_all_years"))]
        return TickDialog(title: which.name, choices: every + offered.map { Choice(id: $0, label: label($0)) }, start: start,
                          ticked: { chosen, id in id == everyOne ? isAll(chosen, offered) : chosen.contains(id) },
                          toggle: { chosen, id in id == everyOne ? [] : toggled(chosen, id, keepOne: which == .type) }) { chosen in
            draft = chosen
            _ = choice(which, model)
        } onDismiss: {
            let next = choice(which, model)
            draft = nil
            picker = nil
            swapTo(next, model)
        }
    }

    /// What is chosen with the open list's ticks, its titles being readied.
    private func choice(_ which: DiscoverFilter, _ model: DiscoverModel) -> DiscoverChoice {
        model.ready(which == .type ? draft ?? model.types : model.types, which == .genre ? draft ?? model.genres : model.genres,
                    which == .year ? draft ?? model.years : model.years)
    }

    /// The grid fades out, takes the new titles in one step, and fades back in. Their first page and first posters are ready
    /// before it starts.
    private func swapTo(_ choice: DiscoverChoice, _ model: DiscoverModel) {
        if model.isShown(choice) { return model.show(choice) }
        swap?.cancel()
        swap = Task {
            if let pager = choice.pager {
                await until(Self.firstPageWait) { !pager.items.isEmpty || pager.ended }
                let posters = pager.items.prefix(posterColumnCount(app.settings) * Self.pictureLines).compactMap { app.settings.posterFor($0.id) ?? $0.poster }
                _ = await withTimeout(Self.picturesWait) { await PictureCache.shared.ready(posters, atOnce: Self.picturesAtOnce) }
            }
            if Task.isCancelled { return }
            await moving(Soft.eased(railMotion)) { shade = 0 }
            if Task.isCancelled { return }
            atOnce { model.show(choice) }
            places.page.jump(to: 0)
            await Frames.next(2)
            if Task.isCancelled { return }
            await moving(Soft.eased(railMotion)) { shade = 1 }
        }
    }
}
