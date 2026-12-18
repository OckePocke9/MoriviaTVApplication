import SwiftUI
import AVFoundation

/// How the picture fills the screen. The port of `AspectMode`.
enum AspectMode: String, CaseIterable {
    case normal, stretch, fitWidth, fitHeight, crop, slightZoom, cinemaZoom

    var labelKey: String {
        switch self {
        case .normal: return "player_normal"
        case .stretch: return "aspect_stretch"
        case .fitWidth: return "aspect_fit_width"
        case .fitHeight: return "aspect_fit_height"
        case .crop: return "aspect_crop"
        case .slightZoom: return "aspect_slight_zoom"
        case .cinemaZoom: return "aspect_cinema_zoom"
        }
    }

    /// How much the fitted picture is enlarged.
    var zoom: Double {
        switch self {
        case .slightZoom: return 1.12
        case .cinemaZoom: return 1.33
        default: return 1
        }
    }
}

/// A player control, as the title page's actions: round, opening into a pill with its name in focus. A setting away
/// from normal, such as the speed, shows as a tag on it.
struct PlayerButton: View {
    let symbol: String
    let label: String
    var badge: String? = nil
    let action: () -> Void
    @Environment(\.moriviaTheme) private var theme

    var body: some View {
        ActionBall(symbol: symbol, label: label, action: action)
            .overlay(alignment: .topTrailing) { tag }
    }

    @ViewBuilder
    private var tag: some View {
        if let badge {
            Text(badge)
                .font(MoriviaText.small)
                .foregroundStyle(.white)
                .lineLimit(1)
                .padding(.horizontal, dp(7))
                .padding(.vertical, dp(2))
                .background(Capsule().fill(theme.accent))
                .offset(x: dp(6), y: -dp(6))
                .allowsHitTesting(false)
        }
    }
}

/// The timeline: the played part in the profile's colour, thicker and with a knob while it has focus.
struct SeekBar: View {
    let position: Double
    let duration: Double
    let focused: Bool
    @Environment(\.moriviaTheme) private var theme

    var body: some View {
        let share: Double = duration > 0 ? min(1, max(0, position / duration)) : 0
        let thickness: CGFloat = focused ? dp(8) : dp(5)
        GeometryReader { geo in
            let played: CGFloat = geo.size.width * CGFloat(share)
            ZStack(alignment: .leading) {
                Capsule().fill(Color.white.opacity(0.22)).frame(height: thickness)
                Capsule().fill(theme.accent).frame(width: played, height: thickness)
                if focused {
                    Circle().fill(Color.white)
                        .frame(width: dp(18), height: dp(18))
                        .offset(x: played - dp(9))
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .leading)
        }
        .frame(height: dp(22))
        .animation(.easeOut(duration: focusDuration), value: focused)
    }
}

/// The pause screen: what is being watched, over a dimmed picture.
struct PauseScreen: View {
    let request: PlayRequest

    var body: some View {
        if let meta = request.meta {
            ZStack(alignment: .leading) {
                LinearGradient(colors: [Color.black.opacity(0.9), Color.black.opacity(0.35)], startPoint: .leading, endPoint: .trailing)
                    .ignoresSafeArea()
                details(meta)
                    .padding(.leading, dp(64))
                    .frame(maxWidth: dp(560) + dp(64), alignment: .leading)
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .leading)
            .allowsHitTesting(false)
            .transition(.opacity)
        }
    }

    private func details(_ meta: MetaDetail) -> some View {
        let overview: String? = request.video?.overview?.trimmed.nilIfEmpty
        let about: String? = overview ?? meta.description?.trimmed.nilIfEmpty
        return VStack(alignment: .leading, spacing: 0) {
            Text(L("pause_watching")).font(MoriviaText.small).foregroundStyle(MoriviaColors.textTertiary)
            Spacer().frame(height: dp(6))
            Text(meta.name).font(MoriviaText.display).foregroundStyle(.white).lineLimit(2)
            if let subtitle = request.subtitle?.trimmed.nilIfEmpty {
                Text(subtitle).font(MoriviaText.body).foregroundStyle(.white)
            }
            if let about {
                Text(about).font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary).lineLimit(4)
                    .padding(.top, dp(12))
            }
            if !meta.cast.isEmpty {
                HStack(spacing: dp(8)) {
                    ForEach(Array(meta.cast.prefix(3)), id: \.self) { name in
                        Text(name).font(MoriviaText.small).foregroundStyle(.white).lineLimit(1)
                            .padding(.horizontal, dp(14))
                            .padding(.vertical, dp(7))
                            .background(Capsule().fill(MoriviaColors.glassButton))
                    }
                }
                .padding(.top, dp(18))
            }
        }
    }
}

/**
 * The age rating, shown for a few seconds when a film or episode starts from the beginning, like a broadcaster's
 * content notice. Nothing shows for titles without a rating or when resuming.
 */
struct RatingNotice: View {
    let request: PlayRequest
    let started: Bool
    @State private var shown = false
    @State private var done = false
    @Environment(\.moriviaTheme) private var theme

    private static let showFor: Duration = .seconds(6)

    private var rating: String? { request.meta?.ageRating?.trimmed.nilIfEmpty }

    var body: some View {
        ZStack {
            if shown, let rating {
                card(rating)
                    .transition(.opacity)
            }
        }
        .animation(.easeOut(duration: railMotion), value: shown)
        .allowsHitTesting(false)
        .task(id: started) {
            // Once only, after the controls have gone.
            guard started, !done, rating != nil, request.startMs <= 0 else { return }
            done = true
            shown = true
            try? await Task.sleep(for: Self.showFor)
            shown = false
        }
    }

    private func card(_ rating: String) -> some View {
        let genres: [String] = Array((request.meta?.genres ?? []).prefix(3))
        return HStack(spacing: dp(14)) {
            RoundedRectangle(cornerRadius: dp(2)).fill(theme.accent).frame(width: dp(4), height: dp(28))
            VStack(alignment: .leading, spacing: dp(2)) {
                Text(L("player_rated", rating)).font(MoriviaText.body).foregroundStyle(.white)
                if !genres.isEmpty {
                    Text(genres.joined(separator: ", ")).font(MoriviaText.small).foregroundStyle(MoriviaColors.textSecondary)
                }
            }
        }
        .padding(.horizontal, dp(18))
        .padding(.vertical, dp(12))
        .background(RoundedRectangle(cornerRadius: dp(12)).fill(Color.black.opacity(0.6)))
    }
}

/// One line of the info overlay: a name and its value, or a value alone.
struct InfoLine: Hashable {
    let label: String?
    let value: String
}

/// What the player knows about the stream that is playing.
struct InfoOverlay: View {
    let lines: [InfoLine]

    var body: some View {
        VStack(alignment: .leading, spacing: dp(2)) {
            ForEach(Array(lines.enumerated()), id: \.offset) { _, line in
                HStack(alignment: .top, spacing: 0) {
                    if let label = line.label {
                        Text(label).font(MoriviaText.small).foregroundStyle(MoriviaColors.textTertiary)
                            .frame(width: dp(76), alignment: .leading)
                    }
                    Text(line.value).font(MoriviaText.small).foregroundStyle(.white).lineLimit(2)
                }
            }
        }
        .padding(dp(18))
        .frame(maxWidth: dp(560), alignment: .leading)
        .background(RoundedRectangle(cornerRadius: dp(16)).fill(Color.black.opacity(0.78)))
        .fixedSize(horizontal: false, vertical: true)
        .allowsHitTesting(false)
    }
}

/// Playback statistics for the standard player, read again every second.
struct StatsOverlay: View {
    let engine: PlayerEngine
    @State private var tick = 0

    var body: some View {
        let lines: [(String, String)] = rows(tick)
        VStack(alignment: .leading, spacing: dp(2)) {
            ForEach(Array(lines.enumerated()), id: \.offset) { _, line in
                HStack(alignment: .top, spacing: 0) {
                    Text(line.0).font(MoriviaText.small).foregroundStyle(MoriviaColors.textTertiary)
                        .frame(width: dp(132), alignment: .leading)
                    Text(line.1.isEmpty ? "—" : line.1).font(MoriviaText.small).foregroundStyle(.white).lineLimit(1)
                }
            }
        }
        .padding(dp(16))
        .frame(maxWidth: dp(480), alignment: .leading)
        .background(RoundedRectangle(cornerRadius: dp(16)).fill(Color.black.opacity(0.72)))
        .fixedSize(horizontal: false, vertical: true)
        .allowsHitTesting(false)
        .task {
            while !Task.isCancelled {
                await engine.refreshStats()
                tick += 1
                try? await Task.sleep(for: .seconds(1))
            }
        }
    }

    private func rows(_ tick: Int) -> [(String, String)] {
        let stats: PlaybackStats = engine.stats
        let network: String = stats.bandwidth > 0 ? PlaybackStats.megabits(stats.bandwidth) : ""
        let stalls: String = "\(stats.rebuffers) · " + PlaybackStats.seconds(stats.rebufferMs)
        return [
            (L("stats_video"), stats.video),
            (L("stats_video_decoder"), stats.videoDecoder),
            (L("stats_audio"), stats.audio),
            (L("stats_audio_decoder"), stats.audioDecoder),
            (L("stats_buffer"), PlaybackStats.seconds(engine.bufferedAheadMs())),
            (L("stats_network"), network),
            (L("stats_dropped"), String(stats.droppedFrames)),
            (L("stats_stalls"), stalls),
        ]
    }
}

/// "Report issue": the viewer picks what went wrong, and the report is kept on this device for Settings → Advanced.
/// It names the title, source, player and device, never an address. The port of `ReportIssueDialog`.
struct ReportIssueDialog: View {
    let request: PlayRequest
    let positionMs: Int64
    let mpv: Bool
    let error: String?
    let onDone: () -> Void
    @Environment(AppModel.self) private var app

    private static let reasons: [String] = [
        "report_reason_start", "report_reason_stutter", "report_reason_picture", "report_reason_sound",
        "report_reason_subtitles", "report_reason_wrong", "report_reason_other",
    ]

    var body: some View {
        let choices: [Choice] = Self.reasons.map { Choice(id: $0, label: L($0)) }
        return ChoiceDialog(title: L("report_title"), choices: choices, selected: nil, mark: false, onDismiss: onDone) { picked in
            save(L(picked))
            onDone()
        }
    }

    private func save(_ reason: String) {
        let info = Bundle.main.infoDictionary ?? [:]
        let version: String = (info["CFBundleShortVersionString"] as? String) ?? ""
        let build: String = (info["CFBundleVersion"] as? String) ?? ""
        let source: String = [request.stream.addon, request.stream.name].filter { !$0.trimmed.isEmpty }.distinct { $0 }.joined(separator: "  ·  ")
        let raw: [(String, String)] = [
            (L("report_reason"), reason),
            (L("info_source"), source),
            (L("playback_player"), L(mpv ? "playback_player_mpv" : "playback_player_internal")),
            (L("report_position"), playerClock(positionMs)),
            (L("report_error"), error ?? ""),
            (L("report_app"), "Morivia \(version) (\(build))"),
            (L("advanced_model"), Diagnostics.device()),
            (L("advanced_screen"), Diagnostics.screen()),
        ]
        let lines: [(String, String)] = raw.map { pair in (pair.0, oneLine(pair.1)) }.filter { !$0.1.trimmed.isEmpty }
        let title: String = [request.title, request.subtitle?.trimmed.nilIfEmpty].compactMap { $0 }.joined(separator: "  ·  ")
        let report = Diagnostics.ProblemReport(time: nowMs(), reason: reason, title: title, lines: lines)
        let saved: Bool = Diagnostics.saveReport(report)
        app.showNotice(saved ? "report_saved" : "report_save_failed")
    }

    private func oneLine(_ text: String) -> String {
        text.replacingOccurrences(of: #"\s*\n\s*"#, with: "  ·  ", options: .regularExpression)
    }
}

/// 1:02:03 or 4:05.
func playerClock(_ ms: Int64) -> String {
    let total: Int = Int(max(0, ms) / 1000)
    let h: Int = total / 3600
    let m: Int = total % 3600 / 60
    let s: Int = total % 60
    if h > 0 { return String(format: "%d:%02d:%02d", h, m, s) }
    return String(format: "%d:%02d", m, s)
}

/// The clock in the corner.
func timeOfDay(_ date: Date = Date()) -> String {
    let format = DateFormatter()
    format.locale = Strings.locale
    format.dateStyle = .none
    format.timeStyle = .short
    return format.string(from: date)
}

/// "Ends at 22:47": when the video ends if it plays on from here at this speed.
func endsAt(leftMs: Int64, speed: Float) -> String {
    let rate: Double = Double(max(speed, 0.1))
    let at = Date().addingTimeInterval(Double(leftMs) / 1000 / rate)
    return L("player_ends_at", timeOfDay(at))
}
