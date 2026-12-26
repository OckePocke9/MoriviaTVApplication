import Foundation

/// Values by key in the order they were first put in; one taken out and put in again comes last.
struct InOrder<Key: Hashable, Value> {
    private var rows: [Key: (Int, Value)] = [:]
    private var next = 0

    var isEmpty: Bool { rows.isEmpty }
    var values: [Value] { rows.values.sorted { $0.0 < $1.0 }.map(\.1) }
    func has(_ key: Key) -> Bool { rows[key] != nil }

    subscript(key: Key) -> Value? {
        get { rows[key]?.1 }
        set {
            guard let newValue else { rows[key] = nil; return }
            if let place = rows[key]?.0 { rows[key] = (place, newValue); return }
            rows[key] = (next, newValue)
            next += 1
        }
    }

    /// Takes out every value that is [unwanted]; true when there was any.
    @discardableResult
    mutating func removeAll(where unwanted: (Value) -> Bool) -> Bool {
        let before = rows.count
        rows = rows.filter { !unwanted($0.value.1) }
        return rows.count != before
    }
}

/**
 * What was watched, marked or taken away in one profile and is not on the account yet (395): kept with its own time until
 * the account has it, so nothing made without network is lost and nothing gets a wrong time. Of two changes to the same
 * video the later one stands. The Library has its own waiting list ([HistoryStore]).
 */
final class SyncWaiting {
    /// A video marked watched, or not watched.
    struct Mark: Hashable {
        let titleId: String
        let type: String
        let name: String
        let season: Int?
        let episode: Int?
        let watched: Bool
        let at: Int64

        var video: String { videoKey(titleId, season, episode) }
    }

    /// How far a video was played; [key] is the account's name for it.
    struct Place: Hashable {
        let key: String
        let videoId: String
        let titleId: String
        let type: String
        let name: String
        let season: Int?
        let episode: Int?
        let positionMs: Int64
        let durationMs: Int64
        let at: Int64
    }

    /// A position taken away.
    struct Gone: Hashable {
        let key: String
        let at: Int64
    }

    /// What goes to the account in one go.
    struct Batch {
        var marks: [Mark] = []
        var gone: [Gone] = []
        var places: [Place] = []
        var isEmpty: Bool { marks.isEmpty && gone.isEmpty && places.isEmpty }
    }

    /// The newest change another device made to a video: when, and whether it took the mark or position away.
    struct Theirs: Equatable {
        let gone: Bool
        let at: Int64
    }

    private var marks = InOrder<String, Mark>()
    private var places = InOrder<String, Place>()
    private var gone = InOrder<String, Gone>()
    // Tried without success, or kept from before the app was opened: the account's own changes are looked at first.
    private var oldMarks: Set<Mark> = []
    private var oldPlaces: Set<Place> = []
    private var oldGone: Set<Gone> = []
    /// On the account already, and kept only so that a film being played is not written down again every few seconds.
    private var sent: Set<Place> = []

    var isEmpty: Bool { marks.isEmpty && places.isEmpty && gone.isEmpty }

    /// Whether something was tried, now or before the app was opened, and is still not on the account.
    var leftOver: Bool {
        marks.values.contains(where: oldMarks.contains) || gone.values.contains(where: oldGone.contains)
            || places.values.contains(where: oldPlaces.contains)
    }

    func mark(_ new: Mark) {
        if let had = marks[new.video], had.at > new.at { return }
        marks[new.video] = nil
        marks[new.video] = new
    }

    /// Notes a position; true when the video had none noted, so it has to be written down.
    @discardableResult
    func place(_ new: Place) -> Bool {
        let takenAway = max(gone[new.key]?.at ?? .min, gone[new.videoId]?.at ?? .min)
        if takenAway > new.at || (places[new.key]?.at ?? .min) > new.at { return false }
        let first = !places.has(new.key) || gone.has(new.key) || gone.has(new.videoId)
        gone[new.key] = nil
        gone[new.videoId] = nil
        places[new.key] = new
        return first
    }

    /// Positions taken away, by the account's name for them or by video.
    func takeAway(_ keys: [String], at: Int64) {
        for key in keys {
            places.removeAll { ($0.key == key || $0.videoId == key) && $0.at <= at }
            gone[key] = nil
            gone[key] = Gone(key: key, at: at)
        }
    }

    /// What was just made here and never tried; positions only when asked for, as they go a little later.
    func fresh(withPlaces: Bool) -> Batch {
        Batch(marks: marks.values.filter { !oldMarks.contains($0) }, gone: gone.values.filter { !oldGone.contains($0) },
              places: withPlaces ? places.values.filter { !oldPlaces.contains($0) && !sent.contains($0) } : [])
    }

    /// Everything the account does not have.
    func all() -> Batch { Batch(marks: marks.values, gone: gone.values, places: places.values.filter { !sent.contains($0) }) }

    // The account has it, or will never take it. Something newer for the same video stays.

    func over(_ mark: Mark) {
        if marks[mark.video] == mark { marks[mark.video] = nil }
        oldMarks.remove(mark)
    }

    func over(_ taken: Gone) {
        if gone[taken.key] == taken { gone[taken.key] = nil }
        oldGone.remove(taken)
    }

    func over(_ place: Place, keep: Bool) {
        oldPlaces.remove(place)
        guard places[place.key] == place else { return }
        if keep { sent.insert(place) } else { places[place.key] = nil }
    }

    /// What of [batch] is still here could not be sent now.
    func tried(_ batch: Batch) {
        oldMarks.formUnion(batch.marks.filter { marks[$0.video] == $0 })
        oldGone.formUnion(batch.gone.filter { gone[$0.key] == $0 })
        oldPlaces.formUnion(batch.places.filter { places[$0.key] == $0 && !sent.contains($0) })
    }

    /// Lets go of positions the account has; true when there were any.
    func forgetSent() -> Bool {
        let had = places.removeAll(where: sent.contains)
        sent = []
        return had
    }

    /// Takes the newest position this TV knows for each video: only its first one is written down here.
    func refresh(_ newest: (Place) -> Place?) {
        for place in places.values {
            guard let now = newest(place), now.at > place.at else { continue }
            if oldPlaces.remove(place) != nil { oldPlaces.insert(now) }
            places[place.key] = now
        }
    }

    /// Another device's later change to the same video stands, so this TV's older one is let go. By video.
    func yieldMarks(_ theirs: [String: Theirs]) {
        marks.removeAll { mine in theirs[mine.video].map { $0.at > mine.at } ?? false }
    }

    /// The same for positions, by the account's name for them. Of two positions the account itself keeps the newest.
    func yieldPlaces(_ theirs: [String: Theirs]) {
        places.removeAll { mine in theirs[mine.key].map { $0.gone && $0.at > mine.at } ?? false }
        gone.removeAll { mine in theirs[mine.key].map { !$0.gone && $0.at > mine.at } ?? false }
    }

    // What the account says about these is older than what waits here.
    func markWaits(_ video: String) -> Bool { marks.has(video) }
    func placeWaits(_ videoId: String) -> Bool { places.values.contains { $0.videoId == videoId && !sent.contains($0) } }
    func goneSince(_ key: String, _ videoId: String, at: Int64) -> Bool {
        [gone[key], gone[videoId]].contains { $0.map { $0.at >= at } ?? false }
    }

    func toJson() -> String {
        func numbers(_ row: JSONObject, _ season: Int?, _ episode: Int?) -> JSONObject {
            var row = row
            if let season { row["season"] = season }
            if let episode { row["episode"] = episode }
            return row
        }
        let m: [JSONObject] = marks.values.map {
            numbers(["id": $0.titleId, "type": $0.type, "name": $0.name, "watched": $0.watched, "at": $0.at], $0.season, $0.episode)
        }
        let p: [JSONObject] = places.values.map {
            numbers(["key": $0.key, "video": $0.videoId, "id": $0.titleId, "type": $0.type, "name": $0.name,
                     "position": $0.positionMs, "duration": $0.durationMs, "at": $0.at], $0.season, $0.episode)
        }
        let g: [JSONObject] = gone.values.map { ["key": $0.key, "at": $0.at] }
        return jsonString(["marks": m, "places": p, "gone": g] as JSONObject)
    }

    static func fromJson(_ text: String?) -> SyncWaiting {
        let waiting = SyncWaiting()
        guard let o = text.flatMap(parseObject) else { return waiting }
        for r in o.objects("marks") {
            waiting.mark(Mark(titleId: r.str("id"), type: r.str("type"), name: r.str("name"), season: r.int("season"), episode: r.int("episode"),
                              watched: r.bool("watched"), at: r.long("at") ?? 0))
        }
        for r in o.objects("gone") { waiting.takeAway([r.str("key")], at: r.long("at") ?? 0) }
        for r in o.objects("places") {
            waiting.place(Place(key: r.str("key"), videoId: r.str("video"), titleId: r.str("id"), type: r.str("type"), name: r.str("name"),
                                season: r.int("season"), episode: r.int("episode"), positionMs: r.long("position") ?? 0,
                                durationMs: r.long("duration") ?? 0, at: r.long("at") ?? 0))
        }
        waiting.tried(waiting.all())
        return waiting
    }

    /// The server's time of a change ("2026-12-24T16:19:16.856+00:00") in milliseconds, nil when it is none.
    static func changedAt(_ text: String) -> Int64? { serverTimeMs(text) }

    /// What an answer with this HTTP code means for what was sent: whether it can still be taken another time.
    static func mayStillBeTaken(_ code: Int) -> Bool { !(400...499).contains(code) || [401, 408, 429].contains(code) }

    /// Refused for what is in it, so one bad row may have held up the good ones sent with it.
    static func badContent(_ code: Int) -> Bool { [400, 409, 422].contains(code) }
}

/// A film's id, or "title:season:episode" for an episode.
func videoKey(_ titleId: String, _ season: Int?, _ episode: Int?) -> String {
    guard let season, let episode else { return titleId }
    return "\(titleId):\(season):\(episode)"
}

/// A time as the server writes it (ISO 8601 with any number of decimals and its zone), in milliseconds; nil when it is none.
func serverTimeMs(_ text: String) -> Int64? {
    let text = text.trimmed
    var whole = text
    var decimals = ""
    if let dot = text.firstIndex(of: ".") {
        let after = text[text.index(after: dot)...]
        decimals = String(after.prefix { $0.isNumber })
        whole = String(text[..<dot]) + after.dropFirst(decimals.count)
    }
    let reader = ISO8601DateFormatter()
    reader.formatOptions = [.withInternetDateTime]
    guard let date = reader.date(from: whole.replacingOccurrences(of: " ", with: "T")) else { return nil }
    let thousandths = Int64((decimals + "000").prefix(3)) ?? 0
    return Int64(date.timeIntervalSince1970) * 1000 + thousandths
}
