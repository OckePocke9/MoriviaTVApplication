import SwiftUI
import AVFoundation

/// Subtitle words as the viewer wants them: size, colour, outline, shadow, background and how high they sit.
struct SubtitleLayer: View {
    let text: String
    /// How far above the bottom edge the words rest; more while the controls show.
    let lift: CGFloat
    /// The picture behind them is HDR.
    var hdr = false
    /// They stand at the top, clear of what is written in the picture below.
    var atTop = false
    @Environment(AppModel.self) private var app

    var body: some View {
        let settings = app.settings
        let raise: CGFloat = CGFloat(settings.subtitleRaise) * dp(56)
        VStack {
            if !atTop { Spacer() }
            if !text.isEmpty {
                SubtitleWords(text: text, settings: settings, hdr: hdr)
                    .padding(.horizontal, dp(80))
                    .padding(.top, atTop ? dp(44) : 0)
                    .padding(.bottom, atTop ? 0 : lift + raise)
            }
            if atTop { Spacer() }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .allowsHitTesting(false)
        .animation(.easeOut(duration: railMotion), value: lift)
    }
}

/// Subtitles that are pictures, as on discs, each at its own place over the video.
struct SubtitlePictures: View {
    let pictures: [SubtitlePicture]
    let format: PictureFormat
    /// The controls show: what stands at the bottom moves up, clear of them.
    let lifted: Bool

    var body: some View {
        GeometryReader { room in
            ForEach(Array(pictures.enumerated()), id: \.offset) { _, picture in
                let page: CGRect = Self.page(picture.page, format, in: room.size)
                let size = CGSize(width: picture.place.width * page.width, height: picture.place.height * page.height)
                let low: Bool = picture.place.midY > 0.5
                let top: CGFloat = page.minY + picture.place.minY * page.height
                let clear: CGFloat = lifted && low ? max(0, top + size.height - (room.size.height - dp(190))) : 0
                Image(uiImage: picture.image).resizable()
                    .frame(width: size.width, height: size.height)
                    .offset(x: page.minX + picture.place.minX * page.width, y: top - clear)
            }
        }
        .ignoresSafeArea()
        .environment(\.layoutDirection, .leftToRight)
        .allowsHitTesting(false)
        .animation(.easeOut(duration: railMotion), value: lifted)
    }

    /// Where the page the pictures were made for lies on the screen: all of it, except for a DVD in the old 4:3 shape.
    static func page(_ page: CGSize, _ format: PictureFormat, in room: CGSize) -> CGRect {
        let whole = CGRect(origin: .zero, size: room)
        guard page.width <= 720, format.height > 0, room.height > 0 else { return whole }
        let shape: CGFloat = CGFloat(format.width) / CGFloat(format.height)
        guard shape < 1.4 else { return whole }
        let width: CGFloat = room.height * 4 / 3
        return CGRect(x: (room.width - width) / 2, y: 0, width: width, height: room.height)
    }
}

/// The words themselves, in the profile's subtitle style. The port of `SubtitleText`.
struct SubtitleWords: View {
    let text: String
    let settings: ProfileSettings
    /// The picture behind them is HDR: they may have a colour of their own there, and be drawn darker.
    var hdr = false

    var body: some View {
        let style = settings.subtitleStyle
        let scale = CGFloat(settings.subtitleSize) / 100
        let outline: Bool = settings.subtitleOutline, background: Bool = settings.subtitleBackground
        let alpha: Double = Double(style.textAlpha) / 100
        let ink: Color = subtitleColor(hdr && !style.hdrColor.isEmpty ? style.hdrColor : settings.subtitleColor)
        let edge: Color = subtitleColor(style.outlineColor).opacity(alpha)
        let width: CGFloat = style.outlineWidth == 1 ? dp(1) : (style.outlineWidth == 3 ? dp(2.5) : dp(1.6))
        let words = Text(text)
            .font(font(style.font, dp(22) * scale))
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
                .colorMultiply(Color(white: hdr ? Double(style.hdrBrightness) / 100 : 1))
                .opacity(alpha)
                .shadow(color: style.shadow ? Color.black.opacity(0.6 * alpha) : .clear, radius: dp(3), x: 0, y: dp(1))
        }
        .padding(.horizontal, background ? dp(12) : 0)
        .padding(.vertical, background ? dp(4) : 0)
        .background(
            RoundedRectangle(cornerRadius: dp(CGFloat(style.corner)))
                .fill(background ? subtitleColor(style.backColor).opacity(Double(style.backAlpha) / 100) : Color.clear)
        )
    }

    private func font(_ chosen: String, _ size: CGFloat) -> Font {
        let bold: Bool = settings.subtitleBold
        let weight: Font.Weight = bold ? .bold : .regular
        switch chosen {
        case SubtitleStyle.fontSerif: return .system(size: size, weight: weight, design: .serif)
        case SubtitleStyle.fontMono: return .system(size: size, weight: weight, design: .monospaced)
        case SubtitleStyle.fontOwn:
            if let own = SubtitleFont.shared.font(size, bold: bold) { return Font(own) }
            return MoriviaFonts.font(MoriviaFonts.inter, size: size, weight: bold ? 700 : 400)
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
/// The delay that lines the words up with the speech is in the More panel.
struct SubtitlePanel: View {
    let engine: PlayerEngine
    let onDismiss: () -> Void
    @Environment(AppModel.self) private var app

    var body: some View {
        let unknown: String = L("player_unknown_language")
        let own: [AVMediaSelectionOption] = engine.legible?.options ?? []
        var sections: [PanelSection] = [PanelSection(id: "off", heading: nil, choices: [Choice(id: offKey, label: L("player_off"))])]
        let ownListed = own.enumerated().filter { $0.element == engine.selectedLegible || app.settings.listsSubtitle(PlayerEngine.language($0.element)) }
        if !ownListed.isEmpty {
            let choices: [Choice] = ownListed.map { i, option in
                Choice(id: "t\(i)", label: trackName(option, unknown, i), detail: option.hasMediaCharacteristic(.containsOnlyForcedSubtitles) ? L("player_forced") : nil)
            }
            sections.append(PanelSection(id: "own", heading: L("player_built_in"), choices: choices))
        }
        let fileOwn: [EngineTrack] = engine.ownSubtitles.filter { !$0.external }
        let fileListed = fileOwn.enumerated().filter { $0.element.selected || app.settings.listsSubtitle($0.element.language) }
        if engine.kind != .avplayer && !fileListed.isEmpty {
            let choices: [Choice] = fileListed.map { i, t in
                Choice(id: "m\(t.id)", label: engineTrackName(t, unknown, i), detail: t.forced ? L("player_forced") : nil)
            }
            sections.append(PanelSection(id: "own", heading: L("player_built_in"), choices: choices))
        }
        sections.append(contentsOf: addonSections(unknown))
        var selected: String = offKey
        if let chosen = engine.chosenAddon {
            selected = "a" + chosen.url
        } else if let option = engine.selectedLegible, let i = own.firstIndex(of: option) {
            selected = "t\(i)"
        } else if let chosen = fileOwn.first(where: { $0.selected }) {
            selected = "m\(chosen.id)"
        }
        return SidePanel(title: L("player_subtitles"), sections: sections, selected: selected,
                         note: engine.subtitlesLoading ? L("player_looking_subtitles") : nil, onPick: { pick($0, own) })
        .onExitCommand(perform: onDismiss)
    }

    private func pick(_ key: String, _ own: [AVMediaSelectionOption]) {
        if key == offKey {
            engine.subtitlesOff()
        } else if key.hasPrefix("a") {
            let url: String = String(key.dropFirst())
            if let sub = engine.addonSubtitles.first(where: { $0.url == url }) { Task { await engine.chooseAddon(sub) } }
        } else if key.hasPrefix("m"), let id = Int(key.dropFirst()) {
            engine.selectOwnSubtitle(id)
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
            sub == engine.chosenAddon || (!onlyWanted && settings.listsSubtitle(sub.lang))
                || settings.wantedSubtitleLanguages.contains { Languages.matches(sub.lang, $0) }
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

/// Audio: the video's languages.
struct AudioPanel: View {
    let engine: PlayerEngine
    let onDismiss: () -> Void

    var body: some View {
        let unknown: String = L("player_unknown_language")
        let options: [AVMediaSelectionOption] = engine.audible?.options ?? []
        var choices: [Choice] = options.enumerated().map { i, option in Choice(id: "t\(i)", label: trackName(option, unknown, i)) }
        var selected: String? = engine.selectedAudible.flatMap { options.firstIndex(of: $0) }.map { "t\($0)" }
        if engine.kind != .avplayer {
            choices = engine.ownSounds.enumerated().map { i, t in
                Choice(id: "m\(t.id)", label: engineTrackName(t, unknown, i), detail: channelsLabel(t.channels))
            }
            selected = engine.ownSounds.first(where: { $0.selected }).map { "m\($0.id)" }
        }
        return SidePanel(title: L("player_audio"), sections: [PanelSection(id: "audio", heading: nil, choices: choices)],
                         selected: selected, note: choices.count <= 1 ? L("player_no_tracks") : nil) { key in
            if key.hasPrefix("m"), let id = Int(key.dropFirst()) {
                engine.selectOwnSound(id)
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

/// A track's name in KSPlayer and MPV: its language, else its own title, else "Track n".
private func engineTrackName(_ track: EngineTrack, _ unknown: String, _ index: Int) -> String {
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
