import SwiftUI

/// The page's code and address, on a line of their own once the page runs. The row keeps its room meanwhile, so nothing
/// moves; a TV that is on no network says so there.
private struct RemoteInputAddress: View {
    let started: Bool
    let url: String?

    var body: some View {
        SoftChange(value: started ? url ?? "" : nil, alignment: .leading) { (address: String?) in
            if let address, !address.isEmpty {
                HStack(spacing: dp(24)) {
                    PhoneCode(text: address)
                    Text(address).font(MoriviaText.small).foregroundStyle(.white).lineLimit(2)
                }
            } else {
                Text(address == nil ? " " : L("phone_no_network")).font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary)
                    .frame(height: address == nil ? dp(190) : nil)
            }
        }
    }
}

/// What a change from remote input does, worked out once for the confirm page and the change itself.
private struct RemoteInputPlan {
    let lines: [String]
    let wanted: [String]
    let newRepositories: [String]
    let goneRepositories: [PluginRepository]
}

/**
 * Add-ons, plugins and collections from another device: shows the address for that device, then asks the TV to confirm or reject
 * what it sent.
 */
struct RemoteInputDialog: View {
    let onDone: () -> Void
    @Environment(AppModel.self) private var app
    @State private var change: RemoteInputChange?
    @State private var failed: [String] = []
    @State private var busy = false
    // A new page after every answer, so the other device always sees the current lists.
    @State private var round = 0
    @State private var url: String?
    @State private var started = false
    @FocusState private var buttonFocused: Bool

    /// Which page shows: 0 the address, 1 the confirm page, 2 what could not be added.
    private var stage: Int {
        if !failed.isEmpty { return 2 }
        return change == nil ? 0 : 1
    }

    var body: some View {
        MoriviaDialog(width: dp(640), onDismiss: onDone) {
            pageView
        }
        .task(id: round) { await serve() }
        .task(id: stage) { await takeFocus({ buttonFocused }, { buttonFocused = true }) }
    }

    @ViewBuilder
    private var pageView: some View {
        if !failed.isEmpty {
            Text(L("phone_title")).font(MoriviaText.title).foregroundStyle(.white)
            Text(L("phone_failed", failed.joined(separator: "\n"))).font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary)
            ClosingButton(L("addons_close"), primary: true, action: onDone).focused($buttonFocused)
        } else if let pending = change {
            confirmView(pending)
        } else {
            Text(L("phone_title")).font(MoriviaText.title).foregroundStyle(.white)
            Text(L("addons_tv_page_here")).font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary)
            RemoteInputAddress(started: started, url: url)
            Text(L("addons_tv_page_account")).font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary)
            ClosingButton(L("addons_close"), action: onDone).focused($buttonFocused)
        }
    }

    @ViewBuilder
    private func confirmView(_ pending: RemoteInputChange) -> some View {
        let plan: RemoteInputPlan = planFor(pending)
        Text(L("phone_confirm_title")).font(MoriviaText.title).foregroundStyle(.white)
        if plan.lines.isEmpty {
            Text(L("phone_no_changes")).font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary)
        }
        ForEach(Array(plan.lines.enumerated()), id: \.offset) { _, line in
            Text(line).font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary).lineLimit(5)
        }
        HStack(spacing: dp(12)) {
            // "Reject" has the focus, so a stray press changes nothing.
            CapsuleButton(L("phone_reject"), primary: true) {
                if !busy {
                    change = nil
                    round += 1
                }
            }
            .focused($buttonFocused)
            CapsuleButton(L("phone_confirm")) { confirm(pending, plan) }
            if busy { MoriviaSpinner(size: dp(22)) }
        }
    }

    /// Runs the page while this round lasts, and stops it when the round ends or the dialog closes.
    @MainActor
    private func serve() async {
        url = nil
        started = false
        let texts = RemoteInputPageTexts(title: "Morivia", addons: L("addons_title"), address: L("phone_page_url"), add: L("phone_page_add"),
                                   collections: L("phone_page_collections"), importLabel: L("phone_page_import"),
                                   send: L("phone_page_send"), sent: L("phone_page_sent"), stale: L("phone_page_stale"),
                                   plugins: L("phone_page_plugins"))
        let addons = app.addons.addons
        let repositories = app.plugins.repositories
        let addonRows = RemoteRows("#addon-", addons.map(\.manifestUrl))
        let pluginRows = RemoteRows("#plugin-", repositories.map(\.url))
        let addonEntries: [RemoteInputEntry] = zip(addonRows.ids, addons).map { id, addon in
            RemoteInputEntry(key: id, name: RemoteRows.shown(addon.name, addon.manifestUrl))
        }
        let collectionEntries: [RemoteInputEntry] = app.collections.collections.map { RemoteInputEntry(key: $0.id, name: $0.title) }
        let pluginEntries: [RemoteInputEntry] = zip(pluginRows.ids, repositories).map { id, repository in
            RemoteInputEntry(key: id, name: RemoteRows.shown(repository.name, repository.url))
        }
        let server = RemoteInputServer(texts: texts, addons: addonEntries, collections: collectionEntries, plugins: pluginEntries,
                                 accepts: { sent in addonRows.know(sent.addons) && pluginRows.know(sent.plugins) },
                                 onChange: { sent in
                                     change = RemoteInputChange(addons: addonRows.read(sent.addons), plugins: pluginRows.read(sent.plugins),
                                                                collections: sent.collections, imported: sent.imported)
                                 })
        server.start { address in
            url = address
            started = true
        }
        while !Task.isCancelled {
            try? await Task.sleep(for: .seconds(60))
        }
        server.close()
    }

    @MainActor
    private func planFor(_ pending: RemoteInputChange) -> RemoteInputPlan {
        let installed: [Addon] = app.addons.addons
        let installedUrls: [String] = installed.map { $0.manifestUrl }
        let added: [String] = pending.addons.filter { !installedUrls.contains($0) }
        let removed: [String] = installed.filter { !pending.addons.contains($0.manifestUrl) }.map { $0.name }
        let known: [TitleCollection] = app.collections.collections
        let dropped: [String] = known.filter { !pending.collections.contains($0.id) }.map { $0.title }
        let kept: [String] = installedUrls.filter { pending.addons.contains($0) }
        let keptCollections: [String] = known.map { $0.id }.filter { pending.collections.contains($0) }
        let plugins: PluginStore = app.plugins
        let repositories: [PluginRepository] = plugins.repositories
        let repositoryUrls: [String] = repositories.map { $0.url }
        // A typed short form or address counts as the repository it stands for.
        let wanted: [String] = pending.plugins.map { typed -> String in
            let full: String? = try? plugins.address(typed)
            return full ?? typed
        }
        let newRepositories: [String] = wanted.filter { !repositoryUrls.contains($0) }
        let goneRepositories: [PluginRepository] = repositories.filter { !wanted.contains($0.url) }
        let keptRepositories: [String] = repositoryUrls.filter { wanted.contains($0) }
        let addonsMoved: Bool = kept != pending.addons.filter { kept.contains($0) }
        let collectionsMoved: Bool = keptCollections != pending.collections.filter { keptCollections.contains($0) }
        let pluginsMoved: Bool = keptRepositories != wanted.filter { keptRepositories.contains($0) }
        var lines: [String] = []
        let adds: [String] = added + newRepositories
        if !adds.isEmpty { lines.append(L("phone_adds", adds.joined(separator: ", "))) }
        let removes: [String] = removed + dropped + goneRepositories.map { $0.name }
        if !removes.isEmpty { lines.append(L("phone_removes", removes.joined(separator: ", "))) }
        if addonsMoved || collectionsMoved || pluginsMoved { lines.append(L("phone_order")) }
        if !pending.imported.trimmed.isEmpty { lines.append(L("phone_imports")) }
        return RemoteInputPlan(lines: lines, wanted: wanted, newRepositories: newRepositories, goneRepositories: goneRepositories)
    }

    @MainActor
    private func confirm(_ pending: RemoteInputChange, _ plan: RemoteInputPlan) {
        if busy { return }
        busy = true
        let addons: AddonStore = app.addons
        let collections: CollectionStore = app.collections
        let plugins: PluginStore = app.plugins
        Task { @MainActor in
            var problems: [String] = await addons.arrange(pending.addons, byUser: true)
            collections.arrange(pending.collections)
            for repository in plan.goneRepositories { plugins.remove(repository) }
            for address in plan.newRepositories {
                do {
                    try await plugins.add(address)
                } catch {
                    problems.append(address)
                }
            }
            plugins.arrange(plan.wanted)
            if !pending.imported.trimmed.isEmpty {
                do {
                    try collections.importJson(pending.imported)
                } catch {
                    problems.append("JSON")
                }
            }
            busy = false
            if problems.isEmpty {
                app.showNotice("phone_done")
                onDone()
            } else {
                failed = problems
            }
        }
    }
}

/// A code to scan; the page it opens on the other device sends a font file to the TV.
struct FontFromPhone: View {
    let onKept: () -> Void
    let onRemove: () -> Void
    let onDismiss: () -> Void
    @State private var url: String?
    @State private var started = false
    @State private var kept = false
    @FocusState private var close: Bool

    /// The page's answer reaches the other device before the page goes.
    private static let answered: Duration = .milliseconds(800)

    var body: some View {
        MoriviaDialog(width: dp(640), onDismiss: onDismiss) {
            Text(L("subtitle_font_phone")).font(MoriviaText.title).foregroundStyle(.white)
            Text(L("phone_font_scan")).font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary)
            RemoteInputAddress(started: started, url: url)
            HStack(spacing: dp(12)) {
                ClosingButton(L("addons_close"), action: onDismiss).focused($close)
                if SubtitleFont.shared.name != nil && !kept { ClosingButton(L("subtitle_font_remove"), action: onRemove) }
            }
        }
        .task { await serve() }
        .task { await takeFocus({ close }, { close = true }) }
        .task(id: kept) {
            guard kept, (try? await Task.sleep(for: Self.answered)) != nil else { return }
            onKept()
        }
    }

    @MainActor
    private func serve() async {
        let texts = RemoteInputPageTexts(title: "Morivia", send: L("phone_page_send"), sent: L("phone_font_done"), font: L("phone_font_pick"),
                                         fontBad: L("phone_font_bad"))
        let server = RemoteInputServer(texts: texts, addons: [], collections: [], plugins: [], onFont: { data in
            let taken = SubtitleFont.shared.keep(data)
            if taken { kept = true }
            return taken
        }, onChange: { _ in })
        server.start { address in
            url = address
            started = true
        }
        while !Task.isCancelled { try? await Task.sleep(for: .seconds(60)) }
        server.close()
    }
}

/**
 * Typing a field on another device: a page on the TV's own network, opened with the QR code, with one field. What is sent
 * fills the TV's field; nothing leaves the home network.
 */
struct RemoteTextDialog: View {
    let title: String
    let onText: (String) -> Void
    let onDismiss: () -> Void
    @State private var url: String?
    @State private var started = false
    @FocusState private var buttonFocused: Bool

    var body: some View {
        MoriviaDialog(width: dp(640), onDismiss: onDismiss) {
            Text(L("phone_text_title")).font(MoriviaText.title).foregroundStyle(.white)
            Text(L("phone_text_scan")).font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary)
            RemoteInputAddress(started: started, url: url)
            ClosingButton(L("addons_close"), action: onDismiss).focused($buttonFocused)
        }
        .task { await serve() }
        .task { await takeFocus({ buttonFocused }, { buttonFocused = true }) }
    }

    @MainActor
    private func serve() async {
        let sent: String = L("phone_text_sent")
        let texts = RemoteInputPageTexts(title: title, send: L("phone_page_send"), sent: sent, key: title)
        let fill: (String) -> Void = onText
        let server = RemoteInputServer(texts: texts, addons: [], collections: [], plugins: [],
                                 onKey: { typed -> KeyAnswer in
                                     fill(typed)
                                     return KeyAnswer(accepted: true, message: sent)
                                 },
                                 onChange: { _ in })
        server.start { address in
            url = address
            started = true
        }
        while !Task.isCancelled {
            try? await Task.sleep(for: .seconds(60))
        }
        server.close()
    }
}
