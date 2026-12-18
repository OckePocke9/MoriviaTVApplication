import Foundation
import Observation
import UIKit

// The viewer's own media servers (Jellyfin, Emby, Silo and Plex): signing in, their libraries as catalog rows, their
// titles' pages, their files as sources, and telling them what was watched. Same Prefs set ("morivia_media_<profile>"),
// keys and JSON as the Android app, so the account's shared copy means the same on both.

/// Jellyfin, Emby and Silo speak the same language; Plex has its own. The raw value is the name saved in the JSON.
enum ServerKind: String, CaseIterable, Hashable {
    case jellyfin = "Jellyfin"
    case emby = "Emby"
    case plex = "Plex"
    case silo = "Silo"

    var label: String { rawValue }
}

struct ServerLibrary: Hashable {
    let id: String
    let name: String
    let type: String
    var enabled: Bool
}

struct MediaServer: Identifiable, Hashable {
    let id: String
    let kind: ServerKind
    let name: String
    let url: String
    let token: String
    let userId: String
    var libraries: [ServerLibrary]
}

/// Which file on which server a stream came from, so watching can be reported back.
struct ServerItem: Hashable, Sendable {
    let serverId: String
    let itemId: String
    let sourceId: String
}

/// A Quick Connect code waiting to be approved.
struct ServerCode: Equatable {
    let code: String
    let secret: String
}

/// A Plex link code waiting to be approved.
struct PlexPin: Equatable {
    let id: Int64
    let code: String
}

/// A Plex server this account can reach, with the first address that answered.
struct PlexServer: Hashable, Sendable {
    let name: String
    let url: String
    let token: String
    let relayed: Bool
}

/// A person in a Plex Home.
struct PlexUser: Hashable {
    let uuid: String
    let name: String
    let isProtected: Bool
}

struct MediaServerError: Error, LocalizedError {
    let message: String
    var code: Int = 0
    var errorDescription: String? { message }
}

/**
 * The viewer's own server files among the sources, by their address. The source rules let them through untouched and
 * the player reports their playback to the server; both can ask here from any thread.
 */
final class ServerFiles: @unchecked Sendable {
    static let shared = ServerFiles()

    private let lock = NSLock()
    private var items: [String: ServerItem] = [:]

    func note(_ url: String, _ item: ServerItem) {
        lock.lock()
        items[url] = item
        lock.unlock()
    }

    /// The server file this stream plays, or nil for every other source.
    func item(_ stream: Stream) -> ServerItem? {
        guard let url = stream.url else { return nil }
        lock.lock()
        defer { lock.unlock() }
        return items[url]
    }
}

/// One Plex server to try, with its addresses in the order to try them.
private struct PlexProbe: Sendable {
    let index: Int
    let name: String
    let access: String
    let addresses: [PlexAddress]
    let headers: [String: String]
}

private struct PlexAddress: Sendable {
    let uri: String
    let relay: Bool
}

/// The viewer's own media servers: signing in, their libraries as catalog rows, and their files as sources.
@MainActor @Observable
final class MediaStore {
    private(set) var servers: [MediaServer] = []
    /// Titles with an IMDb id are described by the add-ons rather than by the server.
    private(set) var addonMetadata = true
    /// Bumped on every change, so Home knows to reload its rows.
    private(set) var revision = 0

    @ObservationIgnored private var prefs: Prefs?

    static let sourcePrefix = "morivia.media."
    static let idPrefix = "ms:"
    static let plexPage = "https://plex.tv/link"
    private static let plexApi = "https://plex.tv/api/v2"
    private static let pageSize = 50
    private static let fields = "ProviderIds,Overview,Genres,ProductionYear,BackdropImageTags"
    private static let ticksPerMs: Int64 = 10_000

    /// This TV's own id for the servers, the same set and key as Android ("morivia_device", "id").
    @ObservationIgnored private lazy var device: String = {
        let shared: Prefs = Prefs.named("morivia_device")
        if let saved = shared.string("id"), !saved.isEmpty { return saved }
        let made: String = UUID().uuidString.lowercased()
        shared.put("id", made)
        return made
    }()

    private static func prefsOf(_ profileId: String) -> Prefs { Prefs.named("morivia_media_\(profileId)") }

    func loadFor(_ profileId: String) {
        let p: Prefs = Self.prefsOf(profileId)
        prefs = p
        addonMetadata = p.bool("addon_metadata", true)
        let saved: [Any] = parseArray(p.string("servers", "[]"))
        servers = saved.compactMap { item -> MediaServer? in
            guard let o = item as? JSONObject else { return nil }
            return Self.read(o)
        }
        revision += 1
    }

    func deleteFor(_ profileId: String) {
        Self.prefsOf(profileId).clear()
    }

    private static func read(_ o: JSONObject) -> MediaServer? {
        guard let kind = ServerKind(rawValue: o.str("kind")) else { return nil }
        let libraries: [ServerLibrary] = o.objects("libraries").map { l -> ServerLibrary in
            let on: Bool = l["on"] == nil ? true : l.bool("on")
            return ServerLibrary(id: l.str("id"), name: l.str("name"), type: l.str("type"), enabled: on)
        }
        return MediaServer(id: o.str("id"), kind: kind, name: o.str("name"), url: o.str("url"), token: o.str("token"),
                           userId: o.str("user"), libraries: libraries)
    }

    private func save(_ list: [MediaServer]) {
        servers = list
        let array: [JSONObject] = list.map { s -> JSONObject in
            let libraries: [JSONObject] = s.libraries.map { l -> JSONObject in
                let entry: JSONObject = ["id": l.id, "name": l.name, "type": l.type, "on": l.enabled]
                return entry
            }
            let entry: JSONObject = ["id": s.id, "kind": s.kind.rawValue, "name": s.name, "url": s.url, "token": s.token,
                                     "user": s.userId, "libraries": libraries]
            return entry
        }
        prefs?.put("servers", jsonString(array))
        revision += 1
    }

    func changeAddonMetadata(_ value: Bool) {
        addonMetadata = value
        prefs?.put("addon_metadata", value)
        revision += 1
    }

    func remove(_ server: MediaServer) {
        save(servers.filter { $0.id != server.id })
    }

    func toggle(_ server: MediaServer, _ libraryId: String) {
        let next: [MediaServer] = servers.map { s -> MediaServer in
            guard s.id == server.id else { return s }
            var changed: MediaServer = s
            changed.libraries = s.libraries.map { l -> ServerLibrary in
                var t: ServerLibrary = l
                if l.id == libraryId { t.enabled = !l.enabled }
                return t
            }
            return changed
        }
        save(next)
    }

    /// Reads the library list again, keeping what the viewer switched off.
    func refresh(_ server: MediaServer) async throws {
        let found: [ServerLibrary] = try await libraries(server)
        let off: Set<String> = Set(server.libraries.filter { !$0.enabled }.map { $0.id })
        let next: [MediaServer] = servers.map { s -> MediaServer in
            guard s.id == server.id else { return s }
            var changed: MediaServer = s
            changed.libraries = found.map { l -> ServerLibrary in
                var t: ServerLibrary = l
                t.enabled = !off.contains(l.id)
                return t
            }
            return changed
        }
        save(next)
    }

    private func add(_ server: MediaServer) async throws {
        var ready: MediaServer = server
        ready.libraries = try await libraries(server)
        // Signing in again to the same server replaces it.
        let kept: [MediaServer] = servers.filter { $0.url != ready.url || $0.kind != ready.kind }
        save(kept + [ready])
    }

    private static func newId() -> String { String(UUID().uuidString.lowercased().prefix(8)) }

    // MARK: Requests

    private func authorization(_ token: String?) -> String {
        let model: String = UIDevice.current.model.replacingOccurrences(of: "\"", with: "")
        let name: String = model.trimmed.isEmpty ? "TV" : model
        let version: String = (Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String) ?? "0"
        let base: String = "MediaBrowser Client=\"MoriviaTV\", Device=\"\(name)\", DeviceId=\"\(device)\", Version=\"\(version)\""
        guard let token else { return base }
        return base + ", Token=\"\(token)\""
    }

    private func jellyfinHeaders(_ token: String?) -> [String: String] {
        let auth: String = authorization(token)
        var headers: [String: String] = ["Accept": "application/json"]
        headers["Authorization"] = auth
        headers["X-Emby-Authorization"] = auth
        if let token { headers["X-Emby-Token"] = token }
        return headers
    }

    private func plexHeaders(_ token: String?) -> [String: String] {
        var headers: [String: String] = ["Accept": "application/json"]
        headers["X-Plex-Product"] = "MoriviaTV"
        headers["X-Plex-Client-Identifier"] = device
        headers["X-Plex-Device-Name"] = "Morivia TV"
        if let token { headers["X-Plex-Token"] = token }
        return headers
    }

    private func headersFor(_ server: MediaServer) -> [String: String] {
        server.kind == .plex ? plexHeaders(server.token) : jellyfinHeaders(server.token)
    }

    /// The body as text; an HTTP error code throws with that code.
    nonisolated private static func send(_ method: String, _ url: String, _ headers: [String: String],
                                         _ body: JSONObject? = nil) async throws -> String {
        let data: Data? = body.map { Data(jsonString($0).utf8) }
        let answer = try await MoriviaHttp.send(method, url, headers: headers, body: data)
        guard (200..<300).contains(answer.code) else {
            throw MediaServerError(message: "HTTP \(answer.code)", code: answer.code)
        }
        return answer.text
    }

    private static func object(_ text: String) throws -> JSONObject {
        guard let o = parseObject(text) else { throw MediaServerError(message: "Not JSON") }
        return o
    }

    private func get(_ server: MediaServer, _ path: String) async throws -> JSONObject {
        let text: String = try await Self.send("GET", server.url + path, headersFor(server))
        return try Self.object(text)
    }

    private static func clean(_ address: String) -> String {
        var trimmed: String = address.trimmed
        while trimmed.hasSuffix("/") { trimmed.removeLast() }
        if trimmed.hasPrefix("http://") || trimmed.hasPrefix("https://") { return trimmed }
        return "http://" + trimmed
    }

    // MARK: Signing in: Jellyfin, Emby, Silo

    private func serverName(_ url: String, _ kind: ServerKind) async -> String {
        guard let text = try? await Self.send("GET", "\(url)/System/Info/Public", jellyfinHeaders(nil)),
              let o = parseObject(text) else { return kind.label }
        let name: String = o.str("ServerName")
        return name.trimmed.isEmpty ? kind.label : name
    }

    /// The password is only used here; the server gives back a token that is kept instead.
    func signIn(_ kind: ServerKind, _ address: String, _ user: String, _ password: String) async throws {
        let url: String = Self.clean(address)
        let body: JSONObject = ["Username": user, "Pw": password]
        let text: String = try await Self.send("POST", "\(url)/Users/AuthenticateByName", jellyfinHeaders(nil), body)
        let answer: JSONObject = try Self.object(text)
        try await keep(kind, url, answer)
    }

    private func keep(_ kind: ServerKind, _ url: String, _ answer: JSONObject) async throws {
        let token: String = answer.str("AccessToken")
        let user: String = answer.obj("User")?.str("Id") ?? ""
        if token.trimmed.isEmpty || user.trimmed.isEmpty { throw MediaServerError(message: "No session") }
        let name: String = await serverName(url, kind)
        try await add(MediaServer(id: Self.newId(), kind: kind, name: name, url: url, token: token, userId: user, libraries: []))
    }

    func startQuickConnect(_ address: String) async throws -> ServerCode {
        let url: String = Self.clean(address)
        let text: String = try await Self.send("POST", "\(url)/QuickConnect/Initiate", jellyfinHeaders(nil))
        let answer: JSONObject = try Self.object(text)
        guard let code = answer.text("Code"), let secret = answer.text("Secret") else {
            throw MediaServerError(message: "No code")
        }
        return ServerCode(code: code, secret: secret)
    }

    /// True once the code was approved and the server was added.
    func checkQuickConnect(_ kind: ServerKind, _ address: String, _ code: ServerCode) async throws -> Bool {
        let url: String = Self.clean(address)
        let stateText: String = try await Self.send("GET", "\(url)/QuickConnect/Connect?secret=\(urlEncode(code.secret))", jellyfinHeaders(nil))
        let state: JSONObject = try Self.object(stateText)
        if !state.bool("Authenticated") { return false }
        let body: JSONObject = ["Secret": code.secret]
        let text: String = try await Self.send("POST", "\(url)/Users/AuthenticateWithQuickConnect", jellyfinHeaders(nil), body)
        let answer: JSONObject = try Self.object(text)
        try await keep(kind, url, answer)
        return true
    }

    // MARK: Signing in: Plex

    func startPlexPin() async throws -> PlexPin {
        let text: String = try await Self.send("POST", "\(Self.plexApi)/pins", plexHeaders(nil))
        let answer: JSONObject = try Self.object(text)
        guard let id = answer.long("id"), let code = answer.text("code") else { throw MediaServerError(message: "No code") }
        return PlexPin(id: id, code: code)
    }

    /// The account token once the code was entered at plex.tv/link, else nil.
    func checkPlexPin(_ pin: PlexPin) async throws -> String? {
        let text: String = try await Self.send("GET", "\(Self.plexApi)/pins/\(pin.id)", plexHeaders(nil))
        let answer: JSONObject = try Self.object(text)
        if answer.isNull("authToken") { return nil }
        let token: String = answer.str("authToken")
        return token.trimmed.isEmpty ? nil : token
    }

    func plexUsers(_ token: String) async -> [PlexUser] {
        guard let text = try? await Self.send("GET", "\(Self.plexApi)/home/users", plexHeaders(token)),
              let o = parseObject(text) else { return [] }
        return o.objects("users").map { PlexUser(uuid: $0.str("uuid"), name: $0.str("title"), isProtected: $0.bool("protected")) }
    }

    /// The token for another person in the Plex Home.
    func plexSwitch(_ token: String, _ user: PlexUser, _ pin: String?) async throws -> String {
        let given: String = pin?.trimmed ?? ""
        let query: String = given.isEmpty ? "" : "?pin=\(urlEncode(given))"
        let url: String = "\(Self.plexApi)/home/users/\(user.uuid)/switch\(query)"
        let text: String = try await Self.send("POST", url, plexHeaders(token))
        let answer: JSONObject = try Self.object(text)
        guard let switched = answer.text("authToken") else { throw MediaServerError(message: "No token") }
        return switched
    }

    /// The servers this account can use, each at the best address that answers: home network first, relay last.
    func plexServers(_ token: String) async throws -> [PlexServer] {
        let text: String = try await Self.send("GET", "\(Self.plexApi)/resources?includeHttps=1&includeRelay=1", plexHeaders(token))
        guard let all = parseJSON(text) as? [Any] else { throw MediaServerError(message: "Not JSON") }
        let resources: [JSONObject] = all.compactMap { $0 as? JSONObject }.filter { $0.str("provides").contains("server") }
        var probes: [PlexProbe] = []
        for (index, resource) in resources.enumerated() {
            let access: String = resource.text("accessToken") ?? token
            let connections: [JSONObject] = resource.objects("connections")
            let ranked: [(Int, Int, JSONObject)] = connections.enumerated().map { pair -> (Int, Int, JSONObject) in
                let c: JSONObject = pair.element
                let rank: Int = c.bool("relay") ? 2 : (c.bool("local") ? 0 : 1)
                return (rank, pair.offset, c)
            }
            let ordered: [(Int, Int, JSONObject)] = ranked.sorted { a, b in a.0 != b.0 ? a.0 < b.0 : a.1 < b.1 }
            let addresses: [PlexAddress] = ordered.map { entry -> PlexAddress in
                var uri: String = entry.2.str("uri")
                while uri.hasSuffix("/") { uri.removeLast() }
                return PlexAddress(uri: uri, relay: entry.2.bool("relay"))
            }
            probes.append(PlexProbe(index: index, name: resource.str("name"), access: access, addresses: addresses,
                                    headers: plexHeaders(access)))
        }
        let found: [(Int, PlexServer)] = await withTaskGroup(of: (Int, PlexServer?).self) { group -> [(Int, PlexServer)] in
            for probe in probes {
                group.addTask {
                    let reached: PlexServer? = await MediaStore.reach(probe)
                    return (probe.index, reached)
                }
            }
            var out: [(Int, PlexServer)] = []
            for await (index, server) in group {
                if let server { out.append((index, server)) }
            }
            return out
        }
        return found.sorted { $0.0 < $1.0 }.map { $0.1 }
    }

    /// The first of a server's addresses that answers.
    nonisolated private static func reach(_ probe: PlexProbe) async -> PlexServer? {
        for address in probe.addresses {
            let answered: String? = try? await send("GET", "\(address.uri)/identity", probe.headers)
            if answered != nil {
                return PlexServer(name: probe.name, url: address.uri, token: probe.access, relayed: address.relay)
            }
        }
        return nil
    }

    func addPlex(_ server: PlexServer) async throws {
        try await add(MediaServer(id: Self.newId(), kind: .plex, name: server.name, url: server.url, token: server.token,
                                  userId: "", libraries: []))
    }

    // MARK: Libraries as catalogs

    private func libraries(_ server: MediaServer) async throws -> [ServerLibrary] {
        if server.kind == .plex {
            let container: JSONObject? = try await get(server, "/library/sections").obj("MediaContainer")
            let directories: [JSONObject] = container?.objects("Directory") ?? []
            return directories.compactMap { d -> ServerLibrary? in
                let type: String
                switch d.str("type") {
                case "movie": type = "movie"
                case "show": type = "series"
                default: return nil
                }
                return ServerLibrary(id: d.str("key"), name: d.str("title"), type: type, enabled: true)
            }
        }
        let views: [JSONObject] = try await get(server, "/Users/\(server.userId)/Views").objects("Items")
        return views.compactMap { v -> ServerLibrary? in
            let type: String
            switch v.str("CollectionType") {
            case "movies": type = "movie"
            case "tvshows": type = "series"
            default: return nil
            }
            return ServerLibrary(id: v.str("Id"), name: v.str("Name"), type: type, enabled: true)
        }
    }

    /// Each server's switched-on libraries, shaped like an add-on so Home, See All and Search can use them.
    func sources() -> [Addon] {
        servers.compactMap { server -> Addon? in
            let catalogs: [AddonCatalog] = server.libraries.filter { $0.enabled }.map { l -> AddonCatalog in
                let extras: [CatalogExtra] = [CatalogExtra(name: "skip", required: false, options: []),
                                              CatalogExtra(name: "search", required: false, options: [])]
                return AddonCatalog(type: l.type, id: l.id, name: l.name, extras: extras)
            }
            if catalogs.isEmpty { return nil }
            return Addon(manifestUrl: "\(Self.sourcePrefix)\(server.id)/manifest.json", id: Self.sourcePrefix + server.id,
                         version: "1", name: server.name, description: "", logo: nil, types: ["movie", "series"],
                         idPrefixes: nil, resources: [], catalogs: catalogs, rawManifest: "")
        }
    }

    private func serverWith(_ id: String) -> MediaServer? { servers.first { $0.id == id } }

    /// One page of a library, newest first; [extras] as an add-on catalog takes them ("skip", "search").
    func titles(_ addon: Addon, _ catalog: AddonCatalog, _ extras: [(String, String)]) async throws -> [MetaPreview] {
        guard let server = serverWith(addon.id.removingPrefix(Self.sourcePrefix)) else { return [] }
        let skip: String = extras.first { $0.0 == "skip" }?.1 ?? ""
        let start: Int = Int(skip) ?? 0
        let search: String? = extras.first { $0.0 == "search" }?.1
        if server.kind == .plex {
            var path: String = "/library/sections/\(catalog.id)/all?sort=addedAt:desc&includeGuids=1"
            path += "&X-Plex-Container-Start=\(start)&X-Plex-Container-Size=\(Self.pageSize)"
            if let search { path += "&title=\(urlEncode(search))" }
            let items: [JSONObject] = Self.metadata(try await get(server, path))
            return items.map { plexPreview(server, $0) }
        }
        let kind: String = catalog.type == "movie" ? "Movie" : "Series"
        var path: String = "/Users/\(server.userId)/Items?ParentId=\(catalog.id)&Recursive=true"
        path += "&IncludeItemTypes=\(kind)&Fields=\(Self.fields)"
        path += "&SortBy=DateCreated&SortOrder=Descending&StartIndex=\(start)&Limit=\(Self.pageSize)"
        if let search { path += "&SearchTerm=\(urlEncode(search))" }
        let items: [JSONObject] = try await get(server, path).objects("Items")
        return items.map { jellyfinPreview(server, $0) }
    }

    private func itemKey(_ server: MediaServer, _ itemId: String) -> String { "\(Self.idPrefix)\(server.id):\(itemId)" }

    private static func imdbOf(_ o: JSONObject) -> String? {
        guard let providers = o.obj("ProviderIds") else { return nil }
        let first: String = providers.str("Imdb")
        let id: String = first.trimmed.isEmpty ? providers.str("IMDB") : first
        return id.hasPrefix("tt") ? id : nil
    }

    private static func plexImdb(_ o: JSONObject) -> String? {
        for guid in o.objects("Guid") {
            let id: String = guid.str("id")
            if id.hasPrefix("imdb://") { return id.removingPrefix("imdb://") }
        }
        return nil
    }

    private func jellyfinImage(_ server: MediaServer, _ itemId: String, _ kind: String, _ width: Int) -> String {
        "\(server.url)/Items/\(itemId)/Images/\(kind)?maxWidth=\(width)&api_key=\(server.token)"
    }

    private func plexImage(_ server: MediaServer, _ path: String) -> String? {
        if path.trimmed.isEmpty { return nil }
        return "\(server.url)\(path)?X-Plex-Token=\(server.token)"
    }

    private static func yearText(_ year: Int?) -> String? {
        guard let year, year > 0 else { return nil }
        return String(year)
    }

    private func jellyfinPreview(_ server: MediaServer, _ o: JSONObject) -> MetaPreview {
        let id: String = o.str("Id")
        let imdb: String? = addonMetadata ? Self.imdbOf(o) : nil
        let backdrops: Int = o.arr("BackdropImageTags")?.count ?? 0
        let background: String? = backdrops > 0 ? jellyfinImage(server, id, "Backdrop", 1280) : nil
        let overview: String = o.str("Overview")
        return MetaPreview(
            id: imdb ?? itemKey(server, id),
            type: o.str("Type") == "Series" ? "series" : "movie",
            name: o.str("Name"),
            poster: jellyfinImage(server, id, "Primary", 400),
            background: background,
            description: overview.trimmed.isEmpty ? nil : overview,
            releaseInfo: Self.yearText(o.int("ProductionYear")),
            genres: o.strings("Genres"))
    }

    private func plexPreview(_ server: MediaServer, _ o: JSONObject) -> MetaPreview {
        let imdb: String? = addonMetadata ? Self.plexImdb(o) : nil
        let summary: String = o.str("summary")
        return MetaPreview(
            id: imdb ?? itemKey(server, o.str("ratingKey")),
            type: o.str("type") == "show" ? "series" : "movie",
            name: o.str("title"),
            poster: plexImage(server, o.str("thumb")),
            background: plexImage(server, o.str("art")),
            description: summary.trimmed.isEmpty ? nil : summary,
            releaseInfo: Self.yearText(o.int("year")),
            genres: o.objects("Genre").map { $0.str("tag") })
    }

    private static func metadata(_ o: JSONObject) -> [JSONObject] {
        o.obj("MediaContainer")?.objects("Metadata") ?? []
    }

    // MARK: Title pages

    /// Details from the server itself, for titles known only to it ("ms:server:item").
    func meta(_ type: String, _ id: String) async -> MetaDetail? {
        let rest: String = id.removingPrefix(Self.idPrefix)
        guard let colon = rest.firstIndex(of: ":") else { return nil }
        let serverId: String = String(rest[..<colon])
        let itemId: String = String(rest[rest.index(after: colon)...])
        guard let server = serverWith(serverId) else { return nil }
        if server.kind == .plex { return try? await plexMeta(server, itemId, type, id) }
        return try? await jellyfinMeta(server, itemId, type, id)
    }

    private static func minutesText(_ minutes: Int64) -> String? {
        minutes > 0 ? "\(minutes) min" : nil
    }

    private func jellyfinMeta(_ server: MediaServer, _ itemId: String, _ type: String, _ key: String) async throws -> MetaDetail {
        let o: JSONObject = try await get(server, "/Users/\(server.userId)/Items/\(itemId)")
        var preview: MetaPreview = jellyfinPreview(server, o)
        preview.id = key
        var videos: [Video] = []
        if type == "series" {
            let episodes: [JSONObject] = try await get(server, "/Shows/\(itemId)/Episodes?userId=\(server.userId)&Fields=Overview").objects("Items")
            videos = episodes.map { e -> Video in
                let season: Int = e.int("ParentIndexNumber") ?? 0
                let number: Int = e.int("IndexNumber") ?? 0
                let overview: String = e.str("Overview")
                let premiere: String = String(e.str("PremiereDate").prefix(10))
                return Video(id: "\(key):\(season):\(number)", title: e.str("Name"), season: season, episode: number,
                             overview: overview.trimmed.isEmpty ? nil : overview,
                             thumbnail: jellyfinImage(server, e.str("Id"), "Primary", 400),
                             released: premiere.trimmed.isEmpty ? nil : premiere)
            }
        }
        let people: [JSONObject] = o.objects("People")
        let ticks: Int64 = o.long("RunTimeTicks") ?? 0
        let minutes: Int64 = ticks / (Self.ticksPerMs * 60_000)
        let rating: String = o.str("OfficialRating")
        var detail: MetaDetail = MetaDetail.from(preview)
        detail.videos = videos
        detail.runtime = Self.minutesText(minutes)
        detail.ageRating = rating.trimmed.isEmpty ? nil : rating
        detail.cast = Array(people.filter { $0.str("Type") == "Actor" }.map { $0.str("Name") }.prefix(20))
        detail.directors = people.filter { $0.str("Type") == "Director" }.map { $0.str("Name") }
        detail.source = server.name
        return detail
    }

    private func plexMeta(_ server: MediaServer, _ itemId: String, _ type: String, _ key: String) async throws -> MetaDetail {
        guard let o = Self.metadata(try await get(server, "/library/metadata/\(itemId)?includeGuids=1")).first else {
            throw MediaServerError(message: "Not found")
        }
        var preview: MetaPreview = plexPreview(server, o)
        preview.id = key
        var videos: [Video] = []
        if type == "series" {
            let leaves: [JSONObject] = Self.metadata(try await get(server, "/library/metadata/\(itemId)/allLeaves"))
            videos = leaves.map { e -> Video in
                let season: Int = e.int("parentIndex") ?? 0
                let number: Int = e.int("index") ?? 0
                let summary: String = e.str("summary")
                let aired: String = e.str("originallyAvailableAt")
                return Video(id: "\(key):\(season):\(number)", title: e.str("title"), season: season, episode: number,
                             overview: summary.trimmed.isEmpty ? nil : summary,
                             thumbnail: plexImage(server, e.str("thumb")),
                             released: aired.trimmed.isEmpty ? nil : aired)
            }
        }
        let duration: Int64 = o.long("duration") ?? 0
        let rating: String = o.str("contentRating")
        var detail: MetaDetail = MetaDetail.from(preview)
        detail.videos = videos
        detail.runtime = Self.minutesText(duration / 60_000)
        detail.ageRating = rating.trimmed.isEmpty ? nil : rating
        detail.cast = Array(o.objects("Role").map { $0.str("tag") }.prefix(20))
        detail.directors = o.objects("Director").map { $0.str("tag") }
        detail.source = server.name
        return detail
    }

    // MARK: Sources

    /// The server's own files for a movie or an episode.
    func streams(_ server: MediaServer, _ meta: MetaDetail, _ video: Video?) async throws -> [Stream] {
        let ownPrefix: String = "\(Self.idPrefix)\(server.id):"
        let last: String = meta.id.split(separator: ":", omittingEmptySubsequences: false).last.map { String($0) } ?? ""
        let own: String? = meta.id.hasPrefix(ownPrefix) ? last : nil
        if meta.id.hasPrefix(Self.idPrefix) && own == nil { return [] }
        if own == nil && !meta.id.hasPrefix("tt") { return [] }
        if server.kind == .plex { return try await plexStreams(server, own, meta, video) }
        return try await jellyfinStreams(server, own, meta, video)
    }

    private func jellyfinStreams(_ server: MediaServer, _ own: String?, _ meta: MetaDetail, _ video: Video?) async throws -> [Stream] {
        var title: String? = own
        if title == nil {
            let type: String = video == nil ? "Movie" : "Series"
            let path: String = "/Users/\(server.userId)/Items?Recursive=true&IncludeItemTypes=\(type)&Fields=ProviderIds&Limit=20&SearchTerm=\(urlEncode(meta.name))"
            let found: [JSONObject] = try await get(server, path).objects("Items")
            title = found.first { Self.imdbOf($0) == meta.id }?.str("Id")
        }
        guard let titleId = title else { return [] }
        var item: String = titleId
        if let video {
            let season: Int = video.season ?? 0
            let episodes: [JSONObject] = try await get(server, "/Shows/\(titleId)/Episodes?userId=\(server.userId)&season=\(season)").objects("Items")
            let match: JSONObject? = episodes.first { e in
                e.int("ParentIndexNumber") == video.season && e.int("IndexNumber") == video.episode
            }
            guard let episodeId = match?.str("Id") else { return [] }
            item = episodeId
        }
        let sources: [JSONObject] = try await get(server, "/Users/\(server.userId)/Items/\(item)?Fields=MediaSources").objects("MediaSources")
        return sources.map { source -> Stream in
            let id: String = source.str("Id")
            let container: String = source.str("Container").substringBefore(",")
            let videoStream: JSONObject? = source.objects("MediaStreams").first { $0.str("Type") == "Video" }
            let height: Int = videoStream?.int("Height") ?? 0
            let bytes: Int64 = source.long("Size") ?? 0
            let shownName: String = source.str("Name").trimmed.isEmpty ? meta.name : source.str("Name")
            let upper: String = container.uppercased()
            let details: [String] = [mediaLinesLabel(height), upper.trimmed.isEmpty ? nil : upper, mediaSizeLabel(bytes)].compactMap { $0 }
            let url: String = "\(server.url)/Videos/\(item)/stream?static=true&mediaSourceId=\(id)&api_key=\(server.token)"
            return stream(server, name: shownName, details: details, url: url, item: ServerItem(serverId: server.id, itemId: item, sourceId: id), bytes: bytes)
        }
    }

    private func plexStreams(_ server: MediaServer, _ own: String?, _ meta: MetaDetail, _ video: Video?) async throws -> [Stream] {
        var title: String? = own
        if title == nil {
            let wanted: String = video == nil ? "movie" : "show"
            let answer: JSONObject = try await get(server, "/hubs/search?includeGuids=1&limit=20&query=\(urlEncode(meta.name))")
            let hubs: [JSONObject] = answer.obj("MediaContainer")?.objects("Hub") ?? []
            let all: [JSONObject] = hubs.flatMap { $0.objects("Metadata") }
            title = all.first { $0.str("type") == wanted && Self.plexImdb($0) == meta.id }?.str("ratingKey")
        }
        guard let titleId = title else { return [] }
        let picked: JSONObject?
        if let video {
            let leaves: [JSONObject] = Self.metadata(try await get(server, "/library/metadata/\(titleId)/allLeaves"))
            picked = leaves.first { $0.int("parentIndex") == video.season && $0.int("index") == video.episode }
        } else {
            picked = Self.metadata(try await get(server, "/library/metadata/\(titleId)")).first
        }
        guard let item = picked else { return [] }
        let key: String = item.str("ratingKey")
        return item.objects("Media").compactMap { media -> Stream? in
            guard let part = media.objects("Part").first else { return nil }
            let raw: String = media.str("videoResolution")
            let digits: Bool = !raw.trimmed.isEmpty && raw.allSatisfy { $0.isASCII && $0.isNumber }
            let resolution: String = digits ? raw + "p" : raw.uppercased()
            let container: String = media.str("container").uppercased()
            let bytes: Int64 = part.long("size") ?? 0
            let details: [String] = [container.trimmed.isEmpty ? nil : container, mediaSizeLabel(bytes)].compactMap { $0 }
            let url: String = "\(server.url)\(part.str("key"))?X-Plex-Token=\(server.token)"
            let shownName: String = resolution.trimmed.isEmpty ? meta.name : resolution
            return stream(server, name: shownName, details: details, url: url,
                          item: ServerItem(serverId: server.id, itemId: key, sourceId: part.str("id")), bytes: bytes)
        }
    }

    private func stream(_ server: MediaServer, name: String, details: [String], url: String, item: ServerItem, bytes: Int64) -> Stream {
        ServerFiles.shared.note(url, item)
        let size: Int64? = bytes > 0 ? bytes : nil
        return Stream(addon: server.name, name: name, description: details.joined(separator: "  ·  "), url: url,
                      externalUrl: nil, ytId: nil, infoHash: nil, headers: [:], bingeGroup: server.id, videoSize: size)
    }

    // MARK: Watching

    /// Tells the server where playback is, so its other apps carry on from the same place. Action is "start", "pause"
    /// or "stop".
    func report(_ item: ServerItem, _ action: String, positionMs: Int64, durationMs: Int64) {
        guard let server = serverWith(item.serverId) else { return }
        let headers: [String: String] = headersFor(server)
        if server.kind == .plex {
            let state: String
            switch action {
            case "start": state = "playing"
            case "pause": state = "paused"
            default: state = "stopped"
            }
            var url: String = "\(server.url)/:/timeline?ratingKey=\(item.itemId)&key=%2Flibrary%2Fmetadata%2F\(item.itemId)"
            url += "&state=\(state)&time=\(positionMs)&duration=\(durationMs)"
            Task { _ = try? await Self.send("GET", url, headers) }
            return
        }
        let path: String
        switch action {
        case "start": path = "/Sessions/Playing"
        case "pause": path = "/Sessions/Playing/Progress"
        default: path = "/Sessions/Playing/Stopped"
        }
        let body: JSONObject = [
            "ItemId": item.itemId,
            "MediaSourceId": item.sourceId,
            "PositionTicks": positionMs * Self.ticksPerMs,
            "IsPaused": action == "pause",
            "PlayMethod": "DirectStream"
        ]
        let url: String = server.url + path
        Task { _ = try? await Self.send("POST", url, headers, body) }
    }

    /// What the server says was watched or started, for titles that have an IMDb id.
    func history(_ server: MediaServer) async throws -> TrackHistory {
        var watched: Set<String> = []
        var progress: [WatchEntry] = []
        let now: Int64 = nowMs()
        func note(_ videoId: String, _ title: MetaPreview, _ season: Int?, _ episode: Int?, _ name: String?, _ done: Bool,
                  _ position: Int64, _ duration: Int64) {
            if done {
                watched.insert(videoId)
            } else if position > 0 && duration > 0 {
                progress.append(WatchEntry(videoId: videoId, title: title, season: season, episode: episode, videoTitle: name,
                                           released: nil, positionMs: position, durationMs: duration, updatedAt: now))
            }
        }
        if server.kind == .plex {
            for library in server.libraries where library.enabled {
                let movie: Bool = library.type == "movie"
                var shows: [String: (String, String)] = [:]
                if !movie {
                    let all: [JSONObject] = Self.metadata(try await get(server, "/library/sections/\(library.id)/all?includeGuids=1"))
                    for s in all {
                        if let imdb = Self.plexImdb(s) { shows[s.str("ratingKey")] = (imdb, s.str("title")) }
                    }
                }
                let path: String = "/library/sections/\(library.id)/all?includeGuids=1" + (movie ? "" : "&type=4")
                for o in Self.metadata(try await get(server, path)) {
                    let done: Bool = (o.int("viewCount") ?? 0) > 0
                    let position: Int64 = o.long("viewOffset") ?? 0
                    if !done && position <= 0 { continue }
                    let show: (String, String)? = movie ? nil : shows[o.str("grandparentRatingKey")]
                    let found: String? = movie ? Self.plexImdb(o) : show?.0
                    guard let imdb = found else { continue }
                    let season: Int? = movie ? nil : (o.int("parentIndex") ?? 0)
                    let episode: Int? = movie ? nil : (o.int("index") ?? 0)
                    let name: String = show?.1 ?? o.str("title")
                    let title: MetaPreview = trackedTitle(imdb, movie: movie, name: name, year: o.int("year") ?? 0)
                    let videoId: String = movie ? imdb : "\(imdb):\(season ?? 0):\(episode ?? 0)"
                    note(videoId, title, season, episode, movie ? nil : o.str("title"), done && position <= 0, position,
                         o.long("duration") ?? 0)
                }
            }
        } else {
            let base: String = "/Users/\(server.userId)/Items?Recursive=true&Fields=ProviderIds&EnableUserData=true"
            var shows: [String: (String, String)] = [:]
            for s in try await get(server, "\(base)&IncludeItemTypes=Series").objects("Items") {
                if let imdb = Self.imdbOf(s) { shows[s.str("Id")] = (imdb, s.str("Name")) }
            }
            for filter in ["IsPlayed", "IsResumable"] {
                let items: [JSONObject] = try await get(server, "\(base)&IncludeItemTypes=Movie,Episode&Filters=\(filter)").objects("Items")
                for o in items {
                    let movie: Bool = o.str("Type") == "Movie"
                    let show: (String, String)? = movie ? nil : shows[o.str("SeriesId")]
                    let found: String? = movie ? Self.imdbOf(o) : show?.0
                    guard let imdb = found else { continue }
                    let season: Int? = movie ? nil : (o.int("ParentIndexNumber") ?? 0)
                    let episode: Int? = movie ? nil : (o.int("IndexNumber") ?? 0)
                    let data: JSONObject? = o.obj("UserData")
                    let ticks: Int64 = data?.long("PlaybackPositionTicks") ?? 0
                    let position: Int64 = ticks / Self.ticksPerMs
                    let played: Bool = data?.bool("Played") ?? false
                    let name: String = show?.1 ?? o.str("Name")
                    let title: MetaPreview = trackedTitle(imdb, movie: movie, name: name, year: o.int("ProductionYear") ?? 0)
                    let videoId: String = movie ? imdb : "\(imdb):\(season ?? 0):\(episode ?? 0)"
                    let runTicks: Int64 = o.long("RunTimeTicks") ?? 0
                    note(videoId, title, season, episode, movie ? nil : o.str("Name"), played && position <= 0, position,
                         runTicks / Self.ticksPerMs)
                }
            }
        }
        return TrackHistory(watched: watched, progress: progress)
    }
}

/// A file's size the way the source list reads it: in MB below a gigabyte, so a short film is not "0.0 GB".
private func mediaSizeLabel(_ bytes: Int64) -> String? {
    if bytes <= 0 { return nil }
    if bytes < 1_000_000_000 {
        let megabytes: Int64 = max(1, bytes / 1_000_000)
        return "\(megabytes) MB"
    }
    let gigabytes: Double = Double(bytes) / 1e9
    return String(format: "%.1f GB", locale: Locale(identifier: "en_US_POSIX"), gigabytes)
}

/// The picture's line count as a release name states it, so the source list can show its quality.
private func mediaLinesLabel(_ height: Int) -> String? {
    if height <= 0 { return nil }
    if height >= 1600 { return "2160p" }
    if height >= 900 { return "1080p" }
    if height >= 650 { return "720p" }
    return "480p"
}

extension AppModel {
    /// Copies the watched marks and positions from a media server onto this device.
    func importMediaHistory(_ server: MediaServer) async -> Bool {
        let profile: String? = profiles.activeId
        guard let found = try? await media.history(server) else { return false }
        if profiles.activeId != profile { return false }
        history.`import`(found)
        return true
    }
}
