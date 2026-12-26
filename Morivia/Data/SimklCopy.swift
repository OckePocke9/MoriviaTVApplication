import Foundation

/// One title of the viewer's Simkl library as the TV keeps it (396): what the app shows and counts, nothing more.
struct SimklRow: Equatable, Sendable {
    /// Simkl's own word for the sort of title: movies, shows or anime.
    let kind: String
    /// Simkl's own id; 0 when it is not known.
    let id: Int64
    var imdb = ""
    var mal = ""
    var kitsu = ""
    var tvdb = ""
    var title = ""
    var year = 0
    var poster = ""
    var status = ""
    /// When it was put on the list and last watched, in milliseconds; 0 when Simkl gives no time.
    var addedAt: Int64 = 0
    var watchedAt: Int64 = 0
    /// Minutes; 0 when Simkl gives none.
    var runtime = 0
    /// The episodes watched, as [SimklEpisodes] writes them.
    var episodes = ""
    /// Put here by this TV and not yet seen in an answer from Simkl.
    var own = false

    /// The id an anime goes by where the viewer chose [prefix]; nil when it has none the app can use.
    func shownId(_ prefix: String) -> String? {
        if kind == SimklCopy.anime {
            let other = prefix == ProfileSettings.animeMal ? mal : prefix == ProfileSettings.animeKitsu ? kitsu : prefix == ProfileSettings.animeTvdb ? tvdb : ""
            if !other.trimmed.isEmpty { return "\(prefix):\(other)" }
        }
        return imdb.hasPrefix("tt") ? imdb : nil
    }

    /// As the app's own cards show it, with the id the viewer chose for anime; nil when the app cannot use the title.
    func preview(_ animePrefix: String) -> MetaPreview? {
        guard let shown = shownId(animePrefix) else { return nil }
        var card = trackedTitle(shown, movie: kind == SimklCopy.movies, name: title, year: year)
        card.poster = imdb.hasPrefix("tt") ? trackedPoster(imdb) : poster.trimmed.isEmpty ? nil : "https://simkl.in/posters/\(poster)_m.webp"
        return card
    }

    /// Whether the app knows this title as [shown], whichever id the viewer chose for anime.
    func goesBy(_ shown: String) -> Bool {
        if shown.trimmed.isEmpty { return false }
        if imdb == shown { return true }
        return kind == SimklCopy.anime && !shown.hasSuffix(":") && ["mal:\(mal)", "kitsu:\(kitsu)", "tvdb:\(tvdb)"].contains(shown)
    }

    /// One title as Simkl sends it under [kind]; nil when there is no title in it.
    static func of(_ kind: String, _ row: JSONObject) -> SimklRow? {
        guard let item = row.obj("movie") ?? row.obj("show") else { return nil }
        let ids = item.obj("ids")
        var seasons: [(Int, [Int])] = []
        for season in row.objects("seasons") {
            let number = (season["number"] as? NSNumber)?.intValue ?? 1
            let numbers = season.objects("episodes").compactMap { ($0["number"] as? NSNumber)?.intValue }
            if let at = seasons.firstIndex(where: { $0.0 == number }) { seasons[at].1 += numbers } else { seasons.append((number, numbers)) }
        }
        let runtime = item.int("runtime") ?? 0
        return SimklRow(kind: kind, id: idOf(ids), imdb: word(ids, "imdb"), mal: word(ids, "mal"), kitsu: word(ids, "kitsu"), tvdb: word(ids, "tvdb"),
                        title: word(item, "title"), year: item.int("year") ?? 0, poster: word(item, "poster"),
                        status: SimklCopy.status(word(row, "status")), addedAt: time(row, "added_to_watchlist_at"), watchedAt: time(row, "last_watched_at"),
                        runtime: runtime > 0 ? runtime : max(0, row.int("runtime") ?? 0), episodes: SimklEpisodes.write(seasons))
    }

    /// Simkl's own id under either of the names it uses; 0 when there is none.
    static func idOf(_ ids: JSONObject?) -> Int64 {
        guard let ids else { return 0 }
        let id = ids.long("simkl") ?? 0
        return id > 0 ? id : ids.long("simkl_id") ?? 0
    }

    private static func word(_ o: JSONObject?, _ key: String) -> String {
        let said = o?.str(key) ?? ""
        return said == "null" ? "" : said
    }

    private static func time(_ o: JSONObject, _ key: String) -> Int64 {
        let said = word(o, key)
        return said.trimmed.isEmpty ? 0 : isoMillis(said)
    }
}

/// Watched episodes in short: "1:1-10,12;2:1-3" is season 1, episodes 1 to 10 and 12, and season 2, episodes 1 to 3.
enum SimklEpisodes {
    static func write(_ seasons: [(Int, [Int])]) -> String {
        seasons.compactMap { season, numbers -> String? in
            var parts: [ClosedRange<Int>] = []
            for n in Set(numbers.filter { $0 >= 0 }).sorted() {
                if let last = parts.last, n == last.upperBound + 1 { parts[parts.count - 1] = last.lowerBound...n } else { parts.append(n...n) }
            }
            if parts.isEmpty { return nil }
            return "\(season):" + parts.map { $0.count == 1 ? "\($0.lowerBound)" : "\($0.lowerBound)-\($0.upperBound)" }.joined(separator: ",")
        }.joined(separator: ";")
    }

    /// Each episode as "season:number". False when [text] is damaged.
    @discardableResult
    static func each(_ text: String, _ take: (String) -> Void) -> Bool {
        if text.isEmpty { return true }
        for season in text.utf8.split(separator: UInt8(ascii: ";"), omittingEmptySubsequences: false) {
            let halves = season.split(separator: UInt8(ascii: ":"), maxSplits: 1, omittingEmptySubsequences: false).map { String(Substring($0)) }
            guard halves.count == 2 else { return false }
            for part in halves[1].utf8.split(separator: UInt8(ascii: ","), omittingEmptySubsequences: false) {
                let ends = part.split(separator: UInt8(ascii: "-"), omittingEmptySubsequences: false).map { Int(String(Substring($0))) }
                guard let from = ends.first ?? nil, let to = ends.last ?? nil, ends.count <= 2 else { return false }
                if from <= to { for n in from...to { take("\(halves[0]):\(n)") } }
            }
        }
        return true
    }
}

/// Simkl's answer to "when did what last change" (sync/activities), kept as it was given.
struct SimklTimes: Sendable {
    let text: String
    /// The newest time of all, exactly as Simkl wrote it; "" for an account where nothing has happened yet.
    let all: String
    /// When paused plays last changed, for every sort of title; nil when Simkl does not say.
    let playback: String?
    private let blocks: [String: [String: String]]

    private static let kinds = ["tv_shows", "anime", "movies"]
    private static let lists = ["watching", "plantowatch", "hold", "completed", "dropped", "notinteresting"]

    /// Nil when the answer is not Simkl's list of times.
    init?(_ text: String) {
        guard let o = parseObject(text), o["error"] == nil, o["all"] != nil else { return nil }
        self.text = text
        all = Self.time(o["all"]) ?? ""
        var found: [String: [String: String]] = [:]
        for kind in Self.kinds { found[kind] = o.obj(kind)?.compactMapValues(Self.time) ?? [:] }
        blocks = found
        playback = Self.kinds.contains { o.obj($0)?["playback"] != nil } ? Self.kinds.map { found[$0]?["playback"] ?? "" }.joined(separator: "|") : nil
    }

    private static func time(_ value: Any?) -> String? {
        let said = (value as? String) ?? (value as? NSNumber)?.stringValue ?? ""
        return said.trimmed.isEmpty ? nil : said
    }

    /// Whether a title came, moved between lists or had an episode marked since [before].
    func listsMoved(_ before: SimklTimes) -> Bool { Self.lists.contains { moved(before, $0) } }

    /// Whether a title was taken out of the library since [before].
    func removedMoved(_ before: SimklTimes) -> Bool { moved(before, "removed_from_list") }

    private func moved(_ before: SimklTimes, _ key: String) -> Bool { Self.kinds.contains { blocks[$0]?[key] != before.blocks[$0]?[key] } }
}

/// What Simkl answered when a title was put on a list: its own id there (0 when it says none) and the list.
struct SimklPlaced: Equatable, Sendable {
    let id: Int64
    let status: String

    /// Nil when Simkl does not know the title, or when only the next look can tell where it went.
    static func of(_ answer: String, _ title: MetaPreview, _ list: String) -> SimklPlaced? {
        let o = parseObject(answer)
        if let o, notFound(o, title) { return nil }
        let added = o?.obj("added")
        let row = ((added?.objects(title.type == "movie" ? SimklCopy.movies : SimklCopy.shows) ?? []) + (added?.objects(SimklCopy.anime) ?? [])).first
        guard let status = row?.text("to").map(SimklCopy.status) ?? SimklCopy.placedOn(title.type, list) else { return nil }
        return SimklPlaced(id: SimklRow.idOf(row?.obj("ids")), status: status)
    }

    /// Whether Simkl's answer to a write says that it could not find [title].
    static func notFound(_ answer: JSONObject, _ title: MetaPreview) -> Bool {
        guard let lost = answer.obj("not_found") else { return false }
        return SimklCopy.kinds.contains { kind in lost.objects(kind).contains { $0.obj("ids")?.str("imdb") == title.id } }
    }
}

/**
 * The profile's Simkl library as last read (396), with the [times] Simkl gave just before that read. Every reader in the
 * app answers from it, so Simkl is asked for its lists once and then only for what changed ([SimklLook]). Never changed in
 * place: a change gives a new copy.
 */
final class SimklCopy: Sendable {
    let rows: [SimklRow]
    let times: SimklTimes

    private init(rows: [SimklRow], times: SimklTimes) {
        self.rows = rows
        self.times = times
    }

    /// The titles sort by sort, in the order the app has always shown them.
    static func of(_ rows: [SimklRow], _ times: SimklTimes) -> SimklCopy {
        SimklCopy(rows: kinds.flatMap { kind in rows.filter { $0.kind == kind } }, times: times)
    }

    /// One of the five lists as the app's cards; two seasons of an anime under one id are one card.
    func cards(_ status: String, _ animePrefix: String) -> [MetaPreview] {
        rows.filter { $0.status == status }.compactMap { $0.preview(animePrefix) }.distinct { $0.id }
    }

    /// Every title on the five lists for the Library, each with when it was put on its list or else last watched.
    func library(_ animePrefix: String, requests: Int) -> ServiceLibrary {
        let titles = rows.compactMap { row -> ServiceTitle? in
            let at = row.addedAt > 0 ? row.addedAt : row.watchedAt
            return row.preview(animePrefix).map { ServiceTitle(title: $0, listedAt: at > 0 ? at : nil) }
        }
        return ServiceLibrary(titles: titles, skipped: rows.count - titles.count, requests: requests)
    }

    /// Every film and episode marked watched: "tt…" and "tt…:season:episode".
    func watched() -> Set<String> {
        var out = Set<String>()
        eachWatched { key, _ in out.insert(key) }
        return out
    }

    /// [watched] with the running time Simkl gives for the film or the series, where it gives one.
    func minutes() -> [String: Int?] {
        var out: [String: Int?] = [:]
        eachWatched { key, row in out[key] = .some(row.runtime > 0 ? row.runtime : nil) }
        return out
    }

    private func eachWatched(_ take: (String, SimklRow) -> Void) {
        for row in rows where row.imdb.hasPrefix("tt") {
            if row.kind == Self.movies {
                if row.status == Self.completed { take(row.imdb, row) }
            } else {
                SimklEpisodes.each(row.episodes) { take("\(row.imdb):\($0)", row) }
            }
        }
    }

    /**
     * With what Simkl says has changed: a title already here is replaced where it stands, a new one comes first. What this
     * TV put here by itself is in such an answer too, so its own stand-in goes.
     */
    func with(_ changed: [SimklRow]) -> SimklCopy {
        if changed.isEmpty && !rows.contains(where: \.own) { return self }
        var byId = InOrder<Int64, SimklRow>()
        for row in changed where row.id > 0 { byId[row.id] = row }
        let without = changed.filter { $0.id <= 0 }
        let imdbs = Set(changed.map(\.imdb))
        let kept = rows.compactMap { row -> SimklRow? in
            if row.own { return nil }
            if row.id > 0 {
                guard let new = byId[row.id] else { return row }
                byId[row.id] = nil
                return new
            }
            // A title without Simkl's id, which Simkl always gives: the same IMDb id is the same title.
            return imdbs.contains(row.imdb) ? nil : row
        }
        return Self.of(byId.values + without + kept, times)
    }

    /// The same titles, as they stood at [newer].
    func asOf(_ newer: SimklTimes) -> SimklCopy { SimklCopy(rows: rows, times: newer) }

    /// Only the titles Simkl still has, by its own ids.
    func only(_ ids: Set<Int64>) -> SimklCopy {
        let left = rows.filter { $0.id <= 0 || ids.contains($0.id) }
        return left.count == rows.count ? self : SimklCopy(rows: left, times: times)
    }

    /**
     * With [title] on the list [placed] says, as Simkl has just confirmed. The seasons of an anime are titles of their own at
     * Simkl under one IMDb id: only the one Simkl named is touched, and when it named none the next look tells.
     */
    func placed(_ title: MetaPreview, _ placed: SimklPlaced, _ at: Int64) -> SimklCopy {
        let same = rows.indices.filter { rows[$0].goesBy(title.id) }
        let here: Int?
        if placed.id > 0 {
            here = rows.firstIndex { $0.id == placed.id } ?? same.first { rows[$0].id <= 0 }
        } else if same.contains(where: { rows[$0].kind == Self.anime }) {
            return self
        } else {
            here = same.first
        }
        if let here {
            var moved = rows
            moved[here].status = placed.status
            return SimklCopy(rows: moved, times: times)
        }
        if !title.id.hasPrefix("tt") { return self }
        let new = SimklRow(kind: title.type == "movie" ? Self.movies : Self.shows, id: placed.id, imdb: title.id, title: title.name,
                           year: title.releaseInfo.flatMap { Int($0.prefix(4)) } ?? 0, status: placed.status, addedAt: at, own: true)
        return Self.of([new] + rows, times)
    }

    /// Without [title], as Simkl has just confirmed; where several go by its id (an anime's seasons) the next look tells which.
    func without(_ title: MetaPreview) -> SimklCopy {
        let same = rows.indices.filter { rows[$0].goesBy(title.id) }
        guard same.count == 1 else { return self }
        var left = rows
        left.remove(at: same[0])
        return SimklCopy(rows: left, times: times)
    }

    // MARK: The file

    /// As kept in a file: the form's number, Simkl's times, a line a title, and a last line that shows it is whole.
    var text: String {
        var out = Self.form + "\n" + Self.escaped(times.text) + "\n"
        for r in rows {
            let fields = [r.kind, String(r.id), r.imdb, r.mal, r.kitsu, r.tvdb, r.title, String(r.year), r.poster, r.status,
                          String(r.addedAt), String(r.watchedAt), String(r.runtime), r.episodes, r.own ? "1" : ""]
            out += fields.map(Self.escaped).joined(separator: "\t") + "\n"
        }
        return out + "\(Self.end)\(rows.count)\n"
    }

    /// A file as [text] left it; nil when it is of another form, cut off or damaged, and is then read anew.
    static func read(_ text: String) -> SimklCopy? {
        var lines = text.utf8.split(separator: UInt8(ascii: "\n"), omittingEmptySubsequences: false)
        guard lines.popLast()?.isEmpty == true, lines.count >= 3, String(Substring(lines[0])) == form,
              let times = SimklTimes(plain(lines[1])) else { return nil }
        let last = String(Substring(lines[lines.count - 1]))
        guard last.hasPrefix(end), Int(last.dropFirst(end.count)) == lines.count - 3 else { return nil }
        var rows: [SimklRow] = []
        rows.reserveCapacity(lines.count - 3)
        for line in lines[2..<(lines.count - 1)] {
            let f = line.split(separator: UInt8(ascii: "\t"), omittingEmptySubsequences: false).map(plain)
            guard f.count == fields, kinds.contains(f[0]), let id = Int64(f[1]), let year = Int(f[7]), let addedAt = Int64(f[10]),
                  let watchedAt = Int64(f[11]), let runtime = Int(f[12]),
                  // A damaged list of episodes is found here, not later while it is being counted.
                  SimklEpisodes.each(f[13], { _ in }) else { return nil }
            rows.append(SimklRow(kind: f[0], id: id, imdb: f[2], mal: f[3], kitsu: f[4], tvdb: f[5], title: f[6], year: year, poster: f[8],
                                 status: f[9], addedAt: addedAt, watchedAt: watchedAt, runtime: runtime, episodes: f[13], own: f[14] == "1"))
        }
        return SimklCopy(rows: rows, times: times)
    }

    private static func escaped(_ text: String) -> String {
        guard text.utf8.contains(where: { $0 == 92 || $0 == 9 || $0 == 10 || $0 == 13 }) else { return text }
        var out = String.UnicodeScalarView()
        for c in text.unicodeScalars {
            switch c {
            case "\\": out.append(contentsOf: "\\\\".unicodeScalars)
            case "\t": out.append(contentsOf: "\\t".unicodeScalars)
            case "\n": out.append(contentsOf: "\\n".unicodeScalars)
            case "\r": out.append(contentsOf: "\\r".unicodeScalars)
            default: out.append(c)
            }
        }
        return String(out)
    }

    private static func plain(_ part: Substring.UTF8View) -> String {
        let text = String(Substring(part))
        guard part.contains(92) else { return text }
        var out = String.UnicodeScalarView()
        var scalars = text.unicodeScalars.makeIterator()
        while let c = scalars.next() {
            guard c == "\\", let next = scalars.next() else { out.append(c); continue }
            switch next {
            case "t": out.append("\t")
            case "n": out.append("\n")
            case "r": out.append("\r")
            default: out.append(next)
            }
        }
        return String(out)
    }

    // MARK: Simkl's words

    static let movies = "movies", shows = "shows", anime = "anime"
    static let kinds = [movies, shows, anime]
    static let plan = "plantowatch", completed = "completed"
    private static let watching = "watching", hold = "hold", dropped = "dropped"
    /// What Simkl tells older apps instead of "dropped".
    private static let droppedBefore = "notinteresting"
    private static let form = "morivia-simkl 1"
    private static let end = "end "
    private static let fields = 15

    /// The lists a sort of title can be on: a film is never being watched or on hold at Simkl.
    static func lists(_ kind: String) -> [String] {
        kind == movies ? [plan, completed, dropped] : [watching, plan, hold, completed, dropped]
    }

    static func status(_ simkl: String) -> String { simkl == droppedBefore ? dropped : simkl }

    /// Where a title ends up when it is put on [list]: Simkl counts a film that is "watching" as seen, and promises nothing
    /// for a film on hold, where the next look tells.
    static func placedOn(_ type: String, _ list: String) -> String? {
        if type != "movie" { return list }
        return list == watching ? completed : list == hold ? nil : list
    }
}
