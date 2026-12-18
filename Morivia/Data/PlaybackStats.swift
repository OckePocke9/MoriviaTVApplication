import Foundation

/**
 * What is measured while one video plays, for the statistics overlay and the last playback report. The player
 * hands it what the engine reports (decoders, formats, buffering, jumps, dropped frames, network speed), so it
 * works the same for every engine.
 */
@MainActor
final class PlaybackStats {
    private let made: TimeInterval = ProcessInfo.processInfo.systemUptime
    private(set) var videoDecoder = ""
    private(set) var audioDecoder = ""
    /// The picture and sound in words, as `describeVideo` and `describeAudio` give them.
    private(set) var video = ""
    private(set) var audio = ""
    private(set) var firstFrameMs: Int64 = -1
    private(set) var rebuffers = 0
    private var rebufferedMs: Int64 = 0
    private var rebufferStart: TimeInterval = 0
    private(set) var droppedFrames = 0
    /// Bits per second the network delivers, 0 when not known.
    private(set) var bandwidth: Int64 = 0
    /// Set after a jump, so the wait that follows it is not counted as a stall.
    private var jumped = false
    private var buffering = false

    var rebufferMs: Int64 {
        let running: Int64 = rebufferStart > 0 ? Self.since(rebufferStart) : 0
        return rebufferedMs + running
    }

    private static func since(_ start: TimeInterval) -> Int64 {
        Int64((ProcessInfo.processInfo.systemUptime - start) * 1000)
    }

    func videoDecoderChosen(_ name: String) { videoDecoder = name }

    func audioDecoderChosen(_ name: String) { audioDecoder = name }

    func videoChanged(_ description: String) { video = description }

    func audioChanged(_ description: String) { audio = description }

    func firstFrameShown() {
        if firstFrameMs < 0 { firstFrameMs = Self.since(made) }
    }

    func jumpedTo() { jumped = true }

    /// Called whenever the engine starts or stops waiting for data.
    func bufferingChanged(_ now: Bool) {
        if now == buffering { return }
        buffering = now
        if now {
            if firstFrameMs >= 0 && !jumped {
                rebuffers += 1
                rebufferStart = ProcessInfo.processInfo.systemUptime
            }
        } else {
            if rebufferStart > 0 { rebufferedMs += Self.since(rebufferStart) }
            rebufferStart = 0
            jumped = false
        }
    }

    /// The engine's running count of dropped frames since the video started.
    func droppedFramesCounted(_ total: Int) {
        if total > droppedFrames { droppedFrames = total }
    }

    func bandwidthMeasured(_ bitsPerSecond: Int64) { bandwidth = bitsPerSecond }

    // MARK: Words

    static func describeVideo(width: Int, height: Int, codec: String?, frameRate: Double) -> String {
        var parts: [String] = []
        if width > 0 { parts.append("\(width) × \(height)") }
        if let codec, !codec.isEmpty { parts.append(codec) }
        if frameRate > 0 { parts.append(String(format: "%.3f fps", locale: posix, frameRate)) }
        return parts.joined(separator: " · ")
    }

    static func describeAudio(codec: String?, channels: Int, sampleRate: Int) -> String {
        var parts: [String] = []
        if let codec, !codec.isEmpty { parts.append(codec) }
        if channels > 0 { parts.append("\(channels) ch") }
        if sampleRate > 0 { parts.append("\(sampleRate / 1000) kHz") }
        return parts.joined(separator: " · ")
    }

    static func megabits(_ bits: Int64) -> String {
        String(format: "%.1f Mbit/s", locale: posix, Double(bits) / 1_000_000)
    }

    static func seconds(_ ms: Int64) -> String {
        String(format: "%.1f s", locale: posix, Double(ms) / 1000)
    }

    private static let posix = Locale(identifier: "en_US_POSIX")
}
