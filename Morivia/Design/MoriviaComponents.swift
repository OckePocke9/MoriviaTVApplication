import SwiftUI

/// The Morivia "M" and the name beside it, in Plus Jakarta Sans Bold.
/// The logo keeps its left-to-right order in right-to-left languages too.
struct MoriviaWordmark: View {
    var markSize: CGFloat = dp(60)
    var textSize: CGFloat
    var onThemeColour = false
    var theme: MoriviaTheme = .original
    /// The mark takes the theme's colours (the "icon follows theme" setting).
    var markFollowsTheme = false
    @Environment(AppModel.self) private var app: AppModel?

    var body: some View {
        HStack(spacing: markSize / 3) {
            mark
            Text(verbatim: "Morivia")
                .font(MoriviaFonts.font(MoriviaFonts.jakarta, size: textSize, weight: 700))
                .foregroundStyle(onThemeColour ? theme.ink : .white)
                .fixedSize()
        }
        .environment(\.layoutDirection, .leftToRight)
    }

    @ViewBuilder private var mark: some View {
        if markFollowsTheme {
            // A mark in the theme's colours glides to the next colour with the light behind it, never switching at once.
            let reduce = app?.settings.reduceMotion ?? false
            let motion: Animation? = reduce ? nil : Animation.timingCurve(0.4, 0, 0.2, 1, duration: 0.48)
            ZStack {
                MoriviaMark(size: markSize, onThemeColour: onThemeColour, theme: theme, followsTheme: true)
                    .id(theme)
                    .transition(.opacity)
            }
            .frame(width: markSize, height: markSize)
            .animation(motion, value: theme)
        } else {
            MoriviaMark(size: markSize, onThemeColour: onThemeColour, theme: theme, followsTheme: false)
        }
    }
}

/// The M symbol: in Original's colours, or white with a see-through play mark on theme-coloured screens
/// (near-black on the White theme).
struct MoriviaMark: View {
    let size: CGFloat
    var onThemeColour = false
    var theme: MoriviaTheme = .original
    var followsTheme = false

    var body: some View {
        Group {
            if followsTheme && !onThemeColour && theme != .original {
                // The white mark with its shading, coloured by the theme the way a profile's circle is.
                Rectangle().fill(theme.avatarStyle)
                    .blendMode(.multiply)
                    .background(Image("MoriviaMarkCutout").resizable().interpolation(.high))
                    .compositingGroup()
                    .mask(Image("MoriviaMarkCutout").resizable().interpolation(.high))
                    .animation(.easeInOut(duration: 0.32), value: theme)
            } else if onThemeColour {
                Image("MoriviaMarkCutout")
                    .renderingMode(theme.isLight ? .template : .original)
                    .resizable()
                    .interpolation(.high)
                    .foregroundStyle(MoriviaColors.inkDark)
            } else {
                Image("MoriviaMark").resizable().interpolation(.high)
            }
        }
        .frame(width: size, height: size)
        .accessibilityHidden(true)
    }
}
