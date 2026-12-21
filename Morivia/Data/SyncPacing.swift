import Foundation

/**
 * When the account is fetched, the way Nuvio TV paces its sync (no open live channel): everything when a profile is
 * entered; what is watched and the library when the app comes to the front (at most every two minutes) and every
 * fifteen minutes while the app stays in front; everything again when the app comes back after fifteen minutes;
 * Sync now at most every half minute. Nothing while the app is in the background, nothing on its own while something
 * plays. Times are the device's uptime clock, in milliseconds. A yes also counts as done, so a failure waits as long
 * as a success before the next try. The port of `SyncPacing.kt` (build 374).
 */
final class SyncPacing {
    /// Whether the app is in front.
    var inFront = false
    /// Whether a film or episode is playing.
    var playing = false

    private var key: String?
    private var allAt: Int64 = SyncPacing.never
    private var watchAt: Int64 = SyncPacing.never
    private var forcedAt: Int64 = SyncPacing.never

    static let never: Int64 = -(1 << 40)
    static let activityGapMs: Int64 = 2 * 60_000
    static let activityDelayMs = 2_500
    static let panelGapMs: Int64 = 15 * 60_000
    static let periodicMs = 15 * 60_000
    static let forcedGapMs: Int64 = 30_000
    /// Entering the same profile again within this time fetches nothing new.
    static let entryGapMs: Int64 = 5 * 60_000

    /// The uptime clock in milliseconds.
    static func upNow() -> Int64 { Int64(ProcessInfo.processInfo.systemUptime * 1000) }

    /// Another account or profile: its first fetch is not held back by the last one's.
    private func follow(_ profile: String) {
        if key == profile { return }
        key = profile
        allAt = Self.never
        watchAt = Self.never
        forcedAt = Self.never
    }

    /// A profile was entered: everything is fetched, unless it was a moment ago.
    func entry(_ profile: String, _ now: Int64) -> Bool {
        follow(profile)
        if now - allAt < Self.entryGapMs { return false }
        allAt = now
        watchAt = now
        return true
    }

    /// Sync now, or a sign-in: everything, at most every half minute.
    func forced(_ profile: String, _ now: Int64) -> Bool {
        follow(profile)
        if now - forcedAt < Self.forcedGapMs { return false }
        forcedAt = now
        allAt = now
        watchAt = now
        return true
    }

    /// Back in front: everything when the last full fetch is fifteen minutes old.
    func panel(_ profile: String, _ now: Int64) -> Bool {
        follow(profile)
        if allAt == Self.never || !inFront || playing || now - allAt < Self.panelGapMs { return false }
        allAt = now
        watchAt = now
        return true
    }

    /// Back in front or another page: what is watched and the library, at most every two minutes.
    func activity(_ profile: String, _ now: Int64) -> Bool { watch(profile, now, Self.activityGapMs) }

    /// The fifteen-minute look while the app stays in front.
    func periodic(_ profile: String, _ now: Int64) -> Bool { watch(profile, now, 0) }

    private func watch(_ profile: String, _ now: Int64, _ gap: Int64) -> Bool {
        follow(profile)
        // Nothing before the profile's first fetch, which brings all of it.
        if allAt == Self.never || !inFront || playing || now - watchAt < gap { return false }
        watchAt = now
        return true
    }
}
