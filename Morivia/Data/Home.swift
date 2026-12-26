import Foundation

/// One fixed choice of a row's catalog, such as its genre.
struct RowExtra: Equatable {
    let name: String
    let value: String
}

/// One row on Home: a catalog of an add-on and its titles, or one of the viewer's collections.
struct HomeRow: Identifiable, Equatable {
    let addon: Addon
    let catalog: AddonCatalog
    var items: [MetaPreview]
    /// Fixed choices for the catalog, such as a genre.
    var extras: [RowExtra] = []
    /// Shown instead of the catalog's name, for example the genre.
    var title: String? = nil
    /// Set when the row is one of the viewer's collections.
    var collectionId: String? = nil
    /// The folder inside the collection that is open; nil for the collection's own catalogs.
    var folderId: String? = nil
    /// Where Back goes from this row's own page: one row, or none.
    private var from: [HomeRow] = []

    init(addon: Addon, catalog: AddonCatalog, items: [MetaPreview], extras: [RowExtra] = [], title: String? = nil,
         collectionId: String? = nil, folderId: String? = nil, parent: HomeRow? = nil) {
        self.addon = addon
        self.catalog = catalog
        self.items = items
        self.extras = extras
        self.title = title
        self.collectionId = collectionId
        self.folderId = folderId
        from = parent.map { [$0] } ?? []
    }

    var parent: HomeRow? { from.first }

    var id: String {
        if let collectionId { return "collection/\(collectionId)" + (folderId.map { "/\($0)" } ?? "") }
        return "\(addon.id)/\(catalog.type)/\(catalog.id)" + extras.map { "/\($0.name)=\($0.value)" }.joined()
    }

    /// The row's name: its own title, or the catalog's name.
    var name: String { title ?? catalog.name }
}

enum HomeState: Equatable {
    case loading, failed, noAddons
    case ready(hero: [MetaPreview], rows: [HomeRow], revision: Int)
}

/// How many titles a catalog row shows; the rest are one click away under "Show all".
let rowTitlesMax = 30
/// The most pages read to fill a row, so a catalog that gives a few titles a page cannot keep the row loading.
private let rowFillPages = 4

extension AddonStore {
    /**
     * The titles for one catalog row: the catalog's first page, and while that holds fewer than [rowTitlesMax] and the
     * add-on can give more ("skip"), the pages after it. A catalog that really has fewer shows what it has.
     */
    func rowTitles(_ addon: Addon, _ catalog: AddonCatalog, extras: [(String, String)] = []) async throws -> [MetaPreview] {
        var items = try await self.catalog(addon, catalog, extras: extras)
        guard catalog.supports("skip") else { return items }
        for _ in 1..<rowFillPages {
            if items.count >= rowTitlesMax { return items }
            let more = (try? await self.catalog(addon, catalog, extras: extras + [("skip", String(items.count))])) ?? []
            let known = Set(items.map(\.id))
            let fresh = more.filter { !known.contains($0.id) }
            if fresh.isEmpty { return items }
            items += fresh
        }
        return items
    }
}

extension AppModel {
    static let heroSize = 10
    /// How often a row that could not be read is asked for again, and the first wait; each wait is that much longer.
    static let homeRowRetries = 10
    static let homeRowRetryMs = 15_000

    func catalogKey(_ addon: Addon, _ catalog: AddonCatalog) -> String { "\(addon.id)/\(catalog.type)/\(catalog.id)" }

    /// What Home can show as rows: the media servers' libraries, then the add-ons' catalogs.
    func homeCatalogs() -> [(Addon, AddonCatalog)] {
        let all: [Addon] = media.sources() + addons.addons
        return all.flatMap { addon in addon.catalogs.filter { !$0.needsInput }.map { (addon, $0) } }
    }

    /// The catalogs Home shows, in the order chosen for them.
    func homeCatalogsShown() -> [(Addon, AddonCatalog)] {
        let hidden = settings.hiddenCatalogs
        return settings.arranged(homeCatalogs()) { catalogKey($0.0, $0.1) }.filter { !hidden.contains(catalogKey($0.0, $0.1)) }
    }

    /// What Home depends on beside the add-ons: the order of the rows, the collections, TMDB's lists and the media servers'
    /// libraries. Home is built again when any of them changes.
    var homeArrangementNow: String {
        [settings.catalogArrangement, collections.signature, String(tmdb.connected), String(media.revision)].joined(separator: "#")
    }

    /// Builds Home from every installed add-on's catalogs, in add-on order. Does nothing if Home is current.
    func loadHome(force: Bool = false) {
        if !force && homeBuilding { return }
        if !force, case .ready = home, homeRevision == addons.revision, homeArrangement == homeArrangementNow { return }
        homeTask?.cancel()
        homeRetry?.cancel()
        if case .ready = home {} else { home = .loading }
        homeBuilding = true
        homeBuild += 1
        let mine = homeBuild
        homeTask = Task { [self] in
            await buildHome()
            if homeBuild == mine { homeBuilding = false }
        }
    }

    /// Stops what Home is reading; the next [loadHome] starts anew.
    func stopHome() {
        homeTask?.cancel()
        homeRetry?.cancel()
        homeBuilding = false
    }

    private func buildHome() async {
        let revision = addons.revision
        let arrangement: String = homeArrangementNow
        let sources = homeCatalogsShown()
        if sources.isEmpty {
            homeRevision = revision
            home = .noAddons
            return
        }
        // Every row is asked for at once; each comes back in its place in the add-on order. One that is nil could not be read.
        let loaded = await homeRows(sources)
        guard !Task.isCancelled else { return }
        var found: [String: HomeRow] = [:]
        // A catalog that could not be read (a slow or busy add-on) is asked for again below instead of staying out.
        var missing: [(Addon, AddonCatalog)] = []
        for (i, source) in sources.enumerated() {
            if let row = loaded[i] {
                if !row.items.isEmpty { found[catalogKey(source.0, source.1)] = row }
            } else {
                missing.append(source)
            }
        }
        let rows = sources.compactMap { found[catalogKey($0.0, $0.1)] }
        homeArrangement = arrangement
        homeRevision = revision
        // Collections go above or below the add-on rows, from every catalog (hidden ones too). A snapshot, so a collection
        // deleted meanwhile cannot break the split.
        let mine: [TitleCollection] = collections.collections
        let built = await collectionRows(mine)
        guard !Task.isCancelled else { return }
        let pinned = Set(mine.filter(\.pinned).map(\.id))
        let above = built.filter { pinned.contains($0.collectionId ?? "") }
        let below = built.filter { !pinned.contains($0.collectionId ?? "") }
        let shown: [HomeRow] = above + rows + below
        if shown.isEmpty {
            home = .failed
        } else {
            let keyed: [(String, [MetaPreview])] = (rows.isEmpty ? shown : rows).map { (catalogKey($0.addon, $0.catalog), $0.items) }
            home = .ready(hero: heroOf(keyed), rows: shown, revision: revision)
        }
        if missing.isEmpty { return }
        // Rows that could not be read are asked for again a while later; each one that comes through takes its place in the
        // add-on order. The hero and the rows already shown stay as they are.
        homeRetry = Task { [self] in
            for attempt in 1...Self.homeRowRetries {
                try? await Task.sleep(for: .milliseconds(Self.homeRowRetryMs * attempt))
                if Task.isCancelled { return }
                let again = await homeRows(missing)
                if Task.isCancelled { return }
                var still: [(Addon, AddonCatalog)] = []
                var came = false
                for (i, source) in missing.enumerated() {
                    guard let row = again[i] else {
                        still.append(source)
                        continue
                    }
                    if row.items.isEmpty { continue }
                    found[catalogKey(source.0, source.1)] = row
                    came = true
                }
                missing = still
                if came {
                    guard case .ready(let hero, _, let current) = home, current == revision else { return }
                    let filled = sources.compactMap { found[catalogKey($0.0, $0.1)] }
                    home = .ready(hero: hero, rows: above + filled + below, revision: revision)
                }
                if missing.isEmpty { return }
            }
        }
    }

    /// The rows of [sources], read at the same time, each in its place; nil where one could not be read.
    private func homeRows(_ sources: [(Addon, AddonCatalog)]) async -> [HomeRow?] {
        let today = Self.dayNow()
        let hide = settings.hideUnreleased
        let store: AddonStore = addons
        var rows = [HomeRow?](repeating: nil, count: sources.count)
        await withTaskGroup(of: (Int, [MetaPreview]?).self) { group in
            for (i, source) in sources.enumerated() {
                group.addTask { @MainActor in (i, try? await store.rowTitles(source.0, source.1)) }
            }
            for await (i, items) in group {
                guard let items else { continue }
                let shown: [MetaPreview] = hide ? items.filter { !$0.unreleased(today) } : items
                rows[i] = HomeRow(addon: sources[i].0, catalog: sources[i].1, items: shown)
            }
        }
        return rows
    }

    /// Today as "2026-12-26", the way release dates are written.
    static func dayNow() -> String {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.dateFormat = "yyyy-MM-dd"
        return formatter.string(from: Date())
    }

    /**
     * The hero for a page, from its catalogs (each a catalog key and its titles, in the page's order): the catalogs
     * chosen for the hero in Settings when the page has any of them, otherwise its first two, taken in turn, only
     * titles with a backdrop. Home, Movies and Series all use it, so they follow the same settings.
     */
    func heroOf(_ catalogs: [(String, [MetaPreview])]) -> [MetaPreview] {
        let chosen = catalogs.filter { settings.heroCatalogs.contains($0.0) }
        let pools = (chosen.isEmpty ? Array(catalogs.prefix(2)) : chosen).map { Array($0.1.filter { $0.background != nil }.prefix(Self.heroSize)) }
        var hero: [MetaPreview] = []
        var i = 0
        while hero.count < Self.heroSize && pools.contains(where: { i < $0.count }) {
            for pool in pools where i < pool.count && hero.count < Self.heroSize { hero.append(pool[i]) }
            i += 1
        }
        return hero
    }

    func retryHome() {
        home = .loading
        loadHome(force: true)
    }
}
