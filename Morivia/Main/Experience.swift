import SwiftUI
import Observation

/// How much of Settings is shown on this TV. Switching only hides or shows pages; no value changes. The port of
/// The `ExperienceStore`, in the same named set so the account keeps both apps in step.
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

/**
 * Shown once, before Home, until an experience is chosen: only Essential or Advanced, as Nuvio TV asks (Android build
 * 376). Either choice goes on to Home. Playback and languages keep their defaults (show the source list, next episode
 * on, torrents off, English subtitles and sound) and are changed in Settings > Playback.
 */
struct ExperienceSetup: View {
    @Environment(AppModel.self) private var app
    @FocusState private var focus: String?

    var body: some View {
        ScrollView(.vertical) {
            VStack(spacing: 0) {
                chooseStep
            }
            .padding(.horizontal, dp(48))
            .padding(.vertical, dp(40))
            .frame(maxWidth: .infinity, minHeight: dp(540))
        }
        .onAppear { focus = "first" }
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
                ChoiceCard(title: L("experience_essential"), text: L("experience_essential_sub")) {
                    app.experience.choose(ExperienceStore.essentialMode)
                }
                .focused($focus, equals: "first")
                ChoiceCard(title: L("experience_advanced"), text: L("experience_advanced_sub")) {
                    app.experience.choose(ExperienceStore.advancedMode)
                }
            }
            .focusSection()
        }
    }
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
