import SwiftUI

/// The source list for a movie or an episode: every add-on's answers, filterable by add-on, after the profile's
/// source rules, with the automatic start. The port of `StreamsScreen`.
struct StreamsScreen: View {
    @Environment(AppModel.self) private var app
    @Environment(\.moriviaSurfaces) private var surfaces
    @State private var filter = ""
    @State private var showFiltered = false
    @State private var autoPending = false
    /// A source waiting for the viewer to say which player opens it.
    @State private var choosing: PendingStart?
    /// A source on its way to another player app: its link is being made.
    @State private var handing: Task<Void, Never>?
    @FocusState private var focus: String?

    /// The same release group gets this long to answer before another source is taken.
    private static let groupWait: TimeInterval = 5

    var body: some View {
        let model = app.streams
        if let request = model.request {
            let answers: [AddonStreams] = model.answers
            let rules: SourceRules = app.settings.rules
            let debrid: DebridStore = app.debrid
            // Web links, and torrents a connected debrid service already holds. Never peer to peer.
            let listedAll: [Stream] = answers.flatMap { $0.streams }.filter { listed($0, debrid) }
            let passing: [Stream] = listedAll.filter { rules.allows($0) }
            let filteredOut: Int = listedAll.count - passing.count
            // Sources that start at once come first: web links, then torrents a debrid service already holds.
            let ruled: [Stream] = rules.sorted(showFiltered ? listedAll : passing)
            let ordered: [Stream] = ruled.filter { !waits($0, debrid) } + ruled.filter { waits($0, debrid) }
            // "Show hidden" lists everything, past the limits too.
            let playable: [Stream] = showFiltered ? ordered : rules.limited(ordered)
            let shown: [Stream] = playable.filter { filter.isEmpty || $0.addon == filter }
            let hiddenTorrents: Int = debrid.resolving ? 0 : answers.flatMap { $0.streams }.filter { $0.isTorrent }.count
            let hashes: [String] = debrid.resolving ? answers.flatMap { $0.streams }.compactMap { torrentHash($0) } : []
            let checking: Bool = debrid.canCheck && hashes.contains { !debrid.checked.contains($0.lowercased()) }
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
                    if (answers.count > 1 && !playable.isEmpty) || filteredOut > 0 {
                        ScrollView(.horizontal) {
                            HStack(spacing: dp(10)) {
                                SelectChip(text: "\(L("streams_all"))  \(playable.count)", selected: filter.isEmpty) { filter = "" }
                                if answers.count > 1 {
                                    ForEach(withAnswers, id: \.addon) { a in
                                        SelectChip(text: "\(a.addon)  \(a.streams.filter { playable.contains($0) }.count)", selected: filter == a.addon) {
                                            filter = a.addon
                                        }
                                    }
                                }
                                if filteredOut > 0 {
                                    SelectChip(text: L("streams_filtered", filteredOut), selected: showFiltered) { showFiltered.toggle() }
                                }
                            }
                        }
                        .scrollClipDisabled()
                        .focusSection()
                        Spacer().frame(height: dp(16))
                    }
                    if answers.isEmpty {
                        note(L("streams_no_addons"))
                    } else if shown.isEmpty && (model.loading || checking) {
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
                                    StreamRow(stream: stream, rules: rules, held: debrid.holds(stream), resolving: debrid.resolving) {
                                        start(request, stream, subtitle)
                                    }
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
            .overlay {
                if autoPending || handing != nil {
                    AutoStartCover { stopStarting() }
                }
            }
            .onExitCommand {
                if autoPending || handing != nil {
                    stopStarting()
                } else {
                    app.streams.close()
                }
            }
            .onAppear { if let played = model.played { focus = played.id } }
            .onDisappear { handing?.cancel() }
            // Starts again when the player hands back a source that would not start, so the next one is taken.
            .task(id: request.videoId + "|" + String(model.autoplayHandled)) { await autoStart(request, subtitle) }
            .task(id: hashes.count) { if !hashes.isEmpty { await app.debrid.checkCached(hashes) } }
            .fullScreenCover(isPresented: Binding(get: { choosing != nil }, set: { if !$0 { choosing = nil } })) {
                chooser(request)
                    .environment(app)
                    .presentationBackground(.clear)
            }
        }
    }

    /// Which player opens the source, asked with "Ask every time".
    @ViewBuilder
    private func chooser(_ request: StreamRequest) -> some View {
        if let pending = choosing {
            PlayerChooser(internalToo: true, onDismiss: { choosing = nil }) { picked in
                choosing = nil
                if let target = ExternalPlayers.app(forChoice: picked) {
                    openElsewhere(request, pending.stream, pending.subtitle, auto: pending.auto, target)
                } else {
                    play(request, pending.stream, pending.subtitle, auto: pending.auto, mpv: picked == ProfileSettings.playerMpv)
                }
            }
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

    /// Automatic start: waits for the add-ons' answers and starts the first source that fits. Autoplay modes start a
    /// source; so do the remembered link and the same release group of a series.
    private func autoStart(_ request: StreamRequest, _ subtitle: String?) async {
        let model = app.streams
        let settings = app.settings
        let rules: SourceRules = settings.rules
        let group: String? = rules.binge && request.video != nil ? settings.bingeFor(request.meta.id) : nil
        let remembered: Stream? = rules.reuseLast ? settings.lastLink(request.videoId) : nil
        let automatic: Bool = settings.autoplay != ProfileSettings.autoplayManual || (model.fromUpNext && group != nil) || remembered != nil
        guard automatic, !model.autoplayHandled else { return }
        autoPending = true
        if let remembered, plays(remembered, app.debrid), app.debrid.offers(remembered), !model.tried.contains(remembered.identity) {
            begin(request, remembered, subtitle)
            return
        }
        let rule: NSRegularExpression? = try? NSRegularExpression(pattern: settings.autoplayRegex, options: [.caseInsensitive])
        let began = Date()
        let deadline: Date = began.addingTimeInterval(TimeInterval(settings.sourceWaitSeconds))
        while autoPending && !Task.isCancelled {
            let all: [Stream] = model.answers.flatMap { $0.streams }
            let debrid: DebridStore = app.debrid
            let fitting: [Stream] = all.filter { plays($0, debrid) && debrid.offers($0) && rules.allows($0) && !model.tried.contains($0.identity) }
            let sortedFit: [Stream] = rules.sorted(fitting)
            let held: [Stream] = sortedFit.filter { !waits($0, debrid) } + sortedFit.filter { waits($0, debrid) }
            // An add-on whose sources failed to start twice in a row comes last.
            let steady: [Stream] = held.filter { !SourceHealth.shaky($0.addon) } + held.filter { SourceHealth.shaky($0.addon) }
            let candidates: [Stream] = rules.limited(steady)
            let sameGroup: Stream? = group.flatMap { key in candidates.first { ($0.addon + "\n" + ($0.bingeGroup ?? "")) == key } }
            let scoped: [Stream] = candidates.filter { rules.autoplayFrom($0) }
            var byMode: Stream? = nil
            if settings.autoplay == ProfileSettings.autoplayFirst {
                byMode = scoped.first
            } else if settings.autoplay == ProfileSettings.autoplayMatch, let rule {
                byMode = scoped.first { releaseFound(rule, $0.name + " " + $0.description) }
            }
            let groupWaitOver: Bool = group == nil || !model.loading || Date().timeIntervalSince(began) > Self.groupWait
            let pick: Stream? = sameGroup ?? (groupWaitOver ? byMode : nil)
            if let pick {
                begin(request, pick, subtitle)
                return
            }
            if !model.loading || Date() > deadline {
                model.autoplayHandled = true
                autoPending = false
                return
            }
            try? await Task.sleep(for: .milliseconds(200))
        }
    }

    /// Listed: a web link, or what a connected debrid service can open.
    private func listed(_ s: Stream, _ debrid: DebridStore) -> Bool {
        guard debrid.offers(s) else { return false }
        return s.url != nil || s.externalUrl != nil || s.ytId != nil || (debrid.resolving && (s.isTorrent || s.isUsenet))
    }

    /// Opens in the player: a web link, or a torrent or Usenet release through a debrid service.
    private func plays(_ s: Stream, _ debrid: DebridStore) -> Bool {
        s.url != nil || (debrid.resolving && (s.isTorrent || s.isUsenet))
    }

    /// A torrent no service has said it holds yet, while some service has said what it holds.
    private func waits(_ s: Stream, _ debrid: DebridStore) -> Bool {
        guard debrid.resolving, s.isTorrent, !debrid.cached.isEmpty, let hash = s.infoHash?.lowercased() else { return false }
        return !debrid.cached.contains(hash)
    }

    private func torrentHash(_ s: Stream) -> String? {
        if s.isTorrent { return s.infoHash }
        return s.debridLink?.hash
    }

    private func begin(_ request: StreamRequest, _ stream: Stream, _ subtitle: String?) {
        app.streams.autoplayHandled = true
        app.streams.tried.insert(stream.identity)
        autoPending = false
        start(request, stream, subtitle, auto: true)
    }

    /// Back, or "Show the list", while a source is being started by itself or handed to another app.
    private func stopStarting() {
        autoPending = false
        handing?.cancel()
        handing = nil
        app.streams.autoplayHandled = true
    }

    /// Opens a source as the profile's player choice says: "Ask every time" asks first, Infuse is given the link at
    /// once. Anime with its own player skips both, and so do a source that needs request headers, which another app
    /// cannot be given, and a video watched in a party, which only Morivia's own player keeps in step.
    private func start(_ request: StreamRequest, _ stream: Stream, _ subtitle: String?, auto: Bool = false) {
        let settings = app.settings
        let choice: String = settings.playerChoice
        let ownEngine: Bool = settings.animeEngine(request.meta) != nil || app.party.code != nil
        let elsewhere: Bool = !ownEngine && stream.headers.isEmpty && plays(stream, app.debrid)
        if elsewhere && choice == ProfileSettings.playerAsk {
            app.streams.played = stream
            choosing = PendingStart(stream: stream, subtitle: subtitle, auto: auto)
        } else if elsewhere && choice == ProfileSettings.playerExternal && (settings.playerChosen || ExternalPlayers.installed(.infuse)) {
            openElsewhere(request, stream, subtitle, auto: auto, .infuse)
        } else {
            play(request, stream, subtitle, auto: auto, mpv: nil)
        }
    }

    /// Hands the source to another app, starting where the viewer left off. When its link cannot be made, a source
    /// that Morivia picked itself gives way to the next one; otherwise a notice says what is wrong.
    private func openElsewhere(_ request: StreamRequest, _ stream: Stream, _ subtitle: String?, auto: Bool, _ target: ExternalPlayers.Target) {
        let model: AppModel = app
        let handed: PlayRequest = playRequest(request, stream, subtitle, auto: auto, mpv: nil)
        model.streams.played = stream
        model.settings.rememberStart(request.videoId, request.meta.id, stream)
        handing?.cancel()
        handing = Task { @MainActor in
            let outcome: AppModel.HandOver = await model.handOver(handed, to: target)
            if Task.isCancelled { return }
            handing = nil
            switch outcome {
            case .opened:
                SourceHealth.worked(stream.addon)
                focus = stream.id
            case .noApp:
                model.showNotice("notice_no_player_app")
            case .notReady:
                // The list must have seen that this start was dealt with before the next one is let in.
                try? await Task.sleep(for: .milliseconds(100))
                if model.streams.request == request, tryAnotherSource(handed, app: model) { return }
                model.showNotice(stream.url == nil ? "debrid_not_cached" : "player_error")
            }
        }
    }

    private func playRequest(_ request: StreamRequest, _ stream: Stream, _ subtitle: String?, auto: Bool, mpv: Bool?) -> PlayRequest {
        PlayRequest(stream: stream, title: request.meta.name, subtitle: subtitle, meta: request.meta, video: request.video,
                    startMs: app.history.resumeMs(request.videoId), mpv: mpv, auto: auto)
    }

    private func play(_ request: StreamRequest, _ stream: Stream, _ subtitle: String?, auto: Bool, mpv: Bool?) {
        app.streams.played = stream
        if plays(stream, app.debrid) {
            app.settings.rememberStart(request.videoId, request.meta.id, stream)
            app.playing = playRequest(request, stream, subtitle, auto: auto, mpv: mpv)
        } else if let id = stream.ytId {
            app.playTrailers([id])
        } else if let link = stream.externalUrl.flatMap(URL.init(string:)) {
            UIApplication.shared.open(link)
        }
    }
}

/// A source waiting in the player chooser, with how it was started.
private struct PendingStart {
    let stream: Stream
    let subtitle: String?
    let auto: Bool
}

/// One source: a quality badge, the add-on's name for it and its details, and the size.
private struct StreamRow: View {
    let stream: Stream
    let rules: SourceRules
    /// A debrid service has said it holds this torrent.
    let held: Bool
    let resolving: Bool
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
                    Text(stream.quality ?? kindBadge(stream.release.quality)).font(MoriviaText.body).foregroundStyle(badgeInk)
                    if let hdr = stream.hdr { Text(hdr).font(MoriviaText.small).foregroundStyle(badgeInk.opacity(0.8)) }
                }
                .frame(width: dp(78), height: dp(44))
                .background(RoundedRectangle(cornerRadius: dp(12)).fill(focused ? theme.accent : MoriviaColors.glassButton))
                VStack(alignment: .leading, spacing: dp(2)) {
                    if held {
                        Text(L("stream_cached"))
                            .font(MoriviaText.small)
                            .foregroundStyle(theme.isLight ? MoriviaColors.inkDark : .white)
                            .padding(.horizontal, dp(8))
                            .padding(.vertical, dp(1))
                            .background(RoundedRectangle(cornerRadius: dp(8)).fill(theme.accent))
                            .padding(.bottom, dp(1))
                    }
                    Text(title)
                        .font(MoriviaText.body).foregroundStyle(ink).lineLimit(1)
                    let opensElsewhere: Bool = stream.url == nil && !stream.isTorrent && !stream.isUsenet
                    let details: String = opensElsewhere ? L("streams_external") : (rules.detailsOf(stream) ?? stream.description)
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

    private var title: String {
        if let own = rules.nameOf(stream) { return own }
        var kind: String = ""
        if stream.isUsenet { kind = "Usenet" } else if stream.isTorrent { kind = resolving ? "Debrid" : "P2P" }
        let parts: [String] = [stream.addon, stream.name.replacingOccurrences(of: "\n", with: " "), kind]
        return parts.filter { !$0.trimmed.isEmpty }.distinct { $0 }.joined(separator: "  ·  ")
    }
}

/// With no resolution in its name, the badge names the kind of copy instead ("WEB", "BluRay").
private func kindBadge(_ quality: String) -> String {
    switch quality {
    case "BluRay REMUX": return "REMUX"
    case "WEB-DL", "WEBRip": return "WEB"
    case "HDRip", "HC HD-Rip": return "HD"
    case "DVDRip": return "DVD"
    case "HDTV": return "TV"
    case Release.unknown: return "—"
    default: return quality
    }
}

/// Shown while Morivia waits for the first source that fits, or makes a link for another player app; the button shows
/// the list instead.
private struct AutoStartCover: View {
    let onCancel: () -> Void
    @FocusState private var focused: Bool

    var body: some View {
        ZStack {
            Color.black.opacity(0.72).ignoresSafeArea()
            VStack(spacing: dp(18)) {
                MoriviaSpinner(size: dp(40))
                Text(L("streams_autoplay")).font(MoriviaText.heading).foregroundStyle(.white)
                CapsuleButton(L("streams_autoplay_cancel"), action: onCancel)
                    .focused($focused)
                    .padding(.top, dp(4))
            }
        }
        .onAppear { focused = true }
    }
}
