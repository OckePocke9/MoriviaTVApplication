import SwiftUI
import UIKit
import CoreText

/// The design is laid out on a 960 × 540 dp screen; Apple TV has 1920 × 1080 points.
/// One design dp (and sp) is two points here, so every size in the app keeps the same proportions.
@inline(__always) func dp(_ value: CGFloat) -> CGFloat { value * 2 }

/**
 * How the app's text looks: the profile's typeface (Morivia's own pair, Plus Jakarta Sans everywhere, or the device's) and
 * size. Text reads it, so a change redraws the app. It follows the profile's settings, except while Who's watching or the
 * loading screen is up (384): the next profile's settings are read then, and their text would grow or change typeface before
 * it fades. The page after them takes the new look.
 */
@MainActor @Observable
final class TextLook {
    static let shared = TextLook()

    private(set) var choice = "morivia"
    private(set) var scale: CGFloat = 1

    /// "Large text" in Appearance. It scales the type only; cards and spacing keep their size.
    static let large: CGFloat = 1.18
    /// The most of the TV's own text size that counts (395).
    static let systemMost: CGFloat = 1.15

    func take(choice: String, large: Bool) {
        let own = min(max(UIFontMetrics.default.scaledValue(for: 100) / 100, 1), Self.systemMost)
        let scale = own * (large ? Self.large : 1)
        if self.choice != choice { self.choice = choice }
        if self.scale != scale { self.scale = scale }
    }
}

/// The fonts ship as variable fonts. This picks a weight on the font's own weight axis,
/// so Bold really is the font's bold and not a synthetic one.
@MainActor
enum MoriviaFonts {
    /// The wordmark and headings; the device's own typeface when the viewer chose it.
    static let jakarta = "Plus Jakarta Sans"
    /// Body text, buttons and labels; Plus Jakarta Sans or the device's typeface when the viewer chose one.
    static let inter = "Inter"

    private static let weightAxis = 0x77676874 // 'wght'
    private static var kept: [String: UIFont] = [:]

    static func font(_ family: String, size: CGFloat, weight: Int, plain: Bool = true) -> Font {
        Font(uiFont(family, size: size, weight: weight, plain: plain))
    }

    /// [family] at [size] as the viewer chose the app's text to look.
    static func uiFont(_ family: String, size: CGFloat, weight: Int, plain: Bool = true) -> UIFont {
        let look = TextLook.shared
        let shown = look.choice == "device" ? "" : look.choice == "jakarta" ? jakarta : family
        let points = size * look.scale
        let key = "\(shown)|\(points)|\(weight)|\(plain)"
        if let font = kept[key] { return font }
        let made = make(shown, points, weight, plain)
        kept[key] = made
        return made
    }

    private static func make(_ family: String, _ size: CGFloat, _ weight: Int, _ plain: Bool) -> UIFont {
        if family.isEmpty { return .systemFont(ofSize: size, weight: weight >= 800 ? .heavy : weight >= 700 ? .bold : weight >= 600 ? .semibold : weight >= 500 ? .medium : .regular) }
        var attributes: [UIFontDescriptor.AttributeName: Any] = [
            .family: family,
            UIFontDescriptor.AttributeName(rawValue: kCTFontVariationAttribute as String): [weightAxis: weight],
        ]
        if plain {
            // Without contextual forms: Inter would otherwise show the x in "8x8" as a times sign. No joined letters either:
            // "fi" as one sign hides the dot of the i.
            let off = [(kContextualAlternatesType, kContextualAlternatesOffSelector), (kLigaturesType, kCommonLigaturesOffSelector),
                       (kLigaturesType, kContextualLigaturesOffSelector)]
            attributes[.featureSettings] = off.map { [UIFontDescriptor.FeatureKey.type: $0.0, UIFontDescriptor.FeatureKey.selector: $0.1] }
        }
        return UIFont(descriptor: UIFontDescriptor(fontAttributes: attributes), size: size)
    }

    /// Reads the app's typefaces in every weight it uses ahead, so the first screens' text does not load them while the
    /// loading line moves.
    static func warm() {
        for weight in [600, 700, 800] { _ = uiFont(jakarta, size: dp(18), weight: weight) }
        for weight in [400, 500, 600, 700] { _ = uiFont(inter, size: dp(14), weight: weight) }
    }
}

/// The app's text styles, in design sp turned into points.
@MainActor
enum MoriviaText {
    static var display: Font { jakarta(28) }
    static var title: Font { jakarta(24) }
    static var heading: Font { jakarta(18) }
    static var rowTitle: Font { inter(16, weight: 600) }
    static var body: Font { inter(14) }
    static var small: Font { inter(13) }
    static var button: Font { inter(16, weight: 600) }

    static func jakarta(_ size: CGFloat, weight: Int = 700) -> Font {
        MoriviaFonts.font(MoriviaFonts.jakarta, size: dp(size), weight: weight)
    }

    static func inter(_ size: CGFloat, weight: Int = 400) -> Font {
        MoriviaFonts.font(MoriviaFonts.inter, size: dp(size), weight: weight)
    }
}

/// Joins short facts with dots. Each one is isolated, so "57 min" keeps its order in a right-to-left line.
func joinFacts(_ parts: [String]) -> String {
    parts.map { "\u{2068}\($0)\u{2069}" }.joined(separator: "  ·  ")
}

/// A name somebody chose, set apart from the words and the page around it (395): it reads in the direction of its own first
/// letter, a Hebrew name in an English app as well as an English one in a Yiddish app. Where it stands does not change.
func ownDirection(_ name: String) -> String { name.trimmed.isEmpty ? name : "\u{2068}\(name)\u{2069}" }

extension View {
    /// Text on one line that gets smaller, down to [smallest] sp of its own [size], only where it does not fit (395).
    func fitText(_ smallest: CGFloat, of size: CGFloat) -> some View { lineLimit(1).minimumScaleFactor(smallest / size) }
}

/// How wide [text] is on one line in [font].
func textWidth(_ text: String, _ font: UIFont) -> CGFloat { (text as NSString).size(withAttributes: [.font: font]).width.rounded(.up) }

/// How many lines [text] takes in [font] at [width].
@MainActor
func textLines(_ text: String, _ font: UIFont, width: CGFloat) -> Int {
    let room = CGSize(width: width, height: .greatestFiniteMagnitude)
    let size = (text as NSString).boundingRect(with: room, options: [.usesLineFragmentOrigin, .usesFontLeading], attributes: [.font: font], context: nil)
    return max(1, Int((size.height / font.lineHeight).rounded()))
}
