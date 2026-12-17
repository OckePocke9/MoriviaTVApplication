import SwiftUI

// Morivia's own controls for the Siri Remote: glass at rest, white with dark text in focus, as on Android.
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

    func makeBody(configuration: Configuration) -> some View {
        FocusReader<Face>(pressed: configuration.isPressed, label: label)
    }
}

/// Reads whether the button it sits in has focus, and draws [label] for it.
private struct FocusReader<Face: View>: View {
    let pressed: Bool
    let label: (Bool, Bool) -> Face
    @Environment(\.isFocused) private var focused
    var body: some View { label(focused, pressed) }
}

/// A focusable button whose look follows focus: [content] gets whether it has focus.
struct FocusButton<Content: View>: View {
    let action: () -> Void
    var onLongPress: (() -> Void)? = nil
    @ViewBuilder let content: (Bool) -> Content

    var body: some View {
        Button(action: action) { EmptyView() }
            .buttonStyle(FocusButtonStyle { focused, _ in content(focused) })
            .modifier(LongPressAction(action: onLongPress))
    }
}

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
    let action: () -> Void
    @Environment(\.moriviaTheme) private var theme

    init(_ text: String, primary: Bool = false, height: CGFloat = dp(52), width: CGFloat? = nil, action: @escaping () -> Void) {
        self.text = text
        self.primary = primary
        self.height = height
        self.width = width
        self.action = action
    }

    var body: some View {
        FocusButton(action: action) { focused in
            let fill: Color = focused ? .white : (primary ? theme.accent : MoriviaColors.glassButton)
            let ink: Color = focused || (primary && theme.isLight) ? MoriviaColors.inkDark : .white
            Text(text)
                .font(MoriviaText.button)
                .foregroundStyle(ink)
                .lineLimit(1)
                .padding(.horizontal, dp(28))
                .frame(width: width, height: height)
                .frame(minWidth: width == nil ? nil : width)
                .background(Capsule().fill(fill))
                .animation(.easeOut(duration: focusDuration), value: focused)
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
    let onDismiss: () -> Void
    let onPick: (String) -> Void
    @FocusState private var focus: String?

    var body: some View {
        MoriviaDialog(onDismiss: onDismiss) {
            Text(title).font(MoriviaText.title).foregroundStyle(.white).lineLimit(2)
            ScrollView {
                VStack(spacing: dp(8)) {
                    ForEach(choices) { c in
                        FocusButton(action: { onPick(c.id) }) { focused in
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
    let onDismiss: () -> Void
    @ViewBuilder let content: () -> Content

    var body: some View {
        ZStack {
            Color.black.opacity(0.6).ignoresSafeArea()
            VStack(alignment: .leading, spacing: dp(18)) { content() }
                .padding(dp(32))
                .frame(width: width)
                .background(RoundedRectangle(cornerRadius: dp(24)).fill(MoriviaColors.dialog.opacity(0.98)))
        }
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
    let action: () -> Void

    var body: some View {
        FocusButton(action: action) { focused in
            HStack(spacing: dp(16)) {
                if let symbol { Image(systemName: symbol).font(.system(size: dp(18))).frame(width: dp(24)) }
                VStack(alignment: .leading, spacing: dp(3)) {
                    Text(title).font(MoriviaText.rowTitle)
                    if let subtitle { Text(subtitle).font(MoriviaText.small).opacity(focused ? 0.75 : 0.62).lineLimit(3) }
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
    let checked: Bool
    let onChange: (Bool) -> Void
    @Environment(\.moriviaTheme) private var theme

    var body: some View {
        FocusButton(action: { onChange(!checked) }) { focused in
            HStack(spacing: dp(16)) {
                VStack(alignment: .leading, spacing: dp(3)) {
                    Text(title).font(MoriviaText.rowTitle)
                    if let subtitle { Text(subtitle).font(MoriviaText.small).opacity(focused ? 0.75 : 0.62).lineLimit(3) }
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

/// Four digits, typed on the remote's number pad shown on screen.
struct PinPad: View {
    let title: String
    var error: String? = nil
    var resetKey: Int = 0
    let onComplete: (String) -> Void
    let onCancel: () -> Void
    @State private var digits = ""
    @FocusState private var focus: String?

    var body: some View {
        MoriviaDialog(width: dp(400), onDismiss: onCancel) {
            Text(title).font(MoriviaText.title).foregroundStyle(.white).frame(maxWidth: .infinity)
            HStack(spacing: dp(16)) {
                ForEach(0..<4, id: \.self) { i in
                    Circle().fill(i < digits.count ? Color.white : Color.white.opacity(0.2)).frame(width: dp(16), height: dp(16))
                }
            }
            .frame(maxWidth: .infinity)
            Text(error ?? " ").font(MoriviaText.small).foregroundStyle(Color(hex: 0xFF8A8A)).frame(maxWidth: .infinity)
            let keys = ["1", "2", "3", "4", "5", "6", "7", "8", "9", "back", "0", "ok"]
            LazyVGrid(columns: Array(repeating: GridItem(.fixed(dp(76)), spacing: dp(12)), count: 3), spacing: dp(12)) {
                ForEach(keys, id: \.self) { key in
                    FocusButton(action: { press(key) }) { focused in
                        Group {
                            if key == "back" { Image(systemName: "delete.left") }
                            else if key == "ok" { Image(systemName: "xmark") }
                            else { Text(key) }
                        }
                        .font(MoriviaFonts.font(MoriviaFonts.inter, size: dp(22), weight: 600))
                        .foregroundStyle(focused ? MoriviaColors.inkDark : .white)
                        .frame(width: dp(76), height: dp(56))
                        .background(RoundedRectangle(cornerRadius: dp(14)).fill(focused ? Color.white : MoriviaColors.glassButton))
                    }
                    .focused($focus, equals: key)
                }
            }
            .frame(maxWidth: .infinity)
        }
        .onAppear { focus = "5" }
        .onChange(of: resetKey) { _, _ in digits = "" }
    }

    private func press(_ key: String) {
        switch key {
        case "back": if !digits.isEmpty { digits.removeLast() }
        case "ok": onCancel()
        default:
            guard digits.count < 4 else { return }
            digits += key
            if digits.count == 4 {
                let pin = digits
                DispatchQueue.main.asyncAfter(deadline: .now() + 0.15) { onComplete(pin) }
            }
        }
    }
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
