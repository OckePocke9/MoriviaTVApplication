import Foundation
import Observation

/// Settings → Tracking → Sources, kept for each profile on its own (tracking is personal):
/// where the Library opens, which service Continue Watching and resume positions come from,
/// where "More like this" comes from and where the viewer's scores are sent.
/// Also when each service was last synced. Same settings set ("morivia_sources_<profile>") and keys on every TV.
@MainActor @Observable
final class TrackingSources {
    static let morivia = "morivia"
    static let trakt = "trakt"
    static let simkl = "simkl"
    static let mdblist = "mdblist"
    static let tmdb = "tmdb"
    static let off = "off"

    /// Library Source and Watch Progress offer the same four.
    static let services: [String] = [morivia, trakt, simkl, mdblist]
    /// More Like This source.
    static let similarChoices: [String] = [tmdb, trakt, simkl]
    /// Where the viewer's scores are sent, besides Morivia itself.
    static let ratingChoices: [String] = [off, simkl, mdblist]
    /// Continue Watching Window: days of Trakt activity, 0 for all of it.
    static let windows: [Int] = [14, 30, 60, 90, 180, 365, 0]

    private static let keyLibrary = "library"
    private static let keyProgress = "progress"
    private static let keySimilar = "similar"
    private static let keyRatings = "ratings"
    private static let keyWindow = "trakt_window_days"
    private static let keyComments = "trakt_comments"
    private static let keyMdblistHidden = "mdblist_hidden"

    @ObservationIgnored private var profileId: String?

    private(set) var library: String = TrackingSources.morivia
    private(set) var progress: String = TrackingSources.morivia
    private(set) var similar: String = TrackingSources.trakt
    private(set) var ratings: String = TrackingSources.off

    /// How many days of Trakt activity Continue Watching takes in when Trakt is its source; 0 for all.
    private(set) var traktWindowDays = 0

    /// Whether title pages show Trakt's comments.
    private(set) var traktComments = true

    /// MDBList lists kept out of the Library and Manage Lists (the Watchlist is always shown).
    private(set) var mdblistHidden: Set<String> = []

    /// Changes whenever a service was synced, so "Last synced" is read again.
    private(set) var syncedChanges = 0

    private func prefs(_ id: String) -> Prefs { Prefs.named("morivia_sources_\(id)") }

    /// Loads [id]'s choices. [oldSimilar] is the earlier "More like this" setting, taken over once.
    /// A profile that had Trakt before Sources existed keeps Continue Watching from Trakt, as it was.
    func loadFor(_ id: String, oldSimilar: String, traktConnected: Bool, simklConnected: Bool) {
        profileId = id
        let p: Prefs = prefs(id)
        let savedLibrary: String = p.string(Self.keyLibrary, "")
        library = Self.services.contains(savedLibrary) ? savedLibrary : Self.morivia
        let savedProgress: String = p.string(Self.keyProgress, "")
        if Self.services.contains(savedProgress) {
            progress = savedProgress
        } else {
            progress = traktConnected ? Self.trakt : Self.morivia
        }
        let savedSimilar: String = p.string(Self.keySimilar, "")
        if Self.similarChoices.contains(savedSimilar) {
            similar = savedSimilar
        } else if oldSimilar == ProfileSettings.similarTmdb {
            similar = Self.tmdb
        } else if oldSimilar == ProfileSettings.similarSimkl {
            similar = Self.simkl
        } else {
            similar = Self.trakt
        }
        // Scores went to Simkl whenever it was connected before this choice existed.
        let savedRatings: String = p.string(Self.keyRatings, "")
        if Self.ratingChoices.contains(savedRatings) {
            ratings = savedRatings
        } else {
            ratings = simklConnected ? Self.simkl : Self.off
        }
        let window: Int = p.int(Self.keyWindow, 0)
        traktWindowDays = Self.windows.contains(window) ? window : 0
        traktComments = p.bool(Self.keyComments, true)
        mdblistHidden = p.stringSet(Self.keyMdblistHidden)
        syncedChanges += 1
    }

    func deleteFor(_ id: String) {
        prefs(id).clear()
    }

    func changeLibrary(_ value: String) {
        library = value
        save(Self.keyLibrary, value)
    }

    func changeProgress(_ value: String) {
        progress = value
        save(Self.keyProgress, value)
    }

    func changeSimilar(_ value: String) {
        similar = value
        save(Self.keySimilar, value)
    }

    func changeRatings(_ value: String) {
        ratings = value
        save(Self.keyRatings, value)
    }

    func changeTraktWindow(_ days: Int) {
        traktWindowDays = days
        if let profileId { prefs(profileId).put(Self.keyWindow, days) }
    }

    func changeTraktComments(_ on: Bool) {
        traktComments = on
        if let profileId { prefs(profileId).put(Self.keyComments, on) }
    }

    /// Shows or hides one MDBList list in the Library and Manage Lists.
    func toggleMdblistList(_ id: String) {
        if mdblistHidden.contains(id) { mdblistHidden.remove(id) } else { mdblistHidden.insert(id) }
        if let profileId { prefs(profileId).put(Self.keyMdblistHidden, mdblistHidden) }
    }

    /// The oldest moment Continue Watching shows, or 0 when everything counts.
    func progressSince(_ now: Int64 = nowMs()) -> Int64 {
        if progress == Self.trakt && traktWindowDays > 0 { return now - Int64(traktWindowDays) * 86_400_000 }
        return 0
    }

    /// When [service] was last synced for this profile; 0 when never.
    func syncedAt(_ service: String) -> Int64 {
        guard let profileId else { return 0 }
        return prefs(profileId).long("synced_\(service)", 0)
    }

    func markSynced(_ service: String, at: Int64 = nowMs()) {
        if let profileId { prefs(profileId).put("synced_\(service)", NSNumber(value: at)) }
        syncedChanges += 1
    }

    /// Forgets when a disconnected service was synced.
    func forgetSynced(_ service: String) {
        if let profileId { prefs(profileId).remove("synced_\(service)") }
        syncedChanges += 1
    }

    private func save(_ key: String, _ value: String) {
        if let profileId { prefs(profileId).put(key, value) }
    }
}

/// How much a profile has watched somewhere: films, series and episodes.
struct WatchCounts: Equatable {
    let movies: Int
    let series: Int
    let episodes: Int

    /// Counts watched marks: "tt123" is a film (or a whole series), "tt123:1:2" an episode.
    /// A series counts once however many of its episodes were seen.
    static func of(_ watched: [String]) -> WatchCounts {
        let episodes: [String] = watched.filter { mark in mark.filter { $0 == ":" }.count >= 2 }
        var series = Set<String>()
        for e in episodes {
            let parts: [Substring] = e.split(separator: ":", omittingEmptySubsequences: false)
            series.insert(parts.dropLast(2).joined(separator: ":"))
        }
        let movies: Int = watched.filter { !$0.contains(":") && !series.contains($0) }.count
        return WatchCounts(movies: movies, series: series.count, episodes: episodes.count)
    }

    static func of(_ watched: Set<String>) -> WatchCounts { of(Array(watched)) }
}
