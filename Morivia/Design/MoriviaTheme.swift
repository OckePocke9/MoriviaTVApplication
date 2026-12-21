import SwiftUI

/// Morivia's 20 themes. Original is the default; the rest are named "Morivia <name>".
/// Same keys and colours on every Morivia TV, so profiles sync between them.
enum MoriviaTheme: String, CaseIterable, Identifiable {
    case amber, aqua, bronze, coral, crimson, emerald, gold, indigo, lavender, lime,
         magenta, mint, ocean, original, purple, rose, sky, slate, teal, white

    var id: String { rawValue }
    var key: String { rawValue }

    var label: String {
        switch self {
        case .amber: "Amber"
        case .aqua: "Aqua"
        case .bronze: "Bronze"
        case .coral: "Coral"
        case .crimson: "Crimson"
        case .emerald: "Emerald"
        case .gold: "Gold"
        case .indigo: "Indigo"
        case .lavender: "Lavender"
        case .lime: "Lime"
        case .magenta: "Magenta"
        case .mint: "Mint"
        case .ocean: "Ocean"
        case .original: "Original"
        case .purple: "Purple"
        case .rose: "Rose"
        case .sky: "Sky"
        case .slate: "Slate"
        case .teal: "Teal"
        case .white: "White"
        }
    }

    /// The accent as 0xRRGGBB, as the account stores a profile colour.
    var accentHex: UInt32 {
        switch self {
        case .amber: 0xF28A1A
        case .aqua: 0x16C5E0
        case .bronze: 0xB8763A
        case .coral: 0xFF6B5A
        case .crimson: 0xDC2342
        case .emerald: 0x12A15E
        case .gold: 0xE8A91C
        case .indigo: 0x4F57D8
        case .lavender: 0x9D7CF4
        case .lime: 0x7CC41A
        case .magenta: 0xCC2FD6
        case .mint: 0x22D37C
        case .ocean: 0x1A6FD8
        case .original: 0x2F5BF0
        case .purple: 0x7536E8
        case .rose: 0xE83E7A
        case .sky: 0x2E9BF0
        case .slate: 0x6B7A90
        case .teal: 0x0FA597
        case .white: 0xF3F5F7
        }
    }

    var accent: Color { Color(hex: accentHex) }

    /// The colour name in the app language, e.g. "Amber".
    var localName: String { L("theme_\(rawValue)") }

    /// The full theme name in the app language, e.g. "Morivia Amber".
    var displayName: String { L("theme_display_name", localName) }

    /// The White theme is light, so text and the M on its screens are near-black.
    var isLight: Bool { self == .white }

    /// Text colour on a full-screen theme backdrop.
    var ink: Color { isLight ? MoriviaColors.inkDark : .white }

    static let originalViolet = Color(hex: 0x8A1CF8)
    static let originalBlue = Color(hex: 0x2F5BF0)
    static let originalCyan = Color(hex: 0x00D0FA)

    /// Full-screen backdrop for the loading screen and Who's watching.
    var backdrop: AnyShapeStyle {
        if self == .original {
            AnyShapeStyle(LinearGradient(
                stops: [
                    .init(color: Self.originalViolet, location: 0),
                    .init(color: Self.originalViolet, location: 0.2),
                    .init(color: Self.originalBlue, location: 0.5),
                    .init(color: Self.originalCyan, location: 0.8),
                    .init(color: Self.originalCyan, location: 1),
                ],
                startPoint: .leading, endPoint: .trailing))
        } else {
            AnyShapeStyle(accent)
        }
    }

    /// Profile picture fill: darker at the top left, lighter at the bottom right.
    var avatarStyle: AnyShapeStyle {
        if self == .original {
            AnyShapeStyle(LinearGradient(colors: [Self.originalViolet, Self.originalBlue, Self.originalCyan],
                                         startPoint: .topLeading, endPoint: .bottomTrailing))
        } else {
            AnyShapeStyle(LinearGradient(colors: [accent.blend(with: .black, by: 0.28), accent.blend(with: .white, by: 0.28)],
                                         startPoint: .topLeading, endPoint: .bottomTrailing))
        }
    }

    /// A single fill that stands for the theme (swatches, rings, selected tabs).
    var swatch: AnyShapeStyle {
        if self == .original {
            AnyShapeStyle(LinearGradient(colors: [Self.originalViolet, Self.originalBlue, Self.originalCyan],
                                         startPoint: .topLeading, endPoint: .bottomTrailing))
        } else {
            AnyShapeStyle(accent)
        }
    }

    static func fromKey(_ key: String?) -> MoriviaTheme {
        key.flatMap(MoriviaTheme.init(rawValue:)) ?? .original
    }
}

enum MoriviaColors {
    static let background = Color(hex: 0x0E0E11)
    static let dialog = Color(hex: 0x1A1A1D)
    static let inkDark = Color(hex: 0x121317)
    static let glassRest = Color.white.opacity(0.06)
    static let glassFocus = Color.white.opacity(0.15)
    static let glassButton = Color.white.opacity(0.12)
    static let textSecondary = Color.white.opacity(0.62)
    static let textTertiary = Color.white.opacity(0.45)
}

/// Page and card colours: neutral dark grey and glass, or pure black when the profile chooses it.
struct MoriviaSurfaces: Equatable {
    var background: Color
    var cardRest: Color
    /// AMOLED black is on (black background or black cards).
    var black = false

    /// Dialogs, menus and panels: pure black with AMOLED black on, dark grey off.
    var dialog: Color { black ? .black : MoriviaColors.dialog }
    /// A faint edge that keeps a black card apart from a black page; none otherwise.
    var edge: Color { black ? Color.white.opacity(0.12) : .clear }

    static func of(blackBackground: Bool, blackCards: Bool) -> MoriviaSurfaces {
        MoriviaSurfaces(background: blackBackground ? .black : MoriviaColors.background,
                        cardRest: blackCards ? .black : MoriviaColors.glassRest,
                        black: blackBackground || blackCards)
    }
}

private struct ThemeKey: EnvironmentKey { static let defaultValue = MoriviaTheme.original }
private struct SurfacesKey: EnvironmentKey { static let defaultValue = MoriviaSurfaces.of(blackBackground: false, blackCards: false) }

extension EnvironmentValues {
    /// The theme of the profile in use; screens read their accent colour from here.
    var moriviaTheme: MoriviaTheme {
        get { self[ThemeKey.self] }
        set { self[ThemeKey.self] = newValue }
    }
    var moriviaSurfaces: MoriviaSurfaces {
        get { self[SurfacesKey.self] }
        set { self[SurfacesKey.self] = newValue }
    }
}

extension Color {
    init(hex: UInt32, alpha: Double = 1) {
        self.init(.sRGB,
                  red: Double((hex >> 16) & 0xFF) / 255,
                  green: Double((hex >> 8) & 0xFF) / 255,
                  blue: Double(hex & 0xFF) / 255,
                  opacity: alpha)
    }

    /// Blend towards another colour, like Compose's lerp. Works on tvOS 17.
    func blend(with other: Color, by fraction: Double) -> Color {
        let a = UIColor(self), b = UIColor(other)
        var (r1, g1, b1, a1): (CGFloat, CGFloat, CGFloat, CGFloat) = (0, 0, 0, 0)
        var (r2, g2, b2, a2): (CGFloat, CGFloat, CGFloat, CGFloat) = (0, 0, 0, 0)
        a.getRed(&r1, green: &g1, blue: &b1, alpha: &a1)
        b.getRed(&r2, green: &g2, blue: &b2, alpha: &a2)
        let f = CGFloat(fraction)
        return Color(.sRGB, red: r1 + (r2 - r1) * f, green: g1 + (g2 - g1) * f,
                     blue: b1 + (b2 - b1) * f, opacity: a1 + (a2 - a1) * f)
    }
}
