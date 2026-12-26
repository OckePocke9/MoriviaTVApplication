import SwiftUI

/// The name of Morivia's own library; a name, so it is not translated.
let moriviaLibrary = "Morivia"

/**
 * The Library tab: the profile's Library Source while that is connected, else the next connected service, else Morivia's own.
 * With a service connected, the mark under the title opens the list of libraries.
 */
struct LibraryScreen: View {
    @Environment(AppModel.self) private var app
    @Environment(\.moriviaSurfaces) private var surfaces
    @State private var choosing = false
    @State private var picked: String?
    /// How strongly a veil of the page's own colour lies over it while it changes library.
    @State private var veil = 0.0

    var body: some View {
        let services = app.libraryServices
        let connected = Set(services.keys)
        let source = libraryShownSource(app.sources.library, connected)
        let onSwitch: (() -> Void)? = connected.isEmpty ? nil : { choosing = true }
        ZStack {
            Group {
                if let service = services[source] {
                    ServiceLists(service: service, source: source, onSwitch: onSwitch)
                } else {
                    LibraryBody(listKey: moriviaLibrary, titles: app.history.library, dated: true, failed: false, emptyKey: "library_empty",
                                source: source, sourceName: moriviaLibrary, onSwitch: onSwitch)
                }
            }
            // Each library is a page of its own: another one opens as the page does.
            .id(source)
            surfaces.background.ignoresSafeArea().opacity(veil).allowsHitTesting(false)
        }
        .overDialog(when: choosing) { libraries(services, connected, source) }
    }

    private func libraries(_ services: [String: TrackSource], _ connected: Set<String>, _ source: String) -> some View {
        let name: (String) -> String = { services[$0]?.label ?? moriviaLibrary }
        return TickDialog(title: L("tab_library"), choices: libraryChoices(connected).map { Choice(id: $0, label: name($0)) }, start: [source],
                          ticked: { $0.contains($1) }, toggle: { [$1] }, closeOnPick: true,
                          card: { LibraryCard(source: $0, name: name($0)) }) { chosen in
            picked = chosen.first
        } onDismiss: {
            // What was picked is changed to once the list has gone.
            choosing = false
            if let picked, picked != source { change(to: picked) }
            picked = nil
        }
    }

    /// The page fades under the veil, the other library comes, and the veil fades away.
    private func change(to next: String) {
        Task {
            await Frames.next(2)
            await moving(Soft.eased(railMotion)) { veil = 1 }
            app.sources.changeLibrary(next)
            await Frames.next(2)
            await moving(Soft.eased(railMotion)) { veil = 0 }
        }
    }
}

/// A service's own chips beside the mark: which of its lists shows, and managing them.
struct LibraryListChips {
    let name: String
    let onChoose: () -> Void
    let onManage: () -> Void
}

private enum LibraryPicker: Equatable { case type, genre, year, sort }

/// The chips over the titles.
private enum LibrarySpot: String {
    case source, list, manage
    case type, genre, year, sort, seen

    static let sources = "sources", filters = "filters"
    var key: CardKey {
        switch self {
        case .source, .list, .manage: return CardKey(row: Self.sources, card: rawValue)
        default: return CardKey(row: Self.filters, card: rawValue)
        }
    }
}

/**
 * The Library page, for Morivia's own library and a tracking service's list alike: whose library and which list; Type, Genre and
 * Year, how sorted, and watched or not; then the titles as a grid that moves as See all does. The grid holds still while a list of
 * choices is open, and fades over to the new titles once it has closed.
 */
struct LibraryBody: View {
    /// Changes when another list is shown.
    let listKey: String
    /// The titles, as the library keeps them; nil while they are read.
    let titles: [SavedTitle]?
    /// The titles know when each was saved.
    let dated: Bool
    let failed: Bool
    let emptyKey: String
    let source: String
    let sourceName: String
    var lists: LibraryListChips? = nil
    /// OK on the mark opens the list of libraries; nil when there is only Morivia's own.
    let onSwitch: (() -> Void)?
    @Environment(AppModel.self) private var app
    @State private var view = LibraryView()
    @State private var shown: [MetaPreview]?
    /// The list the shown titles are of: another one holds still until its titles have come.
    @State private var shownKey: String?
    /// Where a change on its way leaves the page, so a second press goes on from there.
    @State private var target: LibraryView?
    @State private var swap: Task<Void, Never>?
    @State private var shade = 0.0
    /// Which fade over is under way: a newer one takes over from it.
    @State private var fades = 0
    /// Raised after a change, to take in what came meanwhile.
    @State private var rounds = 0
    @State private var picker: LibraryPicker?
    /// The ticks in the open list, before it closes.
    @State private var draft: [String]?
    @State private var places = PagePlaces()
    @FocusState private var focus: CardKey?

    /// Where an opening from the side menu puts focus: the library's mark, or Type where it cannot be chosen.
    private var start: CardKey { onSwitch == nil ? LibrarySpot.type.key : LibrarySpot.source.key }

    /// What the shown titles are worked out from.
    private struct Basis: Equatable {
        let titles: [SavedTitle]?
        let watched: Int
        let round: Int
    }

    var body: some View {
        let known = titles ?? []
        CardGrid(items: shown ?? [], columns: posterColumnCount(app.settings), places: places, focus: $focus, top: dp(36),
                 // The spinner and a note are not titles: they never fade with them.
                 strength: shown == nil ? 1 : shade) { item, width in
            PosterCard(item: item, width: width)
        } head: {
            VStack(alignment: .leading, spacing: 0) {
                Text(L("tab_library")).font(MoriviaText.display).foregroundStyle(.white)
                sources.padding(.top, dp(16))
                filters(known).padding(.top, dp(14))
            }
        } foot: {
            state
        }
        .neighbourTakesOver((shown ?? []).map(\.id), row: gridRow, otherwise: LibrarySpot.type.key, $focus)
        .cardPage(places, $focus)
        .overDialog(picker) { list($0, known) }
        .task(id: Basis(titles: titles, watched: view.seen == .any ? 0 : app.history.watchedChanges, round: rounds)) { await read() }
        .onAppear(perform: opened)
        .onChange(of: app.mainTab) { _, now in if now == .library { opened() } }
    }

    @ViewBuilder
    private var state: some View {
        if failed {
            note("tracking_sync_failed")
        } else if let shown {
            if shown.isEmpty { note(emptyKey).padding(.top, dp(8)) }
        } else {
            MoriviaSpinner(size: dp(28)).padding(.top, dp(120)).frame(maxWidth: .infinity)
        }
    }

    private func note(_ key: String) -> some View { Text(L(key)).font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary) }

    /**
     * Every opening from the side menu shows all types, from the top, with focus on the library's mark. It happens while the page is
     * still drawn unseen. Coming back from a title is no opening: the page stays as it was left.
     */
    private func opened() {
        if !view.types.isEmpty {
            swap?.cancel()
            swap = nil
            target = nil
            fades += 1
            view.types = []
            shade = 1
            Task { await work() }
        }
        places.page.jump(to: 0)
        places.home = start
        places.remember(start)
        places.first(onSwitch == nil ? LibrarySpot.list.rawValue : LibrarySpot.source.rawValue, of: LibrarySpot.sources)
        places.first(LibrarySpot.type.rawValue, of: LibrarySpot.filters)
        if focus == nil { Task { await takeFocus({ focus != nil }, { focus = start }) } }
    }

    // MARK: What is shown

    /// The titles came or changed, or what is watched did.
    private func read() async {
        guard let titles else {
            shown = nil
            shade = 0
            return
        }
        let kept = view.pruned(for: titles)
        if shown != nil, shownKey != listKey {
            swap?.cancel()
            swap = nil
            target = nil
            await fade(to: kept)
            return
        }
        if swap != nil { return }
        shownKey = listKey
        if kept != view { view = kept }
        await work()
        if Task.isCancelled || swap != nil { return }
        if shade < 1 { await moving(Soft.eased(railMotion)) { shade = 1 } }
    }

    private func work() async {
        let made = await sorted(view)
        if !Task.isCancelled && swap == nil && made != shown { shown = made }
    }

    /// The titles as [view] has them, worked out away from the screen's own thread.
    private func sorted(_ view: LibraryView) async -> [MetaPreview]? {
        guard let titles else { return nil }
        let dated = dated, history = app.history
        let watched: Set<String> = view.seen == .any ? [] : Set(titles.map(\.title.id).filter(history.isWatched))
        return await Task.detached(priority: .userInitiated) { view.shown(titles, dated: dated, watched: watched) }.value
    }

    /// The grid fades over to the titles of [next].
    private func change(to next: LibraryView) {
        if titles == nil || next == (target ?? view) { return }
        target = next
        swap?.cancel()
        swap = Task {
            await fade(to: next)
            if Task.isCancelled { return }
            swap = nil
            target = nil
            rounds += 1
        }
    }

    /// The grid fades out, takes the new titles in one step, and fades back in.
    private func fade(to next: LibraryView) async {
        fades += 1
        let mine = fades
        let over = { Task.isCancelled || mine != fades }
        let ready = await sorted(next)
        await Frames.next(2)
        if over() { return }
        await moving(Soft.eased(railMotion)) { shade = 0 }
        if over() { return }
        atOnce {
            view = next
            shown = ready
            shownKey = listKey
        }
        places.page.jump(to: 0)
        await Frames.next(2)
        if over() { return }
        await moving(Soft.eased(railMotion)) { shade = 1 }
    }

    // MARK: Chips

    /// Whose library, and beside it which of its lists and Manage lists, where the library has them.
    private var sources: some View {
        HStack(spacing: dp(14)) {
            if let onSwitch {
                FocusButton(action: onSwitch) { focused in LibraryCard(source: source, name: sourceName, opens: true, focused: focused) }
                    .card(LibrarySpot.source.key, $focus)
            } else {
                LibraryCard(source: source, name: sourceName)
            }
            if let lists {
                SelectChip(text: lists.name, selected: false, opensList: true, action: lists.onChoose).card(LibrarySpot.list.key, $focus)
                SelectChip(text: L("lists_manage"), selected: false, action: lists.onManage).card(LibrarySpot.manage.key, $focus)
            }
        }
        .focusSection()
    }

    /// One line, which moves sideways should a language make it longer than the screen.
    private func filters(_ known: [SavedTitle]) -> some View {
        let genres = LibraryView.genres(of: known, view.types).filter(view.genres.contains)
        let years = LibraryView.years(of: known, view.types).filter(view.years.contains)
        return ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: dp(14)) {
                filter(.type, "discover_type", .type, value: LibraryView.allTypes(view.types) ? L("streams_all")
                    : LibraryView.kinds.filter(view.types.contains).map { typeLabel($0) }.joined(separator: ", "))
                filter(.genre, "discover_genre", .genre, value: genres.isEmpty || isAll(view.genres, LibraryView.genres(of: known, view.types))
                    ? L("discover_all_genres") : filterValue(genres, "discover_genres_count", genres.count))
                filter(.year, "discover_year", .year, value: years.isEmpty || isAll(view.years, LibraryView.years(of: known, view.types))
                    ? L("discover_all_years") : filterValue(yearSpans(years), "discover_years_count", years.count))
                SelectChip(text: L(view.sort.labelKey), selected: false) { picker = .sort }.card(LibrarySpot.sort.key, $focus)
                SelectChip(text: L(view.seen.labelKey), selected: view.seen != .any) {
                    var next = target ?? view
                    next.seen = next.seen.next
                    change(to: next)
                }
                .card(LibrarySpot.seen.key, $focus)
            }
            .animation(Soft.motion(), value: view)
        }
        .scrollClipDisabled()
        .focusSection()
    }

    private func filter(_ spot: LibrarySpot, _ name: String, _ opens: LibraryPicker, value: String) -> some View {
        FilterChip(label: L(name), value: value) {
            draft = nil
            picker = opens
        }
        .card(spot.key, $focus)
    }

    // MARK: The lists

    @ViewBuilder
    private func list(_ which: LibraryPicker, _ known: [SavedTitle]) -> some View {
        switch which {
        case .type:
            let kinds = LibraryView.kinds(of: known)
            ticks(which, "discover_type", kinds.map { Choice(id: $0, label: typeLabel($0)) } + [Choice(id: everyOne, label: L("streams_all"))],
                  view.types, kinds)
        case .genre:
            let genres = LibraryView.genres(of: known, view.types)
            ticks(which, "discover_genre", [Choice(id: everyOne, label: L("discover_all_genres"))] + genres.map { Choice(id: $0, label: $0) },
                  view.genres, genres)
        case .year:
            let years = LibraryView.years(of: known, view.types)
            ticks(which, "discover_year", [Choice(id: everyOne, label: L("discover_all_years"))] + years.map { Choice(id: $0, label: $0) },
                  view.years, years)
        case .sort:
            ChoiceDialog(title: L("library_sort"), choices: LibrarySort.allCases.map { Choice(id: $0.rawValue, label: L($0.labelKey)) },
                         selected: view.sort.rawValue, onDismiss: { picker = nil }) { id in
                picker = nil
                var next = target ?? view
                next.sort = LibrarySort(rawValue: id) ?? next.sort
                change(to: next)
            }
        }
    }

    /// Any number can be ticked; the page takes them once the list has closed.
    private func ticks(_ which: LibraryPicker, _ title: String, _ choices: [Choice], _ start: [String], _ offered: [String]) -> some View {
        TickDialog(title: L(title), choices: choices, start: start,
                   ticked: { chosen, id in id == everyOne ? isAll(chosen, offered) : chosen.contains(id) },
                   toggle: { chosen, id in id == everyOne ? [] : toggled(chosen, id, keepOne: false) }) { draft = $0 } onDismiss: {
            var next = target ?? view
            if let draft {
                switch which {
                case .type: next.types = draft
                case .genre: next.genres = draft
                case .year: next.years = draft
                case .sort: break
                }
            }
            draft = nil
            picker = nil
            change(to: next)
        }
    }
}

/**
 * A library's card: its logo, as its maker gives it, and its name, in the service's own colours (never Morivia's theme). Where it
 * [opens] the list of libraries, focus gives it a white edge and a small lift, never a change to the logo.
 */
struct LibraryCard: View {
    let source: String
    let name: String
    var opens = false
    var focused = false

    private var mark: ServiceMark {
        switch source {
        case TrackingSources.trakt: return .trakt
        case TrackingSources.simkl: return .simkl
        case TrackingSources.mdblist: return .mdblist
        default: return .morivia
        }
    }

    /// Simkl's own colour is near black: a soft light edge keeps its card in sight on the dark page.
    private var look: (fill: Color, edge: Color) {
        switch source {
        case TrackingSources.simkl: return (Color(hex: 0x0C0F11), Color.white.opacity(0.2))
        case TrackingSources.trakt, TrackingSources.mdblist: return (mark.color, .clear)
        default: return (mark.tile ?? .black, mark.color)
        }
    }

    var body: some View {
        HStack(spacing: 0) {
            ServiceBadge(mark: mark, size: dp(32), corner: dp(8))
            Text(name).font(MoriviaText.body).foregroundStyle(.white).lineLimit(1).padding(.leading, dp(12))
            if opens { MoriviaIcon(MoriviaIcons.chevronDown, size: dp(20)).foregroundStyle(.white).padding(.leading, dp(8)) }
        }
        .padding(.leading, dp(8))
        .padding(.trailing, dp(22))
        .frame(height: dp(44))
        .background(Capsule().fill(look.fill))
        .overlay(Capsule().strokeBorder(look.edge, lineWidth: dp(1)))
        .overlay(Capsule().strokeBorder(Color.white.opacity(focused ? 1 : 0), lineWidth: dp(3)))
        .scaleEffect(focused ? 1.05 : 1)
    }
}
