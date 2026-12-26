import Foundation
import UIKit
import AVFoundation
import VideoToolbox

/// What the Advanced page shows about this device, the network and the last crash. Kept on this TV; nothing is sent
/// anywhere.
enum Diagnostics {
    private static let speedUrl = "https://speed.cloudflare.com/__down?bytes=25000000"
    private static let speedLimit: TimeInterval = 10
    private static let maxReports = 30

    private static func file(_ name: String) -> URL {
        let base = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0].appendingPathComponent("morivia-diagnostics", isDirectory: true)
        try? FileManager.default.createDirectory(at: base, withIntermediateDirectories: true)
        return base.appendingPathComponent(name)
    }

    // MARK: Crashes

    /// Keeps the last crash on this device; nothing is sent anywhere.
    static func recordCrashes() {
        NSSetUncaughtExceptionHandler { exception in
            let formatter = DateFormatter()
            formatter.locale = Locale(identifier: "en_US_POSIX")
            formatter.dateFormat = "yyyy-MM-dd HH:mm"
            let text = formatter.string(from: Date()) + "\n" + exception.name.rawValue + ": " + (exception.reason ?? "")
                + "\n" + exception.callStackSymbols.prefix(40).joined(separator: "\n")
            try? String(text.prefix(4_000)).write(to: Diagnostics.file("last_crash.txt"), atomically: true, encoding: .utf8)
        }
    }

    /// The last crash as its time and its first line, or nil when there has been none.
    static func lastCrash() -> String? {
        guard let text = try? String(contentsOf: file("last_crash.txt"), encoding: .utf8) else { return nil }
        return text.split(separator: "\n").prefix(2).joined(separator: "  ·  ")
    }

    // MARK: The last video

    /// Keeps the report of the video just played; it holds no addresses.
    static func savePlayback(_ lines: [(String, String)]) {
        let text = lines.map { $0.0 + "\t" + $0.1.replacingOccurrences(of: "\n", with: " ") }.joined(separator: "\n")
        try? text.write(to: file("last_playback.txt"), atomically: true, encoding: .utf8)
    }

    static func lastPlayback() -> [(String, String)] {
        guard let text = try? String(contentsOf: file("last_playback.txt"), encoding: .utf8) else { return [] }
        return text.split(separator: "\n").map { line in
            let parts = line.split(separator: "\t", maxSplits: 1).map(String.init)
            return (parts.first ?? "", parts.count > 1 ? parts[1] : "")
        }
    }

    // MARK: Problem reports

    /// A problem the viewer reported from the player. It is kept on this device only and holds no addresses.
    struct ProblemReport: Identifiable, Equatable {
        let time: Int64
        let reason: String
        let title: String
        let lines: [(String, String)]
        var id: Int64 { time }

        static func == (one: ProblemReport, other: ProblemReport) -> Bool { one.time == other.time }

        var json: JSONObject {
            ["time": time, "reason": reason, "title": title, "lines": lines.map { [$0.0, $0.1] }]
        }

        static func from(_ o: JSONObject) -> ProblemReport {
            let lines: [(String, String)] = ((o["lines"] as? [Any]) ?? []).compactMap { item in
                guard let pair = item as? [Any] else { return nil }
                return ((pair.first as? String) ?? "", (pair.count > 1 ? pair[1] as? String : nil) ?? "")
            }
            return ProblemReport(time: o.long("time") ?? 0, reason: o.str("reason"), title: o.str("title"), lines: lines)
        }
    }

    /// The reports, newest first.
    static func reports() -> [ProblemReport] {
        guard let text = try? String(contentsOf: file("problem_reports.json"), encoding: .utf8) else { return [] }
        return parseArray(text).compactMap { ($0 as? JSONObject).map(ProblemReport.from) }
    }

    @discardableResult
    static func saveReport(_ report: ProblemReport) -> Bool {
        let all: [ProblemReport] = Array(([report] + reports()).prefix(maxReports))
        guard let data = try? JSONSerialization.data(withJSONObject: all.map(\.json)) else { return false }
        return (try? data.write(to: file("problem_reports.json"), options: .atomic)) != nil
    }

    static func clearReports() { try? FileManager.default.removeItem(at: file("problem_reports.json")) }

    // MARK: This device

    static func device() -> String {
        var info = utsname()
        uname(&info)
        let model: String = withUnsafeBytes(of: &info.machine) { raw in
            String(decoding: raw.prefix { $0 != 0 }, as: UTF8.self)
        }
        return "Apple \(model)  ·  tvOS \(UIDevice.current.systemVersion)"
    }

    /// The current picture size and the highest refresh rate the screen offers.
    @MainActor
    static func screen() -> String {
        let screen = UIScreen.main
        let size = screen.nativeBounds.size
        return "\(Int(size.width)) × \(Int(size.height))  ·  \(screen.maximumFramesPerSecond) Hz"
    }

    /// The HDR formats the TV and screen can show.
    static func hdr() -> [String] {
        guard AVPlayer.eligibleForHDRPlayback else { return [] }
        var kinds: [String] = []
        let modes = AVPlayer.availableHDRModes
        if modes.contains(.dolbyVision) { kinds.append("Dolby Vision") }
        if modes.contains(.hdr10) { kinds.append("HDR10") }
        if modes.contains(.hlg) { kinds.append("HLG") }
        return kinds
    }

    /// The video formats this device can decode, and whether in hardware.
    static func decoders() -> [(String, Bool)] {
        let kinds: [(String, CMVideoCodecType)] = [
            ("H.264", kCMVideoCodecType_H264),
            ("HEVC", kCMVideoCodecType_HEVC),
            ("VP9", kCMVideoCodecType_VP9),
            ("AV1", kCMVideoCodecType_AV1),
        ]
        var found: [(String, Bool)] = kinds.map { ($0.0, VTIsHardwareDecodeSupported($0.1)) }
        if hdr().contains("Dolby Vision") { found.append(("Dolby Vision", true)) }
        return found
    }

    // MARK: The network

    /// One service checked by [reach]: its name and how long it took to answer, or nil when it did not.
    struct Reach {
        let name: String
        let ms: Int?
    }

    /**
     * Whether each place Morivia talks to answers: the account server, TMDB and every installed add-on. Only the time an
     * answer takes is kept; nothing is sent but a plain request for a public address.
     */
    static func reach(_ places: [(String, String)]) async -> [Reach] {
        await withTaskGroup(of: (Int, Reach).self) { group in
            for (index, place) in places.enumerated() {
                group.addTask {
                    let start = Date()
                    // A place that does not answer within six seconds counts as down.
                    let answer = try? await MoriviaHttp.send("GET", place.1, timeout: 6)
                    let ok: Bool = answer.map { (100..<500).contains($0.code) } ?? false
                    return (index, Reach(name: place.0, ms: ok ? Int(Date().timeIntervalSince(start) * 1000) : nil))
                }
            }
            var results: [(Int, Reach)] = []
            for await result in group { results.append(result) }
            return results.sorted { $0.0 < $1.0 }.map(\.1)
        }
    }

    /// The time a small request takes to come back, the middle one of five, in milliseconds.
    static func latency() async throws -> Int {
        var times: [Int] = []
        // The first one also opens the connection, so it is left out.
        for round in 0...5 {
            let start = Date()
            let answer = try await MoriviaHttp.send("GET", "https://speed.cloudflare.com/__down?bytes=0")
            guard (200..<300).contains(answer.code) else { throw HttpError(code: answer.code, message: "") }
            if round > 0 { times.append(Int(Date().timeIntervalSince(start) * 1000)) }
        }
        times.sort()
        return times[times.count / 2]
    }

    /// Downloads for up to ten seconds, by default test data, and returns the speed in Mbit/s.
    static func speed(_ url: String = speedUrl, headers: [String: String] = [:]) async throws -> Double {
        guard let address = URL(string: url) else { throw HttpError(code: 0, message: "bad address") }
        var request = URLRequest(url: address)
        for (k, v) in headers { request.setValue(v, forHTTPHeaderField: k) }
        request.setValue(MoriviaHttp.userAgent, forHTTPHeaderField: "User-Agent")
        let counter = SpeedCounter(limit: speedLimit)
        return try await counter.run(request)
    }
}

/// Counts the bytes of one download as they arrive and stops it after [limit] seconds.
private final class SpeedCounter: NSObject, URLSessionDataDelegate, @unchecked Sendable {
    private let limit: TimeInterval
    private var total = 0
    private var start = Date()
    private var failed = false
    private var finish: CheckedContinuation<Double, Error>?
    private let lock = NSLock()

    init(limit: TimeInterval) { self.limit = limit }

    func run(_ request: URLRequest) async throws -> Double {
        let session = URLSession(configuration: .ephemeral, delegate: self, delegateQueue: nil)
        defer { session.finishTasksAndInvalidate() }
        return try await withCheckedThrowingContinuation { continuation in
            lock.lock()
            finish = continuation
            start = Date()
            lock.unlock()
            session.dataTask(with: request).resume()
        }
    }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive response: URLResponse,
                    completionHandler: @escaping (URLSession.ResponseDisposition) -> Void) {
        let ok: Bool = (response as? HTTPURLResponse).map { (200..<300).contains($0.statusCode) } ?? false
        if !ok {
            lock.lock(); failed = true; lock.unlock()
        }
        completionHandler(ok ? .allow : .cancel)
    }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive data: Data) {
        lock.lock()
        total += data.count
        let over: Bool = Date().timeIntervalSince(start) >= limit
        lock.unlock()
        if over { dataTask.cancel() }
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        lock.lock()
        let continuation = finish
        finish = nil
        let seconds: Double = max(0.001, Date().timeIntervalSince(start))
        let bytes: Int = total
        let bad: Bool = failed || (bytes == 0 && error != nil)
        lock.unlock()
        if bad { continuation?.resume(throwing: HttpError(code: 0, message: "")) } else { continuation?.resume(returning: Double(bytes) * 8 / seconds / 1e6) }
    }
}
