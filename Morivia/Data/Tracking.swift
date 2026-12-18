import Foundation
import Observation

// The tracking services' shared types, Trakt and MDBList. The same addresses, JSON and settings names as the
// Android app, so a profile's accounts mean the same on both.

// MARK: - Shared types

/// One list of a tracking service, such as a watchlist.
struct TrackList: Identifiable, Hashable {
    let id: String
    let name: String
}

/// What [TraktStore.duplicates] found: all plays, repeats at the same moment, and later repeats.
struct TraktDuplicates: Equatable {
    let plays: Int
    let sameTime: [Int64]
    let later: [Int64]
}

/// What a service knows about the viewer's watching, to be copied onto this device.
struct TrackHistory {
    var watched: Set<String>
    var progress: [WatchEntry]
}

/// What a Trakt account has watched in all.
struct TraktStats: Equatable {
    let movies: Int
    let shows: Int
    let episodes: Int
    let hours: Int
}

/// A list the viewer made themselves. An empty id is a list not yet created.
struct OwnList: Identifiable, Hashable {
    var id: String
    var name: String
    var description: String
    var privacy: String
}

/// A code to approve on Trakt's page.
struct TraktCode: Equatable {
    let code: String
    let url: String
    let device: String
    let expiresInSeconds: Int
    let intervalSeconds: Int
}

/// One site's rating of a title, as MDBList reports it; [id] is one of [MdblistStore.sites].
struct SiteRating: Identifiable, Hashable {
    let id: String
    let site: String
    let text: String
}

/// A code to approve on MDBList's page; [qr] is that page with the code already filled in.
struct MdblistCode: Equatable {
    let code: String
    let url: String
    let qr: String
    let device: String
    let expiresInSeconds: Int
    let intervalSeconds: Int
}

/// The service will never accept this sign-in or key.
struct TrackingRefused: Error {}

/// A tracking service whose lists the Library can show.
@MainActor
protocol TrackSource: AnyObject {
    var label: String { get }
    var connected: Bool { get }
    func lists() async throws -> [TrackList]
    func items(_ listId: String) async throws -> [MetaPreview]
    /// Puts a title on the service's watchlist or takes it off.
    func watchlist(_ title: MetaPreview, add: Bool) async throws
}

/// The list id every service uses for its watchlist.
let trackWatchlistId = "watchlist"

/// The watchlist, named in the app's language.
func watchlistList() -> TrackList { TrackList(id: trackWatchlistId, name: L("list_watchlist")) }

/// The poster for an IMDb id, from the artwork server the add-on catalogs use.
func trackedPoster(_ imdb: String) -> String { "https://images.metahub.space/poster/medium/\(imdb)/img" }

func trackedTitle(_ imdb: String, movie: Bool, name: String, year: Int, genres: [String] = []) -> MetaPreview {
    let release: String? = year > 0 ? String(year) : nil
    return MetaPreview(
        id: imdb,
        type: movie ? "movie" : "series",
        name: name,
        poster: trackedPoster(imdb),
        releaseInfo: release,
        genres: genres
    )
}

/// A Trakt genre ("science-fiction") as it reads on screen ("Science Fiction").
func traktGenre(_ slug: String) -> String {
    let words: [String] = slug.split(separator: "-").map(String.init).filter { !$0.trimmed.isEmpty }
    return words.map { word -> String in word.prefix(1).uppercased() + word.dropFirst() }.joined(separator: " ")
}

/// Milliseconds for an ISO time such as "2024-05-01T20:15:00.000Z", read as UTC; 0 when it cannot be read.
func isoMillis(_ text: String) -> Int64 {
    let f = DateFormatter()
    f.locale = Locale(identifier: "en_US_POSIX")
    f.timeZone = TimeZone(identifier: "UTC")
    f.dateFormat = "yyyy-MM-dd'T'HH:mm:ss"
    guard let date = f.date(from: String(text.prefix(19))) else { return 0 }
    return Int64(date.timeIntervalSince1970 * 1000)
}

/// The build-time keys of the tracking services; an empty key means the service is not offered.
enum TrackingKeys {
    static let traktId: String = plist("MoriviaTraktID")
    static let traktSecret: String = plist("MoriviaTraktSecret")
    static let simklId: String = plist("MoriviaSimklID")
    static let mdblistId: String = plist("MoriviaMdblistID")

    private static func plist(_ key: String) -> String {
        let value: String = (Bundle.main.object(forInfoDictionaryKey: key) as? String) ?? ""
        return value.trimmed
    }
}

/// A body of JSON for a request.
func trackBody(_ value: Any) -> Data { Data(jsonString(value).utf8) }

/// A body of form fields for a request.
func trackForm(_ fields: [(String, String)]) -> Data {
    let text: String = fields.map { "\(urlEncode($0.0))=\(urlEncode($0.1))" }.joined(separator: "&")
    return Data(text.utf8)
}

/// The objects of a JSON array; other values are left out.
func trackObjects(_ value: Any?) -> [JSONObject] {
    ((value as? [Any]) ?? []).compactMap { $0 as? JSONObject }
}

/// Adds query fields to an address that may already have some.
func trackQuery(_ url: String, _ fields: [(String, String)]) -> String {
    guard !fields.isEmpty else { return url }
    let joiner: String = url.contains("?") ? "&" : "?"
    let text: String = fields.map { "\(urlEncode($0.0))=\(urlEncode($0.1))" }.joined(separator: "&")
    return url + joiner + text
}

/// A JSON object as text with its keys in order, so two reads of the same row compare equal.
private func canonicalJSON(_ o: JSONObject) -> String {
    guard let data = try? JSONSerialization.data(withJSONObject: o, options: [.sortedKeys]) else { return "" }
    return String(decoding: data, as: UTF8.self)
}

extension Array {
    /// The elements in runs of [size] (Kotlin's chunked).
    fileprivate func trackChunks(_ size: Int) -> [[Element]] {
        guard size > 0, !isEmpty else { return isEmpty ? [] : [self] }
        return stride(from: 0, to: count, by: size).map { start -> [Element] in
            Array(self[start..<Swift.min(start + size, count)])
        }
    }
}

/// The JSON for a title by its IMDb id, under "movies" or "shows" as the title's kind says.
private func titleBody(_ title: MetaPreview, rating: Int? = nil, extra: JSONObject = [:]) -> JSONObject {
    var entry: JSONObject = ["ids": ["imdb": title.id]]
    if let rating { entry["rating"] = rating }
    for (k, v) in extra { entry[k] = v }
    let kind: String = title.type == "movie" ? "movies" : "shows"
    return [kind: [entry]]
}

// MARK: - Trakt

private let traktPageSize = 250
private let traktMaxPages = 100

/// The profile's Trakt account (https://trakt.docs.apiary.io): connect by code, report playback, read lists and history.
@MainActor @Observable
final class TraktStore: TrackSource {
    @ObservationIgnored private var profileId: String?
    private var token: String?

    let label = "Trakt"
    var available: Bool { !TrackingKeys.traktId.isEmpty }
    var connected: Bool { token != nil }

    /// The connected account's name, for "Connected as"; empty until Trakt has told it.
    private(set) var userName = ""

    /// True when Trakt refused the sign-in even after renewing it: the profile has to connect again.
    private(set) var expired = false

    /// The renewal running now; the next one waits for it, because refresh tokens work only once.
    @ObservationIgnored private var renewTail: Task<Void, Never>?

    private func prefs(_ id: String) -> Prefs { Prefs.named("morivia_trakt_\(id)") }

    func loadFor(_ id: String) {
        profileId = id
        expired = false
        let p: Prefs = prefs(id)
        token = p.string("token")
        userName = p.string("name", "")
    }

    func deleteFor(_ id: String) {
        prefs(id).clear()
        if id == profileId {
            token = nil
            userName = ""
        }
    }

    func disconnect() {
        token = nil
        userName = ""
        if let profileId { prefs(profileId).clear() }
    }

    /// Asks Trakt for the account's name once it is not known yet.
    func refreshName() async throws {
        if token == nil || !userName.trimmed.isEmpty { return }
        let owner: String? = profileId
        let text: String = try await call("users/settings")
        guard let user = parseObject(text)?.obj("user") else { return }
        let username: String = user.str("username")
        let name: String = username.trimmed.isEmpty ? user.str("name") : username
        if name.trimmed.isEmpty || owner != profileId { return }
        userName = name
        if let owner { prefs(owner).put("name", name) }
    }

    func startCode() async throws -> TraktCode {
        let body: JSONObject = ["client_id": TrackingKeys.traktId]
        let (_, text) = try await auth("oauth/device/code", body)
        guard let o = parseObject(text) else { throw HttpError(code: 0, message: "not JSON") }
        let code: String = o.str("user_code")
        let device: String = o.str("device_code")
        if code.isEmpty || device.isEmpty { throw HttpError(code: 0, message: "no code") }
        let page: String = o.str("verification_url")
        return TraktCode(
            code: code,
            url: page.trimmed.isEmpty ? "https://trakt.tv/activate" : page,
            device: device,
            expiresInSeconds: o.int("expires_in") ?? 600,
            intervalSeconds: max(3, o.int("interval") ?? 5)
        )
    }

    /// True once the code is approved. Throws [TrackingRefused] when Trakt will never accept it.
    func checkCode(_ code: TraktCode) async throws -> Bool {
        var body: JSONObject = ["code": code.device, "client_id": TrackingKeys.traktId]
        if !TrackingKeys.traktSecret.isEmpty { body["client_secret"] = TrackingKeys.traktSecret }
        let (status, text) = try await auth("oauth/device/token", body)
        // 400: not approved yet. 429: asking too often.
        if status == 400 || status == 429 { return false }
        if status != 200 { throw TrackingRefused() }
        guard let o = parseObject(text) else { throw HttpError(code: 0, message: "not JSON") }
        try keep(o, owner: profileId)
        return true
    }

    /// Keeps a new sign-in for [owner]; when another profile opened meanwhile, it is stored for [owner] only.
    private func keep(_ o: JSONObject, owner: String?) throws {
        let access: String = o.str("access_token")
        if access.isEmpty { throw HttpError(code: 0, message: "no token") }
        if let owner {
            let seconds: Int64 = o.long("expires_in") ?? 604_800
            let until: Int64 = nowMs() + seconds * 1000
            let refresh: String = o.str("refresh_token")
            prefs(owner).edit { e in
                e.put("token", access)
                e.put("refresh", refresh)
                e.put("until", NSNumber(value: until))
            }
        }
        if owner != profileId { return }
        expired = false
        token = access
    }

    private func auth(_ path: String, _ body: JSONObject) async throws -> (code: Int, text: String) {
        try await MoriviaHttp.send("POST", "https://auth.trakt.tv/\(path)", body: trackBody(body))
    }

    /// The access token, renewed when it is about to run out, or at once when [force] (Trakt refused it).
    /// Refresh tokens work only once, so one renewal runs at a time and the others take its result.
    private func access(force: Bool = false) async throws -> String {
        let previous: Task<Void, Never>? = renewTail
        let task = Task<String, Error> { @MainActor in
            await previous?.value
            return try await self.renewIfNeeded(force: force)
        }
        renewTail = Task { @MainActor in _ = try? await task.value }
        return try await task.value
    }

    private func renewIfNeeded(force: Bool) async throws -> String {
        guard let owner = profileId else { throw HttpError(code: 0, message: "no profile") }
        let p: Prefs = prefs(owner)
        guard let before = token else { throw HttpError(code: 0, message: "not connected") }
        // Another call renewed it while this one waited.
        let current: String = p.string("token") ?? before
        if force && current != before { return current }
        if !force && nowMs() < p.long("until", 0) - 3_600_000 { return current }
        var body: JSONObject = [
            "refresh_token": p.string("refresh", ""),
            "client_id": TrackingKeys.traktId,
            "redirect_uri": "urn:ietf:wg:oauth:2.0:oob",
            "grant_type": "refresh_token"
        ]
        if !TrackingKeys.traktSecret.isEmpty { body["client_secret"] = TrackingKeys.traktSecret }
        let (status, text) = try await auth("oauth/token", body)
        if status != 200 { return current }
        guard let o = parseObject(text) else { return current }
        try keep(o, owner: owner)
        return p.string("token") ?? current
    }

    private func call(_ path: String, body: Any? = nil, method: String? = nil) async throws -> String {
        let verb: String = method ?? (body != nil ? "POST" : "GET")
        let data: Data? = body.map { trackBody($0) }
        let url = "https://api.trakt.tv/\(path)"
        func headers(_ bearer: String) -> [String: String] {
            ["trakt-api-version": "2", "trakt-api-key": TrackingKeys.traktId, "Authorization": "Bearer \(bearer)"]
        }
        let first: String = try await access()
        var answer = try await MoriviaHttp.send(verb, url, headers: headers(first), body: data)
        // A token Trakt no longer takes is renewed once and the call made again.
        if answer.code == 401 {
            let renewed: String = try await access(force: true)
            answer = try await MoriviaHttp.send(verb, url, headers: headers(renewed), body: data)
        }
        if answer.code == 401 { expired = true }
        if !(200..<300).contains(answer.code) { throw HttpError(code: answer.code, message: "HTTP \(answer.code)") }
        return answer.text
    }

    private func array(_ path: String) async throws -> [JSONObject] {
        let text: String = try await call(path)
        return trackObjects(parseJSON(text))
    }

    /// Deletes the title's paused positions, so Continue Watching does not bring it back.
    func removePlayback(_ titleId: String) async throws {
        let rows: [JSONObject] = try await array("sync/playback")
        for row in rows where title(row)?.id == titleId {
            let id: Int64 = row.long("id") ?? 0
            _ = try await call("sync/playback/\(id)", method: "DELETE")
        }
    }

    private func title(_ o: JSONObject) -> MetaPreview? {
        let movie: JSONObject? = o.obj("movie")
        guard let item = movie ?? o.obj("show") else { return nil }
        let imdb: String = item.obj("ids")?.str("imdb") ?? ""
        if !imdb.hasPrefix("tt") { return nil }
        // With "extended=full" Trakt names the title's genres, which the Library can then choose between.
        let raw: [String] = ((item["genres"] as? [Any]) ?? []).compactMap { $0 as? String }
        let genres: [String] = raw.filter { !$0.trimmed.isEmpty }.map { traktGenre($0) }
        return trackedTitle(imdb, movie: movie != nil, name: item.str("title"), year: item.int("year") ?? 0, genres: genres)
    }

    /// A list Trakt may hand out in pages: pages are asked for until one comes back short.
    /// A page that starts like the one before means Trakt sent the whole list at once.
    private func allPages(_ path: String) async throws -> [JSONObject] {
        var all: [JSONObject] = []
        var previous: String?
        for page in 1...traktMaxPages {
            let joiner: String = path.contains("?") ? "&" : "?"
            let rows: [JSONObject] = try await array("\(path)\(joiner)page=\(page)&limit=\(traktPageSize)")
            let first: String? = rows.first.map { canonicalJSON($0) }
            if rows.isEmpty || first == previous { break }
            all.append(contentsOf: rows)
            previous = first
            if rows.count < traktPageSize { break }
        }
        return all
    }

    func lists() async throws -> [TrackList] {
        let rows: [JSONObject] = try await array("users/me/lists")
        let own: [TrackList] = rows.compactMap { o -> TrackList? in
            let id: String = o.obj("ids")?.str("trakt") ?? ""
            return id.trimmed.isEmpty ? nil : TrackList(id: id, name: o.str("name"))
        }
        return [watchlistList()] + own
    }

    func items(_ listId: String) async throws -> [MetaPreview] {
        var rows: [JSONObject]
        if listId == trackWatchlistId {
            let movies: [JSONObject] = try await array("sync/watchlist/movies?extended=full")
            let shows: [JSONObject] = try await array("sync/watchlist/shows?extended=full")
            rows = movies + shows
        } else {
            rows = try await array("users/me/lists/\(listId)/items/movie,show?extended=full")
        }
        rows.sort { $0.str("listed_at") > $1.str("listed_at") }
        let titles: [MetaPreview] = rows.compactMap { title($0) }
        return titles.distinct { $0.id }
    }

    func watchlist(_ title: MetaPreview, add: Bool) async throws {
        _ = try await call(add ? "sync/watchlist" : "sync/watchlist/remove", body: titleBody(title))
    }

    /// Gives the title a score from 1 to 10, or takes the score away.
    func rate(_ title: MetaPreview, stars: Int?) async throws {
        _ = try await call(stars != nil ? "sync/ratings" : "sync/ratings/remove", body: titleBody(title, rating: stars))
    }

    /// Every score the viewer has given films and series on Trakt, by IMDb id.
    func myRatings() async throws -> [String: Int] {
        let movies: [JSONObject] = try await array("sync/ratings/movies")
        let shows: [JSONObject] = try await array("sync/ratings/shows")
        var scores: [String: Int] = [:]
        for o in movies + shows {
            guard let id = title(o)?.id else { continue }
            let stars: Int = o.int("rating") ?? 0
            if (1...10).contains(stars) { scores[id] = stars }
        }
        return scores
    }

    /// Sends scores whose kind is not known (films or series): each id is offered as both, and
    /// Trakt keeps the one that matches.
    func rateAll(_ scores: [String: Int]) async throws {
        if scores.isEmpty { return }
        let entries: [JSONObject] = scores.map { pair -> JSONObject in ["ids": ["imdb": pair.key], "rating": pair.value] }
        let body: JSONObject = ["movies": entries, "shows": entries]
        _ = try await call("sync/ratings", body: body)
    }

    /// The viewer's own lists, which can be changed (the watchlist is not one of them).
    func ownLists() async throws -> [OwnList] {
        let rows: [JSONObject] = try await array("users/me/lists")
        return rows.compactMap { o -> OwnList? in
            let id: Int64 = o.obj("ids")?.long("trakt") ?? 0
            if id <= 0 { return nil }
            let privacy: String = o.isNull("privacy") ? "private" : o.str("privacy")
            return OwnList(id: String(id), name: o.str("name"), description: o.str("description"), privacy: privacy)
        }
    }

    func saveList(_ list: OwnList) async throws {
        let body: JSONObject = ["name": list.name, "description": list.description, "privacy": list.privacy]
        if list.id.isEmpty {
            _ = try await call("users/me/lists", body: body)
        } else {
            _ = try await call("users/me/lists/\(list.id)", body: body, method: "PUT")
        }
    }

    func deleteList(_ id: String) async throws {
        _ = try await call("users/me/lists/\(id)", method: "DELETE")
    }

    func reorderLists(_ ids: [String]) async throws {
        let rank: [Int64] = ids.compactMap { Int64($0) }
        _ = try await call("users/me/lists/reorder", body: ["rank": rank])
    }

    func listItem(_ listId: String, _ title: MetaPreview, add: Bool) async throws {
        let path: String = "users/me/lists/\(listId)/items" + (add ? "" : "/remove")
        _ = try await call(path, body: titleBody(title))
    }

    /// How much the account has watched: movies, series, episodes and hours.
    func stats() async throws -> TraktStats {
        let text: String = try await call("users/me/stats")
        let o: JSONObject = parseObject(text) ?? [:]
        let movies: JSONObject? = o.obj("movies")
        let episodes: JSONObject? = o.obj("episodes")
        let movieMinutes: Int64 = movies?.long("minutes") ?? 0
        let episodeMinutes: Int64 = episodes?.long("minutes") ?? 0
        let hours: Int = Int((movieMinutes + episodeMinutes) / 60)
        let shows: Int = o.obj("shows")?.int("watched") ?? 0
        return TraktStats(movies: movies?.int("watched") ?? 0, shows: shows, episodes: episodes?.int("watched") ?? 0, hours: hours)
    }

    /// Adds watched films ("tt…") and episodes ("tt…:season:episode") to the viewer's Trakt history,
    /// dated at their release. Returns how many films and episodes Trakt took.
    func addHistory(_ keys: [String], dates: [String: String] = [:]) async throws -> (films: Int, episodes: Int) {
        let movies: [String] = keys.filter { $0.hasPrefix("tt") && !$0.contains(":") }
        var episodes: [(imdb: String, season: Int, episode: Int)] = []
        for k in keys where k.hasPrefix("tt") {
            let parts: [String] = k.split(separator: ":", omittingEmptySubsequences: false).map(String.init)
            guard parts.count == 3, let s = Int(parts[1]), let e = Int(parts[2]) else { continue }
            episodes.append((parts[0], s, e))
        }
        var films = 0
        var parts = 0
        for chunk in movies.trackChunks(200) {
            let list: [JSONObject] = chunk.map { id -> JSONObject in ["watched_at": dates[id] ?? "released", "ids": ["imdb": id]] }
            let text: String = try await call("sync/history", body: ["movies": list])
            films += parseObject(text)?.obj("added")?.int("movies") ?? 0
        }
        // Episodes by series, in the order the series first appear.
        var order: [String] = []
        var byShow: [String: [(imdb: String, season: Int, episode: Int)]] = [:]
        for e in episodes {
            if byShow[e.imdb] == nil { order.append(e.imdb) }
            byShow[e.imdb, default: []].append(e)
        }
        for shows in order.trackChunks(40) {
            var list: [JSONObject] = []
            for imdb in shows {
                let eps = byShow[imdb] ?? []
                var seasonOrder: [Int] = []
                var bySeason: [Int: [Int]] = [:]
                for e in eps {
                    if bySeason[e.season] == nil { seasonOrder.append(e.season) }
                    bySeason[e.season, default: []].append(e.episode)
                }
                let seasons: [JSONObject] = seasonOrder.map { season -> JSONObject in
                    let numbers: [JSONObject] = (bySeason[season] ?? []).map { number -> JSONObject in
                        ["number": number, "watched_at": dates["\(imdb):\(season):\(number)"] ?? "released"]
                    }
                    return ["number": season, "episodes": numbers]
                }
                list.append(["ids": ["imdb": imdb], "seasons": seasons])
            }
            let text: String = try await call("sync/history", body: ["shows": list])
            parts += parseObject(text)?.obj("added")?.int("episodes") ?? 0
        }
        return (films, parts)
    }

    /// Plays in the viewer's Trakt history that repeat another play of the same film or episode.
    /// The earliest play of each stays; [sameTime] are repeats logged at the very same moment (copies
    /// made by an import), the rest are later plays of something already watched.
    func duplicates() async throws -> TraktDuplicates {
        let rows: [JSONObject] = try await allPages("sync/history")
        var plays: [(key: String, at: String, id: Int64)] = []
        for row in rows {
            let id: Int64 = row.long("id") ?? 0
            if id <= 0 { continue }
            let at: String = row.str("watched_at")
            var key: String?
            switch row.str("type") {
            case "movie": key = row.obj("movie")?.obj("ids")?.long("trakt").map { "m\($0)" }
            case "episode": key = row.obj("episode")?.obj("ids")?.long("trakt").map { "e\($0)" }
            default: key = nil
            }
            guard let key else { continue }
            plays.append((key, at, id))
        }
        // When rows are added or removed while the pages are read, Trakt hands some rows out twice (and skips
        // others). A read like that cannot say what repeats, so nothing is offered for removal.
        let ids: Set<Int64> = Set(plays.map { $0.id })
        if ids.count != plays.count { throw HttpError(code: 0, message: "Trakt history changed while it was read") }
        var groups: [String: [(key: String, at: String, id: Int64)]] = [:]
        var order: [String] = []
        for p in plays {
            if groups[p.key] == nil { order.append(p.key) }
            groups[p.key, default: []].append(p)
        }
        var same: [Int64] = []
        var later: [Int64] = []
        for key in order {
            let group = groups[key] ?? []
            if group.count < 2 { continue }
            let sorted = group.sorted { a, b in a.at != b.at ? a.at < b.at : a.id < b.id }
            let first = sorted[0]
            for p in sorted.dropFirst() {
                if p.at == first.at { same.append(p.id) } else { later.append(p.id) }
            }
        }
        return TraktDuplicates(plays: plays.count, sameTime: same, later: later)
    }

    /// Removes plays from the viewer's Trakt history by their history ids; returns how many Trakt removed.
    func removePlays(_ ids: [Int64]) async throws -> Int {
        var removed = 0
        for chunk in ids.trackChunks(500) {
            let text: String = try await call("sync/history/remove", body: ["ids": chunk])
            let deleted: JSONObject? = parseObject(text)?.obj("deleted")
            let movies: Int = deleted?.int("movies") ?? 0
            let episodes: Int = deleted?.int("episodes") ?? 0
            removed += movies + episodes
        }
        return removed
    }

    /// Watched videos and the playback positions Trakt has saved.
    func history() async throws -> TrackHistory {
        var watched = Set<String>()
        let movies: [JSONObject] = try await allPages("sync/watched/movies")
        let shows: [JSONObject] = try await allPages("sync/watched/shows")
        for o in movies {
            if let t = title(o) { watched.insert(t.id) }
        }
        for o in shows {
            guard let show = title(o) else { continue }
            for season in o.objects("seasons") {
                let s: Int = season.int("number") ?? 0
                for e in season.objects("episodes") {
                    watched.insert("\(show.id):\(s):\(e.int("number") ?? 0)")
                }
            }
        }
        // Trakt no longer lists the seasons with the watched shows: the episodes come from the history then.
        if !shows.isEmpty && !shows.contains(where: { $0["seasons"] != nil }) {
            let rows: [JSONObject] = try await allPages("sync/history/episodes")
            for row in rows {
                let show: String = row.obj("show")?.obj("ids")?.str("imdb") ?? ""
                guard show.hasPrefix("tt"), let episode = row.obj("episode") else { continue }
                watched.insert("\(show):\(episode.int("season") ?? 0):\(episode.int("number") ?? 0)")
            }
        }
        let paused: [JSONObject] = try await array("sync/playback?extended=full")
        let progress: [WatchEntry] = paused.compactMap { o -> WatchEntry? in
            guard let found = self.title(o) else { return nil }
            let episode: JSONObject? = o.obj("episode")
            let movie: JSONObject? = o.obj("movie")
            let minutes: Int = (episode ?? movie)?.int("runtime") ?? 0
            if minutes <= 0 { return nil }
            let duration: Int64 = Int64(minutes) * 60_000
            let season: Int? = episode.map { $0.int("season") ?? 0 }
            let number: Int? = episode.map { $0.int("number") ?? 0 }
            let videoId: String = episode != nil ? "\(found.id):\(season ?? 0):\(number ?? 0)" : found.id
            let percent: Double = o.double("progress") ?? 0
            return WatchEntry(
                videoId: videoId,
                title: found,
                season: season,
                episode: number,
                videoTitle: episode.map { $0.str("title") },
                released: nil,
                positionMs: Int64(Double(duration) * percent / 100),
                durationMs: duration,
                updatedAt: isoMillis(o.str("paused_at"))
            )
        }
        return TrackHistory(watched: watched, progress: progress)
    }

    /// Reports playback: action is "start", "pause" or "stop". Trakt marks it watched near the end.
    func scrobble(_ action: String, meta: MetaDetail, video: Video?, percent: Float) {
        if token == nil || !meta.id.hasPrefix("tt") { return }
        let ids: JSONObject = ["ids": ["imdb": meta.id]]
        let clamped: Double = Double(min(100, max(0, percent)))
        var body: JSONObject = ["progress": clamped]
        if meta.type == "movie" {
            body["movie"] = ids
        } else {
            guard let season = video?.season, let episode = video?.episode else { return }
            body["show"] = ids
            body["episode"] = ["season": season, "number": episode]
        }
        let sent: JSONObject = body
        Task { @MainActor in _ = try? await self.call("scrobble/\(action)", body: sent) }
    }
}

// MARK: - MDBList

/// MDBList (https://api.mdblist.com/docs/authentication/) in two parts: the account, signed in by
/// code, for lists, the watchlist and watched marks; and the account's API key, for ratings.
@MainActor @Observable
final class MdblistStore: TrackSource {
    /// The rating sites, in the order they are listed and shown: id and name.
    static let sites: [(id: String, name: String)] = [
        ("imdb", "IMDb"),
        ("tmdb", "TMDB"),
        ("tomatoes", "Rotten Tomatoes"),
        ("metacritic", "Metacritic"),
        ("trakt", "Trakt"),
        ("letterboxd", "Letterboxd"),
        ("popcorn", "Popcornmeter"),
        ("myanimelist", "MyAnimeList")
    ]

    @ObservationIgnored private var profileId: String?
    private var key: String?
    private var token: String?
    // Whose API key is in use: this profile's, or the first profile's when the key is shared.
    @ObservationIgnored private var keyOwner: String?
    @ObservationIgnored private var ratingCache: [String: [SiteRating]] = [:]

    /// The MDBList lists kept out of the Library (Settings → Tracking → MDBList features); set by the app.
    @ObservationIgnored var hiddenLists: () -> Set<String> = { [] }

    /// The API key in use, for the account copy on morivia.app; nil when none.
    var apiKey: String? { key }
    private(set) var keyUser = ""
    /// The connected account's name, for "Connected as".
    private(set) var userName = ""
    /// Whether title pages show the sites' ratings.
    private(set) var ratingsOn = true
    /// Whether the big picture on Home shows them as well.
    private(set) var ratingsOnHome = false
    /// The sites the viewer has switched off, from [sites].
    private(set) var sitesOff: Set<String> = []
    /// The rating sites in the viewer's order: ids from [sites].
    private(set) var siteOrder: [String] = MdblistStore.sites.map { $0.id }

    let label = "MDBList"
    var available: Bool { !TrackingKeys.mdblistId.isEmpty }
    var connected: Bool { token != nil }
    var keyConnected: Bool { key != nil }
    var canRate: Bool { key != nil || token != nil }
    /// True when ratings can be read and the viewer wants them shown.
    var showsRatings: Bool { canRate && ratingsOn }

    private func prefs(_ id: String) -> Prefs { Prefs.named("morivia_mdblist_\(id)") }

    /// Loads [id]'s MDBList account, with the API key from [keyFrom] (its own, or the first profile's).
    func loadFor(_ id: String, keyFrom: String? = nil) {
        let from: String = keyFrom ?? id
        profileId = id
        keyOwner = from
        let k: Prefs = prefs(from)
        let p: Prefs = prefs(id)
        key = k.string("key")
        keyUser = k.string("user", "")
        token = p.string("token")
        userName = p.string("name", "")
        ratingsOn = p.bool("ratings_on", true)
        ratingsOnHome = p.bool("ratings_home", false)
        sitesOff = p.stringSet("sites_off")
        let saved: [String] = p.string("sites_order", "").split(separator: ",", omittingEmptySubsequences: false).map(String.init)
        siteOrder = ordered(saved)
        ratingCache.removeAll()
    }

    func changeRatingsOn(_ on: Bool) {
        ratingsOn = on
        if let profileId { prefs(profileId).put("ratings_on", on) }
    }

    func changeRatingsOnHome(_ on: Bool) {
        ratingsOnHome = on
        if let profileId { prefs(profileId).put("ratings_home", on) }
    }

    func changeSite(_ id: String, on: Bool) {
        if on { sitesOff.remove(id) } else { sitesOff.insert(id) }
        if let profileId { prefs(profileId).put("sites_off", sitesOff) }
    }

    /// [found] without the sites the viewer switched off, in the viewer's order.
    func shown(_ found: [SiteRating]) -> [SiteRating] {
        let order: [String] = siteOrder
        let kept: [SiteRating] = found.filter { !sitesOff.contains($0.id) }
        return kept.sorted { a, b in
            let ia: Int = order.firstIndex(of: a.id) ?? -1
            let ib: Int = order.firstIndex(of: b.id) ?? -1
            return ia < ib
        }
    }

    /// Puts a site first; the rest keep their order.
    func moveSiteFirst(_ id: String) {
        siteOrder = [id] + siteOrder.filter { $0 != id }
        if let profileId { prefs(profileId).put("sites_order", siteOrder.joined(separator: ",")) }
    }

    /// A saved order with unknown ids left out and sites added later put at the end.
    private func ordered(_ saved: [String]) -> [String] {
        let known: [String] = MdblistStore.sites.map { $0.id }
        let kept: [String] = saved.filter { known.contains($0) }.distinct { $0 }
        return kept + known.filter { !kept.contains($0) }
    }

    func deleteFor(_ id: String) {
        prefs(id).clear()
        if id == profileId {
            token = nil
            userName = ""
            ratingCache.removeAll()
        }
        if id == keyOwner {
            key = nil
            keyUser = ""
        }
    }

    /// Forgets only [id]'s own API key, so a profile taking a key of its own starts empty.
    func deleteKeyFor(_ id: String) {
        prefs(id).edit { e in
            e.remove("key")
            e.remove("user")
        }
    }

    /// Signs the account out; the API key stays.
    func disconnect() {
        token = nil
        userName = ""
        ratingCache.removeAll()
        if let profileId {
            prefs(profileId).edit { e in
                e.remove("token")
                e.remove("refresh")
                e.remove("until")
                e.remove("name")
            }
        }
    }

    func removeKey() {
        key = nil
        keyUser = ""
        ratingCache.removeAll()
        if let keyOwner {
            prefs(keyOwner).edit { e in
                e.remove("key")
                e.remove("user")
            }
        }
    }

    /// Checks the API key with MDBList and keeps it. Throws [TrackingRefused] for a wrong key.
    func connectKey(_ entered: String) async throws {
        let clean: String = entered.trimmed
        let (status, text) = try await MoriviaHttp.send("GET", address("user", apiKey: clean))
        if status == 401 || status == 403 { throw TrackingRefused() }
        if status != 200 { throw HttpError(code: status, message: "HTTP \(status)") }
        let name: String = nameIn(text)
        if let keyOwner {
            prefs(keyOwner).edit { e in
                e.put("key", clean)
                e.put("user", name)
            }
        }
        ratingCache.removeAll()
        key = clean
        keyUser = name
    }

    func startCode() async throws -> MdblistCode {
        let form: Data = trackForm([("client_id", TrackingKeys.mdblistId), ("scope", "write")])
        let (status, text) = try await MoriviaHttp.send("POST", "https://api.mdblist.com/oauth/device-authorization/",
                                                        headers: ["Content-Type": "application/x-www-form-urlencoded"], body: form)
        if status != 200 { throw HttpError(code: status, message: "HTTP \(status)") }
        guard let o = parseObject(text) else { throw HttpError(code: 0, message: "not JSON") }
        let given: String = o.str("verification_uri")
        let page: String = given.trimmed.isEmpty ? "https://mdblist.com/oauth/device/" : given
        let code: String = o.str("user_code")
        let device: String = o.str("device_code")
        if code.isEmpty || device.isEmpty { throw HttpError(code: 0, message: "no code") }
        let complete: String = o.str("verification_uri_complete")
        return MdblistCode(
            code: code,
            url: page,
            qr: complete.trimmed.isEmpty ? "\(page)?user_code=\(code)" : complete,
            device: device,
            expiresInSeconds: o.int("expires_in") ?? 300,
            intervalSeconds: max(3, o.int("interval") ?? 5)
        )
    }

    /// True once the code is approved. Throws [TrackingRefused] when it never will be.
    func checkCode(_ code: MdblistCode) async throws -> Bool {
        let (status, text) = try await tokenCall([
            ("grant_type", "urn:ietf:params:oauth:grant-type:device_code"),
            ("device_code", code.device)
        ])
        if status == 200 {
            let owner: String? = profileId
            guard let o = parseObject(text) else { throw HttpError(code: 0, message: "not JSON") }
            try keep(o)
            var name = ""
            if let answer = try? await call("user") { name = nameIn(answer) }
            userName = name
            if let owner { prefs(owner).put("name", name) }
            return true
        }
        let error: String = parseObject(text)?.str("error") ?? ""
        switch error {
        case "authorization_pending", "slow_down": return false
        case "access_denied", "expired_token", "invalid_client", "unauthorized_client": throw TrackingRefused()
        default: return false
        }
    }

    private func tokenCall(_ fields: [(String, String)]) async throws -> (code: Int, text: String) {
        let form: Data = trackForm(fields + [("client_id", TrackingKeys.mdblistId)])
        return try await MoriviaHttp.send("POST", "https://api.mdblist.com/oauth/token/",
                                          headers: ["Content-Type": "application/x-www-form-urlencoded"], body: form)
    }

    private func keep(_ o: JSONObject) throws {
        let access: String = o.str("access_token")
        if access.isEmpty { throw HttpError(code: 0, message: "no token") }
        if let profileId {
            let seconds: Int64 = o.long("expires_in") ?? 2_592_000
            let until: Int64 = nowMs() + seconds * 1000
            let refresh: String = o.str("refresh_token")
            prefs(profileId).edit { e in
                e.put("token", access)
                e.put("until", NSNumber(value: until))
                if !refresh.trimmed.isEmpty { e.put("refresh", refresh) }
            }
        }
        token = access
    }

    /// The access token, renewed during its last day.
    private func access() async throws -> String {
        guard let profileId else { throw HttpError(code: 0, message: "no profile") }
        let p: Prefs = prefs(profileId)
        guard let current = token else { throw HttpError(code: 0, message: "not connected") }
        if nowMs() < p.long("until", 0) - 86_400_000 { return current }
        let (status, text) = try await tokenCall([("grant_type", "refresh_token"), ("refresh_token", p.string("refresh", ""))])
        if status != 200 { return current }
        guard let o = parseObject(text) else { return current }
        try keep(o)
        return token ?? current
    }

    private func nameIn(_ text: String) -> String {
        let o: JSONObject = parseObject(text) ?? [:]
        let username: String = o.str("username")
        return username.trimmed.isEmpty ? o.str("name") : username
    }

    private func address(_ path: String, apiKey: String) -> String {
        trackQuery("https://api.mdblist.com/\(path)", [("apikey", apiKey)])
    }

    private func answer(_ method: String, _ url: String, headers: [String: String] = [:], body: Data? = nil) async throws -> String {
        let (status, text) = try await MoriviaHttp.send(method, url, headers: headers, body: body)
        if !(200..<300).contains(status) { throw HttpError(code: status, message: "HTTP \(status)") }
        return text
    }

    /// A call made as the signed-in account.
    private func call(_ path: String, body: Any? = nil) async throws -> String {
        let bearer: String = try await access()
        let data: Data? = body.map { trackBody($0) }
        return try await answer(data != nil ? "POST" : "GET", "https://api.mdblist.com/\(path)",
                                headers: ["Authorization": "Bearer \(bearer)"], body: data)
    }

    /// Sends the viewer's score for a title, or takes it away when [stars] is nil.
    func rate(_ title: MetaPreview, stars: Int?) async throws {
        _ = try await call(stars != nil ? "sync/ratings" : "sync/ratings/remove", body: titleBody(title, rating: stars))
    }

    /// The viewer's lists, except those hidden under Tracking → MDBList features; the Watchlist always.
    func lists() async throws -> [TrackList] {
        let hidden: Set<String> = hiddenLists()
        let own: [TrackList] = try await ownLists()
        return [watchlistList()] + own.filter { !hidden.contains($0.id) }
    }

    /// Every list of the viewer's own on MDBList, the Watchlist left out.
    func ownLists() async throws -> [TrackList] {
        let text: String = try await call("lists/user")
        let fallbackUser: String = userName
        return trackObjects(parseJSON(text)).compactMap { o -> TrackList? in
            let slug: String = o.str("slug")
            let owner: String = o.str("user_name")
            let user: String = owner.trimmed.isEmpty ? fallbackUser : owner
            if slug.trimmed.isEmpty || user.trimmed.isEmpty { return nil }
            return TrackList(id: "\(user)/\(slug)", name: o.str("name"))
        }
    }

    func items(_ listId: String) async throws -> [MetaPreview] {
        let path: String = listId == trackWatchlistId ? "watchlist/items" : "lists/\(listId)/items"
        let text: String = try await call(path)
        let o: JSONObject = parseObject(text) ?? [:]
        func read(_ name: String, _ movie: Bool) -> [MetaPreview] {
            o.objects(name).compactMap { item -> MetaPreview? in
                let direct: String = item.str("imdb_id")
                let imdb: String = direct.trimmed.isEmpty ? (item.obj("ids")?.str("imdb") ?? "") : direct
                if !imdb.hasPrefix("tt") { return nil }
                return trackedTitle(imdb, movie: movie, name: item.str("title"), year: item.int("release_year") ?? 0)
            }
        }
        let all: [MetaPreview] = read("movies", true) + read("shows", false)
        return all.distinct { $0.id }
    }

    func watchlist(_ title: MetaPreview, add: Bool) async throws {
        _ = try await call(add ? "watchlist/items/add" : "watchlist/items/remove", body: titleBody(title))
    }

    /// Watched films and episodes, and the positions MDBList has saved, for "Sync now".
    func history() async throws -> TrackHistory {
        var watched = Set<String>()
        func imdbOf(_ o: JSONObject?) -> String? {
            let id: String = o?.obj("ids")?.str("imdb") ?? ""
            return id.hasPrefix("tt") ? id : nil
        }
        var query: String? = "limit=1000"
        var pages = 0
        // The list comes in pages; a page says where the next one starts.
        while let q = query, pages < 50 {
            pages += 1
            let text: String = try await call("sync/watched?\(q)")
            let page: JSONObject = parseObject(text) ?? [:]
            for row in page.objects("movies") {
                if let id = imdbOf(row.obj("movie")) { watched.insert(id) }
            }
            for row in page.objects("shows") {
                guard let show = imdbOf(row.obj("show")) else { continue }
                for season in row.objects("seasons") {
                    let number: Int = season.int("number") ?? -1
                    if number < 0 { continue }
                    for e in season.objects("episodes") { watched.insert("\(show):\(number):\(e.int("number") ?? 0)") }
                }
            }
            for row in page.objects("episodes") {
                guard let episode = row.obj("episode") else { continue }
                guard let show = imdbOf(row.obj("show") ?? episode.obj("show")) else { continue }
                let season: Int = episode.int("season") ?? -1
                let number: Int = episode.int("number") ?? (episode.int("episode") ?? 0)
                if season >= 0 && number > 0 { watched.insert("\(show):\(season):\(number)") }
            }
            let paging: JSONObject = page.obj("pagination") ?? page
            let cursor: String = paging.str("next_cursor")
            if !cursor.trimmed.isEmpty && cursor != "null" {
                query = "limit=1000&cursor=" + urlEncode(cursor)
            } else if paging.bool("has_more") {
                let offset: Int = paging.int("offset") ?? 0
                let limit: Int = paging.int("limit") ?? 1000
                query = "limit=1000&offset=\(offset + limit)"
            } else {
                query = nil
            }
        }
        let positions: [WatchEntry] = (try? await playback()) ?? []
        return TrackHistory(watched: watched, progress: positions)
    }

    /// Paused films and episodes. Entries without a running time are left out: their place is unknown.
    private func playback() async throws -> [WatchEntry] {
        let text: String = try await call("sync/playback")
        return trackObjects(parseJSON(text)).compactMap { row -> WatchEntry? in
            let episode: JSONObject? = row.obj("episode")
            let movie: JSONObject? = row.obj("movie")
            let show: JSONObject? = row.obj("show") ?? episode?.obj("show")
            let parent: JSONObject? = episode != nil ? show : movie
            let imdb: String = parent?.obj("ids")?.str("imdb") ?? ""
            if !imdb.hasPrefix("tt") { return nil }
            let own: Int = row.int("runtime") ?? 0
            let inner: Int = (episode ?? movie)?.int("runtime") ?? 0
            let minutes: Int = own > 0 ? own : inner
            if minutes <= 0 { return nil }
            let title: MetaPreview = trackedTitle(imdb, movie: episode == nil, name: parent?.str("title") ?? "", year: parent?.int("year") ?? 0)
            let season: Int? = episode.map { $0.int("season") ?? 0 }
            let number: Int? = episode.map { e -> Int in e.int("number") ?? (e.int("episode") ?? 0) }
            let duration: Int64 = Int64(minutes) * 60_000
            let percent: Double = Double(row.str("progress")) ?? 0
            let paused: String = row.str("paused_at")
            let when: String = paused.trimmed.isEmpty ? row.str("updated_at") : paused
            let videoId: String = episode != nil ? "\(imdb):\(season ?? 0):\(number ?? 0)" : imdb
            return WatchEntry(
                videoId: videoId,
                title: title,
                season: season,
                episode: number,
                videoTitle: episode?.text("title"),
                released: nil,
                positionMs: Int64(Double(duration) * percent / 100),
                durationMs: duration,
                updatedAt: isoMillis(when)
            )
        }
    }

    /// Ratings from the sites MDBList collects; empty when not connected or unknown.
    func ratings(_ imdb: String, movie: Bool) async -> [SiteRating] {
        if !canRate || !imdb.hasPrefix("tt") { return [] }
        if let kept = ratingCache[imdb] { return kept }
        // A failed request is not remembered, so the ratings are asked for again next time.
        let path: String = "imdb/\(movie ? "movie" : "show")/\(imdb)"
        let text: String
        do {
            if let apiKey = key {
                text = try await answer("GET", address(path, apiKey: apiKey))
            } else {
                text = try await call(path)
            }
        } catch {
            return []
        }
        guard let o = parseObject(text) else { return [] }
        let found: [SiteRating] = siteRatings(o)
        ratingCache[imdb] = found
        return found
    }

    private func siteRatings(_ o: JSONObject) -> [SiteRating] {
        let format = NumberFormatter()
        format.numberStyle = .percent
        format.maximumFractionDigits = 1
        format.locale = Strings.locale
        var found: [SiteRating] = []
        for r in o.objects("ratings") {
            let value: Double = r.double("value") ?? 0
            if value <= 0 { continue }
            let number: String = value.truncatingRemainder(dividingBy: 1) == 0 ? String(Int(value)) : String(value)
            // Written the way the viewer's language writes a percentage: "79%" in English, "79 %" in Swedish.
            let percent: String = format.string(from: NSNumber(value: value / 100)) ?? "\(number)%"
            switch r.str("source") {
            case "imdb": found.append(SiteRating(id: "imdb", site: "IMDb", text: number))
            case "tmdb": found.append(SiteRating(id: "tmdb", site: "TMDB", text: percent))
            case "trakt": found.append(SiteRating(id: "trakt", site: "Trakt", text: percent))
            case "tomatoes": found.append(SiteRating(id: "tomatoes", site: "Rotten Tomatoes", text: percent))
            case "popcorn", "tomatoesaudience": found.append(SiteRating(id: "popcorn", site: "Popcornmeter", text: percent))
            case "metacritic": found.append(SiteRating(id: "metacritic", site: "Metacritic", text: number))
            case "letterboxd": found.append(SiteRating(id: "letterboxd", site: "Letterboxd", text: number))
            case "myanimelist": found.append(SiteRating(id: "myanimelist", site: "MyAnimeList", text: number))
            default: break
            }
        }
        let order: [String] = MdblistStore.sites.map { $0.id }
        let unique: [SiteRating] = found.distinct { $0.id }
        return unique.sorted { a, b in (order.firstIndex(of: a.id) ?? -1) < (order.firstIndex(of: b.id) ?? -1) }
    }

    /// Marks a video watched on MDBList once it has played nearly to the end.
    func finished(_ meta: MetaDetail, video: Video?) {
        if token == nil || !meta.id.hasPrefix("tt") { return }
        let ids: JSONObject = ["imdb": meta.id]
        let body: JSONObject
        if meta.type == "movie" {
            body = ["movies": [["ids": ids]]]
        } else {
            guard let season = video?.season, let episode = video?.episode else { return }
            let seasons: [JSONObject] = [["number": season, "episodes": [["number": episode]]]]
            body = ["shows": [["ids": ids, "seasons": seasons]]]
        }
        let sent: JSONObject = body
        Task { @MainActor in _ = try? await self.call("sync/watched", body: sent) }
    }
}
