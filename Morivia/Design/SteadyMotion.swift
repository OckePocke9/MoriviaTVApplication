import SwiftUI
import UIKit
import QuartzCore

/// How long the side menu takes to open, close and light an item up; every control and dialog moves as long.
let railMotion = 0.26
/// How long focus takes to light an item up or let it grow: as long as the side menu takes, so all motion feels alike.
let focusDuration = railMotion

/// The app's motion: one length and one easing for everything that should feel as soft as the side menu.
@MainActor
enum Soft {
    /// "Fast navigation" is on: nothing glides, everything changes at once. Set by the app from the profile's settings.
    static var still: () -> Bool = { false }

    /// The side menu's motion; nil, no motion at all, with "Fast navigation".
    static func motion(_ seconds: Double = railMotion, delay: Double = 0) -> Animation? {
        still() ? nil : eased(seconds).delay(delay)
    }

    /// Fast out, slow in.
    nonisolated static func eased(_ seconds: Double) -> Animation { .timingCurve(0.4, 0, 0.2, 1, duration: seconds) }
}

/**
 * An eased motion that goes only as fast as frames are drawn. The first time a page is shown the graphics chip can need a
 * quarter of a second for one frame; a motion that follows the clock has then leapt almost to its end when the picture
 * comes back. This one goes on from where the picture stood.
 */
struct SteadyCurve: CustomAnimation {
    let seconds: Double

    /// The most one frame moves it on: two frames' worth.
    static let longestStep = 0.034

    private struct Come: AnimationStateKey {
        static let defaultValue = Come(passed: 0, last: 0)
        var passed: Double
        var last: Double
    }

    /// How far it has come after a frame that took [frame] seconds.
    static func step(_ passed: Double, frame: Double, total: Double) -> Double { min(passed + min(max(frame, 0), longestStep), total) }

    func animate<V: VectorArithmetic>(value: V, time: TimeInterval, context: inout AnimationContext<V>) -> V? {
        var come = context.state[Come.self]
        come.passed = Self.step(come.passed, frame: time - come.last, total: seconds)
        come.last = time
        context.state[Come.self] = come
        if come.passed >= seconds { return nil }
        return value.scaled(by: Ease.softBoth(come.passed / seconds))
    }
}

/// The easings, worked out by hand where a motion is not SwiftUI's own.
enum Ease {
    /// Fast out, slow in (0.4, 0, 0.2, 1).
    static func softBoth(_ x: Double) -> Double { curve(x, 0.4, 0.2) }

    /// The height at [x] of a curve whose first handle lies at ([a], 0) and whose second at ([b], 1).
    private static func curve(_ x: Double, _ a: Double, _ b: Double) -> Double {
        if x <= 0 { return 0 }
        if x >= 1 { return 1 }
        var low = 0.0, high = 1.0, t = x
        for _ in 0..<24 {
            t = (low + high) / 2
            if 3 * (1 - t) * (1 - t) * t * a + 3 * (1 - t) * t * t * b + t * t * t < x { low = t } else { high = t }
        }
        return 3 * (1 - t) * t * t + t * t * t
    }
}

/// So faint that nobody sees it, yet drawn: a page at 0 is left out, and its first real frame is then the heavy one.
let barelyThere = 0.002

extension View {
    /// Fades all of this as one picture. [opacity] alone fades each thing by itself, so what lies under another shows through it
    /// on the way.
    func fadedWhole(_ strength: Double) -> some View { compositingGroup().opacity(strength) }
}

/// The screen's frames, for work that waits until something heavy has been drawn.
@MainActor
final class Frames: NSObject {
    private static let shared = Frames()
    private var link: CADisplayLink?
    private var waiting: [CheckedContinuation<TimeInterval, Never>] = []

    /// Waits for the next frame and gives its time.
    @discardableResult
    static func next() async -> TimeInterval { await withCheckedContinuation { shared.wait($0) } }

    static func next(_ count: Int) async { for _ in 0..<count { await next() } }

    /// Waits for frames to come on time again ([calm] in a row), after a few at least and at most [most].
    static func settle(calm: Int = 2, most: Int = 16) async {
        var last = await next()
        var onTime = 0
        for frame in 1...most {
            if Task.isCancelled { return }
            let now = await next()
            onTime = now - last < calmFrame ? onTime + 1 : 0
            last = now
            if frame >= built && onTime >= calm { return }
        }
    }

    /// The frames a new screen is built and drawn in, unseen, when it is not waited for until frames come on time.
    static let built = 4
    private static let calmFrame = 0.022

    private func wait(_ one: CheckedContinuation<TimeInterval, Never>) {
        waiting.append(one)
        if link == nil {
            let made = CADisplayLink(target: self, selector: #selector(step(_:)))
            made.add(to: .main, forMode: .common)
            link = made
        }
    }

    @objc private func step(_ link: CADisplayLink) {
        let ready = waiting
        waiting = []
        for one in ready { one.resume(returning: link.timestamp) }
        if waiting.isEmpty {
            self.link?.invalidate()
            self.link = nil
        }
    }
}

extension Soft {
    /// An eased motion that goes only as fast as frames are drawn (see [SteadyCurve]). It runs with "Fast navigation" too: the
    /// root's fades are never cut.
    nonisolated static func steady(_ seconds: Double) -> Animation { Animation(SteadyCurve(seconds: seconds)) }
}

/// Makes [change] with [motion] and waits until it is over; at once without a motion.
@MainActor
func moving(_ motion: Animation?, _ change: () -> Void) async {
    guard let motion else { return change() }
    let over = SyncSignal()
    withAnimation(motion, change) { over.send() }
    // SwiftUI tells the end only of a motion that moved something.
    await over.wait(2_000)
}

/// Makes [change] without any motion, whatever is under way around it.
@MainActor
func atOnce(_ change: () -> Void) {
    var quiet = Transaction()
    quiet.disablesAnimations = true
    withTransaction(quiet, change)
}

/**
 * One of two screens in a change from one to the next, [along] (0 to 1) the way: the old one fades out over the first half,
 * then the new one in over the second, so only one of them is drawn at a time.
 */
struct HalfFade: ViewModifier, Animatable {
    var along: Double
    let leaving: Bool
    /// Up to here the new page is drawn unseen: 0, or half the way when a change turned round in the middle waits for it.
    var unseenTo = 0.0

    var animatableData: Double {
        get { along }
        set { along = newValue }
    }

    static func strength(_ along: Double, leaving: Bool, unseenTo: Double = 0) -> Double {
        if leaving { return max(0, 1 - 2 * along) }
        // Drawn unseen until the change begins, so its pictures reach the graphics chip then.
        return along <= unseenTo ? barelyThere : max(0, 2 * along - 1)
    }

    /// The strength of one of two pictures, the new one left out until the old one has gone.
    static func light(_ along: Double, leaving: Bool) -> Double { max(0, leaving ? 1 - 2 * along : 2 * along - 1) }

    /// Where a change turned round after [along] of its way goes on: the page that shows, and how strongly.
    static func turned(at along: Double) -> (old: Bool, strength: Double) {
        along < 0.5 ? (true, strength(along, leaving: true)) : (false, max(0, 2 * along - 1))
    }

    /// Where on the way a page going out has [strength], and one coming in.
    static func going(_ strength: Double) -> Double { (1 - strength) / 2 }
    static func coming(_ strength: Double) -> Double { (1 + strength) / 2 }

    func body(content: Content) -> some View {
        FadeNow.along = along
        return content.fadedWhole(Self.strength(along, leaving: leaving, unseenTo: unseenTo))
    }
}

/**
 * Fades between pictures: the old one fades out, then the new one in, so only one large picture is ever drawn. A new one that
 * comes in the middle takes over from how strongly the picture on the screen stands, never with a leap.
 */
struct PictureCrossfade<Item: Hashable, Picture: View>: View {
    let target: Item
    var seconds = 0.6
    @ViewBuilder let content: (Item) -> Picture
    @State private var shown: Item
    @State private var leaving: Item?
    /// Where on the way from the old to the new it started, when, and whether it is still under way.
    @State private var from = 1.0
    @State private var began = Date.distantPast
    @State private var moves = false

    init(_ target: Item, seconds: Double = 0.6, @ViewBuilder content: @escaping (Item) -> Picture) {
        self.target = target
        self.seconds = seconds
        self.content = content
        _shown = State(initialValue: target)
    }

    var body: some View {
        TimelineView(.animation(paused: !moves)) { now in
            let way = along(now.date)
            ZStack {
                ForEach(pictures, id: \.self) { item in
                    content(item).opacity(HalfFade.light(way, leaving: item != shown))
                }
            }
        }
        .onChange(of: target) { _, next in turn(to: next) }
        .task(id: began) {
            guard moves else { return }
            try? await Task.sleep(for: .seconds(seconds * (1 - from)))
            if Task.isCancelled { return }
            leaving = nil
            moves = false
        }
    }

    private var pictures: [Item] {
        if let leaving, leaving != shown { return [leaving, shown] }
        return [shown]
    }

    /// How far the change has come at [now].
    private func along(_ now: Date) -> Double {
        guard moves else { return 1 }
        return Self.along(from, passed: now.timeIntervalSince(began) / seconds)
    }

    /// A change that starts [from] its way has that much less time; [passed] is counted in whole changes.
    nonisolated static func along(_ from: Double, passed: Double) -> Double {
        let left = 1 - from
        return left <= 0 ? 1 : from + left * Ease.softBoth(min(max(passed, 0) / left, 1))
    }

    private func turn(to next: Item) {
        guard next != shown else { return }
        let now = Date()
        let way = along(now)
        if way < 0.5, let leaving {
            // The old picture still shows: it goes on out, and the newest one follows it.
            if next == leaving {
                self.leaving = shown
                from = 1 - way
            } else {
                from = way
            }
        } else {
            leaving = shown
            from = 1 - way
        }
        shown = next
        began = now
        moves = true
    }
}

/// How far the change of screens on the TV has really come, frame by frame, so one that turns round goes on from there.
@MainActor
enum FadeNow {
    static var along = 1.0
}

/**
 * Keeps showing what [value] last was for as long as a closing motion takes after it turns nil, so a pad or a card can fade
 * out instead of vanishing. [content] gets that value and whether it is still open.
 */
struct Lingering<Value: Equatable, Shown: View>: View {
    let value: Value?
    @ViewBuilder let content: (Value, Bool) -> Shown
    @State private var kept: Value?

    var body: some View {
        ZStack {
            if let shown = value ?? kept { content(shown, value != nil) }
        }
        .onChange(of: value, initial: true) { _, now in if let now { kept = now } }
        .task(id: value == nil) {
            if value != nil { return }
            try? await Task.sleep(for: .milliseconds(Int(railMotion * 1000) + 40))
            if !Task.isCancelled { kept = nil }
        }
    }
}

/// Tells how long something that was open is still fading out: until then the page under it does nothing on Back, so a second
/// quick press never goes further than the first (397).
private struct FadingOut: ViewModifier {
    let open: Bool
    @Binding var fading: Bool

    func body(content: Content) -> some View {
        content.onChange(of: open) { before, now in fading = before && !now && !Soft.still() }
            .task(id: open) {
                guard !open, fading else { return }
                try? await Task.sleep(for: .milliseconds(Int(railMotion * 1000) + 40))
                if !Task.isCancelled { fading = false }
            }
    }
}

extension View {
    func fadingOut(_ open: Bool, _ fading: Binding<Bool>) -> some View { modifier(FadingOut(open: open, fading: fading)) }
}

/**
 * One page fading into another in the same place, both seen at once, with the side menu's length and easing. The new page
 * is first built and drawn unseen, and the fade then goes at a steady pace: the first time a page is shown its building
 * takes longer than the whole fade, which on the clock was then over in one frame.
 */
struct SteadyCrossfade<Target: Hashable, Page: View>: View {
    let target: Target
    @ViewBuilder let content: (Target) -> Page
    @State private var pages: [Target]
    @State private var light: [Target: Double]
    @State private var change: Task<Void, Never>?

    init(_ target: Target, @ViewBuilder content: @escaping (Target) -> Page) {
        self.target = target
        self.content = content
        _pages = State(initialValue: [target])
        _light = State(initialValue: [target: 1])
    }

    var body: some View {
        ZStack {
            ForEach(pages, id: \.self) { page in
                content(page)
                    .fadedWhole(max(light[page] ?? 0, barelyThere))
                    // The page on its way out takes no more keys.
                    .disabled(page != target)
            }
        }
        .onChange(of: target) { _, now in
            change?.cancel()
            change = Task { await fade(to: now) }
        }
    }

    private func fade(to now: Target) async {
        if !pages.contains(now) {
            atOnce {
                light[now] = 0
                pages.append(now)
            }
            await Frames.next(Frames.built)
            if Task.isCancelled { return }
        }
        // From where each page stands: a press back in the middle of a fade turns it round without a jump.
        await moving(Soft.still() ? nil : Soft.steady(railMotion)) {
            for page in pages { light[page] = page == now ? 1 : 0 }
        }
        if Task.isCancelled { return }
        atOnce {
            pages.removeAll { $0 != now }
            light = [now: 1]
        }
    }
}

/// Asks for focus until it is there, for a moment at most: a page or a row that has just come takes it only once it is laid out.
@MainActor
func takeFocus(_ has: () -> Bool, _ ask: () -> Void) async {
    for _ in 0..<20 {
        if has() || Task.isCancelled { return }
        ask()
        try? await Task.sleep(for: .milliseconds(50))
    }
}
