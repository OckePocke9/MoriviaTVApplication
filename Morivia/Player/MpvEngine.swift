import Foundation
import UIKit
import QuartzCore
import Libmpv

/// What the viewer's profile asks of the engine.
struct MpvOptions {
    var headers: [String: String] = [:]
    var startMs: Int64 = 0
    var audioLanguage: String?
    var subtitleLanguages: [String] = []
    var subtitlesOff = false
    /// The most sound channels; 0 for as many as there are.
    var mostChannels = 0
    /// How loud the middle speaker and the subwoofer are in stereo, in decibels; nil leaves the subwoofer out.
    var centerLevel = -3
    var bassLevel: Int?
    /// Stereo made of surround sound keeps its loudness, though the loudest scenes can then distort.
    var keepsVolume = false
    /// The Apple TV's own decoder is left alone.
    var decodesInSoftware = false
    var subtitleScale: Double = 1
    var subtitleFont: String?
    var subtitleFontFolder: String?
    var subtitleColor = "#FFFFFFFF"
    var subtitleBold = false
    var subtitleOutlineColor = "#FF000000"
    var subtitleOutlineSize = 3
    var subtitleBackColor = "#99000000"
    var subtitleShadow = false
    var subtitleBackground = false
    var subtitleRaise = 0
    var bufferSeconds = 60
    /// How much is read before the picture starts; 0 leaves it to mpv.
    var readyMs = 0
    var bufferMb = 150
    /// ASS/SSA keep their own look; otherwise the settings above are forced on them.
    var assStyles = true
    /// They are drawn at the video's own size, as part of its picture.
    var assIntoVideo = false
    /// Leave out what is written for those who cannot hear, such as [door slams].
    var hideSoundDescriptions = false
    /// Play only the HDR10 base layer of a Dolby Vision video: its Dolby Vision metadata is left out.
    var stripDolbyVision = false
    /// Leaves out what HDR10+ says about each scene.
    var stripHdr10Plus = false

    /// The Apple TV's own font for the viewer's choice; nil keeps mpv's.
    static func font(_ choice: String, own: String?) -> String? {
        switch choice {
        case SubtitleStyle.fontSerif: "Times New Roman"
        case SubtitleStyle.fontMono: "Courier New"
        case SubtitleStyle.fontOwn: own
        default: nil
        }
    }

    /// What mpv lets sound out in.
    var channels: String {
        switch mostChannels {
        case 2: "stereo"
        case 6, 7: "5.1,stereo"
        case 8...: "7.1,5.1,stereo"
        default: "auto-safe"
        }
    }

    /// The strengths FFmpeg mixes surround sound into stereo with. It takes three decibels off the subwoofer by itself.
    var mixing: String {
        func strength(_ decibels: Int, _ more: Double = 1) -> String {
            String(format: "%.3f", locale: Locale(identifier: "en_US_POSIX"), pow(10, Double(decibels) / 20) * more)
        }
        return "center_mix_level=" + strength(centerLevel) + ",lfe_mix_level=" + (bassLevel.map { strength($0, 2.0.squareRoot()) } ?? "0")
    }

    /// The filters that leave metadata out; empty when all of it may stay.
    var picture: String {
        [stripDolbyVision ? Self.withoutDolby : nil, stripHdr10Plus ? "@moriviaplus:format=hdr10plus=no" : nil]
            .compactMap { $0 }.joined(separator: ",")
    }

    static let withoutDolby = "@moriviadv:format=dolbyvision=no"
}

/// The layer mpv draws into. MoltenVK can set the drawable to 1 × 1 to finish a frame; that size is never taken.
final class MpvMetalLayer: CAMetalLayer {
    override var drawableSize: CGSize {
        get { super.drawableSize }
        set {
            if Int(newValue.width) > 1 && Int(newValue.height) > 1 { super.drawableSize = newValue }
        }
    }
}

/**
 * The mpv playback engine (libmpv through MPVKit), for files AVPlayer cannot handle, such as Matroska files and many
 * sound and subtitle formats. mpv draws through Vulkan (MoltenVK) onto a Metal layer, decoding the picture with
 * VideoToolbox where it can. Every call into mpv runs on its own queue: while mpv is busy with a decoder or a server
 * it can keep a caller waiting, which must never happen to the screen's own thread.
 */
final class MpvEngine: @unchecked Sendable {
    let layer = MpvMetalLayer()
    private let url: String
    private let queue = DispatchQueue(label: "morivia-mpv", qos: .userInitiated)
    private var handle: OpaquePointer?
    private var released = false
    private let subtitlePosition: Int

    /// The video has shown its first picture.
    private(set) var started = false
    /// The video could not be opened or stopped with an error.
    private(set) var failed = false

    /// Told on the main thread when the subtitle lines showing change.
    var onSubtitle: ((String) -> Void)?

    private var mainLine = ""
    private var secondLine = ""
    private var trackCache: [EngineTrack] = []
    private var trackCount = -1
    private var trackRereads = MpvEngine.trackRereadCount

    @MainActor
    init(url: String, options: MpvOptions) {
        self.url = url
        subtitlePosition = min(100, max(50, 100 - options.subtitleRaise * 6))
        layer.contentsScale = UIScreen.main.nativeScale
        layer.framebufferOnly = true
        layer.backgroundColor = UIColor.black.cgColor
        guard let mpv = mpv_create() else {
            failed = true
            return
        }
        handle = mpv
        func set(_ name: String, _ value: String) { mpv_set_option_string(mpv, name, value) }
        var target: MpvMetalLayer = layer
        mpv_set_option(mpv, "wid", MPV_FORMAT_INT64, &target)
        set("vo", "gpu-next")
        set("gpu-api", "vulkan")
        set("gpu-context", "moltenvk")
        set("hwdec", options.decodesInSoftware ? "no" : "videotoolbox")
        set("profile", "fast")
        set("video-rotate", "no")
        set("force-window", "yes")
        set("idle", "yes")
        set("keep-open", "yes")
        set("audio-buffer", "0.5")
        set("demuxer-max-bytes", String(options.bufferMb * 1024 * 1024))
        set("cache-secs", String(options.bufferSeconds))
        set("demuxer-max-back-bytes", String(32 * 1024 * 1024))
        set("user-agent", MoriviaHttp.userAgent)
        set("network-timeout", "30")
        set("tls-verify", "yes")
        if let certificates = Certificates.file { set("tls-ca-file", certificates.path) }
        if let language = options.audioLanguage { set("alang", language) }
        if options.subtitlesOff {
            set("sid", "no")
        } else if !options.subtitleLanguages.isEmpty {
            set("slang", options.subtitleLanguages.joined(separator: ","))
            // Only the profile's languages turn on by themselves, never the video's own choice in another language.
            set("subs-fallback", "no")
        }
        set("audio-channels", options.channels)
        if options.mostChannels == 2 {
            set("audio-swresample-o", options.mixing)
            set("audio-normalize-downmix", options.keepsVolume ? "no" : "yes")
        }
        if let font = options.subtitleFont { set("sub-font", font) }
        if let folder = options.subtitleFontFolder { set("sub-fonts-dir", folder) }
        set("sub-scale", String(options.subtitleScale))
        set("sub-color", options.subtitleColor)
        set("sub-bold", options.subtitleBold ? "yes" : "no")
        set("sub-border-color", options.subtitleOutlineColor)
        set("sub-border-size", String(options.subtitleOutlineSize))
        set("sub-shadow-offset", options.subtitleShadow ? "1" : "0")
        if options.subtitleBackground {
            set("sub-border-style", "background-box")
            set("sub-back-color", options.subtitleBackColor)
        }
        set("sub-pos", String(subtitlePosition))
        set("sub-ass-override", options.assStyles ? "scale" : "force")
        set("sub-filter-sdh", options.hideSoundDescriptions ? "yes" : "no")
        set("blend-subtitles", options.assIntoVideo ? "video" : "no")
        if options.readyMs > 0 {
            set("cache-pause-initial", "yes")
            set("cache-pause-wait", String(Double(options.readyMs) / 1000))
        }
        if !options.picture.isEmpty { set("vf", options.picture) }
        if options.startMs > 0 { set("start", String(Double(options.startMs) / 1000)) }
        mpv_request_log_messages(mpv, "no")
        guard mpv_initialize(mpv) >= 0 else {
            failed = true
            return
        }
        // Headers a source asks for, one at a time so commas in a value stay whole.
        for (name, value) in options.headers.sorted(by: { $0.key < $1.key }) {
            command(["change-list", "http-header-fields", "append", "\(name): \(value)"])
        }
        mpv_observe_property(mpv, 0, "sub-text", MPV_FORMAT_STRING)
        mpv_observe_property(mpv, 0, "secondary-sub-text", MPV_FORMAT_STRING)
        let context = Unmanaged.passUnretained(self).toOpaque()
        mpv_set_wakeup_callback(mpv, { raw in
            guard let raw else { return }
            let engine = Unmanaged<MpvEngine>.fromOpaque(raw).takeUnretainedValue()
            engine.queue.async { engine.readEvents() }
        }, context)
        queue.async { [self] in command(["loadfile", url]) }
    }

    // MARK: Calls into mpv (on its queue)

    @discardableResult
    private func command(_ args: [String]) -> Int32 {
        guard let mpv = handle, !released else { return -1 }
        var pointers: [UnsafeMutablePointer<CChar>?] = args.map { strdup($0) }
        pointers.append(nil)
        defer { pointers.forEach { free($0) } }
        return pointers.withUnsafeMutableBufferPointer { buffer -> Int32 in
            buffer.baseAddress!.withMemoryRebound(to: UnsafePointer<CChar>?.self, capacity: buffer.count) { mpv_command(mpv, $0) }
        }
    }

    private func string(_ name: String) -> String? {
        guard let mpv = handle, !released, let raw = mpv_get_property_string(mpv, name) else { return nil }
        let value = String(cString: raw)
        mpv_free(raw)
        return value
    }

    private func double(_ name: String) -> Double? {
        guard let mpv = handle, !released else { return nil }
        var value: Double = 0
        return mpv_get_property(mpv, name, MPV_FORMAT_DOUBLE, &value) >= 0 ? value : nil
    }

    private func int(_ name: String) -> Int? {
        guard let mpv = handle, !released else { return nil }
        var value: Int64 = 0
        return mpv_get_property(mpv, name, MPV_FORMAT_INT64, &value) >= 0 ? Int(value) : nil
    }

    private func flag(_ name: String) -> Bool? {
        guard let mpv = handle, !released else { return nil }
        var value: Int32 = 0
        return mpv_get_property(mpv, name, MPV_FORMAT_FLAG, &value) >= 0 ? value != 0 : nil
    }

    private func setString(_ name: String, _ value: String) {
        guard let mpv = handle, !released else { return }
        mpv_set_property_string(mpv, name, value)
    }

    private func setDouble(_ name: String, _ value: Double) {
        guard let mpv = handle, !released else { return }
        var number: Double = value
        mpv_set_property(mpv, name, MPV_FORMAT_DOUBLE, &number)
    }

    private func setFlag(_ name: String, _ value: Bool) {
        guard let mpv = handle, !released else { return }
        var number: Int32 = value ? 1 : 0
        mpv_set_property(mpv, name, MPV_FORMAT_FLAG, &number)
    }

    private func post(_ work: @escaping () -> Void) {
        queue.async { [weak self] in
            guard let self, !self.released else { return }
            work()
        }
    }

    private func readEvents() {
        guard let mpv = handle, !released else { return }
        while true {
            guard let event = mpv_wait_event(mpv, 0) else { return }
            let id: mpv_event_id = event.pointee.event_id
            if id == MPV_EVENT_NONE { return }
            switch id {
            case MPV_EVENT_PLAYBACK_RESTART:
                started = true
                failed = false
            case MPV_EVENT_END_FILE:
                if let data = event.pointee.data {
                    let end = data.assumingMemoryBound(to: mpv_event_end_file.self).pointee
                    if end.reason == MPV_END_FILE_REASON_ERROR { failed = true }
                }
            case MPV_EVENT_PROPERTY_CHANGE:
                guard let data = event.pointee.data else { break }
                let property = data.assumingMemoryBound(to: mpv_event_property.self).pointee
                let name = String(cString: property.name)
                var text = ""
                if property.format == MPV_FORMAT_STRING, let raw = property.data {
                    if let chars = raw.assumingMemoryBound(to: UnsafePointer<CChar>?.self).pointee { text = String(cString: chars) }
                }
                if name == "sub-text" { mainLine = text } else if name == "secondary-sub-text" { secondLine = text } else { break }
                let lines: String = [secondLine, mainLine].map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
                    .filter { !$0.isEmpty }.joined(separator: "\n")
                DispatchQueue.main.async { [weak self] in self?.onSubtitle?(lines) }
            case MPV_EVENT_SHUTDOWN:
                return
            default:
                break
            }
        }
    }

    // MARK: Reading

    /// What mpv is doing now, read on its queue; nil when it has stopped answering.
    func snapshot() async -> (EngineState, [EngineTrack], [Chapter])? {
        await withCheckedContinuation { continuation in
            queue.async { [self] in
                guard !released else {
                    continuation.resume(returning: nil)
                    return
                }
                continuation.resume(returning: (state(), tracks(), chapters()))
            }
        }
    }

    private func state() -> EngineState {
        // Nothing else can be read before the first picture.
        guard started else { return EngineState(paused: flag("pause") ?? false) }
        let seconds: Double = double("time-pos") ?? 0
        let length: Double = double("duration") ?? 0
        let gamma: String = string("video-params/gamma") ?? ""
        let cached: Bool = flag("paused-for-cache") ?? false
        let seeking: Bool = flag("seeking") ?? false
        return EngineState(
            started: true,
            positionMs: max(0, Int64(seconds * 1000)),
            durationMs: max(0, Int64(length * 1000)),
            paused: flag("pause") ?? false,
            buffering: cached || seeking,
            ended: flag("eof-reached") ?? false,
            frameRate: frameRate(),
            height: int("video-params/h") ?? 0,
            width: int("video-params/w") ?? 0,
            hdr: gamma == "pq" || gamma == "hlg",
            gamma: gamma
        )
    }

    /// The file's own frame rate, else the one mpv measures.
    private func frameRate() -> Double {
        let stated: Double = double("container-fps") ?? 0
        if stated > 0 { return stated }
        return double("estimated-vf-fps") ?? 0
    }

    // The list is read again only when it changes: each reading is many calls.
    private func tracks() -> [EngineTrack] {
        guard started else { return [] }
        let count: Int = int("track-list/count") ?? 0
        if count == trackCount && trackRereads == 0 { return trackCache }
        trackCount = count
        if trackRereads > 0 { trackRereads -= 1 }
        var found: [EngineTrack] = []
        for i in 0..<count {
            let at = "track-list/\(i)"
            guard let id = int("\(at)/id"), let type = string("\(at)/type") else { continue }
            found.append(EngineTrack(
                id: id, type: type, language: string("\(at)/lang"), title: string("\(at)/title"), codec: string("\(at)/codec"),
                channels: type == "audio" ? (int("\(at)/demux-channel-count") ?? 0) : 0,
                selected: flag("\(at)/selected") ?? false, external: flag("\(at)/external") ?? false,
                forced: flag("\(at)/forced") ?? false, isDefault: flag("\(at)/default") ?? false
            ))
        }
        trackCache = found
        return found
    }

    private func chapters() -> [Chapter] {
        guard started else { return [] }
        let count: Int = int("chapter-list/count") ?? 0
        var found: [Chapter] = []
        for i in 0..<count {
            guard let time = double("chapter-list/\(i)/time") else { continue }
            let title: String? = string("chapter-list/\(i)/title")?.nilIfEmpty
            found.append(Chapter(startMs: Int64(time * 1000), title: title))
        }
        return found.count > 1 ? found : []
    }

    /// The picture's size, format and decoder, for the info row.
    func videoDescription() async -> String? {
        await withCheckedContinuation { continuation in
            queue.async { [self] in
                guard started, !released else {
                    continuation.resume(returning: nil)
                    return
                }
                var parts: [String] = []
                if let w = int("video-params/w"), let h = int("video-params/h") { parts.append("\(w) × \(h)") }
                if let format = string("video-format") { parts.append(format.uppercased()) }
                if let decoder = string("hwdec-current"), !decoder.isEmpty, decoder != "no" { parts.append(decoder) }
                continuation.resume(returning: parts.isEmpty ? nil : parts.joined(separator: " · "))
            }
        }
    }

    // MARK: Playing

    /// The TV's refresh rate after it switched, which mpv times its pictures by.
    func displayRate(_ hz: Double) {
        guard hz > 0 else { return }
        post { self.setString("display-fps-override", String(format: "%.3f", hz)) }
    }

    func setPaused(_ paused: Bool) { post { self.setFlag("pause", paused) } }

    func seek(toMs ms: Int64) { post { self.command(["seek", String(Double(max(0, ms)) / 1000), "absolute+exact"]) } }

    func setSpeed(_ speed: Float) { post { self.setDouble("speed", Double(speed)) } }

    private func tracksChanged() { trackRereads = Self.trackRereadCount }

    func selectAudio(_ id: Int) { post { self.setString("aid", String(id)); self.tracksChanged() } }

    /// Nil turns subtitles off.
    func selectSubtitle(_ id: Int?) { post { self.setString("sid", id.map(String.init) ?? "no"); self.tracksChanged() } }

    func addSubtitle(_ address: String, title: String, language: String) {
        post { self.command(["sub-add", address, "select", title, language]); self.tracksChanged() }
    }

    func setSubtitleLifted(_ lifted: Bool) {
        let position: Int = lifted ? min(subtitlePosition, Self.liftedPosition) : subtitlePosition
        post { self.setString("sub-pos", String(position)) }
    }

    func setSubtitleDelay(ms: Int64) { post { self.setDouble("sub-delay", Double(ms) / 1000) } }

    func setAudioDelay(ms: Int64) { post { self.setDouble("audio-delay", Double(ms) / 1000) } }

    private var boosted = false
    private var night = false

    /// Extra loudness in decibels; replaced rather than added again, so levels never stack.
    func setBoost(_ decibels: Int) {
        post {
            if self.boosted { self.command(["af", "remove", "@boost"]) }
            self.boosted = decibels > 0
            if self.boosted { self.command(["af", "add", "@boost:lavfi=[volume=\(decibels)dB]"]) }
        }
    }

    /// Evens out loud and quiet parts; 0 is off, 3 the strongest.
    func setNightLevel(_ level: Int) {
        post {
            if self.night { self.command(["af", "remove", "@night"]) }
            self.night = level > 0
            guard self.night else { return }
            let threshold: String = level == 1 ? "-24dB" : (level == 2 ? "-28dB" : "-32dB")
            let ratio: Int = level == 1 ? 3 : (level == 2 ? 4 : 6)
            let makeup: Int = level == 1 ? 2 : (level == 2 ? 3 : 4)
            self.command(["af", "add", "@night:lavfi=[acompressor=threshold=\(threshold):ratio=\(ratio):makeup=\(makeup)]"])
        }
    }

    /// The Dolby Vision profile of the video playing, when mpv names it (older mpv does not); nil for other video.
    func dolbyProfile() async -> Int? {
        await withCheckedContinuation { continuation in
            queue.async { [self] in
                guard !released, started else {
                    continuation.resume(returning: nil)
                    return
                }
                let profile: Int? = int("current-tracks/video/dolby-vision-profile")
                continuation.resume(returning: profile.flatMap { $0 > 0 ? $0 : nil })
            }
        }
    }

    /// Leaves the Dolby Vision metadata out from here on, so only the HDR10 base layer is shown.
    func stripDolbyVision() {
        post { self.command(["vf", "add", MpvOptions.withoutDolby]) }
    }

    /// How the picture fills the screen.
    func setPicture(stretch: Bool, fill: Bool, zoom: Double) {
        post {
            self.setString("keepaspect", stretch ? "no" : "yes")
            self.setDouble("panscan", fill ? 1 : 0)
            self.setDouble("video-zoom", zoom)
        }
    }

    func release() {
        guard !released else { return }
        queue.async { [self] in
            command(["stop"])
            released = true
            if let mpv = handle {
                mpv_set_wakeup_callback(mpv, nil, nil)
                mpv_terminate_destroy(mpv)
            }
            handle = nil
        }
    }

    /// Subtitles that are pictures, as on discs, which only mpv can draw.
    static func isPicture(_ codec: String?) -> Bool {
        guard let codec = codec?.lowercased() else { return false }
        return ["hdmv_pgs_subtitle", "dvd_subtitle", "dvb_subtitle", "xsub"].contains(codec)
    }

    private static let liftedPosition = 70
    /// About two seconds of readings, for mpv to settle on a new track.
    private static let trackRereadCount = 4
}

extension MpvEngine: OwnEngine {
    var kind: EngineKind { .mpv }
}

/// The view mpv draws into: the engine's Metal layer, filling the view.
final class MpvVideoView: UIView {
    let engine: MpvEngine

    init(engine: MpvEngine) {
        self.engine = engine
        super.init(frame: .zero)
        backgroundColor = .black
        layer.addSublayer(engine.layer)
    }

    required init?(coder: NSCoder) { fatalError("not used") }

    override func layoutSubviews() {
        super.layoutSubviews()
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        engine.layer.frame = bounds
        CATransaction.commit()
    }
}
