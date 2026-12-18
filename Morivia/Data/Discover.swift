import Foundation
import Observation

/// One catalog with fixed choices (such as a genre), read page by page; add-ons that support "skip" give more.
@MainActor @Observable
final class CatalogPager {
    let addon: Addon
    let catalog: AddonCatalog
    let extras: [(String, String)]
    @ObservationIgnored private let store: AddonStore

    private(set) var items: [MetaPreview] = []
    private(set) var loading = false
    private(set) var ended = false
    private(set) var failed = false

    init(addon: Addon, catalog: AddonCatalog, extras: [(String, String)], store: AddonStore) {
        self.addon = addon
        self.catalog = catalog
        self.extras = extras
        self.store = store
    }

    func loadMore() async {
        if loading || ended { return }
        loading = true
        var page: [(String, String)] = extras
        if !items.isEmpty { page.append(("skip", String(items.count))) }
        do {
            let list: [MetaPreview] = try await store.catalog(addon, catalog, extras: page)
            let known: Set<String> = Set(items.map(\.id))
            let fresh: [MetaPreview] = list.filter { !known.contains($0.id) }
            if fresh.isEmpty || !catalog.supports("skip") { ended = true }
            if !fresh.isEmpty { items += fresh }
        } catch {
            if items.isEmpty { failed = true }
            ended = true
        }
        loading = false
    }
}

/// A catalog that can be browsed with at most a genre chosen: nothing else has to be typed in.
struct BrowseSource {
    let addon: Addon
    let catalog: AddonCatalog

    var key: String { "\(addon.id)/\(catalog.type)/\(catalog.id)" }
    var genres: [String] { catalog.options("genre") }
    var genreRequired: Bool { catalog.extras.contains { $0.name == "genre" && $0.required } }

    static func of(_ addons: [Addon]) -> [BrowseSource] {
        var all: [BrowseSource] = []
        for addon in addons {
            for c in addon.catalogs where !c.extras.contains(where: { $0.required && $0.name != "genre" }) {
                let s = BrowseSource(addon: addon, catalog: c)
                if !s.genreRequired || !s.genres.isEmpty { all.append(s) }
            }
        }
        return all
    }

    /// Movies and series first, then the other types in the add-ons' order.
    static func types(_ sources: [BrowseSource]) -> [String] {
        let order: [String] = ["movie", "series"]
        let found: [String] = sources.map(\.catalog.type).distinct { $0 }
        func rank(_ t: String) -> Int { order.firstIndex(of: t) ?? order.count }
        return found.enumerated().sorted { a, b in
            let ra: Int = rank(a.element), rb: Int = rank(b.element)
            return ra != rb ? ra < rb : a.offset < b.offset
        }.map(\.element)
    }
}

/**
 * The Discover tab's titles: every catalog of the chosen type at once, read page by page. Each round reads the next
 * page of every catalog that has more and adds their new titles in turn, one from each, leaving out titles already
 * shown. Titles already on screen keep their place.
 */
@MainActor @Observable
final class DiscoverPager {
    @ObservationIgnored private let parts: [CatalogPager]
    private(set) var items: [MetaPreview] = []
    private(set) var loading = false
    private(set) var ended: Bool
    private(set) var failed = false
    @ObservationIgnored private var taken: [Int]
    @ObservationIgnored private var seen: Set<String> = []

    init(parts: [CatalogPager]) {
        self.parts = parts
        ended = parts.isEmpty
        taken = Array(repeating: 0, count: parts.count)
    }

    func loadMore() async {
        if loading || ended { return }
        loading = true
        await withTaskGroup(of: Void.self) { group in
            for part in parts where !part.ended {
                group.addTask { @MainActor in await part.loadMore() }
            }
        }
        var fresh: [[MetaPreview]] = []
        for (i, part) in parts.enumerated() {
            fresh.append(Array(part.items.dropFirst(taken[i])))
            taken[i] = part.items.count
        }
        let longest: Int = fresh.map(\.count).max() ?? 0
        var added: [MetaPreview] = []
        for j in 0..<longest {
            for list in fresh where j < list.count {
                let item: MetaPreview = list[j]
                if seen.insert(item.id).inserted { added.append(item) }
            }
        }
        if !added.isEmpty { items += added }
        ended = parts.allSatisfy { $0.ended }
        failed = items.isEmpty && parts.allSatisfy { $0.failed }
        loading = false
    }
}

/// A year, a decade or a span of years ("2024", "1990s", "90s", "2010-2019") rather than a genre.
func isYearOrEra(_ name: String) -> Bool { releaseFound(yearOrEra, name.trimmed) }

private let yearOrEra: NSRegularExpression = compiledRegex("^(\\d{4}|\\d{2})'?s?(\\s*[-–]\\s*(\\d{4}|\\d{2})'?s?)?$", ignoreCase: true)

/**
 * The Discover tab: a type and, when the catalogs offer them, a genre and a year. It shows the titles of every
 * installed catalog of that type together. Kept while other tabs are open. The port of `DiscoverModel`.
 */
@MainActor @Observable
final class DiscoverModel {
    private(set) var type: String?
    private(set) var genre: String?
    private(set) var year: String?
    private(set) var pager: DiscoverPager?
    @ObservationIgnored private var shownKey = ""
    @ObservationIgnored private let addons: AddonStore
    @ObservationIgnored private let tmdb: TmdbStore

    init(addons: AddonStore, tmdb: TmdbStore) {
        self.addons = addons
        self.tmdb = tmdb
    }

    /// The add-ons' catalogs, then TMDB's lists when a key is saved.
    var sources: [BrowseSource] {
        let own: [BrowseSource] = BrowseSource.of(addons.addons)
        return tmdb.connected ? own + BrowseSource.of([tmdb.source]) : own
    }

    /// The genres the chosen type's catalogs offer, in the order they first appear; years and decades are left out.
    func genres(_ all: [BrowseSource]) -> [String] {
        all.filter { $0.catalog.type == type }.flatMap(\.genres).filter { !isYearOrEra($0) }.distinct { $0 }
    }

    /// The years the chosen type's catalogs offer, newest first, including years some add-ons list as genres.
    func years(_ all: [BrowseSource]) -> [String] {
        var found: [String] = []
        for s in all where s.catalog.type == type {
            found += s.catalog.options("year")
            found += s.genres.filter(isYearOrEra)
        }
        return found.distinct { $0 }.sorted { yearNumber($0) > yearNumber($1) }
    }

    /// Keeps the choices valid for the installed add-ons and loads the first page.
    func ensure() { apply(type, genre, year) }
    func chooseType(_ value: String) { apply(value, nil, nil) }
    func chooseGenre(_ value: String?) { apply(type, value, year) }
    func chooseYear(_ value: String?) { apply(type, genre, value) }

    private func apply(_ wantedType: String?, _ wantedGenre: String?, _ wantedYear: String?) {
        let all: [BrowseSource] = sources
        guard !all.isEmpty else {
            type = nil
            genre = nil
            year = nil
            pager = nil
            return
        }
        var t: String = BrowseSource.types(all).first ?? "movie"
        if let wantedType, all.contains(where: { $0.catalog.type == wantedType }) { t = wantedType }
        let ofType: [BrowseSource] = all.filter { $0.catalog.type == t }
        let g: String? = wantedGenre.flatMap { w in ofType.contains { $0.genres.contains(w) } ? w : nil }
        let y: String? = wantedYear.flatMap { w in
            ofType.contains { $0.catalog.options("year").contains(w) || $0.genres.contains(w) } ? w : nil
        }
        // With a genre or a year chosen, only the catalogs that offer it take part. Without a genre, a catalog that
        // needs one takes no part. A catalog that lists years as its genres is read with the year as its genre.
        var used: [(BrowseSource, [(String, String)])] = []
        for s in ofType {
            var extras: [(String, String)] = []
            if let y, s.catalog.options("year").contains(y) {
                extras.append(("year", y))
                if let g {
                    guard s.genres.contains(g) else { continue }
                    extras.append(("genre", g))
                } else if s.genreRequired {
                    continue
                }
            } else if let y, s.genres.contains(y) {
                if g != nil { continue }
                extras.append(("genre", y))
            } else if y != nil {
                continue
            } else if let g {
                guard s.genres.contains(g) else { continue }
                extras.append(("genre", g))
            } else if s.genreRequired {
                continue
            }
            used.append((s, extras))
        }
        let names: String = used.map { $0.0.key }.joined(separator: ",")
        let key: String = "\(addons.revision)/\(tmdb.revision)|\(t)|\(g ?? "")|\(y ?? "")|" + names
        type = t
        genre = g
        year = y
        if pager != nil && key == shownKey { return }
        shownKey = key
        let store: AddonStore = addons
        let next = DiscoverPager(parts: used.map { CatalogPager(addon: $0.0.addon, catalog: $0.0.catalog, extras: $0.1, store: store) })
        pager = next
        Task { await next.loadMore() }
    }
}

private func yearNumber(_ text: String) -> Int {
    let digits: String = String(text.drop { !$0.isNumber }.prefix { $0.isNumber })
    return Int(digits) ?? Int.min
}
