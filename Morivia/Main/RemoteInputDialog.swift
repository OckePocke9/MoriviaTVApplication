import SwiftUI

/// A QR code on white for the remote input page, with the address under the words beside it.
private struct RemoteInputAddress: View {
    let url: String
    let words: String

    var body: some View {
        HStack(alignment: .center, spacing: dp(24)) {
            ZStack {
                RoundedRectangle(cornerRadius: dp(14)).fill(Color.white)
                QrCode(text: url).padding(dp(14))
            }
            .frame(width: dp(190), height: dp(190))
            VStack(alignment: .leading, spacing: dp(12)) {
                Text(words).font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary)
                Text(url).font(MoriviaText.small).foregroundStyle(.white).lineLimit(2)
            }
        }
    }
}

/// The page on the TV's own network, while it starts, once it runs, or when the TV is on no network.
private struct RemoteInputAddressState: View {
    let started: Bool
    let url: String?
    let words: String

    var body: some View {
        if !started {
            MoriviaSpinner()
        } else if let url {
            RemoteInputAddress(url: url, words: words)
        } else {
            Text(L("phone_no_network")).font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary)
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
        .onAppear { buttonFocused = true }
        .onChange(of: stage) { _, _ in
            Task { @MainActor in buttonFocused = true }
        }
    }

    @ViewBuilder
    private var pageView: some View {
        if !failed.isEmpty {
            Text(L("phone_title")).font(MoriviaText.title).foregroundStyle(.white)
            Text(L("phone_failed", failed.joined(separator: "\n"))).font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary)
            CapsuleButton(L("addons_close"), primary: true, action: onDone).focused($buttonFocused)
        } else if let pending = change {
            confirmView(pending)
        } else {
            Text(L("phone_title")).font(MoriviaText.title).foregroundStyle(.white)
            RemoteInputAddressState(started: started, url: url, words: L("phone_scan"))
            CapsuleButton(L("addons_close"), action: onDone).focused($buttonFocused)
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
                                   send: L("phone_page_send"), sent: L("phone_page_sent"), plugins: L("phone_page_plugins"))
        let addonEntries: [RemoteInputEntry] = app.addons.addons.map { RemoteInputEntry(key: $0.manifestUrl, name: $0.name) }
        let collectionEntries: [RemoteInputEntry] = app.collections.collections.map { RemoteInputEntry(key: $0.id, name: $0.title) }
        let pluginEntries: [RemoteInputEntry] = app.plugins.repositories.map { RemoteInputEntry(key: $0.url, name: $0.name) }
        let server = RemoteInputServer(texts: texts, addons: addonEntries, collections: collectionEntries, plugins: pluginEntries,
                                 onChange: { got in change = got })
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
            RemoteInputAddressState(started: started, url: url, words: L("phone_text_scan"))
            CapsuleButton(L("addons_close"), action: onDismiss).focused($buttonFocused)
        }
        .task { await serve() }
        .onAppear { buttonFocused = true }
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
