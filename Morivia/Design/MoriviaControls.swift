import SwiftUI

// Morivia's own controls for the Siri Remote: glass at rest, white with dark text in focus.
// tvOS's own lift-and-shine focus look is turned off everywhere; focus is shown the Morivia way.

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
            // Focus lights every control up as softly as the side menu does.
            .animation(Soft.motion(), value: focused)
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
    /// OK was held down long enough for [onLongPress]: letting go of it is no press of its own.
    @State private var held = false

    var body: some View {
        Button {
            if held { held = false } else { action() }
        } label: {
            EmptyView()
        }
        .buttonStyle(FocusButtonStyle(label: { focused, _ in content(focused) }, onPress: pressBegan))
        .modifier(LongPressAction(action: onLongPress, onHeld: { held = true }))
    }

    private func pressBegan() {
        held = false
        onPressBegan?()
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

/// How a [MoriviaDialog] dims the page behind it.
enum DialogDim {
    /// The dialog draws a dim that fades in and out together with its card.
    case soft
    /// No dim of the dialog's own: the screen behind draws it, so it can stay while one dialog leads to the next.
    case outside
}

/// How dark the page behind a dialog gets.
let dialogDim = 0.6

/// How dark the page behind the PIN pad gets.
let pinDim = 0.72

/// Holding OK (or Play/Pause) runs [action], when there is one.
struct LongPressAction: ViewModifier {
    let action: (() -> Void)?
    /// Told before [action] when it was OK that was held.
    var onHeld: () -> Void = {}

    @ViewBuilder
    func body(content: Self.Content) -> some View {
        if let action {
            content
                .simultaneousGesture(LongPressGesture(minimumDuration: 0.5).onEnded { _ in
                    onHeld()
                    action()
                })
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
    /// Words too long for the room left get smaller to fit instead of being cut; words that fit keep their size.
    var fit = false
    /// False: grey and dimmed, it cannot take focus and a press does nothing (394); the change glides.
    var enabled = true
    let action: () -> Void
    @Environment(\.moriviaTheme) private var theme

    /// How much a button that is off is dimmed.
    private static let offDim = 0.5

    init(_ text: String, primary: Bool = false, height: CGFloat = dp(52), width: CGFloat? = nil, softText: Bool = false,
         fit: Bool = false, enabled: Bool = true, action: @escaping () -> Void) {
        self.text = text
        self.primary = primary
        self.height = height
        self.width = width
        self.softText = softText
        self.fit = fit
        self.enabled = enabled
        self.action = action
    }

    var body: some View {
        FocusButton(action: action) { focused in
            let fill: Color = focused ? .white : (primary && enabled ? theme.accent : MoriviaColors.glassButton)
            let ink: Color = focused || (primary && theme.isLight) ? MoriviaColors.inkDark : .white
            ZStack {
                Text(text)
                    .font(MoriviaText.button)
                    .foregroundStyle(ink)
                    .lineLimit(1)
                    .minimumScaleFactor(fit ? 9 / 16 : 1)
                    .id(softText ? text : "")
                    .transition(.opacity)
            }
            .padding(.horizontal, dp(28))
            .frame(width: width, height: height)
            .background(Capsule().fill(fill))
            .clipShape(Capsule())
            .opacity(enabled ? 1 : 1 - Self.offDim)
            .modifier(ThemeGlide(value: theme))
            .animation(Soft.motion(), value: enabled)
            .animation(softText ? Soft.motion() : nil, value: text)
        }
        .disabled(!enabled)
    }
}

/// A round glass button with one icon; white with a dark icon in focus.
struct IconCapsule: View {
    let glyph: MoriviaGlyph
    let label: String
    var size: CGFloat = dp(52)
    let action: () -> Void

    var body: some View {
        FocusButton(action: action) { focused in
            MoriviaIcon(glyph, size: size * 0.44)
                .foregroundStyle(focused ? MoriviaColors.inkDark : .white)
                .frame(width: size, height: size)
                .background(Circle().fill(focused ? Color.white : MoriviaColors.glassButton))
                .accessibilityElement()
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

/// A glass capsule that shows what is chosen and opens a list of choices.
/// The small heading above the value says what is being chosen.
struct FilterChip: View {
    let label: String
    let value: String
    let action: () -> Void

    var body: some View {
        FocusButton(action: action) { focused in
            HStack(spacing: dp(14)) {
                VStack(alignment: .leading, spacing: 0) {
                    Text(label).font(MoriviaText.small)
                        .foregroundStyle(focused ? MoriviaColors.inkDark.opacity(0.6) : MoriviaColors.textTertiary)
                    Text(value).font(MoriviaText.body)
                        .foregroundStyle(focused ? MoriviaColors.inkDark : .white)
                }
                .lineLimit(1)
                MoriviaIcon(MoriviaIcons.chevronDown, size: dp(20)).foregroundStyle(focused ? MoriviaColors.inkDark : .white)
            }
            .padding(.leading, dp(26))
            .padding(.trailing, dp(20))
            .frame(height: dp(60))
            .background(Capsule().fill(focused ? Color.white : MoriviaColors.glassButton))
        }
    }
}

/// A small capsule in a row of choices: the chosen one in the theme colour, white in focus.
struct SelectChip: View {
    let text: String
    let selected: Bool
    /// A chip that opens a list of choices carries the same arrow as the other pickers.
    var opensList = false
    /// At least so wide, its name in the middle, where the chip stands over or under something wider.
    var least: CGFloat? = nil
    let action: () -> Void
    @Environment(\.moriviaTheme) private var theme

    var body: some View {
        FocusButton(action: action) { focused in
            let ink: Color = focused || (selected && theme.isLight) ? MoriviaColors.inkDark : .white
            HStack(spacing: dp(8)) {
                Text(text).font(MoriviaText.body).lineLimit(1)
                if opensList { MoriviaIcon(MoriviaIcons.chevronDown, size: dp(20)) }
            }
            .foregroundStyle(ink)
            .padding(.horizontal, dp(22))
            .frame(minWidth: least)
            .frame(height: dp(44))
            .background(Capsule().fill(focused ? Color.white : selected ? theme.accent : MoriviaColors.glassButton))
            .accessibilityAddTraits(selected ? .isSelected : [])
        }
    }
}

/// One choice in a [ChoiceDialog].
struct Choice: Identifiable {
    let id: String
    let label: String
    var detail: String? = nil
}

/// A row of a [ChoiceDialog]: clear at rest, white in focus, with a tick when it is the chosen one.
struct ChoiceRow: View {
    let choice: Choice
    let chosen: Bool
    let focused: Bool

    var body: some View {
        HStack(spacing: dp(12)) {
            VStack(alignment: .leading, spacing: 0) {
                SoftChange(value: choice.label) { Text($0).font(MoriviaText.body) }
                    .foregroundStyle(focused ? MoriviaColors.inkDark : .white)
                if let detail = choice.detail {
                    Text(detail).font(MoriviaText.small)
                        .foregroundStyle(focused ? MoriviaColors.inkDark.opacity(0.7) : MoriviaColors.textSecondary)
                }
            }
            .lineLimit(1)
            .frame(maxWidth: .infinity, alignment: .leading)
            if chosen {
                MoriviaIcon(MoriviaIcons.check, size: dp(22)).foregroundStyle(focused ? MoriviaColors.inkDark : .white)
            }
        }
        .padding(.horizontal, dp(20))
        .padding(.vertical, dp(10))
        .frame(minHeight: dp(56))
        .background(RoundedRectangle(cornerRadius: dp(16)).fill(Color.white.opacity(focused ? 1 : 0)))
        // Said only of the chosen one: a menu's rows (Cancel, Delete) are not "not selected" (395).
        .accessibilityAddTraits(chosen ? .isSelected : [])
    }
}

/// A list as high as what is in it, up to [most]; higher ones scroll.
struct FittingScroll<Content: View>: View {
    let most: CGFloat
    @ViewBuilder let content: () -> Content
    @State private var height: CGFloat = 0
    @State private var measured = false

    var body: some View {
        ScrollView {
            content().background(GeometryReader { room in
                Color.clear
                    .onAppear { height = room.size.height }
                    .onChange(of: room.size.height) { _, now in height = now }
            })
        }
        .frame(height: min(height, most))
        // Rows that come or go let it grow and shrink softly; the first measure is where it starts.
        .animation(measured ? Soft.motion() : nil, value: height)
        .onChange(of: height) { _, _ in Task { measured = true } }
    }
}

/// A list of choices in a dialog. It opens on the chosen one; picking closes it.
struct ChoiceDialog: View {
    let title: String
    let choices: [Choice]
    var selected: String? = nil
    /// False for a menu: [selected] only says where focus starts, without a tick.
    var mark = true
    /// Opened by a key that may still be held: OK picks nothing until it is pressed anew (see [HeldKeyGuard]).
    var ignoreHeldKey = false
    var dim: DialogDim = .soft
    /// Called as the card starts to fade out, with the choice picked, or nil when it was closed with Back.
    var onClosing: ((String?) -> Void)? = nil
    /// Runs before the card starts to fade, with the choice picked, while it still stands still.
    var beforeClose: ((String?) async -> Void)? = nil
    /// Called as the card starts to open, so a page's own dim can start with it.
    var onOpening: (() -> Void)? = nil
    /// Back while the card closes on a pick (397): the choice is taken back, [onPick] is not called and the dialog closes as
    /// with Back. nil: the pick stands.
    var onTakenBack: ((String) -> Void)? = nil
    /// Choices that act in place: picking one leaves the dialog open, so its new name shows at once.
    var stays: Set<String> = []
    /// A few quiet lines under the title, such as what a deletion takes with it (382); none when nil.
    var message: String? = nil
    /// What the choices are about is gone: the dialog closes by itself, as softly as with Back.
    var gone = false
    let onDismiss: () -> Void
    let onPick: (String) -> Void
    @FocusState private var focus: String?
    @State private var held = HeldKeyGuard()
    /// The choice that closes the dialog, known before the card fades so the screen behind can follow at once.
    @State private var picking: String?
    @State private var takenBack = false
    /// Where in the list focus stands, for when the row it is on goes.
    @State private var focusAt = 0

    var body: some View {
        let closing: (() -> Void)? = onClosing.map { tell in { tell(picking) } }
        let before: (() async -> Void)? = beforeClose.map { wait in { await wait(picking) } }
        MoriviaDialog(width: dp(560), dim: dim, spacing: 0, onClosing: closing, beforeClose: before,
                      onOpening: onOpening, onBackClosing: takeBack, gone: gone, onDismiss: onDismiss) {
            Text(title).font(MoriviaText.title).foregroundStyle(.white)
            if let message {
                Text(message).font(MoriviaText.small).foregroundStyle(MoriviaColors.textSecondary).padding(.top, dp(10))
            }
            DialogCloser { close in
                ScrollViewReader { reader in
                    FittingScroll(most: dp(372)) {
                        VStack(spacing: dp(8)) {
                            ForEach(choices) { choice in
                                FocusButton(action: { pick(choice.id, close) }, onPressBegan: { held.pressBegan() }) { focused in
                                    ChoiceRow(choice: choice, chosen: mark && choice.id == selected, focused: focused)
                                }
                                .focused($focus, equals: choice.id)
                                // Picked, the card closes as it stands: no other row takes the light any more (397).
                                .disabled(picking != nil && picking != choice.id)
                                .id(choice.id)
                                .transition(.opacity)
                            }
                        }
                        .animation(Soft.motion(), value: choices.map(\.id))
                    }
                    // What another device changes meanwhile comes and goes softly, and focus on a row that goes moves to the
                    // nearest one (397).
                    .onChange(of: focus) { _, now in if let now, let at = choices.firstIndex(where: { $0.id == now }) { focusAt = at } }
                    .onChange(of: choices.map(\.id)) { before, now in
                        guard before.indices.contains(focusAt), !now.contains(before[focusAt]), !now.isEmpty else { return }
                        focus = now[min(focusAt, now.count - 1)]
                    }
                    .onAppear {
                        guard let start else { return }
                        reader.scrollTo(start, anchor: .center)
                        focus = start
                    }
                }
            }
            .padding(.top, dp(18))
        }
    }

    private var start: String? { choices.contains { $0.id == selected } ? selected : choices.first?.id }

    private func pick(_ id: String, _ close: DialogClose) {
        guard held.allows(ignoreHeldKey) else { return }
        if stays.contains(id) { return onPick(id) }
        // The first pick counts: the card is closing already (397).
        if picking != nil { return }
        picking = id
        close {
            picking = nil
            let back = takenBack
            takenBack = false
            if back { onDismiss() } else { onPick(id) }
        }
    }

    private func takeBack() {
        guard let onTakenBack, let picking, !takenBack else { return }
        takenBack = true
        onTakenBack(picking)
    }
}

/// Closes the dialog around it softly, then runs what is given (such as the pick that closes it).
struct DialogClose {
    let run: @MainActor (@escaping () -> Void) -> Void
    @MainActor func callAsFunction(_ then: @escaping () -> Void) { run(then) }
}

private struct DialogCloseKey: EnvironmentKey { static let defaultValue = DialogClose { $0() } }
private struct InDialogKey: EnvironmentKey { static let defaultValue = false }

extension EnvironmentValues {
    var dialogClose: DialogClose {
        get { self[DialogCloseKey.self] }
        set { self[DialogCloseKey.self] = newValue }
    }
    /// True inside a [MoriviaDialog]: its rows are not the settings that Settings gives focus back to.
    var inDialog: Bool {
        get { self[InDialogKey.self] }
        set { self[InDialogKey.self] = newValue }
    }
}

/// Hands what is in a dialog the way to close it.
struct DialogCloser<Content: View>: View {
    @ViewBuilder let content: (DialogClose) -> Content
    @Environment(\.dialogClose) private var close
    var body: some View { content(close) }
}

/// A button that closes its dialog: the card fades out first, then [action] runs.
struct ClosingButton: View {
    let text: String
    var primary = false
    let action: () -> Void
    @Environment(\.dialogClose) private var close

    init(_ text: String, primary: Bool = false, action: @escaping () -> Void) {
        self.text = text
        self.primary = primary
        self.action = action
    }

    var body: some View { CapsuleButton(text, primary: primary) { close(action) } }
}

/**
 * Morivia's dialog: a dark rounded card over a dimmed page. Menu (Back) closes it. It opens softly, fading in and growing the
 * last bit into place, and closing plays that backwards before the dialog goes: Back here, and a pick in the dialogs that
 * close on one (see [DialogClose]). Whatever closes it runs once the card has faded out.
 */
struct MoriviaDialog<Content: View>: View {
    var width: CGFloat = dp(520)
    var dim: DialogDim = .soft
    /// The room between the parts of the card.
    var spacing: CGFloat = dp(18)
    /// A colour to edge the card with, such as a service's own colour; none by default.
    var accent: Color? = nil
    /// Where the card stands from the top, for a card with a field; nil: in the middle of the screen.
    var top: CGFloat? = nil
    /// Called as the card starts to fade out, whatever closes it, so the screen behind can fade its dim with it.
    var onClosing: (() -> Void)? = nil
    /// Runs once a close is asked for, while the card still stands still: what comes next can be built and drawn first.
    var beforeClose: (() async -> Void)? = nil
    /// Called as the card starts to open, so a page's own dim can start with it.
    var onOpening: (() -> Void)? = nil
    /// Back while the card is closing already.
    var onBackClosing: (() -> Void)? = nil
    /// What the dialog is about is gone (395): it closes by itself, as softly as with Back.
    var gone = false
    let onDismiss: () -> Void
    @ViewBuilder let content: () -> Content
    @Environment(\.moriviaSurfaces) private var surfaces
    @State private var opened = false
    @State private var closing = false

    /// So many frames the card is drawn unseen, its room and its place found, before it opens.
    private let drawnFrames = 2

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: dp(20))
        let edge: Color = accent ?? (surfaces.black ? surfaces.edge : .clear)
        ZStack(alignment: top == nil ? .center : .top) {
            Color.black.opacity(dim == .soft && opened ? dialogDim : 0).ignoresSafeArea()
            VStack(alignment: .leading, spacing: spacing) { content() }
                .padding(dp(32))
                .frame(width: width, alignment: .leading)
                .background(shape.fill(surfaces.dialog))
                .overlay(shape.strokeBorder(edge, lineWidth: accent == nil ? dp(1) : dp(2)))
                .clipShape(shape)
                .modifier(WholeOnScreen())
                .scaleEffect(opened ? 1 : 0.94)
                .fadedWhole(opened ? 1 : barelyThere)
                .padding(.top, top ?? 0)
        }
        .environment(\.dialogClose, DialogClose { close($0) })
        .environment(\.inDialog, true)
        .environment(\.settingsPlace, nil)
        .focusSection()
        .onExitCommand { if closing { onBackClosing?() } else { close(onDismiss) } }
        .onChange(of: gone) { _, now in if now { close(onDismiss) } }
        .task {
            // Its first heavy frame is over before anything moves.
            await Frames.next(drawnFrames)
            // Closed (Back) before it was drawn: it does not open any more.
            if closing || Task.isCancelled { return }
            onOpening?()
            withAnimation(Soft.motion()) { opened = true }
        }
        // It has its own opening and closing; taken away by what is around it, it still fades where that fades.
        .transition(.asymmetric(insertion: .identity, removal: .opacity))
    }

    private func close(_ then: @escaping () -> Void) {
        if closing { return }
        closing = true
        if beforeClose == nil { onClosing?() }
        Task { @MainActor in
            if let beforeClose {
                await beforeClose()
                onClosing?()
            }
            await moving(Soft.motion()) { opened = false }
            closing = false
            then()
            // Still here (what ran kept the dialog open): it comes back.
            await Frames.next()
            withAnimation(Soft.motion()) { opened = true }
        }
    }
}

/// A dialog over the whole screen, from a page that is only a part of it. The dialog opens and closes itself; the cover it lies
/// in comes and goes unseen.
private struct OverDialog<Value: Equatable, Dialog: View>: ViewModifier {
    let value: Value?
    @ViewBuilder let dialog: (Value) -> Dialog
    @Environment(\.settingsPlace) private var place
    @State private var shown = false
    @State private var kept: Value?
    /// The setting that opened the dialog.
    @State private var opener: String?

    /// So many frames after the dialog the setting that opened it usually has focus again by itself.
    private let backByItself = 8

    func body(content: Content) -> some View {
        content
            .fullScreenCover(isPresented: $shown, onDismiss: giveBack) {
                ZStack {
                    if let now = value ?? kept { dialog(now) }
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .ignoresSafeArea()
                .environment(\.settingsPlace, nil)
                .presentationBackground(.clear)
            }
            .onChange(of: value, initial: true) { _, now in
                if let now { kept = now }
                if now != nil && !shown, let place, place.hasFocus { opener = place.focus.wrappedValue }
                if shown != (now != nil) { atOnce { shown = now != nil } }
            }
    }

    /// In Settings focus goes back to the setting that opened the dialog, not to the list of sections.
    private func giveBack() {
        guard let place, let opener else { return }
        self.opener = nil
        Task { @MainActor in
            await Frames.next(backByItself)
            if !place.hasFocus && !shown { place.focus.wrappedValue = opener }
        }
    }
}

extension View {
    /// Shows [dialog] over the whole screen for as long as there is a [value].
    func overDialog<Value: Equatable, Dialog: View>(_ value: Value?, @ViewBuilder dialog: @escaping (Value) -> Dialog) -> some View {
        modifier(OverDialog(value: value, dialog: dialog))
    }

    /// Shows [dialog] over the whole screen while [shown].
    func overDialog<Dialog: View>(when shown: Bool, @ViewBuilder dialog: @escaping () -> Dialog) -> some View {
        modifier(OverDialog(value: shown ? true : nil, dialog: { (_: Bool) in dialog() }))
    }
}

/// A card or page too high for the screen (long words in large text) is drawn a little smaller, all of it, so nothing at
/// its end is cut off (395); one that fits is as it was.
struct WholeOnScreen: ViewModifier {
    /// The least room between such a card and the edge of the screen.
    var edge: CGFloat = dp(6)
    @State private var height: CGFloat = 0

    func body(content: Content) -> some View {
        let room = UIScreen.main.bounds.height - 2 * edge
        let fit = height > room ? room / height : 1
        content
            .fixedSize(horizontal: false, vertical: true)
            .background(GeometryReader { place in
                Color.clear
                    .onAppear { height = place.size.height }
                    .onChange(of: place.size.height) { _, now in height = now }
            })
            .scaleEffect(fit)
            .frame(height: height > room ? room : nil)
    }
}

/// Where a section of Settings keeps its focus: the section's name, the page's own focus, and how wide the settings are.
struct SettingsPlace {
    let section: String
    let focus: FocusState<String?>.Binding
    let width: CGFloat

    func key(_ name: String) -> String { section + "/" + name }

    /// Gives focus to the setting [name] once the dialog that took the focused row away has gone.
    @MainActor func give(_ name: String) {
        let focus = self.focus, key = self.key(name)
        Task { @MainActor in
            await takeFocus({ focus.wrappedValue == key }, { focus.wrappedValue = key })
        }
    }

    /// Whether one of this section's settings has focus.
    var hasFocus: Bool { focus.wrappedValue?.hasPrefix(section + "/") == true }
}

private struct SettingsPlaceKey: EnvironmentKey { static let defaultValue: SettingsPlace? = nil }

/// The first setting of the section shown, for focus that comes into it.
struct FirstSetting: PreferenceKey {
    static let defaultValue: String? = nil
    static func reduce(value: inout String?, nextValue: () -> String?) { value = value ?? nextValue() }
}

extension EnvironmentValues {
    /// The section of Settings around; nil on every other page and in dialogs.
    var settingsPlace: SettingsPlace? {
        get { self[SettingsPlaceKey.self] }
        set { self[SettingsPlaceKey.self] = newValue }
    }
}

extension View {
    /// A setting that Settings can give focus back to, by the name it has in its section.
    func settingsFocus(_ name: String) -> some View { modifier(SettingsFocusMark(name: name)) }
}

private struct SettingsFocusMark: ViewModifier {
    let name: String
    @Environment(\.settingsPlace) private var place

    @ViewBuilder func body(content: Content) -> some View {
        if let place {
            content.focused(place.focus, equals: place.key(name)).preference(key: FirstSetting.self, value: place.key(name))
        } else {
            content
        }
    }
}

/// Shows [content] for [value]; a new value fades in over the one before it, where it stands.
struct SoftChange<Value: Hashable, Shown: View>: View {
    let value: Value
    var alignment: Alignment = .leading
    @ViewBuilder let content: (Value) -> Shown

    var body: some View {
        ZStack(alignment: alignment) { content(value).id(value).transition(.opacity) }
            .animation(Soft.motion(), value: value)
    }
}

/// What every row in a settings list looks like: the card's colour at rest, white in focus.
struct RowFace<Trailing: View>: View {
    let title: String
    /// A new title fades in over the old one instead of switching at once.
    var softTitle = false
    let subtitle: String?
    let softSubtitle: Bool
    let focused: Bool
    var glyph: MoriviaGlyph? = nil
    var symbol: String? = nil
    /// What stands before the title: a service's mark, an add-on's logo.
    var leading: AnyView? = nil
    var restColor: Color? = nil
    @ViewBuilder let trailing: () -> Trailing
    @Environment(\.moriviaSurfaces) private var surfaces

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: dp(16))
        // On a black card a faint edge says where the row is.
        let edged = !focused && restColor == nil && surfaces.cardRest == .black
        HStack(spacing: dp(16)) {
            if let glyph { MoriviaIcon(glyph, size: dp(24)) }
            if let symbol { Image(systemName: symbol).font(.system(size: dp(18))).frame(width: dp(24)) }
            if let leading { leading }
            VStack(alignment: .leading, spacing: dp(3)) {
                SoftChange(value: softTitle ? title : "") { Text(softTitle ? $0 : title).font(MoriviaText.rowTitle) }
                if let subtitle { RowSubtitle(text: subtitle, focused: focused, soft: softSubtitle) }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            trailing()
        }
        .foregroundStyle(focused ? MoriviaColors.inkDark : .white)
        .padding(.horizontal, dp(20))
        .padding(.vertical, dp(12))
        .frame(maxWidth: .infinity, minHeight: dp(64), alignment: .leading)
        .background(shape.fill(focused ? Color.white : restColor ?? surfaces.cardRest))
        .overlay(shape.strokeBorder(Color.white.opacity(edged ? 0.08 : 0), lineWidth: dp(1)))
    }
}

/// A row in a settings list: a title, an optional line under it and an optional value on the right.
struct SettingRow: View {
    let title: String
    var subtitle: String? = nil
    var value: String? = nil
    var symbol: String? = nil
    var glyph: MoriviaGlyph? = nil
    /// A mark before the title, as a service has its logo.
    var badge: ServiceMark? = nil
    /// The row's colour when it is not focused; by default the page's card colour.
    var restColor: Color? = nil
    /// A new subtitle fades in over the old one instead of switching at once.
    var softSubtitle = false
    /// The row is the one chosen of several: a tick on the right.
    var ticked = false
    /// The row's work is under way: a small spinner on the right.
    var busy = false
    /// What the row is called where another may have the same title; by default its title.
    var name: String? = nil
    let action: () -> Void

    var body: some View {
        FocusButton(action: action) { focused in
            RowFace(title: title, subtitle: subtitle, softSubtitle: softSubtitle, focused: focused, glyph: glyph, symbol: symbol,
                    leading: badge.map { AnyView(ServiceBadge(mark: $0)) }, restColor: restColor) {
                if busy { MoriviaSpinner(size: dp(22)) }
                if ticked { MoriviaIcon(MoriviaIcons.check, size: dp(22)) }
                if let value {
                    Text(value).font(MoriviaText.body).lineLimit(1)
                        .foregroundStyle(focused ? MoriviaColors.inkDark.opacity(0.7) : MoriviaColors.textSecondary)
                }
            }
        }
        .settingsFocus(name ?? title)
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

    var body: some View {
        FocusButton(action: { onChange(!checked) }) { focused in
            RowFace(title: title, subtitle: subtitle, softSubtitle: softSubtitle, focused: focused) {
                MoriviaSwitch(checked: checked, focused: focused)
            }
            // Heard as a switch that is on or off.
            .accessibilityElement(children: .combine)
            .accessibilityAddTraits(.isToggle)
            .accessibilityValue(checked ? "1" : "0")
        }
        .settingsFocus(title)
    }
}

/// The switch itself. One movement drives it: the thumb's place and the colours go together, so it never looks "on" while the
/// thumb is still at "off".
struct MoriviaSwitch: View {
    let checked: Bool
    let focused: Bool
    @Environment(\.moriviaTheme) private var theme

    var body: some View {
        let off: Color = focused ? MoriviaColors.inkDark.opacity(0.18) : Color.white.opacity(0.18)
        let thumb: Color = checked && theme.isLight ? MoriviaColors.inkDark : .white
        Capsule().fill(checked ? theme.accent : off)
            .frame(width: dp(44), height: dp(26))
            .overlay(alignment: .leading) {
                Circle().fill(thumb).frame(width: dp(22), height: dp(22)).offset(x: checked ? dp(20) : dp(2))
            }
            .modifier(ThemeGlide(value: theme))
            .animation(Soft.motion(), value: checked)
            .environment(\.layoutDirection, .leftToRight)
    }
}

/// The line under a row's title; with [soft], a new line fades in over the old one.
private struct RowSubtitle: View {
    let text: String
    let focused: Bool
    let soft: Bool

    var body: some View {
        ZStack(alignment: .topLeading) {
            Text(text).font(MoriviaText.small)
                .foregroundStyle(focused ? MoriviaColors.inkDark.opacity(0.7) : MoriviaColors.textSecondary)
                .id(soft ? text : "")
                .transition(.opacity)
        }
        .animation(soft ? Soft.motion() : nil, value: text)
    }
}

/// Settings that only count while another one is on: they open and close with the side menu's motion as that one is
/// switched, so the rows under them slide instead of jumping.
struct Reveal<Content: View>: View {
    let visible: Bool
    @ViewBuilder let content: () -> Content

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            if visible {
                VStack(alignment: .leading, spacing: 0) { content() }.transition(.opacity)
            }
        }
        .frame(maxWidth: .infinity, alignment: .topLeading)
        .clipped()
        .animation(Soft.motion(), value: visible)
    }
}

/**
 * Four-digit PIN entry over a dimmed page: digits on screen for the remote, and a keyboard's number keys also work.
 * [onComplete] gets the digits; the pad clears itself whenever [resetKey] changes. With [length] and [shown] it also takes a
 * code to be read back, such as a watch party's six digits.
 */
struct PinPad: View {
    let title: String
    var error: String? = nil
    var resetKey: Int = 0
    var length = 4
    /// The digits are shown as typed, not hidden behind dots.
    var shown = false
    /// False while the pad closes: it fades out the way it came, takes no more keys and lets focus go.
    var open = true
    /// Opened by a key that may still be held: OK does nothing here until it is pressed anew (see [HeldKeyGuard]).
    var ignoreHeldKey = false
    /// False when the screen behind dims itself, so a dialog before the pad and the pad share one dim that never blinks.
    var scrim = true
    /// Until when ([Uptime]) the PIN takes no tries after too many wrong ones: the pad counts down meanwhile (378).
    var blockedUntil: Int64 = 0
    /// A quiet line under the keys, such as where a forgotten PIN is reset (382); none when nil.
    var note: String? = nil
    /// False hides [note] softly but keeps its room, so a pad that goes on to other steps keeps its size (387).
    var noteShown = true
    /// True while the typed PIN is being checked (391): a quiet "Checking…" comes in the message line if it takes a while.
    var checking = false
    let onComplete: (String) -> Void
    let onCancel: () -> Void
    @State private var digits = ""
    // The last digit's dot is let grow in fully before the pad answers: the next step (confirm, or a wrong PIN) then
    // clears every dot and changes the words together, instead of the last dot flicking in and out at once.
    @State private var answering = false
    @State private var clock: Int64 = Uptime.ms
    @State private var blockedSaid = ""
    @State private var checkingShown = false
    @State private var opened = false
    @State private var here = true
    @State private var held = HeldKeyGuard()
    @FocusState private var focus: String?
    @Environment(\.moriviaSurfaces) private var surfaces

    private static let keys: [[String]] = [["1", "2", "3"], ["4", "5", "6"], ["7", "8", "9"], ["cancel", "0", "back"]]
    /// Frames the pad is drawn unseen before it starts to open.
    private static let drawnFrames = 2
    /// How long a PIN check may take before the pad says it is checking (391).
    private static let checkingAfter: Duration = .milliseconds(300)

    private var blocked: Bool { blockedUntil > clock }

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: dp(20))
        ZStack {
            Color.black.opacity(scrim && opened ? pinDim : 0).ignoresSafeArea()
            VStack(spacing: 0) {
                // Choose, then confirm: the old words fade out and lift away, then the new ones settle in.
                PinTitle(title: title)
                boxes.padding(.top, dp(22)).padding(.bottom, dp(12))
                messageLine.padding(.bottom, dp(12))
                keyRows
                if let note {
                    Text(note).font(MoriviaText.small).foregroundStyle(MoriviaColors.textSecondary)
                        .multilineTextAlignment(.center)
                        .frame(maxWidth: .infinity)
                        .padding(.top, dp(4))
                        .opacity(noteShown ? 1 : 0)
                        .animation(Soft.motion(), value: noteShown)
                }
            }
            .padding(dp(32))
            .frame(width: dp(420))
            .background(shape.fill(surfaces.dialog))
            .overlay(shape.strokeBorder(surfaces.edge, lineWidth: dp(1)))
            .clipShape(shape)
            // A step that needs a line more (a PIN set elsewhere is asked for, 395) lets the card grow softly.
            .animation(Soft.motion(), value: title)
            .modifier(WholeOnScreen())
            .scaleEffect(opened ? 1 : 0.94)
            .fadedWhole(opened ? 1 : open ? barelyThere : 0)
            .focusSection()
        }
        .disabled(!open)
        .onExitCommand { if open { onCancel() } }
        .onKeyPress(characters: .decimalDigits) { key in
            guard open else { return .ignored }
            for d in key.characters { press(String(d)) }
            return .handled
        }
        .onKeyPress(keys: [.delete, .deleteForward, .clear]) { _ in
            guard open else { return .ignored }
            press("back")
            return .handled
        }
        .onAppear {
            here = true
            focus = "1"
        }
        .onDisappear { here = false }
        .onChange(of: resetKey) { _, _ in
            digits = ""
            answering = false
        }
        .task(id: open) {
            if open && !opened { await Frames.next(Self.drawnFrames) }
            if Task.isCancelled { return }
            withAnimation(Soft.motion()) { opened = open }
        }
        .task(id: blockedUntil) {
            // The lockout's countdown, once a second; the digits take no presses until it ends.
            clock = Uptime.ms
            // A screen reader hears the wait as long as it is now, not its countdown (395).
            blockedSaid = waitText
            while blockedUntil > clock {
                let part = (blockedUntil - clock) % 1000
                try? await Task.sleep(for: .milliseconds(Int(part == 0 ? 1000 : part)))
                if Task.isCancelled { return }
                clock = Uptime.ms
            }
        }
        .task(id: checking) {
            // A quick answer shows nothing; only a check that takes longer than a moment says it is still going.
            if checking {
                try? await Task.sleep(for: Self.checkingAfter)
                if Task.isCancelled { return }
            }
            checkingShown = checking
        }
    }

    /// The digits' boxes stand from left to right in every language (395).
    private var boxes: some View {
        // Six boxes (a party code) are a little narrower than a PIN's four, so they fit the card.
        let wide = length <= 4
        return HStack(spacing: dp(wide ? 14 : 10)) {
            ForEach(0..<length, id: \.self) { i in
                PinBox(digit: i < digits.count ? String(Array(digits)[i]) : nil, next: i == digits.count, shown: shown, width: dp(wide ? 52 : 44))
            }
        }
        .animation(Soft.motion(), value: digits)
        .environment(\.layoutDirection, .leftToRight)
        // How many digits are in is said, never which (395).
        .announced(digits.isEmpty ? nil : "\(digits.count) / \(length)")
    }

    private var waitText: String {
        let left = max((blockedUntil - clock + 999) / 1000, 0)
        return L("pin_blocked", "\(left / 60):" + (left % 60 < 10 ? "0" : "") + "\(left % 60)")
    }

    /// A wrong PIN's message fades in and out instead of switching; the lockout's line counts down in its place, its seconds
    /// changing without a fade. The line keeps the room of the longest message it can show, so nothing below moves.
    private var messageLine: some View {
        let kind = blocked ? "blocked" : checkingShown ? "checking" : error ?? ""
        let text = blocked ? waitText : checkingShown ? L("pin_checking") : error ?? " "
        let rooms: [String] = [L("pin_blocked", "0:00"), L("pin_wrong"), L("pin_mismatch"), L("pin_cant_check"), L("pin_checking"), error ?? " "]
        return ZStack {
            ForEach(Array(rooms.enumerated()), id: \.offset) { _, room in Text(room).hidden() }
            Text(text)
                .foregroundStyle(checkingShown && !blocked ? MoriviaColors.textSecondary : Color(hex: 0xFF8A8A))
                .id(kind)
                .transition(.opacity)
        }
        .font(MoriviaText.small.monospacedDigit())
        .multilineTextAlignment(.center)
        .frame(maxWidth: .infinity)
        .animation(Soft.motion(), value: kind)
        .announced(blocked ? blockedSaid : checkingShown ? L("pin_checking") : error)
    }

    private var keyRows: some View {
        VStack(spacing: dp(12)) {
            ForEach(Self.keys, id: \.self) { row in
                HStack(spacing: dp(12)) {
                    ForEach(row, id: \.self) { key in
                        PadKey(key: key, action: { if held.allows(ignoreHeldKey) { press(key) } }, onPressBegan: { held.pressBegan() })
                            .focused($focus, equals: key)
                    }
                }
            }
        }
        .padding(.bottom, dp(12))
        .environment(\.layoutDirection, .leftToRight)
    }

    private func press(_ key: String) {
        guard here, open else { return }
        switch key {
        case "cancel": onCancel()
        // The PIN being checked stays as it was typed.
        case "back": if !answering, !checking, !digits.isEmpty { digits.removeLast() }
        default:
            guard !answering, !blocked, digits.count < length else { return }
            digits += key
            guard digits.count == length else { return }
            let typed = digits
            answering = true
            Task { @MainActor in
                if !Soft.still() { try? await Task.sleep(for: .milliseconds(Int(railMotion * 1000))) }
                answering = false
                // Closed meanwhile (Back): the PIN typed changes nothing.
                if here && open { onComplete(typed) }
            }
        }
    }
}

/// One box of the pad. A digit's dot grows and fades in, and the box waiting for the next digit lights up, as softly as focus
/// moves; cleared for the next step they fade away together.
private struct PinBox: View {
    let digit: String?
    let next: Bool
    let shown: Bool
    let width: CGFloat
    /// The last digit typed stays shown while it fades out.
    @State private var kept = ""
    @Environment(\.moriviaSurfaces) private var surfaces

    var body: some View {
        let box = RoundedRectangle(cornerRadius: dp(12))
        let filled = digit != nil
        ZStack {
            if shown {
                Text(digit ?? kept).font(MoriviaText.heading).foregroundStyle(.white).opacity(filled ? 1 : 0)
            } else {
                Circle().fill(Color.white).frame(width: dp(14), height: dp(14)).scaleEffect(filled ? 1 : 0.4).opacity(filled ? 1 : 0)
            }
        }
        .frame(width: width, height: dp(60))
        .background(box.fill(surfaces.black ? Color.black : MoriviaColors.glassRest))
        .overlay(box.strokeBorder(Color.white.opacity(next ? 1 : 0.12), lineWidth: dp(2)))
        .onChange(of: digit) { _, now in if let now { kept = now } }
    }
}

/// One key of the PIN pad: a pill, glass at rest and white in focus; Cancel in words, the last key a backspace.
private struct PadKey: View {
    let key: String
    let action: () -> Void
    var onPressBegan: (() -> Void)? = nil

    var body: some View {
        FocusButton(action: action, onPressBegan: onPressBegan) { focused in
            Group {
                switch key {
                case "back":
                    MoriviaIcon(MoriviaIcons.backspace, size: dp(22)).accessibilityElement().accessibilityLabel(L("pin_delete"))
                case "cancel":
                    // A long word in large text gets smaller instead of being cut (395).
                    Text(L("pin_cancel")).font(MoriviaText.body).fitText(8, of: 14).padding(.horizontal, dp(8))
                default:
                    Text(key).font(MoriviaText.button)
                }
            }
            .foregroundStyle(focused ? MoriviaColors.inkDark : .white)
            .frame(width: dp(104), height: dp(52))
            .background(Capsule().fill(focused ? Color.white : MoriviaColors.glassButton))
        }
    }
}

/**
 * The PIN pad's heading. A new one comes in with a fade-through: the old words fade out and lift away, then the new
 * ones settle in from a little below, so the two are never half-seen on top of each other.
 */
private struct PinTitle: View {
    let title: String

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
        .animation(Soft.still() ? nil : .linear(duration: Self.duration), value: title)
    }

    private static let duration = 0.38
}

/// A short message in a glass pill. A longer one (what a deletion takes with it) wraps onto a second line, centred (382).
struct NoticePill: View {
    let text: String
    var body: some View {
        Text(text)
            .font(MoriviaText.body)
            .foregroundStyle(.white)
            .multilineTextAlignment(.center)
            .frame(maxWidth: dp(640))
            .fixedSize()
            .padding(.horizontal, dp(26))
            .padding(.vertical, dp(14))
            .background(Capsule().fill(MoriviaColors.dialog.opacity(0.96)))
    }
}

/// The app's message, fading in when one comes and out as it goes; read out by a screen reader (395).
struct Notice: View {
    @Environment(AppModel.self) private var app

    var body: some View {
        ZStack {
            if let notice = app.notice {
                NoticePill(text: L(notice)).transition(.opacity)
            }
        }
        .animation(Soft.motion(), value: app.notice)
        .announced(app.notice.map { L($0) })
        .allowsHitTesting(false)
    }
}

extension View {
    /// Has a screen reader say [words] once each time they change, after what it is saying (395). Nothing is drawn for it.
    func announced(_ words: String?) -> some View { modifier(Announced(words: words)) }
}

private struct Announced: ViewModifier {
    let words: String?

    func body(content: Content) -> some View {
        content
            .accessibilityElement()
            .accessibilityLabel(words ?? "")
            .onChange(of: words) { _, now in
                if let now, !now.isEmpty { AccessibilityNotification.Announcement(now).post() }
            }
    }
}
