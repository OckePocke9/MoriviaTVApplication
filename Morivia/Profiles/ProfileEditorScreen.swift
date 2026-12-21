import SwiftUI

/// Profile editor: name, picture and theme; PIN lock; delete for an existing profile. New profiles start in
/// Original. The port of `ProfileEditorScreen`.
struct ProfileEditorScreen: View {
    let profileId: String?
    var fromSettings = false
    @Environment(AppModel.self) private var app
    @Environment(\.moriviaSurfaces) private var surfaces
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
    // Once deleted, the profile is kept here while the editor fades out, so the page does not turn into Add profile
    // (another title, no Delete button) on its way out.
    @State private var kept: Profile?
    // The picture and the colour last in focus on this visit (-1 for none yet): Up or Down back into a grid lands
    // there, even if it was not chosen (see [EditorNavigation]).
    @State private var pictureFocusAt = -1
    @State private var themeFocusAt = -1

    private static let avatarColumns = 7
    // 20 themes in two even rows of ten, from edge to edge.
    private static let themeColumns = 10
    // Focus keys: the heading the panel scrolls back to, the initial, a picture and a colour.
    private static let topId = "top"
    private static let initialId = "initial"
    private static let picturePrefix = "picture:"
    private static let themePrefix = "theme:"

    private var store: ProfileStore { app.profiles }
    private var existing: Profile? { store.profiles.first { $0.id == profileId } ?? kept }
    private var others: [Profile] { store.profiles.filter { $0.id != profileId } }
    private var lockOn: Bool { newPin != nil || (!pinRemoved && existing?.locked == true) }
    private var initial: String { name.trimmed.first.map { String($0).uppercased() } ?? "?" }
    private var overlay: Bool { choosingKeys || choosingSettings || pinStep > 0 || removingPin }
    /// Changes whenever a picker or a PIN pad opens or closes.
    private var overlayKey: String { "\(choosingKeys)|\(choosingSettings)|\(pinStep > 0)|\(removingPin)" }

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
            // The pickers and the PIN pads fade in, and fade out the way they came.
            ZStack { overlays }
                .animation(.easeOut(duration: railMotion), value: overlayKey)
        }
        .environment(\.moriviaTheme, theme)
        .onExitCommand { if !overlay { close() } }
        .onAppear {
            guard !loaded else { return }
            loaded = true
            kept = store.profiles.first { $0.id == profileId }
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
            // A new picture or colour fades in over the old one, as softly as the light behind glides.
            ZStack {
                ProfileAvatar(theme: theme, initial: initial, size: dp(136), avatar: avatar)
                    .id("\(theme.key)|\(avatar)")
                    .transition(.opacity)
            }
            .animation(.easeOut(duration: railMotion), value: "\(theme.key)|\(avatar)")
            Spacer().frame(height: dp(18))
            Text(name.isEmpty ? " " : name)
                .font(MoriviaText.jakarta(22))
                .foregroundStyle(.white)
                .lineLimit(1)
            Spacer().frame(height: dp(6))
            ZStack {
                Text(theme.displayName).font(MoriviaText.small).foregroundStyle(MoriviaColors.textSecondary)
                    .id(theme)
                    .transition(.opacity)
            }
        }
        .padding(.vertical, dp(32))
        .padding(.horizontal, dp(20))
        .frame(width: dp(240))
        // The profile card keeps its glass on the lit stage.
        .background(RoundedRectangle(cornerRadius: dp(20)).fill(MoriviaColors.glassRest))
        .animation(.easeInOut(duration: 0.26), value: theme)
    }

    private var form: some View {
        ScrollViewReader { proxy in
        ScrollView {
            VStack(alignment: .leading, spacing: 0) {
                Text(L(existing == nil ? "editor_new_title" : "editor_edit_title"))
                    .font(MoriviaText.title).foregroundStyle(.white)
                    .id(Self.topId)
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
                               subtitle: others.first { $0.id == settingsFrom }?.name ?? L("editor_copy_settings_sub"),
                               softSubtitle: true) {
                        choosingSettings = true
                    }
                    Spacer().frame(height: dp(10))
                    SettingRow(title: L("editor_copy_keys"),
                               subtitle: others.first { $0.id == keysFrom }?.name ?? L("editor_copy_keys_sub"),
                               softSubtitle: true) {
                        choosingKeys = true
                    }
                    Spacer().frame(height: dp(10))
                }
                SettingToggle(title: L("editor_pin_lock"),
                              subtitle: L(lockOn ? "editor_pin_lock_on" : "editor_pin_lock_off"),
                              softSubtitle: true,
                              checked: lockOn, onChange: togglePin)
                    .focused($focus, equals: "pin")
                // Change PIN and Remove PIN lock slide open under the lock when it is turned on, and away when it is
                // turned off.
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
                        Spacer().frame(height: dp(10))
                        // Remove PIN lock, as turning the lock off does: a saved PIN is asked for first; one only
                        // chosen on this visit simply goes.
                        SettingRow(title: L("who_remove_pin")) {
                            togglePin(false)
                            // Gone at once (no PIN to ask for): back on the lock, as the row slides away.
                            if !removingPin { focus = "pin" }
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
                        // The question fades in over Delete, and the button glides to its new width.
                        CapsuleButton(L(confirmDelete ? "addons_remove_confirm" : "editor_delete"), softText: true) {
                            // Already deleted (the editor is fading out), a second press does nothing.
                            let stillThere = store.profiles.contains { $0.id == existing.id }
                            if confirmDelete && stillThere {
                                let wasActive = existing.id == store.activeId
                                app.deleteProfile(existing.id)
                                // The profile in use is gone: someone picks another before Home opens.
                                if wasActive { app.screen = .whoIsWatching } else { close() }
                            } else if !confirmDelete {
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
        .onChange(of: focus) { _, now in
            // Remember the picture and the colour last in focus on this visit.
            if let now, now.hasPrefix(Self.picturePrefix),
               let at = moriviaAvatars.firstIndex(of: String(now.dropFirst(Self.picturePrefix.count))) {
                pictureFocusAt = at
            }
            if let now, now.hasPrefix(Self.themePrefix),
               let at = MoriviaTheme.allCases.firstIndex(where: { $0.key == String(now.dropFirst(Self.themePrefix.count)) }) {
                themeFocusAt = at
            }
            // The name and the initial stand in the panel's first half: the panel glides back to its top, so the
            // heading shows whole again.
            if now == "name" || now == Self.initialId {
                withAnimation(.easeOut(duration: railMotion)) { proxy.scrollTo(Self.topId, anchor: .top) }
            }
        }
        }
        .frame(maxWidth: .infinity)
        // Black with AMOLED black on, else the dialog grey; with a faint edge on black, as Android's panel.
        .background(RoundedRectangle(cornerRadius: dp(20)).fill(surfaces.black ? surfaces.dialog : MoriviaColors.dialog.opacity(0.94)))
        .clipShape(RoundedRectangle(cornerRadius: dp(20)))
        .overlay(RoundedRectangle(cornerRadius: dp(20)).strokeBorder(surfaces.edge, lineWidth: dp(1)))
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
                .focused($focus, equals: Self.initialId)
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
                                .focused($focus, equals: Self.picturePrefix + key)
                        }
                    }
                }
            }
            .focusSection()
            // Into the pictures from above: the very picture last in focus here on this visit, before that the first
            // one; from below: the last row, in the column of the picture remembered.
            .defaultFocus($focus, pictureEntry, priority: .userInitiated)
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
                            .focused($focus, equals: Self.themePrefix + t.key)
                        if t != all[min(start + Self.themeColumns, all.count) - 1] { Spacer(minLength: 0) }
                    }
                }
            }
        }
        .focusSection()
        // Into the colours from above: the very colour last in focus here on this visit, before that the first one
        // (Amber), not one under the chosen colour; from below: the last row, in the column of the colour remembered.
        .defaultFocus($focus, themeEntry, priority: .userInitiated)
    }

    /// Whether focus now stands above the grid of [section] (2 the pictures, 3 the colours), so it comes in from above.
    private func focusAbove(_ section: Int) -> Bool {
        guard let key = focus else { return false }
        if key == "name" { return true }
        if key == Self.initialId { return section >= 2 }
        if key.hasPrefix(Self.picturePrefix) { return section >= 3 }
        return false
    }

    /// The picture focus lands on when it comes into the pictures (see [EditorNavigation]).
    private var pictureEntry: String {
        let count = moriviaAvatars.count
        let index = focusAbove(2)
            ? EditorNavigation.enterFromAbove(lastFocused: pictureFocusAt, count: count)
            : EditorNavigation.enterFromBelow(lastFocused: pictureFocusAt, selected: moriviaAvatars.firstIndex(of: avatar) ?? -1,
                                              count: count, columns: Self.avatarColumns)
        return Self.picturePrefix + moriviaAvatars[index]
    }

    /// The colour focus lands on when it comes into the colours (see [EditorNavigation]).
    private var themeEntry: String {
        let all = MoriviaTheme.allCases
        let index = focusAbove(3)
            ? EditorNavigation.enterFromAbove(lastFocused: themeFocusAt, count: all.count)
            : EditorNavigation.enterFromBelow(lastFocused: themeFocusAt, selected: all.firstIndex(of: theme) ?? -1,
                                              count: all.count, columns: Self.themeColumns)
        return Self.themePrefix + all[index].key
    }

    // MARK: Overlays

    @ViewBuilder private var overlays: some View {
        if choosingSettings {
            ChoiceDialog(title: L("editor_copy_settings"),
                         choices: [Choice(id: "", label: L("editor_copy_keys_none"))] + others.map { Choice(id: $0.id, label: $0.name) },
                         selected: settingsFrom ?? "",
                         onDismiss: { choosingSettings = false },
                         onPick: { settingsFrom = $0.isEmpty ? nil : $0; choosingSettings = false })
                .transition(.opacity)
        }
        if choosingKeys {
            ChoiceDialog(title: L("editor_copy_keys"),
                         choices: [Choice(id: "", label: L("editor_copy_keys_none"))] + others.map { Choice(id: $0.id, label: $0.name) },
                         selected: keysFrom ?? "",
                         onDismiss: { choosingKeys = false },
                         onPick: { keysFrom = $0.isEmpty ? nil : $0; choosingKeys = false })
                .transition(.opacity)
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
                .transition(.opacity)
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
                .transition(.opacity)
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
        // Already saved and fading out: a second press of Save adds nothing twice.
        guard case .profileEditor = app.screen else { return }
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
                    // The ring of the chosen picture comes and goes as softly as focus does.
                    .animation(.easeOut(duration: railMotion), value: key == selected)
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
                    // The ring of the chosen colour comes and goes as softly as focus does.
                    .animation(.easeOut(duration: railMotion), value: selected)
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

// MARK: - Navigation

/**
 * Where Up and Down land in the editor's two grids, a row at a time and keeping the column. The port of
 * `EditorNavigation`: the parts tvOS's own focus does not already do the same way.
 */
private enum EditorNavigation {
    /// The item of a grid of [count] remembered for it: the one last in focus there on this visit, else the chosen one,
    /// else the first.
    static func entry(lastFocused: Int, selected: Int, count: Int) -> Int {
        if (0..<count).contains(lastFocused) { return lastFocused }
        if (0..<count).contains(selected) { return selected }
        return 0
    }

    /// How many rows a grid of [count] items, [columns] to a row, has.
    static func rows(count: Int, columns: Int) -> Int { (count + columns - 1) / columns }

    /// The item at [column] of [row], or the last one of a shorter row.
    static func itemAt(row: Int, column: Int, count: Int, columns: Int) -> Int {
        min(row * columns + column, min((row + 1) * columns, count) - 1)
    }

    /// Down into a grid from the section above: the very item last in focus there on this visit (each grid keeps its
    /// own); before that, the first item (Amber, the first picture), not one under the chosen item.
    static func enterFromAbove(lastFocused: Int, count: Int) -> Int {
        entry(lastFocused: lastFocused, selected: -1, count: count)
    }

    /// Up into a grid from the section below: its last row, in the column of the item it remembers.
    static func enterFromBelow(lastFocused: Int, selected: Int, count: Int, columns: Int) -> Int {
        let column = entry(lastFocused: lastFocused, selected: selected, count: count) % columns
        return itemAt(row: rows(count: count, columns: columns) - 1, column: column, count: count, columns: columns)
    }
}
