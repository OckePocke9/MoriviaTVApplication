import SwiftUI

/// "Catalogs: 3": reads right for every number in every language.
private func folderCount(_ count: Int) -> String { L("count_label", L("collections_catalogs"), count) }

// MARK: - Home rows

/// The collections' rows on Home: those shown above the add-on rows ([above] true) or those below them.
struct CollectionHomeRows: View {
    let above: Bool
    @Environment(AppModel.self) private var app

    var body: some View {
        let rows: [CollectionHomeRow] = app.collections.homeRows.filter { $0.pinned == above }
        ForEach(rows) { row in
            if row.hasFolders {
                CollectionFolderRow(row: row)
            } else {
                CollectionTitlesRow(row: row)
            }
        }
    }
}

/// A collection's titles on Home, as a catalog row; "Show all" opens the collection in its own view.
private struct CollectionTitlesRow: View {
    let row: CollectionHomeRow
    @Environment(AppModel.self) private var app

    var body: some View {
        let settings: ProfileSettings = app.settings
        VStack(alignment: .leading, spacing: dp(10)) {
            Text(row.title).font(MoriviaText.rowTitle).foregroundStyle(.white)
                .padding(.leading, dp(48))
            ScrollView(.horizontal) {
                LazyHStack(spacing: dp(16)) {
                    ForEach(row.items.prefix(rowTitlesMax)) { item in
                        PosterCard(item: item) { app.openTitle(item) }
                    }
                    SeeAllCard(height: settings.rowCardHeight) {
                        app.collections.page = CollectionPage(collectionId: row.collectionId, folderId: nil, title: row.title)
                    }
                }
                .padding(.horizontal, dp(48))
                .padding(.vertical, dp(8))
            }
            .scrollClipDisabled()
            .focusSection()
        }
        .onAppear { PictureCache.shared.prefetch(row.items.prefix(8).compactMap(\.poster)) }
    }
}

/// A collection with folders on Home: one card per folder, and one for the collection's own catalogs when it has any.
private struct CollectionFolderRow: View {
    let row: CollectionHomeRow
    @Environment(AppModel.self) private var app

    var body: some View {
        if let c = app.collections.collections.first(where: { $0.id == row.collectionId }) {
            let ids: [String] = (c.catalogs.isEmpty ? [] : [CollectionStore.allFolder]) + c.folders.map(\.id)
            VStack(alignment: .leading, spacing: dp(2)) {
                Text(row.title).font(MoriviaText.rowTitle).foregroundStyle(.white)
                    .padding(.leading, dp(48))
                ScrollView(.horizontal) {
                    LazyHStack(spacing: dp(20)) {
                        ForEach(ids, id: \.self) { id in
                            let folder: CollectionFolder? = c.folders.first { $0.id == id }
                            let name: String = folder?.title ?? L("collections_all")
                            let count: Int = (folder?.catalogs ?? c.catalogs).count
                            FolderCard(name: name, detail: folderCount(count), picture: c.backdrop, glow: c.glow) {
                                app.collections.page = CollectionPage(collectionId: c.id, folderId: id, title: name)
                            }
                        }
                    }
                    .padding(.horizontal, dp(48))
                    .padding(.vertical, dp(16))
                }
                .scrollClipDisabled()
                .focusSection()
            }
        }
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
            .animation(.easeOut(duration: focusDuration), value: focused)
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

/// A collection or one of its folders, shown as a grid, rows or tabs. The port of `CollectionScreen`.
struct CollectionScreen: View {
    let page: CollectionPage
    @Environment(AppModel.self) private var app
    @Environment(\.moriviaSurfaces) private var surfaces
    @Environment(\.layoutDirection) private var direction
    @State private var lists: [HomeRow]?

    var body: some View {
        let store: CollectionStore = app.collections
        Group {
            if let c = store.collections.first(where: { $0.id == page.collectionId }) {
                content(c)
            } else {
                Color.clear.onAppear { store.page = nil }
            }
        }
        .onExitCommand { store.page = nil }
    }

    private func keysOf(_ c: TitleCollection) -> [String] {
        let folder: CollectionFolder? = c.folders.first { $0.id == page.folderId }
        return folder?.catalogs ?? c.catalogs
    }

    @ViewBuilder
    private func content(_ c: TitleCollection) -> some View {
        let keys: [String] = keysOf(c)
        let cacheKey: String = page.key + "|" + keys.joined(separator: ",")
        ZStack(alignment: .topLeading) {
            if let backdrop = c.backdrop {
                header(backdrop)
            }
            VStack(alignment: .leading, spacing: 0) {
                HStack(alignment: .lastTextBaseline, spacing: dp(14)) {
                    Text(page.title).font(MoriviaText.display).foregroundStyle(.white)
                    if page.folderId != nil {
                        Text(c.title).font(MoriviaText.body).foregroundStyle(MoriviaColors.textTertiary)
                    }
                }
                .padding(.horizontal, dp(48))
                .padding(.top, c.backdrop != nil ? dp(76) : dp(36))
                Spacer().frame(height: dp(12))
                shown(c)
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .task(id: cacheKey) { await load(keys, cacheKey) }
    }

    /// The collection's picture at the top, melting into the page below and into the side menu on the left.
    private func header(_ url: String) -> some View {
        let tint: Color = surfaces.background
        return ZStack {
            CachedPicture(url: url)
            LinearGradient(colors: [tint.opacity(0.35), tint], startPoint: .top, endPoint: .bottom)
            LinearGradient(stops: [
                .init(color: tint, location: 0),
                .init(color: tint.opacity(0), location: 0.2),
            ], startPoint: direction == .rightToLeft ? .trailing : .leading, endPoint: direction == .rightToLeft ? .leading : .trailing)
        }
        .frame(maxWidth: .infinity)
        .frame(height: dp(250))
        .clipped()
    }

    @ViewBuilder
    private func shown(_ c: TitleCollection) -> some View {
        if let lists {
            if lists.isEmpty {
                Text(L("collections_empty")).font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary)
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                    .focusable()
            } else if c.view == TitleCollection.viewRows {
                ScrollView(.vertical) {
                    LazyVStack(alignment: .leading, spacing: dp(26)) {
                        ForEach(lists) { list in CatalogRow(row: list) }
                    }
                    .padding(.top, dp(8))
                    .padding(.bottom, dp(48))
                }
                .scrollClipDisabled()
            } else if c.view == TitleCollection.viewTabs {
                CollectionTabs(pageKey: page.key, lists: lists, combine: c.combine)
            } else {
                CollectionGrid(items: titlesTogether(lists.map(\.items)), source: nil)
                    .id(page.key)
            }
        } else {
            MoriviaSpinner().frame(maxWidth: .infinity, maxHeight: .infinity)
        }
    }

    private func load(_ keys: [String], _ cacheKey: String) async {
        let store: CollectionStore = app.collections
        if let cached = store.loadedLists[cacheKey] {
            lists = cached
            return
        }
        lists = nil
        let all: [(Addon, AddonCatalog)] = app.collectionCatalogs()
        let sources: [(Addon, AddonCatalog)] = keys.compactMap { key in all.first { collectionCatalogKey($0.0, $0.1) == key } }
        let addonStore: AddonStore = app.addons
        var loaded = [HomeRow?](repeating: nil, count: sources.count)
        await withTaskGroup(of: (Int, HomeRow?).self) { group in
            for (i, source) in sources.enumerated() {
                group.addTask { @MainActor in
                    let items: [MetaPreview]? = try? await addonStore.rowTitles(source.0, source.1)
                    guard let items, !items.isEmpty else { return (i, nil) }
                    return (i, HomeRow(addon: source.0, catalog: source.1, items: items))
                }
            }
            for await (i, row) in group { loaded[i] = row }
        }
        guard !Task.isCancelled else { return }
        let found: [HomeRow] = loaded.compactMap { $0 }
        if !found.isEmpty { store.loadedLists[cacheKey] = found }
        lists = found
    }
}

/// A tab of the tabs view: every catalog together, or one catalog.
private struct CollectionTab: Identifiable {
    let id: Int
    let label: String
    let items: [MetaPreview]
    /// The catalog this tab shows, so more of it can be read; nil for every catalog together.
    let source: HomeRow?
}

private struct CollectionTabs: View {
    let pageKey: String
    let lists: [HomeRow]
    let combine: Bool
    @State private var picked = 0

    private var tabs: [CollectionTab] {
        var out: [CollectionTab] = []
        if combine && lists.count > 1 {
            out.append(CollectionTab(id: 0, label: L("collections_all"), items: titlesTogether(lists.map(\.items)), source: nil))
        }
        for list in lists {
            let repeated: Bool = lists.filter { $0.name == list.name }.count > 1
            let label: String = repeated ? list.name + " · " + typeLabel(list.catalog.type) : list.name
            out.append(CollectionTab(id: out.count, label: label, items: list.items, source: list))
        }
        return out
    }

    var body: some View {
        let all: [CollectionTab] = tabs
        let index: Int = min(max(picked, 0), all.count - 1)
        VStack(alignment: .leading, spacing: dp(18)) {
            ScrollView(.horizontal) {
                LazyHStack(spacing: dp(10)) {
                    ForEach(all) { tab in
                        SelectChip(text: tab.label, selected: tab.id == index) { picked = tab.id }
                    }
                }
                .padding(.horizontal, dp(48))
                .padding(.vertical, dp(4))
            }
            .scrollClipDisabled()
            .focusSection()
            CollectionGrid(items: all[index].items, source: all[index].source)
                .id("\(pageKey)|\(index)")
        }
    }
}

/// Titles as a grid. A grid of one catalog ([source]) reads more as the last titles come near, when the add-on can.
private struct CollectionGrid: View {
    let items: [MetaPreview]
    let source: HomeRow?
    @Environment(AppModel.self) private var app
    @State private var shown: [MetaPreview] = []
    @State private var loading = false
    @State private var ended = false
    @State private var started = false

    var body: some View {
        let height: CGFloat = app.settings.rowCardHeight
        let wide: Bool = app.settings.landscapeCards
        let minimum: CGFloat = wide ? height * 16 / 9 : height * 2 / 3
        let list: [MetaPreview] = started ? shown : items
        ScrollView(.vertical) {
            LazyVGrid(columns: [GridItem(.adaptive(minimum: minimum), spacing: dp(18))], alignment: .leading, spacing: dp(22)) {
                ForEach(Array(list.enumerated()), id: \.element.id) { index, item in
                    PosterCard(item: item, height: height) { app.openTitle(item) }
                        .onAppear { if index >= list.count - 12 { more() } }
                }
            }
            .padding(.horizontal, dp(48))
            .padding(.top, dp(8))
            if loading {
                MoriviaSpinner().frame(maxWidth: .infinity).padding(dp(24))
            }
            Spacer().frame(height: dp(48))
        }
        .scrollClipDisabled()
        .onAppear {
            if !started {
                shown = items
                started = true
                ended = source == nil || !(source?.catalog.supports("skip") ?? false)
            }
        }
    }

    /// Reads the next page of the catalog, when it has one.
    private func more() {
        guard let source, started, !loading, !ended else { return }
        loading = true
        let skip: String = String(shown.count)
        Task {
            let page: [MetaPreview] = (try? await app.addons.catalog(source.addon, source.catalog, extras: [("skip", skip)])) ?? []
            let known = Set(shown.map(\.id))
            let fresh: [MetaPreview] = page.filter { !known.contains($0.id) }
            if fresh.isEmpty { ended = true } else { shown += fresh }
            loading = false
        }
    }
}
