import Foundation
import UIKit

/// A video another player app was given, kept until that app has told how far the viewer got.
struct HandedPlay {
    let token: String
    let profileId: String
    let type: String
    let titleId: String
    let videoId: String
    let startMs: Int64
    /// How long the video is; 0 while it is not known.
    var lengthMs: Int64
    let openedAt: Int64
    /// When the other app called back; 0 until then.
    var returnedAt: Int64 = 0
    var positionMs: Int64 = 0
    /// The other app told that the video was seen to its end.
    var finished = false

    fileprivate var json: JSONObject {
        ["token": token, "profile": profileId, "type": type, "title": titleId, "video": videoId, "start": startMs,
         "length": lengthMs, "opened": openedAt, "returned": returnedAt, "position": positionMs,
         "finished": finished]
    }

    fileprivate init?(_ o: JSONObject) {
        guard let token = o.text("token"), let profile = o.text("profile"), let title = o.text("title"),
              let video = o.text("video") else { return nil }
        self.token = token
        profileId = profile
        type = o.str("type")
        titleId = title
        videoId = video
        startMs = o.long("start") ?? 0
        lengthMs = o.long("length") ?? 0
        openedAt = o.long("opened") ?? 0
        returnedAt = o.long("returned") ?? 0
        positionMs = o.long("position") ?? 0
        finished = o["finished"] as? Bool ?? false
    }

    init(token: String, profileId: String, request: PlayRequest, meta: MetaDetail, lengthMs: Int64) {
        self.token = token
        self.profileId = profileId
        type = meta.type
        titleId = meta.id
        videoId = request.video?.id ?? meta.id
        startMs = request.startMs
        self.lengthMs = lengthMs
        openedAt = nowMs()
    }
}

/// The handed-over videos, saved on this Apple TV: tvOS may close Morivia while the other app plays. The links
/// themselves are never saved here.
@MainActor
enum HandedPlays {
    private static let prefs = Prefs.named("morivia_handed")
    private static let key = "plays"
    private static let most = 6
    private static let keptMs: Int64 = 2 * 24 * 60 * 60_000

    /// What was handed over while the app has been open, with its title's details.
    static var requests: [String: PlayRequest] = [:]
    /// The last video handed over, also to an app that tells no position.
    static var latest: String?
    /// The videos being written into the history right now.
    static var finishing: Set<String> = []

    static func all() -> [HandedPlay] {
        let rows: [JSONObject] = parseArray(prefs.string(key) ?? "[]").compactMap { $0 as? JSONObject }
        let oldest: Int64 = nowMs() - keptMs
        return rows.compactMap { HandedPlay($0) }.filter { $0.openedAt > oldest }
    }

    static func find(_ token: String) -> HandedPlay? { all().first { $0.token == token } }

    static func save(_ play: HandedPlay) {
        let others: [HandedPlay] = all().filter { $0.token != play.token }
        let list: [HandedPlay] = Array((others + [play]).suffix(most))
        prefs.put(key, jsonString(list.map { $0.json }))
        let kept: Set<String> = Set(list.map { $0.token })
        requests = requests.filter { kept.contains($0.key) }
    }

    static func remove(_ token: String) {
        let rows: [JSONObject] = all().filter { $0.token != token }.map { $0.json }
        prefs.put(key, jsonString(rows))
        requests[token] = nil
    }
}

extension AppModel {
    /// What came of handing a source to another player app.
    enum HandOver { case opened, notReady, noApp }

    /// Gives a source to another player app, made into a web link first when a debrid service holds it. The app
    /// starts where the viewer left off.
    func handOver(_ request: PlayRequest, to target: ExternalPlayers.Target) async -> HandOver {
        guard ExternalPlayers.installed(target) else { return .noApp }
        let link: String
        if let url = request.stream.url {
            link = url
        } else {
            guard let made = try? await debrid.resolve(request.stream, request.video) else { return .notReady }
            link = made
        }
        if Task.isCancelled { return .notReady }
        return await handOver(link: link, request, to: target, lengthMs: 0)
    }

    /// Gives a link that is ready to another player app. [lengthMs]: how long the video is, when that is known.
    func handOver(link: String, _ request: PlayRequest, to target: ExternalPlayers.Target, lengthMs: Int64) async -> HandOver {
        // A live channel has no place to start from.
        var start = ExternalStart(positionMs: request.meta == nil ? 0 : request.startMs, headers: request.stream.headers)
        var play: HandedPlay?
        if let meta = request.meta, let profile = profiles.activeId {
            start.fileName = ExternalPlayers.fileName(meta, request.video, link: link)
            start.subtitle = await handedSubtitle(meta, request.video)
            let token: String = UUID().uuidString.lowercased()
            start.token = token
            HandedPlays.latest = token
            if target.tellsBack {
                let handed = HandedPlay(token: token, profileId: profile, request: request, meta: meta, lengthMs: lengthMs)
                HandedPlays.save(handed)
                HandedPlays.requests[token] = request
                play = handed
            }
        }
        // Morivia is put to sleep once the other app is on screen: what is left to do is asked time for.
        let time: UIBackgroundTaskIdentifier = UIApplication.shared.beginBackgroundTask(expirationHandler: nil)
        guard await ExternalPlayers.open(link, in: target, start) else {
            if let play { HandedPlays.remove(play.token) }
            UIApplication.shared.endBackgroundTask(time)
            return .noApp
        }
        let given: HandedPlay? = play
        Task { @MainActor in
            if let given { await noteStart(given, request, link: link) }
            UIApplication.shared.endBackgroundTask(time)
        }
        return .opened
    }

    /// The add-ons' first subtitle file in the profile's languages, for the other app to show; nil without one after a short wait.
    private func handedSubtitle(_ meta: MetaDetail, _ video: Video?) async -> String? {
        let type: String = meta.type, id: String = video?.id ?? meta.id
        let wanted: [String] = settings.wantedSubtitleLanguages
        let sources: [Addon] = addons.addons.filter { $0.serves("subtitles", type, id) }
        guard !wanted.isEmpty, !sources.isEmpty else { return nil }
        let answers = Answers()
        _ = await withTimeout(Self.subtitleWait) {
            await withTaskGroup(of: (Int, [AddonSubtitle]).self) { group in
                for (place, addon) in sources.enumerated() {
                    group.addTask { (place, (try? await AddonStore.subtitles(addon, type, id)) ?? []) }
                }
                for await (place, list) in group { answers.lists[place] = list }
            }
        }
        // An add-on that has not answered in time is left out; the others count.
        return Self.handed(answers.lists.sorted { $0.key < $1.key }.flatMap { $0.value }, wanted)
    }

    /// The add-ons' answers so far, by the add-on's place among them.
    @MainActor
    private final class Answers {
        var lists: [Int: [AddonSubtitle]] = [:]
    }

    /// The first of [found] in the language wanted most that another app can read as it is.
    static func handed(_ found: [AddonSubtitle], _ wanted: [String]) -> String? {
        let plain: [AddonSubtitle] = found.filter { !packed.contains(URL(string: $0.url)?.pathExtension.lowercased() ?? "") }
        for language in wanted {
            if let one = plain.first(where: { Languages.matches($0.lang, language) }) { return one.url }
        }
        return nil
    }

    private static let subtitleWait: Duration = .seconds(5)
    private static let packed: Set<String> = ["zip", "gz", "rar", "7z", "tar"]

    /// Reads how long the video is from the file, and tells the connected tracking accounts that it plays.
    private func noteStart(_ play: HandedPlay, _ request: PlayRequest, link: String) async {
        var length: Int64 = play.lengthMs
        if length == 0 {
            length = await Chapters.length(link, headers: request.stream.headers)
        } else {
            // Handed on from Morivia's own player, which first tells that it stopped.
            try? await Task.sleep(for: .seconds(1))
        }
        // The other app may have called back already; what it told is kept.
        guard length > 0, var now = HandedPlays.find(play.token) else { return }
        now.lengthMs = length
        HandedPlays.save(now)
        if now.returnedAt > 0 { return }
        reportPlayback("start", request, positionMs: request.startMs, lengthMs: length)
        // Long enough for the calls to leave before Morivia sleeps.
        try? await Task.sleep(for: .seconds(4))
    }

    /// The other app has closed the video and calls one of the addresses it was given.
    func takeHandBack(_ url: URL) {
        let token: String = url.lastPathComponent
        let known: HandedPlay? = HandedPlays.find(token)
        if url.host() == ExternalPlayers.failedHost, known != nil || token == HandedPlays.latest {
            HandedPlays.remove(token)
            showNotice("player_error")
            return
        }
        guard var play = known else { return }
        // Closed before the video began: nothing was seen.
        if url.host() == ExternalPlayers.cancelledHost { return HandedPlays.remove(token) }
        play.returnedAt = nowMs()
        let told: String = url.absoluteString
        play.positionMs = Self.time("position", told: told)
        // VidHub also tells how long the video is and whether it was seen to its end.
        let length: Int64 = Self.time("duration", told: told)
        if length > 0 { play.lengthMs = length }
        play.finished = told.range(of: "status=finished", options: [.backwards, .caseInsensitive]) != nil
        HandedPlays.save(play)
        finishHandedPlays()
    }

    /// A time in the address the other app calls ("position" or "duration"), in milliseconds. The last one counts: the
    /// address before it may hold a link with a position of its own.
    static func time(_ name: String, told address: String) -> Int64 {
        guard let mark = address.range(of: name + "=", options: [.backwards, .caseInsensitive]) else { return 0 }
        let digits: Substring = address[mark.upperBound...].prefix { $0.isASCII && ($0.isNumber || $0 == ".") }
        guard let seconds = Double(String(digits)), seconds.isFinite, seconds > 0, seconds < 1_000_000 else { return 0 }
        return Int64(seconds * 1000)
    }

    /// Writes what other apps have told into the history of the profile that is open; a profile that is not open
    /// gets its positions when it is opened.
    func finishHandedPlays() {
        guard screen == .main, let profile = profiles.activeId, history.loadedProfile == profile else { return }
        for play in HandedPlays.all() where play.returnedAt > 0 && play.profileId == profile {
            guard HandedPlays.finishing.insert(play.token).inserted else { continue }
            Task { @MainActor in
                await finish(play)
                HandedPlays.finishing.remove(play.token)
            }
        }
    }

    private func finish(_ play: HandedPlay) async {
        let known: PlayRequest? = HandedPlays.requests[play.token]
        var details: MetaDetail? = known?.meta
        if details == nil { details = await addons.meta(play.type, play.titleId) }
        // Not to be had right now: tried again the next time the profile is opened.
        guard let meta = details, history.loadedProfile == play.profileId else { return }
        let video: Video? = known?.video ?? meta.videos.first { $0.id == play.videoId }
        let told: HandedPlay = HandedPlays.find(play.token) ?? play
        HandedPlays.remove(play.token)
        // An episode its title no longer lists.
        if video == nil && play.videoId != meta.id { return }
        var length: Int64 = told.lengthMs
        if length == 0 { length = history.entry(play.videoId)?.durationMs ?? 0 }
        if length == 0 { length = Self.runtimeMs(meta.runtime) }
        guard length >= PlayerEngine.clipBelowMs else { return }
        let position: Int64 = Self.reached(told, lengthMs: length)
        history.record(meta, video, position, length)
        sync.flushNow()
        // After tvOS closed Morivia the source is not known any more, only the title.
        let unknown = Stream(addon: "", name: "", description: "", url: nil, externalUrl: nil, ytId: nil, infoHash: nil,
                             headers: [:], bingeGroup: nil)
        let request: PlayRequest = known ?? PlayRequest(stream: unknown, title: meta.name, subtitle: nil, meta: meta, video: video)
        reportPlayback("stop", request, positionMs: position > 0 ? position : told.startMs, lengthMs: length)
        publishHomeRow()
    }

    /// How far the viewer got. A video seen to its end may be told as standing at its start; the time that passed
    /// tells the two apart.
    static func reached(_ play: HandedPlay, lengthMs: Int64) -> Int64 {
        if play.finished { return lengthMs }
        if play.positionMs < HistoryStore.minProgressMs {
            let away: Int64 = play.returnedAt - play.openedAt
            let rest: Int64 = lengthMs - play.startMs
            if rest > 0 && away >= rest * 9 / 10 { return lengthMs }
        }
        return min(play.positionMs, lengthMs)
    }

    /// "142 min", "2h 22min" or "1 h" as milliseconds; 0 when it says nothing.
    static func runtimeMs(_ text: String?) -> Int64 {
        guard let text = text?.lowercased() else { return 0 }
        var hours: Int64 = 0
        var minutes: Int64 = 0
        var number: Int64?
        for part in text {
            if let digit = part.wholeNumberValue, part.isASCII {
                number = min(100_000, (number ?? 0) * 10 + Int64(digit))
            } else if let value = number {
                if part == " " { continue }
                if part == "h" { hours = value } else if part == "m" { minutes = value }
                number = nil
            }
        }
        // A number alone is minutes.
        if let value = number, hours == 0, minutes == 0 { minutes = value }
        return (hours * 60 + minutes) * 60_000
    }
}
