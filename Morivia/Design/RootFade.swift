import SwiftUI

/**
 * The root's fade between whole screens, for work that must never run inside one: which screen it last started toward, how
 * many have started and which screen is fully in. Set by `MoriviaRoot`.
 */
@MainActor @Observable
final class RootFade {
    static let shared = RootFade()
    private init() {}

    /// The screen the last fade started toward; nil until one has.
    private(set) var coming: Screen?
    /// How many fades have started.
    private(set) var starts = 0
    /// True from the moment a fade starts until its screen is fully in.
    private(set) var fading = false
    /// The screen the last fade brought fully in; nil until one has.
    private(set) var shown: Screen?
    /// True while the screen left still covers the next one, leaving or opening the sign-in pages.
    var coverUp = false

    func started(_ screen: Screen) {
        coming = screen
        starts += 1
        fading = true
    }

    func finished(_ screen: Screen) {
        shown = screen
        fading = false
    }

    /// The app's pages are fully in, or no change of screen has happened yet.
    var mainStill: Bool { !fading && (shown == .main || shown == nil) }

    /// Waits (at most [ms]) until a fade after the [after]th starts toward a screen that [matches].
    func next(after: Int, _ ms: Int64 = 1500, _ matches: @escaping @MainActor (Screen) -> Bool) async {
        await until(ms) { self.starts > after && self.coming.map(matches) == true }
    }
}

/**
 * Waits until [holds], looking again each time something it read has changed. False when [ms] ran out first or the wait
 * was called off.
 */
@MainActor @discardableResult
func until(_ ms: Int64? = nil, _ holds: @escaping @MainActor () -> Bool) async -> Bool {
    let signal = SyncSignal()
    let end = ms.map { Uptime.ms + $0 }
    while !Task.isCancelled {
        let now = withObservationTracking { holds() } onChange: {
            Task { @MainActor in signal.send() }
        }
        if now { return true }
        let left = end.map { $0 - Uptime.ms }
        if let left, left <= 0 { return false }
        await signal.wait(left)
    }
    return false
}

/// Tells [heard] each time what [read] gives has changed, from the next value on; ends when [heard] answers false.
@MainActor
func follow<Value: Equatable>(_ read: @escaping @MainActor () -> Value, _ heard: @escaping @MainActor (Value) -> Bool) -> Task<Void, Never> {
    Task { @MainActor in
        var last = read()
        while !Task.isCancelled {
            let before = last
            guard await until(nil, { read() != before }) else { return }
            last = read()
            if !heard(last) { return }
        }
    }
}
