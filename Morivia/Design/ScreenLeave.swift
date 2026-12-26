import SwiftUI
import UIKit

/**
 * Leaves a screen under a picture of it: the picture lies still over the next screen while that is built and drawn, then
 * fades, so the new screen's first, half-built frames are never seen. `MainShell` draws it ([ScreenLeaveOverlay]).
 */
@MainActor @Observable
final class ScreenLeave {
    static let shared = ScreenLeave()
    private init() {}

    /// The screen left, as it was; nil when nothing is on its way.
    fileprivate(set) var picture: UIView?
    fileprivate(set) var light = 0.0
    /// True while a screen is changed under the picture.
    private(set) var running = false

    /// How a screen is left.
    enum Way {
        /// Back from a page: the picture fades into the one under it.
        case plain
        /// To a page with much to build: the picture stands still a little longer.
        case cross
        /// Into or out of the player: the picture is gone before the next screen shows itself.
        case through
    }

    /// The longest the picture stands still over the next screen while that is built.
    private static let buildWait: Duration = .milliseconds(450)
    /// Frames in a row that come on time before the next screen counts as built, and the most that are waited for.
    private static let calm = 4, most = 40
    /// How long the picture takes away on the way through.
    private static let throughOut = 0.12

    /// Makes [change] and lets the screen before it cross into the new one at a steady pace; at once with "Fast navigation".
    func crossSteadily(_ change: @escaping @MainActor () -> Void) { run(.cross, change) }

    /// Makes [change] under a picture of the screen it leaves; at once with "Fast navigation" or while another is under way.
    func run(_ way: Way = .plain, _ change: @escaping @MainActor () -> Void) {
        guard !running, !Soft.still(), let still = StillPicture.ofScreen() else { return change() }
        running = true
        atOnce {
            picture = still
            light = 1
        }
        Task { @MainActor in
            await Frames.next()
            change()
            switch way {
            case .plain: await Frames.settle()
            case .cross: _ = await withTimeout(Self.buildWait) { await Frames.settle(calm: Self.calm, most: Self.most) }
            case .through: await Frames.next(2)
            }
            let motion = way == .through ? Animation.timingCurve(0.4, 0, 1, 1, duration: Self.throughOut) : Soft.steady(railMotion)
            await moving(motion) { light = 0 }
            atOnce { picture = nil }
            running = false
        }
    }
}

/// The picture of the screen being left, fading, above everything else.
struct ScreenLeaveOverlay: View {
    @Environment(\.moriviaSurfaces) private var surfaces

    var body: some View {
        let leave = ScreenLeave.shared
        if let picture = leave.picture {
            // On the page colour, so the screen under it never shows through.
            StillPicture(view: picture)
                .id(ObjectIdentifier(picture))
                .background(surfaces.background)
                .ignoresSafeArea()
                .opacity(leave.light)
                .allowsHitTesting(false)
                .transition(.identity)
        }
    }
}
