import Foundation

/// One viewer's comment or review of a title or episode.
struct TitleComment: Identifiable, Equatable {
    let id: Int64
    let user: String
    let text: String
    let spoiler: Bool
    let review: Bool
    let likes: Int
    /// The writer's own score from 1 to 10, when they gave one.
    let stars: Int?
}

/// What Trakt tells anyone about a title, without an account: comments and the rating of every episode. Its related titles are
/// in AppTracking.swift.
@MainActor
enum TraktPublic {
    static var available: Bool { !TrackingKeys.traktId.isEmpty }

    private static var ratingsRead: [String: [Int: [Int: Double]]] = [:]

    private static func list(_ path: String) async throws -> [JSONObject] {
        let headers: [String: String] = ["trakt-api-version": "2", "trakt-api-key": TrackingKeys.traktId]
        let answer = try await MoriviaHttp.send("GET", "https://api.trakt.tv/" + path, headers: headers)
        guard (200..<300).contains(answer.code) else { throw HttpError(code: answer.code, message: "") }
        return try answeredList(answer.text)
    }

    /// The most liked comments; nil when Trakt did not answer.
    static func comments(_ type: String, _ imdb: String, season: Int? = nil, episode: Int? = nil) async -> [TitleComment]? {
        guard available, imdb.hasPrefix("tt") else { return [] }
        var place: String = (type == "movie" ? "movies/" : "shows/") + imdb
        if let season, let episode { place = "shows/\(imdb)/seasons/\(season)/episodes/\(episode)" }
        return try? await list(place + "/comments/likes?limit=30").compactMap(comment)
    }

    /// Season number, then episode number, to the rating out of 10; nil when Trakt did not answer.
    static func episodeRatings(_ imdb: String) async -> [Int: [Int: Double]]? {
        guard available, imdb.hasPrefix("tt") else { return [:] }
        if let known = ratingsRead[imdb] { return known }
        guard let seasons = try? await list("shows/\(imdb)/seasons?extended=episodes,full") else { return nil }
        let found = ratings(seasons)
        if !found.isEmpty { ratingsRead[imdb] = found }
        return found
    }

    nonisolated static func ratings(_ seasons: [JSONObject]) -> [Int: [Int: Double]] {
        var found: [Int: [Int: Double]] = [:]
        for season in seasons {
            guard let number = season.int("number"), number > 0 else { continue }
            for episode in trackObjects(season["episodes"]) {
                guard let at = episode.int("number"), let rating = episode.double("rating"), rating > 0, episode.int("votes") ?? 1 > 0 else { continue }
                found[number, default: [:]][at] = rating
            }
        }
        return found
    }

    nonisolated static func comment(_ o: JSONObject) -> TitleComment? {
        let raw: String = o.str("comment")
        let text: String = plain(raw.replacingOccurrences(of: "[spoiler]", with: "").replacingOccurrences(of: "[/spoiler]", with: "")).trimmed
        guard !text.isEmpty else { return nil }
        let user: JSONObject? = o.obj("user")
        let stars: Int = (o.obj("user_stats") ?? o).int(o.obj("user_stats") == nil ? "user_rating" : "rating") ?? 0
        return TitleComment(
            id: o.long("id") ?? 0,
            user: [user?.str("name"), user?.str("username")].compactMap { $0 }.first { !$0.trimmed.isEmpty } ?? "",
            text: text,
            spoiler: o["spoiler"] as? Bool ?? false || raw.contains("[spoiler]"),
            review: o["review"] as? Bool ?? false,
            likes: o.int("likes") ?? 0,
            stars: (1...10).contains(stars) ? stars : nil)
    }

    /// Comments are Markdown; shown as plain text, a link keeps its words and loses its address.
    nonisolated static func plain(_ text: String) -> String {
        text.replacingOccurrences(of: #"\[([^\]]*)\]\(\s*[^)]*\)"#, with: "$1", options: .regularExpression)
            .replacingOccurrences(of: #"\*\*|__"#, with: "", options: .regularExpression)
    }
}
