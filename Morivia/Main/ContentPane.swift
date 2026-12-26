import SwiftUI

/// Settings → Content & discovery: the installed add-ons and their order.
struct ContentPane: View {
    @Environment(AppModel.self) private var app
    @State private var installing = false
    @State private var installBusy = false
    @State private var installError: String?
    @State private var refreshing = false
    @State private var openAddonId: String?
    @State private var remoteInput = false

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
            SettingRow(title: L("addons_refresh"), subtitle: L(refreshing ? "addons_refreshing" : "addons_refresh_sub")) {
                guard !refreshing else { return }
                refreshing = true
                Task {
                    await store.refreshAll()
                    app.showNotice("addons_refreshed")
                    refreshing = false
                }
            }
            // Add-ons, plugins and collections from another device, through a page on this TV.
            SettingRow(title: L("phone_title"), subtitle: L("phone_sub")) { remoteInput = true }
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
        .fullScreenCover(isPresented: $remoteInput) {
            RemoteInputDialog { remoteInput = false }
                .presentationBackground(.clear)
        }
        .fullScreenCover(isPresented: $installing) {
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
            .presentationBackground(.clear)
        }
        .fullScreenCover(isPresented: Binding(get: { openAddonId != nil }, set: { if !$0 { openAddonId = nil } })) {
            if let open = store.addons.first(where: { $0.id == openAddonId }) {
                AddonDialog(addon: open, position: store.addons.firstIndex(of: open) ?? 0, count: store.addons.count,
                            onMove: { store.move(open, $0) },
                            onRemove: {
                                store.removeByUser(open)
                                openAddonId = nil
                            },
                            onDismiss: { openAddonId = nil })
                    .presentationBackground(.clear)
            }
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
            HStack(spacing: dp(16)) {
                AddonLogo(addon: addon)
                VStack(alignment: .leading, spacing: dp(3)) {
                    Text(addon.name).font(MoriviaText.rowTitle).lineLimit(1)
                    Text(addonSummary(addon)).font(MoriviaText.small).opacity(focused ? 0.75 : 0.62).lineLimit(2)
                }
                Spacer(minLength: dp(12))
                Text("\(number)").font(MoriviaText.small)
                    .foregroundStyle(focused ? MoriviaColors.inkDark.opacity(0.6) : MoriviaColors.textTertiary)
            }
            .foregroundStyle(focused ? MoriviaColors.inkDark : .white)
            .padding(.horizontal, dp(20))
            .padding(.vertical, dp(12))
            .frame(maxWidth: .infinity, minHeight: dp(56), alignment: .leading)
            .background(RoundedRectangle(cornerRadius: dp(14)).fill(focused ? Color.white : MoriviaColors.glassRest))
        }
    }
}

/// The add-on's logo on a dark tile; its initial stands in until the logo has loaded.
private struct AddonLogo: View {
    let addon: Addon

    var body: some View {
        ZStack {
            RoundedRectangle(cornerRadius: dp(10)).fill(Color.black.opacity(0.55))
            Text(addon.name.prefix(1).uppercased()).font(MoriviaText.rowTitle).foregroundStyle(.white)
            if let logo = addon.logo, let url = URL(string: logo) {
                AsyncImage(url: url) { phase in
                    if let image = phase.image {
                        ZStack {
                            RoundedRectangle(cornerRadius: dp(10)).fill(Color.black.opacity(0.55))
                            image.resizable().scaledToFit()
                        }
                    }
                }
            }
        }
        .frame(width: dp(40), height: dp(40))
        .clipShape(RoundedRectangle(cornerRadius: dp(10)))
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

    var body: some View {
        MoriviaDialog(onDismiss: onDismiss) {
            HStack(spacing: dp(14)) {
                AddonLogo(addon: addon)
                VStack(alignment: .leading, spacing: 0) {
                    Text(addon.name).font(MoriviaText.title).foregroundStyle(.white)
                    Text(addonSummary(addon)).font(MoriviaText.small).foregroundStyle(MoriviaColors.textSecondary)
                }
            }
            if !addon.description.isEmpty {
                Text(addon.description).font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary).lineLimit(4)
            }
            VStack(alignment: .leading, spacing: dp(6)) {
                Text(addon.manifestUrl).font(MoriviaText.small).foregroundStyle(MoriviaColors.textTertiary).lineLimit(1).truncationMode(.middle)
                Text(L("addons_position", position + 1, count)).font(MoriviaText.small).foregroundStyle(MoriviaColors.textTertiary)
            }
            VStack(spacing: dp(10)) {
                CapsuleButton(L("addons_move_up"), width: dp(396)) { onMove(-1) }
                CapsuleButton(L("addons_move_down"), width: dp(396)) { onMove(1) }
                CapsuleButton(L(confirmRemove ? "addons_remove_confirm" : "addons_remove"), width: dp(396)) {
                    if confirmRemove { onRemove() } else { confirmRemove = true }
                }
                CapsuleButton(L("addons_close"), width: dp(396), action: onDismiss)
            }
        }
    }
}

/// A question with one line to type on the TV's keyboard.
struct TextEntryDialog: View {
    let title: String
    var message: String? = nil
    var hint: String = ""
    var initial: String = ""
    let confirmLabel: String
    var busy = false
    var error: String? = nil
    let onDismiss: () -> Void
    let onConfirm: (String) -> Void
    @State private var text = ""
    @State private var filled = false
    @State private var remoteInput = false
    @FocusState private var field: Bool

    var body: some View {
        MoriviaDialog(width: dp(560), onDismiss: onDismiss) {
            Text(title).font(MoriviaText.title).foregroundStyle(.white)
            if let message { Text(message).font(MoriviaText.small).foregroundStyle(MoriviaColors.textSecondary) }
            TextField(hint, text: $text).focused($field).autocorrectionDisabled().textInputAutocapitalization(.never)
            if let error { Text(error).font(MoriviaText.small).foregroundStyle(Color(hex: 0xFF8A8A)) }
            HStack(spacing: dp(12)) {
                if busy {
                    MoriviaSpinner()
                } else {
                    CapsuleButton(confirmLabel, primary: true) { if !text.trimmed.isEmpty { onConfirm(text.trimmed) } }
                }
                CapsuleButton(L("pin_cancel"), action: onDismiss)
                // Long text is easier to type on another device.
                CapsuleButton(L("phone_text_button")) { if !busy { remoteInput = true } }
            }
        }
        .onAppear {
            // Coming back from remote input keeps what the other device sent.
            if !filled {
                filled = true
                text = initial
            }
            field = true
        }
        .fullScreenCover(isPresented: $remoteInput) {
            RemoteTextDialog(title: title, onText: { typed in
                text = String(typed.prefix(2_000))
                remoteInput = false
            }, onDismiss: { remoteInput = false })
            .presentationBackground(.clear)
        }
    }
}
