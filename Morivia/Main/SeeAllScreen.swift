import SwiftUI

/// Posters per row in a grid, as on Android: landscape cards are wider, so fewer of them fit.
@MainActor
func posterColumnCount(_ settings: ProfileSettings) -> Int { settings.landscapeCards ? 4 : 6 }

/// The columns of a grid of title cards, with the spacing every grid of the app uses.
@MainActor
func posterGridColumns(_ settings: ProfileSettings) -> [GridItem] {
    Array(repeating: GridItem(.flexible(), spacing: dp(18), alignment: .top), count: posterColumnCount(settings))
}

/// The width of one card in a grid of [columns] across [total] points, after the side padding and the gaps.
func posterGridCardWidth(total: CGFloat, columns: Int, sidePadding: CGFloat) -> CGFloat {
    let count: CGFloat = CGFloat(max(columns, 1))
    let gaps: CGFloat = dp(18) * (count - 1)
    let room: CGFloat = total - sidePadding * 2 - gaps
    return max(dp(60), floor(room / count))
}

/// A whole catalog as a grid. More titles load as you scroll down, when the add-on allows paging. The port of
/// `SeeAllScreen`.
struct SeeAllScreen: View {
    let row: HomeRow
    @Environment(AppModel.self) private var app

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack(alignment: .lastTextBaseline, spacing: dp(14)) {
                Text(row.name).font(MoriviaText.display).foregroundStyle(.white).lineLimit(1)
                Text(typeLabel(row.catalog.type) + "  ·  " + row.addon.name)
                    .font(MoriviaText.body)
                    .foregroundStyle(MoriviaColors.textTertiary)
                    .lineLimit(1)
            }
            .padding(.horizontal, dp(48))
            .padding(.top, dp(36))
            Spacer().frame(height: dp(12))
            CatalogGrid(row: row)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .onExitCommand { app.seeAll = nil }
    }
}

/// A catalog's titles as a grid, loading more at the end. A row with a fixed list ([fixed]) just shows it.
struct CatalogGrid: View {
    let row: HomeRow
    var fixed = false
    var takeFocus = true
    var extras: [(String, String)] = []
    @Environment(AppModel.self) private var app
    @State private var items: [MetaPreview] = []
    @State private var loading = false
    @State private var ended = false
    @State private var loadedFor = ""
    @FocusState private var focus: String?

    var body: some View {
        let settings = app.settings
        let columns: Int = posterColumnCount(settings)
        GeometryReader { geo in
            let width: CGFloat = posterGridCardWidth(total: geo.size.width, columns: columns, sidePadding: dp(48))
            ScrollView(.vertical) {
                LazyVGrid(columns: posterGridColumns(settings), alignment: .leading, spacing: dp(22)) {
                    ForEach(Array(items.enumerated()), id: \.element.id) { index, item in
                        PosterCard(item: item, width: width, onFocused: { SeeAllMemory.focus[row.id] = item.id }) { app.openTitle(item) }
                            .focused($focus, equals: item.id)
                            .onAppear { if index >= items.count - columns * 2 { more() } }
                    }
                    if loading {
                        MoriviaSpinner(size: dp(26))
                            .frame(maxWidth: .infinity)
                            .padding(dp(16))
                    }
                }
                .padding(.horizontal, dp(48))
                .padding(.top, dp(12))
                .padding(.bottom, dp(48))
            }
            .scrollClipDisabled()
        }
        .task(id: row.id) {
            guard loadedFor != row.id else { return }
            loadedFor = row.id
            items = row.items
            ended = fixed || !row.catalog.supports("skip")
            // Back from a title's page lands on that title again; otherwise the grid starts at the first one.
            let restore: String? = SeeAllMemory.focus[row.id]
            if let restore, items.contains(where: { $0.id == restore }) {
                focus = restore
            } else if takeFocus, let first = items.first {
                focus = first.id
            }
            if items.count < columns * 2 { more() }
        }
    }

    /// Asks for the next page when the last visible title is near the end of what we have.
    private func more() {
        if ended || loading { return }
        loading = true
        let store: AddonStore = app.addons
        let page: [(String, String)] = extras + [("skip", String(items.count))]
        Task {
            let found: [MetaPreview] = (try? await store.catalog(row.addon, row.catalog, extras: page)) ?? []
            let known: Set<String> = Set(items.map(\.id))
            let fresh: [MetaPreview] = found.filter { !known.contains($0.id) }
            if fresh.isEmpty { ended = true } else { items += fresh }
            loading = false
        }
    }
}

/// Which card had focus in each catalog grid, so Back from a title lands on it again.
@MainActor
enum SeeAllMemory {
    static var focus: [String: String] = [:]
}
