import SwiftUI

/// The first results of a kind shown in its row; the rest are a "Show all" away.
private let searchRowMax = 30

/**
 * The Search tab: a search field, then the best matches and one row per type. The port of `SearchScreen` as it was
 * locked at Android build 233. Voice search is the Apple TV keyboard's own dictation (the microphone on the remote).
 */
struct SearchScreen: View {
    @Environment(AppModel.self) private var app
    @State private var text = ""
    @State private var showAll: String?
    @FocusState private var focus: String?

    var body: some View {
        let model = app.search
        let result = model.result
        let recent = { _ = model.historyVersion; return model.recent() }()
        if case .done(_, _, let groups) = result, let type = showAll, let group = groups.first(where: { $0.type == type }) {
            SearchAllGrid(group: group)
                .onExitCommand { showAll = nil; focus = "all|\(type)" }
        } else {
            ScrollView(.vertical) {
                LazyVStack(alignment: .leading, spacing: dp(26)) {
                    VStack(alignment: .leading, spacing: dp(18)) {
                        Text(L("tab_search")).font(MoriviaText.display).foregroundStyle(.white)
                        SearchField(text: $text, loading: model.loading, focus: $focus) { model.submit() }
                    }
                    .padding(.horizontal, dp(48))

                    switch result {
                    case .idle:
                        if recent.isEmpty {
                            note(L("search_intro"))
                        } else {
                            section(L("search_recent")) {
                                ForEach(recent, id: \.self) { q in
                                    CapsuleButton(q) {
                                        text = q
                                        model.searchAgain(q)
                                        focus = nil
                                    }
                                    .focused($focus, equals: "recent|\(q)")
                                }
                            }
                            .transition(.opacity)
                        }
                    case .noSources:
                        note(L("search_no_sources"))
                    case .done(let query, let top, let groups):
                        if groups.isEmpty { note(L("search_none", query)) }
                        if !top.isEmpty {
                            section(L("search_top")) {
                                ForEach(top, id: \.self) { item in
                                    TopResultCard(item: item) { app.openTitle(item) }
                                        .focused($focus, equals: "top|\(item.type)/\(item.id)")
                                }
                            }
                            .id("top/\(query)")
                            .transition(.opacity)
                        }
                        ForEach(groups, id: \.type) { group in
                            section(typeLabel(group.type)) {
                                ForEach(group.items.prefix(searchRowMax)) { item in
                                    PosterCard(item: item) { app.openTitle(item) }
                                }
                                // Movies and Series always end in Show all; other rows when they hold more.
                                if group.items.count > searchRowMax || group.type == "movie" || group.type == "series" {
                                    SeeAllCard(height: app.settings.rowCardHeight) { showAll = group.type }
                                        .focused($focus, equals: "all|\(group.type)")
                                }
                            }
                            .id("group/\(group.type)/\(query)")
                            .transition(.opacity)
                        }
                    }
                }
                .padding(.top, dp(36))
                .padding(.bottom, dp(48))
                .animation(.easeOut(duration: railMotion), value: result)
            }
            .scrollClipDisabled()
            .onAppear {
                text = model.query
                if focus == nil { focus = "field" }
            }
            .onChange(of: text) { _, now in if now != model.query { model.type(now) } }
            .onChange(of: model.query) { _, now in if now != text { text = now } }
        }
    }

    private func note(_ text: String) -> some View {
        Text(text).font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary).padding(.horizontal, dp(48))
    }

    private func section<Cards: View>(_ title: String, @ViewBuilder cards: () -> Cards) -> some View {
        VStack(alignment: .leading, spacing: dp(10)) {
            Text(title).font(MoriviaText.rowTitle).foregroundStyle(.white).padding(.leading, dp(48))
            ScrollView(.horizontal) {
                LazyHStack(spacing: dp(16)) { cards() }
                    .padding(.horizontal, dp(48))
                    .padding(.vertical, dp(8))
            }
            .scrollClipDisabled()
            .focusSection()
        }
    }
}

/// A glass capsule with a magnifier; it turns white in focus. OK opens the Apple TV keyboard, with dictation.
private struct SearchField: View {
    @Binding var text: String
    let loading: Bool
    var focus: FocusState<String?>.Binding
    let onSearch: () -> Void

    var body: some View {
        let focused = focus.wrappedValue == "field"
        let ink: Color = focused ? MoriviaColors.inkDark : .white
        HStack(spacing: dp(14)) {
            Image(systemName: "magnifyingglass").font(.system(size: dp(18), weight: .semibold)).foregroundStyle(ink)
            TextField(L("search_hint"), text: $text)
                .textFieldStyle(.plain)
                .font(MoriviaText.body)
                .foregroundStyle(ink)
                .autocorrectionDisabled()
                .textInputAutocapitalization(.never)
                .submitLabel(.search)
                .onSubmit(onSearch)
                .focused(focus, equals: "field")
            if loading { MoriviaSpinner(color: ink, size: dp(22)) }
        }
        .padding(.horizontal, dp(22))
        .frame(height: dp(56))
        .background(Capsule().fill(focused ? Color.white : MoriviaColors.glassButton))
        .animation(.easeOut(duration: focusDuration), value: focused)
    }
}

/// The best match: a wide card with the backdrop, the name, the type and the year.
private struct TopResultCard: View {
    let item: MetaPreview
    let onOpen: () -> Void
    @Environment(AppModel.self) private var app
    @Environment(\.moriviaSurfaces) private var surfaces

    var body: some View {
        let height = app.settings.rowCardHeight + dp(24)
        FocusButton(action: onOpen) { focused in
            ZStack(alignment: .bottomLeading) {
                surfaces.cardRest
                CachedPicture(url: item.background ?? item.poster)
                LinearGradient(stops: [.init(color: .clear, location: 0.35), .init(color: .black.opacity(0.88), location: 1)],
                               startPoint: .top, endPoint: .bottom)
                VStack(alignment: .leading, spacing: dp(4)) {
                    Text(item.name).font(MoriviaText.rowTitle).foregroundStyle(.white).lineLimit(2)
                    Text([typeLabel(item.type, plural: false), item.releaseInfo].compactMap { $0 }.filter { !$0.trimmed.isEmpty }
                        .joined(separator: "  ·  "))
                        .font(MoriviaText.small).foregroundStyle(MoriviaColors.textSecondary)
                }
                .padding(dp(18))
            }
            .frame(width: height * 16 / 9, height: height)
            .clipShape(RoundedRectangle(cornerRadius: dp(14)))
            .overlay(RoundedRectangle(cornerRadius: dp(14)).strokeBorder(focused ? Color.white : .clear, lineWidth: dp(2)))
            .scaleEffect(focusZoom(focused, 1.05, reduce: app.settings.reduceMotion))
            .animation(.easeOut(duration: focusDuration), value: focused)
            .accessibilityLabel(item.name)
        }
    }
}

/// Every search result of one kind, as a grid of posters in the add-ons' order.
private struct SearchAllGrid: View {
    let group: SearchGroup
    @Environment(AppModel.self) private var app

    var body: some View {
        let height = app.settings.rowCardHeight
        VStack(alignment: .leading, spacing: dp(12)) {
            Text(typeLabel(group.type) + "  ·  \(group.items.count)").font(MoriviaText.display).foregroundStyle(.white)
                .padding(.horizontal, dp(48)).padding(.top, dp(36))
            ScrollView(.vertical) {
                LazyVGrid(columns: [GridItem(.adaptive(minimum: height * 2 / 3), spacing: dp(16))], spacing: dp(20)) {
                    ForEach(group.items) { item in PosterCard(item: item, height: height) { app.openTitle(item) } }
                }
                .padding(.horizontal, dp(48))
                .padding(.vertical, dp(16))
            }
            .scrollClipDisabled()
        }
    }
}
