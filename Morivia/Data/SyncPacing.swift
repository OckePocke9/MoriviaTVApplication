import Foundation

/**
 * When the account is fetched while no live channel is open: everything when a profile is entered; what is watched and
 * the library when the app comes to the front or the viewer moves to another page (at most every two minutes) and every
 * fifteen minutes while the app stays in front; add-ons, profiles and settings again when the app comes back after
 * fifteen minutes; Sync now at most every half minute. Nothing while the app is in the background, and nothing on its
 * own while something plays. Times are the device's uptime clock, in milliseconds. A yes also counts as done, so a
 * failure waits as long as a success before the next try.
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
    static let activityDelayMs: Int64 = 2_500
    static let panelGapMs: Int64 = 15 * 60_000
    static let periodicMs: Int64 = 15 * 60_000
    static let forcedGapMs: Int64 = 30_000

    /// Another account or profile: its first fetch is not held back by the last one's.
    private func follow(_ profile: String) {
        if key == profile { return }
        key = profile
        allAt = Self.never
        watchAt = Self.never
        forcedAt = Self.never
    }

    /// A profile was entered and everything is fetched; whether it is, is [EntryFetch]'s to say (385).
    func entry(_ profile: String, _ now: Int64) {
        follow(profile)
        allAt = now
        watchAt = now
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

    /// A fetch failed or was left half done: the next press of Sync now is not held back by it.
    func forcedFailed() { forcedAt = Self.never }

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
