import SwiftUI

/// The step of adding (or looking after) a server that is on screen.
private enum ServerStep: Hashable {
    case none
    case kind
    case address(ServerKind, String)
    case how(ServerKind, String)
    case quick(ServerKind, String)
    case user(ServerKind, String)
    case password(ServerKind, String, String)
    case plexCode
    case plexPeople(String, [PlexUser])
    case plexPinEntry(String, PlexUser)
    case plexPick(String)
    case manage(String)
}

/// The choices of a server's own window that are not libraries.
private let importChoice = "\u{0}import"
private let refreshChoice = "\u{0}refresh"
private let againChoice = "\u{0}again"
private let removeChoice = "\u{0}remove"

/// Settings → Content & discovery → Media servers. The port of `MediaServersSection`.
struct MediaServersSection: View {
    @Environment(AppModel.self) private var app
    @State private var step: ServerStep = .none
    @State private var busy = false
    @State private var entryError: String?

    var body: some View {
        let media: MediaStore = app.media
        VStack(alignment: .leading, spacing: dp(10)) {
            Spacer().frame(height: dp(14))
            Text(L("media_title")).font(MoriviaText.rowTitle).foregroundStyle(.white)
            Text(L("media_intro")).font(MoriviaText.small).foregroundStyle(MoriviaColors.textSecondary)
            ForEach(media.servers) { server in
                SettingRow(title: server.name, subtitle: subtitleOf(server)) { step = .manage(server.id) }
            }
            SettingRow(title: L("media_add")) { step = .kind }
            if !media.servers.isEmpty {
                SettingToggle(title: L("media_addon_metadata"), subtitle: L("media_addon_metadata_sub"),
                              checked: media.addonMetadata) { media.changeAddonMetadata($0) }
            }
        }
        .fullScreenCover(isPresented: Binding(get: { step != .none }, set: { if !$0 { step = .none } })) {
            // Each window is its own, so focus starts afresh when one replaces another.
            dialog
                .id(step)
                .presentationBackground(.clear)
        }
        .onChange(of: step) { _, _ in
            busy = false
            entryError = nil
        }
    }

    private func subtitleOf(_ server: MediaServer) -> String {
        let on: Int = server.libraries.filter { $0.enabled }.count
        let total: Int = server.libraries.count
        return server.kind.label + "  ·  " + L("media_libraries", on, total)
    }

    private func close() { step = .none }

    @ViewBuilder
    private var dialog: some View {
        switch step {
        case .none:
            EmptyView()
        case .kind:
            ChoiceDialog(title: L("media_add"), choices: ServerKind.allCases.map { Choice(id: $0.rawValue, label: $0.label) },
                         selected: ServerKind.jellyfin.rawValue, mark: false, onDismiss: { close() }) { picked in
                let kind: ServerKind = ServerKind(rawValue: picked) ?? .jellyfin
                step = kind == .plex ? .plexCode : .address(kind, "")
            }
        case .address(let kind, let initial):
            TextEntryDialog(title: kind.label, message: L("media_address"), hint: "http://192.168.1.10:8096", initial: initial,
                            confirmLabel: L("media_next"), onDismiss: { close() }) { address in
                step = kind == .emby ? .user(kind, address) : .how(kind, address)
            }
        case .how(let kind, let address):
            ChoiceDialog(title: kind.label,
                         choices: [Choice(id: "quick", label: L("media_quick"), detail: L("media_quick_sub")),
                                   Choice(id: "password", label: L("media_password_way"))],
                         selected: "quick", mark: false, onDismiss: { close() }) { picked in
                step = picked == "quick" ? .quick(kind, address) : .user(kind, address)
            }
        case .quick(let kind, let address):
            QuickConnectDialog(kind: kind, address: address, onDone: { close() })
        case .user(let kind, let address):
            TextEntryDialog(title: kind.label, hint: L("media_user"), confirmLabel: L("media_next"), onDismiss: { close() }) { user in
                step = .password(kind, address, user)
            }
        case .password(let kind, let address, let user):
            // Jellyfin and Emby users may have no password at all.
            SecretEntryDialog(title: user, message: L("media_password_note"), hint: L("media_password"),
                              confirmLabel: L("debrid_connect"), busy: busy, failure: entryError, allowBlank: true,
                              onDismiss: { close() }) { password in
                signIn(kind, address, user, password)
            }
        case .plexCode:
            PlexCodeDialog(onToken: { token, users in
                step = users.count > 1 ? .plexPeople(token, users) : .plexPick(token)
            }, onDone: { close() })
        case .plexPeople(let token, let users):
            ChoiceDialog(title: L("media_who"), choices: users.map { Choice(id: $0.uuid, label: $0.name) },
                         selected: users.first?.uuid, onDismiss: { close() }) { uuid in
                pickPerson(token, users, uuid)
            }
        case .plexPinEntry(let token, let user):
            SecretEntryDialog(title: user.name, message: nil, hint: "PIN", confirmLabel: L("media_next"), busy: busy,
                              failure: entryError, allowBlank: false, onDismiss: { close() }) { pin in
                switchPerson(token, user, pin)
            }
        case .plexPick(let token):
            PlexServerDialog(token: token, onDone: { close() })
        case .manage(let id):
            manageWindow(id)
        }
    }

    @ViewBuilder
    private func manageWindow(_ id: String) -> some View {
        if let server = app.media.servers.first(where: { $0.id == id }) {
            ChoiceDialog(title: server.name, choices: manageChoices(server), selected: "", onDismiss: { close() }) { picked in
                pickManage(server, picked)
            }
        }
    }

    private func manageChoices(_ server: MediaServer) -> [Choice] {
        var choices: [Choice] = server.libraries.map { l -> Choice in
            let mark: String = l.enabled ? "✓  " : "     "
            return Choice(id: l.id, label: mark + l.name, detail: typeLabel(l.type))
        }
        choices.append(Choice(id: importChoice, label: L("media_import"), detail: L("media_import_sub")))
        choices.append(Choice(id: refreshChoice, label: L("media_refresh")))
        choices.append(Choice(id: againChoice, label: L("media_again")))
        choices.append(Choice(id: removeChoice, label: L("media_remove")))
        return choices
    }

    private func pickManage(_ server: MediaServer, _ picked: String) {
        let model: AppModel = app
        switch picked {
        case importChoice:
            close()
            Task {
                let done: Bool = await model.importMediaHistory(server)
                model.showNotice(done ? "media_imported" : "media_failed")
            }
        case refreshChoice:
            close()
            Task {
                do {
                    try await model.media.refresh(server)
                    model.showNotice("media_refreshed")
                } catch {
                    model.showNotice("media_failed")
                }
            }
        case againChoice:
            step = server.kind == .plex ? .plexCode : .address(server.kind, server.url)
        case removeChoice:
            model.media.remove(server)
            close()
        default:
            model.media.toggle(server, picked)
        }
    }

    private func signIn(_ kind: ServerKind, _ address: String, _ user: String, _ password: String) {
        busy = true
        entryError = nil
        Task {
            do {
                try await app.media.signIn(kind, address, user, password)
                busy = false
                close()
            } catch let problem as MediaServerError where problem.code == 401 {
                busy = false
                entryError = L("media_wrong")
            } catch {
                busy = false
                entryError = L("media_failed")
            }
        }
    }

    private func pickPerson(_ token: String, _ users: [PlexUser], _ uuid: String) {
        guard let user = users.first(where: { $0.uuid == uuid }) else { return }
        if user.isProtected {
            step = .plexPinEntry(token, user)
            return
        }
        close()
        Task {
            let switched: String? = try? await app.media.plexSwitch(token, user, nil)
            if let switched {
                step = .plexPick(switched)
            } else {
                app.showNotice("media_failed")
            }
        }
    }

    private func switchPerson(_ token: String, _ user: PlexUser, _ pin: String) {
        busy = true
        Task {
            let switched: String? = try? await app.media.plexSwitch(token, user, pin)
            busy = false
            if let switched {
                step = .plexPick(switched)
            } else {
                entryError = L("media_failed")
            }
        }
    }
}

/// Jellyfin's Quick Connect: a code to approve in the server's own app or web page.
private struct QuickConnectDialog: View {
    let kind: ServerKind
    let address: String
    let onDone: () -> Void
    @Environment(AppModel.self) private var app
    @State private var attempt = 0
    @State private var code: ServerCode?
    @State private var failed = false

    var body: some View {
        let page: String? = code == nil ? nil : address
        CodeDialog(title: L("media_quick"), qr: page, code: code?.code, page: page, failed: failed,
                   onRetry: { attempt += 1 }, onDone: onDone)
            .task(id: attempt) { await poll() }
    }

    private func poll() async {
        code = nil
        failed = false
        guard let started = try? await app.media.startQuickConnect(address) else {
            failed = true
            return
        }
        code = started
        for _ in 0..<60 {
            try? await Task.sleep(for: .seconds(5))
            if Task.isCancelled { return }
            let approved: Bool = (try? await app.media.checkQuickConnect(kind, address, started)) ?? false
            if approved {
                onDone()
                return
            }
        }
        failed = true
    }
}

/// Plex's link code: entered at plex.tv/link, after which the account's token arrives here.
private struct PlexCodeDialog: View {
    let onToken: (String, [PlexUser]) -> Void
    let onDone: () -> Void
    @Environment(AppModel.self) private var app
    @State private var attempt = 0
    @State private var pin: PlexPin?
    @State private var failed = false

    var body: some View {
        let qr: String? = pin == nil ? nil : MediaStore.plexPage
        CodeDialog(title: ServerKind.plex.label, qr: qr, code: pin?.code, page: MediaStore.plexPage, failed: failed,
                   onRetry: { attempt += 1 }, onDone: onDone)
            .task(id: attempt) { await poll() }
    }

    private func poll() async {
        pin = nil
        failed = false
        guard let started = try? await app.media.startPlexPin() else {
            failed = true
            return
        }
        pin = started
        for _ in 0..<180 {
            try? await Task.sleep(for: .seconds(3))
            if Task.isCancelled { return }
            let token: String? = (try? await app.media.checkPlexPin(started)) ?? nil
            if let token {
                let users: [PlexUser] = await app.media.plexUsers(token)
                onToken(token, users)
                return
            }
        }
        failed = true
    }
}

/// The Plex servers the account can reach; picking one adds it.
private struct PlexServerDialog: View {
    let token: String
    let onDone: () -> Void
    @Environment(AppModel.self) private var app
    @State private var found: [PlexServer]?

    private var choices: [Choice] {
        guard let list = found else { return [Choice(id: "", label: L("media_looking"))] }
        if list.isEmpty { return [Choice(id: "", label: L("media_no_servers"))] }
        return list.map { s -> Choice in
            let detail: String = s.relayed ? L("media_relay") : s.url
            return Choice(id: s.url, label: s.name, detail: detail)
        }
    }

    var body: some View {
        ChoiceDialog(title: ServerKind.plex.label, choices: choices, selected: "", onDismiss: onDone) { url in
            pick(url)
        }
        .task {
            let servers: [PlexServer] = (try? await app.media.plexServers(token)) ?? []
            found = servers
        }
    }

    private func pick(_ url: String) {
        guard let list = found else { return }
        let model: AppModel = app
        onDone()
        guard let server = list.first(where: { $0.url == url }) else { return }
        Task {
            do {
                try await model.media.addPlex(server)
            } catch {
                model.showNotice("media_failed")
            }
        }
    }
}

/// A question with a hidden line to type (a password or a PIN), busy while it is checked.
private struct SecretEntryDialog: View {
    let title: String
    let message: String?
    let hint: String
    let confirmLabel: String
    let busy: Bool
    let failure: String?
    let allowBlank: Bool
    let onDismiss: () -> Void
    let onConfirm: (String) -> Void
    @State private var text = ""
    @FocusState private var field: Bool

    var body: some View {
        MoriviaDialog(width: dp(560), onDismiss: onDismiss) {
            Text(title).font(MoriviaText.title).foregroundStyle(.white)
            if let message { Text(message).font(MoriviaText.small).foregroundStyle(MoriviaColors.textSecondary) }
            SecureField(hint, text: $text).focused($field)
            if let failure { Text(failure).font(MoriviaText.small).foregroundStyle(Color(hex: 0xFF8A8A)) }
            HStack(spacing: dp(12)) {
                if busy {
                    MoriviaSpinner()
                } else {
                    CapsuleButton(confirmLabel, primary: true) { confirm() }
                }
                CapsuleButton(L("pin_cancel"), action: onDismiss)
            }
        }
        .onAppear { field = true }
    }

    private func confirm() {
        let value: String = text.trimmed
        if allowBlank || !value.isEmpty { onConfirm(value) }
    }
}
