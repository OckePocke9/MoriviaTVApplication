import Foundation
import Observation

/// One row of results: the titles of one kind (Movies, Series…) found by a search.
struct SearchGroup: Equatable {
    let type: String
    let items: [MetaPreview]
}

enum SearchResult: Equatable {
    /// Nothing typed yet.
    case idle
    /// No installed add-on has a catalog that can search.
    case noSources
    /// [top] is the best known titles of the name, up to five.
    case done(query: String, top: [MetaPreview], groups: [SearchGroup])
}

/**
 * Search across every installed add-on whose catalogs accept a search word. Typing waits a moment before it searches;
 * pressing Search on the keyboard searches at once. Results are kept while the viewer visits other tabs. The port of
 * `SearchModel`.
 */
@MainActor @Observable
final class SearchModel {
    private(set) var query = ""
    private(set) var result: SearchResult = .idle
    private(set) var loading = false
    /// Bumped when the recent searches change, so the screen reads them again.
    private(set) var historyVersion = 0
    /// The kind of title all of whose results fill the page ("Show all"); nil for the rows.
    var showAll: String?
    /// The results that fill the page; nil while the rows show.
    var allShown: SearchGroup? {
        guard let showAll, case .done(_, _, let groups) = result else { return nil }
        return groups.first { $0.type == showAll }
    }

    @ObservationIgnored private let addons: AddonStore
    @ObservationIgnored private let tmdb: TmdbStore
    @ObservationIgnored private let media: MediaStore
    /// The open profile's place for its recent searches; nil when no profile is open.
    @ObservationIgnored private let historyPrefs: () -> Prefs?
    @ObservationIgnored private var task: Task<Void, Never>?

    private static let typingPause = 700
    private static let deletingPause = 1500
    private static let keyRecent = "recent"
    private static let maxRecent = 8
    /// At least this many votes at TMDB, and a twentieth of the best known, makes a title famous.
    private static let famousVotes = 500
    private static let minRemembered = 2
    /// At most this many top results.
    static let maxTop = 5

    init(addons: AddonStore, tmdb: TmdbStore, media: MediaStore, historyPrefs: @escaping () -> Prefs?) {
        self.addons = addons
        self.tmdb = tmdb
        self.media = media
        self.historyPrefs = historyPrefs
    }

    /// The open profile's recent searches, newest first.
    func recent() -> [String] {
        (historyPrefs()?.string(Self.keyRecent) ?? "").split(separator: "\n").map(String.init).filter { !$0.trimmed.isEmpty }
    }

    /// Takes one search out of the recent searches.
    func forgetRecent(_ q: String) {
        guard let prefs = historyPrefs() else { return }
        prefs.put(Self.keyRecent, recent().filter { $0 != q }.joined(separator: "\n"))
        historyVersion += 1
    }

    func clearRecent() {
        historyPrefs()?.remove(Self.keyRecent)
        historyVersion += 1
    }

    /**
     * Keeps a search that found something. A search runs at each pause in typing, so the shorter words typed on the
     * way ("bre", "break") give way to the one landed on ("breaking bad").
     */
    private func remember(_ q: String) {
        guard let prefs = historyPrefs() else { return }
        let kept = recent().filter { $0.caseInsensitiveCompare(q) != .orderedSame && !q.lowercased().hasPrefix($0.lowercased()) }
        prefs.put(Self.keyRecent, Array(([q] + kept).prefix(Self.maxRecent)).joined(separator: "\n"))
        historyVersion += 1
    }

    /// Searches one of the recent searches again.
    func searchAgain(_ q: String) {
        query = q
        start(0)
    }

    /// Starts over with an empty field, as when another profile is picked.
    func reset() {
        task?.cancel()
        query = ""
        loading = false
        result = .idle
        showAll = nil
    }

    func type(_ text: String) {
        // While letters are being deleted no search runs in between: the search runs once deleting has paused a while.
        let deleting = text.count < query.count && query.hasPrefix(text)
        query = text
        start(deleting ? Self.deletingPause : Self.typingPause)
    }

    func submit() {
        if case .done(let q, _, _) = result, q == query.trimmed, !loading { return }
        start(0)
    }

    private func start(_ wait: Int) {
        task?.cancel()
        let q = query.trimmed
        // Only commas, dots or other marks (one keyboard press too many) is no search, and finds nothing to report.
        guard q.contains(where: { $0.isLetter || $0.isNumber }) else {
            loading = false
            result = .idle
            return
        }
        task = Task { [self] in
            if wait > 0 { try? await Task.sleep(for: .milliseconds(wait)) }
            guard !Task.isCancelled else { return }
            loading = true
            let sources = (media.sources() + addons.addons).flatMap { addon in
                addon.catalogs
                    .filter { c in c.supports("search") && !c.extras.contains { $0.required && $0.name != "search" } }
                    .map { (addon, $0) }
            }
            let database = tmdb.connected ? tmdb : nil
            if sources.isEmpty && database == nil {
                result = .noSources
                loading = false
                return
            }
            async let knownTask: [(MetaPreview, Int)] = database?.searchKnown(q) ?? []
            async let peopleTask: [MetaPreview] = database?.searchPeople(q) ?? []
            var lists = [[MetaPreview]](repeating: [], count: sources.count)
            await withTaskGroup(of: (Int, [MetaPreview]).self) { group in
                for (i, source) in sources.enumerated() {
                    group.addTask { @MainActor [addons] in
                        (i, (try? await addons.catalog(source.0, source.1, extras: [("search", q)])) ?? [])
                    }
                }
                for await (i, list) in group { lists[i] = list }
            }
            let known = await knownTask
            // Every person matching the search, not only the few the mixed search gives.
            let morePeople = await peopleTask
            guard !Task.isCancelled else { return }
            let fromDatabase = known.map(\.0)

            // One group per type, each title once, in the add-ons' order. Movies and series come first.
            var seen = Set<String>()
            var typeOrder: [String] = []
            var byType: [String: [MetaPreview]] = [:]
            func add(_ item: MetaPreview) {
                if byType[item.type] == nil { typeOrder.append(item.type); byType[item.type] = [] }
                byType[item.type]!.append(item)
            }
            for list in lists { for item in list where seen.insert("\(item.type)/\(item.id)").inserted { add(item) } }
            // TMDB adds what the add-ons did not find (matched by name and year), and people.
            var names = Set(typeOrder.flatMap { byType[$0]! }.map(searchKey))
            for item in fromDatabase where item.type == TmdbStore.person || names.insert(searchKey(item)).inserted { add(item) }
            if !morePeople.isEmpty {
                if byType[TmdbStore.person] == nil { typeOrder.append(TmdbStore.person) }
                byType[TmdbStore.person] = allPeople(byType[TmdbStore.person] ?? [], morePeople)
            }
            let order = ["movie", "series"]
            var votes: [String: Int] = [:]
            var votesByName: [String: Int] = [:]
            for (item, n) in known {
                votes[searchKey(item)] = n
                let k = "\(item.type)/\(core(item.name))"
                votesByName[k] = max(votesByName[k] ?? 0, n)
            }
            // Names written a little differently at TMDB and in the add-on (an apostrophe, a year range) still match.
            func votesOf(_ item: MetaPreview) -> Int {
                if let n = votes[searchKey(item)] { return n }
                let byName: String = item.type + "/" + core(item.name)
                return votesByName[byName] ?? 0
            }
            let all = typeOrder.flatMap { byType[$0]! }
            var popular: [String: Int] = [:]
            for (i, item) in fromDatabase.enumerated() where popular[searchKey(item)] == nil { popular[searchKey(item)] = i }
            // A title named exactly so: of those out, the best known (most votes at TMDB); without TMDB, the newest.
            let named = all.filter { order.contains($0.type) && core($0.name) == core(q) }
            let out = named.filter(isOut)
            // A far better known title that begins with the words ("Frieren" gives Frieren: Beyond Journey's End).
            let exactBest = out.map(votesOf).max() ?? 0
            let begins = all.filter { order.contains($0.type) && isOut($0) && core($0.name).hasPrefix(core(q) + " ") }
            let longer = begins.max { votesOf($0) < votesOf($1) }.flatMap { n -> MetaPreview? in
                let v = votesOf(n)
                return v >= 100 && v > exactBest * 20 ? n : nil
            }
            let byPopularity = all.filter { $0.name.caseInsensitiveCompare(q) == .orderedSame }.sorted { a, b in
                let pa = popular[searchKey(a)] ?? Int.max, pb = popular[searchKey(b)] ?? Int.max
                if pa != pb { return pa < pb }
                if (a.poster != nil) != (b.poster != nil) { return a.poster != nil }
                let ra: Double = Double(a.imdbRating ?? "") ?? 0
                let rb: Double = Double(b.imdbRating ?? "") ?? 0
                return ra > rb
            }
            let voted: [MetaPreview] = out.filter { (votes[searchKey($0)] ?? 0) > 0 }
            let mostVoted: MetaPreview? = voted.max { a, b in (votes[searchKey(a)] ?? 0) < (votes[searchKey(b)] ?? 0) }
            let newestOut: MetaPreview? = out.max { a, b in year(a) < year(b) }
            let newestNamed: MetaPreview? = named.max { a, b in year(a) < year(b) }
            let firstList: [MetaPreview]? = lists.first { !$0.isEmpty }
            var top: MetaPreview? = longer
            if top == nil { top = mostVoted }
            if top == nil { top = newestOut }
            if top == nil { top = newestNamed }
            if top == nil { top = byPopularity.first }
            if top == nil { top = firstList?.first }
            if top == nil { top = all.first }
            // Top results: movies and series only (people have their own row), up to maxTop. The one picked above leads; then the
            // famous ones with every word searched for, by TMDB's vote count; the row is filled with the next ones that have
            // every word, best known first, then the rest in the add-ons' order.
            let most = all.map(votesOf).max() ?? 0
            let titles = all.filter { order.contains($0.type) }
            let matching = titles.filter { matchesWords(q, $0) }.ordered(falling: true, by: votesOf)
            let famous = matching.filter { votesOf($0) >= Self.famousVotes && votesOf($0) * 20 >= most }
            var tops: [MetaPreview] = []
            for item in [top].compactMap({ $0 }).filter({ order.contains($0.type) }) + famous + matching + titles where !tops.contains(item) {
                tops.append(item)
                if tops.count == Self.maxTop { break }
            }
            // Then one row per kind (Movies, Series, …), without the top results, in the order the add-ons gave them.
            let rank = { (type: String) in order.firstIndex(of: type) ?? order.count }
            let groups: [SearchGroup] = typeOrder.enumerated()
                .sorted { a, b in rank(a.element) != rank(b.element) ? rank(a.element) < rank(b.element) : a.offset < b.offset }
                .compactMap { _, type in
                    // A person among the top results stays in People too.
                    let items = byType[type]!.filter { !tops.contains($0) || $0.type == TmdbStore.person }
                    return items.isEmpty ? nil : SearchGroup(type: type, items: items)
                }
            result = .done(query: q, top: tops, groups: groups)
            loading = false
            if !groups.isEmpty && q.count >= Self.minRemembered { remember(q.replacingOccurrences(of: "\n", with: " ")) }
        }
    }

}

/// The people of a search: those of TMDB's people search in its order, then any other the mixed search found, each once.
func allPeople(_ fromMixed: [MetaPreview], _ fromPeopleSearch: [MetaPreview]) -> [MetaPreview] {
    (fromPeopleSearch + fromMixed).distinct(by: \.id)
}

/// Out by now, as far as the year tells; a title with no year counts as not out.
private func isOut(_ item: MetaPreview) -> Bool {
    let y: Int = year(item)
    return y >= 1 && y <= Calendar.current.component(.year, from: Date())
}

/// The same title, whichever source lists it: type, name and year.
private func searchKey(_ item: MetaPreview) -> String {
    let y: String = item.releaseInfo.map { String($0.prefix(4)) } ?? "nil"
    return item.type + "/" + item.name.lowercased() + "/" + y
}

/// Every word searched for is in the title's name ("batman" is in "The Lego Batman Movie").
func matchesWords(_ q: String, _ item: MetaPreview) -> Bool {
    let name = Set(core(item.name).split(separator: " ").map(String.init))
    return core(q).split(separator: " ").allSatisfy { name.contains(String($0)) }
}

/// The year a title came out, or 0 when not known.
func year(_ item: MetaPreview) -> Int {
    let text: String = String((item.releaseInfo ?? "").prefix(4))
    return Int(text) ?? 0
}

/// A name to compare: lower case, letters and digits only, accents dropped ("Amélie" is "amelie"), without a leading
/// "The", "A" or "An".
func core(_ name: String) -> String {
    let folded = name.lowercased().folding(options: .diacriticInsensitive, locale: nil)
    var words = folded.unicodeScalars.map { CharacterSet.alphanumerics.contains($0) ? String($0) : " " }.joined()
        .split(separator: " ").joined(separator: " ")
    for article in ["the ", "an ", "a "] where words.hasPrefix(article) {
        words = String(words.dropFirst(article.count))
    }
    return words.trimmed
}
