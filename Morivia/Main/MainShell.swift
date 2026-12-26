import SwiftUI

/// The main app: a profile's first-time pages, or a fixed icon rail on the left that unfolds with names when it has focus and
/// the pages beside it.
struct MainShell: View {
    @Environment(AppModel.self) private var app
    @Environment(\.moriviaSurfaces) private var surfaces

    /// What fills the app: a profile's first-time pages (385) or the app itself.
    private enum Stage { case numbers, setup, pages }

    /// The stage that showed when the app was left: it stays as it is while it fades out, also when the profile it was for has
    /// gone (397).
    @State private var left: Stage?

    /// The profile in use has first-time pages to show: its numbers (with an account), then Essential or Advanced, then the Home
    /// layout (395).
    private var now: Stage {
        guard (app.experience.mode == nil || app.experience.askOnce) && app.playing == nil else { return .pages }
        return app.showsNumbers ? .numbers : .setup
    }

    var body: some View {
        let stage: Stage = app.screen == .main ? now : left ?? now
        ZStack {
            surfaces.background.ignoresSafeArea()
            if stage == .pages {
                MainPages(opens: app.mainTab)
            } else {
                SteadyCrossfade(stage) { one in
                    if one == .numbers { ProfileNumbers() } else { ExperienceSetup() }
                }
            }
            ScreenLeaveOverlay()
            // In the player the bottom holds the controls, so messages show at the top there.
            Notice()
                .padding(app.playing == nil ? .bottom : .top, dp(36))
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: app.playing == nil ? .bottom : .top)
        }
        .onChange(of: stage, initial: true) { _, now in if app.screen == .main { left = now } }
    }
}

/// One page beside the side menu: a tab, or a page of its own over the tabs (a catalog's "See all", a collection, all of
/// Continue Watching).
private struct BesidePage: Hashable {
    let id: String
    var tab: MainTab? = nil
    var row: HomeRow? = nil

    static func of(_ tab: MainTab) -> BesidePage { BesidePage(id: tab.rawValue, tab: tab) }
    static func of(_ row: HomeRow) -> BesidePage { BesidePage(id: "see_all/" + row.id, row: row) }
    static let watching = BesidePage(id: "continue_all")

    static func == (a: BesidePage, b: BesidePage) -> Bool { a.id == b.id }
    func hash(into hasher: inout Hasher) { hasher.combine(id) }
}

/// The side menu, the pages beside it and what covers them.
private struct MainPages: View {
    @Environment(AppModel.self) private var app
    @Environment(\.moriviaSurfaces) private var surfaces
    @FocusState private var railFocus: RailSpot?
    /// How the menu is drawn: open or folded. It folds just after focus has left it, and while a new tab is still drawn
    /// unseen it stays open and still, so no step of the fold is lost.
    @State private var unfolded = false
    @State private var askExit = false
    /// Every tab once opened stays built, hidden, so coming back to it keeps its place and costs nothing.
    @State private var kept: [MainTab] = []
    @State private var change: PageChange<BesidePage>
    /// Just after a page closed over this one, focus belongs to the page and never falls to the menu.
    @State private var railShut = false
    /// A page picked in the menu can be seen and takes focus from it.
    @State private var picked = false
    /// The viewer went into the menu, with the remote or with Back. Focus that fell there by itself, as while the page has
    /// nothing to give it, leaves the menu folded and the page open to take it.
    @State private var entered = false
    /// How many times the page has been told to take focus back from beside it, and when it last was for focus that fell.
    @State private var returns = 0
    @State private var fell: Int64 = 0

    init(opens tab: MainTab) { _change = State(initialValue: PageChange(.of(tab))) }

    static let railWidth = dp(72)
    static let railOpenWidth = dp(196)
    /// How far the menu's icons stand to the right, so their gap to the screen's edge and to the page is the same.
    static let railShift = dp(24)
    /// The closed rail is a little wider when it names its icons, so the names fit under them.
    static let railLabelledWidth = dp(92)
    private static let railShutFor: Duration = .milliseconds(400)
    /// How long the page has for taking back focus that fell to the menu, and the least time between two such tries.
    private static let backFor: Duration = .milliseconds(1100)
    private static let backEvery: Int64 = 3000

    private var inMenu: Bool { railFocus != nil && railFocus != .beside }
    private var railOpen: Bool { inMenu && entered }
    /// Past the open menu: where Right from it leads.
    private static let besideMenu = railOpenWidth + railShift
    private var pageStart: CGFloat { app.settings.sidebarNames ? Self.railOpenWidth : Self.closedWidth(app.settings) }
    /// With Live TV switched off its tab is gone, and Home shows in its place.
    private var tab: MainTab { app.mainTab == .live && !app.settings.liveTv ? .home : app.mainTab }

    static func closedWidth(_ settings: ProfileSettings) -> CGFloat { settings.railLabels ? railLabelledWidth : railWidth }

    /// The page beside the menu that should show.
    private var wanted: BesidePage {
        if let row = app.seeAll { return .of(row) }
        return app.continueAll ? .watching : .of(tab)
    }

    /// A title's page or a person's or company's page covers the pages and the menu.
    private var titleOpen: Bool { app.detail.item != nil || app.trail.entity != nil }
    private var sourcesOpen: Bool { app.streams.request != nil }
    private var playing: Bool { app.playing != nil }
    private var covered: Bool { titleOpen || sourcesOpen || playing || app.trailer != nil }

    var body: some View {
        ZStack(alignment: .leading) {
            // Each screen stays built under the one that covers it, so Back finds it already there, as it was.
            CoverLayer(covered: covered, fadeIn: false, hideAtOnce: playing) { beside }

            // A title's page covers the whole screen; the page under it keeps its place for when Back returns.
            if titleOpen {
                CoverLayer(covered: sourcesOpen || playing || app.trailer != nil, hideAtOnce: playing) {
                    if app.detail.item != nil { DetailScreen() } else if let page = app.trail.entity { EntityScreen(page: page) }
                }
                .id(app.trail.visit)
            }
            // The source list covers the title's page; the player covers everything.
            if sourcesOpen {
                CoverLayer(covered: playing || app.trailer != nil, hideAtOnce: playing) { StreamsScreen() }
            }
            if let playing = app.playing {
                PlayerScreen(request: playing)
                    .id(playing.stream.id)
                    .disabled(app.trailer != nil)
            }

            // A trailer plays over whatever page opened it; Back returns to that page as it was.
            if let trailer = app.trailer {
                TrailerScreen(id: trailer)
                    .id(trailer)
                    .transition(.opacity)
            }

            PartyHost()
        }
        .animation(.easeInOut(duration: 0.26), value: app.trailer)
        .onExitCommand(perform: covered ? nil : back)
        .overDialog(app.entryMenu) { EntryMenu(entry: $0) }
        .overDialog(app.titleMenu) { TitleMenu(item: $0) }
        .overDialog(when: askExit) { ExitDialog(onExit: leaveApp, onDismiss: { askExit = false }) }
        // Moving around the app is a moment to look for ratings and library changes made on other devices.
        .task(id: "\(tab)|\(app.detail.item?.id ?? "")") {
            app.sync.nudgeLibrary()
            app.refreshRatings()
        }
    }

    /// The pages beside the menu, the veil over them and the menu.
    private var beside: some View {
        ZStack(alignment: .leading) {
            ZStack {
                ForEach(built, id: \.self) { page in
                    BesideContent(page: page)
                        .beneath(page != change.holder)
                        .background(surfaces.background.ignoresSafeArea())
                        .fadedWhole(change.pages.contains(page) ? change.strength(page) : 0)
                        .zIndex(Double(change.pages.firstIndex(of: page) ?? -1))
                }
            }
            // With the menu open nothing on the pages takes focus, so Up and Down never find a card that lies under the menu.
            .closedToFocus(railOpen && !picked, returns: returns)
            .focusSection()
            .padding(.leading, pageStart)

            // With the menu open the page fades out behind it, so the names read cleanly.
            startToEnd([
                .init(color: .black.opacity(0.97), location: 0),
                .init(color: .black.opacity(0.92), location: 0.45),
                .init(color: .clear, location: 1),
            ])
            .frame(width: dp(440))
            .ignoresSafeArea()
            .opacity(unfolded ? 1 : 0)
            .animation(Soft.motion(), value: unfolded)
            .allowsHitTesting(false)

            // Right from any item comes here, and focus goes on to where it was on the page.
            Color.clear
                .contentShape(Rectangle())
                .frame(width: dp(40))
                .focusable(railFocus != nil)
                .focused($railFocus, equals: .beside)
                .accessibilityHidden(true)
                .padding(.leading, Self.besideMenu)
                .ignoresSafeArea()

            Rail(current: tab, open: railOpen, unfolded: unfolded, focus: $railFocus, onSelect: select)
                .disabled(railShut)
        }
        .onAppear {
            keep(wanted)
            change.show(wanted, slowly: false, atOnce: true)
        }
        .onChange(of: wanted) { _, now in
            keep(now)
            // Pages with much to build (See all, a collection, all of Continue Watching) are waited for a little longer.
            change.show(now, slowly: now.tab == nil || change.front.tab == nil, atOnce: Soft.still() || RootFade.shared.fading)
        }
        // One page giving way to the next hands focus on by itself; the menu is not to catch it on the way.
        .onChange(of: change.holder) { _, _ in
            if railOpen { picked = true } else { Task { await shutRail() } }
        }
        .onChange(of: railFocus) { _, now in
            switch now {
            case nil, .beside:
                picked = false
                // "Exit Morivia?" gives focus back to the menu it was opened from.
                if !askExit { entered = false }
                if now == .beside {
                    returns += 1
                    Task { await shutRail() }
                }
            case let spot?: Task { await came(to: spot) }
            }
        }
        .onChange(of: FocusMoves.shared.stuckLeft) { _, _ in if inMenu { entered = true } }
        .task(id: askExit) {
            guard !askExit, (try? await Task.sleep(for: Self.backFor)) != nil else { return }
            if railFocus == nil { entered = false }
        }
        .onChange(of: covered) { was, now in if was && !now { Task { await shutRail() } } }
        .task(id: railOpen) {
            if !railOpen {
                await Frames.next(2)
                await until { !change.warming }
            }
            if !Task.isCancelled { unfolded = railOpen }
        }
    }

    /// Every page that is built: the tabs that have been opened, and what is on its way in or out.
    private var built: [BesidePage] {
        let tabs = kept.map { BesidePage.of($0) }
        return tabs + change.pages.filter { !tabs.contains($0) }
    }

    /// Live TV is never kept: its pictures play, so it is built only while it is shown.
    private func keep(_ page: BesidePage) {
        if let tab = page.tab, tab != .live, !kept.contains(tab) { kept.append(tab) }
    }

    /// Focus came to [spot] in the menu: by hand it opens the menu, and a page still on its way no longer takes it from there.
    /// Fallen there by itself it goes back to the page; what the page can't take rests on the open tab.
    private func came(to spot: RailSpot) async {
        await Frames.next(2)
        guard railFocus == spot else { return }
        if FocusMoves.shared.byHand {
            if entered { picked = false }
            entered = true
            return
        }
        guard !entered else { return }
        if Uptime.ms - fell > Self.backEvery {
            fell = Uptime.ms
            returns += 1
            try? await Task.sleep(for: Self.backFor)
        }
        guard inMenu, !entered, railFocus != .tab(tab) else { return }
        await takeFocus({ entered || railFocus != spot }, { railFocus = .tab(tab) })
    }

    private func shutRail() async {
        railShut = true
        try? await Task.sleep(for: Self.railShutFor)
        railShut = false
    }

    /**
     * Back on a page of its own goes to the page it came from, wherever focus is. Back inside a tab other than Home opens the
     * side menu on it, so the menu shows where you are; Back in the menu then goes to Home, and Back on Home asks before the
     * app closes.
     */
    private func back() {
        if let row = app.seeAll {
            app.seeAll = row.parent
        } else if app.continueAll {
            app.continueAll = false
        } else if tab == .search, app.search.allShown != nil {
            ScreenLeave.shared.crossSteadily { app.search.showAll = nil }
        } else if tab == .home {
            askExit = true
        } else if !railOpen {
            entered = true
            railFocus = .tab(tab)
        } else {
            app.mainTab = .home
        }
    }

    private func select(_ next: MainTab) {
        guard next != app.mainTab || app.seeAll != nil || app.continueAll else { return }
        app.seeAll = nil
        app.continueAll = false
        app.mainTab = next
    }

    /// Closes Morivia: it goes to the Apple TV's home screen as Menu would. With "Close app fully" on it ends there a moment
    /// later, once the last writes and the account sync on leaving have had their time, unless it was opened again meanwhile.
    private func leaveApp() {
        askExit = false
        app.leftByExit = true
        let hold: UIBackgroundTaskIdentifier? = AppPrefs.closeFully ? UIApplication.shared.beginBackgroundTask(expirationHandler: nil) : nil
        UIControl().sendAction(#selector(URLSessionTask.suspend), to: UIApplication.shared, for: nil)
        guard let hold else { return }
        Task { @MainActor in
            try? await Task.sleep(for: Self.closeFullyAfter)
            if UIApplication.shared.applicationState == .background { exit(0) }
            UIApplication.shared.endBackgroundTask(hold)
        }
    }

    private static let closeFullyAfter: Duration = .seconds(3)
}

/// What a page beside the menu holds.
private struct BesideContent: View {
    let page: BesidePage

    var body: some View {
        if let row = page.row {
            if row.collectionId != nil { CollectionScreen(row: row) } else { SeeAllScreen(row: row) }
        } else if let tab = page.tab {
            switch tab {
            case .home: HomeScreen()
            case .search: SearchScreen()
            case .discover: DiscoverScreen()
            case .movies: BrowseScreen(type: "movie", title: L(tab.labelKey))
            case .series: BrowseScreen(type: "series", title: L(tab.labelKey))
            case .live: LiveScreen()
            case .library: LibraryScreen()
            case .settings: SettingsScreen()
            }
        } else {
            ContinueAllScreen()
        }
    }
}

// MARK: - Side menu

/// Where focus can be in the side menu.
private enum RailSpot: Hashable {
    case profile
    case tab(MainTab)
    /// Past the first and the last thing in the menu: focus that comes here goes straight back, so Up and Down end in the menu.
    case above, below
    /// Beside the menu, on the way back into the page.
    case beside

    var tab: MainTab? { if case .tab(let one) = self { return one } else { return nil } }
}

private struct Rail: View {
    let current: MainTab
    /// The viewer is in the menu.
    let open: Bool
    /// The menu is drawn unfolded.
    let unfolded: Bool
    let focus: FocusState<RailSpot?>.Binding
    let onSelect: (MainTab) -> Void
    @Environment(AppModel.self) private var app
    /// Up from the first item to the profile picture: the light fades where it was instead of sliding to the open page.
    @State private var lastLit: MainTab?

    /// The room above the profile picture; below it the name's place and the icons' own room make up the same again.
    private static let gap = dp(36), gapLabelled = dp(27), gapPlain = dp(25)

    private var labelled: Bool { app.settings.railLabels }
    private var pinned: Bool { app.settings.sidebarNames }
    private var named: Bool { unfolded || pinned }
    private var closedWidth: CGFloat { MainPages.closedWidth(app.settings) }
    private var tabs: [MainTab] { MainTab.allCases.filter { $0 != .live || app.settings.liveTv } }
    private var lit: MainTab? { open ? (focus.wrappedValue == .below ? tabs.last : focus.wrappedValue?.tab) : nil }

    var body: some View {
        let width = named ? MainPages.railOpenWidth : closedWidth
        VStack(alignment: .leading, spacing: 0) {
            stop(.above).frame(height: Self.gap)
            if let profile = app.profiles.active { profilePart(profile) }
            // Measured to what can be seen: from the name under the picture (or the picture itself) to the Home icon it is as
            // far as from the top of the screen to the picture.
            Spacer().frame(height: labelled ? Self.gapLabelled : Self.gapPlain)
            items
            stop(.below).frame(maxHeight: .infinity)
        }
        .frame(width: width - dp(24))
        .padding(.leading, dp(12) + MainPages.railShift)
        .padding(.bottom, dp(20))
        .frame(width: width, alignment: .leading)
        .frame(maxHeight: .infinity, alignment: .top)
        .background {
            // The closed menu's shade fades as the page's dark veil comes in.
            startToEnd([.init(color: .black.opacity(0.35), location: 0), .init(color: .clear, location: 1)])
                .opacity(unfolded ? 0 : 1)
        }
        .focusSection()
        // Entering the menu always lands on the tab that is open.
        .defaultFocus(focus, .tab(current), priority: .userInitiated)
        .animation(Soft.motion(), value: named)
        .animation(Soft.motion(), value: unfolded)
        .ignoresSafeArea()
        .onChange(of: open) { _, now in
            if now && focus.wrappedValue != .tab(current) { focus.wrappedValue = .tab(current) }
            if !now { lastLit = nil }
        }
        .onChange(of: lit) { _, now in if let now { lastLit = now } }
        .onChange(of: focus.wrappedValue) { was, now in
            if let back = turned(was, now) { Task { await takeFocus({ focus.wrappedValue != now }, { focus.wrappedValue = back }) } }
        }
    }

    /// One end of the menu, there for focus only while the menu is open.
    private func stop(_ end: RailSpot) -> some View {
        Color.clear.contentShape(Rectangle()).focusable(open).focused(focus, equals: end).accessibilityHidden(true)
    }

    /// Where focus that went from [was] to [now] belongs instead; nil when it is right where it is. The picture is only ever
    /// reached from the first item: focus that falls to it from elsewhere, as when a page is still on its way in, goes back.
    private func turned(_ was: RailSpot?, _ now: RailSpot?) -> RailSpot? {
        switch now {
        case .above: app.profiles.active != nil ? .profile : tabs.first.map(RailSpot.tab)
        case .below: tabs.last.map(RailSpot.tab)
        case .profile: if case .tab(let one) = was, one != tabs.first { .tab(one) } else { nil }
        default: nil
        }
    }

    // The profile's picture and name follow focus, not how the menu is drawn.
    @ViewBuilder
    private func profilePart(_ profile: Profile) -> some View {
        let beside = open || pinned
        // The picture can be chosen: OK opens "Who's watching" to change profile. In focus it lights up as the tabs below it do.
        FocusButton(action: {
            // Back on Who's watching comes back here, into the app, as from Settings > Switch profile (378).
            app.whoFromSettings = true
            app.screen = .whoIsWatching
        }) { has in
            let focused = open && (has || focus.wrappedValue == .above)
            HStack(spacing: 0) {
                ProfileAvatar(profile, size: dp(40)).frame(width: dp(44), height: dp(44))
                if beside {
                    Text(ownDirection(profile.name))
                        .font(MoriviaText.rowTitle)
                        .foregroundStyle(focused ? MoriviaColors.inkDark : .white)
                        .lineLimit(1)
                        .padding(.leading, dp(12))
                        .transition(.opacity)
                }
            }
            .padding(.leading, beside ? dp(2) : (closedWidth - dp(24) - dp(44)) / 2)
            .frame(maxWidth: .infinity, minHeight: dp(48), maxHeight: dp(48), alignment: .leading)
            .background(Capsule().fill(Color.white.opacity(focused ? 1 : 0)))
            .clipShape(Capsule())
            .animation(Soft.motion(), value: beside)
        }
        .focused(focus, equals: .profile)
        if labelled {
            // Closed with names under the icons, the profile's name sits under its picture the same way. The space stays when the
            // menu opens, so nothing below moves.
            Text(ownDirection(profile.name))
                .font(MoriviaText.inter(10.5))
                .fitText(8, of: 10.5)
                .foregroundStyle(.white)
                .frame(width: closedWidth - dp(24), height: dp(16))
                .opacity(beside ? 0 : 1)
                .animation(Soft.motion(), value: beside)
        }
    }

    private var items: some View {
        let shown = tabs
        let high = RailItem.height(labelled), space = labelled ? dp(2) : dp(6)
        // One light for the whole menu: it slides from item to item, so moving never shows two half-lit items.
        let at = shown.firstIndex(of: lit ?? (open ? lastLit : nil) ?? current) ?? 0
        return VStack(spacing: space) {
            ForEach(shown, id: \.self) { t in
                RailItem(tab: t, selected: t == current, lit: t == lit, open: named, labelled: labelled) { onSelect(t) }
                    .focused(focus, equals: .tab(t))
            }
        }
        .background(alignment: .top) {
            RoundedRectangle(cornerRadius: labelled ? (named ? dp(24) : dp(16)) : dp(22))
                .fill(Color.white)
                .frame(height: high)
                .padding(.top, CGFloat(at) * (high + space))
                .opacity(lit != nil || (unfolded && !open) ? 1 : 0)
                .animation(Soft.motion(), value: at)
                .animation(Soft.motion(), value: lit == nil)
        }
    }
}

private struct RailItem: View {
    let tab: MainTab
    let selected: Bool
    /// The menu's light is on it.
    let lit: Bool
    let open: Bool
    let labelled: Bool
    let onClick: () -> Void
    @Environment(\.moriviaTheme) private var theme

    /// One size for the icons in every state: closed or open, with or without names.
    private static let icon = dp(22)
    private static let small = 10.5
    private static let smallHeight = MoriviaFonts.uiFont(MoriviaFonts.inter, size: dp(small), weight: 400).lineHeight
    private static let closedWidth = MainPages.railLabelledWidth - dp(24)

    /// The same height open and closed, so nothing moves up or down as the menu unfolds.
    static func height(_ labelled: Bool) -> CGFloat { labelled ? dp(46) : dp(44) }

    var body: some View {
        let high = Self.height(labelled)
        let name = L(tab.labelKey)
        FocusButton(action: onClick) { _ in
            // The light itself is the menu's one pill, which slides behind the items.
            let iconInk: Color = lit ? MoriviaColors.inkDark : (selected ? theme.accent : MoriviaColors.textSecondary)
            let textInk: Color = lit ? MoriviaColors.inkDark : (selected ? .white : MoriviaColors.textSecondary)
            // Closed with names the icon stands above its name, open beside it, and glides between the two.
            let above = labelled && !open
            let iconTop = above ? (high - Self.icon - dp(3) - Self.smallHeight) / 2 : (high - Self.icon) / 2
            let iconStart = above ? (Self.closedWidth - Self.icon) / 2 : dp(12)
            ZStack(alignment: .topLeading) {
                if labelled {
                    // Shrunk to fit, so no language is cut off.
                    Text(name)
                        .font(MoriviaText.inter(Self.small))
                        .fitText(8, of: Self.small)
                        .foregroundStyle(textInk)
                        .frame(width: Self.closedWidth - dp(8), height: Self.smallHeight)
                        .padding(.leading, dp(4))
                        .padding(.top, (high - Self.icon - dp(3) - Self.smallHeight) / 2 + Self.icon + dp(3))
                        .opacity(above ? 1 : 0)
                }
                Text(name)
                    .font(MoriviaText.body)
                    .foregroundStyle(textInk)
                    .lineLimit(1)
                    .fixedSize()
                    .frame(height: high)
                    .padding(.leading, dp(12) + Self.icon + dp(14))
                    .opacity(open ? 1 : 0)
                MoriviaIcon(tab.glyph, size: Self.icon)
                    .foregroundStyle(iconInk)
                    .padding(.leading, iconStart)
                    .padding(.top, iconTop)
            }
            .animation(Soft.motion(), value: lit)
            // Never wider than the menu, however long the name: the icons then stand in one line.
            .frame(minWidth: 0, maxWidth: .infinity, minHeight: high, maxHeight: high, alignment: .topLeading)
            // A name wider than the menu so far is cut at the item's edge while the menu unfolds.
            .clipped()
            .contentShape(Rectangle())
            .accessibilityElement()
            .accessibilityLabel(name)
        }
    }
}

// MARK: - Exit

/// "Exit Morivia?" with Exit and Cancel; focus starts on Cancel so a second Back press never closes by mistake.
struct ExitDialog: View {
    let onExit: () -> Void
    let onDismiss: () -> Void
    @FocusState private var stay: Bool

    var body: some View {
        MoriviaDialog(spacing: dp(22), onDismiss: onDismiss) {
            Text(L("exit_title")).font(MoriviaText.title).foregroundStyle(.white)
            HStack(spacing: dp(12)) {
                CapsuleButton(L("exit_confirm"), primary: true, action: onExit)
                CapsuleButton(L("pin_cancel"), action: onDismiss).focused($stay)
            }
        }
        .onAppear { stay = true }
    }
}
