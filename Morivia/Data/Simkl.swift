import Foundation
import Observation

/// A code to enter on Simkl's page so this TV may use the account.
struct SimklPin: Equatable {
    let code: String
    let url: String
    let expiresInSeconds: Int
    let intervalSeconds: Int
}

/// The profile's Simkl account (https://simkl.docs.apiary.io): connect by PIN, then report what is watched.
@MainActor @Observable
final class SimklStore: TrackSource {
    private static let keyToken = "simkl_token"
    private static let keyName = "simkl_name"
    private static let keyActivity = "simkl_activity"
    /// A stop this close to the end is a natural end.
    private static let endSlackMs: Int64 = 3_000

    @ObservationIgnored private var profileId: String?
    private var token: String?

    /// The profile's settings: the watched threshold, Track rewatches and the anime id. Set by the app.
    @ObservationIgnored weak var settings: ProfileSettings?
    /// True when a position lies inside the known end credits of a video id. Set by the app (the player's end credits).
    @ObservationIgnored var creditsReached: (String, Int64) -> Bool = { _, _ in false }

    /// Plays the viewer chose to count again on Simkl (Track rewatches: Semi-automatic), by video id.
    @ObservationIgnored private var rewatchChosen = Set<String>()

    var available: Bool { !TrackingKeys.simklId.isEmpty }
    let label = "Simkl"
    var connected: Bool { token != nil }

    /// The connected account's name, for "Connected as"; empty until Simkl has told it.
    private(set) var userName = ""

    private func prefs(_ id: String) -> Prefs { Prefs.named("morivia_tracking_\(id)") }

    /// The watched marks kept on this TV, so an unchanged library is not fetched again.
    private func keptFile(_ id: String) -> URL {
        let base: URL = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0]
        return base.appendingPathComponent("simkl_watched_\(id).txt")
    }

    func loadFor(_ id: String) {
        profileId = id
        let p: Prefs = prefs(id)
        token = p.string(Self.keyToken)
        userName = p.string(Self.keyName, "")
    }

    func deleteFor(_ id: String) {
        prefs(id).clear()
        try? FileManager.default.removeItem(at: keptFile(id))
        if id == profileId {
            token = nil
            userName = ""
        }
    }

    func disconnect() {
        token = nil
        userName = ""
        if let profileId {
            prefs(profileId).edit { e in
                e.remove(Self.keyToken)
                e.remove(Self.keyName)
                e.remove(Self.keyActivity)
            }
            try? FileManager.default.removeItem(at: keptFile(profileId))
        }
    }

    /// Asks Simkl for the account's name once it is not known yet.
    func refreshName() async throws {
        if token == nil || !userName.trimmed.isEmpty { return }
        let owner: String? = profileId
        let empty: JSONObject = [:]
        let text: String = try await call("users/settings", body: empty)
        guard let user = parseObject(text)?.obj("user"), let name = user.text("name") else { return }
        if owner != profileId { return }
        userName = name
        if let owner { prefs(owner).put(Self.keyName, name) }
    }

    /// Paused films and episodes. Entries without a running time are left out: their place is unknown.
    func playback() async throws -> [WatchEntry] {
        let text: String = try await call("sync/playback")
        if !text.trimmed.hasPrefix("[") { return [] }
        return trackObjects(parseJSON(text)).compactMap { row -> WatchEntry? in
            let episode: JSONObject? = row.obj("episode")
            let found: JSONObject? = episode != nil ? row.obj("show") : row.obj("movie")
            guard let parent = found else { return nil }
            let imdb: String = parent.obj("ids")?.str("imdb") ?? ""
            if !imdb.hasPrefix("tt") { return nil }
            let own: Int = episode?.int("runtime") ?? 0
            let whole: Int = parent.int("runtime") ?? 0
            let minutes: Int = own > 0 ? own : whole
            if minutes <= 0 { return nil }
            let season: Int? = episode.map { $0.int("season") ?? 0 }
            let number: Int? = episode.map { e -> Int in e.int("number") ?? (e.int("episode") ?? 0) }
            let duration: Int64 = Int64(minutes) * 60_000
            let percent: Double = row.double("progress") ?? 0
            let videoId: String = episode != nil ? "\(imdb):\(season ?? 0):\(number ?? 0)" : imdb
            return WatchEntry(
                videoId: videoId,
                title: trackedTitle(imdb, movie: episode == nil, name: parent.str("title"), year: parent.int("year") ?? 0),
                season: season,
                episode: number,
                videoTitle: episode?.text("title"),
                released: nil,
                positionMs: Int64(Double(duration) * percent / 100),
                durationMs: duration,
                updatedAt: isoMillis(row.str("paused_at"))
            )
        }
    }

    func startPin() async throws -> SimklPin {
        let o: JSONObject = try await get("oauth/pin")
        let code: String = o.str("user_code")
        if code.trimmed.isEmpty { throw HttpError(code: 0, message: "no code") }
        let page: String = o.str("verification_url")
        return SimklPin(
            code: code,
            url: page.trimmed.isEmpty ? "https://simkl.com/pin" : page,
            expiresInSeconds: o.int("expires_in") ?? 900,
            intervalSeconds: max(3, o.int("interval") ?? 5)
        )
    }

    /// True once the viewer has approved the code; the account is then connected.
    func checkPin(_ pin: SimklPin) async throws -> Bool {
        let o: JSONObject = try await get("oauth/pin/\(pin.code)")
        let received: String = o.str("access_token")
        if received.trimmed.isEmpty { return false }
        token = received
        if let profileId {
            prefs(profileId).edit { e in
                e.put(Self.keyToken, received)
                e.remove(Self.keyActivity)
            }
        }
        return true
    }

    func chooseRewatch(_ videoId: String, count: Bool) {
        if count { rewatchChosen.insert(videoId) } else { rewatchChosen.remove(videoId) }
    }

    /// How far a play has come, in percent, for Simkl: a natural end, or a stop inside the end credits,
    /// counts as all of it.
    func progressOf(_ videoId: String, positionMs: Int64, lengthMs: Int64) -> Float {
        if lengthMs <= 0 { return 0 }
        if positionMs >= lengthMs - Self.endSlackMs || creditsReached(videoId, positionMs) { return 100 }
        let percent: Float = Float(positionMs) * 100 / Float(lengthMs)
        return min(100, max(0, percent))
    }

    /// Reports playback: action is "start", "pause" or "stop". A stop below the profile's watched threshold
    /// is sent as a pause, so Simkl keeps the place but marks nothing watched; at or past it Simkl marks the
    /// video watched. With Track rewatches a finished play of something already watched counts again.
    /// Titles without an IMDb id are left out.
    func scrobble(_ action: String, meta: MetaDetail, video: Video?, positionMs: Int64, lengthMs: Int64) {
        guard let auth = token else { return }
        if !meta.id.hasPrefix("tt") { return }
        let videoId: String = video?.id ?? meta.id
        let percent: Float = progressOf(videoId, positionMs: positionMs, lengthMs: lengthMs)
        let threshold: Int = settings?.simklThreshold ?? ProfileSettings.simklThresholdDefault
        let rewatch: String = settings?.simklRewatch ?? ProfileSettings.rewatchOff
        let finished: Bool = action == "stop" && percent >= Float(threshold)
        let sent: String = action == "stop" && !finished ? "pause" : action
        let ids: JSONObject = ["ids": ["imdb": meta.id]]
        var body: JSONObject = ["progress": Double(percent)]
        if finished {
            var again = false
            if rewatch == ProfileSettings.rewatchAuto {
                again = true
            } else if rewatch == ProfileSettings.rewatchSemi {
                again = rewatchChosen.contains(videoId)
            }
            if again { body["allow_rewatch"] = true }
            rewatchChosen.remove(videoId)
        }
        if meta.type == "movie" {
            body["movie"] = ids
        } else {
            guard let season = video?.season, let episode = video?.episode else { return }
            body["show"] = ids
            body["episode"] = ["season": season, "number": episode]
        }
        let url: String = address("scrobble/\(sent)")
        let headers: [String: String] = ["Authorization": "Bearer \(auth)", "simkl-api-key": TrackingKeys.simklId]
        let data: Data = trackBody(body)
        Task {
            _ = try? await MoriviaHttp.send("POST", url, headers: headers, body: data)
        }
    }

    func lists() async throws -> [TrackList] {
        [
            TrackList(id: "plantowatch", name: L("list_plan_to_watch")),
            TrackList(id: "watching", name: L("list_watching")),
            TrackList(id: "hold", name: L("list_on_hold")),
            TrackList(id: "completed", name: L("list_completed")),
            TrackList(id: "dropped", name: L("list_dropped"))
        ]
    }

    /// Everything the account has marked watched. Simkl's activity time is asked first: when nothing changed since the
    /// last read, the marks kept on the TV are used, so a large library is not fetched again every hour.
    func history() async throws -> TrackHistory {
        guard let owner = profileId else { throw HttpError(code: 0, message: "no profile") }
        let kept: URL = keptFile(owner)
        var activity = ""
        if let text = try? await call("sync/activities") { activity = parseObject(text)?.str("all") ?? "" }
        let p: Prefs = prefs(owner)
        let keptExists: Bool = FileManager.default.fileExists(atPath: kept.path)
        if !activity.trimmed.isEmpty && activity == p.string(Self.keyActivity) && keptExists {
            let saved: String = (try? String(contentsOf: kept, encoding: .utf8)) ?? ""
            let marks: [String] = saved.split(separator: "\n").map(String.init).filter { !$0.trimmed.isEmpty }
            return TrackHistory(watched: Set(marks), progress: [])
        }
        var watched = Set<String>()
        for kind in ["movies", "shows", "anime"] {
            let data: Data = try await fetch("sync/all-items/\(kind)/?extended=full")
            // Simkl sends "null" for an empty list: anything but an object is skipped.
            guard let answer = (try? JSONSerialization.jsonObject(with: data, options: [.fragmentsAllowed])) as? JSONObject else { continue }
            readItems(answer, kind: kind, into: &watched)
        }
        if owner == profileId {
            try? watched.joined(separator: "\n").write(to: kept, atomically: true, encoding: .utf8)
            p.put(Self.keyActivity, activity)
        }
        return TrackHistory(watched: watched, progress: [])
    }

    /// Reads one all-items answer: {"movies"|"shows"|"anime": [ {status, movie|show: {ids: {imdb}}, seasons: [...]} ]}.
    private func readItems(_ answer: JSONObject, kind: String, into watched: inout Set<String>) {
        let movie: Bool = kind == "movies"
        for row in answer.objects(kind) {
            let status: String = (row["status"] as? String) ?? ""
            let item: JSONObject? = row.obj("movie") ?? row.obj("show")
            let imdb: String = (item?.obj("ids")?["imdb"] as? String) ?? ""
            if !imdb.hasPrefix("tt") { continue }
            if movie {
                if status == "completed" { watched.insert(imdb) }
                continue
            }
            for season in row.objects("seasons") {
                let number: Int = (season["number"] as? NSNumber)?.intValue ?? 1
                for e in season.objects("episodes") {
                    guard let episode = (e["number"] as? NSNumber)?.intValue else { continue }
                    watched.insert("\(imdb):\(number):\(episode)")
                }
            }
        }
    }

    /// The id an anime goes by, in the order the viewer prefers; add-ons for anime may want MAL or Kitsu ids.
    private func animeId(_ ids: JSONObject?) -> String {
        let imdb: String = ids?.str("imdb") ?? ""
        let prefix: String = settings?.animeId ?? ProfileSettings.animeImdb
        if prefix != ProfileSettings.animeImdb {
            let other: String = ids?.str(prefix) ?? ""
            if !other.trimmed.isEmpty && other != "null" { return "\(prefix):\(other)" }
        }
        return imdb
    }

    func items(_ listId: String) async throws -> [MetaPreview] {
        var all: [MetaPreview] = []
        for kind in ["movies", "shows", "anime"] {
            let text: String = try await call("sync/all-items/\(kind)/\(listId)")
            let rows: [JSONObject] = text.trimmed.hasPrefix("{") ? (parseObject(text)?.objects(kind) ?? []) : []
            for row in rows {
                guard let item = row.obj("movie") ?? row.obj("show") else { continue }
                let ids: JSONObject? = item.obj("ids")
                let imdb: String = ids?.str("imdb") ?? ""
                let id: String = kind == "anime" ? animeId(ids) : imdb
                if id.trimmed.isEmpty || (id == imdb && !imdb.hasPrefix("tt")) { continue }
                var title: MetaPreview = trackedTitle(id, movie: kind == "movies", name: item.str("title"), year: item.int("year") ?? 0)
                if imdb.hasPrefix("tt") {
                    title.poster = trackedPoster(imdb)
                } else {
                    title.poster = item.text("poster").map { "https://simkl.in/posters/\($0)_m.webp" }
                }
                all.append(title)
            }
        }
        return all.distinct { $0.id }
    }

    func watchlist(_ title: MetaPreview, add: Bool) async throws {
        var entry: JSONObject = ["ids": ["imdb": title.id]]
        if add { entry["to"] = "plantowatch" }
        let group: String = title.type == "movie" ? "movies" : "shows"
        let body: JSONObject = [group: [entry]]
        _ = try await call(add ? "sync/add-to-list" : "sync/history/remove", body: body)
    }

    func rate(_ title: MetaPreview, stars: Int?) async throws {
        var entry: JSONObject = ["ids": ["imdb": title.id]]
        if let stars { entry["rating"] = stars }
        let group: String = title.type == "movie" ? "movies" : "shows"
        let body: JSONObject = [group: [entry]]
        _ = try await call(stars != nil ? "sync/ratings" : "sync/ratings/remove", body: body)
    }

    /// Puts a title on one of Simkl's own lists, such as Watching or Dropped.
    func moveTo(_ title: MetaPreview, listId: String) async throws {
        let entry: JSONObject = ["ids": ["imdb": title.id], "to": listId]
        let group: String = title.type == "movie" ? "movies" : "shows"
        let body: JSONObject = [group: [entry]]
        _ = try await call("sync/add-to-list", body: body)
    }

    private func kind(_ type: String) -> String { type == "movie" ? "movies" : "tv" }

    /// What viewers of this title also liked, as Simkl lists it. Needs no account.
    func related(_ type: String, _ imdb: String) async -> [MetaPreview] {
        if !available || !imdb.hasPrefix("tt") { return [] }
        do {
            let url: String = trackQuery(address("search/id"), [("imdb", imdb)])
            let (status, found) = try await MoriviaHttp.send("GET", url)
            let text: String = (200..<300).contains(status) ? found : ""
            var id: Int64 = 0
            if text.trimmed.hasPrefix("[") {
                id = trackObjects(parseJSON(text)).first?.obj("ids")?.long("simkl") ?? 0
            }
            if id <= 0 { return [] }
            let o: JSONObject = try await get("\(kind(type))/\(id)", full: true)
            return o.objects("users_recommendations").compactMap { r -> MetaPreview? in
                let other: Int64 = r.obj("ids")?.long("simkl") ?? 0
                let name: String = r.str("title")
                if other <= 0 || name.trimmed.isEmpty { return nil }
                let poster: String? = r.text("poster").map { "https://simkl.in/posters/\($0)_m.webp" }
                let year: Int = r.int("year") ?? 0
                return MetaPreview(id: "simkl:\(other)", type: type, name: name, poster: poster, releaseInfo: year > 0 ? String(year) : nil)
            }
        } catch {
            return []
        }
    }

    /// The IMDb id behind one of Simkl's titles, so add-ons understand it.
    func imdbId(_ type: String, _ id: String) async -> String? {
        guard let o = try? await get("\(kind(type))/\(id.removingPrefix("simkl:"))", full: true) else { return nil }
        let imdb: String = o.obj("ids")?.str("imdb") ?? ""
        return imdb.hasPrefix("tt") ? imdb : nil
    }

    private func authHeaders() throws -> [String: String] {
        guard let auth = token else { throw HttpError(code: 0, message: "not connected") }
        return ["Authorization": "Bearer \(auth)", "simkl-api-key": TrackingKeys.simklId]
    }

    private func call(_ path: String, body: JSONObject? = nil) async throws -> String {
        let headers: [String: String] = try authHeaders()
        let data: Data? = body.map { trackBody($0) }
        let (status, text) = try await MoriviaHttp.send(data != nil ? "POST" : "GET", address(path), headers: headers, body: data)
        if !(200..<300).contains(status) { throw HttpError(code: status, message: "HTTP \(status)") }
        return text
    }

    /// An answer as bytes, read straight into JSON without a copy as text first.
    private func fetch(_ path: String) async throws -> Data {
        let headers: [String: String] = try authHeaders()
        guard let url = URL(string: address(path)) else { throw HttpError(code: 0, message: "bad address") }
        var request = URLRequest(url: url, timeoutInterval: 60)
        for (k, v) in headers { request.setValue(v, forHTTPHeaderField: k) }
        let (data, response) = try await MoriviaHttp.session.data(for: request)
        let status: Int = (response as? HTTPURLResponse)?.statusCode ?? 0
        if !(200..<300).contains(status) { throw HttpError(code: status, message: "HTTP \(status)") }
        return data
    }

    private func address(_ path: String) -> String {
        let version: String = (Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String) ?? "0"
        return trackQuery("https://api.simkl.com/\(path)", [
            ("client_id", TrackingKeys.simklId),
            ("app-name", "Morivia"),
            ("app-version", version)
        ])
    }

    private func get(_ path: String, full: Bool = false) async throws -> JSONObject {
        let base: String = address(path)
        let url: String = full ? trackQuery(base, [("extended", "full")]) : base
        let (status, text) = try await MoriviaHttp.send("GET", url)
        if !(200..<300).contains(status) { throw HttpError(code: status, message: "HTTP \(status)") }
        guard let o = parseObject(text) else { throw HttpError(code: 0, message: "not JSON") }
        return o
    }
}

// MARK: - The profile settings Simkl reads

/// The Simkl and anime settings of a profile, with the Android keys ("anime_id", "simkl_threshold", "simkl_rewatch").
extension ProfileSettings {
    static let animeImdb = "imdb", animeMal = "mal", animeKitsu = "kitsu", animeTvdb = "tvdb"
    static let animeIds: [String] = [animeImdb, animeMal, animeKitsu, animeTvdb]
    static let rewatchOff = "off", rewatchSemi = "semi", rewatchAuto = "auto"
    static let rewatchModes: [String] = [rewatchOff, rewatchSemi, rewatchAuto]
    static let simklThresholdDefault = 80

    /// Which id anime from Simkl goes by: "imdb", "mal", "kitsu" or "tvdb".
    var animeId: String { string("anime_id", Self.animeImdb) }

    func changeAnimeId(_ value: String) { set("anime_id", value) }

    /// How far, in percent, a film or episode must play before Simkl marks it watched (80–100).
    var simklThreshold: Int { min(100, max(Self.simklThresholdDefault, int("simkl_threshold", Self.simklThresholdDefault))) }

    func changeSimklThreshold(_ value: Int) { set("simkl_threshold", min(100, max(Self.simklThresholdDefault, value))) }

    /// Whether a finished play of something already watched counts again on Simkl: off, semi (asks) or auto.
    var simklRewatch: String {
        let saved: String = string("simkl_rewatch", Self.rewatchOff)
        return Self.rewatchModes.contains(saved) ? saved : Self.rewatchOff
    }

    func changeSimklRewatch(_ value: String) { set("simkl_rewatch", Self.rewatchModes.contains(value) ? value : Self.rewatchOff) }
}
