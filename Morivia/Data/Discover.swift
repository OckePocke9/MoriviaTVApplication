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

    /// After a first page that could not be read (a slow or busy add-on), lets the next [loadMore] ask again.
    func retry() {
        if failed && !loading {
            failed = false
            ended = false
        }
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
        let found: [String] = sources.map(\.catalog.type).distinct(by: { $0 })
        func rank(_ t: String) -> Int { order.firstIndex(of: t) ?? order.count }
        return found.enumerated().sorted { a, b in
            let ra: Int = rank(a.element), rb: Int = rank(b.element)
            return ra != rb ? ra < rb : a.offset < b.offset
        }.map(\.element)
    }
}

/**
 * The Discover tab's titles: every catalog of the chosen types, genres and years at once, read page by page. Each round reads
 * the next page of at most [atOnce] catalogs that have more, the least read first, and adds their new titles in turn, one from
 * each, leaving out titles already shown. Titles already on screen keep their place. Catalogs already read for an earlier
 * choice are used as they are, so their titles show at once.
 */
@MainActor @Observable
final class DiscoverPager {
    /// At most this many catalogs are read at the same time, however many choices are ticked.
    nonisolated static let atOnce = 8
    /// At most this many rounds are read for one more page when every title of a round is left out.
    nonisolated static let roundsMost = 3

    @ObservationIgnored private let parts: [CatalogPager]
    /// The genres each catalog's titles are kept by; nil keeps them all.
    @ObservationIgnored private let keep: [Set<String>?]
    private(set) var items: [MetaPreview] = []
    private(set) var loading = false
    private(set) var ended: Bool
    private(set) var failed = false
    @ObservationIgnored private var taken: [Int]
    @ObservationIgnored private var rounds: [Int]
    @ObservationIgnored private var seen: Set<String> = []

    init(parts: [CatalogPager], keep: [Set<String>?]? = nil) {
        self.parts = parts
        self.keep = keep ?? parts.map { _ in nil }
        ended = parts.isEmpty
        taken = parts.map { _ in 0 }
        rounds = parts.map { $0.items.isEmpty ? 0 : 1 }
        // What these catalogs already hold is shown at once, with no wait.
        if parts.contains(where: { !$0.items.isEmpty }) {
            take(Array(parts.indices))
            ended = parts.allSatisfy { $0.ended }
        }
    }

    /// True once every catalog has had its first page read (or has none): the grid shows the whole first screen.
    var started: Bool { parts.indices.allSatisfy { rounds[$0] > 0 || parts[$0].ended } }

    func loadMore() async {
        if loading || ended { return }
        loading = true
        await readOn()
        ended = parts.allSatisfy { $0.ended }
        failed = items.isEmpty && parts.allSatisfy { $0.failed }
        loading = false
    }

    private func readOn() async {
        // A round whose titles are all left out (kept by genre) reads on, a few rounds at most, so the grid never waits for a
        // page that never comes.
        for _ in 0..<Self.roundsMost {
            let next = Self.nextRound(parts.indices.filter { !parts[$0].ended }, rounds, Self.atOnce)
            if next.isEmpty { return }
            await withTaskGroup(of: Void.self) { group in
                for i in next {
                    let part = parts[i]
                    // A catalog already being read (for the Type list, before it was ticked) is waited for, not asked again.
                    group.addTask { @MainActor in
                        if part.loading { await until { !part.loading } } else { await part.loadMore() }
                    }
                }
            }
            for i in next { rounds[i] += 1 }
            if take(next) > 0 || parts.allSatisfy({ $0.ended }) { return }
        }
    }

    /// The catalogs to read in the next round: the least read first, then in their own order, at most [most].
    nonisolated static func nextRound(_ open: [Int], _ rounds: [Int], _ most: Int) -> [Int] {
        Array(open.sorted { (rounds[$0], $0) < (rounds[$1], $1) }.prefix(most))
    }

    @discardableResult
    private func take(_ indices: [Int]) -> Int {
        let fresh: [[MetaPreview]] = indices.sorted().map { i in
            let new = parts[i].items.dropFirst(taken[i])
            taken[i] = parts[i].items.count
            guard let wanted = keep[i] else { return Array(new) }
            return new.filter { title in title.genres.contains { wanted.contains($0) } }
        }
        var added: [MetaPreview] = []
        for j in 0..<(fresh.map(\.count).max() ?? 0) {
            for list in fresh where j < list.count && seen.insert(list[j].id).inserted { added.append(list[j]) }
        }
        if !added.isEmpty { items += added }
        return added.count
    }
}

/// One catalog read for Discover: the catalog's index, what is asked of it and, where the catalog cannot narrow by genre
/// itself, the genres its titles are kept by (any of them).
struct DiscoverRead: Equatable {
    let index: Int
    var ask: [RowExtra] = []
    var keep: Set<String>? = nil
}

/**
 * The catalog reads for a choice of types, genres and years (any of each). For every catalog of a chosen type, each chosen
 * genre it offers and each chosen year it offers make one read; with none chosen it is read as it is. With a genre or a year
 * chosen only the catalogs that offer it take part, and without a genre one that needs one takes no part, as it would show one
 * genre among all.
 */
func discoverReads(_ catalogs: [AddonCatalog], types: [String], genres: [String], years: [String]) -> [DiscoverRead] {
    var all: [DiscoverRead] = []
    for (index, catalog) in catalogs.enumerated() where types.contains(catalog.type) {
        let offered = catalog.options("genre"), offeredYears = catalog.options("year")
        let needsGenre = catalog.extras.contains { $0.name == "genre" && $0.required }
        // What is asked for each chosen genre; one empty ask when none is chosen and the catalog needs none.
        let byGenre: [[RowExtra]] = genres.isEmpty
            ? (needsGenre ? [] : [[]])
            : genres.filter { offered.contains($0) }.map { [RowExtra(name: "genre", value: $0)] }
        var mine: [DiscoverRead] = []
        if years.isEmpty { mine = byGenre.map { DiscoverRead(index: index, ask: $0) } }
        for year in years {
            if offeredYears.contains(year) {
                mine += byGenre.map { DiscoverRead(index: index, ask: [RowExtra(name: "year", value: year)] + $0) }
            } else if offered.contains(year) {
                // A catalog that lists years as its genres is read with the year as its genre; with genres chosen too, its
                // titles are kept by their own genres.
                mine.append(DiscoverRead(index: index, ask: [RowExtra(name: "genre", value: year)], keep: genres.isEmpty ? nil : Set(genres)))
            }
        }
        for one in mine where !all.contains(one) { all.append(one) }
    }
    return all
}

/// A tick turned on or off. Where one must stay ([keepOne]), the last one cannot be turned off: nil then.
func toggled(_ chosen: [String], _ key: String, keepOne: Bool) -> [String]? {
    if !chosen.contains(key) { return chosen + [key] }
    return keepOne && chosen.count == 1 ? nil : chosen.filter { $0 != key }
}

/// Every one of the offered choices ticked means the same as none: all of them, read as a whole.
func asAll(_ chosen: [String], _ offered: [String]) -> [String] {
    !offered.isEmpty && offered.allSatisfy { chosen.contains($0) } ? [] : chosen
}

/**
 * Ticked years as they are read on a chip: years that follow each other become one span ("2019–2022"), oldest first within
 * it; the spans keep the list's own order. Anything that is not a plain year stays as it is.
 */
func yearSpans(_ years: [String]) -> [String] {
    var out: [String] = []
    var run: [Int] = []
    func close() {
        if let low = run.min(), let high = run.max() { out.append(low == high ? String(low) : "\(low)–\(high)") }
        run = []
    }
    for year in years {
        let text = year.trimmed
        guard text.count == 4, let number = Int(text), text.allSatisfy(\.isNumber) else {
            close()
            out.append(year)
            continue
        }
        if let last = run.last, abs(last - number) != 1 { close() }
        run.append(number)
    }
    close()
    return out
}

/// Where up or down goes in a grid of [size] cards with [columns] a line: the same column a line away; a shorter last line
/// gives its last card. Nil at the edge: above the first line, or below the last.
func gridStep(_ at: Int, size: Int, columns: Int, down: Bool) -> Int? {
    if !down { return at >= columns ? at - columns : nil }
    if at + columns < size { return at + columns }
    return at / columns < (size - 1) / columns ? size - 1 : nil
}

/// A year, a decade or a span of years ("2024", "1990s", "90s", "2010-2019") rather than a genre.
func isYearOrEra(_ name: String) -> Bool { releaseFound(yearOrEra, name.trimmed) }

private let yearOrEra: NSRegularExpression = compiledRegex("^(\\d{4}|\\d{2})'?s?(\\s*[-–]\\s*(\\d{4}|\\d{2})'?s?)?$", ignoreCase: true)

/// The first number in [text], for lining years up; far back when it has none.
private func yearNumber(_ text: String) -> Int {
    let digits: String = String(text.drop { !$0.isNumber }.prefix { $0.isNumber })
    return Int(digits) ?? Int.min
}

/// A choice of types, genres and years, made valid, with the titles readied for it.
struct DiscoverChoice {
    var types: [String] = []
    var genres: [String] = []
    var years: [String] = []
    var key = ""
    var pager: DiscoverPager? = nil
}

/**
 * The Discover tab: any number of types and, when the catalogs offer them, of genres and years. It shows the titles of every
 * installed catalog of the chosen types together. Kept while other tabs are open.
 */
@MainActor @Observable
final class DiscoverModel {
    /// The type Discover shows each time it is opened.
    static let opensOn = "movie"
    /// How many readied choices are kept, so going back to one shows the very same titles.
    private static let choicesKept = 24
    /// Reads of earlier choices are kept up to this many; past it only the ones in use stay.
    private static let readsKept = 240

    private(set) var types: [String] = []
    private(set) var genres: [String] = []
    private(set) var years: [String] = []
    private(set) var pager: DiscoverPager?
    @ObservationIgnored private var shownKey = ""
    /// Every catalog read so far, by what is asked of it, so a change of choice shows what is already there at once.
    @ObservationIgnored private var reads: [String: CatalogPager] = [:]
    /// Choices readied while a list was open, by their plan, the newest last.
    @ObservationIgnored private var readied: [(key: String, pager: DiscoverPager)] = []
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

    /// The genres the chosen types' catalogs offer, in the order they first appear; years and decades are left out.
    func genreChoices(_ all: [BrowseSource]) -> [String] { Self.genres(all, types) }

    /// The years the chosen types' catalogs offer, newest first, those some add-ons list as genres with them.
    func yearChoices(_ all: [BrowseSource]) -> [String] {
        Self.years(all, types).enumerated().sorted { a, b in
            let one = yearNumber(a.element), other = yearNumber(b.element)
            return one != other ? one > other : a.offset < b.offset
        }.map(\.element)
    }

    private static func genres(_ all: [BrowseSource], _ types: [String]) -> [String] {
        all.filter { types.contains($0.catalog.type) }.flatMap(\.genres).filter { !isYearOrEra($0) }.distinct(by: { $0 })
    }

    private static func years(_ all: [BrowseSource], _ types: [String]) -> [String] {
        all.filter { types.contains($0.catalog.type) }.flatMap { $0.catalog.options("year") + $0.genres.filter(isYearOrEra) }.distinct(by: { $0 })
    }

    /// Keeps the choices valid for the installed add-ons and loads the first page.
    func ensure() { show(ready(types, genres, years)) }

    /// The next page, read whatever becomes of the page that asked for it.
    func more(_ pager: DiscoverPager) { Task { await pager.loadMore() } }

    /// Discover opened from the side menu: always Movies alone. The genres and years ticked before stay where Movies has them
    /// too; the others go.
    func openOnMovies() { show(ready([Self.opensOn], genres, years)) }

    /// True when this choice is the one on screen.
    func isShown(_ choice: DiscoverChoice) -> Bool { pager != nil && choice.key == shownKey }

    /// Puts a choice on screen: the filters and the titles change together, in one step.
    func show(_ choice: DiscoverChoice) {
        types = choice.types
        genres = choice.genres
        years = choice.years
        if pager != nil && choice.key == shownKey { return }
        shownKey = choice.key
        pager = choice.pager
    }

    /// The Type list is open: each type's first page alone is read now, so ticking one finds its titles ready.
    func readyTypes() {
        let all = sources
        for type in BrowseSource.types(all) where !types.contains(type) {
            let valid = narrowed(all, [type], genres, years)
            for want in discoverReads(all.map(\.catalog), types: [type], genres: valid.genres, years: valid.years).prefix(DiscoverPager.atOnce) {
                let part = read(all[want.index], want.ask)
                if part.items.isEmpty && !part.loading && !part.ended { Task { await part.loadMore() } }
            }
        }
    }

    /// The genres and years of these that the [types] offer.
    private func narrowed(_ all: [BrowseSource], _ types: [String], _ genres: [String], _ years: [String]) -> (genres: [String], years: [String]) {
        let ownGenres = Set(Self.genres(all, types)), ownYears = Set(Self.years(all, types))
        return (genres.filter { ownGenres.contains($0) }, years.filter { ownYears.contains($0) })
    }

    private func read(_ source: BrowseSource, _ ask: [RowExtra]) -> CatalogPager {
        let key = "\(addons.revision)/\(source.key)?" + ask.map { "\($0.name)=\($0.value)" }.sorted().joined(separator: "&")
        if let one = reads[key] { return one }
        let made = CatalogPager(addon: source.addon, catalog: source.catalog, extras: ask.map { ($0.name, $0.value) }, store: addons)
        reads[key] = made
        return made
    }

    /**
     * Plans a choice and readies its titles while its list may still be open: its catalogs start reading, and nothing on screen
     * changes until it is shown. The one readied last for the same choice is used again.
     */
    func ready(_ wantedTypes: [String], _ wantedGenres: [String], _ wantedYears: [String]) -> DiscoverChoice {
        let all = sources
        guard !all.isEmpty else { return DiscoverChoice() }
        let offered = BrowseSource.types(all)
        var chosen = wantedTypes.filter { offered.contains($0) }
        if chosen.isEmpty { chosen = [offered[0]] }
        let valid = narrowed(all, chosen, wantedGenres, wantedYears)
        // Every genre or every year ticked is read as all of them: one read per catalog, not one per choice.
        let planned = discoverReads(all.map(\.catalog), types: chosen, genres: asAll(valid.genres, Self.genres(all, chosen)),
                                    years: asAll(valid.years, Self.years(all, chosen)))
        let plan = planned.map { want in
            all[want.index].key + want.ask.map { "/\($0.name)=\($0.value)" }.joined() + "/" + (want.keep?.sorted().joined(separator: ",") ?? "")
        }
        let key = "\(addons.revision)/\(tmdb.revision)|" + plan.joined(separator: ",")
        var choice = DiscoverChoice(types: chosen, genres: valid.genres, years: valid.years, key: key)
        if key == shownKey, let pager {
            choice.pager = pager
            return choice
        }
        if let one = readied.first(where: { $0.key == key }) {
            choice.pager = one.pager
            return choice
        }
        let parts = planned.map { read(all[$0.index], $0.ask) }
        let next = DiscoverPager(parts: parts, keep: planned.map(\.keep))
        choice.pager = next
        readied.append((key, next))
        if readied.count > Self.choicesKept { readied.removeFirst() }
        if reads.count > Self.readsKept {
            let used = Set(parts.map(ObjectIdentifier.init))
            reads = reads.filter { used.contains(ObjectIdentifier($0.value)) }
        }
        if !next.started || next.items.isEmpty { more(next) }
        return choice
    }
}

// MARK: - Movies and Series

/// One row on the Movies or Series tab: a catalog that Home shows too.
@MainActor
final class BrowseRow: Identifiable {
    let source: BrowseSource
    let pager: CatalogPager
    nonisolated let id: String

    /// How often a first page that could not be read is asked for again soon, the first wait, and the wait after those.
    private static let retries = 3, retryMs = 2_000, retryLaterMs = 30_000

    init(source: BrowseSource, pager: CatalogPager) {
        self.source = source
        self.pager = pager
        id = source.key
    }

    /**
     * Reads pages until the row has the titles it shows or the catalog ends. A first page the add-on could not give is asked for
     * again a few times, and then now and then while the page is open, instead of leaving the row out for good.
     */
    func fill() async {
        var tries = 0
        pager.retry()
        while pager.items.count < rowTitlesMax && !pager.ended && !Task.isCancelled {
            let before = pager.items.count
            await pager.loadMore()
            if pager.failed {
                tries += 1
                try? await Task.sleep(for: .milliseconds(tries <= Self.retries ? Self.retryMs * tries : Self.retryLaterMs))
                if Task.isCancelled { return }
                pager.retry()
                continue
            }
            if pager.items.count == before { return }
        }
    }

    /// Whether the hero can be drawn from it: it has what it shows, or gives no more.
    var settled: Bool { pager.items.count >= rowTitlesMax || pager.ended || pager.failed }
}

/**
 * The Movies and Series tabs: every row of that type that Home shows, with the same names and in the same order (Morivia's own
 * catalogs too, not only the add-ons'). Rows load when they come into view and are kept.
 */
@MainActor
final class BrowseModel {
    private let addons: AddonStore
    /// Home's catalogs, arranged and with the hidden ones left out.
    private let home: () -> [(Addon, AddonCatalog)]
    private var kept: [String: (signature: String, rows: [BrowseRow])] = [:]

    init(addons: AddonStore, home: @escaping () -> [(Addon, AddonCatalog)]) {
        self.addons = addons
        self.home = home
    }

    func rows(_ type: String) -> [BrowseRow] {
        let sources = home().filter { $0.1.type == type }.map { BrowseSource(addon: $0.0, catalog: $0.1) }
        let signature = "\(addons.revision)#" + sources.map(\.key).joined(separator: ",")
        if let one = kept[type], one.signature == signature { return one.rows }
        // A catalog that needs a genre gets its first one, the way Home shows it (the add-on store fills it in).
        let rows = sources.map { BrowseRow(source: $0, pager: CatalogPager(addon: $0.addon, catalog: $0.catalog, extras: [], store: addons)) }
        kept[type] = (signature, rows)
        return rows
    }
}
