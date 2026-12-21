import Foundation

/**
 * The sign-in code as Nuvio TV has it (Android build 375): the account server makes the code (`tv_start`), says how long
 * it lives and how often it may be asked about, and answers each question with a status (`tv_status`). A code that has
 * run out shows that it has, and the viewer asks for a new one. The port of `TvCode.kt`.
 */
enum TvCode {
    /// Never asked about more often than this, whatever the server says.
    static let pollFloor: TimeInterval = 2
    /// The longest a code can live (the server keeps one for ten minutes).
    static let longest: TimeInterval = 10 * 60

    struct Started: Equatable {
        let code: String
        let expiresAt: Date
        let poll: TimeInterval
    }

    enum Status: Equatable {
        case pending
        case approved(String)
        /// Run out, or no such code for this TV any more.
        case expired
    }

    /// Reads `tv_start`'s answer (one row, as a list or an object); nil when it holds no code.
    static func parseStart(_ text: String, now: Date) -> Started? {
        guard let row = firstRow(text) else { return nil }
        let code = row.str("code").trimmed
        if code.isEmpty || code == "null" { return nil }
        let expires: Date = parseTime(row.str("expires_at")) ?? now.addingTimeInterval(longest)
        // The device clock may differ from the server's: the time left is kept between nothing and ten minutes.
        let left = min(max(expires.timeIntervalSince(now), 0), longest)
        let pollMs = (row["poll_interval_ms"] as? NSNumber)?.doubleValue ?? pollFloor * 1000
        return Started(code: code, expiresAt: now.addingTimeInterval(left), poll: max(pollMs / 1000, pollFloor))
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

    /// A server time such as 2026-12-21T19:10:00.123456+00:00.
    static func parseTime(_ text: String) -> Date? {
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
 * The sign-in code on screen and the one made ahead (Android build 376, `TvCodeAhead.kt`): every code page counts down
 * from a full five minutes, the code there from the first frame. The account server gives a code ten minutes, so a code
 * may be shown only while the server still gives it five minutes and a margin. While the start menu is up it keeps such
 * a code ready, made anew a little before it gets too old; the one replaced is dropped on the server. A menu nobody
 * touches makes a few codes and then stops; the next press on the menu starts the count again, and a page with no ready
 * code makes its own. A code the TV stops showing is dropped, unless it was just approved.
 */
enum TvCodeAhead {
    /// How long a code page shows a code: always a full five minutes.
    static let shown: TimeInterval = 5 * 60
    /// Kept on top of the five minutes for a TV clock a little off the server's and the time a request takes.
    static let margin: TimeInterval = 20
    /// The menu makes the next code when the one it holds has less than this left (5:40).
    static let refreshBelow: TimeInterval = shown + margin + 20
    /// Codes made in a row while nobody presses anything on the menu (the first and six replacements).
    static let idleMakes = 7
    /// How often the menu looks at the code it holds.
    static let checkEvery: Duration = .seconds(15)

    /// Whether a code may be put on screen: the server still gives it five minutes and the margin.
    static func usable(_ expiresAt: Date, now: Date) -> Bool {
        expiresAt.timeIntervalSince(now) >= shown + margin
    }

    /// Whether the menu makes a new code now: none held or one getting old, and the idle count not used up.
    static func wantsNew(_ expiresAt: Date?, now: Date, made: Int) -> Bool {
        let old: Bool = expiresAt.map { $0.timeIntervalSince(now) < refreshBelow } ?? true
        return old && made < idleMakes
    }

    /// When a code put on screen now stops counting: five minutes from now, never after the server's own end.
    static func shownUntil(_ expiresAt: Date, now: Date) -> Date {
        min(expiresAt, now.addingTimeInterval(shown))
    }

    /// Whether a code the TV stops showing is dropped on the server: always, unless it was just approved.
    static func dropOnLeave(approved: Bool) -> Bool { !approved }
}

/// Runs [work] up to [attempts] times, [gap] apart, until it succeeds: as Nuvio TV's start-up fetch (three tries,
/// three seconds apart). True when one try succeeded.
@MainActor
func tryTimes(_ attempts: Int, gap: Duration, _ work: () async throws -> Void) async -> Bool {
    for attempt in 1...attempts {
        do {
            try await work()
            return true
        } catch {
            if Task.isCancelled { return false }
            if attempt < attempts { try? await Task.sleep(for: gap) }
        }
    }
    return false
}
