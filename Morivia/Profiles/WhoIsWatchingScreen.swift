import SwiftUI

/**
 * Who's watching: up to six profiles on glass cards and Add Profile after them, together in the middle of the
 * screen. The stage takes the colour of the profile in focus. OK opens a profile; holding OK (or Play/Pause)
 * opens its menu: edit, delete, PIN code, move. The port of `WhoIsWatchingScreen`.
 */
struct WhoIsWatchingScreen: View {
    @Environment(AppModel.self) private var app
    @State private var focusedTheme: MoriviaTheme = .original
    @FocusState private var focus: String?
    @State private var lastFocus: String?
    // A locked profile asks for its PIN before it opens (or before its menu opens).
    @State private var pinTarget: (profile: Profile, menu: Bool)?
    @State private var pinError: String?
    @State private var pinAttempt = 0
    @State private var menuFor: String?
    @State private var deleteFor: String?
    @State private var movingId: String?
    // A new PIN is chosen twice: step 1 chooses, step 2 confirms.
    @State private var newPinFor: String?
    @State private var newPinStep = 1
    @State private var firstPin = ""
    @State private var opened = false
    // Remove PIN lock: the profile whose PIN is asked for before its lock comes off, and the running check.
    @State private var unpinFor: String?
    @State private var unpinCheck: Task<Void, Never>?
    // A deleted profile's card fades out first (removingId), then leaves the row (hidden) so the others glide
    // together; the profile itself is deleted (store, account, its data) once they stand still.
    @State private var removingId: String?
    @State private var hidden: Set<String> = []
    // Moving a profile reorders the row here, step by step; the new order is written once, when the move ends.
    @State private var order: [String]?

    static let maxProfiles = 6
    private static let addKey = "add"
    private static let cardWidth = dp(132)
    private static let minCardWidth = dp(64)
    private static let cardGap = dp(16)
    private static let sideMargin = dp(32)
    /// How long a card takes to glide to its new place.
    private static let moveDuration = 0.30
    /// A little after a glide or a fade ends, before heavy work runs, so its last frames are never held up.
    private static let settle = 0.08

    private var store: ProfileStore { app.profiles }
    private var overlay: Bool {
        pinTarget != nil || menuFor != nil || deleteFor != nil || newPinFor != nil || unpinFor != nil
    }
    private func find(_ id: String?) -> Profile? { store.profiles.first { $0.id == id } }

    /// The row as shown: without a card on its way out, and in the order of a move under way.
    private var shown: [Profile] {
        let list = store.profiles.filter { !hidden.contains($0.id) }
        guard let order else { return list }
        let placed = order.compactMap { id in list.first { $0.id == id } }
        return placed + list.filter { !order.contains($0.id) }
    }

    /// The page's own dim behind the dialogs and the PIN pads: it fades in with the first, stays while one leads to the
    /// next, and fades out with the last card, never blinking between them.
    private var pageDim: Double {
        if pinTarget != nil || newPinFor != nil || unpinFor != nil { return pinDim }
        return menuFor != nil || deleteFor != nil ? dialogDim : 0
    }

    /// Changes whenever a dialog or pad opens, closes or gives way to the next.
    private var overlayKey: String {
        [menuFor ?? "", deleteFor ?? "", newPinFor ?? "", unpinFor ?? "",
         pinTarget.map { "\($0.profile.id)|\($0.menu)" } ?? ""].joined(separator: "/")
    }

    var body: some View {
        let profiles = shown
        let canAdd = profiles.count < Self.maxProfiles
        // Until the page has opened, the stage is lit for the profile it opens on, never Original for a moment.
        let stageTheme: MoriviaTheme = opened ? focusedTheme : (store.active?.theme ?? profiles.first?.theme ?? .original)
        MoriviaStage(theme: stageTheme) {
            VStack(spacing: 0) {
                Spacer(minLength: 0)
                MoriviaWordmark(markSize: dp(44), textSize: dp(32), theme: stageTheme,
                                markFollowsTheme: app.settings.iconFollowsTheme)
                Spacer().frame(height: dp(8))
                Text(L("who_title")).font(MoriviaText.jakarta(36)).foregroundStyle(.white)
                Spacer().frame(height: dp(8))
                Text(L("who_subtitle"))
                    .font(MoriviaFonts.font(MoriviaFonts.inter, size: dp(15), weight: 400))
                    .foregroundStyle(MoriviaColors.textSecondary)
                Spacer().frame(height: dp(40))
                GeometryReader { geo in
                    // The profiles and Add Profile stand together in the middle; the profiles get narrower to fit.
                    let room = geo.size.width - Self.sideMargin * 2 - (canAdd ? Self.cardWidth + Self.cardGap : 0)
                    let count = CGFloat(max(profiles.count, 1))
                    let width = min(max((room - Self.cardGap * (count - 1)) / count, Self.minCardWidth), Self.cardWidth)
                    HStack(spacing: Self.cardGap) {
                        ForEach(profiles) { profile in
                            ProfileCard(profile: profile, width: width, moving: movingId == profile.id,
                                        onSelect: { select(profile) },
                                        onMenu: { if profile.locked { open(pin: profile, menu: true) } else { menuFor = profile.id } },
                                        onMove: { forward in move(profile.id, forward) })
                                // A deleted profile's card fades out before the others glide together.
                                .opacity(removingId == profile.id ? 0 : 1)
                                .animation(.easeOut(duration: railMotion), value: removingId)
                                .focused($focus, equals: profile.id)
                                // While one profile is moved, focus stays on it: Left and Right carry it along.
                                .disabled(overlay || removingId != nil || (movingId != nil && movingId != profile.id))
                                .zIndex(movingId == profile.id ? 1 : 0)
                        }
                        if canAdd {
                            AddProfileCard { app.screen = .profileEditor(profileId: nil, fromSettings: false) }
                                .focused($focus, equals: Self.addKey)
                                .disabled(overlay || removingId != nil || movingId != nil)
                        }
                    }
                    // A moved profile and the one it changes places with glide to their new places; so do the others
                    // when a profile is deleted or comes from the account.
                    .animation(.easeInOut(duration: Self.moveDuration), value: profiles.map(\.id))
                    .frame(width: geo.size.width, height: geo.size.height)
                    .focusSection()
                }
                .frame(height: dp(200))
                // The hint stands halfway between the cards and the bottom of the screen.
                ZStack {
                    if !profiles.isEmpty {
                        // Into and out of moving a profile, the hint fades to the other one.
                        Text(L(movingId != nil ? "who_move_hint" : "who_menu_hint"))
                            .font(MoriviaText.small)
                            .foregroundStyle(MoriviaColors.textTertiary)
                            .multilineTextAlignment(.center)
                            .id(movingId != nil)
                            .transition(.opacity)
                    }
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .animation(.easeOut(duration: railMotion), value: movingId != nil)
            }
            .opacity(opened ? 1 : 0)
            .offset(y: opened ? 0 : dp(14))

            // The page's own dim behind the dialogs and the PIN pads (see [pageDim]).
            Color.black.opacity(pageDim)
                .ignoresSafeArea()
                .allowsHitTesting(false)
                .animation(.easeOut(duration: railMotion), value: pageDim)

            // The dialogs and pads fade in and out, over the page's dim.
            ZStack { overlays }
                .animation(.easeOut(duration: railMotion), value: overlayKey)
        }
        // Back is only taken when there is something to go back to; otherwise tvOS goes to the Home screen.
        .onExitCommand(perform: handlesBack ? back : nil)
        .onChange(of: focus) { _, now in
            guard let now else { return }
            lastFocus = now
            if now == Self.addKey {
                focusedTheme = .original
                movingId = nil
            } else if let profile = find(now) {
                focusedTheme = profile.theme
                if movingId != profile.id { movingId = nil }
            }
        }
        .onChange(of: overlay) { _, open in if !open { focus = landing() } }
        .onChange(of: profiles.count) { _, _ in if !overlay { focus = landing() } }
        // The order a move made is written once, when the move ends (and if the page goes while one is under way).
        .onChange(of: movingId) { _, now in if now == nil { keepOrder() } }
        .onDisappear { keepOrder() }
        .task {
            focusedTheme = store.active?.theme ?? profiles.first?.theme ?? .original
            lastFocus = store.activeId ?? profiles.first?.id ?? Self.addKey
            focus = landing()
            // The page opens softly: its content rises a little into place while it fades in.
            withAnimation(.easeOut(duration: 0.34).delay(0.18)) { opened = true }
            // Profiles made on the site or on another device show up here too.
            await app.sync.fetchProfiles()
        }
    }

    // MARK: Overlays

    // The menu and the questions after it are opened by holding OK: the held key's release picks nothing in them.
    // They draw no dim of their own; the page's dim stays while one leads to the next.
    @ViewBuilder private var overlays: some View {
        if let profile = find(menuFor) {
            ChoiceDialog(
                title: profile.name,
                choices: menuChoices(profile),
                selected: "edit", mark: false, ignoreHeldKey: true, dim: 0,
                onDismiss: { menuFor = nil },
                onPick: { picked in
                    menuFor = nil
                    switch picked {
                    case "edit": app.screen = .profileEditor(profileId: profile.id, fromSettings: false)
                    case "delete": deleteFor = profile.id
                    case "pin":
                        firstPin = ""; pinError = nil; newPinStep = 1; pinAttempt += 1; newPinFor = profile.id
                    case "unpin":
                        // Remove PIN lock asks for the PIN the profile has now, as turning the lock off in the editor does.
                        pinError = nil; pinAttempt += 1; unpinFor = profile.id
                    default:
                        movingId = profile.id
                        focus = profile.id
                    }
                })
                .transition(.opacity)
        }
        if let profile = find(deleteFor) {
            ChoiceDialog(
                title: L("who_delete_title", profile.name),
                choices: [Choice(id: "cancel", label: L("editor_cancel")), Choice(id: "delete", label: L("editor_delete"))],
                selected: "cancel", mark: false, ignoreHeldKey: true, dim: 0,
                onDismiss: { deleteFor = nil },
                onPick: { picked in
                    deleteFor = nil
                    if picked == "delete" { delete(profile.id) }
                })
                .transition(.opacity)
        }
        if let profile = find(newPinFor) {
            PinPad(title: L(newPinStep == 1 ? "pin_choose" : "pin_confirm"), error: pinError, resetKey: pinAttempt,
                   ignoreHeldKey: true, scrim: false,
                   onComplete: { pin in
                       if newPinStep == 1 {
                           firstPin = pin; pinError = nil; newPinStep = 2; pinAttempt += 1
                       } else if pin == firstPin {
                           newPinFor = nil; pinError = nil
                           // Stored once the pad has faded out, so that work never falls inside its motion; even if
                           // the page goes at once, the PIN is kept.
                           afterFade {
                               guard let now = find(profile.id) else { return }
                               store.update(now.withPin(pin))
                               // On an account the lock is the account's, so the site and every TV ask for the same PIN.
                               app.sync.setPin(profile.id, pin)
                           }
                       } else {
                           pinError = L("pin_mismatch"); newPinStep = 1; pinAttempt += 1
                       }
                   },
                   onCancel: { newPinFor = nil; pinError = nil })
                .transition(.opacity)
        }
        if let target = pinTarget {
            PinPad(title: L("pin_enter_for", target.profile.name), error: pinError, resetKey: pinAttempt,
                   ignoreHeldKey: true, scrim: false,
                   onComplete: { pin in
                       Task {
                           let profile = target.profile
                           // A lock from the account is checked there; offline, the last PIN that was right opens it.
                           let answer = profile.accountPin ? await app.sync.checkPin(profile, pin) : nil
                           if answer ?? profile.pinMatches(pin) {
                               if answer == true && !profile.pinMatches(pin) { store.update(profile.withPin(pin)) }
                               pinTarget = nil; pinError = nil
                               if target.menu { menuFor = profile.id } else { app.enterProfile(find(profile.id) ?? profile) }
                           } else {
                               pinError = L("pin_wrong"); pinAttempt += 1
                           }
                       }
                   },
                   onCancel: { pinTarget = nil; pinError = nil })
                .transition(.opacity)
        }
        if let profile = find(unpinFor) {
            PinPad(title: L("pin_enter_for", profile.name), error: pinError, resetKey: pinAttempt,
                   ignoreHeldKey: true, scrim: false,
                   onComplete: { pin in
                       if unpinCheck != nil { return }
                       unpinCheck = Task {
                           defer { unpinCheck = nil }
                           // A lock from the account is checked there; offline, the last PIN that was right.
                           let answer = profile.accountPin ? await app.sync.checkPin(profile, pin) : nil
                           // Closed with Back while the account was asked: the answer changes nothing.
                           guard unpinFor == profile.id, !Task.isCancelled else { return }
                           if answer ?? profile.pinMatches(pin) {
                               unpinFor = nil; pinError = nil
                               // As the editor's Save does: the profile, the account's list and the account's lock;
                               // once the pad has faded out, so that work never falls inside its motion.
                               afterFade {
                                   guard let now = find(profile.id) else { return }
                                   store.update(now.withPin(nil))
                                   app.sync.profilesChanged()
                                   app.sync.setPin(profile.id, nil)
                               }
                           } else {
                               pinError = L("pin_wrong"); pinAttempt += 1
                           }
                       }
                   },
                   onCancel: {
                       unpinCheck?.cancel(); unpinCheck = nil
                       unpinFor = nil; pinError = nil
                   })
                .transition(.opacity)
        }
    }

    /// The hold-OK menu: edit, delete, add or change the PIN, remove the PIN lock of a locked profile, move.
    private func menuChoices(_ profile: Profile) -> [Choice] {
        var choices: [Choice] = [
            Choice(id: "edit", label: L("editor_edit_title")),
            Choice(id: "delete", label: L("editor_delete")),
            Choice(id: "pin", label: L(profile.locked ? "editor_change_pin" : "who_add_pin")),
        ]
        if profile.locked { choices.append(Choice(id: "unpin", label: L("who_remove_pin"))) }
        if shown.count > 1 { choices.append(Choice(id: "move", label: L("who_move"))) }
        return choices
    }

    // MARK: Actions

    private func landing() -> String {
        let profiles = shown
        let canAdd = profiles.count < Self.maxProfiles
        if let key = lastFocus, profiles.contains(where: { $0.id == key }) || (key == Self.addKey && canAdd) { return key }
        return profiles.first?.id ?? Self.addKey
    }

    private func select(_ profile: Profile) {
        if movingId == profile.id { movingId = nil }
        else if profile.locked { open(pin: profile, menu: false) }
        else { app.enterProfile(profile) }
    }

    private func open(pin profile: Profile, menu: Bool) {
        pinError = nil
        pinTarget = (profile, menu)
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
        guard let moved = order else { return }
        order = nil
        let ids = moved.filter { id in store.profiles.contains { $0.id == id } }
        for (i, id) in ids.enumerated() {
            guard let at = store.profiles.firstIndex(where: { $0.id == id }), at != i else { continue }
            store.move(id, i - at)
        }
    }

    /**
     * Deletes a profile from the menu: its card fades out, then leaves the row and the others glide together; only
     * once they stand still is the profile deleted, so that work never falls inside the motion. Leaving the page
     * halfway still finishes it.
     */
    private func delete(_ id: String) {
        let still = !app.settings.reduceMotion
        let model = app
        removingId = id
        Task { @MainActor in
            if still { try? await Task.sleep(for: .milliseconds(Int(railMotion * 1000))) }
            hidden.insert(id)
            removingId = nil
            if still { try? await Task.sleep(for: .milliseconds(Int((Self.moveDuration + Self.settle) * 1000))) }
            model.deleteProfile(id)
            hidden.remove(id)
        }
    }

    /// Runs [work] once a pad has faded out (at once with reduced motion), even if the page goes meanwhile.
    private func afterFade(_ work: @escaping @MainActor () -> Void) {
        let wait = app.settings.reduceMotion ? 0 : railMotion + Self.settle
        Task { @MainActor in
            if wait > 0 { try? await Task.sleep(for: .milliseconds(Int(wait * 1000))) }
            work()
        }
    }

    private var handlesBack: Bool {
        movingId != nil || (app.whoFromSettings && store.active != nil) || (app.session.mode == .guest && store.profiles.isEmpty)
    }

    private func back() {
        if movingId != nil { movingId = nil; return }
        // Opened from Settings with a profile still in use: Back goes back to Settings, where it was.
        if app.whoFromSettings && store.active != nil {
            app.whoFromSettings = false
            app.screen = .main
            return
        }
        // Without an account and without a profile there is nothing to open: Back returns to the start menu.
        if app.session.mode == .guest && store.profiles.isEmpty { app.signOut() }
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
        let picture = dp(84) * (width / dp(132))
        FocusButton(action: onSelect, onLongPress: { if !moving { onMenu() } }) { focused in
            CardFrame(label: profile.name, theme: profile.theme, focused: focused, width: width, lifted: moving) {
                ZStack(alignment: .bottomTrailing) {
                    ProfileAvatar(theme: profile.theme, initial: profile.initial, size: picture, avatar: profile.avatar)
                    if profile.locked {
                        Image(systemName: "lock.fill")
                            .font(.system(size: picture / 5.6, weight: .semibold))
                            .foregroundStyle(.white)
                            .frame(width: picture / 3, height: picture / 3)
                            .background(Circle().fill(MoriviaColors.dialog))
                    }
                }
                .frame(width: picture, height: picture)
            }
        }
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
            CardFrame(label: L("who_add"), theme: .original, focused: focused, width: dp(132)) {
                Image(systemName: "plus")
                    .font(.system(size: dp(30), weight: .semibold))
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
    @ViewBuilder let picture: () -> Picture
    @Environment(\.accessibilityReduceMotion) private var reduce

    var body: some View {
        let tight = width < dp(132)
        let light: Double = focused ? 1 : 0
        let shape = RoundedRectangle(cornerRadius: dp(20))
        VStack(spacing: 0) {
            picture()
            Spacer().frame(height: tight ? dp(10) : dp(16))
            Text(label)
                .font(tight ? MoriviaFonts.font(MoriviaFonts.inter, size: dp(12), weight: 600) : MoriviaText.rowTitle)
                .foregroundStyle(focused ? Color.white : MoriviaColors.textSecondary)
                .lineLimit(1)
                .truncationMode(.tail)
                .multilineTextAlignment(.center)
                .padding(.horizontal, tight ? dp(6) : dp(10))
            Spacer().frame(height: dp(10))
            Capsule().fill(theme.swatch).frame(width: dp(26), height: dp(4)).opacity(light)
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
        .animation(.easeOut(duration: 0.22), value: focused)
        .animation(.easeOut(duration: 0.22), value: lifted)
    }
}
