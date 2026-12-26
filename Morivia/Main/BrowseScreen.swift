import SwiftUI

/// The Movies or Series tab: the hero as on Home, then every row of that type that Home shows, in its order.
struct BrowseScreen: View {
    let type: String
    let title: String
    @Environment(AppModel.self) private var app
    @State private var heroWaited = false
    @State private var today = AppModel.dayNow()

    /**
     * How long the hero waits for the catalogs it is drawn from. It opens on its real first title then, instead of showing
     * another one first while the rows arrive in a different order.
     */
    private static let heroWait: Duration = .seconds(4)
    private static let gap = dp(28)

    /// The catalogs the hero is drawn from: those chosen for it, else the first two.
    private func heroRows(_ rows: [BrowseRow]) -> [BrowseRow] {
        let chosen = rows.filter { app.settings.heroCatalogs.contains($0.id) }
        return chosen.isEmpty ? Array(rows.prefix(2)) : chosen
    }

    /// The hero follows Home's settings: shown or not, and from the catalogs chosen for it.
    private func hero(_ rows: [BrowseRow]) -> [MetaPreview] {
        let hide = app.settings.hideUnreleased
        return app.heroOf(rows.filter { !$0.pager.items.isEmpty }.map { row in
            (row.id, hide ? row.pager.items.filter { !$0.unreleased(today) } : row.pager.items)
        })
    }

    var body: some View {
        let rows = app.browse.rows(type)
        let ready = heroWaited || heroRows(rows).allSatisfy(\.settled)
        let hero = app.settings.showHero && ready ? hero(rows) : []
        let coming = app.settings.showHero && !ready
        let first = rows.first.flatMap { row in row.pager.items.first.map { CardKey(row: home(row).id, card: $0.id) } }
        HeroPage(hero: hero, tab: type == "movie" ? .movies : .series, spacing: Self.gap, heroComing: coming, start: first) { focus in
            if hero.isEmpty && !coming {
                Text(title).font(MoriviaText.display).foregroundStyle(.white).padding(.leading, dp(48))
            }
            if rows.isEmpty {
                Text(L("discover_no_sources")).font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary)
                    .padding(.horizontal, dp(48))
            }
            ForEach(rows) { row in
                Group {
                    if !row.pager.items.isEmpty {
                        CatalogRow(row: home(row), focus: focus, showType: false)
                    } else if !row.pager.ended {
                        placeholder(row)
                    } else {
                        // Nothing is seen of it, not even its gap, but it can be asked for again.
                        Color.clear.frame(height: 0).padding(.bottom, -Self.gap)
                    }
                }
                .task { await row.fill() }
            }
        }
        .task {
            try? await Task.sleep(for: Self.heroWait)
            if !Task.isCancelled { heroWaited = true }
        }
    }

    private func home(_ row: BrowseRow) -> HomeRow { HomeRow(addon: row.source.addon, catalog: row.source.catalog, items: row.pager.items) }

    /// A row not read yet: its name, and a spinner where its cards will be.
    private func placeholder(_ row: BrowseRow) -> some View {
        VStack(alignment: .leading, spacing: dp(10)) {
            Text(row.source.catalog.name).font(MoriviaText.rowTitle).foregroundStyle(.white).padding(.leading, dp(48))
            MoriviaSpinner(size: dp(26)).frame(maxWidth: .infinity).frame(height: app.settings.rowCardHeight + dp(16))
        }
    }
}
