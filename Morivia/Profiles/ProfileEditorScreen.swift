import SwiftUI

/// Profile editor: name, picture and theme, copying from another profile, PIN lock; delete for an existing profile. New
/// profiles start in Original.
struct ProfileEditorScreen: View {
    let profileId: String?
    var fromSettings = false
    @Environment(AppModel.self) private var app
    @Environment(\.moriviaSurfaces) private var surfaces
    @FocusState private var focus: String?

    @State private var loaded = false
    @State private var name = ""
    @State private var theme: MoriviaTheme = .original
    /// The theme the profile has or was last given by hand (395): back again when copying is set to none.
    @State private var ownTheme: MoriviaTheme = .original
    @State private var avatar = ""
    /// The profile's own picture, a link set on morivia.app (382), is the one shown.
    @State private var useLink = false
    @State private var linkAtOpen = false
    /// The system's keyboard is up for the name.
    @State private var typing = false
    /// Once deleted, the profile is kept here while the editor fades out, so the page does not turn into Add profile
    /// (another title, no Delete button) on its way out.
    @State private var kept: Profile?
    /// Where the profile stood as the page opened: Settings puts focus on the nearest one when it is gone.
    @State private var placeAtOpen = 0
    /// The pictures on offer (the account server's catalog, or the built-in ones), fixed while the editor is open.
    @State private var pictures: [String] = []

    // PIN lock: a new PIN is chosen twice (choose, then confirm) and only stored on Save.
    @State private var newPin: String?
    @State private var pinRemoved = false
    @State private var pinStep = 0
    /// The PIN pad was closed and is still fading out: Back closes nothing more until it has gone (397).
    @State private var padFading = false
    @State private var firstPin = ""
    @State private var pinError: String?
    @State private var pinAttempt = 0
    /// Turning a lock off asks for the PIN it has now, so nobody else can take it away.
    @State private var removingPin = false
    /// Changing the PIN of a profile that is already locked asks for the old one first, too.
    @State private var changingPin = false
    @State private var pinChecked = false
    /// The PIN the profile had, once it was given here: the account checks it again when the new one goes up (378).
    @State private var checkedPin: String?
    /// A first PIN chosen here while the profile got one on another TV (395): kept while the pad asks for that one.
    @State private var chosenPin: String?
    @State private var lockAsked: Task<Bool, Never>?
    /// The running check of an entered PIN: one at a time, and stopped when the pad is closed.
    @State private var pinCheck: Task<Void, Never>?
    /// True while a typed PIN is checked, so the pad can say so if it takes a while (391).
    @State private var pinWaiting = false
    /// The pad began by asking the PIN the profile has (a change): its note keeps its room for the steps after (387).
    @State private var padWithCheck = false

    /// Deleting a profile takes two presses; a locked one asks for its PIN first, as on Who's watching (378).
    @State private var confirmDelete = false
    @State private var deleteAfterCheck = false

    // Another profile whose API keys, or whose own settings, this one takes on Save; nil copies nothing.
    @State private var keysFrom: String?
    @State private var choosingKeys = false
    @State private var settingsFrom: String?
    @State private var choosingSettings = false
    /// The profile Save just made (387): it is no other profile to copy from, so the Copy rows do not show up while the
    /// editor fades out after the first profile is saved.
    @State private var savedAs: String?

    /// What takes focus back when the pad or the question over the page closes.
    @State private var focusAfter = Spot.pin
    // The picture and the colour last in focus on this visit (-1 for none yet): Up or Down back into a grid lands there, even
    // if it was not chosen (see [EditorNavigation]).
    @State private var pictureFocusAt = -1
    @State private var themeFocusAt = -1

    /// The focus keys: the parts of the page, and what stands before a picture's or a colour's own name.
    private enum Spot {
        static let name = "name", initial = "initial", link = "link", copySettings = "copySettings", copyKeys = "copyKeys"
        static let pin = "pin", changePin = "changePin", removePin = "removePin", save = "save", cancel = "cancel", delete = "delete"
        static let picture = "picture:", theme = "theme:"
    }

    /// The PIN the profile has is asked for (turning the lock off or changing it, or before Delete); 1 and 2 choose a new one.
    private static let padCheck = 0
    private static let top = "top"
    /// Since 378, an existing longer name stays as it is until it is edited.
    private static let nameMost = 20
    private static let pictureColumns = 7
    /// 12 themes in two even rows of six, from edge to edge.
    private static let themeColumns = 6
    /// After Save, the confirmations wait until the editor has faded out and the page under it stands still (382).
    private static let noticeAfterClose: Int64 = 700
    /// What a deletion takes with it, said once Delete was pressed the first time.
    private static let deleteWarning = "profile_delete_body"

    private var store: ProfileStore { app.profiles }
    private var existing: Profile? { store.profiles.first { $0.id == profileId } ?? kept }
    private var others: [Profile] { store.profiles.filter { $0.id != profileId && $0.id != savedAs } }
    private var lockOn: Bool { newPin != nil || (!pinRemoved && existing?.locked == true) }
    private var asksOldPin: Bool { existing?.locked == true && !pinRemoved && !pinChecked }
    private var initial: String { Profile.initial(of: name) }
    private var blank: Bool { name.trimmed.isEmpty }
    private var overlay: Bool { choosingKeys || choosingSettings || pinStep > 0 || removingPin }
    private var open: Bool {
        if case .profileEditor = app.screen { return true }
        return false
    }
    /// The profile's own picture: offered first when there is one; kept either way.
    private var pictureLink: String? { existing?.pictureUrl.flatMap { PictureLink.acceptable($0) ? $0 : nil } }
    /// The profile was removed on the account or another TV while it is edited here (395).
    private var removedElsewhere: Bool { loaded && profileId != nil && !store.profiles.contains { $0.id == profileId } }

    var body: some View {
        // Until the page has opened, the stage is lit for the profile being edited, never Original for a moment.
        let shownTheme: MoriviaTheme = loaded ? theme : (existing?.theme ?? .original)
        MoriviaStage(theme: shownTheme) {
            HStack(alignment: .center, spacing: dp(24)) {
                card(shownTheme)
                form(shownTheme)
            }
            .padding(.horizontal, dp(56))
            .padding(.vertical, dp(28))
            .disabled(overlay)
            // What a deletion takes with it (382) lies over the top of the page, away from the buttons at the bottom, and takes
            // no room.
            .overlay(alignment: .top) { Notice().padding(.top, dp(28)) }
            questions
            pad
        }
        // A theme or a picture chosen here changes the whole page in the light's one glide (387): the card, the pictures, the
        // buttons and the switch, nothing after.
        .environment(\.moriviaTheme, shownTheme)
        .environment(\.moriviaThemeGlide, true)
        .onExitCommand { if !overlay && !padFading { close() } }
        .fadingOut(pinStep > 0 || removingPin, $padFading)
        .onAppear(perform: begin)
        .task { await opened() }
        .onChange(of: removedElsewhere || noRoom) { _, gone in if gone { leaveGone() } }
        .onChange(of: overlay) { _, now in if !now { focusBack() } }
        .onChange(of: focus) { before, now in
            remember(now)
            // Gone from Delete to something else on the page: the button asks anew the next time (397).
            if before == Spot.delete, let now, now != Spot.delete { keep() }
        }
    }

    // MARK: Opening

    private func begin() {
        if loaded { return }
        loaded = true
        kept = store.profiles.first { $0.id == profileId }
        placeAtOpen = store.profiles.firstIndex { $0.id == profileId } ?? 0
        pictures = AvatarCatalog.shared.ids
        name = kept?.name ?? ""
        theme = kept?.theme ?? .original
        ownTheme = theme
        avatar = kept?.avatar ?? ""
        useLink = kept?.shownLink != nil
        linkAtOpen = useLink
        // The page opens on the name at the top. From Settings, focus comes with the fade: Settings then stands still while this
        // page is built unseen.
        if !fromSettings { focus = Spot.name }
    }

    private func opened() async {
        let fade = RootFade.shared
        if fromSettings {
            await until(1_500) { if case .profileEditor = fade.coming { return true } else { return false } }
            if focus == nil { focus = Spot.name }
        }
        // The page is in and stands still: typing begins and the keyboard comes, this once (395). Not when the page was left
        // meanwhile, or something else on it is in focus.
        await until {
            if !open { return true }
            if case .profileEditor = fade.shown { return !fade.fading }
            return false
        }
        if Task.isCancelled || !open { return }
        if focus == Spot.name && !overlay { typing = true }
    }

    private func remember(_ now: String?) {
        guard let now else { return }
        if now.hasPrefix(Spot.picture), let at = pictures.firstIndex(of: String(now.dropFirst(Spot.picture.count))) { pictureFocusAt = at }
        if now.hasPrefix(Spot.theme), let at = MoriviaTheme.allCases.firstIndex(where: { $0.key == String(now.dropFirst(Spot.theme.count)) }) {
            themeFocusAt = at
        }
    }

    /// Focus goes back where the pad or the question was opened from (390); Change PIN takes it once it has slid open.
    private func focusBack() {
        let spot = focusAfter == Spot.changePin && !lockOn ? Spot.pin : focusAfter
        Task { @MainActor in await takeFocus({ overlay || focus == spot }, { focus = spot }) }
    }

    // MARK: The card

    private func card(_ shown: MoriviaTheme) -> some View {
        let picture = "\(shown.key)|\(useLink)|\(avatar)"
        return VStack(spacing: 0) {
            // A new picture or colour fades in over the old one, as softly as the light behind glides.
            ZStack {
                ProfileAvatar(theme: shown, initial: initial, size: dp(136), avatar: avatar, link: useLink ? pictureLink : nil)
                    .id(picture)
                    .transition(.opacity)
            }
            .frame(width: dp(136), height: dp(136))
            .modifier(ThemeGlide(value: picture))
            Spacer().frame(height: dp(18))
            // A name wider than the card gets smaller instead of being cut in the middle of a letter; the line keeps its height,
            // so nothing under it moves while the name is typed (395).
            Text(" ").font(MoriviaText.jakarta(22)).frame(maxWidth: .infinity).overlay {
                Text(name.isEmpty ? " " : ownDirection(name))
                    .font(MoriviaText.jakarta(22))
                    .foregroundStyle(.white)
                    .lineLimit(1)
                    .minimumScaleFactor(12.0 / 22.0)
            }
            Spacer().frame(height: dp(6))
            // The old and the new name only fade, neither moves sideways while the two are drawn together (390).
            ZStack {
                Text(shown.displayName)
                    .font(MoriviaText.small)
                    .foregroundStyle(MoriviaColors.textSecondary)
                    .lineLimit(1)
                    .frame(maxWidth: .infinity)
                    .id(shown)
                    .transition(.opacity)
            }
            .modifier(ThemeGlide(value: shown))
        }
        .padding(.vertical, dp(32))
        .padding(.horizontal, dp(20))
        .frame(width: dp(240))
        // The profile card keeps its glass on the lit stage, whatever AMOLED black says; only the form beside it and the menus
        // follow it.
        .background(RoundedRectangle(cornerRadius: dp(20)).fill(MoriviaColors.glassRest))
    }

    // MARK: The form

    private func form(_ shown: MoriviaTheme) -> some View {
        let shape = RoundedRectangle(cornerRadius: dp(20))
        return ScrollViewReader { proxy in
            ScrollView {
                VStack(alignment: .leading, spacing: 0) {
                    Text(L(existing == nil ? "editor_new_title" : "editor_edit_title"))
                        .font(MoriviaText.title).foregroundStyle(.white)
                    Spacer().frame(height: dp(24))
                    label("editor_name")
                    Spacer().frame(height: dp(8))
                    nameRow
                    Spacer().frame(height: dp(24))
                    firstPictures(shown)
                    Spacer().frame(height: dp(24))
                    label("editor_pictures")
                    Spacer().frame(height: dp(10))
                    pictureGrid(shown)
                    Spacer().frame(height: dp(24))
                    label("editor_theme")
                    Spacer().frame(height: dp(10))
                    themeGrid
                    Spacer().frame(height: dp(20))
                    copyRows
                    lockRows
                    Spacer().frame(height: dp(20))
                    buttons
                }
                .padding(dp(32))
                // The panel's own top, with the room over the heading.
                .id(Self.top)
            }
            .onChange(of: focus) { _, now in
                // The name and the initial stand in the panel's first half: the panel glides back to its top, so the heading
                // shows whole again.
                if now == Spot.name || now == Spot.initial || now == Spot.link {
                    withAnimation(Soft.motion()) { proxy.scrollTo(Self.top, anchor: .top) }
                }
            }
        }
        .frame(maxWidth: .infinity)
        .background(shape.fill(surfaces.black ? surfaces.dialog : MoriviaColors.dialog.opacity(0.94)))
        .clipShape(shape)
        .overlay(shape.strokeBorder(surfaces.edge, lineWidth: dp(1)))
    }

    private func label(_ key: String) -> some View {
        Text(L(key)).font(MoriviaText.small).foregroundStyle(MoriviaColors.textSecondary)
    }

    /// The name as a row; a press opens the keyboard. No name yet: a hint, so the row does not look empty.
    private var nameRow: some View {
        FocusButton(action: { typing = true }) { focused in
            let shape = RoundedRectangle(cornerRadius: dp(14))
            Text(blank ? L("editor_name_hint") : ownDirection(name))
                .font(MoriviaText.button)
                .foregroundStyle(blank ? MoriviaColors.textTertiary : .white)
                .lineLimit(1)
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.horizontal, dp(18))
                .padding(.vertical, dp(14))
                .background(shape.fill(focused ? MoriviaColors.glassFocus : surfaces.cardRest))
                .overlay(shape.strokeBorder(focused ? Color.white : surfaces.edge, lineWidth: dp(2)))
        }
        .focused($focus, equals: Spot.name)
        .background {
            SystemKeyboard(text: $name, typing: $typing, hint: L("editor_name_hint"), keep: { VisibleSigns.take($0, Self.nameMost) })
                .frame(width: 1, height: 1)
        }
    }

    /// The initial, a section of its own, with the profile's own picture beside it when there is one (382).
    private func firstPictures(_ shown: MoriviaTheme) -> some View {
        VStack(alignment: .leading, spacing: dp(10)) {
            label("editor_initial")
            HStack(alignment: pictureLink != nil ? .top : .center, spacing: 0) {
                PictureCircle(theme: shown, initial: initial, picture: "", chosen: !useLink && avatar.isEmpty) { pick("") }
                    .focused($focus, equals: Spot.initial)
                if let pictureLink {
                    Spacer().frame(width: dp(12))
                    PictureCircle(theme: shown, initial: initial, picture: "", chosen: useLink, label: L("editor_your_picture"),
                                  link: pictureLink) { useLink = true }
                        .focused($focus, equals: Spot.link)
                } else if app.account.signedIn {
                    // Where a picture of the profile's own is added: quietly, beside the initial.
                    Spacer().frame(width: dp(16))
                    label("editor_picture_on_site")
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .focusSection()
            .defaultFocus($focus, Spot.initial, priority: .userInitiated)
        }
        // A picture set on morivia.app while the page is open comes in softly, and what stands under it glides (397).
        .animation(Soft.motion(), value: pictureLink)
    }

    private func pick(_ picture: String) {
        avatar = picture
        useLink = false
    }

    /// Morivia's drawings, seven to a row. A press chooses; the card on the left shows it.
    private func pictureGrid(_ shown: MoriviaTheme) -> some View {
        VStack(alignment: .leading, spacing: dp(10)) {
            ForEach(Array(stride(from: 0, to: pictures.count, by: Self.pictureColumns)), id: \.self) { start in
                HStack(spacing: 0) {
                    ForEach(pictures[start..<min(start + Self.pictureColumns, pictures.count)], id: \.self) { key in
                        PictureCircle(theme: shown, initial: initial, picture: key, chosen: !useLink && avatar == key,
                                      label: AvatarCatalog.shared.title(key) ?? key.prefix(1).uppercased() + key.dropFirst()) { pick(key) }
                            .focused($focus, equals: Spot.picture + key)
                    }
                }
                // The row reaches across the panel: Down over a shorter last row lands on its last picture.
                .frame(maxWidth: .infinity, alignment: .leading)
                .focusSection()
            }
        }
        .focusSection()
        // Into the pictures from above: the very picture last in focus here on this visit, before that the first one; from
        // below: the last row, in the column of the picture remembered.
        .defaultFocus($focus, pictureEntry, priority: .userInitiated)
    }

    /// The colours, six to a row, spread from the left edge of the panel to the right one.
    private var themeGrid: some View {
        let all = Array(MoriviaTheme.allCases)
        return VStack(spacing: dp(10)) {
            ForEach(Array(stride(from: 0, to: all.count, by: Self.themeColumns)), id: \.self) { start in
                let row = Array(all[start..<min(start + Self.themeColumns, all.count)])
                HStack(spacing: 0) {
                    ForEach(row) { t in
                        ThemeCircle(theme: t, chosen: t == theme) {
                            theme = t
                            ownTheme = t
                        }
                        .focused($focus, equals: Spot.theme + t.key)
                        if t != row.last { Spacer(minLength: 0) }
                    }
                }
                .focusSection()
            }
        }
        .focusSection()
        // Into the colours as into the pictures.
        .defaultFocus($focus, themeEntry, priority: .userInitiated)
    }

    /// Whether focus now stands above the pictures, or above the colours, so it comes in from above.
    private func comesFromAbove(toThemes: Bool) -> Bool {
        guard let focus else { return false }
        return [Spot.name, Spot.initial, Spot.link].contains(focus) || (toThemes && focus.hasPrefix(Spot.picture))
    }

    private var pictureEntry: String {
        if pictures.isEmpty { return Spot.initial }
        let at = EditorNavigation.entry(fromAbove: comesFromAbove(toThemes: false), lastFocused: pictureFocusAt,
                                        chosen: pictures.firstIndex(of: avatar) ?? -1, count: pictures.count, columns: Self.pictureColumns)
        return Spot.picture + pictures[at]
    }

    private var themeEntry: String {
        let all = MoriviaTheme.allCases
        let at = EditorNavigation.entry(fromAbove: comesFromAbove(toThemes: true), lastFocused: themeFocusAt,
                                        chosen: all.firstIndex(of: theme) ?? -1, count: all.count, columns: Self.themeColumns)
        return Spot.theme + all[at].key
    }

    /// Copying is offered while another profile exists to copy from; if that changes, the rows slide.
    private var copyRows: some View {
        Reveal(visible: !others.isEmpty) {
            SettingRow(title: L("editor_copy_settings"), subtitle: nameOf(settingsFrom) ?? L("editor_copy_settings_sub"), softSubtitle: true) {
                focusAfter = Spot.copySettings
                choosingSettings = true
            }
            .focused($focus, equals: Spot.copySettings)
            Spacer().frame(height: dp(10))
            SettingRow(title: L("editor_copy_keys"), subtitle: nameOf(keysFrom) ?? L("editor_copy_keys_sub"), softSubtitle: true) {
                focusAfter = Spot.copyKeys
                choosingKeys = true
            }
            .focused($focus, equals: Spot.copyKeys)
            Spacer().frame(height: dp(10))
        }
    }

    private func nameOf(_ id: String?) -> String? { others.first { $0.id == id }.map { ownDirection($0.name) } }

    private var lockRows: some View {
        VStack(alignment: .leading, spacing: 0) {
            SettingToggle(title: L("editor_pin_lock"), subtitle: L(lockOn ? "editor_pin_lock_on" : "editor_pin_lock_off"), softSubtitle: true,
                          checked: lockOn) { on in
                focusAfter = Spot.pin
                if on { choosePin() } else { takeLockOff() }
            }
            .focused($focus, equals: Spot.pin)
            // Change PIN and Remove PIN lock slide open under the lock when it is turned on, and away when it is turned off.
            Reveal(visible: lockOn) {
                Spacer().frame(height: dp(10))
                SettingRow(title: L("editor_change_pin")) {
                    focusAfter = Spot.changePin
                    if asksOldPin && newPin == nil {
                        changingPin = true
                        askOldPin()
                    } else {
                        choosePin()
                    }
                }
                .focused($focus, equals: Spot.changePin)
                Spacer().frame(height: dp(10))
                // Remove PIN lock, as turning the lock off does: a saved PIN is asked for first; one only chosen on this visit
                // simply goes.
                SettingRow(title: L("who_remove_pin")) {
                    focusAfter = Spot.pin
                    takeLockOff()
                    if !removingPin { focus = Spot.pin }
                }
                .focused($focus, equals: Spot.removePin)
            }
        }
    }

    private var buttons: some View {
        HStack(spacing: dp(14)) {
            CapsuleButton(L("editor_save"), primary: true, enabled: !blank, action: save)
                .focused($focus, equals: Spot.save)
            CapsuleButton(L("editor_cancel")) { close() }
                .focused($focus, equals: Spot.cancel)
            if let existing {
                // The question fades in over Delete, and the button glides to its new width. In a long language the words get
                // smaller instead of being cut.
                CapsuleButton(L(confirmDelete ? "addons_remove_confirm" : "editor_delete"), softText: true, fit: true) { delete(existing) }
                    .focused($focus, equals: Spot.delete)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .focusSection()
        // Moving down onto the buttons always lands on Save, or on Cancel while Save is off.
        .defaultFocus($focus, blank ? Spot.cancel : Spot.save, priority: .userInitiated)
    }

    // MARK: Over the page

    @ViewBuilder private var questions: some View {
        if choosingSettings {
            CopyFromDialog(keys: false, others: others, selected: settingsFrom, gone: removedElsewhere || noRoom,
                           onPick: { from in
                               // The other profile's theme comes along with its settings, on the page at once (395).
                               if from != settingsFrom { theme = others.first { $0.id == from }?.theme ?? ownTheme }
                               settingsFrom = from
                               choosingSettings = false
                           },
                           onDismiss: { choosingSettings = false })
        }
        if choosingKeys {
            CopyFromDialog(keys: true, others: others, selected: keysFrom, gone: removedElsewhere || noRoom,
                           onPick: { from in
                               keysFrom = from
                               choosingKeys = false
                           },
                           onDismiss: { choosingKeys = false })
        }
    }

    private var padStep: Int? {
        if removingPin && existing != nil { return Self.padCheck }
        return pinStep > 0 ? pinStep : nil
    }

    /// One PIN pad for every step of a visit, so asking the PIN it has, choosing a new one and confirming it change softly
    /// inside the same card (387), and it fades out the way it came.
    private var pad: some View {
        Lingering(value: padStep) { step, open in
            let checking = step == Self.padCheck
            PinPad(title: checking ? L("pin_enter_for", ownDirection(existing?.name ?? "")) : L(step == 1 ? "pin_choose" : "pin_confirm"),
                   error: pinError, resetKey: pinAttempt, open: open,
                   blockedUntil: checking ? existing.map { app.pinGuard.blockedUntil($0.id) } ?? 0 : 0,
                   note: checking || padWithCheck ? L("pin_forgot") : nil,
                   // A guest has no account to reset the PIN on, so the line stays hidden in its kept room (388).
                   noteShown: checking && !app.guest,
                   checking: pinWaiting,
                   onComplete: { pin in if checking { checkPin(pin) } else { chosen(pin) } },
                   onCancel: {
                       pinCheck?.cancel()
                       pinCheck = nil
                       if checking {
                           removingPin = false
                           changingPin = false
                           deleteAfterCheck = false
                           chosenPin = nil
                           pinError = nil
                       } else {
                           pinStep = 0
                       }
                   })
        }
    }

    // MARK: The PIN

    private func takeLockOff() {
        if asksOldPin { return askOldPin() }
        // Off after the old PIN was given: no PIN at all, not back to the old one.
        newPin = nil
        if existing?.locked == true { pinRemoved = true }
    }

    private func askOldPin() {
        pinError = nil
        pinAttempt += 1
        padWithCheck = true
        removingPin = true
    }

    private func choosePin(afterCheck: Bool = false) {
        padWithCheck = afterCheck
        lockAsked = nil
        if let existing, !existing.locked, !afterCheck { lockAsked = app.askLock(existing.id) }
        firstPin = ""
        pinError = nil
        // A change goes on in the same pad: the digits clear for the new PIN (387).
        pinAttempt += 1
        pinStep = 1
    }

    /// The PIN the profile has, given on the pad: one check at a time, stopped when the pad is closed.
    private func checkPin(_ pin: String) {
        guard let profile = existing, pinCheck == nil else { return }
        pinCheck = Task {
            defer { pinCheck = nil }
            // A lock from the account is checked there (five wrong tries lock it for three minutes, 386); offline, the last PIN
            // that was right, under the same rule.
            pinWaiting = true
            let answer = await app.checkPin(profile, pin)
            pinWaiting = false
            // Closed with Back while the account was asked: the answer changes nothing.
            guard removingPin, !Task.isCancelled else { return }
            guard answer.ok else {
                pinError = answer.blockedUntil > 0 ? nil : L(answer.unchecked ? "pin_cant_check" : "pin_wrong")
                pinAttempt += 1
                return
            }
            pinError = nil
            pinChecked = true
            checkedPin = pin
            if let chosen = chosenPin {
                // The PIN set elsewhere was right: the one chosen before takes its place at Save (395).
                chosenPin = nil
                newPin = chosen
                pinRemoved = false
            } else if deleteAfterCheck {
                // Delete: the PIN was right, the button now asks to press again.
                deleteAfterCheck = false
                confirmDelete = true
                app.showNotice(Self.deleteWarning)
            } else if changingPin {
                // Change PIN: the same pad goes on to the new PIN (387).
                changingPin = false
                choosePin(afterCheck: true)
            } else {
                newPin = nil
                pinRemoved = true
            }
            removingPin = false
        }
    }

    /// A new PIN, typed the first and then the second time.
    private func chosen(_ pin: String) {
        if pinStep == 1 {
            firstPin = pin
            pinError = nil
            pinStep = 2
            pinAttempt += 1
            return
        }
        if pin != firstPin {
            pinError = L("pin_mismatch")
            pinStep = 1
            pinAttempt += 1
            return
        }
        if pinCheck != nil { return }
        pinCheck = Task {
            defer { pinCheck = nil }
            pinWaiting = true
            let elsewhere = await app.lockedElsewhere(lockAsked)
            pinWaiting = false
            // Closed with Back meanwhile: nothing is chosen.
            guard pinStep > 0, !Task.isCancelled else { return }
            if elsewhere {
                chosenPin = pin
                pinError = L("pin_already")
                pinAttempt += 1
                padWithCheck = true
                removingPin = true
            } else {
                newPin = pin
                pinRemoved = false
            }
            pinStep = 0
        }
    }

    // MARK: Delete

    private func delete(_ profile: Profile) {
        if !confirmDelete && profile.locked && !pinChecked {
            focusAfter = Spot.delete
            deleteAfterCheck = true
            askOldPin()
            return
        }
        if !confirmDelete {
            confirmDelete = true
            app.showNotice(Self.deleteWarning)
            return
        }
        // Already deleted (the editor is fading out), a second press does nothing.
        guard store.profiles.contains(where: { $0.id == profile.id }) else { return }
        let wasActive = profile.id == store.activeId
        app.hideNotice()
        app.deleteProfile(profile.id)
        // The profile in use is gone: someone picks another before Home opens.
        if wasActive { app.screen = .whoIsWatching } else { close() }
    }

    /// Delete is not meant after all: the button asks anew the next time, and what it said goes (397).
    private func keep() {
        if !confirmDelete { return }
        confirmDelete = false
        if app.notice == Self.deleteWarning { app.hideNotice() }
    }

    /// Other devices filled the account while a new profile is made here: there is no room for it (397).
    private var noRoom: Bool { loaded && profileId == nil && savedAs == nil && store.profiles.count >= maxProfiles }

    // MARK: Leaving

    /// Removed on the account or another TV, or no room left for a new one: the page and whatever is open on it close softly, and nothing is saved. As after
    /// Delete here, someone picks another when it was the one in use.
    private func leaveGone() {
        if !open { return }
        pinCheck?.cancel()
        pinCheck = nil
        removingPin = false
        pinStep = 0
        typing = false
        app.hideNotice()
        if noRoom {
            app.showNotices(["profile_six_already"], after: Soft.still() ? .zero : .milliseconds(Self.noticeAfterClose))
            return close(on: store.activeId)
        }
        if store.active == nil { app.screen = .whoIsWatching } else { close() }
    }

    private func close() { close(on: profileId ?? (fromSettings ? nil : WhoIsWatchingScreen.focusAdd)) }

    private func close(on focusId: String?) {
        keep()
        // Settings puts focus back on the profile's row, whatever it is called now; on the nearest one when it is gone, and on
        // the new profile when it was the last there is room for, as Add profile is gone then (395).
        if fromSettings {
            let all = store.profiles
            var row: Profile?
            if let profileId {
                row = all.first { $0.id == profileId } ?? (all.isEmpty ? nil : all[min(placeAtOpen, all.count - 1)])
            } else if all.count >= WhoIsWatchingScreen.maxProfiles {
                row = all.first { $0.id == focusId }
            }
            if let row { app.settingsReturnTo = ProfilesPane.profileRow(row.id) }
        }
        // Who's watching puts focus back on the profile just edited, or on the new one (378); Add profile left without saving
        // puts it back on the Add profile card it was opened from (380).
        app.whoFocusId = focusId
        app.screen = fromSettings ? .main : .whoIsWatching
    }

    private func save() {
        // Already saved and fading out: a second press of Save adds nothing twice. Gone meanwhile: the page is about to close
        // (395). Save is off while the name is blank (394); nothing happens, should a press still arrive.
        if !open || removedElsewhere || noRoom || blank { return }
        let model = app
        // On an account the PIN is the account's: it goes to the account at Save (393), and the lock comes here with the
        // account's yes (391). Without an account it is stored at once.
        let pinOnAccount = model.pinsOnAccount && (newPin != nil || pinRemoved)
        let savedAt = Uptime.ms
        let pin = newPin
        let wasLocked = existing?.locked == true
        var pinAnswer: Task<String?, Never>?
        // The PIN is asked of the account first and alone (393): its call starts ahead of the profile's other messages to the
        // account, which queue behind it and go once it has its answer, whatever it is.
        func sendPin(_ id: String) {
            guard pinOnAccount else { return }
            let current = checkedPin
            pinAnswer = Task { @MainActor in await model.changePin(id, pin, current: current) }
        }
        let saved: Profile
        if let existing {
            // Only what was changed on this page (397): the rest stays as it is now, also when another TV or the site changed it
            // while the page was open.
            var updated = existing
            if name != kept?.name { updated.name = name }
            if theme != kept?.theme { updated.theme = theme }
            if avatar != kept?.avatar { updated.avatar = avatar }
            // Your picture, or a built-in one again (382): the link itself stays on the account.
            let linkChanged = pictureLink != nil && useLink != linkAtOpen && useLink != existing.usesPictureLink
            if linkChanged { updated.usesPictureLink = useLink }
            if !pinOnAccount {
                if let pin { updated = updated.withPin(pin) } else if pinRemoved { updated = updated.withPin(nil) }
            }
            store.update(updated)
            sendPin(existing.id)
            if linkChanged { model.sync.usePictureLink(existing.id, useLink) }
            saved = updated
        } else {
            saved = store.create(name, theme, pin: pinOnAccount ? nil : pin, avatar: avatar)
            savedAs = saved.id
            sendPin(saved.id)
            model.startOwnAddons(saved.id)
            model.startOwnData(saved.id)
            model.startOwnKeys(saved.id)
        }
        // Its theme is on the page already, unless another was chosen by hand after it. A profile chosen to copy from that is
        // gone since gives nothing (395).
        let settingsSource = others.first { $0.id == settingsFrom }?.id
        if let settingsSource { model.copySettings(from: settingsSource, to: saved.id, withTheme: false) }
        let keysFilled = others.first { $0.id == keysFrom }.map { model.copyKeys(from: $0.id, to: saved.id) }
        // The account follows a new name or colour, so the site and the other TVs show the same.
        model.sync.profilesChanged()
        // On an account the lock is the account's, so every TV asks for the same PIN. Its notice comes with the account's
        // answer, after the others.
        if let pinAnswer {
            Task { @MainActor in
                let notSaved = await pinAnswer.value
                // Never over the closing editor: the notice still waits until it has gone.
                let left = Self.noticeAfterClose - (Uptime.ms - savedAt)
                if !Soft.still() && left > 0 { try? await Task.sleep(for: .milliseconds(left)) }
                model.showNoticesAfter([notSaved ?? (pin == nil ? "profile_pin_removed" : wasLocked ? "profile_pin_changed" : "profile_pin_saved")])
            }
        }
        // What was done, once the editor has faded out (382).
        model.showNotices(ProfileNotices.afterSave(pinSet: pin != nil && !pinOnAccount, wasLocked: wasLocked,
                                                   pinRemoved: pinRemoved && !pinOnAccount, settingsCopied: settingsSource != nil,
                                                   keysCopied: (keysFilled ?? 0) > 0, keysMissingNone: keysFilled == 0),
                          after: Soft.still() ? .zero : .milliseconds(Self.noticeAfterClose))
        close(on: saved.id)
    }
}

// MARK: - Copy from

/**
 * Which profile to copy settings ([keys] false) or API keys ([keys] true) from, or none: the editor's rows and Copy settings
 * in the hold-OK menu on Who's watching. [onPick] gets the profile's id, or nil for none.
 */
struct CopyFromDialog: View {
    let keys: Bool
    let others: [Profile]
    let selected: String?
    var dim: DialogDim = .soft
    var ignoreHeldKey = false
    var onOpening: (() -> Void)? = nil
    var onClosing: ((String?) -> Void)? = nil
    var gone = false
    let onPick: (String?) -> Void
    let onDismiss: () -> Void

    private static let none = ""

    var body: some View {
        ChoiceDialog(title: L(keys ? "editor_copy_keys" : "editor_copy_settings"),
                     choices: [Choice(id: Self.none, label: L("editor_copy_keys_none"))] + others.map { Choice(id: $0.id, label: ownDirection($0.name)) },
                     selected: selected ?? Self.none, ignoreHeldKey: ignoreHeldKey, dim: dim, onClosing: onClosing, onOpening: onOpening,
                     gone: gone, onDismiss: onDismiss,
                     onPick: { onPick($0 == Self.none ? nil : $0) })
    }
}

// MARK: - Circles

private struct PictureCircle: View {
    let theme: MoriviaTheme
    let initial: String
    let picture: String
    let chosen: Bool
    /// The picture's name, shown under it. The initial has none.
    var label: String? = nil
    /// Your picture's link (382): drawn over the initial once loaded.
    var link: String? = nil
    let onSelect: () -> Void

    private static let cell = dp(60)

    var body: some View {
        FocusButton(action: onSelect) { focused in
            VStack(spacing: dp(4)) {
                ZStack {
                    // A new theme fades in over the old one in the light's glide (387).
                    ProfileAvatar(theme: theme, initial: initial, size: dp(44), avatar: picture, link: link)
                        .id(theme)
                        .transition(.opacity)
                }
                .frame(width: dp(44), height: dp(44))
                .modifier(ThemeGlide(value: theme))
                .padding(dp(4))
                // The ring of the chosen picture comes and goes as softly as focus does.
                .overlay {
                    Circle().strokeBorder(theme.accent, lineWidth: dp(2))
                        .opacity(chosen && !focused ? 1 : 0)
                        .modifier(ThemeGlide(value: chosen))
                        .modifier(ThemeGlide(value: theme))
                    Circle().strokeBorder(Color.white, lineWidth: dp(2)).opacity(focused ? 1 : 0)
                }
                .scaleEffect(focused ? 1.08 : 1)
                if let label { CircleName(name: label, focused: focused, whole: link != nil) }
            }
            // Your picture's name is longer than the drawings' names: its cell grows to the whole name, never cutting it.
            .frame(minWidth: label != nil ? Self.cell : nil, maxWidth: label != nil && link == nil ? Self.cell : nil)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(label ?? initial)
            .accessibilityAddTraits(chosen ? [.isButton, .isSelected] : .isButton)
        }
    }
}

private struct ThemeCircle: View {
    let theme: MoriviaTheme
    let chosen: Bool
    let onSelect: () -> Void

    var body: some View {
        // Only a press changes the page: resting on a colour shows nothing new.
        FocusButton(action: onSelect) { focused in
            VStack(spacing: dp(4)) {
                Circle().fill(theme.swatch)
                    .padding(dp(5))
                    .frame(width: dp(42), height: dp(42))
                    // The ring of the chosen colour comes and goes as softly as focus does.
                    .overlay {
                        Circle().strokeBorder(Color.white.opacity(0.55), lineWidth: dp(2))
                            .opacity(chosen && !focused ? 1 : 0)
                            .modifier(ThemeGlide(value: chosen))
                        Circle().strokeBorder(Color.white, lineWidth: dp(2)).opacity(focused ? 1 : 0)
                    }
                    .scaleEffect(focused ? 1.08 : 1)
                // In the app's language, as on the card beside it (397).
                CircleName(name: theme.localName, focused: focused)
            }
            .frame(width: dp(50))
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(theme.localName)
            .accessibilityAddTraits(chosen ? [.isButton, .isSelected] : .isButton)
        }
    }
}

/// The small name under a picture or a colour, lighting up with it.
private struct CircleName: View {
    let name: String
    let focused: Bool
    var whole = false

    var body: some View {
        Text(name)
            .font(MoriviaFonts.font(MoriviaFonts.inter, size: dp(10), weight: 400))
            .foregroundStyle(focused ? Color.white : MoriviaColors.textSecondary)
            .lineLimit(1)
            // In large text a long name gets smaller instead of losing its last letter (395).
            .minimumScaleFactor(whole ? 1 : 0.7)
            .fixedSize(horizontal: whole, vertical: false)
    }
}

// MARK: - Navigation

/// Where focus lands as it comes into one of the editor's two grids: each keeps its own place, a row at a time and in the
/// same column. Inside a grid the system's own focus goes the same way.
enum EditorNavigation {
    /// From above: the very item last in focus there on this visit; before that the first one, not one under the chosen item.
    /// From below: the last row, in the column of the item remembered, else of the chosen one.
    static func entry(fromAbove: Bool, lastFocused: Int, chosen: Int, count: Int, columns: Int) -> Int {
        let items = 0..<count
        if fromAbove { return items.contains(lastFocused) ? lastFocused : 0 }
        let kept = items.contains(lastFocused) ? lastFocused : items.contains(chosen) ? chosen : 0
        let lastRow = (count - 1) / columns
        return min(lastRow * columns + kept % columns, count - 1)
    }
}
