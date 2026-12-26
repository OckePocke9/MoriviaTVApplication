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
    /// When Simkl was last asked and how long it is then left alone (396), see [SimklPace].
    private static let keyLook = "simkl_look"
    /// Kept before 396; only removed now.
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

    /// The profiles' copies of their Simkl libraries (396), kept apart; only the open profile's stays in memory.
    @ObservationIgnored private var looks: [String: (look: SimklLook, files: SimklFiles)] = [:]
    @ObservationIgnored private var look: SimklLook?

    /// When Simkl last answered for the open profile, since the app was started; 0 when it has not.
    @ObservationIgnored private(set) var lookedAt: Int64 = 0

    private static let folder = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0]

    private func lookFor(_ id: String, _ auth: String) -> SimklLook {
        if let kept = looks[id] { return kept.look }
        let calls = SimklCalls(text: { try await Self.ask($0, auth) }, rows: { try await Self.askRows($0, auth) })
        let files = SimklFiles(folder: Self.folder, id: id)
        let made = SimklLook(calls: calls, files: files, pace: prefs(id).string(Self.keyLook)) { text in
            Task { @MainActor [weak self] in
                if self?.looks[id]?.files === files { self?.prefs(id).put(Self.keyLook, text) }
            }
        }
        looks[id] = (made, files)
        return made
    }

    /// What is kept on this TV of [id]'s Simkl library goes, also what is still being read.
    private func forgetCopy(_ id: String) {
        (looks.removeValue(forKey: id)?.files ?? SimklFiles(folder: Self.folder, id: id)).close()
        if id == profileId {
            look = nil
            lookedAt = 0
        }
        Self.removeMarks(id)
    }

    /// The marks kept before 396: the copy has them all.
    private static func removeMarks(_ id: String) {
        try? FileManager.default.removeItem(at: folder.appendingPathComponent("simkl_watched_\(id).txt"))
    }

    func loadFor(_ id: String) {
        profileId = id
        let p: Prefs = prefs(id)
        token = p.string(Self.keyToken)
        userName = p.string(Self.keyName, "")
        look = token.map { lookFor(id, $0) }
        lookedAt = 0
        for (other, kept) in looks where other != id { Task { await kept.look.rest() } }
        if p.contains(Self.keyActivity) {
            p.remove(Self.keyActivity)
            Self.removeMarks(id)
        }
    }

    func deleteFor(_ id: String) {
        forgetCopy(id)
        prefs(id).clear()
        if id == profileId {
            token = nil
            userName = ""
        }
    }

    /// Told when the viewer disconnects the account: a new connection copies its history once more (390).
    @ObservationIgnored var onDisconnect: () -> Void = {}

    func disconnect() {
        token = nil
        userName = ""
        if let profileId {
            forgetCopy(profileId)
            prefs(profileId).edit { $0.remove(Self.keyToken).remove(Self.keyName).remove(Self.keyLook) }
        }
        onDisconnect()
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

    /// Paused films and episodes, asked for only when Simkl says they have changed (396). Entries without a running time are
    /// left out: their place is unknown.
    func playback() async throws -> [WatchEntry] {
        let text: String = try await library().playback()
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
            // Maybe another account than before: its library is read anew, at once.
            forgetCopy(profileId)
            prefs(profileId).edit { $0.put(Self.keyToken, received).remove(Self.keyLook) }
            look = lookFor(profileId, received)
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
        let url: String = Self.address("scrobble/\(sent)")
        let headers: [String: String] = ["Authorization": "Bearer \(auth)", "simkl-api-key": TrackingKeys.simklId]
        let data: Data = trackBody(body)
        let told = look
        Task {
            guard (try? await MoriviaHttp.send("POST", url, headers: headers, body: data)) != nil, finished else { return }
            await told?.soon()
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

    private func library() throws -> SimklLook {
        guard let look else { throw SimklUnread(why: "not connected") }
        return look
    }

    /// The copy on this TV; [atOnce] asks Simkl first in any case.
    private func copy(atOnce: Bool = false) async throws -> SimklCopy {
        let from = try library()
        let copy = try await from.copy(atOnce: atOnce)
        let at = await from.lookedAt
        if from === look { lookedAt = at }
        return copy
    }

    /// Everything the account has marked watched, from the copy on this TV (396); [atOnce] asks Simkl first in any case and
    /// fails when it does not answer.
    func history(atOnce: Bool = false) async throws -> TrackHistory {
        let copy = try await copy(atOnce: atOnce)
        return TrackHistory(watched: await offMain { copy.watched() }, progress: [])
    }

    private var animePrefix: String { settings?.animeId ?? ProfileSettings.animeImdb }

    /// Everything on the viewer's five Simkl lists, read only (389), as the Library page shows it (anime keep the id the
    /// viewer chose), each with when it was put on the list or last watched. Fails when Simkl was never read whole.
    func libraryTitles() async throws -> ServiceLibrary {
        let from = try library()
        let before = await from.asked
        let copy = try await copy()
        let requests = await from.asked - before
        let anime = animePrefix
        return await offMain { copy.library(anime, requests: requests) }
    }

    /// Every film and episode watched on Simkl (389), with the running time Simkl gives for the film or series where it
    /// gives one.
    func watchedMinutes() async throws -> [String: Int?] {
        let copy = try await copy()
        return await offMain { copy.minutes() }
    }

    func items(_ listId: String) async throws -> [MetaPreview] {
        let copy = try await copy()
        let anime = animePrefix
        return await offMain { copy.cards(listId, anime) }
    }

    func watchlist(_ title: MetaPreview, add: Bool) async throws {
        if add { return try await moveTo(title, listId: SimklCopy.plan) }
        let from = try library()
        let answer = try await call("sync/history/remove", body: Self.write(title))
        let lost = parseObject(answer).map { SimklPlaced.notFound($0, title) } ?? false
        await from.changed { lost ? $0 : $0.without(title) }
    }

    /// One title in the form Simkl takes a change to it.
    private static func write(_ title: MetaPreview, _ more: JSONObject = [:]) -> JSONObject {
        let entry: JSONObject = more.merging(["ids": ["imdb": title.id]]) { $1 }
        return [title.type == "movie" ? "movies" : "shows": [entry]]
    }

    func rate(_ title: MetaPreview, stars: Int?) async throws {
        _ = try await call(stars != nil ? "sync/ratings" : "sync/ratings/remove", body: Self.write(title, stars.map { ["rating": $0] } ?? [:]))
    }

    /// Puts a title on one of Simkl's own lists, such as Watching or Dropped.
    func moveTo(_ title: MetaPreview, listId: String) async throws {
        let from = try library()
        let answer = try await call("sync/add-to-list", body: Self.write(title, ["to": listId]))
        let placed = SimklPlaced.of(answer, title, listId)
        let at = nowMs()
        await from.changed { copy in placed.map { copy.placed(title, $0, at) } ?? copy }
    }

    private func kind(_ type: String) -> String { type == "movie" ? "movies" : "tv" }

    /// What viewers of this title also liked, as Simkl lists it. Needs no account.
    func related(_ type: String, _ imdb: String) async -> [MetaPreview] {
        if !available || !imdb.hasPrefix("tt") { return [] }
        do {
            let url: String = trackQuery(Self.address("search/id"), [("imdb", imdb)])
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

    private func call(_ path: String, body: JSONObject? = nil) async throws -> String {
        guard let auth = token else { throw SimklUnread(why: "not connected") }
        return try await Self.ask(path, auth, body.map { trackBody($0) })
    }

    nonisolated private static func ask(_ path: String, _ auth: String, _ body: Data? = nil) async throws -> String {
        String(decoding: try await answer(path, auth, body), as: UTF8.self)
    }

    /// One of Simkl's answers with titles, worked through away from the screen's own thread.
    nonisolated private static func askRows(_ path: String, _ auth: String) async throws -> [(kind: String, row: JSONObject)] {
        try SimklAnswer.rows(try await answer(path, auth, nil, timeout: 60))
    }

    nonisolated private static func answer(_ path: String, _ auth: String, _ body: Data?, timeout: TimeInterval = 20) async throws -> Data {
        guard let url = URL(string: address(path)) else { throw SimklUnread(why: "bad address") }
        // Never an answer kept on this TV: Simkl's times must be the ones it has now.
        var request = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: timeout)
        request.setValue("Bearer \(auth)", forHTTPHeaderField: "Authorization")
        request.setValue(TrackingKeys.simklId, forHTTPHeaderField: "simkl-api-key")
        if let body {
            request.httpMethod = "POST"
            request.httpBody = body
            request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        }
        let (data, response) = try await MoriviaHttp.session.data(for: request)
        let http = response as? HTTPURLResponse
        let status = http?.statusCode ?? 0
        if status == 400 && String(decoding: data, as: UTF8.self).contains("max_items") { throw SimklTooMuch() }
        if !(200..<300).contains(status) {
            throw ServiceRefused(status: status, retryAfterSeconds: retryAfterOf(http?.value(forHTTPHeaderField: "Retry-After")))
        }
        return data
    }

    nonisolated private static func address(_ path: String) -> String {
        let version: String = (Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String) ?? "0"
        return trackQuery("https://api.simkl.com/\(path)", [
            ("client_id", TrackingKeys.simklId),
            ("app-name", "Morivia"),
            ("app-version", version)
        ])
    }

    private func get(_ path: String, full: Bool = false) async throws -> JSONObject {
        let base: String = Self.address(path)
        let url: String = full ? trackQuery(base, [("extended", "full")]) : base
        let (status, text) = try await MoriviaHttp.send("GET", url)
        if !(200..<300).contains(status) { throw HttpError(code: status, message: "HTTP \(status)") }
        guard let o = parseObject(text) else { throw HttpError(code: 0, message: "not JSON") }
        return o
    }
}

// MARK: - The profile settings Simkl reads

/// The Simkl and anime settings of a profile, with the shared keys ("anime_id", "simkl_threshold", "simkl_rewatch").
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
