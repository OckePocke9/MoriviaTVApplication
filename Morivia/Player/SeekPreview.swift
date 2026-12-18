import SwiftUI
import AVFoundation

/**
 * Pictures from the film itself for the place being jumped to, read from the file in the background. Only for films
 * that are one file on the web that AVFoundation can read; one reader per player, kept until the player closes. The
 * port of `FrameReader`.
 */
@MainActor
final class FrameReader {
    private let generator: AVAssetImageGenerator
    private var broken = false
    private var busy = false
    /// Pictures already read, by ten-second step, oldest first.
    private var kept: [Int64: CGImage] = [:]
    private var order: [Int64] = []
    /// The file is one MPEG-4 or QuickTime file, which can be read even while MPV plays it.
    let plainFile: Bool

    private static let stepMs: Int64 = 10_000
    private static let keep = 60

    private init(url: URL, headers: [String: String], plainFile: Bool) {
        var options: [String: Any] = [:]
        if !headers.isEmpty { options["AVURLAssetHTTPHeaderFieldsKey"] = headers }
        let asset = AVURLAsset(url: url, options: options)
        let made = AVAssetImageGenerator(asset: asset)
        made.appliesPreferredTrackTransform = true
        made.maximumSize = CGSize(width: 320, height: 180)
        // The nearest key frame is enough, and much quicker to read.
        made.requestedTimeToleranceBefore = CMTime(seconds: 5, preferredTimescale: 600)
        made.requestedTimeToleranceAfter = CMTime(seconds: 5, preferredTimescale: 600)
        generator = made
        self.plainFile = plainFile
    }

    /// A reader for this address, or nil when it is not one file that can be read from here.
    static func forUrl(_ link: String, headers: [String: String]) -> FrameReader? {
        guard link.hasPrefix("http"), let url = URL(string: link) else { return nil }
        let path: String = link.substringBefore("?").lowercased()
        let streamed: [String] = [".m3u8", ".mpd", ".ts"]
        if streamed.contains(where: { path.hasSuffix($0) }) { return nil }
        let plain: [String] = [".mp4", ".m4v", ".mov"]
        return FrameReader(url: url, headers: headers, plainFile: plain.contains { path.hasSuffix($0) })
    }

    /// The picture near [ms], or nil when the file gives none there. A file that cannot be read is not tried again.
    func frame(at ms: Int64) async -> CGImage? {
        if broken || busy { return nil }
        let step: Int64 = ms / Self.stepMs
        if let found = kept[step] { return found }
        busy = true
        defer { busy = false }
        let time = CMTime(value: step * Self.stepMs, timescale: 1000)
        do {
            let answer = try await generator.image(at: time)
            let picture: CGImage = answer.image
            kept[step] = picture
            order.append(step)
            if order.count > Self.keep { kept[order.removeFirst()] = nil }
            return picture
        } catch {
            broken = true
            return nil
        }
    }

    /// Lets the file go; reading after this gives nothing.
    func close() {
        broken = true
        generator.cancelAllCGImageGeneration()
        kept = [:]
        order = []
    }
}

/**
 * The picture at [targetMs] above the timeline, placed over its point on the bar, while the player is still loading
 * after a jump. Nothing shows when the file gives no picture there. Laid over the bar, as wide as it.
 */
struct SeekPreview: View {
    let reader: FrameReader?
    let targetMs: Int64
    let durationMs: Int64
    let waiting: Bool
    @State private var frame: (Int64, CGImage)?

    private static let width: CGFloat = dp(240)
    private static let height: CGFloat = dp(135)

    var body: some View {
        GeometryReader { geo in
            preview(barWidth: geo.size.width)
        }
        .allowsHitTesting(false)
        .task(id: "\(targetMs)|\(waiting)") {
            guard waiting, let reader, durationMs > 0 else { return }
            // Waits for the jumping to settle before reading.
            try? await Task.sleep(for: .milliseconds(250))
            if Task.isCancelled { return }
            if let picture = await reader.frame(at: targetMs) { frame = (targetMs, picture) }
        }
    }

    @ViewBuilder
    private func preview(barWidth: CGFloat) -> some View {
        if let shown = frame, waiting, durationMs > 0, abs(shown.0 - targetMs) < 15_000 {
            let share: CGFloat = min(1, max(0, CGFloat(targetMs) / CGFloat(durationMs)))
            let room: CGFloat = max(0, barWidth - Self.width)
            let x: CGFloat = min(room, max(0, barWidth * share - Self.width / 2))
            let total: CGFloat = Self.height + dp(6) + dp(24)
            VStack(spacing: dp(6)) {
                Image(decorative: shown.1, scale: 1)
                    .resizable()
                    .aspectRatio(contentMode: .fill)
                    .frame(width: Self.width, height: Self.height)
                    .background(Color.black)
                    .clipShape(RoundedRectangle(cornerRadius: dp(10)))
                    .overlay(RoundedRectangle(cornerRadius: dp(10)).stroke(Color.white, lineWidth: dp(2)))
                Text(playerClock(targetMs)).font(MoriviaText.small).foregroundStyle(.white)
            }
            .frame(width: Self.width, height: total)
            .offset(x: x, y: -total - dp(12))
        }
    }
}
