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
 * Looks for new versions in Morivia's GitHub releases, as the Android app does. Only the Apple TV builds count:
 * their tags are "appletv-v<version>.<build>" and they are marked as pre-releases so the Android app passes them by.
 * tvOS cannot install an app by itself, so a newer build is only told about.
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

    /// The newest Apple TV build above this one, or nil. Drafts, Android releases and tags that are not a version are skipped.
    private static func newest() async throws -> AppRelease? {
        let releases: [Any] = try await MoriviaHttp.getArray(releasesUrl)
        let current: [Int] = parts(currentVersion() + "." + currentBuild())
        var best: AppRelease?
        var bestParts: [Int] = []
        for case let release as JSONObject in releases {
            if release.bool("draft") { continue }
            guard let tagged = appleVersion(release.str("tag_name")) else { continue }
            let these: [Int] = parts(tagged.0 + "." + tagged.1)
            if !isNewer(these, current) { continue }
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

    /// "appletv-v0.1.123" gives ("0.1", "123"); tags of the Android app give nil.
    static func appleVersion(_ tag: String) -> (String, String)? {
        let t: String = tag.trimmingCharacters(in: .whitespaces).lowercased()
        guard t.hasPrefix(tagPrefix) else { return nil }
        let bare: String = String(t.dropFirst(tagPrefix.count))
        guard let first = bare.first, first.isNumber else { return nil }
        guard let dot = bare.lastIndex(of: ".") else { return (bare, "0") }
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
