import Foundation
import Observation

/**
 * Keeps the profile's library, watched marks and Continue Watching in step with the account, with the same
 * functions and rules as the account's other TVs (`AccountSync.pullHistory`, `syncLibrary` and the senders), so all apps
 * and the website share one history.
 */
@MainActor
final class HistorySync {
    private let account: AccountStore
    private let profiles: ProfileStore
    private let addons: AddonStore
    private let history: HistoryStore
    /// The account's number for the profile in use, and this TV's id on the account.
    private let number: () -> Int?
    private let clientId: () -> String
    private let prefs = Prefs.named("morivia_sync")
    private let lock = SerialWork()

    /// Positions waiting to be sent, by "number|video".
    private var positions: [String: (Int, JSONObject)] = [:]
    private var flushing: Task<Void, Never>?

    init(account: AccountStore, profiles: ProfileStore, addons: AddonStore, history: HistoryStore,
         number: @escaping () -> Int?, clientId: @escaping () -> String) {
        self.account = account
        self.profiles = profiles
        self.addons = addons
        self.history = history
        self.number = number
        self.clientId = clientId
    }

    private var active: Bool { account.signedIn }

    // MARK: Fetching

    /// The watched marks and positions on the account, then the library.
    func pull(_ n: Int, _ profile: String) async throws {
        try await pullHistory(n, profile)
        try await syncLibrary(n, profile)
    }

    private func pullHistory(_ n: Int, _ profile: String) async throws {
        var watched: Set<String> = []
        // When each video was last marked watched, so a film started again afterwards stays in Continue Watching.
        var watchedAt: [String: Int64] = [:]
        for page in 1...Self.maxPages {
            let body: JSONObject = ["p_profile_id": n, "p_page": page, "p_page_size": Self.watchedPage]
            let rows: [JSONObject] = parseArray(try await account.userRpc("sync_pull_watched_items", body)).compactMap { $0 as? JSONObject }
            for row in rows {
                let id: String = videoId(row)
                watched.insert(id)
                watchedAt[id] = max(watchedAt[id] ?? 0, row.long("watched_at") ?? 0)
            }
            if rows.isEmpty { break }
        }

        let all: [JSONObject] = parseArray(try await account.userRpc("sync_pull_watch_progress", ["p_profile_id": n]))
            .compactMap { $0 as? JSONObject }
        let rows: [JSONObject] = all.sorted { lastWatched($0) > lastWatched($1) }
        // Videos watched before and started again: their new position counts.
        var rewatching: Set<String> = []
        for row in rows {
            let id: String = row.text("video_id") ?? videoId(row)
            let last: Int64 = row.long("last_watched") ?? 0
            let again: Bool = watched.contains(id) ? last > (watchedAt[id] ?? Int64.max) : history.isWatched(id)
            if again { rewatching.insert(id) }
        }
        // The account keeps only ids and positions, so titles are looked up for the newest ones.
        var wanted: [JSONObject] = []
        var seenTitles: Set<String> = []
        for row in rows {
            let id: String = row.text("video_id") ?? videoId(row)
            let here: WatchEntry? = history.entry(id)
            let last: Int64 = row.long("last_watched") ?? 0
            let open: Bool = rewatching.contains(id) || (!watched.contains(id) && !history.isWatched(id))
            let newer: Bool = here == nil || here!.updatedAt < last
            guard open, (row.long("duration") ?? 0) > 0, newer else { continue }
            let titleId: String = row.str("content_id")
            if seenTitles.contains(titleId) { continue }
            seenTitles.insert(titleId)
            wanted.append(row)
            if wanted.count >= Self.maxLookups { break }
        }
        let store: AddonStore = addons
        var found: [WatchEntry] = []
        await withTaskGroup(of: WatchEntry?.self) { group in
            for row in wanted {
                group.addTask { @MainActor in await HistorySync.entry(row, store) }
            }
            for await e in group { if let e { found.append(e) } }
        }

        guard profiles.activeId == profile else { return }
        // A title taken out of Continue Watching on another TV goes from this one too.
        let onAccount: Set<String> = Set(rows.map { $0.text("video_id") ?? videoId($0) })
        let known: Set<String> = prefs.stringSet("progress_\(profile)")
        let lastFetch: Int64 = prefs.long("at_\(profile)")
        let gone: [String] = history.positions()
            .filter { known.contains($0.videoId) && !onAccount.contains($0.videoId) && $0.updatedAt <= lastFetch }
            .map(\.videoId)
        history.dropProgress(gone)
        prefs.put("progress_\(profile)", Array(onAccount))
        history.importAccount(watched, found, rewatching: rewatching)
    }

    private static func entry(_ row: JSONObject, _ addons: AddonStore) async -> WatchEntry? {
        guard let titleId = row.text("content_id") else { return nil }
        let type: String = row.text("content_type") ?? "movie"
        let season: Int? = row.isNull("season") ? nil : row.int("season")
        let episode: Int? = row.isNull("episode") ? nil : row.int("episode")
        let fallback: String = season != nil && episode != nil ? "\(titleId):\(season!):\(episode!)" : titleId
        let videoId: String = row.text("video_id") ?? fallback
        guard let meta = await addons.meta(type, titleId) else { return nil }
        let video: Video? = meta.videos.first { $0.id == videoId }
        return WatchEntry(videoId: videoId, title: meta.preview, season: season, episode: episode, videoTitle: video?.title,
                          released: video?.released, positionMs: row.long("position") ?? 0, durationMs: row.long("duration") ?? 0,
                          updatedAt: row.long("last_watched") ?? 0)
    }

    /**
     * Brings the library in step with the account. The first time, the account's whole library is taken (titles only
     * on this TV are kept and sent up); after that only the account's changes since the last one applied, removals
     * included. Then this TV's own waiting changes are sent.
     */
    private func syncLibrary(_ n: Int, _ profile: String) async throws {
        guard history.loadedProfile == profile else { return }
        // The cursor is read first, so a change made while the list is read comes again as a change.
        let newestText: String = try await account.userRpc("sync_get_library_delta_cursor", ["p_profile_id": n])
        let newest: Int64 = (parseArray("[" + newestText + "]").first as? NSNumber)?.int64Value ?? 0
        // The account's change list is shorter than what this TV has read: it was started over.
        if history.libraryJoined && newest < history.libraryCursor { history.leaveAccount([profile]) }
        if !history.libraryJoined {
            let remote: [SavedTitle] = try await accountLibrary(n).compactMap(savedTitle)
            history.joinAccountLibrary(profile, remote, newest)
        }
        var cursor: Int64 = history.libraryCursor
        for _ in 1...Self.maxPages {
            let body: JSONObject = ["p_profile_id": n, "p_since_event_id": cursor, "p_limit": Self.libraryPage]
            let rows: [JSONObject] = parseArray(try await account.userRpc("sync_pull_library_delta", body)).compactMap { $0 as? JSONObject }
            let changes: [LibraryChange] = rows.compactMap { row in
                guard let id = row.text("content_id"), let type = row.text("content_type") else { return nil }
                let removed: Bool = row.str("operation").trimmed.lowercased() == "delete"
                return LibraryChange(eventId: row.long("event_id") ?? 0, id: id, type: type, saved: removed ? nil : savedTitle(row))
            }
            if changes.isEmpty || history.loadedProfile != profile { break }
            history.applyAccountChanges(profile, changes)
            let next: Int64 = changes.map(\.eventId).max() ?? cursor
            if next <= cursor { break }
            cursor = next
            if rows.count < Self.libraryPage { break }
        }
        try await sendLibrary(n, profile)
    }

    /// Sends the library changes waiting on this TV; they stay waiting if any part fails.
    private func sendLibrary(_ n: Int, _ profile: String) async throws {
        let waiting: PendingLibrary = history.pendingLibrary()
        guard waiting.profileId == profile, !(waiting.saved.isEmpty && waiting.removed.isEmpty) else { return }
        for start in stride(from: 0, to: waiting.saved.count, by: Self.libraryPage) {
            let batch: [JSONObject] = waiting.saved[start..<min(start + Self.libraryPage, waiting.saved.count)].map(libraryRow)
            _ = try await account.userRpc("sync_push_library_items", ["p_items": batch, "p_profile_id": n, "p_origin_client_id": clientId()])
        }
        for start in stride(from: 0, to: waiting.removed.count, by: Self.libraryPage) {
            let batch: [JSONObject] = waiting.removed[start..<min(start + Self.libraryPage, waiting.removed.count)]
                .map { ["content_id": $0.0, "content_type": $0.1] }
            _ = try await account.userRpc("sync_delete_library_items", ["p_keys": batch, "p_profile_id": n, "p_origin_client_id": clientId()])
        }
        history.librarySent(waiting)
    }

    /// A title was saved or taken out here: sent straight away.
    func pushLibrary() {
        guard active, let profile = profiles.activeId else { return }
        Task { @MainActor in
            await lock.run { [self] in
                guard let n = number(), profiles.activeId == profile else { return }
                try? await syncLibrary(n, profile)
            }
        }
    }

    /// Every title in the account's library. Throws if any part cannot be read.
    private func accountLibrary(_ n: Int) async throws -> [JSONObject] {
        var all: [String: JSONObject] = [:]
        var order: [String] = []
        var offset = 0
        for _ in 0..<Self.maxPages {
            let body: JSONObject = ["p_profile_id": n, "p_limit": Self.libraryPage, "p_offset": offset]
            let rows: [JSONObject] = parseArray(try await account.userRpc("sync_pull_library", body)).compactMap { $0 as? JSONObject }
            let before: Int = all.count
            for row in rows {
                let key: String = row.str("content_type") + "/" + row.str("content_id")
                if all[key] == nil { order.append(key) }
                all[key] = row
            }
            if all.count == before { return order.compactMap { all[$0] } }
            offset += rows.count
        }
        // More than can be read in one go: not safe to treat as the whole list.
        throw HistorySyncError.libraryTooLong
    }

    private func savedTitle(_ row: JSONObject) -> SavedTitle? {
        guard let id = row.text("content_id") else { return nil }
        guard let name = row.text("name") ?? row.text("title") else { return nil }
        let title = MetaPreview(id: id, type: row.text("content_type") ?? "movie", name: name, poster: row.text("poster"),
                                posterShape: row.text("poster_shape")?.lowercased() ?? "poster", background: row.text("background"),
                                logo: row.text("logo"), description: row.text("description"), releaseInfo: row.text("release_info"),
                                imdbRating: row.text("imdb_rating"), genres: row.strings("genres"))
        return SavedTitle(title: title, addedAt: row.long("added_at") ?? 0)
    }

    // The fields the account keeps for a library title.
    private func libraryRow(_ saved: SavedTitle) -> JSONObject {
        let t: MetaPreview = saved.title
        let rating: Any = orNull(t.imdbRating.flatMap(Double.init))
        return ["content_id": t.id, "content_type": t.type, "name": t.name, "poster_shape": t.posterShape.uppercased(),
                "genres": t.genres, "added_at": saved.addedAt > 0 ? saved.addedAt : nowMs(),
                "poster": orNull(t.poster), "background": orNull(t.background), "description": orNull(t.description),
                "release_info": orNull(t.releaseInfo), "imdb_rating": rating, "addon_base_url": NSNull()]
    }

    // MARK: Sending

    /// A position on this TV; sent a little later, so a film in progress is not one request a second.
    func progress(_ e: WatchEntry) {
        guard active, let n = number(), e.durationMs > 0 else { return }
        var row: JSONObject = ["content_id": e.title.id, "content_type": e.title.type, "name": e.title.name,
                               "video_id": e.videoId, "position": e.positionMs, "duration": e.durationMs,
                               "last_watched": e.updatedAt, "progress_key": Self.progressKey(e.title.id, e.season, e.episode)]
        if let s = e.season { row["season"] = s }
        if let ep = e.episode { row["episode"] = ep }
        positions["\(n)|\(e.videoId)"] = (n, row)
        if flushing != nil { return }
        flushing = Task { @MainActor [weak self] in
            try? await Task.sleep(for: Self.sendAfter)
            await self?.flush()
        }
    }

    /// Sends what is waiting at once, as the player closes.
    func flushNow() {
        flushing?.cancel()
        flushing = Task { @MainActor [weak self] in await self?.flush() }
    }

    private func flush() async {
        flushing = nil
        let waiting: [String: (Int, JSONObject)] = positions
        positions = [:]
        var byNumber: [Int: [(String, JSONObject)]] = [:]
        for (key, value) in waiting { byNumber[value.0, default: []].append((key, value.1)) }
        for (n, entries) in byNumber {
            let ok: Bool = await send("sync_push_watch_progress", n, "p_entries", entries.map(\.1))
            if !ok {
                // Kept for the next try, unless a newer position for the same video came in meanwhile.
                for (key, row) in entries where positions[key] == nil { positions[key] = (n, row) }
            }
        }
    }

    /// Videos marked watched or not watched; each pair is season and episode, both nil for a film.
    func watched(_ titleId: String, _ type: String, _ name: String, _ videos: [(Int?, Int?)], _ value: Bool) {
        guard active, !videos.isEmpty, let n = number() else { return }
        let now: Int64 = nowMs()
        let rows: [JSONObject] = videos.map { pair in
            var row: JSONObject = ["content_id": titleId, "season": orNull(pair.0), "episode": orNull(pair.1)]
            if value {
                row["content_type"] = type
                row["title"] = name
                row["watched_at"] = now
            }
            return row
        }
        let keys: [String] = videos.map { Self.progressKey(titleId, $0.0, $0.1) }
        Task { @MainActor in
            if value {
                _ = await send("sync_push_watched_items", n, "p_items", rows)
            } else {
                _ = await send("sync_delete_watched_items", n, "p_keys", rows)
            }
        }
        // Either way the half-watched position goes.
        forget(keys)
    }

    /// Watched marks sent up without touching any position (the account's own positions win). For [GuestCarry].
    func sendWatched(_ titleId: String, _ type: String, _ name: String, _ videos: [(Int?, Int?)]) {
        guard active, !videos.isEmpty, let n = number() else { return }
        let now: Int64 = nowMs()
        let rows: [JSONObject] = videos.map { pair in
            ["content_id": titleId, "season": orNull(pair.0), "episode": orNull(pair.1),
             "content_type": type, "title": name, "watched_at": now]
        }
        Task { @MainActor in _ = await send("sync_push_watched_items", n, "p_items", rows) }
    }

    /// Removes positions from the account, so no TV offers to resume them.
    func forget(_ keys: [String]) {
        guard active, !keys.isEmpty, let n = number() else { return }
        positions = positions.filter { !($0.value.0 == n && keys.contains($0.value.1.str("progress_key"))) }
        Task { @MainActor in _ = await send("sync_delete_watch_progress", n, "p_keys", keys) }
    }

    private func send(_ function: String, _ n: Int, _ field: String, _ rows: [Any]) async -> Bool {
        let body: JSONObject = [field: rows, "p_profile_id": n, "p_origin_client_id": clientId()]
        do {
            _ = try await account.userRpc(function, body)
            return true
        } catch {
            return false
        }
    }

    private func videoId(_ row: JSONObject) -> String {
        let id: String = row.str("content_id")
        let season: Int? = row.isNull("season") ? nil : row.int("season")
        let episode: Int? = row.isNull("episode") ? nil : row.int("episode")
        guard let season, let episode else { return id }
        return "\(id):\(season):\(episode)"
    }

    static func progressKey(_ titleId: String, _ season: Int?, _ episode: Int?) -> String {
        guard let season, let episode else { return titleId }
        return "\(titleId)_s\(season)e\(episode)"
    }

    private static let sendAfter: Duration = .seconds(20)
    private static let libraryPage = 500
    private static let watchedPage = 900
    private static let maxPages = 20
    private static let maxLookups = 30
}

enum HistorySyncError: Error {
    case libraryTooLong
}

/// The value, or JSON null when there is none.
private func orNull<T>(_ value: T?) -> Any {
    if let value { return value }
    return NSNull()
}

private func lastWatched(_ row: JSONObject) -> Int64 { row.long("last_watched") ?? 0 }
