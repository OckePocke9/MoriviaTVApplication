import Foundation
import Observation

/// The title page's content: the add-on's details, then what TMDB adds. The port of `DetailModel` and `Trail`.
@MainActor @Observable
final class DetailModel {
    private(set) var item: MetaPreview?
    private(set) var meta: MetaDetail?
    /// What TMDB adds (people, companies, related titles), or nil without a TMDB key.
    private(set) var extras: TitleExtras?
    private(set) var loading = false
    /// Counts the pages opened, so each visit keeps its own place.
    private(set) var visit = 0

    @ObservationIgnored private let addons: AddonStore
    @ObservationIgnored private let tmdb: TmdbStore
    @ObservationIgnored private var task: Task<Void, Never>?
    @ObservationIgnored private var seasonTask: Task<Void, Never>?
    @ObservationIgnored private var steps: [MetaPreview] = []
    @ObservationIgnored private var visits = 0

    private struct Page {
        var meta: MetaDetail
        var extras: TitleExtras?
        var revision: Int
        var seasons: Set<Int> = []
    }

    @ObservationIgnored private var cache: [String: Page] = [:]
    @ObservationIgnored private var cacheOrder: [String] = []

    init(addons: AddonStore, tmdb: TmdbStore) {
        self.addons = addons
        self.tmdb = tmdb
    }

    private func key(_ title: MetaPreview) -> String { "\(title.type)/\(title.id)" }

    private func remember(_ key: String, _ page: Page) {
        cache[key] = page
        cacheOrder.removeAll { $0 == key }
        cacheOrder.append(key)
        if cacheOrder.count > 30 { cache[cacheOrder.removeFirst()] = nil }
    }

    // MARK: The trail of pages

    /// Opens a title's page; Back returns to the page it was opened from.
    func openTitle(_ title: MetaPreview) {
        if let item { steps.append(item) } else { steps.removeAll() }
        visits += 1
        visit = visits
        open(title)
    }

    func back() {
        visits += 1
        visit = visits
        if let previous = steps.popLast() { open(previous) } else { close() }
    }

    func clear() {
        steps.removeAll()
        close()
    }

    // MARK: Loading

    private func open(_ title: MetaPreview) {
        task?.cancel()
        seasonTask?.cancel()
        item = title
        let known = cache[key(title)].flatMap { $0.revision == tmdb.revision ? $0 : nil }
        meta = known?.meta ?? MetaDetail.from(title)
        extras = known?.extras
        if known != nil {
            loading = false
            return
        }
        loading = true
        task = Task { [self] in
            var wanted = title
            // TMDB's own titles go by their IMDb id, which add-ons understand.
            if wanted.id.hasPrefix("tmdb:"), let imdb = await tmdb.imdbId(wanted.type, wanted.id) {
                wanted.id = imdb
                item = wanted
                meta = MetaDetail.from(wanted)
            }
            let revision = tmdb.revision
            // A source that fails leaves the card's own details on the page, never a page that loads for ever.
            let full = await addons.meta(wanted.type, wanted.id)
            guard !Task.isCancelled else { return }
            if let full { meta = full }
            let added = await tmdb.enrich(full ?? MetaDetail.from(wanted))
            guard !Task.isCancelled else { return }
            if let added {
                meta = added.0
                extras = added.1
            }
            if let shown = meta, full != nil || added != nil { remember(key(wanted), Page(meta: shown, extras: extras, revision: revision)) }
            loading = false
        }
    }

    /// Adds TMDB's episode names, descriptions and pictures to the season being looked at.
    func loadSeason(_ season: Int) {
        guard let title = item, let more = extras, var page = cache[key(title)], title.type != "movie",
              tmdb.uses(.episodes), !page.seasons.contains(season) else { return }
        page.seasons.insert(season)
        cache[key(title)] = page
        seasonTask?.cancel()
        seasonTask = Task { [self] in
            let episodes = await tmdb.season(more.tmdbId, season)
            guard !Task.isCancelled else {
                cache[key(title)]?.seasons.remove(season)
                return
            }
            if episodes.isEmpty {
                cache[key(title)]?.seasons.remove(season)
                return
            }
            guard var current = meta, item?.id == title.id else { return }
            current.videos = current.videos.map { v in
                guard v.season == season, let number = v.episode, let e = episodes[number] else { return v }
                var updated = v
                updated.title = e.name ?? v.title
                updated.overview = e.overview ?? v.overview
                updated.thumbnail = e.still ?? v.thumbnail
                updated.released = v.released ?? e.released
                updated.rating = v.rating ?? (e.vote > 0 ? e.vote : nil)
                return updated
            }
            meta = current
            cache[key(title)]?.meta = current
        }
    }

    private func close() {
        task?.cancel()
        seasonTask?.cancel()
        item = nil
        meta = nil
        extras = nil
        loading = false
    }
}
