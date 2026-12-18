import SwiftUI

/// The Movies or Series tab: the hero as on Home, then every row of that type that Home shows, in its order.
struct BrowseScreen: View {
    let type: String
    let title: String
    @Environment(AppModel.self) private var app

    var body: some View {
        Group {
            switch app.home {
            case .ready(_, let all, let revision):
                let rows: [HomeRow] = all.filter { $0.catalog.type == type }
                let hero: [MetaPreview] = app.settings.showHero ? app.heroOf(rows.map { (app.catalogKey($0.addon, $0.catalog), $0.items) }) : []
                HeroPage(hero: hero, spacing: dp(28)) {
                    if hero.isEmpty {
                        Text(title).font(MoriviaText.display).foregroundStyle(.white).padding(.leading, dp(48))
                    }
                    if rows.isEmpty {
                        Text(L("discover_no_sources")).font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary)
                            .padding(.horizontal, dp(48))
                    }
                    ForEach(rows) { row in CatalogRow(row: row, showType: false) }
                }
                .id("\(type)|\(revision)")
            case .loading:
                MoriviaSpinner().frame(maxWidth: .infinity, maxHeight: .infinity)
            default:
                VStack(alignment: .leading, spacing: dp(18)) {
                    Text(title).font(MoriviaText.display).foregroundStyle(.white)
                    Text(L("discover_no_sources")).font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary)
                }
                .padding(.leading, dp(48))
                .padding(.top, dp(36))
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
                .focusable()
            }
        }
        // Movies and Series show Home's rows, so Home is built when they open first.
        .task(id: "\(app.addons.revision)|\(app.settings.catalogArrangement)") { app.loadHome() }
    }
}

private let allChoice = "\u{0}all"

private enum DiscoverPicker {
    case type, genre, year
}

/// The Discover tab: choose a type and a genre, and browse the titles of every catalog of that type as a grid.
struct DiscoverScreen: View {
    @Environment(AppModel.self) private var app
    @State private var picker: DiscoverPicker?

    var body: some View {
        let model: DiscoverModel = app.discover
        let sources: [BrowseSource] = model.sources
        let genres: [String] = model.genres(sources)
        let years: [String] = model.years(sources)
        let height: CGFloat = app.settings.rowCardHeight
        let wide: Bool = app.settings.landscapeCards
        ScrollView(.vertical) {
            VStack(alignment: .leading, spacing: 0) {
                Text(L("tab_discover")).font(MoriviaText.display).foregroundStyle(.white)
                Spacer().frame(height: dp(18))
                if let type = model.type {
                    HStack(spacing: dp(14)) {
                        FilterChip(label: L("discover_type"), value: typeLabel(type)) { picker = .type }
                        if !genres.isEmpty {
                            FilterChip(label: L("discover_genre"), value: model.genre.map(genreLabel) ?? L("discover_all_genres")) { picker = .genre }
                        }
                        if !years.isEmpty {
                            FilterChip(label: L("discover_year"), value: model.year ?? L("discover_all_years")) { picker = .year }
                        }
                    }
                    .focusSection()
                } else if sources.isEmpty {
                    Text(L("discover_no_sources")).font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary)
                }
                Spacer().frame(height: dp(30))
                if let pager = model.pager {
                    LazyVGrid(columns: [GridItem(.adaptive(minimum: wide ? height * 16 / 9 : height * 2 / 3), spacing: dp(18))],
                              alignment: .leading, spacing: dp(22)) {
                        ForEach(Array(pager.items.enumerated()), id: \.element.id) { index, item in
                            PosterCard(item: item, height: height) { app.openTitle(item) }
                                .onAppear {
                                    // The next page is asked for as the last rows come near.
                                    if index >= pager.items.count - 12 && !pager.ended && !pager.loading {
                                        Task { await pager.loadMore() }
                                    }
                                }
                        }
                    }
                    if pager.loading {
                        MoriviaSpinner().frame(maxWidth: .infinity).padding(dp(24))
                    } else if pager.items.isEmpty {
                        Text(L(pager.failed ? "discover_failed" : "discover_empty"))
                            .font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary)
                    }
                }
            }
            .padding(.horizontal, dp(48))
            .padding(.top, dp(36))
            .padding(.bottom, dp(48))
        }
        .scrollClipDisabled()
        .task(id: "\(app.addons.revision)|\(app.tmdb.revision)") { model.ensure() }
        .overlay {
            if let picker { dialog(picker, model, sources, genres, years) }
        }
    }

    /// Genres Morivia knows are shown in the app's language; any other genre as the add-on names it.
    private func genreLabel(_ genre: String) -> String {
        guard let key = TmdbStore.genreNames[genre] else { return genre }
        return L(key)
    }

    @ViewBuilder
    private func dialog(_ which: DiscoverPicker, _ model: DiscoverModel, _ sources: [BrowseSource], _ genres: [String], _ years: [String]) -> some View {
        switch which {
        case .type:
            ChoiceDialog(title: L("discover_type"), choices: BrowseSource.types(sources).map { Choice(id: $0, label: typeLabel($0)) },
                         selected: model.type, onDismiss: { picker = nil }) { picked in
                picker = nil
                model.chooseType(picked)
            }
        case .genre:
            ChoiceDialog(title: L("discover_genre"),
                         choices: [Choice(id: allChoice, label: L("discover_all_genres"))] + genres.map { Choice(id: $0, label: genreLabel($0)) },
                         selected: model.genre ?? allChoice, onDismiss: { picker = nil }) { picked in
                picker = nil
                model.chooseGenre(picked == allChoice ? nil : picked)
            }
        case .year:
            ChoiceDialog(title: L("discover_year"),
                         choices: [Choice(id: allChoice, label: L("discover_all_years"))] + years.map { Choice(id: $0, label: $0) },
                         selected: model.year ?? allChoice, onDismiss: { picker = nil }) { picked in
                picker = nil
                model.chooseYear(picked == allChoice ? nil : picked)
            }
        }
    }
}

/// A filter as a glass pill: a small label over the value, with a chevron. White in focus.
struct FilterChip: View {
    let label: String
    let value: String
    let action: () -> Void

    var body: some View {
        FocusButton(action: action) { focused in
            let ink: Color = focused ? MoriviaColors.inkDark : .white
            HStack(spacing: dp(14)) {
                VStack(alignment: .leading, spacing: 0) {
                    Text(label).font(MoriviaText.small)
                        .foregroundStyle(focused ? MoriviaColors.inkDark.opacity(0.6) : MoriviaColors.textTertiary).lineLimit(1)
                    Text(value).font(MoriviaText.body).foregroundStyle(ink).lineLimit(1)
                }
                Image(systemName: "chevron.down").font(.system(size: dp(14), weight: .semibold)).foregroundStyle(ink)
            }
            .padding(.leading, dp(26))
            .padding(.trailing, dp(20))
            .frame(height: dp(60))
            .background(Capsule().fill(focused ? Color.white : MoriviaColors.glassButton))
            .animation(.easeOut(duration: focusDuration), value: focused)
        }
    }
}
