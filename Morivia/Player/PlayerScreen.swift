import SwiftUI
import AVFoundation

/// The side panels the player's buttons open.
enum PlayerPanel: Equatable {
    case subtitles, audio, speed, aspect, sources, chapters, episodes, party, more

    /// The focus key of the button that opens it.
    var button: String {
        switch self {
        case .subtitles: return "button.subtitles"
        case .audio: return "button.audio"
        case .speed: return "button.speed"
        case .aspect: return "button.aspect"
        case .sources: return "button.sources"
        case .chapters: return "button.chapters"
        case .episodes: return "button.episodes"
        case .party: return "button.party"
        case .more: return "button.more"
        }
    }
}

/// The dialogs the player opens over the picture.
private enum PlayerDialog: Equatable {
    case report, line, external
}

/// What the pause screen waits on: any change starts the wait over.
private struct PauseWatch: Equatable {
    let playing: Bool
    let touch: Int
    let panel: PlayerPanel?
    let buffering: Bool
}

/**
 * The player: AVPlayer (or MPV) with Morivia's own controls. With the controls hidden, OK or Play/Pause pauses and
 * plays, Left and Right jump 10 seconds and Up or Down bring the controls. With them shown, the timeline has the focus:
 * Left and Right jump 10 seconds, holding them 30 seconds a step, and Down reaches the buttons (Play, Next episode,
 * Subtitles, Audio, Speed, Aspect, Sources, Chapters, Episodes, Watch party, More). Back closes a panel, then the pause
 * screen, then the controls, and then leaves. Intro, recap and credits can be skipped, Up next counts down to the next
 * episode, and a few seconds into a pause the title's details show. The port of `PlayerScreen` and `MpvScreen`.
 */
struct PlayerScreen: View {
    let request: PlayRequest
    @Environment(AppModel.self) private var app
    @State private var engine = PlayerEngine()
    @State private var controls = true
    @State private var panel: PlayerPanel?
    @State private var hideTask: Task<Void, Never>?
    @FocusState private var focus: String?
    @State private var segments: [SkipSegment] = []
    /// What IntroDB, AniSkip and Anime-Skip know; chapter names fill in the kinds they lack.
    @State private var databaseSegments: [SkipSegment] = []
    @State private var skipped: Set<SkipSegment> = []
    @State private var upNextCancelled = false
    @State private var countdown = 0
    @State private var recommendationsDismissed = false
    /// A while into a pause the picture dims and shows what is being watched.
    @State private var pauseScreen = false
    /// Counts the viewer's presses, so the waits that follow them start over.
    @State private var touch = 0
    @State private var infoShown = false
    @State private var statsShown = false
    @State private var infoLines: [InfoLine] = []
    @State private var dialog: PlayerDialog?
    /// Syncing to a line: where the video was when the viewer heard it, and the file's lines to pick from.
    @State private var lineHeardAt: Int64?
    @State private var fileLines: [SubtitleSync.Line] = []
    /// Where the viewer marked an intro to start, for IntroDB.
    @State private var introFrom: Int64?
    /// Holding Left or Right on the timeline: the direction, how many steps came close together and when the last did.
    @State private var heldForward: Bool?
    @State private var heldSteps = 0
    @State private var lastStep = Date.distantPast
    /// The Simkl rewatch question was answered (or not needed) for this play.
    @State private var rewatchAsked = false
    /// Lining the add-on subtitle up with the video's own subtitles, while it runs and a while after.
    @State private var sync: SubtitleSyncJob?
    @State private var syncTask: Task<Void, Never>?
    /// Files already matched by themselves, so each is matched once.
    @State private var autoSynced: Set<String> = []

    private static let seekStep: Double = 10
    private static let longSeekStep: Double = 30
    /// Steps closer together than this count as the key being held.
    private static let holdGap: TimeInterval = 0.3
    /// After this many repeats a held key makes the long steps.
    private static let holdAfter = 3
    private static let upNextSeconds = 10
    private static let skipKey = "skip"
    private static let upNextKey = "upnext"
    private static let retryKey = "retry"
    private static let barKey = "bar"
    private static let playKey = "button.play"
    private static let nextKey = "button.next"
    private static let controlsFor: Duration = .seconds(4)
    private static let pauseScreenAfter: Duration = .seconds(5)
    private static let surface = "surface"
    private static let delayStepMs: Int64 = 250
    private static let audioStepMs = 50
    private static let lineReachMs: Int64 = 60_000
    /// How long a film plays before its subtitles are matched by themselves, so there is speech to compare.
    private static let autoSyncAfter: Duration = .seconds(15)
    static let speeds: [Float] = [0.25, 0.5, 0.75, 1, 1.25, 1.5, 1.75, 2]

    private var positionMs: Int64 { Int64(engine.position * 1000) }
    private var durationMs: Int64 { Int64(engine.duration * 1000) }

    /// The part being played that can be jumped over.
    private var segment: SkipSegment? {
        let at: Int64 = positionMs
        return segments.first { at >= $0.startMs && at < $0.endMs - 1_500 }
    }

    /// Up next shows: near the end of an episode with another after it, unless the viewer said no.
    private var upNext: Bool {
        guard durationMs >= PlayerEngine.clipBelowMs, request.nextVideo != nil, request.meta != nil, app.settings.autoplayNext else { return false }
        let near: Bool = engine.ended || (engine.hasStarted && positionMs >= upNextAt(app.settings.upNextAt, durationMs: durationMs))
        return near && !upNextCancelled
    }

    /// After a few episodes in a row started by Up next, "Still watching?" asks first.
    private var askStill: Bool {
        let after: Int = app.settings.stillWatchingAfter
        return upNext && after >= 1 && after <= app.autoEpisodes
    }

    /// After a film: a few titles like it, along the bottom.
    private var recommend: Bool {
        engine.ended && durationMs >= PlayerEngine.clipBelowMs && !recommendationsDismissed && request.meta?.type == "movie" && panel == nil
    }

    private var hasEpisodes: Bool {
        guard let meta = request.meta, request.video != nil else { return false }
        return !meta.videos.isEmpty
    }

    /// Track rewatches, Semi-automatic: when a new run of something already watched starts, Simkl asks once whether
    /// to count it again when it finishes.
    private var askRewatch: Bool {
        guard !rewatchAsked, engine.hasStarted, request.startMs <= 0, let meta = request.meta, meta.id.hasPrefix("tt"),
              let id = request.videoId else { return false }
        guard app.simkl.connected, app.settings.simklRewatch == ProfileSettings.rewatchSemi else { return false }
        return app.history.isWatched(id)
    }

    /// Near the end of an episode with another after it, so the next one's sources can be asked for already.
    private var nearEnd: Bool {
        guard request.nextVideo != nil, durationMs > 0, positionMs > 0 else { return false }
        return durationMs - positionMs < preloadBeforeEndMs
    }

    var body: some View {
        let shown: Bool = (controls || engine.error != nil) && !recommend && !pauseScreen
        return lifecycle(sourceWatchers(playbackWatchers(watchers(stage(shown), shown: shown))))
    }

    /// Another source when this one does not start, the next episode's sources near the end, and matching the
    /// add-on subtitle by itself.
    private func sourceWatchers<V: View>(_ content: V) -> some View {
        content
        .task(id: engine.usingMpv) {
            // A source Morivia picked itself gets a set time to start before the next one is tried; MPV taking over
            // starts the time again.
            guard request.auto else { return }
            let seconds: Int = app.settings.rules.startSeconds
            try? await Task.sleep(for: .seconds(seconds))
            if Task.isCancelled { return }
            if !engine.hasStarted && engine.error == nil { _ = tryAnotherSource(request, app: app) }
        }
        .onChange(of: nearEnd) { _, now in
            guard now, let meta = request.meta, let next = request.nextVideo, app.settings.rules.preloadNext else { return }
            app.streams.preload(meta, next)
        }
        .task(id: "\(engine.hasStarted)|\(engine.chosenAddon?.url ?? "")") {
            // Matches an add-on's subtitle file to the film once by itself, when the profile asks for it, against
            // the video's own subtitles. A match against the speech is not on the Apple TV.
            guard engine.hasStarted, let file = engine.chosenAddon, app.settings.autoSyncSubtitles,
                  !autoSynced.contains(file.url), sync == nil, engine.builtInSubtitle != nil else { return }
            try? await Task.sleep(for: Self.autoSyncAfter)
            if Task.isCancelled || sync != nil || engine.chosenAddon != file { return }
            autoSynced.insert(file.url)
            startSync()
        }
    }

    /// The picture and everything drawn over it.
    private func stage(_ shown: Bool) -> some View {
        ZStack {
            Color.black.ignoresSafeArea()
            videoView
            SubtitleLayer(text: engine.subtitleText, lift: shown ? dp(190) : dp(44))
            overlays
            if engine.buffering && engine.error == nil {
                MoriviaSpinner()
                startNoteView
            }
            controlsLayer
                .opacity(shown ? 1 : 0)
                .animation(.easeOut(duration: railMotion), value: shown)
                .disabled(!shown || panel != nil || recommend)
            skipButton(shown)
            PartyPlayback(request: request, hooks: hooks, started: engine.hasStarted, controls: shown,
                          quiet: panel == nil && !upNext && engine.error == nil && !recommend && !pauseScreen,
                          restoreFocus: { focus = controls ? Self.barKey : Self.surface })
            if upNext, !askStill, let next = request.nextVideo {
                UpNextCard(video: next, seconds: countdown, focus: $focus, focusKey: Self.upNextKey) { openNext() }
                    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottomTrailing)
                    .transition(.opacity)
            }
            if recommend, let meta = request.meta {
                FilmRecommendations(meta: meta)
                    .transition(.opacity)
            }
            if let panel {
                panelView(panel)
                    .transition(.move(edge: .trailing).combined(with: .opacity))
            }
        }
    }

    /// The dialogs, the skip times and matching the TV to the picture.
    private func watchers<V: View>(_ content: V, shown: Bool) -> some View {
        content
        .animation(.easeOut(duration: railMotion), value: recommend)
        .animation(.easeOut(duration: railMotion), value: pauseScreen)
        .onChange(of: shown) { _, lifted in engine.liftSubtitles(lifted) }
        .fullScreenCover(isPresented: Binding(get: { askStill || dialog != nil || askRewatch }, set: { _ in })) {
            dialogView
                .environment(app)
                .presentationBackground(.clear)
        }
        .task(id: durationMs > 0) {
            guard durationMs > 0, let meta = request.meta, let video = request.video else { return }
            databaseSegments = await SkipDatabase.segments(meta, video, durationMs: durationMs, animeSkipId: app.settings.animeSkipId)
        }
        .onChange(of: engine.picture) { _, format in
            guard format.height > 0 else { return }
            DisplayMatch.apply(frameRate: format.frameRate, height: format.height, width: format.width,
                               range: VideoRange.of(gamma: format.gamma, dolbyVision: false),
                               matchFrameRate: app.settings.matchFrameRate, matchResolution: app.settings.matchResolution)
        }
        .onDisappear { DisplayMatch.reset() }
        .onChange(of: SegmentInputs(database: databaseSegments, chapters: engine.chapters, durationMs: durationMs), initial: true) { _, inputs in
            let fromChapters: [SkipSegment] = chapterSegments(inputs.chapters, durationMs: inputs.durationMs).filter { part in
                !inputs.database.contains { $0.kind == part.kind }
            }
            segments = inputs.database + fromChapters
            if inputs.durationMs > 0 { noteCredits(request, segments: segments, durationMs: inputs.durationMs) }
        }
        .onChange(of: segment) { _, now in
            guard let now else {
                if focus == Self.skipKey { focus = controls ? Self.barKey : Self.surface }
                return
            }
            if engine.hasStarted && app.settings.skipsAutomatically(now.kind) && !skipped.contains(now) {
                skip(now)
            } else if !controls && panel == nil && !pauseScreen {
                focus = Self.skipKey
            }
        }
    }

    /// Up next, the pause screen, the info overlay, the tracking reports and where the focus goes as playback changes.
    private func playbackWatchers<V: View>(_ content: V) -> some View {
        content
        .task(id: upNext && !askStill) {
            guard upNext && !askStill else { return }
            focus = Self.upNextKey
            countdown = Self.upNextSeconds
            while countdown > 0 {
                try? await Task.sleep(for: .seconds(1))
                if Task.isCancelled { return }
                // The countdown waits while the video is paused.
                if engine.playing || engine.ended { countdown -= 1 }
            }
            app.autoEpisodes += 1
            openNext()
        }
        .task(id: PauseWatch(playing: engine.playing, touch: touch, panel: panel, buffering: engine.buffering)) {
            await waitForPauseScreen()
        }
        .task(id: infoShown) {
            guard infoShown else { return }
            while !Task.isCancelled {
                infoLines = await engine.infoLines()
                try? await Task.sleep(for: .seconds(2))
            }
        }
        .onChange(of: engine.playing) { _, now in
            // The connected tracking accounts hear what plays and when it pauses.
            if now || engine.hasStarted { report(now ? "start" : "pause") }
            if now && controls && panel == nil { restartHideTimer() }
        }
        .onChange(of: engine.hasStarted) { _, now in
            if now { SourceHealth.worked(request.stream.addon) }
            if now && controls && panel == nil && engine.error == nil { focusBar() }
        }
        .onChange(of: engine.error) { _, now in
            guard now != nil else { return }
            // A source Morivia picked itself that will not start: the list takes the next one.
            if !engine.hasStarted && tryAnotherSource(request, app: app) { return }
            controls = true
            hideTask?.cancel()
            focus = Self.retryKey
        }
        .onChange(of: engine.ended) { _, now in
            if now { controls = true }
        }
    }

    /// Starting and stopping, the remote, and the surface that takes the keys while the controls are hidden.
    private func lifecycle<V: View>(_ content: V) -> some View {
        content
        .animation(.easeOut(duration: railMotion), value: panel)
        .onAppear {
            focus = Self.surface
            Task { await engine.start(request, app: app) }
            showControls()
        }
        .onDisappear {
            syncTask?.cancel()
            partyVideoClosing(request, party: app.party, state: hooks.current())
            report("stop")
            engine.stop()
        }
        .onPlayPauseCommand { togglePlay() }
        .onExitCommand { back() }
        .overlay(alignment: .topLeading) {
            // The video surface: takes the arrows and OK while the controls are hidden.
            Color.clear
                .frame(width: 1, height: 1)
                .focusable(panel == nil && !recommend)
                .focused($focus, equals: Self.surface)
                .onMoveCommand { direction in surfaceMove(direction) }
                .onTapGesture { togglePlay() }
        }
        .onChange(of: focus) { _, now in
            // Moving between the controls keeps them up a while longer.
            guard let now, now != Self.surface, controls else { return }
            restartHideTimer()
            touch += 1
        }
    }

    // MARK: Layers

    @ViewBuilder
    private var videoView: some View {
        if engine.usingMpv, let mpv = engine.mpv {
            MpvLayer(engine: mpv).ignoresSafeArea()
        } else {
            VideoLayer(player: engine.player, gravity: engine.gravity)
                .scaleEffect(CGFloat(engine.aspect.zoom))
                .ignoresSafeArea()
        }
    }

    @ViewBuilder
    private var overlays: some View {
        if pauseScreen {
            PauseScreen(request: request)
        }
        if infoShown && engine.hasStarted && !pauseScreen {
            InfoOverlay(lines: infoLines)
                .padding(.top, dp(88))
                .padding(.trailing, dp(40))
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topTrailing)
        }
        RatingNotice(request: request, started: engine.hasStarted && !controls)
            .padding(.top, dp(48))
            .padding(.leading, dp(56))
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
            .opacity(pauseScreen ? 0 : 1)
        if statsShown && engine.hasStarted && !pauseScreen && !engine.usingMpv {
            StatsOverlay(engine: engine)
                .padding(.top, dp(88))
                .padding(.leading, dp(40))
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        }
        if let state = sync?.state {
            SyncChip(state: state)
        }
    }

    /// The shade, the title and the clock, and either the timeline with its buttons or what to do after an error.
    private var controlsLayer: some View {
        // Over an HDR picture the controls are drawn softer, when the profile asks for it.
        let glare: Bool = app.settings.dimControlsOnHdr && engine.hdr
        return ZStack {
            LinearGradient(stops: [
                .init(color: Color.black.opacity(0.6), location: 0),
                .init(color: .clear, location: 0.28),
                .init(color: .clear, location: 0.5),
                .init(color: Color.black.opacity(0.88), location: 1),
            ], startPoint: .top, endPoint: .bottom)
            .ignoresSafeArea()
            .allowsHitTesting(false)
            topRow
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
            if engine.error != nil {
                errorBlock
            } else {
                pausedMark
                bottomBlock
                    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottomLeading)
            }
        }
        .opacity(glare ? 0.65 : 1)
    }

    private var topRow: some View {
        HStack(alignment: .top, spacing: dp(24)) {
            VStack(alignment: .leading, spacing: 0) {
                Text(request.title).font(MoriviaText.title).foregroundStyle(.white).lineLimit(1)
                if let subtitle = request.subtitle?.trimmed.nilIfEmpty {
                    Text(subtitle).font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary).lineLimit(1)
                }
            }
            Spacer(minLength: 0)
            Text(timeOfDay()).font(MoriviaText.heading).foregroundStyle(.white)
        }
        .padding(.horizontal, dp(56))
        .padding(.top, dp(40))
    }

    /// Try again, another source, the other engine, Report issue and Back.
    private var errorBlock: some View {
        let others: Bool = playableCount(atLeast: 2) > 1
        let partyOn: Bool = app.party.code != nil
        return VStack(spacing: dp(24)) {
            Text(L("player_error")).font(MoriviaText.heading).foregroundStyle(.white)
            if let problem = engine.problem {
                Text(problem).font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary)
                    .multilineTextAlignment(.center)
            }
            HStack(spacing: dp(14)) {
                CapsuleButton(L("player_retry"), primary: true) { engine.retry(request, app: app) }
                    .focused($focus, equals: Self.retryKey)
                if others {
                    CapsuleButton(L("player_other_source")) { open(.sources) }
                }
                if engine.usingMpv {
                    CapsuleButton(L("player_switch_standard")) { engine.switchToStandard() }
                } else if !partyOn {
                    CapsuleButton(L("player_switch_mpv")) { engine.switchToMpv() }
                }
                CapsuleButton(L("report_issue")) { dialog = .report }
                CapsuleButton(L("player_back")) { app.playing = nil }
            }
            .focusSection()
        }
        .padding(.horizontal, dp(64))
    }

    /// What happens before the video can start, under the spinner, such as reading a disc image.
    @ViewBuilder
    private var startNoteView: some View {
        if let note = engine.startNote {
            Text(note)
                .font(MoriviaText.body)
                .foregroundStyle(MoriviaColors.textSecondary)
                .padding(.top, dp(140))
                .allowsHitTesting(false)
        }
    }

    @ViewBuilder
    private var pausedMark: some View {
        if !engine.playing && engine.hasStarted && !engine.buffering {
            Image(systemName: "pause.fill")
                .font(.system(size: dp(36), weight: .semibold))
                .foregroundStyle(.white)
                .frame(width: dp(84), height: dp(84))
                .background(Circle().fill(Color.black.opacity(0.4)))
                .allowsHitTesting(false)
        }
    }

    /// The timeline, the times under it and the buttons. They keep the media direction, so Left is always back.
    private var bottomBlock: some View {
        VStack(alignment: .leading, spacing: 0) {
            SeekBar(position: engine.position, duration: engine.duration, focused: focus == Self.barKey)
                .focusable(true)
                .focusEffectDisabled()
                .focused($focus, equals: Self.barKey)
                .onMoveCommand { direction in barMove(direction) }
                .onTapGesture { togglePlay() }
                .overlay {
                    SeekPreview(reader: previewReader, targetMs: positionMs, durationMs: durationMs,
                                waiting: engine.hasStarted && engine.buffering)
                }
            Spacer().frame(height: dp(10))
            timeRow
            Spacer().frame(height: dp(14))
            buttonRow
        }
        .padding(.horizontal, dp(56))
        .padding(.bottom, dp(32))
        .environment(\.layoutDirection, .leftToRight)
    }

    /// Pictures for the place jumped to; while MPV plays, only from a file AVFoundation reads too.
    private var previewReader: FrameReader? {
        guard let reader = engine.frames else { return nil }
        if engine.usingMpv && !reader.plainFile { return nil }
        return reader
    }

    private var timeRow: some View {
        let chapterTitle: String? = engine.chapters.last { $0.startMs <= positionMs }?.title
        let left: Int64 = max(0, durationMs - positionMs)
        return HStack(spacing: 0) {
            Text(playerClock(positionMs)).font(MoriviaText.small).foregroundStyle(.white)
            if let chapterTitle {
                Text("  ·  " + chapterTitle).font(MoriviaText.small).foregroundStyle(MoriviaColors.textSecondary).lineLimit(1)
            }
            Spacer(minLength: dp(12))
            if durationMs > 0 {
                Text("-" + playerClock(left) + "  ·  " + endsAt(leftMs: left, speed: engine.speed))
                    .font(MoriviaText.small).foregroundStyle(MoriviaColors.textSecondary)
            }
        }
    }

    /// Play, Next episode, then the panels in the shared order, each shown under the same conditions.
    private var buttonRow: some View {
        let going: Bool = engine.meantToPlay
        let speed: Float = engine.speed
        return HStack(spacing: dp(10)) {
            PlayerButton(symbol: going ? "pause.fill" : "play.fill", label: L(going ? "player_pause" : "player_play")) { togglePlay() }
                .focused($focus, equals: Self.playKey)
            if let meta = request.meta, let next = request.nextVideo {
                PlayerButton(symbol: "forward.end.fill", label: L("player_next")) { playNext(meta, next) }
                    .focused($focus, equals: Self.nextKey)
            }
            Spacer().frame(width: dp(14))
            panelButton(.subtitles, symbol: "captions.bubble", key: "player_subtitles")
            panelButton(.audio, symbol: "speaker.wave.2", key: "player_audio")
            panelButton(.speed, symbol: "gauge.with.dots.needle.50percent", key: "player_speed", badge: speed == 1 ? nil : speedLabel(speed))
            panelButton(.aspect, symbol: "aspectratio", key: "player_aspect")
            if playableCount(atLeast: 1) > 0 {
                panelButton(.sources, symbol: "square.stack.3d.up", key: "player_sources")
            }
            if !engine.chapters.isEmpty {
                panelButton(.chapters, symbol: "list.bullet", key: "player_chapters")
            }
            if hasEpisodes {
                panelButton(.episodes, symbol: "rectangle.stack", key: "player_episodes")
            }
            if partyButtonShown(app) {
                panelButton(.party, symbol: "person.2", key: "party_title", badge: partyBadge(app.party))
            }
            panelButton(.more, symbol: "ellipsis", key: "player_more")
            Spacer(minLength: 0)
        }
        .focusSection()
        .onMoveCommand { direction in
            if direction == .up { focus = Self.barKey }
        }
    }

    private func panelButton(_ which: PlayerPanel, symbol: String, key: String, badge: String? = nil) -> some View {
        PlayerButton(symbol: symbol, label: L(key), badge: badge) { open(which) }
            .focused($focus, equals: which.button)
    }

    @ViewBuilder
    private func skipButton(_ shown: Bool) -> some View {
        if let segment, engine.hasStarted, panel == nil, !upNext, engine.error == nil, !pauseScreen {
            CapsuleButton(L(skipLabel(segment.kind)), primary: true) { skip(segment) }
                .focused($focus, equals: Self.skipKey)
                .padding(.trailing, dp(56))
                .padding(.bottom, shown ? dp(190) : dp(48))
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottomTrailing)
                .transition(.opacity)
        }
    }

    // MARK: Dialogs

    @ViewBuilder
    private var dialogView: some View {
        if askStill {
            MoriviaDialog(width: dp(520), onDismiss: { stopWatching() }) {
                Text(L("still_title")).font(MoriviaText.title).foregroundStyle(.white)
                HStack(spacing: dp(12)) {
                    CapsuleButton(L("still_yes"), primary: true) {
                        app.autoEpisodes = 0
                        openNext()
                    }
                    CapsuleButton(L("still_stop")) { stopWatching() }
                }
            }
        } else if dialog == .external {
            PlayerChooser(internalToo: false, onDismiss: { dialog = nil }) { picked in
                dialog = nil
                if let target = ExternalPlayers.app(forChoice: picked) { openElsewhere(target) }
            }
        } else if askRewatch, let id = request.videoId {
            ChoiceDialog(title: L("simkl_rewatch_ask"), choices: [
                Choice(id: "yes", label: L("simkl_rewatch_yes")),
                Choice(id: "no", label: L("simkl_rewatch_no"))
            ], selected: "no", mark: false, onDismiss: { rewatchAsked = true }) { picked in
                app.simkl.chooseRewatch(id, count: picked == "yes")
                rewatchAsked = true
            }
        } else if dialog == .report {
            ReportIssueDialog(request: request, positionMs: positionMs, mpv: engine.usingMpv, error: engine.error) {
                dialog = nil
            }
        } else if dialog == .line, let heard = lineHeardAt {
            lineDialog(heard)
        }
    }

    /// The file's lines around the moment the viewer heard one; the one picked is lined up with that moment.
    private func lineDialog(_ heard: Int64) -> some View {
        let delay: Int64 = engine.subtitleDelayMs
        let lines: [SubtitleSync.Line] = fileLines
        let choices: [Choice] = lines.enumerated().map { i, line in
            Choice(id: String(i), label: line.text, detail: playerClock(line.startMs))
        }
        // The list opens on the line the present timing would show then.
        let closest: Int? = lines.indices.min { a, b in
            abs(lines[a].startMs + delay - heard) < abs(lines[b].startMs + delay - heard)
        }
        return ChoiceDialog(title: L("sync_sub_line_title"), choices: choices, selected: closest.map { String($0) },
                            onDismiss: { endLineSync() }) { id in
            if let index = Int(id), index < lines.count { engine.setSubtitleDelay(ms: heard - lines[index].startMs) }
            endLineSync()
        }
    }

    // MARK: Panels

    @ViewBuilder
    private func panelView(_ which: PlayerPanel) -> some View {
        switch which {
        case .subtitles:
            SubtitlePanel(engine: engine) { close() }
        case .audio:
            AudioPanel(engine: engine) { close() }
        case .speed:
            SpeedPanel(speed: engine.speed) { picked in
                engine.setSpeed(picked)
                announce()
                close()
            }
            .onExitCommand { close() }
        case .aspect:
            AspectPanel(aspect: engine.aspect, onPick: { mode in
                engine.setAspect(mode)
                close()
            }, onDismiss: { close() })
        case .sources:
            SourcesPanel(sources: playableSources(), current: request.stream, onPick: { stream in
                switchSource(stream)
            }, onDismiss: { close() })
        case .chapters:
            ChaptersPanel(chapters: engine.chapters, positionMs: positionMs, onPick: { chapter in
                close()
                engine.seek(toMs: chapter.startMs)
                announce()
            }, onDismiss: { close() })
        case .episodes:
            episodesPanel
        case .party:
            PartyPanel(request: request, hooks: hooks) { close() }
        case .more:
            morePanel
        }
    }

    @ViewBuilder
    private var episodesPanel: some View {
        if let meta = request.meta {
            EpisodesPanel(meta: meta, current: request.video, onPick: { video in
                close()
                if video.id != request.video?.id {
                    app.playing = nil
                    app.streams.open(meta, video)
                }
            }, onDismiss: { close() })
        }
    }

    private var morePanel: some View {
        let mpv: Bool = engine.usingMpv
        let engineLabel: String? = mpv ? L("player_switch_standard") : (app.party.code == nil ? L("player_switch_mpv") : nil)
        let syncRows: [Choice] = syncChoices()
        let withoutDolby: Bool = app.settings.withoutDolby(request.stream.identity)
        let dolbyOn: Bool? = withoutDolby || !engine.dolbyDecision.isEmpty ? !withoutDolby : nil
        return MorePanel(
            subtitleDelayMs: engine.subtitleDelayMs,
            infoShown: infoShown,
            statsShown: mpv ? nil : statsShown,
            nightLevel: mpv ? app.settings.nightLevel : nil,
            audioDelayMs: mpv ? app.settings.audioDelayMs : nil,
            engineLabel: engineLabel,
            dolbyOn: dolbyOn,
            syncRows: syncRows,
            markRows: markRows(),
            onPick: { key in pickMore(key) },
            onDismiss: { close() }
        )
    }

    /// The rows that line an add-on subtitle up: Stop while a match runs; otherwise by a line, and against the
    /// video's own subtitles when it has some. A speech match is not offered here.
    private func syncChoices() -> [Choice] {
        if sync != nil { return [Choice(id: "sync_stop", label: L("sync_sub_stop"))] }
        guard engine.chosenAddon != nil else { return [] }
        var rows: [Choice] = [Choice(id: "sync_line", label: L("sync_sub_line"), detail: L("sync_sub_line_sub"))]
        if engine.builtInSubtitle != nil { rows.append(Choice(id: "sync_builtin", label: L("sync_sub_builtin"))) }
        return rows
    }

    /// IntroDB marking rows, for an episode of a title with an IMDb id when the profile has an IntroDB key.
    private func markRows() -> [Choice] {
        let key: String = app.settings.introDbKey
        guard !key.isEmpty, let meta = request.meta, meta.id.hasPrefix("tt"), request.video?.episode != nil else { return [] }
        var rows: [Choice] = [Choice(id: "mark_intro_start", label: L("mark_intro_start"), detail: introFrom.map { playerClock($0) })]
        if introFrom != nil { rows.append(Choice(id: "mark_intro_end", label: L("mark_intro_end"))) }
        rows.append(Choice(id: "mark_outro", label: L("mark_outro")))
        return rows
    }

    private func pickMore(_ key: String) {
        switch key {
        case "info":
            infoShown.toggle()
            close()
        case "stats":
            statsShown.toggle()
            close()
        case "night":
            let level: Int = (app.settings.nightLevel + 1) % MorePanel.nightLevels
            app.settings.set("night_level", level)
            engine.mpv?.setNightLevel(level)
        case "engine":
            close()
            if engine.usingMpv { engine.switchToStandard() } else { engine.switchToMpv() }
        case "dolby":
            // Played again from here, so the new choice takes effect at once.
            close()
            let identity: String = request.stream.identity
            app.settings.setWithoutDolby(identity, !app.settings.withoutDolby(identity))
            engine.dolbyChoiceChanged()
        case "report":
            close()
            dialog = .report
        case "external":
            close()
            if engine.meantToPlay {
                engine.toggle()
                announce()
            }
            dialog = .external
        case "later":
            stopSync()
            engine.setSubtitleDelay(ms: engine.subtitleDelayMs + Self.delayStepMs)
        case "earlier":
            stopSync()
            engine.setSubtitleDelay(ms: engine.subtitleDelayMs - Self.delayStepMs)
        case "reset":
            stopSync()
            engine.setSubtitleDelay(ms: 0)
        case "sync_stop":
            close()
            stopSync()
        case "sync_builtin":
            close()
            startSync()
            if !engine.meantToPlay {
                engine.toggle()
                announce()
            }
        case "audio_later":
            changeAudioDelay(app.settings.audioDelayMs + Self.audioStepMs)
        case "audio_earlier":
            changeAudioDelay(app.settings.audioDelayMs - Self.audioStepMs)
        case "audio_reset":
            changeAudioDelay(0)
        case "sync_line":
            close()
            stopSync()
            startLineSync()
        default:
            if key.hasPrefix("mark_") {
                close()
                mark(key)
            }
        }
    }

    private func changeAudioDelay(_ ms: Int) {
        app.settings.changeAudioDelay(ms)
        engine.mpv?.setAudioDelay(ms: Int64(app.settings.audioDelayMs))
    }

    /// Marks where an intro starts and ends, or where the credits start, and sends it to IntroDB.
    private func mark(_ key: String) {
        let now: Int64 = positionMs
        if key == "mark_intro_start" {
            introFrom = now
            app.showNotice("mark_started")
            return
        }
        let intro: Bool = key == "mark_intro_end"
        let from: Int64 = intro ? (introFrom ?? now) : now
        let to: Int64 = intro ? now : durationMs
        let imdb: String? = request.meta?.id
        let season: Int? = request.video?.season
        let episode: Int? = request.video?.episode
        guard to - from >= 5000, let imdb, let season, let episode else {
            app.showNotice("mark_too_short")
            return
        }
        let apiKey: String = app.settings.introDbKey
        let model: AppModel = app
        Task {
            let taken: Bool = await SkipDatabase.submit(imdb: imdb, season: season, episode: episode, kind: intro ? "intro" : "outro",
                                                        startMs: from, endMs: to, key: apiKey)
            model.showNotice(taken ? "mark_sent" : "mark_failed")
        }
        introFrom = nil
    }

    /// Sync to a line: pauses, then lists the file's lines around this moment to pick the one just heard.
    private func startLineSync() {
        guard let sub = engine.chosenAddon else { return }
        let heard: Int64 = positionMs
        let delay: Int64 = engine.subtitleDelayMs
        if engine.meantToPlay {
            engine.toggle()
            announce()
        }
        lineHeardAt = heard
        Task {
            let all: [SubtitleSync.Line] = await subtitleLines(sub)
            // The lines the file has around that moment, allowing for it being some way off.
            let near: [SubtitleSync.Line] = all.filter { abs($0.startMs + delay - heard) <= Self.lineReachMs }
            if near.isEmpty {
                app.showNotice(all.isEmpty ? "sync_sub_no_file" : "sync_sub_no_line")
                endLineSync()
            } else {
                fileLines = near
                dialog = .line
            }
        }
    }

    private func endLineSync() {
        lineHeardAt = nil
        fileLines = []
        if dialog == .line { dialog = nil }
        if !engine.meantToPlay {
            engine.toggle()
            announce()
        }
    }

    /// Matches the add-on subtitle to the video's own subtitles while the video plays.
    private func startSync() {
        stopSync()
        guard let file = engine.chosenAddon else { return }
        let job = SubtitleSyncJob()
        sync = job
        syncTask = Task { await runSync(job, file) }
    }

    /// Ends a match that runs; the add-on subtitle comes back.
    private func stopSync() {
        sync?.abandoned = true
        syncTask?.cancel()
        syncTask = nil
        sync = nil
    }

    /**
     * Shows the video's own subtitle and notes, every step, whether it has words; the add-on file's cues are slid
     * over that until the answer is clear. The add-on subtitle then comes back, moved by what was found.
     */
    @MainActor
    private func runSync(_ job: SubtitleSyncJob, _ file: AddonSubtitle) async {
        var problem = "sync_sub_failed"
        var found: Int64? = nil
        let fileCues: [ClosedRange<Int64>]? = await SubtitleSyncJob.cues(file)
        if job.abandoned { return }
        if let cues = fileCues {
            if let option = engine.builtInSubtitle, let watcher = engine.watchBuiltIn(option) {
                let player: PlayerEngine = engine
                let step: Int = Int(SubtitleSync.stepMs)
                let sampler = Task { @MainActor in
                    while !Task.isCancelled {
                        if player.playing {
                            let atMs: Double = player.player.currentTime().seconds * 1000
                            if atMs.isFinite { job.add(timeMs: atMs, value: watcher.showing ? 1 : 0) }
                        }
                        try? await Task.sleep(for: .milliseconds(step))
                    }
                }
                found = await job.compare(cues) { !engine.ended && engine.selectedLegible == option }
                sampler.cancel()
                let viewerMoved: Bool = engine.selectedLegible != option
                engine.stopWatchingBuiltIn()
                // The add-on file comes back unless the viewer chose another subtitle meanwhile. A new task, as this
                // one may have been cancelled, which would stop the file loading.
                if !viewerMoved { Task { await engine.chooseAddon(file) } }
                if viewerMoved && !job.abandoned { stopSync() }
            }
        } else {
            problem = "sync_sub_no_file"
        }
        if job.abandoned || Task.isCancelled { return }
        if let found {
            engine.setSubtitleDelay(ms: found)
            job.state = .done(delayMs: found)
        } else {
            job.state = .failed(key: problem)
        }
        try? await Task.sleep(for: .seconds(6))
        if !Task.isCancelled && sync === job { sync = nil }
    }

    /// Hands what is playing to another app, from the link the player has; the player closes when the app took it.
    private func openElsewhere(_ target: ExternalPlayers.Target) {
        guard let link = engine.playingLink else { return }
        let model: AppModel = app
        let handed = PlayRequest(stream: request.stream, title: request.title, subtitle: request.subtitle, meta: request.meta,
                                 video: request.video, startMs: engine.hasStarted ? positionMs : request.startMs)
        let length: Int64 = durationMs
        Task { @MainActor in
            let outcome: AppModel.HandOver = await model.handOver(link: link, handed, to: target, lengthMs: length)
            if outcome == .opened {
                model.playing = nil
            } else {
                model.showNotice("notice_no_player_app")
            }
        }
    }

    // MARK: Sources

    /// Opens in the player: a web link, or a torrent or Usenet release through a debrid service.
    private func canPlay(_ s: Stream, _ debrid: DebridStore) -> Bool {
        guard debrid.offers(s) else { return false }
        return s.url != nil || (debrid.resolving && (s.isTorrent || s.isUsenet))
    }

    /// How many sources the player could switch to, counted only up to [atLeast]: the controls redraw often and only
    /// need to know whether there are any, so the full sorted list is made only for the panel.
    private func playableCount(atLeast: Int) -> Int {
        let debrid: DebridStore = app.debrid
        var count = 0
        for answer in app.streams.answers {
            for stream in answer.streams where canPlay(stream, debrid) {
                count += 1
                if count >= atLeast { return count }
            }
        }
        return count
    }

    /// The sources this title has that the player can switch to, in the profile's order; the filters are let go of
    /// when nothing passes them.
    private func playableSources() -> [Stream] {
        let debrid: DebridStore = app.debrid
        let all: [Stream] = app.streams.answers.flatMap { $0.streams }.filter { canPlay($0, debrid) }
        let rules: SourceRules = app.settings.rules
        let allowed: [Stream] = all.filter { rules.allows($0) }
        return rules.sorted(allowed.isEmpty ? all : allowed)
    }

    /// Plays another source from the same place. A source the viewer picked is never swapped for another by itself.
    private func switchSource(_ stream: Stream) {
        close()
        guard stream.id != request.stream.id else { return }
        let at: Int64 = engine.hasStarted ? positionMs : request.startMs
        app.streams.played = stream
        app.playing = PlayRequest(stream: stream, title: request.title, subtitle: request.subtitle, meta: request.meta,
                                  video: request.video, startMs: at, mpv: request.mpv)
    }

    // MARK: Actions

    private func skipLabel(_ kind: SkipSegment.Kind) -> String {
        switch kind {
        case .intro: return "skip_intro"
        case .recap: return "skip_recap"
        case .outro: return "skip_credits"
        }
    }

    private func skip(_ part: SkipSegment) {
        skipped.insert(part)
        engine.seek(toMs: part.endMs)
        announce()
        if focus == Self.skipKey { focus = controls ? Self.barKey : Self.surface }
    }

    /// The player as the watch party sees and moves it.
    private var hooks: PartyPlayerHooks {
        let engine: PlayerEngine = engine
        return PartyPlayerHooks(
            current: { PartyPlayerState(playing: engine.meantToPlay, positionMs: Int64(engine.position * 1000), rate: engine.speed) },
            seek: { engine.seek(toMs: $0) },
            setPlaying: { wanted in if wanted != engine.meantToPlay { engine.toggle() } },
            setRate: { engine.setSpeed($0) }
        )
    }

    private func announce() { announceToParty(request, party: app.party, state: hooks.current()) }

    /// Tells the connected tracking accounts what is playing and how far it has come.
    private func report(_ action: String) {
        app.reportPlayback(action, request, positionMs: positionMs, lengthMs: durationMs)
    }

    private func togglePlay() {
        engine.toggle()
        announce()
        showControls()
    }

    private func seek(by seconds: Double) {
        engine.seek(by: seconds)
        announce()
        showControls()
    }

    /// Left and Right on the timeline: 10 seconds a press, 30 once the key is held.
    private func step(forward: Bool) {
        let now = Date()
        if heldForward == forward && now.timeIntervalSince(lastStep) < Self.holdGap {
            heldSteps += 1
        } else {
            heldSteps = 0
        }
        heldForward = forward
        lastStep = now
        let size: Double = heldSteps > Self.holdAfter ? Self.longSeekStep : Self.seekStep
        seek(by: forward ? size : -size)
    }

    private func barMove(_ direction: MoveCommandDirection) {
        switch direction {
        case .left: step(forward: false)
        case .right: step(forward: true)
        case .down:
            focus = Self.playKey
            showControls()
        default:
            showControls()
        }
    }

    /// The arrows while the controls are hidden: Left and Right jump, Up and Down bring the controls.
    private func surfaceMove(_ direction: MoveCommandDirection) {
        touch += 1
        switch direction {
        case .left:
            seek(by: -Self.seekStep)
        case .right:
            seek(by: Self.seekStep)
        // A live channel: up and down change channel, as channel keys do.
        case .up where app.playingChannel != nil:
            app.stepChannel(1)
        case .down where app.playingChannel != nil:
            app.stepChannel(-1)
        default:
            showControls()
        }
    }

    /// Next episode from the controls: looks for its sources.
    private func playNext(_ meta: MetaDetail, _ next: Video) {
        app.playing = nil
        app.streams.open(meta, next, upNext: true)
    }

    /// Goes on to the next episode; this one counts as watched even when the card was used before the very end.
    private func openNext() {
        guard let meta = request.meta, let next = request.nextVideo else { return }
        engine.finish()
        app.playing = nil
        app.streams.open(meta, next, upNext: true)
    }

    private func stopWatching() {
        app.autoEpisodes = 0
        app.playing = nil
    }

    private func back() {
        if dialog != nil { return }
        if recommend {
            recommendationsDismissed = true
            focus = Self.surface
        } else if upNext {
            upNextCancelled = true
            focus = controls ? Self.barKey : Self.surface
        } else if panel != nil {
            close()
        } else if pauseScreen {
            pauseScreen = false
            showControls()
        } else if controls && engine.error == nil && engine.hasStarted {
            hideTask?.cancel()
            controls = false
            focus = Self.surface
        } else {
            app.playing = nil
        }
    }

    private func open(_ which: PlayerPanel) {
        panel = which
        hideTask?.cancel()
        touch += 1
    }

    private func close() {
        guard let was = panel else { return }
        panel = nil
        // After an error the buttons are gone, so Try again takes the focus back.
        focus = engine.error == nil ? was.button : Self.retryKey
        showControls()
    }

    /// Shows the controls; they hide again after a few seconds of playing without a press. Coming up from hidden, the
    /// timeline takes the focus.
    private func showControls() {
        let wasHidden: Bool = !controls
        controls = true
        pauseScreen = false
        touch += 1
        restartHideTimer()
        let idle: Bool = focus == nil || focus == Self.surface
        if (wasHidden || idle) && panel == nil && engine.hasStarted && engine.error == nil && !upNext && !recommend {
            focusBar()
        }
    }

    private func restartHideTimer() {
        hideTask?.cancel()
        hideTask = Task {
            try? await Task.sleep(for: Self.controlsFor)
            if Task.isCancelled { return }
            guard engine.playing, panel == nil, engine.error == nil, dialog == nil else { return }
            controls = false
            if focus != Self.skipKey && focus != Self.upNextKey { focus = Self.surface }
        }
    }

    /// The timeline takes the focus; again a moment later, as the first try can come before it is laid out.
    private func focusBar() {
        focus = Self.barKey
        Task {
            try? await Task.sleep(for: .milliseconds(80))
            if controls && panel == nil && (focus == nil || focus == Self.surface) { focus = Self.barKey }
        }
    }

    /// A few seconds into a pause, the picture dims and shows what is being watched.
    private func waitForPauseScreen() async {
        pauseScreen = false
        guard !engine.playing, engine.hasStarted, !engine.ended, engine.error == nil, !engine.buffering,
              panel == nil, dialog == nil, request.meta != nil else { return }
        try? await Task.sleep(for: Self.pauseScreenAfter)
        if Task.isCancelled { return }
        hideTask?.cancel()
        controls = false
        focus = Self.surface
        pauseScreen = true
    }
}

func speedLabel(_ speed: Float) -> String {
    let whole: Bool = speed.rounded() == speed
    let number: String = whole ? String(Int(speed)) : String(format: "%g", Double(speed))
    return number + "×"
}


/// AVPlayer and what the controls show of it, with Morivia's own subtitles and the video's tracks.
@MainActor @Observable
final class PlayerEngine {
    let player = AVPlayer()
    private(set) var position: Double = 0
    private(set) var duration: Double = 0
    private(set) var playing = false
    /// The viewer wants it playing: true while it buffers after a jump.
    private(set) var meantToPlay = true
    private(set) var buffering = true
    private(set) var error: String?
    private(set) var speed: Float = 1
    /// The video played to its end.
    private(set) var ended = false
    /// It has really started playing (the first moving picture).
    var hasStarted: Bool { started }

    /// Subtitle files the add-ons offer for this video.
    private(set) var addonSubtitles: [AddonSubtitle] = []
    private(set) var subtitlesLoading = false
    /// The add-on subtitle that is showing, drawn by Morivia.
    private(set) var chosenAddon: AddonSubtitle?
    private(set) var subtitleText = ""
    /// Seconds the subtitle words are moved: more shows them later.
    private(set) var subtitleDelay: Double = 0
    /// The video's own subtitle and audio tracks.
    private(set) var legible: AVMediaSelectionGroup?
    private(set) var audible: AVMediaSelectionGroup?
    private(set) var selectedLegible: AVMediaSelectionOption?
    private(set) var selectedAudible: AVMediaSelectionOption?
    private(set) var hideSoundDescriptions = false
    /// MPV plays this video instead of AVPlayer.
    private(set) var usingMpv = false
    /// MPV's sound and subtitle tracks, and the chosen ones by id.
    private(set) var mpvAudio: [MpvTrack] = []
    private(set) var mpvSubtitles: [MpvTrack] = []
    /// What the picture is, for matching the TV to it.
    private(set) var picture = PictureFormat()
    /// The video's chapters, when it has more than one.
    private(set) var chapters: [Chapter] = []
    /// Why the source cannot start, in words, such as a torrent with P2P turned off.
    private(set) var problem: String?
    /// What is happening before the video can start, such as reading a disc image's file list.
    private(set) var startNote: String?
    /// What was done with the video's Dolby Vision, for the playback report and the More panel; empty for other video.
    private(set) var dolbyDecision = ""
    /// Serves the film inside a disc image to the player.
    @ObservationIgnored private var disc: DiscProxy?
    @ObservationIgnored private var stopped = false
    /// MPV leaves the Dolby Vision metadata out, so only the HDR10 base layer shows.
    @ObservationIgnored private var stripDolby = false
    /// AVPlayer handed the video to MPV because of its Dolby Vision.
    @ObservationIgnored private var dolbyHandover = false
    @ObservationIgnored private var dolbyChecked = false
    @ObservationIgnored private(set) var mpv: MpvEngine?
    @ObservationIgnored private var mpvPoll: Task<Void, Never>?
    @ObservationIgnored private var request: PlayRequest?
    @ObservationIgnored private weak var app: AppModel?
    @ObservationIgnored private var link = ""
    /// Pictures for the place jumped to, for films that are one file on the web.
    private(set) var frames: FrameReader?
    /// Notes when the video's own subtitle shows words, while a subtitle match runs.
    @ObservationIgnored private var legibleWatcher: LegibleWatcher?

    @ObservationIgnored private var track: SubtitleTrack?
    @ObservationIgnored private var item: AVPlayerItem?
    @ObservationIgnored private var timeObserver: Any?
    @ObservationIgnored private var statusObservation: NSKeyValueObservation?
    @ObservationIgnored private var waitObservation: NSKeyValueObservation?
    @ObservationIgnored private var endObserver: NSObjectProtocol?
    /// Keeps how far the video has come in the profile's history; set when playback starts.
    @ObservationIgnored private var remember: (Int64, Int64) -> Void = { _, _ in }
    @ObservationIgnored private var savedAt: Double = 0
    private var started = false
    /// How the picture fills the screen.
    private(set) var aspect: AspectMode = .normal
    /// The picture is enlarged to fill the screen, cropping what sticks out.
    private(set) var fillsScreen = false
    /// What is measured while the video plays, for the statistics overlay and the last playback report.
    let stats = PlaybackStats()
    /// The standard player's picture and sound in words, with their bit rates, for the info overlay.
    @ObservationIgnored private var videoInfo = ""
    @ObservationIgnored private var audioInfo = ""

    /// Plays the source: a web link at once, a torrent or Usenet release once the debrid service gave its link.
    func start(_ request: PlayRequest, app: AppModel) async {
        hideSoundDescriptions = app.settings.hideSoundDescriptions
        if let meta = request.meta {
            let video: Video? = request.video
            let history: HistoryStore = app.history
            remember = { position, length in
                // Clips are not kept; a film or an episode is.
                guard length >= Self.clipBelowMs else { return }
                history.record(meta, video, position, length)
            }
        }
        problem = nil
        // With a debrid account a torrent is only ever played through it; peer-to-peer needs the setting, and a
        // torrent engine the Apple TV app does not have yet.
        if request.stream.url == nil && request.stream.isTorrent && !app.debrid.resolving {
            buffering = false
            if app.settings.p2pAllowed && tryAnotherSource(request, app: app) { return }
            let reason: String = L(app.settings.p2pAllowed ? "torrent_failed" : "torrent_off")
            problem = reason
            self.error = reason
            return
        }
        let link: String
        if let url = request.stream.url {
            link = url
        } else {
            do {
                link = try await app.debrid.resolve(request.stream, request.video)
            } catch {
                buffering = false
                self.error = (error as? DebridError)?.reason == .notCached ? L("streams_none") : L("player_retry")
                return
            }
        }
        var playLink: String = link
        var useMpv: Bool = request.mpv ?? app.settings.usesMpv(request.meta)
        // A disc image: its film is played from inside it, through MPV, which reads Blu-ray stream files.
        if UdfReader.isDiscImage(link) {
            startNote = L("disc_reading")
            let proxy: DiscProxy? = await Self.openDisc(link, headers: request.stream.headers)
            startNote = nil
            if stopped {
                proxy?.close()
                return
            }
            guard let proxy else {
                buffering = false
                if tryAnotherSource(request, app: app) { return }
                let reason: String = L("disc_failed")
                problem = reason
                self.error = reason
                return
            }
            disc = proxy
            playLink = proxy.address
            useMpv = request.mpv ?? true
        }
        app.lastStream = (link, request.stream.headers)
        self.request = request
        self.app = app
        self.link = playLink
        if request.meta != nil && frames == nil && disc == nil { frames = FrameReader.forUrl(link, headers: request.stream.headers) }
        if useMpv {
            startMpv(request, app: app, startMs: request.startMs)
            await loadAddonSubtitles(request, app: app)
            return
        }
        load(request, link: playLink, startMs: request.startMs)
        await chooseTracks(request, app: app)
    }

    /// Reads a disc image's file list and starts serving its film; nil when that cannot be done.
    private static func openDisc(_ link: String, headers: [String: String]) async -> DiscProxy? {
        do {
            return try await DiscProxy.open(link, headers: headers)
        } catch {
            return nil
        }
    }

    // MARK: Dolby Vision

    /// The profile's Dolby Vision decision for a track of [profile], with what this Apple TV can do.
    private func dolbyPlan(_ profile: Int) -> VideoPlan? {
        guard let request, let app else { return nil }
        let settings = app.settings
        let support: DolbySupport = DolbySupport.current()
        let choice: String = settings.dolbyChoice(request.stream.identity)
        return DolbyVision.plan(profile: profile, choice: choice, convert5: settings.convertProfile5,
                                dropHdr10Plus: settings.dropHdr10Plus, tvShows: support.screen,
                                decodes7: support.profile7, decodes8: support.profile8, canConvert: support.canConvert)
    }

    /// Reads the standard player's Dolby Vision profile and carries out the profile's choice for it. AVPlayer shows
    /// Dolby Vision as it is and cannot remove it, so for the HDR10 base layer MPV plays the video without the Dolby
    /// Vision metadata.
    private func checkDolby() async {
        guard !usingMpv, !dolbyChecked, let current = item, let request, let app else { return }
        dolbyChecked = true
        var found: (profile: Int, codecs: String)?
        let tracks: [AVAssetTrack] = (try? await current.asset.loadTracks(withMediaType: .video)) ?? []
        for track in tracks where found == nil {
            let formats: [CMFormatDescription] = (try? await track.load(.formatDescriptions)) ?? []
            for format in formats where found == nil {
                found = DolbyVision.read(format)
            }
        }
        guard let found, current === item, !usingMpv, let plan = dolbyPlan(found.profile) else { return }
        dolbyDecision = DolbyVision.decision(codecs: found.codecs, profile: found.profile, plan: plan)
        // MPV cannot keep in step with a watch party, so the video stays here then.
        guard app.party.code == nil else { return }
        if plan.asBaseLayer {
            stripDolby = true
            dolbyHandover = true
            switchToMpv()
            return
        }
        // Profile 5 has no normal picture inside: a device that cannot decode Dolby Vision shows it in the wrong
        // colours, so MPV rebuilds them, unless the viewer chose otherwise.
        let choice: String = app.settings.dolbyChoice(request.stream.identity)
        let support: DolbySupport = DolbySupport.current()
        if found.profile == 5 && !support.decodesDolby && choice != DolbyVision.pass && choice != DolbyVision.strip {
            dolbyHandover = true
            switchToMpv()
        }
    }

    /// The same for MPV, once it names the video's Dolby Vision profile.
    private func checkMpvDolby(_ engine: MpvEngine) async {
        guard let profile = await engine.dolbyProfile(), engine === mpv, let plan = dolbyPlan(profile) else { return }
        dolbyDecision = DolbyVision.decision(codecs: nil, profile: profile, plan: plan)
        if plan.asBaseLayer && !stripDolby {
            stripDolby = true
            engine.stripDolbyVision()
        }
    }

    /// The viewer turned Dolby Vision off or on for this file: it plays again from here with the new choice.
    func dolbyChoiceChanged() {
        guard let request, let app else { return }
        let off: Bool = app.settings.withoutDolby(request.stream.identity)
        if usingMpv && dolbyHandover && !off {
            stripDolby = false
            dolbyHandover = false
            switchToStandard()
            return
        }
        stripDolby = false
        retry(request, app: app)
    }

    // MARK: MPV

    /// Hands the video to MPV: chosen in Settings, or after AVPlayer could not open it.
    private func startMpv(_ request: PlayRequest, app: AppModel, startMs: Int64) {
        let settings = app.settings
        var options = MpvOptions()
        options.headers = request.stream.headers
        options.startMs = startMs
        options.audioLanguage = settings.wantedLanguage(settings.audioLanguage)
        options.subtitleLanguages = settings.wantedSubtitleLanguages
        options.subtitlesOff = settings.subtitleLanguage == ProfileSettings.languageOff
        options.subtitleScale = Double(settings.subtitleSize) / 100
        options.subtitleColor = mpvHex(subtitleColor(settings.subtitleColor))
        options.subtitleBold = settings.subtitleBold
        options.subtitleOutlineSize = settings.subtitleOutline ? 3 : 0
        options.subtitleBackground = settings.subtitleBackground
        options.subtitleRaise = settings.subtitleRaise
        options.hideSoundDescriptions = settings.hideSoundDescriptions
        options.downmix = settings.downmix
        options.assStyles = settings.assStyles
        let buffer: BufferChoices = settings.buffer
        options.bufferSeconds = buffer.aheadSeconds
        options.bufferMb = buffer.memoryMb > 0 ? buffer.memoryMb : 64
        options.stripDolbyVision = stripDolby
        dolbyChecked = false
        let engine = MpvEngine(url: link, options: options)
        mpv = engine
        usingMpv = true
        error = nil
        buffering = true
        engine.setNightLevel(settings.nightLevel)
        engine.setBoost(settings.volumeBoost)
        if settings.audioDelayMs != 0 { engine.setAudioDelay(ms: Int64(settings.audioDelayMs)) }
        if speed != 1 { engine.setSpeed(speed) }
        if aspect != .normal { setAspect(aspect) }
        mpvPoll?.cancel()
        mpvPoll = Task { [weak self] in
            var waited: Double = 0
            while !Task.isCancelled {
                try? await Task.sleep(for: .milliseconds(500))
                guard let self, let reading = await engine.snapshot() else { return }
                self.follow(reading, engine: engine)
                if !engine.started { waited += 0.5 }
                if !engine.started && (engine.failed || waited >= Self.mpvStartLimit) {
                    self.buffering = false
                    self.error = L("player_retry")
                    return
                }
            }
        }
    }

    private func follow(_ reading: (MpvState, [MpvTrack], [Chapter]), engine: MpvEngine) {
        let (state, tracks, found) = reading
        if found != chapters { chapters = found }
        let format = PictureFormat(frameRate: (state.frameRate * 1000).rounded() / 1000, width: state.width, height: state.height, gamma: state.gamma)
        if engine.started && format != picture { picture = format }
        if engine.started && !dolbyChecked {
            dolbyChecked = true
            Task { await checkMpvDolby(engine) }
        }
        if engine.started {
            let seconds: Double = Double(state.positionMs) / 1000
            if abs(seconds - position) >= 0.4 || seconds < position { position = seconds }
            if state.durationMs > 0 { duration = Double(state.durationMs) / 1000 }
            if !started { started = true }
            if abs(seconds - savedAt) >= Self.saveEvery {
                savedAt = seconds
                save(seconds)
            }
        }
        playing = engine.started && !state.paused && !state.buffering && !state.ended
        buffering = !engine.started || state.buffering
        if state.ended && !ended {
            ended = true
            let length: Int64 = Int64(duration * 1000)
            remember(length, length)
        }
        let audio: [MpvTrack] = tracks.filter { $0.type == "audio" }
        let subs: [MpvTrack] = tracks.filter { $0.type == "sub" }
        if audio != mpvAudio { mpvAudio = audio }
        if subs != mpvSubtitles { mpvSubtitles = subs }
    }

    func selectMpvAudio(_ id: Int) { mpv?.selectAudio(id) }

    func selectMpvSubtitle(_ id: Int) {
        chosenAddon = nil
        mpv?.selectSubtitle(id)
    }

    /// Lifts MPV's subtitles above the controls while they show.
    func liftSubtitles(_ lifted: Bool) { mpv?.setSubtitleLifted(lifted) }

    /// Plays the same source in MPV from where it is now: the viewer's choice, or after AVPlayer failed.
    func switchToMpv() {
        guard !usingMpv, let request, let app else { return }
        let at: Int64 = started ? Int64(position * 1000) : request.startMs
        let addon: AddonSubtitle? = chosenAddon
        tearDownStandard()
        legible = nil
        audible = nil
        selectedLegible = nil
        selectedAudible = nil
        track = nil
        subtitleText = ""
        startMpv(request, app: app, startMs: at)
        if let addon { Task { await chooseAddon(addon) } }
    }

    /// Plays the same source in AVPlayer again from where it is now: the viewer's choice in MPV.
    func switchToStandard() {
        guard usingMpv, let request, let app else { return }
        let at: Int64 = started ? Int64(position * 1000) : request.startMs
        let addon: AddonSubtitle? = chosenAddon
        mpvPoll?.cancel()
        mpvPoll = nil
        mpv?.release()
        mpv = nil
        usingMpv = false
        mpvAudio = []
        mpvSubtitles = []
        chosenAddon = nil
        error = nil
        buffering = true
        load(request, link: link, startMs: at)
        Task {
            await chooseTracks(request, app: app)
            if let addon { await chooseAddon(addon) }
        }
    }

    /// Try again: the same source in the same engine from where it was, with a fresh start of the engine.
    func retry(_ request: PlayRequest, app: AppModel) {
        error = nil
        buffering = true
        // The debrid service gave no link before, so everything starts over.
        guard self.request != nil, !link.isEmpty else {
            Task { await start(request, app: app) }
            return
        }
        let at: Int64 = started ? Int64(position * 1000) : request.startMs
        let addon: AddonSubtitle? = chosenAddon
        if usingMpv {
            mpvPoll?.cancel()
            mpv?.release()
            mpv = nil
            startMpv(request, app: app, startMs: at)
            if let addon { Task { await chooseAddon(addon) } }
            return
        }
        tearDownStandard()
        load(request, link: link, startMs: at)
        Task {
            await chooseTracks(request, app: app)
            if let addon { await chooseAddon(addon) }
        }
    }

    // MARK: Picture

    /// Whether the picture is HDR, as far as the engine has said.
    var hdr: Bool { picture.gamma == "pq" || picture.gamma == "hlg" }

    /// How AVPlayer lays the picture out for the chosen aspect.
    var gravity: AVLayerVideoGravity {
        if aspect == .stretch { return .resize }
        return fillsScreen ? .resizeAspectFill : .resizeAspect
    }

    /// Changes how the picture fills the screen. Filling crops what sticks out, so "fit width" fills only when the
    /// video is narrower than the screen, and "fit height" only when it is wider.
    func setAspect(_ mode: AspectMode) {
        aspect = mode
        let ratio: Double = pictureRatio()
        let screen: Double = 16.0 / 9.0
        let wide: Bool = ratio > screen + 0.01
        let narrow: Bool = ratio > 0 && ratio < screen - 0.01
        let fill: Bool = mode == .crop || (mode == .fitWidth && narrow) || (mode == .fitHeight && wide)
        fillsScreen = fill
        mpv?.setPicture(stretch: mode == .stretch, fill: fill, zoom: log2(mode.zoom))
    }

    private func pictureRatio() -> Double {
        if usingMpv {
            return picture.height > 0 ? Double(picture.width) / Double(picture.height) : 0
        }
        let size: CGSize = item?.presentationSize ?? .zero
        return size.height > 0 ? Double(size.width / size.height) : 0
    }

    // MARK: Info and statistics

    /// The lines of the info overlay: the source, the file, the picture and the sound.
    func infoLines() async -> [InfoLine] {
        guard let request else { return [] }
        let flatName: String = request.stream.name.replacingOccurrences(of: "\n", with: " ")
        let source: String = [request.stream.addon, flatName].filter { !$0.trimmed.isEmpty }.distinct { $0 }.joined(separator: " · ")
        if let mpv {
            var lines: [InfoLine] = [InfoLine(label: nil, value: "mpv"), InfoLine(label: nil, value: source)]
            if let video = await mpv.videoDescription() { lines.append(InfoLine(label: nil, value: video)) }
            if let audio = mpvAudio.first(where: { $0.selected }) {
                let details: String = mpvAudioDetails(audio)
                if !details.isEmpty { lines.append(InfoLine(label: nil, value: details)) }
            }
            return lines
        }
        await describeTracks()
        var lines: [InfoLine] = [InfoLine(label: L("info_source"), value: source)]
        if let file = request.stream.description.components(separatedBy: "\n").first?.trimmed.nilIfEmpty {
            lines.append(InfoLine(label: L("info_file"), value: file))
        }
        if !videoInfo.isEmpty { lines.append(InfoLine(label: L("info_video"), value: videoInfo)) }
        if !audioInfo.isEmpty { lines.append(InfoLine(label: L("info_audio"), value: audioInfo)) }
        return lines
    }

    /// "Dolby Digital Plus · 5.1": a sound track's format and channels, leaving out what its title already says.
    private func mpvAudioDetails(_ track: MpvTrack) -> String {
        var parts: [String] = []
        if let codec = mpvCodecName(track.codec) { parts.append(codec) }
        switch track.channels {
        case 0: break
        case 1: parts.append(L("player_channels_mono"))
        case 2: parts.append(L("player_channels_stereo"))
        case 6: parts.append("5.1")
        case 8: parts.append("7.1")
        default: parts.append(L("player_channels_count", track.channels))
        }
        let title: String = (track.title ?? "").lowercased()
        return parts.filter { !title.contains($0.lowercased()) }.joined(separator: " · ")
    }

    /// mpv's codec names, as people know them.
    private func mpvCodecName(_ codec: String?) -> String? {
        let name: String = (codec ?? "").trimmed.lowercased()
        switch name {
        case "": return nil
        case "eac3": return "Dolby Digital Plus"
        case "ac3": return "Dolby Digital"
        case "truehd": return "Dolby TrueHD"
        case "dts": return "DTS"
        case "aac": return "AAC"
        case "opus": return "Opus"
        case "flac": return "FLAC"
        case "vorbis": return "Vorbis"
        case "mp3": return "MP3"
        default: return name.uppercased()
        }
    }

    /// Reads the standard player's picture and sound formats from the file's tracks.
    private func describeTracks() async {
        guard let item else { return }
        var video = ""
        var audio = ""
        var videoLine = ""
        var audioLine = ""
        let unknown: String = L("player_unknown_language")
        let language: String? = selectedAudible.flatMap { $0.extendedLanguageTag ?? $0.locale?.identifier }
        for playing in item.tracks where playing.isEnabled {
            guard let asset = playing.assetTrack else { continue }
            let kind: AVMediaType = asset.mediaType
            let formats: [CMFormatDescription] = (try? await asset.load(.formatDescriptions)) ?? []
            let codec: String? = formats.first.map { Self.fourCC(CMFormatDescriptionGetMediaSubType($0)) }
            let dataRate: Float = (try? await asset.load(.estimatedDataRate)) ?? 0
            let bitrate: String? = dataRate > 0 ? String(format: "%.1f Mbit/s", locale: Locale(identifier: "en_US_POSIX"), Double(dataRate) / 1_000_000) : nil
            if kind == .video && video.isEmpty {
                let size: CGSize = (try? await asset.load(.naturalSize)) ?? .zero
                let fps: Float = (try? await asset.load(.nominalFrameRate)) ?? 0
                video = PlaybackStats.describeVideo(width: Int(size.width), height: Int(size.height), codec: codec, frameRate: Double(fps))
                videoLine = [video.nilIfEmpty, bitrate].compactMap { $0 }.joined(separator: " · ")
            } else if kind == .audio && audio.isEmpty {
                var channels = 0
                var sampleRate = 0
                if let first = formats.first, let basic = CMAudioFormatDescriptionGetStreamBasicDescription(first)?.pointee {
                    channels = Int(basic.mChannelsPerFrame)
                    sampleRate = Int(basic.mSampleRate)
                }
                audio = PlaybackStats.describeAudio(codec: codec, channels: channels, sampleRate: sampleRate)
                let name: String? = language.map { Languages.name($0, unknown: unknown) }
                audioLine = [name, audio.nilIfEmpty, bitrate].compactMap { $0 }.joined(separator: " · ")
            }
        }
        if !video.isEmpty { stats.videoChanged(video) }
        if !audio.isEmpty { stats.audioChanged(audio) }
        videoInfo = videoLine
        audioInfo = audioLine
    }

    private static func fourCC(_ code: FourCharCode) -> String {
        let bytes: [UInt8] = [UInt8((code >> 24) & 0xFF), UInt8((code >> 16) & 0xFF), UInt8((code >> 8) & 0xFF), UInt8(code & 0xFF)]
        return String(decoding: bytes, as: UTF8.self).trimmingCharacters(in: .whitespaces)
    }

    /// Reads the network speed and dropped pictures from AVPlayer's log, for the statistics overlay.
    func refreshStats() async {
        guard !usingMpv, let item else { return }
        if let events = item.accessLog()?.events, let last = events.last {
            let dropped: Int = events.reduce(0) { total, event in total + max(0, event.numberOfDroppedVideoFrames) }
            stats.droppedFramesCounted(dropped)
            let observed: Double = last.observedBitrate
            if observed.isFinite && observed > 0 { stats.bandwidthMeasured(Int64(observed)) }
        }
        if stats.video.isEmpty || stats.audio.isEmpty { await describeTracks() }
    }

    /// How much is ready ahead of the picture, in milliseconds.
    func bufferedAheadMs() -> Int64 {
        guard let item else { return 0 }
        let now: Double = player.currentTime().seconds
        for value in item.loadedTimeRanges {
            let range: CMTimeRange = value.timeRangeValue
            let start: Double = range.start.seconds
            let end: Double = range.end.seconds
            if now >= start - 0.5 && now <= end { return Int64(max(0, end - now) * 1000) }
        }
        return 0
    }

    /// The standard player showed its first picture: the formats and the file's chapters are read now.
    private func standardStarted() {
        stats.firstFrameShown()
        Task { await describeTracks() }
        guard chapters.isEmpty, let request else { return }
        let address: String = link
        let headers: [String: String] = request.stream.headers
        Task { [weak self] in
            let found: [Chapter] = await Chapters.read(address, headers: headers)
            guard let self, !self.usingMpv, self.chapters.isEmpty, found.count > 1 else { return }
            self.chapters = found
        }
    }

    /// What Settings → Advanced shows about the video just played.
    private func savePlaybackReport() {
        guard started, !usingMpv, let request, let app else { return }
        let buffer: BufferChoices = app.settings.buffer
        let memory: String = buffer.memoryMb > 0 ? "\(buffer.memoryMb) MB" : L("playback_language_auto")
        let firstFrame: String = stats.firstFrameMs >= 0 ? PlaybackStats.seconds(stats.firstFrameMs) : ""
        let lines: [(String, String)] = [
            (L("info_source"), request.stream.addon),
            (L("advanced_model"), Diagnostics.device()),
            (L("advanced_screen"), Diagnostics.screen()),
            (L("advanced_hdr"), Diagnostics.hdr().joined(separator: ", ")),
            (L("stats_video"), stats.video),
            (L("stats_video_decoder"), stats.videoDecoder),
            (L("playback_dolby"), dolbyDecision),
            (L("stats_audio"), stats.audio),
            (L("stats_audio_decoder"), stats.audioDecoder),
            (L("buffer_title"), "\(buffer.aheadSeconds) s · \(memory) · \(buffer.connections)×"),
            (L("stats_first_frame"), firstFrame),
            (L("stats_stalls"), "\(stats.rebuffers) · " + PlaybackStats.seconds(stats.rebufferMs)),
            (L("stats_dropped"), String(stats.droppedFrames)),
        ]
        Diagnostics.savePlayback(lines.filter { !$0.1.trimmed.isEmpty })
    }

    private func mpvHex(_ color: Color) -> String {
        let resolved = UIColor(color)
        var r: CGFloat = 0, g: CGFloat = 0, b: CGFloat = 0, a: CGFloat = 0
        resolved.getRed(&r, green: &g, blue: &b, alpha: &a)
        return String(format: "#FF%02X%02X%02X", Int(r * 255), Int(g * 255), Int(b * 255))
    }

    /// Subtitle files from every add-on that has them for this title or episode.
    private func loadAddonSubtitles(_ request: PlayRequest, app: AppModel) async {
        guard let meta = request.meta else { return }
        let type: String = meta.type
        let videoId: String = request.video?.id ?? meta.id
        let sources: [Addon] = app.addons.addons.filter { $0.serves("subtitles", type, videoId) }
        subtitlesLoading = !sources.isEmpty
        var found: [AddonSubtitle] = []
        await withTaskGroup(of: [AddonSubtitle].self) { group in
            for addon in sources {
                group.addTask { (try? await AddonStore.subtitles(addon, type, videoId)) ?? [] }
            }
            for await list in group { found.append(contentsOf: list) }
        }
        addonSubtitles = found.distinct { $0.url }
        subtitlesLoading = false
        // With the profile's language not in the video, the first add-on file in it.
        let settings = app.settings
        guard usingMpv, let first = settings.wantedSubtitleLanguages.first else { return }
        try? await Task.sleep(for: .seconds(2))
        let inVideo: Bool = mpvSubtitles.contains { Languages.matches($0.language, first) }
        if inVideo && !settings.addonSubtitlesFirst { return }
        if let sub = addonSubtitles.first(where: { Languages.matches($0.lang, first) }) { await chooseAddon(sub) }
    }

    private func load(_ request: PlayRequest, link: String, startMs: Int64) {
        guard let address = URL(string: link) else {
            error = link
            return
        }
        // The add-on's request headers go with every request for the video.
        var options: [String: Any] = [:]
        if !request.stream.headers.isEmpty { options["AVURLAssetHTTPHeaderFieldsKey"] = request.stream.headers }
        let newItem = AVPlayerItem(asset: AVURLAsset(url: address, options: options))
        item = newItem
        dolbyChecked = false
        statusObservation = newItem.observe(\.status) { [weak self] observed, _ in
            let status: AVPlayerItem.Status = observed.status
            let message: String = observed.error?.localizedDescription ?? ""
            let seconds: Double = observed.duration.seconds
            Task { @MainActor in
                guard let self else { return }
                if status == .failed { self.standardFailed(message) }
                if status == .readyToPlay {
                    self.duration = seconds.isFinite ? seconds : 0
                    Task { await self.checkDolby() }
                }
            }
        }
        waitObservation = player.observe(\.timeControlStatus) { [weak self] observed, _ in
            let status: AVPlayer.TimeControlStatus = observed.timeControlStatus
            Task { @MainActor in
                guard let self else { return }
                self.playing = status == .playing
                self.buffering = status == .waitingToPlayAtSpecifiedRate
                self.stats.bufferingChanged(status == .waitingToPlayAtSpecifiedRate)
            }
        }
        // A tenth of a second, so subtitle words come and go with the speech.
        let interval = CMTime(seconds: 0.1, preferredTimescale: 600)
        timeObserver = player.addPeriodicTimeObserver(forInterval: interval, queue: .main) { [weak self] time in
            let seconds: Double = time.seconds
            Task { @MainActor in self?.tick(seconds) }
        }
        endObserver = NotificationCenter.default.addObserver(forName: .AVPlayerItemDidPlayToEndTime, object: newItem, queue: .main) { [weak self] _ in
            Task { @MainActor in
                guard let self else { return }
                self.ended = true
                let length: Int64 = Int64(self.duration * 1000)
                self.remember(length, length)
            }
        }
        player.replaceCurrentItem(with: newItem)
        if startMs > 0 {
            player.seek(to: CMTime(value: startMs, timescale: 1000), toleranceBefore: .zero, toleranceAfter: .zero)
        }
        player.play()
    }

    /// AVPlayer could not open the source: MPV gets one go first when the profile allows it.
    private func standardFailed(_ message: String) {
        if !started, let request, let app, app.settings.mpvOnFail, request.mpv != false {
            switchToMpv()
            return
        }
        error = message
    }

    private func tick(_ seconds: Double) {
        if abs(seconds - position) >= 0.5 || seconds < position { position = seconds }
        if seconds > 0 && playing && !started {
            started = true
            standardStarted()
        }
        // Saved every few seconds, so a switched-off TV loses almost nothing.
        if started && abs(seconds - savedAt) >= Self.saveEvery {
            savedAt = seconds
            save(seconds)
        }
        guard let track else {
            if !subtitleText.isEmpty { subtitleText = "" }
            return
        }
        var words: String = track.text(at: seconds - subtitleDelay)
        if hideSoundDescriptions { words = withoutSoundDescriptions(words) }
        if words != subtitleText { subtitleText = words }
    }

    /// Finds the video's own tracks and the add-ons' subtitles, then picks them as the profile asks.
    private func chooseTracks(_ request: PlayRequest, app: AppModel) async {
        if let asset = item?.asset {
            legible = try? await asset.loadMediaSelectionGroup(for: .legible)
            audible = try? await asset.loadMediaSelectionGroup(for: .audible)
        }
        let settings = app.settings
        // Audio in the profile's language when the video has it.
        if let wanted = settings.wantedLanguage(settings.audioLanguage), let group = audible {
            if let option = group.options.first(where: { Languages.matches($0.extendedLanguageTag ?? $0.locale?.identifier, wanted) }) {
                selectAudio(option)
            }
        }
        if let group = audible { selectedAudible = item?.currentMediaSelection.selectedMediaOption(in: group) }
        // The video's own subtitles stay off until chosen, unless one is in the wanted language.
        if let group = legible { item?.select(nil, in: group) }
        selectedLegible = nil

        guard let meta = request.meta else { return }
        let type: String = meta.type
        let videoId: String = request.video?.id ?? meta.id
        let sources: [Addon] = app.addons.addons.filter { $0.serves("subtitles", type, videoId) }
        subtitlesLoading = !sources.isEmpty
        var found: [AddonSubtitle] = []
        await withTaskGroup(of: [AddonSubtitle].self) { group in
            for addon in sources {
                group.addTask { (try? await AddonStore.subtitles(addon, type, videoId)) ?? [] }
            }
            for await list in group { found.append(contentsOf: list) }
        }
        addonSubtitles = found.distinct { $0.url }
        subtitlesLoading = false

        let wanted: [String] = settings.wantedSubtitleLanguages
        guard let first = wanted.first else { return }
        let ownMatch: AVMediaSelectionOption? = legible?.options.first { option in
            Languages.matches(option.extendedLanguageTag ?? option.locale?.identifier, first)
        }
        let addonMatch: AddonSubtitle? = addonSubtitles.first { Languages.matches($0.lang, first) }
        if let ownMatch, !settings.addonSubtitlesFirst || addonMatch == nil {
            selectLegible(ownMatch)
        } else if let addonMatch {
            await chooseAddon(addonMatch)
        } else if wanted.count > 1 {
            let second: String = wanted[1]
            if let sub = addonSubtitles.first(where: { Languages.matches($0.lang, second) }) { await chooseAddon(sub) }
        }
    }

    func chooseAddon(_ sub: AddonSubtitle) async {
        if let mpv {
            chosenAddon = sub
            mpv.addSubtitle(sub.url, title: sub.addon, language: sub.lang)
            return
        }
        if let group = legible { item?.select(nil, in: group) }
        selectedLegible = nil
        chosenAddon = sub
        track = nil
        subtitleText = ""
        let loaded: SubtitleTrack? = try? await SubtitleFiles.load(sub)
        // Another choice may have been made while this one loaded.
        if chosenAddon == sub { track = loaded }
    }

    func selectLegible(_ option: AVMediaSelectionOption) {
        chosenAddon = nil
        track = nil
        subtitleText = ""
        guard let group = legible else { return }
        item?.select(option, in: group)
        selectedLegible = option
    }

    /// The video's own subtitle a match is made against: not a forced one when there is a choice. Nil in MPV.
    var builtInSubtitle: AVMediaSelectionOption? {
        guard !usingMpv, let group = legible else { return nil }
        let options: [AVMediaSelectionOption] = group.options
        let full: AVMediaSelectionOption? = options.first { !$0.hasMediaCharacteristic(.containsOnlyForcedSubtitles) }
        return full ?? options.first
    }

    /// Shows the video's own subtitle and reports when it has words; nil when no video is loaded.
    func watchBuiltIn(_ option: AVMediaSelectionOption) -> LegibleWatcher? {
        guard let item, !usingMpv else { return nil }
        stopWatchingBuiltIn()
        let watcher = LegibleWatcher()
        item.add(watcher.output)
        legibleWatcher = watcher
        selectLegible(option)
        return watcher
    }

    func stopWatchingBuiltIn() {
        guard let watcher = legibleWatcher else { return }
        item?.remove(watcher.output)
        legibleWatcher = nil
    }

    /// The web link being played, as the debrid service gave it when it did; nil before there is one.
    var playingLink: String? { link.isEmpty ? request?.stream.url : link }

    func subtitlesOff() {
        chosenAddon = nil
        mpv?.selectSubtitle(nil)
        track = nil
        subtitleText = ""
        if let group = legible { item?.select(nil, in: group) }
        selectedLegible = nil
    }

    func selectAudio(_ option: AVMediaSelectionOption) {
        guard let group = audible else { return }
        item?.select(option, in: group)
        selectedAudible = option
    }

    /// The subtitle delay in milliseconds: more shows the words later.
    var subtitleDelayMs: Int64 { Int64((subtitleDelay * 1000).rounded()) }

    func setSubtitleDelay(ms: Int64) {
        subtitleDelay = Double(ms) / 1000
        mpv?.setSubtitleDelay(ms: ms)
        if mpv == nil { tick(player.currentTime().seconds) }
    }

    func setSpeed(_ value: Float) {
        speed = value
        if let mpv {
            mpv.setSpeed(value)
            return
        }
        player.defaultRate = value
        if player.timeControlStatus != .paused { player.rate = value }
    }

    func toggle() {
        meantToPlay.toggle()
        if let mpv {
            mpv.setPaused(!meantToPlay)
            playing = meantToPlay
            return
        }
        // AVPlayer says itself whether it is paused, which a jump or a stall can change.
        meantToPlay = player.timeControlStatus == .paused
        if meantToPlay { player.playImmediately(atRate: speed) } else { player.pause() }
    }

    func seek(toMs ms: Int64) {
        let target: Double = Double(ms) / 1000
        stats.jumpedTo()
        position = target
        ended = false
        if let mpv {
            mpv.seek(toMs: ms)
            return
        }
        player.seek(to: CMTime(value: ms, timescale: 1000), toleranceBefore: .zero, toleranceAfter: .zero)
    }

    /// Counts the video as played to its end.
    func finish() {
        guard duration > 0 else { return }
        let length: Int64 = Int64(duration * 1000)
        remember(length, length)
        started = false
    }

    func seek(by seconds: Double) {
        let upper: Double = duration > 0 ? duration - 1 : .infinity
        let target: Double = max(0, min(upper, position + seconds))
        stats.jumpedTo()
        position = target
        if let mpv {
            mpv.seek(toMs: Int64(target * 1000))
            return
        }
        player.seek(to: CMTime(seconds: target, preferredTimescale: 600), toleranceBefore: .zero, toleranceAfter: .zero)
    }

    private func save(_ seconds: Double) {
        guard started, duration > 0, seconds.isFinite else { return }
        remember(Int64(seconds * 1000), Int64(duration * 1000))
    }

    func stop() {
        frames?.close()
        stopped = true
        disc?.close()
        disc = nil
        if let mpv {
            save(position)
            mpvPoll?.cancel()
            mpv.release()
            self.mpv = nil
            return
        }
        save(player.currentTime().seconds)
        savePlaybackReport()
        tearDownStandard()
    }

    private func tearDownStandard() {
        stopWatchingBuiltIn()
        player.pause()
        if let endObserver { NotificationCenter.default.removeObserver(endObserver) }
        endObserver = nil
        if let timeObserver { player.removeTimeObserver(timeObserver) }
        timeObserver = nil
        statusObservation = nil
        waitObservation = nil
        player.replaceCurrentItem(with: nil)
    }
}

extension PlayerEngine {
    /// Shorter than this is a clip, not kept in the history.
    static let clipBelowMs: Int64 = 3 * 60_000
    static let saveEvery: Double = 5
    /// How long MPV may take to start a source.
    static let mpvStartLimit: Double = 60
}

/// The picture's frame rate, size and transfer, as mpv reports them.
struct PictureFormat: Equatable {
    var frameRate: Double = 0
    var width: Int = 0
    var height: Int = 0
    var gamma = ""
}

/// What the skip buttons are worked out from.
private struct SegmentInputs: Equatable {
    let database: [SkipSegment]
    let chapters: [Chapter]
    let durationMs: Int64
}

/// The video drawn by MPV, on its Metal layer.
private struct MpvLayer: UIViewRepresentable {
    let engine: MpvEngine

    func makeUIView(context: Context) -> MpvVideoView { MpvVideoView(engine: engine) }

    func updateUIView(_ view: MpvVideoView, context: Context) {}
}

/// The video itself, drawn by an AVPlayerLayer.
private struct VideoLayer: UIViewRepresentable {
    let player: AVPlayer
    /// How the picture is laid out in the screen, for the chosen aspect.
    var gravity: AVLayerVideoGravity = .resizeAspect

    func makeUIView(context: Context) -> PlayerView {
        let view = PlayerView()
        view.playerLayer.player = player
        view.playerLayer.videoGravity = gravity
        return view
    }

    func updateUIView(_ view: PlayerView, context: Context) {
        view.playerLayer.player = player
        if view.playerLayer.videoGravity != gravity { view.playerLayer.videoGravity = gravity }
    }

    final class PlayerView: UIView {
        override class var layerClass: AnyClass { AVPlayerLayer.self }
        var playerLayer: AVPlayerLayer { layer as! AVPlayerLayer }
    }
}

/// The next episode's card in the corner at the end of an episode, with a countdown and Play now.
private struct UpNextCard: View {
    let video: Video
    let seconds: Int
    var focus: FocusState<String?>.Binding
    let focusKey: String
    let onPlay: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: dp(6)) {
            Text(L("player_up_next", seconds)).font(MoriviaText.small).foregroundStyle(MoriviaColors.textTertiary)
            let parts: [String] = [video.season.map { L("detail_season", $0) }, video.episode.map { L("detail_episode", $0) }].compactMap { $0 }
            Text(parts.joined(separator: "  ·  ")).font(MoriviaText.small).foregroundStyle(MoriviaColors.textSecondary)
            Text(video.title).font(MoriviaText.heading).foregroundStyle(.white).lineLimit(2)
            CapsuleButton(L("player_play_now"), primary: true, action: onPlay)
                .focused(focus, equals: focusKey)
                .padding(.top, dp(8))
        }
        .padding(dp(20))
        .frame(width: dp(340), alignment: .leading)
        .background(RoundedRectangle(cornerRadius: dp(20)).fill(MoriviaColors.dialog))
        .padding(.trailing, dp(56))
        .padding(.bottom, dp(150))
    }
}

/// After a film: a few titles like it along the bottom of the screen. With trailers on title pages on, the chosen
/// title's trailer plays after a 5 second count, full screen with sound; moving to another title, or pressing Trailer,
/// ends the counting for this film.
private struct FilmRecommendations: View {
    let meta: MetaDetail
    @Environment(AppModel.self) private var app
    @State private var titles: [MetaPreview] = []
    @State private var selected = 0
    @State private var autoOff = false
    @State private var countdown = 0
    @FocusState private var focus: String?

    private static let count = 5

    var body: some View {
        ZStack(alignment: .bottomLeading) {
            LinearGradient(stops: [.init(color: .clear, location: 0.35), .init(color: .black.opacity(0.95), location: 1)],
                           startPoint: .top, endPoint: .bottom)
                .ignoresSafeArea()
                .allowsHitTesting(false)
            if !titles.isEmpty {
                VStack(alignment: .leading, spacing: dp(14)) {
                    HStack(spacing: dp(24)) {
                        Text(L("player_recommended")).font(MoriviaText.rowTitle).foregroundStyle(.white)
                        CapsuleButton(countdown > 0 ? L("trailer_in", countdown) : L("detail_trailer")) {
                            autoOff = true
                            app.playTrailerOf(titles[selected])
                        }
                        .focused($focus, equals: "trailer")
                    }
                    .padding(.leading, dp(48))
                    .focusSection()
                    ScrollView(.horizontal) {
                        LazyHStack(spacing: dp(18)) {
                            ForEach(Array(titles.enumerated()), id: \.element.id) { index, title in
                                PosterCard(item: title, height: dp(150), onFocused: {
                                    if index != selected {
                                        selected = index
                                        autoOff = true
                                    }
                                }) {
                                    app.playing = nil
                                    app.streams.close()
                                    app.openTitle(title)
                                }
                                .focused($focus, equals: title.id)
                            }
                        }
                        .padding(.horizontal, dp(48))
                        .padding(.vertical, dp(4))
                    }
                    .scrollClipDisabled()
                    .focusSection()
                }
                .padding(.bottom, dp(36))
            }
        }
        .task(id: meta.id) {
            autoOff = !app.settings.trailerAutoplay
            let found: [MetaPreview] = await relatedTitles()
            titles = Array(found.prefix(6))
            // The player settles its own focus as the video ends, so this asks just after it.
            try? await Task.sleep(for: .milliseconds(150))
            focus = titles.first?.id
        }
        .task(id: "\(titles.count)|\(autoOff)") {
            countdown = 0
            guard !titles.isEmpty, !autoOff else { return }
            for n in stride(from: Self.count, through: 1, by: -1) {
                countdown = n
                try? await Task.sleep(for: .seconds(1))
                if Task.isCancelled { return }
            }
            countdown = 0
            if !autoOff && app.trailer == nil {
                autoOff = true
                app.playTrailerOf(titles[selected], auto: true)
            }
        }
    }

    /// Titles to suggest after a film, from the same service as "More like this" on the title's page.
    private func relatedTitles() async -> [MetaPreview] {
        let source: String = app.similarSource
        if source == ProfileSettings.similarTmdb {
            let extras = await app.tmdb.enrich(meta)
            return extras?.1.similar ?? []
        }
        if !meta.id.hasPrefix("tt") { return [] }
        return await app.related(source, meta.type, meta.id)
    }
}
