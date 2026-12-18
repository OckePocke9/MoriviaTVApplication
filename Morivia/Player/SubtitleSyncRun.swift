import SwiftUI
import AVFoundation

/// What a run of lining a subtitle file up with the video is doing.
enum SyncState: Equatable {
    /// Gathering the video's side of the comparison; seconds gathered so far.
    case listening(seconds: Int)
    case done(delayMs: Int64)
    /// The text key that says what went wrong.
    case failed(key: String)
}

/**
 * One run of lining an add-on's subtitle file up with the video, against the video's own subtitles: where those
 * show words, the file should too. The speech run of Android (a voice detector model listening to the sound) is not
 * on the Apple TV. The port of `SubtitleSyncJob`.
 */
@MainActor @Observable
final class SubtitleSyncJob {
    var state: SyncState?
    /// Set when the viewer picks something else, so that nothing is put back.
    @ObservationIgnored var abandoned = false
    @ObservationIgnored private var reference: [Int64: Float] = [:]
    @ObservationIgnored private var heard: [Int64: Int] = [:]

    private static let firstTrySeconds = 45
    private static let longestSeconds = 240

    /// Adds a value for the video's step at [timeMs]; several in one step are averaged.
    func add(timeMs: Double, value: Float) {
        let step = Int64(timeMs / Double(SubtitleSync.stepMs))
        let count: Int = heard[step] ?? 0
        let before: Float = reference[step] ?? 0
        reference[step] = (before * Float(count) + value) / Float(count + 1)
        heard[step] = count + 1
    }

    /**
     * Waits for enough of the reference and compares it with the cues, trying again with more until the answer is
     * clear or the longest time has been gathered. Gives the delay to use, or nil.
     */
    func compare(_ cues: [ClosedRange<Int64>], stillPossible: () -> Bool) async -> Int64? {
        var next: Int = Self.firstTrySeconds
        var waited = 0
        while !Task.isCancelled {
            try? await Task.sleep(for: .seconds(1))
            if Task.isCancelled { return nil }
            waited += 1
            let gathered: [Int64: Float] = reference
            let seconds = Int(Int64(gathered.count) * SubtitleSync.stepMs / 1000)
            state = .listening(seconds: seconds)
            let last: Bool = seconds >= Self.longestSeconds || waited >= Self.longestSeconds * 2 || !stillPossible()
            if seconds >= next || last {
                next = seconds + 15
                let result: SubtitleSync.Result? = await Task.detached(priority: .utility) {
                    SubtitleSync.match(gathered, cues: cues)
                }.value
                if let result, result.certain { return result.delayMs }
                if last { return nil }
            }
        }
        return nil
    }

    /// The add-on file's cue times, or nil when it cannot be fetched or read.
    static func cues(_ sub: AddonSubtitle) async -> [ClosedRange<Int64>]? {
        guard let text = await subtitleFileText(sub) else { return nil }
        let found: [ClosedRange<Int64>] = SubtitleSync.cueTimes(text)
        return found.isEmpty ? nil : found
    }
}

/// An add-on file's text, or nil when it cannot be fetched. A file kept on the TV (an unpacked archive) is read too.
func subtitleFileText(_ sub: AddonSubtitle) async -> String? {
    guard let url = URL(string: sub.url) else { return nil }
    guard let answer = try? await MoriviaHttp.session.data(from: url) else { return nil }
    let data: Data = answer.0
    let text: String = SubtitleText.decode(data, language: sub.lang)
    return text.hasPrefix("\u{FEFF}") ? String(text.dropFirst()) : text
}

/// An add-on file's lines with their times, for picking by eye; empty when it cannot be read.
func subtitleLines(_ sub: AddonSubtitle) async -> [SubtitleSync.Line] {
    guard let text = await subtitleFileText(sub) else { return [] }
    return SubtitleSync.cueLines(text)
}

/// What the run is doing, in a pill at the top of the picture.
struct SyncChip: View {
    let state: SyncState

    var body: some View {
        Text(text)
            .font(MoriviaText.body)
            .foregroundStyle(.white)
            .padding(.horizontal, dp(20))
            .padding(.vertical, dp(10))
            .background(Capsule().fill(MoriviaColors.dialog))
            .padding(.top, dp(24))
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
            .allowsHitTesting(false)
    }

    private var text: String {
        switch state {
        case .listening(let seconds):
            return L("sync_sub_reading", seconds)
        case .done(let delayMs):
            let shown: String = String(format: "%+.1f", locale: Strings.locale, Double(delayMs) / 1000)
            return L("sync_sub_done", shown)
        case .failed(let key):
            return L(key)
        }
    }
}

/**
 * Tells whether the video's own subtitle shows words at the moment, without drawing anything: the standard player
 * hands its subtitle lines here as they come and go.
 */
final class LegibleWatcher: NSObject, AVPlayerItemLegibleOutputPushDelegate {
    let output = AVPlayerItemLegibleOutput(mediaSubtypesForNativeRepresentation: [])
    /// Read and written on the main queue only.
    private(set) var showing = false

    override init() {
        super.init()
        output.setDelegate(self, queue: .main)
        output.advanceIntervalForDelegateInvocation = 0
    }

    func legibleOutput(_ output: AVPlayerItemLegibleOutput, didOutputAttributedStrings strings: [NSAttributedString],
                       nativeSampleBuffers nativeSamples: [Any], forItemTime itemTime: CMTime) {
        showing = strings.contains { !$0.string.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
    }
}
