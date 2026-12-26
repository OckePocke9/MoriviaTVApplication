import Foundation

// What the connected services bring into a profile (389), read only from them and never sent back to any of them. The
// pure rules come first, the work after them ([ImportRunner]).

/// One title on a connected service's lists, with when it was put there, if the service tells.
struct ServiceTitle {
    let title: MetaPreview
    var listedAt: Int64?
}

/// A service's whole library: its titles once each, how many had no id to go by, and how many calls it took.
struct ServiceLibrary {
    var titles: [ServiceTitle]
    var skipped = 0
    var requests = 0
}

/// A service answered with something else than what was asked for.
struct ServiceRefused: Error {
    let status: Int
    let retryAfterSeconds: Int64?
}

/**
 * Bringing the titles on the connected services' lists into the profile's own Library (389). Only adds, never removes. A
 * title is brought in once: when the viewer takes it out of the Library later it stays out, as it is kept in the profile's
 * brought-in keys.
 */
enum LibraryImport {
    /// The most titles the account keeps in one profile's Library.
    static let limit = 5_000

    /// A Library title's key, as the account knows it: "type:id".
    static func key(_ title: MetaPreview) -> String { "\(title.type):\(title.id)" }

    /// What comes in, how many by service, and what was left out for want of room (key and the service it came from).
    struct Fit {
        var added: [SavedTitle] = []
        var addedBy: [String: Int] = [:]
        var leftOut: [String: String] = [:]
    }

    /**
     * Services in the order given, each whole: only what the Library never had, at most [room] titles. Within each service
     * its newest first; what does not fit is left out. A title on two services counts for the first.
     */
    static func fit(_ reads: [(String, ServiceLibrary)], inLibrary: Set<String>, broughtIn: Set<String>, libraryTimes: [Int64], room: Int) -> Fit {
        var out = Fit()
        var seen = inLibrary
        var times = libraryTimes
        for (service, read) in reads {
            let titles = plan([read], inLibrary: seen, broughtIn: broughtIn, libraryTimes: times)
            for title in titles.enumerated().sorted(by: { ($1.element.addedAt, $0.offset) < ($0.element.addedAt, $1.offset) }).map(\.element) {
                let key = key(title.title)
                seen.insert(key)
                if out.added.count < room {
                    out.added.append(title)
                    out.addedBy[service, default: 0] += 1
                    times.append(title.addedAt)
                } else {
                    out.leftOut[key] = service
                }
            }
        }
        return out
    }

    /// Used for undated titles when nothing in the Library has a time: 1 January 2000.
    private static let oldest: Int64 = 946_684_800_000

    /**
     * What to add from one or more whole service reads: each title once, nothing the Library has or had brought in before.
     * A title listed on several services takes its earliest time. Titles with no time go after every dated one (in the
     * order they came), so nothing old looks just added.
     */
    static func plan(_ reads: [ServiceLibrary], inLibrary: Set<String>, broughtIn: Set<String>, libraryTimes: [Int64]) -> [SavedTitle] {
        var place: [String: Int] = [:]
        var found: [ServiceTitle] = []
        for title in reads.flatMap(\.titles) {
            let key = key(title.title)
            if inLibrary.contains(key) || broughtIn.contains(key) { continue }
            if let at = place[key] {
                if let listed = title.listedAt { found[at].listedAt = min(found[at].listedAt ?? listed, listed) }
            } else {
                place[key] = found.count
                found.append(title)
            }
        }
        let base: Int64 = (found.compactMap(\.listedAt) + libraryTimes.filter { $0 > 0 }).min() ?? oldest
        var undated: Int64 = 0
        return found.map { one in
            if let at = one.listedAt { return SavedTitle(title: one.title, addedAt: at) }
            undated += 1
            return SavedTitle(title: one.title, addedAt: base - undated)
        }
    }
}

/**
 * When the import may ask a service again (389). A read that fails (any error status, a web page or a cut-off answer
 * instead of the expected data, a timeout) gives nothing from that service this time and waits before the next try: 15
 * minutes, then twice as long after each failure in a row, at most a day, and never less than the service asked for in
 * Retry-After. A read that worked is not made again for a while. So the import never asks at every start and never in a loop.
 */
struct ImportWait: Equatable {
    /// Failures in a row, and the time before which nothing is asked.
    var failures = 0
    var until: Int64 = 0

    static let firstMs: Int64 = 15 * 60_000
    static let mostMs: Int64 = 24 * 3_600_000
    static let againAfterMs: Int64 = 30 * 60_000
    /// MDBList counts every call against a small daily allowance (1,000 on its free tier): its lists every 6 hours.
    static let mdblistAgainAfterMs: Int64 = 6 * 3_600_000

    static func againAfter(_ service: String) -> Int64 { service == HoursTally.mdblist ? mdblistAgainAfterMs : againAfterMs }

    /// The pause after the [failures]-th failure in a row, from 1.
    static func pause(_ failures: Int, retryAfterMs: Int64?) -> Int64 {
        let grown = min(firstMs << Int64(min(max(failures - 1, 0), 7)), mostMs)
        return max(grown, min(max(retryAfterMs ?? 0, 0), mostMs))
    }

    init(failures: Int = 0, until: Int64 = 0) {
        self.failures = failures
        self.until = until
    }

    init(text: String?) {
        let parts = (text ?? "").split(separator: ",", omittingEmptySubsequences: false)
        failures = parts.first.flatMap { Int($0) } ?? 0
        until = parts.count > 1 ? Int64(parts[1]) ?? 0 : 0
    }

    var text: String { "\(failures),\(until)" }

    func mayAsk(_ now: Int64) -> Bool { now >= until }

    func failed(_ now: Int64, retryAfterMs: Int64?) -> ImportWait {
        ImportWait(failures: failures + 1, until: now + Self.pause(failures + 1, retryAfterMs: retryAfterMs))
    }

    static func worked(_ now: Int64, again: Int64 = againAfterMs) -> ImportWait { ImportWait(until: now + again) }

    static func retryAfterMs(_ error: Error) -> Int64? { (error as? ServiceRefused)?.retryAfterSeconds.map { $0 * 1000 } }
}

/**
 * Hours watched for one profile (389): every film ("tt…") and episode ("tt…:season:episode") counted once, with its length
 * in minutes; a key whose length is not known yet waits and does not count. The start is every film and episode watched on
 * each connected service and in Morivia, once per service; after that only what is played to its end in Morivia is added.
 * No service's own total is ever used. Only bookkeeping here; [ImportRunner] reads and sends.
 */
struct HoursTally {
    static let trakt = "trakt"
    static let simkl = "simkl"
    static let mdblist = "mdblist"
    static let morivia = "morivia"

    /// Minutes by key; nil while the length is unknown.
    private(set) var minutes: [String: Int?] = [:]
    /// Keys the account does not have as they are here yet.
    var unsent = Set<String>()
    /// Services whose start is counted on this TV.
    var counted = Set<String>()
    /// Services counted here whose marker the account does not have yet.
    var markersUnsent = Set<String>()
    /// Library keys brought in here that the account's brought-in list does not have yet.
    var importedUnsent = Set<String>()
    /// Titles of each service that did not fit in the Library.
    var leftOut: [String: Int] = [:]
    /// The account said the list is full: counting goes on here, nothing more is sent.
    var full = false
    /// The one-time copies done (390), as their [onceKey]s: here, or on any TV of the account.
    var once = Set<String>()
    /// For each service, when it was last disconnected (seconds; 390): a new connection after it copies once more.
    var again: [String: Int64] = [:]

    /// The round a service is in: 0 until it is first disconnected.
    func round(_ service: String) -> Int64 { again[service] ?? 0 }

    /// Whether [step] was copied once for [service] in its round (390). The hours of round 0 count as copied with the 389
    /// marker too, so a profile counted then is not counted again.
    func copied(_ step: Step, _ service: String) -> Bool {
        let round = round(service)
        return once.contains(Self.onceKey(step, service, round)) || (step == .hours && round == 0 && counted.contains(service))
    }

    var totalMinutes: Int { minutes.values.reduce(0) { $0 + ($1 ?? 0) } }
    /// Whole hours.
    var hours: Int { totalMinutes / 60 }
    /// Keys still waiting for a length.
    var waiting: [String] { minutes.filter { $0.value == nil }.map(\.key) }
    var nothingCounted: Bool { minutes.isEmpty && counted.isEmpty }
    /// Whether anything here is not on the account yet.
    var waitsToSend: Bool { !unsent.isEmpty || !importedUnsent.isEmpty || !markersUnsent.isEmpty }

    private func has(_ key: String) -> Bool { minutes.index(forKey: key) != nil }

    /**
     * What the account has: its keys come in, a length known there fills one unknown here, and what this TV knows that the
     * account does not (a key, or a length) waits to be sent. A length once known is never changed.
     */
    mutating func merge(account theirs: [String: Int?]) {
        for (key, value) in theirs where Self.valid(key) {
            let here = minutes[key] ?? nil
            if here != nil && value == nil {
                unsent.insert(key)
            } else {
                if here == nil { minutes.updateValue(value, forKey: key) }
                unsent.remove(key)
            }
        }
        for key in minutes.keys where theirs.index(forKey: key) == nil { unsent.insert(key) }
    }

    /// One service's watched films and episodes, for its start: new keys come in, unknown lengths are filled.
    @discardableResult
    mutating func addStart(_ found: [String: Int?]) -> Int {
        found.reduce(0) { $0 + (played($1.key, $1.value) ? 1 : 0) }
    }

    /// A length found for a key that waits for one.
    @discardableResult
    mutating func fill(_ key: String, _ value: Int) -> Bool {
        guard has(key), (minutes[key] ?? nil) == nil, Self.usable(value) else { return false }
        minutes.updateValue(value, forKey: key)
        unsent.insert(key)
        return true
    }

    /// Played to the end in Morivia: the key counts once, with the length the player had. False when nothing changed.
    @discardableResult
    mutating func played(_ key: String, _ value: Int?) -> Bool {
        guard Self.valid(key) else { return false }
        if has(key) { return value.map { fill(key, $0) } ?? false }
        minutes.updateValue(value.flatMap { Self.usable($0) ? $0 : nil }, forKey: key)
        unsent.insert(key)
        return true
    }

    // MARK: Keys

    /// What is copied once from each service (390): its library titles, its positions and the start of its hours.
    enum Step: String { case library = "lib", positions = "pos", hours }

    /// The account's mark that a service's start is fully there; '#' is in no title key.
    static func marker(_ service: String) -> String { "#done:" + service }
    /// The account's mark that [step] was copied once from [service] in its [round].
    static func onceKey(_ step: Step, _ service: String, _ round: Int64) -> String { "#once:\(step.rawValue):\(service):\(round)" }
    /// The account's mark of a disconnect (390), with when in seconds.
    static func againKey(_ service: String, _ at: Int64) -> String { "#again:\(service):\(at)" }
    /// A title taken out of Continue Watching (389), kept on the account so another TV leaves the services' positions of it
    /// out too; with when, in seconds.
    static func removedKey(_ titleId: String, _ at: Int64) -> String { "#cw:\(titleId):\(at / 1000)" }

    /// The service and time (seconds) of an [againKey]; nil for any other key.
    static func againOf(_ key: String) -> (String, Int64)? { timed(key, "#again:") }
    /// The title and the time (ms) of a [removedKey]; nil for any other key.
    static func removedOf(_ key: String) -> (String, Int64)? { timed(key, "#cw:").map { ($0.0, $0.1 * 1000) } }
    /// A service's name from its marker, or nil for any other key.
    static func markerService(_ key: String) -> String? {
        guard key.hasPrefix("#done:") else { return nil }
        let service = String(key.dropFirst(6))
        return service.trimmed.isEmpty ? nil : service
    }

    private static func timed(_ key: String, _ start: String) -> (String, Int64)? {
        guard key.hasPrefix(start), let colon = key.lastIndex(of: ":"), let at = Int64(key[key.index(after: colon)...]) else { return nil }
        let whose = String(key[..<colon].dropFirst(start.count))
        return whose.trimmed.isEmpty ? nil : (whose, at)
    }

    /// The account takes keys up to 80 characters.
    static func valid(_ key: String) -> Bool { !key.trimmed.isEmpty && key.utf16.count <= 80 && !key.hasPrefix("#") }
    /// The account keeps lengths from 0 to 6000 minutes; 0 means none known.
    static func usable(_ value: Int) -> Bool { (1...6000).contains(value) }

    /// A key's title, the film itself or the series an episode belongs to; with the episode's season and number.
    static func titleOf(_ key: String) -> (title: String, episode: (season: Int, number: Int)?) {
        let parts = key.split(separator: ":", omittingEmptySubsequences: false)
        guard parts.count >= 3, let season = Int(parts[parts.count - 2]), let number = Int(parts[parts.count - 1]) else { return (key, nil) }
        return (parts.dropLast(2).joined(separator: ":"), (season, number))
    }

    // MARK: On this TV

    init() {}

    init(json: String?) {
        guard let o = json.flatMap(parseObject) else { return }
        func list(_ name: String) -> Set<String> { Set(o.strings(name)) }
        for (key, value) in o.obj("m") ?? [:] { minutes.updateValue((value as? NSNumber)?.intValue, forKey: key) }
        unsent = list("u")
        counted = list("c")
        markersUnsent = list("mu")
        importedUnsent = list("iu")
        full = o.bool("full")
        leftOut = (o.obj("lo") ?? [:]).compactMapValues { ($0 as? NSNumber)?.intValue }
        once = list("on")
        again = (o.obj("ag") ?? [:]).compactMapValues { ($0 as? NSNumber)?.int64Value }
    }

    var json: String {
        var m: JSONObject = [:]
        for (key, value) in minutes { m[key] = orNull(value) }
        return jsonString(["m": m, "u": Array(unsent), "c": Array(counted), "mu": Array(markersUnsent), "iu": Array(importedUnsent),
                           "full": full, "lo": leftOut, "on": Array(once), "ag": again] as JSONObject)
    }
}

/// Minutes out of a length as add-ons write it: "2h 10min", "45 min", "118".
func minutesOf(_ text: String) -> Int? {
    let hours = text.firstMatch(of: #/(\d+)\s*h/#).flatMap { Int($0.1) } ?? 0
    let rest = text.firstIndex(of: "h").map { text[text.index(after: $0)...] } ?? text[...]
    let minutes = rest.firstMatch(of: #/(\d+)\s*(?:m|$)/#).flatMap { Int($0.1) } ?? 0
    let all = hours * 60 + minutes
    return all > 0 ? all : nil
}

/**
 * Does the reading: the titles on the services' lists into the Library ([LibraryImport]), their positions into Continue
 * Watching, and Hours watched ([HoursTally]). Since 390 each is copied once per profile and service, with a mark on the
 * account (or on this TV for a guest), so no TV copies it again; a read that fails leaves no mark and is tried at a later
 * sync, and a new connection after a disconnect copies once more. After the copy only Morivia counts. One piece at a time.
 *
 * With an account, the brought-in keys and the hours go to the account too (sync_tally_*), so every TV of the account counts
 * the same and a title taken out stays out; a guest keeps them on this TV only. An account function that is missing or
 * refuses makes this TV count on its own until the next sync; nothing is asked again in a loop.
 */
@MainActor
final class ImportRunner {
    typealias Reads = [(String, @MainActor () async throws -> ServiceLibrary)]
    typealias Watched = [(String, @MainActor () async throws -> [String: Int?])]

    private let history: HistoryStore
    private let account: AccountStore
    private let sync: () -> AccountSync
    private let activeId: () -> String?
    private let meta: (String, String) async -> MetaDetail?
    /// Told when the hours changed, with the profile they belong to.
    private let changed: (String) -> Void

    private let lock = SyncLock()
    private var profile: String?
    private var tally = HoursTally()
    /// Whether the account was read for this profile since it was opened (once per opening), and when.
    private var accountRead = false
    private var readAt: Int64 = -sameOpeningMs - 1
    /// Whether that read worked, so the marks of the one-time copies are known (390).
    private var marksRead = false
    /// The account's functions answered for this profile; false after one is missing or refused.
    private var accountTakes = true
    /// Titles whose details were asked for this time the app runs and had no length: not asked again until next start.
    private var noLength = Set<String>()
    private var filling = false
    private var importing = false

    private static let rowsAtOnce = 2_000
    private static let titlesAtOnce = 4
    private static let betweenMs: Int64 = 300
    /// A read this recent belongs to the opening under way (the first page's hours are read before the rest).
    private static let sameOpeningMs: Int64 = 5_000
    private static let libraryWaitMs: Int64 = 60_000

    private enum Kind: String { case hours, imported }

    init(history: HistoryStore, account: AccountStore, sync: @escaping () -> AccountSync, activeId: @escaping () -> String?,
         meta: @escaping (String, String) async -> MetaDetail?, changed: @escaping (String) -> Void) {
        self.history = history
        self.account = account
        self.sync = sync
        self.activeId = activeId
        self.meta = meta
        self.changed = changed
    }

    /// Whole hours watched for [id], or nil when nothing is counted for it yet.
    func hoursFor(_ id: String?) -> Int? { id != nil && id == profile && !tally.nothingCounted ? tally.hours : nil }

    /// How many titles of [id]'s services did not fit in its Library, all services together; 0 when none.
    func leftOutFor(_ id: String?) -> Int { id != nil && id == profile ? tally.leftOut.values.reduce(0, +) : 0 }

    /**
     * The account's hours for [id] while its loading screen shows (390): the account is read at once (not only when the
     * import starts after Home) and its hours join this TV's count. Nil while nothing is counted on either.
     */
    func accountHours(_ id: String) async -> Int? {
        await lock.withLock {
            load(id)
            await readAccount(id)
            return hoursFor(id)
        }
    }

    /**
     * The profile was opened, the same one as before too, or the hourly round begins (395): the account is asked once again,
     * so hours watched on another device count here. Not when it was asked a moment ago for this very opening.
     */
    func open(_ id: String) async {
        await lock.withLock {
            load(id)
            if Uptime.ms - readAt > Self.sameOpeningMs {
                accountRead = false
                accountTakes = true
            }
        }
    }

    /// Whether hours counted here are not on the account yet (395).
    func hoursWait(_ id: String) -> Bool { profile == id && tally.waitsToSend }

    /// At a fetch of the account: what could not be sent before is tried again; nothing is asked when nothing waits (395).
    func sendAgain(_ id: String) async {
        await lock.withLock {
            guard hoursWait(id) else { return }
            accountTakes = true
            await sendWaiting(id)
        }
    }

    // MARK: On this TV

    private static func file(_ id: String) -> Prefs { Prefs.named("hours_tally_\(id)", .file) }
    private static func waits(_ id: String) -> Prefs { Prefs.named("morivia_importwait_\(id)") }

    private func load(_ id: String) {
        if profile == id { return }
        profile = id
        accountRead = false
        marksRead = false
        accountTakes = true
        tally = HoursTally(json: Self.file(id).string("tally"))
        changed(id)
    }

    private func save(_ id: String) { Self.file(id).put("tally", tally.json) }

    func deleteFor(_ id: String) {
        Self.file(id).clear()
        Self.waits(id).clear()
        if profile == id {
            profile = nil
            tally = HoursTally()
        }
    }

    private func waitOf(_ id: String, _ what: String) -> ImportWait { ImportWait(text: Self.waits(id).string(what)) }
    private func setWait(_ id: String, _ what: String, _ wait: ImportWait?) { Self.waits(id).put(what, wait?.text) }

    // MARK: The account's copy

    private func number(_ id: String) -> Int? { account.signedIn ? sync().numberOf(id) : nil }

    private func rows(_ number: Int, _ kind: Kind) async -> [String: Int?]? {
        guard let text = try? await account.userRpc("sync_tally_get", ["p_profile_id": number, "p_kind": kind.rawValue]),
              let o = parseObject(text) else { return nil }
        return o.mapValues { ($0 as? NSNumber)?.intValue }
    }

    /// Sends rows a part at a time; false when one part failed (the rest wait for the next sync).
    private func send(_ number: Int, _ kind: Kind, _ rows: [(String, Int?)]) async -> Bool {
        for part in rows.parts(of: Self.rowsAtOnce) {
            let list: [JSONObject] = part.map { ["key": $0.0, "minutes": orNull($0.1)] }
            do {
                _ = try await account.userRpc("sync_tally_add", ["p_profile_id": number, "p_kind": kind.rawValue, "p_rows": list,
                                                                 "p_origin_client_id": sync().clientId])
            } catch {
                if calledOff(error) { return false }
                if let refused = error as? AccountError, (refused.message + refused.body).contains("tally_full") { tally.full = true }
                accountTakes = false
                return false
            }
        }
        return true
    }

    /// Reads the account once per opening: its hours and its brought-in keys and markers come in.
    private func readAccount(_ id: String) async {
        guard !accountRead, let number = number(id) else { return }
        accountRead = true
        readAt = Uptime.ms
        guard let hours = await rows(number, .hours), let imported = await rows(number, .imported) else {
            accountTakes = false
            return
        }
        if profile != id { return }
        marksRead = true
        tally.merge(account: hours)
        // The one-time copies and the disconnects that any TV of the account recorded (390).
        tally.once.formUnion(imported.keys.filter { $0.hasPrefix("#once:") })
        for (service, at) in imported.keys.compactMap(HoursTally.againOf) where at > tally.round(service) { tally.again[service] = at }
        // Another TV of the account counted that service fully: it is not counted again here.
        let markers = imported.keys.compactMap(HoursTally.markerService)
        tally.counted.formUnion(markers)
        tally.markersUnsent.subtract(markers)
        history.noteBroughtIn(id, imported.keys.filter { !$0.hasPrefix("#") })
        // Titles taken out of Continue Watching on another TV stay out here too.
        history.noteRemovedFromContinue(id, Dictionary(imported.keys.compactMap(HoursTally.removedOf), uniquingKeysWith: max))
        save(id)
        changed(id)
    }

    /// Sends what waits: the hours first, then the brought-in keys, then the markers of services fully sent.
    private func sendWaiting(_ id: String) async {
        guard let number = number(id), accountTakes, !tally.full else { return }
        defer { if profile == id { save(id) } }
        let hours = tally.unsent.map { ($0, tally.minutes[$0] ?? nil) }
        if !hours.isEmpty {
            guard await send(number, .hours, hours) else { return }
            tally.unsent.subtract(hours.map(\.0))
        }
        let keys = tally.importedUnsent
        if !keys.isEmpty {
            guard await send(number, .imported, keys.map { ($0, 0) }) else { return }
            tally.importedUnsent.subtract(keys)
        }
        // A marker only once every key of its service is on the account.
        let markers = tally.unsent.isEmpty ? tally.markersUnsent : []
        if !markers.isEmpty, await send(number, .imported, markers.map { (HoursTally.marker($0), 0) }) { tally.markersUnsent.subtract(markers) }
    }

    // MARK: Copied once (390)

    /**
     * Whether the marks of the one-time copies are known for [id]: with an account, once it was read; a guest keeps them on
     * this TV. Not known (the account could not be read), nothing is copied this time.
     */
    private func marksKnown(_ id: String) async -> Bool {
        if !account.signedIn { return true }
        if number(id) == nil { return false }
        await readAccount(id)
        return marksRead
    }

    /// [step] copied from [service] for [id]: marked here and, with an account, on it.
    private func markCopied(_ id: String, _ step: HoursTally.Step, _ service: String) {
        let key = HoursTally.onceKey(step, service, tally.round(service))
        tally.once.insert(key)
        if number(id) != nil { tally.importedUnsent.insert(key) }
    }

    /**
     * The positions of [service] into Continue Watching once (390), read by [read] only when not copied yet: newest wins,
     * finished titles and ones taken off Continue Watching stay out, and with an account they are kept on it too. A read that
     * fails copies nothing and leaves no mark.
     */
    func positionsOnce(_ service: String, _ read: () async throws -> [WatchEntry]) async {
        guard let id = activeId() else { return }
        await lock.withLock {
            load(id)
            guard activeId() == id, await marksKnown(id), !tally.copied(.positions, service), let found = try? await read(),
                  activeId() == id else { return }
            history.import(TrackHistory(watched: [], progress: found), toAccount: number(id) != nil)
            markCopied(id, .positions, service)
            save(id)
            await sendWaiting(id)
        }
    }

    /// [service] was disconnected for the profile in use (390): a new connection copies once more, on every TV.
    func disconnected(_ service: String) async {
        guard let id = activeId() else { return }
        await lock.withLock {
            load(id)
            if activeId() != id { return }
            tally.again[service] = max(nowMs() / 1000, tally.round(service) + 1)
            if number(id) != nil { tally.importedUnsent.insert(HoursTally.againKey(service, tally.round(service))) }
            setWait(id, "lib:" + service, nil)
            setWait(id, "hours:" + service, nil)
            save(id)
            await sendWaiting(id)
        }
    }

    // MARK: Library

    /**
     * The connected services' libraries into the profile's Library (389), in the order given, each read whole; one that fails
     * brings nothing this time and is read again at a later sync. Only what the Library never had comes in. The account keeps
     * at most [LibraryImport.limit] titles a profile, so no more than fit are added: what is in the Library already is never
     * pushed out, then each service in turn, its newest first. What does not fit is left out, counted, and kept as brought in,
     * so no TV tries it again by itself. One run at a time; a run asked for while one goes is not repeated.
     */
    func libraries(_ reads: Reads) async {
        if reads.isEmpty || importing { return }
        importing = true
        defer { importing = false }
        guard let id = activeId() else { return }
        // With an account the Library must have been taken from it first, so a title removed there is known: waits for that a
        // while (the account is read as the profile opens); without it, nothing this time.
        let started = Uptime.ms
        while account.signedIn && !history.libraryJoined {
            if Uptime.ms - started >= Self.libraryWaitMs { return }
            try? await pause(500)
            if Task.isCancelled || activeId() != id { return }
        }
        // Each service's library is copied once (390): one copied already is not read at all.
        let due: Reads = await lock.withLock {
            load(id)
            guard activeId() == id, await marksKnown(id) else { return [] }
            return reads.filter { !tally.copied(.library, $0.0) && waitOf(id, "lib:" + $0.0).mayAsk(nowMs()) }
        }
        // Each service whole or not at all: any failed or not understood answer gives nothing from it this time.
        var found: [(String, ServiceLibrary)] = []
        for (service, read) in due {
            do {
                found.append((service, try await read()))
                setWait(id, "lib:" + service, .worked(nowMs(), again: ImportWait.againAfter(service)))
            } catch {
                if calledOff(error) { return }
                setWait(id, "lib:" + service, waitOf(id, "lib:" + service).failed(nowMs(), retryAfterMs: ImportWait.retryAfterMs(error)))
            }
        }
        if found.isEmpty { return }
        await lock.withLock {
            load(id)
            if activeId() != id { return }
            await readAccount(id)
            let fit = LibraryImport.fit(found, inLibrary: history.libraryKeys(), broughtIn: history.broughtInKeys(),
                                        libraryTimes: history.library.map(\.addedAt), room: history.libraryRoom())
            let added = history.addImported(id, fit.added)
            if !fit.leftOut.isEmpty {
                // Full: kept as brought in, so they never come in by themselves later, here or on another TV.
                history.noteBroughtIn(id, Array(fit.leftOut.keys))
                for service in fit.leftOut.values { tally.leftOut[service, default: 0] += 1 }
            }
            if number(id) != nil { tally.importedUnsent.formUnion(added + fit.leftOut.keys) }
            // After the keys, so the account has every title before the mark that the copy is done.
            for (service, _) in found { markCopied(id, .library, service) }
            save(id)
            changed(id)
            await sendWaiting(id)
        }
    }

    // MARK: Hours

    /**
     * The start of Hours watched for each connected service not yet counted (here or on another TV of the account), and
     * Morivia's own history; then lengths are looked up for what waits, a few at a time, and everything is sent.
     */
    func hours(_ services: Watched) async {
        guard let id = activeId() else { return }
        let counted: Bool = await lock.withLock {
            load(id)
            guard activeId() == id, await marksKnown(id) else { return false }
            for (service, read) in services where !tally.copied(.hours, service) {
                let wait = waitOf(id, "hours:" + service)
                if !wait.mayAsk(nowMs()) { continue }
                let found: [String: Int?]
                do {
                    found = try await read()
                } catch {
                    if calledOff(error) { return false }
                    // Nothing counted and no marker: the service's start is taken whole later, never in part.
                    setWait(id, "hours:" + service, wait.failed(nowMs(), retryAfterMs: ImportWait.retryAfterMs(error)))
                    continue
                }
                setWait(id, "hours:" + service, nil)
                if activeId() != id { return false }
                tally.addStart(found)
                // Round 0 keeps the 389 mark; a later round (a new connection) gets its own.
                if tally.round(service) == 0 {
                    tally.counted.insert(service)
                    if number(id) != nil { tally.markersUnsent.insert(service) }
                } else {
                    markCopied(id, .hours, service)
                }
            }
            save(id)
            changed(id)
            await sendWaiting(id)
            return true
        }
        if counted { await fill(id) }
    }

    /// A title was taken out of Continue Watching here: the account keeps it, for the other TVs (389).
    func removedFromContinue(_ titleId: String, _ at: Int64) async {
        let key = HoursTally.removedKey(titleId, at)
        guard let id = activeId(), key.utf16.count <= 80 else { return }
        await lock.withLock {
            load(id)
            if activeId() != id || number(id) == nil { return }
            tally.importedUnsent.insert(key)
            save(id)
            await sendWaiting(id)
        }
    }

    /// Played to the end in Morivia (never a mark set by hand): counts once.
    func played(_ key: String, _ minutes: Int?) async {
        guard let id = activeId() else { return }
        let counts: Bool = await lock.withLock {
            load(id)
            guard activeId() == id, tally.played(key, minutes) else { return false }
            save(id)
            changed(id)
            await sendWaiting(id)
            return true
        }
        if counts && minutes == nil { await fill(id, anyway: true) }
    }

    /**
     * Lengths for the keys that wait, from the add-ons' details: one title per film, one per series for all its episodes; a
     * few at a time with a pause, so Home never waits for it. A title without a length is not guessed. Titles that had none
     * are looked up again only after a growing pause, never at every start.
     */
    private func fill(_ id: String, anyway: Bool = false) async {
        let wait = waitOf(id, "len")
        if filling || (!anyway && !wait.mayAsk(nowMs())) || profile != id { return }
        filling = true
        defer { filling = false }
        let titles = Dictionary(grouping: tally.waiting) { HoursTally.titleOf($0).title }.filter { !noLength.contains($0.key) }
        if titles.isEmpty { return }
        var missing = false
        for batch in Array(titles).parts(of: Self.titlesAtOnce) {
            if activeId() != id || Task.isCancelled { break }
            var lengths: [(String, [(String, Int)])] = []
            await withTaskGroup(of: (String, [(String, Int)]).self) { group in
                for (title, keys) in batch {
                    let type = HoursTally.titleOf(keys[0]).episode == nil ? "movie" : "series"
                    group.addTask { @MainActor in
                        let detail = await self.meta(type, title)
                        return (title, keys.compactMap { key in Self.length(detail, key).map { (key, $0) } })
                    }
                }
                for await one in group { lengths.append(one) }
            }
            if profile != id { return }
            await lock.withLock {
                if profile != id { return }
                for (title, found) in lengths {
                    if found.isEmpty {
                        noLength.insert(title)
                        missing = true
                    }
                    for (key, minutes) in found { tally.fill(key, minutes) }
                }
                changed(id)
            }
            try? await pause(Self.betweenMs)
        }
        setWait(id, "len", missing ? wait.failed(nowMs(), retryAfterMs: nil) : nil)
        await lock.withLock {
            if profile != id { return }
            save(id)
            await sendWaiting(id)
        }
    }

    private static func length(_ detail: MetaDetail?, _ key: String) -> Int? {
        guard let detail else { return nil }
        let whole = detail.runtime.flatMap(minutesOf)
        guard let episode = HoursTally.titleOf(key).episode else { return whole }
        let video = detail.videos.first { $0.season == episode.season && $0.episode == episode.number }
        return video?.runtime.flatMap { $0 > 0 ? $0 : nil } ?? whole
    }
}
