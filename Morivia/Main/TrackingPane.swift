import SwiftUI

// Settings → Tracking: the accounts that keep track of what this profile watches (each opens to Connect, or to Sync now
// and Disconnect), where the Library, Continue Watching and "More like this" come from, and how much has been watched on
// Morivia and on each service. The port of `TrackingPane`.

/// A service's own look on its card and in its connect dialog: its logo as its maker gives it, and the colour its dialog is edged
/// with. A logo without a square of its own ([tile]) sits on one, so every badge has the same shape.
struct ServiceMark {
    let logo: String
    let color: Color
    var tile: Color? = nil

    static let trakt = ServiceMark(logo: "LogoTrakt", color: Color(hex: 0x6438D0))
    // Simkl's own colour is near black, so its edge is light.
    static let simkl = ServiceMark(logo: "LogoSimkl", color: Color.white.opacity(0.7))
    static let morivia = ServiceMark(logo: "MoriviaMark", color: Color(hex: 0x4F6BFF), tile: Color(hex: 0x0D1024))
    static let mdblist = ServiceMark(logo: "LogoMdblist", color: Color(hex: 0x4284CA))
    static let tmdb = ServiceMark(logo: "LogoTmdb", color: Color(hex: 0x01B4E4))
}

/// The service's logo, at the start of its card and in its connect dialog.
struct ServiceBadge: View {
    let mark: ServiceMark
    var size: CGFloat = dp(48)
    var corner: CGFloat = dp(12)

    var body: some View {
        let side = mark.tile == nil ? size : size * 3 / 4
        Image(mark.logo)
            .resizable()
            .interpolation(.high)
            .frame(width: side, height: side)
            .frame(width: size, height: size)
            .background(mark.tile ?? .clear)
            .clipShape(RoundedRectangle(cornerRadius: corner))
            .accessibilityHidden(true)
    }
}

/// A service's card: its badge, name and status, and what it holds below when [open]. Used in Tracking and Integrations.
struct ServiceCardFrame<Trailing: View, Inner: View>: View {
    let title: String
    let status: String
    let mark: ServiceMark
    let open: Bool
    /// False for a card that does not open yet (a service without its key): no arrow.
    var opens = true
    let onClick: () -> Void
    @ViewBuilder let trailing: (Bool) -> Trailing
    @ViewBuilder let inner: () -> Inner
    @Environment(\.moriviaSurfaces) private var surfaces

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: dp(16))
        VStack(alignment: .leading, spacing: 0) {
            FocusButton(action: onClick) { focused in
                HStack(spacing: dp(16)) {
                    ServiceBadge(mark: mark)
                    VStack(alignment: .leading, spacing: dp(3)) {
                        Text(title).font(MoriviaText.rowTitle)
                        Text(status).font(MoriviaText.small).opacity(focused ? 0.75 : 0.62).lineLimit(2)
                    }
                    Spacer(minLength: dp(12))
                    trailing(focused)
                    if opens {
                        Image(systemName: "chevron.down")
                            .font(.system(size: dp(16), weight: .semibold))
                            .rotationEffect(.degrees(open ? 180 : 0))
                    }
                }
                .foregroundStyle(focused ? MoriviaColors.inkDark : .white)
                .padding(.horizontal, dp(20))
                .padding(.vertical, dp(12))
                .frame(maxWidth: .infinity, minHeight: dp(72), alignment: .leading)
                .background(RoundedRectangle(cornerRadius: dp(14)).fill(focused ? Color.white : Color.clear))
                .animation(.easeOut(duration: focusDuration), value: focused)
            }
            if open {
                inner()
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(shape.fill(surfaces.cardRest))
        .clipShape(shape)
        .overlay(shape.strokeBorder(Color.white.opacity(open ? 0.16 : 0.08), lineWidth: dp(1)))
        .focusSection()
    }
}

/// One tracking service as the Tracking page shows it.
private struct TrackedService {
    let key: String
    let label: String
    let available: Bool
    let connected: Bool
    let user: String
    let about: String
    let mark: ServiceMark
    var expired = false
    /// Morivia's own card: always there, Sync now only, and its own line under the name.
    var own = false
}

/// What is open over the Tracking page.
private enum TrackingDialog: Equatable {
    case connect(String)
    case leave(String)
    case help
    case choose(String)
    case copy
    case repeats
    case lists
}

/// How far a film or episode must play before Simkl marks it watched, as Settings offers it.
private let simklThresholds: [Int] = [80, 85, 90, 95, 100]

struct TrackingPane: View {
    @Environment(AppModel.self) private var app
    // Each card opens and closes on its own, so all four can be open at once.
    @State private var open: Set<String> = []
    @State private var dialog: TrackingDialog?
    // Raised after a sync or a change of account, so the counts are read again.
    @State private var countsKey = 0
    /// How much was watched: Morivia's own history and each connected service; nil while it is being read.
    @State private var counts: [String: WatchCounts]?

    private var services: [TrackedService] {
        let trakt: TraktStore = app.trakt
        let simkl: SimklStore = app.simkl
        let mdblist: MdblistStore = app.mdblist
        return [
            TrackedService(key: TrackingSources.trakt, label: trakt.label, available: trakt.available, connected: trakt.connected,
                           user: trakt.userName, about: L("tracking_about_trakt"), mark: .trakt, expired: trakt.expired),
            TrackedService(key: TrackingSources.simkl, label: simkl.label, available: simkl.available, connected: simkl.connected,
                           user: simkl.userName, about: L("tracking_about_simkl"), mark: .simkl),
            TrackedService(key: TrackingSources.mdblist, label: mdblist.label, available: mdblist.available, connected: mdblist.connected,
                           user: mdblist.userName, about: L("tracking_about_mdblist"), mark: .mdblist),
            TrackedService(key: TrackingSources.morivia, label: "Morivia", available: true, connected: true,
                           user: "", about: L("tracking_about_morivia"), mark: .morivia, own: true)
        ]
    }

    var body: some View {
        let list: [TrackedService] = services
        let linked: [String] = list.filter { $0.connected && !$0.own }.map { $0.key }
        VStack(alignment: .leading, spacing: dp(10)) {
            PaneTitle(text: L("settings_tracking"))
            PaneHeading(text: L("settings_group_services"))
            Text(L("tracking_intro")).font(MoriviaText.small).foregroundStyle(MoriviaColors.textSecondary)
            ForEach(list, id: \.key) { service in
                ServiceCard(service: service, open: open.contains(service.key), counts: counts,
                            onToggle: { toggle(service.key) },
                            onConnect: { dialog = .connect(service.key) },
                            onDisconnect: { dialog = .leave(service.key) },
                            onSynced: { countsKey += 1 })
            }
            SettingRow(title: L("sync_help")) { dialog = .help }
            PaneHeading(text: L("tracking_sources"))
            SourceChoices { dialog = .choose($0) }
            ServiceFeatures { dialog = $0 }
        }
        .task(id: "\(countsKey)|\(linked.joined(separator: ","))|\(app.profiles.activeId ?? "")") {
            counts = nil
            let found: [String: WatchCounts] = await app.watchCounts([TrackingSources.morivia] + linked)
            if !Task.isCancelled { counts = found }
        }
        // The account names arrive with the first sync; ask for them when they are still missing.
        .task(id: "\(app.trakt.connected)|\(app.simkl.connected)") {
            if app.trakt.connected && app.trakt.userName.trimmed.isEmpty { try? await app.trakt.refreshName() }
            if app.simkl.connected && app.simkl.userName.trimmed.isEmpty { try? await app.simkl.refreshName() }
        }
        .overDialog(dialog) { _ in
            dialogView
        }
    }

    private func toggle(_ key: String) {
        if open.contains(key) { open.remove(key) } else { open.insert(key) }
    }

    @ViewBuilder
    private var dialogView: some View {
        if let open = dialog {
            dialogFor(open)
        }
    }

    @ViewBuilder
    private func dialogFor(_ open: TrackingDialog) -> some View {
        switch open {
        case .connect(let key):
            connectDialog(key)
        case .leave(let key):
            let label: String = services.first { $0.key == key }?.label ?? key
            DisconnectDialog(label: label, onConfirm: { disconnect(key) }, onDismiss: { dialog = nil })
        case .help:
            SyncHelpDialog { dialog = nil }
        case .choose(let which):
            if ["library", "progress", "similar", "ratings"].contains(which) {
                SourceChooser(which: which) { dialog = nil }
            } else {
                FeatureChooser(which: which) { dialog = nil }
            }
        case .copy:
            CopyToTraktDialog { dialog = nil }
        case .repeats:
            TraktRepeatsDialog { dialog = nil }
        case .lists:
            MdblistListsDialog { dialog = nil }
        }
    }

    @ViewBuilder
    private func connectDialog(_ key: String) -> some View {
        switch key {
        case TrackingSources.simkl:
            SimklConnectDialog { connected(TrackingSources.simkl) }
        case TrackingSources.trakt:
            TraktConnectDialog { connected(TrackingSources.trakt) }
        default:
            MdblistConnectDialog { connected(TrackingSources.mdblist) }
        }
    }

    /// The connect dialog closed (approved or not): the service is read at once.
    private func connected(_ key: String) {
        dialog = nil
        Task {
            await app.syncService(key)
            countsKey += 1
        }
    }

    private func disconnect(_ key: String) {
        switch key {
        case TrackingSources.trakt: app.trakt.disconnect()
        case TrackingSources.simkl: app.simkl.disconnect()
        case TrackingSources.mdblist: app.mdblist.disconnect()
        default: break
        }
        app.sources.forgetSynced(key)
        dialog = nil
        countsKey += 1
    }
}

/// A service that opens on OK: Connect when it is not connected, otherwise Sync now and Disconnect.
private struct ServiceCard: View {
    let service: TrackedService
    let open: Bool
    /// Everything read for the page; nil while it is being read.
    let counts: [String: WatchCounts]?
    let onToggle: () -> Void
    let onConnect: () -> Void
    let onDisconnect: () -> Void
    let onSynced: () -> Void
    @Environment(AppModel.self) private var app
    @State private var syncing = false
    @State private var result: String?

    private var status: String {
        if service.own { return L("tracking_morivia_history") }
        if !service.available { return L("tracking_unavailable") }
        if service.connected && service.expired { return L("tracking_expired") }
        if service.connected && !service.user.trimmed.isEmpty { return L("tracking_connected_as", service.user) }
        if service.connected { return L("tracking_connected") }
        return L("tracking_not_connected")
    }

    var body: some View {
        let showCounts: Bool = service.connected && !service.expired
        ServiceCardFrame(title: service.label, status: status, mark: service.mark, open: open, onClick: onToggle) { focused in
            // A connected service's own numbers stand on the right of its card.
            if showCounts {
                ServiceCounts(found: counts?[service.key], loading: counts == nil, focused: focused)
                Spacer().frame(width: dp(24))
            }
        } inner: {
            cardBody
        }
        .onChange(of: service.connected) { _, _ in result = nil }
    }

    private var cardBody: some View {
        VStack(alignment: .leading, spacing: 0) {
            Text(service.about).font(MoriviaText.small).foregroundStyle(MoriviaColors.textSecondary)
            if service.connected, let line = syncLine {
                Spacer().frame(height: dp(6))
                Text(line).font(MoriviaText.small).foregroundStyle(MoriviaColors.textTertiary)
            }
            if service.available {
                Spacer().frame(height: dp(14))
                buttons
            }
        }
        .padding(.horizontal, dp(20))
        .padding(.top, dp(4))
        .padding(.bottom, dp(18))
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private var syncLine: String? {
        if syncing { return L("tracking_syncing") }
        if let result { return L(result) }
        // Read so the line follows a sync made anywhere.
        _ = app.sources.syncedChanges
        let at: Int64 = app.sources.syncedAt(service.key)
        guard at > 0 else { return nil }
        let date = Date(timeIntervalSince1970: Double(at) / 1000)
        let text: String = DateFormatter.localizedString(from: date, dateStyle: .short, timeStyle: .short)
        return L("tracking_last_synced", text)
    }

    @ViewBuilder
    private var buttons: some View {
        HStack(spacing: dp(12)) {
            if !service.connected || service.expired {
                CapsuleButton(L("tracking_connect_button"), primary: true, action: onConnect)
            } else {
                CapsuleButton(L("tracking_sync"), primary: true) { syncNow() }
                if !service.own {
                    CapsuleButton(L("tracking_disconnect"), action: onDisconnect)
                }
            }
        }
        .focusSection()
    }

    private func syncNow() {
        guard !syncing else { return }
        syncing = true
        result = nil
        Task {
            let ok: Bool = await app.syncService(service.key, atOnce: true)
            result = ok ? "tracking_synced" : "tracking_sync_failed"
            syncing = false
            onSynced()
        }
    }
}

/// Films, series and episodes on a service's card: a number over a small label each.
private struct ServiceCounts: View {
    let found: WatchCounts?
    let loading: Bool
    let focused: Bool

    var body: some View {
        let ink: Color = focused ? MoriviaColors.inkDark : .white
        let soft: Color = focused ? MoriviaColors.inkDark.opacity(0.6) : MoriviaColors.textTertiary
        if !loading && found == nil {
            Text(L("tracking_count_failed")).font(MoriviaText.small).foregroundStyle(soft)
        } else {
            HStack(spacing: dp(20)) {
                column(found?.movies, L("tracking_count_movies"), ink, soft)
                column(found?.series, L("tracking_count_series"), ink, soft)
                column(found?.episodes, L("tracking_count_episodes"), ink, soft)
            }
            // The names keep to one line each; a long line beside them gives way instead.
            .lineLimit(1)
            .fixedSize()
        }
    }

    private func column(_ value: Int?, _ label: String, _ ink: Color, _ soft: Color) -> some View {
        VStack(alignment: .trailing, spacing: dp(1)) {
            Text(value.map { countText($0) } ?? "…").font(MoriviaText.body).foregroundStyle(ink)
            Text(label).font(MoriviaFonts.font(MoriviaFonts.inter, size: dp(12), weight: 400)).foregroundStyle(soft)
        }
    }

    private func countText(_ value: Int) -> String {
        let format = NumberFormatter()
        format.numberStyle = .decimal
        format.locale = Strings.locale
        return format.string(from: NSNumber(value: value)) ?? String(value)
    }
}

/// Asks before a service is disconnected; Cancel has focus.
struct DisconnectDialog: View {
    let label: String
    let onConfirm: () -> Void
    let onDismiss: () -> Void
    @FocusState private var cancelFocused: Bool

    var body: some View {
        MoriviaDialog(width: dp(600), onDismiss: onDismiss) {
            Text(L("tracking_disconnect_title", label)).font(MoriviaText.title).foregroundStyle(.white)
            Text(L("tracking_disconnect_text", label)).font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary)
            HStack(spacing: dp(14)) {
                CapsuleButton(L("pin_cancel"), action: onDismiss).focused($cancelFocused)
                CapsuleButton(L("tracking_disconnect"), primary: true, action: onConfirm)
            }
        }
        .onAppear { cancelFocused = true }
    }
}

/// A Sources row: what is chosen stands on the right.
private struct SourceRow: View {
    let title: String
    let subtitle: String
    let value: String
    let action: () -> Void

    var body: some View {
        SettingRow(title: title, subtitle: subtitle, value: value.isEmpty ? nil : value, action: action)
    }
}

/// The names of the services in the source choices.
private func serviceName(_ key: String) -> String {
    switch key {
    case TrackingSources.trakt: return "Trakt"
    case TrackingSources.simkl: return "Simkl"
    case TrackingSources.mdblist: return "MDBList"
    case TrackingSources.tmdb: return "TMDB"
    default: return "Morivia"
    }
}

/// Whether a service is connected, for the source choices; Morivia and Off always are.
@MainActor
private func serviceConnected(_ app: AppModel, _ key: String) -> Bool {
    switch key {
    case TrackingSources.trakt: return app.trakt.connected
    case TrackingSources.simkl: return app.simkl.connected
    case TrackingSources.mdblist: return app.mdblist.connected
    case TrackingSources.tmdb: return app.tmdb.connected
    default: return true
    }
}

/// Trakt's related titles are public, so Trakt needs no sign-in for "More like this".
@MainActor
private func similarReady(_ app: AppModel, _ key: String) -> Bool {
    key == TrackingSources.trakt || serviceConnected(app, key)
}

/// The choices of one source setting: [which] is "library", "progress", "similar" or "ratings".
@MainActor
private func sourceChoices(_ app: AppModel, _ which: String) -> [Choice] {
    switch which {
    case "library":
        let details: [String: String] = [
            TrackingSources.morivia: "tracking_library_morivia", TrackingSources.trakt: "tracking_library_trakt",
            TrackingSources.simkl: "tracking_library_simkl", TrackingSources.mdblist: "tracking_library_mdblist"
        ]
        return TrackingSources.services.map { key -> Choice in
            let label: String = key == TrackingSources.morivia ? L("tracking_source_morivia_library") : serviceName(key)
            let detail: String = serviceConnected(app, key) ? L(details[key] ?? "") : L("tracking_connect_first", serviceName(key))
            return Choice(id: key, label: label, detail: detail)
        }
    case "progress":
        let details: [String: String] = [
            TrackingSources.morivia: "tracking_progress_morivia", TrackingSources.trakt: "tracking_progress_trakt",
            TrackingSources.simkl: "tracking_progress_simkl", TrackingSources.mdblist: "tracking_progress_mdblist"
        ]
        return TrackingSources.services.map { key -> Choice in
            let label: String = key == TrackingSources.morivia ? L("tracking_source_morivia_sync") : serviceName(key)
            let detail: String = serviceConnected(app, key) ? L(details[key] ?? "") : L("tracking_connect_first", serviceName(key))
            return Choice(id: key, label: label, detail: detail)
        }
    case "similar":
        let details: [String: String] = [
            TrackingSources.tmdb: "tracking_similar_tmdb", TrackingSources.trakt: "tracking_similar_trakt",
            TrackingSources.simkl: "tracking_similar_simkl"
        ]
        return TrackingSources.similarChoices.map { key -> Choice in
            let detail: String
            if similarReady(app, key) {
                detail = L(details[key] ?? "")
            } else if key == TrackingSources.tmdb {
                detail = L("tracking_tmdb_first")
            } else {
                detail = L("tracking_connect_first", serviceName(key))
            }
            return Choice(id: key, label: serviceName(key), detail: detail)
        }
    default:
        return TrackingSources.ratingChoices.map { key -> Choice in
            let detail: String
            if key == TrackingSources.off {
                detail = L("tracking_ratings_off")
            } else if !serviceConnected(app, key) {
                detail = L("tracking_connect_first", serviceName(key))
            } else if key == TrackingSources.simkl {
                detail = L("tracking_ratings_simkl")
            } else {
                detail = L("tracking_ratings_mdblist")
            }
            let label: String = key == TrackingSources.off ? L("player_off") : serviceName(key)
            return Choice(id: key, label: label, detail: detail)
        }
    }
}

/// Sources: Library Source, Watch Progress, More Like This source and Ratings.
private struct SourceChoices: View {
    let onChoose: (String) -> Void
    @Environment(AppModel.self) private var app

    var body: some View {
        let sources: TrackingSources = app.sources
        VStack(alignment: .leading, spacing: dp(10)) {
            SourceRow(title: L("tracking_library_source"), subtitle: L("tracking_library_source_sub"),
                      value: label("library", sources.library)) { onChoose("library") }
            SourceRow(title: L("tracking_progress_source"), subtitle: L("tracking_progress_source_sub"),
                      value: label("progress", sources.progress)) { onChoose("progress") }
            SourceRow(title: L("tracking_similar_source"), subtitle: L("tracking_similar_source_sub"),
                      value: label("similar", sources.similar)) { onChoose("similar") }
            SourceRow(title: L("tracking_ratings_source"), subtitle: L("tracking_ratings_source_sub"),
                      value: label("ratings", sources.ratings)) { onChoose("ratings") }
        }
    }

    private func label(_ which: String, _ key: String) -> String {
        sourceChoices(app, which).first { $0.id == key }?.label ?? serviceName(key)
    }
}

/// The list of one source setting. A service that is not connected stays in the list with "Connect … first" and cannot
/// be picked.
private struct SourceChooser: View {
    let which: String
    let onDone: () -> Void
    @Environment(AppModel.self) private var app

    var body: some View {
        let sources: TrackingSources = app.sources
        let titleKey: String
        let selected: String
        switch which {
        case "library":
            titleKey = "tracking_library_source"
            selected = sources.library
        case "progress":
            titleKey = "tracking_progress_source"
            selected = sources.progress
        case "similar":
            titleKey = "tracking_similar_source"
            selected = sources.similar
        default:
            titleKey = "tracking_ratings_source"
            selected = sources.ratings
        }
        // A service that is not ready picks nothing, so the list stays open on it.
        let choices = sourceChoices(app, which)
        let resting = Set(choices.map(\.id).filter { !ready($0) })
        return ChoiceDialog(title: L(titleKey), choices: choices, selected: selected, stays: resting, onDismiss: onDone) { picked in
            pick(picked)
        }
    }

    private func ready(_ key: String) -> Bool { which == "similar" ? similarReady(app, key) : serviceConnected(app, key) }

    private func pick(_ key: String) {
        guard ready(key) else { return }
        switch which {
        case "library": app.sources.changeLibrary(key)
        case "progress": app.changeProgressSource(key)
        case "similar": app.sources.changeSimilar(key)
        default: app.sources.changeRatings(key)
        }
        onDone()
    }
}

/// "14 days", or the whole history for 0.
private func windowLabel(_ days: Int) -> String {
    days == 0 ? L("tracking_all_history") : L("tracking_days", days)
}

/// A percentage written the way the app's language writes one.
private func percentLabel(_ value: Int) -> String {
    let format = NumberFormatter()
    format.numberStyle = .percent
    format.locale = Strings.locale
    return format.string(from: NSNumber(value: Double(value) / 100)) ?? "\(value)%"
}

/// The name and the line under it of each anime id choice.
private func animeNames(_ id: String) -> (String, String) {
    switch id {
    case ProfileSettings.animeMal: return ("tracking_anime_mal", "tracking_anime_mal_sub")
    case ProfileSettings.animeKitsu: return ("tracking_anime_kitsu", "tracking_anime_kitsu_sub")
    case ProfileSettings.animeTvdb: return ("tracking_anime_tvdb", "tracking_anime_tvdb_sub")
    default: return ("tracking_anime_imdb", "tracking_anime_imdb_sub")
    }
}

/// The name and the line under it of each Track rewatches choice.
private func rewatchNames(_ mode: String) -> (String, String) {
    switch mode {
    case ProfileSettings.rewatchSemi: return ("simkl_rewatch_semi", "simkl_rewatch_semi_sub")
    case ProfileSettings.rewatchAuto: return ("simkl_rewatch_auto", "simkl_rewatch_auto_sub")
    default: return ("player_off", "simkl_rewatch_off_sub")
    }
}

/**
 * What each service adds on its own, under its own heading: Trakt's Continue Watching Window and comments, Simkl's anime
 * ids, watched threshold and rewatches, and which MDBList lists the Library shows.
 */
private struct ServiceFeatures: View {
    let onOpen: (TrackingDialog) -> Void
    @Environment(AppModel.self) private var app

    var body: some View {
        let sources: TrackingSources = app.sources
        let settings: ProfileSettings = app.settings
        let traktProgress: Bool = sources.progress == TrackingSources.trakt
        let trakt: Bool = app.trakt.connected
        let simkl: Bool = app.simkl.connected
        let mdblist: Bool = app.mdblist.connected
        let anime: String = ProfileSettings.animeIds.contains(settings.animeId) ? settings.animeId : ProfileSettings.animeImdb
        let hidden: Int = sources.mdblistHidden.count
        VStack(alignment: .leading, spacing: dp(10)) {
            // Trakt
            Group {
                PaneHeading(text: L("tracking_trakt_features"))
                SourceRow(title: L("tracking_cw_window"), subtitle: L(traktProgress ? "tracking_cw_window_sub" : "tracking_cw_window_off"),
                          value: windowLabel(sources.traktWindowDays)) {
                    if traktProgress { onOpen(.choose("window")) }
                }
                if trakt && (simkl || mdblist) {
                    SourceRow(title: L("tracking_copy_trakt"), subtitle: L("tracking_copy_trakt_sub"), value: "") { onOpen(.copy) }
                }
                if trakt {
                    SourceRow(title: L("tracking_repeats"), subtitle: L("tracking_repeats_sub"), value: "") { onOpen(.repeats) }
                }
                SettingToggle(title: L("tracking_comments"), subtitle: L("tracking_comments_sub"), checked: sources.traktComments) {
                    sources.changeTraktComments($0)
                }
            }
            // Simkl
            Group {
                PaneHeading(text: L("tracking_simkl_features"))
                SourceRow(title: L("tracking_anime_id"), subtitle: L("tracking_anime_id_sub"), value: L(animeNames(anime).0)) {
                    onOpen(.choose("anime"))
                }
                SourceRow(title: L("simkl_threshold"), subtitle: simkl ? L("simkl_threshold_sub") : L("tracking_connect_first", "Simkl"),
                          value: percentLabel(settings.simklThreshold)) {
                    if simkl { onOpen(.choose("threshold")) }
                }
                SourceRow(title: L("simkl_rewatch"), subtitle: simkl ? L("simkl_rewatch_sub") : L("tracking_connect_first", "Simkl"),
                          value: L(rewatchNames(settings.simklRewatch).0)) {
                    if simkl { onOpen(.choose("rewatch")) }
                }
            }
            // MDBList
            PaneHeading(text: L("tracking_mdblist_features"))
            SourceRow(title: L("tracking_mdblist_lists"),
                      subtitle: mdblist ? L("tracking_mdblist_lists_sub") : L("tracking_connect_first", "MDBList"),
                      value: mdblist && hidden > 0 ? L("tracking_mdblist_some_hidden", hidden) : "") {
                if mdblist { onOpen(.lists) }
            }
        }
    }
}

/// The lists of the service features: the window, the anime id, the threshold and Track rewatches.
private struct FeatureChooser: View {
    let which: String
    let onDone: () -> Void
    @Environment(AppModel.self) private var app

    var body: some View {
        let settings: ProfileSettings = app.settings
        switch which {
        case "window":
            ChoiceDialog(title: L("tracking_cw_window"),
                         choices: TrackingSources.windows.map { Choice(id: String($0), label: windowLabel($0)) },
                         selected: String(app.sources.traktWindowDays), onDismiss: onDone) { picked in
                app.sources.changeTraktWindow(Int(picked) ?? 0)
                onDone()
            }
        case "anime":
            let current: String = ProfileSettings.animeIds.contains(settings.animeId) ? settings.animeId : ProfileSettings.animeImdb
            ChoiceDialog(title: L("tracking_anime_id"),
                         choices: ProfileSettings.animeIds.map { Choice(id: $0, label: L(animeNames($0).0), detail: L(animeNames($0).1)) },
                         selected: current, onDismiss: onDone) { picked in
                settings.changeAnimeId(picked)
                onDone()
            }
        case "threshold":
            ChoiceDialog(title: L("simkl_threshold"),
                         choices: simklThresholds.map { Choice(id: String($0), label: percentLabel($0)) },
                         selected: String(settings.simklThreshold), onDismiss: onDone) { picked in
                settings.changeSimklThreshold(Int(picked) ?? ProfileSettings.simklThresholdDefault)
                onDone()
            }
        default:
            ChoiceDialog(title: L("simkl_rewatch"),
                         choices: ProfileSettings.rewatchModes.map { Choice(id: $0, label: L(rewatchNames($0).0), detail: L(rewatchNames($0).1)) },
                         selected: settings.simklRewatch, onDismiss: onDone) { picked in
                settings.changeSimklRewatch(picked)
                onDone()
            }
        }
    }
}

/**
 * Copies to Trakt what Simkl and MDBList have marked watched and Trakt has not. Counts first, asks, then adds; nothing
 * already on Trakt is added again, and nothing is removed anywhere.
 */
private struct CopyToTraktDialog: View {
    let onDismiss: () -> Void
    @Environment(AppModel.self) private var app
    @State private var missing: Set<String>?
    @State private var failed = false
    @State private var copying = false
    @State private var done: (films: Int, episodes: Int)?
    @FocusState private var firstFocused: Bool

    private var text: String? {
        if failed { return L("tracking_count_failed") }
        if let done { return L("tracking_copy_done", done.films, done.episodes) }
        if copying { return L("tracking_syncing") }
        guard let found = missing else { return nil }
        if found.isEmpty { return L("tracking_copy_none") }
        let films: Int = found.filter { !$0.contains(":") }.count
        return L("tracking_copy_text", films, found.count - films)
    }

    var body: some View {
        let line: String? = text
        let asking: Bool = (missing?.isEmpty == false) && done == nil && !copying && !failed
        MoriviaDialog(width: dp(640), onDismiss: { if !copying { onDismiss() } }) {
            HStack(spacing: dp(14)) {
                ServiceBadge(mark: .trakt)
                Text(L("tracking_copy_trakt")).font(MoriviaText.title).foregroundStyle(.white)
            }
            if let line {
                Text(line).font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary)
            } else {
                MoriviaSpinner()
            }
            HStack(spacing: dp(14)) {
                if asking {
                    CapsuleButton(L("pin_cancel"), action: onDismiss).focused($firstFocused)
                    CapsuleButton(L("tracking_copy_button"), primary: true) { copy() }
                } else if !copying && line != nil {
                    CapsuleButton(L("save_done"), primary: true, action: onDismiss).focused($firstFocused)
                }
            }
        }
        .task {
            do { missing = try await app.missingOnTrakt() } catch { failed = true }
        }
        .onChange(of: line) { _, _ in firstFocused = true }
    }

    private func copy() {
        guard let found = missing else { return }
        copying = true
        Task {
            do { done = try await app.copyToTrakt(found) } catch { failed = true }
            copying = false
        }
    }
}

/**
 * Removes plays in Trakt's history that repeat a film or episode already watched; the first play of each stays. Counts
 * first and asks, since Trakt cannot bring them back.
 */
private struct TraktRepeatsDialog: View {
    let onDismiss: () -> Void
    @Environment(AppModel.self) private var app
    @State private var found: TraktDuplicates?
    @State private var failed = false
    @State private var working = false
    @State private var removed: Int?
    @FocusState private var firstFocused: Bool

    private var ids: [Int64] {
        guard let found else { return [] }
        return found.sameTime + found.later
    }

    private var text: String? {
        if failed { return L("tracking_count_failed") }
        if let removed { return L("tracking_repeats_done", removed) }
        if working { return L("tracking_syncing") }
        if found == nil { return nil }
        if ids.isEmpty { return L("tracking_repeats_none") }
        return L("tracking_repeats_text", ids.count)
    }

    var body: some View {
        let line: String? = text
        let asking: Bool = !ids.isEmpty && removed == nil && !working && !failed
        MoriviaDialog(width: dp(640), onDismiss: { if !working { onDismiss() } }) {
            HStack(spacing: dp(14)) {
                ServiceBadge(mark: .trakt)
                Text(L("tracking_repeats")).font(MoriviaText.title).foregroundStyle(.white)
            }
            if let line {
                Text(line).font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary)
            } else {
                MoriviaSpinner()
            }
            HStack(spacing: dp(14)) {
                if asking {
                    CapsuleButton(L("pin_cancel"), action: onDismiss).focused($firstFocused)
                    CapsuleButton(L("tracking_repeats_button"), primary: true) { remove() }
                } else if !working && line != nil {
                    CapsuleButton(L("save_done"), primary: true, action: onDismiss).focused($firstFocused)
                }
            }
        }
        .task {
            do { found = try await app.traktDuplicates() } catch { failed = true }
        }
        .onChange(of: line) { _, _ in firstFocused = true }
    }

    private func remove() {
        let list: [Int64] = ids
        working = true
        Task {
            do { removed = try await app.removeTraktRepeats(list) } catch { failed = true }
            working = false
        }
    }
}

/// Ticks the MDBList lists the Library and Manage Lists show; read from MDBList each time it opens.
private struct MdblistListsDialog: View {
    let onDismiss: () -> Void
    @Environment(AppModel.self) private var app
    @State private var lists: [TrackList]?
    @State private var failed = false

    var body: some View {
        Group {
            if let found = lists {
                TickListDialog(title: L("tracking_mdblist_lists"), message: message(found),
                               choices: found.map { Choice(id: $0.id, label: $0.name) },
                               ticked: Set(found.map { $0.id }.filter { !app.sources.mdblistHidden.contains($0) }),
                               onToggle: { app.sources.toggleMdblistList($0) }, onDismiss: onDismiss)
            } else {
                MoriviaDialog(width: dp(560), onDismiss: onDismiss) {
                    Text(L("tracking_mdblist_lists")).font(MoriviaText.title).foregroundStyle(.white)
                    MoriviaSpinner()
                }
            }
        }
        .task {
            do {
                lists = try await app.mdblist.ownLists()
            } catch {
                failed = true
                lists = []
            }
        }
    }

    private func message(_ found: [TrackList]) -> String {
        let base: String = L("tracking_mdblist_lists_text")
        if failed { return base + "\n\n" + L("tracking_count_failed") }
        if found.isEmpty { return base + "\n\n" + L("tracking_mdblist_lists_none") }
        return base
    }
}

/// A list of ticks that can each be set or cleared, with a line above; Done or Back closes it.
struct TickListDialog: View {
    let title: String
    var message: String? = nil
    let choices: [Choice]
    let ticked: Set<String>
    let onToggle: (String) -> Void
    let onDismiss: () -> Void
    @FocusState private var focus: String?

    var body: some View {
        MoriviaDialog(width: dp(560), onDismiss: onDismiss) {
            Text(title).font(MoriviaText.title).foregroundStyle(.white).lineLimit(2)
            if let message { Text(message).font(MoriviaText.small).foregroundStyle(MoriviaColors.textSecondary) }
            ScrollView {
                VStack(spacing: dp(8)) {
                    ForEach(choices) { c in
                        FocusButton(action: { onToggle(c.id) }) { focused in
                            TickRow(choice: c, ticked: ticked.contains(c.id), focused: focused)
                        }
                        .focused($focus, equals: c.id)
                    }
                }
                .padding(dp(6))
            }
            .frame(maxHeight: dp(320))
            CapsuleButton(L("save_done"), primary: true, action: onDismiss).focused($focus, equals: "done")
        }
        .onAppear { focus = choices.first?.id ?? "done" }
    }
}

/// One tick of a [TickListDialog]: its name and a box, filled when ticked.
struct TickRow: View {
    let choice: Choice
    let ticked: Bool
    let focused: Bool
    @Environment(\.moriviaTheme) private var theme

    var body: some View {
        HStack(spacing: dp(14)) {
            VStack(alignment: .leading, spacing: dp(2)) {
                Text(choice.label).font(MoriviaText.rowTitle).lineLimit(1)
                if let d = choice.detail { Text(d).font(MoriviaText.small).opacity(0.7) }
            }
            Spacer(minLength: 0)
            ZStack {
                RoundedRectangle(cornerRadius: dp(6))
                    .fill(ticked ? theme.accent : Color.clear)
                RoundedRectangle(cornerRadius: dp(6))
                    .strokeBorder(ticked ? Color.clear : (focused ? MoriviaColors.inkDark.opacity(0.5) : Color.white.opacity(0.5)), lineWidth: dp(2))
                if ticked {
                    Image(systemName: "checkmark")
                        .font(.system(size: dp(13), weight: .bold))
                        .foregroundStyle(theme.isLight ? MoriviaColors.inkDark : .white)
                }
            }
            .frame(width: dp(24), height: dp(24))
        }
        .foregroundStyle(focused ? MoriviaColors.inkDark : .white)
        .padding(.horizontal, dp(20))
        .frame(minHeight: dp(48))
        .background(RoundedRectangle(cornerRadius: dp(14)).fill(focused ? Color.white : MoriviaColors.glassRest))
    }
}

/// "How syncing works": the explanation.
private struct SyncHelpDialog: View {
    let onDismiss: () -> Void
    @FocusState private var closeFocused: Bool

    var body: some View {
        MoriviaDialog(width: dp(680), onDismiss: onDismiss) {
            Text(L("sync_help")).font(MoriviaText.title).foregroundStyle(.white)
            ScrollView {
                Text(L("sync_help_text"))
                    .font(MoriviaText.body)
                    .lineSpacing(dp(5))
                    .foregroundStyle(MoriviaColors.textSecondary)
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
            .frame(maxHeight: dp(320))
            CapsuleButton(L("addons_close"), action: onDismiss).focused($closeFocused)
        }
        .onAppear { closeFocused = true }
    }
}

// MARK: - Connecting

private struct TraktConnectDialog: View {
    let onDone: () -> Void
    @Environment(AppModel.self) private var app
    @State private var attempt = 0
    @State private var code: TraktCode?
    @State private var failed = false

    var body: some View {
        CodeDialog(title: "Trakt", qr: code?.url, code: code?.code, page: code?.url, failed: failed,
                   onRetry: { attempt += 1 }, onDone: onDone, mark: .trakt)
            .task(id: attempt) { await poll() }
    }

    private func poll() async {
        code = nil
        failed = false
        guard let started = try? await app.trakt.startCode() else {
            failed = true
            return
        }
        code = started
        var left: Int = started.expiresInSeconds
        while left > 0 {
            try? await Task.sleep(for: .seconds(started.intervalSeconds))
            if Task.isCancelled { return }
            left -= started.intervalSeconds
            do {
                if try await app.trakt.checkCode(started) {
                    onDone()
                    return
                }
            } catch is TrackingRefused {
                break
            } catch {
                // The network was away for a moment; ask again.
            }
        }
        failed = true
    }
}

private struct MdblistConnectDialog: View {
    let onDone: () -> Void
    @Environment(AppModel.self) private var app
    @State private var attempt = 0
    @State private var code: MdblistCode?
    @State private var failed = false

    var body: some View {
        CodeDialog(title: "MDBList", qr: code?.qr, code: code?.code, page: code?.url, failed: failed,
                   onRetry: { attempt += 1 }, onDone: onDone, mark: .mdblist)
            .task(id: attempt) { await poll() }
    }

    private func poll() async {
        code = nil
        failed = false
        guard let started = try? await app.mdblist.startCode() else {
            failed = true
            return
        }
        code = started
        var left: Int = started.expiresInSeconds
        while left > 0 {
            try? await Task.sleep(for: .seconds(started.intervalSeconds))
            if Task.isCancelled { return }
            left -= started.intervalSeconds
            do {
                if try await app.mdblist.checkCode(started) {
                    onDone()
                    return
                }
            } catch is TrackingRefused {
                break
            } catch {
                // The network was away for a moment; ask again.
            }
        }
        failed = true
    }
}

private struct SimklConnectDialog: View {
    let onDone: () -> Void
    @Environment(AppModel.self) private var app
    @State private var attempt = 0
    @State private var pin: SimklPin?
    @State private var failed = false

    private var qr: String? {
        guard let pin else { return nil }
        return pin.url.removingSuffix("/") + "/" + pin.code
    }

    var body: some View {
        CodeDialog(title: "Simkl", qr: qr, code: pin?.code, page: pin?.url, failed: failed,
                   onRetry: { attempt += 1 }, onDone: onDone, mark: .simkl)
            .task(id: attempt) { await poll() }
    }

    private func poll() async {
        pin = nil
        failed = false
        guard let started = try? await app.simkl.startPin() else {
            failed = true
            return
        }
        pin = started
        var left: Int = started.expiresInSeconds
        while left > 0 {
            try? await Task.sleep(for: .seconds(started.intervalSeconds))
            if Task.isCancelled { return }
            left -= started.intervalSeconds
            let approved: Bool = (try? await app.simkl.checkPin(started)) ?? false
            if approved {
                onDone()
                return
            }
        }
        failed = true
    }
}

/**
 * A QR code and a short code to approve on another device; "Try again" appears when it runs out. With a [mark] the dialog wears
 * that service's own look: its badge, and its colour around the QR code.
 */
struct CodeDialog: View {
    let title: String
    let qr: String?
    let code: String?
    let page: String?
    let failed: Bool
    let onRetry: () -> Void
    let onDone: () -> Void
    var mark: ServiceMark? = nil
    /// A line under the code: where the key is, or what went wrong with the last one.
    var note: String? = nil
    var noteIsError = false
    @FocusState private var cancelFocused: Bool

    private var steps: String {
        if failed { return L("tracking_failed") }
        guard let page else { return " " }
        let bare: String = page.contains("://") ? page.substringAfter("://") : page
        return L("tracking_pin_steps", bare.removingSuffix("/"))
    }

    var body: some View {
        let shown: String = failed ? " " : (code ?? " ")
        let large: Bool = shown.count <= 8
        MoriviaDialog(width: dp(600), onDismiss: onDone) {
            HStack(spacing: dp(14)) {
                if let mark { ServiceBadge(mark: mark) }
                Text(title).font(MoriviaText.title).foregroundStyle(.white)
            }
            HStack(alignment: .center, spacing: dp(24)) {
                ZStack {
                    RoundedRectangle(cornerRadius: dp(14)).fill(Color.white)
                    if let qr, !failed {
                        QrCode(text: qr).padding(dp(14))
                    } else if !failed {
                        MoriviaSpinner(color: .black)
                    }
                }
                .frame(width: dp(180), height: dp(180))
                .overlay(RoundedRectangle(cornerRadius: dp(14)).strokeBorder(mark?.color ?? Color.clear, lineWidth: dp(4)))
                VStack(alignment: .leading, spacing: dp(12)) {
                    Text(steps).font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary)
                    Text(shown)
                        .font(MoriviaFonts.font(MoriviaFonts.jakarta, size: dp(large ? 36 : 24), weight: 700))
                        .tracking(dp(4))
                        .foregroundStyle(.white)
                        .lineLimit(1)
                        .minimumScaleFactor(0.6)
                    if let note, !failed {
                        Text(note).font(MoriviaText.small).foregroundStyle(noteIsError ? Color(hex: 0xFF8A8A) : MoriviaColors.textSecondary)
                    }
                }
            }
            HStack(spacing: dp(14)) {
                if failed { CapsuleButton(L("player_retry"), primary: true, action: onRetry) }
                CapsuleButton(L("pin_cancel"), action: onDone).focused($cancelFocused)
            }
        }
        .onAppear { cancelFocused = true }
    }
}
