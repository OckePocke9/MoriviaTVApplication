import SwiftUI

/// The page behind the start screens: the app's dark background, lit softly from two corners by the
/// theme. Original uses its violet and cyan, every other theme its accent. A change of theme glides.
/// On the shared stage the page itself is see-through: the one stage behind it is lit for this page.
struct MoriviaStage<Content: View>: View {
    let theme: MoriviaTheme
    @ViewBuilder var content: () -> Content
    @Environment(\.moriviaStagePage) private var page
    @Environment(AppModel.self) private var app

    var body: some View {
        ZStack {
            if page == nil {
                MoriviaGlow(theme: theme)
            }
            content()
        }
        .ignoresSafeArea()
        // The one stage behind every start screen is lit for this page; the page itself is see-through. Only the page being
        // opened sets the colour: the page fading out under it keeps its own until it is gone, and setting the stage then
        // turned the light back to the old colour halfway through the loading screen.
        .onChange(of: StageAsk(theme: theme, open: page != nil && app.screen == page), initial: true) { _, now in
            if now.open { SharedStage.shared.theme = now.theme }
        }
    }
}

private struct StageAsk: Equatable {
    let theme: MoriviaTheme
    let open: Bool
}

/**
 * The stage shared by the loading screen, Who's watching and the profile editor: drawn once behind them, so going
 * from one to the next the light stays and only glides to the new page's colour, without fading out and in again.
 */
@MainActor @Observable
final class SharedStage {
    static let shared = SharedStage()

    /// The colour the page on the stage asks for; nil until one has.
    var theme: MoriviaTheme?
    /// True once Home's big picture is on screen: until then the stage stays lit under Home, never black.
    var homePicture = false
    /**
     * Set when a profile is chosen on Who's watching, or the app goes straight into Home: the way into Home then waits,
     * under the stage page, for Home's big picture.
     */
    @ObservationIgnored var awaitHomePicture = false
}

private struct StagePageKey: EnvironmentKey { static let defaultValue: Screen? = nil }
private struct ThemeGlideKey: EnvironmentKey { static let defaultValue = false }

extension EnvironmentValues {
    /// The screen (loading, Who's watching or the profile editor) that stands on the [SharedStage]; nil elsewhere.
    var moriviaStagePage: Screen? {
        get { self[StagePageKey.self] }
        set { self[StagePageKey.self] = newValue }
    }
    /// True on a page whose theme colours glide with the light (387: the profile editor); elsewhere they change at once.
    var moriviaThemeGlide: Bool {
        get { self[ThemeGlideKey.self] }
        set { self[ThemeGlideKey.self] = newValue }
    }
}

/// How long the light takes to glide to another colour: a little longer than the focus moves, so it feels soft.
let glowGlide = 0.48

/**
 * What changes with the theme on a page whose colours glide with the light: a theme or a picture chosen there changes
 * everything in this one movement, so nothing follows later. Elsewhere the colour is the theme's at once.
 */
struct ThemeGlide<Value: Equatable>: ViewModifier {
    let value: Value
    @Environment(\.moriviaThemeGlide) private var glides

    func body(content: Content) -> some View { content.animation(glides ? Soft.motion(glowGlide) : nil, value: value) }
}

/**
 * The start screens' light: the background lit softly from the top-left and bottom-right corners by the theme.
 * Each new colour is a layer fading in over the ones before it, so moving on quickly over profiles of different
 * colours glides from whatever mix is showing, never jumping. A layer fully in hides those under it, which then go.
 */
struct MoriviaGlow: View {
    let theme: MoriviaTheme
    @State private var layers: [GlowLayer]
    @State private var serial = 0

    init(theme: MoriviaTheme) {
        self.theme = theme
        _layers = State(initialValue: [GlowLayer(id: 0, theme: theme)])
    }

    var body: some View {
        ZStack {
            ForEach(layers) { layer in
                GlowPicture(theme: layer.theme)
                    .transition(.opacity)
            }
        }
        .ignoresSafeArea()
        .allowsHitTesting(false)
        .onChange(of: theme) { _, now in glide(to: now) }
    }

    @MainActor private func glide(to now: MoriviaTheme) {
        guard let top = layers.last, top.theme != now else { return }
        serial += 1
        let id = serial
        withAnimation(Soft.motion(glowGlide)) {
            layers.append(GlowLayer(id: id, theme: now))
        }
        Task { @MainActor in
            try? await Task.sleep(for: .milliseconds(Int(glowGlide * 1000) + 40))
            // Fully in: the layers under it are hidden, so they go without a fade.
            guard let index = layers.firstIndex(where: { $0.id == id }), index > 0 else { return }
            atOnce { layers.removeSubrange(0..<index) }
        }
    }
}

struct GlowLayer: Identifiable, Equatable {
    let id: Int
    let theme: MoriviaTheme
}

/// One colour of the light, over the background: painted once, small, and kept; the soft light hides it.
private struct GlowPicture: View {
    let theme: MoriviaTheme

    var body: some View {
        Image(uiImage: GlowPictures.of(theme))
            .resizable()
            .interpolation(.medium)
            .ignoresSafeArea()
    }
}

/// The light of each theme, painted a quarter of the screen's size.
@MainActor
enum GlowPictures {
    private static var kept: [MoriviaTheme: UIImage] = [:]

    static func of(_ theme: MoriviaTheme) -> UIImage {
        if let picture = kept[theme] { return picture }
        let picture = paint(theme)
        kept[theme] = picture
        return picture
    }

    /// Paints the light of every colour the next pages use away from the screen's thread, so the first frame that shows one
    /// does not paint it itself.
    static func warm(_ themes: [MoriviaTheme]) {
        let missing = Set(themes + [.original]).filter { kept[$0] == nil }
        Task.detached(priority: .userInitiated) {
            for theme in missing {
                let picture = paint(theme)
                await MainActor.run { if kept[theme] == nil { kept[theme] = picture } }
            }
        }
    }

    nonisolated private static func paint(_ theme: MoriviaTheme) -> UIImage {
        let size = CGSize(width: 480, height: 270)
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = true
        let strength: CGFloat = 0.40
        let high = UIColor(theme == .original ? MoriviaTheme.originalViolet : theme.accent)
        let low = UIColor(theme == .original ? MoriviaTheme.originalCyan : theme.accent)
        return UIGraphicsImageRenderer(size: size, format: format).image { drawn in
            let ctx = drawn.cgContext
            ctx.setFillColor(UIColor(MoriviaColors.background).cgColor)
            ctx.fill(CGRect(origin: .zero, size: size))
            func light(_ color: UIColor, _ alpha: CGFloat, _ center: CGPoint, _ radius: CGFloat) {
                let colors = [color.withAlphaComponent(alpha).cgColor, color.withAlphaComponent(0).cgColor] as CFArray
                guard let shade = CGGradient(colorsSpace: CGColorSpaceCreateDeviceRGB(), colors: colors, locations: [0, 1]) else { return }
                ctx.drawRadialGradient(shade, startCenter: center, startRadius: 0, endCenter: center, endRadius: radius, options: [])
            }
            light(high, strength, CGPoint(x: size.width * 0.10, y: -size.height * 0.12), size.width * 0.68)
            light(low, strength * 0.7, CGPoint(x: size.width * 0.94, y: size.height * 1.12), size.width * 0.58)
        }
    }
}

/**
 * A short line with a segment of the theme colour sliding along it: the app is getting ready.
 *
 * The segment is slid by the TV's graphics side (Core Animation), not by the app: it moves on every frame even while the app
 * is busy building the next page. The sliding piece is only a mask that the colour is laid into, so a gradient theme keeps
 * its colours still along the line. The run to the end, once the next page is ready ([LoadingSweep.finish]), is slid there too.
 */
struct MoriviaLoadingLine: View {
    let theme: MoriviaTheme

    var body: some View {
        ZStack {
            Capsule().fill(MoriviaColors.glassButton)
            Rectangle().fill(theme.swatch).mask { LoadingSegment() }
        }
        .frame(width: LoadingSegmentView.line, height: LoadingSegmentView.thick)
        .clipped()
        .environment(\.layoutDirection, .leftToRight)
        .accessibilityHidden(true)
    }
}

private struct LoadingSegment: UIViewRepresentable {
    func makeUIView(context: Context) -> LoadingSegmentView { LoadingSegmentView() }
    func updateUIView(_ view: LoadingSegmentView, context: Context) {}
}

/// The segment itself, 38 % of the line with round ends.
@MainActor
final class LoadingSegmentView: UIView {
    static let line = dp(168)
    static let thick = dp(4)
    static let segment = line * 0.38
    /// The way it goes: from just before the line to just past its end.
    static let travel = line + segment

    private let piece = CALayer()

    init() {
        super.init(frame: CGRect(x: 0, y: 0, width: Self.line, height: Self.thick))
        isUserInteractionEnabled = false
        clipsToBounds = true
        piece.frame = CGRect(x: -Self.segment, y: 0, width: Self.segment, height: Self.thick)
        piece.cornerRadius = Self.thick / 2
        piece.backgroundColor = UIColor.white.cgColor
        layer.addSublayer(piece)
    }

    required init?(coder: NSCoder) { nil }

    override func didMoveToWindow() {
        super.didMoveToWindow()
        if window != nil { LoadingSweep.shared.begin(self) } else { LoadingSweep.shared.end(self) }
    }

    /// Sweeps over and over from [start].
    func sweep(from start: TimeInterval) {
        let slide = CABasicAnimation(keyPath: "transform.translation.x")
        slide.fromValue = 0
        slide.toValue = Self.travel
        slide.duration = LoadingSweep.sweep
        slide.timingFunction = CAMediaTimingFunction(controlPoints: 0.4, 0, 0.2, 1)
        slide.repeatCount = .infinity
        run(slide, from: start)
    }

    /// Runs to the end of the line and off it from [start], from [place] and at the speed it has there ([push]).
    func out(from start: TimeInterval, place: Double, push: Double) {
        let run = CAKeyframeAnimation(keyPath: "transform.translation.x")
        run.values = (0...30).map { Double(Self.travel) * LoadingRun.at(Double($0) / 30, place, push) }
        run.calculationMode = .linear
        run.duration = LoadingRun.seconds
        self.run(run, from: start)
    }

    private func run(_ motion: CAAnimation, from start: TimeInterval) {
        motion.beginTime = piece.convertTime(start, from: nil)
        motion.fillMode = .both
        motion.isRemovedOnCompletion = false
        // One key for both: the run takes the slide's place where that is.
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        piece.add(motion, forKey: "segment")
        CATransaction.commit()
    }

    /// Keeps sweeping until [start], when [out] takes over.
    func outLater(from start: TimeInterval, place: Double, push: Double) async {
        let wait = start - CACurrentMediaTime()
        if wait > 0 { try? await Task.sleep(for: .milliseconds(Int(wait * 1000))) }
        out(from: start, place: place, push: push)
    }
}

/// The run to the end of the line (388), in shares of [seconds].
enum LoadingRun {
    /// The longest the sweep under way takes to reach the end once the next page is ready (383).
    static let seconds = 0.45
    /// The fastest it may leave at, in lines over the run time.
    static let fastest = 0.84

    /**
     * Where the segment is at [s] (0 to 1 of the run time): from [place], leaving at [push] and easing to rest one line
     * further on. Past 1 it is off the end, out of sight.
     */
    static func at(_ s: Double, _ place: Double, _ push: Double) -> Double {
        let p = place + (3 * s * s - 2 * s * s * s) + push * (s - 2 * s * s + s * s * s)
        return min(max(p, place), 1)
    }

    /// The share of the run time after which it has taken the segment off the line.
    static func leaves(_ place: Double, _ push: Double) -> Double {
        if place >= 1 { return 0 }
        var low = 0.0, high = 1.0
        for _ in 0..<30 {
            let middle = (low + high) / 2
            if at(middle, place, push) >= 1 { high = middle } else { low = middle }
        }
        return high
    }

    /// How fast the slide moves at [u] (0 to 1 of a sweep), in lines over the run time.
    static func push(_ u: Double, sweep: Double) -> Double {
        let e = 0.002
        let from = max(u - e, 0), to = min(u + e, 1)
        return min(max((Ease.softBoth(to) - Ease.softBoth(from)) / (to - from) / sweep * seconds, 0), fastest)
    }
}

/**
 * The loading line's sweep, counted from when it started. The app never leaves the loading screen with the segment
 * half-way: once the next page is ready the sweep under way runs on to the end of the line, faster, from where the segment
 * is and at the speed it has ([finish]), and after that the line stays empty while the loading screen fades out.
 */
@MainActor
final class LoadingSweep {
    static let shared = LoadingSweep()
    nonisolated static let sweep = 1.5
    /// The least time between the start of the fade and the segment leaving the line (388).
    private static let rollOver = 0.12

    private weak var line: LoadingSegmentView?
    private var startedAt: TimeInterval = 0
    /// When the segment runs to its end, once that is planned, and when it is off the line.
    private var finishFrom: TimeInterval = 0
    private var finishEnd: TimeInterval = 0
    private var later: Task<Void, Never>?

    func begin(_ shown: LoadingSegmentView) {
        line = shown
        sweepAgain()
    }

    func end(_ gone: LoadingSegmentView) {
        guard line === gone else { return }
        line = nil
        startedAt = 0
        later?.cancel()
    }

    private func sweepAgain() {
        later?.cancel()
        startedAt = CACurrentMediaTime()
        finishFrom = 0
        line?.sweep(from: startedAt)
    }

    /**
     * The next page is ready (383: the bar always runs to its end): the segment slides on off the end of the line and this
     * waits until it is gone. With [lead] (387) this returns that long before, so the loading screen starts to fade while the
     * segment still runs and the line runs on into the page after it.
     */
    func finish(lead: TimeInterval = 0) async {
        guard startedAt != 0, let line else { return }
        if finishFrom == 0 {
            let now = CACurrentMediaTime()
            let along = max(0, now - startedAt).truncatingRemainder(dividingBy: Self.sweep)
            let rest = Self.sweep - along
            if lead > 0 && rest < lead + Self.rollOver {
                // The segment is about to leave the line (388): were it run out now it would be gone before the fade shows, and
                // the line would stand empty. It slides on off the end as it does, and the next sweep that comes in behind it
                // runs to the end into the fade.
                plan(from: now + rest, place: 0, push: 0)
                later = Task { await line.outLater(from: finishFrom, place: 0, push: 0) }
            } else {
                let u = along / Self.sweep
                let place = Ease.softBoth(u), push = LoadingRun.push(u, sweep: Self.sweep)
                plan(from: now, place: place, push: push)
                line.out(from: now, place: place, push: push)
            }
        }
        let wait = finishEnd - CACurrentMediaTime() - lead
        if wait > 0 { try? await Task.sleep(for: .milliseconds(Int((wait * 1000).rounded(.up)))) }
        // And one frame more, so the empty line is on screen before the next page is built.
        if lead == 0 { await Frames.next() }
    }

    private func plan(from: TimeInterval, place: Double, push: Double) {
        finishFrom = from
        finishEnd = from + LoadingRun.leaves(place, push) * LoadingRun.seconds
    }

    /**
     * The page after the loading screen has been built under the empty line: the line sweeps again from the start while that
     * page waits to be shown, so it never stands still and grey (387). Nothing when the line is still sweeping.
     */
    func resume() {
        if startedAt != 0 && finishFrom != 0 { sweepAgain() }
    }
}
