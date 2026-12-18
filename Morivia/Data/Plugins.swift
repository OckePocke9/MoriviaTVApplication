import Foundation
import Observation
import CryptoKit

/// One source provider of a plugin repository: a name and the script that finds streams.
struct PluginProvider: Identifiable, Hashable {
    let id: String
    let name: String
    let version: String
    let description: String
    let types: [String]
    /// The script's full web address.
    let script: String
}

/// A repository the viewer added, in Morivia's plugin format (described in the Android app's docs/PLUGINS.md).
struct PluginRepository: Identifiable, Hashable {
    let url: String
    let name: String
    let version: String
    let description: String
    let providers: [PluginProvider]
    var id: String { url }
}

/// A plugin problem. [message] is a short code the Settings page turns into a text ("address", "format", "empty",
/// "profile", "missing") or the cause as the script or the web gave it.
struct PluginError: Error, LocalizedError {
    let message: String
    init(_ message: String) { self.message = message }
    var errorDescription: String? { message }
}

/// The format name a repository's manifest must state, and the largest manifest and script fetched.
private let pluginFormat = "morivia-plugins"
private let pluginManifestLimit = 256 * 1024
private let pluginScriptLimit = 1024 * 1024

/// The profile's plugin repositories and which of their providers are on. The port of `PluginStore`, with the same
/// settings set ("morivia_plugins_<profileId>") and keys ("enabled", "off", "repositories").
@MainActor @Observable
final class PluginStore {
    private(set) var repositories: [PluginRepository] = []
    private(set) var enabled = true
    private var off: Set<String> = []

    @ObservationIgnored private var profileId: String?
    /// Profiles whose repositories were brought up to date since the app started.
    @ObservationIgnored private var refreshed: Set<String> = []
    /// The manifests fetched since the app started, by repository address.
    @ObservationIgnored private var manifests: [String: JSONObject] = [:]

    init() {}

    private func prefs(_ id: String) -> Prefs { Prefs.named("morivia_plugins_\(id)") }

    /// Where the profile's scripts are kept. tvOS keeps app files only in the caches folder; a script the system
    /// cleared away is fetched again by the next refresh.
    private func folder(_ id: String) -> URL {
        let base: URL = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0]
        return base.appendingPathComponent("plugins", isDirectory: true).appendingPathComponent(id, isDirectory: true)
    }

    func loadFor(_ id: String) {
        profileId = id
        let p: Prefs = prefs(id)
        enabled = p.bool("enabled", true)
        off = p.stringSet("off")
        repositories = Self.storedRepositories(p)
    }

    func deleteFor(_ id: String) {
        prefs(id).clear()
        try? FileManager.default.removeItem(at: folder(id))
        if id == profileId {
            repositories = []
            off = []
        }
    }

    /// The repositories saved in a set; none when any of them cannot be read.
    private static func storedRepositories(_ p: Prefs) -> [PluginRepository] {
        let text: String = p.string("repositories") ?? "[]"
        guard let array = parseJSON(text) as? [Any] else { return [] }
        var out: [PluginRepository] = []
        for item in array {
            guard let o = item as? JSONObject, let url = o["url"] as? String, let manifest = o.obj("manifest") else { return [] }
            guard let repository = try? parse(url, manifest) else { return [] }
            out.append(repository)
        }
        return out
    }

    private func key(_ repository: PluginRepository, _ provider: PluginProvider) -> String { "\(repository.url)|\(provider.id)" }

    func isOn(_ repository: PluginRepository, _ provider: PluginProvider) -> Bool { !off.contains(key(repository, provider)) }

    func setOn(_ repository: PluginRepository, _ provider: PluginProvider, _ value: Bool) {
        let k: String = key(repository, provider)
        if value { off.remove(k) } else { off.insert(k) }
        if let id = profileId { prefs(id).put("off", off) }
    }

    func changeEnabled(_ value: Bool) {
        enabled = value
        if let id = profileId { prefs(id).put("enabled", value) }
    }

    /// The providers to ask for a title of this type.
    func sources(_ type: String) -> [(repository: PluginRepository, provider: PluginProvider)] {
        guard enabled else { return [] }
        var out: [(repository: PluginRepository, provider: PluginProvider)] = []
        for r in repositories {
            for p in r.providers where isOn(r, p) && (p.types.isEmpty || p.types.contains(type)) {
                out.append((repository: r, provider: p))
            }
        }
        return out
    }

    /// An address as typed: a full web address of a repository's folder or manifest.json, or the short form
    /// "owner/repository" for a GitHub repository.
    func address(_ typed: String) throws -> String {
        var text: String = typed.trimmed
        if text.range(of: "^[A-Za-z0-9-]+/[A-Za-z0-9_.-]+$", options: .regularExpression) != nil {
            text = "https://raw.githubusercontent.com/\(text)/HEAD/manifest.json"
        }
        if !text.hasPrefix("http://") && !text.hasPrefix("https://") { text = "https://" + text }
        guard var parts = URLComponents(string: text) else { throw PluginError("address") }
        let scheme: String = (parts.scheme ?? "").lowercased()
        let host: String = (parts.host ?? "").lowercased()
        guard scheme == "http" || scheme == "https", !host.isEmpty else { throw PluginError("address") }
        parts.scheme = scheme
        parts.host = host
        if parts.percentEncodedPath.isEmpty { parts.percentEncodedPath = "/" }
        guard let full = parts.string else { throw PluginError("address") }
        if parts.percentEncodedPath.hasSuffix(".json") { return full }
        var folderAddress: String = full
        while folderAddress.hasSuffix("/") { folderAddress.removeLast() }
        return folderAddress + "/manifest.json"
    }

    /// Fetches [url] as text, refusing an answer larger than [limit] bytes.
    nonisolated private static func download(_ url: String, limit: Int) async throws -> String {
        guard let address = URL(string: url) else { throw PluginError("address") }
        let request = URLRequest(url: address, timeoutInterval: 20)
        let (bytes, response) = try await MoriviaHttp.session.bytes(for: request)
        let code: Int = (response as? HTTPURLResponse)?.statusCode ?? 0
        guard (200..<300).contains(code) else { throw PluginError("HTTP \(code)") }
        var data = Data()
        for try await byte in bytes {
            data.append(byte)
            if data.count > limit { throw PluginError("too large") }
        }
        return String(decoding: data, as: UTF8.self)
    }

    nonisolated private static func parse(_ url: String, _ o: JSONObject) throws -> PluginRepository {
        guard o.str("format") == pluginFormat else { throw PluginError("format") }
        guard let base = URL(string: url) else { throw PluginError("address") }
        var providers: [PluginProvider] = []
        for p in o.objects("providers") {
            let id: String = p.str("id")
            let scriptText: String = p.str("script")
            if id.trimmed.isEmpty || scriptText.trimmed.isEmpty { continue }
            guard let resolved = URL(string: scriptText, relativeTo: base)?.absoluteURL else { continue }
            let scheme: String = (resolved.scheme ?? "").lowercased()
            guard scheme == "http" || scheme == "https" else { continue }
            let typeList: [Any] = (p["types"] as? [Any]) ?? []
            let types: [String] = typeList.map { value -> String in
                if let s = value as? String { return s }
                if let n = value as? NSNumber { return n.stringValue }
                return ""
            }
            let nameText: String = p.str("name")
            providers.append(PluginProvider(
                id: id,
                name: nameText.trimmed.isEmpty ? id : nameText,
                version: versionOf(p),
                description: p.str("description"),
                types: types,
                script: resolved.absoluteString))
        }
        let repositoryName: String = o.str("name")
        return PluginRepository(
            url: url,
            name: repositoryName.trimmed.isEmpty ? (base.host ?? "") : repositoryName,
            version: versionOf(o),
            description: o.str("description"),
            providers: providers.distinct { $0.id })
    }

    /// The "version" value, or "1" when it is missing.
    nonisolated private static func versionOf(_ o: JSONObject) -> String {
        if o.isNull("version") { return "1" }
        return o.str("version")
    }

    private func fileFor(_ id: String, _ url: String) -> URL {
        let digest = Insecure.SHA1.hash(data: Data(url.utf8))
        let hex: String = digest.map { String(format: "%02x", $0) }.joined()
        return folder(id).appendingPathComponent(hex + ".js")
    }

    /// Brings the repositories up to date, once per app start for each profile. One that can't be reached keeps its copy.
    func refresh() async {
        guard let id = profileId else { return }
        if refreshed.contains(id) { return }
        refreshed.insert(id)
        let urls: [String] = repositories.map { $0.url }
        for url in urls {
            if profileId != id || Task.isCancelled { return }
            // The copy already here stays in use when this fails.
            _ = try? await add(url, onlyKnown: true)
        }
    }

    /// Fetches the scripts of repositories that came from the account and are not on this TV yet.
    func fetchMissing() async {
        guard let id = profileId else { return }
        let list: [PluginRepository] = repositories
        for repository in list {
            if profileId != id || Task.isCancelled { return }
            let present: Bool = repository.providers.allSatisfy { FileManager.default.fileExists(atPath: fileFor(id, $0.script).path) }
            if present { continue }
            // Tried again at the next fetch when this fails.
            _ = try? await add(repository.url, onlyKnown: true)
        }
    }

    /// Fetches a repository and its scripts, then adds it or replaces the copy already here.
    @discardableResult
    func add(_ typed: String, onlyKnown: Bool = false) async throws -> PluginRepository {
        guard let id = profileId else { throw PluginError("profile") }
        let url: String = try address(typed)
        let text: String = try await Self.download(url, limit: pluginManifestLimit)
        guard let manifest = parseObject(text) else { throw PluginError("format") }
        let repository: PluginRepository = try Self.parse(url, manifest)
        if repository.providers.isEmpty { throw PluginError("empty") }
        var scripts: [(PluginProvider, String)] = []
        for provider in repository.providers {
            let script: String = try await Self.download(provider.script, limit: pluginScriptLimit)
            scripts.append((provider, script))
        }
        try FileManager.default.createDirectory(at: folder(id), withIntermediateDirectories: true)
        for (provider, script) in scripts {
            try Data(script.utf8).write(to: fileFor(id, provider.script), options: .atomic)
        }
        if profileId != id { throw PluginError("profile") }
        // Removed while it was being fetched: it stays removed.
        if onlyKnown && !repositories.contains(where: { $0.url == url }) { return repository }
        if let at = repositories.firstIndex(where: { $0.url == url }) {
            repositories[at] = repository
        } else {
            repositories.append(repository)
        }
        manifests[url] = manifest
        save()
        return repository
    }

    private func save() {
        guard let id = profileId else { return }
        let p: Prefs = prefs(id)
        var known: [String: JSONObject] = [:]
        let stored: [Any] = (parseJSON(p.string("repositories") ?? "[]") as? [Any]) ?? []
        for item in stored {
            if let o = item as? JSONObject, let url = o["url"] as? String, let manifest = o.obj("manifest") { known[url] = manifest }
        }
        var array: [Any] = []
        for r in repositories {
            guard let manifest = manifests[r.url] ?? known[r.url] else { continue }
            let entry: JSONObject = ["url": r.url, "manifest": manifest]
            array.append(entry)
        }
        p.put("repositories", jsonString(array))
    }

    /// Puts the repositories named in [urls] in that order; others keep their place at the end.
    func arrange(_ urls: [String]) {
        let indexed: [(Int, PluginRepository)] = Array(repositories.enumerated())
        let sorted = indexed.sorted { a, b in
            let pa: Int = urls.firstIndex(of: a.1.url) ?? Int.max
            let pb: Int = urls.firstIndex(of: b.1.url) ?? Int.max
            return pa != pb ? pa < pb : a.0 < b.0
        }
        repositories = sorted.map { $0.1 }
        save()
    }

    func remove(_ repository: PluginRepository) {
        guard let id = profileId else { return }
        for provider in repository.providers { try? FileManager.default.removeItem(at: fileFor(id, provider.script)) }
        repositories.removeAll { $0.url == repository.url }
        manifests.removeValue(forKey: repository.url)
        let prefix: String = repository.url + "|"
        off = off.filter { !$0.hasPrefix(prefix) }
        prefs(id).put("off", off)
        save()
    }

    /// Asks one provider for the streams of a title or episode.
    func streams(_ repository: PluginRepository, _ provider: PluginProvider, _ meta: MetaDetail, _ video: Video?) async throws -> [Stream] {
        guard let id = profileId else { return [] }
        guard let script = try? String(contentsOf: fileFor(id, provider.script), encoding: .utf8) else { throw PluginError("missing") }
        var request: JSONObject = [:]
        request["type"] = meta.type
        request["imdbId"] = meta.id.hasPrefix("tt") ? meta.id : NSNull()
        request["id"] = video?.id ?? meta.id
        request["title"] = meta.name
        let yearText: String = String((meta.releaseInfo ?? "").prefix(4))
        if let year = Int(yearText) { request["year"] = year } else { request["year"] = NSNull() }
        if let season = video?.season { request["season"] = season } else { request["season"] = NSNull() }
        if let episode = video?.episode { request["episode"] = episode } else { request["episode"] = NSNull() }
        let host: String = URL(string: repository.url)?.host ?? ""
        let answer: [Any]
        do {
            answer = try await PluginRunner.streams(script: script, request: jsonString(request), repositoryHost: host)
        } catch let e as PluginError {
            throw e
        } catch is CancellationError {
            throw CancellationError()
        } catch {
            throw PluginError(error.localizedDescription)
        }
        return answer.compactMap { item in Self.stream(item, provider) }
    }

    /// One stream as a provider script gives it, or nil when it has neither a web address nor a torrent hash.
    private static func stream(_ item: Any, _ provider: PluginProvider) -> Stream? {
        guard let s = item as? JSONObject else { return nil }
        let urlText: String = s.str("url")
        let link: String? = urlText.hasPrefix("http://") || urlText.hasPrefix("https://") ? urlText : nil
        let hashText: String = s.str("infoHash")
        let hash: String? = hashText.trimmed.isEmpty ? nil : hashText
        if link == nil && hash == nil { return nil }
        var headers: [String: String] = [:]
        if let h = s.obj("headers") { for key in h.keys { headers[key] = h.str(key) } }
        let nameText: String = s.str("name")
        let nameParts: [String] = [nameText.trimmed.isEmpty ? provider.name : nameText, s.str("quality")]
        let descriptionParts: [String] = [s.str("description"), s.str("size")]
        let group: String = s.str("group")
        let fileIdx: Int? = s["fileIdx"] == nil ? nil : (s.int("fileIdx") ?? 0)
        return Stream(
            addon: provider.name,
            name: nameParts.filter { !$0.trimmed.isEmpty }.joined(separator: "\n"),
            description: descriptionParts.filter { !$0.trimmed.isEmpty }.joined(separator: "\n"),
            url: link,
            externalUrl: nil,
            ytId: nil,
            infoHash: link == nil ? hash : nil,
            headers: headers,
            bingeGroup: group.trimmed.isEmpty ? nil : group,
            fileIdx: fileIdx,
            plugin: true)
    }
}
