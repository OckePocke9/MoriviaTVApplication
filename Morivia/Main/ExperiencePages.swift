import SwiftUI

// MARK: - Settings > Experience

/// Settings → Experience: Essential or Advanced.
struct ExperiencePane: View {
    @Environment(AppModel.self) private var app
    /// A press on the mode not in use asks first (394); the mode in use is chosen at once.
    @State private var asking: String?

    var body: some View {
        VStack(alignment: .leading, spacing: dp(10)) {
            PaneTitle(text: L("settings_experience"))
            Text(L("experience_pane_intro")).font(MoriviaText.small).foregroundStyle(MoriviaColors.textSecondary)
            Spacer().frame(height: dp(4))
            row(ExperienceStore.essentialMode, subtitle: "experience_essential_sub")
            row(ExperienceStore.advancedMode, subtitle: "experience_advanced_sub")
        }
        .overDialog(asking) { mode in
            ChoiceDialog(title: L("experience_change_to", Self.name(mode)),
                         choices: [Choice(id: "cancel", label: L("editor_cancel")), Choice(id: "continue", label: L("account_continue"))],
                         selected: "continue", mark: false, message: L("experience_pane_intro"),
                         onDismiss: { asking = nil },
                         onPick: { picked in
                             asking = nil
                             if picked == "continue" { app.experience.choose(mode) }
                         })
        }
    }

    private func row(_ mode: String, subtitle: String) -> some View {
        let store = app.experience
        let inUse = store.essential == (mode == ExperienceStore.essentialMode)
        return SettingRow(title: Self.name(mode), subtitle: L(subtitle), ticked: inUse) {
            if inUse { store.choose(mode) } else { asking = mode }
        }
    }

    private static func name(_ mode: String) -> String {
        L(mode == ExperienceStore.essentialMode ? "experience_essential" : "experience_advanced")
    }
}

// MARK: - The first-time pages

/**
 * Shown once, before Home, until an experience is chosen: Essential or Advanced, then how Home looks (388). Add-ons are added
 * in Settings by each profile (390). Playback and languages keep their defaults and are changed in Settings.
 *
 * Every page here keeps its heading in one place at the top (388): one page fades into the next around it and nothing moves.
 * The choice is kept once the last page is left, which then crosses softly into Home under a picture of it.
 */
struct ExperienceSetup: View {
    @Environment(AppModel.self) private var app
    @State private var step = Step.choose
    @State private var picked: String?

    private enum Step { case choose, layout }

    var body: some View {
        // After Who's watching the pages are the app's own grey or black, without the theme's light.
        SteadyCrossfade(step) { shown in
            switch shown {
            case .choose:
                ChooseStep { mode in
                    picked = mode
                    step = .layout
                }
            case .layout: LayoutStep(onContinue: finish)
            }
        }
        // Back goes one page back, from here to the page before the question (395). One handler for both pages, so a press
        // during a fade between them counts for the page that is coming.
        .onExitCommand { if step == .layout { step = .choose } else { app.firstPagesBack() } }
    }

    private func finish() {
        let experience = app.experience
        let mode = picked ?? ExperienceStore.advancedMode
        experience.chooseHomeLayout(ExperienceStore.layoutClassic)
        // The last page (390): add-ons are added in Settings, for every profile alike.
        ScreenLeave.shared.crossSteadily { experience.choose(mode) }
    }
}

/// One of the first-time pages: its heading, and what is chosen between under it.
private struct FirstPage<Content: View>: View {
    let title: String
    let subtitle: String
    @ViewBuilder let content: () -> Content

    /// Where every heading of these pages stands, from the top of the screen (388).
    private static var top: CGFloat { dp(130) }
    /// Half of what stays free under the cards when long words in large text would take them past the screen's end.
    private static var edge: CGFloat { dp(14) }

    var body: some View {
        VStack(spacing: 0) {
            VStack(spacing: dp(8)) {
                Text(L(title)).font(MoriviaText.display).foregroundStyle(.white)
                Text(L(subtitle)).font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary)
            }
            .multilineTextAlignment(.center)
            .padding(.bottom, dp(28))
            // The cards are as tall as the tallest, whatever a language's script needs.
            HStack(alignment: .top, spacing: dp(24)) { content() }
                .fixedSize(horizontal: false, vertical: true)
                .focusSection()
        }
        .padding(.horizontal, dp(48))
        .padding(.top, Self.top)
        .frame(maxWidth: .infinity)
        .modifier(WholeOnScreen(edge: Self.edge))
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
    }
}

/// The most lines one of [texts] takes at [width] with the text size in use, and never fewer than [least] (395).
@MainActor
private func linesFor(_ texts: [String], width: CGFloat, least: Int) -> Int {
    let font = MoriviaFonts.uiFont(MoriviaFonts.inter, size: dp(14), weight: 400)
    return texts.map { textLines($0, font, width: width) }.reduce(least, max)
}

private struct ChooseStep: View {
    let onPick: (String) -> Void
    @Environment(AppModel.self) private var app
    @FocusState private var focus: String?

    private static let width = dp(300)
    private static let edge = dp(24)
    /// Lines kept on the two cards (390): as many as the longest language takes.
    private static let lines = 5

    var body: some View {
        let texts = [L("experience_essential_card"), L("experience_advanced_card")]
        let lines = linesFor(texts, width: Self.width - Self.edge * 2, least: Self.lines)
        FirstPage(title: "experience_title", subtitle: "experience_subtitle") {
            card("experience_essential", texts[0], lines, ExperienceStore.essentialMode)
            card("experience_advanced", texts[1], lines, ExperienceStore.advancedMode)
        }
        .task {
            // A choice the profile has already is the one in focus (383).
            let first = app.experience.mode == ExperienceStore.advancedMode ? ExperienceStore.advancedMode : ExperienceStore.essentialMode
            await takeFocus({ focus != nil }, { focus = first })
        }
    }

    private func card(_ title: String, _ text: String, _ lines: Int, _ mode: String) -> some View {
        FirstPageCard(width: Self.width, edge: Self.edge, action: { onPick(mode) }) {
            Text(L(title)).font(MoriviaText.title).foregroundStyle(.white).lineLimit(1)
            Text(text).font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary)
                .lineLimit(lines, reservesSpace: true)
                .padding(.top, dp(10))
        }
        .focused($focus, equals: mode)
    }
}

/// A card of the first-time pages: what is on it is always there and still (388). Focus only lights the card and edges it in
/// white; no text changes its look, size or place.
private struct FirstPageCard<Content: View>: View {
    let width: CGFloat
    let edge: CGFloat
    let action: () -> Void
    @ViewBuilder let content: () -> Content

    var body: some View {
        FocusButton(action: action) { focused in
            let shape = RoundedRectangle(cornerRadius: dp(20))
            VStack(alignment: .leading, spacing: 0) { content() }
                .padding(edge)
                .frame(width: width, alignment: .leading)
                .frame(maxHeight: .infinity, alignment: .top)
                .background(shape.fill(focused ? MoriviaColors.glassFocus : MoriviaColors.glassButton))
                .overlay(shape.strokeBorder(Color.white, lineWidth: dp(2)).opacity(focused ? 1 : 0))
        }
    }
}

// MARK: - How Home looks

/**
 * How Home looks (395): Classic, Grid and Modern side by side, each with a small picture of it that moves. Only Classic can be
 * chosen so far: it is in focus, and OK on it goes on to Home. OK on another chooses nothing and the page stays as it is; a
 * message in the empty room over the heading says for a moment that it comes in a later build.
 */
private struct LayoutStep: View {
    let onContinue: () -> Void
    @State private var later = LaterNotice()
    @FocusState private var focus: String?

    private static let width = dp(272)
    private static let edge = dp(20)
    private static let preview = dp(122)
    /// Lines kept for each layout's line (390): as many as the longest language takes, so the cards stand still.
    private static let lines = 3
    /// Where the message stands, from the top.
    private static let laterTop = dp(48)

    var body: some View {
        let lines = linesFor(ExperienceStore.layouts.map(homeLayoutLine), width: Self.width - Self.edge * 2, least: Self.lines)
        ZStack(alignment: .top) {
            FirstPage(title: "home_layout_title", subtitle: "home_layout_sub") {
                ForEach(ExperienceStore.layouts, id: \.self) { card($0, lines) }
            }
            // Under the page's own fade, so it goes with the page when the page is left (395).
            LaterWords(later: later) { NoticePill(text: $0) }.padding(.top, Self.laterTop)
        }
        .task { await takeFocus({ focus != nil }, { focus = ExperienceStore.layoutClassic }) }
    }

    private func card(_ layout: String, _ lines: Int) -> some View {
        let open = ExperienceStore.canChoose(layout)
        return FirstPageCard(width: Self.width, edge: Self.edge, action: { if open { onContinue() } else { later.press() } }) {
            HomeLayoutPreview(layout: layout).frame(maxWidth: .infinity).frame(height: Self.preview)
            Text(homeLayoutName(layout)).font(MoriviaText.title).foregroundStyle(.white).lineLimit(1).padding(.top, dp(16))
            Text(homeLayoutLine(layout)).font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary)
                .lineLimit(lines, reservesSpace: true)
                .padding(.top, dp(8))
        }
        .focused($focus, equals: layout)
        .accessibilityAddTraits(open ? .isSelected : [])
        .accessibilityValue(open ? "" : L("home_layout_later"))
    }
}

/// The message for a layout that comes later (395): there for a moment after OK; pressed again it only stays longer.
@MainActor @Observable
final class LaterNotice {
    private(set) var showing = false
    @ObservationIgnored private var hides: Task<Void, Never>?

    /// How long it stays, as the app's other short messages.
    private static let shown: Duration = .milliseconds(3_500)

    func press() {
        showing = true
        hides?.cancel()
        hides = Task {
            try? await Task.sleep(for: Self.shown)
            if !Task.isCancelled { showing = false }
        }
    }
}

/// The words of a [LaterNotice], fading in and out in [look]; read out by a screen reader when they come.
private struct LaterWords<Look: View>: View {
    let later: LaterNotice
    @ViewBuilder let look: (String) -> Look

    var body: some View {
        ZStack {
            if later.showing { look(L("home_layout_later")).transition(.opacity) }
        }
        .animation(Soft.motion(), value: later.showing)
        .announced(later.showing ? L("home_layout_later") : nil)
        .allowsHitTesting(false)
    }
}

func homeLayoutName(_ layout: String) -> String {
    L(layout == "grid" ? "home_layout_grid" : layout == "modern" ? "home_layout_modern" : "home_layout_classic")
}

private func homeLayoutLine(_ layout: String) -> String {
    L(layout == "grid" ? "home_layout_grid_sub" : layout == "modern" ? "home_layout_modern_sub" : "home_layout_classic_sub")
}

/**
 * Appearance → Home layout (395): the same three names and the same rule as on the first-time page. Classic is chosen; OK on
 * Grid or Modern changes nothing and the line kept free at the bottom says for a moment that it comes later.
 */
struct HomeLayoutDialog: View {
    let onDismiss: () -> Void
    @Environment(AppModel.self) private var app
    @State private var later = LaterNotice()
    @FocusState private var focus: String?

    var body: some View {
        MoriviaDialog(width: dp(560), spacing: 0, onDismiss: onDismiss) {
            Text(L("settings_home_layout")).font(MoriviaText.title).foregroundStyle(.white)
            DialogCloser { close in
                VStack(spacing: dp(8)) {
                    ForEach(ExperienceStore.layouts, id: \.self) { layout in
                        let open = ExperienceStore.canChoose(layout)
                        FocusButton(action: { pick(layout, open, close) }) { focused in
                            ChoiceRow(choice: Choice(id: layout, label: homeLayoutName(layout)), chosen: open, focused: focused)
                        }
                        .focused($focus, equals: layout)
                    }
                }
            }
            .padding(.top, dp(18))
            ZStack(alignment: .leading) {
                // The line's room, always there, so nothing in the card moves as the words come and go.
                Text(L("home_layout_later")).font(MoriviaText.body).hidden()
                LaterWords(later: later) { Text($0).font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary) }
            }
            .padding(.horizontal, dp(20))
            .padding(.top, dp(14))
        }
        .task { await takeFocus({ focus != nil }, { focus = ExperienceStore.layoutClassic }) }
    }

    private func pick(_ layout: String, _ open: Bool, _ close: DialogClose) {
        guard open else { return later.press() }
        close {
            app.experience.chooseHomeLayout(layout)
            onDismiss()
        }
    }
}

// MARK: - The small pictures of Home

/**
 * A small picture of a layout that moves on its own, slowly and evenly: Classic's focus steps along a row under the featured
 * title, Grid's cards glide up under a category name that stays, and Modern's row slides under the large picture of the title
 * in focus, which changes with it. Drawn in one canvas, so a frame of it costs next to nothing.
 */
private struct HomeLayoutPreview: View {
    let layout: String
    @Environment(\.moriviaTheme) private var theme
    @Environment(\.layoutDirection) private var direction

    /// One round of a picture's four steps, in seconds.
    private static let round = 6.4

    var body: some View {
        let still = Soft.still()
        TimelineView(.animation(paused: still)) { now in
            let seconds = now.date.timeIntervalSinceReferenceDate
            let along = still ? 0 : seconds.truncatingRemainder(dividingBy: Self.round) / Self.round
            Canvas { canvas, size in
                let picture = LayoutPicture(size: size, step: PreviewStep(along), accent: theme.accent)
                switch layout {
                case "grid": picture.grid(&canvas)
                case "modern": picture.modern(&canvas)
                default: picture.classic(&canvas)
                }
            }
        }
        // Home is mirrored on a right-to-left TV, and so are its small pictures.
        .scaleEffect(x: direction == .rightToLeft ? -1 : 1, y: 1)
        .background(Color.black.opacity(0.35))
        .clipShape(RoundedRectangle(cornerRadius: dp(12)))
        .accessibilityHidden(true)
    }
}

/// Where along four even steps the picture is: each step rests, then glides in its last third.
struct PreviewStep: Equatable {
    let step: Int
    /// How far into its glide the step is (eased), 0 to 1.
    let glide: Double

    static let count = 4

    init(_ along: Double) {
        let x = along * Double(Self.count)
        step = min(max(Int(x), 0), Self.count - 1)
        glide = Ease.softBoth(min(max((x - Double(step) - 0.66) / 0.34, 0), 1))
    }
}

private struct LayoutPicture {
    let size: CGSize
    let step: PreviewStep
    let accent: Color

    private var w: CGFloat { size.width }
    private var h: CGFloat { size.height }
    /// The side menu's part of the width.
    private var rail: CGFloat { w * 0.08 }
    private var glide: CGFloat { step.glide }

    private func block(_ x: CGFloat, _ y: CGFloat, _ width: CGFloat, _ height: CGFloat) -> Path {
        Path(roundedRect: CGRect(x: x, y: y, width: width, height: height), cornerRadius: dp(3))
    }

    private func white(_ strength: Double) -> GraphicsContext.Shading { .color(.white.opacity(strength)) }

    private func railDots(_ canvas: inout GraphicsContext) {
        let r = dp(1.6)
        for i in 0..<5 {
            let y = h * (0.2 + CGFloat(i) * 0.14)
            canvas.fill(Path(ellipseIn: CGRect(x: rail / 2 - r, y: y - r, width: r * 2, height: r * 2)), with: white(0.35))
        }
    }

    private func focusRing(_ canvas: inout GraphicsContext, _ path: Path) { canvas.stroke(path, with: white(1), lineWidth: dp(1.5)) }

    func classic(_ canvas: inout GraphicsContext) {
        railDots(&canvas)
        let heroTop = h * 0.07, heroHeight = h * 0.42
        let end = w - w * 0.04
        canvas.fill(block(rail, heroTop, end - rail, heroHeight),
                    with: .linearGradient(Gradient(colors: [.white.opacity(0.06), accent.opacity(0.55)]),
                                          startPoint: CGPoint(x: rail, y: 0), endPoint: CGPoint(x: end, y: 0)))
        canvas.fill(block(rail + w * 0.04, heroTop + heroHeight * 0.34, w * 0.26, heroHeight * 0.12), with: white(0.8))
        canvas.fill(block(rail + w * 0.04, heroTop + heroHeight * 0.55, w * 0.36, heroHeight * 0.08), with: white(0.35))
        // Two rows of posters; focus steps along the first.
        let rowTop = heroTop + heroHeight + h * 0.07
        let poster = CGSize(width: (end - rail) / 6.4, height: h * 0.18)
        let pitch = poster.width * 1.07
        for row in 0..<2 {
            let y = rowTop + CGFloat(row) * (poster.height + h * 0.05)
            canvas.fill(block(rail, y - h * 0.035, w * 0.12, h * 0.018), with: white(0.3))
            for i in 0..<6 {
                canvas.fill(block(rail + CGFloat(i) * pitch, y, poster.width, poster.height), with: white(row == 0 ? 0.22 : 0.14))
            }
        }
        // The last step glides back to the first card, so the round starts again without a jump.
        let at = step.step == PreviewStep.count - 1 ? CGFloat(PreviewStep.count - 1) * (1 - glide) : CGFloat(step.step) + glide
        focusRing(&canvas, block(rail + at * pitch, rowTop, poster.width, poster.height))
    }

    func grid(_ canvas: inout GraphicsContext) {
        railDots(&canvas)
        let columns = 6
        let gap = w * 0.02
        let top = h * 0.2
        let width = (w - rail - w * 0.04 - gap * CGFloat(columns - 1)) / CGFloat(columns)
        let height = width * 1.45
        let pitch = height + gap
        // The cards glide up one row per step, under the category name, which stays at the top.
        let scroll = (CGFloat(step.step) + glide) * pitch
        canvas.drawLayer { cards in
            cards.clip(to: Path(CGRect(x: 0, y: top - gap * 0.5, width: w, height: h)))
            for row in 0..<8 {
                let y = top + CGFloat(row) * pitch - scroll.truncatingRemainder(dividingBy: pitch * CGFloat(PreviewStep.count))
                for i in 0..<columns {
                    cards.fill(block(rail + CGFloat(i) * (width + gap), y, width, height), with: white(row % 4 == 0 ? 0.24 : 0.16))
                }
            }
        }
        canvas.fill(block(rail, h * 0.07, w * 0.2, h * 0.06), with: .color(accent.opacity(0.8)))
    }

    func modern(_ canvas: inout GraphicsContext) {
        // The large picture of the title in focus: its colour moves on with the row.
        let tints = [accent, Color(hex: 0x8A5CF6), Color(hex: 0xE0784A), Color(hex: 0x3FA7D6)]
        let picture = Path(CGRect(x: rail, y: 0, width: w - rail, height: h * 0.72))
        for (tint, part) in [(tints[step.step % tints.count], 1 - step.glide), (tints[(step.step + 1) % tints.count], step.glide)] where part > 0 {
            canvas.fill(picture, with: .linearGradient(Gradient(colors: [tint.opacity(0), tint.opacity(0.6 * part)]),
                                                       startPoint: CGPoint(x: rail, y: 0), endPoint: CGPoint(x: w, y: 0)))
        }
        railDots(&canvas)
        let left = rail + w * 0.04
        canvas.fill(block(left, h * 0.26, w * 0.3, h * 0.06), with: white(0.8))
        canvas.fill(block(left, h * 0.36, w * 0.4, h * 0.04), with: white(0.35))
        // One row under it, sliding a card along per step; the card in focus stays in the first place.
        let poster = CGSize(width: (w - rail) / 5.2, height: h * 0.22)
        let pitch = poster.width * 1.08
        let y = h * 0.66
        canvas.fill(block(left, y - h * 0.05, w * 0.14, h * 0.025), with: white(0.3))
        canvas.drawLayer { cards in
            cards.clip(to: Path(CGRect(x: rail, y: 0, width: w - rail, height: h)))
            for i in 0..<7 {
                cards.fill(block(left + CGFloat(i) * pitch - glide * pitch, y, poster.width, poster.height), with: white(0.22))
            }
        }
        focusRing(&canvas, block(left, y, poster.width, poster.height))
    }
}
