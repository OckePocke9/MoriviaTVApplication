import SwiftUI

/// An icon as a path on a 24 × 24 grid: a line drawn with a 2-unit round stroke, or a solid shape.
struct MoriviaGlyph {
    let path: Path
    var solid = false
    /// Points the other way where the app is read from right to left.
    var mirrored = false

    init(_ d: String, solid: Bool = false, mirrored: Bool = false) {
        path = SvgPath.read(d)
        self.solid = solid
        self.mirrored = mirrored
    }
}

/// Draws a glyph in the colour of the text around it, as large as the room it is given.
struct MoriviaIcon: View {
    let glyph: MoriviaGlyph
    var size: CGFloat = dp(24)

    init(_ glyph: MoriviaGlyph, size: CGFloat = dp(24)) {
        self.glyph = glyph
        self.size = size
    }

    var body: some View {
        let scale = size / 24
        let shape = glyph.path.applying(CGAffineTransform(scaleX: scale, y: scale))
        Group {
            if glyph.solid { shape.fill(style: FillStyle(eoFill: false)) }
            else { shape.stroke(style: StrokeStyle(lineWidth: 2 * scale, lineCap: .round, lineJoin: .round)) }
        }
        .frame(width: size, height: size)
        .flipsForRightToLeftLayoutDirection(glyph.mirrored)
        .accessibilityHidden(true)
    }
}

/// Morivia's own line icons, drawn on a 24 × 24 grid with a 2-unit round stroke.
enum MoriviaIcons {
    static let home = MoriviaGlyph("M4,10.5L12,4L20,10.5M6,9V20H10V14.5H14V20H18V9")
    static let search = MoriviaGlyph("M16.5,10.5A6,6 0 1 1 4.5,10.5A6,6 0 1 1 16.5,10.5ZM15,15L20,20")
    static let mic = MoriviaGlyph("M9,6A3,3 0 0 1 15,6V11A3,3 0 0 1 9,11ZM5.5,11A6.5,6.5 0 0 0 18.5,11M12,17.5V21")
    static let check = MoriviaGlyph("M5,12.5L10,17.5L19,7")
    static let chevronDown = MoriviaGlyph("M6,9.5L12,15.5L18,9.5")
    static let people = MoriviaGlyph("M12.5,8.5A3.5,3.5 0 1 1 5.5,8.5A3.5,3.5 0 1 1 12.5,8.5ZM3,20A6,6 0 0 1 15,20M16,5.2A3.5,3.5 0 0 1 16,11.8M17.5,14.5A6,6 0 0 1 21,20")
    static let play = MoriviaGlyph("M8,5.5L18.5,12L8,18.5Z")
    static let pause = MoriviaGlyph("M9,5.5V18.5M15,5.5V18.5")
    static let next = MoriviaGlyph("M6,5.5L15,12L6,18.5ZM18.5,5.5V18.5")
    static let subtitles = MoriviaGlyph("M5,5H19A2,2 0 0 1 21,7V17A2,2 0 0 1 19,19H5A2,2 0 0 1 3,17V7A2,2 0 0 1 5,5ZM7,12.5H10M13,12.5H17M7,15.5H13M16,15.5H17")
    static let audio = MoriviaGlyph("M4,9.5H7.5L12,5.5V18.5L7.5,14.5H4ZM15.5,9A4,4 0 0 1 15.5,15M18,6.5A7.5,7.5 0 0 1 18,17.5")
    static let speed = MoriviaGlyph("M4.5,17A8.5,8.5 0 1 1 19.5,17M12,14L16,9.5M13,14A1,1 0 1 1 11,14A1,1 0 1 1 13,14Z")
    static let chapters = MoriviaGlyph("M6,4H18V20L12,16L6,20Z")
    static let aspect = MoriviaGlyph("M3.5,9V5.5H7.5M16.5,5.5H20.5V9M20.5,15V18.5H16.5M7.5,18.5H3.5V15")
    static let sources = MoriviaGlyph("M12,4L20.5,8.5L12,13L3.5,8.5ZM3.5,12.5L12,17L20.5,12.5M3.5,16L12,20.5L20.5,16")
    static let episodes = MoriviaGlyph("M4,6H5M9,6H20M4,12H5M9,12H20M4,18H5M9,18H20")
    static let discover = MoriviaGlyph("M21,12A9,9 0 1 1 3,12A9,9 0 1 1 21,12ZM15.5,8.5L13.4,13.4L8.5,15.5L10.6,10.6Z")
    static let movies = MoriviaGlyph("M5,5H19V19H5ZM9,5V19M15,5V19M5,9.5H9M5,14.5H9M15,9.5H19M15,14.5H19")
    static let series = MoriviaGlyph("M4,8H20V19H4ZM8.5,3.5L12,8L15.5,3.5")
    static let live = MoriviaGlyph("M3.5,6H20.5V17.5H3.5ZM9,21H15M14.5,11.75A2.5,2.5 0 1 1 9.5,11.75A2.5,2.5 0 1 1 14.5,11.75Z")
    static let library = MoriviaGlyph("M6.5,4H17.5V20L12,16L6.5,20Z")
    static let settings = MoriviaGlyph("M4,7H7.5M12.5,7H20M12.5,7A2.5,2.5 0 1 1 7.5,7A2.5,2.5 0 1 1 12.5,7ZM4,17H11.5M16.5,17H20M16.5,17A2.5,2.5 0 1 1 11.5,17A2.5,2.5 0 1 1 16.5,17Z")
    static let lock = MoriviaGlyph("M6,11H18V20H6ZM8.5,11V8A3.5,3.5 0 0 1 15.5,8V11")
    static let backspace = MoriviaGlyph("M9,5H20V19H9L3,12ZM12,9L17,15M17,9L12,15")
    static let plus = MoriviaGlyph("M12,4V20M4,12H20")
    static let close = MoriviaGlyph("M6,6L18,18M18,6L6,18")
    static let more = MoriviaGlyph("M6.2,12A1.2,1.2 0 1 1 3.8,12A1.2,1.2 0 1 1 6.2,12ZM13.2,12A1.2,1.2 0 1 1 10.8,12A1.2,1.2 0 1 1 13.2,12ZM20.2,12A1.2,1.2 0 1 1 17.8,12A1.2,1.2 0 1 1 20.2,12Z")
    static let info = MoriviaGlyph("M21,12A9,9 0 1 1 3,12A9,9 0 1 1 21,12ZM12,11V16.5M12,7.6L12,7.7")
    static let chevronRight = MoriviaGlyph("M9.5,5.5L16,12L9.5,18.5", mirrored: true)
    static let refresh = MoriviaGlyph("M19.5,12A7.5,7.5 0 1 1 16.8,6.2M19.5,4.5V9H15")
}

/**
 * The side menu's icons: solid glyphs, the same icon whether its page is open or not (only the colour changes).
 * The shapes are Google's Material Icons ("filled" style), Apache License 2.0
 * (https://github.com/google/material-design-icons/blob/master/LICENSE), drawn here from their path data.
 */
enum MenuIcons {
    static let home = MoriviaGlyph("M10,20v-6h4v6h5v-8h3L12,3 2,12h3v8z", solid: true)
    static let search = MoriviaGlyph(
        "M15.5,14h-0.79l-0.28,-0.27C15.41,12.59 16,11.11 16,9.5 16,5.91 13.09,3 9.5,3S3,5.91 3,9.5 5.91,16 9.5,16c1.61,"
            + "0 3.09,-0.59 4.23,-1.57l0.27,0.28v0.79l5,4.99L20.49,19l-4.99,-5zM9.5,14C7.01,14 5,11.99 5,9.5S7.01,5 9.5,5 14,"
            + "7.01 14,9.5 11.99,14 9.5,14z",
        solid: true)
    static let discover = MoriviaGlyph(
        "M12,10.9c-0.61,0 -1.1,0.49 -1.1,1.1s0.49,1.1 1.1,1.1c0.61,0 1.1,-0.49 1.1,-1.1s-0.49,-1.1 -1.1,-1.1zM12,2C6.48"
            + ",2 2,6.48 2,12s4.48,10 10,10 10,-4.48 10,-10S17.52,2 12,2zM14.19,14.19L6,18l3.81,-8.19L18,6l-3.81,8.19z",
        solid: true)
    static let movies = MoriviaGlyph(
        "M18,4l2,4h-3l-2,-4h-2l2,4h-3l-2,-4H8l2,4H7L5,4H4c-1.1,0 -1.99,0.9 -1.99,2L2,18c0,1.1 0.9,2 2,2h16c1.1,0 2,-0.9"
            + " 2,-2V4h-4z",
        solid: true)
    static let series = MoriviaGlyph(
        "M20,8H4V6h16v2zM18,2H6v2h12V2zM22,12v8c0,1.1 -0.9,2 -2,2H4c-1.1,0 -2,-0.9 -2,-2v-8c0,-1.1 0.9,-2 2,-2h16c1.1,0"
            + " 2,0.9 2,2zM16,16l-6,-3.27v6.53L16,16z",
        solid: true)
    static let live = MoriviaGlyph(
        "M21,6h-7.59l3.29,-3.29L16,2l-4,4 -4,-4 -0.71,0.71L10.59,6H3c-1.1,0 -2,0.89 -2,2v12c0,1.1 0.9,2 2,2h18c1.1,0 2,"
            + "-0.9 2,-2V8c0,-1.11 -0.9,-2 -2,-2zM21,20H3V8h18v12zM9,10v8l7,-4z",
        solid: true)
    static let library = MoriviaGlyph("M17,3H7c-1.1,0 -1.99,0.9 -1.99,2L5,21l7,-3 7,3V5c0,-1.1 -0.9,-2 -2,-2z", solid: true)
    static let settings = MoriviaGlyph(
        "M19.14,12.94c0.04,-0.3 0.06,-0.61 0.06,-0.94c0,-0.32 -0.02,-0.64 -0.07,-0.94l2.03,-1.58c0.18,-0.14 0.23,-0.41 "
            + "0.12,-0.61l-1.92,-3.32c-0.12,-0.22 -0.37,-0.29 -0.59,-0.22l-2.39,0.96c-0.5,-0.38 -1.03,-0.7 -1.62,-0.94L14.4,2"
            + ".81c-0.04,-0.24 -0.24,-0.41 -0.48,-0.41h-3.84c-0.24,0 -0.43,0.17 -0.47,0.41L9.25,5.35C8.66,5.59 8.12,5.92 7.63"
            + ",6.29L5.24,5.33c-0.22,-0.08 -0.47,0 -0.59,0.22L2.74,8.87C2.62,9.08 2.66,9.34 2.86,9.48l2.03,1.58C4.84,11.36 4."
            + "8,11.69 4.8,12s0.02,0.64 0.07,0.94l-2.03,1.58c-0.18,0.14 -0.23,0.41 -0.12,0.61l1.92,3.32c0.12,0.22 0.37,0.29 0"
            + ".59,0.22l2.39,-0.96c0.5,0.38 1.03,0.7 1.62,0.94l0.36,2.54c0.05,0.24 0.24,0.41 0.48,0.41h3.84c0.24,0 0.44,-0.17"
            + " 0.47,-0.41l0.36,-2.54c0.59,-0.24 1.13,-0.56 1.62,-0.94l2.39,0.96c0.22,0.08 0.47,0 0.59,-0.22l1.92,-3.32c0.12,"
            + "-0.22 0.07,-0.47 -0.12,-0.61L19.14,12.94zM12,15.6c-1.98,0 -3.6,-1.62 -3.6,-3.6s1.62,-3.6 3.6,-3.6s3.6,1.62 3.6"
            + ",3.6S13.98,15.6 12,15.6z",
        solid: true)
    static let playArrow = MoriviaGlyph("M8,5v14l11,-7z", solid: true)
    static let trailer = MoriviaGlyph(
        "M18,4l2,4h-3l-2,-4h-2l2,4h-3l-2,-4H8l2,4H7L5,4H4c-1.1,0 -1.99,0.9 -1.99,2L2,18c0,1.1 0.9,2 2,2h16c1.1,0 2,-0.9"
            + " 2,-2V4h-4z",
        solid: true)
    static let bookmark = MoriviaGlyph("M17,3H7c-1.1,0 -1.99,0.9 -1.99,2L5,21l7,-3 7,3V5c0,-1.1 -0.9,-2 -2,-2z", solid: true)
    static let bookmarkBorder = MoriviaGlyph("M17,3H7c-1.1,0 -1.99,0.9 -1.99,2L5,21l7,-3 7,3V5c0,-1.1 -0.9,-2 -2,-2zM17,18l-5,-2.18L7,18V5h10v13z", solid: true)
    static let done = MoriviaGlyph("M9,16.17L4.83,12l-1.42,1.41L9,19 21,7l-1.41,-1.41z", solid: true)
    static let doneCircle = MoriviaGlyph(
        "M12,2C6.48,2 2,6.48 2,12s4.48,10 10,10 10,-4.48 10,-10S17.52,2 12,2zM10,17l-5,-5 1.41,-1.41L10,14.17l7.59,-7.5"
            + "9L19,8l-9,9z",
        solid: true)
    static let star = MoriviaGlyph("M12,17.27L18.18,21l-1.64,-7.03L22,9.24l-7.19,-0.61L12,2 9.19,8.63 2,9.24l5.46,4.73L5.82,21z", solid: true)
    static let starBorder = MoriviaGlyph(
        "M22,9.24l-7.19,-0.62L12,2 9.19,8.63 2,9.24l5.46,4.73L5.82,21 12,17.27 18.18,21l-1.63,-7.03L22,9.24zM12,15.4l-3"
            + ".76,2.27 1,-4.28 -3.32,-2.88 4.38,-0.38L12,6.1l1.71,4.04 4.38,0.38 -3.32,2.88 1,4.28L12,15.4z",
        solid: true)
    static let notes = MoriviaGlyph("M14,17H4v2h10v-2zM20,9H4v2h16V9zM4,15h16v-2H4v2zM4,5v2h16V5H4z", solid: true)
}

/// Reads the path language of SVG, as far as the icons use it: M L H V C S Q T A Z, large and small letters.
enum SvgPath {
    static func read(_ d: String) -> Path {
        var path = Path()
        var words = Words(d)
        var at = CGPoint.zero, start = CGPoint.zero
        /// The last curve's second handle, which S and T mirror.
        var handle: CGPoint?
        var letter: Character = "M"
        while let next = words.letter(after: letter) {
            letter = next
            let near = letter.isLowercase
            func point() -> CGPoint {
                let x = words.number(), y = words.number()
                return near ? CGPoint(x: at.x + x, y: at.y + y) : CGPoint(x: x, y: y)
            }
            func mirror() -> CGPoint { handle.map { CGPoint(x: 2 * at.x - $0.x, y: 2 * at.y - $0.y) } ?? at }
            var kept: CGPoint?
            switch letter.uppercased() {
            case "M":
                at = point()
                start = at
                path.move(to: at)
            case "L":
                at = point()
                path.addLine(to: at)
            case "H":
                let x = words.number()
                at.x = near ? at.x + x : x
                path.addLine(to: at)
            case "V":
                let y = words.number()
                at.y = near ? at.y + y : y
                path.addLine(to: at)
            case "C", "S":
                let first = letter.uppercased() == "C" ? point() : mirror()
                let second = point(), to = point()
                path.addCurve(to: to, control1: first, control2: second)
                at = to
                kept = second
            case "Q", "T":
                let bend = letter.uppercased() == "Q" ? point() : mirror()
                let to = point()
                path.addQuadCurve(to: to, control: bend)
                at = to
                kept = bend
            case "A":
                let rx = words.number(), ry = words.number(), turn = words.number()
                let large = words.flag(), sweep = words.flag()
                let to = point()
                arc(&path, from: at, to: to, rx, ry, turn, large: large, sweep: sweep)
                at = to
            default:
                path.closeSubpath()
                at = start
            }
            handle = kept
        }
        return path
    }

    /// An ellipse's arc between two points, as cubic curves of at most a quarter turn each.
    private static func arc(_ path: inout Path, from: CGPoint, to: CGPoint, _ rx0: CGFloat, _ ry0: CGFloat, _ turn: CGFloat, large: Bool, sweep: Bool) {
        var rx = abs(rx0), ry = abs(ry0)
        if rx == 0 || ry == 0 || from == to { return path.addLine(to: to) }
        let phi = turn * .pi / 180, cosine = cos(phi), sine = sin(phi)
        let dx = (from.x - to.x) / 2, dy = (from.y - to.y) / 2
        let x1 = cosine * dx + sine * dy, y1 = -sine * dx + cosine * dy
        let reach = x1 * x1 / (rx * rx) + y1 * y1 / (ry * ry)
        if reach > 1 {
            rx *= sqrt(reach)
            ry *= sqrt(reach)
        }
        let top = rx * rx * ry * ry - rx * rx * y1 * y1 - ry * ry * x1 * x1
        let away = sqrt(max(0, top / (rx * rx * y1 * y1 + ry * ry * x1 * x1))) * (large == sweep ? -1 : 1)
        let cx1 = away * rx * y1 / ry, cy1 = -away * ry * x1 / rx
        let cx = cosine * cx1 - sine * cy1 + (from.x + to.x) / 2, cy = sine * cx1 + cosine * cy1 + (from.y + to.y) / 2
        let begin = atan2((y1 - cy1) / ry, (x1 - cx1) / rx)
        var along = atan2((-y1 - cy1) / ry, (-x1 - cx1) / rx) - begin
        if sweep && along < 0 { along += 2 * .pi }
        if !sweep && along > 0 { along -= 2 * .pi }
        let pieces = max(1, Int((abs(along) / (.pi / 2) - 1e-6).rounded(.up)))
        let step = along / CGFloat(pieces)
        let reachOut = 4 / 3 * tan(step / 4)
        func place(_ x: CGFloat, _ y: CGFloat) -> CGPoint {
            CGPoint(x: cx + cosine * rx * x - sine * ry * y, y: cy + sine * rx * x + cosine * ry * y)
        }
        for i in 0..<pieces {
            let a = begin + step * CGFloat(i), b = a + step
            path.addCurve(to: i == pieces - 1 ? to : place(cos(b), sin(b)),
                          control1: place(cos(a) - reachOut * sin(a), sin(a) + reachOut * cos(a)),
                          control2: place(cos(b) + reachOut * sin(b), sin(b) - reachOut * cos(b)))
        }
    }

    /// The letters and numbers of a path, one after another.
    private struct Words {
        private let text: [UInt8]
        private var i = 0

        init(_ d: String) { text = Array(d.utf8) }

        private mutating func skip() {
            while i < text.count, text[i] == 32 || text[i] == 44 || text[i] == 10 { i += 1 }
        }

        /// The next step's letter; without one the step before is done again (a further M is a line). Nil at the end.
        mutating func letter(after before: Character) -> Character? {
            skip()
            guard i < text.count else { return nil }
            let c = Character(UnicodeScalar(text[i]))
            if c.isLetter {
                i += 1
                return c
            }
            return before == "M" ? "L" : before == "m" ? "l" : before
        }

        mutating func flag() -> Bool {
            skip()
            guard i < text.count else { return false }
            i += 1
            return text[i - 1] == 49
        }

        mutating func number() -> CGFloat {
            skip()
            let from = i
            var dot = false
            if i < text.count, text[i] == 45 || text[i] == 43 { i += 1 }
            while i < text.count {
                if text[i] == 46 {
                    if dot { break }
                    dot = true
                } else if !(48...57).contains(text[i]) {
                    break
                }
                i += 1
            }
            if i == from { i += 1 }
            return CGFloat(Double(String(decoding: text[from..<min(i, text.count)], as: UTF8.self)) ?? 0)
        }
    }
}
