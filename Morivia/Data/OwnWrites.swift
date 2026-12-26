import Foundation

/**
 * This TV's own writes to the account, so the live channel does not fetch back what it just sent (379). Most of the
 * account's tables carry no writer's id, so what is heard while a write runs, or within [windowMs] after it, may be
 * this TV's own. A row with a time this TV gave it is known again by that ([sends]); for any other the account is
 * fetched once when the window has passed (395), so what another device changed in that moment is never left lying.
 */
@MainActor
enum OwnWrites {
    private static var running = 0
    private static var lastAt: Int64 = 0
    private static var rows: [String] = []

    @discardableResult
    static func around<T>(_ work: () async throws -> T) async rethrows -> T {
        running += 1
        defer {
            lastAt = Uptime.ms
            running -= 1
        }
        let answer = try await work()
        AccountChanges.happened()
        return answer
    }

    /// What to do about a change that was heard.
    enum Hear {
        /// Fetched now.
        case now
        /// Perhaps this TV's own: fetched once, when the window has passed.
        case after
        /// This TV's own: nothing to fetch.
        case own
    }

    /// [elsewhere]: the row names another device; [row]: what is known of it ([rowOf]).
    static func hear(elsewhere: Bool, row: String?) -> Hear {
        hearing(elsewhere: elsewhere, own: row.map(rows.contains) ?? false, inWindow: ownAt(running, lastAt, Uptime.ms))
    }

    nonisolated static func hearing(elsewhere: Bool, own: Bool, inWindow: Bool) -> Hear {
        if elsewhere { return .now }
        if own { return .own }
        return inWindow ? .after : .now
    }

    /// A row about to go up with a time of this TV's own, as [rowOf] will read it when it comes back.
    static func sends(_ row: String?) {
        guard let row else { return }
        rows.append(row)
        if rows.count > rowsKept { rows.removeFirst(rows.count - rowsKept) }
    }

    /// What makes a row of [table] this one and no other: only those with a time the writer gives; nil for any other.
    nonisolated static func rowOf(_ table: String, _ record: JSONObject?) -> String? {
        guard let record, let at = record.long("updated_at"), at > 0, !(record["updated_at"] is String) else { return nil }
        switch table {
        case "account_data": return "\(table)/\(record.str("kind"))/\(at)"
        case "account_keys": return "\(table)/\(record.int("profile_index") ?? 0)/\(record.str("service"))/\(at)"
        default: return nil
        }
    }

    /// How long until a change heard now would no longer be taken for this TV's own; a write under way counts as just ended.
    static var left: Int64 { leftAt(running, lastAt, Uptime.ms) }

    nonisolated static func leftAt(_ runningWrites: Int, _ lastWriteAt: Int64, _ now: Int64) -> Int64 {
        if runningWrites > 0 { return windowMs }
        return lastWriteAt == 0 ? 0 : max(lastWriteAt + windowMs - now, 0)
    }

    /// Whether a change heard at [now] may be this TV's own: a write is running, or one ended within [windowMs].
    nonisolated static func ownAt(_ runningWrites: Int, _ lastWriteAt: Int64, _ now: Int64) -> Bool {
        runningWrites > 0 || (lastWriteAt > 0 && now - lastWriteAt < windowMs)
    }

    nonisolated static let windowMs: Int64 = 4_000
    private static let rowsKept = 60
}
