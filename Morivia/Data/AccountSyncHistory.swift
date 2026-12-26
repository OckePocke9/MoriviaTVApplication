import Foundation

/**
 * What is watched and the Library, between this TV and the account: read as a whole or only what changed, and sent with
 * the time each thing was done, also when the account could not take it at the time ([SyncWaiting]).
 */
extension AccountSync {
    // MARK: Watched marks and positions, from the account

    /// [full]: a profile was entered or Sync now was chosen; otherwise only what changed is read, when that is possible.
    func pullHistory(_ n: Int, _ profile: String, full: Bool = false) async throws {
        // What this TV still has to tell goes first, so the answer already has it (395).
        await sendOld(n, profile)
        historyFetched(profile)
        let now = nowMs()
        let haveCursors = prefs.contains(Self.watchedCursor + profile) && prefs.contains(Self.progressCursor + profile)
        if Self.changesOnly(full: full, haveCursors: haveCursors, sinceWholeMs: now - prefs.long(Self.wholeRead + profile)) {
            do {
                if try await pullHistoryChanges(n, profile) { return }
            } catch {
                // The changes cannot be read: everything is.
                if calledOff(error) { throw error }
            }
        }
        // The whole list only holds what is marked now, so what other devices un-marked since is read from the changes (395).
        let watchedSince = prefs.long(Self.watchedCursor + profile)
        let unmarked: Set<String>? = haveCursors ? try await unmarkedSince(n, watchedSince) : []
        // Not readable now: the place stays, so they are read at the next fetch.
        let watchedPlace: Int64? = unmarked == nil ? watchedSince : try await newestChange("sync_get_watched_items_delta_cursor", n)
        let progressPlace: Int64? = try await newestChange("sync_get_watch_progress_delta_cursor", n)
        guard try await pullHistoryFully(n, profile, unmarked ?? []) else { return }
        prefs.edit { e in
            if let watchedPlace, let progressPlace {
                e.put(Self.watchedCursor + profile, watchedPlace).put(Self.progressCursor + profile, progressPlace)
                    .put(Self.wholeRead + profile, now)
            } else {
                e.remove(Self.watchedCursor + profile).remove(Self.progressCursor + profile)
            }
        }
    }

    /// The videos other devices marked as not watched after [since]; nil when the change list cannot be read now.
    private func unmarkedSince(_ n: Int, _ since: Int64) async throws -> Set<String>? {
        do {
            let changes = try await historyChanges("sync_pull_watched_items_delta", n, since) ?? []
            return HistoryChanges(watched: changes, progress: [], ownClient: clientId).unmarked
        } catch {
            if calledOff(error) { throw error }
            return nil
        }
    }

    /// The number of the newest change on the account in one of the change lists, nil when it cannot be read.
    private func newestChange(_ function: String, _ n: Int) async throws -> Int64? {
        do {
            let answer = parseArray("[" + (try await account.userRpc(function, ["p_profile_id": n])).trimmed + "]")
            guard let first = answer.first, !(first is NSNull) else { return 0 }
            guard let place = (first as? NSNumber)?.int64Value, place >= 0 else { return nil }
            return place
        } catch {
            if calledOff(error) { throw error }
            return nil
        }
    }

    /// Every change after [since] in one change list, page by page; nil when there are more than a whole read is worth.
    private func historyChanges(_ function: String, _ n: Int, _ since: Int64) async throws -> [JSONObject]? {
        var out: [JSONObject] = []
        var place = since
        for _ in 1...Self.maxPages {
            let body: JSONObject = ["p_profile_id": n, "p_since_event_id": place, "p_limit": Self.changesPage]
            let found = rows(try await account.userRpc(function, body))
            out += found
            guard let next = found.map(\.eventId).max() else { return out }
            if found.count < Self.changesPage || next <= place { return out }
            place = next
        }
        return nil
    }

    /// Puts in what changed on the account since the last fetch; false when the whole history must be read instead.
    private func pullHistoryChanges(_ n: Int, _ profile: String) async throws -> Bool {
        let watchedSince = prefs.long(Self.watchedCursor + profile)
        let progressSince = prefs.long(Self.progressCursor + profile)
        guard let watchedRows = try await historyChanges("sync_pull_watched_items_delta", n, watchedSince),
              let progressRows = try await historyChanges("sync_pull_watch_progress_delta", n, progressSince) else { return false }
        let watchedPlace = max(watchedSince, watchedRows.map(\.eventId).max() ?? 0)
        let progressPlace = max(progressSince, progressRows.map(\.eventId).max() ?? 0)
        guard profiles.activeId == profile else { return true }
        // A video changed here and not sent yet stays as it is here (395).
        let mine = waitingOf(profile)
        var changes = HistoryChanges(watched: watchedRows, progress: progressRows, ownClient: clientId)
        changes.marked = changes.marked.filter { !mine.markWaits($0.key) }
        changes.unmarked = changes.unmarked.filter { !mine.markWaits($0) }
        changes.progress = changes.progress.filter { !mine.goneSince($0.str("progress_key"), $0.playedVideo, at: $0.lastWatched) }
        changes.removed = changes.removed.filter { !mine.placeWaits($0) }
        // Videos marked watched and started again since, or watched here only (a tracking service) and in progress now.
        let rewatching = startedAgain(changes.progress, watchedAt: changes.marked)
        let progress = await titles(for: changes.progress, watched: Set(changes.marked.keys), rewatching)
        guard profiles.activeId == profile else { return true }
        history.forgetWatchedFromAccount(changes.unmarked)
        history.dropProgress(Array(changes.removed))
        let known = prefs.stringSet(Self.knownPlaces + profile).subtracting(changes.removed).union(changes.progress.map(\.playedVideo))
        prefs.edit {
            $0.put(Self.knownPlaces + profile, known).put(Self.watchedCursor + profile, watchedPlace)
                .put(Self.progressCursor + profile, progressPlace)
        }
        history.importAccount(Set(changes.marked.keys), progress, rewatching: rewatching)
        nextEpisodes(profile, watchedRows.filter { changes.marked[$0.video] != nil }.compactMap(\.seriesMark))
        return true
    }

    /**
     * Reads the account's whole watch history; false when the profile changed before it was put in. [unmarked]: what other
     * devices marked as not watched since this TV last looked, which the whole history cannot tell.
     */
    private func pullHistoryFully(_ n: Int, _ profile: String, _ unmarked: Set<String>) async throws -> Bool {
        // When each video was last marked watched, so a film started again afterwards stays in Continue Watching.
        var watchedAt: [String: Int64] = [:]
        var episodes: [SeriesMark] = []
        for page in 1...Self.maxPages {
            let body: JSONObject = ["p_profile_id": n, "p_page": page, "p_page_size": Self.watchedPage]
            let found = rows(try await account.userRpc("sync_pull_watched_items", body))
            for row in found {
                watchedAt[row.video] = max(watchedAt[row.video] ?? 0, row.long("watched_at") ?? 0)
                if let mark = row.seriesMark { episodes.append(mark) }
            }
            if found.isEmpty { break }
        }
        // A video changed here and not sent yet stays as it is here (395).
        let mine = waitingOf(profile)
        let unmarkedNow = Self.unmarkedElsewhere(unmarked, onAccount: Set(watchedAt.keys), changedHere: mine.markWaits)
        watchedAt = watchedAt.filter { !mine.markWaits($0.key) }
        episodes.removeAll { mine.markWaits(videoKey($0.titleId, $0.season, $0.episode)) }
        let places = stable(rows(try await account.userRpc("sync_pull_watch_progress", ["p_profile_id": n]))
            .filter { !mine.goneSince($0.str("progress_key"), $0.playedVideo, at: $0.lastWatched) }) { $0.lastWatched > $1.lastWatched }
        // Watched on the account before and started again since, or marked watched only by a tracking service such as
        // Trakt while the account says it is being watched now: the new position counts.
        let rewatching = startedAgain(places, watchedAt: watchedAt)
        let watched = Set(watchedAt.keys)
        let progress = await titles(for: places, watched: watched, rewatching)
        guard profiles.activeId == profile else { return false }
        history.forgetWatchedFromAccount(unmarkedNow)
        // A title taken out of Continue Watching on another TV goes from this one too.
        let onAccount = Set(places.map(\.playedVideo))
        let known = prefs.stringSet(Self.knownPlaces + profile)
        let removed = Self.removedElsewhere(history.positions(), known: known, onAccount: onAccount, lastFetch: prefs.long("at_\(profile)"))
        history.dropProgress(removed.filter { !mine.placeWaits($0) })
        prefs.put(Self.knownPlaces + profile, onAccount)
        history.importAccount(watched, progress, rewatching: rewatching)
        nextEpisodes(profile, episodes)
        return true
    }

    /// Which of the videos in [places] were watched to the end and then started again.
    private func startedAgain(_ places: [JSONObject], watchedAt: [String: Int64]) -> Set<String> {
        Set(places.filter { row in
            if let at = watchedAt[row.playedVideo] { return row.lastWatched > at }
            return history.isWatched(row.playedVideo)
        }.map(\.playedVideo))
    }

    /// The account keeps only ids and positions, so titles are looked up for the newest [places] this TV lacks.
    private func titles(for places: [JSONObject], watched: Set<String>, _ rewatching: Set<String>) async -> [WatchEntry] {
        let wanted = stable(places.filter { row in
            let id = row.playedVideo
            let open = rewatching.contains(id) || (!watched.contains(id) && !history.isWatched(id))
            return open && (row.long("duration") ?? 0) > 0 && (history.entry(id)?.updatedAt ?? .min) < row.lastWatched
        }) { $0.lastWatched > $1.lastWatched }.distinct { $0.str("content_id") }.prefix(Self.maxLookups)
        return await eachAtOnce(Array(wanted)) { await self.entry($0) }.compactMap { $0 }
    }

    private func entry(_ row: JSONObject) async -> WatchEntry? {
        guard let titleId = row.text("content_id"), let meta = await addons.meta(row.text("content_type") ?? "movie", titleId) else { return nil }
        let video = meta.videos.first { $0.id == row.playedVideo }
        return WatchEntry(videoId: row.playedVideo, title: meta.preview, season: row.int("season"), episode: row.int("episode"),
                          videoTitle: video?.title, released: video?.released, positionMs: row.long("position") ?? 0,
                          durationMs: row.long("duration") ?? 0, updatedAt: row.lastWatched)
    }

    /// Does [work] for all [items] at the same time; the answers come in the items' order.
    private func eachAtOnce<Item, Answer>(_ items: [Item], _ work: @escaping @MainActor (Item) async -> Answer) async -> [Answer] {
        let running = items.map { item in Task { @MainActor in await work(item) } }
        return await withTaskCancellationHandler {
            var out: [Answer] = []
            for task in running { out.append(await task.value) }
            return out
        } onCancel: {
            running.forEach { $0.cancel() }
        }
    }

    // MARK: The next episode of what was watched elsewhere (395, [NextFromAccount])

    /**
     * Brings the next episode of each series the account's [marks] say was watched since this TV last showed it. Looked
     * up on its own after the fetch, a few titles at a time, so neither the fetch nor the way into Home waits for it.
     */
    private func nextEpisodes(_ profile: String, _ marks: [SeriesMark]) {
        if marks.isEmpty || !nextFromMarks() { return }
        let before = nextJob
        nextJob = Task { @MainActor in
            await before?.value
            let newest = Array(NextFromAccount.newest(marks).prefix(NextFromAccount.titles))
            @MainActor func wanted() -> [SeriesMark] {
                guard profiles.activeId == profile, nextFromMarks() else { return [] }
                return NextFromAccount.wanted(newest, shownAt: history.shownAt, done: nextDone(profile))
            }
            if wanted().isEmpty { return }
            await readRemovals(profile)
            let looked = wanted()
            var found: [(MetaDetail, SeriesMark)] = []
            for start in stride(from: 0, to: looked.count, by: NextFromAccount.atOnce) {
                let batch = Array(looked[start..<min(start + NextFromAccount.atOnce, looked.count)])
                found += await eachAtOnce(batch) { mark in await self.addons.meta(mark.type, mark.titleId).map { ($0, mark) } }.compactMap { $0 }
                if profiles.activeId != profile { return }
            }
            await awaitStill()
            guard profiles.activeId == profile, active else { return }
            let added = history.addNextFromAccount(profile, found)
            // One without details (no add-on had it, or no network) is looked up again at a later fetch.
            let done: JSONObject = NextFromAccount.remember(nextDone(profile), found.map(\.1))
            prefs.put(Self.nextLooked + profile, jsonString(done))
            if added > 0 { nextArrived() }
        }
    }

    /// The series already looked up for a mark, with that mark's time.
    private func nextDone(_ profile: String) -> [String: Int64] {
        (prefs.string(Self.nextLooked + profile).flatMap(parseObject) ?? [:]).compactMapValues { ($0 as? NSNumber)?.int64Value }
    }

    // MARK: The Library

    /**
     * Brings the library in step with the account. The first time, the account's whole library is taken (titles only on
     * this TV are kept and sent up); after that only the account's changes since the last one applied, removals
     * included. Then this TV's own waiting changes are sent.
     */
    func syncLibrary(_ n: Int, _ profile: String) async throws {
        guard history.loadedProfile == profile else { return }
        // The cursor is read first, so a change made while the list is read comes again as a change.
        let answer = parseArray("[" + (try await account.userRpc("sync_get_library_delta_cursor", ["p_profile_id": n])).trimmed + "]")
        let newest = (answer.first as? NSNumber)?.int64Value ?? 0
        // The account's change list is shorter than what this TV has read: it was started over.
        if history.libraryJoined && newest < history.libraryCursor { history.leaveAccount([profile]) }
        if !history.libraryJoined {
            history.joinAccountLibrary(profile, try await accountLibrary(n).compactMap(\.savedTitle), newest)
        }
        var cursor = history.libraryCursor
        for _ in 1...Self.maxPages {
            let body: JSONObject = ["p_profile_id": n, "p_since_event_id": cursor, "p_limit": Self.libraryPage]
            let found = rows(try await account.userRpc("sync_pull_library_delta", body))
            let changes: [LibraryChange] = found.compactMap { row in
                guard let id = row.text("content_id"), let type = row.text("content_type") else { return nil }
                return LibraryChange(eventId: row.eventId, id: id, type: type, saved: row.takesAway ? nil : row.savedTitle)
            }
            if changes.isEmpty || history.loadedProfile != profile { break }
            history.applyAccountChanges(profile, changes)
            let next = changes.map(\.eventId).max() ?? cursor
            if next <= cursor { break }
            cursor = next
            if found.count < Self.libraryPage { break }
        }
        try await sendLibrary(n, profile)
    }

    /// Every title in the account's library. Throws if any part cannot be read.
    private func accountLibrary(_ n: Int) async throws -> [JSONObject] {
        var all = InOrder<String, JSONObject>()
        var known: Set<String> = []
        var offset = 0
        for _ in 1...Self.maxPages {
            let body: JSONObject = ["p_profile_id": n, "p_limit": Self.libraryPage, "p_offset": offset]
            let found = rows(try await account.userRpc("sync_pull_library", body))
            let before = known.count
            for row in found {
                let key = row.str("content_type") + "/" + row.str("content_id")
                known.insert(key)
                all[key] = row
            }
            if known.count == before { return all.values }
            offset += found.count
        }
        // More than can be read in one go: not safe to treat as the whole list.
        throw AccountError(message: "library_too_long")
    }

    /// Sends the library changes waiting on this TV; they stay waiting if any part fails.
    private func sendLibrary(_ n: Int, _ profile: String) async throws {
        history.libraryRoomAgain(profile)
        let waits = history.pendingLibrary()
        guard waits.profileId == profile, !(waits.saved.isEmpty && waits.removed.isEmpty) else { return }
        for part in waits.removed.parts(of: Self.libraryPage) {
            let keys: [JSONObject] = part.map { ["content_id": $0.0, "content_type": $0.1] }
            let body: JSONObject = ["p_keys": keys, "p_profile_id": n, "p_origin_client_id": clientId]
            try await OwnWrites.around { _ = try await account.userRpc("sync_delete_library_items", body) }
        }
        // More than the account takes (397): it says what it has, the newest of the rest fill what room there is, and what is left
        // stays on this TV only. Asked too when it says that it is full although this TV saw room.
        var go = waits.saved
        var left: Set<String> = []
        if history.libraryOver { (go, left) = try await titlesThatFit(n, go) }
        do { try await pushTitles(n, go) } catch let e as AccountError where AccountLimits.libraryFull(e) {
            (go, left) = try await titlesThatFit(n, waits.saved)
            try await pushTitles(n, go)
        }
        history.librarySent(waits, left: left)
    }

    private func titlesThatFit(_ n: Int, _ saved: [SavedTitle]) async throws -> (go: [SavedTitle], left: Set<String>) {
        let there = try await accountLibrary(n).map { $0.str("content_type") + ":" + $0.str("content_id") }
        return AccountLimits.titlesThatFit(saved, onAccount: Set(there))
    }

    private func pushTitles(_ n: Int, _ saved: [SavedTitle]) async throws {
        for part in saved.parts(of: Self.libraryPage) {
            let body: JSONObject = ["p_items": part.map(Self.libraryRow), "p_profile_id": n, "p_origin_client_id": clientId]
            try await OwnWrites.around { _ = try await account.userRpc("sync_push_library_items", body) }
        }
    }

    /// A title was saved or taken out here: sent straight away.
    func pushLibrary() {
        guard active, let profile = profiles.activeId else { return }
        alone {
            guard let n = self.number(), self.profiles.activeId == profile else { return }
            self.followAccount()
            try await self.syncLibrary(n, profile)
        }
    }

    /// The fields the account keeps for a library title.
    private static func libraryRow(_ saved: SavedTitle) -> JSONObject {
        let t = saved.title
        let rating: Double? = t.imdbRating.flatMap(Double.init)
        return ["content_id": t.id, "content_type": t.type, "name": t.name, "poster_shape": t.posterShape.uppercased(),
                "genres": t.genres, "added_at": saved.addedAt > 0 ? saved.addedAt : nowMs(),
                "poster": orNull(t.poster), "background": orNull(t.background), "description": orNull(t.description),
                "release_info": orNull(t.releaseInfo), "imdb_rating": orNull(rating), "addon_base_url": NSNull()]
    }

    // MARK: What was done here

    /// A position on this TV; sent a little later, so a film in progress is not one request a second.
    func progress(_ entry: WatchEntry) {
        // An episode that has not been started has no length yet, and the account only keeps positions.
        guard active, let profile = profiles.activeId, entry.durationMs > 0 else { return }
        // Written down once per video (395): the TV's own Continue Watching has the newest position, should the app be
        // closed before it is sent.
        if waitingOf(profile).place(Self.placeOf(entry)) { keepWaiting(profile) }
        if flushing != nil { return }
        flushing = Task { @MainActor in
            guard (try? await pause(Self.sendAfterMs)) != nil else { return }
            flushing = nil
            await sendPlaces()
        }
    }

    /// Sends the positions that wait at once, as playback in another app ends.
    func flushNow() {
        flushing?.cancel()
        flushing = nil
        Task { @MainActor in await sendPlaces() }
    }

    private func sendPlaces() async {
        for profile in Array(waiting.keys) { await sendNew(profile, withPlaces: true) }
    }

    /// Videos marked watched or not watched. [videos] holds season and episode, both nil for a film.
    func watched(_ titleId: String, _ type: String, _ name: String, _ videos: [(Int?, Int?)], _ value: Bool) {
        guard active, !videos.isEmpty, let profile = profiles.activeId else { return }
        let now = nowMs()
        note(profile, titleId, type, name, videos, value, now)
        // Either way the half-watched position goes.
        waitingOf(profile).takeAway(videos.map { Self.progressKey(titleId, $0.0, $0.1) }, at: now)
        sendSoon(profile)
    }

    /// Watched marks sent up without touching any position (the account's own positions win).
    func sendWatched(_ titleId: String, _ type: String, _ name: String, _ videos: [(Int?, Int?)]) {
        guard active, !videos.isEmpty, let profile = profiles.activeId else { return }
        note(profile, titleId, type, name, videos, true, nowMs())
        sendSoon(profile)
    }

    /// Removes positions from the account, so no TV offers to resume them.
    func forget(_ keys: [String]) {
        guard active, !keys.isEmpty, let profile = profiles.activeId else { return }
        waitingOf(profile).takeAway(keys, at: nowMs())
        sendSoon(profile)
    }

    private func note(_ profile: String, _ titleId: String, _ type: String, _ name: String, _ videos: [(Int?, Int?)], _ value: Bool, _ at: Int64) {
        let mine = waitingOf(profile)
        for (season, episode) in videos {
            mine.mark(SyncWaiting.Mark(titleId: titleId, type: type, name: name, season: season, episode: episode, watched: value, at: at))
        }
    }

    private func sendSoon(_ profile: String) {
        keepWaiting(profile)
        Task { @MainActor in await sendNew(profile) }
    }

    private static func placeOf(_ entry: WatchEntry) -> SyncWaiting.Place {
        SyncWaiting.Place(key: progressKey(entry.title.id, entry.season, entry.episode), videoId: entry.videoId, titleId: entry.title.id,
                          type: entry.title.type, name: entry.title.name, season: entry.season, episode: entry.episode,
                          positionMs: entry.positionMs, durationMs: entry.durationMs, at: entry.updatedAt)
    }

    // MARK: What waits for the account ([SyncWaiting], 395)

    func waitingOf(_ profile: String) -> SyncWaiting {
        if let mine = waiting[profile] { return mine }
        let mine = SyncWaiting.fromJson(prefs.string(Self.waits + profile))
        waiting[profile] = mine
        return mine
    }

    /// Writes down what waits for [profile]; many changes made at once are one write.
    private func keepWaiting(_ profile: String) {
        guard writingDown.insert(profile).inserted else { return }
        Task { @MainActor in
            await Task.yield()
            writingDown.remove(profile)
            guard let mine = waiting[profile] else { return }
            prefs.edit { e in
                if mine.isEmpty { e.remove(Self.waits + profile) } else { e.put(Self.waits + profile, mine.toJson()) }
            }
        }
    }

    func dropWaiting(_ profile: String) {
        waiting[profile] = nil
        prefs.edit { $0.remove(Self.waits + profile) }
    }

    /// Sends what was just changed here. What cannot be sent waits for the next fetch ([sendOld]).
    func sendNew(_ profile: String, withPlaces: Bool = false) async {
        await sending.withLock {
            guard let mine = waiting[profile] else { return }
            let batch = mine.fresh(withPlaces: withPlaces)
            // A profile the account does not have yet: its things wait until it does.
            guard let n = numberOf(profile), onAccount(profile) else {
                mine.tried(batch)
                return
            }
            await sendBatch(n, profile, mine, batch, keepPlaces: true)
        }
    }

    /**
     * Before a fetch: sends what could not be sent when it was made. The account does not compare the times of marks and
     * removals, so its own changes since this TV last looked are read first, and a later one made elsewhere stands.
     */
    func sendOld(_ n: Int, _ profile: String) async {
        await sending.withLock {
            let mine = waitingOf(profile)
            let had = mine.forgetSent()
            if mine.isEmpty {
                if had { keepWaiting(profile) }
                return
            }
            guard active, onAccount(profile) else { return }
            if history.loadedProfile == profile {
                mine.refresh { place in history.entry(place.videoId).flatMap { $0.durationMs > 0 ? Self.placeOf($0) : nil } }
            }
            do {
                let waits = mine.all()
                if !waits.marks.isEmpty {
                    let since = prefs.long(Self.watchedCursor + profile)
                    mine.yieldMarks(try await theirChanges("sync_pull_watched_items_delta", "watched_item_changes", n, since, time: "watched_at",
                                                           key: \.video, wanted: mine.markWaits))
                }
                if !(waits.places.isEmpty && waits.gone.isEmpty) {
                    let since = prefs.long(Self.progressCursor + profile)
                    mine.yieldPlaces(try await theirChanges("sync_pull_watch_progress_delta", "watch_progress_changes", n, since, time: "last_watched",
                                                            key: { $0.str("progress_key") }, wanted: { _ in true }))
                }
            } catch { return }
            await sendBatch(n, profile, mine, mine.all(), keepPlaces: false)
            keepWaiting(profile)
        }
    }

    /**
     * The newest change other devices made to each video since [since], for those [wanted]. A mark or position that is
     * there has its own time; for one taken away the account's list of changes ([table]) says when.
     */
    private func theirChanges(_ function: String, _ table: String, _ n: Int, _ since: Int64, time: String, key: (JSONObject) -> String,
                              wanted: (String) -> Bool) async throws -> [String: SyncWaiting.Theirs] {
        var last: [String: JSONObject] = [:]
        for row in stable(try await historyChanges(function, n, since) ?? [], { $0.eventId < $1.eventId })
        where row.str("origin_client_id") != clientId && wanted(key(row)) { last[key(row)] = row }
        var times: [Int64: Int64] = [:]
        for ids in last.values.filter(\.takesAway).map(\.eventId).parts(of: Self.timesPart) {
            let list = ids.map(String.init).joined(separator: ",")
            for row in rows(try await account.userGet("/rest/v1/\(table)?event_id=in.(\(list))&select=event_id,changed_at")) {
                times[row.eventId] = SyncWaiting.changedAt(row.str("changed_at"))
            }
        }
        return last.compactMapValues { row in
            guard row.takesAway else { return SyncWaiting.Theirs(gone: false, at: row.long(time) ?? 0) }
            return times[row.eventId].map { SyncWaiting.Theirs(gone: true, at: $0) }
        }
    }

    private func sendBatch(_ n: Int, _ profile: String, _ mine: SyncWaiting, _ batch: SyncWaiting.Batch, keepPlaces: Bool) async {
        if batch.isEmpty { return }
        // Signed out, or another account, while it was on its way: nothing more goes.
        let goOn: () -> Bool = { self.active && self.waiting[profile] === mine }
        func markRow(_ mark: SyncWaiting.Mark) -> Any {
            var row: JSONObject = ["content_id": mark.titleId, "season": orNull(mark.season), "episode": orNull(mark.episode)]
            if mark.watched {
                row["content_type"] = mark.type
                row["title"] = mark.name
                row["watched_at"] = mark.at
            }
            return row
        }
        await sendRows("sync_push_watched_items", n, "p_items", batch.marks.filter(\.watched), markRow, goOn) { mine.over($0) }
        await sendRows("sync_delete_watched_items", n, "p_keys", batch.marks.filter { !$0.watched }, markRow, goOn) { mine.over($0) }
        await sendRows("sync_delete_watch_progress", n, "p_keys", batch.gone, { $0.key }, goOn) { mine.over($0) }
        await sendRows("sync_push_watch_progress", n, "p_entries", batch.places, { place in
            var row: JSONObject = ["content_id": place.titleId, "content_type": place.type, "name": place.name, "video_id": place.videoId,
                                   "position": place.positionMs, "duration": place.durationMs, "last_watched": place.at,
                                   "progress_key": place.key]
            if let season = place.season { row["season"] = season }
            if let episode = place.episode { row["episode"] = episode }
            return row
        }, goOn) { mine.over($0, keep: keepPlaces) }
        mine.tried(batch)
        // Positions alone, while playing, change nothing that was written down.
        if !(batch.marks.isEmpty && batch.gone.isEmpty) { keepWaiting(profile) }
    }

    /**
     * Sends [all] in parts. [over] is told of each the account has taken, or will never take; the others stay. A part
     * refused for what is in it is sent in halves, so one bad row takes no other with it.
     */
    private func sendRows<Row>(_ function: String, _ n: Int, _ field: String, _ all: [Row], _ json: (Row) -> Any, _ goOn: () -> Bool,
                               _ over: (Row) -> Void) async {
        var left = all.parts(of: Self.sendPart)
        while !left.isEmpty {
            guard goOn() else { return }
            let part = left.removeFirst()
            do {
                _ = try await account.userRpc(function, [field: part.map(json), "p_profile_id": n, "p_origin_client_id": clientId])
                AccountChanges.happened()
                part.forEach(over)
            } catch {
                if calledOff(error) { return }
                failed = true
                let code = (error as? AccountError)?.code ?? 0
                if SyncWaiting.mayStillBeTaken(code) { return }
                if part.count > 1 && SyncWaiting.badContent(code) {
                    left.insert(contentsOf: part.parts(of: (part.count + 1) / 2), at: 0)
                } else {
                    part.forEach(over)
                }
            }
        }
    }

    // MARK: Rules

    /// Whether a fetch of the history reads only the changes since the last one: not on entry or Sync now ([full]).
    nonisolated static func changesOnly(full: Bool, haveCursors: Bool, sinceWholeMs: Int64) -> Bool {
        haveCursors && !full && sinceWholeMs < wholeEveryMs
    }

    /// Which of the videos [unmarked] on other devices lose their mark here: not one marked again since, nor one changed here.
    nonisolated static func unmarkedElsewhere(_ unmarked: Set<String>, onAccount: Set<String>, changedHere: (String) -> Bool) -> Set<String> {
        unmarked.filter { !onAccount.contains($0) && !changedHere($0) }
    }

    /**
     * The positions here that another TV has removed: the account had them at the last fetch ([known]) and has them no
     * longer ([onAccount]), and nothing was watched here since then ([lastFetch]). A position the account never had is
     * one still waiting to be sent, and stays.
     */
    nonisolated static func removedElsewhere(_ here: [WatchEntry], known: Set<String>, onAccount: Set<String>, lastFetch: Int64) -> [String] {
        here.filter { known.contains($0.videoId) && !onAccount.contains($0.videoId) && $0.updatedAt <= lastFetch }.map(\.videoId)
    }

    /// The account's name for a video's position.
    nonisolated static func progressKey(_ titleId: String, _ season: Int?, _ episode: Int?) -> String {
        guard let season, let episode else { return titleId }
        return "\(titleId)_s\(season)e\(episode)"
    }

    // MARK: Names and numbers

    private static let watchedCursor = "watched_cursor_"
    private static let progressCursor = "progress_cursor_"
    /// When the whole history was last read, by profile.
    private static let wholeRead = "history_full_at_"
    /// The positions the account had at the last fetch, by profile.
    private static let knownPlaces = "progress_"
    private static let nextLooked = "next_done_"
    /// What waits for the account, by profile (395).
    private static let waits = "waiting_"
    private static let sendAfterMs: Int64 = 20_000
    /// Marks or positions sent in one call at most.
    private static let sendPart = 500
    /// Changes whose time is asked for in one call at most.
    private static let timesPart = 100
    private static let libraryPage = 500
    private static let watchedPage = 900
    private static let changesPage = 900
    private static let maxPages = 20
    private static let maxLookups = 30
    /// The whole watch history is read again at least this often; in between only the changes (383).
    nonisolated private static let wholeEveryMs: Int64 = 6 * 60 * 60 * 1000
}

/// What the account's change lists say, newest change per video, this TV's own changes left out (383).
struct HistoryChanges {
    /// Videos marked watched, with when.
    var marked: [String: Int64] = [:]
    var unmarked: Set<String> = []
    var progress: [JSONObject] = []
    /// Videos whose position was taken away.
    var removed: Set<String> = []

    init(watched watchedRows: [JSONObject], progress progressRows: [JSONObject], ownClient: String) {
        func others(_ rows: [JSONObject]) -> [JSONObject] {
            stable(rows.filter { $0.str("origin_client_id") != ownClient && $0.text("content_id") != nil }) { $0.eventId < $1.eventId }
        }
        for row in others(watchedRows) {
            if row.takesAway {
                marked[row.video] = nil
                unmarked.insert(row.video)
            } else {
                unmarked.remove(row.video)
                marked[row.video] = row.long("watched_at") ?? 0
            }
        }
        var latest = InOrder<String, JSONObject>()
        for row in others(progressRows) { latest[row.playedVideo] = row }
        progress = latest.values.filter { !$0.takesAway }
        removed = Set(latest.values.filter(\.takesAway).map(\.playedVideo))
    }
}

// How the account's rows are read.
private extension [String: Any] {
    var eventId: Int64 { long("event_id") ?? 0 }
    var lastWatched: Int64 { long("last_watched") ?? 0 }
    /// Whether a change took something away rather than put it there.
    var takesAway: Bool { str("operation").trimmed.lowercased() == "delete" }
    /// The film or episode the row is about.
    var video: String { videoKey(str("content_id"), int("season"), int("episode")) }
    /// The video of a position, under the name the add-on gave it when there is one.
    var playedVideo: String { text("video_id") ?? video }

    /// A watched row as an episode's mark; nil for a film or a whole title.
    var seriesMark: SeriesMark? {
        guard let title = text("content_id"), let season = int("season"), let episode = int("episode") else { return nil }
        return SeriesMark(titleId: title, type: text("content_type") ?? "series", season: season, episode: episode, at: long("watched_at") ?? 0)
    }

    var savedTitle: SavedTitle? {
        guard let id = text("content_id"), let name = text("name") ?? text("title") else { return nil }
        let title = MetaPreview(id: id, type: text("content_type") ?? "movie", name: name, poster: text("poster"),
                                posterShape: text("poster_shape")?.lowercased() ?? "poster", background: text("background"),
                                logo: text("logo"), description: text("description"), releaseInfo: text("release_info"),
                                imdbRating: text("imdb_rating"), genres: strings("genres"))
        return SavedTitle(title: title, addedAt: long("added_at") ?? 0)
    }
}

extension Array {
    /// The items in runs of at most [size].
    func parts(of size: Int) -> [[Element]] {
        stride(from: 0, to: count, by: Swift.max(size, 1)).map { Array(self[$0..<Swift.min($0 + Swift.max(size, 1), count)]) }
    }
}

/// The value, or JSON null when there is none.
func orNull<T>(_ value: T?) -> Any {
    if let value { return value }
    return NSNull()
}
