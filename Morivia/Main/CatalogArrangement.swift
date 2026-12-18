import SwiftUI

/// One add-on catalog in Home's order.
private struct ArrangedCatalog: Identifiable {
    let id: String
    let addon: Addon
    let catalog: AddonCatalog

    var label: String { catalog.name + "  ·  " + typeLabel(catalog.type) }
}

/// Every add-on catalog in Home's order: move it, pin it to the top, feature it, or keep it off Home.
/// The port of `CatalogArrangement`.
struct CatalogArrangement: View {
    @Environment(AppModel.self) private var app
    @State private var open: String?

    var body: some View {
        let settings: ProfileSettings = app.settings
        let entries: [ArrangedCatalog] = arranged()
        if !entries.isEmpty {
            VStack(alignment: .leading, spacing: dp(10)) {
                Spacer().frame(height: dp(14))
                Text(L("catalogs_title")).font(MoriviaText.rowTitle).foregroundStyle(.white)
                Text(L("catalogs_intro")).font(MoriviaText.small).foregroundStyle(MoriviaColors.textSecondary)
                ForEach(entries) { entry in
                    let hidden: Bool = settings.hiddenCatalogs.contains(entry.id)
                    let subtitle: String = hidden ? entry.addon.name + "  ·  " + L("catalogs_hidden") : entry.addon.name
                    // Keyed by the catalog, so the focus moves along with a catalog that is moved.
                    SettingRow(title: entry.label, subtitle: subtitle) { open = entry.id }
                        .id(entry.id)
                }
            }
            .fullScreenCover(isPresented: Binding(get: { open != nil }, set: { if !$0 { open = nil } })) {
                dialog(entries)
                    .presentationBackground(.clear)
            }
        }
    }

    private func arranged() -> [ArrangedCatalog] {
        let all: [(Addon, AddonCatalog)] = app.homeCatalogs()
        let ordered: [(Addon, AddonCatalog)] = app.settings.arranged(all) { app.catalogKey($0.0, $0.1) }
        return ordered.map { ArrangedCatalog(id: app.catalogKey($0.0, $0.1), addon: $0.0, catalog: $0.1) }
    }

    @ViewBuilder
    private func dialog(_ entries: [ArrangedCatalog]) -> some View {
        let keys: [String] = entries.map(\.id)
        if let key = open, let index = keys.firstIndex(of: key) {
            let settings: ProfileSettings = app.settings
            let hidden: Bool = settings.hiddenCatalogs.contains(key)
            let featured: Bool = settings.heroCatalogs.contains(key)
            ChoiceDialog(title: entries[index].label, choices: choices(index: index, last: keys.count - 1, hidden: hidden, featured: featured),
                         selected: nil, mark: false, onDismiss: { open = nil }) { picked in
                open = nil
                switch picked {
                case "up": move(keys, from: index, to: index - 1)
                case "down": move(keys, from: index, to: index + 1)
                case "top": move(keys, from: index, to: 0)
                case "hide": settings.setCatalogHidden(key, !hidden)
                case "hero": settings.setHeroCatalog(key, !featured)
                default: break
                }
            }
        }
    }

    private func choices(index: Int, last: Int, hidden: Bool, featured: Bool) -> [Choice] {
        var list: [Choice] = []
        if index > 0 {
            list.append(Choice(id: "up", label: L("addons_move_up")))
            list.append(Choice(id: "top", label: L("catalogs_pin")))
        }
        if index < last { list.append(Choice(id: "down", label: L("addons_move_down"))) }
        list.append(Choice(id: "hero", label: L(featured ? "catalogs_unfeature" : "catalogs_feature")))
        list.append(Choice(id: "hide", label: L(hidden ? "catalogs_show" : "catalogs_hide")))
        return list
    }

    private func move(_ keys: [String], from: Int, to: Int) {
        var order: [String] = keys
        let moved: String = order.remove(at: from)
        order.insert(moved, at: to)
        app.settings.changeCatalogOrder(order)
    }
}
