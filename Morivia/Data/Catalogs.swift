import Foundation

/// Posters for the wall behind the sign-in pages: the films most watched right now, from the public list at
/// [popular]. Nothing is installed for it and it is used nowhere else in the app. The port of `CatalogSource`.
@MainActor
final class CatalogSource {
    private let cache = Prefs.named("morivia_cache")

    private func popularMovies() async throws -> [String] {
        let metas = try await MoriviaHttp.getJSON(Self.popular)["metas"] as? [Any] ?? []
        return metas.compactMap { ($0 as? JSONObject)?.str("poster") }.filter { !$0.isEmpty }
    }

    /// Saved so the wall shows at once at the next start.
    func savedWallPosters() -> [String] {
        parseArray(cache.string(Self.key) ?? "[]").compactMap { $0 as? String }.filter { !$0.isEmpty }
    }

    /**
     * The list is fetched again when it is half a day old. A film that is still popular keeps its place on the
     * wall; one that has dropped out gives its place to a film that is new on the list.
     */
    func refreshWallPosters() async -> [String] {
        let saved = savedWallPosters()
        if saved.count >= Self.wallSize && nowMs() - cache.long(Self.keyAt) < Self.refreshMs { return saved }
        var seen = Set<String>()
        let now = Array(((try? await popularMovies()) ?? []).filter { seen.insert($0).inserted }.prefix(Self.wallSize))
        if now.count < Self.wallSize { return saved.isEmpty ? now : saved }
        var fresh = now.filter { !saved.contains($0) }
        let wall: [String]
        if saved.count != Self.wallSize {
            wall = now
        } else {
            wall = saved.map { poster in
                if now.contains(poster) { return poster }
                return fresh.isEmpty ? poster : fresh.removeFirst()
            }
        }
        cache.edit { $0.put(Self.key, jsonString(wall)).put(Self.keyAt, nowMs()) }
        return wall
    }

    static let popular = "https://v3-cinemeta.strem.io/catalog/movie/top.json"
    private static let key = "wall_popular"
    private static let keyAt = "wall_popular_at"
    private static let refreshMs: Int64 = 12 * 60 * 60_000
    static let wallSize = 48
}
