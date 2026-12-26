import SwiftUI

/// A whole catalog as a grid. More titles load as you scroll down, when the add-on allows paging.
struct SeeAllScreen: View {
    let row: HomeRow

    var body: some View {
        VStack(alignment: .leading, spacing: dp(12)) {
            HStack(alignment: .lastTextBaseline, spacing: dp(14)) {
                Text(row.name).font(MoriviaText.display).foregroundStyle(.white)
                Text(typeLabel(row.catalog.type) + "  ·  " + row.addon.name)
                    .font(MoriviaText.body)
                    .foregroundStyle(MoriviaColors.textTertiary)
            }
            .lineLimit(1)
            .padding(.horizontal, dp(48))
            .padding(.top, dp(36))
            CatalogGrid(row: row)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
    }
}

/**
 * A catalog's titles as a grid, loading more at the end. A row with a fixed list ([fixed]) just shows it. Back from a title's
 * page lands on that title again; otherwise the grid starts at the first one, and takes focus there with [takesFocus].
 */
struct CatalogGrid: View {
    let row: HomeRow
    var fixed = false
    var takesFocus = true
    @Environment(AppModel.self) private var app
    @State private var items: [MetaPreview]
    @State private var ended: Bool
    @State private var places: PagePlaces
    @FocusState private var focus: CardKey?

    init(row: HomeRow, fixed: Bool = false, takesFocus: Bool = true) {
        self.row = row
        self.fixed = fixed
        self.takesFocus = takesFocus
        _items = State(initialValue: row.items)
        _ended = State(initialValue: fixed || !row.catalog.supports("skip"))
        let left = PageMemory.cards[row.id].flatMap { key in row.items.contains { $0.id == key.card } ? key : nil }
        _places = State(initialValue: PagePlaces(start: left))
    }

    var body: some View {
        CardGrid(items: items, columns: posterColumnCount(app.settings), places: places, focus: $focus, more: ended ? nil : readOn) { item, width in
            PosterCard(item: item, width: width)
        }
        .cardPage(places, $focus)
        .onChange(of: focus) { _, now in if let now { PageMemory.cards[row.id] = now } }
        .task {
            guard let first = items.first else { return }
            places.home = CardKey(row: gridRow, card: first.id)
            if takesFocus { await takeFocus({ focus != nil }, { focus = places.last ?? places.home }) }
        }
    }

    /// The next page; false when there is no more.
    private func readOn() async -> Bool {
        let page = row.extras.map { ($0.name, $0.value) } + [("skip", String(items.count))]
        let found = (try? await app.addons.catalog(row.addon, row.catalog, extras: page)) ?? []
        let known = Set(items.map(\.id))
        let fresh = found.filter { !known.contains($0.id) }
        if fresh.isEmpty { ended = true } else { items += fresh }
        return !fresh.isEmpty
    }
}
