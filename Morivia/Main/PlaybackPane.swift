import SwiftUI

/// Every ISO 639-1 language, for the audio and subtitle language pickers.
let playbackLanguages: [String] = """
aa ab ae af ak am an ar as av ay az ba be bg bi bm bn bo br bs ca ce ch co cr cs cu cv cy da de dv dz ee el en eo es et \
eu fa ff fi fj fo fr fy ga gd gl gn gu gv ha he hi ho hr ht hu hy hz ia id ie ig ii ik io is it iu ja jv ka kg ki kj kk \
kl km kn ko kr ks ku kv kw ky la lb lg li ln lo lt lu lv mg mh mi mk ml mn mr ms mt my na nb nd ne ng nl nn no nr nv ny \
oc oj om or os pa pi pl ps pt qu rm rn ro ru rw sa sc sd se sg si sk sl sm sn so sq sr ss st su sv sw ta te tg th ti tk \
tl tn to tr ts tt tw ty ug uk ur uz ve vi vo wa wo xh yi yo za zh zu
""".split(separator: " ").map(String.init)

/// Ready-made rules for Smart match: a name and the pattern a source's name and details must contain.
let matchPresets: [(String, String)] = [
    ("4K", "2160p|\\b4k\\b|uhd"),
    ("1080p", "1080p"),
    ("WEB", "web[ .-]?(dl|rip)"),
    ("BluRay", "blu-?ray|bdrip|remux"),
    ("English", "\\b(eng|english)\\b"),
]

let upNextChoices: [String] = ["end", "p98", "p95", "s30", "m1", "m2", "m3"]

func upNextLabel(_ choice: String) -> String {
    switch choice {
    case "p98": return L("up_next_percent", 98)
    case "p95": return L("up_next_percent", 95)
    case "s30": return L("up_next_seconds", 30)
    case "m1": return L("up_next_minute")
    case "m2": return L("up_next_minutes", 2)
    case "m3": return L("up_next_minutes", 3)
    default: return L("up_next_end")
    }
}

private let customRule = "\u{0}custom"
private let textColors: [(String, String)] = [
    (ProfileSettings.subtitleWhite, "color_white"), (ProfileSettings.subtitleYellow, "color_yellow"),
    (ProfileSettings.subtitleCyan, "color_cyan"), (ProfileSettings.subtitleGreen, "color_green"), ("grey", "color_grey"),
]

/// Settings → Playback: how a source is chosen, the next episode, languages, skipping and how subtitles look.
/// The mpv settings and the sound options that depend on it come with the mpv engine (libmpv), the next player step.
struct PlaybackPane: View {
    @Environment(AppModel.self) private var app
    @State private var dialog = ""
    @State private var consent = false

    var body: some View {
        let s = app.settings
        VStack(alignment: .leading, spacing: dp(10)) {
            PaneTitle(text: L("settings_playback"))
            PaneHeading(text: L("playback_sources"))
            SettingRow(title: L("playback_autoplay"), subtitle: autoplayLabel(s.autoplay)) { dialog = "autoplay" }
            if s.autoplay == ProfileSettings.autoplayMatch {
                SettingRow(title: L("playback_rule"), subtitle: ruleLabel(s.autoplayRegex)) { dialog = "rule" }
            }
            if s.autoplay != ProfileSettings.autoplayManual {
                SettingRow(title: L("playback_wait"), subtitle: L("playback_seconds", s.sourceWaitSeconds)) { dialog = "wait" }
            }
            SettingToggle(title: L("playback_next_episode"), subtitle: L("playback_next_episode_sub"), checked: s.autoplayNext) {
                s.set("autoplay_next", $0)
            }
            if s.autoplayNext {
                SettingRow(title: L("up_next_when"), subtitle: upNextLabel(s.upNextAt)) { dialog = "upnext" }
            }
            SettingToggle(title: L("playback_p2p"), subtitle: L(app.debrid.resolving ? "playback_p2p_debrid" : "playback_p2p_sub"),
                          checked: s.p2pAllowed) { on in
                if on { consent = true } else { s.set("p2p_allowed", false) }
            }

            PaneHeading(text: L("playback_languages"))
            SettingRow(title: L("player_subtitles"), subtitle: languageLabel(s.subtitleLanguage)) { dialog = "subtitles" }
            KeyToggle(title: L("playback_addon_subtitles"), subtitle: L("playback_addon_subtitles_sub"),
                      key: "addon_subtitles_first", checked: s.addonSubtitlesFirst)
            KeyToggle(title: L("playback_subtitles_preferred"), subtitle: L("playback_subtitles_preferred_sub"),
                      key: "subtitles_preferred_only", checked: s.subtitlesPreferredOnly)
            SettingRow(title: L("player_audio"), subtitle: languageLabel(s.audioLanguage)) { dialog = "audio" }
            SettingRow(title: L("playback_subtitle_size"), subtitle: percent(s.subtitleSize)) { dialog = "size" }

            // The rest is for the Advanced experience.
            if !app.experience.essential {
            PaneHeading(text: L("playback_player_section"))
            KeyToggle(title: L("playback_skip_auto"), key: "skip_auto_intro", checked: s.skipIntroAuto)
            KeyToggle(title: L("playback_skip_recap_auto"), key: "skip_auto_recap", checked: s.skipRecapAuto)
            KeyToggle(title: L("playback_skip_credits_auto"), subtitle: L("playback_skip_credits_auto_sub"),
                      key: "skip_auto_credits", checked: s.skipCreditsAuto)
            KeyToggle(title: L("playback_external_skips"), subtitle: L("playback_external_skips_sub"),
                      key: "external_skip_times", checked: s.externalSkipTimes)
            KeyToggle(title: L("playback_frame_rate"), subtitle: L("playback_frame_rate_sub"), key: "match_frame_rate", checked: s.matchFrameRate)
            SettingRow(title: L("playback_still"),
                       subtitle: s.stillWatchingAfter == 0 ? L("player_off") : L("playback_still_after", s.stillWatchingAfter)) {
                let next: Int = s.stillWatchingAfter == 0 ? 3 : (s.stillWatchingAfter == 3 ? 5 : 0)
                s.set("still_watching", next)
            }

            PaneHeading(text: L("playback_subtitle_look"))
            KeyToggle(title: L("playback_forced"), subtitle: L("playback_forced_sub"), key: "forced_subtitles", checked: s.forcedSubtitles)
            KeyToggle(title: L("playback_hide_sdh"), subtitle: L("playback_hide_sdh_sub"), key: "hide_sdh", checked: s.hideSoundDescriptions)
            SubtitlePreview(settings: s)
            SettingRow(title: L("playback_subtitle_color"), subtitle: colorLabel(s.subtitleColor)) {
                let keys: [String] = textColors.map(\.0)
                let index: Int = keys.firstIndex(of: s.subtitleColor) ?? 0
                s.set("subtitle_color", keys[(index + 1) % keys.count])
            }
            KeyToggle(title: L("playback_subtitle_bold"), key: "subtitle_bold", checked: s.subtitleBold)
            KeyToggle(title: L("playback_subtitle_outline"), key: "subtitle_outline", checked: s.subtitleOutline)
            KeyToggle(title: L("playback_subtitle_background"), key: "subtitle_background", checked: s.subtitleBackground)
            SettingRow(title: L("playback_subtitle_position"), subtitle: L(["position_low", "position_middle", "position_high"][min(max(s.subtitleRaise, 0), 2)])) {
                s.set("subtitle_raise", (s.subtitleRaise + 1) % 3)
            }
            }
        }
        .fullScreenCover(isPresented: Binding(get: { !dialog.isEmpty }, set: { if !$0 { dialog = "" } })) {
            chooser.presentationBackground(.clear)
        }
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
    }

    @ViewBuilder
    private var chooser: some View {
        let s = app.settings
        let close = { dialog = "" }
        switch dialog {
        case "autoplay":
            ChoiceDialog(title: L("playback_autoplay"), choices: [
                Choice(id: ProfileSettings.autoplayManual, label: L("playback_autoplay_manual"), detail: L("playback_autoplay_manual_sub")),
                Choice(id: ProfileSettings.autoplayFirst, label: L("playback_autoplay_first"), detail: L("playback_autoplay_first_sub")),
                Choice(id: ProfileSettings.autoplayMatch, label: L("playback_autoplay_match"), detail: L("playback_autoplay_match_sub")),
            ], selected: s.autoplay, onDismiss: close) { picked in
                let regex: String = picked == ProfileSettings.autoplayMatch && s.autoplayRegex.isEmpty ? matchPresets[1].1 : s.autoplayRegex
                s.set("autoplay_regex", regex)
                s.set("autoplay", picked)
                close()
            }
        case "rule":
            let custom: String? = matchPresets.contains { $0.1 == s.autoplayRegex } ? nil : s.autoplayRegex
            ChoiceDialog(title: L("playback_rule"),
                         choices: matchPresets.map { Choice(id: $0.1, label: $0.0) } + [Choice(id: customRule, label: L("playback_rule_custom"), detail: custom)],
                         selected: custom == nil ? s.autoplayRegex : customRule, onDismiss: close) { picked in
                if picked == customRule {
                    dialog = "custom"
                } else {
                    s.set("autoplay_regex", picked)
                    s.set("autoplay", ProfileSettings.autoplayMatch)
                    close()
                }
            }
        case "custom":
            TextEntryDialog(title: L("playback_rule_custom"), hint: L("playback_rule_hint"), initial: s.autoplayRegex,
                            confirmLabel: L("playback_save"), onDismiss: close) { text in
                if (try? NSRegularExpression(pattern: text)) != nil {
                    s.set("autoplay_regex", text)
                    s.set("autoplay", ProfileSettings.autoplayMatch)
                }
                close()
            }
        case "wait":
            ChoiceDialog(title: L("playback_wait"), choices: [5, 10, 15, 20, 30].map { Choice(id: String($0), label: L("playback_seconds", $0)) },
                         selected: String(s.sourceWaitSeconds), onDismiss: close) { picked in
                s.set("source_wait", Int(picked) ?? 15)
                close()
            }
        case "upnext":
            ChoiceDialog(title: L("up_next_when"), choices: upNextChoices.map { Choice(id: $0, label: upNextLabel($0)) },
                         selected: s.upNextAt, onDismiss: close) { picked in
                s.set("up_next_at", picked)
                close()
            }
        case "subtitles":
            ChoiceDialog(title: L("player_subtitles"), choices: [
                Choice(id: ProfileSettings.languageAuto, label: L("playback_language_auto"), detail: L("playback_language_auto_sub")),
                Choice(id: ProfileSettings.languageOff, label: L("player_off")),
                Choice(id: ProfileSettings.languageDevice, label: L("playback_language_device")),
            ] + languageChoices(), selected: s.subtitleLanguage, onDismiss: close) { picked in
                s.set("subtitle_language", picked)
                close()
            }
        case "audio":
            ChoiceDialog(title: L("player_audio"), choices: [
                Choice(id: ProfileSettings.languageAuto, label: L("playback_language_auto"), detail: L("playback_language_auto_sub")),
                Choice(id: ProfileSettings.languageDevice, label: L("playback_language_device")),
            ] + languageChoices(), selected: s.audioLanguage, onDismiss: close) { picked in
                s.set("audio_language", picked)
                close()
            }
        default:
            ChoiceDialog(title: L("playback_subtitle_size"), choices: [75, 90, 100, 115, 130, 150].map { Choice(id: String($0), label: percent($0)) },
                         selected: String(s.subtitleSize), onDismiss: close) { picked in
                s.set("subtitle_size", Int(picked) ?? 100)
                close()
            }
        }
    }

    private func autoplayLabel(_ mode: String) -> String {
        switch mode {
        case ProfileSettings.autoplayFirst: return L("playback_autoplay_first")
        case ProfileSettings.autoplayMatch: return L("playback_autoplay_match")
        default: return L("playback_autoplay_manual")
        }
    }

    private func ruleLabel(_ regex: String) -> String {
        if let preset = matchPresets.first(where: { $0.1 == regex }) { return preset.0 }
        return regex.isEmpty ? "—" : regex
    }

    private func languageLabel(_ code: String) -> String {
        switch code {
        case ProfileSettings.languageAuto: return L("playback_language_auto")
        case ProfileSettings.languageOff: return L("player_off")
        case ProfileSettings.languageDevice: return L("playback_language_device")
        default: return Languages.name(code, unknown: L("player_unknown_language"))
        }
    }

    /// The languages named in the app's language, in its alphabetical order.
    private func languageChoices() -> [Choice] {
        let unknown: String = L("player_unknown_language")
        let choices: [Choice] = playbackLanguages.map { Choice(id: $0, label: Languages.name($0, unknown: unknown)) }
        return choices.sorted { $0.label.compare($1.label, locale: Strings.locale) == .orderedAscending }
    }

    private func colorLabel(_ key: String) -> String {
        L(textColors.first { $0.0 == key }?.1 ?? "color_white")
    }

    private func percent(_ value: Int) -> String {
        let format = NumberFormatter()
        format.numberStyle = .percent
        format.locale = Strings.locale
        return format.string(from: NSNumber(value: Double(value) / 100)) ?? "\(value) %"
    }
}

/// A line of subtitle over a picture, as the subtitles will look in the player.
private struct SubtitlePreview: View {
    let settings: ProfileSettings

    var body: some View {
        ZStack(alignment: .bottom) {
            LinearGradient(colors: [Color(hex: 0x2B4A63), Color(hex: 0xB08A62), Color(hex: 0x1B1F2A)], startPoint: .topLeading, endPoint: .bottomTrailing)
            SubtitleWords(text: L("subtitle_preview"), scale: CGFloat(settings.subtitleSize) / 100, style: settings.subtitleStyle,
                          color: settings.subtitleColor, bold: settings.subtitleBold,
                          outline: settings.subtitleOutline, background: settings.subtitleBackground)
                .padding(.bottom, dp(CGFloat(14 + settings.subtitleRaise * 20)))
        }
        .frame(maxWidth: .infinity)
        .frame(height: dp(120))
        .clipShape(RoundedRectangle(cornerRadius: dp(16)))
    }
}
