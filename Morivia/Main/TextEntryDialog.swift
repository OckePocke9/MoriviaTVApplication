import SwiftUI

/**
 * A question with one line to type. The Apple TV keyboard fills the screen, so it comes up by itself only when there is no
 * [message] to read first; its Done key answers as the confirm button does.
 */
struct TextEntryDialog: View {
    let title: String
    var message: String? = nil
    var hint = ""
    var initial = ""
    let confirmLabel: String
    var busy = false
    var error: String? = nil
    var password = false
    /// A name or a few words, each starting with a capital letter; otherwise an address or a key.
    var words = false
    /// Set when an empty field means something, such as taking an address away.
    var allowBlank = false
    let onDismiss: () -> Void
    let onConfirm: (String) -> Void
    @State private var text: String
    @State private var typing = false
    @State private var remoteInput = false
    /// What was sent last: an error belongs to that, so once the text changes it is no longer shown.
    @State private var sent: String?
    @FocusState private var focus: Spot?

    private enum Spot { case field, confirm }

    init(title: String, message: String? = nil, hint: String = "", initial: String = "", confirmLabel: String, busy: Bool = false,
         error: String? = nil, password: Bool = false, words: Bool = false, allowBlank: Bool = false, onDismiss: @escaping () -> Void,
         onConfirm: @escaping (String) -> Void) {
        self.title = title
        self.message = message
        self.hint = hint
        self.initial = initial
        self.confirmLabel = confirmLabel
        self.busy = busy
        self.error = error
        self.password = password
        self.words = words
        self.allowBlank = allowBlank
        self.onDismiss = onDismiss
        self.onConfirm = onConfirm
        _text = State(initialValue: initial)
    }

    private var ready: Bool { allowBlank || !text.trimmed.isEmpty }
    private var shownError: String? { sent == nil || sent == text.trimmed ? error : nil }
    /// As much as another device may send.
    private static let most = 2_000

    var body: some View {
        MoriviaDialog(width: dp(600), spacing: 0, top: dp(40), onDismiss: { if !busy { onDismiss() } }) {
            Text(title).font(MoriviaText.title).foregroundStyle(.white)
            if let message {
                Text(message).font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary).padding(.top, dp(8))
            }
            field.padding(.top, dp(20))
            Text(shownError ?? " ").font(MoriviaText.small).foregroundStyle(Color(hex: 0xFF8A8A)).padding(.top, dp(10))
            HStack(spacing: dp(14)) {
                CapsuleButton(confirmLabel, primary: true, action: send)
                    .opacity(ready ? 1 : 0.45)
                    .focused($focus, equals: .confirm)
                CapsuleButton(L("pin_cancel")) { if !busy { onDismiss() } }
                // Long text is easier on another device; not for passwords, which stay on the remote.
                if !password { CapsuleButton(L("phone_text_button")) { if !busy { remoteInput = true } } }
                if busy { MoriviaSpinner(size: dp(26)) }
            }
            .padding(.top, dp(14))
        }
        .overDialog(when: remoteInput) {
            RemoteTextDialog(title: title, onText: { typed in
                text = String(typed.prefix(Self.most))
                remoteInput = false
            }, onDismiss: { remoteInput = false })
        }
        .task {
            await takeFocus({ focus != nil }, { focus = .field })
            // Once the dialog has opened: the two never move at the same moment.
            guard message == nil, (try? await Task.sleep(for: .seconds(railMotion))) != nil else { return }
            typing = true
        }
    }

    private var field: some View {
        FocusButton(action: { if !busy { typing = true } }) { focused in
            let shape = RoundedRectangle(cornerRadius: dp(14))
            Text(text.isEmpty ? hint : password ? String(repeating: "•", count: text.count) : ownDirection(text))
                .font(MoriviaText.body)
                .foregroundStyle(text.isEmpty ? MoriviaColors.textTertiary : .white)
                .lineLimit(1)
                // Long text shows its end, where the letters come.
                .truncationMode(text.isEmpty ? .tail : .head)
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.horizontal, dp(18))
                .padding(.vertical, dp(16))
                .background(shape.fill(MoriviaColors.glassFocus))
                .overlay(shape.strokeBorder(focused ? Color.white : .clear, lineWidth: dp(2)))
        }
        .focused($focus, equals: .field)
        .background {
            SystemKeyboard(text: $text, typing: $typing, hint: hint, capitals: words ? .words : .none, kind: words || password ? .default : .URL,
                           secret: password, onDone: { if ready { send() } })
                .frame(width: 1, height: 1)
        }
    }

    private func send() {
        guard !busy, ready else { return }
        sent = text.trimmed
        onConfirm(text.trimmed)
    }
}
