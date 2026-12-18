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

    private func show(_ title: MetaPreview) {
        detail.clear()
        detail.openTitle(title)
    }

    func openTitle(_ title: MetaPreview) {
        leaving()
        entity = nil
        show(title)
    }

    func openEntity(_ page: EntityPage) {
        leaving()
        detail.clear()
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
        if let title = step?.title { show(title) } else { detail.clear() }
    }

    func clear() {
        steps.removeAll()
        entity = nil
        detail.clear()
    }
}

/// A person's page, or a company's or network's titles. The port of `EntityScreen`.
struct EntityScreen: View {
    let page: EntityPage
    @Environment(\.moriviaSurfaces) private var surfaces

    var body: some View {
        ZStack(alignment: .topLeading) {
            surfaces.background.ignoresSafeArea()
            switch page {
            case .person(let id, let name): PersonPage(id: id, name: name)
            case .company(let id, let name, let network): CompanyPage(id: id, name: name, network: network)
            }
        }
    }
}

/// What was fetched, and which card had focus on each visit, stay for the way back.
@MainActor
private enum EntityMemory {
    static var people: [String: TmdbPersonPage] = [:]
    static var pagers: [String: CatalogPager] = [:]
    static var focus: [Int: String] = [:]
}

// MARK: - Person

private struct PersonPage: View {
    let id: Int
    let name: String
    @Environment(AppModel.self) private var app
    @Environment(\.moriviaSurfaces) private var surfaces
    @State private var person: TmdbPersonPage?
    @State private var failed = false
    @State private var reading = false
    /// Films and series apart, when the person has both.
    @State private var kind = ""
    @FocusState private var focus: String?

    var body: some View {
        let settings = app.settings
        let columns: Int = posterColumnCount(settings)
        let shown: TmdbPersonPage? = person
        let all: [MetaPreview] = shown?.titles ?? []
        let titles: [MetaPreview] = all.filter { kind.isEmpty || $0.type == kind }
        let kinds: [String] = all.map(\.type).distinct { $0 }
        GeometryReader { geo in
            let width: CGFloat = posterGridCardWidth(total: geo.size.width, columns: columns, sidePadding: dp(64))
            ScrollView(.vertical) {
                LazyVStack(alignment: .leading, spacing: dp(22)) {
                    header(shown)
                    if shown == nil && !failed {
                        MoriviaSpinner(size: dp(30)).frame(maxWidth: .infinity).padding(dp(24))
                    }
                    if kinds.contains("movie") && kinds.contains("series") {
                        HStack(spacing: dp(10)) {
                            SelectChip(text: L("streams_all"), selected: kind.isEmpty) { kind = "" }
                            SelectChip(text: typeLabel("movie"), selected: kind == "movie") { kind = "movie" }
                            SelectChip(text: typeLabel("series"), selected: kind == "series") { kind = "series" }
                        }
                        .focusSection()
                    }
                    if shown != nil {
                        LazyVGrid(columns: posterGridColumns(settings), alignment: .leading, spacing: dp(22)) {
                            ForEach(titles, id: \.listKey) { title in
                                let key: String = "title|" + title.listKey
                                PosterCard(item: title, width: width, onFocused: { EntityMemory.focus[app.trail.visit] = key }) {
                                    app.openTitle(title)
                                }
                                .focused($focus, equals: key)
                            }
                        }
                    }
                }
                .padding(.horizontal, dp(64))
                .padding(.top, dp(40))
                .padding(.bottom, dp(48))
            }
            .scrollClipDisabled()
        }
        .overlay {
            if reading, let shown, let biography = shown.biography {
                BiographyDialog(name: shown.name, text: biography) { reading = false }
            }
        }
        .onExitCommand(perform: reading ? nil : { app.trail.back() })
        .task(id: "\(id)|\(app.tmdb.revision)") { await load() }
    }

    @ViewBuilder
    private func header(_ shown: TmdbPersonPage?) -> some View {
        HStack(alignment: .top, spacing: dp(28)) {
            // While loading, the picture's place is kept, so the name does not move when it arrives.
            if shown?.photo != nil || (shown == nil && !failed) {
                ZStack {
                    RoundedRectangle(cornerRadius: dp(14)).fill(surfaces.cardRest)
                    if let photo = shown?.photo { CachedPicture(url: photo) }
                }
                .frame(width: dp(170), height: dp(255))
                .clipShape(RoundedRectangle(cornerRadius: dp(14)))
            }
            VStack(alignment: .leading, spacing: 0) {
                Text(displayName(shown)).font(MoriviaText.display).foregroundStyle(.white)
                details(shown)
            }
            .frame(width: dp(640), alignment: .leading)
        }
        .focusSection()
    }

    @ViewBuilder
    private func details(_ shown: TmdbPersonPage?) -> some View {
        let born: String? = shown?.born
        let bornDay: String? = born.flatMap { mediumDay($0) }
        let birthplace: String? = shown?.birthplace
        let facts: [String] = [bornDay, birthplace].compactMap { $0 }
        if !facts.isEmpty {
            Spacer().frame(height: dp(8))
            Text(joinFacts(facts)).font(MoriviaText.small).foregroundStyle(MoriviaColors.textTertiary)
        }
        if let biography = shown?.biography {
            Spacer().frame(height: dp(12))
            Text(biography)
                .font(MoriviaText.body)
                .lineSpacing(dp(4))
                .foregroundStyle(MoriviaColors.textSecondary)
                .lineLimit(6)
        }
        if failed {
            Spacer().frame(height: dp(12))
            Text(L("entity_failed")).font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary)
        }
        Spacer().frame(height: dp(16))
        if shown?.biography != nil {
            CapsuleButton(L("detail_more")) { reading = true }
                .focused($focus, equals: "more")
        } else if failed {
            CapsuleButton(L("entity_back")) { app.trail.back() }
                .focused($focus, equals: "back")
        }
    }

    private func displayName(_ shown: TmdbPersonPage?) -> String {
        let fetched: String = shown?.name ?? ""
        return fetched.isEmpty ? name : fetched
    }

    private func load() async {
        let key = "\(id)|\(app.tmdb.revision)"
        let restore: String? = EntityMemory.focus[app.trail.visit]
        if let kept = EntityMemory.people[key] {
            person = kept
        } else {
            person = nil
            failed = false
            let found: TmdbPersonPage? = await app.tmdb.personPage(id)
            guard !Task.isCancelled else { return }
            // What is fetched after the page has opened comes up gently instead of appearing all at once.
            let motion: Animation? = app.settings.reduceMotion ? nil : .easeOut(duration: 0.3)
            withAnimation(motion) {
                if let found {
                    EntityMemory.people[key] = found
                    person = found
                } else {
                    failed = true
                }
            }
        }
        if let restore {
            focus = restore
        } else if person?.biography != nil {
            focus = "more"
        } else if failed {
            focus = "back"
        } else if let first = person?.titles.first {
            // Without a biography the first title takes focus.
            focus = "title|" + first.listKey
        }
    }
}

private extension MetaPreview {
    /// A person's films and series can share a number; type and id together are unique.
    var listKey: String { type + "/" + id }
}

/// "1971-03-02" as the device's own medium date.
private func mediumDay(_ value: String) -> String? {
    let reader = DateFormatter()
    reader.locale = Locale(identifier: "en_US_POSIX")
    reader.dateFormat = "yyyy-MM-dd"
    guard let parsed = reader.date(from: value) else { return nil }
    let writer = DateFormatter()
    writer.locale = Strings.locale
    writer.dateStyle = .medium
    writer.timeStyle = .none
    return writer.string(from: parsed)
}

/// The whole biography, to read through.
private struct BiographyDialog: View {
    let name: String
    let text: String
    let onDismiss: () -> Void
    @FocusState private var close: Bool

    var body: some View {
        MoriviaDialog(width: dp(680), onDismiss: onDismiss) {
            Text(name).font(MoriviaText.title).foregroundStyle(.white)
            ScrollView {
                Text(text)
                    .font(MoriviaText.body)
                    .lineSpacing(dp(4))
                    .foregroundStyle(MoriviaColors.textSecondary)
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
            .frame(maxHeight: dp(300))
            CapsuleButton(L("addons_close"), action: onDismiss).focused($close)
        }
        .onAppear { close = true }
    }
}

// MARK: - Company or network

private struct CompanyPage: View {
    let id: Int
    let name: String
    let network: Bool
    @Environment(AppModel.self) private var app
    @State private var type = ""
    @State private var sort = "popular"
    @State private var pager: CatalogPager?
    @FocusState private var focus: String?

    /// A network only broadcasts series.
    private var shownType: String { type.isEmpty ? (network ? "series" : "movie") : type }

    var body: some View {
        let settings = app.settings
        let columns: Int = posterColumnCount(settings)
        let key = "\(network)/\(id)/\(shownType)/\(sort)/\(app.tmdb.revision)"
        let items: [MetaPreview] = pager?.items ?? []
        GeometryReader { geo in
            let width: CGFloat = posterGridCardWidth(total: geo.size.width, columns: columns, sidePadding: dp(64))
            ScrollView(.vertical) {
                LazyVStack(alignment: .leading, spacing: dp(22)) {
                    VStack(alignment: .leading, spacing: 0) {
                        Text(name).font(MoriviaText.display).foregroundStyle(.white)
                        Spacer().frame(height: dp(18))
                        chips
                        Spacer().frame(height: dp(8))
                    }
                    LazyVGrid(columns: posterGridColumns(settings), alignment: .leading, spacing: dp(22)) {
                        ForEach(Array(items.enumerated()), id: \.element.id) { index, title in
                            let cardKey: String = "title|" + title.id
                            PosterCard(item: title, width: width, onFocused: { EntityMemory.focus[app.trail.visit] = cardKey }) {
                                app.openTitle(title)
                            }
                            .focused($focus, equals: cardKey)
                            .onAppear { if index >= items.count - columns * 2 { more() } }
                        }
                    }
                    footer
                }
                .padding(.horizontal, dp(64))
                .padding(.top, dp(40))
                .padding(.bottom, dp(48))
            }
            .scrollClipDisabled()
        }
        .onExitCommand { app.trail.back() }
        .onAppear {
            if let restore = EntityMemory.focus[app.trail.visit] { focus = restore } else { focus = network ? "popular" : "movie" }
        }
        .task(id: key) {
            let found: CatalogPager = pagerFor(key)
            pager = found
            if found.items.isEmpty { await found.loadMore() }
        }
    }

    private var chips: some View {
        HStack(spacing: dp(10)) {
            if !network {
                SelectChip(text: typeLabel("movie"), selected: shownType == "movie") { type = "movie" }
                    .focused($focus, equals: "movie")
                SelectChip(text: typeLabel("series"), selected: shownType == "series") { type = "series" }
                    .focused($focus, equals: "series")
                Spacer().frame(width: dp(24))
            }
            SelectChip(text: L("entity_popular"), selected: sort == "popular") { sort = "popular" }
                .focused($focus, equals: "popular")
            SelectChip(text: L("entity_top"), selected: sort == "top_rated") { sort = "top_rated" }
            SelectChip(text: L("entity_recent"), selected: sort == "recent") { sort = "recent" }
        }
        .focusSection()
    }

    @ViewBuilder
    private var footer: some View {
        if let pager {
            if pager.loading {
                MoriviaSpinner(size: dp(30)).frame(maxWidth: .infinity).padding(dp(24))
            } else if pager.items.isEmpty && pager.ended {
                Text(L(pager.failed ? "entity_failed" : "discover_empty"))
                    .font(MoriviaText.body)
                    .foregroundStyle(MoriviaColors.textSecondary)
            }
        } else {
            MoriviaSpinner(size: dp(30)).frame(maxWidth: .infinity).padding(dp(24))
        }
    }

    /// The list for these choices; one that failed to load is asked for again instead of showing the failure for good.
    private func pagerFor(_ key: String) -> CatalogPager {
        if let kept = EntityMemory.pagers[key], !(kept.failed && kept.items.isEmpty) { return kept }
        let source: Addon = app.tmdb.source
        let wanted: String = shownType
        let sorting: String = sort
        let listed: AddonCatalog? = source.catalogs.first(where: { $0.type == wanted && $0.id == sorting })
        let catalog: AddonCatalog = listed ?? AddonCatalog(type: wanted, id: sorting, name: "", extras: [])
        let extra: (String, String) = (network ? "network" : "company", String(id))
        let made = CatalogPager(addon: source, catalog: catalog, extras: [extra], store: app.addons)
        EntityMemory.pagers[key] = made
        return made
    }

    private func more() {
        guard let pager, !pager.ended, !pager.loading, !pager.items.isEmpty else { return }
        Task { await pager.loadMore() }
    }
}
