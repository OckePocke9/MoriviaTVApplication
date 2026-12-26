import SwiftUI

/// The choice "All genres" or "All years" in a list.
let everyOne = "\u{0}all"

/// None ticked means the same as every one.
func isAll(_ chosen: [String], _ offered: [String]) -> Bool { chosen.isEmpty || offered.allSatisfy(chosen.contains) }

/// A filter's value: every name when they fit, else how many are ticked, in the words of [counted].
@MainActor
func filterValue(_ names: [String], _ counted: String, _ count: Int) -> String {
    let all = names.joined(separator: ", ")
    return textWidth(all, MoriviaFonts.uiFont(MoriviaFonts.inter, size: dp(14), weight: 400)) <= dp(380) ? all : Lp(counted, count)
}

/**
 * A list where any number can be ticked: OK ticks or unticks and the list stays open, Back closes it. Focus starts on the first
 * ticked choice. A tick that is refused (the last type) gives a soft nudge.
 */
struct TickDialog<Card: View>: View {
    let title: String
    let choices: [Choice]
    let start: [String]
    let ticked: ([String], String) -> Bool
    /// The ticks after a press; nil when it is refused.
    let toggle: ([String], String) -> [String]?
    let onChange: ([String]) -> Void
    /// One choice only: a pick closes the list.
    let closeOnPick: Bool
    let onDismiss: () -> Void
    /// Draws a choice's own card in place of its name.
    let card: ((String) -> Card)?
    @State private var chosen: [String]?
    @FocusState private var focus: String?

    init(title: String, choices: [Choice], start: [String], ticked: @escaping ([String], String) -> Bool,
         toggle: @escaping ([String], String) -> [String]?, closeOnPick: Bool = false, card: ((String) -> Card)?,
         onChange: @escaping ([String]) -> Void, onDismiss: @escaping () -> Void) {
        self.title = title
        self.choices = choices
        self.start = start
        self.ticked = ticked
        self.toggle = toggle
        self.onChange = onChange
        self.closeOnPick = closeOnPick
        self.onDismiss = onDismiss
        self.card = card
    }

    var body: some View {
        let now = chosen ?? start
        MoriviaDialog(width: dp(560), onDismiss: onDismiss) {
            Text(title).font(MoriviaText.title).foregroundStyle(.white)
            DialogCloser { close in
                ScrollViewReader { reader in
                    FittingScroll(most: dp(372)) {
                        VStack(spacing: dp(8)) {
                            ForEach(choices) { choice in
                                FilterTick(label: choice.label, card: card?(choice.id), ticked: ticked(now, choice.id)) { press(choice.id, close) }
                                    .focused($focus, equals: choice.id)
                                    .id(choice.id)
                            }
                        }
                    }
                    .onAppear {
                        guard let first = choices.first(where: { ticked(start, $0.id) }) ?? choices.first else { return }
                        reader.scrollTo(first.id, anchor: .center)
                        focus = first.id
                    }
                }
            }
        }
    }

    private func press(_ id: String, _ close: DialogClose) -> Bool {
        let now = chosen ?? start
        guard let next = toggle(now, id) else { return false }
        if next != now {
            chosen = next
            onChange(next)
        }
        if closeOnPick { close(onDismiss) }
        return true
    }
}

extension TickDialog where Card == EmptyView {
    init(title: String, choices: [Choice], start: [String], ticked: @escaping ([String], String) -> Bool,
         toggle: @escaping ([String], String) -> [String]?, closeOnPick: Bool = false, onChange: @escaping ([String]) -> Void,
         onDismiss: @escaping () -> Void) {
        self.init(title: title, choices: choices, start: start, ticked: ticked, toggle: toggle, closeOnPick: closeOnPick, card: nil,
                  onChange: onChange, onDismiss: onDismiss)
    }
}

private struct FilterTick<Card: View>: View {
    let label: String
    let card: Card?
    let ticked: Bool
    /// Ticks or unticks; false when that is refused.
    let onPress: () -> Bool
    @State private var nudged = false

    var body: some View {
        FocusButton(action: press) { focused in
            let ink: Color = focused ? MoriviaColors.inkDark : .white
            HStack(spacing: dp(12)) {
                Group {
                    if let card { card } else { Text(label).font(MoriviaText.body).lineLimit(1) }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                // The mark's place is always kept, so the name never moves as it comes and goes.
                MoriviaIcon(MoriviaIcons.check, size: dp(22))
                    .opacity(ticked ? 1 : 0)
                    .scaleEffect((ticked ? 1 : 0.6) * (nudged ? 0.82 : 1))
                    .animation(Soft.motion(), value: ticked)
            }
            .foregroundStyle(ink)
            .padding(.horizontal, dp(20))
            .padding(.vertical, dp(10))
            .frame(minHeight: dp(56))
            .background(RoundedRectangle(cornerRadius: dp(16)).fill(Color.white.opacity(focused ? 1 : 0)))
        }
        .accessibilityAddTraits(ticked ? .isSelected : [])
    }

    private func press() {
        if onPress() { return }
        // Half of the soft nudge a refused tick gives.
        let half = 0.13
        Task {
            await moving(Soft.motion(half)) { nudged = true }
            await moving(Soft.motion(half)) { nudged = false }
        }
    }
}
