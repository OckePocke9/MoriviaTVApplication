import SwiftUI
import AVFoundation

/// The side panels the player's buttons open.
enum PlayerPanel: Equatable {
    case subtitles, audio, speed, party
}

/**
 * The player: AVPlayer with Morivia's own controls (not AVPlayerViewController's). OK or Play/Pause pauses and plays,
 * Left and Right jump 10 seconds, Down reaches the buttons (Subtitles, Audio, Speed), Back closes a panel, hides the
 * controls and then leaves. Add-on subtitles are drawn by Morivia in the profile's style, with a delay to match the
 * speech. Intro, recap and credits can be skipped (or are, by the profile's choice), and at the end of an episode
 * Up next counts down to the next one. The port of the standard player in `PlayerScreen`.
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

    private static let seekStep: Double = 10
    private static let upNextSeconds = 10
    private static let skipKey = "skip"
    private static let upNextKey = "upnext"
    private static let controlsFor: Duration = .seconds(4)
    private static let surface = "surface"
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

    var body: some View {
        let shown: Bool = (controls || engine.error != nil || !engine.playing || panel != nil) && !recommend
        ZStack {
            Color.black.ignoresSafeArea()
            if engine.usingMpv, let mpv = engine.mpv {
                MpvLayer(engine: mpv).ignoresSafeArea()
            } else {
                VideoLayer(player: engine.player).ignoresSafeArea()
            }
            SubtitleLayer(text: engine.subtitleText, lift: shown ? dp(190) : dp(44))
            if engine.buffering && engine.error == nil {
                MoriviaSpinner()
            }
            if let error = engine.error {
                VStack(spacing: dp(18)) {
                    Text(L("player_error")).font(MoriviaText.title).foregroundStyle(.white)
                    Text(error).font(MoriviaText.small).foregroundStyle(MoriviaColors.textSecondary).lineLimit(3)
                        .multilineTextAlignment(.center)
                    if !engine.usingMpv {
                        CapsuleButton(L("player_switch_mpv"), primary: true) { engine.switchToMpv() }
                    }
                }
                .padding(dp(40))
                .frame(maxWidth: dp(600))
            }
            ControlsOverlay(request: request, engine: engine, focus: $focus, partyShown: partyButtonShown(app),
                            partyBadge: partyBadge(app.party)) { open($0) }
                .opacity(shown ? 1 : 0)
                .animation(.easeOut(duration: railMotion), value: shown)
                .disabled(panel != nil || recommend)
            if let segment, engine.hasStarted, panel == nil, !upNext, engine.error == nil {
                CapsuleButton(L(skipLabel(segment.kind)), primary: true) { skip(segment) }
                    .focused($focus, equals: Self.skipKey)
                    .padding(.trailing, dp(56))
                    .padding(.bottom, shown ? dp(190) : dp(48))
                    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottomTrailing)
                    .transition(.opacity)
            }
            PartyPlayback(request: request, hooks: hooks, started: engine.hasStarted, controls: shown,
                          quiet: panel == nil && !upNext && engine.error == nil && !recommend,
                          restoreFocus: { focus = Self.surface })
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
        .animation(.easeOut(duration: railMotion), value: recommend)
        .onChange(of: shown) { _, lifted in engine.liftSubtitles(lifted) }
        .fullScreenCover(isPresented: Binding(get: { askStill }, set: { _ in })) {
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
                if focus == Self.skipKey { focus = Self.surface }
                return
            }
            if engine.hasStarted && app.settings.skipsAutomatically(now.kind) && !skipped.contains(now) {
                skip(now)
            } else if !controls && panel == nil {
                focus = Self.skipKey
            }
        }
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
        .animation(.easeOut(duration: railMotion), value: panel)
        .onAppear {
            focus = Self.surface
            Task { await engine.start(request, app: app) }
            showControls()
        }
        .onDisappear {
            partyVideoClosing(request, party: app.party, state: hooks.current())
            engine.stop()
        }
        .onPlayPauseCommand { togglePlay() }
        .onExitCommand {
            if recommend {
                recommendationsDismissed = true
                focus = Self.surface
            } else if upNext {
                upNextCancelled = true
                focus = Self.surface
            } else if panel != nil {
                close()
            } else if focus != Self.surface && focus != nil {
                focus = Self.surface
                showControls()
            } else if controls && engine.playing && engine.error == nil {
                controls = false
            } else {
                app.playing = nil
            }
        }
        .overlay(alignment: .topLeading) {
            // The video surface: takes the arrows and OK while no button has focus.
            Color.clear
                .frame(width: 1, height: 1)
                .focusable(panel == nil && !recommend)
                .focused($focus, equals: Self.surface)
                .onMoveCommand { direction in
                    switch direction {
                    case .left:
                        engine.seek(by: -Self.seekStep)
                        announce()
                    case .right:
                        engine.seek(by: Self.seekStep)
                        announce()
                    // A live channel: up and down change channel, as the channel keys do on Android.
                    case .up where app.playingChannel != nil:
                        app.stepChannel(1)
                    case .down where app.playingChannel != nil:
                        app.stepChannel(-1)
                    case .down: focus = "button.subtitles"
                    default: break
                    }
                    showControls()
                }
                .onTapGesture { togglePlay() }
        }
        .onChange(of: focus) { _, now in if now != Self.surface && now != nil { showControls(keep: true) } }
    }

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
        if focus == Self.skipKey { focus = Self.surface }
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

    private func togglePlay() {
        engine.toggle()
        announce()
        showControls()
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
        case .party:
            PartyPanel(request: request, hooks: hooks) { close() }
        }
    }

    private func open(_ which: PlayerPanel) {
        panel = which
        hideTask?.cancel()
    }

    private func close() {
        let was: PlayerPanel? = panel
        panel = nil
        switch was {
        case .subtitles: focus = "button.subtitles"
        case .audio: focus = "button.audio"
        case .speed: focus = "button.speed"
        case .party: focus = "button.party"
        case nil: focus = Self.surface
        }
        showControls()
    }

    /// Shows the controls; they hide again after a while of playing, unless a button has focus ([keep]).
    private func showControls(keep: Bool = false) {
        controls = true
        hideTask?.cancel()
        if keep { return }
        hideTask = Task {
            try? await Task.sleep(for: Self.controlsFor)
            if !Task.isCancelled && engine.playing && panel == nil && (focus == Self.surface || focus == nil) { controls = false }
        }
    }
}

/// The title, the time and the progress bar over a shade at the bottom, with the player's buttons.
private struct ControlsOverlay: View {
    let request: PlayRequest
    let engine: PlayerEngine
    var focus: FocusState<String?>.Binding
    let partyShown: Bool
    let partyBadge: String?
    let onOpen: (PlayerPanel) -> Void
    @Environment(\.moriviaTheme) private var theme

    var body: some View {
        VStack(alignment: .leading, spacing: dp(10)) {
            Spacer()
            Text(request.title).font(MoriviaText.title).foregroundStyle(.white).lineLimit(1)
            if let subtitle = request.subtitle {
                Text(subtitle).font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary).lineLimit(1)
            }
            GeometryReader { geo in
                let share: Double = engine.duration > 0 ? min(1, max(0, engine.position / engine.duration)) : 0
                ZStack(alignment: .leading) {
                    Capsule().fill(Color.white.opacity(0.25))
                    Capsule().fill(theme.accent).frame(width: geo.size.width * share)
                }
            }
            .frame(height: dp(5))
            HStack {
                Image(systemName: engine.playing ? "pause.fill" : "play.fill").foregroundStyle(.white)
                Text(clock(engine.position)).font(MoriviaText.small).foregroundStyle(.white)
                Spacer()
                Text(clock(engine.duration)).font(MoriviaText.small).foregroundStyle(MoriviaColors.textSecondary)
            }
            HStack(spacing: dp(12)) {
                PlayerButton(symbol: "captions.bubble", label: L("player_subtitles")) { onOpen(.subtitles) }
                    .focused(focus, equals: "button.subtitles")
                PlayerButton(symbol: "speaker.wave.2", label: L("player_audio")) { onOpen(.audio) }
                    .focused(focus, equals: "button.audio")
                PlayerButton(symbol: "gauge.with.dots.needle.50percent", label: L("player_speed"),
                             badge: engine.speed == 1 ? nil : speedLabel(engine.speed)) { onOpen(.speed) }
                    .focused(focus, equals: "button.speed")
                if partyShown {
                    PlayerButton(symbol: "person.2", label: L("party_title"), badge: partyBadge) { onOpen(.party) }
                        .focused(focus, equals: "button.party")
                }
            }
            .padding(.top, dp(8))
            .focusSection()
            .onMoveCommand { direction in
                if direction == .up { focus.wrappedValue = "surface" }
            }
        }
        .padding(.horizontal, dp(48))
        .padding(.bottom, dp(36))
        .background(
            LinearGradient(colors: [.clear, .black.opacity(0.8)], startPoint: .center, endPoint: .bottom).ignoresSafeArea()
        )
    }

    private func clock(_ seconds: Double) -> String {
        guard seconds.isFinite, seconds > 0 else { return "0:00" }
        let s = Int(seconds)
        if s >= 3600 { return String(format: "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60) }
        return String(format: "%d:%02d", s / 60, s % 60)
    }
}

func speedLabel(_ speed: Float) -> String {
    let whole: Bool = speed.rounded() == speed
    let number: String = whole ? String(Int(speed)) : String(format: "%g", Double(speed))
    return number + "×"
}

/// A round glass button with an icon and its name; white in focus.
private struct PlayerButton: View {
    let symbol: String
    let label: String
    var badge: String? = nil
    let action: () -> Void

    var body: some View {
        FocusButton(action: action) { focused in
            HStack(spacing: dp(8)) {
                Image(systemName: symbol).font(.system(size: dp(15), weight: .semibold))
                Text(badge.map { label + "  " + $0 } ?? label).font(MoriviaText.small)
            }
            .foregroundStyle(focused ? MoriviaColors.inkDark : .white)
            .padding(.horizontal, dp(16))
            .frame(height: dp(40))
            .background(Capsule().fill(focused ? Color.white : MoriviaColors.glassButton))
            .animation(.easeOut(duration: focusDuration), value: focused)
        }
    }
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
    @ObservationIgnored private(set) var mpv: MpvEngine?
    @ObservationIgnored private var mpvPoll: Task<Void, Never>?
    @ObservationIgnored private var request: PlayRequest?
    @ObservationIgnored private weak var app: AppModel?
    @ObservationIgnored private var link = ""

    @ObservationIgnored private var track: SubtitleTrack?
    @ObservationIgnored private var item: AVPlayerItem?
    @ObservationIgnored private var timeObserver: Any?
    @ObservationIgnored private var statusObservation: NSKeyValueObservation?
    @ObservationIgnored private var waitObservation: NSKeyValueObservation?
    @ObservationIgnored private var endObserver: NSObjectProtocol?
    /// Keeps how far the video has come in the profile's history; set when playback starts.
    @ObservationIgnored private var remember: (Int64, Int64) -> Void = { _, _ in }
    @ObservationIgnored private var savedAt: Double = 0
    @ObservationIgnored private var started = false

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
        app.lastStream = (link, request.stream.headers)
        self.request = request
        self.app = app
        self.link = link
        if request.mpv ?? app.settings.usesMpv(request.meta) {
            startMpv(request, app: app, startMs: request.startMs)
            await loadAddonSubtitles(request, app: app)
            return
        }
        load(request, link: link)
        await chooseTracks(request, app: app)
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
        let engine = MpvEngine(url: link, options: options)
        mpv = engine
        usingMpv = true
        error = nil
        buffering = true
        engine.setNightLevel(settings.nightLevel)
        engine.setBoost(settings.volumeBoost)
        if settings.audioDelayMs != 0 { engine.setAudioDelay(ms: Int64(settings.audioDelayMs)) }
        if speed != 1 { engine.setSpeed(speed) }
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
        if engine.started {
            let seconds: Double = Double(state.positionMs) / 1000
            if abs(seconds - position) >= 0.4 || seconds < position { position = seconds }
            if state.durationMs > 0 { duration = Double(state.durationMs) / 1000 }
            started = true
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

    private func load(_ request: PlayRequest, link: String) {
        guard let address = URL(string: link) else {
            error = link
            return
        }
        // The add-on's request headers go with every request for the video.
        var options: [String: Any] = [:]
        if !request.stream.headers.isEmpty { options["AVURLAssetHTTPHeaderFieldsKey"] = request.stream.headers }
        let newItem = AVPlayerItem(asset: AVURLAsset(url: address, options: options))
        item = newItem
        statusObservation = newItem.observe(\.status) { [weak self] observed, _ in
            let status: AVPlayerItem.Status = observed.status
            let message: String = observed.error?.localizedDescription ?? ""
            let seconds: Double = observed.duration.seconds
            Task { @MainActor in
                guard let self else { return }
                if status == .failed { self.standardFailed(message) }
                if status == .readyToPlay { self.duration = seconds.isFinite ? seconds : 0 }
            }
        }
        waitObservation = player.observe(\.timeControlStatus) { [weak self] observed, _ in
            let status: AVPlayer.TimeControlStatus = observed.timeControlStatus
            Task { @MainActor in
                self?.playing = status == .playing
                self?.buffering = status == .waitingToPlayAtSpecifiedRate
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
        if request.startMs > 0 {
            player.seek(to: CMTime(value: request.startMs, timescale: 1000), toleranceBefore: .zero, toleranceAfter: .zero)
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
        if seconds > 0 && playing { started = true }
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
        // The video's own subtitles stay off until chosen, as on Android, unless one is in the wanted language.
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

    func moveSubtitles(by seconds: Double) {
        subtitleDelay = (subtitleDelay + seconds).rounded(toPlaces: 1)
        mpv?.setSubtitleDelay(ms: Int64(subtitleDelay * 1000))
        tick(player.currentTime().seconds)
    }

    func resetSubtitleDelay() {
        subtitleDelay = 0
        mpv?.setSubtitleDelay(ms: 0)
        tick(player.currentTime().seconds)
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
        if let mpv {
            save(position)
            mpvPoll?.cancel()
            mpv.release()
            self.mpv = nil
            return
        }
        save(player.currentTime().seconds)
        tearDownStandard()
    }

    private func tearDownStandard() {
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

private extension Double {
    func rounded(toPlaces places: Int) -> Double {
        let factor: Double = pow(10, Double(places))
        return (self * factor).rounded() / factor
    }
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

    func makeUIView(context: Context) -> PlayerView {
        let view = PlayerView()
        view.playerLayer.player = player
        view.playerLayer.videoGravity = .resizeAspect
        return view
    }

    func updateUIView(_ view: PlayerView, context: Context) {
        view.playerLayer.player = player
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
            let found: [MetaPreview] = await app.tmdb.enrich(meta)?.1.similar ?? []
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
}
