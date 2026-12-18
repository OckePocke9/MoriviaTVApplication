import SwiftUI

/// Home's row of new episodes from the series this profile follows. The port of `NewEpisodesRow`.
struct NewEpisodesRow: View {
    let episodes: [CalendarEpisode]
    @Environment(AppModel.self) private var app

    var body: some View {
        VStack(alignment: .leading, spacing: dp(10)) {
            Text(L("calendar_new_episodes")).font(MoriviaText.rowTitle).foregroundStyle(.white)
                .padding(.leading, dp(48))
            ScrollView(.horizontal) {
                LazyHStack(spacing: dp(18)) {
                    ForEach(episodes) { episode in
                        CalendarEpisodeCard(episode: episode, showDate: true)
                    }
                }
                .padding(.horizontal, dp(48))
                .padding(.vertical, dp(8))
            }
            .scrollClipDisabled()
            .focusSection()
        }
        .onAppear {
            let pictures: [String] = episodes.prefix(6).compactMap { $0.series.background ?? $0.series.poster }
            PictureCache.shared.prefetch(pictures)
        }
    }
}

/// An episode as a wide card, like the ones in Continue Watching: the series and the episode's number and name.
/// OK opens the series' page.
struct CalendarEpisodeCard: View {
    let episode: CalendarEpisode
    var showDate = true
    @Environment(AppModel.self) private var app
    @Environment(\.moriviaSurfaces) private var surfaces

    var body: some View {
        let video: Video = episode.video
        let number: String? = video.season.flatMap { s in video.episode.map { L("continue_episode", s, $0) } }
        let date: String? = showDate ? EpisodeCalendar.label(episode.day) : nil
        let badge: String = [number, date].compactMap { $0 }.joined(separator: "  ·  ")
        // The episode's own picture could give away what happens; the series' picture is shown instead.
        let art: String? = episode.series.background ?? episode.series.poster
        FocusButton(action: { app.openTitle(episode.series) }) { focused in
            VStack(alignment: .leading, spacing: 0) {
                ZStack(alignment: .topLeading) {
                    CachedPicture(url: art)
                    if !badge.isEmpty {
                        ArtBadge(text: badge).padding(dp(8))
                    }
                }
                .aspectRatio(16.0 / 9.0, contentMode: .fit)
                .background(surfaces.cardRest)
                .clipShape(RoundedRectangle(cornerRadius: dp(12)))
                .overlay(RoundedRectangle(cornerRadius: dp(12)).strokeBorder(focused ? Color.white : .clear, lineWidth: dp(2)))
                .scaleEffect(focusZoom(focused, 1.06, reduce: app.settings.reduceMotion))
                Spacer().frame(height: dp(10))
                Text(episode.series.name).font(MoriviaText.body)
                    .foregroundStyle(focused ? Color.white : MoriviaColors.textSecondary).lineLimit(1)
                Text(video.title.trimmed.isEmpty ? " " : video.title).font(MoriviaText.small)
                    .foregroundStyle(MoriviaColors.textTertiary).lineLimit(1)
            }
            .frame(width: dp(260), alignment: .leading)
            .animation(.easeOut(duration: focusDuration), value: focused)
            .accessibilityLabel(episode.series.name)
        }
    }
}
