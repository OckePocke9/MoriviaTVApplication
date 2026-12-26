import Foundation
import Observation

/// A newer Morivia for Apple TV published on GitHub.
struct AppRelease: Equatable {
    /// The version and build, such as "0.1" and "123".
    let version: String
    let build: String
    let notes: String
    /// The release's page, for reading about it on another device.
    let page: String
}

enum UpdateState: Equatable {
    case idle
    case checking
    case current
    case failed
    /// A newer build is out. tvOS cannot install it from here: the viewer sideloads it as before.
    case available(AppRelease)
}

/**
 * Looks for new versions in Morivia's GitHub releases: those that carry an Apple TV app (an .ipa), test versions only when
 * asked for. tvOS cannot install an app by itself, so a newer one is only told about.
 */
@MainActor @Observable final class UpdateStore {
    static let releasesUrl = "https://api.github.com/repos/OckePocke9/MoriviaTVApplication/releases"
    static let tagPrefix = "appletv-v"
    private static let dayMs: Int64 = 24 * 60 * 60 * 1000

    private(set) var state: UpdateState = .idle
    /// Called when the daily look finds a newer build.
    @ObservationIgnored var onFound: (() -> Void)?
    @ObservationIgnored private let prefs = Prefs.named("morivia_updates")

    /// A quiet look once a day.
    func checkDaily() {
        let last: Int64 = prefs.long("checked", 0)
        if nowMs() - last > Self.dayMs { check(quiet: true) }
    }

    func check(quiet: Bool = false) {
        if state == .checking { return }
        state = .checking
        Task {
            var found: AppRelease?
            var failed = false
            do {
                found = try await Self.newest()
            } catch {
                failed = true
            }
            prefs.put("checked", nowMs())
            if let found {
                state = .available(found)
                if quiet { onFound?() }
            } else if failed {
                state = quiet ? .idle : .failed
            } else {
                state = .current
            }
        }
    }

    /// The newest release above this one with an Apple TV app in it, or nil. Drafts and tags that are not a version are skipped.
    private static func newest() async throws -> AppRelease? {
        let releases: [Any] = try await MoriviaHttp.getArray(releasesUrl)
        var best: AppRelease?
        var bestParts: [Int] = []
        for case let release as JSONObject in releases {
            if release.bool("draft") || (release.bool("prerelease") && !AppPrefs.betaUpdates) { continue }
            guard let tagged = appleVersion(release.str("tag_name")) else { continue }
            // A tag without a build number is newer only when its version is.
            let these: [Int] = parts(tagged.0 + "." + tagged.1)
            if !isNewer(these, parts(currentVersion() + "." + (tagged.1.isEmpty ? "" : currentBuild()))) { continue }
            if best != nil && !isNewer(these, bestParts) { continue }
            // Only a release that carries the app itself.
            let files: [JSONObject] = release.objects("assets")
            let hasApp: Bool = files.contains { $0.str("name").lowercased().hasSuffix(".ipa") }
            if !hasApp { continue }
            let notes: String = release.str("body").trimmingCharacters(in: .whitespacesAndNewlines)
            best = AppRelease(version: tagged.0, build: tagged.1, notes: notes, page: release.str("html_url"))
            bestParts = these
        }
        return best
    }

    /// "v0.2" and "0.2-beta" give ("0.2", ""), "appletv-v0.1.123" gives ("0.1", "123"); tags of other apps give nil.
    static func appleVersion(_ tag: String) -> (String, String)? {
        let t: String = tag.trimmingCharacters(in: .whitespaces).lowercased()
        let own: Bool = t.hasPrefix(tagPrefix)
        let named: String = own ? String(t.dropFirst(tagPrefix.count)) : t.hasPrefix("v") ? String(t.dropFirst()) : t
        let bare: String = named.components(separatedBy: "-").first ?? named
        guard let first = bare.first, first.isNumber else { return nil }
        guard own, bare.filter({ $0 == "." }).count > 1, let dot = bare.lastIndex(of: ".") else { return (bare, "") }
        let version: String = String(bare[..<dot])
        let build: String = String(bare[bare.index(after: dot)...])
        return (version, build)
    }

    private static func parts(_ v: String) -> [Int] {
        let plain: String = v.components(separatedBy: "-").first ?? v
        return plain.split(separator: ".").map { Int($0) ?? 0 }
    }

    private static func isNewer(_ a: [Int], _ b: [Int]) -> Bool {
        let count: Int = max(a.count, b.count)
        for i in 0..<count {
            let x: Int = i < a.count ? a[i] : 0
            let y: Int = i < b.count ? b[i] : 0
            if x != y { return x > y }
        }
        return false
    }

    static func currentVersion() -> String {
        Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "0"
    }

    static func currentBuild() -> String {
        Bundle.main.infoDictionary?["CFBundleVersion"] as? String ?? "0"
    }
}
