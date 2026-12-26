import Foundation

/**
 * The sign-in code: the account server makes the code (`tv_start`), says how long it lives and how often it may be asked
 * about, and answers each question with a status (`tv_status`). A code that has run out shows that it has, and the
 * viewer asks for a new one. The port of `TvCode.kt` (396). Times are milliseconds on the clock of [Uptime].
 */
enum TvCode {
    /// Never asked about more often than this, whatever the server says.
    static let pollFloorMs: Int64 = 2_000
    /// The longest a code can live (the server keeps one for ten minutes).
    static let longestMs: Int64 = 10 * 60_000

    /**
     * The clock every code is counted on (395): the time since the TV started, which nobody sets. A TV whose time of day
     * was ahead of the server's took each new code for one that had already run out, and could not sign in with it.
     */
    static func now() -> Int64 { Uptime.ms }

    /// Whether the server answered that the function asked for does not exist in that form (386): 404 with the code
    /// PGRST202. Then the code is asked for in the older form.
    static func noSuchFunction(_ status: Int, _ body: String?) -> Bool {
        guard status == 404 else { return false }
        let code = parseObject(body ?? "")?.str("code") ?? ""
        return code.isEmpty || code == "PGRST202"
    }

    /// What `tv_start` gave: the code, when it runs out (on the clock of [now]) and how often it may be asked about.
    struct Started: Equatable {
        let code: String
        let expiresAtMs: Int64
        let pollMs: Int64
    }

    enum Status: Equatable {
        case pending
        case approved(String)
        /// Run out, or no such code for this TV any more.
        case expired
    }

    /**
     * Reads `tv_start`'s answer (one row, as a list or an object); nil when it holds no code. [now]: when it came, on the
     * clock of [now]; [serverNow]: the server's own time of day in the same answer, when it said one.
     */
    static func parseStart(_ text: String, now: Int64, serverNow: Int64?) -> Started? {
        guard let row = firstRow(text), let code = row.text("code") else { return nil }
        // Both times are the server's, so the TV's own does not count. A code just made has not run out: a time left
        // that says so, or none, is taken as the ten minutes the server gives; it says itself when a code is over.
        var left = longestMs
        if let expires = parseTime(row.str("expires_at")), let serverNow, expires > serverNow { left = min(expires - serverNow, longestMs) }
        let poll = max(row.long("poll_interval_ms") ?? pollFloorMs, pollFloorMs)
        return Started(code: code, expiresAtMs: now + left, pollMs: poll)
    }

    /// Reads `tv_status`'s answer. An approval without its ticket is still pending.
    static func parseStatus(_ text: String) -> Status {
        guard let row = firstRow(text) else { return .pending }
        switch row.str("status") {
        case "approved":
            let ticket = row.str("ticket")
            return (ticket.trimmed.isEmpty || ticket == "null") ? .pending : .approved(ticket)
        case "expired", "unknown": return .expired
        default: return .pending
        }
    }

    private static func firstRow(_ text: String) -> JSONObject? {
        let t = text.trimmed
        if t.hasPrefix("[") { return parseArray(t).first as? JSONObject }
        if t.hasPrefix("{") { return parseObject(t) }
        return nil
    }

    /// A server time such as 2026-12-21T19:10:00.123456+00:00, in milliseconds; nil when it cannot be read.
    static func parseTime(_ text: String) -> Int64? { date(text).map { Int64(($0.timeIntervalSince1970 * 1000).rounded()) } }

    private static func date(_ text: String) -> Date? {
        var t = text.trimmed.replacingOccurrences(of: " ", with: "T")
        if t.isEmpty { return nil }
        // Fractions longer than milliseconds are cut to three digits, which the formatter reads.
        if let dot = t.firstIndex(of: ".") {
            let digits = t[t.index(after: dot)...].prefix { $0.isNumber }
            let rest = t[t.index(after: dot)...].dropFirst(digits.count)
            t = String(t[..<dot]) + "." + String(digits.prefix(3)).padding(toLength: 3, withPad: "0", startingAt: 0) + rest
        }
        let withFraction = ISO8601DateFormatter()
        withFraction.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        if let d = withFraction.date(from: t) { return d }
        return ISO8601DateFormatter().date(from: t)
    }
}

/**
 * The sign-in code on screen and the one made ahead (376, `TvCodeAhead.kt`): every code page counts down from a full five
 * minutes, the code there from the first frame. The account server gives a code ten minutes, so a code may be shown only
 * while the server still gives it five minutes and a margin. While the start menu is up it keeps such a code ready, made
 * anew a little before it gets too old; the one replaced is dropped on the server. A menu nobody touches makes a few
 * codes and then stops, so a TV left there does not make codes for ever; the next press on the menu starts the count
 * again, and a page with no ready code makes its own. A code the TV stops showing is dropped, unless it was just approved.
 */
enum TvCodeAhead {
    /// How long a code page shows a code: always a full five minutes.
    static let shownMs: Int64 = 5 * 60_000
    /// Kept on top of the five minutes for the time a request takes.
    static let marginMs: Int64 = 20_000
    /// The menu makes the next code when the one it holds has less than this left (about 4 min 20 s after it was made).
    static let refreshBelowMs: Int64 = shownMs + marginMs + 20_000
    /// Codes made in a row while nobody presses anything on the menu (the first and six replacements).
    static let idleMakes = 7
    /// How often the menu looks at the code it holds.
    static let checkEvery: Duration = .seconds(15)
    /// How long a page opened before the code made ahead has come waits for it, before it asks for one itself (395).
    static let comingWait: Duration = .seconds(4)

    /// Which of its tries a page's own first request is: the code it [waited] for in vain was the first (395).
    static func firstOwnTry(waited: Bool) -> Int { waited ? 2 : 1 }

    /// Whether a code may be put on screen: the server still gives it five minutes and the margin.
    static func usable(_ expiresAtMs: Int64, now: Int64) -> Bool { expiresAtMs - now >= shownMs + marginMs }

    /// Whether the menu makes a new code now: none held or one getting old, and the idle count not used up.
    static func wantsNew(_ expiresAtMs: Int64?, now: Int64, made: Int) -> Bool {
        let old: Bool = expiresAtMs.map { $0 - now < refreshBelowMs } ?? true
        return old && made < idleMakes
    }

    /// When a code put on screen now stops counting: five minutes from now, never after the server's own end.
    static func shownUntil(_ expiresAtMs: Int64, now: Int64) -> Int64 { min(expiresAtMs, now + shownMs) }

    /// Whether a code the TV stops showing is dropped on the server: always, unless it was just approved.
    static func dropOnLeave(approved: Bool) -> Bool { !approved }
}

/**
 * A sign-in code that runs out is swapped for a new one by itself, while its page is on screen, a few times in a row:
 * about half an hour, so a TV left on the page does not keep asking the server for codes. After that, or when a new code
 * could not be had, the page says so and "New code" is there as before. Pressing it starts the count again.
 */
struct CodeRenewal {
    /// Six codes of five minutes.
    static let max = 6
    private(set) var count = 0
    private var stopped = false

    /// The code has run out: true when a new one is fetched by itself.
    mutating func onExpired(onScreen: Bool) -> Bool {
        if !onScreen || stopped || count >= Self.max { return false }
        count += 1
        return true
    }

    /// No new code came: the page shows that, and waits for "New code".
    mutating func onFetchFailed() { stopped = true }

    /// "New code" pressed: a fresh count.
    mutating func onManual() {
        count = 0
        stopped = false
    }
}

/// Runs [work] up to [attempts] times, [gap] apart, until it succeeds, as the start-up fetch does (three tries,
/// three seconds apart). True when one try succeeded.
@MainActor
func tryTimes(_ attempts: Int, gap: Duration, _ work: () async throws -> Void) async -> Bool {
    await tryAfter(Array(repeating: gap, count: attempts - 1), work)
}

/// The same with a pause of its own before each new try (395): one try more than there are [gaps].
@MainActor
func tryAfter(_ gaps: [Duration], _ work: () async throws -> Void) async -> Bool {
    for attempt in 0...gaps.count {
        do {
            try await work()
            return true
        } catch {
            if Task.isCancelled || error is CancellationError { return false }
            if attempt < gaps.count { try? await Task.sleep(for: gaps[attempt]) }
        }
    }
    return false
}
