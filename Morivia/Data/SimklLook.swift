import Foundation

/// What the look needs from Simkl, for one profile's account; a refusal comes as [ServiceRefused] or [SimklTooMuch].
struct SimklCalls: Sendable {
    let text: @Sendable (String) async throws -> String
    /// An answer with titles, each with the sort it came under.
    let rows: @Sendable (String) async throws -> [(kind: String, row: JSONObject)]
}

/// Simkl will not send so much in one answer ("max_items"): it is asked for in smaller parts.
struct SimklTooMuch: Error {}

/// Simkl is not asked now, or its answer is not what it should be.
struct SimklUnread: Error {
    let why: String
}

/**
 * When Simkl may be asked again by itself (396): [wait] after the look at [at]. By the clock on the wall, so it holds over a
 * restart; a clock that was set back never holds a look up.
 */
struct SimklPace: Equatable, Sendable {
    let at: Int64
    let wait: Int64
    let worked: Bool

    static let betweenMs: Int64 = 15 * 60_000
    static let afterChangeMs: Int64 = 20_000
    static let afterFailureMs: Int64 = 60_000
    private static let mostMs: Int64 = 24 * 3_600_000

    /// Nothing was asked yet.
    static let none = SimklPace(at: 0, wait: 0, worked: true)

    func over(_ now: Int64) -> Bool { now < at || now - at >= wait }

    /// After something was changed at Simkl from here: sooner, but never against a wait Simkl itself asked for.
    func sooner(_ now: Int64) -> SimklPace {
        if !worked || over(now) { return self }
        return SimklPace(at: now, wait: min(Self.afterChangeMs, wait - (now - at)), worked: true)
    }

    static func worked(_ now: Int64) -> SimklPace { SimklPace(at: now, wait: betweenMs, worked: true) }

    static func failed(_ now: Int64, retryAfterMs: Int64?) -> SimklPace {
        SimklPace(at: now, wait: min(max(afterFailureMs, retryAfterMs ?? 0), mostMs), worked: false)
    }

    var text: String { "\(at) \(wait) \(worked ? 1 : 0)" }

    static func of(_ text: String?) -> SimklPace {
        let parts = (text ?? "").split(separator: " ", omittingEmptySubsequences: false).map { Int64($0) }
        guard parts.count == 3, let at = parts[0], let wait = parts[1], let worked = parts[2] else { return none }
        return SimklPace(at: at, wait: wait, worked: worked == 1)
    }
}

/**
 * Keeps one profile's copy of its Simkl library (396), as Simkl asks of apps: its times are read first, the lists whole only
 * once, and after that only what changed. All readers share one look, at most one each [SimklPace.betweenMs] unless the
 * viewer asks for it. A look that fails changes nothing; the copy stands and Simkl is left alone for a while. The copy and
 * the times it belongs to are one file, so neither is ever kept without the other.
 */
actor SimklLook {
    private let calls: SimklCalls
    private let files: SimklFiles
    private let remember: @Sendable (String) -> Void
    private let now: @Sendable () -> Int64

    private var copy: SimklCopy?
    private var fileRead = false
    private var unsaved = false
    private var pace: SimklPace
    private var going: Task<Error?, Never>?
    private var looks = 0
    private var failure: Error?
    private var looking = false
    /// What this TV changed at Simkl while a look was under way: done once more on what that look brings.
    private var during: [@Sendable (SimklCopy) -> SimklCopy] = []
    private var soonAfter = false
    private var reading: Task<String, Error>?

    /// When Simkl last answered a whole look, since the app was started; 0 when it has not.
    private(set) var lookedAt: Int64 = 0
    /// How many calls were made to Simkl from here since the app was started.
    private(set) var asked = 0

    init(calls: SimklCalls, files: SimklFiles, pace: String?, remember: @escaping @Sendable (String) -> Void,
         now: @escaping @Sendable () -> Int64 = { nowMs() }) {
        self.calls = calls
        self.files = files
        self.pace = SimklPace.of(pace)
        self.remember = remember
        self.now = now
    }

    /**
     * The copy, after a look when one is due; with [atOnce] after a look in any case. Asked while a look is under way it
     * waits for that one. Fails when there is no copy and none can be had, and with [atOnce] when the look failed.
     */
    func copy(atOnce: Bool = false) async throws -> SimklCopy {
        let had = kept()
        let time = now()
        if atOnce || had == nil || pace.over(time) {
            // Simkl refused or could not be reached a moment ago: it is left alone, also when the viewer asks.
            let failed = !pace.worked && !pace.over(time) && going == nil ? failure ?? SimklUnread(why: "asked again later") : await look()
            if let failed, atOnce || had == nil { throw failed }
        }
        guard let kept = kept() else { throw SimklUnread(why: "not connected") }
        return kept
    }

    /// One look for everyone who asks. It is a task of its own: a page that closes meanwhile does not break it off, and it is
    /// not begun again.
    private func look() async -> Error? {
        if let going { return await going.value }
        let task = Task { await lookNow() }
        going = task
        return await task.value
    }

    private func lookNow() async -> Error? {
        looking = true
        during = []
        soonAfter = false
        var failed: Error?
        do {
            let had = kept()
            guard let times = SimklTimes(try await text("sync/activities")) else { throw SimklUnread(why: "not understood") }
            let change: (SimklCopy?) throws -> SimklCopy
            if let had, times.all == had.times.all {
                // Nothing at all happened since; also what an account where nothing ever happened answers.
                change = { $0 ?? had }
            } else if let had, !had.times.all.isEmpty {
                do { change = try await changes(had.times, times) } catch is SimklTooMuch { change = try await whole(times) }
            } else {
                change = try await whole(times)
            }
            if files.closed { throw SimklUnread(why: "not connected") }
            let old = copy
            var new = try change(old)
            if new !== old { for step in during { new = step(new) } }
            copy = new
            lookedAt = now()
            if new !== old {
                unsaved = true
                save()
            }
        } catch {
            failed = error
        }
        looking = false
        looks += 1
        failure = failed
        let next = failed.map { SimklPace.failed(now(), retryAfterMs: ImportWait.retryAfterMs($0)) } ?? SimklPace.worked(now())
        setPace(soonAfter ? next.sooner(now()) : next)
        going = nil
        return failed
    }

    /// All lists anew, one sort after another.
    private func whole(_ times: SimklTimes) async throws -> (SimklCopy?) throws -> SimklCopy {
        var rows: [SimklRow] = []
        for kind in [SimklCopy.shows, SimklCopy.movies, SimklCopy.anime] { rows += try await list(kind) }
        let copy = SimklCopy.of(rows, times)
        return { _ in copy }
    }

    /// One sort of title whole; in parts by list when that is too much for one answer.
    private func list(_ kind: String) async throws -> [SimklRow] {
        do { return try await titles("sync/all-items/\(kind)?\(Self.everyEpisode)") } catch is SimklTooMuch {}
        var rows: [SimklRow] = []
        for status in SimklCopy.lists(kind) {
            do {
                rows += try await titles("sync/all-items/\(kind)/\(status)?\(Self.everyEpisode)")
            } catch is SimklTooMuch {
                // Only the episodes really marked, not a row made up for every one of a series marked as a whole.
                rows += try await titles("sync/all-items/\(kind)/\(status)?\(Self.markedEpisodes)")
            }
        }
        return rows
    }

    /// Only what changed between [before] and [times].
    private func changes(_ before: SimklTimes, _ times: SimklTimes) async throws -> (SimklCopy?) throws -> SimklCopy {
        let moved = times.listsMoved(before)
        let changed = moved ? try await titles("sync/all-items?date_from=\(urlEncode(before.all))&\(Self.everyEpisode)") : []
        var left: Set<Int64>?
        if times.removedMoved(before) {
            let ids = Set(try await rows("sync/all-items?extended=simkl_ids_only")
                .map { SimklRow.idOf(($0.row.obj("movie") ?? $0.row.obj("show"))?.obj("ids")) }.filter { $0 > 0 })
            // Nothing left at all: seldom so, and then the lists themselves say it.
            if ids.isEmpty { return try await whole(times) }
            left = ids
        }
        let still = left
        return { copy in
            guard var new = copy else { throw SimklUnread(why: "not connected") }
            if moved { new = new.with(changed) }
            if let still { new = new.only(still) }
            return new.asOf(times)
        }
    }

    private func titles(_ path: String) async throws -> [SimklRow] { try await rows(path).compactMap { SimklRow.of($0.kind, $0.row) } }

    private func rows(_ path: String) async throws -> [(kind: String, row: JSONObject)] {
        try mayAsk()
        return try await calls.rows(path)
    }

    private func text(_ path: String) async throws -> String {
        try mayAsk()
        return try await calls.text(path)
    }

    private func mayAsk() throws {
        if files.closed { throw SimklUnread(why: "not connected") }
        asked += 1
    }

    /// Simkl has said yes to a change made here: the copy follows at once, and the next look may come soon.
    func changed(_ change: @escaping @Sendable (SimklCopy) -> SimklCopy) {
        _ = kept()
        if looking { during.append(change) }
        if let old = copy {
            let new = change(old)
            if new !== old {
                copy = new
                unsaved = true
                save()
            }
        }
        soon()
    }

    /// Something was changed at Simkl from here: the next one who asks may have a look after a moment.
    func soon() {
        if looking { soonAfter = true }
        setPace(pace.sooner(now()))
    }

    /// The paused plays as Simkl last gave them; asked for again only when Simkl says that they have changed.
    func playback() async throws -> String {
        if let reading { return try await reading.value }
        let key = kept()?.times.playback
        if let key, let saved = files.plays() {
            let start = "\(Self.playsForm)\(key)\n"
            if saved.hasPrefix(start) { return String(saved.dropFirst(start.count)) }
        }
        if !pace.worked && !pace.over(now()) { throw SimklUnread(why: "asked again later") }
        let task = Task { try await text("sync/playback") }
        reading = task
        defer { reading = nil }
        do {
            let text = try await task.value
            // Only an answer that is what it should be is kept; anything else is asked for again next time.
            if let key, parseJSON(text) is [Any] { files.keepPlays("\(Self.playsForm)\(key)\n\(text)") }
            return text
        } catch {
            if error is ServiceRefused {
                failure = error
                setPace(SimklPace.failed(now(), retryAfterMs: ImportWait.retryAfterMs(error)))
            }
            throw error
        }
    }

    /// Another profile is open: the copy stays in its file only.
    func rest() {
        if looking || unsaved { return }
        copy = nil
        fileRead = false
    }

    private func setPace(_ next: SimklPace) {
        if next != pace && !files.closed { remember(next.text) }
        pace = next
    }

    /// The copy in memory, else from its file; nil when there is none that can be read whole, or the account is gone.
    private func kept() -> SimklCopy? {
        if files.closed { return nil }
        if !fileRead {
            fileRead = true
            copy = files.library().flatMap(SimklCopy.read)
        }
        return copy
    }

    /// The newest copy into its file. One that cannot be written stays in memory and is tried again at the next change.
    private func save() {
        if let copy, files.keepLibrary(copy.text) { unsaved = false }
    }

    private static let everyEpisode = "extended=full&include_all_episodes=yes"
    private static let markedEpisodes = "extended=full&include_all_episodes=original"
    private static let playsForm = "morivia-simkl-plays 1 "
}

/**
 * The files of one profile's copy. Once [close]d (the account was disconnected or the profile deleted) nothing of it stays,
 * and a look still under way leaves nothing.
 */
final class SimklFiles: @unchecked Sendable {
    private let libraryFile: URL
    private let playsFile: URL
    private let lock = NSLock()
    private var gone = false

    init(folder: URL, id: String) {
        libraryFile = folder.appendingPathComponent("simkl_library_\(id).txt")
        playsFile = folder.appendingPathComponent("simkl_plays_\(id).txt")
    }

    var closed: Bool { lock.withLock { gone } }

    func close() {
        lock.withLock {
            gone = true
            for file in [libraryFile, playsFile] { try? FileManager.default.removeItem(at: file) }
        }
    }

    func library() -> String? { try? String(contentsOf: libraryFile, encoding: .utf8) }
    func plays() -> String? { try? String(contentsOf: playsFile, encoding: .utf8) }

    func keepLibrary(_ text: String) -> Bool { put(text, libraryFile) }
    func keepPlays(_ text: String) { _ = put(text, playsFile) }

    /// Written beside and then put in place, so a cut-off write never harms what is there; not at all once closed.
    private func put(_ text: String, _ file: URL) -> Bool {
        lock.withLock {
            if gone { return false }
            do { try Data(text.utf8).write(to: file, options: .atomic) } catch { return false }
            return true
        }
    }
}

/**
 * Reads Simkl's lists, {"movies": […], "shows": […], "anime": […]}. An answer that breaks off or is something else (a web
 * page) fails; no text at all, "null", "[]" and "{}" are Simkl's ways to say that there is nothing.
 */
enum SimklAnswer {
    static func rows(_ data: Data) throws -> [(kind: String, row: JSONObject)] {
        if data.allSatisfy({ $0 <= 32 }) { return [] }
        let answer = try? JSONSerialization.jsonObject(with: data, options: [.fragmentsAllowed])
        if answer is NSNull || (answer as? [Any])?.isEmpty == true { return [] }
        guard let answer = answer as? JSONObject, answer["error"] == nil else { throw SimklUnread(why: "not understood") }
        return SimklCopy.kinds.flatMap { kind in answer.objects(kind).map { (kind, $0) } }
    }
}
