import SwiftUI
import UIKit

/// What goes along with a link handed to another player app.
struct ExternalStart {
    /// Where to start, in milliseconds; 0 from the beginning.
    var positionMs: Int64 = 0
    /// A name the app can find the title's own information by, such as "Some-Show-S01-E02.mkv".
    var fileName: String? = nil
    /// Marks this play when the app calls back; nil asks for no answer.
    var token: String? = nil
}

/**
 * Hands a video to another player app on the Apple TV: Infuse or VLC, through their x-callback addresses. The
 * other app cannot be given the request headers, the add-ons' subtitles or the skip times. Infuse starts where the
 * viewer left off and tells back how far they got (AppModel+HandedPlay.swift); VLC does neither.
 */
enum ExternalPlayers {
    /// A player app Morivia can open a web link in.
    enum Target: String, CaseIterable {
        case infuse, vlc

        /// The app's own name, the same in every language.
        var name: String {
            switch self {
            case .infuse: return "Infuse"
            case .vlc: return "VLC"
            }
        }

        /// The app calls Morivia when the video is closed, with the position reached.
        var tellsBack: Bool { self == .infuse }

        /// The address that makes the app play [link].
        func address(_ link: String, _ start: ExternalStart = ExternalStart()) -> URL? {
            let encoded: String = urlEncode(link)
            switch self {
            case .infuse:
                var text: String = "infuse://x-callback-url/play?url=" + encoded
                if start.positionMs >= 1000 { text += "&position=" + String(start.positionMs / 1000) }
                if let name = start.fileName, !name.isEmpty { text += "&filename=" + urlEncode(name) }
                if let token = start.token {
                    text += "&x-success=" + urlEncode(ExternalPlayers.callback(ExternalPlayers.playedHost, token))
                    text += "&x-error=" + urlEncode(ExternalPlayers.callback(ExternalPlayers.failedHost, token))
                }
                return URL(string: text)
            case .vlc:
                return URL(string: "vlc-x-callback://x-callback-url/stream?url=" + encoded)
            }
        }
    }

    /// The addresses another app calls Morivia on: morivia://played/<token> and morivia://failed/<token>.
    static let playedHost = "played", failedHost = "failed"

    private static func callback(_ host: String, _ token: String) -> String { HomeScreenRow.scheme + "://" + host + "/" + token }

    /// The choice ids the choosers use for the apps: "app_infuse", "app_vlc".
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
