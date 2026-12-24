import Foundation
import Observation

/// One "extra" a catalog accepts, such as genre, search or skip.
struct CatalogExtra: Equatable {
    let name: String
    let required: Bool
    let options: [String]
}

/// A catalog an add-on offers: a list of titles of one type.
struct AddonCatalog: Equatable {
    let type: String
    let id: String
    let name: String
    let extras: [CatalogExtra]

    /// Catalogs that need input (a search word, a year) can't be shown as a plain Home row.
    var needsInput: Bool { extras.contains { $0.required } }
    func supports(_ extra: String) -> Bool { extras.contains { $0.name == extra } }
    func options(_ extra: String) -> [String] { extras.first { $0.name == extra }?.options ?? [] }
}

struct AddonResource: Equatable {
    let name: String
    let types: [String]?
    let idPrefixes: [String]?
}

/// An installed add-on (Stremio add-on protocol), described by its manifest.
struct Addon: Identifiable, Equatable {
    let manifestUrl: String
    let id: String
    let version: String
    let name: String
    let description: String
    let logo: String?
    let types: [String]
    let idPrefixes: [String]?
    let resources: [AddonResource]
    let catalogs: [AddonCatalog]
    let rawManifest: String

    var baseUrl: String { manifestUrl.removingSuffix("/manifest.json") }

    /// True when this add-on answers [resource] requests for this type and id.
    func serves(_ resource: String, _ type: String, _ id: String) -> Bool {
        guard let r = resources.first(where: { $0.name == resource }) else { return false }
        let types = r.types ?? self.types
        let prefixes = r.idPrefixes ?? idPrefixes
        return types.contains(type) && (prefixes == nil || prefixes!.isEmpty || prefixes!.contains { id.hasPrefix($0) })
    }

    static func parse(_ manifestUrl: String, _ raw: String) throws -> Addon {
        guard let m = parseObject(raw) else { throw AccountError(message: "Not an add-on manifest") }
        let id = m.str("id"), name = m.str("name")
        guard !id.trimmed.isEmpty, !name.trimmed.isEmpty else { throw AccountError(message: "Not an add-on manifest") }
        let resources: [AddonResource] = (m.arr("resources") ?? []).compactMap { r in
            if let s = r as? String { return AddonResource(name: s, types: nil, idPrefixes: nil) }
            if let o = r as? JSONObject {
                return AddonResource(name: o.str("name"), types: o.arr("types") == nil ? nil : o.strings("types"),
                                     idPrefixes: o.arr("idPrefixes") == nil ? nil : o.strings("idPrefixes"))
            }
            return nil
        }
        let catalogs = m.objects("catalogs").map { c in
            AddonCatalog(type: c.str("type"), id: c.str("id"), name: c.str("name").trimmed.isEmpty ? c.str("id") : c.str("name"),
                         extras: parseExtras(c))
        }
        let logo = m.str("logo")
        return Addon(manifestUrl: manifestUrl, id: id, version: m.str("version"), name: name, description: m.str("description"),
                     logo: logo.hasPrefix("http") ? logo : nil, types: m.strings("types"),
                     idPrefixes: m.arr("idPrefixes") == nil ? nil : m.strings("idPrefixes"),
                     resources: resources, catalogs: catalogs, rawManifest: raw)
    }

    private static func parseExtras(_ c: JSONObject) -> [CatalogExtra] {
        if c.arr("extra") != nil {
            return c.objects("extra").map { CatalogExtra(name: $0.str("name"), required: $0.bool("isRequired"), options: $0.strings("options")) }
        }
        // Older manifests list the names only.
        let required = c.strings("extraRequired")
        let supported = c.strings("extraSupported")
        let genres = c.strings("genres")
        var seen = Set<String>()
        return (supported + required).filter { seen.insert($0).inserted }.map { name in
            CatalogExtra(name: name, required: required.contains(name), options: name == "genre" ? genres : [])
        }
    }
}

/// A title as catalogs list it.
struct MetaPreview: Identifiable, Hashable {
    var id: String
    var type: String
    var name: String
    var poster: String?
    var posterShape: String = "poster"
    var background: String? = nil
    var logo: String? = nil
    var description: String? = nil
    var releaseInfo: String? = nil
    var imdbRating: String? = nil
    var genres: [String] = []
    /// The release date as yyyy-MM-dd, when the catalog says.
    var released: String? = nil

    /// Not out yet, by the date or else the year.
    func unreleased(_ today: String) -> Bool {
        if let released { return released > today }
        let year: Int = Int(String((releaseInfo ?? "").prefix(4))) ?? 0
        let now: Int = Int(String(today.prefix(4))) ?? 0
        return year > now
    }

    static func parse(_ m: JSONObject, _ fallbackType: String) -> MetaPreview? {
        let id = m.str("id").trimmed.isEmpty ? m.str("imdb_id") : m.str("id")
        guard !id.trimmed.isEmpty else { return nil }
        func http(_ key: String) -> String? { let s = m.str(key); return s.hasPrefix("http") ? s : nil }
        let release = m.str("releaseInfo").trimmed.isEmpty ? m.str("year") : m.str("releaseInfo")
        let rating = m.str("imdbRating")
        let released = String(m.str("released").prefix(10))
        return MetaPreview(
            id: id,
            type: m.str("type").trimmed.isEmpty ? fallbackType : m.str("type"),
            name: m.str("name").htmlDecoded,
            poster: http("poster"),
            posterShape: m.str("posterShape").trimmed.isEmpty ? "poster" : m.str("posterShape"),
            background: http("background"),
            logo: http("logo"),
            description: m.text("description")?.htmlDecoded,
            releaseInfo: release.trimmed.isEmpty ? nil : release,
            imdbRating: rating.trimmed.isEmpty || rating == "null" ? nil : rating,
            genres: m.arr("genres") != nil ? m.strings("genres") : m.strings("genre"),
            released: released.count == 10 ? released : nil)
    }
}

/// One episode (or other video) of a title.
struct Video: Identifiable, Hashable {
    /// Season, then episode.
    static func inOrder(_ a: Video, _ b: Video) -> Bool {
        let sa: Int = a.season ?? 0
        let sb: Int = b.season ?? 0
        if sa != sb { return sa < sb }
        let ea: Int = a.episode ?? 0
        let eb: Int = b.episode ?? 0
        return ea < eb
    }

    let id: String
    var title: String
    let season: Int?
    let episode: Int?
    var overview: String?
    var thumbnail: String?
    /// The release date as yyyy-MM-dd, when the add-on gives one.
    var released: String?
    /// The episode's rating out of 10, when the add-on or TMDB gives one.
    var rating: Double? = nil
}

/// Everything the detail page shows about a title, as an add-on describes it.
struct MetaDetail: Equatable {
    var id: String
    var type: String
    var name: String
    var poster: String?
    var background: String?
    var logo: String?
    var description: String?
    var releaseInfo: String?
    var runtime: String?
    var genres: [String]
    var imdbRating: String?
    var status: String?
    var country: String?
    var awards: String?
    var cast: [String]
    var directors: [String]
    var writers: [String]
    /// YouTube ids of the trailers.
    var trailers: [String]
    var videos: [Video]
    /// The add-on the details came from.
    var source: String
    var ageRating: String? = nil

    /// Season numbers in order, with specials (season 0) last.
    var seasons: [Int] {
        let numbers: [Int] = Array(Set(videos.compactMap { $0.season }))
        let regular: [Int] = numbers.filter { $0 != 0 }.sorted()
        let specials: [Int] = numbers.contains(0) ? [0] : []
        return regular + specials
    }

    /// The episode after [video], in season order; specials are left out.
    func videoAfter(_ video: Video) -> Video? {
        let regular = videos.filter { ($0.season ?? 1) > 0 }
        guard let index = regular.firstIndex(where: { $0.id == video.id }) else { return nil }
        return regular[safe: index + 1]
    }

    static func parse(_ m: JSONObject, _ fallbackType: String, _ source: String) -> MetaDetail {
        var trailers: [String] = []
        for t in m.objects("trailers") { if let s = t.text("source") { trailers.append(s) } }
        for t in m.objects("trailerStreams") { if let s = t.text("ytId") { trailers.append(s) } }
        let videos: [Video] = m.objects("videos").compactMap { v in
            guard let id = v.text("id") else { return nil }
            let title = v.str("name").trimmed.isEmpty ? v.str("title") : v.str("name")
            return Video(id: id, title: title.htmlDecoded, season: v.isNull("season") ? nil : v.int("season"),
                         episode: v.isNull("episode") ? (v.isNull("number") ? nil : v.int("number")) : v.int("episode"),
                         overview: (v.text("overview") ?? v.text("description"))?.htmlDecoded, thumbnail: v.text("thumbnail"),
                         released: (v.text("released") ?? v.text("firstAired")).map { String($0.prefix(10)) },
                         rating: v.text("rating").flatMap(Double.init).flatMap { $0 > 0 ? $0 : nil })
        }.sorted(by: Video.inOrder)
        return MetaDetail(
            id: m.str("id").trimmed.isEmpty ? m.str("imdb_id") : m.str("id"),
            type: m.str("type").trimmed.isEmpty ? fallbackType : m.str("type"),
            name: m.str("name").htmlDecoded, poster: m.text("poster"), background: m.text("background"), logo: m.text("logo"),
            description: m.text("description")?.htmlDecoded, releaseInfo: m.text("releaseInfo") ?? m.text("year"),
            runtime: m.text("runtime"), genres: m.arr("genres") != nil ? m.strings("genres") : m.strings("genre"),
            imdbRating: m.text("imdbRating"), status: m.text("status"), country: m.text("country"), awards: m.text("awards"),
            cast: m.strings("cast"), directors: m.strings("director"), writers: m.strings("writer"),
            trailers: trailers.distinct { $0 }, videos: videos, source: source)
    }

    /// What a catalog card already knows, used until (or if) the full details arrive.
    static func from(_ item: MetaPreview) -> MetaDetail {
        MetaDetail(id: item.id, type: item.type, name: item.name, poster: item.poster, background: item.background, logo: item.logo,
                   description: item.description, releaseInfo: item.releaseInfo, runtime: nil, genres: item.genres,
                   imdbRating: item.imdbRating, status: nil, country: nil, awards: nil, cast: [], directors: [], writers: [],
                   trailers: [], videos: [], source: "")
    }

    var preview: MetaPreview {
        MetaPreview(id: id, type: type, name: name, poster: poster, background: background, logo: logo, description: description,
                    releaseInfo: releaseInfo, imdbRating: imdbRating, genres: genres)
    }
}

/// One way to watch a title, as an add-on offers it.
struct Stream: Identifiable, Hashable {
    let addon: String
    let name: String
    let description: String
    let url: String?
    let externalUrl: String?
    let ytId: String?
    let infoHash: String?
    let headers: [String: String]
    let bingeGroup: String?
    var fileIdx: Int? = nil
    var trackers: [String] = []
    /// Found by a plugin provider rather than an add-on.
    var plugin: Bool = false
    /// The size the add-on states for the file, in bytes.
    var videoSize: Int64? = nil
    /// A Usenet release (NZB file), opened through TorBox when it already holds it.
    var nzbUrl: String? = nil

    var id: String {
        let link: String = [url, infoHash, externalUrl, ytId, nzbUrl].compactMap { $0 }.first ?? ""
        let file: Int = fileIdx ?? -1
        return addon + "|" + link + "|" + String(file) + "|" + name + "|" + description
    }

    private var text: String { "\(name) \(description)" }

    /// "4K", "1080p", "720p", "480p" or nil, read from the add-on's own text.
    var quality: String? {
        let t = text.lowercased()
        // A stated line count wins over words like UHD, which also name 1080p copies of UHD discs.
        if t.contains("2160p") { return "4K" }
        if t.contains("1080p") { return "1080p" }
        if t.contains("720p") { return "720p" }
        if t.range(of: #"2160p|\b4k\b|uhd"#, options: .regularExpression) != nil { return "4K" }
        if t.range(of: #"480p|576p|\bsd\b"#, options: .regularExpression) != nil { return "480p" }
        return nil
    }

    var hdr: String? {
        let t = text.lowercased()
        if t.range(of: #"dolby ?vision|\bdv\b|dovi"#, options: .regularExpression) != nil { return "DV" }
        if t.range(of: #"hdr10\+?|\bhdr\b"#, options: .regularExpression) != nil { return "HDR" }
        return nil
    }

    var size: String? {
        guard let r = text.range(of: #"(\d+(?:[.,]\d+)?)\s?(GB|MB|GiB|MiB)"#, options: [.regularExpression, .caseInsensitive]) else { return nil }
        return String(text[r])
    }

    var isTorrent: Bool { url == nil && externalUrl == nil && ytId == nil && infoHash != nil }
    var isUsenet: Bool { url == nil && externalUrl == nil && ytId == nil && infoHash == nil && nzbUrl != nil }

    /// Opens in a player: a web address, or a torrent when a debrid account turns it into one.
    func plays(viaDebrid: Bool) -> Bool { url != nil || (viaDebrid && isTorrent) || isUsenet }

    /// The add-on itself says the debrid service does not hold it yet and would have to fetch it first.
    var markedUncached: Bool {
        let p = #"\[(?:RD|TB|PM|AD|DL|ED|OC|PO)?\s*download\]|\buncached\b|\bnot cached\b|⏳"#
        return name.range(of: p, options: [.regularExpression, .caseInsensitive]) != nil
            || description.range(of: p, options: [.regularExpression, .caseInsensitive]) != nil
    }


    static func parse(_ s: JSONObject, _ addon: String) -> Stream {
        let hints = s.obj("behaviorHints")
        var headers: [String: String] = [:]
        if let request = hints?.obj("proxyHeaders")?.obj("request") { for key in request.keys { headers[key] = request.str(key) } }
        let url = s.str("url")
        let description = s.str("description").trimmed.isEmpty ? s.str("title") : s.str("description")
        let nzb = s.str("nzbUrl")
        return Stream(
            addon: addon, name: s.str("name").trimmed, description: description.trimmed,
            url: url.hasPrefix("http") ? url : nil, externalUrl: s.text("externalUrl"), ytId: s.text("ytId"),
            infoHash: s.text("infoHash"), headers: headers, bingeGroup: hints?.text("bingeGroup"),
            fileIdx: s["fileIdx"] == nil ? nil : s.int("fileIdx"),
            trackers: s.strings("sources").filter { $0.hasPrefix("tracker:") }.map { String($0.dropFirst("tracker:".count)) },
            videoSize: hints?.double("videoSize").flatMap { $0 > 0 ? Int64($0) : nil },
            nzbUrl: nzb.hasPrefix("http") ? nzb : nil)
    }
}

/// One subtitle file an add-on offers.
struct AddonSubtitle: Identifiable, Hashable {
    let id: String
    let url: String
    let lang: String
    let addon: String

    static func parse(_ s: JSONObject, _ addon: String, _ index: Int) -> AddonSubtitle? {
        let url = s.str("url")
        guard url.hasPrefix("http") else { return nil }
        return AddonSubtitle(id: s.text("id") ?? "\(addon)-\(index)", url: url, lang: s.text("lang") ?? "und", addon: addon)
    }
}

/// The active profile's installed add-ons, in the viewer's order. Every profile has its own list.
/// A new profile starts with no add-ons: the viewer installs the ones they want.
@MainActor @Observable
final class AddonStore {
    private(set) var addons: [Addon] = []
    /// Bumped whenever the list changes, so Home knows to reload.
    private(set) var revision = 0

    @ObservationIgnored private var profileId: String?
    @ObservationIgnored private var prefs: Prefs?
    /// Told after every change to the list, so the account can follow it.
    @ObservationIgnored var onChanged: (() -> Void)?
    /// Answers for TMDB's lists, which look like an add-on's catalogs.
    @ObservationIgnored weak var tmdb: TmdbStore?
    /// The viewer's media servers, whose libraries also look like catalogs.
    @ObservationIgnored weak var media: MediaStore?

    private func prefs(_ id: String) -> Prefs { Prefs.named("morivia_addons_\(id)", .file) }

    /// Shows the profile's own add-ons.
    func loadFor(_ id: String) {
        profileId = id
        prefs = prefs(id)
        addons = parseArray(prefs?.string(Self.keyList) ?? "[]").compactMap { item in
            guard let o = item as? JSONObject else { return nil }
            return try? Addon.parse(o.str("url"), o.str("manifest"))
        }
        revision += 1
    }

    func deleteFor(_ id: String) { prefs(id).clear() }

    /**
     * The first time a profile is used. An account's profile starts with no add-ons: the viewer chooses their own.
     * A guest's empty profile would get [guestDefaultUrls] once, all or none, in one change before Home is built; the
     * list is empty since build 376, so nothing is fetched. They are remembered as defaults, so an account they never belonged to never gets them.
     */
    func ensureDefaults(guest: Bool = false) async {
        guard let prefs else { return }
        if !prefs.bool(Self.keyDefaultsDone) { prefs.put(Self.keyDefaultsDone, true) }
        guard guest, !Self.guestDefaultUrls.isEmpty, addons.isEmpty, !prefs.bool(Self.keyGuestDefaultsDone) else { return }
        let id = profileId
        var got: [Addon] = []
        for url in Self.guestDefaultUrls {
            guard let addon = try? await fetch(url) else { return }
            got.append(addon)
        }
        guard profileId == id, addons.isEmpty, let now = self.prefs else { return }
        now.edit { $0.put(Self.keyGuestDefaults, got.map(\.manifestUrl)).put(Self.keyGuestDefaultsDone, true) }
        save(got)
    }

    /// The guest defaults still on this profile as they were given (not installed by the viewer since).
    var guestDefaults: [String] { Array(prefs?.stringSet(Self.keyGuestDefaults) ?? []) }

    /// The add-on at [url] is the viewer's own from now on, not a default given to a guest.
    func forgetGuestDefault(_ url: String) {
        guard let prefs else { return }
        var left = prefs.stringSet(Self.keyGuestDefaults)
        if left.remove(url) != nil { prefs.put(Self.keyGuestDefaults, Array(left)) }
    }

    /// Forgets that any add-on here was a guest default.
    func forgetGuestDefaults() { prefs?.remove(Self.keyGuestDefaults) }

    /// Installs an add-on from its address, or replaces the installed copy with the same id.
    @discardableResult
    func install(_ input: String) async throws -> Addon {
        let addon = try await fetch(Self.normalize(input))
        forgetGuestDefault(addon.manifestUrl)
        var list = addons
        if let existing = list.firstIndex(where: { $0.id == addon.id }) { list[existing] = addon } else { list.append(addon) }
        save(list)
        return addon
    }

    func remove(_ addon: Addon) { save(addons.filter { $0.id != addon.id }) }

    func move(_ addon: Addon, _ delta: Int) {
        var list = addons
        guard let from = list.firstIndex(where: { $0.id == addon.id }), list.indices.contains(from + delta) else { return }
        list.insert(list.remove(at: from), at: from + delta)
        save(list)
    }

    /// Makes the list exactly [urls], in that order, installing the ones that are new. Returns the addresses that could not be added.
    func arrange(_ urls: [String], silently: Bool = false) async -> [String] {
        var failed: [String] = []
        var next: [Addon] = []
        for url in urls {
            if let known = addons.first(where: { $0.manifestUrl == url }) { next.append(known); continue }
            if let fetched = try? await fetch(Self.normalize(url)) { next.append(fetched) } else { failed.append(url) }
        }
        save(next.distinct { $0.id }, notify: !silently)
        return failed
    }

    /// Puts the account's list in place of the profile's, if [id] is still the profile on show.
    func replace(_ list: [Addon], for id: String) {
        guard profileId == id else { return }
        save(list)
    }

    /// Fetches every manifest again, keeping the old copy of any add-on that doesn't answer.
    func refreshAll() async {
        let current = addons
        let fresh = await withTaskGroup(of: (Int, Addon).self) { group -> [Addon] in
            for (i, a) in current.enumerated() {
                group.addTask { (i, (try? await AddonStore.fetchManifest(a.manifestUrl)) ?? a) }
            }
            var out = current
            for await (i, a) in group { out[i] = a }
            return out
        }
        save(fresh)
    }

    func catalog(_ addon: Addon, _ catalog: AddonCatalog, extras: [(String, String)] = []) async throws -> [MetaPreview] {
        if addon.id == TmdbStore.sourceId { return try await tmdb?.titles(catalog.type, catalog.id, extras) ?? [] }
        if addon.id.hasPrefix(MediaStore.sourcePrefix) {
            guard let media else { return [] }
            return try await media.titles(addon, catalog, extras)
        }
        let extraPath = extras.isEmpty ? "" : "/" + extras.map { "\(urlEncode($0.0))=\(urlEncode($0.1))" }.joined(separator: "&")
        let url = "\(addon.baseUrl)/catalog/\(urlEncode(catalog.type))/\(urlEncode(catalog.id))\(extraPath).json"
        let metas = try await MoriviaHttp.getJSON(url).objects("metas")
        return metas.compactMap { MetaPreview.parse($0, catalog.type) }.distinct { $0.id }
    }

    /// Full details of a title from the first add-on, in the user's order, that has them.
    func meta(_ type: String, _ id: String) async -> MetaDetail? {
        if id.hasPrefix(MediaStore.idPrefix) {
            guard let media else { return nil }
            return await media.meta(type, id)
        }
        for addon in addons where addon.serves("meta", type, id) {
            if let m = try? await MoriviaHttp.getJSON("\(addon.baseUrl)/meta/\(urlEncode(type))/\(urlEncode(id)).json").obj("meta") {
                return MetaDetail.parse(m, type, addon.name)
            }
        }
        return nil
    }

    /// One add-on's sources for a movie or an episode.
    nonisolated static func streams(_ addon: Addon, _ type: String, _ id: String) async throws -> [Stream] {
        try await MoriviaHttp.getJSON("\(addon.baseUrl)/stream/\(urlEncode(type))/\(urlEncode(id)).json")
            .objects("streams").map { Stream.parse($0, addon.name) }
    }

    /// One add-on's subtitle files for a movie or an episode.
    nonisolated static func subtitles(_ addon: Addon, _ type: String, _ id: String) async throws -> [AddonSubtitle] {
        try await MoriviaHttp.getJSON("\(addon.baseUrl)/subtitles/\(urlEncode(type))/\(urlEncode(id)).json")
            .objects("subtitles").enumerated().compactMap { AddonSubtitle.parse($1, addon.name, $0) }
    }

    private func fetch(_ url: String) async throws -> Addon { try await Self.fetchManifest(url) }

    nonisolated static func fetchManifest(_ url: String) async throws -> Addon {
        try Addon.parse(url, try await MoriviaHttp.getText(url))
    }

    private func save(_ list: [Addon], notify: Bool = true) {
        guard profileId != nil else { return }
        addons = list
        revision += 1
        if notify { onChanged?() }
        prefs?.put(Self.keyList, jsonString(list.map { ["url": $0.manifestUrl, "manifest": $0.rawManifest] as JSONObject }))
    }

    private static let keyList = "list"
    private static let keyDefaultsDone = "defaults_done"
    private static let keyGuestDefaults = "guest_defaults"
    private static let keyGuestDefaultsDone = "guest_defaults_done"
    /// Defaults for a viewer without an account (Android: `AddonStore.GUEST_DEFAULTS`). Empty on purpose since build
    /// 376: no profile, guest or account, ever gets an add-on by itself; a guest starts with none, as an account does.
    static let guestDefaultUrls: [String] = []

    /// Accepts stremio:// links, addresses without https:// and addresses without /manifest.json.
    nonisolated static func normalize(_ input: String) -> String {
        var url = input.trimmed
        if url.lowercased().hasPrefix("stremio://") { url = "https://" + url.dropFirst("stremio://".count) }
        if !url.lowercased().hasPrefix("http://") && !url.lowercased().hasPrefix("https://") { url = "https://" + url }
        while url.hasSuffix("/") { url.removeLast() }
        // The link to an add-on's own settings page is often what gets copied; the add-on sits beside it.
        if url.lowercased().hasSuffix("/configure") {
            url = String(url.dropLast("/configure".count))
            while url.hasSuffix("/") { url.removeLast() }
        }
        if !url.hasSuffix("/manifest.json") { url += "/manifest.json" }
        return url
    }
}
