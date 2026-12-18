import Foundation
import Observation

// Live TV from the viewer's own sources: M3U playlists and Xtream Codes logins, with an XMLTV guide.
// Morivia ships no channels and points to no provider.

// MARK: - Sources, channels and programmes

/// A place the viewer gets live channels from: an M3U playlist or an Xtream Codes login, from a provider of their own.
struct LiveSource: Identifiable, Hashable {
    static let m3u = "m3u"
    static let xtream = "xtream"

    let id: String
    let name: String
    /// `m3u` or `xtream`.
    let kind: String
    /// The playlist's address, or the Xtream server.
    let url: String
    var user: String = ""
    var password: String = ""
    /// XMLTV guide; for Xtream it is found from the login when left empty.
    var guide: String = ""

    /// The Xtream server without a trailing slash.
    var server: String {
        var s: String = url
        while s.hasSuffix("/") { s.removeLast() }
        return s
    }

    func toJson() -> JSONObject {
        ["id": id, "name": name, "kind": kind, "url": url, "user": user, "password": password, "guide": guide]
    }

    static func from(_ o: JSONObject) -> LiveSource {
        let kind: String = o["kind"] == nil ? m3u : o.str("kind")
        return LiveSource(id: o.str("id"), name: o.str("name"), kind: kind, url: o.str("url"),
                          user: o.str("user"), password: o.str("password"), guide: o.str("guide"))
    }
}

struct LiveChannel: Identifiable, Hashable {
    /// Unique in the app: the source's id and the channel's own.
    let key: String
    let sourceId: String
    let name: String
    let logo: String?
    let group: String
    let url: String
    /// The id the guide knows the channel by.
    let guideId: String?
    /// Days back the provider keeps, for catch-up; 0 when it keeps none.
    let archiveDays: Int
    /// Xtream's stream number, for catch-up addresses.
    var streamId: String? = nil
    /// Unlocks the channel when the provider protects it with ClearKey.
    var clearKey: ClearKey? = nil

    var id: String { key }
}

struct LiveProgramme: Hashable {
    let start: Int64
    let end: Int64
    let title: String
    let description: String?
}

// MARK: - ClearKey

/// What unlocks a ClearKey-protected stream: the keys themselves (key id to key) or the address of a ClearKey
/// license server. Only ClearKey: streams locked with other systems cannot be opened.
struct ClearKey: Hashable {
    var keys: [String: String] = [:]
    var licenseUrl: String? = nil

    /// The answer a ClearKey license server would give, built from the keys (a JSON Web Key set).
    func licenseJson() -> Data {
        var list: [JSONObject] = []
        for (kid, key) in keys.sorted(by: { $0.key < $1.key }) {
            let entry: JSONObject = ["kty": "oct", "kid": ClearKey.base64Url(kid), "k": ClearKey.base64Url(key)]
            list.append(entry)
        }
        let set: JSONObject = ["keys": list, "type": "temporary"]
        return Data(jsonString(set).utf8)
    }

    /// A key or key id as ClearKey wants it: base64url without padding. Hex is converted; base64 is tidied.
    static func base64Url(_ value: String) -> String {
        let plain: String = value.trimmed.replacingOccurrences(of: "-", with: "")
        let isHex: Bool = plain.count == 32 && plain.allSatisfy { $0.isHexDigit }
        if !isHex {
            var tidy: String = value.trimmed.replacingOccurrences(of: "+", with: "-").replacingOccurrences(of: "/", with: "_")
            while tidy.hasSuffix("=") { tidy.removeLast() }
            return tidy
        }
        var bytes: [UInt8] = []
        var index = plain.startIndex
        while index < plain.endIndex {
            let next = plain.index(index, offsetBy: 2)
            bytes.append(UInt8(plain[index..<next], radix: 16) ?? 0)
            index = next
        }
        var out: String = Data(bytes).base64EncodedString()
        out = out.replacingOccurrences(of: "+", with: "-").replacingOccurrences(of: "/", with: "_")
        while out.hasSuffix("=") { out.removeLast() }
        return out
    }

    /// Reads keys written as text: "kid:key", several joined by commas, a JSON object of kid to key, or a license
    /// server address.
    static func parse(_ text: String?) -> ClearKey? {
        let t: String = (text ?? "").trimmed
        if t.isEmpty { return nil }
        if t.hasPrefix("http") { return ClearKey(licenseUrl: t) }
        if t.hasPrefix("{") {
            guard let o = parseObject(t) else { return nil }
            return from(o)
        }
        var keys: [String: String] = [:]
        let pairs: [Substring] = t.split(whereSeparator: { $0 == "," || $0 == ";" || $0 == " " })
        for pair in pairs {
            let parts: [String] = String(pair).trimmed.components(separatedBy: ":")
            guard parts.count == 2 else { continue }
            let kid: String = parts[0].trimmed
            let key: String = parts[1].trimmed
            if !kid.isEmpty && !key.isEmpty { keys[kid] = key }
        }
        return keys.isEmpty ? nil : ClearKey(keys: keys)
    }

    /// Reads what an add-on sends: a text form, an object of kid to key, or {keys, licenseUrl}.
    static func from(_ value: Any?) -> ClearKey? {
        if let s = value as? String { return parse(s) }
        guard let o = value as? JSONObject else { return nil }
        let first: String = o.str("licenseUrl").trimmed
        let address: String = first.isEmpty ? o.str("license_url") : o.str("licenseUrl")
        let url: String? = address.hasPrefix("http") ? address : nil
        let source: JSONObject = o.obj("keys") ?? o
        var keys: [String: String] = [:]
        for (k, v) in source {
            guard let text = v as? String, k != "licenseUrl", k != "license_url", !text.trimmed.isEmpty else { continue }
            keys[k] = text
        }
        if keys.isEmpty && url == nil { return nil }
        return ClearKey(keys: keys, licenseUrl: url)
    }

    /// The ClearKey part of an add-on stream, wherever the add-on put it.
    static func ofStream(_ s: JSONObject) -> ClearKey? {
        let hints: JSONObject? = s.obj("behaviorHints")
        let drm: JSONObject? = s.obj("drm")
        let places: [Any?] = [s["clearKeys"], hints?["clearKeys"], drm?["clearkey"], drm?["clearKey"], drm?["org.w3.clearkey"]]
        for place in places {
            if let key = from(place) { return key }
        }
        return nil
    }
}

// MARK: - Reading playlists and guides

/// The readers for playlists and guides. They hold no state, so they run away from the main thread.
enum LiveParsing {
    static let dayMs: Int64 = 86_400_000

    private static let attribute: NSRegularExpression = {
        // The pattern is fixed, so it always compiles.
        try! NSRegularExpression(pattern: #"([\w-]+)="([^"]*)""#)
    }()

    /// The guide is a large file: it gets more time than ordinary requests.
    static let guideSession: URLSession = {
        let config = URLSessionConfiguration.default
        config.timeoutIntervalForRequest = 30
        config.timeoutIntervalForResource = 300
        config.httpAdditionalHeaders = ["User-Agent": MoriviaHttp.userAgent]
        return URLSession(configuration: config)
    }()

    /// The name="value" pairs of a line, names in lower case.
    static func attributes(_ line: String) -> [String: String] {
        let ns = line as NSString
        var out: [String: String] = [:]
        for m in attribute.matches(in: line, range: NSRange(location: 0, length: ns.length)) {
            let name: String = ns.substring(with: m.range(at: 1)).lowercased()
            if out[name] == nil { out[name] = ns.substring(with: m.range(at: 2)) }
        }
        return out
    }

    private static func lines(_ text: String) -> [String] {
        text.components(separatedBy: CharacterSet.newlines).map { $0.trimmed }
    }

    /// The guide address in a playlist's #EXTM3U line (url-tvg or x-tvg-url); the first when several are listed.
    static func playlistGuide(_ text: String) -> String? {
        guard let head = lines(text).first(where: { !$0.isEmpty }) else { return nil }
        guard head.lowercased().hasPrefix("#extm3u") else { return nil }
        let attrs: [String: String] = attributes(head)
        guard let list = attrs["url-tvg"] ?? attrs["x-tvg-url"] else { return nil }
        let parts: [String] = list.components(separatedBy: ",").map { $0.trimmed }
        return parts.first { $0.hasPrefix("http") }
    }

    /// Reads an M3U playlist: #EXTINF lines with tvg-id, tvg-logo, group-title and catchup-days.
    static func parseM3u(_ sourceId: String, _ text: String) -> [LiveChannel] {
        var out: [LiveChannel] = []
        var info: String?
        // Kodi-style lines between #EXTINF and the address: the ClearKey type and its keys or server.
        var licenseType: String?
        var licenseKey: String?
        for line in lines(text) {
            let lower: String = line.lowercased()
            if lower.hasPrefix("#extinf") {
                info = line
                licenseType = nil
                licenseKey = nil
            } else if lower.hasPrefix("#kodiprop:") {
                let body: String = line.substringAfter(":")
                let name: String
                let value: String
                if let eq = body.firstIndex(of: "=") {
                    name = String(body[..<eq]).trimmed.lowercased()
                    value = String(body[body.index(after: eq)...]).trimmed
                } else {
                    name = body.trimmed.lowercased()
                    value = ""
                }
                if name == "inputstream.adaptive.license_type" { licenseType = value.lowercased() }
                if name == "inputstream.adaptive.license_key" { licenseKey = value }
            } else if line.isEmpty || line.hasPrefix("#") {
                continue
            } else if let head = info {
                let attrs: [String: String] = attributes(head)
                let afterComma: String
                if let comma = head.lastIndex(of: ",") {
                    afterComma = String(head[head.index(after: comma)...]).trimmed
                } else {
                    afterComma = head.trimmed
                }
                let name: String = afterComma.isEmpty ? (attrs["tvg-name"] ?? "") : afterComma
                let tvgId: String? = (attrs["tvg-id"] ?? "").trimmed.isEmpty ? nil : attrs["tvg-id"]
                let logo: String? = (attrs["tvg-logo"] ?? "").hasPrefix("http") ? attrs["tvg-logo"] : nil
                let days: Int = Int(attrs["catchup-days"] ?? attrs["tvg-rec"] ?? "") ?? 0
                var clearKey: ClearKey?
                if let key = licenseKey, licenseType == nil || licenseType!.contains("clearkey") {
                    clearKey = ClearKey.parse(key.substringBefore("|"))
                }
                out.append(LiveChannel(key: sourceId + "|" + (tvgId ?? line), sourceId: sourceId, name: name, logo: logo,
                                       group: attrs["group-title"] ?? "", url: line, guideId: tvgId, archiveDays: days,
                                       streamId: nil, clearKey: clearKey))
                info = nil
            }
        }
        return out.distinct { $0.key }
    }

    /// Reads an XMLTV guide, keeping only [wanted] channels from a day back to two days ahead.
    static func parseXmlTv(_ data: Data, wanted: Set<String>) -> [String: [LiveProgramme]] {
        let now: Int64 = nowMs()
        let reader = XmlTvReader(wanted: wanted, from: now - dayMs, to: now + 2 * dayMs)
        let parser = XMLParser(data: data)
        parser.shouldResolveExternalEntities = false
        parser.delegate = reader
        _ = parser.parse()
        var out: [String: [LiveProgramme]] = [:]
        for (channel, list) in reader.found {
            out[channel] = list.sorted { $0.start < $1.start }
        }
        return out
    }

    /// The contents of a gzip file, or nil when it is not one.
    static func gunzip(_ input: Data) -> Data? {
        // Counted from zero, so the offsets below are the file's own.
        let data: Data = input.startIndex == 0 ? input : Data([UInt8](input))
        let count: Int = data.count
        guard count > 18, data[0] == 0x1f, data[1] == 0x8b, data[2] == 8 else { return nil }
        let flags: UInt8 = data[3]
        var at = 10
        if flags & 4 != 0 {
            guard at + 2 <= count else { return nil }
            let extra: Int = Int(data[at]) | (Int(data[at + 1]) << 8)
            at += 2 + extra
        }
        if flags & 8 != 0 {
            while at < count && data[at] != 0 { at += 1 }
            at += 1
        }
        if flags & 16 != 0 {
            while at < count && data[at] != 0 { at += 1 }
            at += 1
        }
        if flags & 2 != 0 { at += 2 }
        guard at < count - 8 else { return nil }
        // What follows the header is plain DEFLATE, which Foundation's zlib setting reads.
        let body = data.subdata(in: at..<(count - 8))
        guard let out = try? (body as NSData).decompressed(using: .zlib) else { return nil }
        return out as Data
    }
}

/// Walks an XMLTV file and keeps the programmes of the channels asked for.
final class XmlTvReader: NSObject, XMLParserDelegate {
    private enum Field { case title, desc }

    let wanted: Set<String>
    let from: Int64
    let to: Int64
    private(set) var found: [String: [LiveProgramme]] = [:]

    private var channel: String?
    private var start: Int64?
    private var end: Int64?
    private var title: String?
    private var desc: String?
    private var reading: Field?
    private var buffer = ""
    private let format: DateFormatter = {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.timeZone = TimeZone(identifier: "UTC")
        f.dateFormat = "yyyyMMddHHmmss Z"
        return f
    }()

    init(wanted: Set<String>, from: Int64, to: Int64) {
        self.wanted = wanted
        self.from = from
        self.to = to
    }

    private func time(_ value: String?) -> Int64? {
        guard let v = value?.trimmed, !v.isEmpty else { return nil }
        let text: String = v.count > 14 && v.contains(" ") ? v : String(v.prefix(14)) + " +0000"
        guard let date = format.date(from: text) else { return nil }
        return Int64(date.timeIntervalSince1970 * 1000)
    }

    func parser(_ parser: XMLParser, didStartElement elementName: String, namespaceURI: String?,
                qualifiedName qName: String?, attributes attributeDict: [String: String] = [:]) {
        switch elementName {
        case "programme":
            let id: String? = attributeDict["channel"]
            // Programmes of channels nobody has are passed over.
            channel = id.flatMap { wanted.contains($0) ? $0 : nil }
            start = time(attributeDict["start"])
            end = time(attributeDict["stop"])
            title = nil
            desc = nil
            reading = nil
        case "title":
            if channel != nil && title == nil {
                reading = .title
                buffer = ""
            }
        case "desc":
            if channel != nil && desc == nil {
                reading = .desc
                buffer = ""
            }
        default:
            break
        }
    }

    func parser(_ parser: XMLParser, foundCharacters string: String) {
        if reading != nil { buffer += string }
    }

    func parser(_ parser: XMLParser, foundCDATA CDATABlock: Data) {
        if reading != nil { buffer += String(decoding: CDATABlock, as: UTF8.self) }
    }

    func parser(_ parser: XMLParser, didEndElement elementName: String, namespaceURI: String?, qualifiedName qName: String?) {
        switch elementName {
        case "title":
            if reading == .title {
                title = buffer
                reading = nil
            }
        case "desc":
            if reading == .desc {
                desc = buffer
                reading = nil
            }
        case "programme":
            if let c = channel, let s = start, let e = end, e > from, s < to {
                let programme = LiveProgramme(start: s, end: e, title: title ?? "", description: desc)
                found[c, default: []].append(programme)
            }
            channel = nil
            reading = nil
        default:
            break
        }
    }
}

// MARK: - The store

/// The profile's live sources, their channels and guide. Sources are kept in the profile's settings ("live_<profile>"
/// in "morivia_settings_<shared profile>", as on Android), per profile, so they follow the account to every TV and
/// never mix between profiles.
@MainActor @Observable
final class LiveTvStore {
    private(set) var sources: [LiveSource] = []
    private(set) var channels: [LiveChannel] = []
    private(set) var favourites: Set<String> = []
    private(set) var loading = false
    private(set) var failed = false
    /// Guide by the channel's guide id, a day back and two ahead.
    private(set) var guide: [String: [LiveProgramme]] = [:]

    @ObservationIgnored private let settings: ProfileSettings
    @ObservationIgnored private var loadedFor: String?
    /// The guide an M3U playlist names in its first line (url-tvg), by source.
    @ObservationIgnored private var playlistGuides: [String: String] = [:]
    @ObservationIgnored private var profile = ""

    /// The channel last played, so Live TV puts focus back on it when the player closes; cleared once used.
    @ObservationIgnored var lastChannel: String?
    /// The channels channel up and down move through: the list the playing channel was picked from.
    @ObservationIgnored fileprivate(set) var liveList: [LiveChannel] = []
    /// What Live TV last handed to the player: the stream's id, its channel, and whether it is the live channel
    /// (true) or a programme from the archive (false).
    @ObservationIgnored fileprivate var started: (streamId: String, channel: LiveChannel, live: Bool)?

    init(settings: ProfileSettings) { self.settings = settings }

    /// Switches to a profile's sources and favourites.
    func loadFor(_ profileId: String) {
        profile = profileId
        load()
    }

    private var dataKey: String { "live_\(profile)" }

    private func load() {
        let saved: JSONObject = parseObject(settings.string(dataKey, "{}")) ?? [:]
        sources = saved.objects("sources").map(LiveSource.from)
        favourites = Set(saved.strings("favourites"))
        if loadedFor != profile {
            channels = []
            guide = [:]
        }
    }

    private func save() {
        let data: JSONObject = ["sources": sources.map { $0.toJson() }, "favourites": Array(favourites)]
        settings.set(dataKey, jsonString(data))
    }

    func add(_ source: LiveSource) {
        sources = sources.filter { $0.id != source.id } + [source]
        save()
        loadedFor = nil
    }

    func remove(_ id: String) {
        sources = sources.filter { $0.id != id }
        favourites = favourites.filter { !$0.hasPrefix(id + "|") }
        channels = channels.filter { $0.sourceId != id }
        save()
    }

    func toggleFavourite(_ key: String) {
        if favourites.contains(key) { favourites.remove(key) } else { favourites.insert(key) }
        save()
    }

    func favouriteChannels() -> [LiveChannel] { channels.filter { favourites.contains($0.key) } }

    /// The groups the channels are sorted into, in the playlist's order.
    func groups() -> [String] {
        channels.map { $0.group }.filter { !$0.trimmed.isEmpty }.distinct { $0 }
    }

    /// Reads the channels of every source, then the guide.
    func refresh(force: Bool = false) async {
        load()
        if !force && loadedFor == profile && !channels.isEmpty { return }
        if sources.isEmpty {
            channels = []
            return
        }
        loading = true
        failed = false
        let reading: [LiveSource] = sources
        var read: [[LiveChannel]?] = []
        for source in reading {
            do {
                read.append(try await channelsOf(source))
            } catch {
                print("MoriviaLive: a source could not be read: \(type(of: error))")
                read.append(nil)
            }
        }
        failed = read.contains { $0 == nil }
        channels = read.compactMap { $0 }.flatMap { $0 }
        loadedFor = profile
        loading = false
        var merged: [String: [LiveProgramme]] = [:]
        for source in reading {
            let part: [String: [LiveProgramme]] = (try? await guideOf(source)) ?? [:]
            merged.merge(part) { _, newer in newer }
        }
        guide = merged
    }

    /// What is on now, and next, on a channel.
    func nowAndNext(_ channel: LiveChannel, at: Int64 = nowMs()) -> (LiveProgramme?, LiveProgramme?) {
        let list: [LiveProgramme] = programmes(channel)
        let now: LiveProgramme? = list.first { at >= $0.start && at < $0.end }
        let after: Int64 = now?.end ?? at
        let next: LiveProgramme? = list.first { $0.start >= after }
        return (now, next)
    }

    func programmes(_ channel: LiveChannel) -> [LiveProgramme] {
        guard let id = channel.guideId else { return [] }
        return guide[id] ?? []
    }

    /// The address of a programme that already aired, when the provider keeps an archive.
    func catchUp(_ channel: LiveChannel, _ programme: LiveProgramme) -> String? {
        let now: Int64 = nowMs()
        if channel.archiveDays <= 0 || programme.end > now { return nil }
        if programme.start < now - Int64(channel.archiveDays) * LiveParsing.dayMs { return nil }
        guard let source = sources.first(where: { $0.id == channel.sourceId }) else { return nil }
        let minutes: Int64 = max(1, (programme.end - programme.start) / 60_000)
        if source.kind == LiveSource.xtream, let streamId = channel.streamId {
            let f = DateFormatter()
            f.locale = Locale(identifier: "en_US_POSIX")
            f.timeZone = TimeZone.current
            f.dateFormat = "yyyy-MM-dd:HH-mm"
            let start: String = f.string(from: Date(timeIntervalSince1970: Double(programme.start) / 1000))
            return "\(source.server)/timeshift/\(source.user)/\(source.password)/\(minutes)/\(start)/\(streamId).ts"
        }
        // The common M3U form: the start time and length as query words.
        let joint: String = channel.url.contains("?") ? "&" : "?"
        return "\(channel.url)\(joint)utc=\(programme.start / 1000)&lutc=\(now / 1000)"
    }

    /// The source a channel comes from, by name, for the player's source line.
    func sourceName(_ channel: LiveChannel) -> String {
        sources.first { $0.id == channel.sourceId }?.name ?? ""
    }

    private func channelsOf(_ source: LiveSource) async throws -> [LiveChannel] {
        if source.kind == LiveSource.xtream { return try await xtreamChannels(source) }
        let text: String = try await MoriviaHttp.getText(source.url, timeout: 60)
        let id: String = source.id
        let parsed: ([LiveChannel], String?) = await Task.detached(priority: .userInitiated) { () -> ([LiveChannel], String?) in
            (LiveParsing.parseM3u(id, text), LiveParsing.playlistGuide(text))
        }.value
        if let found = parsed.1 { playlistGuides[id] = found } else { playlistGuides.removeValue(forKey: id) }
        return parsed.0
    }

    private func xtreamChannels(_ source: LiveSource) async throws -> [LiveChannel] {
        let base: String = "\(source.server)/player_api.php?username=\(urlEncode(source.user))&password=\(urlEncode(source.password))"
        var groups: [String: String] = [:]
        if let categories = try? await MoriviaHttp.getArray(base + "&action=get_live_categories") {
            for case let c as JSONObject in categories { groups[c.str("category_id")] = c.str("category_name") }
        }
        let streams: [Any] = try await MoriviaHttp.getArray(base + "&action=get_live_streams")
        var out: [LiveChannel] = []
        for case let c as JSONObject in streams {
            let id: String = c.str("stream_id")
            if id.trimmed.isEmpty { continue }
            let icon: String = c.str("stream_icon")
            let epg: String = c.str("epg_channel_id")
            let archived: Bool = (c.int("tv_archive") ?? 0) == 1
            let days: Int = archived ? (c.int("tv_archive_duration") ?? 0) : 0
            out.append(LiveChannel(key: "\(source.id)|\(id)", sourceId: source.id, name: c.str("name").trimmed,
                                   logo: icon.hasPrefix("http") ? icon : nil, group: groups[c.str("category_id")] ?? "",
                                   url: "\(source.server)/live/\(source.user)/\(source.password)/\(id).m3u8",
                                   guideId: epg.trimmed.isEmpty ? nil : epg, archiveDays: days, streamId: id, clearKey: nil))
        }
        return out
    }

    private func guideOf(_ source: LiveSource) async throws -> [String: [LiveProgramme]] {
        let address: String
        if !source.guide.trimmed.isEmpty {
            address = source.guide
        } else if source.kind == LiveSource.xtream {
            address = "\(source.server)/xmltv.php?username=\(urlEncode(source.user))&password=\(urlEncode(source.password))"
        } else {
            address = playlistGuides[source.id] ?? ""
        }
        if address.trimmed.isEmpty { return [:] }
        let wanted: Set<String> = Set(channels.filter { $0.sourceId == source.id }.compactMap { $0.guideId })
        if wanted.isEmpty { return [:] }
        guard let url = URL(string: address.trimmed) else { return [:] }
        let (data, response) = try await LiveParsing.guideSession.data(from: url)
        let code: Int = (response as? HTTPURLResponse)?.statusCode ?? 0
        guard (200..<300).contains(code) else { throw HttpError(code: code, message: "HTTP \(code)") }
        let packed: Bool = address.hasSuffix(".gz")
        return await Task.detached(priority: .utility) { () -> [String: [LiveProgramme]] in
            if let plain = LiveParsing.gunzip(data) { return LiveParsing.parseXmlTv(plain, wanted: wanted) }
            // A .gz address that is not gzip after all cannot be read.
            if packed { return [:] }
            return LiveParsing.parseXmlTv(data, wanted: wanted)
        }.value
    }

    // MARK: Playing

    /// A channel or archived programme as a source the player opens.
    fileprivate func stream(_ channel: LiveChannel, url: String) -> Stream {
        Stream(addon: sourceName(channel), name: channel.name, description: "", url: url, externalUrl: nil, ytId: nil,
               infoHash: nil, headers: [:], bingeGroup: nil)
    }
}

// MARK: - Playing channels

extension AppModel {
    /// Plays a channel; channel up and down then move along [list], the list it was picked from.
    func playChannel(_ channel: LiveChannel, in list: [LiveChannel]) {
        live.liveList = list
        live.lastChannel = channel.key
        let stream: Stream = live.stream(channel, url: channel.url)
        live.started = (streamId: stream.id, channel: channel, live: true)
        let now: String? = live.nowAndNext(channel).0?.title
        playing = PlayRequest(stream: stream, title: channel.name, subtitle: now)
    }

    /// A programme that already aired, from the provider's archive.
    func playCatchUp(_ channel: LiveChannel, _ programme: LiveProgramme) {
        guard let url = live.catchUp(channel, programme) else { return }
        let stream: Stream = live.stream(channel, url: url)
        live.started = (streamId: stream.id, channel: channel, live: false)
        playing = PlayRequest(stream: stream, title: programme.title, subtitle: channel.name)
    }

    /// The live channel the player is showing, or nil (an archived programme or anything else is not one).
    var playingChannel: LiveChannel? {
        guard let request = playing, let started = live.started, started.live else { return nil }
        return started.streamId == request.stream.id ? started.channel : nil
    }

    /// The ClearKey of the channel or archived programme the player is showing, when the provider locks it.
    var playingClearKey: ClearKey? {
        guard let request = playing, let started = live.started, started.streamId == request.stream.id else { return nil }
        return started.channel.clearKey
    }

    /// Channel up (+1) or down (-1) from the one playing.
    func stepChannel(_ delta: Int) {
        guard let current = playingChannel else { return }
        let list: [LiveChannel] = live.liveList
        if list.isEmpty { return }
        let at: Int = list.firstIndex { $0.key == current.key } ?? 0
        let count: Int = list.count
        let index: Int = ((at + delta) % count + count) % count
        playChannel(list[index], in: list)
    }
}
