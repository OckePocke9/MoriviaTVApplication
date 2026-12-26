import AVFoundation
import MoriviaKS
import SwiftUI
import UIKit

/**
 * What plays the video and what the controls show of it: AVPlayer, KSPlayer or MPV, with Morivia's own subtitles and the video's
 * tracks. A source one of them cannot open goes on in the next, as EngineChoice says.
 */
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
    /// The words ask to stand at the top of the picture.
    private(set) var subtitleAtTop = false
    /// Subtitles that are pictures, as on discs.
    private(set) var subtitlePictures: [SubtitlePicture] = []
    /// Seconds the subtitle words are moved: more shows them later.
    private(set) var subtitleDelay: Double = 0
    /// The video's own subtitle and audio tracks.
    private(set) var legible: AVMediaSelectionGroup?
    private(set) var audible: AVMediaSelectionGroup?
    private(set) var selectedLegible: AVMediaSelectionOption?
    private(set) var selectedAudible: AVMediaSelectionOption?
    private(set) var hideSoundDescriptions = false
    /// Which engine plays the video.
    private(set) var kind = EngineKind.avplayer
    /// KSPlayer or MPV while one of them plays; nil in AVPlayer.
    private(set) var own: (any OwnEngine)?
    /// The sound and subtitle tracks KSPlayer or MPV lists.
    private(set) var ownSounds: [EngineTrack] = []
    private(set) var ownSubtitles: [EngineTrack] = []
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
    /// AVPlayer handed the video on because of its Dolby Vision.
    @ObservationIgnored private var dolbyHandover = false
    @ObservationIgnored private var dolbyChecked = false
    @ObservationIgnored private var poll: Task<Void, Never>?
    /// The engine playing has shown its first picture.
    @ObservationIgnored private var running = false
    @ObservationIgnored private var begunAt: TimeInterval = 0
    /// The engines that could not open the video, or could not show it as it should be.
    @ObservationIgnored private var tried: Set<EngineKind> = []
    /// Another engine takes over by itself: not once the viewer has chosen one here.
    @ObservationIgnored private var takesOver = true
    /// The file's kind, such as "mkv", when the link or the add-on tells.
    @ObservationIgnored private var fileType: String?
    /// The tracks the viewer chose, for the next engine; engines name them in ways of their own.
    @ObservationIgnored private var soundPick: TrackPick?
    @ObservationIgnored private var subtitlePick: TrackPick?
    /// The sound and the subtitle were set in the engine before, so they are carried on instead of decided again.
    @ObservationIgnored private var carriesTracks = false
    @ObservationIgnored private var tracksRead = false
    /// What shows by itself has been decided.
    @ObservationIgnored private var subtitleSettled = false
    @ObservationIgnored private var readings = 0
    /// Seconds KSPlayer has read ahead.
    @ObservationIgnored private var ahead: Double = 0
    @ObservationIgnored private var tvWait: Task<Void, Never>?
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
        SoundOutput.open(app.settings)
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
        // The player may have been closed while the link was made.
        if stopped { return }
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
        }
        app.lastStream = (link, request.stream.headers)
        self.request = request
        self.app = app
        self.link = playLink
        fileType = EngineChoice.fileType(link, [request.stream.description, request.stream.name])
        if request.meta != nil && frames == nil && disc == nil { frames = FrameReader.forUrl(link, headers: request.stream.headers) }
        begin(in: firstEngine(request, app), startMs: request.startMs)
        await loadAddonSubtitles(request, app: app)
    }

    private func firstEngine(_ request: PlayRequest, _ app: AppModel) -> EngineKind {
        // AVPlayer hands HDR10+ on to the TV as it is; the others can leave it out.
        let plus: Bool = app.settings.dropHdr10Plus && EngineChoice.saysHdr10Plus([request.stream.name, request.stream.description])
        return EngineChoice.first(request.engine ?? app.settings.engine(for: request.meta), type: fileType, takesOver: app.settings.engineOnFail || plus,
                           closed: plus,
                           disc: disc != nil, party: app.party.code != nil)
    }

    // MARK: The engines

    private func begin(in next: EngineKind, startMs: Int64) {
        guard let request, let app else { return }
        kind = next
        running = false
        tracksRead = false
        dolbyChecked = false
        subtitleSettled = false
        meantToPlay = true
        ended = false
        playing = false
        error = nil
        buffering = true
        begunAt = ProcessInfo.processInfo.systemUptime
        switch next {
        case .avplayer: load(request, app: app, startMs: startMs)
        case .ksplayer: startKs(request, app: app, startMs: startMs)
        case .mpv: startMpv(request, app: app, startMs: startMs)
        }
        if speed != 1 { setSpeed(speed) }
        if aspect != .normal { setAspect(aspect) }
    }

    /// Goes on in another engine from where the video is.
    private func hand(to next: EngineKind) {
        guard let request, next != kind else { return }
        let at: Int64 = started ? Int64(position * 1000) : request.startMs
        rememberTracks()
        closeEngine()
        begin(in: next, startMs: at)
        carryAddon()
    }

    /// The viewer's choice: the same source in this engine, from where it is now. No other takes over from it after that.
    func switchTo(_ next: EngineKind) {
        guard next != kind else { return }
        takesOver = false
        dolbyHandover = false
        stripDolby = false
        tried = []
        hand(to: next)
    }

    /**
     * The engine could not open the video. Another of Morivia's has a go with the same source, when the profile lets it, before
     * it counts as a source that does not start.
     */
    private func failed(_ message: String) {
        guard error == nil else { return }
        if !running {
            tried.insert(kind)
            if takesOver, let app, app.settings.engineOnFail,
               let next = EngineChoice.next(after: tried, type: fileType, disc: disc != nil, party: app.party.code != nil) {
                hand(to: next)
                return
            }
        }
        buffering = false
        error = message
    }

    /// Lets go of the engine playing and of everything it told.
    private func closeEngine() {
        poll?.cancel()
        poll = nil
        own?.release()
        own = nil
        ownSounds = []
        ownSubtitles = []
        tearDownStandard()
        item = nil
        legible = nil
        audible = nil
        selectedLegible = nil
        selectedAudible = nil
        clearSubtitle()
        track = nil
        picture = PictureFormat()
    }

    private func clearSubtitle() {
        if !subtitleText.isEmpty { subtitleText = "" }
        if !subtitlePictures.isEmpty { subtitlePictures = [] }
        if subtitleAtTop { subtitleAtTop = false }
    }

    /// Notes the sound and the subtitle showing, before another engine takes over.
    private func rememberTracks() {
        guard tracksRead && subtitleSettled else { return }
        carriesTracks = true
        if kind == .avplayer {
            soundPick = Self.pick(selectedAudible, among: audible)
            subtitlePick = Self.pick(selectedLegible, among: legible)
        } else {
            soundPick = Self.pick(ownSounds)
            subtitlePick = Self.pick(ownSubtitles.filter { !$0.external })
        }
    }

    private static func pick(_ option: AVMediaSelectionOption?, among group: AVMediaSelectionGroup?) -> TrackPick? {
        guard let option, let place = group?.options.firstIndex(of: option) else { return nil }
        return TrackPick(place: place, language: language(option))
    }

    private static func pick(_ tracks: [EngineTrack]) -> TrackPick? {
        tracks.firstIndex { $0.selected }.map { TrackPick(place: $0, language: tracks[$0].language) }
    }

    static func language(_ option: AVMediaSelectionOption) -> String? {
        option.extendedLanguageTag ?? option.locale?.identifier
    }

    /// The add-on's subtitle goes on in the next engine.
    private func carryAddon() {
        guard let addon = chosenAddon else { return }
        subtitleSettled = true
        Task { await chooseAddon(addon) }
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

    /// Reads the file's own description once AVPlayer has opened it: what the TV is to show, a picture or sound that cannot be
    /// decoded, and the Dolby Vision.
    private func examine(_ current: AVPlayerItem) async {
        guard !dolbyChecked else { return }
        dolbyChecked = true
        let video: [AVAssetTrack] = (try? await current.asset.loadTracks(withMediaType: .video)) ?? []
        let sound: [AVAssetTrack] = (try? await current.asset.loadTracks(withMediaType: .audio)) ?? []
        // AVPlayer plays what it can of a file and leaves the rest out: a film without its sound, or sound under a black picture.
        for tracks in [video, sound] where !tracks.isEmpty {
            var plays = false
            for track in tracks where !plays { plays = (try? await track.load(.isPlayable)) ?? true }
            guard current === item else { return }
            if !plays && takesOver && app?.settings.engineOnFail == true && !tried.contains(.ksplayer) {
                tried.insert(.avplayer)
                hand(to: .ksplayer)
                return
            }
        }
        var found: (profile: Int, codecs: String)?
        for track in video where found == nil {
            let formats: [CMFormatDescription] = (try? await track.load(.formatDescriptions)) ?? []
            for format in formats where found == nil {
                found = DolbyVision.read(format)
            }
        }
        guard let found, current === item else { return }
        dolbyFound(found.profile, codecs: found.codecs)
    }

    /// Carries out the profile's choice for a video with Dolby Vision, in the engine playing or in the one that can.
    private func dolbyFound(_ profile: Int, codecs: String?) {
        guard let request, let app, let plan = dolbyPlan(profile) else { return }
        // KSPlayer draws the picture under the Dolby Vision and leaves the rest out.
        let shown: VideoPlan = kind == .ksplayer && profile != 5 ? VideoPlan(dropMetadata: true, dropEnhancement: true) : plan
        dolbyDecision = DolbyVision.decision(codecs: codecs, profile: profile, plan: shown)
        let next: EngineKind? = EngineChoice.dolby(
            profile, in: kind, plan: plan, asked: app.settings.dolbyChoice(request.stream.identity),
            decodes: DolbySupport.current().decodesDolby, type: fileType, tried: tried, party: app.party.code != nil
        )
        if plan.asBaseLayer && (next ?? kind) == .mpv && !stripDolby {
            stripDolby = true
            (own as? MpvEngine)?.stripDolbyVision()
        }
        guard let next, takesOver || kind == .avplayer else { return }
        dolbyHandover = kind == .avplayer
        tried.insert(kind)
        hand(to: next)
    }

    /// The viewer turned Dolby Vision off or on for this file: it plays again from here with the new choice.
    func dolbyChoiceChanged() {
        guard let request, let app else { return }
        let off: Bool = app.settings.withoutDolby(request.stream.identity)
        stripDolby = false
        tried = []
        if kind != .avplayer && dolbyHandover && !off {
            dolbyHandover = false
            hand(to: .avplayer)
            return
        }
        retry(request, app: app)
    }

    /// Dolby Vision can be turned off and on for the file: not in KSPlayer, which never shows it.
    var dolbyChoosable: Bool { kind != .ksplayer || dolbyHandover }

    // MARK: MPV

    private func startMpv(_ request: PlayRequest, app: AppModel, startMs: Int64) {
        let settings = app.settings
        var options = MpvOptions()
        options.headers = request.stream.headers
        options.startMs = startMs
        options.audioLanguage = settings.wantedLanguage(settings.audioLanguage)
        options.subtitleLanguages = settings.wantedSubtitleLanguages
        options.subtitlesOff = settings.subtitleLanguage == ProfileSettings.languageOff
        let look: SubtitleStyle = settings.subtitleStyle
        options.subtitleScale = Double(settings.subtitleSize) / 100
        options.subtitleColor = mpvHex(subtitleColor(settings.subtitleColor), look.textAlpha)
        options.subtitleFont = MpvOptions.font(look.font, own: SubtitleFont.shared.name)
        if look.font == SubtitleStyle.fontOwn && SubtitleFont.shared.name != nil { options.subtitleFontFolder = SubtitleFont.shared.folder.path }
        options.subtitleBold = settings.subtitleBold
        options.subtitleOutlineColor = mpvHex(subtitleColor(look.outlineColor), look.textAlpha)
        options.subtitleOutlineSize = settings.subtitleOutline ? look.outlineWidth + 1 : 0
        options.subtitleBackColor = mpvHex(subtitleColor(look.backColor), look.backAlpha)
        options.subtitleShadow = look.shadow
        options.subtitleBackground = settings.subtitleBackground
        options.subtitleRaise = settings.subtitleRaise
        options.hideSoundDescriptions = settings.hideSoundDescriptions
        options.mostChannels = SoundOutput.most(settings)
        options.centerLevel = settings.centerLevel
        options.bassLevel = settings.lfeLevel <= ProfileSettings.lfeOff ? nil : settings.lfeLevel
        options.keepsVolume = settings.keepMixVolume
        options.assStyles = settings.assStyles
        options.assIntoVideo = settings.assIntoVideo
        options.decodesInSoftware = settings.mpvDecoding == ProfileSettings.mpvOff
        options.stripHdr10Plus = settings.dropHdr10Plus
        let buffer: BufferChoices = settings.buffer
        options.bufferSeconds = buffer.aheadSeconds
        options.readyMs = buffer.startMs
        options.bufferMb = buffer.memoryMb > 0 ? buffer.memoryMb : 64
        options.stripDolbyVision = stripDolby
        let engine = MpvEngine(url: link, options: options)
        own = engine
        engine.setNightLevel(settings.nightLevel)
        engine.setBoost(settings.volumeBoost)
        if settings.audioDelayMs != 0 { engine.setAudioDelay(ms: Int64(settings.audioDelayMs)) }
        poll = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(for: .milliseconds(500))
                guard let self, let (state, tracks, chapters) = await engine.snapshot(), self.own === engine else { return }
                if engine.started && !self.dolbyChecked {
                    self.dolbyChecked = true
                    if let profile = await engine.dolbyProfile(), self.own === engine { self.dolbyFound(profile, codecs: nil) }
                }
                self.follow(state, tracks: tracks, chapters: chapters)
                if !engine.started && (engine.failed || self.waitedTooLong) {
                    self.failed(L("player_retry"))
                    return
                }
            }
        }
    }

    /// The engine has had its time to start the source.
    private var waitedTooLong: Bool { ProcessInfo.processInfo.systemUptime - begunAt > Self.startLimit }

    // MARK: KSPlayer

    private func startKs(_ request: PlayRequest, app: AppModel, startMs: Int64) {
        guard let address = URL(string: link) else {
            failed(link)
            return
        }
        let settings = app.settings
        let buffer: BufferChoices = settings.buffer
        var asked = KSSettings()
        asked.headers = request.stream.headers
        asked.userAgent = MoriviaHttp.userAgent
        asked.start = Double(startMs) / 1000
        asked.ahead = Double(buffer.aheadSeconds)
        asked.aheadMegabytes = buffer.memoryMb > 0 ? buffer.memoryMb : Self.ksMegabytes
        asked.certificates = Certificates.file
        if buffer.startMs > 0 { asked.enough = Double(buffer.startMs) / 1000 }
        asked.mostChannels = SoundOutput.most(settings)
        asked.stereo = KSStereo(center: settings.centerLevel, bass: settings.lfeLevel <= ProfileSettings.lfeOff ? nil : settings.lfeLevel,
                                keepsVolume: settings.keepMixVolume)
        let pick: TrackPick? = soundPick
        let wanted: String? = settings.wantedLanguage(settings.audioLanguage)
        asked.firstSound = { tracks in
            if let place = pick?.among(tracks.map { $0.language }) { return place }
            return wanted.flatMap { language in tracks.firstIndex { Languages.matches($0.language, language) } }
        }
        let engine = KsEngine(url: address, settings: asked)
        own = engine
        readings = 0
        engine.onReading = { [weak self, weak engine] reading in
            guard let self, let engine else { return }
            self.followKs(reading, engine)
        }
        engine.onLines = { [weak self] lines in self?.showOwn(lines) }
        engine.setBoost(settings.volumeBoost)
        if settings.audioDelayMs != 0 { engine.setAudioDelay(ms: Int64(settings.audioDelayMs)) }
        if subtitleDelay != 0 { engine.setSubtitleDelay(ms: subtitleDelayMs) }
    }

    private func followKs(_ reading: KSReading, _ engine: KsEngine) {
        guard own === engine else { return }
        if reading.dolbyProfile > 0 && !dolbyChecked {
            dolbyChecked = true
            dolbyFound(reading.dolbyProfile, codecs: nil)
            guard own === engine else { return }
        }
        // The lists change seldom, and reading them takes longer than the place does.
        let whole: Bool = readings % Self.listEvery == 0
        readings += 1
        follow(KsEngine.state(reading), tracks: whole ? engine.tracks : nil, chapters: whole ? engine.chapters : nil)
        if reading.started {
            stats.bufferingChanged(reading.buffering)
            stats.droppedFramesCounted(reading.droppedPictures)
            if reading.bitrate > 0 { stats.bandwidthMeasured(Int64(reading.bitrate)) }
            if whole { describeKs(reading) }
            ahead = reading.ahead
            drawTrack(at: reading.position)
        }
        if reading.failed || (!reading.started && waitedTooLong) { failed(L("player_retry")) }
    }

    /// Words and pictures of the video's own subtitle, as KSPlayer read them.
    private func showOwn(_ lines: EngineLines) {
        guard chosenAddon == nil else { return }
        let words: String = hideSoundDescriptions ? withoutSoundDescriptions(lines.text) : lines.text
        if words != subtitleText { subtitleText = words }
        if lines.atTop != subtitleAtTop { subtitleAtTop = lines.atTop }
        if !lines.pictures.isEmpty || !subtitlePictures.isEmpty { subtitlePictures = lines.pictures }
    }

    private func describeKs(_ reading: KSReading) {
        let codec: String = reading.videoCodec.uppercased()
        let video: String = PlaybackStats.describeVideo(width: reading.width, height: reading.height, codec: codec, frameRate: reading.frameRate)
        if video != stats.video { stats.videoChanged(video) }
        videoInfo = video
        guard let sound = ownSounds.first(where: { $0.selected }) else { return }
        let details: String = soundDetails(sound)
        if details != stats.audio { stats.audioChanged(details) }
        audioInfo = details
    }

    // MARK: Following KSPlayer and MPV

    private func follow(_ state: EngineState, tracks: [EngineTrack]?, chapters found: [Chapter]?) {
        if let found, found != chapters { chapters = found }
        let format = PictureFormat(frameRate: (state.frameRate * 1000).rounded() / 1000, width: state.width, height: state.height, gamma: state.gamma)
        if state.width > 0 && format != picture {
            picture = format
            // "Fit width" and "fit height" depend on the picture's shape.
            if aspect != .normal { setAspect(aspect) }
        }
        if let tracks {
            let sounds: [EngineTrack] = tracks.filter { $0.type == "audio" }
            let subtitles: [EngineTrack] = tracks.filter { $0.type == "sub" }
            if sounds != ownSounds { ownSounds = sounds }
            if subtitles != ownSubtitles { ownSubtitles = subtitles }
        }
        if state.started {
            let seconds: Double = Double(state.positionMs) / 1000
            if abs(seconds - position) >= 0.4 || seconds < position { position = seconds }
            if state.durationMs > 0 { duration = Double(state.durationMs) / 1000 }
            if !running {
                running = true
                started = true
                stats.firstFrameShown()
                tracksKnown()
            }
            if abs(seconds - savedAt) >= Self.saveEvery {
                savedAt = seconds
                save(seconds)
            }
        }
        playing = state.started && !state.paused && !state.buffering && !state.ended
        buffering = !state.started || state.buffering
        if state.ended && !ended {
            ended = true
            let length: Int64 = Int64(duration * 1000)
            remember(length, length)
        }
    }

    func selectOwnSound(_ id: Int) { own?.selectAudio(id) }

    func selectOwnSubtitle(_ id: Int) {
        chosenAddon = nil
        track = nil
        clearSubtitle()
        own?.selectSubtitle(id)
    }

    /// Lifts the subtitles MPV draws above the controls while they show.
    func liftSubtitles(_ lifted: Bool) { (own as? MpvEngine)?.setSubtitleLifted(lifted) }

    /// The engines this video can be handed to from here.
    var others: [EngineKind] {
        EngineChoice.others(than: kind, type: fileType, disc: disc != nil, party: app?.party.code != nil)
    }

    /// The engine playing can even out loud and quiet parts.
    var evensSound: Bool { kind == .mpv }
    /// It can move the sound against the picture.
    var movesSound: Bool { kind != .avplayer }
    /// It tells what the statistics overlay shows.
    var tellsStats: Bool { kind != .mpv }

    func setNightLevel(_ level: Int) { (own as? MpvEngine)?.setNightLevel(level) }

    func setAudioDelay(ms: Int64) { own?.setAudioDelay(ms: ms) }

    /// Try again: the same source from where it was, with a fresh start. When every engine has failed on it, the first one
    /// begins again; one the viewer chose stays.
    func retry(_ request: PlayRequest, app: AppModel) {
        error = nil
        buffering = true
        // The debrid service gave no link before, so everything starts over.
        guard self.request != nil, !link.isEmpty else {
            Task { await start(request, app: app) }
            return
        }
        let at: Int64 = started ? Int64(position * 1000) : request.startMs
        let next: EngineKind = running || !takesOver ? kind : firstEngine(request, app)
        if !running { tried = [] }
        rememberTracks()
        closeEngine()
        begin(in: next, startMs: at)
        carryAddon()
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
        own?.setPicture(stretch: mode == .stretch, fill: fill, zoom: log2(mode.zoom))
    }

    private func pictureRatio() -> Double {
        if kind != .avplayer {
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
        if kind != .avplayer {
            var lines: [InfoLine] = [InfoLine(label: nil, value: kind.name), InfoLine(label: nil, value: source)]
            let video: String? = kind == .mpv ? await (own as? MpvEngine)?.videoDescription() : videoInfo.nilIfEmpty
            if let video { lines.append(InfoLine(label: nil, value: video)) }
            if let sound = ownSounds.first(where: { $0.selected }), let details = soundDetails(sound).nilIfEmpty {
                lines.append(InfoLine(label: nil, value: details))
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
    private func soundDetails(_ track: EngineTrack) -> String {
        var parts: [String] = []
        if let codec = soundFormat(track.codec) { parts.append(codec) }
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

    /// FFmpeg's names of the sound formats, as people know them.
    private func soundFormat(_ codec: String?) -> String? {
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
                shape(formats.first, size: size, frameRate: Double(fps))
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

    /// What AVPlayer shows, so that the controls and the words can be drawn softer over an HDR picture.
    private func shape(_ format: CMFormatDescription?, size: CGSize, frameRate: Double) {
        guard kind == .avplayer else { return }
        let key: CFString = kCMFormatDescriptionExtension_TransferFunction
        let transfer: String? = format.flatMap { CMFormatDescriptionGetExtension($0, extensionKey: key) as? String }
        var gamma = "bt.1886"
        if transfer == kCMFormatDescriptionTransferFunction_ITU_R_2100_HLG as String {
            gamma = "hlg"
        } else if transfer == kCMFormatDescriptionTransferFunction_SMPTE_ST_2084_PQ as String || format.flatMap({ DolbyVision.read($0) }) != nil {
            gamma = "pq"
        }
        let found = PictureFormat(frameRate: frameRate, width: Int(size.width), height: Int(size.height), gamma: gamma)
        if found != picture { picture = found }
    }

    private static func fourCC(_ code: FourCharCode) -> String {
        let bytes: [UInt8] = [UInt8((code >> 24) & 0xFF), UInt8((code >> 16) & 0xFF), UInt8((code >> 8) & 0xFF), UInt8(code & 0xFF)]
        return String(decoding: bytes, as: UTF8.self).trimmingCharacters(in: .whitespaces)
    }

    /// Reads the network speed and dropped pictures from AVPlayer's log, for the statistics overlay.
    func refreshStats() async {
        guard kind == .avplayer, let item else { return }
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
        if kind == .ksplayer { return Int64(ahead * 1000) }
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
            guard let self, self.kind == .avplayer, self.chapters.isEmpty, found.count > 1 else { return }
            self.chapters = found
        }
    }

    /// What Settings → Advanced shows about the video just played.
    private func savePlaybackReport() {
        guard started, tellsStats, let request, let app else { return }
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

    private func mpvHex(_ color: Color, _ percent: Int) -> String {
        let resolved = UIColor(color)
        var r: CGFloat = 0, g: CGFloat = 0, b: CGFloat = 0, a: CGFloat = 0
        resolved.getRed(&r, green: &g, blue: &b, alpha: &a)
        return String(format: "#%02X%02X%02X%02X", percent * 255 / 100, Int(r * 255), Int(g * 255), Int(b * 255))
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
        settleSubtitle()
    }

    // MARK: The tracks a video starts with

    /// The video's own subtitles, in the order the engine lists them.
    private var fileSubtitles: [OwnSubtitle] {
        if kind == .avplayer {
            guard let group = legible else { return [] }
            return group.options.map { option in
                OwnSubtitle(language: Self.language(option), forced: option.hasMediaCharacteristic(.containsOnlyForcedSubtitles),
                            isDefault: option == group.defaultOption, selected: option == selectedLegible)
            }
        }
        return ownSubtitles.filter { !$0.external }
            .map { OwnSubtitle(language: $0.language, forced: $0.forced, isDefault: $0.isDefault, selected: $0.selected) }
    }

    /// The language of the sound playing.
    private var heard: String? {
        kind == .avplayer ? selectedAudible.flatMap { Self.language($0) } : ownSounds.first { $0.selected }?.language
    }

    /// Shows one of the video's own subtitles, by its place among them; nil for none.
    private func showFileSubtitle(_ place: Int?) {
        chosenAddon = nil
        track = nil
        clearSubtitle()
        if kind == .avplayer {
            guard let group = legible else { return }
            let option: AVMediaSelectionOption? = place.flatMap { group.options.indices.contains($0) ? group.options[$0] : nil }
            item?.select(option, in: group)
            selectedLegible = option
            return
        }
        let tracks: [EngineTrack] = ownSubtitles.filter { !$0.external }
        let chosen: EngineTrack? = place.flatMap { tracks.indices.contains($0) ? tracks[$0] : nil }
        if let chosen, chosen.selected { return }
        own?.selectSubtitle(chosen?.id)
    }

    /**
     * The engine has read the video's tracks. After another engine the same sound and subtitle go on. Otherwise a subtitle of the
     * video's own in the profile's languages shows at once, and the choice is made again when the add-ons have answered.
     */
    private func tracksKnown() {
        guard !tracksRead, let app else { return }
        tracksRead = true
        chooseSound(app.settings)
        if carriesTracks {
            carriesTracks = false
            subtitleSettled = true
            if chosenAddon == nil { showFileSubtitle(subtitlePick?.among(fileSubtitles.map { $0.language })) }
            return
        }
        // MPV turns on the video's own subtitle by itself, by the languages it was given.
        if kind != .mpv && !subtitleSettled { showFileSubtitle(ownAtFirst(app.settings)) }
        settleSubtitle()
    }

    /// The video's own subtitle that shows while the add-ons are asked.
    private func ownAtFirst(_ settings: ProfileSettings) -> Int? {
        let own: [OwnSubtitle] = fileSubtitles
        if settings.subtitleLanguage == ProfileSettings.languageAuto { return own.firstIndex { $0.isDefault } }
        let first: FirstSubtitle = firstSubtitle(wanted: settings.wantedSubtitleLanguages, heard: heard, own: own, addons: [], addonsFirst: false,
                                                 onlyForced: settings.forcedSubtitles)
        if case .own(let place) = first { return place }
        return nil
    }

    private func chooseSound(_ settings: ProfileSettings) {
        let wanted: String? = settings.wantedLanguage(settings.audioLanguage)
        if kind == .avplayer {
            guard let group = audible else { return }
            let languages: [String?] = group.options.map { Self.language($0) }
            let place: Int? = soundPick?.among(languages) ?? wanted.flatMap { language in languages.firstIndex { Languages.matches($0, language) } }
            if let place { item?.select(group.options[place], in: group) }
            selectedAudible = item?.currentMediaSelection.selectedMediaOption(in: group)
        } else if kind == .mpv, let place = soundPick?.among(ownSounds.map { $0.language }), !ownSounds[place].selected {
            // MPV was given the profile's language, KSPlayer the track itself.
            own?.selectAudio(ownSounds[place].id)
        }
    }

    /// Decides the subtitle, once the video's tracks are read and the add-ons have answered.
    private func settleSubtitle() {
        guard tracksRead, !subtitlesLoading, !subtitleSettled, let settings = app?.settings else { return }
        subtitleSettled = true
        let first: FirstSubtitle = firstSubtitle(wanted: settings.wantedSubtitleLanguages, heard: heard, own: fileSubtitles, addons: addonSubtitles,
                                                 addonsFirst: settings.addonSubtitlesFirst, onlyForced: settings.forcedSubtitles)
        switch first {
        case .keep: break
        case .off: showFileSubtitle(nil)
        case .own(let place): if !fileSubtitles[place].selected { showFileSubtitle(place) }
        case .addon(let file): Task { await chooseAddon(file) }
        }
    }

    // MARK: AVPlayer

    private func load(_ request: PlayRequest, app: AppModel, startMs: Int64) {
        guard let address = URL(string: link) else {
            failed(link)
            return
        }
        // The add-on's request headers go with every request for the video.
        var options: [String: Any] = [:]
        if !request.stream.headers.isEmpty { options["AVURLAssetHTTPHeaderFieldsKey"] = request.stream.headers }
        let asset = AVURLAsset(url: address, options: options)
        let newItem = AVPlayerItem(asset: asset)
        if app.settings.buffer.aheadSeconds != BufferChoices.standardAhead { newItem.preferredForwardBufferDuration = Double(app.settings.buffer.aheadSeconds) }
        item = newItem
        statusObservation = newItem.observe(\.status) { [weak self] observed, _ in
            let status: AVPlayerItem.Status = observed.status
            let message: String = observed.error?.localizedDescription ?? ""
            let seconds: Double = observed.duration.seconds
            Task { @MainActor in
                guard let self, self.item === newItem else { return }
                if status == .failed { self.failed(message) }
                if status == .readyToPlay {
                    self.duration = seconds.isFinite ? seconds : 0
                    await self.readTracks(newItem)
                    await self.examine(newItem)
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
        let matches: Bool = app.settings.matchFrameRate || app.settings.matchResolution
        let ready: Double = Double(app.settings.buffer.startMs) / 1000
        poll = Task { [weak self] in
            // The TV changes to the film's light range and frame rate first: AVPlayer sets itself up for the mode asked for.
            if matches, let criteria = try? await asset.load(.preferredDisplayCriteria), self?.item === newItem {
                await DisplayMatch.change(to: criteria)
            }
            guard let self, self.item === newItem else { return }
            self.player.replaceCurrentItem(with: newItem)
            if startMs > 0 {
                await self.player.seek(to: CMTime(value: startMs, timescale: 1000), toleranceBefore: .zero, toleranceAfter: .zero)
                guard self.item === newItem else { return }
            }
            if ready > 0 {
                await self.fill(newItem, ready)
                guard self.item === newItem else { return }
            }
            if self.meantToPlay { self.player.playImmediately(atRate: self.speed) }
        }
    }

    /// Waits until [seconds] of the video are there from where it starts, or as much of it as AVPlayer takes in.
    private func fill(_ item: AVPlayerItem, _ seconds: Double) async {
        let end: TimeInterval = ProcessInfo.processInfo.systemUptime + Self.fillLimit
        while self.item === item, ProcessInfo.processInfo.systemUptime < end, item.status != .failed {
            let at: Double = item.currentTime().seconds
            let there: Double = item.loadedTimeRanges.map(\.timeRangeValue).filter { $0.start.seconds <= at + 0.5 }.map(\.end.seconds).max() ?? at
            if item.status == .readyToPlay, there - at >= seconds || (duration > 0 && there >= duration - 1) || item.isPlaybackBufferFull { return }
            try? await Task.sleep(for: .milliseconds(100))
        }
    }

    /// The longest the picture is held back for that, in seconds.
    private static let fillLimit: TimeInterval = 20

    /// The TV was asked for another mode while KSPlayer or MPV plays. It is dark for a moment, so the video waits.
    func waitForTv() {
        tvWait?.cancel()
        tvWait = Task { [weak self] in
            // The change is told of a moment after it was asked for.
            try? await Task.sleep(for: .milliseconds(100))
            guard let self, !Task.isCancelled, DisplayMatch.switching, let own = self.own, self.meantToPlay else { return }
            own.setPaused(true)
            await DisplayMatch.settled()
            if self.own === own && self.meantToPlay { own.setPaused(false) }
        }
    }

    private func tick(_ seconds: Double) {
        // Before it plays, the clock can stand at the beginning, not where the video is to start.
        guard running || (playing && seconds > 0) else { return }
        if abs(seconds - position) >= 0.5 || seconds < position { position = seconds }
        if !running {
            running = true
            started = true
            standardStarted()
        }
        // Saved every few seconds, so a switched-off TV loses almost nothing.
        if started && abs(seconds - savedAt) >= Self.saveEvery {
            savedAt = seconds
            save(seconds)
        }
        drawTrack(at: seconds)
    }

    /// The words of the add-on's subtitle at this place in the video.
    private func drawTrack(at seconds: Double) {
        guard let track else {
            if kind == .avplayer && !subtitleText.isEmpty { subtitleText = "" }
            return
        }
        var words: String = track.text(at: seconds - subtitleDelay)
        if hideSoundDescriptions { words = withoutSoundDescriptions(words) }
        if words != subtitleText { subtitleText = words }
    }

    /// The video's own sounds and subtitles, as AVPlayer lists them.
    private func readTracks(_ current: AVPlayerItem) async {
        let subtitles: AVMediaSelectionGroup? = try? await current.asset.loadMediaSelectionGroup(for: .legible)
        let sounds: AVMediaSelectionGroup? = try? await current.asset.loadMediaSelectionGroup(for: .audible)
        guard current === item else { return }
        legible = subtitles
        audible = sounds
        tracksKnown()
    }

    func chooseAddon(_ sub: AddonSubtitle) async {
        subtitleSettled = true
        track = nil
        clearSubtitle()
        chosenAddon = sub
        if let mpv = own as? MpvEngine {
            mpv.addSubtitle(sub.url, title: sub.addon, language: sub.lang)
            return
        }
        // KSPlayer's and AVPlayer's own subtitle gives way: Morivia draws the add-on's words over the picture.
        own?.selectSubtitle(nil)
        if let group = legible { item?.select(nil, in: group) }
        selectedLegible = nil
        let loaded: SubtitleTrack? = try? await SubtitleFiles.load(sub)
        // Another choice may have been made while this one loaded.
        if chosenAddon == sub { track = loaded }
    }

    func selectLegible(_ option: AVMediaSelectionOption) {
        showFileSubtitle(legible?.options.firstIndex(of: option))
    }

    /// The video's own subtitle a match is made against: not a forced one when there is a choice. AVPlayer only.
    var builtInSubtitle: AVMediaSelectionOption? {
        guard kind == .avplayer, let group = legible else { return nil }
        let options: [AVMediaSelectionOption] = group.options
        let full: AVMediaSelectionOption? = options.first { !$0.hasMediaCharacteristic(.containsOnlyForcedSubtitles) }
        return full ?? options.first
    }

    /// Shows the video's own subtitle and reports when it has words; nil when no video is loaded.
    func watchBuiltIn(_ option: AVMediaSelectionOption) -> LegibleWatcher? {
        guard let item, kind == .avplayer else { return nil }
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
        own?.selectSubtitle(nil)
        track = nil
        clearSubtitle()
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
        own?.setSubtitleDelay(ms: ms)
        if own == nil { tick(player.currentTime().seconds) }
    }

    func setSpeed(_ value: Float) {
        speed = value
        if let own {
            own.setSpeed(value)
            return
        }
        player.defaultRate = value
        if player.timeControlStatus != .paused { player.rate = value }
    }

    func toggle() {
        meantToPlay.toggle()
        if let own {
            own.setPaused(!meantToPlay)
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
        if let own {
            own.seek(toMs: ms)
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
        if let own {
            own.seek(toMs: Int64(target * 1000))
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
        tvWait?.cancel()
        save(own == nil && running ? player.currentTime().seconds : position)
        savePlaybackReport()
        closeEngine()
        SoundOutput.close()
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
    /// How long KSPlayer and MPV may take to start a source, in seconds.
    static let startLimit: Double = 60
    /// Every how many of KSPlayer's readings its lists are read too: twice a second.
    static let listEvery = 5
    /// What KSPlayer may read ahead when the profile leaves the memory to Morivia, in megabytes.
    static let ksMegabytes = 150
}

/// The picture's frame rate, size and transfer, as the engine reports them.
struct PictureFormat: Equatable {
    var frameRate: Double = 0
    var width: Int = 0
    var height: Int = 0
    var gamma = ""
}
