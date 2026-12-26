import Foundation
import Observation

/// The colour of one step of a picture: the profile's ink, the detail colour that stands out on it, or the warm flame.
enum ArtColor: String { case ink, detail, flame }

/// One step of a catalog picture, in fractions of the picture's side.
struct ArtStep {
    enum Form {
        case dot(x: CGFloat, y: CGFloat, r: CGFloat)
        case oval(CGRect)
        case box(CGRect, corner: CGFloat)
        case shape([CGPoint])
        case line(CGPoint, CGPoint, width: CGFloat)
        case arc(CGRect, start: CGFloat, sweep: CGFloat, stroke: CGFloat)
        /// Moves (M), lines (L), cubic (C) and quadratic (Q) curves, closed with Z.
        case path([(Character, [CGFloat])])
    }

    let form: Form
    let color: ArtColor
    let alpha: CGFloat
    /// A turn in degrees around [pivot] before the step is drawn; 0 for none.
    let turn: CGFloat
    let pivot: CGPoint
}

/// A picture from the account server's catalog (379).
struct CatalogArt {
    let id: String
    let title: String
    let sortOrder: Int
    let draw: [ArtStep]
}

/**
 * The profile pictures on offer: the account server's catalog (public.profile_art), read at most once a day and kept
 * on the TV. Until it has come, or when it cannot be read, the 13 pictures built into the app are what is shown.
 */
@MainActor @Observable
final class AvatarCatalog {
    static let shared = AvatarCatalog()

    /// The catalog's pictures in its order; empty until it has been read once.
    private(set) var catalog: [CatalogArt] = []
    @ObservationIgnored private var loaded = false
    @ObservationIgnored private let prefs = Prefs.named("morivia_avatar_catalog", .file)

    /// The pictures the editor offers, in order: the catalog's, or the built-in ones when there is none.
    var ids: [String] { catalog.isEmpty ? moriviaAvatars : catalog.map(\.id) }

    private func added(_ id: String) -> CatalogArt? { moriviaAvatars.contains(id) ? nil : catalog.first { $0.id == id } }
    /// A drawing for a picture that is not built in; nil for the built-in ones and for unknown names.
    func drawing(_ id: String) -> [ArtStep]? { added(id)?.draw }
    /// The name shown under a catalog picture that is not built in; nil for the built-in ones (named as always).
    func title(_ id: String) -> String? { added(id)?.title }
    /// Whether a picture of this name can be drawn (built in, or in the catalog).
    func knows(_ id: String) -> Bool { moriviaAvatars.contains(id) || catalog.contains { $0.id == id } }

    /// Whether a stored picture name may be taken from the account: empty (none), built in, or a catalog id.
    nonisolated static func acceptable(_ id: String) -> Bool { id.isEmpty || rightId(id) }

    nonisolated private static func rightId(_ id: String) -> Bool {
        (1...32).contains(id.utf8.count) && id.utf8.allSatisfy { (97...122).contains($0) || (48...57).contains($0) || $0 == 95 }
    }

    /// Reads the kept catalog from the TV, once.
    func load() {
        if loaded { return }
        loaded = true
        if let raw = prefs.string("rows") { catalog = Self.parseRows(raw) }
    }

    /// Reads the catalog from the server when the kept one is a day old; a failure keeps what there is.
    func refresh(_ server: AccountServer) async {
        load()
        guard server.configured else { return }
        let now = nowMs()
        // An empty answer (no catalog yet) is asked again sooner, so pictures put on the server show up the same day.
        let every: Int64 = catalog.isEmpty ? 60 * 60 * 1000 : 24 * 60 * 60 * 1000
        let since = now - prefs.long("read_at")
        if since >= 0 && since < every { return }
        let address = server.url + "/rest/v1/profile_art?select=id,title,sort_order,draw&active=eq.true&order=sort_order.asc,id.asc"
        let headers = ["apikey": server.key, "Authorization": "Bearer \(server.key)", "Accept": "application/json"]
        guard let raw = try? await MoriviaHttp.getText(address, headers: headers), parseJSON(raw) is [Any] else { return }
        prefs.edit { $0.put("rows", raw).put("read_at", now) }
        catalog = Self.parseRows(raw)
    }

    // MARK: Reading what the server says

    nonisolated static let maxSteps = 64
    nonisolated private static let maxDrawChars = 16_384

    /// The server's rows; a row that is not right is left out, and nothing here fails for bad data.
    nonisolated static func parseRows(_ raw: String) -> [CatalogArt] {
        var seen: Set<String> = []
        var out: [CatalogArt] = []
        for case let row as JSONObject in parseArray(raw) {
            let id = row.str("id")
            guard rightId(id), seen.insert(id).inserted else { continue }
            let title = String(row.str("title").trimmed.prefix(40))
            guard !title.isEmpty, let draw = row.arr("draw"), jsonString(draw).count < maxDrawChars else { continue }
            let steps = parseDraw(draw)
            if steps.isEmpty { continue }
            out.append(CatalogArt(id: id, title: title, sortOrder: row.int("sort_order") ?? 0, draw: steps))
        }
        return out.sorted { ($0.sortOrder, $0.id) < ($1.sortOrder, $1.id) }
    }

    /// Known steps only, at most [maxSteps]; every place and size is kept inside the picture.
    nonisolated static func parseDraw(_ draw: [Any]) -> [ArtStep] {
        Array(draw.lazy.compactMap { ($0 as? JSONObject).flatMap(step) }.prefix(maxSteps))
    }

    nonisolated private static func inside(_ value: Any?, _ range: ClosedRange<Double> = 0...1) -> CGFloat? {
        guard let v = (value as? NSNumber)?.doubleValue, v.isFinite else { return nil }
        return CGFloat(min(max(v, range.lowerBound), range.upperBound))
    }

    nonisolated private static func step(_ o: JSONObject) -> ArtStep? {
        guard let color = ArtColor(rawValue: o["c"] == nil ? "ink" : o.str("c")) else { return nil }
        guard let form = form(o) else { return nil }
        return ArtStep(form: form, color: color, alpha: inside(o["a"]) ?? 1, turn: inside(o["rot"], -360...360) ?? 0,
                       pivot: CGPoint(x: inside(o["px"]) ?? 0.5, y: inside(o["py"]) ?? 0.5))
    }

    nonisolated private static func form(_ o: JSONObject) -> ArtStep.Form? {
        /// Every number of [names], or nil when one is missing.
        func all(_ names: String...) -> [CGFloat]? {
            let found = names.compactMap { inside(o[$0]) }
            return found.count == names.count ? found : nil
        }
        func frame() -> CGRect? { all("l", "t", "w", "h").map { CGRect(x: $0[0], y: $0[1], width: $0[2], height: $0[3]) } }
        switch o.str("k") {
        case "dot":
            return all("x", "y", "r").map { .dot(x: $0[0], y: $0[1], r: $0[2]) }
        case "oval":
            return frame().map { .oval($0) }
        case "box":
            return frame().map { .box($0, corner: inside(o["cr"]) ?? 0) }
        case "line":
            return all("x1", "y1", "x2", "y2", "w").map { .line(CGPoint(x: $0[0], y: $0[1]), CGPoint(x: $0[2], y: $0[3]), width: $0[4]) }
        case "arc":
            guard let frame = frame(), let stroke = inside(o["sw"]) else { return nil }
            return .arc(frame, start: inside(o["start"], -360...360) ?? 0, sweep: inside(o["sweep"], -360...360) ?? 0, stroke: stroke)
        case "shape":
            guard let p = o.arr("p"), p.count >= 6, p.count % 2 == 0, p.count <= 2 * maxSteps else { return nil }
            let numbers = p.compactMap { inside($0) }
            guard numbers.count == p.count else { return nil }
            return .shape(stride(from: 0, to: numbers.count, by: 2).map { CGPoint(x: numbers[$0], y: numbers[$0 + 1]) })
        case "path":
            guard let d = o.arr("d"), d.count >= 2, d.count <= 2 * maxSteps else { return nil }
            let wanted: [Character: Int] = ["M": 2, "L": 2, "C": 6, "Q": 4, "Z": 0]
            var steps: [(Character, [CGFloat])] = []
            for case let part in d {
                guard let part = part as? [Any], let name = part.first as? String, name.count == 1, let kind = name.first,
                      let count = wanted[kind], part.count == count + 1 else { return nil }
                let numbers = part.dropFirst().compactMap { inside($0) }
                guard numbers.count == count else { return nil }
                steps.append((kind, numbers))
            }
            return steps.first?.0 == "M" ? .path(steps) : nil
        default:
            return nil
        }
    }
}
