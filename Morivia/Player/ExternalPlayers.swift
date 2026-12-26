import SwiftUI
import UIKit

/// What goes along with a link handed to another player app.
struct ExternalStart {
    /// Where to start, in milliseconds; 0 from the beginning.
    var positionMs: Int64 = 0
    /// A name the app can find the title's own information by, such as "Some-Show-S01-E02.mkv".
    var fileName: String? = nil
    /// A subtitle file on the web, shown over the video.
    var subtitle: String? = nil
    /// What the add-on wants the video asked for with.
    var headers: [String: String] = [:]
    /// Marks this play when the app calls back; nil asks for no answer.
    var token: String? = nil
}

/**
 * Hands a video to another player app on the Apple TV, through the x-callback address each documents. All four show one
 * subtitle file of an add-on and come back to Morivia when the video is closed. Infuse, VidHub and SenPlayer also start where
 * the viewer left off and tell how far they got (HandedPlay.swift); VLC starts from the beginning and tells nothing. No app
 * can be given the skip times, and only SenPlayer a request header, the name the video is asked for with.
 */
enum ExternalPlayers {
    /// A player app Morivia can open a web link in.
    enum Target: String, CaseIterable {
        case infuse, vlc, vidhub, senplayer

        /// The app's own name, the same in every language.
        var name: String {
            switch self {
            case .infuse: return "Infuse"
            case .vlc: return "VLC"
            case .vidhub: return "VidHub"
            case .senplayer: return "SenPlayer"
            }
        }

        /// The app tells the position reached as it calls Morivia when the video is closed.
        var tellsBack: Bool { self != .vlc }

        /// Whether it can play a source that has to be asked for with these [headers].
        func takes(_ headers: [String: String]) -> Bool {
            headers.isEmpty || (self == .senplayer && headers.keys.allSatisfy { $0.lowercased() == Self.agent })
        }

        private static let agent = "user-agent"

        /// The address that makes the app play [link].
        func address(_ link: String, _ start: ExternalStart = ExternalStart()) -> URL? {
            let encoded: String = urlEncode(link)
            switch self {
            case .infuse: return play("infuse", encoded, start, naming: "filename")
            case .vlc: return stream("vlc-x-callback", encoded, start)
            case .vidhub: return play("open-vidhub", encoded, start, naming: "filename", cancels: true)
            case .senplayer: return play("senplayer", encoded, start, naming: "name", agents: true)
            }
        }

        /// The address the three that know positions share. [naming] is what the app calls the file's name; [cancels]: it also
        /// tells when the video was closed before it began; [agents]: it can be told the name to ask for the video with.
        private func play(_ scheme: String, _ link: String, _ start: ExternalStart, naming: String, cancels: Bool = false,
                          agents: Bool = false) -> URL? {
            var told: [(String, String?)] = []
            if start.positionMs >= 1000 { told.append(("position", String(start.positionMs / 1000))) }
            told.append((naming, start.fileName))
            if agents { told.append(("User-Agent", start.headers.first { $0.key.lowercased() == Self.agent }?.value)) }
            return address(scheme + "://x-callback-url/play?url=" + link, told, start, cancels: cancels)
        }

        /// VLC's address: the link to stream, a subtitle, and where to come back to.
        private func stream(_ scheme: String, _ link: String, _ start: ExternalStart) -> URL? {
            address(scheme + "://x-callback-url/stream?url=" + link, [], start, cancels: false)
        }

        private func address(_ beginning: String, _ told: [(String, String?)], _ start: ExternalStart, cancels: Bool) -> URL? {
            var all: [(String, String?)] = told + [("sub", start.subtitle)]
            if let token = start.token {
                all.append(("x-success", ExternalPlayers.callback(ExternalPlayers.playedHost, token)))
                all.append(("x-error", ExternalPlayers.callback(ExternalPlayers.failedHost, token)))
                if cancels { all.append(("x-cancel", ExternalPlayers.callback(ExternalPlayers.cancelledHost, token))) }
            }
            var text: String = beginning
            for (name, value) in all {
                if let value, !value.isEmpty { text += "&" + name + "=" + urlEncode(value) }
            }
            return URL(string: text)
        }
    }

    /// The addresses another app calls Morivia on: morivia://played/<token>, morivia://failed/<token> and, closed before the
    /// video began, morivia://cancelled/<token>.
    static let playedHost = "played", failedHost = "failed", cancelledHost = "cancelled"

    static func calledBack(_ url: URL) -> Bool { [playedHost, failedHost, cancelledHost].contains(url.host() ?? "") }

    private static func callback(_ host: String, _ token: String) -> String { HomeScreenRow.scheme + "://" + host + "/" + token }

    /// The choice ids the choosers use for the apps, such as "app_vidhub".
    static let idPrefix = "app_"

    static func app(forChoice id: String) -> Target? {
        guard id.hasPrefix(idPrefix) else { return nil }
        return Target(rawValue: String(id.dropFirst(idPrefix.count)))
    }

    /// Whether the app is on this Apple TV.
    @MainActor
    static func installed(_ app: Target) -> Bool {
        guard let address = app.address("https://morivia.app") else { return false }
        return UIApplication.shared.canOpenURL(address)
    }

    /// The app a [choice] of player in Settings stands for; nil for Morivia's own players and "Ask every time".
    static func chosen(_ choice: String) -> Target? { choice == ProfileSettings.playerExternal ? .infuse : app(forChoice: choice) }

    /// The apps that can be chosen for good in Settings, by the ids [chosen] knows.
    static let lasting: [Choice] = Target.allCases.map { app in
        Choice(id: app == .infuse ? ProfileSettings.playerExternal : idPrefix + app.rawValue, label: app.name)
    }

    /// One row per app, for a chooser.
    static var choices: [Choice] {
        Target.allCases.map { Choice(id: idPrefix + $0.rawValue, label: $0.name) }
    }

    /// Opens a web link in the app; false when there is no link or the app is not there.
    @MainActor
    static func open(_ link: String?, in app: Target, _ start: ExternalStart = ExternalStart()) async -> Bool {
        guard let link, let address = app.address(link, start) else { return false }
        return await UIApplication.shared.open(address)
    }

    /// A name for the file made of the title: "Some-Film-2024.mkv", "Some-Show-S01-E02.mkv".
    static func fileName(_ meta: MetaDetail, _ video: Video?, link: String) -> String {
        let words: [String] = meta.name.components(separatedBy: CharacterSet.alphanumerics.inverted).filter { !$0.isEmpty }
        var name: String = words.joined(separator: "-")
        if let season = video?.season, let episode = video?.episode {
            name += String(format: "-S%02d-E%02d", season, episode)
        } else if let year = meta.releaseInfo?.prefix(4), year.count == 4, Int(year) != nil {
            name += "-" + String(year)
        }
        let stated: String = URL(string: link)?.pathExtension.lowercased() ?? ""
        return name + "." + (knownExtensions.contains(stated) ? stated : "mkv")
    }

    private static let knownExtensions: Set<String> = ["mkv", "mp4", "m4v", "mov", "avi", "ts", "m2ts", "webm", "wmv", "iso", "m3u8"]
}

/**
 * Which player opens a source: Morivia's own, MPV, or one of the other apps. Shown for the "Ask every time" player
 * choice, and by the player to hand on what is playing.
 */
struct PlayerChooser: View {
    /// Lists Morivia's player and MPV before the other apps.
    let internalToo: Bool
    let onDismiss: () -> Void
    /// Hears ProfileSettings.playerInternal, ProfileSettings.playerMpv or an app's choice id.
    let onPick: (String) -> Void

    var body: some View {
        var choices: [Choice] = []
        if internalToo {
            choices.append(Choice(id: ProfileSettings.playerInternal, label: L("playback_player_internal")))
            choices.append(Choice(id: ProfileSettings.playerMpv, label: L("playback_player_mpv")))
        }
        choices.append(contentsOf: ExternalPlayers.choices)
        let first: String? = choices.first?.id
        return ChoiceDialog(title: L("streams_open_with"), choices: choices, selected: first, mark: false,
                            onDismiss: onDismiss, onPick: onPick)
    }
}
