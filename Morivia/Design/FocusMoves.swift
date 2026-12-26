import Observation
import UIKit

/**
 * Tells a move of focus made with the remote from one tvOS made by itself: what had focus went away, or nothing on the page
 * could take it yet, and it fell to whatever stood nearest.
 */
@MainActor @Observable
final class FocusMoves {
    static let shared = FocusMoves()

    /// The last move had a direction. Until tvOS has told of one, every move counts as the viewer's.
    @ObservationIgnored private(set) var byHand = true
    /// How many presses to the left had nowhere to go.
    private(set) var stuckLeft = 0
    @ObservationIgnored private var watches: [any NSObjectProtocol] = []

    private init() {
        watches = [
            Self.watch(UIFocusSystem.didUpdateNotification) { [weak self] way in self?.byHand = !way.isEmpty },
            Self.watch(UIFocusSystem.movementDidFailNotification) { [weak self] way in if way.contains(.left) { self?.stuckLeft += 1 } },
        ]
    }

    private static func watch(_ name: Notification.Name, _ heard: @escaping @MainActor (UIFocusHeading) -> Void) -> any NSObjectProtocol {
        NotificationCenter.default.addObserver(forName: name, object: nil, queue: .main) { news in
            let context = news.userInfo?[UIFocusSystem.focusUpdateContextUserInfoKey] as? UIFocusUpdateContext
            MainActor.assumeIsolated { if let context { heard(context.focusHeading) } }
        }
    }
}
