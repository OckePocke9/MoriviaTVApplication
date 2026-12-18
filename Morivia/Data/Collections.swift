import Foundation
import Observation

// The viewer's collections: their own Home rows built from several catalogs, or rows of folders. The same Prefs set
// ("morivia_collections_<profile>"), key and JSON as the Android app, so the account's copy means the same on both.

/// A folder inside a collection, with its own catalogs.
struct CollectionFolder: Identifiable, Equatable, Hashable {
    let id: String
    var title: String
    /// Catalog keys: add-on id, type and catalog id.
    var catalogs: [String] = []
}

/// The viewer's own row: titles from several catalogs together, or a row of folders.
struct TitleCollection: Identifiable, Equatable, Hashable {
    let id: String
    var title: String
    /// Catalog keys: add-on id, type and catalog id.
    var catalogs: [String]
    /// Shown above the add-on rows instead of below them.
    var pinned: Bool = true
    var folders: [CollectionFolder] = []
    /// How the collection or one of its folders opens: [viewGrid], [viewRows] or [viewTabs].
    var view: String = TitleCollection.viewGrid
    /// Tabs view: a first tab with every catalog together.
    var combine: Bool = true
    /// Picture behind the collection's page and on its folder cards.
    var backdrop: String? = nil
    /// A glow in the theme colour around the focused folder.
    var glow: Bool = false

    /// The collection's own catalogs and its folders', each once.
    var allCatalogs: [String] {
        let all: [String] = catalogs + folders.flatMap { $0.catalogs }
        return all.distinct { $0 }
    }

    static let viewGrid = "grid"
    static let viewRows = "rows"
    static let viewTabs = "tabs"
    static let views = [viewGrid, viewRows, viewTabs]

    /// One line describing every value, for [CollectionStore.signature].
    var describe: String {
        let folderText: String = folders.map { "\($0.id):\($0.title):\($0.catalogs.joined(separator: ","))" }.joined(separator: "+")
        let parts: [String] = [id, title, catalogs.joined(separator: ","), String(pinned), folderText, view, String(combine),
                               backdrop ?? "", String(glow)]
        return parts.joined(separator: "|")
    }
}

/// A collection's row on Home: its titles together, or (with folders) its folder cards.
struct CollectionHomeRow: Identifiable, Equatable {
    let collectionId: String
    let title: String
    /// Above the add-on rows when true, below them otherwise.
    let pinned: Bool
    /// Titles from each catalog in turn; empty for a collection with folders.
    let items: [MetaPreview]
    let hasFolders: Bool

    var id: String { "collection/\(collectionId)" }
}

/// A collection, or one of its folders, opened as its own page.
struct CollectionPage: Equatable {
    let collectionId: String
    /// The folder that is open; nil for the collection's own catalogs ([CollectionStore.allFolder] too).
    let folderId: String?
    /// The page's name: the collection's or the folder's.
    let title: String

    var key: String { "collection/\(collectionId)" + (folderId.map { "/\($0)" } ?? "") }
}

/// One profile's collections, with JSON import and export. The port of `CollectionStore`.
@MainActor @Observable
final class CollectionStore {
    @ObservationIgnored private var profileId: String?

    private(set) var collections: [TitleCollection] = []

    /// The collection page that is open over the tab, or nil.
    var page: CollectionPage?

    /// The collections' rows on Home, built by [AppModel.buildCollectionRows].
    var homeRows: [CollectionHomeRow] = []
    /// What [homeRows] were built for, so they are only built again when something changed.
    @ObservationIgnored var rowsKey = ""
    @ObservationIgnored var rowsTask: Task<Void, Never>?
    /// The lists of a collection page already loaded, so Back from a title shows the page again at once.
    @ObservationIgnored var loadedLists: [String: [HomeRow]] = [:]

    /// The folder card that opens the collection's own catalogs, beside its folders.
    static let allFolder = "all"
    private static let key = "collections"

    /// Changes whenever Home has to be rebuilt for the collections.
    var signature: String { collections.map(\.describe).joined(separator: ";") }

    private func prefs(_ id: String) -> Prefs { Prefs.named("morivia_collections_\(id)") }

    func loadFor(_ id: String) {
        profileId = id
        let text: String = prefs(id).string(Self.key) ?? "[]"
        collections = Self.parse(text)
        page = nil
        homeRows = []
        rowsKey = ""
        loadedLists = [:]
    }

    func deleteFor(_ id: String) {
        prefs(id).clear()
        if id == profileId {
            collections = []
            homeRows = []
            page = nil
        }
    }

    @discardableResult
    func add(_ title: String) -> TitleCollection {
        let made = TitleCollection(id: UUID().uuidString.lowercased(), title: title, catalogs: [])
        change(collections + [made])
        return made
    }

    func update(_ changed: TitleCollection) {
        change(collections.map { $0.id == changed.id ? changed : $0 })
    }

    func remove(_ id: String) {
        change(collections.filter { $0.id != id })
    }

    /// Keeps only the collections named in [ids], in that order.
    func arrange(_ ids: [String]) {
        let known: [TitleCollection] = collections
        change(ids.compactMap { id in known.first { $0.id == id } })
    }

    /// What a JSON text holds, without adding it. Throws when there is nothing usable in it.
    func readJson(_ text: String) throws -> [TitleCollection] {
        let read: [TitleCollection] = Self.parse(text)
        if read.isEmpty { throw HttpError(code: 0, message: "nothing to import") }
        return read
    }

    /// Adds the collections; one with a known id replaces it.
    func addAll(_ read: [TitleCollection]) {
        let ids = Set(read.map(\.id))
        change(collections.filter { !ids.contains($0.id) } + read)
    }

    /// Adds the collections in a JSON text; one with a known id replaces it. Returns how many were read.
    @discardableResult
    func importJson(_ text: String) throws -> Int {
        let read: [TitleCollection] = try readJson(text)
        addAll(read)
        return read.count
    }

    func exportJson() -> String { Self.export(collections) }

    private func change(_ next: [TitleCollection]) {
        collections = next
        guard let profileId else { return }
        prefs(profileId).put(Self.key, Self.export(next))
    }

    // MARK: JSON

    static func export(_ list: [TitleCollection]) -> String {
        let array: [Any] = list.map { c -> JSONObject in
            let folders: [Any] = c.folders.map { f -> JSONObject in ["id": f.id, "title": f.title, "catalogs": f.catalogs] }
            var o: JSONObject = [:]
            o["id"] = c.id
            o["title"] = c.title
            o["pinned"] = c.pinned
            o["catalogs"] = c.catalogs
            o["folders"] = folders
            o["view"] = c.view
            o["combine"] = c.combine
            o["backdrop"] = c.backdrop ?? ""
            o["glow"] = c.glow
            return o
        }
        let options: JSONSerialization.WritingOptions = [.prettyPrinted, .sortedKeys, .withoutEscapingSlashes]
        guard let data = try? JSONSerialization.data(withJSONObject: array, options: options) else { return "[]" }
        return String(decoding: data, as: UTF8.self)
    }

    static func parse(_ text: String) -> [TitleCollection] {
        guard let array = parseJSON(text.trimmed) as? [Any] else { return [] }
        let read: [TitleCollection] = array.compactMap { raw -> TitleCollection? in
            guard let o = raw as? JSONObject else { return nil }
            let title: String = o.str("title")
            if title.trimmed.isEmpty { return nil }
            let folderList: [CollectionFolder] = o.objects("folders").compactMap { f -> CollectionFolder? in
                let name: String = f.str("title")
                if name.trimmed.isEmpty { return nil }
                let fid: String = f.str("id").trimmed.isEmpty ? UUID().uuidString.lowercased() : f.str("id")
                return CollectionFolder(id: fid, title: name, catalogs: f.strings("catalogs"))
            }
            let folders: [CollectionFolder] = folderList.distinct { $0.id }
            let view: String = TitleCollection.views.contains(o.str("view")) ? o.str("view") : TitleCollection.viewGrid
            let backdrop: String? = o.str("backdrop").hasPrefix("http") ? o.str("backdrop") : nil
            let id: String = o.str("id").trimmed.isEmpty ? UUID().uuidString.lowercased() : o.str("id")
            let pinned: Bool = flag(o, "pinned", true)
            let combine: Bool = flag(o, "combine", true)
            let glow: Bool = flag(o, "glow", false)
            return TitleCollection(id: id, title: title, catalogs: o.strings("catalogs"), pinned: pinned,
                                   folders: folders, view: view, combine: combine, backdrop: backdrop, glow: glow)
        }
        return read.distinct { $0.id }
    }

    /// A true/false value, or [fallback] when it is missing (org.json's optBoolean).
    private static func flag(_ o: JSONObject, _ key: String, _ fallback: Bool) -> Bool {
        if o.isNull(key) { return fallback }
        if let s = o[key] as? String { return s.lowercased() == "true" ? true : (s.lowercased() == "false" ? false : fallback) }
        return o.bool(key)
    }
}

/// A catalog key as collections name catalogs: add-on id, type and catalog id.
func collectionCatalogKey(_ addon: Addon, _ catalog: AddonCatalog) -> String { "\(addon.id)/\(catalog.type)/\(catalog.id)" }

/// Titles from each list in turn, each title once.
func titlesTogether(_ lists: [[MetaPreview]]) -> [MetaPreview] {
    let longest: Int = lists.map(\.count).max() ?? 0
    var out: [MetaPreview] = []
    for i in 0..<longest {
        for list in lists where i < list.count { out.append(list[i]) }
    }
    return out.distinct { $0.id }
}

extension AppModel {
    /// Every catalog a collection can use: the add-ons' and, with a TMDB key, TMDB's lists.
    func collectionCatalogs() -> [(Addon, AddonCatalog)] {
        var all: [(Addon, AddonCatalog)] = homeCatalogs()
        if tmdb.connected {
            let source: Addon = tmdb.source
            all += source.catalogs.map { (source, $0) }
        }
        return all
    }

    /// What the collections' Home rows depend on.
    private var collectionRowsKey: String {
        let parts: [String] = [collections.signature, String(addons.revision), String(tmdb.connected), String(media.revision)]
        return parts.joined(separator: "#")
    }

    /**
     * Builds the collections' Home rows, each from every catalog it names (hidden ones too). A collection with folders
     * is a row of folder cards; its titles load when one is opened. Does nothing when the rows are current.
     */
    func buildCollectionRows(force: Bool = false) {
        let store: CollectionStore = collections
        let key: String = collectionRowsKey
        if !force && key == store.rowsKey { return }
        store.rowsKey = key
        store.rowsTask?.cancel()
        store.loadedLists = [:]
        // A snapshot, so a collection deleted meanwhile cannot break the rows.
        let mine: [TitleCollection] = store.collections
        if mine.isEmpty {
            store.homeRows = []
            return
        }
        let every: [(Addon, AddonCatalog)] = collectionCatalogs()
        let addonStore: AddonStore = addons
        store.rowsTask = Task { [weak store] in
            var built = [CollectionHomeRow?](repeating: nil, count: mine.count)
            await withTaskGroup(of: (Int, CollectionHomeRow?).self) { group in
                for (i, c) in mine.enumerated() {
                    group.addTask { @MainActor in
                        let row: CollectionHomeRow? = await AppModel.collectionRow(c, every, addonStore)
                        return (i, row)
                    }
                }
                for await (i, row) in group { built[i] = row }
            }
            guard !Task.isCancelled, let store else { return }
            store.homeRows = built.compactMap { $0 }
        }
    }

    /// One row from a collection's catalogs, taking titles from each in turn.
    private static func collectionRow(_ c: TitleCollection, _ all: [(Addon, AddonCatalog)], _ store: AddonStore) async -> CollectionHomeRow? {
        func find(_ keys: [String]) -> [(Addon, AddonCatalog)] {
            keys.compactMap { key in all.first { collectionCatalogKey($0.0, $0.1) == key } }
        }
        if !c.folders.isEmpty {
            if find(c.allCatalogs).isEmpty { return nil }
            return CollectionHomeRow(collectionId: c.id, title: c.title, pinned: c.pinned, items: [], hasFolders: true)
        }
        let sources: [(Addon, AddonCatalog)] = find(c.catalogs)
        if sources.isEmpty { return nil }
        var lists: [[MetaPreview]] = []
        for source in sources {
            let items: [MetaPreview] = (try? await store.rowTitles(source.0, source.1)) ?? []
            lists.append(items)
        }
        let items: [MetaPreview] = titlesTogether(lists)
        if items.isEmpty { return nil }
        return CollectionHomeRow(collectionId: c.id, title: c.title, pinned: c.pinned, items: items, hasFolders: false)
    }
}
