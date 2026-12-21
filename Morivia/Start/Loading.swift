import SwiftUI

/**
 * Loading screen: the Morivia name with a loading line under it, on the same lit stage as Who's watching, in the
 * colour of the profile used last (or just chosen), so nothing changes colour or place from one to the other.
 * The port of `LoadingScreen.kt` (build 374).
 */
struct LoadingScreen: View {
    let theme: MoriviaTheme
    @Environment(AppModel.self) private var app
    @State private var shown = 0.0
    /// The name keeps the look it had on the first frame to the last: a profile's settings landing while this screen
    /// shows (its App icon choice, or what the account sync brings) never restyle it mid-way.
    @State private var markFollows: Bool?

    var body: some View {
        MoriviaStage(theme: theme) {
            VStack(spacing: dp(40)) {
                MoriviaWordmark(markSize: startMarkSize, textSize: startMarkText, theme: theme,
                                markFollowsTheme: markFollows ?? app.settings.iconFollowsTheme)
                MoriviaLoadingLine(theme: theme)
            }
            .opacity(shown)
        }
        .onAppear {
            if markFollows == nil { markFollows = app.settings.iconFollowsTheme }
        }
        .task {
            // The fade starts once the first heavy frames are over (fonts, the mark, the stage), so every step shows.
            try? await Task.sleep(for: .milliseconds(34))
            withAnimation(SignInTiming.motion(0.52)) { shown = 1 }
        }
    }
}

/// The Morivia name on the start screens (start menu, Loading): one size everywhere, so it never jumps between them.
let startMarkSize: CGFloat = dp(44)
let startMarkText: CGFloat = dp(32)

/**
 * The loading line's sweep, counted from when it started. The app never leaves the loading screen with the segment
 * half-way: what follows waits for the sweep under way to slide off the end (`awaitEnd`), and after that the line stays
 * empty while the loading screen fades out, so no new sweep starts in the fade. The port of `LoadingSweep`.
 */
@MainActor
final class LoadingSweep {
    static let shared = LoadingSweep()
    static let sweep: TimeInterval = 1.5

    private var startedAt: TimeInterval = 0
    /// The last sweep shown; -1 while the line keeps sweeping.
    private var lastSweep = -1

    func begin(_ start: TimeInterval) {
        startedAt = start
        lastSweep = -1
    }

    func end(_ start: TimeInterval) {
        if startedAt == start { startedAt = 0 }
    }

    /// Where the segment is at [now]: 0 just before the start of the line, 1 just past its end.
    func at(_ now: TimeInterval) -> Double {
        let since = max(0, now - startedAt)
        let round = Int(since / Self.sweep)
        if lastSweep >= 0 && round > lastSweep { return 1 }
        return Self.ease(since.truncatingRemainder(dividingBy: Self.sweep) / Self.sweep)
    }

    /// Waits until the sweep under way has slid off the end of the line, and lets no other start after it.
    func awaitEnd() async {
        let start = startedAt
        if start == 0 { return }
        let since = max(0, ProcessInfo.processInfo.systemUptime - start)
        let round = Int(since / Self.sweep)
        if lastSweep >= 0 && round > lastSweep { return }
        lastSweep = round
        let left = Self.sweep - since.truncatingRemainder(dividingBy: Self.sweep)
        try? await Task.sleep(for: .milliseconds(Int(left * 1000) + 1))
        // And one frame more, so the empty line is on screen before the next page starts to come in.
        try? await Task.sleep(for: .milliseconds(17))
    }

    /// Fast out, slow in (cubic-bezier 0.4, 0, 0.2, 1).
    static func ease(_ x: Double) -> Double {
        if x <= 0 { return 0 }
        if x >= 1 { return 1 }
        var lo = 0.0, hi = 1.0, t = x
        for _ in 0..<24 {
            t = (lo + hi) / 2
            let bx = 3 * (1 - t) * (1 - t) * t * 0.4 + 3 * (1 - t) * t * t * 0.2 + t * t * t
            if bx < x { lo = t } else { hi = t }
        }
        return 3 * (1 - t) * t * t * 1 + t * t * t
    }
}
