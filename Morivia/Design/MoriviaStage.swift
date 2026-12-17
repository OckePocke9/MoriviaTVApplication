import SwiftUI

/// The page behind the start screens: the app's dark background, lit softly from two corners by the
/// theme. Original uses its violet and cyan, every other theme its accent. A change of theme glides.
struct MoriviaStage<Content: View>: View {
    let theme: MoriviaTheme
    @ViewBuilder var content: () -> Content

    var body: some View {
        let original = theme == .original
        let strength = theme.isLight ? 0.18 : 0.40
        let high = (original ? MoriviaTheme.originalViolet : theme.accent).opacity(strength)
        let low = (original ? MoriviaTheme.originalCyan : theme.accent).opacity(strength * 0.7)
        ZStack {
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
            .animation(.easeInOut(duration: 0.32), value: theme)
            content()
        }
        .ignoresSafeArea()
    }
}

/// A short line with a segment of the theme colour sliding along it: the app is getting ready.
struct MoriviaLoadingLine: View {
    let theme: MoriviaTheme

    var body: some View {
        TimelineView(.animation) { context in
            let t = context.date.timeIntervalSinceReferenceDate
            let progress = (t.truncatingRemainder(dividingBy: 1.1)) / 1.1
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
    }
}
