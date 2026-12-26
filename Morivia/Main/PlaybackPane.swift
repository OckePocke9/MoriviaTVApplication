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
private let edgeColors: [(String, String)] = [("black", "color_black"), ("grey", "color_grey"), ("white", "color_white")]
private let backColors: [(String, String)] = [("black", "color_black"), ("grey", "color_grey"), ("blue", "color_blue")]
private let subtitleFonts: [(String, String)] = [
    (SubtitleStyle.fontApp, "subtitle_font_app"), (SubtitleStyle.fontSerif, "subtitle_font_serif"), (SubtitleStyle.fontMono, "subtitle_font_mono"),
]
private let outlineWidths: [(Int, String)] = [(1, "subtitle_thin"), (2, "player_normal"), (3, "subtitle_thick")]

private let aheadLevels: [Int] = [BufferChoices.standardAhead, 120, 240, 600]
private let startLevels: [Int] = [0, 1000, 2500, 5000, 10_000]
private let memoryLevels: [Int] = [0, 64, 128, 256]
private let diskLevels: [Int] = [0, 256, 512, 1024, 2048]
private let connectionLevels: [Int] = [1, 2, 3, 4]
private let chunkLevels: [Int] = [4, 8, 16, 32]
private let centerLevels: [Int] = [-6, -3, 0, 3]
private let lfeLevels: [Int] = [ProfileSettings.lfeOff, -10, -3, 0]
private let mpvDecodings: [String] = [ProfileSettings.mpvAuto, ProfileSettings.mpvDirect, ProfileSettings.mpvOff]
private let dolbyModes: [String] = [
    ProfileSettings.dolbyAuto, ProfileSettings.dolbyBase, ProfileSettings.dolbyConvert, ProfileSettings.dolbyPass, ProfileSettings.dolbyStrip,
]

/// The value after [current] in [values], round again after the last one.
private func after<T: Equatable>(_ values: [T], _ current: T) -> T {
    let index: Int = values.firstIndex(of: current) ?? -1
    return values[(index + 1) % values.count]
}

private func decibels(_ db: Int) -> String { db > 0 ? "+\(db) dB" : "\(db) dB" }

/// The languages something can be spoken or written in, by their names in the app's language.
@MainActor
func spokenLanguageChoices() -> [Choice] {
    let unknown: String = L("player_unknown_language")
    let choices: [Choice] = playbackLanguages.map { Choice(id: $0, label: Languages.name($0, unknown: unknown)) }
    return choices.sorted { $0.label.compare($1.label, locale: Strings.locale) == .orderedAscending }
}

/// Settings → Playback: how a source is chosen, which player opens it, languages, the player's extras, buffers,
/// picture, sound and how subtitles look. The same as `PlaybackPane`, `AutoplayRules`, `BufferRows`
/// and `SubtitleStyleRows`, with the same rows, order and keys.
struct PlaybackPane: View {
    @Environment(AppModel.self) private var app
    @State private var dialog = ""
    @State private var consent = false

    var body: some View {
        let s = app.settings
        let essential: Bool = app.experience.essential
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
            if !essential {
                autoplayRules
                SettingRow(title: L("playback_player"), subtitle: playerLabel(s.playerChoice)) { dialog = "player" }
                SettingRow(title: L("playback_anime_player"), subtitle: animeLabel(s.animePlayer)) { dialog = "anime" }
                KeyToggle(title: L("playback_mpv_on_fail"), subtitle: L("playback_mpv_on_fail_sub"), key: "mpv_on_fail", checked: s.mpvOnFail)
            }
            KeyToggle(title: L("playback_next_episode"), subtitle: L("playback_next_episode_sub"), key: "autoplay_next", checked: s.autoplayNext)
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
            if !essential {
                SettingRow(title: L("playback_second_subtitles"), subtitle: languageLabel(s.secondSubtitleLanguage)) { dialog = "second" }
            }
            SettingRow(title: L("player_audio"), subtitle: languageLabel(s.audioLanguage)) { dialog = "audio" }
            SettingRow(title: L("playback_subtitle_size"), subtitle: percent(s.subtitleSize)) { dialog = "size" }

            // The rest is for the Advanced experience.
            if !essential {
                playerSection
                PaneHeading(text: L("buffer_title"))
                bufferRows
                pictureSection
                soundSection
                subtitleSection
                subtitleStyleRows
            }
        }
        .overDialog(dialog.isEmpty ? nil : dialog) { _ in
            chooser
        }
        .overDialog(when: consent) {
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
        }
    }

    // MARK: Sections

    /// How autoplay behaves once it is on, and what happens between episodes.
    @ViewBuilder
    private var autoplayRules: some View {
        let s = app.settings
        let rules: SourceRules = s.rules
        if s.autoplay != ProfileSettings.autoplayManual {
            SettingRow(title: L("rules_scope"), subtitle: scopeLabel(rules.scope)) { dialog = "scope" }
            if rules.scope == SourceRules.scopeChosen {
                SettingRow(title: L("rules_allowed"), subtitle: allowedLabel(rules.allowed)) { dialog = "allowed" }
            }
            SettingRow(title: L("rules_tries"), subtitle: String(rules.tries)) { dialog = "tries" }
            SettingRow(title: L("rules_start_time"), subtitle: L("playback_seconds", rules.startSeconds)) { dialog = "start" }
        }
        SettingToggle(title: L("rules_reuse"), subtitle: L("rules_reuse_sub"), checked: rules.reuseLast) { on in
            var r: SourceRules = s.rules
            r.reuseLast = on
            s.changeRules(r)
        }
        if rules.reuseLast {
            SettingRow(title: L("rules_keep"), subtitle: keepLabel(rules.reuseHours)) { dialog = "keep" }
        }
        SettingToggle(title: L("rules_binge"), subtitle: L("rules_binge_sub"), checked: rules.binge) { on in
            var r: SourceRules = s.rules
            r.binge = on
            s.changeRules(r)
        }
        SettingToggle(title: L("rules_preload"), subtitle: L("rules_preload_sub"), checked: rules.preloadNext) { on in
            var r: SourceRules = s.rules
            r.preloadNext = on
            s.changeRules(r)
        }
    }

    @ViewBuilder
    private var playerSection: some View {
        let s = app.settings
        PaneHeading(text: L("playback_player_section"))
        KeyToggle(title: L("playback_skip_auto"), key: "skip_auto_intro", checked: s.skipIntroAuto)
        KeyToggle(title: L("playback_skip_recap_auto"), key: "skip_auto_recap", checked: s.skipRecapAuto)
        KeyToggle(title: L("playback_skip_credits_auto"), subtitle: L("playback_skip_credits_auto_sub"),
                  key: "skip_auto_credits", checked: s.skipCreditsAuto)
        KeyToggle(title: L("playback_external_skips"), subtitle: L("playback_external_skips_sub"),
                  key: "external_skip_times", checked: s.externalSkipTimes)
        SettingRow(title: L("playback_boost"), subtitle: boostLabel(s.volumeBoost)) {
            let next: Int = s.volumeBoost >= 9 ? 0 : s.volumeBoost + 3
            s.set("volume_boost", next)
        }
        SettingRow(title: L("playback_still"), subtitle: stillLabel(s.stillWatchingAfter)) {
            let next: Int = s.stillWatchingAfter == 0 ? 3 : (s.stillWatchingAfter == 3 ? 5 : 0)
            s.set("still_watching", next)
        }
        SettingRow(title: L("playback_mpv_decoding"), subtitle: mpvDecodingLabel(s.mpvDecoding)) {
            s.set("mpv_decoding", after(mpvDecodings, s.mpvDecoding))
        }
    }

    /// The rows under "Buffers and network".
    @ViewBuilder
    private var bufferRows: some View {
        let s = app.settings
        let b: BufferChoices = s.buffer
        SettingRow(title: L("buffer_ahead"), subtitle: aheadLabel(b.aheadSeconds)) {
            var n: BufferChoices = b
            n.aheadSeconds = after(aheadLevels, b.aheadSeconds)
            s.changeBuffer(n)
        }
        SettingRow(title: L("buffer_start"), subtitle: startLabel(b.startMs)) {
            var n: BufferChoices = b
            n.startMs = after(startLevels, b.startMs)
            s.changeBuffer(n)
        }
        SettingRow(title: L("buffer_memory"), subtitle: b.memoryMb == 0 ? L("playback_language_auto") : "\(b.memoryMb) MB") {
            var n: BufferChoices = b
            n.memoryMb = after(memoryLevels, b.memoryMb)
            s.changeBuffer(n)
        }
        SettingRow(title: L("buffer_disk_ahead"), subtitle: b.diskMb == 0 ? L("player_off") : "\(b.diskMb) MB") {
            var n: BufferChoices = b
            n.diskMb = after(diskLevels, b.diskMb)
            s.changeBuffer(n)
        }
        SettingRow(title: L("buffer_connections"), subtitle: String(b.connections)) {
            var n: BufferChoices = b
            n.connections = after(connectionLevels, b.connections)
            s.changeBuffer(n)
        }
        if b.connections > 1 {
            SettingRow(title: L("buffer_chunk"), subtitle: "\(b.chunkMb) MB") {
                var n: BufferChoices = b
                n.chunkMb = after(chunkLevels, b.chunkMb)
                s.changeBuffer(n)
            }
        }
        KeyToggle(title: L("playback_tunneling"), subtitle: L("playback_tunneling_sub"), key: "tunneling", checked: s.tunneling)
        SettingRow(title: L("buffer_reset")) { s.changeBuffer(BufferChoices()) }
    }

    @ViewBuilder
    private var pictureSection: some View {
        let s = app.settings
        PaneHeading(text: L("playback_picture"))
        KeyToggle(title: L("playback_resolution"), subtitle: L("playback_resolution_sub"), key: "match_resolution", checked: s.matchResolution)
        SettingRow(title: L("playback_dolby"), subtitle: dolbyLabel(s.dolbyVision)) { dialog = "dolby" }
        KeyToggle(title: L("playback_dolby_5"), subtitle: L("playback_dolby_5_sub"), key: "dv5_convert", checked: s.convertProfile5)
        KeyToggle(title: L("playback_hdr10_plus"), subtitle: L("playback_hdr10_plus_sub"), key: "drop_hdr10_plus", checked: s.dropHdr10Plus)
        KeyToggle(title: L("playback_dim_hdr"), subtitle: L("playback_dim_hdr_sub"), key: "dim_hdr_controls", checked: s.dimControlsOnHdr)
    }

    @ViewBuilder
    private var soundSection: some View {
        let s = app.settings
        PaneHeading(text: L("playback_sound"))
        SettingToggle(title: L("playback_delay_per_output"), subtitle: L("playback_delay_per_output_sub"), checked: s.delayPerOutput) { on in
            s.changeDelayPerOutput(on)
        }
        SettingRow(title: L("playback_decoders"), subtitle: decoderLabel(s.audioDecoders)) { dialog = "decoders" }
        SettingRow(title: L("playback_channels"), subtitle: channelLabel(s.maxAudioChannels)) { dialog = "channels" }
        if !s.downmix {
            KeyToggle(title: L("playback_passthrough"), subtitle: L("playback_passthrough_sub"), key: "dolby_passthrough", checked: s.passthrough)
        }
        KeyToggle(title: L("playback_downmix"), subtitle: L("playback_downmix_sub"), key: "downmix", checked: s.downmix)
        if s.downmix {
            SettingRow(title: L("playback_center"), subtitle: decibels(s.centerLevel)) {
                s.set("mix_center", after(centerLevels, s.centerLevel))
            }
            SettingRow(title: L("playback_lfe"), subtitle: lfeLabel(s.lfeLevel)) {
                s.set("mix_lfe", after(lfeLevels, s.lfeLevel))
            }
            KeyToggle(title: L("playback_keep_volume"), subtitle: L("playback_keep_volume_sub"), key: "mix_keep_volume", checked: s.keepMixVolume)
        }
    }

    @ViewBuilder
    private var subtitleSection: some View {
        let s = app.settings
        PaneHeading(text: L("playback_subtitle_look"))
        KeyToggle(title: L("playback_forced"), subtitle: L("playback_forced_sub"), key: "forced_subtitles", checked: s.forcedSubtitles)
        KeyToggle(title: L("playback_only_preferred"), subtitle: L("playback_only_preferred_sub"),
                  key: "only_preferred_subtitles", checked: s.onlyPreferredSubtitles)
        KeyToggle(title: L("playback_hide_sdh"), subtitle: L("playback_hide_sdh_sub"), key: "hide_sdh", checked: s.hideSoundDescriptions)
        KeyToggle(title: L("playback_ass_styles"), subtitle: L("playback_ass_styles_sub"), key: "ass_styles", checked: s.assStyles)
        KeyToggle(title: L("playback_auto_sync"), subtitle: L("playback_auto_sync_sub"), key: "auto_sync_subtitles", checked: s.autoSyncSubtitles)
        if s.assStyles {
            KeyToggle(title: L("playback_ass_into_video"), subtitle: L("playback_ass_into_video_sub"), key: "ass_into_video", checked: s.assIntoVideo)
        }
    }

    /// The rows under "Subtitle style", with a picture of the result above them.
    @ViewBuilder
    private var subtitleStyleRows: some View {
        let s = app.settings
        let style: SubtitleStyle = s.subtitleStyle
        SubtitlePreview(settings: s)
        let own: String? = SubtitleFont.shared.name
        let fonts = own == nil ? subtitleFonts : subtitleFonts + [(SubtitleStyle.fontOwn, "subtitle_font_own")]
        SettingRow(title: L("subtitle_font"), subtitle: named(fonts, style.font)) {
            var n: SubtitleStyle = style
            n.font = nextKey(fonts, style.font)
            s.changeSubtitleStyle(n)
        }
        SettingRow(title: L("subtitle_font_phone"), subtitle: own ?? L("subtitle_font_none")) { dialog = "font" }
        SettingRow(title: L("playback_subtitle_color"), subtitle: named(textColors, s.subtitleColor)) {
            s.set("subtitle_color", nextKey(textColors, s.subtitleColor))
        }
        SettingRow(title: L("subtitle_text_opacity"), subtitle: "\(style.textAlpha) %") {
            var n: SubtitleStyle = style
            n.textAlpha = after([100, 85, 70, 55], style.textAlpha)
            s.changeSubtitleStyle(n)
        }
        KeyToggle(title: L("playback_subtitle_bold"), key: "subtitle_bold", checked: s.subtitleBold)
        KeyToggle(title: L("playback_subtitle_outline"), key: "subtitle_outline", checked: s.subtitleOutline)
        if s.subtitleOutline {
            SettingRow(title: L("subtitle_outline_color"), subtitle: named(edgeColors, style.outlineColor)) {
                var n: SubtitleStyle = style
                n.outlineColor = nextKey(edgeColors, style.outlineColor)
                s.changeSubtitleStyle(n)
            }
            SettingRow(title: L("subtitle_outline_width"), subtitle: widthLabel(style.outlineWidth)) {
                var n: SubtitleStyle = style
                let widths: [Int] = outlineWidths.map { $0.0 }
                n.outlineWidth = after(widths, style.outlineWidth)
                s.changeSubtitleStyle(n)
            }
        }
        KeyToggle(title: L("playback_subtitle_background"), key: "subtitle_background", checked: s.subtitleBackground)
        if s.subtitleBackground {
            SettingRow(title: L("subtitle_back_color"), subtitle: named(backColors, style.backColor)) {
                var n: SubtitleStyle = style
                n.backColor = nextKey(backColors, style.backColor)
                s.changeSubtitleStyle(n)
            }
            SettingRow(title: L("subtitle_back_opacity"), subtitle: "\(style.backAlpha) %") {
                var n: SubtitleStyle = style
                n.backAlpha = after([35, 50, 65, 80, 100], style.backAlpha)
                s.changeSubtitleStyle(n)
            }
            SettingRow(title: L("subtitle_corners"), subtitle: style.corner == 0 ? L("player_off") : "\(style.corner) dp") {
                var n: SubtitleStyle = style
                n.corner = after([0, 4, 8, 14], style.corner)
                s.changeSubtitleStyle(n)
            }
        }
        SettingToggle(title: L("subtitle_shadow"), checked: style.shadow) { on in
            var n: SubtitleStyle = s.subtitleStyle
            n.shadow = on
            s.changeSubtitleStyle(n)
        }
        SettingRow(title: L("playback_subtitle_position"), subtitle: positionLabel(s.subtitleRaise)) {
            s.set("subtitle_raise", (s.subtitleRaise + 1) % 3)
        }
        SettingRow(title: L("subtitle_hdr_color"), subtitle: named(hdrColors, style.hdrColor)) {
            var n: SubtitleStyle = style
            n.hdrColor = nextKey(hdrColors, style.hdrColor)
            s.changeSubtitleStyle(n)
        }
        SettingRow(title: L("subtitle_hdr_brightness"), subtitle: "\(style.hdrBrightness) %") {
            var n: SubtitleStyle = style
            n.hdrBrightness = after([100, 80, 65, 50], style.hdrBrightness)
            s.changeSubtitleStyle(n)
        }
        SettingRow(title: L("subtitle_reset")) { s.resetSubtitleStyle() }
    }

    // MARK: Dialogs

    private func chooseFont(_ font: String) {
        var style: SubtitleStyle = app.settings.subtitleStyle
        style.font = font
        app.settings.changeSubtitleStyle(style)
    }

    @ViewBuilder
    private var chooser: some View {
        let s = app.settings
        let close: () -> Void = { dialog = "" }
        switch dialog {
        case "font":
            FontFromPhone(onKept: {
                close()
                chooseFont(SubtitleStyle.fontOwn)
                app.showNotice("phone_font_done")
            }, onRemove: {
                close()
                SubtitleFont.shared.remove()
                if s.subtitleStyle.font == SubtitleStyle.fontOwn { chooseFont(SubtitleStyle.fontApp) }
            }, onDismiss: close)
        case "autoplay":
            ChoiceDialog(title: L("playback_autoplay"), choices: [
                Choice(id: ProfileSettings.autoplayManual, label: L("playback_autoplay_manual"), detail: L("playback_autoplay_manual_sub")),
                Choice(id: ProfileSettings.autoplayFirst, label: L("playback_autoplay_first"), detail: L("playback_autoplay_first_sub")),
                Choice(id: ProfileSettings.autoplayMatch, label: L("playback_autoplay_match"), detail: L("playback_autoplay_match_sub")),
            ], selected: s.autoplay, onDismiss: close) { picked in
                let blank: Bool = s.autoplayRegex.trimmed.isEmpty
                let regex: String = picked == ProfileSettings.autoplayMatch && blank ? matchPresets[1].1 : s.autoplayRegex
                s.changeAutoplay(picked, regex)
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
                    s.changeAutoplay(ProfileSettings.autoplayMatch, picked)
                    close()
                }
            }
        case "custom":
            TextEntryDialog(title: L("playback_rule_custom"), hint: L("playback_rule_hint"), initial: s.autoplayRegex,
                            confirmLabel: L("playback_save"), onDismiss: close) { text in
                let pattern: String = text.trimmed
                if !pattern.isEmpty && (try? NSRegularExpression(pattern: text)) != nil {
                    s.changeAutoplay(ProfileSettings.autoplayMatch, pattern)
                }
                close()
            }
        case "wait":
            ChoiceDialog(title: L("playback_wait"), choices: [5, 10, 15, 20, 30].map { Choice(id: String($0), label: L("playback_seconds", $0)) },
                         selected: String(s.sourceWaitSeconds), onDismiss: close) { picked in
                s.set("source_wait", Int(picked) ?? 15)
                close()
            }
        case "player":
            ChoiceDialog(title: L("playback_player"), choices: [
                Choice(id: ProfileSettings.playerInternal, label: L("playback_player_internal")),
                Choice(id: ProfileSettings.playerMpv, label: L("playback_player_mpv")),
            ] + ExternalPlayers.lasting + [
                Choice(id: ProfileSettings.playerAsk, label: L("playback_player_ask")),
            ], selected: s.playerChoice, onDismiss: close) { picked in
                s.set(ProfileSettings.playerKey, picked)
                close()
            }
        case "anime":
            ChoiceDialog(title: L("playback_anime_player"), choices: [
                Choice(id: ProfileSettings.animePlayerSame, label: L("playback_player_same")),
                Choice(id: ProfileSettings.playerInternal, label: L("playback_player_internal")),
                Choice(id: ProfileSettings.playerMpv, label: L("playback_player_mpv")),
            ], selected: s.animePlayer, onDismiss: close) { picked in
                s.set(ProfileSettings.animePlayerKey, picked)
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
            ] + spokenLanguageChoices(), selected: s.subtitleLanguage, onDismiss: close) { picked in
                s.set("subtitle_language", picked)
                close()
            }
        case "second":
            ChoiceDialog(title: L("playback_second_subtitles"), choices: [
                Choice(id: ProfileSettings.languageOff, label: L("player_off")),
                Choice(id: ProfileSettings.languageDevice, label: L("playback_language_device")),
            ] + spokenLanguageChoices(), selected: s.secondSubtitleLanguage, onDismiss: close) { picked in
                s.set("subtitle_language_2", picked)
                close()
            }
        case "audio":
            ChoiceDialog(title: L("player_audio"), choices: [
                Choice(id: ProfileSettings.languageAuto, label: L("playback_language_auto"), detail: L("playback_language_auto_sub")),
                Choice(id: ProfileSettings.languageDevice, label: L("playback_language_device")),
            ] + spokenLanguageChoices(), selected: s.audioLanguage, onDismiss: close) { picked in
                s.set("audio_language", picked)
                close()
            }
        case "decoders":
            ChoiceDialog(title: L("playback_decoders"), choices: decoderChoices(), selected: s.audioDecoders, onDismiss: close) { picked in
                s.set("audio_decoders", picked)
                close()
            }
        case "dolby":
            ChoiceDialog(title: L("playback_dolby"), choices: dolbyModes.map { Choice(id: $0, label: dolbyLabel($0)) },
                         selected: s.dolbyVision, onDismiss: close) { picked in
                s.set("dolby_vision", picked)
                close()
            }
        case "channels":
            ChoiceDialog(title: L("playback_channels"), choices: [0, 8, 6, 2].map { Choice(id: String($0), label: channelLabel($0)) },
                         selected: String(s.maxAudioChannels), onDismiss: close) { picked in
                s.set("max_channels", Int(picked) ?? 0)
                close()
            }
        case "scope":
            ChoiceDialog(title: L("rules_scope"), choices: scopeChoices().map { Choice(id: $0.0, label: $0.1) },
                         selected: s.rules.scope, onDismiss: close) { picked in
                var r: SourceRules = s.rules
                r.scope = picked
                s.changeRules(r)
                close()
            }
        case "allowed":
            ManyChoiceDialog(title: L("rules_allowed"), names: allowedNames(), chosen: s.rules.allowed, onDismiss: close) { name in
                var r: SourceRules = s.rules
                if r.allowed.contains(name) { r.allowed.remove(name) } else { r.allowed.insert(name) }
                s.changeRules(r)
            }
        case "tries":
            ChoiceDialog(title: L("rules_tries"), choices: [1, 2, 3, 5, 8].map { Choice(id: String($0), label: String($0)) },
                         selected: String(s.rules.tries), onDismiss: close) { picked in
                var r: SourceRules = s.rules
                r.tries = Int(picked) ?? r.tries
                s.changeRules(r)
                close()
            }
        case "start":
            ChoiceDialog(title: L("rules_start_time"), choices: [10, 20, 30, 45, 60].map { Choice(id: String($0), label: L("playback_seconds", $0)) },
                         selected: String(s.rules.startSeconds), onDismiss: close) { picked in
                var r: SourceRules = s.rules
                r.startSeconds = Int(picked) ?? r.startSeconds
                s.changeRules(r)
                close()
            }
        case "keep":
            ChoiceDialog(title: L("rules_keep"), choices: [1, 12, 24, 72, 168, 720].map { Choice(id: String($0), label: keepLabel($0)) },
                         selected: String(s.rules.reuseHours), onDismiss: close) { picked in
                var r: SourceRules = s.rules
                r.reuseHours = Int(picked) ?? r.reuseHours
                s.changeRules(r)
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

    // MARK: Labels

    private func autoplayLabel(_ mode: String) -> String {
        switch mode {
        case ProfileSettings.autoplayFirst: return L("playback_autoplay_first")
        case ProfileSettings.autoplayMatch: return L("playback_autoplay_match")
        default: return L("playback_autoplay_manual")
        }
    }

    private func playerLabel(_ choice: String) -> String {
        switch choice {
        case ProfileSettings.playerMpv: return L("playback_player_mpv")
        case ProfileSettings.playerAsk: return L("playback_player_ask")
        default: return ExternalPlayers.chosen(choice)?.name ?? L("playback_player_internal")
        }
    }

    private func animeLabel(_ choice: String) -> String {
        switch choice {
        case ProfileSettings.playerMpv: return L("playback_player_mpv")
        case ProfileSettings.playerInternal: return L("playback_player_internal")
        default: return L("playback_player_same")
        }
    }

    private func ruleLabel(_ regex: String) -> String {
        if let preset = matchPresets.first(where: { $0.1 == regex }) { return preset.0 }
        return regex.trimmed.isEmpty ? "—" : regex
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
    private func boostLabel(_ db: Int) -> String { db == 0 ? L("player_off") : "+\(db) dB" }

    private func stillLabel(_ episodes: Int) -> String { episodes == 0 ? L("player_off") : L("playback_still_after", episodes) }

    private func lfeLabel(_ db: Int) -> String { db <= ProfileSettings.lfeOff ? L("player_off") : decibels(db) }

    private func positionLabel(_ raise: Int) -> String {
        let keys: [String] = ["position_low", "position_middle", "position_high"]
        return L(keys[min(max(raise, 0), 2)])
    }

    private func aheadLabel(_ seconds: Int) -> String {
        seconds < 60 ? L("playback_seconds", seconds) : L("buffer_minutes", seconds / 60)
    }

    private func startLabel(_ ms: Int) -> String {
        ms == 0 ? L("playback_language_auto") : L("buffer_seconds_value", secondsText(ms))
    }

    private func mpvDecodingLabel(_ value: String) -> String {
        switch value {
        case ProfileSettings.mpvDirect: return L("playback_mpv_direct")
        case ProfileSettings.mpvOff: return L("player_off")
        default: return L("playback_decoders_auto")
        }
    }

    private func decoderLabel(_ value: String) -> String {
        switch value {
        case ProfileSettings.decodersDevice: return L("playback_decoders_device")
        case ProfileSettings.decodersApp: return L("playback_decoders_app")
        default: return L("playback_decoders_auto")
        }
    }

    private func decoderChoices() -> [Choice] {
        let modes: [String] = [ProfileSettings.decodersAuto, ProfileSettings.decodersDevice, ProfileSettings.decodersApp]
        return modes.map { Choice(id: $0, label: decoderLabel($0)) }
    }

    private func dolbyLabel(_ value: String) -> String {
        switch value {
        case ProfileSettings.dolbyBase: return L("playback_dolby_base")
        case ProfileSettings.dolbyConvert: return L("playback_dolby_convert")
        case ProfileSettings.dolbyPass: return L("playback_dolby_pass")
        case ProfileSettings.dolbyStrip: return L("playback_dolby_strip")
        default: return L("playback_dolby_auto")
        }
    }

    private func channelLabel(_ count: Int) -> String {
        switch count {
        case 2: return "2.0"
        case 6: return "5.1"
        case 8: return "7.1"
        default: return L("playback_channels_any")
        }
    }

    private func scopeChoices() -> [(String, String)] {
        [
            (SourceRules.scopeAll, L("rules_scope_all")),
            (SourceRules.scopeAddons, L("rules_scope_addons")),
            (SourceRules.scopePlugins, L("rules_scope_plugins")),
            (SourceRules.scopeChosen, L("rules_scope_chosen")),
        ]
    }

    private func scopeLabel(_ scope: String) -> String? {
        let found: (String, String)? = scopeChoices().first { $0.0 == scope }
        return found?.1
    }

    private func allowedLabel(_ allowed: Set<String>) -> String {
        let names: String = allowed.sorted().joined(separator: ", ")
        return names.isEmpty ? L("rules_none_chosen") : names
    }

    private func keepLabel(_ hours: Int) -> String {
        hours <= 24 ? L("rules_hours", hours) : L("rules_days", hours / 24)
    }

    /// The add-ons that give sources, and any name chosen before, each once.
    private func allowedNames() -> [String] {
        let sourceAddons: [Addon] = app.addons.addons.filter { a in a.resources.contains { $0.name == "stream" } }
        let addonNames: [String] = sourceAddons.map { $0.name }
        let pluginNames: [String] = app.plugins.repositories.flatMap { r in r.providers.map { $0.name } }
        let ruleNames: [String] = app.settings.rules.allowed.sorted()
        let all: [String] = addonNames + pluginNames + ruleNames
        var names: [String] = []
        for name in all where !names.contains(name) {
            names.append(name)
        }
        return names
    }

    private var hdrColors: [(String, String)] { [("", "subtitle_hdr_same")] + textColors }

    /// The text for [key] in a list of (key, text key) pairs; the first one's when [key] is not in it.
    private func named(_ options: [(String, String)], _ key: String) -> String {
        let found: (String, String)? = options.first { $0.0 == key }
        return L(found?.1 ?? options[0].1)
    }

    private func nextKey(_ options: [(String, String)], _ key: String) -> String {
        let keys: [String] = options.map { $0.0 }
        let index: Int = keys.firstIndex(of: key) ?? 0
        return keys[(index + 1) % keys.count]
    }

    private func widthLabel(_ width: Int) -> String {
        let found: (Int, String)? = outlineWidths.first { $0.0 == width }
        return L(found?.1 ?? "player_normal")
    }

    private func secondsText(_ ms: Int) -> String {
        let format = NumberFormatter()
        format.numberStyle = .decimal
        format.maximumFractionDigits = 1
        format.locale = Strings.locale
        let value: Double = Double(ms) / 1000
        return format.string(from: NSNumber(value: value)) ?? String(value)
    }

    private func percent(_ value: Int) -> String {
        let format = NumberFormatter()
        format.numberStyle = .percent
        format.locale = Strings.locale
        return format.string(from: NSNumber(value: Double(value) / 100)) ?? "\(value) %"
    }
}

/// A list where any number of names can be chosen; each press turns one on or off. Closes with Menu (Back).
private struct ManyChoiceDialog: View {
    let title: String
    let names: [String]
    let chosen: Set<String>
    let onDismiss: () -> Void
    let onToggle: (String) -> Void

    var body: some View {
        MoriviaDialog(width: dp(560), onDismiss: onDismiss) {
            Text(title).font(MoriviaText.title).foregroundStyle(.white).lineLimit(2)
            if names.isEmpty {
                CapsuleButton(L("addons_close"), primary: true) { onDismiss() }
            } else {
                ScrollView {
                    VStack(spacing: dp(8)) {
                        ForEach(names, id: \.self) { name in
                            row(name)
                        }
                    }
                    .padding(dp(6))
                }
                .frame(maxHeight: dp(340))
            }
        }
    }

    private func row(_ name: String) -> some View {
        let on: Bool = chosen.contains(name)
        return FocusButton(action: { onToggle(name) }) { focused in
            HStack(spacing: dp(14)) {
                Text(name).font(MoriviaText.rowTitle).lineLimit(1)
                Spacer(minLength: 0)
                Image(systemName: on ? "checkmark.square.fill" : "square").font(.system(size: dp(18), weight: .semibold))
            }
            .foregroundStyle(focused ? MoriviaColors.inkDark : .white)
            .padding(.horizontal, dp(20))
            .frame(minHeight: dp(48))
            .background(RoundedRectangle(cornerRadius: dp(14)).fill(focused ? Color.white : MoriviaColors.glassRest))
        }
    }
}

/// A line of subtitle over a picture, as the subtitles will look in the player.
private struct SubtitlePreview: View {
    let settings: ProfileSettings

    var body: some View {
        ZStack(alignment: .bottom) {
            LinearGradient(colors: [Color(hex: 0x2B4A63), Color(hex: 0xB08A62), Color(hex: 0x1B1F2A)], startPoint: .topLeading, endPoint: .bottomTrailing)
            SubtitleWords(text: L("subtitle_preview"), settings: settings)
                .padding(.bottom, dp(CGFloat(14 + settings.subtitleRaise * 20)))
        }
        .frame(maxWidth: .infinity)
        .frame(height: dp(120))
        .clipShape(RoundedRectangle(cornerRadius: dp(16)))
    }
}
