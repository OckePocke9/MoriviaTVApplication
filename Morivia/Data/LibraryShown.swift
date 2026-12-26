import Foundation

/// How a library's titles are sorted.
enum LibrarySort: String, CaseIterable {
    case added, name, nameBack, year, rating

    var labelKey: String {
        switch self {
        case .added: return "library_newest"
        case .name: return "library_name"
        case .nameBack: return "library_name_back"
        case .year: return "library_by_year"
        case .rating: return "library_by_rating"
        }
    }
}

/// Watched or not.
enum LibrarySeen: CaseIterable {
    case any, watched, unwatched

    var next: LibrarySeen {
        switch self {
        case .any: return .watched
        case .watched: return .unwatched
        case .unwatched: return .any
        }
    }

    var labelKey: String {
        switch self {
        case .any: return "library_any_watched"
        case .watched: return "watched_badge"
        case .unwatched: return "library_unwatched"
        }
    }
}

/// What the Library page is set to. Types, genres and years are ticked in lists; none ticked means all.
struct LibraryView: Equatable {
    var types: [String] = []
    var genres: [String] = []
    var years: [String] = []
    var sort: LibrarySort = .added
    var seen: LibrarySeen = .any

    /// The kinds of title the Type list offers.
    static let kinds = ["movie", "series"]

    /// Every kind is let through: none ticked, or all of them.
    static func allTypes(_ types: [String]) -> Bool { types.isEmpty || kinds.allSatisfy(types.contains) }

    /// The titles of the kinds ticked, in their own order.
    static func ofTypes(_ titles: [SavedTitle], _ types: [String]) -> [SavedTitle] {
        allTypes(types) ? titles : titles.filter { types.contains($0.title.type) }
    }

    /// The kinds of title there are.
    static func kinds(of titles: [SavedTitle]) -> [String] { kinds.filter { kind in titles.contains { $0.title.type == kind } } }

    /// The genres the titles of the ticked kinds have, A–Z.
    static func genres(of titles: [SavedTitle], _ types: [String]) -> [String] {
        ofTypes(titles, types).flatMap(\.title.genres).distinct(by: { $0 }).sorted()
    }

    /// The years the titles of the ticked kinds came out, newest first.
    static func years(of titles: [SavedTitle], _ types: [String]) -> [String] {
        ofTypes(titles, types).compactMap { Int($0.title.yearText) == nil ? nil : $0.title.yearText }.distinct(by: { $0 }).sorted(by: >)
    }

    /// Without the kinds, genres and years none of [titles] has.
    func pruned(for titles: [SavedTitle]) -> LibraryView {
        var kept = self
        let there = Set(titles.map(\.title.type))
        kept.types = types.filter(there.contains)
        let genres = Set(Self.genres(of: titles, kept.types)), years = Set(Self.years(of: titles, kept.types))
        kept.genres = self.genres.filter(genres.contains)
        kept.years = self.years.filter(years.contains)
        return kept
    }

    /**
     * [titles], as the library keeps them, filtered and sorted. A title with any one of the ticked genres and any one of the ticked
     * years is kept. Recently added goes by when each was saved; a service's list is newest first already ([dated] false), so
     * there it keeps the order.
     */
    func shown(_ titles: [SavedTitle], dated: Bool, watched: Set<String>) -> [MetaPreview] {
        let list = Self.ofTypes(titles, types)
            .filter { genres.isEmpty || $0.title.genres.contains(where: genres.contains) }
            .filter { saved in years.isEmpty || years.contains { saved.title.releaseInfo?.hasPrefix($0) == true } }
            .filter { seen == .any || watched.contains($0.title.id) == (seen == .watched) }
        let sorted: [SavedTitle]
        switch sort {
        case .added: sorted = dated ? list.ordered(falling: true) { $0.addedAt } : list
        case .name: sorted = list.ordered { $0.title.name.lowercased() }
        case .nameBack: sorted = list.ordered(falling: true) { $0.title.name.lowercased() }
        case .year: sorted = list.ordered(falling: true) { $0.title.yearText }
        case .rating: sorted = list.ordered(falling: true) { $0.title.imdbRating.flatMap(Double.init) ?? 0 }
        }
        return sorted.map(\.title)
    }
}

private extension MetaPreview {
    /// The first four signs of when it came out.
    var yearText: String { String((releaseInfo ?? "").prefix(4)) }
}
