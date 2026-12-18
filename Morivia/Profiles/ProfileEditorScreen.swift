import SwiftUI

/// Profile editor: name, picture and theme; PIN lock; delete for an existing profile. New profiles start in
/// Original. The port of `ProfileEditorScreen`.
struct ProfileEditorScreen: View {
    let profileId: String?
    var fromSettings = false
    @Environment(AppModel.self) private var app
    @State private var name = ""
    @State private var theme: MoriviaTheme = .original
    @State private var avatar = ""
    @State private var loaded = false
    // PIN lock: a new PIN is chosen twice (choose, then confirm) and only stored on Save.
    @State private var newPin: String?
    @State private var pinRemoved = false
    // Deleting a profile takes two presses.
    @State private var confirmDelete = false
    // Another profile whose API keys this one takes on Save; nil copies nothing.
    @State private var keysFrom: String?
    @State private var choosingKeys = false
    // Another profile whose own settings (Live TV) this one takes on Save.
    @State private var settingsFrom: String?
    @State private var choosingSettings = false
    @State private var pinStep = 0
    @State private var firstPin = ""
    @State private var pinError: String?
    @State private var pinAttempt = 0
    // Turning a lock off asks for the PIN it has now, so nobody else can take it away.
    @State private var removingPin = false
    // Changing the PIN of a profile that is already locked asks for the old one first, too.
    @State private var changingPin = false
    @State private var pinChecked = false
    @State private var pinCheck: Task<Void, Never>?
    @FocusState private var focus: String?

    private static let avatarColumns = 7
    // 20 themes in two even rows of ten, from edge to edge.
    private static let themeColumns = 10

    private var store: ProfileStore { app.profiles }
    private var existing: Profile? { store.profiles.first { $0.id == profileId } }
    private var others: [Profile] { store.profiles.filter { $0.id != profileId } }
    private var lockOn: Bool { newPin != nil || (!pinRemoved && existing?.locked == true) }
    private var initial: String { name.trimmed.first.map { String($0).uppercased() } ?? "?" }
    private var overlay: Bool { choosingKeys || choosingSettings || pinStep > 0 || removingPin }

    var body: some View {
        // Until the page has opened, the stage is lit for the profile being edited, never Original for a moment.
        let stageTheme: MoriviaTheme = loaded ? theme : (existing?.theme ?? .original)
        MoriviaStage(theme: stageTheme) {
            HStack(alignment: .center, spacing: dp(24)) {
                card
                form
            }
            .padding(.horizontal, dp(56))
            .padding(.vertical, dp(28))
            overlays
        }
        .environment(\.moriviaTheme, theme)
        .onExitCommand { if !overlay { close() } }
        .onAppear {
            guard !loaded else { return }
            loaded = true
            name = existing?.name ?? ""
            theme = existing?.theme ?? .original
            avatar = existing?.avatar ?? ""
            // The page opens on the name at the top, without the keyboard.
            focus = "name"
        }
        .onChange(of: overlay) { _, open in
            // Back on the PIN row after the PIN pad closes.
            if !open && (pinStep == 0 && !removingPin) && focus == nil { focus = "pin" }
        }
    }

    // MARK: Card and form

    private var card: some View {
        VStack(spacing: 0) {
            ProfileAvatar(theme: theme, initial: initial, size: dp(136), avatar: avatar)
            Spacer().frame(height: dp(18))
            Text(name.isEmpty ? " " : name)
                .font(MoriviaText.jakarta(22))
                .foregroundStyle(.white)
                .lineLimit(1)
            Spacer().frame(height: dp(6))
            Text(theme.displayName).font(MoriviaText.small).foregroundStyle(MoriviaColors.textSecondary)
        }
        .padding(.vertical, dp(32))
        .padding(.horizontal, dp(20))
        .frame(width: dp(240))
        // The profile card keeps its glass on the lit stage.
        .background(RoundedRectangle(cornerRadius: dp(20)).fill(MoriviaColors.glassRest))
        .animation(.easeInOut(duration: 0.26), value: theme)
    }

    private var form: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 0) {
                Text(L(existing == nil ? "editor_new_title" : "editor_edit_title"))
                    .font(MoriviaText.title).foregroundStyle(.white)
                Spacer().frame(height: dp(24))
                label("editor_name")
                Spacer().frame(height: dp(8))
                TextField(L("editor_name_hint"), text: Binding(get: { name }, set: { name = String($0.prefix(24)) }))
                    .textInputAutocapitalization(.words)
                    .autocorrectionDisabled()
                    .submitLabel(.done)
                    .focused($focus, equals: "name")
                Spacer().frame(height: dp(24))
                avatarGrid
                Spacer().frame(height: dp(24))
                label("editor_theme")
                Spacer().frame(height: dp(10))
                themeGrid
                Spacer().frame(height: dp(20))
                if !others.isEmpty {
                    SettingRow(title: L("editor_copy_settings"),
                               subtitle: others.first { $0.id == settingsFrom }?.name ?? L("editor_copy_settings_sub")) {
                        choosingSettings = true
                    }
                    Spacer().frame(height: dp(10))
                    SettingRow(title: L("editor_copy_keys"),
                               subtitle: others.first { $0.id == keysFrom }?.name ?? L("editor_copy_keys_sub")) {
                        choosingKeys = true
                    }
                    Spacer().frame(height: dp(10))
                }
                SettingToggle(title: L("editor_pin_lock"),
                              subtitle: L(lockOn ? "editor_pin_lock_on" : "editor_pin_lock_off"),
                              checked: lockOn, onChange: togglePin)
                    .focused($focus, equals: "pin")
                // Change PIN slides open under the lock when it is turned on, and away when it is turned off.
                if lockOn {
                    VStack(spacing: 0) {
                        Spacer().frame(height: dp(10))
                        SettingRow(title: L("editor_change_pin")) {
                            if existing?.locked == true && !pinRemoved && newPin == nil && !pinChecked {
                                pinError = nil; pinAttempt += 1; changingPin = true; removingPin = true
                            } else {
                                startPinChoice()
                            }
                        }
                    }
                    .transition(.opacity.combined(with: .move(edge: .top)))
                }
                Spacer().frame(height: dp(20))
                HStack(spacing: dp(14)) {
                    CapsuleButton(L("editor_save"), primary: true, action: save)
                        .focused($focus, equals: "save")
                    CapsuleButton(L("editor_cancel"), action: close)
                    if let existing {
                        CapsuleButton(L(confirmDelete ? "addons_remove_confirm" : "editor_delete")) {
                            if confirmDelete {
                                let wasActive = existing.id == store.activeId
                                app.deleteProfile(existing.id)
                                // The profile in use is gone: someone picks another before Home opens.
                                if wasActive { app.screen = .whoIsWatching } else { close() }
                            } else {
                                confirmDelete = true
                            }
                        }
                    }
                }
                // Moving down onto the buttons lands on Save first.
                .focusSection()
            }
            .padding(dp(32))
            .animation(.easeOut(duration: 0.22), value: lockOn)
        }
        .frame(maxWidth: .infinity)
        .background(RoundedRectangle(cornerRadius: dp(20)).fill(MoriviaColors.dialog.opacity(0.94)))
        .clipShape(RoundedRectangle(cornerRadius: dp(20)))
    }

    private func label(_ key: String) -> some View {
        Text(L(key)).font(MoriviaText.small).foregroundStyle(MoriviaColors.textSecondary)
    }

    /// The initial on its own, then Morivia's drawings seven to a row. A press chooses; the card on the left shows it.
    private var avatarGrid: some View {
        VStack(alignment: .leading, spacing: 0) {
            label("editor_initial")
            Spacer().frame(height: dp(10))
            AvatarCircle(theme: theme, initial: initial, key: "", selected: avatar) { avatar = $0 }
                .focusSection()
            Spacer().frame(height: dp(24))
            label("editor_pictures")
            Spacer().frame(height: dp(10))
            VStack(alignment: .leading, spacing: dp(10)) {
                ForEach(Array(stride(from: 0, to: moriviaAvatars.count, by: Self.avatarColumns)), id: \.self) { start in
                    HStack(spacing: 0) {
                        ForEach(moriviaAvatars[start..<min(start + Self.avatarColumns, moriviaAvatars.count)], id: \.self) { key in
                            AvatarCircle(theme: theme, initial: initial, key: key, selected: avatar,
                                         label: key.prefix(1).uppercased() + key.dropFirst()) { avatar = $0 }
                        }
                    }
                }
            }
            .focusSection()
        }
    }

    private var themeGrid: some View {
        let all = MoriviaTheme.allCases
        return VStack(spacing: dp(10)) {
            ForEach(Array(stride(from: 0, to: all.count, by: Self.themeColumns)), id: \.self) { start in
                // Two rows of ten, spread from the left edge of the panel to the right one.
                HStack(spacing: 0) {
                    ForEach(Array(all[start..<min(start + Self.themeColumns, all.count)])) { t in
                        ThemeCircle(theme: t, selected: t == theme) { theme = t }
                        if t != all[min(start + Self.themeColumns, all.count) - 1] { Spacer(minLength: 0) }
                    }
                }
            }
        }
        .focusSection()
    }

    // MARK: Overlays

    @ViewBuilder private var overlays: some View {
        if choosingSettings {
            ChoiceDialog(title: L("editor_copy_settings"),
                         choices: [Choice(id: "", label: L("editor_copy_keys_none"))] + others.map { Choice(id: $0.id, label: $0.name) },
                         selected: settingsFrom ?? "",
                         onDismiss: { choosingSettings = false },
                         onPick: { settingsFrom = $0.isEmpty ? nil : $0; choosingSettings = false })
        }
        if choosingKeys {
            ChoiceDialog(title: L("editor_copy_keys"),
                         choices: [Choice(id: "", label: L("editor_copy_keys_none"))] + others.map { Choice(id: $0.id, label: $0.name) },
                         selected: keysFrom ?? "",
                         onDismiss: { choosingKeys = false },
                         onPick: { keysFrom = $0.isEmpty ? nil : $0; choosingKeys = false })
        }
        if pinStep > 0 {
            PinPad(title: L(pinStep == 1 ? "pin_choose" : "pin_confirm"), error: pinError, resetKey: pinAttempt,
                   onComplete: { pin in
                       if pinStep == 1 {
                           firstPin = pin; pinError = nil; pinStep = 2; pinAttempt += 1
                       } else if pin == firstPin {
                           newPin = pin; pinRemoved = false; pinStep = 0; focus = "pin"
                       } else {
                           pinError = L("pin_mismatch"); pinStep = 1; pinAttempt += 1
                       }
                   },
                   onCancel: { pinStep = 0; focus = "pin" })
        }
        if removingPin, let existing {
            PinPad(title: L("pin_enter_for", existing.name), error: pinError, resetKey: pinAttempt,
                   onComplete: { pin in
                       if pinCheck != nil { return }
                       pinCheck = Task {
                           defer { pinCheck = nil }
                           // A lock from the account is checked there; offline, the last PIN that was right.
                           let answer = existing.accountPin ? await app.sync.checkPin(existing, pin) : nil
                           // Closed with Back while the account was asked: the answer changes nothing.
                           guard removingPin, !Task.isCancelled else { return }
                           if answer ?? existing.pinMatches(pin) {
                               pinError = nil; removingPin = false; pinChecked = true
                               if changingPin {
                                   changingPin = false
                                   startPinChoice()
                               } else {
                                   newPin = nil; pinRemoved = true; focus = "pin"
                               }
                           } else {
                               pinError = L("pin_wrong"); pinAttempt += 1
                           }
                       }
                   },
                   onCancel: {
                       pinCheck?.cancel(); pinCheck = nil
                       removingPin = false; changingPin = false; pinError = nil; focus = "pin"
                   })
        }
    }

    // MARK: Actions

    private func togglePin(_ on: Bool) {
        if on {
            startPinChoice()
        } else if existing?.locked == true && !pinRemoved && !pinChecked {
            pinError = nil; pinAttempt += 1; removingPin = true
        } else {
            // Off after the old PIN was given: no PIN at all, not back to the old one.
            newPin = nil
            if existing?.locked == true { pinRemoved = true }
        }
    }

    private func startPinChoice() {
        firstPin = ""
        pinError = nil
        pinAttempt += 1
        pinStep = 1
    }

    private func close() {
        app.screen = fromSettings ? .main : .whoIsWatching
    }

    private func save() {
        if name.trimmed.isEmpty {
            focus = "name"
            return
        }
        let saved: Profile
        if let existing {
            var updated = existing
            updated.name = name
            updated.theme = theme
            updated.avatar = avatar
            if let newPin { updated = updated.withPin(newPin) } else if pinRemoved { updated = updated.withPin(nil) }
            store.update(updated)
            saved = updated
        } else {
            saved = store.create(name, theme, pin: newPin, avatar: avatar)
        }
        if let settingsFrom { app.copySettings(from: settingsFrom, to: saved.id) }
        if let keysFrom { app.copyKeys(from: keysFrom, to: saved.id) }
        // The account follows a new name or colour, so the site and the other TVs show the same.
        app.sync.profilesChanged()
        // On an account the lock is the account's, so every TV asks for the same PIN.
        if let newPin { app.sync.setPin(saved.id, newPin) } else if pinRemoved { app.sync.setPin(saved.id, nil) }
        close()
    }
}

// MARK: - Circles

private struct AvatarCircle: View {
    let theme: MoriviaTheme
    let initial: String
    let key: String
    let selected: String
    /// The picture's name, shown under it. The initial has none.
    var label: String? = nil
    let onSelect: (String) -> Void

    var body: some View {
        FocusButton(action: { onSelect(key) }) { focused in
            VStack(spacing: dp(4)) {
                ProfileAvatar(theme: theme, initial: initial, size: dp(44), avatar: key)
                    .padding(dp(4))
                    .overlay(Circle().strokeBorder(focused ? Color.white : (key == selected ? theme.accent : .clear), lineWidth: dp(2)))
                    .scaleEffect(focused ? 1.08 : 1)
                if let label { CircleName(name: label, focused: focused) }
            }
            .frame(width: label != nil ? dp(60) : nil)
            .animation(.easeOut(duration: 0.18), value: focused)
            .accessibilityLabel(key.isEmpty ? initial : key)
        }
    }
}

private struct ThemeCircle: View {
    let theme: MoriviaTheme
    let selected: Bool
    let onSelect: () -> Void

    var body: some View {
        // Only a press changes the page: resting on a colour shows nothing new.
        FocusButton(action: onSelect) { focused in
            VStack(spacing: dp(4)) {
                Circle().fill(theme.swatch)
                    .padding(dp(5))
                    .frame(width: dp(42), height: dp(42))
                    .overlay(Circle().strokeBorder(focused ? Color.white : (selected ? Color.white.opacity(0.55) : .clear), lineWidth: dp(2)))
                    .scaleEffect(focused ? 1.08 : 1)
                CircleName(name: theme.label, focused: focused)
            }
            .frame(width: dp(50))
            .animation(.easeOut(duration: 0.18), value: focused)
        }
    }
}

/// The small name under a picture or a colour.
private struct CircleName: View {
    let name: String
    let focused: Bool

    var body: some View {
        Text(name)
            .font(MoriviaFonts.font(MoriviaFonts.inter, size: dp(10), weight: 400))
            .foregroundStyle(focused ? Color.white : MoriviaColors.textSecondary)
            .lineLimit(1)
            .fixedSize()
    }
}
