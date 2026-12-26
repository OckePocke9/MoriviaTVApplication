import SwiftUI

/// Settings → Content & discovery: the installed add-ons and their order.
struct ContentPane: View {
    @Environment(AppModel.self) private var app
    @Environment(\.settingsPlace) private var place
    @State private var installing = false
    @State private var installBusy = false
    @State private var installError: String?
    @State private var refreshing = false
    @State private var openAddonId: String?
    /// Where the phone goes to manage the add-ons, while that dialog is open.
    @State private var remoteInput: PhoneWay?

    private enum PhoneWay: Equatable { case account(Int), here }

    var body: some View {
        let store = app.addons
        VStack(alignment: .leading, spacing: dp(10)) {
            PaneTitle(text: L("settings_content"))
            Text(L("addons_title")).font(MoriviaText.rowTitle).foregroundStyle(.white)
            Text(L("addons_intro")).font(MoriviaText.small).foregroundStyle(MoriviaColors.textSecondary)
            Spacer().frame(height: dp(6))
            SettingRow(title: L("addons_install"), subtitle: L("addons_install_sub")) {
                installError = nil
                installing = true
            }
            SettingRow(title: L("addons_refresh"), subtitle: L(refreshing ? "addons_refreshing" : "addons_refresh_sub"), busy: refreshing) {
                guard !refreshing else { return }
                refreshing = true
                Task {
                    await store.refreshAll()
                    app.showNotice("addons_refreshed")
                    refreshing = false
                }
            }
            // Add-ons, plugins and collections from another device, through a page on this TV.
            SettingRow(title: L("phone_title"), subtitle: L("phone_sub")) {
                remoteInput = app.sync.addonPageNumber().map { .account($0) } ?? .here
            }
            Spacer().frame(height: dp(8))
            if store.addons.isEmpty {
                Text(L("addons_none")).font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary)
            }
            ForEach(Array(store.addons.enumerated()), id: \.element.id) { index, addon in
                AddonRow(addon: addon, number: index + 1) { openAddonId = addon.id }
            }
            if !app.experience.essential {
                MediaServersSection()
                PluginsSection()
                CollectionsSection()
                CatalogArrangement()
            }
        }
        .overDialog(remoteInput) { way in
            // With an account the add-ons are managed on morivia.app; without one, on a page of the TV's own.
            switch way {
            case .account(let profile): AddonPhoneDialog(title: L("phone_title"), profile: profile) { remoteInput = nil }
            case .here: RemoteInputDialog { remoteInput = nil }
            }
        }
        .overDialog(when: installing) {
            TextEntryDialog(title: L("addons_install"), message: L("addons_install_message"), hint: L("addons_install_hint"),
                            confirmLabel: L("addons_install_button"), busy: installBusy, error: installError,
                            onDismiss: { installing = false }) { url in
                installBusy = true
                installError = nil
                Task {
                    do {
                        _ = try await store.install(url, byUser: true)
                        installing = false
                        app.showNotice("addons_installed")
                    } catch {
                        installError = L("addons_install_failed")
                    }
                    installBusy = false
                }
            }
        }
        .overDialog(store.addons.first { $0.id == openAddonId }) { open in
            AddonDialog(addon: open, position: store.addons.firstIndex { $0.id == open.id } ?? 0, count: store.addons.count,
                        onMove: { store.move(open, $0) },
                        onRemove: {
                            store.removeByUser(open)
                            openAddonId = nil
                            // Its row took the focus with it.
                            place?.give(L("addons_install"))
                        },
                        onDismiss: { openAddonId = nil })
        }
    }
}

/// What an add-on gives: its version and the kinds of things it serves.
func addonSummary(_ addon: Addon) -> String {
    var parts: [String] = []
    if !addon.version.isEmpty { parts.append("v" + addon.version) }
    var kinds: [String] = []
    for r in addon.resources {
        let key: String?
        switch r.name {
        case "catalog": key = "addons_res_catalogs"
        case "meta": key = "addons_res_details"
        case "stream": key = "addons_res_streams"
        case "subtitles": key = "addons_res_subtitles"
        case "addon_catalog": key = "addons_res_addon_lists"
        default: key = nil
        }
        if let key, !kinds.contains(key) { kinds.append(key) }
    }
    parts.append(contentsOf: kinds.map { L($0) })
    return parts.joined(separator: " · ")
}

/// An add-on in the list: its logo, name and what it serves, and its place in the order on the right.
private struct AddonRow: View {
    let addon: Addon
    let number: Int
    let action: () -> Void

    var body: some View {
        FocusButton(action: action) { focused in
            RowFace(title: addon.name, subtitle: addonSummary(addon), softSubtitle: false, focused: focused,
                    leading: AnyView(AddonLogo(addon: addon))) {
                Text("\(number)").font(MoriviaText.small)
                    .foregroundStyle(focused ? MoriviaColors.inkDark.opacity(0.6) : MoriviaColors.textTertiary)
            }
        }
        .settingsFocus("addon:" + addon.id)
    }
}

/// The add-on's logo on a dark tile; its initial stands in until the logo has loaded.
private struct AddonLogo: View {
    let addon: Addon

    var body: some View {
        ZStack {
            RoundedRectangle(cornerRadius: dp(10)).fill(Color.black.opacity(0.55))
            // The initial stands in until the logo has loaded, so a see-through logo never shows it behind.
            if let logo = addon.logo, let url = URL(string: logo) {
                AsyncImage(url: url) { phase in
                    if let image = phase.image { image.resizable().scaledToFit() } else { initial }
                }
            } else {
                initial
            }
        }
        .frame(width: dp(40), height: dp(40))
        .clipShape(RoundedRectangle(cornerRadius: dp(10)))
    }

    private var initial: some View {
        Text(addon.name.prefix(1).uppercased()).font(MoriviaText.rowTitle).foregroundStyle(.white)
    }
}

/// One add-on: what it is, where it is in the order, and moving or removing it.
private struct AddonDialog: View {
    let addon: Addon
    let position: Int
    let count: Int
    let onMove: (Int) -> Void
    let onRemove: () -> Void
    let onDismiss: () -> Void
    @State private var confirmRemove = false
    @FocusState private var first: Bool

    /// The card's width less its edges.
    private static let wide = dp(456)

    var body: some View {
        MoriviaDialog(spacing: 0, onDismiss: onDismiss) {
            HStack(spacing: dp(14)) {
                AddonLogo(addon: addon)
                VStack(alignment: .leading, spacing: 0) {
                    Text(addon.name).font(MoriviaText.title).foregroundStyle(.white)
                    Text(addonSummary(addon)).font(MoriviaText.small).foregroundStyle(MoriviaColors.textSecondary)
                }
            }
            if !addon.description.isEmpty {
                Text(ownDirection(addon.description)).font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary).lineLimit(4)
                    .padding(.top, dp(14))
            }
            VStack(alignment: .leading, spacing: dp(6)) {
                Text(addon.manifestUrl).font(MoriviaText.small).foregroundStyle(MoriviaColors.textTertiary).lineLimit(1)
                Text(L("addons_position", position + 1, count)).font(MoriviaText.small).foregroundStyle(MoriviaColors.textTertiary)
            }
            .padding(.top, dp(8))
            DialogCloser { close in
                VStack(spacing: dp(10)) {
                    CapsuleButton(L("addons_move_up"), width: Self.wide) { onMove(-1) }.focused($first)
                    CapsuleButton(L("addons_move_down"), width: Self.wide) { onMove(1) }
                    CapsuleButton(L(confirmRemove ? "addons_remove_confirm" : "addons_remove"), width: Self.wide, softText: true) {
                        if confirmRemove { close(onRemove) } else { confirmRemove = true }
                    }
                    CapsuleButton(L("addons_close"), width: Self.wide) { close(onDismiss) }
                }
            }
            .padding(.top, dp(22))
        }
        .task { await takeFocus({ first }, { first = true }) }
    }
}
