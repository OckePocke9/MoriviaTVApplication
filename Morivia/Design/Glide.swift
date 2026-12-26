import SwiftUI
import UIKit

/// A pull toward a place that never swings past it; a new place on the way keeps the speed, so held keys give one even glide.
struct SoftPull {
    private static let strength = 1500.0.squareRoot()
    private(set) var speed = 0.0

    /// Where something at [from] has come [seconds] later on its way to [to].
    mutating func step(_ from: Double, to: Double, seconds: Double) -> Double {
        let off = from - to
        let push = speed + Self.strength * off
        let left = exp(-Self.strength * seconds)
        speed = (speed - Self.strength * push * seconds) * left
        return to + (off + push * seconds) * left
    }

    mutating func rest() { speed = 0 }
}

/**
 * Moves one scrolling page or row itself. tvOS scrolls as little as it must to show what has focus; Morivia rests the card in
 * focus at the same place each time, so tvOS's own scrolling is off there ([glided]) and this moves it.
 */
@MainActor
final class Glide: NSObject {
    let across: Bool
    /// Told how far from its start the page stands, each time it moves.
    var moved: ((CGFloat) -> Void)?
    private weak var view: UIScrollView?
    private var rightToLeft = false
    private var watch: NSKeyValueObservation?
    private var link: CADisplayLink?
    private var last: TimeInterval = 0
    private var pull = SoftPull()
    private var target: CGFloat?
    private var even: (from: CGFloat, seconds: Double, passed: Double)?

    init(across: Bool) { self.across = across }

    /// How far from its start it stands.
    var offset: CGFloat {
        guard let view else { return target ?? 0 }
        guard across else { return view.contentOffset.y + view.adjustedContentInset.top }
        let inset = view.adjustedContentInset
        if !rightToLeft { return view.contentOffset.x + inset.left }
        return turnedStart(view) - view.contentOffset.x
    }

    /// Where a row that starts on the right stands at its start.
    private func turnedStart(_ view: UIScrollView) -> CGFloat { view.contentSize.width + view.adjustedContentInset.right - view.bounds.width }

    /// The room it shows at once.
    var span: CGFloat {
        guard let view else { return 0 }
        return across ? view.bounds.width : view.bounds.height
    }

    /// The furthest it goes.
    var most: CGFloat {
        guard let view else { return .greatestFiniteMagnitude }
        let inset = view.adjustedContentInset
        let wide: CGFloat = view.contentSize.width + inset.left + inset.right
        let high: CGFloat = view.contentSize.height + inset.top + inset.bottom
        return max(0, (across ? wide : high) - span)
    }

    /// The scroll view this moves, once it is on the screen.
    fileprivate func found(_ found: UIScrollView, rightToLeft: Bool) {
        self.rightToLeft = rightToLeft
        guard view !== found else { return }
        view = found
        watch = found.observe(\.contentOffset, options: []) { [weak self] _, _ in
            MainActor.assumeIsolated {
                guard let self else { return }
                self.moved?(self.offset)
            }
        }
        if let waiting = target, link == nil { jump(to: waiting) }
    }

    /// Glides to [place] as focus moves, going on with the speed it has; at once with "Fast navigation".
    func glide(to place: CGFloat) {
        even = nil
        go(place)
    }

    /// Glides to [place] in [seconds], evenly however far it is.
    func glide(to place: CGFloat, seconds: Double) {
        guard abs(offset - place) > Self.there else { return }
        pull.rest()
        even = (offset, seconds, 0)
        go(place)
    }

    func go(to place: CGFloat, atOnce: Bool) {
        if atOnce { jump(to: place) } else { glide(to: place) }
    }

    /// Stands at [place] at once.
    func jump(to place: CGFloat) {
        stop()
        target = place
        guard view != nil else { return }
        put(min(max(place, 0), most))
        target = nil
    }

    private func go(_ place: CGFloat) {
        target = max(place, 0)
        guard view != nil else { return }
        if Soft.still() { return jump(to: place) }
        guard link == nil else { return }
        let made = CADisplayLink(target: self, selector: #selector(step(_:)))
        made.add(to: .main, forMode: .common)
        last = 0
        link = made
    }

    private func stop() {
        link?.invalidate()
        link = nil
        pull.rest()
        even = nil
    }

    @objc private func step(_ link: CADisplayLink) {
        guard view != nil, let target else { return stop() }
        // As fast as frames are drawn, never faster: a heavy frame does not make it leap.
        let passed = last == 0 ? link.targetTimestamp - link.timestamp : link.timestamp - last
        last = link.timestamp
        let seconds = min(max(passed, 0), SteadyCurve.longestStep)
        let end = min(target, most)
        if var way = even {
            way.passed = min(way.passed + seconds, way.seconds)
            even = way
            put(way.from + (end - way.from) * Ease.softBoth(way.passed / way.seconds))
            if way.passed >= way.seconds { finish(end) }
            return
        }
        let now = pull.step(offset, to: end, seconds: seconds)
        put(now)
        if abs(now - end) < Self.there && abs(pull.speed) < Self.slow { finish(end) }
    }

    private func finish(_ end: CGFloat) {
        put(end)
        target = nil
        stop()
    }

    private func put(_ place: CGFloat) {
        guard let view else { return }
        let inset = view.adjustedContentInset
        if across {
            view.contentOffset.x = rightToLeft ? turnedStart(view) - place : place - inset.left
        } else {
            view.contentOffset.y = place - inset.top
        }
    }

    private static let there: CGFloat = 0.5
    private static let slow = 20.0
}

/// Lies unseen in what scrolls and hands its scroll view to a [Glide].
private struct GlideFinder: UIViewRepresentable {
    let glide: Glide
    @Environment(\.layoutDirection) private var direction

    func makeUIView(context: Context) -> Finder { Finder() }

    func updateUIView(_ view: Finder, context: Context) {
        let rightToLeft = direction == .rightToLeft
        view.look = { [glide] in glide.found($0, rightToLeft: rightToLeft) }
        view.search()
    }

    final class Finder: UIView {
        var look: ((UIScrollView) -> Void)?

        override func didMoveToWindow() {
            super.didMoveToWindow()
            search()
        }

        override func layoutSubviews() {
            super.layoutSubviews()
            search()
        }

        func search() {
            var above = superview
            while let one = above, !(one is UIScrollView) { above = one.superview }
            if let scroll = above as? UIScrollView { look?(scroll) }
        }
    }
}

extension View {
    /// For what scrolls (the stack inside the scroll view): [glide] moves it.
    func moved(by glide: Glide) -> some View { background(GlideFinder(glide: glide).allowsHitTesting(false).accessibilityHidden(true)) }
}

// MARK: - Cards in focus

/// The name of the card at the end of a row that opens the whole list.
let seeAllCard = "see_all"
/// The row every card of a grid is in.
let gridRow = "grid"

/// One card on a page: the row it is in and which one there.
struct CardKey: Hashable {
    let row: String
    let card: String
}

/**
 * Where a page and its rows stand, and the card that had focus last.
 *
 * The page glides so that the card in focus rests at the same height each time, its row so that the card starts at the same
 * place. A row left up or down glides back to its first card, and is always entered there. Focus that comes back to the page
 * (from the side menu, a menu over the page, a title) comes back to the card it left, never the one nearest.
 */
@MainActor
final class PagePlaces {
    let page = Glide(across: false)
    /// The card that has focus, or had it when it was last on the page.
    private(set) var last: CardKey?
    /// Where focus goes on a page that never had it.
    var home: CardKey?
    /// Gives focus to a card; set by the page.
    var ask: (CardKey) -> Void = { _ in }
    private var now: CardKey?
    /// Focus is on this page.
    private var inside = false
    /// The card focus is being sent to.
    private var asked: CardKey?
    private var sending: Task<Void, Never>?
    private var rows: [String: Glide] = [:]
    private var firsts: [String: String] = [:]
    /// Rows whose card in focus rests where the row starts, by how far in that is.
    private var edges: [String: CGFloat] = [:]
    /// A card seen whole with the page at its top leaves it there, so a first row right under a heading moves nothing.
    var staysAtTop = false
    /// A row left up or down stays as it was, and shows its start only as it is entered again.
    var rowsStay = false
    /// Rows the page shows from a heading of theirs down, by where that heading stands on the page.
    private var headings: [String: CGFloat] = [:]
    /// Opened again on the card it was left on, the page stands there at once instead of gliding down to it.
    private var opensThere: Bool

    /// How far down the screen the card in focus rests, and how far along its row.
    static let rest = 0.3
    /// How far down the screen a heading rests, for the rows shown from it down.
    static let headingRest = 0.05
    /// How long a row left up or down takes back to its first card.
    static let rowReturn = 0.52
    /// The hero's row: the page shows it whole.
    static let hero = "hero"

    init(start: CardKey? = nil) {
        last = start
        opensThere = start != nil
    }

    /// The card the page is opened again on, until it has focus.
    var openingOn: CardKey? { opensThere ? last : nil }

    /// With focus on one of [rows] the page rests with the heading at [place] near its top.
    func shows(_ rows: [String], from place: CGFloat) { rows.forEach { headings[$0] = place } }

    func row(_ id: String) -> Glide {
        if let one = rows[id] { return one }
        let made = Glide(across: true)
        rows[id] = made
        return made
    }

    /// The first card of [row]. Its titles changed while focus was elsewhere: it shows its start again.
    func first(_ card: String?, of row: String) {
        let before = firsts[row]
        firsts[row] = card
        if let before, before != card, now?.row != row { rows[row]?.jump(to: 0) }
    }

    /// The card in focus of [row] rests [start] from the row's edge, not where cards on other rows do.
    func rests(_ row: String, at start: CGFloat?) { edges[row] = start }

    /// Where focus is on the page; nil when it has left it.
    func focused(_ key: CardKey?) {
        now = key
        if key == nil { inside = false }
    }

    /// Focus came to [key], which lies at [inRow] in its row and at [inPage] on the page.
    func reached(_ key: CardKey, inRow: CGRect, inPage: CGRect) {
        let came = !inside
        inside = true
        now = key
        if key != asked {
            if came, let last, last != key { return send(to: last, from: key, inRow, inPage) }
            if !came, let last, last.row != key.row, let first = firsts[key.row], first != key.card {
                return send(to: CardKey(row: key.row, card: first), from: key, inRow, inPage)
            }
        }
        asked = nil
        sending?.cancel()
        stand(key, inRow, inPage)
    }

    /// Focus goes on from [key], where tvOS put it, to [goal]; should that card be gone, it stays where it is.
    private func send(to goal: CardKey, from key: CardKey, _ inRow: CGRect, _ inPage: CGRect) {
        asked = goal
        sending?.cancel()
        // A row still on its way back to its start has its first card out of sight.
        if goal.row == key.row, let row = rows[goal.row], row.offset > 0 { row.glide(to: 0) }
        sending = Task {
            for _ in 0..<Self.tries {
                ask(goal)
                try? await Task.sleep(for: .milliseconds(50))
                if Task.isCancelled || now != key { return }
            }
            asked = nil
            stand(key, inRow, inPage)
        }
    }

    private func stand(_ key: CardKey, _ inRow: CGRect, _ inPage: CGRect) {
        let before = last
        last = key
        let atOnce = opensThere
        opensThere = false
        let top = key.row == Self.hero || (staysAtTop && inPage.maxY <= page.span)
        let rests = headings[key.row].map { $0 - page.span * Self.headingRest } ?? (inPage.minY - page.span * Self.rest)
        page.go(to: top ? 0 : rests, atOnce: atOnce)
        if key.row != Self.hero {
            let row = row(key.row)
            row.go(to: inRow.minX - (edges[key.row] ?? row.span * Self.rest), atOnce: atOnce)
        }
        if !rowsStay, let before, before.row != key.row, before.row != Self.hero { rows[before.row]?.glide(to: 0, seconds: Self.rowReturn) }
    }

    /// Focus belongs to [key] next, whatever had it last, such as the neighbour of a card taken away.
    func remember(_ key: CardKey?) { last = key }

    private static let tries = 8
}

/// The card each page was left on, by page, so a page opened again stands where it was.
@MainActor
enum PageMemory {
    static var cards: [String: CardKey] = [:]
}

extension EnvironmentValues {
    private struct PlacesKey: EnvironmentKey { static let defaultValue: PagePlaces? = nil }

    /// The page these cards are on.
    var pagePlaces: PagePlaces? {
        get { self[PlacesKey.self] }
        set { self[PlacesKey.self] = newValue }
    }
}

/// The names of what cards are measured against.
enum CardSpace: Hashable {
    case row, page
}

/// A card on a page of rows: takes focus as [key] and tells the page where it lies when it has it.
private struct CardPlace: ViewModifier {
    let key: CardKey
    let focus: FocusState<CardKey?>.Binding
    @Environment(\.pagePlaces) private var places

    func body(content: Content) -> some View {
        content
            .focused(focus, equals: key)
            .background(GeometryReader { room in
                Color.clear.onChange(of: focus.wrappedValue == key, initial: true) { _, has in
                    guard has else { return }
                    places?.reached(key, inRow: room.frame(in: .named(CardSpace.row)), inPage: room.frame(in: .named(CardSpace.page)))
                }
            })
    }
}

/// The page the cards are on: tells its [places] where focus is, and puts it back when the page comes back.
private struct CardPage: ViewModifier {
    let places: PagePlaces
    let focus: FocusState<CardKey?>.Binding
    /// It asks for its first focus itself as it opens.
    let opens: Bool

    func body(content: Content) -> some View {
        content
            .environment(\.pagePlaces, places)
            .onAppear { places.ask = { focus.wrappedValue = $0 } }
            .onChange(of: focus.wrappedValue) { _, now in places.focused(now) }
            .modifier(FirstFocus(has: { !opens || focus.wrappedValue != nil }, ask: askAgain))
            .focusReturns({ focus.wrappedValue != nil }, askAgain)
    }

    private func askAgain() {
        if let goal = places.last ?? places.home { focus.wrappedValue = goal }
    }
}

extension View {
    func card(_ key: CardKey, _ focus: FocusState<CardKey?>.Binding) -> some View { modifier(CardPlace(key: key, focus: focus)) }
    func cardPage(_ places: PagePlaces, _ focus: FocusState<CardKey?>.Binding, opens: Bool = false) -> some View {
        modifier(CardPage(places: places, focus: focus, opens: opens))
    }

    /// For a row whose cards can go while the page shows ([cards], in order): the neighbour of one that had focus gets it, or
    /// [otherwise] once the last one has gone.
    func neighbourTakesOver(_ cards: [String], row: String, otherwise: CardKey? = nil, _ focus: FocusState<CardKey?>.Binding) -> some View {
        modifier(NeighbourTakesOver(cards: cards, row: row, otherwise: otherwise, focus: focus))
    }
}

private struct NeighbourTakesOver: ViewModifier {
    let cards: [String]
    let row: String
    let otherwise: CardKey?
    let focus: FocusState<CardKey?>.Binding
    @Environment(\.pagePlaces) private var places
    @Environment(\.pageCovered) private var covered

    func body(content: Content) -> some View {
        content.onChange(of: cards) { before, now in
            guard let places, let last = places.last, last.row == row, !now.contains(last.card),
                  let goal = Self.next(to: last.card, before, now).map({ CardKey(row: row, card: $0) }) ?? otherwise else { return }
            places.remember(goal)
            // Under another page it gets focus when that one goes; here, once the menu over the page has gone.
            if !covered { Task { await takeFocus({ focus.wrappedValue == goal }, { focus.wrappedValue = goal }) } }
        }
    }

    /// The card after [gone], else the one before it, among those still there.
    static func next(to gone: String, _ before: [String], _ now: [String]) -> String? {
        guard let at = before.firstIndex(of: gone) else { return nil }
        let left = Set(now)
        return before[(at + 1)...].first(where: left.contains) ?? before[..<at].last(where: left.contains)
    }
}

/**
 * A row of cards that glides sideways. Coming to it from above or below lands on its first card; cards passed go out of sight
 * at the page's edge, with a little room kept so a first card in focus, a bit larger, is never cut.
 */
struct CardRow<Cards: View>: View {
    let id: String
    /// The first card's name in the row.
    let first: String?
    let focus: FocusState<CardKey?>.Binding
    var spacing: CGFloat = dp(16)
    /// The room above and under the cards, for the one in focus to grow in.
    var above: CGFloat = dp(8)
    /// For a row of wide cards of this width: the one in focus rests at the row's start, so none is left half seen there.
    var wide: CGFloat? = nil
    /// How far in the first card starts and, on a page from edge to edge, that cards passed go on to the edge of the screen.
    var inset: CGFloat = dp(48)
    var toEdge = false
    @ViewBuilder let cards: () -> Cards
    @Environment(AppModel.self) private var app
    @Environment(\.pagePlaces) private var places
    /// How wide the row is, once it is known.
    @State private var span: CGFloat = 0

    /// How far in the first card starts. A card in focus grows from its middle; a wide one starts that much further in, so it
    /// begins, grown, right under the heading.
    private var start: CGFloat { inset + growth }
    private var growth: CGFloat { (wide ?? 0) * (focusZoom(true, cardGrowth, reduce: app.settings.reduceMotion) - 1) / 2 }
    /// Room after the last wide card, so it too can come to the start.
    private var end: CGFloat { max(inset, wide.map { span - $0 - start } ?? 0) }

    var body: some View {
        ScrollViewReader { reader in
            ScrollView(.horizontal, showsIndicators: false) {
                LazyHStack(alignment: .top, spacing: spacing) { cards() }
                    .padding(.leading, start)
                    .padding(.trailing, end)
                    .padding(.vertical, above)
                    .coordinateSpace(name: CardSpace.row)
                    .moved(by: places?.row(id) ?? Glide(across: true))
            }
            .scrollDisabled(true)
            .scrollClipDisabled()
            // Opened again, the row stands where it was left, so that card is there to take focus.
            .onAppear {
                guard let last = places?.openingOn, last.row == id, last.card != first else { return }
                reader.scrollTo(last.card, anchor: UnitPoint(x: PagePlaces.rest, y: 0.5))
            }
        }
        .clipShape(RowEdge(edge: toEdge ? 0 : wide == nil ? inset - dp(10) : inset - 1))
        .background(GeometryReader { room in Color.clear.onChange(of: room.size.width, initial: true) { _, now in span = now } })
        .focusSection()
        .defaultFocus(focus, CardKey(row: id, card: first ?? ""), priority: .userInitiated)
        .onChange(of: first, initial: true) { _, now in places?.first(now, of: id) }
        .onChange(of: start, initial: true) { _, now in places?.rests(id, at: wide == nil ? nil : now) }
    }
}

/// From the page's edge on the starting side to well past the screen on the other.
private struct RowEdge: Shape {
    let edge: CGFloat
    // SwiftUI turns a shape round by itself where text runs from right to left.
    func path(in rect: CGRect) -> Path { Path(rect.offsetBy(dx: edge, dy: 0)) }
}

/// A page of rows in the scroll view of its own, gliding with focus; [content] is its rows.
struct RowsPage<Content: View>: View {
    let places: PagePlaces
    let spacing: CGFloat
    var top: CGFloat = 0
    /// The room under the last row; nil for as much as lets every row rest at the same height.
    var bottom: CGFloat? = nil
    @ViewBuilder let content: () -> Content

    private static var room: CGFloat { UIScreen.main.bounds.height * 0.45 }

    var body: some View {
        ScrollView(.vertical, showsIndicators: false) {
            LazyVStack(alignment: .leading, spacing: spacing) { content() }
                .padding(.top, top)
                .padding(.bottom, bottom ?? Self.room)
                .coordinateSpace(name: CardSpace.page)
                .moved(by: places.page)
        }
        .scrollDisabled(true)
        .scrollClipDisabled()
    }
}

/**
 * Cards in even lines, gliding with focus. Down onto a shorter last line lands on its last card. [more] is asked as the end
 * comes near, long before focus reaches it. [head] stands over the lines and [foot] under them; both go along with the page.
 */
struct CardGrid<Item: Identifiable, Card: View, Head: View, Foot: View>: View where Item.ID == String {
    let items: [Item]
    let columns: Int
    let places: PagePlaces
    let focus: FocusState<CardKey?>.Binding
    let top: CGFloat
    /// The room on both sides of the cards.
    let side: CGFloat
    /// What the cards are of: when it changes, they start anew.
    let seed: AnyHashable
    /// How strongly the cards and the foot are drawn, for a change of all of them at once.
    let strength: Double
    let more: (() async -> Bool)?
    /// A card for an item, as wide as it is told.
    let card: (Item, CGFloat) -> Card
    let head: Head
    let foot: Foot
    @State private var lastLine = 0
    /// Which reading of more is under way; nil for none.
    @State private var reading: Int?
    @State private var readings = 0

    init(items: [Item], columns: Int, places: PagePlaces, focus: FocusState<CardKey?>.Binding, top: CGFloat = dp(12),
         side: CGFloat = dp(48), seed: AnyHashable = 0,
         strength: Double = 1, more: (() async -> Bool)? = nil, @ViewBuilder card: @escaping (Item, CGFloat) -> Card,
         @ViewBuilder head: () -> Head, @ViewBuilder foot: () -> Foot) {
        self.items = items
        self.columns = columns
        self.places = places
        self.focus = focus
        self.top = top
        self.side = side
        self.seed = seed
        self.strength = strength
        self.more = more
        self.card = card
        self.head = head()
        self.foot = foot()
    }

    private static var between: CGFloat { dp(18) }
    /// More titles are asked for this many lines before the end.
    private static var ahead: Int { 6 }

    private struct Line: Identifiable {
        let id: Int
        let items: [Item]
    }

    private var lines: [Line] {
        stride(from: 0, to: items.count, by: columns).map { from in
            Line(id: from / columns, items: Array(items[from..<min(from + columns, items.count)]))
        }
    }

    var body: some View {
        let all = lines
        GeometryReader { room in
            let width = max(0, (room.size.width - side * 2 - Self.between * CGFloat(columns - 1)) / CGFloat(columns))
            ScrollViewReader { reader in
                ScrollView(.vertical, showsIndicators: false) {
                    LazyVStack(alignment: .leading, spacing: dp(22)) {
                        head
                        ForEach(all) { line in self.line(line, width) }
                        foot.opacity(strength)
                    }
                    .padding(.horizontal, side)
                    .padding(.top, top)
                    .padding(.bottom, dp(48))
                    .coordinateSpace(name: CardSpace.page)
                    .moved(by: places.page)
                }
                .scrollDisabled(true)
                .onAppear {
                    // Opened again, it stands where it was left, so that card is there to take focus.
                    guard let last = places.last, let at = items.firstIndex(where: { $0.id == last.card }), at >= columns else { return }
                    reader.scrollTo(at / columns, anchor: UnitPoint(x: 0.5, y: PagePlaces.rest))
                }
            }
        }
        .onChange(of: seed) { _, _ in
            lastLine = 0
            reading = nil
        }
    }

    private func line(_ line: Line, _ width: CGFloat) -> some View {
        HStack(alignment: .top, spacing: Self.between) {
            ForEach(line.items) { item in
                card(item, width).opacity(strength).card(CardKey(row: gridRow, card: item.id), focus)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .focusSection()
        .id(line.id)
        .onAppear {
            lastLine = max(lastLine, line.id)
            read()
        }
    }

    /// Reads on while the last line shown is near the end and there is more.
    private func read() {
        guard let more, reading == nil, lastLine >= (items.count - 1) / columns - Self.ahead else { return }
        readings += 1
        let mine = readings
        reading = mine
        Task {
            let came = await more()
            guard reading == mine else { return }
            reading = nil
            if came { read() }
        }
    }
}

extension CardGrid where Head == EmptyView, Foot == EmptyView {
    init(items: [Item], columns: Int, places: PagePlaces, focus: FocusState<CardKey?>.Binding, more: (() async -> Bool)? = nil,
         @ViewBuilder card: @escaping (Item, CGFloat) -> Card) {
        self.init(items: items, columns: columns, places: places, focus: focus, more: more, card: card, head: { EmptyView() }, foot: { EmptyView() })
    }
}
