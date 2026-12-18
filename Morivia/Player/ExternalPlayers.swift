import SwiftUI
import UIKit

/**
 * Hands a video to another player app on the Apple TV: Infuse or VLC, through their x-callback addresses. Unlike
 * Android, the other app cannot be given the request headers, the add-ons' subtitles or the skip times, and it does
 * not tell back how far the viewer got. The port of `ExternalPlayer`.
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

        /// The address that makes the app play [link].
        func address(_ link: String) -> URL? {
            let encoded: String = urlEncode(link)
            switch self {
            case .infuse: return URL(string: "infuse://x-callback-url/play?url=" + encoded)
            case .vlc: return URL(string: "vlc-x-callback://x-callback-url/stream?url=" + encoded)
            }
        }
    }

    /// The choice ids the choosers use for the apps: "app_infuse", "app_vlc".
    static let idPrefix = "app_"

    static func app(forChoice id: String) -> Target? {
        guard id.hasPrefix(idPrefix) else { return nil }
        return Target(rawValue: String(id.dropFirst(idPrefix.count)))
    }

    /// One row per app, for a chooser.
    static var choices: [Choice] {
        Target.allCases.map { Choice(id: idPrefix + $0.rawValue, label: $0.name) }
    }

    /// Opens a web link in the app. [done] hears false when there is no link or the app is not there.
    @MainActor
    static func open(_ link: String?, in app: Target, done: @escaping (Bool) -> Void) {
        guard let link, let address = app.address(link) else {
            done(false)
            return
        }
        UIApplication.shared.open(address, options: [:]) { opened in
            done(opened)
        }
    }
}

/**
 * Which player opens a source: Morivia's own, MPV, or one of the other apps. Shown for the "Ask every time" player
 * choice (with [internalToo]), and for "External player" to pick the app.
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
