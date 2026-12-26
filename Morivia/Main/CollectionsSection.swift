import SwiftUI

/// Which window of the collection editor is open.
private enum CollectionAsk: Hashable {
    case none, name, menu, catalogs, folders, folderMenu, folderCatalogs, newFolder, renameFolder, view, backdrop, rename
    case importFrom, importText, importFile, confirm
}

/// A JSON file the app can read collections from.
private struct ImportFile: Identifiable {
    let url: URL
    let name: String
    var id: String { url.path }
}

/// The choice that makes a new folder, beside the folders.
private let newFolderChoice = "\u{0}new"

/// "Catalogs: 3": reads right for every number in every language.
private func collectionCount(_ nameKey: String, _ count: Int) -> String { L("count_label", L(nameKey), count) }

/// Where collections are exported to and imported from: a folder of the app's own, as tvOS has no shared Downloads.
func moriviaExportFolder() -> URL {
    let base: URL = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0]
    let folder: URL = base.appendingPathComponent("Downloads", isDirectory: true)
    try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
    return folder
}

/// Writes a text file to the app's export folder. Returns whether it was written.
func saveToExports(_ name: String, _ text: String) -> Bool {
    let url: URL = moriviaExportFolder().appendingPathComponent(name)
    do {
        try Data(text.utf8).write(to: url, options: .atomic)
        return true
    } catch {
        return false
    }
}

/// The JSON files in the export folder, newest first (at most 40).
private func jsonExports() -> [ImportFile] {
    let folder: URL = moriviaExportFolder()
    let keys: [URLResourceKey] = [.contentModificationDateKey]
    let found: [URL] = (try? FileManager.default.contentsOfDirectory(at: folder, includingPropertiesForKeys: keys)) ?? []
    let json: [URL] = found.filter { $0.pathExtension.lowercased() == "json" }
    let dated: [(URL, Date)] = json.map { url in
        let date: Date = (try? url.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate) ?? .distantPast
        return (url, date)
    }
    let sorted: [(URL, Date)] = dated.sorted { $0.1 > $1.1 }
    return sorted.prefix(40).map { ImportFile(url: $0.0, name: $0.0.lastPathComponent) }
}

/// Settings → Content: the viewer's collections, each a row on Home built from chosen catalogs. The port of
/// `CollectionsSection`.
struct CollectionsSection: View {
    @Environment(AppModel.self) private var app
    @State private var ask: CollectionAsk = .none
    @State private var openId: String?
    @State private var folderId: String?
    /// Where focus goes when a menu shows again.
    @State private var menuAt = "catalogs"
    @State private var folderAt: String?
    /// Deleting takes two presses.
    @State private var confirmDelete = false
    @State private var busy = false
    @State private var error: String?
    @State private var pending: [TitleCollection] = []
    @State private var files: [ImportFile] = []
    @Environment(\.settingsPlace) private var place

    /// A collection's menu choices that change it in place: the menu stays open and shows them as they are now. So does the
    /// first press on Delete, which only asks.
    private static let inPlace: Set<String> = ["combine", "glow", "pin"]

    var body: some View {
        let store: CollectionStore = app.collections
        VStack(alignment: .leading, spacing: dp(10)) {
            Spacer().frame(height: dp(14))
            Text(L("collections_title")).font(MoriviaText.rowTitle).foregroundStyle(.white)
            Text(L("collections_intro")).font(MoriviaText.small).foregroundStyle(MoriviaColors.textSecondary)
            ForEach(store.collections) { c in
                SettingRow(title: c.title, subtitle: subtitleOf(c), name: "collection:" + c.id) {
                    openId = c.id
                    menuAt = "catalogs"
                    ask = .menu
                }
            }
            SettingRow(title: L("collections_new")) { ask = .name }
            SettingRow(title: L("collections_import")) {
                error = nil
                ask = .importFrom
            }
            if !store.collections.isEmpty {
                SettingRow(title: L("collections_export")) {
                    let saved: Bool = saveToExports("morivia-collections.json", store.exportJson())
                    app.showNotice(saved ? "collections_exported" : "collections_export_failed")
                }
            }
        }
        // Each window is its own, so focus starts afresh when one replaces another.
        .overDialog(ask == .none ? nil : ask) { now in dialog.id(now) }
        .onChange(of: ask) { _, _ in confirmDelete = false }
    }

    private func subtitleOf(_ c: TitleCollection) -> String {
        var parts: [String] = []
        if !c.catalogs.isEmpty || c.folders.isEmpty { parts.append(collectionCount("collections_catalogs", c.catalogs.count)) }
        if !c.folders.isEmpty { parts.append(collectionCount("collections_folders", c.folders.count)) }
        return parts.joined(separator: "  ·  ")
    }

    private var open: TitleCollection? { app.collections.collections.first { $0.id == openId } }
    private var folder: CollectionFolder? { open?.folders.first { $0.id == folderId } }

    private func viewName(_ view: String) -> String {
        switch view {
        case TitleCollection.viewRows: return L("collections_view_rows")
        case TitleCollection.viewTabs: return L("collections_view_tabs")
        default: return L("collections_view_grid")
        }
    }

    private func catalogChoices() -> [Choice] {
        app.collectionCatalogs().map { pair in
            Choice(id: collectionCatalogKey(pair.0, pair.1), label: pair.1.name + "  ·  " + typeLabel(pair.1.type), detail: pair.0.name)
        }
    }

    private func changeFolder(_ changed: CollectionFolder) {
        guard var c = open else { return }
        c.folders = c.folders.map { $0.id == changed.id ? changed : $0 }
        app.collections.update(c)
    }

    /// Reads collections from [source]; on success asks before adding them.
    private func read(_ source: @escaping () async throws -> String) {
        busy = true
        error = nil
        let store: CollectionStore = app.collections
        Task {
            do {
                let text: String = try await source()
                let found: [TitleCollection] = try store.readJson(text)
                busy = false
                pending = found
                ask = .confirm
            } catch {
                busy = false
                if ask == .importText {
                    self.error = L("collections_import_failed")
                } else {
                    ask = .none
                    app.showNotice("collections_import_failed")
                }
            }
        }
    }

    // MARK: Windows

    @ViewBuilder
    private var dialog: some View {
        switch ask {
        case .none:
            EmptyView()
        case .name:
            TextEntryDialog(title: L("collections_new"), hint: L("collections_name_hint"), confirmLabel: L("playback_save"),
                            words: true, onDismiss: { ask = .none }) { name in
                openId = app.collections.add(name).id
                menuAt = "catalogs"
                ask = .menu
            }
        case .menu, .catalogs, .view, .backdrop, .rename, .folders, .newFolder:
            collectionWindow
        case .folderMenu, .folderCatalogs, .renameFolder:
            folderWindow
        case .importFrom, .importText, .importFile, .confirm:
            importWindow
        }
    }

    @ViewBuilder
    private var collectionWindow: some View {
        if let c = open {
            switch ask {
            case .menu:
                ChoiceDialog(title: c.title, choices: menuChoices(c), selected: menuAt, mark: false,
                             stays: confirmDelete ? Self.inPlace : Self.inPlace.union(["delete"]), onDismiss: { ask = .none }) { picked in
                    pickMenu(picked, c)
                }
            case .catalogs:
                CatalogPickDialog(title: L("collections_catalogs"), choices: catalogChoices(), chosen: Set(c.catalogs),
                                  onDismiss: { ask = .menu }) { key in
                    var changed: TitleCollection = c
                    if changed.catalogs.contains(key) { changed.catalogs.removeAll { $0 == key } } else { changed.catalogs.append(key) }
                    app.collections.update(changed)
                }
            case .folders:
                let folderChoices: [Choice] = c.folders.map {
                    Choice(id: $0.id, label: $0.title, detail: collectionCount("collections_catalogs", $0.catalogs.count))
                }
                ChoiceDialog(title: L("collections_folders"),
                             choices: folderChoices + [Choice(id: newFolderChoice, label: L("collections_new_folder"))],
                             selected: folderAt, mark: false, onDismiss: { ask = .menu }) { picked in
                    if picked == newFolderChoice {
                        ask = .newFolder
                    } else {
                        folderId = picked
                        folderAt = picked
                        ask = .folderMenu
                    }
                }
            case .newFolder:
                TextEntryDialog(title: L("collections_new_folder"), hint: L("collections_name_hint"), confirmLabel: L("playback_save"),
                                words: true, onDismiss: { ask = .folders }) { name in
                    let made = CollectionFolder(id: UUID().uuidString.lowercased(), title: name)
                    var changed: TitleCollection = c
                    changed.folders.append(made)
                    app.collections.update(changed)
                    folderId = made.id
                    folderAt = made.id
                    ask = .folderCatalogs
                }
            case .view:
                ChoiceDialog(title: L("collections_view"), choices: TitleCollection.views.map { Choice(id: $0, label: viewName($0)) },
                             selected: c.view, onDismiss: { ask = .menu }) { picked in
                    var changed: TitleCollection = c
                    changed.view = picked
                    app.collections.update(changed)
                    ask = .menu
                }
            case .backdrop:
                backdropWindow(c)
            case .rename:
                TextEntryDialog(title: L("collections_rename"), hint: L("collections_name_hint"), initial: c.title,
                                confirmLabel: L("playback_save"), words: true, onDismiss: { ask = .menu }) { name in
                    var changed: TitleCollection = c
                    changed.title = name
                    app.collections.update(changed)
                    ask = .menu
                }
            default:
                EmptyView()
            }
        }
    }

    @ViewBuilder
    private func backdropWindow(_ c: TitleCollection) -> some View {
        if let backdrop = c.backdrop {
            ChoiceDialog(title: L("collections_backdrop"),
                         choices: [Choice(id: "remove", label: L("collections_backdrop_remove"), detail: backdrop)],
                         selected: "remove", mark: false, onDismiss: { ask = .menu }) { _ in
                var changed: TitleCollection = c
                changed.backdrop = nil
                app.collections.update(changed)
                ask = .menu
            }
        } else {
            TextEntryDialog(title: L("collections_backdrop"), message: L("collections_backdrop_hint"), hint: "https://…",
                            confirmLabel: L("playback_save"), onDismiss: { ask = .menu }) { url in
                if url.hasPrefix("http") {
                    var changed: TitleCollection = c
                    changed.backdrop = url
                    app.collections.update(changed)
                }
                ask = .menu
            }
        }
    }

    private func menuChoices(_ c: TitleCollection) -> [Choice] {
        let on: String = L("more_on")
        let off: String = L("plugins_off")
        var list: [Choice] = []
        list.append(Choice(id: "catalogs", label: L("collections_catalogs"), detail: collectionCount("collections_catalogs", c.catalogs.count)))
        list.append(Choice(id: "folders", label: L("collections_folders"), detail: collectionCount("collections_folders", c.folders.count)))
        list.append(Choice(id: "view", label: L("collections_view"), detail: viewName(c.view)))
        if c.view == TitleCollection.viewTabs {
            list.append(Choice(id: "combine", label: L("collections_combine"), detail: c.combine ? on : off))
        }
        list.append(Choice(id: "backdrop", label: L("collections_backdrop"), detail: c.backdrop ?? off))
        list.append(Choice(id: "glow", label: L("collections_glow"), detail: c.glow ? on : off))
        list.append(Choice(id: "pin", label: L(c.pinned ? "collections_below" : "collections_above")))
        list.append(Choice(id: "rename", label: L("collections_rename")))
        list.append(Choice(id: "delete", label: confirmDelete ? L("addons_remove_confirm") : L("collections_delete")))
        return list
    }

    private func pickMenu(_ picked: String, _ c: TitleCollection) {
        menuAt = picked
        var changed: TitleCollection = c
        switch picked {
        case "catalogs": ask = .catalogs
        case "folders":
            folderAt = nil
            ask = .folders
        case "view": ask = .view
        case "combine":
            changed.combine.toggle()
            app.collections.update(changed)
        case "backdrop": ask = .backdrop
        case "glow":
            changed.glow.toggle()
            app.collections.update(changed)
        case "pin":
            changed.pinned.toggle()
            app.collections.update(changed)
        case "rename": ask = .rename
        case "delete":
            if confirmDelete {
                app.collections.remove(c.id)
                ask = .none
                // Its row took the focus with it.
                place?.give(L("collections_new"))
            } else {
                confirmDelete = true
            }
        default:
            break
        }
    }

    @ViewBuilder
    private var folderWindow: some View {
        if let c = open, let f = folder {
            switch ask {
            case .folderMenu:
                ChoiceDialog(title: f.title,
                             choices: [Choice(id: "catalogs", label: L("collections_catalogs"),
                                              detail: collectionCount("collections_catalogs", f.catalogs.count)),
                                       Choice(id: "rename", label: L("collections_rename")),
                                       Choice(id: "delete", label: confirmDelete ? L("addons_remove_confirm") : L("collections_folder_delete"))],
                             selected: "catalogs", mark: false, stays: confirmDelete ? [] : ["delete"],
                             onDismiss: { ask = .folders }) { picked in
                    switch picked {
                    case "catalogs": ask = .folderCatalogs
                    case "rename": ask = .renameFolder
                    default:
                        if confirmDelete {
                            var changed: TitleCollection = c
                            changed.folders.removeAll { $0.id == f.id }
                            app.collections.update(changed)
                            folderAt = nil
                            ask = .folders
                        } else {
                            confirmDelete = true
                        }
                    }
                }
            case .folderCatalogs:
                CatalogPickDialog(title: f.title, choices: catalogChoices(), chosen: Set(f.catalogs),
                                  onDismiss: { ask = .folderMenu }) { key in
                    var changed: CollectionFolder = f
                    if changed.catalogs.contains(key) { changed.catalogs.removeAll { $0 == key } } else { changed.catalogs.append(key) }
                    changeFolder(changed)
                }
            case .renameFolder:
                TextEntryDialog(title: L("collections_rename"), hint: L("collections_name_hint"), initial: f.title,
                                confirmLabel: L("playback_save"), words: true, onDismiss: { ask = .folderMenu }) { name in
                    var changed: CollectionFolder = f
                    changed.title = name
                    changeFolder(changed)
                    ask = .folderMenu
                }
            default:
                EmptyView()
            }
        }
    }

    @ViewBuilder
    private var importWindow: some View {
        switch ask {
        case .importFrom:
            ChoiceDialog(title: L("collections_import"),
                         choices: [Choice(id: "text", label: L("collections_import_text")),
                                   Choice(id: "file", label: L("collections_import_file"))],
                         selected: "text", mark: false, onDismiss: { ask = .none }) { picked in
                if picked == "text" {
                    ask = .importText
                } else {
                    // tvOS has no file picker: the JSON files in the app's export folder are listed.
                    files = jsonExports()
                    if files.isEmpty {
                        ask = .none
                        app.showNotice("collections_no_files")
                    } else {
                        ask = .importFile
                    }
                }
            }
        case .importText:
            TextEntryDialog(title: L("collections_import"), message: L("collections_import_message"), hint: "https://…",
                            confirmLabel: L("collections_import"), busy: busy, error: error, onDismiss: { ask = .none }) { text in
                read {
                    if text.hasPrefix("http") { return try await MoriviaHttp.getText(text) }
                    return text
                }
            }
        case .importFile:
            ChoiceDialog(title: L("collections_import_file"), choices: files.map { Choice(id: $0.id, label: $0.name) },
                         selected: files.first?.id, mark: false, onDismiss: { ask = .none }) { picked in
                let url = URL(fileURLWithPath: picked)
                read { try String(contentsOf: url, encoding: .utf8) }
            }
        case .confirm:
            ChoiceDialog(title: collectionCount("collections_title", pending.count),
                         choices: [Choice(id: "yes", label: L("collections_import"), detail: pending.map(\.title).joined(separator: ", ")),
                                   Choice(id: "no", label: L("editor_cancel"))],
                         selected: "yes", mark: false, onDismiss: { ask = .none }) { picked in
                if picked == "yes" { app.collections.addAll(pending) }
                ask = .none
            }
        default:
            EmptyView()
        }
    }
}

/// Several choices that are each switched on or off.
private struct CatalogPickDialog: View {
    let title: String
    let choices: [Choice]
    let chosen: Set<String>
    let onDismiss: () -> Void
    let onToggle: (String) -> Void
    @Environment(\.moriviaTheme) private var theme
    @FocusState private var focus: String?

    var body: some View {
        MoriviaDialog(width: dp(560), onDismiss: onDismiss) {
            Text(title).font(MoriviaText.title).foregroundStyle(.white).lineLimit(2)
            if choices.isEmpty {
                ClosingButton(L("addons_close"), primary: true, action: onDismiss)
                    .focused($focus, equals: "\u{0}close")
            } else {
                FittingScroll(most: dp(340)) {
                    VStack(spacing: dp(8)) {
                        ForEach(choices) { c in
                            row(c, on: chosen.contains(c.id))
                                .focused($focus, equals: c.id)
                        }
                    }
                }
            }
        }
        .task { await takeFocus({ focus != nil }, { focus = choices.first?.id ?? "\u{0}close" }) }
    }

    private func row(_ c: Choice, on: Bool) -> some View {
        FocusButton(action: { onToggle(c.id) }) { focused in
            HStack(spacing: dp(14)) {
                VStack(alignment: .leading, spacing: dp(2)) {
                    Text(c.label).font(MoriviaText.rowTitle).lineLimit(1)
                    if let d = c.detail { Text(d).font(MoriviaText.small).opacity(0.7).lineLimit(1) }
                }
                Spacer(minLength: 0)
                ZStack {
                    RoundedRectangle(cornerRadius: dp(6))
                        .fill(on ? theme.accent : Color.clear)
                    RoundedRectangle(cornerRadius: dp(6))
                        .strokeBorder(on ? Color.clear : (focused ? MoriviaColors.inkDark.opacity(0.5) : Color.white.opacity(0.5)), lineWidth: dp(2))
                    if on {
                        Image(systemName: "checkmark").font(.system(size: dp(13), weight: .bold)).foregroundStyle(.white)
                    }
                }
                .frame(width: dp(24), height: dp(24))
            }
            .foregroundStyle(focused ? MoriviaColors.inkDark : .white)
            .padding(.horizontal, dp(20))
            .frame(maxWidth: .infinity, minHeight: dp(48), alignment: .leading)
            .background(RoundedRectangle(cornerRadius: dp(14)).fill(focused ? Color.white : MoriviaColors.glassRest))
        }
    }
}
