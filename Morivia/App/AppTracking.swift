import Foundation

/// The tracking services: what they bring to this TV, what is told to them, and the profile's numbers. The port of those
/// parts of `AppGraph.kt`, build 396.
extension AppModel {

    /// The connected tracking services, for the Library and watchlists.
    var trackSources: [TrackSource] {
        let all: [TrackSource] = [trakt, simkl, mdblist]
        return all.filter { $0.connected }
    }

    /// "More like this" from Trakt or Simkl, remembered so going back finds the same row. The last pages visited are
    /// kept, not every one since the app opened.
    func related(_ source: String, _ type: String, _ id: String) async -> [MetaPreview] {
        let key = "\(source)/\(type)/\(id)"
        if let kept = relatedCache[key] {
            relatedOrder.removeAll { $0 == key }
            relatedOrder.append(key)
            return kept
        }
        let found: [MetaPreview]
        if !id.hasPrefix("tt") {
            found = []
        } else if source == ProfileSettings.similarSimkl {
            found = await simkl.related(type, id)
        } else {
            found = await traktRelated(type, id)
        }
        if !found.isEmpty {
            relatedCache[key] = found
            relatedOrder.removeAll { $0 == key }
            relatedOrder.append(key)
            if relatedOrder.count > Self.relatedKept { relatedCache[relatedOrder.removeFirst()] = nil }
        }
        return found
    }

    func knownRelated(_ source: String, _ type: String, _ id: String) -> [MetaPreview] {
        relatedCache["\(source)/\(type)/\(id)"] ?? []
    }

    /// What Trakt tells anyone about related titles, without an account.
    private func traktRelated(_ type: String, _ imdb: String) async -> [MetaPreview] {
        if TrackingKeys.traktId.isEmpty || !imdb.hasPrefix("tt") { return [] }
        let kind: String = type == "movie" ? "movies" : "shows"
        let headers: [String: String] = ["trakt-api-version": "2", "trakt-api-key": TrackingKeys.traktId]
        let url = "https://api.trakt.tv/\(kind)/\(imdb)/related?limit=20"
        guard let answer = try? await MoriviaHttp.send("GET", url, headers: headers) else { return [] }
        if !(200..<300).contains(answer.code) { return [] }
        let movie: Bool = type == "movie"
        return trackObjects(parseJSON(answer.text)).compactMap { o -> MetaPreview? in
            let id: String = o.obj("ids")?.str("imdb") ?? ""
            if !id.hasPrefix("tt") { return nil }
            return trackedTitle(id, movie: movie, name: o.str("title"), year: o.int("year") ?? 0)
        }
    }

    /// Keeps the viewer's score here and sends it to the connected services.
    func rate(_ title: MetaPreview, stars: Int?) {
        history.setRating(title.id, stars)
        ratingChanges += 1
        guard title.id.hasPrefix("tt") else { return }
        ratingsSending += 1
        Task {
            // Trakt keeps every TV's scores the same; Settings → Tracking → Ratings adds Simkl or MDBList.
            let to: String = sources.ratings
            var failed = false
            if trakt.connected {
                do { try await trakt.rate(title, stars: stars) } catch { failed = true }
            }
            if to == TrackingSources.simkl && simkl.connected {
                do { try await simkl.rate(title, stars: stars) } catch { failed = true }
            }
            if to == TrackingSources.mdblist && mdblist.connected {
                do { try await mdblist.rate(title, stars: stars) } catch { failed = true }
            }
            ratingsSending -= 1
            ratingChanges += 1
            if failed { showNotice("tracking_sync_failed") }
        }
    }

    /// Takes a title out of Continue Watching here and in Trakt's paused list.
    func removeFromContinue(_ titleId: String) {
        history.removeFromContinue(titleId)
        // Kept on the account, so another TV does not bring it back from a service's positions (389).
        let at = nowMs()
        Task { await importer.removedFromContinue(titleId, at) }
        guard trakt.connected && titleId.hasPrefix("tt") else { return }
        Task {
            do { try await trakt.removePlayback(titleId) } catch { showNotice("tracking_sync_failed") }
        }
    }

    /// Copies Trakt's watched marks and positions onto this device.
    @discardableResult
    func syncTrakt() async -> Bool {
        if !trakt.connected { return false }
        let profile: String? = profiles.activeId
        guard let found = try? await trakt.history() else { return false }
        if profiles.activeId != profile { return false }
        let days: Int = settings.continueDays
        let since: Int64 = nowMs() - Int64(days) * 86_400_000
        let progress: [WatchEntry] = days > 0 ? found.progress.filter { $0.updatedAt >= since } : found.progress
        // Trakt's positions are copied once first (390), so the account gets them before Continue Watching has them.
        await importer.positionsOnce(TrackingSources.trakt) { progress }
        importTracked(TrackingSources.trakt, TrackHistory(watched: found.watched, progress: progress))
        requestImport()
        await noteWatchedSeries(profile)
        try? await trakt.refreshName()
        await pullRatings()
        return true
    }

    /**
     * Every series with a watched episode is held against its aired episodes, so one seen to the end gets its mark on
     * the poster without its page being opened first. A few at a time; one that cannot be read is skipped.
     */
    private func noteWatchedSeries(_ profile: String?) async {
        let ids: [String] = Array(history.seriesWithWatchedEpisodes())
        if ids.isEmpty { return }
        let store: AddonStore = addons
        var start = 0
        while start < ids.count {
            let end: Int = min(start + Self.seriesCheckAtOnce, ids.count)
            let batch: [String] = Array(ids[start..<end])
            start = end
            await withTaskGroup(of: MetaDetail?.self) { group in
                for id in batch {
                    group.addTask { @MainActor in await store.meta("series", id) }
                }
                for await meta in group {
                    if let meta, profiles.activeId == profile { history.noteSeries(meta) }
                }
            }
        }
    }

    /**
     * Takes a service's watched marks onto this device, and its positions only when it is the profile's Watch Progress
     * source: Continue Watching follows one service at a time.
     */
    private func importTracked(_ service: String, _ found: TrackHistory, at: Int64 = nowMs()) {
        let taken: TrackHistory = sources.progress == service ? found : TrackHistory(watched: found.watched, progress: [])
        history.`import`(taken)
        // Simkl is not asked at every sync (396): "Last synced" tells when it last answered.
        if at > 0 { sources.markSynced(service, at: at) }
    }

    /// Copies MDBList's watched marks and positions onto this device.
    @discardableResult
    func syncMdblist() async -> Bool {
        if !mdblist.connected { return false }
        let profile: String? = profiles.activeId
        guard let found = try? await mdblist.history() else { return false }
        if profiles.activeId != profile { return false }
        await importer.positionsOnce(TrackingSources.mdblist) { found.progress }
        importTracked(TrackingSources.mdblist, found)
        requestImport()
        return true
    }

    /// Copies Simkl's watched marks onto this device; Simkl itself is asked when it is time to (396), or [atOnce].
    @discardableResult
    func syncSimkl(atOnce: Bool = false) async -> Bool {
        if !simkl.connected { return false }
        let profile: String? = profiles.activeId
        guard let found = try? await simkl.history(atOnce: atOnce) else { return false }
        if profiles.activeId != profile { return false }
        // Simkl's positions: copied once (390), and read at each sync only when Simkl is the source.
        await importer.positionsOnce(TrackingSources.simkl) { try await self.simkl.playback() }
        if profiles.activeId != profile { return false }
        var positions: [WatchEntry] = []
        if sources.progress == TrackingSources.simkl { positions = (try? await simkl.playback()) ?? [] }
        importTracked(TrackingSources.simkl, TrackHistory(watched: found.watched, progress: positions), at: simkl.lookedAt)
        requestImport()
        try? await simkl.refreshName()
        return true
    }

    /// Morivia's own history: fetched from the account again (a guest keeps it on this TV only).
    @discardableResult
    func syncMorivia() async -> Bool {
        if account.signedIn {
            sync.pull(force: true)
            try? await Task.sleep(for: .milliseconds(150))
            await until { !self.sync.syncing }
        }
        sources.markSynced(TrackingSources.morivia)
        return !sync.failed
    }

    /// Syncs one service by its key in [TrackingSources]; [atOnce] when the viewer pressed Sync now.
    @discardableResult
    func syncService(_ service: String, atOnce: Bool = false) async -> Bool {
        switch service {
        case TrackingSources.trakt: return await syncTrakt()
        case TrackingSources.simkl: return await syncSimkl(atOnce: atOnce)
        case TrackingSources.mdblist: return await syncMdblist()
        case TrackingSources.morivia: return await syncMorivia()
        default: return false
        }
    }

    /**
     * What Simkl and MDBList have marked watched that Trakt has not: films ("tt…") and episodes ("tt…:season:episode").
     * Titles without an IMDb id are left out, Trakt could not place them.
     */
    func missingOnTrakt() async throws -> Set<String> {
        let onTrakt: Set<String> = try await trakt.history().watched
        var elsewhere = Set<String>()
        if simkl.connected { elsewhere.formUnion(try await simkl.history().watched) }
        if mdblist.connected { elsewhere.formUnion(try await mdblist.history().watched) }
        elsewhere.formUnion(importedWatched().keys)
        return elsewhere.filter { $0.hasPrefix("tt") && !onTrakt.contains($0) }
    }

    /// Counts repeated plays in Trakt's history; removes nothing.
    func traktDuplicates() async throws -> TraktDuplicates { try await trakt.duplicates() }

    /// Watched marks handed to the TV as a file, used once by Copy history to Trakt. Apple TV has no folder the
    /// viewer can put such a file in, so there are none.
    private func importedWatched() -> [String: String] { [:] }

    /// Removes the given plays from Trakt's history and reads it back; returns how many went.
    func removeTraktRepeats(_ ids: [Int64]) async throws -> Int {
        let removed: Int = try await trakt.removePlays(ids)
        await syncTrakt()
        return removed
    }

    /// Adds [keys] to Trakt and reads Trakt's history back; returns the films and episodes Trakt took.
    func copyToTrakt(_ keys: Set<String>) async throws -> (films: Int, episodes: Int) {
        let added = try await trakt.addHistory(Array(keys), dates: importedWatched())
        await syncTrakt()
        return added
    }

    /// Picks where Continue Watching and resume positions come from, and fetches them at once.
    func changeProgressSource(_ service: String) {
        sources.changeProgress(service)
        Task { await syncService(service) }
    }

    /**
     * How much the profile has watched: on Morivia (this profile's marks) and on each connected service, read from the
     * service itself. A service that is not connected or cannot be read is missing from the answer.
     */
    func watchCounts(_ services: [String]) async -> [String: WatchCounts] {
        var counts: [String: WatchCounts] = [:]
        counts[TrackingSources.morivia] = WatchCounts.of(history.moriviaWatched())
        if services.contains(TrackingSources.trakt) && trakt.connected {
            if let found = try? await trakt.history() { counts[TrackingSources.trakt] = WatchCounts.of(found.watched) }
        }
        // Leaving the page cancels the read: that is no failure and must not go on to the next service.
        if Task.isCancelled { return counts }
        if services.contains(TrackingSources.simkl) && simkl.connected {
            if let found = try? await simkl.history() { counts[TrackingSources.simkl] = WatchCounts.of(found.watched) }
        }
        if Task.isCancelled { return counts }
        if services.contains(TrackingSources.mdblist) && mdblist.connected {
            if let found = try? await mdblist.history() { counts[TrackingSources.mdblist] = WatchCounts.of(found.watched) }
        }
        return counts
    }

    /// Where "More like this" is read from, as the title page and the end of a video ask for it.
    var similarSource: String {
        // TMDB needs its key and Simkl its sign-in; without them Trakt's public list stands in.
        switch sources.similar {
        case TrackingSources.tmdb: return tmdb.connected ? ProfileSettings.similarTmdb : ProfileSettings.similarTrakt
        case TrackingSources.simkl: return simkl.connected ? ProfileSettings.similarSimkl : ProfileSettings.similarTrakt
        default: return ProfileSettings.similarTrakt
        }
    }

    /// A quick look for scores given on other devices, at most every two minutes.
    func refreshRatings() {
        if !trakt.connected || nowMs() - ratingsAt < 2 * 60_000 { return }
        ratingsAt = nowMs()
        Task { await pullRatings() }
    }

    /**
     * Scores live in Trakt, so every TV shows the same ones. Scores given on this TV that Trakt does not have yet are
     * sent up once per profile first.
     */
    private func pullRatings() async {
        if !trakt.connected { return }
        guard let profile = profiles.activeId else { return }
        if ratingsSending > 0 { return }
        let before: Int = ratingChanges
        guard var scores = try? await trakt.myRatings() else { return }
        let prefs: Prefs = Prefs.named("morivia_sync")
        let sentKey = "ratings_sent_\(profile)"
        if !prefs.bool(sentKey) {
            var missing: [String: Int] = [:]
            for (id, stars) in history.allRatings() where id.hasPrefix("tt") && scores[id] == nil { missing[id] = stars }
            if !missing.isEmpty {
                do { try await trakt.rateAll(missing) } catch { return }
            }
            prefs.put(sentKey, true)
            for (id, stars) in missing { scores[id] = stars }
        }
        ratingsAt = nowMs()
        // A score given here while Trakt was being read wins; the next look picks it up.
        if profiles.activeId != profile || ratingChanges != before || ratingsSending > 0 { return }
        for (id, stars) in history.allRatings() where !id.hasPrefix("tt") { scores[id] = stars }
        history.replaceRatings(profile, scores)
    }

    /// Tells the connected tracking accounts what is playing and how far it has come: action is "start", "pause" or
    /// "stop". Live channels and short clips are not reported.
    func reportPlayback(_ action: String, _ request: PlayRequest, positionMs: Int64, lengthMs: Int64, live: Bool = false) {
        guard let meta = request.meta else { return }
        if lengthMs < PlayerEngine.clipBelowMs || live { return }
        // A file from one of the viewer's media servers tells that server too.
        if let item = ServerFiles.shared.item(request.stream) {
            media.report(item, action, positionMs: positionMs, durationMs: lengthMs)
        }
        let percent: Float = Float(positionMs) * 100 / Float(lengthMs)
        simkl.scrobble(action, meta: meta, video: request.video, positionMs: positionMs, lengthMs: lengthMs)
        trakt.scrobble(action, meta: meta, video: request.video, percent: percent)
        if action == "stop" && percent >= 80 { mdblist.finished(meta, video: request.video) }
    }

    /**
     * Next Up and Continue Watching stay current while the app stays open: every hour the tracking services are read again,
     * so newly aired episodes and plays on other devices show up. Skipped while something plays.
     */
    func refreshHourly() {
        hourlyTask?.cancel()
        let profile: String? = profiles.activeId
        // Simkl is asked only for someone who uses the TV (396): not again until the remote was used.
        var simklAt = Uptime.ms
        hourlyTask = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(for: Self.hourly)
                guard let self, !Task.isCancelled, self.profiles.activeId == profile else { return }
                if self.playing != nil { continue }
                await self.syncTrakt()
                if ShowcaseClock.shared.pressedAt > simklAt {
                    simklAt = Uptime.ms
                    await self.syncSimkl()
                }
                await self.syncMdblist()
                // The hours counted on other devices are read again too (395).
                if let profile { await self.importer.open(profile) }
                self.requestImport()
                self.sync.pull()
            }
        }
    }

    /// Copies the watched marks and positions from one of the viewer's media servers onto this device.
    func importMediaHistory(_ server: MediaServer) async -> Bool {
        let profile = profiles.activeId
        guard let found = try? await media.history(server), profiles.activeId == profile else { return false }
        history.`import`(found)
        return true
    }

    // MARK: The import from the services

    /**
     * Asks for one import run (389): it waits on its own until Home is settled, so the caller (a sync, the hourly round)
     * goes on at once. Asked again while one waits or runs, it runs once more after it, not more.
     */
    func requestImport() {
        if importTask != nil {
            importAgain = true
            return
        }
        guard let profile = profiles.activeId else { return }
        importTask = Task {
            repeat {
                importAgain = false
                await homeSettled()
                if profiles.activeId != profile { break }
                await bringIn()
            } while importAgain
            importTask = nil
        }
    }

    /// Every connected service in one run and a fixed order (Trakt, Simkl, MDBList), as the Library has a limit. Read only
    /// from the services; nothing is ever sent to them.
    private func bringIn() async {
        var reads: [(String, @MainActor () async throws -> ServiceLibrary)] = []
        if trakt.connected { reads.append((TrackingSources.trakt, { try await self.trakt.libraryTitles() })) }
        if simkl.connected { reads.append((TrackingSources.simkl, { try await self.simkl.libraryTitles() })) }
        if mdblist.connected { reads.append((TrackingSources.mdblist, { try await self.mdblist.libraryTitles() })) }
        await importer.libraries(reads)
        await countHours()
    }

    /// The start of Hours watched for each connected service and Morivia's own history, once each; then lengths.
    private func countHours() async {
        var readers: [(String, @MainActor () async throws -> [String: Int?])] = []
        if trakt.connected { readers.append((HoursTally.trakt, { try await self.trakt.watchedMinutes() })) }
        if simkl.connected { readers.append((HoursTally.simkl, { try await self.simkl.watchedMinutes() })) }
        if mdblist.connected { readers.append((HoursTally.mdblist, { try await self.mdblist.watchedMinutes() })) }
        // With an account, Morivia's own history is counted once the account has brought it to this TV.
        if !account.signedIn || (sync.lastSynced > 0 && !sync.syncing) {
            readers.append((HoursTally.morivia, { Dictionary(uniqueKeysWithValues: self.history.moriviaWatched().map { ($0, nil) }) }))
        }
        await importer.hours(readers)
        refreshNumbers()
    }

    /**
     * Waits until Home itself is on screen (past the loading screen, the fade and a profile's first-time pages) and the
     * remote has rested a few seconds, so the import's work never meets the way into Home (389).
     */
    private func homeSettled() async {
        await until {
            self.screen == .main && self.experience.mode != nil && !self.experience.askOnce && self.playing == nil
                && RootFade.shared.mainStill
        }
        try? await Task.sleep(for: Self.importAfterHome)
        await quiet(Self.importQuietMs, atMost: Self.importQuietMaxMs)
    }

    // MARK: The profile's numbers

    /// Where a profile's numbers are kept; -1 for one that was never counted.
    func numbersSet(_ id: String) -> Prefs { Prefs.named("morivia_numbers_\(id)") }

    func readTotals(_ id: String) -> ProfileTotals {
        let set = numbersSet(id)
        func number(_ key: String) -> Int? { set.int(key, -1) >= 0 ? set.int(key) : nil }
        return ProfileTotals(addons: number("addons"), plugins: number("plugins"), library: number("library"),
                             progress: number("progress"), hours: number("hours"))
    }

    /// Counts the open profile's numbers again, a moment after the last change.
    func refreshNumbers() {
        guard let id = profiles.activeId else { return }
        totalsTask?.cancel()
        totalsTask = Task {
            try? await Task.sleep(for: Self.totalsAfter)
            // Looked at now, not before the wait: the lists here are this profile's and no longer the one left's (395).
            if Task.isCancelled || profiles.activeId != id || history.loadedProfile != id { return }
            // With an account each list counts only once it was taken from there.
            let come = account.signedIn ? sync.listsCome(id) : .all
            if !come.any { return }
            let now = ProfileTotals(addons: addons.addons.count, plugins: plugins.repositories.count, library: history.library.count,
                                    progress: history.continueWatching().count, hours: importer.hoursFor(id))
            let totals = profileTotals.after(now, come)
            if totals == profileTotals { return }
            profileTotals = totals
            numbersSet(id).edit { e in
                for (key, number) in [("addons", totals.addons), ("plugins", totals.plugins), ("library", totals.library),
                                      ("progress", totals.progress), ("hours", totals.hours)] {
                    e.put(key, number ?? -1)
                }
            }
        }
    }

    private static let hourly: Duration = .seconds(3600)
    private static let seriesCheckAtOnce = 4
    private static let relatedKept = 60
    private static let totalsAfter: Duration = .milliseconds(300)
    private static let importAfterHome: Duration = .seconds(3)
    private static let importQuietMs: Int64 = 3_000
    private static let importQuietMaxMs: Int64 = 60_000
}
