import SwiftUI

/// The first results of a kind shown in its row; the rest are a "Show all" away.
private let searchRowMost = 30

private enum SearchSpot {
    /// The line with the field and its clear button.
    static let head = "head"
    static let field = CardKey(row: head, card: "field"), clear = CardKey(row: head, card: "clear")
    /// "Clear search history", over the recent searches.
    static let forgetAll = CardKey(row: "recent", card: "all")

    static func again(_ q: String) -> CardKey { CardKey(row: line(q), card: "again") }
    static func forget(_ q: String) -> CardKey { CardKey(row: line(q), card: "forget") }
    private static func line(_ q: String) -> String { "recent|" + q }

    static func kind(_ type: String) -> String { "kind|" + type }
    static let top = "top"
}

/// Old results and recent searches fade out first and the new ones fade in after, never drawn over each other.
private let searchSwap: AnyTransition = {
    let out = 0.16
    return .asymmetric(insertion: .opacity.animation(Soft.eased(0.24).delay(out)), removal: .opacity.animation(Soft.eased(out)))
}()

/**
 * The Search tab: a search field, then the best matches and one row per type. The Apple TV keyboard fills the screen, so a press
 * on the field opens it, never the page by itself; its own dictation is the voice search.
 */
struct SearchScreen: View {
    @Environment(AppModel.self) private var app
    @State private var places: PagePlaces = {
        let made = PagePlaces()
        made.home = SearchSpot.field
        made.staysAtTop = true
        return made
    }()
    @FocusState private var focus: CardKey?
    @State private var typing = false
    /// A recent search was picked: its line goes away with the results, so focus waits for the first of them.
    @State private var awaiting = false

    var body: some View {
        let model = app.search
        let all = model.allShown
        ZStack {
            rows(model)
                .opacity(all == nil ? 1 : 0)
                // The rows keep their place while Show all is open, so Back lands on the card it was opened from.
                .beneath(all != nil)
            if let all { SearchAllGrid(group: all).id(all.type) }
        }
    }

    private func rows(_ model: SearchModel) -> some View {
        let recent = { _ = model.historyVersion; return model.recent() }()
        return RowsPage(places: places, spacing: dp(26), top: dp(36)) {
            head(model)
            switch model.result {
            case .idle:
                if recent.isEmpty {
                    note(L("search_intro"))
                } else {
                    recentHead(model)
                    ForEach(recent, id: \.self) { q in recentLine(q, recent, model) }
                }
            case .noSources:
                note(L("search_no_sources"))
            case .done(let query, let top, let groups):
                if groups.isEmpty && top.isEmpty { note(L("search_none", query)) }
                // The best known movies and series of the name, up to five, with no Show all.
                if !top.isEmpty { row(SearchSpot.top, L("search_top"), top, wide: true) }
                ForEach(groups, id: \.type) { group in
                    row(SearchSpot.kind(group.type), typeLabel(group.type), Array(group.items.prefix(searchRowMost)),
                        showAll: Self.endsInShowAll(group) ? group.type : nil)
                }
            }
        }
        .animation(Soft.motion(), value: model.result)
        .animation(Soft.motion(), value: recent)
        .cardPage(places, $focus)
        .onAppear {
            places.first(SearchSpot.field.card, of: SearchSpot.head)
            if focus == nil { Task { await takeFocus({ focus != nil }, { focus = places.last ?? SearchSpot.field }) } }
        }
        .onChange(of: focus) { _, now in if now?.row == SearchSpot.head { awaiting = false } }
        .onChange(of: model.result) { _, now in
            guard awaiting else { return }
            awaiting = false
            move(to: Self.firstCard(of: now) ?? SearchSpot.field)
        }
        // The Showcase never has the keyboard over it.
        .onChange(of: ShowcaseClock.shared.showing) { _, now in if now { typing = false } }
    }

    /// Movies and Series always end in Show all; other rows when they hold more.
    static func endsInShowAll(_ group: SearchGroup) -> Bool {
        group.items.count > searchRowMost || group.type == "movie" || group.type == "series"
    }

    /// The first result; nil when nothing was found.
    private static func firstCard(of result: SearchResult) -> CardKey? {
        guard case .done(_, let top, let groups) = result else { return nil }
        if let best = top.first { return CardKey(row: SearchSpot.top, card: resultId(best)) }
        return groups.first.flatMap { group in group.items.first.map { CardKey(row: SearchSpot.kind(group.type), card: resultId($0)) } }
    }

    /// Focus goes to [spot], whatever had it; then [after].
    private func move(to spot: CardKey, _ after: @escaping () -> Void = {}) {
        places.remember(spot)
        Task {
            await takeFocus({ focus == spot }, { focus = spot })
            after()
        }
    }

    private func note(_ text: String) -> some View {
        Text(text)
            .font(MoriviaText.body)
            .foregroundStyle(MoriviaColors.textSecondary)
            .padding(.horizontal, dp(48))
            .transition(searchSwap)
    }

    // MARK: The field

    private func head(_ model: SearchModel) -> some View {
        let empty = model.query.isEmpty
        return VStack(alignment: .leading, spacing: dp(18)) {
            Text(L("tab_search")).font(MoriviaText.display).foregroundStyle(.white)
            HStack(spacing: dp(14)) {
                SearchField(text: Binding(get: { model.query }, set: { if $0 != model.query { model.type($0) } }), typing: $typing,
                            loading: model.loading) { model.submit() }
                    .card(SearchSpot.field, $focus)
                // Its place is always kept, so the field never changes width; it fades in with text.
                IconCapsule(glyph: MoriviaIcons.close, label: L("search_recent_clear"), size: dp(56)) {
                    move(to: SearchSpot.field) { model.type("") }
                }
                .card(SearchSpot.clear, $focus)
                .opacity(empty ? 0 : 1)
                .animation(Soft.eased(SearchField.fade), value: empty)
                .disabled(empty)
            }
            .focusSection()
        }
        .padding(.horizontal, dp(48))
    }

    // MARK: Recent searches

    /// Down from the field goes to the first recent search, never to a button that sits nearer: while focus is up there the
    /// others can't take it.
    private var fromHead: Bool { focus?.row == SearchSpot.head }

    private func recentHead(_ model: SearchModel) -> some View {
        HStack(spacing: 0) {
            heading(L("search_recent")).frame(maxWidth: .infinity, alignment: .leading)
            CapsuleButton(L("settings_search_history_clear")) { move(to: SearchSpot.field) { model.clearRecent() } }
                .card(SearchSpot.forgetAll, $focus)
                .disabled(fromHead)
                .padding(.bottom, dp(10))
                .padding(.trailing, dp(48))
        }
        // The lines below start closer, so the room above the first X is the same as between the lines.
        .padding(.bottom, -dp(29))
        .transition(searchSwap)
    }

    /// One recent search, with an X of its own at the end of the line.
    private func recentLine(_ q: String, _ recent: [String], _ model: SearchModel) -> some View {
        HStack(spacing: 0) {
            CapsuleButton(q) {
                awaiting = true
                model.searchAgain(q)
            }
            .card(SearchSpot.again(q), $focus)
            Spacer(minLength: dp(14))
            PlainX(label: L("search_recent_clear")) {
                // Focus moves first, to the next line's X (the one before if this was the last, the field if none is left), so it
                // never falls away while the line fades out.
                let at = recent.firstIndex(of: q) ?? 0
                let next = at + 1 < recent.count ? recent[at + 1] : at > 0 ? recent[at - 1] : nil
                move(to: next.map(SearchSpot.forget) ?? SearchSpot.field) { model.forgetRecent(q) }
            }
            .card(SearchSpot.forget(q), $focus)
            .disabled(fromHead)
        }
        .padding(.horizontal, dp(48))
        .transition(searchSwap)
    }

    // MARK: Results

    private func heading(_ text: String) -> some View {
        Text(text).font(MoriviaText.rowTitle).foregroundStyle(.white).padding(.leading, dp(48)).padding(.bottom, dp(10))
    }

    private func row(_ id: String, _ title: String, _ items: [MetaPreview], wide: Bool = false, showAll: String? = nil) -> some View {
        let height = app.settings.rowCardHeight
        return VStack(alignment: .leading, spacing: 0) {
            heading(title)
            CardRow(id: id, first: items.first.map(resultId), focus: $focus, wide: wide ? height * 16 / 9 : nil) {
                ForEach(items, id: \.searchId) { item in
                    Captioned(item: item) { PosterCard(item: item, height: height, landscape: wide).card(CardKey(row: id, card: resultId(item)), $focus) }
                        .transition(searchSwap)
                }
                if let showAll {
                    SeeAllCard(height: height) { ScreenLeave.shared.crossSteadily { app.search.showAll = showAll } }
                        .card(CardKey(row: id, card: seeAllCard), $focus)
                }
            }
        }
        .transition(searchSwap)
    }
}

/// A result's name on its row: the same id can be both a movie and a series.
private func resultId(_ item: MetaPreview) -> String { item.type + "/" + item.id }

private extension MetaPreview {
    var searchId: String { resultId(self) }
}

/// A glass capsule with a magnifier; it turns white in focus. OK opens the Apple TV keyboard, with its dictation.
private struct SearchField: View {
    @Binding var text: String
    @Binding var typing: Bool
    let loading: Bool
    let onSearch: () -> Void

    /// How long the spinner and the clear button take to come and go.
    static let fade = 0.18

    var body: some View {
        FocusButton(action: { typing = true }) { focused in
            let ink: Color = focused ? MoriviaColors.inkDark : .white
            HStack(spacing: 0) {
                MoriviaIcon(MoriviaIcons.search, size: dp(22)).foregroundStyle(ink)
                Text(text.isEmpty ? L("search_hint") : ownDirection(text))
                    .font(MoriviaText.body)
                    .foregroundStyle(text.isEmpty ? (focused ? MoriviaColors.inkDark.opacity(0.5) : MoriviaColors.textTertiary) : ink)
                    .lineLimit(1)
                    // A long search shows its end, where the letters come.
                    .truncationMode(text.isEmpty ? .tail : .head)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.leading, dp(14))
                    .padding(.trailing, dp(12))
                // The spinner keeps its place, so the letters never shift when it comes and goes.
                ZStack { if loading { MoriviaSpinner(color: ink, size: dp(22)).transition(.opacity) } }
                    .frame(width: dp(22), height: dp(22))
                    .animation(Soft.eased(Self.fade), value: loading)
            }
            .padding(.horizontal, dp(22))
            .frame(height: dp(56))
            .background(Capsule().fill(focused ? Color.white : MoriviaColors.glassButton))
        }
        .accessibilityLabel(L("tab_search"))
        .accessibilityValue(text)
        .background {
            SystemKeyboard(text: $text, typing: $typing, hint: L("search_hint"), capitals: .none, doneKey: .search, onDone: onSearch)
                .frame(width: 1, height: 1)
        }
    }
}

/// The X on a recent search: only the mark at rest, lit like every other button in focus.
private struct PlainX: View {
    let label: String
    let action: () -> Void
    private static let size = dp(52)

    var body: some View {
        FocusButton(action: action) { focused in
            MoriviaIcon(MoriviaIcons.close, size: Self.size * 0.44)
                .foregroundStyle(focused ? MoriviaColors.inkDark : .white)
                .frame(width: Self.size, height: Self.size)
                .background(Circle().fill(Color.white.opacity(focused ? 1 : 0)))
                .accessibilityElement()
                .accessibilityLabel(label)
        }
    }
}

/// A card with its title's name and year under it: a line each, always there (also with no year), as wide as the card.
private struct Captioned<Card: View>: View {
    let item: MetaPreview
    @ViewBuilder let card: () -> Card

    private var year: String { item.releaseInfo.map { String($0.prefix(4)) }.flatMap { $0.trimmed.isEmpty ? nil : $0 } ?? " " }

    var body: some View {
        UnderCard(gap: dp(10)) {
            card()
            VStack(alignment: .leading, spacing: 0) {
                Text(item.name).foregroundStyle(.white)
                Text(year).foregroundStyle(MoriviaColors.textSecondary)
            }
            .font(MoriviaText.small)
            .lineLimit(1)
            .frame(maxWidth: .infinity, alignment: .leading)
            .accessibilityHidden(true)
        }
    }
}

/// A card and, under it, words exactly as wide as the card.
private struct UnderCard: Layout {
    let gap: CGFloat

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let card = subviews[0].sizeThatFits(.unspecified)
        return CGSize(width: card.width, height: card.height + gap + words(subviews, card).height)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        let card = subviews[0].sizeThatFits(.unspecified), words = words(subviews, card)
        subviews[0].place(at: bounds.origin, anchor: .topLeading, proposal: ProposedViewSize(card))
        subviews[1].place(at: CGPoint(x: bounds.minX, y: bounds.minY + card.height + gap), anchor: .topLeading, proposal: ProposedViewSize(words))
    }

    private func words(_ subviews: Subviews, _ card: CGSize) -> CGSize {
        CGSize(width: card.width, height: subviews[1].sizeThatFits(ProposedViewSize(width: card.width, height: nil)).height)
    }
}

/// Every search result of one kind, as a grid of posters in the add-ons' order. It opens, moves and closes as See all does.
private struct SearchAllGrid: View {
    let group: SearchGroup
    @Environment(AppModel.self) private var app
    @State private var places = PagePlaces()
    @FocusState private var focus: CardKey?

    var body: some View {
        VStack(alignment: .leading, spacing: dp(12)) {
            Text(typeLabel(group.type) + "  ·  \(group.items.count)")
                .font(MoriviaText.display)
                .foregroundStyle(.white)
                .padding(.horizontal, dp(48))
                .padding(.top, dp(36))
            CardGrid(items: group.items, columns: posterColumnCount(app.settings), places: places, focus: $focus) { item, width in
                Captioned(item: item) { PosterCard(item: item, width: width) }
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .cardPage(places, $focus)
        .task {
            guard let first = group.items.first else { return }
            places.home = CardKey(row: gridRow, card: first.id)
            await takeFocus({ focus != nil }, { focus = places.last ?? places.home })
        }
    }
}
