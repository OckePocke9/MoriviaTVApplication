import SwiftUI
import TVServices

/**
 * Continue Watching on the Apple TV's own home screen, in the Top Shelf above the app's icon. The cards are the
 * profile's partly watched videos and next episodes; choosing one opens Morivia on it through a morivia:// link.
 */
enum HomeScreenRow {
    static let scheme = "morivia"
    static let max = 10

    static func link(_ profileId: String, _ entry: WatchEntry) -> URL? {
        var parts = URLComponents()
        parts.scheme = scheme
        parts.host = "watch"
        parts.queryItems = [
            URLQueryItem(name: "profile", value: profileId),
            URLQueryItem(name: "video", value: entry.videoId),
            URLQueryItem(name: "type", value: entry.title.type),
            URLQueryItem(name: "id", value: entry.title.id),
            URLQueryItem(name: "name", value: entry.title.name)
        ]
        return parts.url
    }

    /// Makes the Top Shelf's cards match [entries] and asks tvOS to show them again.
    static func publish(_ profileId: String, _ entries: [WatchEntry]) {
        var cards: [TopShelfCard] = []
        for entry in entries {
            guard let url = link(profileId, entry) else { continue }
            let wide: String? = entry.title.background
            let image: String? = wide ?? entry.title.poster
            let progress: Double? = entry.durationMs > 0 ? entry.fraction : nil
            let card = TopShelfCard(key: profileId + "|" + entry.videoId, title: entry.title.name, link: url.absoluteString,
                                    image: image, wide: wide != nil, progress: progress)
            cards.append(card)
        }
        let row = TopShelfRow(heading: L("continue_title"), cards: cards)
        guard TopShelfShare.write(row) else { return }
        TVTopShelfContentProvider.topShelfContentDidChange()
    }

    /// The parts of a morivia:// link.
    static func query(_ url: URL) -> [String: String] {
        let items: [URLQueryItem] = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems ?? []
        var out: [String: String] = [:]
        for item in items {
            if let value = item.value { out[item.name] = value }
        }
        return out
    }
}

/**
 * What becomes of a title chosen in the Top Shelf (395). The press is for the profile the card belongs to, and for this
 * once: it waits while the app opens and while Who's watching asks for that profile's PIN, and is over as soon as the
 * viewer goes another way.
 */
enum PressedCard {
    enum Step { case wait, enterItsProfile, open, forget }

    /// [card]: the profile the card belongs to, [known] when this TV has it; [active]: the profile in use.
    static func step(_ screen: Screen, card: String?, active: String?, known: Bool, locked: Bool) -> Step {
        switch screen {
        case .loading: return .wait
        case .whoIsWatching: return known && !locked ? .enterItsProfile : .wait
        // A card left from a profile that is gone still opens its title; one of another viewer's here does not.
        case .main: return card == active || !known ? .open : .forget
        default: return .forget
        }
    }
}

extension AppModel {
    /// Brings the Top Shelf's Continue Watching cards up to date. A locked profile shows none.
    func publishHomeRow() {
        // Asked as the app leaves the screen: tvOS gives it the moment it needs before it is put to sleep.
        let token: UIBackgroundTaskIdentifier = UIApplication.shared.beginBackgroundTask(expirationHandler: nil)
        Task {
            defer { UIApplication.shared.endBackgroundTask(token) }
            // The player saves its position as the app leaves the screen; read after that.
            try? await Task.sleep(for: .milliseconds(1200))
            let profile: Profile? = profiles.active
            let unlocked: Bool = profile.map { !$0.locked } ?? false
            let shown: Bool = unlocked && settings.homeScreenRow && session.mode != .signedOut
            var entries: [WatchEntry] = []
            if shown {
                let all: [WatchEntry] = history.continueWatching().filter { !$0.unreleased }
                entries = Array(all.prefix(HomeScreenRow.max))
            }
            HomeScreenRow.publish(profile?.id ?? "", entries)
        }
    }

    /// A morivia:// link: another player app telling how far a video got, or one from the Top Shelf, which is kept
    /// until a profile is open and then followed.
    func takeLink(_ url: URL) {
        guard url.scheme == HomeScreenRow.scheme else { return }
        if url.host() == ExternalPlayers.playedHost || url.host() == ExternalPlayers.failedHost {
            takeHandBack(url)
            return
        }
        pendingLink = url
        openPendingLink()
    }

    func openPendingLink() {
        guard let link = pendingLink else { return }
        let parts: [String: String] = HomeScreenRow.query(link)
        // A card belongs to a profile; an unlocked one opens straight away, otherwise the viewer picks.
        let card = parts["profile"]
        let its = profiles.profiles.first { $0.id == card }
        switch PressedCard.step(screen, card: card, active: profiles.activeId, known: its != nil, locked: its?.locked == true) {
        case .wait: return
        case .enterItsProfile:
            if let its { enterProfile(its) }
            return
        case .forget:
            pendingLink = nil
            return
        case .open: break
        }
        pendingLink = nil
        let type: String = parts["type"] ?? ""
        let id: String = parts["id"] ?? ""
        if type.isEmpty || id.isEmpty { return }
        let entry: WatchEntry? = parts["video"].flatMap { history.entry($0) }
        playing = nil
        streams.close()
        trail.clear()
        seeAll = nil
        continueAll = false
        trailer = nil
        mainTab = .home
        if let entry {
            playEntry(entry)
        } else {
            trail.openTitle(MetaPreview(id: id, type: type, name: parts["name"] ?? ""))
        }
    }
}

/**
 * Follows morivia:// links and keeps the Top Shelf up to date as the app leaves the screen.
 * Place it once on the root view (`.modifier(HomeScreenLinks())`), so a link that opens the app is never missed.
 */
struct HomeScreenLinks: ViewModifier {
    @Environment(AppModel.self) private var app
    @Environment(\.scenePhase) private var phase

    func body(content: Self.Content) -> some View {
        content
            .onOpenURL { url in app.takeLink(url) }
            .onChange(of: app.screen) { _, _ in
                app.openPendingLink()
                app.finishHandedPlays()
            }
            .onChange(of: phase) { _, now in
                if now == .background { app.publishHomeRow() }
            }
    }
}
