import Foundation
import Observation

/// A debrid (cloud download) service. [codeSignIn] means it can be approved with a code on another device.
enum DebridService: String, CaseIterable, Sendable {
    case realDebrid = "realdebrid", premiumize, torBox = "torbox", allDebrid = "alldebrid"

    var key: String { rawValue }

    var label: String {
        switch self {
        case .realDebrid: return "Real-Debrid"
        case .premiumize: return "Premiumize"
        case .torBox: return "TorBox"
        case .allDebrid: return "AllDebrid"
        }
    }

    var codeSignIn: Bool { self != .premiumize }

    var keyPage: String {
        switch self {
        case .realDebrid: return "real-debrid.com/apitoken"
        case .premiumize: return "premiumize.me/account"
        case .torBox: return "torbox.app/settings"
        case .allDebrid: return "alldebrid.com/apikeys"
        }
    }

    /// Can be asked beforehand which torrents it already holds.
    var canAsk: Bool { self == .premiumize || self == .torBox }

    /// The order the services are asked in.
    var order: Int { DebridService.allCases.firstIndex(of: self) ?? 0 }
}

/// A code to approve on the service's page.
struct DebridCode: Equatable, Sendable {
    let service: DebridService
    let code: String
    let page: String
    let qr: String
    let secret: String
    let intervalSeconds: Int
    let expiresInSeconds: Int
}

struct DebridError: Error, Equatable {
    enum Reason { case notCached, badKey, failed }
    let reason: Reason
    static let notCached = DebridError(reason: .notCached)
    static let badKey = DebridError(reason: .badKey)
    static let failed = DebridError(reason: .failed)
}

private let debridInLink: NSRegularExpression =
    compiledRegex(#"/(torbox|premiumize|realdebrid|real-debrid|alldebrid|debridlink|debrid-link|offcloud|putio|easydebrid)/"#)
private let hashInLink: NSRegularExpression = compiledRegex(#"/([0-9a-fA-F]{40})(?:/|$)"#, ignoreCase: false)

extension Stream {
    /// For an add-on link that a debrid service makes on demand: the service and the torrent's hash.
    var debridLink: (service: String, hash: String)? {
        guard let u = url else { return nil }
        let ns = u as NSString
        let all = NSRange(location: 0, length: ns.length)
        guard let s = debridInLink.firstMatch(in: u, options: [], range: all),
              let h = hashInLink.firstMatch(in: u, options: [], range: all) else { return nil }
        let service: String = ns.substring(with: s.range(at: 1)).lowercased()
        let hash: String = ns.substring(with: h.range(at: 1)).lowercased()
        return (service, hash)
    }
}

/**
 * The profile's debrid accounts: Real-Debrid, Premiumize, TorBox and AllDebrid. They turn a torrent source into an
 * ordinary web link. The port of `DebridStore`, with the same settings file ("morivia_debrid_<profile>") and keys,
 * so a profile's keys copied from another profile or the account work the same.
 *
 * Only sources a service already holds are offered, so nothing is fetched peer to peer and the viewer's address is
 * never shared with a swarm. Nothing is ever left downloading in the account.
 */
@MainActor @Observable
final class DebridStore {
    @ObservationIgnored private var profileId: String?
    @ObservationIgnored private var prepared: [String: String] = [:]

    /// The connected services, with the account's name.
    private(set) var accounts: [DebridService: String] = [:]
    /// How many sources are turned into links as soon as the source list appears.
    private(set) var prepareCount = 0
    /// Whether torrent sources play through the account.
    private(set) var resolveOn = true
    /// The torrents a connected service says it already holds, as lower-case hashes.
    private(set) var cached: Set<String> = []
    /// Hashes a service was asked about and answered for, cached or not.
    private(set) var checked: Set<String> = []
    /// Hashes whose check could not be made; their sources are offered as the add-on lists them.
    private var failed: Set<String> = []

    var connected: Bool { !accounts.isEmpty }
    /// Torrent sources go through a connected account.
    var resolving: Bool { connected && resolveOn }
    /// A connected service that can say what it holds: TorBox or Premiumize.
    var canCheck: Bool { resolving && accounts.keys.contains { $0.canAsk } }
    /// The connected services in the order they are asked.
    var services: [DebridService] { accounts.keys.sorted { $0.order < $1.order } }

    private static let rdAuth = "https://api.real-debrid.com/oauth/v2"
    private static let tb = "https://api.torbox.app/v1/api"
    private static let adAgent = "Morivia"
    /// Real-Debrid's published client id for open-source apps.
    private static let rdOpenClient = "X245A4XAIBGVM"
    private static let videoExtensions: Set<String> = ["mp4", "m4v", "mkv", "webm", "avi", "mov", "ts", "wmv", "mpg", "m2ts", "iso"]

    private func prefs(_ id: String) -> Prefs { Prefs.named("morivia_debrid_\(id)") }
    private var store: Prefs? { profileId.map { prefs($0) } }

    func loadFor(_ id: String) {
        profileId = id
        prepared = [:]
        cached = []
        checked = []
        failed = []
        let p = prefs(id)
        var found: [DebridService: String] = [:]
        for service in DebridService.allCases where p.string("\(service.key)_token") != nil {
            found[service] = p.string("\(service.key)_name", "")
        }
        accounts = found
        readChoices()
    }

    /// The choices again, after the account's came to this TV (395).
    func readChoices() {
        prepareCount = store?.int("prepare", 0) ?? 0
        resolveOn = store?.bool("resolve", true) ?? true
    }

    /// Whether [id] is signed in to a debrid service with a code: such a sign-in can't be copied.
    func hasCodeSignIn(_ id: String) -> Bool {
        let p = prefs(id)
        return DebridService.allCases.contains { p.contains("\($0.key)_refresh") || p.contains("\($0.key)_client") }
    }

    func changeResolveOn(_ on: Bool) {
        resolveOn = on
        cached = []
        checked = []
        failed = []
        store?.put("resolve", on)
    }

    func deleteFor(_ id: String) {
        prefs(id).clear()
        if id == profileId {
            accounts = [:]
            prepared = [:]
        }
    }

    func changePrepareCount(_ count: Int) {
        prepareCount = count
        store?.put("prepare", count)
    }

    func disconnect(_ service: DebridService) {
        store?.edit { e in
            for part in ["token", "name", "refresh", "client", "secret", "until"] { e.remove("\(service.key)_\(part)") }
        }
        accounts[service] = nil
        prepared = [:]
        cached = []
        checked = []
        failed = []
    }

    // MARK: What the list offers

    /// True when this source can be played: a web link, or a torrent a connected service already holds.
    func offers(_ stream: Stream) -> Bool {
        if stream.markedUncached { return false }
        // Usenet works only through TorBox, which opens it only when it already holds it.
        if stream.isUsenet { return resolving && accounts[.torBox] != nil }
        if stream.isTorrent {
            guard let hash = stream.infoHash?.lowercased() else { return false }
            return resolving && (!canCheck || cached.contains(hash))
        }
        guard let link = stream.debridLink else {
            return stream.url != nil || stream.externalUrl != nil || stream.ytId != nil
        }
        let asked: Bool
        switch link.service {
        case "torbox": asked = accounts[.torBox] != nil
        case "premiumize": asked = accounts[.premiumize] != nil
        default: asked = false
        }
        return !asked || !resolving || cached.contains(link.hash) || failed.contains(link.hash)
    }

    /// True when the source needs a connected service to turn it into a link before it plays.
    func needsResolving(_ stream: Stream) -> Bool { stream.isTorrent || stream.isUsenet }

    /// True when a service has said it holds this torrent.
    func holds(_ stream: Stream) -> Bool {
        guard resolving, stream.isTorrent, let hash = stream.infoHash?.lowercased() else { return false }
        return cached.contains(hash)
    }

    // MARK: Connecting

    /// The pasted API key of [service], for the account copy on morivia.app. Nil when the service is connected by a
    /// code sign-in instead (its token is not a key to share); "" when not connected.
    func pastedKey(_ service: DebridService) -> String? {
        guard let p = store else { return "" }
        if p.string("\(service.key)_refresh") != nil || p.string("\(service.key)_client") != nil { return nil }
        return p.string("\(service.key)_token", "")
    }

    /// Checks a pasted API key against the service and connects it.
    func connectWithKey(_ service: DebridService, _ key: String) async throws {
        let clean: String = key.trimmed
        let owner = profileId
        let name: String = try await accountName(service, clean)
        try stillUsed(owner)
        remember(service, name) { $0.put("\(service.key)_token", clean) }
    }

    /// Another profile came into use while the service was asked: what it answered is never kept in that one (397).
    private func stillUsed(_ owner: String?) throws { if owner != profileId { throw CancellationError() } }

    private func remember(_ service: DebridService, _ name: String, _ write: (Prefs.Editor) -> Void) {
        guard let p = store else { return }
        p.edit { e in
            for part in ["refresh", "client", "secret", "until"] { e.remove("\(service.key)_\(part)") }
            write(e)
            e.put("\(service.key)_name", name)
        }
        accounts[service] = name
    }

    private func accountName(_ service: DebridService, _ token: String) async throws -> String {
        switch service {
        case .realDebrid:
            return try await json(rd("user", token)).str("username")
        case .premiumize:
            let o: JSONObject = try await json(get(pm("account/info", token)))
            if o.str("status") != "success" { throw DebridError.badKey }
            return o.str("customer_id")
        case .torBox:
            return try await json(tbRequest("user/me", token)).obj("data")?.str("email") ?? ""
        case .allDebrid:
            return try await ad(adRequest("user", token)).obj("user")?.str("username") ?? ""
        }
    }

    func startCode(_ service: DebridService) async throws -> DebridCode {
        switch service {
        case .realDebrid:
            let o: JSONObject = try await json(get("\(Self.rdAuth)/device/code?client_id=\(Self.rdOpenClient)&new_credentials=yes"))
            let page: String = o.text("verification_url") ?? "https://real-debrid.com/device"
            return DebridCode(service: service, code: o.str("user_code"), page: page, qr: o.text("direct_verification_url") ?? page,
                              secret: o.str("device_code"), intervalSeconds: max(3, o.int("interval") ?? 5),
                              expiresInSeconds: o.int("expires_in") ?? 900)
        case .torBox:
            guard let o = try await json(get("\(Self.tb)/user/auth/device/start?app=Morivia")).obj("data") else { throw DebridError.failed }
            let page: String = o.text("friendly_verification_url") ?? o.str("verification_url")
            return DebridCode(service: service, code: o.str("code"), page: page, qr: o.text("verification_url") ?? page,
                              secret: o.str("device_code"), intervalSeconds: max(3, o.int("interval") ?? 5), expiresInSeconds: 600)
        case .allDebrid:
            let o: JSONObject = try await ad(get(adUrl("pin/get")))
            let page: String = o.text("base_url") ?? "https://alldebrid.com/pin/"
            // The check address carries both the pin and its secret.
            return DebridCode(service: service, code: o.str("pin"), page: page, qr: o.text("user_url") ?? page,
                              secret: o.str("check") + "|" + o.str("pin"), intervalSeconds: 5,
                              expiresInSeconds: o.int("expires_in") ?? 600)
        case .premiumize:
            throw DebridError.failed
        }
    }

    /// True once the code has been approved; the account is then connected.
    func checkCode(_ code: DebridCode) async throws -> Bool {
        let owner = profileId
        switch code.service {
        case .realDebrid:
            let answer = try await send(get("\(Self.rdAuth)/device/credentials?client_id=\(Self.rdOpenClient)&code=\(code.secret)"))
            guard answer.code == 200, let o = parseObject(answer.text), let id = o.text("client_id") else { return false }
            let secret: String = o.str("client_secret")
            let token: JSONObject = try await json(rdTokenRequest(id, secret, code.secret))
            let access: String = token.str("access_token")
            let name: String = try await accountName(code.service, access)
            let refresh: String = token.str("refresh_token")
            let until: Int64 = nowMs() + Int64(token.int("expires_in") ?? 3600) * 1000
            try stillUsed(owner)
            remember(code.service, name) { e in
                e.put("realdebrid_token", access)
                e.put("realdebrid_refresh", refresh)
                e.put("realdebrid_client", id)
                e.put("realdebrid_secret", secret)
                e.put("realdebrid_until", until)
            }
            return true
        case .torBox:
            let body: Data = Data(jsonString(["device_code": code.secret]).utf8)
            let answer = try await send(Request(method: "POST", url: "\(Self.tb)/user/auth/device/token", body: body))
            let token: String = answer.code == 200 ? (parseObject(answer.text)?.obj("data")?.str("access_token") ?? "") : ""
            if token.isEmpty { return false }
            let name: String = (try? await accountName(code.service, token)) ?? ""
            try stillUsed(owner)
            remember(code.service, name) { $0.put("torbox_token", token) }
            return true
        case .allDebrid:
            let check: String = code.secret.substringBefore("|")
            let pin: String = code.secret.substringAfter("|")
            let request = Request.form("POST", adUrl("pin/check", version: "v4.1"), ["check": check, "pin": pin])
            let o: JSONObject? = try? await ad(request)
            guard let o, o.bool("activated"), let key = o.text("apikey") else { return false }
            let name: String = (try? await accountName(code.service, key)) ?? ""
            try stillUsed(owner)
            remember(code.service, name) { $0.put("alldebrid_token", key) }
            return true
        case .premiumize:
            return false
        }
    }

    private func rdTokenRequest(_ id: String, _ secret: String, _ code: String) -> Request {
        Request.form("POST", "\(Self.rdAuth)/token", [
            "client_id": id, "client_secret": secret, "code": code, "grant_type": "http://oauth.net/grant_type/device/1.0",
        ])
    }

    /// The service's token, renewed first when a Real-Debrid sign-in by code has run out.
    private func token(_ service: DebridService) async throws -> String {
        guard let p = store, let current = p.string("\(service.key)_token") else { throw DebridError.badKey }
        guard let refresh = p.string("\(service.key)_refresh") else { return current }
        if nowMs() < p.long("\(service.key)_until", 0) - 60_000 { return current }
        let fresh: JSONObject = try await json(rdTokenRequest(p.string("realdebrid_client", ""), p.string("realdebrid_secret", ""), refresh))
        let access: String = fresh.str("access_token")
        let nextRefresh: String = fresh.text("refresh_token") ?? refresh
        let until: Int64 = nowMs() + Int64(fresh.int("expires_in") ?? 3600) * 1000
        p.edit { e in
            e.put("\(service.key)_token", access)
            e.put("\(service.key)_refresh", nextRefresh)
            e.put("\(service.key)_until", until)
        }
        return access
    }

    // MARK: Turning a torrent into a link

    /// A web link for a torrent or Usenet source, from the first connected service that has it ready.
    func resolve(_ stream: Stream, _ video: Video?) async throws -> String {
        // A dropped connection or an odd answer reads as a failed source, never as an error that closes the player.
        if stream.isUsenet {
            do {
                return try await resolveUsenet(stream, video)
            } catch let e as DebridError {
                throw e
            } catch {
                throw DebridError.failed
            }
        }
        guard let hash = stream.infoHash?.lowercased() else { throw DebridError.failed }
        let season: String = video?.season.map { String($0) } ?? "null"
        let episode: String = video?.episode.map { String($0) } ?? "null"
        let file: String = stream.fileIdx.map { String($0) } ?? "null"
        let cacheKey: String = hash + "/" + file + "/" + season + "/" + episode
        if let ready = prepared[cacheKey] { return ready }
        var problem = DebridError.notCached
        let magnetLink: String = magnet(hash, stream)
        for service in services {
            do {
                let auth: String = try await token(service)
                let link: String
                switch service {
                case .realDebrid: link = try await resolveRealDebrid(auth, magnetLink, stream.fileIdx, video)
                case .premiumize: link = try await resolvePremiumize(auth, magnetLink, video)
                case .torBox: link = try await resolveTorBox(auth, magnetLink, video)
                case .allDebrid: link = try await resolveAllDebrid(auth, magnetLink, video)
                }
                prepared[cacheKey] = link
                return link
            } catch let e as DebridError {
                if e.reason != .notCached { problem = e }
            } catch is CancellationError {
                throw CancellationError()
            } catch {
                problem = DebridError.failed
            }
        }
        throw problem
    }

    private func magnet(_ hash: String, _ stream: Stream) -> String {
        var text: String = "magnet:?xt=urn:btih:" + hash
        for tracker in stream.trackers { text += "&tr=" + urlEncode(tracker) }
        return text
    }

    private func resolveRealDebrid(_ auth: String, _ magnet: String, _ fileIdx: Int?, _ video: Video?) async throws -> String {
        let added: JSONObject = try await json(rd("torrents/addMagnet", auth, form: ["magnet": magnet]))
        let id: String = added.str("id")
        var ready = false
        defer {
            if !ready {
                let cleanup = rd("torrents/delete/\(id)", auth, method: "DELETE")
                Task { _ = try? await DebridStore.sendRequest(cleanup) }
            }
        }
        var info: JSONObject = try await json(rd("torrents/info/\(id)", auth))
        // A new magnet takes a moment before its file list is known.
        var tries = 0
        while info.str("status") == "magnet_conversion" && tries < 10 {
            tries += 1
            try await Task.sleep(for: .milliseconds(500))
            info = try await json(rd("torrents/info/\(id)", auth))
        }
        let files: [JSONObject] = info.objects("files")
        let listed: [(String, Int64)] = files.map { ($0.str("path"), $0.long("bytes") ?? 0) }
        guard let index = Self.pickVideo(listed, fileIdx, video) else { throw DebridError.failed }
        _ = try await send(rd("torrents/selectFiles/\(id)", auth, form: ["files": files[index].str("id")]))
        info = try await json(rd("torrents/info/\(id)", auth))
        // Only a torrent the service already has is ready at once.
        let link: String = info.strings("links").first ?? ""
        if info.str("status") != "downloaded" || link.isEmpty { throw DebridError.notCached }
        let open: JSONObject = try await json(rd("unrestrict/link", auth, form: ["link": link]))
        ready = true
        return open.str("download")
    }

    private func resolvePremiumize(_ auth: String, _ magnet: String, _ video: Video?) async throws -> String {
        let o: JSONObject = try await json(Request.form("POST", pm("transfer/directdl", auth), ["src": magnet]))
        if o.str("status") != "success" { throw DebridError.notCached }
        let files: [JSONObject] = o.objects("content")
        let listed: [(String, Int64)] = files.map { ($0.str("path"), $0.long("size") ?? 0) }
        guard let index = Self.pickVideo(listed, nil, video) else { throw DebridError.notCached }
        return files[index].str("link")
    }

    private func resolveTorBox(_ auth: String, _ magnet: String, _ video: Video?) async throws -> String {
        let request = tbRequest("torrents/createtorrent", auth, multipart: ["magnet": magnet, "add_only_if_cached": "true"])
        let answer = try await send(request)
        if answer.code == 401 || answer.code == 403 { throw DebridError.badKey }
        guard let torrent = parseObject(answer.text)?.obj("data")?.text("torrent_id") else { throw DebridError.notCached }
        guard let info = try await json(tbRequest("torrents/mylist?id=\(torrent)&bypass_cache=true", auth)).obj("data") else {
            throw DebridError.notCached
        }
        let files: [JSONObject] = info.objects("files")
        let listed: [(String, Int64)] = files.map { ($0.str("name"), $0.long("size") ?? 0) }
        guard let index = Self.pickVideo(listed, nil, video) else { throw DebridError.notCached }
        return try await torBoxLink(auth, "torrents/requestdl", ["torrent_id": torrent, "file_id": files[index].str("id")])
    }

    /// AllDebrid cannot be asked beforehand what it holds, so the magnet is added and kept only when the service
    /// says it is ready at once; otherwise it is removed again, so nothing is downloaded for the viewer.
    private func resolveAllDebrid(_ auth: String, _ magnet: String, _ video: Video?) async throws -> String {
        let upload: JSONObject = try await ad(adRequest("magnet/upload", auth, form: ["magnets[]": magnet]))
        guard let added = upload.objects("magnets").first, added["error"] == nil else { throw DebridError.failed }
        let id: String = added.str("id")
        if id.isEmpty { throw DebridError.failed }
        var ready = false
        defer {
            if !ready {
                let cleanup = adRequest("magnet/delete", auth, form: ["id": id])
                Task { _ = try? await DebridStore.sendRequest(cleanup) }
            }
        }
        if !added.bool("ready") { throw DebridError.notCached }
        let answer: JSONObject = try await ad(adRequest("magnet/files", auth, form: ["id[]": id]))
        let tree: [Any] = answer.objects("magnets").first?.arr("files") ?? []
        let files: [(String, Int64, String)] = Self.allDebridFiles(tree)
        // The tree is not in the torrent's file order, so the add-on's file number is not used.
        guard let index = Self.pickVideo(files.map { ($0.0, $0.1) }, nil, video) else { throw DebridError.notCached }
        let unlocked: JSONObject = try await ad(adRequest("link/unlock", auth, form: ["link": files[index].2]))
        guard let link = unlocked.text("link") else { throw DebridError.notCached }
        ready = true
        return link
    }

    /// A Usenet release through TorBox, only when TorBox already holds it: nothing is downloaded for the viewer.
    private func resolveUsenet(_ stream: Stream, _ video: Video?) async throws -> String {
        guard let nzb = stream.nzbUrl else { throw DebridError.failed }
        let season: String = video?.season.map { String($0) } ?? "null"
        let episode: String = video?.episode.map { String($0) } ?? "null"
        let cacheKey: String = "nzb/" + nzb + "/" + season + "/" + episode
        if let ready = prepared[cacheKey] { return ready }
        if accounts[.torBox] == nil { throw DebridError.failed }
        let auth: String = try await token(.torBox)
        let answer = try await send(tbRequest("usenet/createusenetdownload", auth, multipart: ["link": nzb, "add_only_if_cached": "true"]))
        if answer.code == 401 || answer.code == 403 { throw DebridError.badKey }
        let data: JSONObject? = parseObject(answer.text)?.obj("data")
        guard let id = data?.text("usenetdownload_id") ?? data?.int("usenetdownload_id").map({ String($0) }) else {
            throw DebridError.notCached
        }
        // A release TorBox already holds can take a moment before its file list shows.
        var files: [JSONObject] = []
        var tries = 0
        while files.isEmpty && tries < 6 {
            tries += 1
            if tries > 1 { try await Task.sleep(for: .milliseconds(700)) }
            let list: JSONObject = try await json(tbRequest("usenet/mylist?id=\(id)&bypass_cache=true", auth))
            let info: JSONObject? = list.obj("data") ?? list.objects("data").first
            files = info?.objects("files") ?? []
        }
        let listed: [(String, Int64)] = files.map { ($0.str("name"), $0.long("size") ?? 0) }
        guard let index = Self.pickVideo(listed, nil, video) else { throw DebridError.notCached }
        let link: String = try await torBoxLink(auth, "usenet/requestdl", ["usenet_id": id, "file_id": files[index].str("id")])
        prepared[cacheKey] = link
        return link
    }

    private func torBoxLink(_ auth: String, _ path: String, _ query: [String: String]) async throws -> String {
        var url: String = "\(Self.tb)/\(path)?token=\(urlEncode(auth))"
        for (k, v) in query.sorted(by: { $0.key < $1.key }) { url += "&\(k)=\(urlEncode(v))" }
        return try await json(Request(method: "GET", url: url, headers: ["Authorization": "Bearer \(auth)"])).str("data")
    }

    /// Asks which of these torrents are already held. Premiumize and TorBox can say; Real-Debrid and AllDebrid
    /// have no way to ask, so their sources are only known once one is opened.
    func checkCached(_ hashes: [String]) async {
        let lower: [String] = hashes.map { $0.lowercased() }.distinct { $0 }
        let wanted: [String] = lower.filter { !cached.contains($0) }
        if wanted.isEmpty { return }
        for service in services where service.canAsk {
            var start = 0
            while start < wanted.count {
                let part: [String] = Array(wanted[start..<min(start + 100, wanted.count)])
                start += 100
                do {
                    let auth: String = try await token(service)
                    var found: [String] = []
                    if service == .premiumize {
                        let pairs: [(String, String)] = part.map { ("items[]", $0) }
                        let answer: JSONObject = try await json(Request.form("POST", pm("cache/check", auth), pairs: pairs))
                        let flags: [Any] = answer.arr("response") ?? []
                        for (i, hash) in part.enumerated() where i < flags.count && ((flags[i] as? NSNumber)?.boolValue ?? false) {
                            found.append(hash)
                        }
                    } else {
                        let body: Data = Data(jsonString(["hashes": part]).utf8)
                        let answer: JSONObject = try await json(tbRequest("torrents/checkcached?format=object", auth, body: body))
                        found = answer.obj("data")?.keys.map { $0.lowercased() } ?? []
                    }
                    cached.formUnion(found)
                    checked.formUnion(part)
                } catch {
                    // A service that does not answer: its sources are not held back.
                    failed.formUnion(part)
                    checked.formUnion(part)
                }
            }
        }
    }

    // MARK: Requests

    struct Request: Sendable {
        var method: String = "GET"
        var url: String
        var headers: [String: String] = [:]
        var body: Data? = nil

        static func form(_ method: String, _ url: String, _ fields: [String: String]) -> Request {
            form(method, url, pairs: fields.sorted { $0.key < $1.key }.map { ($0.key, $0.value) })
        }

        static func form(_ method: String, _ url: String, pairs: [(String, String)]) -> Request {
            let text: String = pairs.map { urlEncode($0.0) + "=" + urlEncode($0.1) }.joined(separator: "&")
            return Request(method: method, url: url, headers: ["Content-Type": "application/x-www-form-urlencoded"], body: Data(text.utf8))
        }
    }

    private func get(_ url: String) -> Request { Request(url: url) }

    private func rd(_ path: String, _ auth: String, form: [String: String]? = nil, method: String? = nil) -> Request {
        let url: String = "https://api.real-debrid.com/rest/1.0/" + path
        var r: Request = form.map { Request.form("POST", url, $0) } ?? Request(url: url)
        if let method { r.method = method }
        r.headers["Authorization"] = "Bearer " + auth
        return r
    }

    private func tbRequest(_ path: String, _ auth: String, body: Data? = nil, multipart: [String: String]? = nil) -> Request {
        var r = Request(url: Self.tb + "/" + path, headers: ["Authorization": "Bearer " + auth])
        if let body {
            r.method = "POST"
            r.body = body
            r.headers["Content-Type"] = "application/json"
        }
        if let multipart {
            let boundary: String = "morivia-" + UUID().uuidString
            var text: String = ""
            for (k, v) in multipart.sorted(by: { $0.key < $1.key }) {
                text += "--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + k + "\"\r\n\r\n" + v + "\r\n"
            }
            text += "--" + boundary + "--\r\n"
            r.method = "POST"
            r.body = Data(text.utf8)
            r.headers["Content-Type"] = "multipart/form-data; boundary=" + boundary
        }
        return r
    }

    private func adUrl(_ path: String, version: String = "v4") -> String {
        "https://api.alldebrid.com/\(version)/\(path)?agent=\(Self.adAgent)"
    }

    private func adRequest(_ path: String, _ auth: String, form: [String: String]? = nil) -> Request {
        let url: String = adUrl(path)
        var r: Request = form.map { Request.form("POST", url, $0) } ?? Request(url: url)
        r.headers["Authorization"] = "Bearer " + auth
        return r
    }

    private func pm(_ path: String, _ auth: String) -> String {
        "https://www.premiumize.me/api/\(path)?apikey=\(urlEncode(auth))"
    }

    nonisolated static func sendRequest(_ r: Request) async throws -> (code: Int, text: String) {
        try await MoriviaHttp.send(r.method, r.url, headers: r.headers, body: r.body)
    }

    private func send(_ r: Request) async throws -> (code: Int, text: String) {
        do {
            return try await Self.sendRequest(r)
        } catch is CancellationError {
            throw CancellationError()
        } catch {
            throw DebridError.failed
        }
    }

    /// The answer as an object; a refused key and other failures become a [DebridError].
    private func json(_ r: Request) async throws -> JSONObject {
        let answer = try await send(r)
        if answer.code == 401 || answer.code == 403 { throw DebridError.badKey }
        guard (200..<300).contains(answer.code), let o = parseObject(answer.text) else { throw DebridError.failed }
        return o
    }

    /// An AllDebrid answer: its data, with a refused key as a bad key.
    private func ad(_ r: Request) async throws -> JSONObject {
        let answer = try await send(r)
        guard let o = parseObject(answer.text) else { throw DebridError.failed }
        if o.str("status") != "success" {
            let code: String = o.obj("error")?.str("code") ?? ""
            throw code.hasPrefix("AUTH_") || answer.code == 401 ? DebridError.badKey : DebridError.failed
        }
        return o.obj("data") ?? [:]
    }

    // MARK: Files

    static func isVideo(_ name: String) -> Bool {
        let ext: String = (name as NSString).pathExtension.lowercased()
        return videoExtensions.contains(ext)
    }

    /// AllDebrid lists files as a tree (n = name, s = size, l = link, e = what a folder holds), flattened here.
    static func allDebridFiles(_ tree: [Any], _ folder: String = "") -> [(String, Int64, String)] {
        var out: [(String, Int64, String)] = []
        for case let node as JSONObject in tree {
            let name: String = folder + node.str("n")
            if let inside = node.arr("e") {
                out.append(contentsOf: allDebridFiles(inside, name + "/"))
            } else {
                out.append((name, node.long("s") ?? 0, node.str("l")))
            }
        }
        return out
    }

    /// Which file of a torrent to play: the one the add-on named, else the one whose name carries the episode's
    /// number, else the largest video.
    static func pickVideo(_ files: [(String, Int64)], _ fileIdx: Int?, _ video: Video?) -> Int? {
        let videos: [Int] = files.indices.filter { isVideo(files[$0].0) }
        if let fileIdx, videos.contains(fileIdx) { return fileIdx }
        if let season = video?.season, let episode = video?.episode {
            let pattern: String = "(s0*\(season)[ ._-]?e0*\(episode)(?!\\d))|((?<!\\d)0*\(season)x0*\(episode)(?!\\d))"
            let rule: NSRegularExpression = compiledRegex(pattern)
            for i in videos {
                let fileName: String = (files[i].0 as NSString).lastPathComponent
                if releaseFound(rule, fileName) { return i }
            }
        }
        return videos.max { files[$0].1 < files[$1].1 }
    }
}
