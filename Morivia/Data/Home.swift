import Foundation

/// One row on Home: a catalog of an add-on and its titles.
struct HomeRow: Identifiable, Equatable {
    let addon: Addon
    let catalog: AddonCatalog
    let items: [MetaPreview]
    /// Shown instead of the catalog's name, for example the genre.
    var title: String? = nil

    var id: String { "\(addon.id)/\(catalog.type)/\(catalog.id)" }
    /// The row's name: its own title, or the catalog's name with the kind of titles after it.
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
    static let homeRowRetries = 3
    static let homeRowRetryMs = 4000

    func catalogKey(_ addon: Addon, _ catalog: AddonCatalog) -> String { "\(addon.id)/\(catalog.type)/\(catalog.id)" }

    /// What Home can show as rows: the media servers' libraries, then the add-ons' catalogs.
    func homeCatalogs() -> [(Addon, AddonCatalog)] {
        let all: [Addon] = media.sources() + addons.addons
        return all.flatMap { addon in addon.catalogs.filter { !$0.needsInput }.map { (addon, $0) } }
    }

    /// The order of the rows and the media servers' libraries: Home is built again when either changes.
    private func homeArrangementNow() -> String {
        settings.catalogArrangement + "#" + String(media.revision)
    }

    /// Builds Home from every installed add-on's catalogs, in add-on order. Does nothing if Home is current.
    func buildHome(force: Bool = false) {
        if !force, let homeTask, !homeTask.isCancelled, homeBuilding { return }
        if !force, case .ready = home, homeRevision == addons.revision, homeArrangement == homeArrangementNow() { return }
        homeTask?.cancel()
        if case .ready = home {} else { home = .loading }
        homeBuilding = true
        homeTask = Task { [self] in
            defer { homeBuilding = false }
            await addons.ensureDefaults(guest: guest)
            let revision = addons.revision
            let arrangement: String = homeArrangementNow()
            let hidden = settings.hiddenCatalogs
            let sources = settings.arranged(homeCatalogs()) { catalogKey($0.0, $0.1) }.filter { !hidden.contains(catalogKey($0.0, $0.1)) }
            if sources.isEmpty {
                homeRevision = revision
                home = .noAddons
                return
            }
            let formatter = DateFormatter()
            formatter.locale = Locale(identifier: "en_US_POSIX")
            formatter.dateFormat = "yyyy-MM-dd"
            let today = formatter.string(from: Date())
            let hide = settings.hideUnreleased
            // Every row is asked for at once; each comes back in its place in the add-on order.
            // A row is nil when its catalog could not be read.
            let store: AddonStore = addons
            var loaded = [HomeRow?](repeating: nil, count: sources.count)
            await withTaskGroup(of: (Int, [MetaPreview]?).self) { group in
                for (i, source) in sources.enumerated() {
                    group.addTask { @MainActor in
                        let items: [MetaPreview]? = try? await store.rowTitles(source.0, source.1)
                        return (i, items)
                    }
                }
                for await (i, items) in group {
                    guard let items else { continue }
                    let shown: [MetaPreview] = hide ? items.filter { !$0.unreleased(today) } : items
                    loaded[i] = HomeRow(addon: sources[i].0, catalog: sources[i].1, items: shown)
                }
            }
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
            if rows.isEmpty {
                home = .failed
            } else {
                let keyed: [(String, [MetaPreview])] = rows.map { row in (catalogKey(row.addon, row.catalog), row.items) }
                home = .ready(hero: heroOf(keyed), rows: rows, revision: revision)
            }
            // Rows that could not be read are asked for again a while later; each one that comes through takes its
            // place in the add-on order. The hero and the rows already shown stay as they are.
            for attempt in 1...Self.homeRowRetries where !missing.isEmpty {
                try? await Task.sleep(for: .milliseconds(Self.homeRowRetryMs * attempt))
                guard !Task.isCancelled else { return }
                var still: [(Addon, AddonCatalog)] = []
                var came = false
                for source in missing {
                    if let items = try? await store.rowTitles(source.0, source.1) {
                        let shown: [MetaPreview] = hide ? items.filter { !$0.unreleased(today) } : items
                        if !shown.isEmpty {
                            found[catalogKey(source.0, source.1)] = HomeRow(addon: source.0, catalog: source.1, items: shown)
                            came = true
                        }
                    } else {
                        still.append(source)
                    }
                }
                missing = still
                guard case .ready(let hero, _, let current) = home, current == revision else { return }
                if came { home = .ready(hero: hero, rows: sources.compactMap { found[catalogKey($0.0, $0.1)] }, revision: revision) }
            }
        }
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
        buildHome(force: true)
        buildCollectionRows(force: true)
    }
}
