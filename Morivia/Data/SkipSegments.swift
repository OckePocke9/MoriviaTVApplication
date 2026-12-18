import Foundation

/// A part of an episode that can be jumped over.
struct SkipSegment: Hashable {
    enum Kind: Hashable { case intro, recap, outro }
    let kind: Kind
    let startMs: Int64
    let endMs: Int64
}

/**
 * Intro, recap and credits times from public databases: IntroDB (https://introdb.app) for series with an IMDb id,
 * AniSkip (https://api.aniskip.com) for anime listed by MyAnimeList id, and Anime-Skip (https://anime-skip.com)
 * with the viewer's own client ID. The port of Android's `SkipDatabase`.
 */
enum SkipDatabase {
    static func segments(_ meta: MetaDetail, _ video: Video, durationMs: Int64, animeSkipId: String) async -> [SkipSegment] {
        guard let episode = video.episode else { return [] }
        if meta.id.hasPrefix("tt") {
            guard let season = video.season else { return [] }
            return (try? await introDb(meta.id, season, episode)) ?? []
        }
        if meta.id.hasPrefix("mal:") {
            let mal: String = meta.id.removingPrefix("mal:").substringBefore(":")
            let first: [SkipSegment] = (try? await aniSkip(mal, episode, durationMs)) ?? []
            var more: [SkipSegment] = []
            if !animeSkipId.isEmpty, let aniList = try? await aniListId(mal) {
                more = (try? await animeSkip(aniList, episode, animeSkipId)) ?? []
            }
            return first + more.filter { part in !first.contains { $0.kind == part.kind } }
        }
        if meta.id.hasPrefix("anilist:") && !animeSkipId.isEmpty {
            let id: String = meta.id.removingPrefix("anilist:").substringBefore(":")
            return (try? await animeSkip(id, episode, animeSkipId)) ?? []
        }
        return []
    }

    /// Sends a viewer's own times to IntroDB with their own key (https://introdb.app/docs). True when it was taken in.
    static func submit(imdb: String, season: Int, episode: Int, kind: String, startMs: Int64, endMs: Int64, key: String) async -> Bool {
        let body: JSONObject = [
            "imdb_id": imdb, "segment_type": kind, "season": season, "episode": episode,
            "start_sec": Double(startMs) / 1000, "end_sec": Double(endMs) / 1000,
        ]
        guard let data = try? JSONSerialization.data(withJSONObject: body) else { return false }
        let answer = try? await MoriviaHttp.send("POST", "https://api.introdb.app/submit", headers: ["X-API-Key": key], body: data)
        return answer.map { (200..<300).contains($0.code) } ?? false
    }

    private static func graphQl(_ url: String, _ query: String, _ name: String, _ value: Any, clientId: String? = nil) async throws -> JSONObject? {
        let body: JSONObject = ["query": query, "variables": [name: value]]
        let data = try JSONSerialization.data(withJSONObject: body)
        var headers: [String: String] = [:]
        if let clientId { headers["X-Client-ID"] = clientId }
        let (code, text) = try await MoriviaHttp.send("POST", url, headers: headers, body: data)
        guard (200..<300).contains(code) else { return nil }
        return parseObject(text)?.obj("data")
    }

    /// Anime-Skip goes by AniList's numbers; AniList knows which one belongs to a MyAnimeList number.
    private static func aniListId(_ mal: String) async throws -> String? {
        guard let number = Int(mal) else { return nil }
        let data = try await graphQl("https://graphql.anilist.co", "query($id:Int){Media(idMal:$id,type:ANIME){id}}", "id", number)
        return data?.obj("Media")?.str("id").nilIfEmpty
    }

    /// Anime-Skip: each mark runs until the next one.
    private static func animeSkip(_ aniList: String, _ episode: Int, _ clientId: String) async throws -> [SkipSegment] {
        let shows = try await graphQl(
            "https://api.anime-skip.com/graphql",
            "query($id:String!){findShowsByExternalId(service:ANILIST,serviceId:$id){id}}",
            "id", aniList, clientId: clientId
        )
        guard let show = shows?.objects("findShowsByExternalId").first?.str("id").nilIfEmpty else { return [] }
        let found = try await graphQl(
            "https://api.anime-skip.com/graphql",
            "query($show:ID!){findEpisodesByShowId(showId:$show){number absoluteNumber timestamps{at type{name}}}}",
            "show", show, clientId: clientId
        )
        let episodes: [JSONObject] = found?.objects("findEpisodesByShowId") ?? []
        guard let match = episodes.first(where: { Double($0.str("number")) == Double(episode) && !$0.objects("timestamps").isEmpty }) else { return [] }
        let marks: [(Int64, String)] = match.objects("timestamps")
            .map { (Int64(($0.double("at") ?? 0) * 1000), $0.obj("type")?.str("name") ?? "") }
            .sorted { $0.0 < $1.0 }
        var parts: [SkipSegment] = []
        for i in 0..<max(0, marks.count - 1) {
            let (at, name) = marks[i]
            let kind: SkipSegment.Kind
            if name.contains("Intro") { kind = .intro } else if name.contains("Credits") { kind = .outro } else if name.contains("Recap") { kind = .recap } else { continue }
            if let part = segment(kind, at, marks[i + 1].0) { parts.append(part) }
        }
        return parts
    }

    private static func introDb(_ imdb: String, _ season: Int, _ episode: Int) async throws -> [SkipSegment] {
        let o = try await MoriviaHttp.getJSON("https://api.introdb.app/segments?imdb_id=\(imdb)&season=\(season)&episode=\(episode)")
        let keys: [(String, SkipSegment.Kind)] = [("recap", .recap), ("intro", .intro), ("outro", .outro)]
        return keys.compactMap { key, kind in
            guard let part = o.obj(key) else { return nil }
            return segment(kind, part.long("start_ms") ?? -1, part.long("end_ms") ?? -1)
        }
    }

    private static func aniSkip(_ mal: String, _ episode: Int, _ durationMs: Int64) async throws -> [SkipSegment] {
        guard Int(mal) != nil else { return [] }
        let o = try await MoriviaHttp.getJSON(
            "https://api.aniskip.com/v2/skip-times/\(mal)/\(episode)?types=op&types=ed&types=recap&episodeLength=\(durationMs / 1000)"
        )
        return o.objects("results").compactMap { item in
            guard let interval = item.obj("interval") else { return nil }
            let kind: SkipSegment.Kind
            switch item.str("skipType") {
            case "op": kind = .intro
            case "ed": kind = .outro
            case "recap": kind = .recap
            default: return nil
            }
            return segment(kind, Int64((interval.double("startTime") ?? 0) * 1000), Int64((interval.double("endTime") ?? 0) * 1000))
        }
    }

    private static func segment(_ kind: SkipSegment.Kind, _ start: Int64, _ end: Int64) -> SkipSegment? {
        start >= 0 && end > start ? SkipSegment(kind: kind, startMs: start, endMs: end) : nil
    }
}

/// When the next episode's card appears: the place in the video, or the very end.
func upNextAt(_ choice: String, durationMs: Int64) -> Int64 {
    switch choice {
    case "p98": return durationMs * 98 / 100
    case "p95": return durationMs * 95 / 100
    case "s30": return durationMs - 30_000
    case "m1": return durationMs - 60_000
    case "m2": return durationMs - 120_000
    case "m3": return durationMs - 180_000
    default: return Int64.max
    }
}
