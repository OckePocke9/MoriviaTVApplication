import SwiftUI
import UIKit

/**
 * tvOS's own keyboard for a row that draws its text itself: nothing of this is seen or takes focus, and while [typing] is
 * true the keyboard is up. Closed with Done or Back it sets [typing] to false; the text stays as it was typed.
 */
struct SystemKeyboard: UIViewRepresentable {
    @Binding var text: String
    @Binding var typing: Bool
    var hint = ""
    /// Keeps what is typed within its limits, sign by sign.
    var keep: (String) -> String = { $0 }
    var capitals: UITextAutocapitalizationType = .words
    var kind: UIKeyboardType = .default
    /// For a password: the letters are never shown.
    var secret = false
    /// The key that closes the keyboard, and what a press of it does besides.
    var doneKey: UIReturnKeyType = .done
    var onDone: () -> Void = {}

    func makeCoordinator() -> Typist { Typist(self) }

    func makeUIView(context: Context) -> UnseenField {
        let field = UnseenField()
        field.delegate = context.coordinator
        field.autocapitalizationType = capitals
        field.keyboardType = kind
        field.isSecureTextEntry = secret
        field.autocorrectionType = .no
        field.returnKeyType = doneKey
        field.alpha = 0.01
        field.accessibilityElementsHidden = true
        field.addTarget(context.coordinator, action: #selector(Typist.typed(_:)), for: .editingChanged)
        return field
    }

    func updateUIView(_ field: UnseenField, context: Context) {
        context.coordinator.owner = self
        field.placeholder = hint
        if field.text != text { field.text = text }
        if typing == field.isFirstResponder { return }
        let opens = typing
        // After this drawing: the keyboard is a page of its own, and opening one in the middle of an update is refused.
        Task { @MainActor in
            if opens { field.becomeFirstResponder() } else { field.resignFirstResponder() }
        }
    }

    static func dismantleUIView(_ field: UnseenField, coordinator: Typist) { field.resignFirstResponder() }

    @MainActor
    final class Typist: NSObject, UITextFieldDelegate {
        var owner: SystemKeyboard

        init(_ owner: SystemKeyboard) { self.owner = owner }

        @objc func typed(_ field: UITextField) {
            let raw = field.text ?? ""
            let kept = owner.keep(raw)
            if kept != raw { field.text = kept }
            owner.text = kept
        }

        func textFieldShouldReturn(_ field: UITextField) -> Bool {
            typed(field)
            field.resignFirstResponder()
            owner.onDone()
            return true
        }

        func textFieldDidEndEditing(_ field: UITextField) {
            typed(field)
            owner.typing = false
        }
    }
}

/// A text field that is never in focus itself.
final class UnseenField: UITextField {
    override var canBecomeFocused: Bool { false }
}
