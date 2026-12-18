import Foundation

/**
 * How the add-ons' sources have done since the app opened. An add-on whose sources failed to start twice in a row is
 * tried last when Morivia picks a source by itself; one that works is trusted again.
 */
@MainActor
enum SourceHealth {
    private static var failures: [String: Int] = [:]

    static func failed(_ addon: String) { failures[addon, default: 0] += 1 }

    static func worked(_ addon: String) { failures[addon] = nil }

    static func shaky(_ addon: String) -> Bool { (failures[addon] ?? 0) >= 2 }
}

extension PlayRequest {
    /// The episode's id, or the title's.
    var videoId: String? { video?.id ?? meta?.id }
}

extension ProfileSettings {
    /// Forgets the link remembered for this video, after it would not start.
    func forgetLink(_ videoId: String) {
        var links: JSONObject = parseObject(string("last_links", "{}")) ?? [:]
        guard links[videoId] != nil else { return }
        links.removeValue(forKey: videoId)
        set("last_links", jsonString(links))
    }
}

extension StreamModel {
    /// After a start that failed: true when autoplay may try another source, which the source list then does.
    func retry(tries: Int) -> Bool {
        if request == nil || tried.count >= tries { return false }
        autoplayHandled = false
        return true
    }
}

/**
 * When a source Morivia picked itself does not start: forgets its link and goes back to the list, which takes the
 * next one. False when the viewer chose it or no tries are left.
 */
@MainActor
func tryAnotherSource(_ request: PlayRequest, app: AppModel) -> Bool {
    SourceHealth.failed(request.stream.addon)
    if !request.auto { return false }
    if let id = request.videoId { app.settings.forgetLink(id) }
    if !app.streams.retry(tries: app.settings.rules.tries) { return false }
    app.playing = nil
    return true
}

/// Near the end of an episode, the next one's sources are asked for already.
let preloadBeforeEndMs: Int64 = 150_000
