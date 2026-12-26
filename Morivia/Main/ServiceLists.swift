import SwiftUI

/**
 * The lists and titles of each service account as last read while the app runs, so the Library draws them at once when its page is
 * built again and reads them again behind. Kept in memory only, never stored or sent.
 */
@MainActor
private enum ListMemory {
    static var lists: [String: [TrackList]] = [:]
    static var titles: [String: [SavedTitle]] = [:]
}

/// A tracking service's lists in the Library: one list's titles at a time, on the same page as Morivia's own library.
struct ServiceLists: View {
    let service: TrackSource
    let source: String
    let onSwitch: (() -> Void)?
    @Environment(AppModel.self) private var app
    @State private var lists: [TrackList]?
    @State private var chosen = ""
    @State private var titles: [SavedTitle]?
    @State private var failed = false
    /// The list whose titles are shown: another one picked keeps these in place until its own have come.
    @State private var shownList: TrackList?
    @State private var choosing = false
    @State private var picked: String?
    @State private var managing = false
    /// Raised when the lists were changed, so they are read again.
    @State private var revision = 0

    private struct Reading: Equatable {
        let account: String
        var revision = 0
        var list = ""
    }

    private var account: String { service.label + "|" + (app.profiles.activeId ?? "") }

    var body: some View {
        let known = lists ?? ListMemory.lists[account] ?? []
        let visible = known.filter { $0.id == trackWatchlistId || !app.settings.hiddenServiceLists.contains(serviceListKey(service, $0)) }
        let current = visible.first { $0.id == chosen } ?? visible.first
        LibraryBody(listKey: service.label + "/" + (shownList?.id ?? ""), titles: titles, dated: false, failed: failed,
                    emptyKey: "library_list_empty", source: source, sourceName: service.label,
                    lists: (shownList ?? current).map { list in
                        LibraryListChips(name: list.name, onChoose: { choosing = true }, onManage: { managing = true })
                    }, onSwitch: onSwitch)
            .overDialog(when: choosing) { choice(visible, current) }
            .overDialog(when: managing) { ManageListsDialog(service: service, onChanged: { revision += 1 }) { managing = false } }
            .task(id: Reading(account: account, revision: revision)) { await readLists() }
            .task(id: Reading(account: account, list: current?.id ?? "")) { if let current { await readTitles(current) } }
    }

    /// One pick closes the list, and the titles change once it has gone.
    private func choice(_ visible: [TrackList], _ current: TrackList?) -> some View {
        TickDialog(title: L("library_choose_list"), choices: visible.map { Choice(id: $0.id, label: $0.name) }, start: current.map { [$0.id] } ?? [],
                   ticked: { $0.contains($1) }, toggle: { [$1] }, closeOnPick: true) { picked = $0.first } onDismiss: {
            choosing = false
            if let picked { chosen = picked }
            picked = nil
        }
    }

    private func readLists() async {
        let account = account
        let read: [TrackList]
        do { read = try await service.lists() } catch {
            // The list of lists did not answer; the watchlist may still.
            read = ListMemory.lists[account] ?? [watchlistList()]
        }
        if Task.isCancelled { return }
        ListMemory.lists[account] = read
        if read != lists { lists = read }
    }

    private func readTitles(_ list: TrackList) async {
        let key = account + "|" + list.id
        let before = ListMemory.titles[key]
        if titles == nil || failed {
            shownList = list
            titles = before
        }
        failed = false
        do {
            let read = try await service.items(list.id).map { SavedTitle(title: $0, addedAt: 0) }
            if Task.isCancelled { return }
            ListMemory.titles[key] = read
            shownList = list
            if read != titles { titles = read }
        } catch {
            if Task.isCancelled { return }
            shownList = list
            // A list read before stays; only one never read shows that it could not be read.
            if before == nil {
                titles = nil
                failed = true
            }
        }
    }
}
