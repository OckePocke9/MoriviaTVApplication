import Foundation

// What the account sync is built from: a lock its parts take turns on, a signal one part waits for, and the steps of a
// full fetch.

/// One piece of async work at a time, in the order asked for; the lock is held across every wait inside it.
@MainActor
final class SyncLock {
    private var busy = false
    private var line: [CheckedContinuation<Void, Never>] = []

    /// Takes the lock if nobody has it.
    func tryLock() -> Bool {
        if busy { return false }
        busy = true
        return true
    }

    func lock() async {
        if tryLock() { return }
        await withCheckedContinuation { line.append($0) }
    }

    func unlock() {
        if line.isEmpty { busy = false } else { line.removeFirst().resume() }
    }

    func withLock<T>(_ work: () async throws -> T) async rethrows -> T {
        await lock()
        defer { unlock() }
        return try await work()
    }
}

/// Something that happened, told once to the one who waits for it; told twice before anyone looks, it still counts once.
@MainActor
final class SyncSignal {
    private var told = false
    private var waiter: (Int, CheckedContinuation<Bool, Never>)?
    private var asked = 0

    func send() {
        if let (_, waiting) = waiter {
            waiter = nil
            waiting.resume(returning: true)
        } else {
            told = true
        }
    }

    /// Whether it has happened; asking uses it up.
    @discardableResult
    func take() -> Bool {
        defer { told = false }
        return told
    }

    /// Waits until it happens, at most [ms] when given. False when the time ran out or the wait was called off.
    func wait(_ ms: Int64? = nil) async -> Bool {
        if take() { return true }
        asked += 1
        let mine = asked
        var timer: Task<Void, Never>?
        if let ms {
            timer = Task { @MainActor in
                try? await Task.sleep(for: .milliseconds(ms))
                if !Task.isCancelled { giveUp(mine) }
            }
        }
        defer { timer?.cancel() }
        return await withTaskCancellationHandler {
            await withCheckedContinuation { continuation in
                if Task.isCancelled { continuation.resume(returning: false) } else { waiter = (mine, continuation) }
            }
        } onCancel: {
            Task { @MainActor in self.giveUp(mine) }
        }
    }

    private func giveUp(_ which: Int) {
        guard let (number, waiting) = waiter, number == which else { return }
        waiter = nil
        waiting.resume(returning: false)
    }
}

/// Whether an error only says that the work was called off, so it is no failure of the account's.
func calledOff(_ error: Error) -> Bool {
    if error is CancellationError || Task.isCancelled { return true }
    return (error as? URLError)?.code == .cancelled
}

/// Waits [ms]; throws when the work was called off meanwhile.
func pause(_ ms: Int64) async throws { try await Task.sleep(for: .milliseconds(max(ms, 0))) }

/**
 * The first step of a full fetch, the profile list (385): tried up to [attempts] times, [gapMs] apart, and given up at
 * once when [keepOn] says the fetch is no longer wanted (another profile, or no account). True when a try succeeded.
 */
@MainActor
func tryWhole(attempts: Int, gapMs: Int64, keepOn: () -> Bool, sleep: (Int64) async throws -> Void = pause,
              work: () async throws -> Void) async throws -> Bool {
    for attempt in 1...max(attempts, 1) {
        if !keepOn() { return false }
        do {
            try await work()
            return true
        } catch {
            if calledOff(error) { throw error }
            if attempt < attempts {
                try await sleep(gapMs)
                if !keepOn() { return false }
            }
        }
    }
    return false
}

/**
 * The other steps of a full fetch (385): each fails on its own, keeping what this TV has, and the steps after it
 * still run. [failed] tells afterwards whether any of them failed.
 */
@MainActor
final class FetchParts {
    private(set) var failed = false

    func run(_ work: () async throws -> Void) async {
        do { try await work() } catch { if !calledOff(error) { failed = true } }
    }
}

/**
 * When entering a profile fetches everything from the account (385). Every entry asks for a full fetch; it is
 * skipped only when a full fetch for the same account and profile succeeded less than half a minute ago and none is
 * running. While one runs no second one starts: one more runs after it only when the running one failed or was for
 * another profile. Keys are account and profile; times are the device's uptime clock.
 */
struct EntryFetch {
    enum Answer { case start, skip, wait }

    private var running: String?
    private var queued: String?
    private var succeeded: [String: Int64] = [:]

    /// A full fetch that succeeded this recently is not done again on entry.
    static let freshMs: Int64 = 30_000

    /// A profile was entered. Start: fetch now; wait: one is running, decided when it ends; skip: nothing to do.
    mutating func ask(_ key: String, now: Int64) -> Answer {
        if running != nil {
            queued = key
            return .wait
        }
        if let last = succeeded[key], now - last < Self.freshMs { return .skip }
        running = key
        return .start
    }

    /// A full fetch started by other means (Sync now, a sign-in).
    mutating func started(_ key: String) {
        if running == nil { running = key }
    }

    /// The fetch for [key] ended. Returns the key to fetch next, or nil.
    mutating func ended(_ key: String, ok: Bool, now: Int64) -> String? {
        if ok { succeeded[key] = now }
        guard running == key else { return nil }
        running = nil
        let next = queued
        queued = nil
        guard let next, !(ok && next == key) else { return nil }
        running = next
        return next
    }

    /// Signed out or another account: nothing counts any longer.
    mutating func forget() {
        succeeded = [:]
        queued = nil
    }
}

/**
 * A profile's numbers on its first-time page as counted on this TV (389), kept per profile. One not counted yet is
 * nil (395): with an account a list is counted only once it has come from there.
 */
struct ProfileTotals: Equatable {
    var addons: Int?
    var plugins: Int?
    var library: Int?
    var progress: Int?
    var hours: Int?

    /**
     * These numbers after [now] was counted: a list that has come ([come]) takes the new count, any other keeps the
     * number it had, so a list still empty here never says 0 for something the account has. Hours go with the Library.
     */
    func after(_ now: ProfileTotals, _ come: ListsCome) -> ProfileTotals {
        ProfileTotals(addons: come.addons ? now.addons : addons, plugins: come.plugins ? now.plugins : plugins,
                      library: come.library ? now.library : library, progress: come.progress ? now.progress : progress,
                      hours: come.library ? now.hours : hours)
    }

    /**
     * Library on the page: this TV's count, else the account's own number, which does not know yet of the
     * [guestTitles] on their way there from use without an account. Nil, a dash, until either is known.
     */
    static func libraryShown(counted: Int?, account: Int?, guestTitles: Int) -> Int? {
        counted ?? account.map { max($0, guestTitles) }
    }
}

/// Which of one profile's lists this TV has: without an account all of them, else those fetched since the sign-in (395).
struct ListsCome: Equatable {
    var addons: Bool
    var plugins: Bool
    var library: Bool
    var progress: Bool

    var any: Bool { addons || plugins || library || progress }
    static let all = ListsCome(addons: true, plugins: true, library: true, progress: true)
}

/**
 * Several changes counted as one: opened where they start (with what there was), closed where they end (with what
 * there is). Batches may nest; only the outermost close answers, true when what there is differs from the start.
 */
struct ChangeBatch<State: Equatable> {
    private var depth = 0
    private var start: State?

    /// True while changes are being gathered.
    var isOpen: Bool { depth > 0 }

    mutating func open(_ now: State) {
        if depth == 0 { start = now }
        depth += 1
    }

    mutating func close(_ now: State) -> Bool {
        guard depth > 0 else { return false }
        depth -= 1
        if depth > 0 { return false }
        defer { start = nil }
        return start != now
    }
}
