import SwiftUI

/// The page behind the start screens: the app's dark background, lit softly from two corners by the
/// theme. Original uses its violet and cyan, every other theme its accent. A change of theme glides.
/// On the shared stage the page itself is see-through: the one stage behind it is lit for this page.
struct MoriviaStage<Content: View>: View {
    let theme: MoriviaTheme
    @ViewBuilder var content: () -> Content
    @Environment(\.moriviaSharedStage) private var shared

    var body: some View {
        ZStack {
            if !shared {
                MoriviaGlow(theme: theme)
            }
            content()
        }
        .ignoresSafeArea()
        .onChange(of: theme, initial: true) { _, now in
            if shared { SharedStage.shared.theme = now }
        }
    }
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
}

private struct SharedStageKey: EnvironmentKey { static let defaultValue = false }

extension EnvironmentValues {
    /// True inside screens that stand on the shared stage.
    var moriviaSharedStage: Bool {
        get { self[SharedStageKey.self] }
        set { self[SharedStageKey.self] = newValue }
    }
}

/**
 * The start screens' light: the background lit softly from the top-left and bottom-right corners by the theme.
 * Each new colour is a layer fading in over the ones before it, so moving on quickly over profiles of different
 * colours glides from whatever mix is showing, never jumping. A layer fully in hides those under it, which then go.
 */
struct MoriviaGlow: View {
    let theme: MoriviaTheme
    @Environment(AppModel.self) private var app: AppModel?
    @State private var layers: [GlowLayer]
    @State private var serial = 0

    /// How long the light takes to glide to another colour: a little longer than the focus moves, so it feels soft.
    private static let glideTime = 0.48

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
        let reduce = app?.settings.reduceMotion ?? false
        let motion: Animation? = reduce ? nil : Animation.timingCurve(0.4, 0, 0.2, 1, duration: Self.glideTime)
        withAnimation(motion) {
            layers.append(GlowLayer(id: id, theme: now))
        }
        Task { @MainActor in
            try? await Task.sleep(for: .milliseconds(Int(Self.glideTime * 1000) + 40))
            // Fully in: the layers under it are hidden, so they go without a fade.
            guard let index = layers.firstIndex(where: { $0.id == id }), index > 0 else { return }
            var quiet = Transaction()
            quiet.disablesAnimations = true
            withTransaction(quiet) { layers.removeSubrange(0..<index) }
        }
    }
}

struct GlowLayer: Identifiable, Equatable {
    let id: Int
    let theme: MoriviaTheme
}

/// One colour of the light, over the background.
private struct GlowPicture: View {
    let theme: MoriviaTheme

    var body: some View {
        let original = theme == .original
        let strength = theme.isLight ? 0.18 : 0.40
        let high = (original ? MoriviaTheme.originalViolet : theme.accent).opacity(strength)
        let low = (original ? MoriviaTheme.originalCyan : theme.accent).opacity(strength * 0.7)
        GeometryReader { geo in
            let w = geo.size.width, h = geo.size.height
            ZStack {
                MoriviaColors.background
                RadialGradient(colors: [high, .clear],
                               center: UnitPoint(x: 0.10, y: -0.12),
                               startRadius: 0, endRadius: w * 0.68)
                RadialGradient(colors: [low, .clear],
                               center: UnitPoint(x: 0.94, y: 1.12),
                               startRadius: 0, endRadius: w * 0.58)
            }
            .frame(width: w, height: h)
        }
        // Drawn as one flat picture, so fading it costs no more than fading an image.
        .drawingGroup()
    }
}


/// A short line with a segment of the theme colour sliding along it: the app is getting ready.
struct MoriviaLoadingLine: View {
    let theme: MoriviaTheme
    @State private var started: TimeInterval = 0

    var body: some View {
        TimelineView(.animation) { _ in
            // Each step of the sweep redraws the line and nothing else; where it is comes from `LoadingSweep`.
            let progress = LoadingSweep.shared.at(ProcessInfo.processInfo.systemUptime)
            Canvas { ctx, size in
                let corner = size.height / 2
                let track = Path(roundedRect: CGRect(origin: .zero, size: size), cornerRadius: corner)
                ctx.fill(track, with: .color(MoriviaColors.glassButton))
                let segment = size.width * 0.38
                let x = -segment + progress * (size.width + segment)
                ctx.clip(to: track)
                let bar = Path(roundedRect: CGRect(x: x, y: 0, width: segment, height: size.height), cornerRadius: corner)
                if theme == .original {
                    ctx.fill(bar, with: .linearGradient(
                        Gradient(colors: [MoriviaTheme.originalViolet, MoriviaTheme.originalBlue, MoriviaTheme.originalCyan]),
                        startPoint: CGPoint(x: x, y: 0), endPoint: CGPoint(x: x + segment, y: size.height)))
                } else {
                    ctx.fill(bar, with: .color(theme.accent))
                }
            }
        }
        .frame(width: dp(168), height: dp(4))
        .onAppear {
            started = ProcessInfo.processInfo.systemUptime
            LoadingSweep.shared.begin(started)
        }
        .onDisappear { LoadingSweep.shared.end(started) }
    }
}
