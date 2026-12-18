import SwiftUI

/// Which window of the plugin settings is open.
private enum PluginAsk: Hashable {
    case none, add, repository, provider, test
}

/// Settings → Content: plugin repositories and their providers. The port of `PluginsSection`.
struct PluginsSection: View {
    @Environment(AppModel.self) private var app
    @State private var ask: PluginAsk = .none
    @State private var busy = false
    @State private var error: String?
    @State private var openUrl: String?
    @State private var openProvider: String?
    /// The provider being tested, and what the test found.
    @State private var testing: String?
    @State private var result: String?
    @FocusState private var addFocused: Bool

    var body: some View {
        let store: PluginStore = app.plugins
        VStack(alignment: .leading, spacing: dp(10)) {
            Spacer().frame(height: dp(14))
            Text(L("plugins_title")).font(MoriviaText.rowTitle).foregroundStyle(.white)
            Text(L("plugins_intro")).font(MoriviaText.small).foregroundStyle(MoriviaColors.textSecondary)
            if !store.repositories.isEmpty {
                SettingToggle(title: L("plugins_use"), checked: store.enabled) { store.changeEnabled($0) }
            }
            ForEach(store.repositories) { repository in
                SettingRow(title: repository.name, subtitle: summary(repository)) {
                    openUrl = repository.url
                    ask = .repository
                }
            }
            SettingRow(title: L("plugins_add")) {
                error = nil
                ask = .add
            }
            .focused($addFocused)
        }
        .fullScreenCover(isPresented: Binding(get: { ask != .none }, set: { if !$0 { ask = .none } })) {
            // Each window is its own, so focus starts afresh when one replaces another.
            dialog
                .id(ask)
                .presentationBackground(.clear)
        }
    }

    private func summary(_ repository: PluginRepository) -> String {
        let store: PluginStore = app.plugins
        let on: Int = repository.providers.filter { store.isOn(repository, $0) }.count
        return L("plugins_summary", repository.version, on, repository.providers.count)
    }

    private var repository: PluginRepository? { app.plugins.repositories.first { $0.url == openUrl } }

    private func provider(_ repository: PluginRepository) -> PluginProvider? {
        repository.providers.first { $0.id == openProvider }
    }

    // MARK: Windows

    @ViewBuilder
    private var dialog: some View {
        switch ask {
        case .none:
            EmptyView()
        case .add:
            TextEntryDialog(title: L("plugins_add"), message: L("plugins_add_message"), hint: "https://…/manifest.json",
                            confirmLabel: L("plugins_add_button"), busy: busy, error: error,
                            onDismiss: { ask = .none }) { text in
                addRepository(text) { ask = .none }
            }
        case .repository:
            repositoryWindow
        case .provider:
            providerWindow
        case .test:
            ChoiceDialog(title: testing ?? "", choices: [Choice(id: "close", label: result ?? L("plugins_testing"))],
                         mark: false, onDismiss: { closeTest() }) { _ in
                closeTest()
            }
        }
    }

    @ViewBuilder
    private var repositoryWindow: some View {
        if let r = repository {
            ChoiceDialog(title: r.name, choices: repositoryChoices(r), mark: false, onDismiss: {
                openUrl = nil
                error = nil
                ask = .none
            }) { picked in
                pickInRepository(picked, r)
            }
        }
    }

    @ViewBuilder
    private var providerWindow: some View {
        if let r = repository, let p = provider(r) {
            let on: Bool = app.plugins.isOn(r, p)
            let detail: String = p.description.trimmed.isEmpty ? "v" + p.version : p.description
            let choices: [Choice] = [
                Choice(id: "toggle", label: L(on ? "plugins_turn_off" : "plugins_turn_on"), detail: detail),
                Choice(id: "test", label: L("plugins_test"))
            ]
            ChoiceDialog(title: p.name, choices: choices, mark: false, onDismiss: {
                openProvider = nil
                ask = .repository
            }) { picked in
                openProvider = nil
                if picked == "toggle" {
                    app.plugins.setOn(r, p, !on)
                    ask = .repository
                } else {
                    test(r, p)
                }
            }
        }
    }

    private func repositoryChoices(_ r: PluginRepository) -> [Choice] {
        let store: PluginStore = app.plugins
        let onWord: String = L("plugins_on")
        let offWord: String = L("plugins_off")
        var list: [Choice] = r.providers.map { p in
            Choice(id: "p:" + p.id, label: p.name, detail: store.isOn(r, p) ? onWord : offWord)
        }
        list.append(Choice(id: "refresh", label: L(busy ? "plugins_refreshing" : "plugins_refresh"), detail: error))
        list.append(Choice(id: "remove", label: L("plugins_remove"), detail: r.url))
        return list
    }

    private func pickInRepository(_ picked: String, _ r: PluginRepository) {
        if picked.hasPrefix("p:") {
            openProvider = String(picked.dropFirst(2))
            ask = .provider
        } else if picked == "refresh" {
            if !busy { addRepository(r.url) {} }
        } else if picked == "remove" {
            app.plugins.remove(r)
            openUrl = nil
            ask = .none
            // Focus goes to "Add repository" once the window has closed.
            Task {
                try? await Task.sleep(for: .milliseconds(400))
                addFocused = true
            }
        }
    }

    private func closeTest() {
        testing = nil
        ask = .repository
    }

    // MARK: Work

    private func addRepository(_ address: String, done: @escaping () -> Void) {
        busy = true
        error = nil
        let store: PluginStore = app.plugins
        Task {
            do {
                try await store.add(address)
                done()
            } catch let e as PluginError {
                switch e.message {
                case "address": error = L("plugins_bad_address")
                case "format", "empty": error = L("plugins_bad_format")
                default: error = L("plugins_failed") + " (" + e.message + ")"
                }
            } catch is CancellationError {
                // Stopped: nothing to show.
            } catch {
                self.error = L("plugins_failed")
            }
            busy = false
        }
    }

    /// Asks the provider for a public-domain title: a film, or for series-only providers an old series episode.
    private func test(_ r: PluginRepository, _ p: PluginProvider) {
        testing = p.name
        result = nil
        ask = .test
        let store: PluginStore = app.plugins
        let series: Bool = !p.types.isEmpty && !p.types.contains("movie")
        let preview: MetaPreview
        if series {
            preview = MetaPreview(id: "tt0055662", type: "series", name: "The Beverly Hillbillies", poster: nil, releaseInfo: "1962")
        } else {
            preview = MetaPreview(id: "tt0063350", type: "movie", name: "Night of the Living Dead", poster: nil, releaseInfo: "1968")
        }
        let video: Video? = series
            ? Video(id: "tt0055662:1:1", title: "", season: 1, episode: 1, overview: nil, thumbnail: nil, released: nil)
            : nil
        Task {
            do {
                let found: [Stream] = try await store.streams(r, p, MetaDetail.from(preview), video)
                let label: String = preview.name + "  ·  " + L("player_sources")
                result = L("count_label", label, found.count)
            } catch let e as PluginError {
                result = L("plugins_test_failed", String(e.message.prefix(200)))
            } catch {
                result = L("plugins_test_failed", String(error.localizedDescription.prefix(200)))
            }
        }
    }
}
