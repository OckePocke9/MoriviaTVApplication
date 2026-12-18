import SwiftUI

/// How the picture fills the screen.
struct AspectPanel: View {
    let aspect: AspectMode
    let onPick: (AspectMode) -> Void
    let onDismiss: () -> Void

    var body: some View {
        let choices: [Choice] = AspectMode.allCases.map { Choice(id: $0.rawValue, label: L($0.labelKey)) }
        return SidePanel(title: L("player_aspect"), sections: [PanelSection(id: "aspect", heading: nil, choices: choices)],
                         selected: aspect.rawValue) { key in
            onPick(AspectMode(rawValue: key) ?? .normal)
        }
        .onExitCommand(perform: onDismiss)
    }
}

/// Switch source without leaving the player; the video goes on from the same place. Grouped by add-on.
struct SourcesPanel: View {
    let sources: [Stream]
    let current: Stream
    let onPick: (Stream) -> Void
    let onDismiss: () -> Void

    var body: some View {
        let playingNow: String = L("player_playing_now")
        var order: [String] = []
        var groups: [String: [Choice]] = [:]
        for (index, stream) in sources.enumerated() {
            if groups[stream.addon] == nil { order.append(stream.addon) }
            groups[stream.addon, default: []].append(choice("s\(index)", stream, playingNow))
        }
        let sections: [PanelSection] = order.map { addon in
            PanelSection(id: "addon-" + addon, heading: addon, choices: groups[addon] ?? [])
        }
        let selected: String? = sources.firstIndex { $0.id == current.id }.map { "s\($0)" }
        return SidePanel(title: L("player_sources"), sections: sections, selected: selected) { key in
            guard let index = Int(key.dropFirst()), index < sources.count else { return }
            onPick(sources[index])
        }
        .onExitCommand(perform: onDismiss)
    }

    private func choice(_ key: String, _ s: Stream, _ playingNow: String) -> Choice {
        let flatName: String = s.name.replacingOccurrences(of: "\n", with: " ").trimmed
        let parts: [String] = [s.quality, s.hdr, flatName.nilIfEmpty].compactMap { $0 }.distinct { $0 }
        let name: String = parts.joined(separator: " · ")
        let firstLine: String? = s.description.components(separatedBy: "\n").first?.trimmed.nilIfEmpty
        let about: String = [firstLine, s.size].compactMap { $0 }.joined(separator: " · ")
        let detail: String = s.id == current.id ? playingNow : about
        return Choice(id: key, label: name.trimmed.isEmpty ? s.addon : name, detail: detail.nilIfEmpty)
    }
}

/// The file's chapters; choosing one jumps there.
struct ChaptersPanel: View {
    let chapters: [Chapter]
    let positionMs: Int64
    let onPick: (Chapter) -> Void
    let onDismiss: () -> Void

    var body: some View {
        let choices: [Choice] = chapters.enumerated().map { i, c in
            Choice(id: String(i), label: c.title ?? L("player_chapter_number", i + 1), detail: playerClock(c.startMs))
        }
        let current: Int = chapters.lastIndex { $0.startMs <= positionMs } ?? 0
        return SidePanel(title: L("player_chapters"), sections: [PanelSection(id: "chapters", heading: nil, choices: choices)],
                         selected: String(current)) { key in
            guard let index = Int(key), index < chapters.count else { return }
            onPick(chapters[index])
        }
        .onExitCommand(perform: onDismiss)
    }
}

/// Episodes by season; picking one looks for its sources.
struct EpisodesPanel: View {
    let meta: MetaDetail
    let current: Video?
    let onPick: (Video) -> Void
    let onDismiss: () -> Void
    @State private var chosenSeason: Int?

    var body: some View {
        let seasons: [Int] = meta.seasons
        let fallback: Int = current?.season ?? seasons.first ?? 1
        let season: Int = chosenSeason ?? fallback
        let episodes: [Video] = meta.videos.filter { $0.season == season }.sorted { ($0.episode ?? 0) < ($1.episode ?? 0) }
        let choices: [Choice] = episodes.map { v in
            let number: String? = v.episode.map { L("detail_episode", $0) }
            let label: String = [number, v.title.trimmed.nilIfEmpty].compactMap { $0 }.joined(separator: "  ·  ")
            return Choice(id: v.id, label: label, detail: v.released)
        }
        let selected: String? = current.flatMap { video in episodes.contains { $0.id == video.id } ? video.id : nil }
        return SidePanel(title: L("player_episodes"), sections: [PanelSection(id: "season-\(season)", heading: nil, choices: choices)],
                         selected: selected, note: nil, onPick: { id in
            if let video = episodes.first(where: { $0.id == id }) { onPick(video) }
        }) {
            seasonChips(seasons, season)
        }
        .onExitCommand(perform: onDismiss)
    }

    @ViewBuilder
    private func seasonChips(_ seasons: [Int], _ season: Int) -> some View {
        if seasons.count > 1 {
            ScrollView(.horizontal) {
                HStack(spacing: dp(8)) {
                    ForEach(seasons, id: \.self) { s in
                        SelectChip(text: s == 0 ? L("detail_specials") : L("detail_season", s), selected: s == season) {
                            chosenSeason = s
                        }
                    }
                }
                .padding(.vertical, dp(4))
            }
            .scrollClipDisabled()
            .focusSection()
        }
    }
}

/// The "More" panel: extras that are used now and then. The player decides what each row does; the rows that
/// cannot work in the engine playing are left out by passing nil.
struct MorePanel: View {
    let subtitleDelayMs: Int64
    let infoShown: Bool
    /// Nil in MPV, which has no statistics overlay of Morivia's.
    let statsShown: Bool?
    /// Nil where the engine playing cannot even out the sound.
    let nightLevel: Int?
    /// Nil where the engine playing cannot move the sound.
    let audioDelayMs: Int?
    /// The row that hands the video to the other engine, when that can be done.
    let engineLabel: String?
    /// On or off for a video with Dolby Vision; nil for other video.
    var dolbyOn: Bool? = nil
    /// Rows that line an add-on's subtitle file up with the video.
    let syncRows: [Choice]
    /// Rows that mark an episode's intro and credits for IntroDB.
    let markRows: [Choice]
    let onPick: (String) -> Void
    let onDismiss: () -> Void

    static let nightLevels = 4

    var body: some View {
        let on: String = L("more_on")
        let off: String = L("player_off")
        let nightNames: [String] = [off, L("more_night_gentle"), L("more_night_medium"), L("more_night_strong")]
        var first: [Choice] = [Choice(id: "info", label: L("more_info"), detail: infoShown ? on : off)]
        if let statsShown { first.append(Choice(id: "stats", label: L("stats_title"), detail: statsShown ? on : off)) }
        if let nightLevel { first.append(Choice(id: "night", label: L("more_night"), detail: nightNames[min(max(nightLevel, 0), 3)])) }
        if let engineLabel { first.append(Choice(id: "engine", label: engineLabel)) }
        if let dolbyOn { first.append(Choice(id: "dolby", label: L("more_dolby_file"), detail: dolbyOn ? on : off)) }
        first.append(Choice(id: "external", label: L("more_external")))
        first.append(Choice(id: "report", label: L("report_issue")))
        var sections: [PanelSection] = [PanelSection(id: "main", heading: nil, choices: first)]
        let subtitleRows: [Choice] = [
            Choice(id: "later", label: L("more_delay_later")),
            Choice(id: "earlier", label: L("more_delay_earlier")),
            Choice(id: "reset", label: L("more_delay_reset")),
        ] + syncRows
        sections.append(PanelSection(id: "delay", heading: L("more_delay", seconds(subtitleDelayMs)), choices: subtitleRows))
        if let audioDelayMs {
            let audioRows: [Choice] = [
                Choice(id: "audio_later", label: L("more_audio_later")),
                Choice(id: "audio_earlier", label: L("more_audio_earlier")),
                Choice(id: "audio_reset", label: L("more_delay_reset")),
            ]
            sections.append(PanelSection(id: "audio", heading: L("more_audio_delay", seconds(Int64(audioDelayMs))), choices: audioRows))
        }
        if !markRows.isEmpty { sections.append(PanelSection(id: "introdb", heading: "IntroDB", choices: markRows)) }
        // Matches no row, so the first one gets the focus and none is marked.
        return SidePanel(title: L("player_more"), sections: sections, selected: nil, onPick: onPick)
            .onExitCommand(perform: onDismiss)
    }

    private func seconds(_ ms: Int64) -> String {
        String(format: "%+.2f", locale: Strings.locale, Double(ms) / 1000)
    }
}
