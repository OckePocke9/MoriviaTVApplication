import SwiftUI
import UIKit
import CoreText

/// The design is laid out on a 960 × 540 dp screen; Apple TV has 1920 × 1080 points.
/// One design dp (and sp) is two points here, so every size in the app keeps the same proportions.
@inline(__always) func dp(_ value: CGFloat) -> CGFloat { value * 2 }

/// The fonts ship as variable fonts. This picks a weight on the font's own weight axis,
/// so Bold really is the font's bold and not a synthetic one.
enum MoriviaFonts {
    static let jakarta = "Plus Jakarta Sans"
    static let inter = "Inter"

    private static let weightAxis = 0x77676874 // 'wght'

    static func font(_ family: String, size: CGFloat, weight: Int, plain: Bool = true) -> Font {
        Font(uiFont(family, size: size, weight: weight, plain: plain))
    }

    static func uiFont(_ family: String, size: CGFloat, weight: Int, plain: Bool = true) -> UIFont {
        var attributes: [UIFontDescriptor.AttributeName: Any] = [
            .family: family,
            UIFontDescriptor.AttributeName(rawValue: kCTFontVariationAttribute as String): [weightAxis: weight],
        ]
        if plain {
            // Without contextual forms: Inter would otherwise show the x in "8x8" as a times sign.
            attributes[.featureSettings] = [[
                UIFontDescriptor.FeatureKey.type: kContextualAlternatesType,
                UIFontDescriptor.FeatureKey.selector: kContextualAlternatesOffSelector,
            ]]
        }
        let descriptor = UIFontDescriptor(fontAttributes: attributes)
        return UIFont(descriptor: descriptor, size: size)
    }
}

/// The app's text styles, in design sp turned into points.
enum MoriviaText {
    static let display = MoriviaFonts.font(MoriviaFonts.jakarta, size: dp(28), weight: 700)
    static let title = MoriviaFonts.font(MoriviaFonts.jakarta, size: dp(24), weight: 700)
    static let heading = MoriviaFonts.font(MoriviaFonts.jakarta, size: dp(18), weight: 700)
    static let rowTitle = MoriviaFonts.font(MoriviaFonts.inter, size: dp(16), weight: 600)
    static let body = MoriviaFonts.font(MoriviaFonts.inter, size: dp(14), weight: 400)
    static let small = MoriviaFonts.font(MoriviaFonts.inter, size: dp(13), weight: 400)
    static let button = MoriviaFonts.font(MoriviaFonts.inter, size: dp(16), weight: 600)

    static func jakarta(_ size: CGFloat, weight: Int = 700) -> Font {
        MoriviaFonts.font(MoriviaFonts.jakarta, size: dp(size), weight: weight)
    }
}

/// Joins short facts with dots. Each one is isolated, so "57 min" keeps its order in a right-to-left line.
func joinFacts(_ parts: [String]) -> String {
    parts.map { "\u{2068}\($0)\u{2069}" }.joined(separator: "  ·  ")
}
