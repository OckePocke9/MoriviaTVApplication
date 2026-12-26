import Foundation
import Observation

/// The parts of a title page that TMDB can fill in, each of them switchable.
enum TmdbPart: String, CaseIterable {
    case artwork = "Artwork", basics = "Basics", details = "Details", credits = "Credits", companies = "Companies",
         episodes = "Episodes", seasonPosters = "SeasonPosters", trailers = "Trailers", similar = "Similar", collection = "Collection"
}

/// A person in a title's cast or crew. [job] is set for crew; actors have a [character].
struct CreditPerson: Identifiable, Hashable {
    let id: Int
    let name: String
    let character: String?
    let job: String?
    let photo: String?
}

/// A production company or a television network.
struct TmdbCompany: Identifiable, Hashable {
    let id: Int
    let name: String
    let logo: String?
    let network: Bool
}

/// What TMDB adds to a title beyond what the add-on said.
struct TitleExtras: Equatable {
    let tmdbId: Int
    let people: [CreditPerson]
    let companies: [TmdbCompany]
    let similar: [MetaPreview]
    let collectionName: String?
    let collection: [MetaPreview]
    let seasonPosters: [Int: String]
}

/// One episode as TMDB knows it.
struct TmdbEpisode {
    let name: String?
    let overview: String?
    let still: String?
    let released: String?
    let runtime: Int
    let vote: Double
}

/// A person's page: photo, biography and the titles they worked on.
struct TmdbPersonPage {
    let name: String
    let photo: String?
    let biography: String?
    let born: String?
    let birthplace: String?
    let titles: [MetaPreview]
}

/// The viewer's own TMDB key and what this profile wants from TMDB.
@MainActor @Observable
final class TmdbStore {
    @ObservationIgnored private var prefs: Prefs?
    @ObservationIgnored private var profileId: String?
    private var key: String?
    /// "" follows the app's language.
    private(set) var language = ""
    private var off: Set<String> = []
    /// Whether title pages take anything from TMDB at all; each part has its own switch as well.
    private(set) var enriching = true
    /// Goes up whenever a change would give a title page other content.
    private(set) var revision = 0

    var connected: Bool { key != nil }
    /// The key in use, for the account copy on morivia.app; nil when none.
    var apiKey: String? { key }

    func loadFor(_ profileId: String) {
        let p = Prefs.named("morivia_tmdb_\(profileId)")
        self.profileId = profileId
        prefs = p
        key = p.string("key")
        readChoices()
    }

    /// The choices again, after the account's came to this TV (395).
    func readChoices() {
        language = prefs?.string("language") ?? ""
        off = prefs?.stringSet("off") ?? []
        enriching = prefs?.bool("enriching", true) ?? true
        revision += 1
    }

    func deleteFor(_ profileId: String) { Prefs.named("morivia_tmdb_\(profileId)").clear() }

    func uses(_ part: TmdbPart) -> Bool { enriching && !off.contains(part.rawValue) }
    /// The part's own switch, whatever the main switch says.
    func partOn(_ part: TmdbPart) -> Bool { !off.contains(part.rawValue) }

    func changeEnriching(_ on: Bool) { enriching = on; prefs?.put("enriching", on); revision += 1 }

    func change(_ part: TmdbPart, _ on: Bool) {
        if on { off.remove(part.rawValue) } else { off.insert(part.rawValue) }
        prefs?.put("off", off)
        revision += 1
    }

    func changeLanguage(_ value: String) { language = value; prefs?.put("language", value); revision += 1 }

    /// Saves the key when TMDB accepts it. False means TMDB refused it; no connection throws, and so does another profile
    /// coming into use while TMDB is asked: the key is never kept in that one (397).
    func connect(_ entered: String) async throws -> Bool {
        let wanted = entered.trimmed
        let owner = profileId
        let (url, headers) = request(wanted, "authentication", [])
        let code = try await MoriviaHttp.send("GET", url, headers: headers).code
        if code == 401 { return false }
        guard (200..<300).contains(code) else { throw HttpError(code: code, message: "TMDB \(code)") }
        if owner != profileId { throw CancellationError() }
        key = wanted
        prefs?.put("key", wanted)
        revision += 1
        return true
    }

    func disconnect() { key = nil; prefs?.remove("key"); revision += 1 }

    // MARK: Requests

    private var locale: String {
        if !language.isEmpty { return language }
        // "Same as the app": the app follows the TV's language.
        let device = Strings.locale
        let short = device.language.languageCode?.identifier ?? "en"
        var region = device.region?.identifier ?? Locale.current.region?.identifier ?? ""
        if region == "419" { region = "MX" }
        return region.isEmpty ? short : "\(short)-\(region)"
    }

    private func request(_ secret: String, _ path: String, _ params: [(String, String)]) -> (String, [String: String]) {
        var items = params.map { URLQueryItem(name: $0.0, value: $0.1) }
        // A short key goes in the address; the long "read access token" goes in a header.
        let token = secret.count > 40
        if !token { items.append(URLQueryItem(name: "api_key", value: secret)) }
        var c = URLComponents(string: "\(Self.api)/\(path)")!
        c.queryItems = items
        // URLComponents leaves + as is; TMDB reads it as a space.
        c.percentEncodedQuery = c.percentEncodedQuery?.replacingOccurrences(of: "+", with: "%2B")
        return (c.url!.absoluteString, token ? ["Authorization": "Bearer \(secret)"] : [:])
    }

    private func get(_ path: String, _ params: [(String, String)] = [], language: String? = nil) async -> JSONObject? {
        guard let secret = key else { return nil }
        let (url, headers) = request(secret, path, params + [("language", language ?? locale)])
        guard let answer = try? await MoriviaHttp.send("GET", url, headers: headers), (200..<300).contains(answer.code) else { return nil }
        return parseObject(answer.text)
    }

    private func kind(_ type: String) -> String { type == "movie" ? "movie" : "tv" }

    /// The TMDB number behind an add-on's id ("tt…" or "tmdb:…").
    private func tmdbId(_ type: String, _ id: String) async -> Int? {
        if id.hasPrefix("tmdb:") { return Int(id.removingPrefix("tmdb:").substringBefore(":")) }
        guard id.hasPrefix("tt") else { return nil }
        guard let found = await get("find/\(id)", [("external_source", "imdb_id")]) else { return nil }
        let first = found.objects(type == "movie" ? "movie_results" : "tv_results").first
        return first?.int("id").flatMap { $0 > 0 ? $0 : nil }
    }

    /// The IMDb id add-ons know a TMDB title by.
    func imdbId(_ type: String, _ id: String) async -> String? {
        guard let number = Int(id.removingPrefix("tmdb:")) else { return nil }
        guard let imdb = await get("\(kind(type))/\(number)/external_ids")?.text("imdb_id"), imdb.hasPrefix("tt") else { return nil }
        return imdb
    }

    // MARK: Title pages

    /// Fills a title page in from TMDB, following the switches. Nil when TMDB does not know the title.
    func enrich(_ meta: MetaDetail) async -> (MetaDetail, TitleExtras)? {
        guard connected, enriching, meta.type == "movie" || meta.type == "series" else { return nil }
        guard let number = await tmdbId(meta.type, meta.id) else { return nil }
        let movie = meta.type == "movie"
        let short = locale.substringBefore("-")
        let append = movie ? "credits,videos,images,recommendations,release_dates" : "aggregate_credits,videos,images,recommendations,content_ratings"
        let languages = [short, "en", "null"].distinct { $0 }.joined(separator: ",")
        guard let o = await get("\(kind(meta.type))/\(number)", [("append_to_response", append), ("include_image_language", languages),
                                                                  ("include_video_language", languages)]) else { return nil }
        var m = meta
        if uses(.artwork) {
            let logos = o.obj("images")?.objects("logos") ?? []
            let logo = logos.first { $0.text("iso_639_1") == short } ?? logos.first { $0.text("iso_639_1") == "en" }
            m.background = image(o.text("backdrop_path"), "w1280") ?? m.background
            m.poster = image(o.text("poster_path"), "w500") ?? m.poster
            m.logo = image(logo?.text("file_path"), "w500") ?? m.logo
        }
        if uses(.basics) {
            m.name = o.text(movie ? "title" : "name") ?? m.name
            m.description = o.text("overview") ?? m.description
        }
        if uses(.details) {
            let minutes = o.int("runtime") ?? 0
            let date = o.text(movie ? "release_date" : "first_air_date")
            if movie && minutes > 0 { m.runtime = "\(minutes) min" }
            let genres = o.objects("genres").compactMap { $0.text("name") }
            if !genres.isEmpty { m.genres = genres }
            if !movie { m.status = o.text("status") ?? m.status }
            m.releaseInfo = m.releaseInfo ?? date.map { String($0.prefix(4)) }
            let countries = o.objects("production_countries").compactMap { $0.text("name") }.joined(separator: ", ")
            if !countries.isEmpty { m.country = countries }
            m.ageRating = ageRating(o, movie) ?? m.ageRating
        }
        if uses(.trailers) {
            let videos = (o.obj("videos")?.objects("results") ?? [])
                .filter { $0.text("site") == "YouTube" && $0.text("type") == "Trailer" }
                .sorted { (a: JSONObject, b: JSONObject) -> Bool in
                    let ia: Int = a.text("iso_639_1") == short ? 0 : 1
                    let ib: Int = b.text("iso_639_1") == short ? 0 : 1
                    return ia < ib
                }
                .compactMap { $0.text("key") }
            if !videos.isEmpty { m.trailers = videos }
        }
        let people = uses(.credits) ? self.people(o, movie) : []
        var companies: [TmdbCompany] = []
        if uses(.companies) {
            companies = o.objects("networks").compactMap { company($0, network: true) }
                + Array(o.objects("production_companies").compactMap { company($0, network: false) }.distinct { $0.id }.prefix(8))
        }
        let similar = uses(.similar) ? (o.obj("recommendations")?.objects("results") ?? []).compactMap { preview($0, meta.type) }.distinct { $0.id } : []
        var collectionName: String?
        var collection: [MetaPreview] = []
        if let belongs = o.obj("belongs_to_collection"), uses(.collection), let c = await get("collection/\(belongs.int("id") ?? 0)") {
            collectionName = c.text("name")
            collection = c.objects("parts").sorted { ($0.text("release_date") ?? "9999") < ($1.text("release_date") ?? "9999") }
                .compactMap { preview($0, "movie") }.distinct { $0.id }
        }
        var posters: [Int: String] = [:]
        if !movie && uses(.seasonPosters) {
            for s in o.objects("seasons") { if let p = image(s.text("poster_path"), "w342") { posters[s.int("season_number") ?? 0] = p } }
        }
        // The page names TMDB beside the add-on that gave the title.
        m.source = [m.source, "TMDB"].filter { !$0.trimmed.isEmpty }.distinct { $0 }.joined(separator: " · ")
        return (m, TitleExtras(tmdbId: number, people: people, companies: companies, similar: similar,
                               collectionName: collectionName, collection: collection, seasonPosters: posters))
    }

    private func ageRating(_ o: JSONObject, _ movie: Bool) -> String? {
        let home = Locale.current.region?.identifier ?? "US"
        let list = o.obj(movie ? "release_dates" : "content_ratings")?.objects("results") ?? []
        func of(_ country: String) -> String? {
            guard let entry = list.first(where: { $0.text("iso_3166_1") == country }) else { return nil }
            return movie ? entry.objects("release_dates").lazy.compactMap { $0.text("certification") }.first : entry.text("rating")
        }
        return of(home) ?? of("US")
    }

    private func people(_ o: JSONObject, _ movie: Bool) -> [CreditPerson] {
        let credits = o.obj(movie ? "credits" : "aggregate_credits")
        let creators = o.objects("created_by").compactMap { person($0, nil, "Creator") }
        let crew = (credits?.objects("crew") ?? []).compactMap { c -> CreditPerson? in
            let jobs = movie ? [c.text("job")].compactMap { $0 } : c.objects("jobs").compactMap { $0.text("job") }
            let job = jobs.first { $0 == "Director" } ?? jobs.first { $0 == "Writer" || $0 == "Screenplay" }
            // A series lists every episode director; only films name their directors here.
            guard let job, movie || job != "Director" else { return nil }
            return person(c, nil, job == "Director" ? "Director" : "Writer")
        }.sorted { a, b in a.job == "Director" && b.job != "Director" }.prefix(6)
        let cast = (credits?.objects("cast") ?? []).prefix(20).compactMap { c in
            person(c, c.text("character") ?? c.objects("roles").first?.text("character"), nil)
        }
        // Who made it leads, then the actors; writers come after them so the actors are seen first.
        let directors = crew.filter { $0.job == "Director" }, writers = crew.filter { $0.job != "Director" }
        return (creators + directors + cast + writers).distinct { "\($0.id)|\($0.job == nil)" }
    }

    private func person(_ o: JSONObject, _ character: String?, _ job: String?) -> CreditPerson? {
        guard let name = o.text("name"), let id = o.int("id"), id > 0 else { return nil }
        return CreditPerson(id: id, name: name, character: character, job: job, photo: image(o.text("profile_path"), "w185"))
    }

    private func company(_ o: JSONObject, network: Bool) -> TmdbCompany? {
        guard let name = o.text("name") else { return nil }
        return TmdbCompany(id: o.int("id") ?? 0, name: name, logo: image(o.text("logo_path"), "w300"), network: network)
    }

    /// The episodes of one season, by episode number.
    func season(_ series: Int, _ season: Int) async -> [Int: TmdbEpisode] {
        guard let o = await get("tv/\(series)/season/\(season)") else { return [:] }
        var out: [Int: TmdbEpisode] = [:]
        for e in o.objects("episodes") {
            out[e.int("episode_number") ?? 0] = TmdbEpisode(name: e.text("name"), overview: e.text("overview"),
                                                           still: image(e.text("still_path"), "w300"), released: e.text("air_date"),
                                                           runtime: e.int("runtime") ?? 0, vote: e.double("vote_average") ?? 0)
        }
        return out
    }

    // MARK: People, companies, search

    func personPage(_ id: Int) async -> TmdbPersonPage? {
        guard let o = await get("person/\(id)", [("append_to_response", "combined_credits")]) else { return nil }
        var biography = o.text("biography")
        if biography == nil { biography = await get("person/\(id)", language: "en-US")?.text("biography") }
        let credits = o.obj("combined_credits")
        // Talk and news shows would crowd out the real work.
        let acting = (credits?.objects("cast") ?? []).filter { c in
            !((c.arr("genre_ids") as? [NSNumber]) ?? []).contains { $0.intValue == 10767 || $0.intValue == 10763 }
        }
        let making = (credits?.objects("crew") ?? []).filter { ["Director", "Writer", "Screenplay", "Creator"].contains($0.text("job") ?? "") }
        let titles = (acting + making).filter { $0.text("poster_path") != nil }
            .sorted { ($0.int("vote_count") ?? 0) > ($1.int("vote_count") ?? 0) }
            .compactMap { preview($0, $0.text("media_type") == "tv" ? "series" : "movie") }
            .distinct { $0.id + $0.type }
        return TmdbPersonPage(name: o.text("name") ?? "", photo: image(o.text("profile_path"), "h632"), biography: biography,
                              born: o.text("birthday"), birthplace: o.text("place_of_birth"), titles: titles)
    }

    /// Titles and people for a search word. People have the type [person].
    func search(_ query: String) async -> [MetaPreview] { await searchKnown(query).map { $0.0 } }

    /// The search, each title with how many people voted on it at TMDB (0 for people), a measure of how well known it is.
    func searchKnown(_ query: String) async -> [(MetaPreview, Int)] {
        guard let o = await get("search/multi", [("query", query), ("include_adult", "false")]) else { return [] }
        return o.objects("results").compactMap { r in
            let votes = r.int("vote_count") ?? 0
            switch r.text("media_type") {
            case "movie": return preview(r, "movie").map { ($0, votes) }
            case "tv": return preview(r, "series").map { ($0, votes) }
            case "person":
                guard let photo = image(r.text("profile_path"), "w342"), let name = r.text("name") else { return nil }
                return (MetaPreview(id: "tmdbperson:\(r.int("id") ?? 0)", type: Self.person, name: name, poster: photo), 0)
            default: return nil
            }
        }
    }

    /// The people whose names match [query], in TMDB's order.
    func searchPeople(_ query: String) async -> [MetaPreview] {
        var found: [MetaPreview] = []
        for page in 1...Self.peoplePages {
            guard let o = await get("search/person", [("query", query), ("include_adult", "false"), ("page", String(page))]) else { continue }
            found += o.objects("results").compactMap { r in
                guard let name = r.text("name") else { return nil }
                return MetaPreview(id: "tmdbperson:\(r.int("id") ?? 0)", type: Self.person, name: name, poster: image(r.text("profile_path"), "w342"))
            }
        }
        return found
    }

    /// How many pages of people a search reads.
    private static let peoplePages = 2

    // MARK: Lists for Discover, Collections and company pages

    /// TMDB's lists shown as if they were an add-on's catalogs.
    var source: Addon {
        let tag = Strings.chosen
        if let built, built.0 == tag { return built.1 }
        let made = buildSource()
        built = (tag, made)
        return made
    }

    @ObservationIgnored private var built: (String, Addon)?

    private func buildSource() -> Addon {
        let year = Calendar.current.component(.year, from: Date())
        let catalogs = ["movie", "series"].flatMap { type -> [AddonCatalog] in
            let genres = (type == "movie" ? Self.movieGenres : Self.tvGenres).map { $0.0 }
            let lists = Self.lists.map { (id, nameKey) -> AddonCatalog in
                var extras = [CatalogExtra(name: "skip", required: false, options: [])]
                if id != "trending" {
                    extras.append(CatalogExtra(name: "genre", required: false, options: genres))
                    extras.append(CatalogExtra(name: "year", required: false, options: (1950...year).reversed().map(String.init)))
                }
                return AddonCatalog(type: type, id: id, name: L(nameKey), extras: extras)
            }
            // What a streaming service carries in this country, from TMDB's own data.
            let services = Self.services.map { (provider, name) in
                AddonCatalog(type: type, id: "provider_\(provider)", name: name,
                             extras: [CatalogExtra(name: "skip", required: false, options: []), CatalogExtra(name: "genre", required: false, options: genres)])
            }
            return lists + services
        }
        return Addon(manifestUrl: "\(Self.sourceId)/manifest.json", id: Self.sourceId, version: "1", name: "TMDB", description: "", logo: nil,
                     types: ["movie", "series"], idPrefixes: nil, resources: [], catalogs: catalogs, rawManifest: "")
    }

    /// One page of a list. "skip" counts titles already shown; TMDB gives twenty at a time.
    func titles(_ type: String, _ list: String, _ extras: [(String, String)]) async throws -> [MetaPreview] {
        let extra = Dictionary(extras, uniquingKeysWith: { _, b in b })
        let kind = kind(type)
        let page = ((Int(extra["skip"] ?? "") ?? 0) + Self.page / 2) / Self.page + 1
        var params: [(String, String)] = [("page", String(page))]
        let path: String
        if list == "trending" {
            path = "trending/\(kind)/week"
        } else {
            let dated = kind == "movie" ? "primary_release_date" : "first_air_date"
            params.append(("include_adult", "false"))
            let sort: String
            switch list {
            case "top_rated": sort = "vote_average.desc"
            case "recent": sort = "\(dated).desc"
            case "most_voted": sort = "vote_count.desc"
            default: sort = "popularity.desc"
            }
            params.append(("sort_by", sort))
            if list == "top_rated" { params.append(("vote_count.gte", "300")) }
            if list.hasPrefix("provider_") {
                params.append(("with_watch_providers", list.removingPrefix("provider_")))
                params.append(("watch_region", region()))
                params.append(("with_watch_monetization_types", "flatrate"))
            }
            if list == "recent" {
                params.append(("\(dated).lte", todayString()))
                params.append(("vote_count.gte", "10"))
            }
            let genres = kind == "movie" ? Self.movieGenres : Self.tvGenres
            if let g = extra["genre"], let n = genres.first(where: { $0.0 == g })?.1 { params.append(("with_genres", String(n))) }
            if let y = extra["year"] { params.append((kind == "movie" ? "primary_release_year" : "first_air_date_year", y)) }
            if let c = extra["company"] { params.append(("with_companies", c)) }
            if let n = extra["network"] { params.append(("with_networks", n)) }
            path = "discover/\(kind)"
        }
        guard let o = await get(path, params) else { throw HttpError(code: 0, message: "TMDB") }
        return o.objects("results").compactMap { preview($0, type) }
    }

    private func preview(_ o: JSONObject, _ type: String) -> MetaPreview? {
        guard let id = o.int("id"), id > 0, let name = o.text("title") ?? o.text("name") else { return nil }
        let date = o.text("release_date") ?? o.text("first_air_date")
        let vote = o.double("vote_average") ?? 0
        return MetaPreview(id: "tmdb:\(id)", type: type, name: name, poster: image(o.text("poster_path"), "w342"),
                           background: image(o.text("backdrop_path"), "w1280"), description: o.text("overview"),
                           releaseInfo: date.map { String($0.prefix(4)) },
                           imdbRating: vote > 0 ? String(format: "%.1f", locale: Locale(identifier: "en_US_POSIX"), vote) : nil)
    }

    /// The country whose streaming catalogues are shown: the TV's own, or the United States.
    private func region() -> String {
        let r = Locale.current.region?.identifier ?? ""
        return r.count == 2 ? r : "US"
    }

    private func image(_ path: String?, _ size: String) -> String? { path.map { "https://image.tmdb.org/t/p/\(size)\($0)" } }

    static let sourceId = "morivia.tmdb"
    static let person = "person"
    static let keyPage = "themoviedb.org/settings/api"
    private static let api = "https://api.themoviedb.org/3"
    private static let page = 20

    /// Streaming services by their TMDB provider number; names are the services' own.
    private static let services = [
        ("8", "Netflix"), ("337", "Disney+"), ("9|119", "Prime Video"), ("350", "Apple TV+"), ("1899", "Max"),
        ("531", "Paramount+"), ("15", "Hulu"), ("1773", "SkyShowtime"), ("76", "Viaplay"),
    ]

    private static let lists = [
        ("trending", "tmdb_trending"), ("popular", "entity_popular"), ("top_rated", "entity_top"),
        ("recent", "tmdb_recent"), ("most_voted", "tmdb_most_voted"),
    ]

    /// Screen names for the genres; the English key is what TMDB is asked for.
    static let genreNames: [String: String] = [
        "Action": "genre_action", "Adventure": "genre_adventure", "Animation": "genre_animation", "Comedy": "genre_comedy",
        "Crime": "genre_crime", "Documentary": "genre_documentary", "Drama": "genre_drama", "Family": "genre_family",
        "Fantasy": "genre_fantasy", "History": "genre_history", "Horror": "genre_horror", "Music": "genre_music",
        "Mystery": "genre_mystery", "Romance": "genre_romance", "Science Fiction": "genre_science_fiction",
        "Thriller": "genre_thriller", "War": "genre_war", "Western": "genre_western", "Action & Adventure": "genre_action_adventure",
        "Kids": "genre_kids", "Reality": "genre_reality", "Sci-Fi & Fantasy": "genre_scifi_fantasy", "War & Politics": "genre_war_politics",
    ]

    private static let movieGenres: [(String, Int)] = [
        ("Action", 28), ("Adventure", 12), ("Animation", 16), ("Comedy", 35), ("Crime", 80), ("Documentary", 99),
        ("Drama", 18), ("Family", 10751), ("Fantasy", 14), ("History", 36), ("Horror", 27), ("Music", 10402),
        ("Mystery", 9648), ("Romance", 10749), ("Science Fiction", 878), ("Thriller", 53), ("War", 10752), ("Western", 37),
    ]

    private static let tvGenres: [(String, Int)] = [
        ("Action & Adventure", 10759), ("Animation", 16), ("Comedy", 35), ("Crime", 80), ("Documentary", 99),
        ("Drama", 18), ("Family", 10751), ("Kids", 10762), ("Mystery", 9648), ("Reality", 10764),
        ("Sci-Fi & Fantasy", 10765), ("War & Politics", 10768), ("Western", 37),
    ]
}
