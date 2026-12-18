import Foundation

/**
 * Where the end credits begin, per video id, when skip times or chapter names tell it. A play stopped inside the
 * credits counts as finished: it leaves Continue Watching and reaches Simkl as watched to the end.
 */
enum EndCredits {
    private static let starts = EndCreditsTable()

    static func note(_ videoId: String, startMs: Int64?) {
        starts.set(videoId, startMs)
    }

    /// True when `positionMs` lies inside the known end credits of `videoId`.
    static func reached(_ videoId: String, positionMs: Int64) -> Bool {
        guard let start = starts.get(videoId) else { return false }
        return positionMs >= start
    }

    static func forget(_ videoId: String) {
        starts.set(videoId, nil)
    }
}

/// The starts, safe to read and write from any thread.
private final class EndCreditsTable: @unchecked Sendable {
    private let lock = NSLock()
    private var starts: [String: Int64] = [:]

    func get(_ videoId: String) -> Int64? {
        lock.lock()
        defer { lock.unlock() }
        return starts[videoId]
    }

    func set(_ videoId: String, _ startMs: Int64?) {
        lock.lock()
        defer { lock.unlock() }
        starts[videoId] = startMs
    }
}

/// Notes where the end credits begin, when they come in the last half of the video.
func noteCredits(_ request: PlayRequest, segments: [SkipSegment], durationMs: Int64) {
    let found: String? = request.video?.id ?? request.meta?.id
    guard let id = found else { return }
    let outro: SkipSegment? = segments.first { $0.kind == .outro && $0.startMs > durationMs / 2 }
    EndCredits.note(id, startMs: outro?.startMs)
}
