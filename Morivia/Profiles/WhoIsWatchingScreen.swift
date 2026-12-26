import SwiftUI

/// What the menu of a profile (OK held) can do.
private enum WhoMenu {
    static let edit = "edit", delete = "delete", pin = "pin", move = "move", unpin = "unpin", cancel = "cancel", copy = "copy"
}

/// The profile a PIN is asked for, and what comes after it: nil opens the profile, else the menu's Delete or Copy settings.
private struct PinTarget: Equatable {
    let profile: Profile
    let then: String?
}

/// The step the shared PIN pad is on for [profile] (387).
private struct PadStep: Equatable {
    let profile: Profile
    let step: Int

    /// Asks the PIN the profile has; 1 and 2 choose and confirm a new one.
    static let check = 0
}

/**
 * Set by Who's watching's menu while its card is still on screen (390): the editor is built unseen under it, and its fade
 * starts only when this is let go, right as the card has faded, so the two never show together and nothing waits.
 */
@MainActor
enum EditorHold {
    private static var held: SyncSignal?
    /// The longest the editor waits for the menu's card to fade; the card takes [railMotion].
    private static let most: Int64 = 1200

    static func begin() { held = SyncSignal() }
    static func release() { held?.send() }

    static func wait() async {
        guard let hold = held else { return }
        _ = await hold.wait(most)
        if held === hold { held = nil }
    }
}

/**
 * Who's watching: up to six profiles on glass cards and Add Profile after them, together in the middle of the
 * screen. The stage takes the colour of the profile in focus. OK opens a profile; holding OK (or Play/Pause)
 * opens its menu: edit, copy settings, delete, PIN code, move.
 */
struct WhoIsWatchingScreen: View {
    @Environment(AppModel.self) private var app
    @State private var focusedTheme: MoriviaTheme?
    @FocusState private var focus: String?
    /// The card focus belongs on, and where it stands: when its profile is removed elsewhere, focus goes to the one beside it.
    @State private var focusKey: String?
    @State private var focusAt = 0
    /// The card focus is on its way back to, after a page that was left before it had come in.
    @State private var returning: String?
    @State private var opened = false

    // The row as the page shows it; it follows the profiles, each change with its own motion. nil until the page is up.
    @State private var row: [Profile]?
    /// Profiles as they last were, for what is open for one that is gone and closes softly (395).
    @State private var lastSeen: [String: Profile] = [:]
    /// Removed on the account or another TV while the page shows (395): the card fades out where it stands first.
    @State private var going: Set<String> = []
    // A deleted profile's card fades out first (removingId), then leaves the row (hidden) so the others glide
    // together; the profile itself is deleted (store, account, its data) once they stand still.
    @State private var removingId: String?
    @State private var hidden: Set<String> = []
    @State private var deletedHere: Set<String> = []
    // Moving a profile reorders the row here, step by step; the new order is written once, when the move ends.
    @State private var movingId: String?
    @State private var order: [String]?

    // A locked profile asks for its PIN before it opens, before it is deleted and before settings are copied into it (386);
    // its menu opens without one (378).
    @State private var pinTarget: PinTarget?
    @State private var pinError: String?
    @State private var pinAttempt = 0
    @State private var pinCheck: Task<Void, Never>?
    /// True while a typed PIN is checked, so the pad can say so if it takes a while (391).
    @State private var pinWaiting = false
    @State private var menuFor: String?
    @State private var deleteFor: String?
    // Copy settings from the menu (386): the held profile, and the step: 1 which profile's settings, 2 which one's API keys.
    @State private var copyFor: String?
    @State private var copyStep = 0
    @State private var copySettingsFrom: String?
    // A new PIN is chosen twice: step 1 chooses, step 2 confirms.
    @State private var newPinFor: String?
    @State private var newPinStep = 1
    @State private var firstPin = ""
    // Remove PIN lock and Change PIN: the profile whose PIN is asked for first, and the running check.
    @State private var unpinFor: String?
    @State private var unpinCheck: Task<Void, Never>?
    /// Change PIN asks for the PIN the profile has now first, then a new one twice; the account checks the old one again when
    /// the new one goes up (378).
    @State private var changeAfter = false
    @State private var currentPin: String?
    /// A first PIN chosen here while the profile got one on another TV (395): kept while the pad asks for that one.
    @State private var chosenPin: String?
    @State private var lockAsked: Task<Bool, Never>?
    /// The pad began by asking the PIN the profile has: the note under it keeps its room for the steps after.
    @State private var padWithCheck = false
    /// A pad was closed and is still fading out.
    @State private var padFading = false
    /// The page opened before the account had said which profiles it has, and nothing has been pressed since (397, 73).
    @State private var waitsForList = false

    // The page dims behind the menu, the questions and the PIN pads. The dim is the page's own, not the dialogs', so it fades
    // in with the first, stays while one leads to the next, and fades out with the last card. It holds still until a card
    // starts to open, then moves with it.
    @State private var dim = 0.0
    @State private var undim = false
    @State private var dialogOpening = false

    static let maxProfiles = 6
    /// [AppModel.whoFocusId] after Add profile was left without saving: focus goes back to the Add card (380).
    static let focusAdd = "\u{0}add"
    private static let addKey = "add"
    fileprivate static let cardWidth = dp(132)
    private static let minCardWidth = dp(64)
    private static let cardGap = dp(16)
    private static let sideMargin = dp(32)
    /// How long a card takes to glide to its new place.
    private static let moveDuration = 0.30
    /// A little after a glide or a fade ends, before heavy work runs, so its last frames are never held up.
    private static let settle = 0.08
    private static let focusRetry: Duration = .milliseconds(200)
    private static let askAgainFirst: Duration = .seconds(10)
    private static let askAgainMost: Duration = .seconds(60)
    /// Frames a PIN pad opened from the menu is built and drawn unseen before the menu card starts to close.
    private static let padBuiltFrames = 3
    /// The most frames focus takes to find its card again on a page that takes presses again.
    private static let returnFrames = 12
    /// Frames the cards of profiles that came late are built before focus is asked to go to one.
    private static let cardFrames = 2
    private static let openDuration = 0.34
    /// The page before this one is still fading out for the first part of the change.
    private static let openDelay = 0.18

    private var store: ProfileStore { app.profiles }
    private var dialogOpen: Bool { menuFor != nil || deleteFor != nil || copyFor != nil }
    private var padOpen: Bool { pinTarget != nil || newPinFor != nil || unpinFor != nil }
    private var overlay: Bool { dialogOpen || padOpen }
    private func find(_ id: String?) -> Profile? { store.profiles.first { $0.id == id } }
    /// The profile something is open for; one that is gone as it last was, so that can close softly (395).
    private func findOrLast(_ id: String?) -> Profile? { find(id) ?? id.flatMap { lastSeen[$0] } }

    /// The row as shown: without a card on its way out, and in the order of a move under way.
    private var shown: [Profile] {
        let list = (row ?? store.profiles).filter { !hidden.contains($0.id) }
        guard let order else { return list }
        let placed = order.compactMap { id in list.first { $0.id == id } }
        return placed + list.filter { !order.contains($0.id) }
    }

    /// How dark the page is to be now; nil: as it is, until the card coming starts to open.
    private var dimWanted: Double? {
        if padOpen { return pinDim }
        if dialogOpen && !undim { return dialogOpening ? dialogDim : nil }
        return 0
    }

    var body: some View {
        let profiles = shown
        let canAdd = profiles.count < Self.maxProfiles
        let stageTheme = focusedTheme ?? startTheme
        MoriviaStage(theme: stageTheme) {
            VStack(spacing: 0) {
                // As much room over the logo as the hint under the cards takes; a Spacer would get none beside it.
                Color.clear.frame(maxWidth: .infinity, maxHeight: .infinity)
                MoriviaWordmark(markSize: startMarkSize, textSize: startMarkText, theme: stageTheme,
                                markFollowsTheme: app.settings.iconFollowsTheme)
                Text(L("who_title")).font(MoriviaText.jakarta(36)).foregroundStyle(.white).padding(.top, dp(8))
                subtitle(profiles.isEmpty).padding(.top, dp(8))
                Spacer().frame(height: dp(40))
                cards(profiles, canAdd)
                    .frame(height: dp(200))
                hint(!profiles.isEmpty)
            }
            .opacity(opened ? 1 : 0)
            .offset(y: opened ? 0 : dp(14))
            // Under a dialog or a pad nothing on the page takes focus.
            .disabled(overlay)

            Color.black.opacity(dim).ignoresSafeArea().allowsHitTesting(false)
            menu
            copyQuestions
            deleteQuestion
            changePad
            openPad
        }
        // Back is only taken when there is something to go back to; otherwise tvOS goes to the Home screen.
        // On its way out it leaves Back to what is around it, which takes the change back (397).
        .onExitCommand(perform: inFront && (handlesBack || overlay || padFading) ? back : nil)
        .fadingOut(padOpen, $padFading)
        .onAppear(perform: begin)
        .onChange(of: store.profiles) { _, now in profilesChanged(now) }
        // An account that turns out to have no profiles: the page stands as it is, on Add profile.
        .onChange(of: app.accountUnread) { _, unread in if !unread && store.profiles.isEmpty { waitsForList = false } }
        // A press that found nowhere to go is a press too: from then on focus is the viewer's.
        .task(id: waitsForList) {
            guard waitsForList else { return }
            for await _ in NotificationCenter.default.notifications(named: UIFocusSystem.movementDidFailNotification) {
                waitsForList = false
                return
            }
        }
        .onChange(of: focus) { _, now in focusMoved(now) }
        .onChange(of: [menuFor, deleteFor, copyFor, "\(copyStep)"]) { _, _ in
            undim = false
            if !dialogOpen { dialogOpening = false }
        }
        .onChange(of: dimWanted) { _, now in
            if let now { withAnimation(Soft.motion()) { dim = now } }
        }
        .onChange(of: padStep) { old, now in
            guard let now else { return }
            if now.step == PadStep.check { padWithCheck = true } else if old == nil { padWithCheck = false }
        }
        // The order a move made is written once, when the move ends (and if the page goes while one is under way).
        .onChange(of: movingId) { _, now in if now == nil { keepOrder() } }
        .onDisappear { keepOrder() }
        // Come back to while it was on its way out (397): focus goes where it belongs, not to the card the system picks.
        .onChange(of: inFront) { _, now in if now { comeBack() } }
        .task(id: "\(profiles.count)|\(overlay)|\(inFront)") { await holdFocus() }
        // Profiles made on the site or on another device show up here too.
        .task { await app.sync.fetchProfiles() }
        .task(id: app.sync.networks) { await askAgain() }
    }

    private var inFront: Bool { app.screen == .whoIsWatching }

    /// While the account has not said which profiles it has, it is asked again: at once when the TV gets a network, and at
    /// longer and longer intervals, for as long as the page shows (397).
    private func askAgain() async {
        var pause = Self.askAgainFirst
        if app.accountUnread && app.sync.listMissed { await app.sync.fetchProfiles() }
        while app.accountUnread && !Task.isCancelled {
            try? await Task.sleep(for: pause)
            if Task.isCancelled || !app.accountUnread { return }
            await app.sync.fetchProfiles()
            pause = min(pause * 2, Self.askAgainMost)
        }
    }

    // MARK: The page

    /// With profiles the viewer picks one; with none, one is made first. While the account has not said which it has, the line
    /// is empty, and says so once the account could not be reached (397). A change while the page shows crossfades in the same
    /// line, which keeps the room of the longest of them.
    private func subtitle(_ none: Bool) -> some View {
        let words: String = !none ? L("who_subtitle") : !app.accountUnread ? L("who_subtitle_none")
            : app.sync.listMissed ? L("who_subtitle_unread") : " "
        return ZStack {
            Text(L("who_subtitle")).hidden()
            Text(L("who_subtitle_none")).hidden()
            Text(words).id(words).transition(.opacity)
        }
        .font(MoriviaFonts.font(MoriviaFonts.inter, size: dp(15), weight: 400))
        .foregroundStyle(MoriviaColors.textSecondary)
        .multilineTextAlignment(.center)
        .animation(Soft.motion(), value: words)
    }

    private func cards(_ profiles: [Profile], _ canAdd: Bool) -> some View {
        GeometryReader { geo in
            // The profiles and Add Profile stand together in the middle; the profiles get narrower to fit.
            let room = geo.size.width - Self.sideMargin * 2 - (canAdd ? Self.cardWidth + Self.cardGap : 0)
            let count = CGFloat(max(profiles.count, 1))
            let width = min(max((room - Self.cardGap * (count - 1)) / count, Self.minCardWidth), Self.cardWidth)
            HStack(spacing: Self.cardGap) {
                ForEach(profiles) { profile in
                    ProfileCard(profile: profile, width: width, moving: movingId == profile.id,
                                onSelect: { select(profile) },
                                onMenu: { menuFor = profile.id },
                                onMove: { forward in move(profile.id, forward) })
                        .focused($focus, equals: profile.id)
                        // While one profile is moved, focus stays on it: Left and Right carry it along.
                        .disabled(removingId != nil || going.contains(profile.id) || (movingId != nil && movingId != profile.id))
                        .opacity(removingId == profile.id || going.contains(profile.id) ? 0 : 1)
                        .animation(Soft.motion(), value: removingId)
                        .animation(Soft.motion(), value: going)
                        .zIndex(movingId == profile.id ? 1 : 0)
                        // One that comes while the page is seen fades in where it stands (395); one that goes has faded out.
                        .transition(.asymmetric(insertion: .opacity, removal: .identity))
                }
                if canAdd {
                    AddProfileCard { app.screen = .profileEditor(profileId: nil) }
                        .focused($focus, equals: Self.addKey)
                        .disabled(removingId != nil || movingId != nil)
                        // The last place taken by a profile from another device: Add Profile fades out where it stood (395).
                        .transition(.opacity)
                }
            }
            // A moved profile, and the one it changes places with, glide to their new places; so do the others when a profile
            // is deleted or comes from the account.
            .animation(row == nil ? nil : Soft.motion(Self.moveDuration), value: profiles.map(\.id))
            .frame(width: geo.size.width, height: geo.size.height)
            .focusSection()
            .defaultFocus($focus, landing(), priority: .userInitiated)
        }
    }

    /// The hint stands halfway between the cards and the bottom of the screen. A confirmation (PIN saved, changed or removed)
    /// shows in its place for a moment: the hint fades out under it and back after it, and nothing else moves (382).
    private func hint(_ any: Bool) -> some View {
        ZStack {
            if any {
                // Into and out of moving a profile, the hint fades to the other one.
                Text(L(movingId != nil ? "who_move_hint" : "who_menu_hint"))
                    .font(MoriviaText.small)
                    .foregroundStyle(MoriviaColors.textTertiary)
                    .multilineTextAlignment(.center)
                    .id(movingId != nil)
                    .transition(.opacity)
                    .opacity(app.noticing ? 0 : 1)
            }
            Notice()
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        // It comes with the first profile and goes with the last as softly as they do (397).
        .animation(row == nil ? nil : Soft.motion(), value: any)
        .animation(Soft.motion(), value: movingId != nil)
        .animation(Soft.motion(), value: app.noticing)
    }

    // MARK: The menu and its questions

    // They are opened by holding OK: the held key's release picks nothing in them. Their cards fade over the page's dim, which
    // never blinks between one and the next.
    @ViewBuilder private var menu: some View {
        if let profile = findOrLast(menuFor) {
            ChoiceDialog(
                title: ownDirection(profile.name),
                choices: menuChoices(profile),
                selected: WhoMenu.edit, mark: false, ignoreHeldKey: true, dim: .outside,
                onClosing: { menuCloses($0) },
                beforeClose: { await beforeMenuCloses($0, profile) },
                onOpening: { dialogOpening = true },
                onTakenBack: { menuTakenBack($0, profile) },
                gone: find(profile.id) == nil,
                onDismiss: { menuFor = nil },
                onPick: { picked($0, profile) })
        }
    }

    /// The hold-OK menu: edit, copy settings, delete, add or change the PIN, remove the PIN lock of a locked profile, move.
    private func menuChoices(_ profile: Profile) -> [Choice] {
        let several = shown.count > 1
        var choices = [Choice(id: WhoMenu.edit, label: L("editor_edit_title"))]
        // As in the editor, from another profile (386); only when there is one to copy from.
        if several { choices.append(Choice(id: WhoMenu.copy, label: L("editor_copy_settings"))) }
        choices.append(Choice(id: WhoMenu.delete, label: L("editor_delete")))
        choices.append(Choice(id: WhoMenu.pin, label: L(profile.locked ? "editor_change_pin" : "who_add_pin")))
        if profile.locked { choices.append(Choice(id: WhoMenu.unpin, label: L("who_remove_pin"))) }
        if several { choices.append(Choice(id: WhoMenu.move, label: L("who_move"))) }
        return choices
    }

    private func menuCloses(_ picked: String?) {
        // Delete, Copy settings and the PIN pads come next over the same dim; anything else lets it fade with the card.
        if ![WhoMenu.delete, WhoMenu.pin, WhoMenu.unpin, WhoMenu.copy].contains(picked) { undim = true }
        // Edit (390): the editor's fade is let go halfway through the card's fade, so the page goes out as the card goes and the
        // editor comes in as it is gone, with no still frame between.
        if picked == WhoMenu.edit {
            Task {
                try? await Task.sleep(for: .milliseconds(Int(railMotion * 500)))
                EditorHold.release()
            }
        }
    }

    /// While the card stands still, what comes next is built and drawn unseen: the editor (390), or the PIN pad, which then
    /// fades in as the card fades out. A locked profile's Delete and Copy settings ask for its PIN first (386).
    private func beforeMenuCloses(_ picked: String?, _ profile: Profile) async {
        if picked == WhoMenu.edit {
            EditorHold.begin()
            app.screen = .profileEditor(profileId: profile.id)
            await Frames.next(Frames.built)
            return
        }
        let deleteLocked = (picked == WhoMenu.delete || picked == WhoMenu.copy) && profile.locked
        guard picked == WhoMenu.pin || picked == WhoMenu.unpin || deleteLocked else { return }
        pinError = nil
        pinAttempt += 1
        if deleteLocked {
            pinTarget = PinTarget(profile: profile, then: picked)
        } else if picked == WhoMenu.pin && !profile.locked {
            currentPin = nil
            lockAsked = app.askLock(profile.id)
            chooseNewPin(profile.id)
        } else {
            changeAfter = picked == WhoMenu.pin
            unpinFor = profile.id
        }
        await Frames.next(Self.padBuiltFrames)
    }

    /// Back while the menu's card is still closing (397): the choice is taken back. What was being built for it goes unseen, the
    /// dim fades with the card, and the viewer stays here with focus on the profile.
    private func menuTakenBack(_ choice: String, _ profile: Profile) {
        undim = true
        if choice == WhoMenu.edit {
            EditorHold.release()
            if case .profileEditor = app.screen { app.backOnTheWay() }
            return
        }
        pinTarget = nil
        newPinFor = nil
        unpinFor = nil
        changeAfter = false
        currentPin = nil
        lockAsked?.cancel()
        pinError = nil
    }

    private func picked(_ choice: String, _ profile: Profile) {
        menuFor = nil
        // Gone while the card faded (395): Edit, whose page is there already, closes itself.
        if find(profile.id) == nil && choice != WhoMenu.edit {
            undim = true
            return
        }
        switch choice {
        case WhoMenu.edit: EditorHold.release()
        case WhoMenu.delete: if !profile.locked { deleteFor = profile.id }
        case WhoMenu.move:
            movingId = profile.id
            focus = profile.id
        case WhoMenu.copy: if !profile.locked { askCopy(profile.id) }
        default: break
        }
    }

    private func askCopy(_ id: String) {
        copySettingsFrom = nil
        copyFor = id
        copyStep = 1
    }

    private func copyDone() {
        copyFor = nil
        copyStep = 0
        copySettingsFrom = nil
    }

    /// Copy settings (386): the editor's two questions, one after the other over the same dim, then the copy is made exactly as
    /// the editor's Save makes it, with the same notices.
    @ViewBuilder private var copyQuestions: some View {
        if let profile = findOrLast(copyFor) {
            let others = store.profiles.filter { $0.id != profile.id }
            let gone = find(profile.id) == nil
            if copyStep == 1 {
                CopyFromDialog(keys: false, others: others, selected: nil, dim: .outside, ignoreHeldKey: true,
                               onOpening: { dialogOpening = true },
                               onClosing: { if $0 == nil { undim = true } },
                               gone: gone,
                               onPick: { from in
                                   copySettingsFrom = from
                                   copyStep = 2
                               },
                               onDismiss: copyDone)
                    .id("settings")
            } else if copyStep == 2 {
                CopyFromDialog(keys: true, others: others, selected: nil, dim: .outside,
                               onOpening: { dialogOpening = true },
                               onClosing: { _ in undim = true },
                               gone: gone,
                               onPick: { copy(into: profile.id, keysFrom: $0) },
                               onDismiss: copyDone)
                    .id("keys")
            }
        }
    }

    private func copy(into id: String, keysFrom picked: String?) {
        // A profile picked to copy from that is gone since gives nothing (395).
        let settingsFrom = find(copySettingsFrom)?.id
        let keysFrom = find(picked)?.id
        copyDone()
        if (settingsFrom == nil && keysFrom == nil) || find(id) == nil { return }
        let model = app
        // Once the card has faded out, so that work never falls inside its motion.
        afterFade {
            if let settingsFrom { model.copySettings(from: settingsFrom, to: id) }
            let filled = keysFrom.map { model.copyKeys(from: $0, to: id) }
            model.sync.profilesChanged()
            model.showNotices(ProfileNotices.afterSave(pinSet: false, wasLocked: false, pinRemoved: false, settingsCopied: settingsFrom != nil,
                                                       keysCopied: (filled ?? 0) > 0, keysMissingNone: filled == 0))
        }
    }

    @ViewBuilder private var deleteQuestion: some View {
        if let profile = findOrLast(deleteFor) {
            // What goes with it, and, for the first profile, that what everyone shares stays for the next one (382).
            let first = profile.id == store.primaryId && store.profiles.count > 1
            ChoiceDialog(
                title: L("who_delete_title", ownDirection(profile.name)),
                choices: [Choice(id: WhoMenu.cancel, label: L("editor_cancel")), Choice(id: WhoMenu.delete, label: L("editor_delete"))],
                selected: WhoMenu.cancel, mark: false, ignoreHeldKey: true, dim: .outside,
                onClosing: { _ in undim = true },
                onOpening: { dialogOpening = true },
                message: L("profile_delete_body") + (first ? "\n" + L("profile_delete_first") : ""),
                gone: find(profile.id) == nil,
                onDismiss: { deleteFor = nil },
                onPick: { picked in
                    deleteFor = nil
                    if picked == WhoMenu.delete && find(profile.id) != nil { delete(profile.id) }
                })
        }
    }

    // MARK: PIN pads

    private var padStep: PadStep? {
        guard let profile = find(newPinFor ?? unpinFor) else { return nil }
        return PadStep(profile: profile, step: newPinFor != nil ? newPinStep : PadStep.check)
    }

    /// One PIN pad for Add PIN code, Change PIN and Remove PIN lock: asking the PIN the profile has, choosing a new one and
    /// confirming it change softly inside the same card (387); it fades out the way it came.
    private var changePad: some View {
        Lingering(value: padStep) { pad, open in
            let checking = pad.step == PadStep.check
            PinPad(title: checking ? L("pin_enter_for", ownDirection(pad.profile.name)) : L(pad.step == 1 ? "pin_choose" : "pin_confirm"),
                   error: pinError, resetKey: pinAttempt, open: open, ignoreHeldKey: true, scrim: false,
                   blockedUntil: checking ? app.pinGuard.blockedUntil(pad.profile.id) : 0,
                   note: checking || padWithCheck ? L("pin_forgot") : nil,
                   // A guest has no account to reset the PIN on, so the line stays hidden in its kept room (388).
                   noteShown: checking && !app.guest,
                   checking: pinWaiting,
                   onComplete: { pin in
                       if checking { checkCurrent(pad.profile, pin) } else { chosen(pad.profile, pin) }
                   },
                   onCancel: {
                       unpinCheck?.cancel()
                       unpinCheck = nil
                       pinError = nil
                       if checking {
                           unpinFor = nil
                           changeAfter = false
                           chosenPin = nil
                       } else {
                           newPinFor = nil
                           currentPin = nil
                       }
                   })
        }
    }

    private func chooseNewPin(_ id: String) {
        firstPin = ""
        newPinStep = 1
        newPinFor = id
    }

    private func wrong(_ answer: PinAnswer) {
        pinError = answer.blockedUntil > 0 ? nil : L(answer.unchecked ? "pin_cant_check" : "pin_wrong")
        pinAttempt += 1
    }

    /// The PIN the profile has now, typed to change it or take it away.
    private func checkCurrent(_ profile: Profile, _ pin: String) {
        if unpinCheck != nil { return }
        unpinCheck = Task {
            defer { unpinCheck = nil }
            // A lock from the account is checked there; offline, the last PIN that was right.
            pinWaiting = true
            let answer = await app.checkPin(profile, pin)
            pinWaiting = false
            // Closed with Back while the account was asked: the answer changes nothing.
            guard unpinFor == profile.id, !Task.isCancelled else { return }
            guard answer.ok else { return wrong(answer) }
            pinError = nil
            if let chosen = chosenPin {
                // The PIN set elsewhere was right: the one chosen before takes its place.
                chosenPin = nil
                unpinFor = nil
                keepPin(profile.id, chosen, current: pin)
            } else if changeAfter {
                // Change PIN: the old one was right, now a new one, chosen twice.
                currentPin = pin
                changeAfter = false
                unpinFor = nil
                pinAttempt += 1
                chooseNewPin(profile.id)
            } else {
                unpinFor = nil
                let model = app
                // Once the pad has faded out, so that work never falls inside its motion.
                afterFade {
                    guard model.profiles.profiles.contains(where: { $0.id == profile.id }) else { return }
                    model.sync.profilesChanged()
                    // On an account the lock goes only once the account has said yes (391).
                    let notSaved = await model.changePin(profile.id, nil, current: pin)
                    model.showNotice(notSaved ?? "profile_pin_removed")
                }
            }
        }
    }

    /// A new PIN, typed the first and then the second time.
    private func chosen(_ profile: Profile, _ pin: String) {
        if newPinStep == 1 {
            firstPin = pin
            pinError = nil
            newPinStep = 2
            pinAttempt += 1
            return
        }
        if pin != firstPin {
            pinError = L("pin_mismatch")
            newPinStep = 1
            pinAttempt += 1
            return
        }
        if unpinCheck != nil { return }
        unpinCheck = Task {
            defer { unpinCheck = nil }
            let current = currentPin
            // A first PIN, while the profile got one on another TV meanwhile (395): the pad asks for that one, and the PIN just
            // chosen takes its place after.
            pinWaiting = true
            let elsewhere = current == nil ? await app.lockedElsewhere(lockAsked) : false
            pinWaiting = false
            // Closed with Back meanwhile: nothing is stored.
            guard newPinFor == profile.id, !Task.isCancelled else { return }
            currentPin = nil
            if elsewhere {
                chosenPin = pin
                pinError = L("pin_already")
                pinAttempt += 1
                unpinFor = profile.id
                newPinFor = nil
            } else {
                newPinFor = nil
                pinError = nil
                keepPin(profile.id, pin, current: current)
            }
        }
    }

    /// The PIN is stored once the pad has faded out, so that work never falls inside its motion; leaving the page at once still
    /// keeps it. On an account the lock is the account's: a PIN changed there needs the one it had, and the lock here changes
    /// only once the account has said yes (391).
    private func keepPin(_ id: String, _ pin: String, current: String?) {
        let model = app
        afterFade {
            guard model.profiles.profiles.contains(where: { $0.id == id }) else { return }
            let notSaved = await model.changePin(id, pin, current: current)
            model.showNotice(notSaved ?? (current != nil ? "profile_pin_changed" : "profile_pin_saved"))
        }
    }

    private var openPad: some View {
        Lingering(value: pinTarget) { target, open in
            let profile = target.profile
            PinPad(title: L("pin_enter_for", ownDirection(profile.name)), error: pinError, resetKey: pinAttempt, open: open,
                   ignoreHeldKey: true, scrim: false, blockedUntil: app.pinGuard.blockedUntil(profile.id),
                   note: L("pin_forgot"), noteShown: !app.guest, checking: pinWaiting,
                   onComplete: { pin in openWith(target, pin) },
                   onCancel: {
                       pinCheck?.cancel()
                       pinCheck = nil
                       pinTarget = nil
                       pinError = nil
                   })
        }
    }

    private func openWith(_ target: PinTarget, _ pin: String) {
        if pinCheck != nil { return }
        let profile = target.profile
        pinCheck = Task {
            defer { pinCheck = nil }
            // A lock from the account is checked there (five wrong tries lock it for three minutes, 386); offline, the last PIN
            // that was right opens it, under the same rule.
            pinWaiting = true
            let answer = await app.checkPin(profile, pin)
            pinWaiting = false
            guard pinTarget?.profile.id == profile.id, !Task.isCancelled else { return }
            guard answer.ok else { return wrong(answer) }
            pinTarget = nil
            pinError = nil
            switch target.then {
            case WhoMenu.delete: deleteFor = profile.id
            case WhoMenu.copy: askCopy(profile.id)
            default: enter(find(profile.id) ?? profile)
            }
        }
    }

    // MARK: Focus

    /// The page as it opens: lit for the profile it opens on. Back from Edit profile focus comes to the profile just edited;
    /// after Add profile, to the new one (378), and with nothing saved, to the Add card (380). Otherwise to the profile in use.
    private func begin() {
        guard row == nil else { return }
        row = store.profiles
        store.profiles.forEach { lastSeen[$0.id] = $0 }
        takeStart()
        waitsForList = app.accountUnread
        // The page opens softly: its content rises a little into place while it fades in.
        withAnimation(Soft.eased(Self.openDuration).delay(Self.openDelay)) { opened = true }
    }

    /// Back from a page that was still coming: the system may give focus to any card as the page takes presses again, so it is
    /// asked for the right one until that has it (397).
    private func comeBack() {
        takeStart()
        let key = focusKey
        returning = key
        focus = key
        Task { @MainActor in
            await Frames.next(Self.returnFrames)
            if returning == key { returning = nil }
        }
    }

    /// The account's profiles came while the page stood with Add profile alone: focus goes where it would have been, had they
    /// been there from the start, as long as the viewer has not pressed anything (397, 73).
    private func profilesCame() {
        waitsForList = false
        Task { @MainActor in
            await Frames.next(Self.cardFrames)
            if inFront && !overlay && focusKey == Self.addKey && !store.profiles.isEmpty { comeBack() }
        }
    }

    /// Where the light and focus begin.
    private func takeStart() {
        let backToAdd = app.whoFocusId == Self.focusAdd && store.profiles.count < Self.maxProfiles
        let start = find(app.whoFocusId)?.id
        focusedTheme = startTheme
        focusKey = start ?? (backToAdd ? Self.addKey : nil) ?? store.activeId ?? store.profiles.first?.id ?? Self.addKey
        app.whoFocusId = nil
    }

    /// Add Profile, and the screen with no profile yet, are in Morivia Original: no profile's colour stays behind.
    private var startTheme: MoriviaTheme {
        if app.whoFocusId == Self.focusAdd && store.profiles.count < Self.maxProfiles { return .original }
        return find(app.whoFocusId)?.theme ?? store.active?.theme ?? store.profiles.first?.theme ?? .original
    }

    private func focusMoved(_ now: String?) {
        guard let now else { return }
        if let wanted = returning {
            if now != wanted {
                focus = wanted
                return
            }
            returning = nil
        }
        focusKey = now
        if let at = shown.firstIndex(where: { $0.id == now }) { focusAt = at }
        if now == Self.addKey {
            // Add Profile is in Original: the light glides to it as it does between profiles.
            focusedTheme = .original
            movingId = nil
        } else if let profile = findOrLast(now) {
            focusedTheme = profile.theme
            if movingId != profile.id { movingId = nil }
        }
    }

    /// The card that has focus next: the one it was on, the one beside a profile removed elsewhere, else the first.
    private func landing() -> String {
        let there = shown.filter { !going.contains($0.id) }
        if let key = focusKey {
            if there.contains(where: { $0.id == key }) || (key == Self.addKey && shown.count < Self.maxProfiles) { return key }
            if !deletedHere.contains(key), !hidden.contains(key), !there.isEmpty { return there[min(focusAt, there.count - 1)].id }
        }
        return there.first?.id ?? Self.addKey
    }

    /// A card always holds focus while the page shows: nothing else on the page takes focus, and OK would then do nothing.
    private func holdFocus() async {
        if overlay { return }
        // From Settings, focus stays where it is until the fade starts: Settings then stands still while this page is built.
        if app.whoFromSettings && RootFade.shared.coming != .whoIsWatching {
            await RootFade.shared.next(after: RootFade.shared.starts) { $0 == .whoIsWatching }
        }
        // Only while the page is the one shown: fading out under the next page, it leaves focus to that one.
        while app.screen == .whoIsWatching && !Task.isCancelled {
            if focus == nil { focus = landing() }
            try? await Task.sleep(for: Self.focusRetry)
        }
    }

    // MARK: Changes to the row

    /// Profiles that came, changed or went. One removed on the account or another TV fades out where it stands before the
    /// others glide together, as for one deleted here; what was open for it closes softly (395).
    private func profilesChanged(_ now: [Profile]) {
        now.forEach { lastSeen[$0.id] = $0 }
        if waitsForList && !now.isEmpty { profilesCame() }
        // A new colour for the profile in focus, chosen on another device, lights the page too.
        if let key = focusKey, key != Self.addKey, let theme = find(key)?.theme, focusedTheme != nil { focusedTheme = theme }
        let before = row ?? now
        let gone = before.filter { old in !deletedHere.contains(old.id) && !hidden.contains(old.id) && !now.contains { $0.id == old.id } }
        for profile in gone { closeWhatIsOpen(for: profile.id) }
        if gone.isEmpty || Soft.still() {
            row = now
            return
        }
        var held = now
        for (at, old) in before.enumerated() where gone.contains(where: { $0.id == old.id }) { held.insert(old, at: min(at, held.count)) }
        row = held
        going = Set(gone.map(\.id))
        Task {
            try? await Task.sleep(for: .milliseconds(Int(railMotion * 1000)))
            row = store.profiles
            going = []
        }
    }

    /// Nothing stays open, or waits, for a profile that is gone (395): the menu and the questions close themselves (gone).
    private func closeWhatIsOpen(for id: String) {
        if pinTarget?.profile.id == id {
            pinCheck?.cancel()
            pinTarget = nil
            pinError = nil
        }
        if unpinFor == id || newPinFor == id {
            unpinCheck?.cancel()
            unpinFor = nil
            newPinFor = nil
            changeAfter = false
            currentPin = nil
            chosenPin = nil
            pinError = nil
        }
        if movingId == id { movingId = nil }
    }

    private func select(_ profile: Profile) {
        if movingId == profile.id { movingId = nil }
        else if profile.locked {
            pinError = nil
            pinAttempt += 1
            pinTarget = PinTarget(profile: profile, then: nil)
        } else { enter(profile) }
    }

    private func enter(_ profile: Profile) {
        if find(profile.id) == nil { return }
        // Home's big picture is waited for again on the way in (see MoriviaRoot), unless a page other than Home opens.
        if profile.id != store.activeId || app.mainTab == .home {
            SharedStage.shared.homePicture = false
            SharedStage.shared.awaitHomePicture = true
        }
        app.enterProfile(profile)
    }

    /// One step of a move: only the row's order changes here; it is written when the move ends (see [keepOrder]).
    private func move(_ id: String, _ forward: Bool) {
        let rtl = UIApplication.shared.userInterfaceLayoutDirection == .rightToLeft
        var ids = order ?? shown.map(\.id)
        guard let from = ids.firstIndex(of: id) else { return }
        let to = from + (forward != rtl ? 1 : -1)
        guard ids.indices.contains(to) else { return }
        ids.insert(ids.remove(at: from), at: to)
        order = ids
    }

    /// Writes the order a move made, once.
    private func keepOrder() {
        guard let wanted = order else { return }
        let ids = wanted.filter { id in store.profiles.contains { $0.id == id } }
        var moved = false
        for (i, id) in ids.enumerated() {
            guard let at = store.profiles.firstIndex(where: { $0.id == id }), at != i else { continue }
            store.move(id, i - at)
            moved = true
        }
        row = store.profiles
        order = nil
        // The order is the account's too, so every TV and the site show the profiles the same way (378).
        if moved { app.sync.orderChanged() }
    }

    /**
     * Deletes a profile from the menu: its card fades out, then leaves the row and the others glide together; only
     * once they stand still is the profile deleted, so that work never falls inside the motion. Leaving the page
     * halfway still finishes it.
     */
    private func delete(_ id: String) {
        let still = Soft.still()
        let model = app
        removingId = id
        Task { @MainActor in
            if !still { try? await Task.sleep(for: .milliseconds(Int(railMotion * 1000))) }
            hidden.insert(id)
            removingId = nil
            if !still { try? await Task.sleep(for: .milliseconds(Int((Self.moveDuration + Self.settle) * 1000))) }
            deletedHere.insert(id)
            model.deleteProfile(id)
            row = store.profiles
            hidden.remove(id)
        }
    }

    /// Runs [work] once a pad or card has faded out (at once with "Fast navigation"), even if the page goes meanwhile.
    private func afterFade(_ work: @escaping @MainActor () async -> Void) {
        let wait = Soft.still() ? 0 : railMotion + Self.settle
        Task { @MainActor in
            if wait > 0 { try? await Task.sleep(for: .milliseconds(Int(wait * 1000))) }
            await work()
        }
    }

    // MARK: Back

    private var handlesBack: Bool {
        movingId != nil || (app.whoFromSettings && store.active != nil) || (app.guest && store.profiles.isEmpty)
    }

    private func back() {
        // A PIN pad, a menu or a question takes Back itself; a second press while a pad still fades goes no further (397).
        if overlay || padFading { return }
        if movingId != nil {
            movingId = nil
            return
        }
        app.pendingLink = nil
        // Opened from Settings with a profile still in use: Back goes back to Settings, where it was.
        if app.whoFromSettings && store.active != nil {
            app.whoFromSettings = false
            app.screen = .main
            return
        }
        // Without an account and without a profile there is nothing to open: Back returns to the start menu.
        if app.guest && store.profiles.isEmpty { app.signOut() }
    }
}

// MARK: - Cards

private struct ProfileCard: View {
    let profile: Profile
    let width: CGFloat
    let moving: Bool
    let onSelect: () -> Void
    let onMenu: () -> Void
    /// Left (false) or Right (true) while the profile is being moved.
    let onMove: (Bool) -> Void

    var body: some View {
        let picture = dp(84) * (width / WhoIsWatchingScreen.cardWidth)
        FocusButton(action: onSelect, onLongPress: { if !moving { onMenu() } }) { focused in
            CardFrame(label: ownDirection(profile.name), theme: profile.theme, focused: focused, width: width, lifted: moving) {
                ZStack(alignment: .bottomTrailing) {
                    // A picture or a colour chosen on another device fades in over the old one, and a lock comes and goes as
                    // softly (397).
                    SoftChange(value: ProfileLook(profile), alignment: .center) { ProfileAvatar($0, size: picture) }
                    if profile.locked {
                        MoriviaIcon(MoriviaIcons.lock, size: picture / 5.6)
                            .foregroundStyle(.white)
                            .frame(width: picture / 3, height: picture / 3)
                            .background(Circle().fill(MoriviaColors.dialog))
                            .transition(.opacity)
                    }
                }
                .frame(width: picture, height: picture)
                .animation(Soft.motion(), value: profile.locked)
            }
        }
        // A screen reader says that the profile is locked, with its name (395).
        .accessibilityValue(profile.locked ? L("settings_locked") : "")
        .onMoveCommand { direction in
            guard moving else { return }
            if direction == .left { onMove(false) } else if direction == .right { onMove(true) }
        }
    }
}

private struct AddProfileCard: View {
    let onSelect: () -> Void

    var body: some View {
        FocusButton(action: onSelect) { focused in
            CardFrame(label: L("who_add"), theme: .original, focused: focused, width: WhoIsWatchingScreen.cardWidth, fit: true) {
                MoriviaIcon(MoriviaIcons.plus, size: dp(34))
                    .foregroundStyle(.white)
                    .frame(width: dp(84), height: dp(84))
                    .background(Circle().fill(MoriviaColors.glassButton))
            }
        }
    }
}

/**
 * One glass card: picture, name and, in focus, a white ring with a mark of the theme colour. A card that is being
 * moved stands a little higher and its ring takes the theme colour.
 */
private struct CardFrame<Picture: View>: View {
    let label: String
    let theme: MoriviaTheme
    let focused: Bool
    let width: CGFloat
    var lifted = false
    /// Words of the app's own, too long for the card in some languages, get smaller instead of being cut (395).
    var fit = false
    @ViewBuilder let picture: () -> Picture
    @Environment(\.accessibilityReduceMotion) private var reduce

    var body: some View {
        let tight = width < WhoIsWatchingScreen.cardWidth
        let light: Double = focused ? 1 : 0
        let shape = RoundedRectangle(cornerRadius: dp(20))
        VStack(spacing: 0) {
            picture()
            name(tight).padding(.top, tight ? dp(10) : dp(16))
            Capsule().fill(theme.swatch).frame(width: dp(26), height: dp(4)).opacity(light).padding(.top, dp(10))
        }
        .padding(.top, tight ? dp(16) : dp(24))
        .padding(.bottom, dp(14))
        .frame(width: width)
        .background(shape.fill(focused ? MoriviaColors.glassFocus : MoriviaColors.glassRest))
        .overlay {
            // Picked up to be moved, the white ring gives way softly to one in the theme's colour, and back.
            shape.strokeBorder(theme.swatch, lineWidth: dp(2)).opacity(lifted ? 1 : 0)
            shape.strokeBorder(Color.white, lineWidth: dp(2)).opacity(lifted ? 0 : light)
        }
        .clipShape(shape)
        .scaleEffect(focusZoom(focused, lifted ? 1.13 : 1.07, reduce: reduce))
        .animation(Soft.motion(), value: lifted)
    }

    private func name(_ tight: Bool) -> some View {
        let side = tight ? dp(6) : dp(10)
        let size: CGFloat = 9
        // Words that do not fit on one line even at the smallest size stand on two, in the height of the one.
        let two = fit && textWidth(label, MoriviaFonts.uiFont(MoriviaFonts.inter, size: dp(size), weight: 600)) > width - side * 2
        return ZStack {
            // An empty line at the full size: the card stays as high as the ones beside it.
            Text(" ").font(tight ? MoriviaFonts.font(MoriviaFonts.inter, size: dp(12), weight: 600) : MoriviaText.rowTitle)
        }
        .frame(maxWidth: .infinity)
        .overlay {
            // A name given on another device fades in over the old one (397).
            SoftChange(value: label, alignment: .center) { Text($0) }
                .font(two ? MoriviaFonts.font(MoriviaFonts.inter, size: dp(size), weight: 600)
                    : tight ? MoriviaFonts.font(MoriviaFonts.inter, size: dp(12), weight: 600) : MoriviaText.rowTitle)
                .foregroundStyle(focused ? Color.white : MoriviaColors.textSecondary)
                .lineLimit(two ? 2 : 1)
                .minimumScaleFactor(fit && !two ? size / 16 : 1)
                .truncationMode(.tail)
                .multilineTextAlignment(.center)
                .fixedSize(horizontal: false, vertical: two)
                .padding(.horizontal, side)
        }
    }
}
