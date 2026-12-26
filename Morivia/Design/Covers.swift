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
    /// The returns there had been when this came: a part of the page that comes later takes nothing by itself.
    @State private var seen: Int?

    func body(content: Content) -> some View {
        content.task(id: returns) {
            let came = seen.map { returns > $0 } ?? false
            seen = returns
            if came { await takeFocus(has, ask) }
        }
    }
}

/// A page's first focus. Built under another page (or still unseen) it waits: [FocusReturns] gives it when the page can be seen.
struct FirstFocus: ViewModifier {
    let has: () -> Bool
    let ask: () -> Void
    @Environment(\.pageCovered) private var covered

    func body(content: Content) -> some View {
        content.task { if !covered { await takeFocus(has, ask) } }
    }
}

/// Something for focus to rest on, unseen, while a page has nothing that takes it: without it Back would leave the app.
private struct RestingSpot: ViewModifier {
    let wanted: Bool
    @FocusState private var rests: Bool

    func body(content: Content) -> some View {
        content
            .background(alignment: .topLeading) {
                Color.clear.frame(width: 1, height: 1).focusable(wanted).focused($rests).accessibilityHidden(true)
            }
            .task(id: wanted) { if wanted { await takeFocus({ rests }, { rests = true }) } }
            .focusReturns({ !wanted || rests }, { rests = true })
    }
}

extension View {
    /// Asks for the page's first focus as it opens, and again each time it comes back from under another one.
    func firstFocus(_ has: @escaping () -> Bool, _ ask: @escaping () -> Void) -> some View {
        modifier(FirstFocus(has: has, ask: ask)).focusReturns(has, ask)
    }

    /// While [wanted], nothing on the page can take focus: it rests here, so the page's own Back goes on working.
    func restingSpot(_ wanted: Bool) -> some View { modifier(RestingSpot(wanted: wanted)) }

    /// When the page comes back from under another one, [ask] puts focus back until it [has] it.
    func focusReturns(_ has: @escaping () -> Bool, _ ask: @escaping () -> Void) -> some View { modifier(FocusReturns(has: has, ask: ask)) }

    /// While [closed] nothing in it takes focus; [returning], focus is on its way back to where it was.
    func closedToFocus(_ closed: Bool, returning: Bool) -> some View { modifier(ClosedToFocus(closed: closed, returning: returning)) }

    /// For what lies under other pages: passes on whether it is covered and how often it has come back.
    func beneath(_ covered: Bool) -> some View { modifier(Beneath(covered: covered)) }
}

/// Closed to focus for a while without being covered; open again on the way back into it, it is told to put focus back.
private struct ClosedToFocus: ViewModifier {
    let closed: Bool
    let returning: Bool
    @Environment(\.pageReturns) private var outer
    @State private var own = 0

    func body(content: Content) -> some View {
        content
            .environment(\.pageReturns, outer + own)
            .disabled(closed)
            .onChange(of: returning) { _, now in if now { own += 1 } }
    }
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
    /// It can be seen: until then it is drawn only, and takes no focus and no keys.
    @State private var come: Bool
    @State private var hidden = false

    init(covered: Bool, fadeIn: Bool = true, hideAtOnce: Bool = false, @ViewBuilder content: @escaping () -> Content) {
        self.covered = covered
        self.fadeIn = fadeIn
        self.hideAtOnce = hideAtOnce
        self.content = content
        // Opened under the picture of the screen left, it is there whole; the picture fades into it.
        let fades = fadeIn && !ScreenLeave.shared.running && !Soft.still()
        _strength = State(initialValue: fades ? barelyThere : 1)
        _come = State(initialValue: !fades)
    }

    var body: some View {
        content()
            .beneath(covered || !come)
            .fadedWhole(covered && hidden ? 0 : strength)
            .task {
                guard strength < 1 else { return }
                await Frames.settle()
                come = true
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
    /// The page that takes keys and focus: the one left keeps them until the new one can be seen.
    private(set) var holder: Page
    private var light: [Page: Double]
    @ObservationIgnored private var wanted: Page
    @ObservationIgnored private var run: Task<Void, Never>?

    /// The longest a page that covers the tabs is waited for until frames come on time.
    private static var buildWait: Duration { .milliseconds(450) }

    init(_ first: Page) {
        pages = [first]
        light = [first: 1]
        holder = first
        wanted = first
    }

    /// The page shown, or on its way in.
    var front: Page { wanted }

    /// How strongly [page] is drawn. The one under a page on its way in stays whole until that one covers it.
    func strength(_ page: Page) -> Double { light[page] ?? 0 }

    /**
     * Shows [page]: built and drawn unseen over the one shown, then faded in over it. Going back to a page that is still under
     * another takes the one over it away again, from where its fade stands. [slowly] waits longer for a page with much to build.
     */
    func show(_ page: Page, slowly: Bool, atOnce plain: Bool) {
        guard page != wanted else { return }
        wanted = page
        run?.cancel()
        if plain {
            atOnce {
                pages = [page]
                light = [page: 1]
                holder = page
            }
            warming = false
            return
        }
        run = Task { await change(to: page, slowly) }
    }

    private func change(to page: Page, _ slowly: Bool) async {
        if let at = pages.firstIndex(of: page) {
            warming = false
            let over = Array(pages[(at + 1)...])
            holder = page
            await moving(Soft.steady(railMotion)) {
                light[page] = 1
                for each in over { light[each] = 0 }
            }
        } else {
            atOnce {
                light[page] = barelyThere
                pages.append(page)
            }
            warming = true
            if slowly { _ = await withTimeout(Self.buildWait) { await Frames.settle(calm: 4, most: 40) } } else { await Frames.settle() }
            if Task.isCancelled { return }
            warming = false
            holder = page
            await moving(Soft.steady(railMotion)) { light[page] = 1 }
        }
        if Task.isCancelled { return }
        atOnce {
            pages = [page]
            light = [page: 1]
        }
    }
}
