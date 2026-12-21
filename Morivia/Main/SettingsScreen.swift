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

/**
 * Morivia's Settings: grouped sections on the left, the chosen section on the right. Moving down the list lights the
 * sections up; the section under the light fades in once the list rests. The port of `SettingsScreen`;
 * the sections still empty here arrive in the next build steps.
 */
struct SettingsScreen: View {
    @Environment(AppModel.self) private var app
    @Environment(\.moriviaSurfaces) private var surfaces
    @FocusState private var focus: String?
    @State private var shown: SettingsSection = .account
    @State private var paneShown = 1.0
    @State private var settle: Task<Void, Never>?

    private var sections: [SettingsSection] {
        let essential: Bool = app.experience.essential
        return SettingsSection.allCases.filter { LockedScope.shows($0) && (!essential || $0.essential) }
    }

    private var current: SettingsSection {
        let list: [SettingsSection] = sections
        return list.first { $0.rawValue == app.settingsSection } ?? list[0]
    }

    var body: some View {
        HStack(alignment: .top, spacing: 0) {
            VStack(alignment: .leading, spacing: 0) {
                // The title stays put; only the list of sections scrolls.
                Text(L("tab_settings")).font(MoriviaText.display).foregroundStyle(.white)
                Spacer().frame(height: dp(18))
                ScrollView(.vertical) {
                    VStack(alignment: .leading, spacing: 0) {
                        ForEach(SettingsGroup.allCases, id: \.self) { group in
                            Text(L(group.titleKey)).font(MoriviaText.small).tracking(dp(0.6))
                                .foregroundStyle(MoriviaColors.textTertiary)
                                .padding(.leading, dp(14)).padding(.top, dp(14)).padding(.bottom, dp(6))
                            ForEach(sections.filter { $0.group == group }, id: \.self) { section in
                                SectionItem(title: L(section.titleKey), selected: section == current) { pick(section) }
                                    .focused($focus, equals: "section." + section.rawValue)
                            }
                        }
                    }
                    .padding(.bottom, dp(36))
                }
                .scrollClipDisabled()
            }
            .frame(width: dp(260))
            .padding(.leading, dp(32))
            .padding(.trailing, dp(12))
            .padding(.top, dp(36))
            .focusSection()
            .onChange(of: focus) { _, now in
                guard let now, now.hasPrefix("section."), let section = SettingsSection(rawValue: String(now.dropFirst(8))) else { return }
                pick(section)
            }

            ScrollView(.vertical) {
                pane(shown)
                    .padding(.leading, dp(24))
                    .padding(.trailing, dp(48))
                    .padding(.top, dp(36))
                    .padding(.bottom, dp(48))
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
            .id(shown)
            .scrollClipDisabled()
            .opacity(paneShown)
            .focusSection()
        }
        .onAppear {
            shown = current
            focus = "section." + current.rawValue
        }
        .onDisappear { app.previewTheme = nil }
    }

    /// The section under the light: the shown one fades out at once and the new one is built once the list rests.
    private func pick(_ section: SettingsSection) {
        app.settingsSection = section.rawValue
        settle?.cancel()
        if section == shown {
            withAnimation(.easeOut(duration: railMotion)) { paneShown = 1 }
            return
        }
        let reduce: Bool = app.settings.reduceMotion
        if !reduce { withAnimation(.easeOut(duration: railMotion)) { paneShown = 0 } }
        settle = Task {
            try? await Task.sleep(for: .milliseconds(Int(railMotion * 1000)))
            guard !Task.isCancelled else { return }
            shown = section
            if reduce { paneShown = 1 } else { withAnimation(.easeOut(duration: railMotion)) { paneShown = 1 } }
        }
    }

    @ViewBuilder
    private func pane(_ section: SettingsSection) -> some View {
        switch section {
        case .account: AccountPane()
        case .profiles: ProfilesPane()
        case .appearance: AppearancePane()
        case .layout: LayoutPane()
        case .content: ContentPane()
        case .playback: PlaybackPane()
        case .about: AboutPane()
        case .experience: ExperiencePane()
        case .advanced: AdvancedPane()
        case .watchParty: WatchPartyPane()
        case .tracking: TrackingPane()
        case .integrations: IntegrationsPane()
        default: PaneTitle(text: L(section.titleKey))
        }
    }
}

/// One section in the list: white in focus, the open one on glass.
private struct SectionItem: View {
    let title: String
    let selected: Bool
    let onClick: () -> Void
    @Environment(\.moriviaTheme) private var theme

    var body: some View {
        FocusButton(action: onClick) { focused in
            let fill: Color = focused ? .white : (selected ? MoriviaColors.glassButton : .clear)
            let rest: Color = selected ? (theme.isLight ? .white : theme.accent) : MoriviaColors.textSecondary
            Text(title)
                .font(MoriviaText.body)
                .foregroundStyle(focused ? MoriviaColors.inkDark : rest)
                .lineLimit(1)
                .padding(.horizontal, dp(14))
                .frame(maxWidth: .infinity, minHeight: dp(42), maxHeight: dp(42), alignment: .leading)
                .background(Capsule().fill(fill))
                .animation(.easeOut(duration: focusDuration), value: focused)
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

// MARK: - Settings helpers

/**
 * Rows that come and go glide open from the top while they fade in, and close the same way: the port of Android's
 * `Reveal` (expand and fade in the rail's motion), so the rows under them glide instead of jumping.
 */
struct Reveal<Content: View>: View {
    let visible: Bool
    @ViewBuilder let content: () -> Content

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            if visible {
                VStack(alignment: .leading, spacing: 0) { content() }
                    .transition(.opacity.combined(with: .move(edge: .top)))
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .clipped()
        .animation(.easeOut(duration: railMotion), value: visible)
    }
}

/**
 * Coming back to Settings from a screen one of its rows opened (the code page, a profile, Who's watching), focus goes
 * back to that row, as Android's `SettingsFocus.returnTo` does. Settings first gives focus to its section list as it
 * appears, so the row asks again a few times while the screen fades in, until it has it. Once the row has kept focus a
 * few checks, focus is the viewer's: a move made then is never taken back behind them (Android 377).
 */
@MainActor
func takeSettingsFocusBack(_ app: AppModel, keys: Set<String>, current: () -> String?, set: (String) -> Void) async {
    guard let key = app.settingsReturnTo, keys.contains(key) else { return }
    app.settingsReturnTo = nil
    let clock = ContinuousClock()
    let start = clock.now
    // Checks in a row the row has had focus; one check right after an ask may still show the ask, not the focus.
    var kept = 0
    // The asks come at the same moments as before: each wait after the one before it.
    var due: Duration = .zero
    for wait in [60, 200, 420, 700] {
        due += .milliseconds(wait)
        while clock.now - start < due {
            try? await Task.sleep(for: settingsFocusCheck)
            if Task.isCancelled { return }
            if current() == key {
                kept += 1
                if kept >= settingsFocusKept { return }
            } else {
                kept = 0
            }
        }
        if current() != key { set(key) }
    }
}

/// How often a row taking focus back checks it has it, and in how many checks in a row it counts as kept.
private let settingsFocusCheck: Duration = .milliseconds(16)
private let settingsFocusKept = 3

// MARK: - Account

private struct AccountPane: View {
    @Environment(AppModel.self) private var app
    @State private var ask = false
    @FocusState private var row: String?
    // Every press of Sync now answers: a sync started here ends on "Synced just now" for a moment, and a press within a
    // minute of the last good sync (which asks the server nothing) says the same, then the time comes back.
    @State private var justNow = 0
    @State private var showJustNow = false
    @State private var waiting = false

    private static let signInRow = "account/sign_in"

    var body: some View {
        let guest: Bool = app.session.mode != .account
        let sync: AccountSync = app.sync
        // Only the first profile signs the app out of the account (or, as a guest, into one).
        let first: Bool = app.profiles.activeId != nil && app.profiles.activeId == app.profiles.primaryId
        VStack(alignment: .leading, spacing: 0) {
            PaneTitle(text: L("settings_account"))
            Text(accountLine(guest)).font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary)
            if !guest {
                // What the account keeps for this profile, counted on this TV; new numbers fade in, nothing moves.
                Spacer().frame(height: dp(6))
                ZStack(alignment: .leading) {
                    Text(summaryLine).font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary).lineLimit(1)
                        .id(summaryLine)
                        .transition(.opacity)
                }
                .animation(.easeOut(duration: railMotion), value: summaryLine)
            }
            Spacer().frame(height: dp(20))
            Reveal(visible: !guest) {
                SettingRow(title: L("sync_now"), subtitle: syncLine(sync)) { pressSync(sync) }
                Spacer().frame(height: dp(10))
            }
            // Without an account there is nothing to sign out of; a guest may sign in instead, straight to the code
            // page, with everything saved on this TV kept.
            Reveal(visible: first && guest) {
                SettingRow(title: L("account_sign_in")) {
                    // Back on the code page comes back to this row.
                    app.settingsReturnTo = Self.signInRow
                    app.signInFromSettings()
                }
                .focused($row, equals: Self.signInRow)
                Spacer().frame(height: dp(10))
            }
            if first && !guest {
                SettingRow(title: L("settings_sign_out")) { ask = true }
            }
        }
        .onAppear { sync.showProfile() }
        .task { await takeSettingsFocusBack(app, keys: [Self.signInRow], current: { row }, set: { row = $0 }) }
        // A guest here may sign in: a code is made now, so the code page opens with it.
        .task(id: guest && first) {
            if guest && first { app.prefetchTvLogin(active: true) }
        }
        .task(id: justNow) {
            guard justNow > 0 else { return }
            showJustNow = true
            try? await Task.sleep(for: Self.justNowShown)
            if Task.isCancelled { return }
            showJustNow = false
        }
        .onChange(of: sync.syncing) { _, now in
            guard !now, waiting else { return }
            waiting = false
            if !sync.failed { justNow += 1 }
        }
        .fullScreenCover(isPresented: $ask) {
            // Signing out always asks first, so one press of OK never signs the TV out by itself. It leaves the account:
            // what the account kept on this TV goes, and the next start opens on the start menu.
            ChoiceDialog(title: L("account_sign_out_title"), choices: [
                Choice(id: "cancel", label: L("editor_cancel")),
                Choice(id: "out", label: L("settings_sign_out")),
            ], selected: "cancel", mark: false, onDismiss: { ask = false }) { picked in
                ask = false
                if picked == "out" { app.signOutHere() }
            }
            .presentationBackground(.clear)
        }
    }

    /// "Synced: Add-ons 3 · Library 12 · …", as Android's Account pane counts it on this TV.
    private var summaryLine: String {
        let parts: [(String, Int)] = [
            (L("addons_title"), app.addons.addons.count),
            (L("tab_library"), app.history.library.count),
            (L("tracking_progress_source"), app.history.progressCount),
            (L("watched_badge"), app.history.watchedCount),
        ]
        return L("tracking_synced") + ":  " + parts.map { "\($0.0) \($0.1)" }.joined(separator: "  ·  ")
    }

    private func accountLine(_ guest: Bool) -> String {
        if guest { return L("settings_account_guest") }
        if let email = app.account.email { return L("settings_account_signed_in", email) }
        return L("settings_account_signed_in_plain")
    }

    /// A press while it syncs changes nothing; one within a minute of a good sync says so instead of asking again.
    private func pressSync(_ sync: AccountSync) {
        if sync.syncing { return }
        if sync.pull(force: true) {
            waiting = true
        } else if !sync.failed && nowMs() - sync.lastSynced < Self.justNowWithinMs {
            justNow += 1
        }
    }

    /// How long Sync now says "Synced just now" after a press.
    private static let justNowShown: Duration = .milliseconds(3000)
    /// A press this soon after the last sync says "Synced just now" instead of asking the server again.
    private static let justNowWithinMs: Int64 = 60_000

    private func syncLine(_ sync: AccountSync) -> String {
        if sync.syncing { return L("sync_running") }
        if sync.failed { return L("sync_failed") }
        if showJustNow { return L("sync_just_now") }
        if sync.lastSynced > 0 {
            let date = Date(timeIntervalSince1970: Double(sync.lastSynced) / 1000)
            let text: String = DateFormatter.localizedString(from: date, dateStyle: .short, timeStyle: .short)
            return L("sync_last", text)
        }
        return L("sync_what")
    }
}

// MARK: - Profiles

private struct ProfilesPane: View {
    @Environment(AppModel.self) private var app
    @FocusState private var row: String?

    private static let addRow = "profiles/add"
    private static let switchRow = "profiles/switch"
    private static func profileRow(_ id: String) -> String { "profiles/profile/" + id }

    var body: some View {
        let store = app.profiles
        VStack(alignment: .leading, spacing: dp(10)) {
            PaneTitle(text: L("settings_profiles"))
            ForEach(store.profiles) { profile in
                let parts: [String] = profile.locked ? [L("settings_locked"), profile.theme.displayName] : [profile.theme.displayName]
                let details: String = parts.joined(separator: " · ")
                ProfileRow(profile: profile, details: details) {
                    // Back from the editor comes back to this row.
                    app.settingsReturnTo = Self.profileRow(profile.id)
                    app.screen = .profileEditor(profileId: profile.id, fromSettings: true)
                }
                .focused($row, equals: Self.profileRow(profile.id))
            }
            VStack(alignment: .leading, spacing: 0) {
                // Add profile glides away when the sixth profile is made, and back when one goes; Switch profile
                // glides with it instead of jumping.
                Reveal(visible: store.profiles.count < maxProfiles) {
                    SettingRow(title: L("settings_add_profile")) {
                        app.settingsReturnTo = Self.addRow
                        app.screen = .profileEditor(profileId: nil, fromSettings: true)
                    }
                    .focused($row, equals: Self.addRow)
                    Spacer().frame(height: dp(10))
                }
                SettingRow(title: L("settings_switch_profile")) {
                    app.settingsReturnTo = Self.switchRow
                    app.whoFromSettings = true
                    app.screen = .whoIsWatching
                }
                .focused($row, equals: Self.switchRow)
            }
        }
        .task {
            // A profile deleted in the editor has no row to come back to: Add profile, else Switch profile, takes it.
            var keys: Set<String> = [Self.addRow, Self.switchRow]
            keys.formUnion(store.profiles.map { Self.profileRow($0.id) })
            if let back = app.settingsReturnTo, back.hasPrefix("profiles/"), !keys.contains(back) {
                app.settingsReturnTo = store.profiles.count < maxProfiles ? Self.addRow : Self.switchRow
            }
            await takeSettingsFocusBack(app, keys: keys, current: { row }, set: { row = $0 })
        }
    }
}

/// A profile in Settings: its name and colour, "Edit" and its picture on the right.
private struct ProfileRow: View {
    let profile: Profile
    let details: String
    let action: () -> Void

    var body: some View {
        FocusButton(action: action) { focused in
            HStack(spacing: dp(16)) {
                VStack(alignment: .leading, spacing: dp(3)) {
                    Text(profile.name).font(MoriviaText.rowTitle)
                    Text(details).font(MoriviaText.small).opacity(focused ? 0.75 : 0.62).lineLimit(1)
                }
                Spacer(minLength: dp(12))
                Text(L("settings_edit")).font(MoriviaText.small)
                    .foregroundStyle(focused ? MoriviaColors.inkDark : MoriviaColors.textSecondary)
                ProfileAvatar(theme: profile.theme, initial: profile.initial, size: dp(36), avatar: profile.avatar)
            }
            .foregroundStyle(focused ? MoriviaColors.inkDark : .white)
            .padding(.horizontal, dp(20))
            .padding(.vertical, dp(12))
            .frame(maxWidth: .infinity, minHeight: dp(56), alignment: .leading)
            .background(RoundedRectangle(cornerRadius: dp(14)).fill(focused ? Color.white : MoriviaColors.glassRest))
        }
    }
}

// MARK: - Appearance

private struct AppearancePane: View {
    @Environment(AppModel.self) private var app
    @State private var choosing = ""
    @State private var rememberLast = AppPrefs.rememberLastProfile

    var body: some View {
        if LockedScope.lockedOnly {
            // The locked-only app shows only "Start with last profile" here; the other rows stay in the code below.
            VStack(alignment: .leading, spacing: 0) {
                PaneTitle(text: L("settings_appearance"))
                rememberLastRow
            }
        } else {
            fullPane
        }
    }

    /// Start with last profile: each opening goes straight in as the profile used last, instead of Who's watching.
    private var rememberLastRow: some View {
        SettingToggle(title: L("app_remember_profile"), subtitle: L("app_remember_profile_sub"), checked: rememberLast) { on in
            rememberLast = on
            AppPrefs.changeRememberLastProfile(on)
        }
    }

    private var fullPane: some View {
        let settings = app.settings
        let active: MoriviaTheme = app.profiles.active?.theme ?? .original
        return VStack(alignment: .leading, spacing: 0) {
            PaneTitle(text: L("settings_appearance"))
            Text(L("appearance_theme")).font(MoriviaText.rowTitle).foregroundStyle(.white)
            Spacer().frame(height: dp(14))
            // Two rows of ten across the pane.
            let rows: [[MoriviaTheme]] = stride(from: 0, to: MoriviaTheme.allCases.count, by: themeRow).map { start in
                Array(MoriviaTheme.allCases[start..<min(start + themeRow, MoriviaTheme.allCases.count)])
            }
            VStack(alignment: .leading, spacing: dp(12)) {
                ForEach(rows.indices, id: \.self) { r in
                    HStack(spacing: dp(6)) {
                        ForEach(rows[r]) { t in
                            ThemeTile(theme: t, selected: t == active) { setTheme(t) }
                        }
                    }
                }
            }
            .focusSection()
            Spacer().frame(height: dp(24))
            VStack(spacing: dp(10)) {
                SettingToggle(title: L("appearance_black_background"), subtitle: L("appearance_black_background_sub"),
                              checked: settings.blackBackground) { settings.set("black_background", $0) }
                SettingToggle(title: L("appearance_black_cards"), subtitle: L("appearance_black_cards_sub"),
                              checked: settings.blackCards) { settings.set("black_cards", $0) }
                SettingToggle(title: L("appearance_large_text"), subtitle: L("appearance_large_text_sub"),
                              checked: settings.largeText) { settings.set("large_text", $0) }
                SettingRow(title: L("appearance_font"), subtitle: fontName(settings.appFont)) { choosing = "font" }
                SettingToggle(title: L("appearance_splash"), subtitle: L("appearance_splash_sub"), checked: app.startupSplash) { on in
                    app.startupSplash = on
                    UserDefaults.standard.set(on, forKey: AppPrefs.startupSplashKey)
                }
                rememberLastRow
                SettingRow(title: L("app_language"), subtitle: Strings.chosen.isEmpty ? L("app_language_device") : languageName(Strings.chosen)) {
                    choosing = "language"
                }
            }
        }
        .fullScreenCover(isPresented: Binding(get: { !choosing.isEmpty }, set: { if !$0 { choosing = "" } })) {
            chooser.presentationBackground(.clear)
        }
    }

    @ViewBuilder
    private var chooser: some View {
        if choosing == "font" {
            let keys: [String] = [ProfileSettings.fontMorivia, ProfileSettings.fontJakarta, ProfileSettings.fontDevice]
            ChoiceDialog(title: L("appearance_font"), choices: keys.map { Choice(id: $0, label: fontName($0)) },
                         selected: app.settings.appFont, onDismiss: { choosing = "" }) { picked in
                app.settings.set("app_font", picked)
                choosing = ""
            }
        } else {
            let names: [Choice] = Strings.tags.map { Choice(id: $0, label: languageName($0)) }
                .sorted { $0.label.compare($1.label, options: [], range: nil, locale: Self.rootLocale) == .orderedAscending }
            ChoiceDialog(title: L("app_language"), choices: [Choice(id: "", label: L("app_language_device"))] + names,
                         selected: Strings.chosen, onDismiss: { choosing = "" }) { picked in
                choosing = ""
                if picked != Strings.chosen {
                    Strings.choose(picked)
                    // Every text follows at once.
                    app.language = picked
                }
            }
        }
    }

    private func setTheme(_ theme: MoriviaTheme) {
        guard var profile = app.profiles.active else { return }
        profile.theme = theme
        app.profiles.update(profile)
        app.previewTheme = nil
        app.sync.profilesChanged()
    }

    private func fontName(_ key: String) -> String {
        switch key {
        case ProfileSettings.fontJakarta: return "Plus Jakarta Sans"
        case ProfileSettings.fontDevice: return L("appearance_font_device")
        default: return "Morivia"
        }
    }

    /// A language's own name, such as "Svenska".
    private func languageName(_ tag: String) -> String { Strings.name(tag) }

    /// Language names are sorted the same in every app language, as a root collator does.
    private static let rootLocale = Locale(identifier: "")
}

private let themeRow = 10

/// A theme colour: its dot and name, white in focus, with a ring on the one in use.
private struct ThemeTile: View {
    let theme: MoriviaTheme
    let selected: Bool
    let action: () -> Void
    @Environment(\.moriviaSurfaces) private var surfaces

    var body: some View {
        FocusButton(action: action) { focused in
            VStack(spacing: dp(8)) {
                Circle().fill(theme.swatch).frame(width: dp(36), height: dp(36))
                    .overlay(Circle().strokeBorder(focused && theme.isLight ? MoriviaColors.inkDark.opacity(0.25) : .clear, lineWidth: dp(1)))
                Text(theme.localName).font(MoriviaText.small).lineLimit(1)
                    .foregroundStyle(focused ? MoriviaColors.inkDark : MoriviaColors.textSecondary)
            }
            .padding(.vertical, dp(10))
            .frame(width: dp(70))
            .background(RoundedRectangle(cornerRadius: dp(16)).fill(focused ? Color.white : surfaces.cardRest))
            .overlay(RoundedRectangle(cornerRadius: dp(16)).strokeBorder(selected && !focused ? Color.white.opacity(0.6) : .clear, lineWidth: dp(2)))
            .animation(.easeOut(duration: focusDuration), value: focused)
        }
    }
}

// MARK: - About

private let licences: [(String, String)] = [
    ("Inter and Plus Jakarta Sans", "SIL Open Font License 1.1"),
    ("IntroDB, AniSkip and Anime-Skip", "introdb.app  ·  aniskip.com  ·  anime-skip.com"),
]

private struct AboutPane: View {
    var body: some View {
        let info = Bundle.main.infoDictionary ?? [:]
        let version: String = info["CFBundleShortVersionString"] as? String ?? ""
        let build: String = info["CFBundleVersion"] as? String ?? ""
        VStack(alignment: .leading, spacing: dp(10)) {
            PaneTitle(text: L("settings_about"))
            SettingRow(title: "Morivia", subtitle: L("about_built_appletv") + "  ·  " + L("settings_version", version, Int(build) ?? 0)) {}
            UpdateRows()
            PaneHeading(text: L("about_privacy"))
            Text(L("about_privacy_text")).font(MoriviaText.small).foregroundStyle(MoriviaColors.textSecondary)
            PaneHeading(text: L("about_licences"))
            // TMDB asks for this sentence wherever its data is used.
            Text("This product uses the TMDB API but is not endorsed or certified by TMDB.")
                .font(MoriviaText.small).foregroundStyle(MoriviaColors.textSecondary)
            ForEach(licences, id: \.0) { item in SettingRow(title: item.0, subtitle: item.1) {} }
        }
    }
}

/// Looking for a new version. tvOS cannot install one from here, so a newer build is only told about, with its notes.
private struct UpdateRows: View {
    @Environment(AppModel.self) private var app

    var body: some View {
        let state: UpdateState = app.updates.state
        let notes: String = notesOf(state)
        SettingRow(title: L("update_check"), subtitle: status(state)) { app.updates.check() }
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
        case .available(let release): return L("settings_version", release.version, Int(release.build) ?? 0)
        }
    }
}
