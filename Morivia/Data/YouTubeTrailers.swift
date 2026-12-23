import Foundation

/// Where a trailer's video comes from.
enum TrailerSource {
    /// An HLS list with every quality, which AVPlayer plays as it is.
    case hls(String)
    /// Picture and sound as two MP4 files, played together.
    case split(video: String, audio: String)
    /// One file with picture and sound.
    case single(String)

    var firstUrl: String {
        switch self {
        case .hls(let url), .single(let url): return url
        case .split(let video, _): return video
        }
    }
}

/**
 * Finds a YouTube trailer's video files, so the trailer plays in Morivia's own player instead of YouTube's.
 *
 * It asks YouTube's player service the way YouTube's own apps do, trying several of its
 * clients in turn. On Apple TV the HLS list is taken first (AVPlayer chooses the quality, up to 1080p, or 4K when allowed), then
 * H.264 picture with AAC sound as two files, then one file with both. A file whose address YouTube scrambles is passed
 * over. When YouTube asks to slow down, no more questions are sent for a while (one minute, doubling up to a quarter
 * of an hour).
 */
actor YouTubeTrailers {
    static let shared = YouTubeTrailers()

    /**
     * All YouTube traffic is paused, as on the Google TV app (Android `TRAILERS_PAUSED`, the owner, 2026-12-20: YouTube was
     * bot-checking his home network). While true the app sends nothing to YouTube: no trailers, no previews, no
     * extraction and no YouTube pictures, and Trailer shows a short notice instead. Set it back to false at the trailer
     * stage; every trailer path comes back as it was.
     */
    static let trailersPaused = true

    /// The height of the best picture taken: 1080p, or 2160p with 4K trailers on.
    nonisolated static func maxHeight(_ allow4k: Bool) -> Int { allow4k ? 2160 : 1080 }

    private var apiKey: String?
    private var visitor: String?
    private var configUntil = Date.distantPast
    private var blockedUntil = Date.distantPast
    private var strikes = 0
    private var found: [String: (TrailerSource, Date)] = [:]
    private var running: [String: Task<TrailerSource?, Never>] = [:]

    var rateLimited: Bool { Date() < blockedUntil }

    /// The video files of the YouTube video [id], or nil when none can be played here. Asked once at a time per video.
    func resolve(_ id: String, maxHeight: Int) async -> TrailerSource? {
        if Self.trailersPaused { return nil }
        let key = "\(id)|\(maxHeight)"
        if let (source, until) = found[key] {
            if Date() < until { return source }
            found[key] = nil
        }
        if let waiting = running[key] { return await waiting.value }
        let task = Task { await self.extract(id, maxHeight: maxHeight, retried: false) }
        running[key] = task
        let result = await task.value
        running[key] = nil
        if let result { found[key] = (result, Self.expiry(result)) }
        return result
    }

    /// Drops the files found for [id] after YouTube stopped serving them, so they are not tried again.
    func forget(_ id: String, maxHeight: Int) { found["\(id)|\(maxHeight)"] = nil }

    /// The first of [ids] that can play here, trying at most three.
    func firstPlayable(_ ids: [String], maxHeight: Int) async -> (String, TrailerSource)? {
        if Self.trailersPaused { return nil }
        var seen: Set<String> = []
        let list: [String] = ids.filter { seen.insert($0).inserted }
        for id in list.prefix(Self.tried) {
            if rateLimited { return nil }
            if let source = await resolve(id, maxHeight: maxHeight) { return (id, source) }
        }
        return nil
    }

    private func extract(_ id: String, maxHeight: Int, retried: Bool) async -> TrailerSource? {
        if Self.trailersPaused || rateLimited { return nil }
        guard let (key, visitorId) = await config() else { return nil }
        var answers: [(Int, JSONObject)] = []
        var stale = 0
        for (index, client) in Self.clients.enumerated() {
            guard let answer = await player(id, client, key, visitorId) else { continue }
            let playability: JSONObject? = answer.obj("playabilityStatus")
            let status: String = playability?.str("status") ?? ""
            if status == "LOGIN_REQUIRED" {
                let screen: String = playability?.obj("errorScreen").map { String(describing: $0) } ?? ""
                let reason: String = ((playability?.str("reason") ?? "") + " " + screen).lowercased()
                if reason.range(of: "\\bbot\\b", options: .regularExpression) != nil {
                    slowDown()
                    return nil
                }
                if !reason.contains("age") { stale += 1 }
                continue
            }
            if status != "OK" { continue }
            answers.append((index, answer))
            // An HLS list found: the other apps need not be asked.
            if Self.hlsUrl(answers) != nil { break }
        }
        if answers.isEmpty && stale == Self.clients.count && !retried {
            configUntil = .distantPast
            return await extract(id, maxHeight: maxHeight, retried: true)
        }
        guard let source = Self.pick(answers, maxHeight: maxHeight) else { return nil }
        strikes = 0
        return await Self.reachable(source)
    }

    // MARK: The watch page

    private func config() async -> (String, String?)? {
        if Self.trailersPaused { return nil }
        if let apiKey, Date() < configUntil { return (apiKey, visitor) }
        let headers = ["User-Agent": Self.pageAgent, "Accept-Language": "en-US,en;q=0.9"]
        var page: String?
        if let answer = try? await MoriviaHttp.send("GET", "https://www.youtube.com/watch?v=dQw4w9WgXcQ&hl=en", headers: headers) {
            if answer.code == 429 { slowDown() } else if (200..<300).contains(answer.code) { page = answer.text }
        }
        if let page, let key = Self.first("\"INNERTUBE_API_KEY\":\"([^\"]+)\"", in: page) {
            apiKey = key
            visitor = Self.first("\"VISITOR_DATA\":\"([^\"]+)\"", in: page)
            configUntil = Date().addingTimeInterval(Self.configFor)
        } else if apiKey == nil {
            // YouTube's public key for its web player, for a short while, when the page cannot be read.
            apiKey = Self.publicKey
            visitor = nil
            configUntil = Date().addingTimeInterval(Self.fallbackConfigFor)
        }
        guard let apiKey else { return nil }
        return (apiKey, visitor)
    }

    private func player(_ id: String, _ client: Client, _ key: String, _ visitorId: String?) async -> JSONObject? {
        var context: JSONObject = ["clientName": client.name, "clientVersion": client.version, "hl": "en", "gl": "US", "userAgent": client.agent]
        for (k, v) in client.extra { context[k] = v }
        if let visitorId { context["visitorData"] = visitorId }
        let body: JSONObject = [
            "videoId": id, "contentCheckOk": true, "racyCheckOk": true,
            "context": ["client": context],
            "playbackContext": ["contentPlaybackContext": ["html5Preference": "HTML5_PREF_WANTS"]],
        ]
        guard let data = try? JSONSerialization.data(withJSONObject: body) else { return nil }
        var headers: [String: String] = [
            "Origin": "https://www.youtube.com", "User-Agent": client.agent,
            "X-YouTube-Client-Name": String(client.number), "X-YouTube-Client-Version": client.version,
        ]
        if let visitorId { headers["X-Goog-Visitor-Id"] = visitorId }
        guard let answer = try? await MoriviaHttp.send("POST", "https://www.youtube.com/youtubei/v1/player?key=\(key)&prettyPrint=false",
                                                       headers: headers, body: data) else { return nil }
        if answer.code == 429 {
            slowDown()
            return nil
        }
        return (200..<300).contains(answer.code) ? parseObject(answer.text) : nil
    }

    private func slowDown() {
        strikes += 1
        let wait: TimeInterval = min(Self.maxWait, Self.minWait * pow(2, Double(min(strikes - 1, 4))))
        blockedUntil = Date().addingTimeInterval(wait)
    }

    // MARK: Choosing the files

    private struct Format {
        let url: String
        let client: Int
        let mime: String
        let codecs: String
        let height: Int
        let width: Int
        let fps: Int
        let bitrate: Int64
        let hdr: Bool
        let defaultAudio: Bool

        var video: Bool { mime.hasPrefix("video/") }
        var audio: Bool { mime.hasPrefix("audio/") }
        var mp4: Bool { mime.hasSuffix("/mp4") }
        var throttled: Bool { URLComponents(string: url)?.queryItems?.contains { $0.name == "n" } ?? false }
        /// What AVPlayer plays from a plain file: H.264 picture, AAC sound.
        var playable: Bool { mp4 && (codecs.hasPrefix("avc1") || codecs.hasPrefix("mp4a")) }
    }

    private static func hlsUrl(_ answers: [(Int, JSONObject)]) -> String? {
        for (_, answer) in answers {
            if let url = answer.obj("streamingData")?.str("hlsManifestUrl"), url.hasPrefix("http") { return url }
        }
        return nil
    }

    private static func pick(_ answers: [(Int, JSONObject)], maxHeight: Int) -> TrailerSource? {
        if let hls = hlsUrl(answers) { return .hls(hls) }
        let adaptive: [Format] = answers.flatMap { formats($0.0, $0.1.obj("streamingData")?.arr("adaptiveFormats")) }
        let allVideos: [Format] = adaptive.filter { $0.video && !$0.hdr && $0.playable }
        let fitting: [Format] = allVideos.filter { $0.height <= maxHeight && $0.width <= maxHeight * 16 / 9 }
        let videos: [Format] = fitting.isEmpty ? allVideos : fitting
        let audios: [Format] = adaptive.filter { $0.audio && $0.playable }
        let video = best(videos) { Int64($0.height) * 1_000_000_000 + Int64($0.fps) * 1_000_000 + $0.bitrate }
        let audio = best(audios) { $0.bitrate }
        if let video, let audio { return .split(video: video.url, audio: audio.url) }
        let muxed: [Format] = answers.flatMap { formats($0.0, $0.1.obj("streamingData")?.arr("formats")) }.filter { $0.video && $0.mp4 }
        let fittingMuxed: [Format] = muxed.filter { $0.height <= maxHeight }
        let single = best(fittingMuxed.isEmpty ? muxed : fittingMuxed) { Int64($0.height) * 1_000_000_000 + $0.bitrate }
        return single.map { .single($0.url) }
    }

    /// The best format: the default sound track, the highest score, an unthrottled address, then the app asked first.
    private static func best(_ list: [Format], score: (Format) -> Int64) -> Format? {
        let first: [Format] = list.filter { $0.client == 0 }
        let preferred: [Format] = first.isEmpty ? list : first
        return preferred.sorted { a, b in
            if a.defaultAudio != b.defaultAudio { return a.defaultAudio }
            let sa: Int64 = score(a)
            let sb: Int64 = score(b)
            if sa != sb { return sa > sb }
            if a.throttled != b.throttled { return !a.throttled }
            return a.client < b.client
        }.first
    }

    private static func formats(_ client: Int, _ array: [Any]?) -> [Format] {
        (array ?? []).compactMap { item -> Format? in
            guard let f = item as? JSONObject else { return nil }
            // A scrambled address needs YouTube's own player code to read; it is passed over.
            guard let url = f.str("url").nilIfEmpty, url.hasPrefix("http") else { return nil }
            let type: String = f.str("mimeType")
            let mime: String = type.substringBefore(";").trimmed
            let codecs: String = first("codecs=\"([^\"]+)\"", in: type) ?? ""
            let label: String = f.str("qualityLabel")
            let height: Int = f.int("height").flatMap { $0 > 0 ? $0 : nil } ?? first("(\\d+)p", in: label).flatMap { Int($0) } ?? 0
            let transfer: String = f.obj("colorInfo")?.str("transferCharacteristics") ?? ""
            let track: JSONObject? = f.obj("audioTrack")
            return Format(
                url: url, client: client, mime: mime, codecs: codecs, height: height, width: f.int("width") ?? 0,
                fps: f.int("fps") ?? 0, bitrate: f.long("bitrate") ?? 0,
                hdr: transfer.contains("SMPTEST2084") || transfer.contains("ARIB_STD_B67") || label.contains("HDR"),
                defaultAudio: track.map { $0.bool("audioIsDefault") } ?? true
            )
        }
    }

    // MARK: Reaching the files

    /// The same source with each file on a server that answers; nil when no server does.
    private static func reachable(_ source: TrailerSource) async -> TrailerSource? {
        switch source {
        case .hls: return source
        case .single(let url): return await answering(url).map { .single($0) }
        case .split(let video, let audio):
            guard let v = await answering(video), let a = await answering(audio) else { return nil }
            return .split(video: v, audio: a)
        }
    }

    /// A YouTube file can sit on several servers (its "mn" list). All are tried at once; the first that answers within
    /// two seconds is used. A file on one server is used as it is.
    private static func answering(_ url: String) async -> String? {
        guard let parts = URLComponents(string: url), let host = parts.host, host.hasSuffix(".googlevideo.com") else { return url }
        let servers: [String] = (parts.queryItems?.first { $0.name == "mn" }?.value ?? "").split(separator: ",").map(String.init).filter { !$0.isEmpty }
        guard servers.count >= 2, host.contains("---") else { return url }
        let prefix: String = host.substringBefore("---")
        let current: String = host.substringAfter("---").substringBefore(".")
        var choices: [String] = [url]
        for server in servers where server != current {
            let other = url.replacingOccurrences(of: host, with: "\(prefix)---\(server).googlevideo.com")
            if !choices.contains(other) { choices.append(other) }
        }
        return await withTaskGroup(of: String?.self) { group in
            for choice in choices {
                group.addTask {
                    let answer = try? await MoriviaHttp.send("GET", choice, headers: ["Range": "bytes=0-0"], timeout: YouTubeTrailers.probeFor)
                    return answer.map { $0.code == 200 || $0.code == 206 } == true ? choice : nil
                }
            }
            for await result in group {
                if let result {
                    group.cancelAll()
                    return result
                }
            }
            return nil
        }
    }

    /// When a found file stops working: the "expire" time in its address, or three hours.
    private static func expiry(_ source: TrailerSource) -> Date {
        if let text = first("[?&/]expire[=/](\\d+)", in: source.firstUrl), let seconds = TimeInterval(text) {
            return Date(timeIntervalSince1970: seconds - expiryMargin)
        }
        return Date().addingTimeInterval(configFor)
    }

    private static func first(_ pattern: String, in text: String) -> String? {
        guard let regex = try? NSRegularExpression(pattern: pattern),
              let match = regex.firstMatch(in: text, range: NSRange(text.startIndex..., in: text)), match.numberOfRanges > 1,
              let range = Range(match.range(at: 1), in: text) else { return nil }
        return String(text[range])
    }

    // MARK: YouTube's apps

    private struct Client {
        let number: Int
        let name: String
        let version: String
        let agent: String
        let extra: JSONObject
    }

    private static let clients: [Client] = [
        Client(number: 101, name: "VISIONOS", version: "1.02",
               agent: "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15",
               extra: ["deviceMake": "Apple", "deviceModel": "RealityDevice17,1", "osName": "visionOS", "osVersion": "26.5.23O471"]),
        Client(number: 5, name: "IOS", version: "20.10.1",
               agent: "com.google.ios.youtube/20.10.1 (iPhone16,2; U; CPU iOS 17_4 like Mac OS X)",
               extra: ["deviceMake": "Apple", "deviceModel": "iPhone16,2", "osName": "iPhone", "osVersion": "17.4.0.21E219", "platform": "MOBILE"]),
        Client(number: 3, name: "ANDROID", version: "20.10.35",
               agent: "com.google.android.youtube/20.10.35 (Linux; U; Android 14; en_US) gzip",
               extra: ["osName": "Android", "osVersion": "14", "platform": "MOBILE", "androidSdkVersion": 34]),
    ]

    private static let pageAgent = "Mozilla/5.0 (AppleTV; CPU OS 17_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.0 Safari/605.1.15"
    private static let publicKey = "AIzaSyAO_FJ2SlqU8Q4STEHLGCilw_Y9_11qcW8"
    private static let tried = 3
    private static let configFor: TimeInterval = 3 * 60 * 60
    private static let fallbackConfigFor: TimeInterval = 10 * 60
    private static let minWait: TimeInterval = 60
    private static let maxWait: TimeInterval = 15 * 60
    private static let probeFor: TimeInterval = 2
    private static let expiryMargin: TimeInterval = 60
}
