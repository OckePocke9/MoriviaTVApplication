import Foundation
import Observation

/**
 * The account server said "too many requests" (385). After a 429, or a 503 that says when to come back
 * (Retry-After), every later request to the account server first waits until that time has passed. A safe read
 * (GET or HEAD, or one of the fetch functions: sync_pull_*, sync_get_* and get_sync_overview) that got 429 or 503 is
 * asked once more after that time, plus a random part of a second; a write is never sent twice.
 *
 * The sign-in calls (/auth/ and the TV code functions tv_*) wait like every other request since 386, and a 429 or 503
 * they get makes the others wait too; they are never asked again here, also when they only read.
 *
 * What a viewer stands waiting for does not wait long (395): with more than a few seconds left it is told "too many
 * requests" at once, without asking the server, so the page can say so instead of standing still.
 */
@MainActor
enum AccountCooldown {
    /// The uptime clock in milliseconds; replaced in tests.
    static var clock: () -> Int64 = { Uptime.ms }
    /// Waits; replaced in tests.
    static var sleep: (Int64) async throws -> Void = { try await Task.sleep(for: .milliseconds($0)) }
    /// The random part of the wait before a read is asked again, 0 to 1 s; replaced in tests.
    static var jitter: () -> Int64 = { Int64.random(in: 0...jitterMs) }

    /// Until when (uptime clock) requests wait; 0 when they do not.
    static var until: Int64 = 0

    /**
     * Sends one request to the account server with the wait in front: [path] is what follows the server's address and
     * [ask] puts the question itself.
     */
    static func send(_ method: String, _ path: String, _ ask: () async throws -> MoriviaHttp.Answer) async throws -> MoriviaHttp.Answer {
        let left: Int64 = until - clock()
        if left > viewerWaitsMs && viewerWaits(path) {
            // The answer the server gave before, given again here for the time that is left.
            return MoriviaHttp.Answer(code: 429, text: "", retryAfter: String((left + 999) / 1000))
        }
        if left > 0 { try await sleep(left) }
        let answer = try await ask()
        guard let delay = cooldown(of: answer) else { return answer }
        if signInPath(path) || !safeRead(method, path) { return answer }
        try await sleep(delay + jitter())
        let again = try await ask()
        _ = cooldown(of: again)
        return again
    }

    /// Whether a call a viewer waits for would be turned away now.
    static func turnsAway() -> Bool { until - clock() > viewerWaitsMs }

    /// What a viewer stands waiting for: a code and the question about it, email and password, and a PIN.
    static func viewerWaits(_ path: String) -> Bool {
        switch path {
        case "/auth/v1/token?grant_type=password", rpc + "tv_start", rpc + "tv_status", rpc + "profile_pin_check",
             rpc + "profile_pin_change":
            return true
        default: return path.substringBefore("?") == "/auth/v1/signup"
        }
    }

    /// For a 429, or a 503 with Retry-After: how long to wait, which is also kept for every later request.
    private static func cooldown(of answer: MoriviaHttp.Answer) -> Int64? {
        guard limited(answer.code, answer.retryAfter != nil) else { return nil }
        let delay = retryAfterMs(answer.retryAfter, now: nowMs())
        until = max(until, clock() + delay)
        return delay
    }

    /// Whether an answer asks the TV to slow down: 429, or 503 that says when to come back.
    nonisolated static func limited(_ code: Int, _ hasRetryAfter: Bool) -> Bool { code == 429 || (code == 503 && hasRetryAfter) }

    /// The sign-in calls: they wait, but are never asked again here (386).
    nonisolated static func signInPath(_ path: String) -> Bool { path.hasPrefix("/auth/") || path.hasPrefix(rpc + "tv_") }

    /// Reads that may be asked twice: GET, HEAD and the fetch functions.
    nonisolated static func safeRead(_ method: String, _ path: String) -> Bool {
        if method == "GET" || method == "HEAD" { return true }
        guard method == "POST", path.hasPrefix(rpc) else { return false }
        let name = path.removingPrefix(rpc).substringBefore("?")
        return name.hasPrefix("sync_pull_") || name.hasPrefix("sync_get_") || name == "get_sync_overview"
    }

    /**
     * Retry-After in milliseconds: whole seconds, or an HTTP date counted from [now]. One second when it is
     * missing or cannot be read; never below zero.
     */
    nonisolated static func retryAfterMs(_ value: String?, now: Int64) -> Int64 {
        let text = (value ?? "").trimmed
        if text.isEmpty { return defaultMs }
        if let seconds = Int64(text) { return seconds >= 0 ? seconds * 1000 : defaultMs }
        guard let date = webDateMs(text) else { return defaultMs }
        return max(date - now, 0)
    }

    nonisolated private static let rpc = "/rest/v1/rpc/"
    nonisolated static let defaultMs: Int64 = 1_000
    /// The longest a viewer is kept waiting for the time the server named.
    nonisolated static let viewerWaitsMs: Int64 = 5_000
    nonisolated static let jitterMs: Int64 = 1_000
}

/// Counts what happened on the account while the app is open (395): something this TV sent was taken, or the account told
/// of a change. Only that it happened, never what; Settings > Account reads its numbers again on it.
@MainActor @Observable
final class AccountChanges {
    static let shared = AccountChanges()
    private(set) var count = 0
    static func happened() { shared.count += 1 }
    /// Told when a call to the account failed, so what it carried is tried again ([SendAgain]).
    @ObservationIgnored var callFailed: () -> Void = {}
}

/**
 * Whether a profile here follows the account's PIN lock as the profiles are read (381). A PIN chosen or taken away on
 * this TV and not yet answered by the account is left as this TV has it: read before the account took the change,
 * the old lock would come back for a moment and go again.
 */
enum AccountLocks {
    /// The profile's account lock after a read: true or false to change it, nil to leave it as it is.
    static func follow(lockedHere: Bool, lockedOnAccount: Bool, changing: Bool) -> Bool? {
        if changing || lockedHere == lockedOnAccount { return nil }
        return lockedOnAccount
    }

    /// Whether a PIN call that failed may have been carried out all the same: no answer came, or not the server's own (395).
    static func answerLost(_ e: Error) -> Bool {
        if let e = e as? AccountError { return e.code == 408 || e.code >= 500 }
        return (e as? URLError).map { $0.code != .cancelled } ?? false
    }

    /// Whether a first PIN chosen here meets one that was set elsewhere meanwhile: that one is asked for before (395).
    static func lockedMeanwhile(pin: String?, current: String?, lockedOnAccount: Bool) -> Bool {
        pin != nil && current == nil && lockedOnAccount
    }

    /// Whether only the new PIN itself can tell that a change was taken: the profile was locked before and still is to be.
    static func asksNewPin(pin: String?, lockedBefore: Bool) -> Bool { pin != nil && lockedBefore }
}
