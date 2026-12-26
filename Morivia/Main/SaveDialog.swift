import SwiftUI

/// One list a title can be put on: Morivia's own library (no service), or one of a tracking service's lists.
private struct SaveTarget: Identifiable {
    let service: TrackSource?
    let list: TrackList
    let id: String

    @MainActor
    init(service: TrackSource?, list: TrackList) {
        self.service = service
        self.list = list
        let label: String = service?.label ?? "null"
        id = label + "/" + list.id
    }
}

/// The lists of a service a title can be put on: Trakt's watchlist and own lists, Simkl's statuses, MDBList's watchlist.
@MainActor
private func targetsOf(_ service: TrackSource, _ app: AppModel) async -> [SaveTarget] {
    if service === app.mdblist { return [SaveTarget(service: service, list: watchlistList())] }
    let lists: [TrackList] = (try? await service.lists()) ?? [watchlistList()]
    return lists.map { SaveTarget(service: service, list: $0) }
}

/**
 * Where to keep a title when tracking services are connected. Every list is a tick that can be set or cleared on its
 * own, so one visit can put the title on several. The port of `SaveDialog`.
 */
struct SaveDialog: View {
    let title: MetaPreview
    let onDone: () -> Void
    @Environment(AppModel.self) private var app
    @State private var targets: [SaveTarget] = [SaveTarget(service: nil, list: TrackList(id: "local", name: ""))]
    @State private var loading = true
    @State private var on: [String: Bool] = [:]
    @FocusState private var focus: String?

    var body: some View {
        MoriviaDialog(width: dp(560), onDismiss: onDone) {
            Text(title.name).font(MoriviaText.title).foregroundStyle(.white).lineLimit(1)
            ScrollView {
                VStack(spacing: dp(8)) {
                    ForEach(targets) { target in
                        FocusButton(action: { toggle(target) }) { focused in
                            TickRow(choice: Choice(id: target.id, label: label(target)), ticked: chosen(target), focused: focused)
                        }
                        .focused($focus, equals: target.id)
                    }
                }
                .padding(dp(6))
            }
            .frame(maxHeight: dp(320))
            HStack(spacing: dp(14)) {
                CapsuleButton(L("save_done"), primary: true, action: onDone)
                if loading { MoriviaSpinner(size: dp(24)) }
            }
        }
        .onAppear { focus = targets.first?.id }
        .task(id: title.id) { await load() }
    }

    private func label(_ target: SaveTarget) -> String {
        guard let service = target.service else { return moriviaLibrary }
        return "\(service.label) · \(target.list.name)"
    }

    private func chosen(_ target: SaveTarget) -> Bool {
        if target.service == nil { return app.history.inLibrary(title.id) }
        return on[target.id] == true
    }

    private func load() async {
        for service in app.trackSources {
            let found: [SaveTarget] = await targetsOf(service, app)
            targets.append(contentsOf: found)
            for target in found {
                let items: [MetaPreview] = (try? await service.items(target.list.id)) ?? []
                on[target.id] = items.contains { $0.id == title.id }
            }
        }
        loading = false
    }

    private func toggle(_ target: SaveTarget) {
        guard let service = target.service else {
            app.history.toggleLibrary(title)
            return
        }
        let key: String = target.id
        guard let was = on[key] else { return }
        let simkl: Bool = service === app.simkl
        // Simkl keeps one status per title, and clearing any but Plan to Watch would erase its history.
        if simkl && was && target.list.id != "plantowatch" {
            app.showNotice("simkl_one_status")
            return
        }
        on[key] = !was
        let model: AppModel = app
        let item: MetaPreview = title
        let listId: String = target.list.id
        let label: String = service.label
        Task {
            var done = true
            do {
                if simkl && !was {
                    try await model.simkl.moveTo(item, listId: listId)
                } else if service === model.trakt && listId != trackWatchlistId {
                    try await model.trakt.listItem(listId, item, add: !was)
                } else {
                    try await service.watchlist(item, add: !was)
                }
            } catch {
                done = false
            }
            if !done {
                on[key] = was
                model.showNotice("tracking_sync_failed")
            } else if simkl && !was {
                // Simkl moves the title off its other list.
                for other in on.keys where other.hasPrefix("\(label)/") && other != key { on[other] = false }
            }
        }
    }
}

/// Ten numbers to score a title with; the one in focus shows above. The port of `RateDialog`.
struct RateDialog: View {
    let name: String
    let current: Int?
    let onRate: (Int?) -> Void
    let onDismiss: () -> Void
    @Environment(\.moriviaTheme) private var theme
    @State private var pointed = 7
    @FocusState private var focus: Int?

    var body: some View {
        MoriviaDialog(width: dp(640), spacing: 0, onDismiss: onDismiss) {
            Text(name).font(MoriviaText.title).foregroundStyle(.white).lineLimit(2)
            Text("★ \(pointed) / 10").font(MoriviaText.heading).foregroundStyle(theme.accent).padding(.top, dp(6))
            DialogCloser { close in
                HStack(spacing: dp(8)) {
                    ForEach(1...10, id: \.self) { stars in
                        FocusButton(action: { close { onRate(stars) } }) { focused in
                            StarBall(stars: stars, lit: stars <= pointed, focused: focused)
                        }
                        .focused($focus, equals: stars)
                    }
                }
            }
            .padding(.top, dp(18))
            .focusSection()
            if current != nil {
                ClosingButton(L("rate_remove")) { onRate(nil) }.padding(.top, dp(20))
            }
        }
        .onAppear {
            pointed = current ?? 7
            focus = current ?? 7
        }
        .onChange(of: focus) { _, now in
            if let now { pointed = now }
        }
    }
}

/// One number of the [RateDialog]: lit up to the score in focus.
private struct StarBall: View {
    let stars: Int
    let lit: Bool
    let focused: Bool
    @Environment(\.moriviaTheme) private var theme

    var body: some View {
        let fill: Color = focused ? .white : (lit ? theme.accent : MoriviaColors.glassButton)
        let ink: Color = focused || (lit && theme.isLight) ? MoriviaColors.inkDark : .white
        Text("\(stars)")
            .font(MoriviaText.body)
            .foregroundStyle(ink)
            .frame(width: dp(48), height: dp(48))
            .background(Circle().fill(fill))
            .animation(.easeOut(duration: focusDuration), value: focused)
    }
}
