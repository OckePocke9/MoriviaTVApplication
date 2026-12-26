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

    /// The longest the picture stands still over the next screen while that is built.
    private static let buildWait: Duration = .milliseconds(450)
    /// Frames in a row that come on time before the next screen counts as built, and the most that are waited for.
    private static let calm = 4, most = 40

    /// Makes [change] and lets the screen before it cross into the new one at a steady pace; at once with "Fast navigation".
    func crossSteadily(_ change: @escaping @MainActor () -> Void) {
        guard !running, !Soft.still(), let still = StillPicture.ofScreen() else { return change() }
        running = true
        atOnce {
            picture = still
            light = 1
        }
        Task { @MainActor in
            await Frames.next()
            change()
            _ = await withTimeout(Self.buildWait) { await Frames.settle(calm: Self.calm, most: Self.most) }
            await moving(Soft.steady(railMotion)) { light = 0 }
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
