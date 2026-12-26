import SwiftUI
import UIKit

/// Text or rows that may be higher than their box: with focus on it Up and Down scroll it, and leave it at its ends.
struct ScrollArea<Content: View>: View {
    /// The most room it takes, its own edge included.
    let most: CGFloat
    @ViewBuilder let content: () -> Content
    @State private var glide = Glide(across: false)
    @State private var height: CGFloat = 0
    @State private var focused = false

    private static var edge: CGFloat { dp(10) }
    /// How far one press goes.
    private static var step: CGFloat { dp(90) }

    var body: some View {
        let room = most - Self.edge * 2
        let scrolls = height > room + 1
        ScrollView(.vertical, showsIndicators: false) {
            VStack(alignment: .leading, spacing: 0) { content() }
                .frame(maxWidth: .infinity, alignment: .leading)
                .background(GeometryReader { place in
                    Color.clear.onChange(of: place.size.height, initial: true) { _, now in height = now }
                })
                .moved(by: glide)
        }
        .scrollDisabled(true)
        .frame(height: min(max(height, 1), room))
        .padding(Self.edge)
        .overlay(ArrowCatcher(active: scrolls, focused: $focused, move: move))
        .overlay(RoundedRectangle(cornerRadius: dp(14)).strokeBorder(Color.white.opacity(focused && scrolls ? 0.35 : 0), lineWidth: dp(1)))
        .animation(Soft.motion(), value: focused)
    }

    /// Scrolls one step; false at the end, where the press goes on to what lies beyond.
    private func move(_ down: Bool) -> Bool {
        let at = glide.offset
        guard down ? at < glide.most - 1 : at > 1 else { return false }
        glide.glide(to: at + (down ? Self.step : -Self.step))
        return true
    }
}

/// Takes focus over what lies under it and keeps it as long as [move] uses the presses up and down.
private struct ArrowCatcher: UIViewRepresentable {
    let active: Bool
    @Binding var focused: Bool
    let move: (Bool) -> Bool

    func makeUIView(context: Context) -> Catcher { Catcher() }

    func updateUIView(_ view: Catcher, context: Context) {
        view.active = active
        view.move = move
        view.told = { now in if focused != now { focused = now } }
    }

    final class Catcher: UIView {
        var active = false
        var move: (Bool) -> Bool = { _ in false }
        var told: (Bool) -> Void = { _ in }
        private var watch: NSObjectProtocol?
        /// The last press used, and what came of it: tvOS can ask more than once about the same one.
        private var used: (at: Int64, down: Bool)?

        override var canBecomeFocused: Bool { active }

        override func shouldUpdateFocus(in context: UIFocusUpdateContext) -> Bool {
            guard context.previouslyFocusedItem === self else { return super.shouldUpdateFocus(in: context) }
            return !uses(context.focusHeading)
        }

        override func didUpdateFocus(in context: UIFocusUpdateContext, with coordinator: UIFocusAnimationCoordinator) {
            super.didUpdateFocus(in: context, with: coordinator)
            told(isFocused)
        }

        /// With nothing beyond to go to, tvOS does not ask but tells that the move led nowhere.
        override func didMoveToWindow() {
            super.didMoveToWindow()
            if let watch { NotificationCenter.default.removeObserver(watch) }
            watch = nil
            guard window != nil else { return }
            watch = NotificationCenter.default.addObserver(forName: UIFocusSystem.movementDidFailNotification, object: nil, queue: .main) { [weak self] news in
                let context = news.userInfo?[UIFocusSystem.focusUpdateContextUserInfoKey] as? UIFocusUpdateContext
                MainActor.assumeIsolated {
                    guard let self, self.isFocused, let context else { return }
                    _ = self.uses(context.focusHeading)
                }
            }
        }

        private func uses(_ way: UIFocusHeading) -> Bool {
            guard way.contains(.up) || way.contains(.down) else { return false }
            let down = way.contains(.down)
            if let used, used.down == down, Uptime.ms - used.at < Self.samePress { return true }
            guard move(down) else { return false }
            used = (Uptime.ms, down)
            return true
        }

        private static let samePress: Int64 = 60
    }
}
