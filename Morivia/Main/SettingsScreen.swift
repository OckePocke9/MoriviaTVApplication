import SwiftUI

enum SettingsGroup: CaseIterable {
    case you, look, watch, services, system

    var titleKey: String {
        switch self {
        case .you: return "settings_group_you"
        case .look: return "settings_group_look"
        case .watch: return "settings_group_watch"
        case .services: return "settings_group_services"
        case .system: return "settings_group_system"
        }
    }
}

/// The sections of Settings, with the shared names (kept in `settingsSection`).
enum SettingsSection: String, CaseIterable {
    case account = "ACCOUNT", watchParty = "WATCH_PARTY", profiles = "PROFILES", appearance = "APPEARANCE"
    case layout = "LAYOUT", content = "CONTENT", playback = "PLAYBACK", integrations = "INTEGRATIONS"
    case tracking = "TRACKING", advanced = "ADVANCED", experience = "EXPERIENCE", about = "ABOUT"

    /// Also shown in the Essential experience.
    var essential: Bool {
        switch self {
        case .watchParty, .layout, .integrations, .advanced: return false
        default: return true
        }
    }

    var group: SettingsGroup {
        switch self {
        case .account, .watchParty, .profiles: return .you
        case .appearance, .layout: return .look
        case .content, .playback: return .watch
        case .integrations, .tracking: return .services
        case .advanced, .experience, .about: return .system
        }
    }

    var titleKey: String {
        switch self {
        case .account: return "settings_account"
        case .watchParty: return "settings_watch_party"
        case .profiles: return "settings_profiles"
        case .appearance: return "settings_appearance"
        case .layout: return "settings_layout"
        case .content: return "settings_content"
        case .playback: return "settings_playback"
        case .integrations: return "settings_integrations"
        case .tracking: return "settings_tracking"
        case .advanced: return "settings_advanced"
        case .experience: return "settings_experience"
        case .about: return "settings_about"
        }
    }
}

/// Morivia's Settings: grouped sections on the left, the chosen section on the right.
struct SettingsScreen: View {
    @Environment(AppModel.self) private var app
    @Environment(\.moriviaSurfaces) private var surfaces
    @Environment(\.layoutDirection) private var direction
    /// "section." and a section of the list, or a section and the name one of its settings has in it (see [SettingsPlace]).
    @FocusState private var focus: String?
    /// The section whose settings are built; the one that opens with the page until the list has moved.
    @State private var built: SettingsSection?
    @State private var paneLight = 1.0
    @State private var turning: Task<Void, Never>?
    /// The first setting of the section shown, and the one last in focus there.
    @State private var firstSetting: String?
    @State private var lastSetting: String?
    /// What had focus last on the page.
    @State private var left: String?
    /// How far the list of sections is scrolled.
    @State private var scrolled: CGFloat = 0

    /// How far the list of sections fades out under the Settings title.
    private static let listFade = dp(40)
    /// Scrolled this far, that fade is all there.
    private static let fadeWithin = dp(14)
    private static let listWidth = dp(260)
    private static let paneStart = dp(24), paneEnd = dp(48)

    private var sections: [SettingsSection] {
        let essential: Bool = app.experience.essential
        return SettingsSection.allCases.filter { !essential || $0.essential }
    }

    private var current: SettingsSection {
        let list: [SettingsSection] = sections
        return list.first { $0.rawValue == app.settingsSection } ?? list[0]
    }

    private var shown: SettingsSection { built ?? current }

    /// The page is the one in front: opened from the side menu, or come back to from a screen a setting opened.
    private var inFront: Bool { app.mainTab == .settings && app.screen == .main }

    private static func row(_ section: SettingsSection) -> String { "section." + section.rawValue }

    var body: some View {
        HStack(alignment: .top, spacing: 0) {
            list
            GeometryReader { place in
                pane(width: max(place.size.width - Self.paneStart - Self.paneEnd, 0))
            }
        }
        .task(id: inFront) { if inFront { await land() } }
        .focusReturns({ focus != nil }, { focus = left ?? Self.row(current) })
        .onAppear { if built == nil { built = current } }
        .onChange(of: focus) { _, now in
            guard let now else { return }
            left = now
            if let section = SettingsSection.allCases.first(where: { Self.row($0) == now }) {
                app.settingsSection = section.rawValue
            } else if now.hasPrefix(shown.rawValue + "/") {
                lastSetting = now
            }
        }
        .onChange(of: current) { _, now in turn(to: now) }
    }

    // MARK: The list of sections

    private var list: some View {
        VStack(alignment: .leading, spacing: 0) {
            // The title stays put; only the list of sections scrolls.
            Text(L("tab_settings")).font(MoriviaText.display).foregroundStyle(.white)
            Spacer().frame(height: dp(18))
            ScrollView(.vertical) {
                VStack(alignment: .leading, spacing: 0) {
                    ForEach(SettingsGroup.allCases, id: \.self) { group in
                        let items = sections.filter { $0.group == group }
                        if !items.isEmpty {
                            Text(L(group.titleKey)).font(MoriviaText.small).tracking(dp(0.6))
                                .foregroundStyle(MoriviaColors.textTertiary)
                                .padding(.leading, dp(14)).padding(.top, dp(14)).padding(.bottom, dp(6))
                            ForEach(items, id: \.self) { section in
                                SectionItem(title: L(section.titleKey), selected: section == current)
                                    .focused($focus, equals: Self.row(section))
                            }
                        }
                    }
                }
                .padding(.bottom, dp(36))
                .background(GeometryReader { place in
                    let top = place.frame(in: .named(Self.listSpace)).minY
                    Color.clear.onChange(of: top, initial: true) { _, now in scrolled = -now }
                })
            }
            .coordinateSpace(name: Self.listSpace)
            // Scrolled, the sections fade out under the title instead of being cut in half by it.
            .overlay(alignment: .top) {
                LinearGradient(colors: [surfaces.background, surfaces.background.opacity(0)], startPoint: .top, endPoint: .bottom)
                    .frame(height: Self.listFade)
                    .opacity(min(max(scrolled / Self.fadeWithin, 0), 1))
                    .allowsHitTesting(false)
            }
        }
        .padding(.leading, dp(32))
        .padding(.trailing, dp(12))
        .padding(.top, dp(36))
        .frame(width: Self.listWidth)
        .focusSection()
        // Coming in from the side menu or from the settings always lands on the open section.
        .defaultFocus($focus, Self.row(current), priority: .userInitiated)
        // Towards the settings before the section under the light is built: it is built at once, and focus goes into it. The
        // settings on their way out take no focus, so the press comes here.
        .onMoveCommand { way in
            if way == (direction == .rightToLeft ? .left : .right) && shown != current { show(current, enter: true) }
        }
    }

    private static let listSpace = "settingsSections"

    // MARK: The settings of a section

    private func pane(width: CGFloat) -> some View {
        ScrollView(.vertical) {
            section(shown)
                .frame(width: width, alignment: .topLeading)
                .padding(.leading, Self.paneStart)
                .padding(.trailing, Self.paneEnd)
                .padding(.top, dp(36))
                .padding(.bottom, dp(48))
        }
        // Each section opens at its top.
        .id(shown)
        .scrollClipDisabled()
        .environment(\.settingsPlace, SettingsPlace(section: shown.rawValue, focus: $focus, width: width))
        .onPreferenceChange(FirstSetting.self) { firstSetting = $0 }
        .opacity(paneLight)
        .disabled(shown != current)
        .focusSection()
        // From the list focus goes back to the setting that was left, or to the section's first one, not to whatever happens
        // to be level with it.
        .defaultFocus($focus, entry, priority: .userInitiated)
        // Back from a section's settings returns to the list of sections first.
        .onExitCommand { focus = Self.row(current) }
    }

    /// The setting focus goes to in the section shown; nil until the section is there.
    private var entry: String? {
        [lastSetting, firstSetting].compactMap { $0 }.first { $0.hasPrefix(shown.rawValue + "/") }
    }

    @ViewBuilder
    private func section(_ section: SettingsSection) -> some View {
        switch section {
        case .account: AccountPane()
        case .watchParty: WatchPartyPane()
        case .profiles: ProfilesPane()
        case .appearance: AppearancePane()
        case .layout: LayoutPane()
        case .content: ContentPane()
        case .playback: PlaybackPane()
        case .integrations: IntegrationsPane()
        case .tracking: TrackingPane()
        case .advanced: AdvancedPane()
        case .experience: ExperiencePane()
        case .about: AboutPane()
        }
    }

    /**
     * The list moved to [section]. Moving down it only lights the sections up: the one that is going starts to fade out at
     * once, so a move always shows something happening, and the next one is built when the list has rested as long as the
     * light takes to move. Passing several in a row never waits for each to be laid out, and building one never lands in the
     * middle of a movement.
     */
    private func turn(to section: SettingsSection) {
        turning?.cancel()
        let still = Soft.still()
        if section == shown {
            // Back on the section shown before it went: it comes back.
            withAnimation(Soft.motion()) { paneLight = 1 }
            return
        }
        if !still { withAnimation(Soft.motion()) { paneLight = 0 } }
        turning = Task { @MainActor in
            try? await Task.sleep(for: .milliseconds(Int(railMotion * 1000)))
            if !Task.isCancelled { show(section, enter: false) }
        }
    }

    /// Builds [section] unseen and fades it in; with [enter] focus goes into it.
    private func show(_ section: SettingsSection, enter: Bool) {
        turning?.cancel()
        lastSetting = nil
        built = section
        turning = Task { @MainActor in
            await Frames.next(Frames.built)
            // The list moved on while this one was built: the next section's turn has begun (388).
            if Task.isCancelled || section != current { return }
            if enter { Task { @MainActor in await enterPane() } }
            withAnimation(Soft.still() ? nil : Soft.steady(railMotion)) { paneLight = 1 }
        }
    }

    // MARK: Focus

    /// Where focus goes as the page comes to the front.
    private func land() async {
        let back = app.settingsReturnTo
        app.settingsReturnTo = nil
        if let back {
            // Back from a screen one of the settings opened (the code page, a profile, Who's watching): that setting has focus
            // again, or the section's first one when it is gone.
            if await !give(back) { await enterPane() }
        } else if app.settingsIntoPane {
            // Sent here to do something in the section ("Open add-ons"): straight to its first setting.
            app.settingsIntoPane = false
            _ = await give(Self.row(current))
            await enterPane()
        } else if !(await give(Self.row(current))) {
            focus = Self.row(current)
        }
    }

    /// Focus into the section shown, as soon as it has a setting to give it to.
    private func enterPane() async {
        for _ in 0..<Self.entryFrames {
            if Task.isCancelled || !inFront { return }
            if let entry {
                _ = await give(entry)
                return
            }
            await Frames.next()
        }
    }

    /**
     * Gives [name] focus, and asks again for a moment while the page is still coming in; true once it has kept it for a few
     * frames. From then on focus is the viewer's: a move made then is never taken back behind them.
     */
    private func give(_ name: String) async -> Bool {
        var kept = 0
        for frame in 0..<Self.giveFrames {
            if frame % Self.askEvery == 0 && focus != name { focus = name }
            await Frames.next()
            if Task.isCancelled { return true }
            // One look right after an ask may still show the ask, not the focus.
            kept = focus == name ? kept + 1 : 0
            if kept >= Self.keptFrames { return true }
        }
        return false
    }

    private static let entryFrames = 60, giveFrames = 70, askEvery = 6, keptFrames = 4
}

/// One section in the list: white in focus, the open one on glass.
private struct SectionItem: View {
    let title: String
    let selected: Bool
    @Environment(\.moriviaTheme) private var theme

    var body: some View {
        // Focus alone chooses the section; OK on it has nothing more to do.
        FocusButton(action: {}) { focused in
            let open = selected && !focused
            Text(title)
                .font(MoriviaText.body)
                // The section moved onto lights up from grey, not from the accent colour.
                .foregroundStyle(focused ? MoriviaColors.inkDark : open ? theme.accent : MoriviaColors.textSecondary)
                .lineLimit(1)
                .padding(.horizontal, dp(14))
                .frame(maxWidth: .infinity, minHeight: dp(42), maxHeight: dp(42), alignment: .leading)
                .background(Capsule().fill(focused ? Color.white : open ? MoriviaColors.glassButton : .clear))
                .animation(Soft.motion(), value: selected)
        }
    }
}

struct PaneTitle: View {
    let text: String

    var body: some View {
        Text(text).font(MoriviaText.title).foregroundStyle(.white).padding(.bottom, dp(18))
    }
}

/// A small heading inside a section.
struct PaneHeading: View {
    let text: String

    var body: some View {
        Text(text).font(MoriviaText.rowTitle).foregroundStyle(.white).padding(.top, dp(14))
    }
}

// MARK: - Account

private struct AccountPane: View {
    @Environment(AppModel.self) private var app
    @Environment(\.settingsPlace) private var place
    @State private var ask = false
    /// What the account keeps for each profile; nil until it has answered.
    @State private var overview: [String: AccountSync.ProfileCounts]?
    // Every press of Sync now answers: a sync started here ends on "Synced just now" for a moment, and a press within a
    // minute of the last good sync (which asks the server nothing) says the same, then the time comes back.
    @State private var justNow = 0
    @State private var showJustNow = false
    @State private var waiting = false

    /// How long Sync now says "Synced just now" after a press.
    private static let justNowShown: Duration = .milliseconds(3000)
    /// A press this soon after the last sync says "Synced just now" instead of asking the server again.
    private static let justNowWithinMs: Int64 = 60_000

    var body: some View {
        let guest: Bool = app.session.mode != .account
        let active: String? = app.profiles.activeId
        VStack(alignment: .leading, spacing: 0) {
            PaneTitle(text: L("settings_account"))
            Text(accountLine(guest)).font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary)
            if !guest {
                Spacer().frame(height: dp(6))
                AccountNumbers(profiles: app.profiles.profiles, overview: overview, width: place?.width ?? 0)
            }
            Spacer().frame(height: dp(20))
            Reveal(visible: !guest) {
                SettingRow(title: L("sync_now"), subtitle: syncLine(app.sync), softSubtitle: true) { pressSync(app.sync) }
                Spacer().frame(height: dp(10))
            }
            // More here than the account takes: said quietly where the syncing is, until everything fits (397).
            Reveal(visible: !guest && app.sync.addonsOver > 0) { roomNote(L("addons_title"), AccountLimits.addons) }
            Reveal(visible: !guest && !app.history.libraryLeft.isEmpty) { roomNote(L("tab_library"), AccountLimits.library) }
            // Without an account the first profile may sign in, straight to the code page; what is saved on this TV stays.
            Reveal(visible: guest && active != nil && active == app.profiles.primaryId) {
                SettingRow(title: L("account_sign_in"), subtitle: L("account_sign_in_hint")) {
                    // Back on the code page comes back to this row.
                    app.settingsReturnTo = place?.key(L("account_sign_in"))
                    app.signInFromSettings()
                }
                Spacer().frame(height: dp(10))
            }
            // Every profile of an account may sign this TV out of it (390).
            if !guest && active != nil {
                SettingRow(title: L("settings_sign_out")) { ask = true }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .task(id: active) { if !guest { app.sync.showProfile() } }
        // What the account keeps is asked for when the section opens and, while it is open, whenever something changed here or
        // on another device (395).
        .task(id: guest) {
            if !guest { await app.sync.followOverview { overview = $0 } }
        }
        // A guest here may sign in: a code is made now, so the code page opens with it.
        .task(id: guest && active == app.profiles.primaryId) {
            if guest && active != nil && active == app.profiles.primaryId { app.prefetchTvLogin(active: true) }
        }
        .task(id: justNow) {
            guard justNow > 0 else { return }
            showJustNow = true
            try? await Task.sleep(for: Self.justNowShown)
            if !Task.isCancelled { showJustNow = false }
        }
        .onChange(of: app.sync.syncing) { _, now in
            guard !now, waiting else { return }
            waiting = false
            if !app.sync.failed { justNow += 1 }
        }
        .overDialog(when: ask) {
            // Signing out always asks first, so one press of OK never signs the TV out by itself.
            ChoiceDialog(title: L("account_sign_out_title"), choices: [
                Choice(id: "cancel", label: L("editor_cancel")),
                Choice(id: "out", label: L("settings_sign_out")),
            ], selected: "cancel", mark: false, message: L("account_sign_out_body"), onDismiss: { ask = false }) { picked in
                ask = false
                if picked == "out" { app.signOutHere() }
            }
        }
    }

    /// The account's limit for [what], the number written as the app's language writes it.
    private func roomNote(_ what: String, _ most: Int) -> some View {
        Text(L("account_room", what, most.formatted(.number.locale(Strings.locale))))
            .font(MoriviaText.small).foregroundStyle(MoriviaColors.textSecondary)
            .padding(.horizontal, dp(20))
            .padding(.bottom, dp(10))
    }

    private func accountLine(_ guest: Bool) -> String {
        if guest { return L("settings_account_guest") }
        if let email = app.account.email { return L("settings_account_signed_in", email) }
        return L("settings_account_signed_in_plain")
    }

    /// A press while it syncs changes nothing; one within a minute of a good sync says so instead of asking again.
    private func pressSync(_ sync: AccountSync) {
        if sync.pull(force: true) {
            waiting = true
        } else if !sync.syncing && !sync.failed && nowMs() - sync.lastSynced < Self.justNowWithinMs {
            justNow += 1
        }
    }

    private func syncLine(_ sync: AccountSync) -> String {
        if sync.syncing { return L("sync_running") }
        if sync.failed { return L("sync_failed") }
        if showJustNow { return L("sync_just_now") }
        if sync.lastSynced > 0 { return L("sync_last", Self.when(sync.lastSynced)) }
        return L("sync_what")
    }

    private static func when(_ ms: Int64) -> String {
        let format = DateFormatter()
        format.locale = Strings.locale
        format.dateStyle = .short
        format.timeStyle = .short
        return format.string(from: Date(timeIntervalSince1970: Double(ms) / 1000))
    }
}

/**
 * What the account keeps (383): first a Total line (385), then a line for each profile. Every line is there from the first
 * frame with its name; the numbers fade in beside it, so nothing moves, and when the server cannot be asked the names stay
 * without numbers. A profile that comes or goes on another device opens or closes its line (395).
 */
private struct AccountNumbers: View {
    let profiles: [Profile]
    let overview: [String: AccountSync.ProfileCounts]?
    let width: CGFloat

    private struct Line {
        let id: String
        let name: String
        let counts: AccountSync.ProfileCounts?
    }

    /// How a line's numbers are drawn: their text, and on how many lines.
    private struct Fit {
        let text: String
        let nameWidth: CGFloat
        let rows: Int
    }

    /// The widest a profile's name may be before its numbers, and the gap between them.
    private static let nameMost = dp(260), gap = dp(16)
    /// The usual size of the numbers and the least one, in sp.
    private static let usual: CGFloat = 14, least: CGFloat = 11
    /// The words and the numbers are drawn apart, each rounded up to a whole point.
    private static let rounding: CGFloat = 4

    private var labels: [String] {
        // Words that stay together where a line has to break.
        ["addons_title", "plugins_title", "tab_library", "tracking_progress_source", "watched_badge"]
            .map { L($0).replacingOccurrences(of: " ", with: "\u{00A0}") }
    }

    var body: some View {
        let lines = [Line(id: "", name: L("account_total"), counts: overview.map { all in FirstEntry.total(profiles.compactMap { all[$0.id] }) })]
            + profiles.map { Line(id: $0.id, name: ownDirection($0.name), counts: overview?[$0.id]) }
        let (size, fits) = fit(lines)
        let font = MoriviaText.inter(size)
        SoftLines(items: lines, id: \.id) { line in
            row(line, fits[line.id] ?? Fit(text: "", nameWidth: Self.nameMost, rows: 1), font)
                .padding(.top, dp(4))
                .frame(maxWidth: .infinity, alignment: .leading)
        }
    }

    private func row(_ line: Line, _ fit: Fit, _ font: Font) -> some View {
        HStack(alignment: fit.rows == 1 ? .center : .top, spacing: Self.gap) {
            SoftChange(value: line.name) { Text($0).font(MoriviaText.body).foregroundStyle(.white).lineLimit(1) }
                .frame(width: fit.nameWidth, alignment: .leading)
            // On one line each number changes by itself; a line that had to break fades over as a whole.
            SoftChange(value: line.counts == nil ? "" : fit.rows == 1 ? "one line" : fit.text, alignment: .topLeading) { shown in
                if shown.isEmpty {
                    // The numbers' room, from the first frame.
                    Text(fit.text).font(font).lineLimit(fit.rows).hidden()
                } else if fit.rows == 1, let counts = line.counts {
                    SoftNumbers(numbers: numbers(counts), between: "\u{00A0}\u{00A0}·\u{00A0}\u{00A0}", font: font)
                } else {
                    Text(shown).font(font).fixedSize(horizontal: false, vertical: true)
                }
            }
            .foregroundStyle(MoriviaColors.textSecondary)
        }
    }

    private func numbers(_ counts: AccountSync.ProfileCounts?) -> [(word: String, count: Int)] {
        // Until the numbers come, noughts hold their room.
        let c = counts ?? .zero
        return zip(labels, [c.addons, c.plugins, c.library, c.progress, c.watched]).map { (word: $0, count: $1) }
    }

    /**
     * One size for every line (395): the usual one, or in long words and large text a little smaller, so the last number shows
     * too. A line that would need it smaller still (a long name) goes on under itself instead.
     */
    private func fit(_ lines: [Line]) -> (size: CGFloat, fits: [String: Fit]) {
        let scale = TextLook.shared.scale
        let body = MoriviaFonts.uiFont(MoriviaFonts.inter, size: dp(Self.usual), weight: 400)
        let steps = stride(from: Self.usual * scale, through: Self.least, by: -0.5).map { $0 / scale }
        let texts = lines.map { line in numbers(line.counts).map { "\($0.word)\u{00A0}\($0.count)" }.joined(separator: "\u{00A0}\u{00A0}·  ") }
        let names = lines.map { min(textWidth($0.name, body) + 1, Self.nameMost) }
        let sizes: [CGFloat?] = lines.indices.map { i in
            steps.first { step in
                let font = MoriviaFonts.uiFont(MoriviaFonts.inter, size: dp(step), weight: 400)
                return textWidth(texts[i], font) + Self.rounding * CGFloat(labels.count) <= width - names[i] - Self.gap
            }
        }
        let size = sizes.compactMap { $0 }.min() ?? Self.usual
        let font = MoriviaFonts.uiFont(MoriviaFonts.inter, size: dp(size), weight: 400)
        var fits: [String: Fit] = [:]
        for i in lines.indices {
            let rows = sizes[i] != nil ? 1 : textLines(texts[i], font, width: max(width - names[i] - Self.gap, 1))
            fits[lines[i].id] = Fit(text: texts[i], nameWidth: names[i], rows: rows)
        }
        return (size, fits)
    }
}

// MARK: - Profiles

struct ProfilesPane: View {
    @Environment(AppModel.self) private var app
    @Environment(\.settingsPlace) private var place
    /// The profile whose row has focus, or had it last while the pane has.
    @State private var focused: String?
    /// Whether focus is on Add profile, or was last.
    @State private var onAdd = false

    /// The name of a profile's row in Settings: its own, whatever the profile is called now or another one is too.
    static func profileRow(_ id: String) -> String { SettingsSection.profiles.rawValue + "/" + rowName(id) }
    private static func rowName(_ id: String) -> String { "profile:" + id }

    var body: some View {
        let store = app.profiles
        VStack(alignment: .leading, spacing: 0) {
            PaneTitle(text: L("settings_profiles"))
            Spacer().frame(height: dp(10))
            // A profile removed or made on another device while the section is open (395): its row slides shut or open softly.
            SoftLines(items: store.profiles, id: \.id) { profile in
                ProfileRow(profile: profile) {
                    // Back from the editor comes back to this row.
                    app.settingsReturnTo = Self.profileRow(profile.id)
                    app.screen = .profileEditor(profileId: profile.id, fromSettings: true)
                }
                .settingsFocus(Self.rowName(profile.id))
                .padding(.bottom, dp(10))
            }
            Reveal(visible: store.profiles.count < maxProfiles) {
                SettingRow(title: L("settings_add_profile")) {
                    app.settingsReturnTo = place?.key(L("settings_add_profile"))
                    app.screen = .profileEditor(profileId: nil, fromSettings: true)
                }
                Spacer().frame(height: dp(10))
            }
            SettingRow(title: L("settings_switch_profile")) {
                app.settingsReturnTo = place?.key(L("settings_switch_profile"))
                app.whoFromSettings = true
                app.screen = .whoIsWatching
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .onChange(of: place?.focus.wrappedValue) { _, now in
            // No focus anywhere is a row on its way out; anything else tells where it is.
            if let now {
                focused = store.profiles.first { Self.profileRow($0.id) == now }?.id
                onAdd = now == place?.key(L("settings_add_profile"))
            }
        }
        .onChange(of: store.profiles.map(\.id)) { before, now in
            nearest(before, now)
            // The last place taken from another device: Add profile goes, and focus on it moves to the row below (397).
            if onAdd && now.count >= maxProfiles { place?.focus.wrappedValue = place?.key(L("settings_switch_profile")) }
        }
    }

    /// Focus on a row that goes moves to the nearest one.
    private func nearest(_ before: [String], _ now: [String]) {
        guard let focused, !now.contains(focused), let at = before.firstIndex(of: focused), let place else { return }
        self.focused = nil
        if let near = now.isEmpty ? nil : now[min(at, now.count - 1)] { place.focus.wrappedValue = Self.profileRow(near) }
    }
}

/// A profile in Settings: its name and colour, "Edit" and its picture on the right. What another device changes fades over.
private struct ProfileRow: View {
    let profile: Profile
    let action: () -> Void

    var body: some View {
        let details = (profile.locked ? [L("settings_locked")] : []) + [profile.theme.displayName]
        FocusButton(action: action) { focused in
            RowFace(title: ownDirection(profile.name), softTitle: true, subtitle: details.joined(separator: " · "), softSubtitle: true,
                    focused: focused) {
                HStack(spacing: dp(14)) {
                    Text(L("settings_edit")).font(MoriviaText.small)
                        .foregroundStyle(focused ? MoriviaColors.inkDark : MoriviaColors.textSecondary)
                    SoftChange(value: ProfileLook(profile), alignment: .center) { ProfileAvatar($0, size: dp(36)) }
                }
            }
        }
    }
}

// MARK: - Appearance

private struct AppearancePane: View {
    @Environment(AppModel.self) private var app
    @Environment(\.settingsPlace) private var place
    @State private var choosing: Asked?
    @State private var rememberLast = AppPrefs.rememberLastProfile
    @State private var closeFully = AppPrefs.closeFully

    private enum Asked { case layout, font, language }

    /// The 12 themes: two rows of six across the settings.
    private static let themeRow = 6
    private static let tileMost = dp(70), tileGap = dp(6)

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            PaneTitle(text: L("settings_appearance"))
            Text(L("appearance_theme")).font(MoriviaText.rowTitle).foregroundStyle(.white)
            Spacer().frame(height: dp(14))
            themes
            Spacer().frame(height: dp(24))
            VStack(spacing: dp(10)) { rows }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        // Leaving Appearance always ends a preview.
        .onDisappear { app.previewTheme = nil }
        .overDialog(choosing) { asked in chooser(asked) }
    }

    /// The colours spread over the whole width of the settings. Only a press changes the theme: resting on one shows nothing new.
    private var themes: some View {
        let width = place?.width ?? 0
        let columns = CGFloat(Self.themeRow)
        let tile = max(min((width - Self.tileGap * (columns - 1)) / columns, Self.tileMost), 0)
        let active: MoriviaTheme = app.profiles.active?.theme ?? .original
        let all = MoriviaTheme.allCases
        return VStack(alignment: .leading, spacing: dp(12)) {
            ForEach(Array(stride(from: 0, to: all.count, by: Self.themeRow)), id: \.self) { start in
                HStack(spacing: 0) {
                    // A shorter last row keeps the same spacing as the rows above it.
                    ForEach(start..<start + Self.themeRow, id: \.self) { i in
                        if i > start { Spacer(minLength: 0) }
                        if i < all.count {
                            ThemeTile(theme: all[i], width: tile, selected: all[i] == active) {
                                app.setActiveTheme(all[i])
                                app.previewTheme = nil
                            }
                            .settingsFocus("theme:" + all[i].key)
                        } else {
                            Color.clear.frame(width: tile, height: 1)
                        }
                    }
                }
            }
        }
    }

    @ViewBuilder
    private var rows: some View {
        let settings = app.settings
        // In Appearance, so Essential has it too (395).
        SettingRow(title: L("settings_home_layout"), subtitle: homeLayoutName(ExperienceStore.layoutClassic)) { choosing = .layout }
        SettingToggle(title: L("appearance_black_background"), subtitle: L("appearance_black_background_sub"),
                      checked: settings.blackBackground) { settings.set("black_background", $0) }
        SettingToggle(title: L("appearance_black_cards"), subtitle: L("appearance_black_cards_sub"),
                      checked: settings.blackCards) { settings.set("black_cards", $0) }
        SettingToggle(title: L("appearance_large_text"), subtitle: L("appearance_large_text_sub"),
                      checked: settings.largeText) { settings.set("large_text", $0) }
        SettingRow(title: L("appearance_font"), subtitle: Self.fontName(settings.appFont)) { choosing = .font }
        // Morivia's own mark in the app follows the theme. The icon on the Apple TV's home screen does not: the system would
        // stop the viewer with a message of its own at every change of theme.
        SettingToggle(title: L("appearance_icon_follows"), checked: settings.iconFollowsTheme) { settings.set("icon_follows_theme", $0) }
        SettingToggle(title: L("appearance_splash"), subtitle: L("appearance_splash_sub_profile"), checked: app.startupSplash) {
            app.startupSplash = $0
        }
        SettingToggle(title: L("app_remember_profile"), subtitle: L("app_remember_profile_sub"), checked: rememberLast) {
            rememberLast = $0
            AppPrefs.changeRememberLastProfile($0)
        }
        SettingToggle(title: L("app_close_fully"), subtitle: L("app_close_fully_sub"), checked: closeFully) {
            closeFully = $0
            AppPrefs.changeCloseFully($0)
        }
        SettingRow(title: L("app_language"), subtitle: Strings.chosen.isEmpty ? L("app_language_device") : Strings.name(Strings.chosen)) {
            choosing = .language
        }
    }

    @ViewBuilder
    private func chooser(_ asked: Asked) -> some View {
        switch asked {
        case .layout:
            HomeLayoutDialog { choosing = nil }
        case .font:
            let keys = [ProfileSettings.fontMorivia, ProfileSettings.fontJakarta, ProfileSettings.fontDevice]
            ChoiceDialog(title: L("appearance_font"), choices: keys.map { Choice(id: $0, label: Self.fontName($0)) },
                         selected: app.settings.appFont, onDismiss: { choosing = nil }) { picked in
                app.settings.set("app_font", picked)
                choosing = nil
            }
        case .language:
            ChoiceDialog(title: L("app_language"), choices: [Choice(id: "", label: L("app_language_device"))] + Self.languages,
                         selected: Strings.chosen, onDismiss: { choosing = nil }) { picked in
                choosing = nil
                if picked != Strings.chosen {
                    Strings.choose(picked)
                    // Every text follows at once.
                    app.language = picked
                }
            }
        }
    }

    /// Every language by its own name, such as "Svenska", sorted the same in every app language.
    private static let languages: [Choice] = Strings.tags.map { Choice(id: $0, label: Strings.name($0)) }
        .sorted { $0.label.compare($1.label, options: [], range: nil, locale: Locale(identifier: "")) == .orderedAscending }

    private static func fontName(_ key: String) -> String {
        switch key {
        case ProfileSettings.fontJakarta: return "Plus Jakarta Sans"
        case ProfileSettings.fontDevice: return L("appearance_font_device")
        default: return "Morivia"
        }
    }
}

/// A theme colour: its dot and name, white in focus, with a ring on the one in use.
private struct ThemeTile: View {
    let theme: MoriviaTheme
    let width: CGFloat
    let selected: Bool
    let action: () -> Void
    @Environment(\.moriviaSurfaces) private var surfaces

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: dp(16))
        FocusButton(action: action) { focused in
            VStack(spacing: dp(8)) {
                Circle().fill(theme.swatch).frame(width: dp(36), height: dp(36))
                Text(theme.localName).font(MoriviaText.small).lineLimit(1)
                    .foregroundStyle(focused ? MoriviaColors.inkDark : MoriviaColors.textSecondary)
            }
            .padding(.vertical, dp(10))
            .frame(width: width)
            .background(shape.fill(focused ? Color.white : surfaces.cardRest))
            .overlay(shape.strokeBorder(Color.white.opacity(selected && !focused ? 0.6 : 0), lineWidth: dp(2)))
            .animation(Soft.motion(), value: selected)
        }
    }
}

// MARK: - About

private let licences: [(String, String)] = [
    ("Material Icons (side menu icons)", "Apache License 2.0"),
    ("mpv (libmpv) and FFmpeg", "GNU GPL 3.0  ·  github.com/mpvkit/MPVKit"),
    ("libass", "ISC License"),
    ("KSPlayer and FFmpegKit", "GNU GPL 3.0  ·  github.com/kingslay/KSPlayer"),
    ("Mozilla CA certificates", "Mozilla Public License 2.0  ·  github.com/certifi/python-certifi"),
    ("Inter and Plus Jakarta Sans", "SIL Open Font License 1.1"),
    ("IntroDB, AniSkip and Anime-Skip", "introdb.app  ·  aniskip.com  ·  anime-skip.com"),
]

private struct AboutPane: View {
    @Environment(\.settingsPlace) private var place
    @State private var presses = VersionPresses()
    @State private var showBuild = AppPrefs.showBuild

    /// The app itself: its name is the row's title.
    private static let appRow = "Morivia"

    var body: some View {
        let version = VersionPresses.shown(UpdateStore.currentVersion(), build: UpdateStore.currentBuild(), withBuild: showBuild)
        VStack(alignment: .leading, spacing: dp(10)) {
            PaneTitle(text: L("settings_about"))
            SettingRow(title: Self.appRow, subtitle: L("about_built_appletv") + "  ·  " + L("settings_version_name", version),
                       badge: .morivia, softSubtitle: true) {
                guard presses.press() else { return }
                showBuild.toggle()
                AppPrefs.changeShowBuild(showBuild)
            }
            UpdateRows()
            PaneHeading(text: L("about_privacy"))
            Text(L("about_privacy_text")).font(MoriviaText.small).foregroundStyle(MoriviaColors.textSecondary)
            PaneHeading(text: L("about_licences"))
            // TMDB asks for its logo and this sentence wherever its data is used.
            Image("TmdbWordmark").resizable().scaledToFit().frame(height: dp(18)).accessibilityLabel("TMDB")
            Text("This product uses the TMDB API but is not endorsed or certified by TMDB.")
                .font(MoriviaText.small).foregroundStyle(MoriviaColors.textSecondary)
            ForEach(licences, id: \.0) { item in SettingRow(title: item.0, subtitle: item.1) {} }
        }
        .onChange(of: place?.focus.wrappedValue) { _, now in
            if now != place?.key(Self.appRow) { presses.leave() }
        }
    }
}

/// Looking for a new version. tvOS cannot install one from here, so a newer build is only told about, with its notes.
private struct UpdateRows: View {
    @Environment(AppModel.self) private var app
    @State private var beta = AppPrefs.betaUpdates

    var body: some View {
        let state: UpdateState = app.updates.state
        let notes: String = notesOf(state)
        SettingRow(title: L("update_check"), subtitle: status(state)) { app.updates.check() }
        SettingToggle(title: L("update_beta"), subtitle: L("update_beta_sub"), checked: beta) { on in
            beta = on
            AppPrefs.changeBetaUpdates(on)
        }
        if !notes.isEmpty {
            Text(notes).font(MoriviaText.small).foregroundStyle(MoriviaColors.textSecondary)
        }
    }

    private func notesOf(_ state: UpdateState) -> String {
        guard case .available(let release) = state else { return "" }
        return String(release.notes.prefix(1200))
    }

    private func status(_ state: UpdateState) -> String? {
        switch state {
        case .idle: return nil
        case .checking: return L("update_checking")
        case .current: return L("update_current")
        case .failed: return L("update_failed")
        case .available(let release): return L("settings_version_name", release.version)
        }
    }
}
