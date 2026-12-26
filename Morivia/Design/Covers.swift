import SwiftUI

extension EnvironmentValues {
    private struct ReturnsKey: EnvironmentKey { static let defaultValue = 0 }
    private struct CoveredKey: EnvironmentKey { static let defaultValue = false }

    /// How many times the page has come back from under another one; focus goes back to where it was each time.
    var pageReturns: Int {
        get { self[ReturnsKey.self] }
        set { self[ReturnsKey.self] = newValue }
    }

    /// True while another page lies over this one: what starts by itself (trailers, the hero) waits.
    var pageCovered: Bool {
        get { self[CoveredKey.self] }
        set { self[CoveredKey.self] = newValue }
    }
}

/// Puts focus back where it was each time the page comes back from under another one.
private struct FocusReturns: ViewModifier {
    let has: () -> Bool
    let ask: () -> Void
    @Environment(\.pageReturns) private var returns

    func body(content: Content) -> some View {
        content.task(id: returns) { if returns > 0 { await takeFocus(has, ask) } }
    }
}

extension View {
    /// When the page comes back from under another one, [ask] puts focus back until it [has] it.
    func focusReturns(_ has: @escaping () -> Bool, _ ask: @escaping () -> Void) -> some View { modifier(FocusReturns(has: has, ask: ask)) }

    /// For what lies under other pages: passes on whether it is covered and how often it has come back.
    func beneath(_ covered: Bool) -> some View { modifier(Beneath(covered: covered)) }
}

/// Tells what is in it whether a page lies over it, and when it comes back from under one.
private struct Beneath: ViewModifier {
    let covered: Bool
    @Environment(\.pageReturns) private var outerReturns
    @Environment(\.pageCovered) private var outerCovered
    @State private var own = 0
    /// What is passed on. A return of the pages around, while this one is still covered, counts when it is shown again.
    @State private var told = 0

    private struct Now: Equatable {
        let covered: Bool
        let returns: Int
    }

    func body(content: Content) -> some View {
        content
            .environment(\.pageCovered, covered || outerCovered)
            .environment(\.pageReturns, told)
            .disabled(covered)
            .accessibilityHidden(covered)
            .onChange(of: Now(covered: covered, returns: outerReturns)) { before, now in
                if before.covered && !now.covered { own += 1 }
                if !now.covered { told = now.returns + own }
            }
    }
}

/**
 * A screen that stays built while another covers it: out of sight once the cover is in, closed to focus, and given its focus
 * back when the cover goes. A new one is first built and drawn unseen, then fades in over the screen under it.
 */
struct CoverLayer<Content: View>: View {
    let covered: Bool
    var fadeIn = true
    /// The cover shows whole at once (the player), so this is out of sight at once too.
    var hideAtOnce = false
    @ViewBuilder let content: () -> Content
    @State private var strength: Double
    @State private var hidden = false

    init(covered: Bool, fadeIn: Bool = true, hideAtOnce: Bool = false, @ViewBuilder content: @escaping () -> Content) {
        self.covered = covered
        self.fadeIn = fadeIn
        self.hideAtOnce = hideAtOnce
        self.content = content
        // Opened under the picture of the screen left, it is there whole; the picture fades into it.
        _strength = State(initialValue: fadeIn && !ScreenLeave.shared.running && !Soft.still() ? barelyThere : 1)
    }

    var body: some View {
        content()
            .beneath(covered)
            .opacity(covered && hidden ? 0 : strength)
            .task {
                guard strength < 1 else { return }
                await Frames.settle()
                await moving(Soft.steady(railMotion)) { strength = 1 }
            }
            .task(id: covered) {
                if covered && !hideAtOnce { try? await Task.sleep(for: .milliseconds(Int(railMotion * 1000) + 200)) }
                if !Task.isCancelled { hidden = covered }
            }
    }
}

// MARK: - From page to page beside the side menu

/// What keeps the pages beside the side menu in order while one gives way to the next.
@MainActor @Observable
final class PageChange<Page: Hashable> {
    /// The pages drawn, from the one furthest back to the newest.
    private(set) var pages: [Page]
    /// True while a new page is built and drawn, unseen: the side menu folds after that.
    private(set) var warming = false
    private var light: [Page: Double]
    @ObservationIgnored private var run: Task<Void, Never>?

    /// The longest a page that covers the tabs is waited for until frames come on time.
    private static var buildWait: Duration { .milliseconds(450) }

    init(_ first: Page) {
        pages = [first]
        light = [first: 1]
    }

    /// The page shown, or on its way in.
    var front: Page { pages[pages.count - 1] }

    /// How strongly [page] is drawn. The one under a page on its way in stays whole until that one covers it.
    func strength(_ page: Page) -> Double { light[page] ?? 0 }

    /**
     * Shows [page]: built and drawn unseen over the one shown, then faded in over it. Going back to a page that is still under
     * another takes the one over it away again, from where its fade stands. [slowly] waits longer for a page with much to build.
     */
    func show(_ page: Page, slowly: Bool, atOnce plain: Bool) {
        guard !isFront(page) else { return }
        run?.cancel()
        if plain {
            atOnce {
                pages = [page]
                light = [page: 1]
            }
            warming = false
            turningBack = nil
            return
        }
        run = Task { await change(to: page, slowly) }
    }

    private func change(to page: Page, _ slowly: Bool) async {
        if let at = pages.firstIndex(of: page) {
            warming = false
            let over = Array(pages[(at + 1)...])
            turningBack = page
            await moving(Soft.steady(railMotion)) {
                light[page] = 1
                for each in over { light[each] = 0 }
            }
        } else {
            turningBack = nil
            atOnce {
                light[page] = barelyThere
                pages.append(page)
            }
            warming = true
            if slowly { _ = await withTimeout(Self.buildWait) { await Frames.settle(calm: 4, most: 40) } } else { await Frames.settle() }
            warming = false
            if Task.isCancelled { return }
            await moving(Soft.steady(railMotion)) { light[page] = 1 }
        }
        if Task.isCancelled { return }
        atOnce {
            pages = [page]
            light = [page: 1]
        }
        turningBack = nil
    }

    /// The page gone back to while the one over it still fades away.
    private(set) var turningBack: Page?

    /// Whether [page] is the one that takes keys and focus.
    func isFront(_ page: Page) -> Bool { page == (turningBack ?? front) }
}
