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
 * The player: AVPlayer, KSPlayer or MPV with Morivia's own controls. With the controls hidden, OK or Play/Pause pauses and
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
        .task(id: engine.kind) {
            // A source Morivia picked itself gets a set time to start before the next one is tried; another engine
            // taking over starts the time again.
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
            SubtitlePictures(pictures: engine.subtitlePictures, format: engine.picture, lifted: shown)
            SubtitleLayer(text: engine.subtitleText, lift: shown ? dp(190) : dp(44), hdr: engine.hdr, atTop: engine.subtitleAtTop)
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
            // AVPlayer's file tells the TV itself what it needs, before it starts.
            guard format.height > 0, engine.kind != .avplayer else { return }
            DisplayMatch.apply(frameRate: format.frameRate, height: format.height, width: format.width,
                               range: VideoRange.of(gamma: format.gamma, dolbyVision: false),
                               matchFrameRate: app.settings.matchFrameRate, matchResolution: app.settings.matchResolution)
            engine.waitForTv()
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
        // TRIAL ONLY, never on main.
        .task { await TrialPlay.watch(engine) }
        .overlay(alignment: .topLeading) {
            // The video surface: takes the arrows and OK while the controls are hidden.
            Color.clear
                .frame(width: 1, height: 1)
                .focusable(panel == nil && !recommend)
                .focused($focus, equals: Self.surface)
                .onMoveCommand { direction in surfaceMove(direction) }
                .onTapGesture { togglePlay() }
        }
        // After the surface: these two are only heard for what lies inside, and the surface has focus while the controls are hidden.
        .onPlayPauseCommand { togglePlay() }
        .onExitCommand { back() }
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
        if let mpv = engine.own as? MpvEngine {
            MpvLayer(engine: mpv).id(ObjectIdentifier(mpv)).ignoresSafeArea()
        } else if let ks = engine.own as? KsEngine {
            KsLayer(engine: ks).id(ObjectIdentifier(ks))
                .scaleEffect(CGFloat(engine.aspect.zoom))
                .ignoresSafeArea()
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
        if statsShown && engine.hasStarted && !pauseScreen && engine.tellsStats {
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
                // One button is enough here: MPV only where neither of the others is left.
                if let other = engine.others.first {
                    CapsuleButton(other.playWith) { engine.switchTo(other) }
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

    /// Pictures for the place jumped to; in KSPlayer and MPV only from a file AVFoundation reads too.
    private var previewReader: FrameReader? {
        guard let reader = engine.frames else { return nil }
        if engine.kind != .avplayer && !reader.plainFile { return nil }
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
            PlayerButton(icon: going ? MoriviaIcons.pause : MoriviaIcons.play, label: L(going ? "player_pause" : "player_play")) { togglePlay() }
                .focused($focus, equals: Self.playKey)
            if let meta = request.meta, let next = request.nextVideo {
                PlayerButton(icon: MoriviaIcons.next, label: L("player_next")) { playNext(meta, next) }
                    .focused($focus, equals: Self.nextKey)
            }
            Spacer().frame(width: dp(14))
            panelButton(.subtitles, MoriviaIcons.subtitles, key: "player_subtitles")
            panelButton(.audio, MoriviaIcons.audio, key: "player_audio")
            panelButton(.speed, MoriviaIcons.speed, key: "player_speed", badge: speed == 1 ? nil : speedLabel(speed))
            panelButton(.aspect, MoriviaIcons.aspect, key: "player_aspect")
            if playableCount(atLeast: 1) > 0 {
                panelButton(.sources, MoriviaIcons.sources, key: "player_sources")
            }
            if !engine.chapters.isEmpty {
                panelButton(.chapters, MoriviaIcons.chapters, key: "player_chapters")
            }
            if hasEpisodes {
                panelButton(.episodes, MoriviaIcons.episodes, key: "player_episodes")
            }
            if partyButtonShown(app) {
                panelButton(.party, MoriviaIcons.people, key: "party_title", badge: partyBadge(app.party))
            }
            panelButton(.more, MoriviaIcons.more, key: "player_more")
            Spacer(minLength: 0)
        }
        .focusSection()
        .onMoveCommand { direction in
            if direction == .up { focus = Self.barKey }
        }
    }

    private func panelButton(_ which: PlayerPanel, _ icon: MoriviaGlyph, key: String, badge: String? = nil) -> some View {
        PlayerButton(icon: icon, label: L(key), badge: badge) { open(which) }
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
            ReportIssueDialog(request: request, positionMs: positionMs, engine: engine.kind, error: engine.error) {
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
        let syncRows: [Choice] = syncChoices()
        let withoutDolby: Bool = app.settings.withoutDolby(request.stream.identity)
        let dolbyOn: Bool? = engine.dolbyChoosable && (withoutDolby || !engine.dolbyDecision.isEmpty) ? !withoutDolby : nil
        return MorePanel(
            subtitleDelayMs: engine.subtitleDelayMs,
            infoShown: infoShown,
            statsShown: engine.tellsStats ? statsShown : nil,
            nightLevel: engine.evensSound ? app.settings.nightLevel : nil,
            audioDelayMs: engine.movesSound ? app.settings.audioDelayMs : nil,
            engines: engine.others,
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
            engine.setNightLevel(level)
        case EngineKind.avplayer.rawValue, EngineKind.ksplayer.rawValue, EngineKind.mpv.rawValue:
            close()
            if let other = EngineKind(rawValue: key) { engine.switchTo(other) }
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
        engine.setAudioDelay(ms: Int64(app.settings.audioDelayMs))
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
                                  video: request.video, startMs: at, engine: request.engine)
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

/// The video drawn by KSPlayer, in a view of its own.
private struct KsLayer: UIViewRepresentable {
    let engine: KsEngine

    func makeUIView(context: Context) -> UIView {
        let holder = UIView()
        holder.backgroundColor = .black
        if let picture = engine.view {
            picture.frame = holder.bounds
            picture.autoresizingMask = [.flexibleWidth, .flexibleHeight]
            holder.addSubview(picture)
        }
        return holder
    }

    func updateUIView(_ view: UIView, context: Context) {}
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
