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
            ZStack {
                MoriviaMark(size: markSize, onThemeColour: onThemeColour, theme: theme, followsTheme: true)
                    .id(theme)
                    .transition(.opacity)
            }
            .frame(width: markSize, height: markSize)
            .animation(Soft.motion(glowGlide), value: theme)
        } else {
            MoriviaMark(size: markSize, onThemeColour: onThemeColour, theme: theme, followsTheme: false)
        }
    }
}

/// The M symbol: in Original's colours, or white with a see-through play mark on theme-coloured screens
/// (near-black on the Peach theme).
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

/**
 * Lines that open and close with the side menu's motion when one comes or goes while the list is seen; a line that goes
 * stays where it was until it has closed.
 */
struct SoftLines<Item, Line: View>: View {
    let items: [Item]
    let id: (Item) -> String
    @ViewBuilder let line: (Item) -> Line

    private struct Row: Identifiable {
        let id: String
        let item: Item
    }

    var body: some View {
        let rows = items.map { Row(id: id($0), item: $0) }
        VStack(spacing: 0) {
            ForEach(rows) { row in
                line(row.item).transition(.opacity)
            }
        }
        .animation(Soft.motion(), value: rows.map(\.id))
    }
}

/**
 * Words with their numbers on one line (395). A number that changes fades over to the new one where it stands, and what
 * comes after it glides aside if the new one is wider; the words and the other numbers stand still. The line runs from the
 * side its first word is read from, as one text would.
 */
struct SoftNumbers: View {
    let numbers: [(word: String, count: Int)]
    let between: String
    let font: Font

    var body: some View {
        HStack(spacing: 0) {
            ForEach(Array(numbers.enumerated()), id: \.offset) { at, one in
                Text((at > 0 ? between : "") + one.word + "\u{00A0}")
                ZStack(alignment: .leading) {
                    Text(String(one.count)).id(one.count).transition(.opacity)
                }
                .animation(Soft.motion(), value: one.count)
            }
        }
        .font(font)
        .lineLimit(1)
        .fixedSize()
        .environment(\.layoutDirection, Self.fromRight(numbers.first?.word ?? "") ? .rightToLeft : .leftToRight)
        .accessibilityElement(children: .combine)
    }

    /// Whether [text] is read from the right: its first letter is Hebrew, Yiddish or Arabic.
    static func fromRight(_ text: String) -> Bool {
        guard let first = text.unicodeScalars.first(where: { $0.properties.isAlphabetic }) else { return false }
        return (0x0590...0x08FF).contains(first.value) || (0xFB1D...0xFDFF).contains(first.value) || (0xFE70...0xFEFF).contains(first.value)
    }
}

/// A gradient from where a line starts to where it ends, turned round where text runs from right to left.
func startToEnd(_ stops: [Gradient.Stop]) -> some View { StartToEnd(stops: stops) }

private struct StartToEnd: View {
    let stops: [Gradient.Stop]
    @Environment(\.layoutDirection) private var direction

    var body: some View {
        let turned = direction == .rightToLeft
        LinearGradient(stops: stops, startPoint: turned ? .trailing : .leading, endPoint: turned ? .leading : .trailing)
    }
}
