import SwiftUI
import AVFoundation

/// Subtitle words as the viewer wants them: size, colour, outline, shadow, background and how high they sit.
struct SubtitleLayer: View {
    let text: String
    /// How far above the bottom edge the words rest; more while the controls show.
    let lift: CGFloat
    @Environment(AppModel.self) private var app

    var body: some View {
        let settings = app.settings
        let raise: CGFloat = CGFloat(settings.subtitleRaise) * dp(56)
        VStack {
            Spacer()
            if !text.isEmpty {
                SubtitleWords(text: text, scale: CGFloat(settings.subtitleSize) / 100, style: settings.subtitleStyle,
                              color: settings.subtitleColor, bold: settings.subtitleBold,
                              outline: settings.subtitleOutline, background: settings.subtitleBackground)
                    .padding(.horizontal, dp(80))
                    .padding(.bottom, lift + raise)
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .allowsHitTesting(false)
        .animation(.easeOut(duration: railMotion), value: lift)
    }
}

/// The words themselves, in the profile's subtitle style. The port of `SubtitleText`.
struct SubtitleWords: View {
    let text: String
    let scale: CGFloat
    let style: SubtitleStyle
    let color: String
    let bold: Bool
    let outline: Bool
    let background: Bool

    var body: some View {
        let alpha: Double = Double(style.textAlpha) / 100
        let ink: Color = subtitleColor(color).opacity(alpha)
        let edge: Color = subtitleColor(style.outlineColor).opacity(alpha)
        let width: CGFloat = style.outlineWidth == 1 ? dp(1) : (style.outlineWidth == 3 ? dp(2.5) : dp(1.6))
        let words = Text(text)
            .font(font)
            .multilineTextAlignment(.center)
            .lineSpacing(dp(4) * scale)
        ZStack {
            if outline {
                // An outline made of the words drawn a little to each side, under the words.
                ForEach(0..<8, id: \.self) { i in
                    let angle: Double = Double(i) * .pi / 4
                    words.foregroundStyle(edge)
                        .offset(x: CGFloat(cos(angle)) * width, y: CGFloat(sin(angle)) * width)
                }
            }
            words.foregroundStyle(ink)
                .shadow(color: style.shadow ? Color.black.opacity(0.6 * alpha) : .clear, radius: dp(3), x: 0, y: dp(1))
        }
        .padding(.horizontal, background ? dp(12) : 0)
        .padding(.vertical, background ? dp(4) : 0)
        .background(
            RoundedRectangle(cornerRadius: dp(CGFloat(style.corner)))
                .fill(background ? subtitleColor(style.backColor).opacity(Double(style.backAlpha) / 100) : Color.clear)
        )
    }

    private var font: Font {
        let size: CGFloat = dp(22) * scale
        let weight: Font.Weight = bold ? .bold : .regular
        switch style.font {
        case SubtitleStyle.fontSerif: return .system(size: size, weight: weight, design: .serif)
        case SubtitleStyle.fontMono: return .system(size: size, weight: weight, design: .monospaced)
        default: return MoriviaFonts.font(MoriviaFonts.inter, size: size, weight: bold ? 700 : 400)
        }
    }
}

@MainActor
func subtitleColor(_ name: String) -> Color {
    switch name {
    case ProfileSettings.subtitleYellow: return Color(hex: 0xFFE066)
    case ProfileSettings.subtitleCyan: return Color(hex: 0x7FE9FF)
    case ProfileSettings.subtitleGreen: return Color(hex: 0x9CF59C)
    case "grey": return Color(hex: 0x9A9A9F)
    case "blue": return Color(hex: 0x0D1B3D)
    case "black": return .black
    default: return .white
    }
}

/// A group of rows in a side panel, with an optional small heading.
struct PanelSection: Identifiable {
    let id: String
    let heading: String?
    let choices: [Choice]
}

/// A dark panel on the right side of the player with rows to pick from. Focus starts on the chosen row and stays
/// inside until Back closes it.
struct SidePanel<Top: View>: View {
    let title: String
    let sections: [PanelSection]
    let selected: String?
    var note: String? = nil
    let onPick: (String) -> Void
    @ViewBuilder let top: () -> Top
    @FocusState private var focus: String?

    var body: some View {
        ZStack(alignment: .trailing) {
            Color.black.opacity(0.35).ignoresSafeArea()
            VStack(alignment: .leading, spacing: dp(12)) {
                Text(title).font(MoriviaText.title).foregroundStyle(.white)
                top()
                if let note {
                    Text(note).font(MoriviaText.small).foregroundStyle(MoriviaColors.textTertiary)
                }
                ScrollView(.vertical) {
                    LazyVStack(alignment: .leading, spacing: dp(4)) {
                        ForEach(sections) { section in
                            if let heading = section.heading {
                                Text(heading).font(MoriviaText.small).foregroundStyle(MoriviaColors.textTertiary)
                                    .padding(.leading, dp(20)).padding(.top, dp(14)).padding(.bottom, dp(4))
                            }
                            ForEach(section.choices) { choice in
                                PanelRow(choice: choice, chosen: choice.id == selected) { onPick(choice.id) }
                                    .focused($focus, equals: choice.id)
                            }
                        }
                    }
                    .padding(.bottom, dp(28))
                }
                .scrollClipDisabled()
            }
            .padding(.horizontal, dp(26))
            .padding(.top, dp(36))
            .frame(width: dp(430))
            .frame(maxHeight: .infinity, alignment: .top)
            .background(
                UnevenRoundedRectangle(topLeadingRadius: dp(24), bottomLeadingRadius: dp(24))
                    .fill(MoriviaColors.dialog)
                    .ignoresSafeArea()
            )
            .focusSection()
        }
        .onAppear {
            let first: String? = sections.first?.choices.first?.id
            focus = selected ?? first
        }
    }
}

extension SidePanel where Top == EmptyView {
    init(title: String, sections: [PanelSection], selected: String?, note: String? = nil, onPick: @escaping (String) -> Void) {
        self.init(title: title, sections: sections, selected: selected, note: note, onPick: onPick) { EmptyView() }
    }
}

/// One row of a side panel: the name, a detail line, and a mark on the chosen one.
private struct PanelRow: View {
    let choice: Choice
    let chosen: Bool
    let action: () -> Void

    var body: some View {
        FocusButton(action: action) { focused in
            HStack(spacing: dp(14)) {
                VStack(alignment: .leading, spacing: dp(2)) {
                    Text(choice.label).font(MoriviaText.rowTitle).lineLimit(1)
                    if let detail = choice.detail {
                        Text(detail).font(MoriviaText.small).opacity(0.7).lineLimit(1)
                    }
                }
                Spacer(minLength: 0)
                if chosen { Image(systemName: "checkmark").font(.system(size: dp(16), weight: .bold)) }
            }
            .foregroundStyle(focused ? MoriviaColors.inkDark : .white)
            .padding(.horizontal, dp(20))
            .frame(minHeight: dp(48))
            .background(RoundedRectangle(cornerRadius: dp(14)).fill(focused ? Color.white : Color.clear))
            .animation(.easeOut(duration: focusDuration), value: focused)
        }
    }
}

private let offKey = "off"

/// Subtitles: off, the video's own tracks, and every add-on's files sorted with the profile's languages first.
/// The delay row on top moves the words to match the speech.
struct SubtitlePanel: View {
    let engine: PlayerEngine
    let onDismiss: () -> Void
    @Environment(AppModel.self) private var app

    var body: some View {
        let unknown: String = L("player_unknown_language")
        let own: [AVMediaSelectionOption] = engine.legible?.options ?? []
        var sections: [PanelSection] = [PanelSection(id: "off", heading: nil, choices: [Choice(id: offKey, label: L("player_off"))])]
        if !own.isEmpty {
            let choices: [Choice] = own.enumerated().map { i, option in
                Choice(id: "t\(i)", label: trackName(option, unknown, i), detail: option.hasMediaCharacteristic(.containsOnlyForcedSubtitles) ? L("player_forced") : nil)
            }
            sections.append(PanelSection(id: "own", heading: L("player_built_in"), choices: choices))
        }
        let mpvOwn: [MpvTrack] = engine.mpvSubtitles.filter { !$0.external }
        if engine.usingMpv && !mpvOwn.isEmpty {
            let choices: [Choice] = mpvOwn.enumerated().map { i, t in
                Choice(id: "m\(t.id)", label: mpvTrackName(t, unknown, i), detail: t.forced ? L("player_forced") : nil)
            }
            sections.append(PanelSection(id: "own", heading: L("player_built_in"), choices: choices))
        }
        sections.append(contentsOf: addonSections(unknown))
        var selected: String = offKey
        if let chosen = engine.chosenAddon {
            selected = "a" + chosen.url
        } else if let option = engine.selectedLegible, let i = own.firstIndex(of: option) {
            selected = "t\(i)"
        } else if let chosen = mpvOwn.first(where: { $0.selected }) {
            selected = "m\(chosen.id)"
        }
        return SidePanel(title: L("player_subtitles"), sections: sections, selected: selected,
                         note: engine.subtitlesLoading ? L("player_looking_subtitles") : nil, onPick: { pick($0, own) }) {
            DelayRow(engine: engine)
        }
        .onExitCommand(perform: onDismiss)
    }

    private func pick(_ key: String, _ own: [AVMediaSelectionOption]) {
        if key == offKey {
            engine.subtitlesOff()
        } else if key.hasPrefix("a") {
            let url: String = String(key.dropFirst())
            if let sub = engine.addonSubtitles.first(where: { $0.url == url }) { Task { await engine.chooseAddon(sub) } }
        } else if key.hasPrefix("m"), let id = Int(key.dropFirst()) {
            engine.selectMpvSubtitle(id)
        } else if let i = Int(key.dropFirst()), i < own.count {
            engine.selectLegible(own[i])
        }
        onDismiss()
    }

    /// Add-on subtitle files by language, the profile's languages first so the wanted ones are a few presses away.
    private func addonSections(_ unknown: String) -> [PanelSection] {
        let settings = app.settings
        var preferred: [String] = settings.wantedSubtitleLanguages
        preferred.append(Strings.locale.language.languageCode?.identifier ?? "en")
        preferred.append("en")
        let onlyWanted: Bool = settings.subtitlesPreferredOnly && !settings.wantedSubtitleLanguages.isEmpty
        let files: [AddonSubtitle] = engine.addonSubtitles.filter { sub in
            sub == engine.chosenAddon || !onlyWanted || settings.wantedSubtitleLanguages.contains { Languages.matches(sub.lang, $0) }
        }
        var byName: [String: [AddonSubtitle]] = [:]
        var order: [String] = []
        for sub in files {
            let name: String = Languages.name(sub.lang, unknown: unknown)
            if byName[name] == nil { order.append(name) }
            byName[name, default: []].append(sub)
        }
        func rank(_ name: String) -> Int {
            guard let lang = byName[name]?.first?.lang else { return preferred.count }
            return preferred.firstIndex { Languages.matches(lang, $0) } ?? preferred.count
        }
        let sortedNames: [String] = order.sorted { a, b in
            let ra: Int = rank(a), rb: Int = rank(b)
            return ra != rb ? ra < rb : a < b
        }
        return sortedNames.map { name in
            let subs: [AddonSubtitle] = byName[name] ?? []
            let choices: [Choice] = subs.enumerated().map { n, s in Choice(id: "a" + s.url, label: "\(name) \(n + 1)", detail: s.addon) }
            return PanelSection(id: "lang-" + name, heading: name, choices: choices)
        }
    }
}

/// Earlier, the delay in seconds, later and reset: moves the words to match the speech.
private struct DelayRow: View {
    let engine: PlayerEngine

    var body: some View {
        VStack(alignment: .leading, spacing: dp(8)) {
            Text(L("more_delay", String(format: "%+.1f", engine.subtitleDelay)))
                .font(MoriviaText.small).foregroundStyle(MoriviaColors.textSecondary)
            HStack(spacing: dp(8)) {
                CapsuleButton(L("more_delay_earlier"), height: dp(40)) { engine.moveSubtitles(by: -0.1) }
                CapsuleButton(L("more_delay_later"), height: dp(40)) { engine.moveSubtitles(by: 0.1) }
                CapsuleButton(L("more_delay_reset"), height: dp(40)) { engine.resetSubtitleDelay() }
            }
        }
        .focusSection()
    }
}

/// Audio: the video's languages.
struct AudioPanel: View {
    let engine: PlayerEngine
    let onDismiss: () -> Void

    var body: some View {
        let unknown: String = L("player_unknown_language")
        let options: [AVMediaSelectionOption] = engine.audible?.options ?? []
        var choices: [Choice] = options.enumerated().map { i, option in Choice(id: "t\(i)", label: trackName(option, unknown, i)) }
        var selected: String? = engine.selectedAudible.flatMap { options.firstIndex(of: $0) }.map { "t\($0)" }
        if engine.usingMpv {
            choices = engine.mpvAudio.enumerated().map { i, t in
                Choice(id: "m\(t.id)", label: mpvTrackName(t, unknown, i), detail: channelsLabel(t.channels))
            }
            selected = engine.mpvAudio.first(where: { $0.selected }).map { "m\($0.id)" }
        }
        return SidePanel(title: L("player_audio"), sections: [PanelSection(id: "audio", heading: nil, choices: choices)],
                         selected: selected, note: choices.count <= 1 ? L("player_no_tracks") : nil) { key in
            if key.hasPrefix("m"), let id = Int(key.dropFirst()) {
                engine.selectMpvAudio(id)
            } else if let i = Int(key.dropFirst()), i < options.count {
                engine.selectAudio(options[i])
            }
            onDismiss()
        }
        .onExitCommand(perform: onDismiss)
    }
}

struct SpeedPanel: View {
    let speed: Float
    let onPick: (Float) -> Void

    var body: some View {
        let normal: String = L("player_normal")
        let choices: [Choice] = PlayerScreen.speeds.map { s in
            Choice(id: String(s), label: s == 1 ? speedLabel(s) + "  ·  " + normal : speedLabel(s))
        }
        return SidePanel(title: L("player_speed"), sections: [PanelSection(id: "speed", heading: nil, choices: choices)],
                         selected: String(speed)) { key in
            onPick(Float(key) ?? 1)
        }
    }
}

/// A track's name: its language, else its own label, else "Track n".
private func trackName(_ option: AVMediaSelectionOption, _ unknown: String, _ index: Int) -> String {
    let language: String? = option.extendedLanguageTag ?? option.locale?.identifier
    if let language, !Languages.unstated(language) { return Languages.name(language, unknown: unknown) }
    let label: String = option.displayName
    if !label.trimmed.isEmpty { return label }
    return L("player_track", index + 1)
}

/// An MPV track's name: its language, else its own title, else "Track n".
private func mpvTrackName(_ track: MpvTrack, _ unknown: String, _ index: Int) -> String {
    if let lang = track.language, !lang.isEmpty {
        let name: String = Languages.name(lang, unknown: unknown)
        if let title = track.title, !title.isEmpty, title != name { return name + "  ·  " + title }
        return name
    }
    if let title = track.title, !title.isEmpty { return title }
    return L("player_track", index + 1)
}

/// 2.0, 5.1 or 7.1 for a sound track's channels.
private func channelsLabel(_ channels: Int) -> String? {
    switch channels {
    case 1: return "1.0"
    case 2: return "2.0"
    case 6: return "5.1"
    case 8: return "7.1"
    default: return nil
    }
}
