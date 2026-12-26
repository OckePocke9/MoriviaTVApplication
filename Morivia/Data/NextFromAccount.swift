import Foundation

/// One watched episode as the account keeps it: which series, which episode, and when it was marked.
struct SeriesMark: Equatable {
    let titleId: String
    let type: String
    let season: Int
    let episode: Int
    let at: Int64
}

/**
 * The account keeps watched marks and positions, but not which episode comes next (395). So a TV that hears of a watched
 * episode works the next one out by itself, exactly as the TV where it was watched did, and shows it in Continue
 * Watching with the time of the mark. Nothing about it is sent anywhere.
 */
enum NextFromAccount {
    /// Only the series marked last are looked up, a few at a time.
    static let titles = 30
    static let atOnce = 4
    private static let kept = 100

    /// Each series' newest mark, the newest series first; of episodes marked at the same moment the last one counts.
    static func newest(_ marks: [SeriesMark]) -> [SeriesMark] {
        var best: [String: SeriesMark] = [:]
        var order: [String] = []
        for mark in marks {
            guard let had = best[mark.titleId] else {
                best[mark.titleId] = mark
                order.append(mark.titleId)
                continue
            }
            if (had.at, had.season, had.episode) < (mark.at, mark.season, mark.episode) { best[mark.titleId] = mark }
        }
        return stable(order.compactMap { best[$0] }) { $0.at > $1.at }
    }

    /**
     * The series worth looking up among the [titles] newest: marked after this TV last showed the title in Continue
     * Watching or it was taken out there ([shownAt]), and not looked up for this very mark before ([done]).
     */
    static func wanted(_ marks: [SeriesMark], shownAt: (String) -> Int64, done: [String: Int64]) -> [SeriesMark] {
        newest(marks).prefix(titles).filter { $0.at > shownAt($0.titleId) && $0.at > (done[$0.titleId] ?? .min) }
    }

    /// [done] with [looked] added, the newest [kept] titles only.
    static func remember(_ done: [String: Int64], _ looked: [SeriesMark]) -> [String: Int64] {
        var all = done
        for mark in looked { all[mark.titleId] = mark.at }
        let newest = all.sorted { $0.value > $1.value }.prefix(kept)
        return Dictionary(uniqueKeysWithValues: newest.map { ($0.key, $0.value) })
    }
}

/// [items] in the order of [before]; those that stand alike keep the order they had.
func stable<T>(_ items: [T], _ before: (T, T) -> Bool) -> [T] {
    items.enumerated().sorted { a, b in
        if before(a.element, b.element) { return true }
        return !before(b.element, a.element) && a.offset < b.offset
    }.map(\.element)
}

extension MetaDetail {
    /**
     * The episode that comes after [video] has been watched, or nil when there is none, or it is watched or under way
     * already. With [fromFurthest] it comes after the furthest watched episode instead.
     */
    func nextEpisode(_ video: Video, watched: Set<String>, inProgress: (String) -> Bool, fromFurthest: Bool) -> Video? {
        var last = video
        if fromFurthest {
            let seen: [Video] = videos.filter { ($0.season ?? 0) > 0 && watched.contains($0.id) }
            if let furthest = seen.max(by: Video.inOrder) { last = furthest }
        }
        guard let next = episodeAfter(last), !watched.contains(next.id), !inProgress(next.id) else { return nil }
        return next
    }
}
