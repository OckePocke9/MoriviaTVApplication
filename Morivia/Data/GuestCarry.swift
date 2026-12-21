import Foundation

/**
 * What a TV used without an account takes along when it signs in, as Nuvio TV does: the account's own library,
 * progress and watched marks stay as they are and come first; what the viewer saved here without an account and the
 * account does not have yet is added to the account's first profile. Nothing on the account is changed or removed;
 * add-ons, plugins, profiles and settings are the account's. [on] turns it off. The port of `GuestCarry.kt`.
 */
enum GuestCarry {
    static let on = true

    /// The guest profile's library, progress and watched marks, taken just before signing in.
    struct Snapshot {
        let library: [SavedTitle]
        let progress: [WatchEntry]
        let watched: Set<String>

        var isEmpty: Bool { library.isEmpty && progress.isEmpty && watched.isEmpty }
    }

    /// What is added to the account: titles, positions and watched videos it does not have.
    struct Plan {
        let library: [SavedTitle]
        let progress: [WatchEntry]
        let watched: Set<String>
    }

    /**
     * [accountLibrary] holds "type:id" keys, [accountProgress] when each video was last played on the account, and
     * [accountWatched] the account's watched videos. The account wins every overlap: a title it has, a video it marks
     * watched, and a position it has that is as new as the guest's or newer.
     */
    static func plan(_ guest: Snapshot, accountLibrary: Set<String>, accountProgress: [String: Int64],
                     accountWatched: Set<String>) -> Plan {
        var seenTitles: Set<String> = []
        let library: [SavedTitle] = guest.library.filter { saved in
            let key = "\(saved.title.type):\(saved.title.id)"
            return !accountLibrary.contains(key) && seenTitles.insert(key).inserted
        }
        var seenVideos: Set<String> = []
        let progress: [WatchEntry] = guest.progress.filter { entry in
            guard entry.durationMs > 0, !accountWatched.contains(entry.videoId) else { return false }
            if let there = accountProgress[entry.videoId], there >= entry.updatedAt { return false }
            return seenVideos.insert(entry.videoId).inserted
        }
        let watched: Set<String> = guest.watched.filter { !accountWatched.contains($0) && accountProgress[$0] == nil }
        return Plan(library: library, progress: progress, watched: watched)
    }

    /// A watched id "title" or "title:season:episode" as its title and episode.
    static func parts(_ videoId: String) -> (String, Int?, Int?) {
        let bits = videoId.split(separator: ":", omittingEmptySubsequences: false).map(String.init)
        if bits.count >= 3, let season = Int(bits[bits.count - 2]), let episode = Int(bits[bits.count - 1]) {
            return (bits.dropLast(2).joined(separator: ":"), season, episode)
        }
        return (videoId, nil, nil)
    }
}
