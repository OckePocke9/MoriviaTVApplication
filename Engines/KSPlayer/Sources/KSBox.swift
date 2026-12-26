import AVFoundation
import CoreMedia
import CoreVideo
import UIKit
internal import KSPlayer

/// KSPlayer writes nothing of its own to the system log: its messages can hold the video's link.
private struct Silence: LogHandler {
    func log(level _: LogLevel, message _: CustomStringConvertible, file _: String, function _: String, line _: UInt) {}
}

/// KSPlayer's choices for one video. What it would otherwise decide or do by itself with the TV is left to the app.
private final class BoxOptions: KSOptions {
    var firstSound: @Sendable ([KSTrack]) -> Int? = { _ in nil }

    override func wantedAudio(tracks: [MediaPlayerTrack]) -> Int? {
        guard let place = firstSound(KSBox.list(tracks, picked: nil)), tracks.indices.contains(place) else { return nil }
        return place
    }

    // The app asks the TV for the video's frame rate and light range itself, as the profile's settings say.
    override func updateVideo(refreshRate _: Float, isDovi _: Bool, formatDescription _: CMFormatDescription?) {}
    override func playerLayerDeinit() {}
    override func sei(string _: String) {}
}

@MainActor
final class KSBox: MediaPlayerDelegate {
    private let player: KSMEPlayer
    private let options: BoxOptions
    private let settings: KSSettings
    private var beat: Timer?
    private var ready = false
    private var started = false
    private var failed = false
    private var ended = false
    private var closed = false
    private var paused = false
    private var speed: Float = 1
    /// A jump is on its way: where to, until the engine says it is there.
    private var jumpingTo: Double?
    private var jumps = 0
    /// Paused at a new place: its picture is still to be shown.
    private var wantsStill = false
    private var forcedPictures: Set<Int> = []
    private var subtitle: (any MediaPlayerTrack)?
    private var parts: [SubtitlePart] = []
    private var shown: [ObjectIdentifier] = []
    private var boost = 0

    var subtitleDelay: Double = 0
    var onTick: ((KSReading) -> Void)?
    var onLines: ((KSLines) -> Void)?

    init(address: URL, settings: KSSettings) {
        self.settings = settings
        KSOptions.logLevel = .panic
        KSOptions.logger = Silence()
        let options = BoxOptions()
        self.options = options
        options.firstSound = settings.firstSound
        var headers = settings.headers
        var agent = settings.userAgent
        for (name, value) in headers where name.lowercased() == "user-agent" {
            agent = value
            headers[name] = nil
        }
        if !agent.isEmpty { options.userAgent = Self.oneLine(agent) }
        if !headers.isEmpty {
            options.appendHeader(Dictionary(headers.map { (Self.oneLine($0.key), Self.oneLine($0.value)) }) { _, last in last })
        }
        options.formatContextOptions["rw_timeout"] = Int(settings.patience * 1_000_000)
        options.formatContextOptions["reconnect_on_network_error"] = 1
        options.formatContextOptions["reconnect_delay_max"] = Int(settings.patience)
        if let certificates = settings.certificates {
            options.formatContextOptions["ca_file"] = certificates.path
            options.formatContextOptions["tls_verify"] = 1
        }
        options.startPlayTime = max(0, settings.start)
        options.maxBufferDuration = max(Self.leastAhead, settings.ahead)
        options.preferredForwardBufferDuration = max(Self.leastReady, settings.enough)
        options.isAccurateSeek = true
        options.isSeekImageSubtitle = true
        options.autoSelectEmbedSubtitle = false
        options.registerRemoteControll = false
        options.canStartPictureInPictureAutomaticallyFromInline = false
        if let mix = Self.mix(settings.stereo, most: settings.mostChannels) { options.audioFilters.append(mix) }
        player = KSMEPlayer(url: address, options: options)
        player.delegate = self
        player.contentMode = .scaleAspectFit
        player.prepareToPlay()
        player.play()
        let beat = Timer(timeInterval: Self.beatSeconds, repeats: true) { [weak self] _ in
            MainActor.assumeIsolated { self?.tick() }
        }
        RunLoop.main.add(beat, forMode: .common)
        self.beat = beat
    }

    var view: UIView? { player.view }

    // MARK: What KSPlayer tells

    func readyToPlay(player _: some MediaPlayerProtocol) {
        guard !closed else { return }
        ready = true
        // Picture subtitles the video marks as forced start switched on in KSPlayer; here nothing shows until it is chosen.
        for track in player.tracks(mediaType: .subtitle) where track.isImageSubtitle && track.isEnabled {
            forcedPictures.insert(Int(track.trackID))
            track.isEnabled = false
        }
        // A film with a high bit rate would fill the memory long before the wanted seconds are read.
        let length = player.duration
        if settings.aheadMegabytes > 0, length > 0, player.fileSize > 0 {
            let fits = Double(settings.aheadMegabytes) * 1_048_576 / (player.fileSize / length)
            options.maxBufferDuration = max(Self.leastAhead, min(settings.ahead, fits))
        }
        if speed != 1 { player.playbackRate = speed }
        if paused { player.pause() } else { player.play() }
    }

    func changeLoadState(player _: some MediaPlayerProtocol) {}
    func changeBuffering(player _: some MediaPlayerProtocol, progress _: Int) {}
    func playBack(player _: some MediaPlayerProtocol, loopCount _: Int) {}

    func finish(player _: some MediaPlayerProtocol, error: Error?) {
        guard !closed else { return }
        if error != nil || !ready { failed = true } else { ended = true }
        tick()
    }

    // MARK: Reading

    private func tick() {
        guard !closed else { return }
        let playable = player.loadState == .playable
        if !started && ready && playable && !paused {
            started = player.videoOutput == nil || player.videoOutput?.pixelBuffer != nil
        }
        if wantsStill && jumpingTo == nil && playable {
            wantsStill = false
            player.videoOutput?.readNextFrame()
        }
        showLines()
        onTick?(reading())
    }

    func reading() -> KSReading {
        var now = KSReading()
        now.started = started
        now.failed = failed
        now.ended = ended
        now.paused = paused
        now.buffering = !ended && !failed && (!started || jumpingTo != nil || player.loadState != .playable)
        now.position = jumpingTo ?? (ready ? max(0, finite(player.currentPlaybackTime)) : settings.start)
        now.duration = max(0, finite(player.duration))
        now.ahead = max(0, finite(player.playableTime) - now.position)
        guard ready else { return now }
        if let picture = player.tracks(mediaType: .video).first(where: { $0.isEnabled }) {
            now.frameRate = Double(picture.nominalFrameRate)
            now.dolbyProfile = Int(picture.dovi?.dv_profile ?? 0)
            now.videoCodec = Self.codec(picture) ?? ""
            if let format = picture.formatDescription {
                let size = CMVideoFormatDescriptionGetDimensions(format)
                now.width = Int(size.width)
                now.height = Int(size.height)
                now.gamma = Self.gamma(format.transferFunction)
            }
        }
        if let measured = player.dynamicInfo {
            now.droppedPictures = Int(measured.droppedVideoFrameCount)
            now.bitrate = measured.videoBitrate + measured.audioBitrate
        }
        return now
    }

    func chapters() -> [KSChapter] { player.chapters.map { KSChapter(start: $0.start, title: $0.title) } }

    func sounds() -> [KSTrack] {
        guard ready else { return [] }
        let tracks = player.tracks(mediaType: .audio)
        return Self.list(tracks, picked: tracks.first { $0.isEnabled })
    }

    func subtitles() -> [KSTrack] {
        guard ready else { return [] }
        return Self.list(player.tracks(mediaType: .subtitle), picked: subtitle, forced: forcedPictures)
    }

    nonisolated static func list(_ tracks: [any MediaPlayerTrack], picked: (any MediaPlayerTrack)?, forced: Set<Int> = []) -> [KSTrack] {
        tracks.map { track in
            let codec = codec(track)
            // KSPlayer calls a track without a title by its language or its format.
            let named = track.name != track.languageCode && track.name != (track as? FFmpegAssetTrack)?.codecName && !track.name.isEmpty
            return KSTrack(id: number(track), language: track.languageCode, title: named ? track.name : nil, codec: codec,
                           channels: Int(track.audioStreamBasicDescription?.mChannelsPerFrame ?? 0),
                           selected: picked.map { $0 === track } ?? false, isPicture: track.isImageSubtitle,
                           forced: forced.contains(Int(track.trackID)) || (named && track.name.lowercased().contains("forced")))
        }
    }

    /// The track's number in the file. Closed captions lie inside the picture and have none of their own.
    private nonisolated static func number(_ track: any MediaPlayerTrack) -> Int {
        track.mediaType == .subtitle && codec(track) == "eia_608" ? captionsId : Int(track.trackID)
    }

    /// The format's short name, without the profile KSPlayer adds in brackets.
    private nonisolated static func codec(_ track: any MediaPlayerTrack) -> String? {
        (track as? FFmpegAssetTrack)?.codecName.components(separatedBy: " (").first
    }

    private static func gamma(_ transfer: String?) -> String {
        if transfer == kCVImageBufferTransferFunction_SMPTE_ST_2084_PQ as String { return "pq" }
        if transfer == kCVImageBufferTransferFunction_ITU_R_2100_HLG as String { return "hlg" }
        return "bt.1886"
    }

    // MARK: Playing

    func setPaused(_ wanted: Bool) {
        guard !closed, paused != wanted else { return }
        paused = wanted
        guard ready, jumpingTo == nil else { return }
        if wanted { player.pause() } else { player.play() }
    }

    func seek(to seconds: Double) {
        guard !closed, ready else { return }
        ended = false
        wantsStill = paused
        jumpingTo = max(0, seconds)
        jumps += 1
        let jump = jumps
        parts = []
        player.seek(time: max(0, seconds)) { [weak self] _ in
            DispatchQueue.main.async {
                // Another jump may have been asked for while this one was made.
                guard let self, !self.closed, self.jumps == jump else { return }
                self.jumpingTo = nil
                if self.paused { self.player.pause() } else { self.player.play() }
            }
        }
    }

    func setSpeed(_ wanted: Float) {
        speed = wanted
        guard !closed, ready else { return }
        player.playbackRate = wanted
    }

    func selectSound(_ id: Int) {
        guard !closed, let track = player.tracks(mediaType: .audio).first(where: { Self.number($0) == id }) else { return }
        choose(track)
    }

    func selectSubtitle(_ id: Int?) {
        guard !closed else { return }
        if let old = subtitle, old.isImageSubtitle { old.isEnabled = false }
        subtitle = nil
        parts = []
        guard let id, let track = player.tracks(mediaType: .subtitle).first(where: { Self.number($0) == id }) else { return }
        subtitle = track
        // Words are read all along; pictures only from the moment they are chosen, so what is ahead is read again.
        if track.isImageSubtitle { choose(track) }
    }

    private func choose(_ track: some MediaPlayerTrack) {
        player.select(track: track)
    }

    func setSoundDelay(_ seconds: Double) { options.videoDelay = -seconds }

    func setBoost(_ decibels: Int) {
        boost = decibels
        var filters = options.audioFilters.filter { !$0.hasPrefix("volume=") }
        if decibels > 0 { filters.append("volume=\(decibels)dB") }
        options.audioFilters = filters
    }

    func setContentMode(_ mode: UIView.ContentMode) { player.contentMode = mode }

    func close() {
        guard !closed else { return }
        closed = true
        beat?.invalidate()
        beat = nil
        onTick = nil
        onLines = nil
        player.delegate = nil
        player.shutdown()
        player.view?.removeFromSuperview()
    }

    // MARK: Subtitles

    /// KSPlayer hands each subtitle over once, when its time has come; it stays here until it has run out.
    private func showLines() {
        guard let source = subtitle as? KSSubtitleProtocol else {
            if !shown.isEmpty { tell([]) }
            return
        }
        let now = player.currentPlaybackTime - subtitleDelay
        let found = source.search(for: now)
        // One without an end of its own is there until the next one comes.
        let kept = parts.filter { $0.start <= now && $0.end >= now && (found.isEmpty || $0.end.isFinite) }
        parts = kept + found
        let seen = parts.filter { $0.image != nil || !Self.words($0).isEmpty }
        if seen.map(ObjectIdentifier.init) != shown { tell(seen) }
    }

    private func tell(_ seen: [SubtitlePart]) {
        shown = seen.map(ObjectIdentifier.init)
        var lines = KSLines()
        lines.text = seen.map(Self.words).filter { !$0.isEmpty }.joined(separator: "\n")
        lines.atTop = seen.contains { $0.textPosition?.verticalAlign == .top }
        lines.pictures = seen.compactMap(picture)
        onLines?(lines)
    }

    private static func words(_ part: SubtitlePart) -> String {
        let text = (part.text?.string ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        // Shapes drawn by a styled subtitle ("m 0 0 l 100 0 ...") are not words.
        return text.range(of: #"^m -?[\d.]+ -?[\d.]+( |$)[mnlbspc\d .-]*$"#, options: .regularExpression) == nil ? text : ""
    }

    private func picture(_ part: SubtitlePart) -> KSPicture? {
        guard let image = part.image, image.size.width > 0 else { return nil }
        let pixels = CGSize(width: image.size.width * image.scale, height: image.size.height * image.scale)
        let page = Self.page(codec: subtitle.flatMap { Self.codec($0) } ?? "", reaches: CGPoint(x: part.origin.x + pixels.width, y: part.origin.y + pixels.height))
        return KSPicture(image: image, place: CGRect(x: part.origin.x / page.width, y: part.origin.y / page.height,
                                                     width: pixels.width / page.width, height: pixels.height / page.height), page: page)
    }

    /// The page picture subtitles are placed on: full HD on Blu-ray (also for films in 4K), the video's own size on DVD and TV.
    static func page(codec: String, reaches corner: CGPoint) -> CGSize {
        let full = CGSize(width: 1920, height: 1080)
        if codec == "hdmv_pgs_subtitle" { return full }
        if corner.x > 720 || corner.y > 576 { return full }
        return corner.y > 480 ? CGSize(width: 720, height: 576) : CGSize(width: 720, height: 480)
    }

    // MARK: Small helpers

    private func finite(_ value: Double) -> Double { value.isFinite ? value : 0 }

    /**
     * The FFmpeg filter that leaves at most [most] channels; nil when none is needed. For stereo every speaker is named with its
     * strength, and those a sound does not have are passed over. "<" turns the sum down until it can't distort, "=" leaves it.
     */
    static func mix(_ stereo: KSStereo, most: Int) -> String? {
        if most == 2 {
            let sum = stereo.keepsVolume ? "=" : "<"
            func side(_ own: String, _ beside: String, _ behind: String) -> String {
                var parts = [own, strength(pow(10, Double(stereo.center) / 20)) + "FC"]
                if let bass = stereo.bass { parts.append(strength(pow(10, Double(bass) / 20)) + "LFE") }
                parts += [strength(besideStrength) + beside, strength(besideStrength) + behind, strength(besideStrength * besideStrength) + "BC"]
                return own + sum + parts.joined(separator: "+")
            }
            return "pan=stereo|" + side("FL", "SL", "BL") + "|" + side("FR", "SR", "BR")
        }
        // 5.0 is not among them: FFmpeg would put 7.1 in it, without the subwoofer.
        return most == 6 ? "aformat=channel_layouts=mono|stereo|2.1|3.0|quad|5.1|5.1(side)" : nil
    }

    private static func strength(_ value: Double) -> String { String(format: "%.3f*", locale: Locale(identifier: "en_US_POSIX"), value) }

    /// How much of the speakers beside and behind goes to the one in front on the same side: three decibels less.
    private static let besideStrength = 0.707

    /// A header may never carry a line break into the request.
    private static func oneLine(_ text: String) -> String {
        text.components(separatedBy: .newlines).joined(separator: " ").trimmingCharacters(in: .whitespaces)
    }

    private static let beatSeconds = 0.1
    /// Playing on less than this would soon stop again.
    private static let leastReady = 1.0
    /// Never less is read ahead than this.
    private static let leastAhead = 8.0
    private nonisolated static let captionsId = 100_000
}
