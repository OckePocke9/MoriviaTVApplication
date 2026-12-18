import Foundation

/**
 * Lines a subtitle file up with the video. The video gives a reference in steps of `stepMs`: how
 * much speech was heard there, or whether the video's own subtitle showed words. The file's cues are
 * slid over it, and the shift where the two follow each other best is the answer.
 */
enum SubtitleSync {
    static let stepMs: Int64 = 100
    private static let furthestMs: Int64 = 90_000

    /// `delayMs` is how much later the file's cues should show; `match` runs from 0 to 1.
    struct Result: Equatable, Sendable {
        let delayMs: Int64
        let match: Float
        let certain: Bool
    }

    /// One line of a file and the moment it comes on.
    struct Line: Equatable, Sendable {
        let startMs: Int64
        let text: String
    }

    private static let styleMarks: NSRegularExpression = compiledRegex(#"<[^>]*>|\{[^}]*\}"#, ignoreCase: false)

    private static func lines(_ file: String) -> [String] {
        var out: [String] = []
        file.enumerateLines { line, _ in out.append(line) }
        return out
    }

    /// The times, in milliseconds, between which a file has words on screen. SubRip, WebVTT and ASS.
    static func cueTimes(_ file: String) -> [ClosedRange<Int64>] {
        var out: [ClosedRange<Int64>] = []
        for line in lines(file) {
            if let arrow = line.range(of: "-->"), arrow.lowerBound > line.startIndex {
                let before = String(line[..<arrow.lowerBound]).trimmed
                let after = String(line[arrow.upperBound...]).trimmed.substringBefore(" ")
                guard let from = time(before), let to = time(after) else { continue }
                if to > from { out.append(from...to) }
            } else if line.hasPrefix("Dialogue:") {
                let parts: [Substring] = line.dropFirst("Dialogue:".count).split(separator: ",", maxSplits: 3, omittingEmptySubsequences: false)
                if parts.count < 3 { continue }
                guard let from = time(String(parts[1]).trimmed), let to = time(String(parts[2]).trimmed) else { continue }
                if to > from { out.append(from...to) }
            }
        }
        return out.sorted { $0.lowerBound < $1.lowerBound }
    }

    /// Each line of a file with the moment it comes on, without styling marks. For picking one by eye.
    static func cueLines(_ file: String) -> [Line] {
        var out: [Line] = []
        var from: Int64?
        var words: [String] = []
        func close() {
            if let start = from, !words.isEmpty { out.append(Line(startMs: start, text: words.joined(separator: " "))) }
            from = nil
            words.removeAll()
        }
        for raw in lines(file) {
            let line: String = raw.trimmed
            if let arrow = line.range(of: "-->"), arrow.lowerBound > line.startIndex {
                close()
                from = time(String(line[..<arrow.lowerBound]).trimmed)
            } else if line.hasPrefix("Dialogue:") {
                let parts: [Substring] = line.dropFirst("Dialogue:".count).split(separator: ",", maxSplits: 9, omittingEmptySubsequences: false)
                if parts.count < 10 { continue }
                guard let start = time(String(parts[1]).trimmed) else { continue }
                let text: String = clean(String(parts[9]).replacingOccurrences(of: "\\N", with: " "))
                if !text.isEmpty { out.append(Line(startMs: start, text: text)) }
            } else if line.isEmpty {
                close()
            } else if from != nil {
                let text: String = clean(line)
                if !text.isEmpty { words.append(text) }
            }
        }
        close()
        return out.sorted { $0.startMs < $1.startMs }
    }

    private static func clean(_ text: String) -> String {
        let range = NSRange(text.startIndex..., in: text)
        return styleMarks.stringByReplacingMatches(in: text, options: [], range: range, withTemplate: "").trimmed
    }

    /// "01:02:03,450", "02:03.450" or "1:02:03.45".
    private static func time(_ text: String) -> Int64? {
        let parts: [String] = text.replacingOccurrences(of: ",", with: ".").components(separatedBy: ":")
        guard (2...3).contains(parts.count), let seconds = Double(parts[parts.count - 1]) else { return nil }
        var total: Int64 = 0
        for part in parts.dropLast() {
            guard let value = Int64(part) else { return nil }
            total = total * 60 + value
        }
        let fraction: Double = (seconds * 1000).rounded()
        return total * 60_000 + Int64(fraction)
    }

    /// `reference` maps a step of the video (time / `stepMs`) to a value from 0 to 1.
    static func match(_ reference: [Int64: Float], cues: [ClosedRange<Int64>]) -> Result? {
        if reference.count < 100 || cues.isEmpty { return nil }
        let steps: [Int64] = reference.keys.sorted()
        let values: [Float] = steps.map { reference[$0] ?? 0 }
        var total: Double = 0
        for v in values { total += Double(v) }
        let mean = Float(total / Double(values.count))
        var spread: Double = 0
        for v in values {
            let off = Double(v - mean)
            spread += off * off
        }
        if spread < 1e-3 { return nil }

        // The file as steps with and without words.
        var latest: Int64 = 0
        for cue in cues where cue.upperBound > latest { latest = cue.upperBound }
        let last = Int(latest / stepMs) + 1
        var shown = [Bool](repeating: false, count: last + 1)
        for cue in cues {
            let first = Int(cue.lowerBound / stepMs)
            let end = Int(cue.upperBound / stepMs)
            if first >= end { continue }
            for i in first..<end where i >= 0 && i < shown.count { shown[i] = true }
        }

        let reach = Int(furthestMs / stepMs)
        var scores = [Float](repeating: 0, count: reach * 2 + 1)
        let count = Double(steps.count)
        for shift in -reach...reach {
            var covered = 0
            var sum: Double = 0
            for i in 0..<steps.count {
                let at: Int64 = steps[i] - Int64(shift)
                if at >= 0 && at < Int64(shown.count) && shown[Int(at)] {
                    covered += 1
                    sum += Double(values[i] - mean)
                }
            }
            let share: Double = Double(covered) / count
            let other: Double = count * share * (1 - share)
            let both: Double = other < 1e-6 ? 0 : sum / (spread * other).squareRoot()
            scores[shift + reach] = Float(both)
        }
        var best = 0
        for i in scores.indices where scores[i] > scores[best] { best = i }
        // Certain when the best shift stands clearly above every shift that is not its neighbour.
        var next: Float = -1
        for i in scores.indices where abs(i - best) > 20 && scores[i] > next { next = scores[i] }
        let top: Float = scores[best]
        let certain: Bool = top >= 0.2 && top >= next * 1.15 + 0.02
        let delay: Int64 = Int64(best - reach) * stepMs
        return Result(delayMs: delay, match: min(max(top, 0), 1), certain: certain)
    }
}
