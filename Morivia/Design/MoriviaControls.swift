import SwiftUI

// Morivia's own controls for the Siri Remote: glass at rest, white with dark text in focus.
// tvOS's own lift-and-shine focus look is turned off everywhere; focus is shown the Morivia way.

/// How long focus takes to grow or shrink a card.
let focusDuration = 0.16

/// "Fast navigation" from Appearance: focus jumps without zooming.
private struct ReduceMotionKey: EnvironmentKey { static let defaultValue = false }

extension EnvironmentValues {
    var moriviaReduceMotion: Bool {
        get { self[ReduceMotionKey.self] }
        set { self[ReduceMotionKey.self] = newValue }
    }
}

/// How much a focused item grows; with "Fast navigation" on it keeps its size.
func focusZoom(_ focused: Bool, _ amount: CGFloat, reduce: Bool) -> CGFloat { focused && !reduce ? amount : 1 }

/// A button style that hands the focus state to the label: the label draws itself focused or at rest.
struct FocusButtonStyle<Face: View>: ButtonStyle {
    let label: (Bool, Bool) -> Face
    /// Called as a press of OK begins on the button; its action only comes with the release.
    var onPress: (() -> Void)? = nil

    func makeBody(configuration: Configuration) -> some View {
        FocusReader<Face>(pressed: configuration.isPressed, label: label, onPress: onPress)
    }
}

/// Reads whether the button it sits in has focus, and draws [label] for it.
private struct FocusReader<Face: View>: View {
    let pressed: Bool
    let label: (Bool, Bool) -> Face
    let onPress: (() -> Void)?
    @Environment(\.isFocused) private var focused
    var body: some View {
        label(focused, pressed)
            .onChange(of: pressed) { _, now in if now { onPress?() } }
    }
}

/// A focusable button whose look follows focus: [content] gets whether it has focus.
struct FocusButton<Content: View>: View {
    let action: () -> Void
    var onLongPress: (() -> Void)? = nil
    /// Called as a press of OK begins on the button, before its action (see [HeldKeyGuard]).
    var onPressBegan: (() -> Void)? = nil
    @ViewBuilder let content: (Bool) -> Content

    var body: some View {
        Button(action: action) { EmptyView() }
            .buttonStyle(FocusButtonStyle(label: { focused, _ in content(focused) }, onPress: onPressBegan))
            .modifier(LongPressAction(action: onLongPress))
    }
}

/**
 * For a dialog or pad opened by holding OK: the held key's release may still reach the button that has focus now and
 * pick it at once. When [enabled], an action counts only once a press began after it opened; the one action that can
 * come without a fresh press (the held key's release) does nothing, and a fresh press then works as usual. The port
 * of `ignoreHeldEnter`, which checks the key's down time; tvOS tells when a press begins instead.
 */
struct HeldKeyGuard {
    private var fresh = false
    private var spent = false

    /// A press of OK began on one of the dialog's buttons.
    mutating func pressBegan() { fresh = true }

    /// Whether an action may run now; with [enabled], the first one without a fresh press is swallowed.
    mutating func allows(_ enabled: Bool) -> Bool {
        guard enabled, !fresh, !spent else { return true }
        spent = true
        return false
    }
}

/// How dark the page behind a dialog gets.
let dialogDim = 0.6

/// How dark the page behind the PIN pad gets.
let pinDim = 0.72

/// Holding OK (or Play/Pause) runs [action], when there is one.
struct LongPressAction: ViewModifier {
    let action: (() -> Void)?

    @ViewBuilder
    func body(content: Self.Content) -> some View {
        if let action {
            content
                .simultaneousGesture(LongPressGesture(minimumDuration: 0.6).onEnded { _ in action() })
                .onPlayPauseCommand(perform: action)
        } else {
            content
        }
    }
}

/// Capsule button: glass at rest (or the accent for the main action), white with dark text in focus.
struct CapsuleButton: View {
    let text: String
    var primary = false
    var height: CGFloat = dp(52)
    var width: CGFloat? = nil
    /// New words fade in over the old ones and the button glides to its new width, instead of switching at once.
    var softText = false
    let action: () -> Void
    @Environment(\.moriviaTheme) private var theme

    init(_ text: String, primary: Bool = false, height: CGFloat = dp(52), width: CGFloat? = nil, softText: Bool = false,
         action: @escaping () -> Void) {
        self.text = text
        self.primary = primary
        self.height = height
        self.width = width
        self.softText = softText
        self.action = action
    }

    var body: some View {
        FocusButton(action: action) { focused in
            let fill: Color = focused ? .white : (primary ? theme.accent : MoriviaColors.glassButton)
            let ink: Color = focused || (primary && theme.isLight) ? MoriviaColors.inkDark : .white
            ZStack {
                Text(text)
                    .font(MoriviaText.button)
                    .foregroundStyle(ink)
                    .lineLimit(1)
                    .id(text)
                    .transition(.opacity)
            }
            .padding(.horizontal, dp(28))
            .frame(width: width, height: height)
            .frame(minWidth: width == nil ? nil : width)
            .background(Capsule().fill(fill))
            .animation(.easeOut(duration: focusDuration), value: focused)
            .animation(softText ? .easeOut(duration: railMotion) : nil, value: text)
        }
    }
}

/// A round glass button with one icon; white with a dark icon in focus.
struct IconCapsule: View {
    let symbol: String
    let label: String
    var size: CGFloat = dp(52)
    let action: () -> Void

    var body: some View {
        FocusButton(action: action) { focused in
            Image(systemName: symbol)
                .font(.system(size: size * 0.40, weight: .semibold))
                .foregroundStyle(focused ? MoriviaColors.inkDark : .white)
                .frame(width: size, height: size)
                .background(Circle().fill(focused ? Color.white : MoriviaColors.glassButton))
                .accessibilityLabel(label)
        }
    }
}

/// Morivia's spinner: a short white arc turning over a faint ring.
struct MoriviaSpinner: View {
    var color: Color = .white
    var size: CGFloat = dp(32)

    var body: some View {
        TimelineView(.animation) { context in
            let angle = context.date.timeIntervalSinceReferenceDate.truncatingRemainder(dividingBy: 1) * 360
            ZStack {
                Circle().stroke(color.opacity(0.22), lineWidth: dp(3))
                Circle().trim(from: 0, to: 0.25)
                    .stroke(color, style: StrokeStyle(lineWidth: dp(3), lineCap: .round))
                    .rotationEffect(.degrees(angle - 90))
            }
            .frame(width: size, height: size)
        }
    }
}

/// One choice in a [ChoiceDialog].
struct Choice: Identifiable {
    let id: String
    let label: String
    var detail: String? = nil
}

/// A list of choices in a dialog; the selected one is marked and has focus first.
struct ChoiceDialog: View {
    let title: String
    let choices: [Choice]
    var selected: String? = nil
    var mark = true
    /// Opened by a key that may still be held: OK picks nothing until it is pressed anew (see [HeldKeyGuard]).
    var ignoreHeldKey = false
    /// How dark the page behind gets; 0 when the screen behind draws its own dim, so it can stay while one dialog
    /// leads to the next.
    var dim: Double = dialogDim
    let onDismiss: () -> Void
    let onPick: (String) -> Void
    @FocusState private var focus: String?
    @State private var held = HeldKeyGuard()

    var body: some View {
        MoriviaDialog(dim: dim, onDismiss: onDismiss) {
            Text(title).font(MoriviaText.title).foregroundStyle(.white).lineLimit(2)
            ScrollView {
                VStack(spacing: dp(8)) {
                    ForEach(choices) { c in
                        FocusButton(action: { if held.allows(ignoreHeldKey) { onPick(c.id) } },
                                    onPressBegan: { held.pressBegan() }) { focused in
                            HStack(spacing: dp(14)) {
                                VStack(alignment: .leading, spacing: dp(2)) {
                                    Text(c.label).font(MoriviaText.rowTitle)
                                    if let d = c.detail { Text(d).font(MoriviaText.small).opacity(0.7) }
                                }
                                Spacer(minLength: 0)
                                if mark && c.id == selected { Image(systemName: "checkmark").font(.system(size: dp(16), weight: .bold)) }
                            }
                            .foregroundStyle(focused ? MoriviaColors.inkDark : .white)
                            .padding(.horizontal, dp(20))
                            .frame(minHeight: dp(48))
                            .background(RoundedRectangle(cornerRadius: dp(14)).fill(focused ? Color.white : MoriviaColors.glassRest))
                        }
                        .focused($focus, equals: c.id)
                    }
                }
                .padding(dp(6))
            }
            .frame(maxHeight: dp(380))
        }
        .onAppear { focus = selected ?? choices.first?.id }
    }
}

/// A dialog card over a dimmed page. Menu (Back) closes it.
struct MoriviaDialog<Content: View>: View {
    var width: CGFloat = dp(460)
    /// How dark the page behind gets (see [dialogDim]); 0 when the screen behind draws the dim itself.
    var dim: Double = dialogDim
    let onDismiss: () -> Void
    @ViewBuilder let content: () -> Content
    @Environment(AppModel.self) private var app: AppModel?
    @State private var opened = false

    var body: some View {
        let reduce = app?.settings.reduceMotion ?? false
        ZStack {
            Color.black.opacity(dim).ignoresSafeArea()
            VStack(alignment: .leading, spacing: dp(18)) { content() }
                .padding(dp(32))
                .frame(width: width)
                .background(RoundedRectangle(cornerRadius: dp(24)).fill(MoriviaColors.dialog.opacity(0.98)))
                // The card opens softly, as Android's dialogs: it grows the last bit into place while it fades in.
                .scaleEffect(opened || reduce ? 1 : 0.94)
                .opacity(opened || reduce ? 1 : 0)
        }
        .onAppear { withAnimation(reduce ? nil : .easeOut(duration: railMotion)) { opened = true } }
        .focusSection()
        .onExitCommand(perform: onDismiss)
        .transition(.opacity)
    }
}

/// A row in a settings list: a title, an optional line under it and an optional value on the right.
struct SettingRow: View {
    let title: String
    var subtitle: String? = nil
    var value: String? = nil
    var symbol: String? = nil
    /// A new subtitle fades in over the old one instead of switching at once.
    var softSubtitle = false
    let action: () -> Void

    var body: some View {
        FocusButton(action: action) { focused in
            HStack(spacing: dp(16)) {
                if let symbol { Image(systemName: symbol).font(.system(size: dp(18))).frame(width: dp(24)) }
                VStack(alignment: .leading, spacing: dp(3)) {
                    Text(title).font(MoriviaText.rowTitle)
                    if let subtitle { RowSubtitle(text: subtitle, focused: focused, soft: softSubtitle) }
                }
                Spacer(minLength: dp(12))
                if let value { Text(value).font(MoriviaText.body).opacity(0.75).lineLimit(1) }
            }
            .foregroundStyle(focused ? MoriviaColors.inkDark : .white)
            .padding(.horizontal, dp(20))
            .padding(.vertical, dp(12))
            .frame(maxWidth: .infinity, minHeight: dp(56), alignment: .leading)
            .background(RoundedRectangle(cornerRadius: dp(14)).fill(focused ? Color.white : MoriviaColors.glassRest))
        }
    }
}

/// A row with a switch on the right.
struct SettingToggle: View {
    let title: String
    var subtitle: String? = nil
    /// A new subtitle fades in over the old one instead of switching at once.
    var softSubtitle = false
    let checked: Bool
    let onChange: (Bool) -> Void
    @Environment(\.moriviaTheme) private var theme

    var body: some View {
        FocusButton(action: { onChange(!checked) }) { focused in
            HStack(spacing: dp(16)) {
                VStack(alignment: .leading, spacing: dp(3)) {
                    Text(title).font(MoriviaText.rowTitle)
                    if let subtitle { RowSubtitle(text: subtitle, focused: focused, soft: softSubtitle) }
                }
                Spacer(minLength: dp(12))
                ZStack(alignment: checked ? .trailing : .leading) {
                    Capsule().fill(checked ? theme.accent : Color.white.opacity(0.25)).frame(width: dp(44), height: dp(24))
                    Circle().fill(.white).frame(width: dp(18), height: dp(18)).padding(.horizontal, dp(3))
                }
                .animation(.easeOut(duration: 0.16), value: checked)
            }
            .foregroundStyle(focused ? MoriviaColors.inkDark : .white)
            .padding(.horizontal, dp(20))
            .padding(.vertical, dp(12))
            .frame(maxWidth: .infinity, minHeight: dp(56), alignment: .leading)
            .background(RoundedRectangle(cornerRadius: dp(14)).fill(focused ? Color.white : MoriviaColors.glassRest))
        }
    }
}

/// The line under a row's title; with [soft], a new line fades in over the old one.
private struct RowSubtitle: View {
    let text: String
    let focused: Bool
    let soft: Bool

    var body: some View {
        ZStack(alignment: .leading) {
            Text(text).font(MoriviaText.small).opacity(focused ? 0.75 : 0.62).lineLimit(3)
                .id(text)
                .transition(.opacity)
        }
        .animation(soft ? .easeOut(duration: railMotion) : nil, value: text)
    }
}

/// Four digits, typed on the remote's number pad shown on screen.
struct PinPad: View {
    let title: String
    var error: String? = nil
    var resetKey: Int = 0
    /// Opened by a key that may still be held: OK does nothing here until it is pressed anew (see [HeldKeyGuard]).
    var ignoreHeldKey = false
    /// False when the screen behind dims itself, so a dialog before the pad and the pad share one dim that never blinks.
    var scrim = true
    let onComplete: (String) -> Void
    let onCancel: () -> Void
    @Environment(AppModel.self) private var app: AppModel?
    @State private var digits = ""
    // The last digit's dot is let grow in fully before the pad answers: the next step (confirm, or a wrong PIN) then
    // clears every dot and changes the words together, instead of the last dot flicking in and out at once.
    @State private var answering = false
    @State private var shown = true
    @State private var held = HeldKeyGuard()
    @FocusState private var focus: String?

    @State private var opened = false
    @Environment(\.moriviaSurfaces) private var surfaces

    private static let length = 4
    private static let keys: [[String]] = [["1", "2", "3"], ["4", "5", "6"], ["7", "8", "9"], ["cancel", "0", "back"]]

    var body: some View {
        let reduce = app?.settings.reduceMotion ?? false
        let shape = RoundedRectangle(cornerRadius: dp(20))
        ZStack {
            Color.black.opacity(scrim ? pinDim : 0).ignoresSafeArea()
            VStack(spacing: 0) {
                // Choose, then confirm: the old words fade out and lift away, then the new ones settle in.
                PinTitle(title: title, reduce: reduce)
                Spacer().frame(height: dp(22))
                HStack(spacing: dp(14)) {
                    ForEach(0..<Self.length, id: \.self) { i in
                        let filled = i < digits.count
                        // The box waiting for the next digit lights up; a digit's dot grows and fades in. Cleared for the
                        // next step (choose, then confirm) they fade away together.
                        let next: Double = i == digits.count ? 1 : 0
                        let box = RoundedRectangle(cornerRadius: dp(12))
                        ZStack {
                            Circle().fill(Color.white)
                                .frame(width: dp(14), height: dp(14))
                                .scaleEffect(filled ? 1 : 0.4)
                                .opacity(filled ? 1 : 0)
                        }
                        .frame(width: dp(52), height: dp(60))
                        .background(box.fill(surfaces.black ? Color.black : MoriviaColors.glassRest))
                        .overlay(box.strokeBorder(Color.white.opacity(0.12 + 0.88 * next), lineWidth: dp(2)))
                    }
                }
                .animation(reduce ? nil : .easeOut(duration: railMotion), value: digits)
                Spacer().frame(height: dp(12))
                // A wrong PIN's message fades in and out instead of switching.
                ZStack {
                    Text(error ?? " ").font(MoriviaText.small).foregroundStyle(Color(hex: 0xFF8A8A))
                        .multilineTextAlignment(.center)
                        .id(error ?? " ")
                        .transition(.opacity)
                }
                .frame(maxWidth: .infinity)
                .animation(reduce ? nil : .easeOut(duration: railMotion), value: error)
                Spacer().frame(height: dp(12))
                ForEach(Self.keys, id: \.self) { row in
                    HStack(spacing: dp(12)) {
                        ForEach(row, id: \.self) { key in
                            PadKey(key: key, action: { if held.allows(ignoreHeldKey) { press(key, reduce: reduce) } },
                                   onPressBegan: { held.pressBegan() })
                                .focused($focus, equals: key)
                        }
                    }
                    Spacer().frame(height: dp(12))
                }
            }
            .padding(dp(32))
            .frame(width: dp(420))
            .background(shape.fill(surfaces.dialog))
            .overlay(shape.strokeBorder(surfaces.edge, lineWidth: dp(1)))
            // The pad opens softly, like the dialogs: it fades in and grows the last bit into place.
            .scaleEffect(opened || reduce ? 1 : 0.94)
            .opacity(opened || reduce ? 1 : 0)
            .focusSection()
        }
        .onExitCommand(perform: onCancel)
        .onAppear {
            shown = true
            focus = "1"
            withAnimation(reduce ? nil : .easeOut(duration: railMotion)) { opened = true }
        }
        .onDisappear { shown = false }
        .onChange(of: resetKey) { _, _ in digits = ""; answering = false }
    }

    private func press(_ key: String, reduce: Bool) {
        guard shown, !answering else { return }
        switch key {
        case "back": if !digits.isEmpty { digits.removeLast() }
        case "cancel": onCancel()
        default:
            guard digits.count < Self.length else { return }
            digits += key
            if digits.count == Self.length {
                let pin = digits
                answering = true
                DispatchQueue.main.asyncAfter(deadline: .now() + (reduce ? 0 : railMotion)) {
                    answering = false
                    // Closed meanwhile (Back): the PIN typed changes nothing.
                    if shown { onComplete(pin) }
                }
            }
        }
    }
}

/// One key of the PIN pad: a pill, glass at rest and white in focus; Cancel in words, the last key a backspace.
private struct PadKey: View {
    let key: String
    let action: () -> Void
    var onPressBegan: (() -> Void)? = nil

    init(key: String, action: @escaping () -> Void, onPressBegan: (() -> Void)? = nil) {
        self.key = key
        self.action = action
        self.onPressBegan = onPressBegan
    }

    var body: some View {
        FocusButton(action: action, onPressBegan: onPressBegan) { focused in
            let ink: Color = focused ? MoriviaColors.inkDark : .white
            Group {
                switch key {
                case "back":
                    Image(systemName: "delete.left").font(.system(size: dp(20), weight: .semibold))
                        .accessibilityLabel(L("pin_delete"))
                case "cancel":
                    Text(L("pin_cancel")).font(MoriviaText.body)
                default:
                    Text(key).font(MoriviaText.button)
                }
            }
            .foregroundStyle(ink)
            .frame(width: dp(104), height: dp(52))
            .background(Capsule().fill(focused ? Color.white : MoriviaColors.glassButton))
            // Focus moves over the keys as softly as over every other button.
            .animation(.easeOut(duration: focusDuration), value: focused)
        }
    }
}

/**
 * The PIN pad's heading. A new one comes in with a fade-through: the old words fade out and lift away, then the new
 * ones settle in from a little below, so the two are never half-seen on top of each other.
 */
private struct PinTitle: View {
    let title: String
    let reduce: Bool

    var body: some View {
        ZStack {
            Text(title)
                .font(MoriviaText.heading)
                .foregroundStyle(.white)
                .multilineTextAlignment(.center)
                .id(title)
                .transition(.asymmetric(
                    // In over the last 65 %, eased, from a little below.
                    insertion: AnyTransition.opacity.combined(with: .offset(y: dp(8)))
                        .animation(.timingCurve(0, 0, 0.2, 1, duration: Self.duration * 0.65).delay(Self.duration * 0.35)),
                    // Out over the first 40 %, eased, lifting away.
                    removal: AnyTransition.opacity.combined(with: .offset(y: -dp(8)))
                        .animation(.timingCurve(0.4, 0, 0.2, 1, duration: Self.duration * 0.4))))
        }
        .frame(maxWidth: .infinity)
        .animation(reduce ? nil : .linear(duration: Self.duration), value: title)
    }

    private static let duration = 0.38
}

/// A short message in a glass pill.
struct NoticePill: View {
    let text: String
    var body: some View {
        Text(text)
            .font(MoriviaText.body)
            .foregroundStyle(.white)
            .padding(.horizontal, dp(26))
            .padding(.vertical, dp(14))
            .background(Capsule().fill(MoriviaColors.dialog.opacity(0.96)))
    }
}
