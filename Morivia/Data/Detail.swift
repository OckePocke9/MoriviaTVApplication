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

    @ObservationIgnored private let addons: AddonStore
    @ObservationIgnored private let tmdb: TmdbStore
    @ObservationIgnored private let simkl: SimklStore
    @ObservationIgnored private var task: Task<Void, Never>?
    @ObservationIgnored private var seasonTask: Task<Void, Never>?
    @ObservationIgnored private var aheadTask: Task<Void, Never>?
    /// How long the remote rests on a title before its page is read ahead.
    private static let readAheadRest: Duration = .milliseconds(450)

    private struct Page {
        var meta: MetaDetail
        var extras: TitleExtras?
        var revision: Int
        var seasons: Set<Int> = []
    }

    @ObservationIgnored private var cache: [String: Page] = [:]
    @ObservationIgnored private var cacheOrder: [String] = []

    init(addons: AddonStore, tmdb: TmdbStore, simkl: SimklStore) {
        self.addons = addons
        self.tmdb = tmdb
        self.simkl = simkl
    }

    private func key(_ title: MetaPreview) -> String { "\(title.type)/\(title.id)" }

    private func remember(_ key: String, _ page: Page) {
        cache[key] = page
        cacheOrder.removeAll { $0 == key }
        cacheOrder.append(key)
        if cacheOrder.count > 30 { cache[cacheOrder.removeFirst()] = nil }
    }

    /// The page of [title] as it was last read, unless TMDB's settings have changed since.
    private func known(_ title: MetaPreview) -> Page? { cache[key(title)].flatMap { $0.revision == tmdb.revision ? $0 : nil } }

    /// TMDB's and Simkl's own titles go by their IMDb id, which add-ons understand; any other title as it is.
    private func byImdb(_ title: MetaPreview) async -> MetaPreview {
        var id: String?
        if title.id.hasPrefix("tmdb:") { id = await tmdb.imdbId(title.type, title.id) }
        else if title.id.hasPrefix("simkl:") { id = await simkl.imdbId(title.type, title.id) }
        guard let id else { return title }
        var wanted = title
        wanted.id = id
        return wanted
    }

    /// [next] with the picture and the logo the page opened with, where it had them.
    private static func keepLook(_ next: MetaDetail, picture: String?, logo: String?) -> MetaDetail {
        var kept = next
        kept.background = picture ?? next.background
        kept.logo = logo ?? next.logo
        return kept
    }

    // MARK: Loading

    func open(_ title: MetaPreview) {
        task?.cancel()
        seasonTask?.cancel()
        item = title
        let known = known(title)
        meta = known?.meta ?? MetaDetail.from(title)
        extras = known?.extras
        if let known {
            // A page read ahead for a TMDB or Simkl card goes by the IMDb id it found, as a page read here does.
            if known.meta.id != title.id {
                var wanted = title
                wanted.id = known.meta.id
                item = wanted
            }
            loading = false
            return
        }
        loading = true
        task = Task { [self] in
            let wanted = await byImdb(title)
            if Task.isCancelled { return }
            if wanted.id != title.id {
                item = wanted
                meta = MetaDetail.from(wanted)
            }
            let revision = tmdb.revision
            // A source that fails leaves the card's own details on the page, never a page that loads for ever.
            let full = await addons.meta(wanted.type, wanted.id)
            guard !Task.isCancelled else { return }
            // The picture and the logo the page opened with stay: a fuller answer fills in the facts without the page
            // changing its look after it has appeared.
            let picture = meta?.background, logo = meta?.logo
            if let full { meta = Self.keepLook(full, picture: picture, logo: logo) }
            let added = await tmdb.enrich(full ?? MetaDetail.from(wanted))
            guard !Task.isCancelled else { return }
            if let added {
                meta = Self.keepLook(added.0, picture: picture, logo: logo)
                extras = added.1
            }
            if let shown = meta, full != nil || added != nil { remember(key(wanted), Page(meta: shown, extras: extras, revision: revision)) }
            loading = false
        }
    }

    /**
     * Reads the full details of a title the viewer rests on (a card, the hero) ahead of time, so its page opens with
     * everything in place. It waits for the remote to rest a moment and is dropped when focus moves on. Nothing here asks
     * YouTube for anything.
     */
    func readAhead(_ title: MetaPreview, then: @escaping (MetaDetail) async -> Void = { _ in }) {
        aheadTask?.cancel()
        if title.type == TmdbStore.person || known(title) != nil { return }
        aheadTask = Task { [self] in
            try? await Task.sleep(for: Self.readAheadRest)
            if Task.isCancelled { return }
            let revision = tmdb.revision
            let wanted = await byImdb(title)
            if Task.isCancelled { return }
            let full = await addons.meta(wanted.type, wanted.id)
            if Task.isCancelled { return }
            let added = await tmdb.enrich(full ?? MetaDetail.from(wanted))
            guard !Task.isCancelled, let found = added?.0 ?? full else { return }
            // The page keeps the picture and logo it opens with (the card's), as it does when it reads them itself.
            let shown = Self.keepLook(found, picture: title.background, logo: title.logo)
            // The page opened meanwhile reads for itself; a fuller answer it has is not replaced.
            if item.map(key) != key(title) && cache[key(title)] == nil {
                remember(key(title), Page(meta: shown, extras: added?.1, revision: revision))
            }
            await then(shown)
        }
    }

    /// A title's full details as its page loads them, for the source list opened from the hero.
    func full(_ title: MetaPreview) async -> MetaDetail {
        if let page = cache[key(title)] { return page.meta }
        let wanted = await byImdb(title)
        return await addons.meta(wanted.type, wanted.id) ?? MetaDetail.from(wanted)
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
                updated.runtime = v.runtime ?? (e.runtime > 0 ? e.runtime : nil)
                return updated
            }
            meta = current
            cache[key(title)]?.meta = current
        }
    }

    func close() {
        task?.cancel()
        seasonTask?.cancel()
        item = nil
        meta = nil
        extras = nil
        loading = false
    }
}
