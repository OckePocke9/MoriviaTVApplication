import SwiftUI

extension AppModel {
    /// The collection behind [row]; nil for a catalog's row, or once the collection is gone.
    func collection(of row: HomeRow) -> TitleCollection? {
        row.collectionId.flatMap { id in collections.collections.first { $0.id == id } }
    }

    /// The folder cards of a collection's row on Home; none when it is an ordinary row of titles.
    func folderIds(_ row: HomeRow) -> [String] {
        guard let mine = collection(of: row), !mine.folders.isEmpty, row.folderId == nil else { return [] }
        return (mine.catalogs.isEmpty ? [] : [CollectionStore.allFolder]) + mine.folders.map(\.id)
    }
}

/// A collection with folders on Home: one card per folder, and one for the collection's own catalogs when it has any.
struct FolderRow: View {
    let row: HomeRow
    let focus: FocusState<CardKey?>.Binding
    @Environment(AppModel.self) private var app

    var body: some View {
        if let mine = app.collection(of: row) {
            let ids = app.folderIds(row)
            VStack(alignment: .leading, spacing: dp(2)) {
                Text(row.name).font(MoriviaText.rowTitle).foregroundStyle(.white).padding(.leading, dp(48))
                CardRow(id: row.id, first: ids.first, focus: focus, spacing: dp(20), above: dp(16)) {
                    ForEach(ids, id: \.self) { id in
                        let folder = mine.folders.first { $0.id == id }
                        let name = folder?.title ?? L("collections_all")
                        // "Catalogs: 3": reads right for every number in every language.
                        let count = L("count_label", L("collections_catalogs"), (folder?.catalogs ?? mine.catalogs).count)
                        FolderCard(name: name, detail: count, picture: mine.backdrop, glow: mine.glow) { open(id, name) }
                            .card(CardKey(row: row.id, card: id), focus)
                    }
                }
            }
        }
    }

    private func open(_ id: String, _ name: String) {
        var folder = row
        folder.folderId = id
        folder.title = name
        app.seeAll = folder
    }
}

/// A folder's card: the collection's picture (or the theme colour), the folder's name and how many catalogs it has.
private struct FolderCard: View {
    let name: String
    let detail: String
    let picture: String?
    let glow: Bool
    let action: () -> Void
    @Environment(AppModel.self) private var app
    @Environment(\.moriviaTheme) private var theme
    @Environment(\.moriviaSurfaces) private var surfaces

    var body: some View {
        FocusButton(action: action) { focused in
            let shape = RoundedRectangle(cornerRadius: dp(14))
            ZStack(alignment: .bottomLeading) {
                shape.fill(focused ? MoriviaColors.glassFocus : surfaces.cardRest)
                art
                VStack(alignment: .leading, spacing: dp(2)) {
                    Text(name).font(MoriviaText.heading).foregroundStyle(.white).lineLimit(2)
                    Text(detail).font(MoriviaText.small).foregroundStyle(Color.white.opacity(0.7)).lineLimit(1)
                }
                .padding(dp(14))
            }
            .frame(width: dp(236), height: dp(132))
            .clipShape(shape)
            // The border stays visible above the picture.
            .overlay(shape.strokeBorder(focused ? Color.white : Color.clear, lineWidth: dp(2)))
            .background { rings(focused && glow) }
            .scaleEffect(focusZoom(focused, 1.06, reduce: app.settings.reduceMotion))
        }
        .frame(width: dp(236), height: dp(132))
    }

    @ViewBuilder
    private var art: some View {
        if let picture {
            CachedPicture(url: picture)
            LinearGradient(stops: [
                .init(color: .clear, location: 0.3),
                .init(color: Color.black.opacity(0.85), location: 1),
            ], startPoint: .top, endPoint: .bottom)
        } else {
            LinearGradient(colors: [theme.accent.opacity(0.28), .clear], startPoint: .topLeading, endPoint: .bottomTrailing)
        }
    }

    /// Soft rings in the theme colour that fade outwards.
    @ViewBuilder
    private func rings(_ shown: Bool) -> some View {
        if shown {
            ZStack {
                ForEach(1...9, id: \.self) { i in
                    let spread: CGFloat = CGFloat(i) * dp(1.6)
                    RoundedRectangle(cornerRadius: dp(14) + spread)
                        .fill(theme.accent.opacity(0.075))
                        .padding(-spread)
                }
            }
        }
    }
}

// MARK: - The collection's page

/// A collection or one of its folders, shown as a grid, rows or tabs.
struct CollectionScreen: View {
    let row: HomeRow
    @Environment(AppModel.self) private var app
    @Environment(\.moriviaSurfaces) private var surfaces
    @State private var lists: [HomeRow]?

    var body: some View {
        if let mine = app.collection(of: row) {
            let keys = mine.folders.first { $0.id == row.folderId }?.catalogs ?? mine.catalogs
            page(mine).task(id: keys) { await read(keys) }
        } else {
            Color.clear.onAppear { app.seeAll = nil }
        }
    }

    private func page(_ mine: TitleCollection) -> some View {
        ZStack(alignment: .topLeading) {
            if let backdrop = mine.backdrop { picture(backdrop) }
            VStack(alignment: .leading, spacing: dp(12)) {
                HStack(alignment: .lastTextBaseline, spacing: dp(14)) {
                    Text(row.name).font(MoriviaText.display).foregroundStyle(.white)
                    if row.folderId != nil {
                        Text(mine.title).font(MoriviaText.body).foregroundStyle(MoriviaColors.textTertiary)
                    }
                }
                .lineLimit(1)
                .padding(.horizontal, dp(48))
                .padding(.top, mine.backdrop != nil ? dp(76) : dp(36))
                titles(mine).frame(maxWidth: .infinity, maxHeight: .infinity)
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
    }

    @ViewBuilder
    private func titles(_ mine: TitleCollection) -> some View {
        if let lists {
            if lists.isEmpty {
                Text(L("collections_empty")).font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary)
            } else if mine.view == TitleCollection.viewRows {
                CollectionRows(page: row.id, lists: lists)
            } else if mine.view == TitleCollection.viewTabs {
                CollectionTabs(row: row, lists: lists, combine: mine.combine)
            } else {
                CatalogGrid(row: together(row, lists), fixed: true)
            }
        } else {
            MoriviaSpinner()
        }
    }

    /// The collection's picture behind the heading; it melts into the page and the side menu instead of ending in a hard edge.
    private func picture(_ url: String) -> some View {
        let page = surfaces.background
        return CachedPicture(url: url)
            .overlay(LinearGradient(colors: [page.opacity(0.35), page], startPoint: .top, endPoint: .bottom))
            .overlay(startToEnd([.init(color: page, location: 0), .init(color: page.opacity(0), location: 0.2)]))
            .frame(height: dp(250))
            .ignoresSafeArea()
    }

    /// Reads the lists; ones read before show at once, as when Back comes from a title.
    private func read(_ keys: [String]) async {
        let place = row.id + "|" + keys.joined(separator: ",")
        if let kept = app.collections.loadedLists[place] {
            lists = kept
            return
        }
        lists = nil
        let all = app.collectionCatalogs()
        let sources = keys.compactMap { key in all.first { app.catalogKey($0.0, $0.1) == key } }
        let addons = app.addons, row = row
        var read = [HomeRow?](repeating: nil, count: sources.count)
        await withTaskGroup(of: (Int, HomeRow?).self) { group in
            for (i, source) in sources.enumerated() {
                group.addTask { @MainActor in
                    guard let titles = try? await addons.rowTitles(source.0, source.1), !titles.isEmpty else { return (i, nil) }
                    return (i, HomeRow(addon: source.0, catalog: source.1, items: titles, parent: row))
                }
            }
            for await (i, one) in group { read[i] = one }
        }
        guard !Task.isCancelled else { return }
        let found = read.compactMap { $0 }
        if !found.isEmpty { app.collections.loadedLists[place] = found }
        lists = found
    }
}

/// [row] with the titles of every list in turn, each title once.
private func together(_ row: HomeRow, _ lists: [HomeRow], title: String? = nil) -> HomeRow {
    var all = row
    all.items = titlesTogether(lists.map(\.items))
    if let title { all.title = title }
    return all
}

private struct CollectionRows: View {
    let lists: [HomeRow]
    private let page: String
    @State private var places: PagePlaces
    @FocusState private var focus: CardKey?

    init(page: String, lists: [HomeRow]) {
        self.page = page
        self.lists = lists
        let places = PagePlaces(start: PageMemory.cards[page])
        places.home = lists.first.map { CardKey(row: $0.id, card: $0.items.first?.id ?? "") }
        _places = State(initialValue: places)
    }

    var body: some View {
        RowsPage(places: places, spacing: dp(26), top: dp(8), bottom: dp(48)) {
            ForEach(lists) { CatalogRow(row: $0, focus: $focus) }
        }
        .cardPage(places, $focus)
        .onChange(of: focus) { _, now in if let now { PageMemory.cards[page] = now } }
        .task { await takeFocus({ focus != nil }, { focus = places.last ?? places.home }) }
    }
}

private struct CollectionTabs: View {
    let row: HomeRow
    let lists: [HomeRow]
    let combine: Bool
    @State private var picked = 0
    /// Only the first showing moves focus into the grid; picking a tab keeps focus on the tab.
    @State private var changed = false
    @State private var places = PagePlaces()
    @FocusState private var focus: CardKey?

    private static let id = "tabs"
    private var combined: Bool { combine && lists.count > 1 }

    var body: some View {
        let tabs = (combined ? [together(row, lists, title: L("collections_all"))] : []) + lists
        let at = min(picked, tabs.count - 1)
        VStack(alignment: .leading, spacing: 0) {
            CardRow(id: Self.id, first: tabs.first?.id, focus: $focus, spacing: dp(10), above: dp(4)) {
                ForEach(Array(tabs.enumerated()), id: \.element.id) { i, tab in
                    let repeated = tabs.filter { $0.name == tab.name }.count > 1
                    SelectChip(text: repeated ? tab.name + " · " + typeLabel(tab.catalog.type) : tab.name, selected: i == at) {
                        changed = true
                        picked = i
                    }
                    .card(CardKey(row: Self.id, card: tab.id), $focus)
                }
            }
            .cardPage(places, $focus)
            CatalogGrid(row: tabs[at], fixed: combined && at == 0, takesFocus: !changed).id(tabs[at].id)
        }
    }
}
