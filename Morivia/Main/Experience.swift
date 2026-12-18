import SwiftUI
import Observation

/// How much of Settings is shown on this TV. Switching only hides or shows pages; no value changes. The port of
/// Android's `ExperienceStore`, in the same named set so the account keeps both apps in step.
@MainActor @Observable
final class ExperienceStore {
    static let essentialMode = "essential"
    static let advancedMode = "advanced"

    @ObservationIgnored private let prefs = Prefs.named("morivia_experience")

    /// Nil until the viewer has chosen.
    private(set) var mode: String?

    init() { mode = prefs.string("mode") }

    var essential: Bool { mode == Self.essentialMode }

    /// Takes the choice again after the account changed it.
    func reload() { mode = prefs.string("mode") }

    func choose(_ value: String) {
        mode = value
        prefs.put("mode", value)
    }
}

/// Settings → Experience: Essential or Advanced.
struct ExperiencePane: View {
    @Environment(AppModel.self) private var app

    var body: some View {
        let store: ExperienceStore = app.experience
        VStack(alignment: .leading, spacing: dp(10)) {
            PaneTitle(text: L("settings_experience"))
            Text(L("experience_pane_intro")).font(MoriviaText.small).foregroundStyle(MoriviaColors.textSecondary)
            Spacer().frame(height: dp(4))
            SettingRow(title: L("experience_essential"), subtitle: L("experience_essential_sub"), symbol: store.essential ? "checkmark" : nil) {
                store.choose(ExperienceStore.essentialMode)
            }
            SettingRow(title: L("experience_advanced"), subtitle: L("experience_advanced_sub"), symbol: store.essential ? nil : "checkmark") {
                store.choose(ExperienceStore.advancedMode)
            }
        }
    }
}

/// Shown once, before Home, until an experience is chosen. Essential continues with a short setup.
struct ExperienceSetup: View {
    @Environment(AppModel.self) private var app
    @State private var step = 0
    @State private var consent = false
    @State private var choosing: Bool?
    @FocusState private var focus: String?

    var body: some View {
        ScrollView(.vertical) {
            VStack(spacing: 0) {
                switch step {
                case 0: chooseStep
                case 1: playbackStep
                case 2: languageStep
                default: addonStep
                }
            }
            .padding(.horizontal, dp(48))
            .padding(.vertical, dp(40))
            .frame(maxWidth: .infinity, minHeight: dp(540))
            .id(step)
            .transition(.opacity)
        }
        .animation(.easeOut(duration: railMotion), value: step)
        .onExitCommand(perform: step > 0 ? { step -= 1 } : nil)
        .onChange(of: step) { _, _ in focus = "first" }
        .onAppear { focus = "first" }
        .fullScreenCover(isPresented: $consent) {
            MoriviaDialog(onDismiss: { consent = false }) {
                Text(L("p2p_title")).font(MoriviaText.title).foregroundStyle(.white)
                Text(L("p2p_body")).font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary)
                HStack(spacing: dp(12)) {
                    CapsuleButton(L("p2p_not_now"), primary: true) { consent = false }
                    CapsuleButton(L("p2p_allow")) {
                        consent = false
                        app.settings.set("p2p_allowed", true)
                    }
                }
            }
            .presentationBackground(.clear)
        }
        .fullScreenCover(isPresented: Binding(get: { choosing != nil }, set: { if !$0 { choosing = nil } })) {
            languageChooser.presentationBackground(.clear)
        }
    }

    private func heading(_ title: String, _ subtitle: String) -> some View {
        VStack(spacing: dp(8)) {
            Text(title).font(MoriviaText.display).foregroundStyle(.white).multilineTextAlignment(.center)
            Text(subtitle).font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary).multilineTextAlignment(.center)
        }
        .padding(.bottom, dp(28))
    }

    private var chooseStep: some View {
        VStack(spacing: 0) {
            heading(L("experience_title"), L("experience_subtitle"))
            HStack(spacing: dp(24)) {
                ChoiceCard(title: L("experience_essential"), text: L("experience_essential_sub")) { step = 1 }
                    .focused($focus, equals: "first")
                ChoiceCard(title: L("experience_advanced"), text: L("experience_advanced_sub")) {
                    app.experience.choose(ExperienceStore.advancedMode)
                }
            }
            .focusSection()
        }
    }

    private var playbackStep: some View {
        let s = app.settings
        let manual: Bool = s.autoplay == ProfileSettings.autoplayManual
        return VStack(spacing: 0) {
            heading(L("setup_playback_title"), L("setup_playback_sub"))
            VStack(spacing: dp(10)) {
                SettingRow(title: L("playback_autoplay"), subtitle: L(manual ? "playback_autoplay_manual" : "playback_autoplay_first")) {
                    s.set("autoplay", manual ? ProfileSettings.autoplayFirst : ProfileSettings.autoplayManual)
                }
                .focused($focus, equals: "first")
                SettingToggle(title: L("playback_next_episode"), checked: s.autoplayNext) { s.set("autoplay_next", $0) }
                SettingToggle(title: L("playback_p2p"), subtitle: L("playback_p2p_sub"), checked: s.p2pAllowed) { on in
                    if on { consent = true } else { s.set("p2p_allowed", false) }
                }
            }
            .frame(width: dp(560))
            .focusSection()
            CapsuleButton(L("setup_continue"), primary: true) { step = 2 }
                .padding(.top, dp(24))
        }
    }

    private var languageStep: some View {
        let s = app.settings
        return VStack(spacing: 0) {
            heading(L("setup_language_title"), L("setup_language_sub"))
            VStack(spacing: dp(10)) {
                SettingRow(title: L("player_subtitles"), subtitle: languageName(s.subtitleLanguage)) { choosing = true }
                    .focused($focus, equals: "first")
                SettingRow(title: L("player_audio"), subtitle: languageName(s.audioLanguage)) { choosing = false }
            }
            .frame(width: dp(560))
            .frame(minHeight: dp(140), alignment: .top)
            .focusSection()
            CapsuleButton(L("setup_continue"), primary: true) { step = 3 }
                .padding(.top, dp(24))
        }
    }

    private var addonStep: some View {
        VStack(spacing: 0) {
            heading(L("setup_addon_title"), L("setup_addon_sub"))
            HStack(spacing: dp(12)) {
                CapsuleButton(L("setup_addon_open"), primary: true) {
                    app.settingsSection = SettingsSection.content.rawValue
                    app.mainTab = .settings
                    finish()
                }
                .focused($focus, equals: "first")
                CapsuleButton(L("setup_addon_later")) { finish() }
            }
        }
    }

    @ViewBuilder
    private var languageChooser: some View {
        let s = app.settings
        if let subtitles = choosing {
            let fixed: [String] = subtitles
                ? [ProfileSettings.languageAuto, ProfileSettings.languageOff, ProfileSettings.languageDevice]
                : [ProfileSettings.languageAuto, ProfileSettings.languageDevice]
            let choices: [Choice] = fixed.map { Choice(id: $0, label: languageName($0)) }
                + playbackLanguages.map { Choice(id: $0, label: languageName($0)) }
            ChoiceDialog(title: L(subtitles ? "player_subtitles" : "player_audio"), choices: choices,
                         selected: subtitles ? s.subtitleLanguage : s.audioLanguage, onDismiss: { choosing = nil }) { picked in
                s.set(subtitles ? "subtitle_language" : "audio_language", picked)
                choosing = nil
            }
        }
    }

    private func languageName(_ code: String) -> String {
        switch code {
        case ProfileSettings.languageAuto: return L("playback_language_auto")
        case ProfileSettings.languageOff: return L("player_off")
        case ProfileSettings.languageDevice: return L("playback_language_device")
        default: return Languages.name(code, unknown: L("player_unknown_language"))
        }
    }

    private func finish() { app.experience.choose(ExperienceStore.essentialMode) }
}

/// A large card for one of the two experiences.
private struct ChoiceCard: View {
    let title: String
    let text: String
    let action: () -> Void

    var body: some View {
        FocusButton(action: action) { focused in
            let shape = RoundedRectangle(cornerRadius: dp(20))
            VStack(alignment: .leading, spacing: dp(10)) {
                Text(title).font(MoriviaText.title).foregroundStyle(.white)
                Text(text).font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary)
            }
            .padding(dp(24))
            .frame(width: dp(300), height: dp(190), alignment: .leading)
            .background(shape.fill(focused ? MoriviaColors.glassFocus : MoriviaColors.glassButton))
            .overlay(shape.stroke(focused ? Color.white : Color.clear, lineWidth: dp(2)))
        }
    }
}
