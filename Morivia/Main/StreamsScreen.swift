import SwiftUI

/// The source list for a movie or an episode: every add-on's answers, filterable by add-on. The port of
/// `StreamsScreen`; autoplay, source rules and debrid come in later build steps.
struct StreamsScreen: View {
    @Environment(AppModel.self) private var app
    @Environment(\.moriviaSurfaces) private var surfaces
    @State private var filter = ""
    @FocusState private var focus: String?

    var body: some View {
        let model = app.streams
        if let request = model.request {
            let answers = model.answers
            // Only what opens in the player is listed: web links. Torrents wait for a debrid service.
            let playable = answers.flatMap(\.streams).filter { $0.url != nil || $0.externalUrl != nil }
            let shown = playable.filter { filter.isEmpty || $0.addon == filter }
            let hiddenTorrents = answers.flatMap(\.streams).filter(\.isTorrent).count
            let subtitle = episodeLine(request)
            ZStack(alignment: .topLeading) {
                surfaces.background.ignoresSafeArea()
                CachedPicture(url: request.meta.background ?? request.meta.poster)
                    .opacity(0.28)
                    .ignoresSafeArea()
                LinearGradient(stops: [
                    .init(color: surfaces.background, location: 0),
                    .init(color: surfaces.background.opacity(0.8), location: 0.7),
                    .init(color: surfaces.background.opacity(0.4), location: 1),
                ], startPoint: .leading, endPoint: .trailing)
                .ignoresSafeArea()

                VStack(alignment: .leading, spacing: 0) {
                    Text(L("streams_title")).font(MoriviaText.small).foregroundStyle(MoriviaColors.textTertiary)
                    Spacer().frame(height: dp(4))
                    Text(request.meta.name).font(MoriviaText.display).foregroundStyle(.white).lineLimit(1)
                    if let subtitle {
                        Text(subtitle).font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary).lineLimit(1)
                    }
                    Spacer().frame(height: dp(18))
                    let withAnswers = answers.filter { a in a.streams.contains { s in playable.contains(s) } }
                    if answers.count > 1 && !playable.isEmpty {
                        ScrollView(.horizontal) {
                            HStack(spacing: dp(10)) {
                                SelectChip(text: "\(L("streams_all"))  \(playable.count)", selected: filter.isEmpty) { filter = "" }
                                ForEach(withAnswers, id: \.addon) { a in
                                    SelectChip(text: "\(a.addon)  \(a.streams.filter { playable.contains($0) }.count)", selected: filter == a.addon) {
                                        filter = a.addon
                                    }
                                }
                            }
                        }
                        .scrollClipDisabled()
                        .focusSection()
                        Spacer().frame(height: dp(16))
                    }
                    if answers.isEmpty {
                        note(L("streams_no_addons"))
                    } else if shown.isEmpty && model.loading {
                        HStack(spacing: dp(14)) {
                            MoriviaSpinner(size: dp(24))
                            note(L("streams_looking"))
                        }
                    } else if shown.isEmpty {
                        note(L("streams_none"))
                        if hiddenTorrents > 0 { note(L("streams_torrents_hidden", hiddenTorrents)).padding(.top, dp(10)) }
                    } else {
                        ScrollView(.vertical) {
                            LazyVStack(spacing: dp(10)) {
                                ForEach(shown) { stream in
                                    StreamRow(stream: stream) { start(request, stream, subtitle) }
                                        .focused($focus, equals: stream.id)
                                }
                                if model.loading { MoriviaSpinner(size: dp(24)).padding(dp(12)) }
                                if hiddenTorrents > 0 { note(L("streams_torrents_hidden", hiddenTorrents)) }
                            }
                            .padding(.bottom, dp(48))
                        }
                        .scrollClipDisabled()
                        .focusSection()
                    }
                }
                .padding(.horizontal, dp(64))
                .padding(.top, dp(40))
            }
            .onExitCommand { app.streams.close() }
            .onAppear { if let played = model.played { focus = played.id } }
        }
    }

    private func note(_ text: String) -> some View {
        Text(text).font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary)
    }

    /// "Season 1  ·  Episode 3  ·  Title" for an episode, or nil for a movie.
    private func episodeLine(_ request: StreamRequest) -> String? {
        guard let video = request.video else { return nil }
        return [
            video.season.map { $0 == 0 ? L("detail_specials") : L("detail_season", $0) },
            video.episode.map { L("detail_episode", $0) },
            video.title.trimmed.isEmpty ? nil : video.title,
        ].compactMap { $0 }.joined(separator: "  ·  ")
    }

    private func start(_ request: StreamRequest, _ stream: Stream, _ subtitle: String?) {
        app.streams.played = stream
        if stream.url != nil {
            app.playing = PlayRequest(stream: stream, title: request.meta.name, subtitle: subtitle, meta: request.meta, video: request.video)
        } else if let id = stream.ytId {
            app.playTrailers([id])
        } else if let link = stream.externalUrl.flatMap(URL.init(string:)) {
            UIApplication.shared.open(link)
        }
    }
}

/// One source: a quality badge, the add-on's name for it and its details, and the size.
private struct StreamRow: View {
    let stream: Stream
    let onClick: () -> Void
    @Environment(\.moriviaTheme) private var theme
    @Environment(\.moriviaSurfaces) private var surfaces

    var body: some View {
        FocusButton(action: onClick) { focused in
            let ink: Color = focused ? MoriviaColors.inkDark : .white
            let soft: Color = focused ? MoriviaColors.inkDark.opacity(0.62) : MoriviaColors.textSecondary
            let badgeInk: Color = focused && theme.isLight ? MoriviaColors.inkDark : .white
            HStack(spacing: dp(18)) {
                VStack(spacing: 0) {
                    Text(stream.quality ?? "SD").font(MoriviaText.body).foregroundStyle(badgeInk)
                    if let hdr = stream.hdr { Text(hdr).font(MoriviaText.small).foregroundStyle(badgeInk.opacity(0.8)) }
                }
                .frame(width: dp(78), height: dp(44))
                .background(RoundedRectangle(cornerRadius: dp(12)).fill(focused ? theme.accent : MoriviaColors.glassButton))
                VStack(alignment: .leading, spacing: dp(2)) {
                    Text([stream.addon, stream.name.replacingOccurrences(of: "\n", with: " ")].filter { !$0.trimmed.isEmpty }
                        .joined(separator: "  ·  "))
                        .font(MoriviaText.body).foregroundStyle(ink).lineLimit(1)
                    let details = stream.url == nil ? L("streams_external") : stream.description
                    if !details.trimmed.isEmpty {
                        Text(details).font(MoriviaText.small).foregroundStyle(soft).lineLimit(2)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                if let size = stream.size { Text(size).font(MoriviaText.small).foregroundStyle(soft) }
            }
            .padding(.horizontal, dp(18))
            .padding(.vertical, dp(12))
            .frame(maxWidth: .infinity, minHeight: dp(72))
            .background(RoundedRectangle(cornerRadius: dp(18)).fill(focused ? Color.white : surfaces.cardRest))
            .animation(.easeOut(duration: focusDuration), value: focused)
        }
    }
}
