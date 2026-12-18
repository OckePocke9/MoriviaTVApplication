import SwiftUI

// Settings → Integrations: TMDB and MDBList ratings (each opens like the cards in Tracking once it has a key), the skip
// times keys, and the debrid accounts this profile uses, the first profile's or its own. The port of `IntegrationsPane`.

/// What is open over the pane.
private enum IntegrationDialog: Equatable {
    case how(DebridService)
    case code(DebridService)
    /// The key sent from morivia.app or typed; the way is nil to ask which first.
    case key(DebridService, String?)
    case leave(DebridService)
    case prepare
    case tmdbKey
    case tmdbLeave
    case tmdbLanguage
    case mdblistKey
    case mdblistLeave
    case animeSkip
    case introDb
}

private let cardTmdb = "tmdb"
private let cardMdblist = "mdblist"

/// TMDB's own regional tags for languages that have one in use here; every other ISO 639-1 language goes as it is.
private let tmdbRegions: [String: String] = [
    "en": "en-US", "fi": "fi-FI", "sv": "sv-SE", "nb": "nb-NO", "da": "da-DK",
    "de": "de-DE", "fr": "fr-FR", "es": "es-ES", "it": "it-IT", "et": "et-EE"
]

/// Every ISO 639-1 language for TMDB, named in its own language, in alphabetical order.
private func tmdbLanguages() -> [Choice] {
    let all: [Choice] = playbackLanguages.map { code -> Choice in
        let own = Locale(identifier: code)
        let found: String = own.localizedString(forLanguageCode: code) ?? ""
        let name: String = found.trimmed.isEmpty ? code : found
        let shown: String = name.prefix(1).uppercased() + name.dropFirst()
        return Choice(id: tmdbRegions[code] ?? code, label: shown)
    }
    return all.sorted { $0.label.localizedCompare($1.label) == .orderedAscending }
}

/// "Sources: 2", as Android's count label.
private func countLabel(_ nameKey: String, _ count: Int) -> String {
    L("count_label", L(nameKey), count)
}

/// The words for each part TMDB adds to a title page.
private func partLabel(_ part: TmdbPart) -> String {
    switch part {
    case .artwork: return L("tmdb_artwork")
    case .basics: return L("tmdb_basics")
    case .details: return L("tmdb_details")
    case .credits: return L("detail_cast")
    case .companies: return L("detail_companies")
    case .episodes: return L("detail_episodes")
    case .seasonPosters: return L("tmdb_season_posters")
    case .trailers: return L("tmdb_trailers")
    case .similar: return L("detail_similar")
    case .collection: return L("tmdb_collection")
    }
}

/// Empty clears the key; anything else must look like an IntroDB key.
private func introDbKeyLooksRight(_ key: String) -> Bool { key.trimmed.isEmpty || key.trimmed.hasPrefix("idb_") }

/// True when the profile in use signs in to [login] with the first profile's account.
@MainActor
private func usesFirstLogin(_ app: AppModel, _ login: SharedLogin) -> Bool {
    let profiles: ProfileStore = app.profiles
    guard let id = profiles.activeId else { return false }
    return id != profiles.primaryId && !profiles.ownsLogin(id, login)
}

struct IntegrationsPane: View {
    @Environment(AppModel.self) private var app
    @State private var dialog: IntegrationDialog?
    // TMDB and MDBList open like the cards in Tracking, each on its own, once they have a key.
    @State private var opened: Set<String> = []

    var body: some View {
        VStack(alignment: .leading, spacing: dp(10)) {
            PaneTitle(text: L("settings_integrations"))
            PaneHeading(text: L("settings_group_services"))
            TmdbCard(open: opened.contains(cardTmdb), onToggle: { toggle(cardTmdb) },
                     onConnect: { dialog = .tmdbKey }, onLeave: { dialog = .tmdbLeave }, onLanguage: { dialog = .tmdbLanguage })
            MdblistCard(open: opened.contains(cardMdblist), onToggle: { toggle(cardMdblist) },
                        onConnect: { dialog = .mdblistKey }, onLeave: { dialog = .mdblistLeave })
            skipSection
            debridSection
        }
        .fullScreenCover(isPresented: Binding(get: { dialog != nil }, set: { if !$0 { dialog = nil } })) {
            dialogView.presentationBackground(.clear)
        }
    }

    /// The skip times keys: Anime-Skip and IntroDB.
    @ViewBuilder
    private var skipSection: some View {
        let settings: ProfileSettings = app.settings
        let skipShared: Bool = usesFirstLogin(app, .skipTimes)
        let animeStatus: String = L(settings.animeSkipId.trimmed.isEmpty ? "animeskip_none" : "animeskip_set")
        let introStatus: String = L(settings.introDbKey.trimmed.isEmpty ? "introdb_none" : "introdb_set")
        Group {
            PaneHeading(text: "Anime-Skip")
            WhoseLogin(login: .skipTimes)
            if skipShared {
                SharedStatus(title: L("animeskip_id"), status: animeStatus)
                SharedStatus(title: L("introdb_key"), status: introStatus)
            } else {
                SettingRow(title: L("animeskip_id"), subtitle: animeStatus) { dialog = .animeSkip }
                SettingRow(title: L("introdb_key"), subtitle: introStatus) { dialog = .introDb }
            }
        }
    }

    /// The debrid accounts and what they do for the source list.
    @ViewBuilder
    private var debridSection: some View {
        let debrid: DebridStore = app.debrid
        let debridShared: Bool = usesFirstLogin(app, .debrid)
        Group {
            PaneHeading(text: L("debrid_title"))
            Text(L("debrid_intro")).font(MoriviaText.small).foregroundStyle(MoriviaColors.textSecondary)
            WhoseLogin(login: .debrid)
            ForEach(DebridService.allCases, id: \.self) { service in
                debridRow(service, shared: debridShared)
            }
            if debrid.connected && !debridShared {
                SettingToggle(title: L("debrid_resolve"), subtitle: L("debrid_resolve_sub"), checked: debrid.resolveOn) {
                    debrid.changeResolveOn($0)
                }
            }
            if debrid.resolving {
                let prepare: String = debrid.prepareCount == 0 ? L("player_off") : countLabel("player_sources", debrid.prepareCount)
                SettingRow(title: L("debrid_prepare"), subtitle: prepare) { dialog = .prepare }
            }
        }
    }

    private func toggle(_ key: String) {
        if opened.contains(key) { opened.remove(key) } else { opened.insert(key) }
    }

    /// A debrid service: its sign-in, or, on the first profile's login, only what it is.
    @ViewBuilder
    private func debridRow(_ service: DebridService, shared: Bool) -> some View {
        let name: String? = app.debrid.accounts[service]
        let status: String = debridStatus(name)
        // A profile on the first profile's login sees it, but signing in or out is the first profile's.
        if shared {
            SharedStatus(title: service.label, status: status)
        } else {
            SettingRow(title: service.label, subtitle: status) {
                if name != nil {
                    dialog = .leave(service)
                } else if service.codeSignIn {
                    dialog = .how(service)
                } else {
                    dialog = .key(service, nil)
                }
            }
        }
    }

    private func debridStatus(_ name: String?) -> String {
        guard let name else { return L("tracking_connect") }
        return name.trimmed.isEmpty ? L("tracking_connected") : L("tracking_connected_as", name)
    }

    private func close() { dialog = nil }

    @ViewBuilder
    private var dialogView: some View {
        if let open = dialog {
            dialogFor(open)
        }
    }

    @ViewBuilder
    private func dialogFor(_ open: IntegrationDialog) -> some View {
        switch open {
        case .tmdbKey:
            // Sent from morivia.app or typed with the remote.
            ApiKeyDialog(title: "TMDB", keyPage: TmdbStore.keyPage, onDone: {
                // A key that TMDB took opens the card on what it now offers.
                if app.tmdb.connected { opened.insert(cardTmdb) }
                close()
            }, connect: connectTmdb)
        case .introDb:
            // Both skip keys can be typed with the remote (and left empty to clear) or sent from morivia.app.
            ApiKeyDialog(title: L("introdb_key"), keyPage: "introdb.app", typed: AnyView(introDbEntry), onDone: close) { key in
                // IntroDB turns down any key that does not start with idb_, so such a key is not kept.
                if !introDbKeyLooksRight(key) { return L("debrid_key_wrong") }
                app.settings.changeIntroDbKey(key.trimmed)
                return nil
            }
        case .animeSkip:
            ApiKeyDialog(title: L("animeskip_id"), keyPage: "anime-skip.com", typed: AnyView(animeSkipEntry), onDone: close) { key in
                app.settings.changeAnimeSkipId(key)
                return nil
            }
        case .tmdbLeave:
            DisconnectDialog(label: "TMDB", onConfirm: {
                app.tmdb.disconnect()
                opened.remove(cardTmdb)
                close()
            }, onDismiss: close)
        case .mdblistKey:
            ApiKeyDialog(title: "MDBList", keyPage: "mdblist.com/preferences", onDone: {
                if app.mdblist.keyConnected { opened.insert(cardMdblist) }
                close()
            }, connect: connectMdblist)
        case .mdblistLeave:
            DisconnectDialog(label: "MDBList", onConfirm: {
                app.mdblist.removeKey()
                opened.remove(cardMdblist)
                close()
            }, onDismiss: close)
        case .tmdbLanguage:
            ChoiceDialog(title: L("tmdb_language"), choices: [Choice(id: "", label: L("tmdb_language_app"))] + tmdbLanguages(),
                         selected: app.tmdb.language, onDismiss: close) { picked in
                app.tmdb.changeLanguage(picked)
                close()
            }
        case .how(let service):
            // One choice for all three ways, so "Enter an API key" is not asked twice.
            ChoiceDialog(title: service.label, choices: [
                Choice(id: keyWayCode, label: L("debrid_with_code")),
                Choice(id: keyWayWeb, label: L("key_with_web")),
                Choice(id: keyWayTyped, label: L("debrid_with_key"))
            ], selected: keyWayCode, mark: false, onDismiss: close) { picked in
                dialog = picked == keyWayCode ? .code(service) : .key(service, picked)
            }
        case .code(let service):
            DebridCodeDialog(service: service, onDone: close)
        case .key(let service, let way):
            // Typed with the remote, or sent from morivia.app.
            ApiKeyDialog(title: service.label, keyPage: service.keyPage, way: way, onDone: close) { key in
                await connectDebrid(service, key)
            }
        case .leave(let service):
            ChoiceDialog(title: service.label, choices: [
                Choice(id: "keep", label: L("tracking_keep")),
                Choice(id: "leave", label: L("tracking_disconnect"))
            ], selected: "keep", mark: false, onDismiss: close) { picked in
                if picked == "leave" { app.debrid.disconnect(service) }
                close()
            }
        case .prepare:
            let choices: [Choice] = [Choice(id: "0", label: L("player_off"))] + (1...3).map { n -> Choice in
                Choice(id: String(n), label: countLabel("player_sources", n), detail: L("debrid_prepare_note"))
            }
            ChoiceDialog(title: L("debrid_prepare"), choices: choices, selected: String(app.debrid.prepareCount), onDismiss: close) { picked in
                app.debrid.changePrepareCount(Int(picked) ?? 0)
                close()
            }
        }
    }

    /// The IntroDB key typed with the remote; empty clears it.
    private var introDbEntry: some View {
        KeyEntryDialog(title: L("introdb_key"), message: L("introdb_message"), hint: "idb_…",
                       initial: app.settings.introDbKey, secret: true, onDismiss: close) { typed in
            // IntroDB turns down any key that does not start with idb_, so such a key is not kept.
            if !introDbKeyLooksRight(typed) { return L("debrid_key_wrong") }
            app.settings.changeIntroDbKey(typed.trimmed)
            close()
            return nil
        }
    }

    /// The Anime-Skip id typed with the remote; empty clears it.
    private var animeSkipEntry: some View {
        KeyEntryDialog(title: L("animeskip_id"), message: nil, hint: L("animeskip_hint"),
                       initial: app.settings.animeSkipId, secret: false, onDismiss: close) { typed in
            app.settings.changeAnimeSkipId(typed)
            close()
            return nil
        }
    }

    /// Null when TMDB took the key, otherwise what went wrong.
    private func connectTmdb(_ key: String) async -> String? {
        do {
            let accepted: Bool = try await app.tmdb.connect(key)
            return accepted ? nil : L("tmdb_key_wrong")
        } catch {
            return L("debrid_failed")
        }
    }

    private func connectMdblist(_ key: String) async -> String? {
        do {
            try await app.mdblist.connectKey(key)
            return nil
        } catch is TrackingRefused {
            return L("debrid_key_wrong")
        } catch {
            return L("tracking_sync_failed")
        }
    }

    private func connectDebrid(_ service: DebridService, _ key: String) async -> String? {
        do {
            try await app.debrid.connectWithKey(service, key)
            return nil
        } catch let error as DebridError {
            return error.reason == .badKey ? L("debrid_key_wrong") : L("debrid_failed")
        } catch {
            return L("debrid_failed")
        }
    }
}

/// What an open card holds, set in from its edges.
private struct CardBody<Inner: View>: View {
    @ViewBuilder let inner: () -> Inner

    var body: some View {
        VStack(alignment: .leading, spacing: dp(8)) { inner() }
            .padding(.horizontal, dp(20))
            .padding(.top, dp(4))
            .padding(.bottom, dp(18))
            .frame(maxWidth: .infinity, alignment: .leading)
    }
}

/**
 * TMDB: without a key, OK asks for it; with one, the card opens to the main switch, the language and each part TMDB
 * adds to title pages, and Disconnect.
 */
private struct TmdbCard: View {
    let open: Bool
    let onToggle: () -> Void
    let onConnect: () -> Void
    let onLeave: () -> Void
    let onLanguage: () -> Void
    @Environment(AppModel.self) private var app

    var body: some View {
        let tmdb: TmdbStore = app.tmdb
        // A profile on the first profile's key sees it, but adding or removing it is the first profile's.
        let shared: Bool = usesFirstLogin(app, .tmdb)
        let statusKey: String = tmdb.connected ? "tracking_connected" : (shared ? "tracking_not_connected" : "tracking_connect_key")
        let language: String = tmdbLanguages().first { $0.id == tmdb.language }?.label ?? L("tmdb_language_app")
        VStack(alignment: .leading, spacing: dp(10)) {
            WhoseLogin(login: .tmdb)
            ServiceCardFrame(title: "TMDB", status: L(statusKey), mark: .tmdb, open: open && tmdb.connected, opens: tmdb.connected,
                             onClick: {
                                 if tmdb.connected { onToggle() } else if !shared { onConnect() }
                             }) { _ in
                EmptyView()
            } inner: {
                CardBody {
                    Text(L("tmdb_intro")).font(MoriviaText.small).foregroundStyle(MoriviaColors.textSecondary)
                    SettingToggle(title: L("tmdb_enrich"), subtitle: L("tmdb_enrich_sub"), checked: tmdb.enriching) {
                        tmdb.changeEnriching($0)
                    }
                    SettingRow(title: L("tmdb_language"), subtitle: language, action: onLanguage)
                    PaneHeading(text: L("tmdb_parts"))
                    ForEach(TmdbPart.allCases, id: \.self) { part in
                        SettingToggle(title: partLabel(part), checked: tmdb.partOn(part)) { tmdb.change(part, $0) }
                    }
                    if !shared {
                        Spacer().frame(height: dp(6))
                        CapsuleButton(L("tracking_disconnect"), action: onLeave)
                    }
                }
            }
        }
    }
}

/**
 * MDBList ratings, like TMDB: without an API key, OK asks for it; with one, the card opens to the rating switches, the
 * sites and Disconnect.
 */
private struct MdblistCard: View {
    let open: Bool
    let onToggle: () -> Void
    let onConnect: () -> Void
    let onLeave: () -> Void
    @Environment(AppModel.self) private var app
    @State private var orderOpen = false

    private var siteNames: [String: String] {
        var names: [String: String] = [:]
        for site in MdblistStore.sites { names[site.id] = site.name }
        return names
    }

    var body: some View {
        let mdblist: MdblistStore = app.mdblist
        // The key may be the first profile's; the account in Tracking is always the profile's own.
        let shared: Bool = usesFirstLogin(app, .mdblistKey)
        let names: [String: String] = siteNames
        let order: String = mdblist.siteOrder.map { names[$0] ?? $0 }.joined(separator: " · ")
        VStack(alignment: .leading, spacing: dp(10)) {
            WhoseLogin(login: .mdblistKey)
            ServiceCardFrame(title: "MDBList", status: status(mdblist, shared), mark: .mdblist, open: open && mdblist.keyConnected,
                             opens: mdblist.keyConnected,
                             onClick: {
                                 if mdblist.keyConnected { onToggle() } else if !shared { onConnect() }
                             }) { _ in
                EmptyView()
            } inner: {
                CardBody {
                    Text(L("mdblist_ratings_intro")).font(MoriviaText.small).foregroundStyle(MoriviaColors.textSecondary)
                    SettingToggle(title: L("mdblist_ratings_on"), subtitle: L("mdblist_ratings_on_sub"), checked: mdblist.ratingsOn) {
                        mdblist.changeRatingsOn($0)
                    }
                    SettingToggle(title: L("mdblist_ratings_home"), subtitle: L("mdblist_ratings_home_sub"), checked: mdblist.ratingsOnHome) {
                        mdblist.changeRatingsOnHome($0)
                    }
                    PaneHeading(text: L("mdblist_sites"))
                    SettingRow(title: L("mdblist_order"), subtitle: order) { orderOpen = true }
                    ForEach(mdblist.siteOrder, id: \.self) { id in
                        SettingToggle(title: names[id] ?? id, checked: !mdblist.sitesOff.contains(id)) { mdblist.changeSite(id, on: $0) }
                    }
                    if !shared {
                        Spacer().frame(height: dp(6))
                        CapsuleButton(L("tracking_disconnect"), action: onLeave)
                    }
                }
            }
        }
        .fullScreenCover(isPresented: $orderOpen) {
            // Picking a site puts it first; the list stays open so a whole order can be set in one go.
            ChoiceDialog(title: L("mdblist_first"), choices: mdblist.siteOrder.map { Choice(id: $0, label: names[$0] ?? $0) },
                         selected: mdblist.siteOrder.first, mark: false, onDismiss: { orderOpen = false }) { picked in
                mdblist.moveSiteFirst(picked)
            }
            .presentationBackground(.clear)
        }
    }

    private func status(_ mdblist: MdblistStore, _ shared: Bool) -> String {
        if mdblist.keyConnected && !mdblist.keyUser.trimmed.isEmpty { return L("tracking_connected_as", mdblist.keyUser) }
        if mdblist.keyConnected { return L("tracking_connected") }
        return L(shared ? "tracking_not_connected" : "tracking_connect_key")
    }
}

/**
 * For every profile but the first: whether this integration uses the first profile's login or one of this profile's
 * own. The first profile's login is the shared one, so it has no such choice.
 */
private struct WhoseLogin: View {
    let login: SharedLogin
    @Environment(AppModel.self) private var app

    var body: some View {
        let profiles: ProfileStore = app.profiles
        if let id = profiles.activeId, id != profiles.primaryId {
            let first: String = profiles.profiles.first { $0.id == profiles.primaryId }?.name ?? ""
            let shared: Bool = !profiles.ownsLogin(id, login)
            SettingRow(title: L("login_whose"), subtitle: shared ? L("login_same_as", first) : L("login_own")) {
                app.changeOwnLogin(login, own: shared)
            }
        }
    }
}

/// A login shown but not changeable here: it belongs to the first profile.
private struct SharedStatus: View {
    let title: String
    let status: String

    var body: some View {
        Text("\(title)  ·  \(status)")
            .font(MoriviaText.small)
            .foregroundStyle(MoriviaColors.textSecondary)
            .padding(.horizontal, dp(20))
            .padding(.vertical, dp(4))
    }
}

/// A debrid service's code: approved on its own page, read here every few seconds.
private struct DebridCodeDialog: View {
    let service: DebridService
    let onDone: () -> Void
    @Environment(AppModel.self) private var app
    @State private var attempt = 0
    @State private var code: DebridCode?
    @State private var failed = false

    var body: some View {
        CodeDialog(title: service.label, qr: code?.qr, code: code?.code, page: code?.page, failed: failed,
                   onRetry: { attempt += 1 }, onDone: onDone)
            .task(id: attempt) { await poll() }
    }

    private func poll() async {
        code = nil
        failed = false
        guard let started = try? await app.debrid.startCode(service) else {
            failed = true
            return
        }
        code = started
        var left: Int = started.expiresInSeconds
        while left > 0 {
            try? await Task.sleep(for: .seconds(started.intervalSeconds))
            if Task.isCancelled { return }
            left -= started.intervalSeconds
            let approved: Bool = (try? await app.debrid.checkCode(started)) ?? false
            if approved {
                onDone()
                return
            }
        }
        failed = true
    }
}

/**
 * An API key typed with the remote. [connect] returns nil when the key worked, otherwise what went wrong, which shows
 * under the field.
 */
struct TypedKeyDialog: View {
    let title: String
    let keyPage: String
    let onDone: () -> Void
    let connect: (String) async -> String?
    @State private var busy = false
    @State private var error: String?

    var body: some View {
        TextEntryDialog(title: title, message: L("debrid_key_message", keyPage), hint: L("debrid_key_hint"),
                        confirmLabel: L("debrid_connect"), busy: busy, error: error, onDismiss: onDone) { key in
            guard !key.trimmed.isEmpty, !busy else { return }
            busy = true
            error = nil
            Task {
                let problem: String? = await connect(key)
                busy = false
                if let problem { error = problem } else { onDone() }
            }
        }
    }
}

/// A key typed with the remote that may be left empty to clear it. [onSave] returns what is wrong with it, or nil.
private struct KeyEntryDialog: View {
    let title: String
    let message: String?
    let hint: String
    let initial: String
    let secret: Bool
    let onDismiss: () -> Void
    let onSave: (String) -> String?
    @State private var text = ""
    @State private var error: String?
    @FocusState private var field: Bool

    var body: some View {
        MoriviaDialog(width: dp(560), onDismiss: onDismiss) {
            Text(title).font(MoriviaText.title).foregroundStyle(.white)
            if let message { Text(message).font(MoriviaText.small).foregroundStyle(MoriviaColors.textSecondary) }
            entry
            if let error { Text(error).font(MoriviaText.small).foregroundStyle(Color(hex: 0xFF8A8A)) }
            HStack(spacing: dp(12)) {
                CapsuleButton(L("playback_save"), primary: true) { error = onSave(text.trimmed) }
                CapsuleButton(L("pin_cancel"), action: onDismiss)
            }
        }
        .onAppear {
            text = initial
            field = true
        }
    }

    @ViewBuilder
    private var entry: some View {
        if secret {
            SecureField(hint, text: $text).focused($field)
        } else {
            TextField(hint, text: $text).focused($field).autocorrectionDisabled().textInputAutocapitalization(.never)
        }
    }
}
