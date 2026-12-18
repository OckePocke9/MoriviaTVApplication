import SwiftUI

/// The window open over the list manager.
private enum ListStep {
    case menu(TrackList)
    case new
    case rename(OwnList)
    case describe(OwnList)
    case privacy(OwnList)
    case delete(OwnList)
}

/// The key a hidden list is remembered by, as on Android: the service's name and the list's id.
@MainActor
func serviceListKey(_ service: TrackSource, _ list: TrackList) -> String { "\(service.label)/\(list.id)" }

/**
 * Which of a service's lists the Library shows; on Trakt also making, renaming, describing, ordering and deleting the
 * viewer's own lists. The port of `ManageListsDialog`.
 */
struct ManageListsDialog: View {
    let service: TrackSource
    let onChanged: () -> Void
    let onDismiss: () -> Void
    @Environment(AppModel.self) private var app
    @State private var lists: [TrackList]?
    @State private var own: [OwnList] = []
    @State private var round = 0
    @State private var step: ListStep?
    @State private var busy = false
    @FocusState private var focus: String?

    /// Trakt, when this is Trakt: only there can lists be made and changed.
    private var trakt: TraktStore? { service === app.trakt ? app.trakt : nil }

    var body: some View {
        let settings: ProfileSettings = app.settings
        MoriviaDialog(width: dp(560), onDismiss: onDismiss) {
            Text(L("lists_manage")).font(MoriviaText.title).foregroundStyle(.white)
            if let found = lists {
                ScrollView {
                    VStack(spacing: dp(8)) {
                        ForEach(found) { list in
                            let hidden: Bool = settings.hiddenServiceLists.contains(serviceListKey(service, list))
                            ListRow(name: list.name, detail: L(hidden ? "lists_hidden" : "lists_shown")) { step = .menu(list) }
                                .focused($focus, equals: list.id)
                        }
                    }
                    .padding(dp(6))
                }
                .frame(maxHeight: dp(320))
            } else {
                MoriviaSpinner(size: dp(28))
            }
            if trakt != nil {
                CapsuleButton(L("lists_new")) { step = .new }
                    .focused($focus, equals: "\u{0}new")
            }
            CapsuleButton(L("save_done"), primary: true, action: onDismiss)
                .focused($focus, equals: "\u{0}done")
        }
        .disabled(step != nil)
        .overlay { stepView }
        .task(id: round) { await load() }
    }

    private func load() async {
        do {
            var mine: [OwnList] = []
            if let trakt { mine = try await trakt.ownLists() }
            let found: [TrackList] = try await service.lists()
            own = mine
            lists = found
        } catch {
            if !Task.isCancelled {
                lists = []
                app.showNotice("tracking_sync_failed")
            }
        }
        if let first = lists?.first { focus = first.id } else { focus = "\u{0}done" }
    }

    /// Runs a change on the service and then reads the lists again.
    private func change(_ action: @escaping () async throws -> Void) {
        busy = true
        Task {
            var done = true
            do { try await action() } catch { done = false }
            busy = false
            step = nil
            if done {
                round += 1
                onChanged()
            } else {
                app.showNotice("tracking_sync_failed")
            }
        }
    }

    /// Runs a change on the viewer's own Trakt lists; on another service there is nothing to change.
    private func onTrakt(_ work: @escaping (TraktStore) async throws -> Void) {
        guard let store = trakt else {
            step = nil
            return
        }
        change { try await work(store) }
    }

    @ViewBuilder
    private var stepView: some View {
        if let current = step {
            stepContent(current)
        }
    }

    @ViewBuilder
    private func stepContent(_ current: ListStep) -> some View {
        switch current {
        case .menu(let list):
            menu(list)
        case .new:
            WordEntryDialog(title: L("lists_new"), hint: L("lists_name"), confirmLabel: L("lists_create"), busy: busy,
                            onDismiss: { step = nil }) { name in
                let made = OwnList(id: "", name: name, description: "", privacy: "private")
                onTrakt { store in try await store.saveList(made) }
            }
        case .rename(let list):
            WordEntryDialog(title: L("lists_rename"), hint: L("lists_name"), initial: list.name, confirmLabel: L("save_done"),
                            busy: busy, onDismiss: { step = nil }) { name in
                var changed: OwnList = list
                changed.name = name
                let saved: OwnList = changed
                onTrakt { store in try await store.saveList(saved) }
            }
        case .describe(let list):
            WordEntryDialog(title: L("lists_describe"), hint: L("lists_description"), initial: list.description,
                            confirmLabel: L("save_done"), busy: busy, allowBlank: true, onDismiss: { step = nil }) { text in
                var changed: OwnList = list
                changed.description = text
                let saved: OwnList = changed
                onTrakt { store in try await store.saveList(saved) }
            }
        case .privacy(let list):
            ChoiceDialog(title: L("lists_privacy"),
                         choices: [Choice(id: "private", label: L("lists_private")),
                                   Choice(id: "friends", label: L("lists_friends")),
                                   Choice(id: "public", label: L("lists_public"))],
                         selected: list.privacy, onDismiss: { step = nil }) { picked in
                var changed: OwnList = list
                changed.privacy = picked
                let saved: OwnList = changed
                onTrakt { store in try await store.saveList(saved) }
            }
        case .delete(let list):
            ChoiceDialog(title: L("lists_delete_ask", list.name),
                         choices: [Choice(id: "no", label: L("pin_cancel")), Choice(id: "yes", label: L("lists_delete"))],
                         selected: nil, mark: false, onDismiss: { step = nil }) { picked in
                if picked == "yes" {
                    let id: String = list.id
                    onTrakt { store in try await store.deleteList(id) }
                } else {
                    step = nil
                }
            }
        }
    }

    @ViewBuilder
    private func menu(_ list: TrackList) -> some View {
        let settings: ProfileSettings = app.settings
        let key: String = serviceListKey(service, list)
        let mine: OwnList? = own.first { $0.id == list.id }
        let index: Int = own.firstIndex { $0.id == list.id } ?? -1
        ChoiceDialog(title: list.name, choices: menuChoices(list, key: key, mine: mine, index: index), selected: nil, mark: false,
                     onDismiss: { step = nil }) { picked in
            step = nil
            switch picked {
            case "toggle":
                settings.setServiceListHidden(key, !settings.hiddenServiceLists.contains(key))
                onChanged()
            case "rename":
                if let mine { step = .rename(mine) }
            case "describe":
                if let mine { step = .describe(mine) }
            case "privacy":
                if let mine { step = .privacy(mine) }
            case "delete":
                if let mine { step = .delete(mine) }
            case "up", "down":
                let other: Int = index + (picked == "up" ? -1 : 1)
                var ids: [String] = own.map(\.id)
                guard ids.indices.contains(index), ids.indices.contains(other) else { return }
                ids.swapAt(index, other)
                let order: [String] = ids
                onTrakt { store in try await store.reorderLists(order) }
            default:
                break
            }
        }
    }

    private func menuChoices(_ list: TrackList, key: String, mine: OwnList?, index: Int) -> [Choice] {
        var choices: [Choice] = []
        // The watchlist is always in the Library.
        if list.id != trackWatchlistId {
            let hidden: Bool = app.settings.hiddenServiceLists.contains(key)
            choices.append(Choice(id: "toggle", label: L(hidden ? "lists_show" : "lists_hide")))
        }
        if mine != nil {
            choices.append(Choice(id: "rename", label: L("lists_rename")))
            choices.append(Choice(id: "describe", label: L("lists_describe")))
            choices.append(Choice(id: "privacy", label: L("lists_privacy")))
            if index > 0 { choices.append(Choice(id: "up", label: L("lists_up"))) }
            if index < own.count - 1 { choices.append(Choice(id: "down", label: L("lists_down"))) }
            choices.append(Choice(id: "delete", label: L("lists_delete")))
        }
        if choices.isEmpty { choices.append(Choice(id: "close", label: L("lists_watchlist_fixed"))) }
        return choices
    }
}

/// A list in the manager: its name and whether the Library shows it.
private struct ListRow: View {
    let name: String
    let detail: String
    let action: () -> Void

    var body: some View {
        FocusButton(action: action) { focused in
            HStack(spacing: dp(14)) {
                VStack(alignment: .leading, spacing: dp(2)) {
                    Text(name).font(MoriviaText.rowTitle).lineLimit(1)
                    Text(detail).font(MoriviaText.small).opacity(0.7)
                }
                Spacer(minLength: 0)
            }
            .foregroundStyle(focused ? MoriviaColors.inkDark : .white)
            .padding(.horizontal, dp(20))
            .frame(maxWidth: .infinity, minHeight: dp(48), alignment: .leading)
            .background(RoundedRectangle(cornerRadius: dp(14)).fill(focused ? Color.white : MoriviaColors.glassRest))
        }
    }
}

/**
 * A name or a description to type, as Android's `TextEntryDialog` with `words = true`: every word starts with a capital
 * letter. With [allowBlank] an empty text can be saved too (a description taken away).
 */
struct WordEntryDialog: View {
    let title: String
    var hint: String = ""
    var initial: String = ""
    let confirmLabel: String
    var busy = false
    var allowBlank = false
    let onDismiss: () -> Void
    let onConfirm: (String) -> Void
    @State private var text = ""
    @FocusState private var field: Bool

    var body: some View {
        MoriviaDialog(width: dp(560), onDismiss: onDismiss) {
            Text(title).font(MoriviaText.title).foregroundStyle(.white)
            TextField(hint, text: $text).focused($field).autocorrectionDisabled().textInputAutocapitalization(.words)
            HStack(spacing: dp(12)) {
                if busy {
                    MoriviaSpinner()
                } else {
                    CapsuleButton(confirmLabel, primary: true) {
                        let typed: String = text.trimmed
                        if allowBlank || !typed.isEmpty { onConfirm(typed) }
                    }
                }
                CapsuleButton(L("pin_cancel"), action: onDismiss)
            }
        }
        .onAppear {
            text = initial
            field = true
        }
    }
}
