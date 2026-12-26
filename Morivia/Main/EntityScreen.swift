import SwiftUI
import Observation

/// A page about someone or some company behind titles.
enum EntityPage: Equatable {
    case person(id: Int, name: String)
    case company(id: Int, name: String, network: Bool)
}

/**
 * The way through title and entity pages, so Back returns the way you came. Each visit has its own number: a page
 * returned to keeps its place, a page opened anew starts at the top. The port of `Trail`; the title page itself is
 * still shown by [DetailModel], which here always holds just the one title on show.
 */
@MainActor @Observable
final class Trail {
    private struct Step {
        let title: MetaPreview?
        let entity: EntityPage?
        let visit: Int
    }

    private(set) var entity: EntityPage?
    private(set) var visit = 0
    @ObservationIgnored private var visits = 0
    @ObservationIgnored private var steps: [Step] = []
    @ObservationIgnored private let detail: DetailModel

    init(detail: DetailModel) { self.detail = detail }

    private var outside: Bool { detail.item == nil && entity == nil }

    private func leaving() {
        if outside {
            steps.removeAll()
        } else {
            steps.append(Step(title: detail.item, entity: entity, visit: visit))
        }
        visits += 1
        visit = visits
    }

    func openTitle(_ title: MetaPreview) {
        leaving()
        entity = nil
        detail.open(title)
    }

    func openEntity(_ page: EntityPage) {
        leaving()
        detail.close()
        entity = page
    }

    func back() {
        let step: Step? = steps.popLast()
        entity = step?.entity
        if let step {
            visit = step.visit
        } else {
            visits += 1
            visit = visits
        }
        if let title = step?.title { detail.open(title) } else { detail.close() }
    }

    func clear() {
        steps.removeAll()
        entity = nil
        detail.close()
    }
}

/// A person's page, or a company's or network's titles. The port of `EntityScreen`.
struct EntityScreen: View {
    let page: EntityPage
    @Environment(AppModel.self) private var app
    @Environment(\.moriviaSurfaces) private var surfaces

    var body: some View {
        ZStack(alignment: .topLeading) {
            surfaces.background.ignoresSafeArea()
            switch page {
            case .person(let id, let name): PersonPage(id: id, name: name, visit: app.trail.visit, key: "\(id)|\(app.tmdb.revision)")
            case .company(let id, let name, let network): CompanyPage(id: id, name: name, network: network, visit: app.trail.visit)
            }
        }
        .ignoresSafeArea()
        .onExitCommand { ScreenLeave.shared.run { app.trail.back() } }
    }
}

/// What was fetched, and how each visit was left, stay for the way back.
@MainActor
private enum EntityMemory {
    static var people: [String: TmdbPersonPage] = [:]
    static var pagers: [String: CatalogPager] = [:]
    static var cards: [Int: CardKey] = [:]
    /// The films or series picked on a visit, and the order picked.
    static var kinds: [Int: String] = [:]
    static var sorts: [Int: String] = [:]
}

/// The buttons and choices over the titles: with focus on one the page shows from its very top.
private enum EntitySpot: String {
    case more, back, all, movie, series, popular, top, recent

    var key: CardKey { CardKey(row: PagePlaces.hero, card: rawValue) }
}

/// Where the cards of a visit were left; the first titles, while they fit on the screen with the top, move nothing.
@MainActor
private func entityPlaces(_ visit: Int) -> PagePlaces {
    let places = PagePlaces(start: EntityMemory.cards[visit])
    places.staysAtTop = true
    return places
}

private let entityTop = dp(40), entitySide = dp(64)

// MARK: - Person

private struct PersonPage: View {
    let id: Int
    let name: String
    let visit: Int
    /// What the person is remembered by: asked for anew once TMDB is set up otherwise.
    let key: String
    @Environment(AppModel.self) private var app
    @Environment(\.moriviaSurfaces) private var surfaces
    @State private var person: TmdbPersonPage?
    @State private var failed = false
    @State private var reading = false
    /// Films and series apart, when the person has both.
    @State private var kind: String
    /// How far what was fetched has come up, once it is there.
    @State private var light: Double
    @State private var places: PagePlaces
    @FocusState private var focus: CardKey?

    init(id: Int, name: String, visit: Int, key: String) {
        self.id = id
        self.name = name
        self.visit = visit
        self.key = key
        let known: TmdbPersonPage? = EntityMemory.people[key]
        _person = State(initialValue: known)
        _light = State(initialValue: known == nil ? 0 : 1)
        _kind = State(initialValue: EntityMemory.kinds[visit] ?? "")
        _places = State(initialValue: entityPlaces(visit))
    }

    /// A person's films and series can share a number; type and number together are one title's own.
    private struct Title: Identifiable {
        let item: MetaPreview
        var id: String { item.type + "/" + item.id }
    }

    var body: some View {
        let all: [MetaPreview] = person?.titles ?? []
        let titles: [Title] = all.filter { kind.isEmpty || $0.type == kind }.map { Title(item: $0) }
        let both: Bool = all.contains { $0.type == "movie" } && all.contains { $0.type == "series" }
        CardGrid(items: titles, columns: posterColumnCount(app.settings), places: places, focus: $focus, top: entityTop, side: entitySide,
                 strength: light) { title, width in
            PosterCard(item: title.item, width: width)
        } head: {
            VStack(alignment: .leading, spacing: dp(22)) {
                top
                if both { kinds.fadedWhole(light) }
            }
        } foot: {
            EmptyView()
        }
        .overlay(alignment: .top) {
            // While the page is on its way, where the titles come.
            if person == nil && !failed { MoriviaSpinner(size: dp(30)).padding(.top, entityTop + dp(255 + 22 + 24)).transition(.opacity) }
        }
        .restingSpot(home(titles) == nil)
        .cardPage(places, $focus)
        .onChange(of: focus) { _, now in if let now { EntityMemory.cards[visit] = now } }
        .onChange(of: kind) { _, now in EntityMemory.kinds[visit] = now }
        .overDialog(when: reading) { BiographyDialog(name: shownName, text: person?.biography ?? "") { reading = false } }
        .task(id: key) { await load() }
    }

    /// What takes focus first: the button under the person's facts, or without a biography the first title.
    private func home(_ titles: [Title]) -> CardKey? {
        if person?.biography != nil { return EntitySpot.more.key }
        if failed { return EntitySpot.back.key }
        return titles.first.map { CardKey(row: gridRow, card: $0.id) }
    }

    private var shownName: String { person.map { $0.name.isEmpty ? name : $0.name } ?? name }

    private var top: some View {
        HStack(alignment: .top, spacing: dp(28)) {
            // While loading, the picture's place is kept, so the name does not move when it arrives.
            if person?.photo != nil || (person == nil && !failed) {
                ZStack { if let photo = person?.photo { CachedPicture(url: photo).opacity(light) } }
                    .frame(width: dp(170), height: dp(255))
                    .background(surfaces.cardRest)
                    .clipShape(RoundedRectangle(cornerRadius: dp(14)))
            }
            VStack(alignment: .leading, spacing: 0) {
                Text(shownName).font(MoriviaText.display).foregroundStyle(.white)
                about.fadedWhole(light)
            }
            .frame(width: dp(640), alignment: .leading)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .focusSection()
    }

    @ViewBuilder
    private var about: some View {
        let facts: [String] = [formatDay(person?.born), person?.birthplace].compactMap { $0 }
        VStack(alignment: .leading, spacing: 0) {
            if !facts.isEmpty {
                Text(joinFacts(facts)).font(MoriviaText.small).foregroundStyle(MoriviaColors.textTertiary).padding(.top, dp(8))
            }
            if let biography = person?.biography {
                Text(ownDirection(biography))
                    .font(MoriviaText.body)
                    .lineSpacing(dp(3))
                    .foregroundStyle(MoriviaColors.textSecondary)
                    .lineLimit(6)
                    .padding(.top, dp(12))
                CapsuleButton(L("detail_more")) { reading = true }.card(EntitySpot.more.key, $focus).padding(.top, dp(16))
            } else if failed {
                Text(L("entity_failed")).font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary).padding(.top, dp(12))
                CapsuleButton(L("entity_back")) { ScreenLeave.shared.run { app.trail.back() } }.card(EntitySpot.back.key, $focus).padding(.top, dp(16))
            }
        }
    }

    private var kinds: some View {
        HStack(spacing: dp(10)) {
            SelectChip(text: L("streams_all"), selected: kind.isEmpty) { kind = "" }.card(EntitySpot.all.key, $focus)
            SelectChip(text: typeLabel("movie"), selected: kind == "movie") { kind = "movie" }.card(EntitySpot.movie.key, $focus)
            SelectChip(text: typeLabel("series"), selected: kind == "series") { kind = "series" }.card(EntitySpot.series.key, $focus)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .focusSection()
        .defaultFocus($focus, EntitySpot.all.key, priority: .userInitiated)
    }

    private func load() async {
        if let known = EntityMemory.people[key] {
            person = known
            light = 1
        } else {
            person = nil
            failed = false
            light = 0
            let found: TmdbPersonPage? = await app.tmdb.personPage(id)
            if Task.isCancelled { return }
            EntityMemory.people[key] = found
            person = found
            failed = found == nil
            // What is fetched after the page has opened comes up gently instead of appearing all at once.
            await Frames.next()
            withAnimation(Soft.motion()) { light = 1 }
        }
        places.home = home((person?.titles ?? []).filter { kind.isEmpty || $0.type == kind }.map { Title(item: $0) })
        if let goal = places.last ?? places.home { await takeFocus({ focus != nil }, { focus = goal }) }
    }
}

/// The whole biography, to read through.
private struct BiographyDialog: View {
    let name: String
    let text: String
    let onDismiss: () -> Void
    @FocusState private var close: Bool

    var body: some View {
        MoriviaDialog(width: dp(680), spacing: 0, onDismiss: onDismiss) {
            Text(name).font(MoriviaText.title).foregroundStyle(.white)
            ScrollArea(most: dp(300)) {
                Text(ownDirection(text)).font(MoriviaText.body).lineSpacing(dp(4)).foregroundStyle(MoriviaColors.textSecondary)
            }
            .padding(.top, dp(14))
            ClosingButton(L("addons_close"), action: onDismiss).focused($close).padding(.top, dp(22))
        }
        .onAppear { close = true }
    }
}

// MARK: - Company or network

private struct CompanyPage: View {
    let id: Int
    let name: String
    let network: Bool
    let visit: Int
    @Environment(AppModel.self) private var app
    @State private var type: String
    @State private var sort: String
    @State private var places: PagePlaces
    @State private var shown = ShownPager()
    @FocusState private var focus: CardKey?

    init(id: Int, name: String, network: Bool, visit: Int) {
        self.id = id
        self.name = name
        self.network = network
        self.visit = visit
        _type = State(initialValue: EntityMemory.kinds[visit] ?? (network ? "series" : "movie"))
        _sort = State(initialValue: EntityMemory.sorts[visit] ?? "popular")
        let places = entityPlaces(visit)
        places.home = (network ? EntitySpot.popular : EntitySpot.movie).key
        _places = State(initialValue: places)
    }

    private var key: String { "\(network)/\(id)/\(type)/\(sort)/\(app.tmdb.revision)" }

    var body: some View {
        let pager: CatalogPager = shown.pager(key, make)
        CardGrid(items: pager.items, columns: posterColumnCount(app.settings), places: places, focus: $focus, top: entityTop, side: entitySide,
                 seed: ObjectIdentifier(pager), more: readOn(pager)) { item, width in
            PosterCard(item: item, width: width).transition(.opacity)
        } head: {
            VStack(alignment: .leading, spacing: dp(18)) {
                Text(name).font(MoriviaText.display).foregroundStyle(.white)
                choices
            }
            .padding(.bottom, dp(8))
        } foot: {
            if pager.loading {
                MoriviaSpinner(size: dp(30)).frame(maxWidth: .infinity).padding(dp(24))
            } else if pager.items.isEmpty && pager.ended {
                Text(L(pager.failed ? "entity_failed" : "discover_empty")).font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary)
            }
        }
        .cardPage(places, $focus, opens: true)
        .onChange(of: focus) { _, now in if let now { EntityMemory.cards[visit] = now } }
        .onChange(of: type) { _, now in EntityMemory.kinds[visit] = now }
        .onChange(of: sort) { _, now in EntityMemory.sorts[visit] = now }
        .task(id: key) { if pager.items.isEmpty { await pager.loadMore() } }
    }

    private var choices: some View {
        HStack(spacing: dp(10)) {
            // A network only broadcasts series.
            if !network {
                SelectChip(text: typeLabel("movie"), selected: type == "movie") { type = "movie" }.card(EntitySpot.movie.key, $focus)
                SelectChip(text: typeLabel("series"), selected: type == "series") { type = "series" }.card(EntitySpot.series.key, $focus)
                    .padding(.trailing, dp(34))
            }
            SelectChip(text: L("entity_popular"), selected: sort == "popular") { sort = "popular" }.card(EntitySpot.popular.key, $focus)
            SelectChip(text: L("entity_top"), selected: sort == "top_rated") { sort = "top_rated" }.card(EntitySpot.top.key, $focus)
            SelectChip(text: L("entity_recent"), selected: sort == "recent") { sort = "recent" }.card(EntitySpot.recent.key, $focus)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .focusSection()
        .defaultFocus($focus, (network ? EntitySpot.popular : EntitySpot.movie).key, priority: .userInitiated)
    }

    private func make() -> CatalogPager {
        let source: Addon = app.tmdb.source
        let listed: AddonCatalog? = source.catalogs.first { $0.type == type && $0.id == sort }
        return CatalogPager(addon: source, catalog: listed ?? AddonCatalog(type: type, id: sort, name: "", extras: []),
                            extras: [(network ? "network" : "company", String(id))], store: app.addons)
    }

    private func readOn(_ pager: CatalogPager) -> (() async -> Bool)? {
        if pager.ended || pager.items.isEmpty { return nil }
        return {
            let before: Int = pager.items.count
            await pager.loadMore()
            return pager.items.count > before
        }
    }
}

/// The list a company's page shows for its choices, kept for the next visit. One that failed to load is asked for again the
/// next time it is chosen instead of showing the failure for good.
@MainActor
private final class ShownPager {
    private var key = ""
    private var pager: CatalogPager?

    func pager(_ wanted: String, _ make: () -> CatalogPager) -> CatalogPager {
        if let pager, key == wanted { return pager }
        var found: CatalogPager? = EntityMemory.pagers[wanted]
        if let known = found, known.failed, known.items.isEmpty { found = nil }
        let shown: CatalogPager = found ?? make()
        EntityMemory.pagers[wanted] = shown
        key = wanted
        pager = shown
        return shown
    }
}
