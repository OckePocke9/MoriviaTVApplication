import Foundation
import Observation

/// One episode on the calendar: the series it belongs to and the episode itself.
struct CalendarEpisode: Identifiable, Equatable {
    let series: MetaPreview
    let video: Video

    var id: String { video.id }
    var day: String { video.released ?? "" }
}

/**
 * When the episodes of the series this profile follows come out: the series in its library and the ones it has been
 * watching. Kept in memory and read again after a while, or when the profile changes. The port of `EpisodeCalendar`.
 */
@MainActor @Observable
final class EpisodeCalendar {
    private(set) var episodes: [CalendarEpisode] = []
    private(set) var loading = false

    @ObservationIgnored private let addons: AddonStore
    @ObservationIgnored private let history: HistoryStore
    @ObservationIgnored private var loadedAt: Int64 = 0
    @ObservationIgnored private var loadedFor = ""
    /// The titles the profile has been watching, the most recent first.
    @ObservationIgnored var watchingTitles: () -> [MetaPreview]

    init(addons: AddonStore, history: HistoryStore) {
        self.addons = addons
        self.history = history
        self.watchingTitles = { [weak history] in
            let entries: [WatchEntry] = history?.continueWatching() ?? []
            return entries.map(\.title)
        }
    }

    /// The series this profile follows, the library first.
    private func followed() -> [MetaPreview] {
        let saved: [MetaPreview] = history.library.map(\.title)
        let all: [MetaPreview] = saved + watchingTitles()
        let series: [MetaPreview] = all.filter { $0.type == Self.series }.distinct { $0.id }
        return Array(series.prefix(Self.maxSeries))
    }

    /// Reads the episode dates again when they are old or the followed series have changed.
    func refresh(force: Bool = false) async {
        let series: [MetaPreview] = followed()
        let key: String = series.map(\.id).joined(separator: ",")
        if !force && key == loadedFor && nowMs() - loadedAt < Self.maxAgeMs { return }
        if series.isEmpty {
            episodes = []
            loadedFor = key
            return
        }
        if loading { return }
        loading = true
        defer { loading = false }
        let from: String = Self.day(-Self.pastDays)
        let to: String = Self.day(Self.futureDays)
        let store: AddonStore = addons
        var found: [CalendarEpisode] = []
        // A few series at a time; one that cannot be read adds nothing.
        await withTaskGroup(of: [CalendarEpisode].self) { group in
            var next = 0
            while next < series.count && next < Self.parallel {
                let title: MetaPreview = series[next]
                next += 1
                group.addTask { @MainActor in await Self.episodesOf(title, store: store, from: from, to: to) }
            }
            for await part in group {
                found += part
                if next < series.count {
                    let title: MetaPreview = series[next]
                    next += 1
                    group.addTask { @MainActor in await Self.episodesOf(title, store: store, from: from, to: to) }
                }
            }
        }
        // Leaving Home stops the read: what came so far is not kept as the whole calendar.
        if Task.isCancelled { return }
        episodes = found.sorted(by: Self.inOrder)
        loadedAt = nowMs()
        loadedFor = key
    }

    private static func episodesOf(_ title: MetaPreview, store: AddonStore, from: String, to: String) async -> [CalendarEpisode] {
        guard let meta = await store.meta(series, title.id) else { return [] }
        var shown: MetaPreview = title
        shown.poster = title.poster ?? meta.poster
        shown.background = title.background ?? meta.background
        let videos: [Video] = meta.videos.filter { v in
            guard (v.season ?? 0) > 0, let released = v.released else { return false }
            return released >= from && released <= to
        }
        return videos.map { CalendarEpisode(series: shown, video: $0) }
    }

    /// By day, then series name, season and episode.
    private static func inOrder(_ a: CalendarEpisode, _ b: CalendarEpisode) -> Bool {
        if a.day != b.day { return a.day < b.day }
        if a.series.name != b.series.name { return a.series.name < b.series.name }
        let sa: Int = a.video.season ?? -1
        let sb: Int = b.video.season ?? -1
        if sa != sb { return sa < sb }
        let ea: Int = a.video.episode ?? -1
        let eb: Int = b.video.episode ?? -1
        return ea < eb
    }

    /// Forgets everything, for another profile.
    func clear() {
        episodes = []
        loadedAt = 0
        loadedFor = ""
    }

    /// Series with an episode out in the last days that has not been watched: the newest episode of each.
    func newEpisodes() -> [CalendarEpisode] {
        let today: String = Self.day(0)
        let out: [CalendarEpisode] = episodes.filter { $0.day <= today && !history.isWatched($0.video.id) }
        // Newest first; episodes of the same day keep their order.
        let ordered: [CalendarEpisode] = out.enumerated().sorted { a, b in
            if a.element.day != b.element.day { return a.element.day > b.element.day }
            return a.offset < b.offset
        }.map(\.element)
        return ordered.distinct { $0.series.id }
    }

    /// Episodes still to come, the soonest first.
    func upcoming() -> [CalendarEpisode] {
        let today: String = Self.day(0)
        return episodes.filter { $0.day >= today }
    }

    private static let series = "series"
    private static let maxSeries = 60
    private static let parallel = 6
    private static let pastDays = 14
    private static let futureDays = 60
    private static let maxAgeMs: Int64 = 6 * 60 * 60 * 1000

    /// The day [offset] days from today as yyyy-MM-dd.
    nonisolated static func day(_ offset: Int) -> String {
        let date: Date = Calendar.current.date(byAdding: .day, value: offset, to: Date()) ?? Date()
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.dateFormat = "yyyy-MM-dd"
        return formatter.string(from: date)
    }

    /// A yyyy-MM-dd day as the viewer reads dates, with the weekday: "Saturday 12 December", "lördag 12 december".
    static func label(_ day: String) -> String {
        let reader = DateFormatter()
        reader.locale = Locale(identifier: "en_US_POSIX")
        reader.dateFormat = "yyyy-MM-dd"
        guard let parsed = reader.date(from: day) else { return day }
        let locale: Locale = Strings.locale
        let writer = DateFormatter()
        writer.locale = locale
        writer.dateFormat = DateFormatter.dateFormat(fromTemplate: "EEEEdMMMM", options: 0, locale: locale) ?? "EEEE d MMMM"
        let text: String = writer.string(from: parsed)
        guard let first = text.first else { return day }
        return String(first).uppercased(with: locale) + text.dropFirst()
    }
}
