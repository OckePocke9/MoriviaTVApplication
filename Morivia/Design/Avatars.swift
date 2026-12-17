import SwiftUI

/// Morivia's own drawn profile pictures, by the name that is stored with a profile (the same names as on Android).
let moriviaAvatars = ["cat", "dog", "fox", "bear", "panda", "rabbit", "owl", "penguin", "robot", "alien", "ghost", "rocket", "star"]

private let flame = Color(hex: 0xFFA23A)

/// A profile picture: a drawing or the initial, on the profile theme's gradient.
struct ProfileAvatar: View {
    let theme: MoriviaTheme
    let initial: String
    let size: CGFloat
    var avatar: String = ""

    var body: some View {
        ZStack {
            Circle().fill(theme.avatarStyle)
            if moriviaAvatars.contains(avatar) {
                AvatarPicture(name: avatar, ink: theme.ink)
            } else {
                Text(initial)
                    .font(MoriviaFonts.font(MoriviaFonts.inter, size: size * 0.40, weight: 600))
                    .foregroundStyle(theme.ink)
            }
        }
        .frame(width: size, height: size)
        .clipShape(Circle())
    }
}

/// Draws the picture called [name] inside a circle already filled with the profile's colours.
struct AvatarPicture: View {
    let name: String
    let ink: Color

    var body: some View {
        let detail = ink == MoriviaColors.inkDark ? Color(hex: 0x191A21) : Color.white
        // The near-black ink of the White theme gets white details' opposite, as on Android.
        let lightInk = UIColor(ink).luminance > 0.4
        Canvas { ctx, size in
            Pen(ctx: ctx, s: min(size.width, size.height), ink: ink, detail: lightInk ? Color(hex: 0x191A21) : detail).draw(name)
        }
    }
}

private extension UIColor {
    var luminance: CGFloat {
        var r: CGFloat = 0, g: CGFloat = 0, b: CGFloat = 0, a: CGFloat = 0
        getRed(&r, green: &g, blue: &b, alpha: &a)
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }
}

/// Shapes given as fractions of the picture's side, so one drawing fits every size.
private struct Pen {
    let ctx: GraphicsContext
    let s: CGFloat
    let ink: Color
    let detail: Color

    private func at(_ x: CGFloat, _ y: CGFloat) -> CGPoint { CGPoint(x: x * s, y: y * s) }

    private func dot(_ x: CGFloat, _ y: CGFloat, _ r: CGFloat, _ color: Color? = nil) {
        ctx.fill(Path(ellipseIn: CGRect(x: (x - r) * s, y: (y - r) * s, width: 2 * r * s, height: 2 * r * s)), with: .color(color ?? ink))
    }

    private func oval(_ left: CGFloat, _ top: CGFloat, _ width: CGFloat, _ height: CGFloat, _ color: Color? = nil, in c: GraphicsContext? = nil) {
        (c ?? ctx).fill(Path(ellipseIn: CGRect(x: left * s, y: top * s, width: width * s, height: height * s)), with: .color(color ?? ink))
    }

    private func box(_ left: CGFloat, _ top: CGFloat, _ width: CGFloat, _ height: CGFloat, _ corner: CGFloat, _ color: Color? = nil) {
        ctx.fill(Path(roundedRect: CGRect(x: left * s, y: top * s, width: width * s, height: height * s), cornerRadius: corner * s),
                 with: .color(color ?? ink))
    }

    private func shape(_ color: Color, _ points: [(CGFloat, CGFloat)]) {
        var path = Path()
        for (i, p) in points.enumerated() { i == 0 ? path.move(to: at(p.0, p.1)) : path.addLine(to: at(p.0, p.1)) }
        path.closeSubpath()
        ctx.fill(path, with: .color(color))
    }

    private func line(_ x1: CGFloat, _ y1: CGFloat, _ x2: CGFloat, _ y2: CGFloat, _ width: CGFloat, _ color: Color? = nil) {
        var path = Path()
        path.move(to: at(x1, y1))
        path.addLine(to: at(x2, y2))
        ctx.stroke(path, with: .color(color ?? detail), style: StrokeStyle(lineWidth: width * s, lineCap: .round))
    }

    private func eyes(_ y: CGFloat, apart: CGFloat = 0.1, r: CGFloat = 0.035, color: Color? = nil) {
        dot(0.5 - apart, y, r, color ?? detail)
        dot(0.5 + apart, y, r, color ?? detail)
    }

    /// Draws with the picture turned by [degrees] around a point, as Compose's rotate does.
    private func rotated(_ degrees: Double, _ px: CGFloat, _ py: CGFloat, _ draw: (GraphicsContext) -> Void) {
        var c = ctx
        c.translateBy(x: px * s, y: py * s)
        c.rotate(by: .degrees(degrees))
        c.translateBy(x: -px * s, y: -py * s)
        draw(c)
    }

    private func ovalIn(_ c: GraphicsContext, _ left: CGFloat, _ top: CGFloat, _ width: CGFloat, _ height: CGFloat, _ color: Color) {
        c.fill(Path(ellipseIn: CGRect(x: left * s, y: top * s, width: width * s, height: height * s)), with: .color(color))
    }

    func draw(_ name: String) {
        switch name {
        case "cat":
            shape(ink, [(0.24, 0.52), (0.25, 0.19), (0.47, 0.33)])
            shape(ink, [(0.76, 0.52), (0.75, 0.19), (0.53, 0.33)])
            dot(0.5, 0.56, 0.265)
            eyes(0.52)
            shape(detail, [(0.465, 0.61), (0.535, 0.61), (0.5, 0.655)])
            for y in [0.62, 0.69] as [CGFloat] {
                line(0.27, y, 0.39, 0.65, 0.012)
                line(0.73, y, 0.61, 0.65, 0.012)
            }
        case "dog":
            dot(0.5, 0.54, 0.26)
            rotated(18, 0.27, 0.47) { ovalIn($0, 0.18, 0.28, 0.18, 0.40, ink.opacity(0.7)) }
            rotated(-18, 0.73, 0.47) { ovalIn($0, 0.64, 0.28, 0.18, 0.40, ink.opacity(0.7)) }
            eyes(0.50)
            oval(0.43, 0.59, 0.14, 0.09, detail)
            line(0.5, 0.66, 0.5, 0.72, 0.018)
        case "fox":
            shape(ink, [(0.19, 0.18), (0.39, 0.33), (0.61, 0.33), (0.81, 0.18), (0.79, 0.52), (0.5, 0.83), (0.21, 0.52)])
            shape(detail.opacity(0.16), [(0.21, 0.52), (0.43, 0.62), (0.5, 0.83)])
            shape(detail.opacity(0.16), [(0.79, 0.52), (0.57, 0.62), (0.5, 0.83)])
            eyes(0.50, apart: 0.12)
            dot(0.5, 0.76, 0.04, detail)
        case "bear":
            dot(0.29, 0.32, 0.115)
            dot(0.71, 0.32, 0.115)
            dot(0.29, 0.32, 0.05, detail.opacity(0.3))
            dot(0.71, 0.32, 0.05, detail.opacity(0.3))
            dot(0.5, 0.56, 0.28)
            oval(0.37, 0.56, 0.26, 0.20, detail.opacity(0.16))
            eyes(0.50)
            oval(0.45, 0.59, 0.10, 0.07, detail)
        case "panda":
            dot(0.28, 0.31, 0.12, detail)
            dot(0.72, 0.31, 0.12, detail)
            dot(0.5, 0.56, 0.28)
            rotated(35, 0.39, 0.52) { ovalIn($0, 0.33, 0.43, 0.12, 0.18, detail) }
            rotated(-35, 0.61, 0.52) { ovalIn($0, 0.55, 0.43, 0.12, 0.18, detail) }
            eyes(0.52, apart: 0.105, r: 0.028, color: ink)
            oval(0.455, 0.64, 0.09, 0.055, detail)
        case "rabbit":
            rotated(-9, 0.39, 0.45) {
                ovalIn($0, 0.32, 0.11, 0.14, 0.40, ink)
                ovalIn($0, 0.36, 0.17, 0.06, 0.24, detail.opacity(0.22))
            }
            rotated(9, 0.61, 0.45) {
                ovalIn($0, 0.54, 0.11, 0.14, 0.40, ink)
                ovalIn($0, 0.58, 0.17, 0.06, 0.24, detail.opacity(0.22))
            }
            dot(0.5, 0.62, 0.23)
            eyes(0.59, apart: 0.09)
            shape(detail, [(0.47, 0.67), (0.53, 0.67), (0.5, 0.705)])
            line(0.5, 0.70, 0.5, 0.75, 0.015)
        case "owl":
            shape(ink, [(0.24, 0.18), (0.46, 0.29), (0.25, 0.46)])
            shape(ink, [(0.76, 0.18), (0.54, 0.29), (0.75, 0.46)])
            box(0.24, 0.25, 0.52, 0.58, 0.25)
            eyes(0.47, apart: 0.125, r: 0.11)
            eyes(0.47, apart: 0.125, r: 0.042, color: ink)
            shape(flame, [(0.45, 0.57), (0.55, 0.57), (0.5, 0.66)])
            for y in [0.72, 0.77] as [CGFloat] { line(0.42, y, 0.58, y, 0.016) }
        case "penguin":
            oval(0.26, 0.15, 0.48, 0.70, detail)
            oval(0.33, 0.39, 0.34, 0.42)
            eyes(0.33, apart: 0.085, r: 0.055, color: ink)
            eyes(0.33, apart: 0.085, r: 0.026)
            shape(flame, [(0.43, 0.40), (0.57, 0.40), (0.5, 0.48)])
            oval(0.34, 0.80, 0.13, 0.07, flame)
            oval(0.53, 0.80, 0.13, 0.07, flame)
        case "robot":
            line(0.5, 0.19, 0.5, 0.30, 0.035, ink)
            dot(0.5, 0.18, 0.05)
            box(0.16, 0.43, 0.08, 0.18, 0.03)
            box(0.76, 0.43, 0.08, 0.18, 0.03)
            box(0.25, 0.29, 0.50, 0.47, 0.10)
            eyes(0.47, r: 0.062)
            box(0.37, 0.61, 0.26, 0.065, 0.03, detail)
        case "alien":
            oval(0.23, 0.17, 0.54, 0.50)
            shape(ink, [(0.26, 0.50), (0.74, 0.50), (0.57, 0.80), (0.5, 0.84), (0.43, 0.80)])
            rotated(38, 0.38, 0.49) { ovalIn($0, 0.32, 0.38, 0.12, 0.22, detail) }
            rotated(-38, 0.62, 0.49) { ovalIn($0, 0.56, 0.38, 0.12, 0.22, detail) }
            line(0.46, 0.71, 0.54, 0.71, 0.018)
        case "ghost":
            var body = Path()
            body.move(to: at(0.27, 0.82))
            body.addLine(to: at(0.27, 0.42))
            body.addCurve(to: at(0.73, 0.42), control1: at(0.27, 0.11), control2: at(0.73, 0.11))
            body.addLine(to: at(0.73, 0.82))
            body.addQuadCurve(to: at(0.58, 0.80), control: at(0.655, 0.70))
            body.addQuadCurve(to: at(0.42, 0.80), control: at(0.50, 0.70))
            body.addQuadCurve(to: at(0.27, 0.82), control: at(0.345, 0.70))
            body.closeSubpath()
            ctx.fill(body, with: .color(ink))
            oval(0.37, 0.38, 0.09, 0.13, detail)
            oval(0.54, 0.38, 0.09, 0.13, detail)
            oval(0.455, 0.57, 0.09, 0.08, detail)
        case "rocket":
            shape(flame, [(0.43, 0.69), (0.57, 0.69), (0.5, 0.87)])
            shape(ink.opacity(0.75), [(0.40, 0.48), (0.25, 0.72), (0.41, 0.68)])
            shape(ink.opacity(0.75), [(0.60, 0.48), (0.75, 0.72), (0.59, 0.68)])
            var body = Path()
            body.move(to: at(0.5, 0.12))
            body.addCurve(to: at(0.60, 0.70), control1: at(0.70, 0.28), control2: at(0.66, 0.54))
            body.addLine(to: at(0.40, 0.70))
            body.addCurve(to: at(0.5, 0.12), control1: at(0.34, 0.54), control2: at(0.30, 0.28))
            body.closeSubpath()
            ctx.fill(body, with: .color(ink))
            dot(0.5, 0.38, 0.08, detail)
            dot(0.5, 0.38, 0.045, ink.opacity(0.55))
        case "star":
            let points: [(CGFloat, CGFloat)] = (0..<10).map { i in
                let angle = -Double.pi / 2 + Double(i) * Double.pi / 5
                let r: CGFloat = i % 2 == 0 ? 0.37 : 0.18
                return (0.5 + r * CGFloat(cos(angle)), 0.54 + r * CGFloat(sin(angle)))
            }
            shape(ink, points)
            eyes(0.52, apart: 0.065, r: 0.03)
            var smile = Path()
            smile.addArc(center: at(0.50, 0.58), radius: 0.07 * s, startAngle: .degrees(20), endAngle: .degrees(160), clockwise: false)
            ctx.stroke(smile, with: .color(detail), style: StrokeStyle(lineWidth: 0.022 * s, lineCap: .round))
        default:
            break
        }
    }
}
