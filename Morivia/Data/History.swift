import Foundation
import Observation

/// One video that is partly watched, or the next episode waiting to be watched.
struct WatchEntry: Identifiable, Equatable {
    let videoId: String
    let title: MetaPreview
    let season: Int?
    let episode: Int?
    let videoTitle: String?
    /// The episode's release date as yyyy-MM-dd, when known.
    let released: String?
    let positionMs: Int64
    let durationMs: Int64
    let updatedAt: Int64

    var id: String { videoId }
    var isNextUp: Bool { positionMs == 0 && durationMs == 0 }
    var fraction: Double { durationMs > 0 ? min(1, max(0, Double(positionMs) / Double(durationMs))) : 0 }
    var unreleased: Bool {
        guard let released else { return false }
        return released > todayString()
    }
}

struct SavedTitle: Equatable {
    let title: MetaPreview
    let addedAt: Int64
}

/// One change to the account's library: [saved] is the title, or nil when it was taken out.
struct LibraryChange {
    let eventId: Int64
    let id: String
    let type: String
    let saved: SavedTitle?
}

/// Library changes made on this TV that the account does not have yet.
struct PendingLibrary {
    let profileId: String?
    let saved: [SavedTitle]
    /// Id and type of each title taken out.
    let removed: [(String, String)]
    let revision: Int64
}

extension MetaDetail {
    /// The episode after [video] in watching order, for Next up; specials (season 0) are left out.
    func episodeAfter(_ video: Video) -> Video? {
        let list: [Video] = videos.filter { ($0.season ?? 0) > 0 }.sorted(by: Video.inOrder)
        guard let index = list.firstIndex(where: { $0.id == video.id }) else { return nil }
        return list[safe: index + 1]
    }
}

/**
 * Whether a series is seen to the end: it has aired episodes (specials aside), and every one of them is watched.
 * A series never started, or left halfway, is not; one whose new episode has aired is not again until it is seen.
 */
func seriesComplete(_ videos: [Video], _ watched: Set<String>, _ today: String) -> Bool {
    let aired: [Video] = videos.filter { video in
        let season: Int = video.season ?? 0
        guard season > 0, let day = video.released else { return false }
        return String(day.prefix(10)) <= today
    }
    return !aired.isEmpty && aired.allSatisfy { watched.contains($0.id) }
}

/**
 * One profile's library, watched marks and watch progress, kept on this TV and in step with the account. The port of
 * `HistoryStore`, with the same keys (`morivia_history_<profile>`) and rules.
 */
@MainActor @Observable
final class HistoryStore {
    /// Hears what the viewer changes on this TV; imports from the account are not reported.
    @ObservationIgnored weak var sync: AccountSync?

    /// The profile's rules for Next up.
    @ObservationIgnored var fromFurthest: () -> Bool = { false }
    @ObservationIgnored var showUnaired: () -> Bool = { false }

    /// Told when a film or episode is played to its end here (key, minutes); a mark set by hand is not (389).
    @ObservationIgnored var onPlayedToEnd: (String, Int?) -> Void = { _, _ in }

    /// Continue Watching leaves out what was last played before this moment; 0 keeps everything.
    @ObservationIgnored var progressSince: () -> Int64 = { 0 }

    private(set) var library: [SavedTitle] = [] { didSet { libraryIds = Set(library.map(\.title.id)) } }
    @ObservationIgnored private var libraryIds: Set<String> = []
    private var progress: [String: WatchEntry] = [:]
    private var watched: Set<String> = [] { didSet { watchedChanges &+= 1 } }
    /// Raised each time what is watched changes, for what is worked out from all of it at once.
    private(set) var watchedChanges = 0
    /// Morivia's own watch history: what was watched or marked in Morivia, here or on the account's other devices.
    private var own: Set<String> = []
    /// Series seen to the end: every episode aired so far watched.
    private var completed: Set<String> = []
    private var ratings: [String: Int] = [:]
    /// Titles taken out of Continue Watching, with when: older progress from elsewhere stays out.
    @ObservationIgnored private var dismissed: [String: Int64] = [:]
    @ObservationIgnored private var profileId: String?

    // Library sync with the account: the account's library is the one that counts. A change made on this TV waits
    // until the account has it, and until then the account's copy of that title does not overwrite it.
    @ObservationIgnored private var pendingUpserts: Set<String> = []
    /// Titles the account has no room for (397): they stay on this TV only until it has.
    private(set) var libraryLeft: Set<String> = []
    @ObservationIgnored private var pendingDeletes: [String: (String, String)] = [:]
    @ObservationIgnored private(set) var libraryCursor: Int64 = 0
    @ObservationIgnored private(set) var libraryJoined = false
    /// Counts changes made here, so a send that raced a newer change does not clear it.
    @ObservationIgnored private var libraryRevision: Int64 = 0
    /// Library keys ("type:id") brought in once, or known from the account: never brought in again by themselves (389).
    @ObservationIgnored private var broughtIn: Set<String> = []

    var loadedProfile: String? { profileId }

    /// How many positions and Morivia watched marks the profile has, for Settings > Account.
    var progressCount: Int { progress.count }
    var watchedCount: Int { own.count }

    private func prefs(_ id: String) -> Prefs { Prefs.named("morivia_history_\(id)", .file) }
    private func importPrefs(_ id: String) -> Prefs { Prefs.named("morivia_import_\(id)", .file) }

    func loadFor(_ id: String) {
        profileId = id
        let p = prefs(id)
        library = readArray(p.string(Keys.library)) { o -> SavedTitle? in
            guard let t = o.obj("title"), let title = readTitle(t) else { return nil }
            return SavedTitle(title: title, addedAt: o.long("added") ?? 0)
        }
        var entries: [String: WatchEntry] = [:]
        for e in readArray(p.string(Keys.progress), readEntry) { entries[e.videoId] = e }
        progress = entries
        watched = p.stringSet(Keys.watched)
        own = p.stringSet(Keys.own)
        completed = p.stringSet(Keys.completed)
        ratings = [:]
        if let stored = parseObject(p.string(Keys.ratings) ?? "{}") {
            for (key, value) in stored { if let n = (value as? NSNumber)?.intValue { ratings[key] = n } }
        }
        dismissed = [:]
        if let stored = parseObject(p.string(Keys.dismissed) ?? "{}") {
            for (key, value) in stored { if let n = (value as? NSNumber)?.int64Value { dismissed[key] = n } }
        }
        pendingUpserts = p.stringSet(Keys.pendingSaved)
        libraryLeft = p.stringSet(Keys.left)
        var deletes: [String: (String, String)] = [:]
        for o in readArray(p.string(Keys.pendingRemoved), { o -> (String, String)? in
            guard let titleId = o.text("id") else { return nil }
            return (titleId, o.text("type") ?? "movie")
        }) {
            deletes[syncKey(o.1, o.0)] = o
        }
        pendingDeletes = deletes
        libraryCursor = p.long(Keys.cursor)
        libraryJoined = p.bool(Keys.joined)
        libraryRevision = p.long(Keys.revision)
        broughtIn = importPrefs(id).stringSet(Keys.broughtIn)
    }

    func deleteFor(_ id: String) {
        prefs(id).clear()
        importPrefs(id).clear()
        guard id == profileId else { return }
        library = []
        progress = [:]
        watched = []
        own = []
        completed = []
        ratings = [:]
        dismissed = [:]
        pendingUpserts = []
        libraryLeft = []
        pendingDeletes = [:]
        libraryCursor = 0
        libraryJoined = false
        broughtIn = []
    }

    // MARK: Library

    func inLibrary(_ id: String) -> Bool {
        // The list is read too, so a page showing the answer follows it.
        !library.isEmpty && libraryIds.contains(id)
    }

    func toggleLibrary(_ title: MetaPreview) {
        if !inLibrary(title.id) {
            let key: String = syncKey(title.type, title.id)
            library = [SavedTitle(title: title, addedAt: nowMs())] + library
            pendingUpserts.insert(key)
            pendingDeletes[key] = nil
        } else {
            let removed: [SavedTitle] = library.filter { $0.title.id == title.id }
            library = library.filter { $0.title.id != title.id }
            for r in removed {
                let key: String = syncKey(r.title.type, r.title.id)
                pendingUpserts.remove(key)
                libraryLeft.remove(key)
                pendingDeletes[key] = (r.title.id, r.title.type)
            }
        }
        libraryRevision += 1
        saveLibrary()
        saveLibrarySync()
        sync?.pushLibrary()
    }

    /// What is waiting to be sent.
    func pendingLibrary() -> PendingLibrary {
        var byKey: [String: SavedTitle] = [:]
        for s in library { byKey[syncKey(s.title.type, s.title.id)] = s }
        let saved: [SavedTitle] = pendingUpserts.compactMap { byKey[$0] }
        return PendingLibrary(profileId: profileId, saved: saved, removed: Array(pendingDeletes.values), revision: libraryRevision)
    }

    /// Titles, positions and watched marks brought from use without an account: kept here and waiting to be sent.
    func adoptGuest(_ plan: GuestCarry.Plan) {
        if !plan.library.isEmpty {
            var seen: Set<String> = []
            library = (library + plan.library)
                .filter { seen.insert(syncKey($0.title.type, $0.title.id)).inserted }
                .sorted { $0.addedAt > $1.addedAt }
            for saved in plan.library { pendingUpserts.insert(syncKey(saved.title.type, saved.title.id)) }
            libraryRevision += 1
            saveLibrary()
            saveLibrarySync()
        }
        if !plan.progress.isEmpty {
            for entry in plan.progress { progress[entry.videoId] = entry }
            saveProgress()
        }
        if !plan.watched.isEmpty {
            watched.formUnion(plan.watched)
            own.formUnion(plan.watched)
            saveWatched()
        }
    }

    // MARK: Titles brought in from the services (389)

    func broughtInKeys() -> Set<String> { broughtIn }

    /// How many more titles the account takes for this profile: removals not sent yet still count there.
    func libraryRoom() -> Int { LibraryImport.limit - library.count - pendingDeletes.count }

    /// The keys in the Library now ("type:id").
    func libraryKeys() -> Set<String> { Set(library.map { syncKey($0.title.type, $0.title.id) }) }

    /// Keys to keep as brought in (from the account, or from another TV): they never come in by themselves.
    func noteBroughtIn(_ forProfile: String?, _ keys: [String]) {
        guard let forProfile, forProfile == profileId else { return }
        let fresh: [String] = keys.filter { !$0.trimmed.isEmpty && !broughtIn.contains($0) }
        if fresh.isEmpty { return }
        broughtIn.formUnion(fresh)
        importPrefs(forProfile).put(Keys.broughtIn, broughtIn)
    }

    /**
     * Titles from the services (389), as one change: one list change, one save, one send to the account, as for what a
     * guest brought along. What the Library has, or had brought in before, is left out; nothing is removed. Returns the
     * keys that came in.
     */
    @discardableResult
    func addImported(_ forProfile: String?, _ titles: [SavedTitle]) -> [String] {
        guard let forProfile, forProfile == profileId, !titles.isEmpty else { return [] }
        var have: Set<String> = libraryKeys().union(broughtIn)
        let fresh: [SavedTitle] = titles.filter { have.insert(syncKey($0.title.type, $0.title.id)).inserted }
        if fresh.isEmpty { return [] }
        let keys: [String] = fresh.map { syncKey($0.title.type, $0.title.id) }
        library = stable(library + fresh) { $0.addedAt > $1.addedAt }
        pendingUpserts.formUnion(keys)
        for key in keys { pendingDeletes[key] = nil }
        libraryRevision += 1
        noteBroughtIn(forProfile, keys)
        saveLibrary()
        saveLibrarySync()
        sync?.pushLibrary()
        return keys
    }

    /// Whether the Library here, without what was left out before, is more than the account takes (397).
    var libraryOver: Bool { library.count - libraryLeft.count > AccountLimits.library }

    /// Titles the account had no room for go up as soon as it has some: the newest first, as many as fit (397).
    func libraryRoomAgain(_ forProfile: String) {
        guard forProfile == profileId, !libraryLeft.isEmpty else { return }
        let left: [SavedTitle] = library.filter { libraryLeft.contains(syncKey($0.title.type, $0.title.id)) }
        let room: Int = AccountLimits.library - (library.count - left.count)
        let now: [String] = left.prefix(max(room, 0)).map { syncKey($0.title.type, $0.title.id) }
        if now.isEmpty && left.count == libraryLeft.count { return }
        libraryLeft = Set(left.map { syncKey($0.title.type, $0.title.id) }).subtracting(now)
        pendingUpserts.formUnion(now)
        libraryRevision += 1
        saveLibrarySync()
    }

    /// The account has what was sent, but for [left], which it has no room for; anything changed here meanwhile stays waiting.
    func librarySent(_ sent: PendingLibrary, left: Set<String> = []) {
        guard sent.profileId == profileId, sent.revision == libraryRevision else { return }
        pendingUpserts = []
        libraryLeft.formUnion(left)
        pendingDeletes = [:]
        saveLibrarySync()
    }

    /// The account's whole library, taken the first time. Titles only on this TV are kept and sent up once.
    func joinAccountLibrary(_ forProfile: String, _ remote: [SavedTitle], _ cursor: Int64) {
        guard forProfile == profileId else { return }
        var local: [String: SavedTitle] = [:]
        for s in library { local[syncKey(s.title.type, s.title.id)] = s }
        if !libraryJoined {
            let remoteKeys: Set<String> = Set(remote.map { syncKey($0.title.type, $0.title.id) })
            let localOnly: [String] = local.keys.filter { !remoteKeys.contains($0) && pendingDeletes[$0] == nil }
            if !localOnly.isEmpty {
                pendingUpserts.formUnion(localOnly)
                libraryRevision += 1
            }
        }
        var merged: [String: SavedTitle] = [:]
        for r in remote { merged[syncKey(r.title.type, r.title.id)] = keepLogo(r, local) }
        // What the account has is known here: a service never brings it in again by itself (389).
        noteBroughtIn(forProfile, Array(merged.keys))
        for key in pendingDeletes.keys { merged[key] = nil }
        for key in pendingUpserts { if let s = local[key] { merged[key] = s } }
        library = merged.values.sorted { $0.addedAt > $1.addedAt }
        libraryCursor = max(libraryCursor, cursor)
        libraryJoined = true
        saveLibrary()
        saveLibrarySync()
    }

    /// The account's library was started over: the profile takes its whole library again, keeping what is saved here.
    func leaveAccount(_ profileIds: [String]) {
        for id in profileIds {
            prefs(id).edit {
                $0.remove(Keys.pendingSaved).remove(Keys.pendingRemoved).remove(Keys.cursor).remove(Keys.joined).remove(Keys.left)
            }
        }
        guard let profileId, profileIds.contains(profileId) else { return }
        pendingUpserts = []
        libraryLeft = []
        pendingDeletes = [:]
        libraryCursor = 0
        libraryJoined = false
        libraryRevision += 1
    }

    /// Changes made on the account; a title with a change waiting here is left as it is.
    func applyAccountChanges(_ forProfile: String, _ changes: [LibraryChange]) {
        guard forProfile == profileId, !changes.isEmpty else { return }
        var local: [String: SavedTitle] = [:]
        for s in library { local[syncKey(s.title.type, s.title.id)] = s }
        var merged: [String: SavedTitle] = local
        for change in changes.sorted(by: { $0.eventId < $1.eventId }) {
            let key: String = syncKey(change.type, change.id)
            libraryLeft.remove(key)
            if pendingUpserts.contains(key) || pendingDeletes[key] != nil { continue }
            if let saved = change.saved { merged[key] = keepLogo(saved, local) } else { merged[key] = nil }
        }
        library = merged.values.sorted { $0.addedAt > $1.addedAt }
        // Saved or removed on the account: known here, so a service never brings it back by itself (389).
        noteBroughtIn(forProfile, changes.map { syncKey($0.type, $0.id) })
        let newest: Int64 = changes.map(\.eventId).max() ?? 0
        libraryCursor = max(libraryCursor, newest)
        saveLibrary()
        saveLibrarySync()
    }

    // The account keeps no logos, so one this TV already has stays.
    private func keepLogo(_ remote: SavedTitle, _ local: [String: SavedTitle]) -> SavedTitle {
        guard remote.title.logo == nil, let logo = local[syncKey(remote.title.type, remote.title.id)]?.title.logo else { return remote }
        var title: MetaPreview = remote.title
        title.logo = logo
        return SavedTitle(title: title, addedAt: remote.addedAt)
    }

    private func syncKey(_ type: String, _ id: String) -> String { "\(type):\(id)" }

    // MARK: Ratings

    /// The viewer's own score for a title, 1 to 10.
    func rating(_ titleId: String) -> Int? { ratings[titleId] }

    func setRating(_ titleId: String, _ stars: Int?) {
        var next: [String: Int] = ratings
        next[titleId] = stars
        ratings = next
        saveRatings()
    }

    /// Scores kept by the tracking service replace the ones here.
    func replaceRatings(_ forProfile: String?, _ scores: [String: Int]) {
        guard forProfile == profileId else { return }
        ratings = scores
        saveRatings()
    }

    /// Every score given on this TV.
    func allRatings() -> [String: Int] { ratings }

    private func saveRatings() {
        guard let id = profileId else { return }
        var stored: JSONObject = [:]
        for (title, value) in ratings { stored[title] = value }
        prefs(id).put(Keys.ratings, jsonString(stored))
    }

    // MARK: Watched and progress

    func isWatched(_ videoId: String) -> Bool { watched.contains(videoId) }

    /// Series with at least one episode marked watched here ("tt…" ids).
    func seriesWithWatchedEpisodes() -> Set<String> {
        var ids = Set<String>()
        for key in watched where key.contains(":") {
            let series: String = key.substringBefore(":")
            if series.hasPrefix("tt") { ids.insert(series) }
        }
        return ids
    }

    /// Morivia's own watch history, for the counts under Tracking.
    func moriviaWatched() -> Set<String> { own }

    /// True when a title is watched to the end with nothing left: a film seen, or a series whose every aired episode is.
    func isFinished(_ titleId: String, _ type: String) -> Bool {
        let goingOn: Bool = progress.values.contains { $0.title.id == titleId && !($0.isNextUp && $0.unreleased) }
        switch type {
        case "movie": return watched.contains(titleId) && !goingOn
        case "series": return (completed.contains(titleId) || watched.contains(titleId)) && !goingOn
        default: return false
        }
    }

    /// Looks again at whether a series is seen to the end, now that its episodes are known.
    func noteSeries(_ meta: MetaDetail) {
        guard meta.type == "series" else { return }
        let done: Bool = seriesComplete(meta.videos, watched, todayString())
        if done == completed.contains(meta.id) { return }
        if done { completed.insert(meta.id) } else { completed.remove(meta.id) }
        if let id = profileId { prefs(id).put(Keys.completed, Array(completed)) }
    }

    func entry(_ videoId: String) -> WatchEntry? { progress[videoId] }

    /// Where playback of a video should start again.
    func resumeMs(_ videoId: String) -> Int64 { progress[videoId]?.positionMs ?? 0 }

    /// The length the resume point was measured against; Trakt gives a share of the listed runtime.
    func resumeLengthMs(_ videoId: String) -> Int64 { progress[videoId]?.durationMs ?? 0 }

    /// The series and films being watched, unaired next episodes too: the new-episodes row looks for these.
    func watchingTitles() -> [MetaPreview] {
        let since: Int64 = progressSince()
        let all: [WatchEntry] = progress.values.sorted { $0.updatedAt > $1.updatedAt }.distinct { $0.title.id }
        let kept: [WatchEntry] = since > 0 ? all.filter { $0.updatedAt >= since } : all
        return kept.map(\.title)
    }

    /// One entry per title for Continue Watching, the most recently watched first.
    func continueWatching() -> [WatchEntry] {
        let unaired: Bool = showUnaired()
        let sorted: [WatchEntry] = progress.values.sorted { $0.updatedAt > $1.updatedAt }
        let shown: [WatchEntry] = sorted.distinct { $0.title.id }.filter { !($0.isNextUp && $0.unreleased && !unaired) }
        let since: Int64 = progressSince()
        return since > 0 ? shown.filter { $0.updatedAt >= since } : shown
    }

    /// The video to resume or play next for one title, if any.
    func currentFor(_ titleId: String) -> WatchEntry? {
        progress.values.filter { $0.title.id == titleId }.max { $0.updatedAt < $1.updatedAt }
    }

    /// Records how far a video has been played. Near the end it counts as watched, and a series moves on to its next episode.
    func record(_ meta: MetaDetail, _ video: Video?, _ positionMs: Int64, _ durationMs: Int64) {
        guard durationMs > 0, positionMs >= Self.minProgressMs else { return }
        let videoId: String = video?.id ?? meta.id
        let inCredits: Bool = meta.type == "movie" && EndCredits.reached(videoId, positionMs: positionMs)
        if Double(positionMs) >= Double(durationMs) * Self.watchedAt || inCredits {
            if !isWatched(videoId) || progress[videoId] != nil {
                finish(meta, video)
                report(meta, [video], true)
                // Played to the end in Morivia: the only way Hours watched grows after its start (389).
                let whole: Bool = video?.season != nil && video?.episode != nil
                let key: String = whole ? videoKey(meta.id, video?.season, video?.episode) : videoId
                let minutes = Int(durationMs / 60_000)
                onPlayedToEnd(key, minutes > 0 ? minutes : nil)
            }
            return
        }
        let e: WatchEntry = entryFor(meta, video, positionMs, durationMs)
        progress[videoId] = e
        sync?.progress(e)
        saveProgress()
    }

    private func finish(_ meta: MetaDetail, _ video: Video?) {
        let videoId: String = video?.id ?? meta.id
        watched.insert(videoId)
        own.insert(videoId)
        var next: [String: WatchEntry] = progress
        next[videoId] = nil
        if let video, let upcoming = meta.nextEpisode(video, watched: watched, inProgress: { next[$0] != nil }, fromFurthest: fromFurthest()) {
            next[upcoming.id] = entryFor(meta, upcoming, 0, 0)
        }
        progress = next
        saveProgress()
        saveWatched()
        noteSeries(meta)
    }

    /// When this TV last had [titleId] in Continue Watching, or it was taken out there; the beginning of time when never.
    func shownAt(_ titleId: String) -> Int64 {
        let newest: Int64 = progress.values.filter { $0.title.id == titleId }.map(\.updatedAt).max() ?? .min
        return max(newest, dismissed[titleId] ?? .min)
    }

    /**
     * Episodes watched on another device of the account (395): the next one of each series comes into Continue Watching
     * as when it is watched here ([finish]), with the time of the mark. Nothing is sent. Returns how many came in.
     */
    func addNextFromAccount(_ forProfile: String, _ found: [(MetaDetail, SeriesMark)]) -> Int {
        guard forProfile == profileId else { return 0 }
        var next: [String: WatchEntry] = progress
        for (meta, mark) in found {
            // Started, watched on or taken out here while it was looked up: that is newer.
            if mark.at <= shownAt(mark.titleId) { continue }
            guard let video = meta.videos.first(where: { $0.season == mark.season && $0.episode == mark.episode }) else { continue }
            guard watched.contains(video.id) || watched.contains(videoKey(mark.titleId, mark.season, mark.episode)) else { continue }
            if let upcoming = meta.nextEpisode(video, watched: watched, inProgress: { next[$0] != nil }, fromFurthest: fromFurthest()) {
                next[upcoming.id] = entryFor(meta, upcoming, 0, 0, at: mark.at)
            }
        }
        let added: Int = next.count - progress.count
        if added > 0 {
            progress = next
            saveProgress()
        }
        for (meta, _) in found { noteSeries(meta) }
        return added
    }

    func setWatched(_ meta: MetaDetail, _ videos: [Video?], _ value: Bool) {
        report(meta, videos, value)
        if value {
            // Finishing in episode order leaves "next up" after the last one marked.
            for video in videos { finish(meta, video) }
        } else {
            let ids: Set<String> = Set(videos.map { $0?.id ?? meta.id })
            watched.subtract(ids)
            own.subtract(ids)
            for id in ids { progress[id] = nil }
            saveProgress()
            saveWatched()
            noteSeries(meta)
        }
    }

    /// Marks what a Continue Watching card points at as watched; an episode moves the card on to the next one.
    func markEntryWatched(_ entry: WatchEntry, addons: AddonStore) async {
        guard entry.season != nil else {
            setWatchedTitle(entry.title, true)
            return
        }
        let meta: MetaDetail? = await addons.meta(entry.title.type, entry.title.id)
        guard let meta, let video = meta.videos.first(where: { $0.id == entry.videoId }) else {
            forgetProgress(entry.videoId)
            return
        }
        setWatched(meta, [video], true)
    }

    /// A film marked from its poster, without opening its page.
    func setWatchedTitle(_ title: MetaPreview, _ value: Bool) {
        sync?.watched(title.id, title.type, title.name, [(nil, nil)], value)
        if value {
            watched.insert(title.id)
            own.insert(title.id)
        } else {
            watched.remove(title.id)
            own.remove(title.id)
        }
        progress[title.id] = nil
        saveProgress()
        saveWatched()
    }

    func forgetProgress(_ videoId: String) {
        if let e = progress[videoId] { sync?.forget([AccountSync.progressKey(e.title.id, e.season, e.episode)]) }
        progress[videoId] = nil
        saveProgress()
    }

    /// Every position kept here, for the account sync.
    func positions() -> [WatchEntry] { Array(progress.values) }

    /// Takes away watched marks removed on the account elsewhere (383). Nothing is reported: the account already knows.
    func forgetWatchedFromAccount(_ videoIds: Set<String>) {
        let gone: Set<String> = videoIds.filter { watched.contains($0) || own.contains($0) }
        if gone.isEmpty { return }
        watched.subtract(gone)
        own.subtract(gone)
        saveWatched()
    }

    /// Takes away positions the account no longer has. Nothing is reported: the account already knows.
    func dropProgress(_ videoIds: [String]) {
        guard !videoIds.isEmpty else { return }
        for id in videoIds { progress[id] = nil }
        saveProgress()
    }

    /// Empties Continue Watching, on the account too; the library and watched marks stay.
    func clearContinue() {
        // Without telling the account, the next sync would bring every entry back.
        var keys: [String] = []
        for e in progress.values {
            keys.append(AccountSync.progressKey(e.title.id, e.season, e.episode))
            keys.append(e.videoId)
        }
        sync?.forget(keys.distinct { $0 })
        progress = [:]
        saveProgress()
    }

    /**
     * Titles taken out of Continue Watching on another TV of the account (389), with when: a position from before
     * that stays out here too, one from after it (watched again) comes back as usual.
     */
    func noteRemovedFromContinue(_ forProfile: String?, _ removed: [String: Int64]) {
        guard let forProfile, forProfile == profileId, !removed.isEmpty else { return }
        let newer: [String: Int64] = removed.filter { $0.value > (dismissed[$0.key] ?? .min) }
        if newer.isEmpty { return }
        dismissed.merge(newer) { _, new in new }
        saveDismissed()
        let next: [String: WatchEntry] = progress.filter { $0.value.updatedAt > (newer[$0.value.title.id] ?? .min) }
        if next.count != progress.count {
            progress = next
            saveProgress()
        }
    }

    /// Takes a title out of Continue Watching; watched marks stay.
    func removeFromContinue(_ titleId: String) {
        let gone: [WatchEntry] = progress.values.filter { $0.title.id == titleId }
        var keys: [String] = []
        for e in gone {
            keys.append(AccountSync.progressKey(titleId, e.season, e.episode))
            keys.append(e.videoId)
        }
        sync?.forget(keys.distinct { $0 })
        progress = progress.filter { $0.value.title.id != titleId }
        saveProgress()
        dismissed[titleId] = nowMs()
        saveDismissed()
    }

    private func report(_ meta: MetaDetail, _ videos: [Video?], _ value: Bool) {
        sync?.watched(meta.id, meta.type, meta.name, videos.map { ($0?.season, $0?.episode) }, value)
    }

    private func entryFor(_ meta: MetaDetail, _ video: Video?, _ position: Int64, _ duration: Int64, at: Int64 = nowMs()) -> WatchEntry {
        WatchEntry(videoId: video?.id ?? meta.id, title: meta.preview, season: video?.season, episode: video?.episode,
                   videoTitle: video?.title, released: video?.released, positionMs: position, durationMs: duration,
                   updatedAt: at)
    }

    /// Copies what the account knows onto this TV; newer positions here are kept.
    func importAccount(_ watchedThere: Set<String>, _ positionsThere: [WatchEntry], rewatching: Set<String>) {
        merge(watchedThere, positionsThere, rewatching: rewatching, morivia: true, toAccount: false)
    }

    /**
     * Copies what a tracking service knows onto this TV; newer positions here are kept. Its marks are not Morivia's own
     * history. [toAccount] (390): a position it brings that is newer than this TV's is also kept on the account, through
     * the same push as one watched here, so every TV signed in shows it. Nothing is sent to the services.
     */
    func `import`(_ found: TrackHistory, toAccount: Bool = false) {
        merge(found.watched, found.progress, rewatching: [], morivia: false, toAccount: toAccount)
    }

    /// [morivia] is true for what comes from the Morivia account, which is Morivia's own history.
    private func merge(_ watchedThere: Set<String>, _ positionsThere: [WatchEntry], rewatching: Set<String>, morivia: Bool,
                       toAccount: Bool) {
        // An hourly sync of a large library mostly brings what is known already: nothing is copied or written then.
        let newMarks: Bool = !watchedThere.isSubset(of: watched)
        let newOwn: Bool = morivia && !watchedThere.isSubset(of: own)
        // Only a video newly marked watched leaves Continue Watching.
        let finished: Set<String> = watchedThere.subtracting(watched).subtracting(rewatching)
        if newMarks { watched.formUnion(watchedThere) }
        if newOwn { own.formUnion(watchedThere) }
        var next: [String: WatchEntry] = progress
        for id in finished { next[id] = nil }
        for e in positionsThere {
            let here: WatchEntry? = next[e.videoId]
            let removedAt: Int64 = dismissed[e.title.id] ?? Int64.min
            let removed: Bool = e.updatedAt <= removedAt
            let allowed: Bool = !watched.contains(e.videoId) || rewatching.contains(e.videoId)
            let newer: Bool = here == nil || here!.updatedAt < e.updatedAt
            if !removed && allowed && newer {
                next[e.videoId] = e
                // Finished titles and the ones taken off Continue Watching never get here; the account keeps the newest.
                if toAccount { sync?.progress(e) }
            }
        }
        if next != progress {
            progress = next
            saveProgress()
        }
        if newMarks || newOwn { saveWatched() }
    }

    // MARK: Storage

    private func saveLibrary() {
        guard let id = profileId else { return }
        let array: [JSONObject] = library.map { ["title": writeTitle($0.title), "added": $0.addedAt] }
        prefs(id).put(Keys.library, jsonString(array))
    }

    private func saveProgress() {
        guard let id = profileId else { return }
        let sorted: [WatchEntry] = progress.values.sorted { $0.updatedAt > $1.updatedAt }
        let array: [JSONObject] = sorted.prefix(Self.maxEntries).map { e in
            ["video": e.videoId, "title": writeTitle(e.title), "season": e.season ?? -1, "episode": e.episode ?? -1,
             "videoTitle": e.videoTitle ?? "", "released": e.released ?? "", "position": e.positionMs,
             "duration": e.durationMs, "updated": e.updatedAt]
        }
        prefs(id).put(Keys.progress, jsonString(array))
    }

    private func saveWatched() {
        guard let id = profileId else { return }
        let marks: [String] = Array(watched)
        let mine: [String] = Array(own)
        prefs(id).edit { $0.put(Keys.watched, marks).put(Keys.own, mine) }
    }

    private func saveDismissed() {
        guard let id = profileId else { return }
        var stored: JSONObject = [:]
        for (key, value) in dismissed.sorted(by: { $0.value > $1.value }).prefix(Self.maxEntries) { stored[key] = value }
        prefs(id).put(Keys.dismissed, jsonString(stored))
    }

    private func saveLibrarySync() {
        guard let id = profileId else { return }
        let deletes: [JSONObject] = pendingDeletes.values.map { ["id": $0.0, "type": $0.1] }
        let upserts: [String] = Array(pendingUpserts)
        let left: Set<String> = libraryLeft
        let cursor: Int64 = libraryCursor
        let joined: Bool = libraryJoined
        let revision: Int64 = libraryRevision
        prefs(id).edit { e in
            e.put(Keys.left, Array(left))
            e.put(Keys.pendingSaved, upserts).put(Keys.pendingRemoved, jsonString(deletes))
            e.put(Keys.cursor, cursor).put(Keys.joined, joined).put(Keys.revision, revision)
        }
    }

    private func readArray<T>(_ text: String?, _ read: (JSONObject) -> T?) -> [T] {
        parseArray(text ?? "[]").compactMap { ($0 as? JSONObject).flatMap(read) }
    }

    private func readEntry(_ o: JSONObject) -> WatchEntry? {
        guard let t = o.obj("title"), let title = readTitle(t), let video = o.text("video") else { return nil }
        let season: Int = o.int("season") ?? -1
        let episode: Int = o.int("episode") ?? -1
        return WatchEntry(videoId: video, title: title, season: season >= 0 ? season : nil, episode: episode >= 0 ? episode : nil,
                          videoTitle: o.text("videoTitle"), released: o.text("released"), positionMs: o.long("position") ?? 0,
                          durationMs: o.long("duration") ?? 0, updatedAt: o.long("updated") ?? 0)
    }

    private func writeTitle(_ t: MetaPreview) -> JSONObject {
        ["id": t.id, "type": t.type, "name": t.name, "poster": t.poster ?? "", "shape": t.posterShape,
         "background": t.background ?? "", "logo": t.logo ?? "", "description": t.description ?? "",
         "release": t.releaseInfo ?? "", "rating": t.imdbRating ?? "", "genres": t.genres]
    }

    private func readTitle(_ o: JSONObject) -> MetaPreview? {
        guard let id = o.text("id") else { return nil }
        return MetaPreview(id: id, type: o.str("type"), name: o.str("name"), poster: o.text("poster"),
                           posterShape: o.text("shape") ?? "poster", background: o.text("background"), logo: o.text("logo"),
                           description: o.text("description"), releaseInfo: o.text("release"), imdbRating: o.text("rating"),
                           genres: o.strings("genres"))
    }

    private enum Keys {
        static let library = "library", progress = "progress", watched = "watched", completed = "completed_series"
        static let own = "watched_own", ratings = "ratings", dismissed = "dismissed"
        static let pendingSaved = "library_pending_saved", pendingRemoved = "library_pending_removed"
        static let left = "library_over"
        static let cursor = "library_cursor", joined = "library_joined", revision = "library_revision"
        /// The brought-in library keys (389), in their own set per profile.
        static let broughtIn = "brought_in"
    }

    static let minProgressMs: Int64 = 10_000
    static let watchedAt: Double = 0.9
    static let maxEntries = 200
}
