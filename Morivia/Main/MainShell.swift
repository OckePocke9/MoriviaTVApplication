import SwiftUI

/// The main app: a profile's first-time pages, or a fixed icon rail on the left that unfolds with names when it has focus and
/// the pages beside it.
struct MainShell: View {
    @Environment(AppModel.self) private var app
    @Environment(\.moriviaSurfaces) private var surfaces

    /// The profile in use has first-time pages to show (385): its numbers (with an account), then Essential or Advanced, then
    /// the Home layout (395).
    private var firstTime: Bool { (app.experience.mode == nil || app.experience.askOnce) && app.playing == nil }

    var body: some View {
        ZStack {
            surfaces.background.ignoresSafeArea()
            if firstTime {
                SteadyCrossfade(app.showsNumbers) { numbers in
                    if numbers { ProfileNumbers() } else { ExperienceSetup() }
                }
            } else {
                MainPages()
            }
            ScreenLeaveOverlay()
            // In the player the bottom holds the controls, so messages show at the top there.
            Notice()
                .padding(app.playing == nil ? .bottom : .top, dp(36))
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: app.playing == nil ? .bottom : .top)
        }
    }
}

/// The side menu, the pages beside it and what covers them.
private struct MainPages: View {
    @Environment(AppModel.self) private var app
    @Environment(\.moriviaSurfaces) private var surfaces
    @FocusState private var railFocus: MainTab?
    @State private var askExit = false
    /// Every tab once opened stays built, hidden, so coming back to it keeps its place and costs nothing.
    @State private var kept: [MainTab] = []
    @State private var pageShown = 1.0

    static let railWidth = dp(72)
    static let railOpenWidth = dp(196)
    /// The closed rail is a little wider when it names its icons, so the names fit under them.
    static let railLabelledWidth = dp(92)

    private var railOpen: Bool { railFocus != nil }
    private var closedWidth: CGFloat { app.settings.railLabels ? Self.railLabelledWidth : Self.railWidth }
    /// With Live TV switched off its tab is gone, and Home shows in its place.
    private var tab: MainTab { app.mainTab == .live && !app.settings.liveTv ? .home : app.mainTab }

    /// A title's page or a person's or company's page covers the pages and the rail.
    private var covered: Bool { app.detail.item != nil || app.trail.entity != nil }
    /// "See all" or a collection's page shows in place of the page it came from.
    private var overPage: Bool { app.seeAll != nil || app.collections.page != nil }

    var body: some View {
        ZStack(alignment: .leading) {
            // The pages, each kept as it was while another one shows.
            ZStack {
                ForEach(kept, id: \.self) { each in
                    MainPage(tab: each)
                        .opacity(!overPage && each == tab ? 1 : 0)
                        .allowsHitTesting(!overPage && each == tab)
                        .disabled(overPage || each != tab)
                }
                // Live TV is never kept: it is built again each time it shows, so the guide is fresh.
                if tab == .live && !overPage {
                    MainPage(tab: .live)
                }
                if let page = app.collections.page {
                    CollectionScreen(page: page)
                        .background(surfaces.background)
                        .disabled(app.seeAll != nil)
                        .opacity(app.seeAll != nil ? 0 : 1)
                }
                if let row = app.seeAll {
                    SeeAllScreen(row: row)
                        .id(row.id)
                }
            }
            .opacity(pageShown)
            .padding(.leading, app.settings.sidebarNames ? Self.railOpenWidth : closedWidth)
            .focusSection()
            // Under a title's page nothing here takes focus.
            .disabled(covered || app.trailer != nil)

            // With the rail open the page fades out behind it, so the names read cleanly.
            LinearGradient(stops: [
                .init(color: .black.opacity(0.97), location: 0),
                .init(color: .black.opacity(0.92), location: 0.45),
                .init(color: .clear, location: 1),
            ], startPoint: .leading, endPoint: .trailing)
            .frame(width: dp(440))
            .ignoresSafeArea()
            .opacity(railOpen ? 1 : 0)
            .allowsHitTesting(false)

            Rail(current: tab, open: railOpen || app.settings.sidebarNames, focus: $railFocus) { select($0) }
                .disabled(covered || app.trailer != nil)
                .opacity(covered ? 0 : 1)

            // A title's page covers the whole screen; the page under it keeps its place for when Back returns.
            if app.detail.item != nil {
                DetailScreen()
                    .id(app.detail.visit)
                    .disabled(app.streams.request != nil || app.playing != nil || app.trailer != nil)
                    .opacity(app.streams.request != nil ? 0 : 1)
                    .transition(.opacity)
            } else if let page = app.trail.entity {
                EntityScreen(page: page)
                    .id(app.trail.visit)
                    .disabled(app.trailer != nil)
                    .transition(.opacity)
            }
            // The source list covers the title's page; the player covers everything.
            if app.streams.request != nil {
                StreamsScreen()
                    .disabled(app.playing != nil || app.trailer != nil)
                    .transition(.opacity)
            }
            if let playing = app.playing {
                PlayerScreen(request: playing)
                    .id(playing.stream.id)
                    .disabled(app.trailer != nil)
                    .transition(.opacity)
            }

            // A trailer plays over whatever page opened it; Back returns to that page as it was.
            if let trailer = app.trailer {
                TrailerScreen(id: trailer)
                    .id(trailer)
                    .transition(.opacity)
            }

            if let entry = app.entryMenu {
                EntryMenu(entry: entry)
            }
            if let item = app.titleMenu {
                TitleMenu(item: item)
            }

            PartyHost()
            if askExit {
                ExitDialog(onExit: leaveApp, onDismiss: { askExit = false })
            }
        }
        .animation(.easeOut(duration: railMotion), value: railOpen)
        .onExitCommand(perform: askExit || covered || overPage || app.trailer != nil ? nil : back)
        .animation(.easeInOut(duration: 0.26), value: app.detail.visit)
        .animation(.easeInOut(duration: 0.26), value: app.trail.visit)
        // Ratings given on another device are brought in as pages change.
        .task(id: "\(tab)|\(app.detail.item?.id ?? "")") { app.refreshRatings() }
        .animation(.easeInOut(duration: 0.26), value: app.streams.request)
        .animation(.easeInOut(duration: 0.26), value: app.playing)
        .animation(.easeInOut(duration: 0.26), value: app.trailer)
        .onAppear { if !kept.contains(tab) && tab != .live { kept.append(tab) } }
        .onChange(of: tab) { _, now in if !kept.contains(now) && now != .live { kept.append(now) } }
        .onChange(of: railOpen) { _, open in
            // Entering the rail always lands on the tab that is open.
            if open && railFocus != tab { railFocus = tab }
        }
    }

    /// Back inside a page other than Home opens the side menu on that page, so the menu shows where you are. Back in
    /// the menu then goes to Home, and Back on Home asks before the app closes.
    private func back() {
        if tab == .home {
            askExit = true
        } else if !railOpen {
            railFocus = tab
        } else {
            select(.home)
            railFocus = .home
        }
    }

    /// A change from the side menu: the page left fades away first, then the new page comes in.
    private func select(_ next: MainTab) {
        guard next != app.mainTab else { return }
        app.seeAll = nil
        app.collections.page = nil
        withAnimation(.easeIn(duration: 0.12)) { pageShown = 0 }
        Task {
            try? await Task.sleep(for: .milliseconds(120))
            app.mainTab = next
            withAnimation(.easeOut(duration: 0.22)) { pageShown = 1 }
        }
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

// MARK: - Rail

private struct Rail: View {
    let current: MainTab
    let open: Bool
    var focus: FocusState<MainTab?>.Binding
    let onSelect: (MainTab) -> Void
    @Environment(AppModel.self) private var app
    @FocusState private var avatarFocused: Bool

    var body: some View {
        let labelled = app.settings.railLabels
        let width = open ? MainPages.railOpenWidth : (labelled ? MainPages.railLabelledWidth : MainPages.railWidth)
        VStack(alignment: .leading, spacing: 0) {
            if let profile = app.profiles.active {
                // The picture can be chosen: OK opens "Who's watching" to change profile.
                FocusButton(action: {
                    // Back on Who's watching comes back here, into the app, as from Settings > Switch profile (378).
                    app.whoFromSettings = true
                    app.screen = .whoIsWatching
                }) { focused in
                    HStack(spacing: dp(12)) {
                        ProfileAvatar(profile, size: dp(40))
                            .frame(width: dp(44), height: dp(44))
                        if open {
                            Text(profile.name)
                                .font(MoriviaText.rowTitle)
                                .foregroundStyle(focused ? MoriviaColors.inkDark : .white)
                                .lineLimit(1)
                                .transition(.opacity)
                        }
                    }
                    .padding(.leading, open ? dp(2) : (width - dp(24) - dp(44)) / 2)
                    .frame(maxWidth: .infinity, minHeight: dp(48), alignment: .leading)
                    .background(Capsule().fill(Color.white.opacity(focused ? 1 : 0)))
                    .animation(.easeOut(duration: railMotion), value: focused)
                }
                .focused($avatarFocused)
                if labelled {
                    // Closed with names under the icons, the profile's name sits under its picture the same way.
                    Text(profile.name)
                        .font(MoriviaFonts.font(MoriviaFonts.inter, size: dp(10.5), weight: 400))
                        .minimumScaleFactor(0.75)
                        .foregroundStyle(.white)
                        .lineLimit(1)
                        .frame(width: width - dp(24), height: dp(16))
                        .opacity(open ? 0 : 1)
                }
            }
            Spacer().frame(height: labelled ? dp(27) : dp(25))
            VStack(spacing: labelled ? dp(2) : dp(6)) {
                ForEach(MainTab.allCases.filter { ($0 != .live || app.settings.liveTv) }, id: \.self) { t in
                    RailItem(tab: t, selected: t == current, open: open, labelled: labelled) { onSelect(t) }
                        .focused(focus, equals: t)
                }
            }
            Spacer(minLength: 0)
        }
        .padding(.horizontal, dp(12))
        .padding(.top, dp(36))
        .padding(.bottom, dp(20))
        .frame(width: width)
        .frame(maxHeight: .infinity, alignment: .top)
        .background(
            // The closed rail's shade fades as the page's dark veil comes in.
            LinearGradient(colors: [.black.opacity(0.35), .clear], startPoint: .leading, endPoint: .trailing)
                .opacity(open ? 0 : 1)
        )
        .focusSection()
        .animation(.easeOut(duration: railMotion), value: open)
        .ignoresSafeArea()
    }
}

private struct RailItem: View {
    let tab: MainTab
    let selected: Bool
    let open: Bool
    let labelled: Bool
    let onClick: () -> Void
    @Environment(\.moriviaTheme) private var theme

    var body: some View {
        FocusButton(action: onClick) { focused in
            let idleTint: Color = selected ? (theme.isLight ? .white : theme.accent) : MoriviaColors.textSecondary
            let idleText: Color = selected ? .white : MoriviaColors.textSecondary
            let tint = focused ? MoriviaColors.inkDark : idleTint
            let text = focused ? MoriviaColors.inkDark : idleText
            ZStack(alignment: .leading) {
                if labelled && !open {
                    // Closed: the name small under the icon, shrunk to fit so no language is cut off.
                    VStack(spacing: dp(3)) {
                        icon(tint)
                        Text(L(tab.labelKey))
                            .font(MoriviaFonts.font(MoriviaFonts.inter, size: dp(10.5), weight: 400))
                            .minimumScaleFactor(0.75)
                            .lineLimit(1)
                            .foregroundStyle(text)
                    }
                    .padding(.horizontal, dp(4))
                    .frame(width: MainPages.railLabelledWidth - dp(24))
                    .transition(.opacity)
                } else {
                    HStack(spacing: dp(14)) {
                        icon(tint)
                        if open {
                            Text(L(tab.labelKey))
                                .font(MoriviaText.body)
                                .foregroundStyle(text)
                                .lineLimit(1)
                                .fixedSize()
                                .transition(.opacity)
                        }
                    }
                    .padding(.horizontal, dp(12))
                    .transition(.opacity)
                }
            }
            .frame(maxWidth: .infinity, minHeight: labelled ? dp(46) : dp(44), maxHeight: labelled ? dp(46) : dp(44), alignment: .leading)
            .background(RoundedRectangle(cornerRadius: labelled && !open ? dp(16) : dp(22)).fill(Color.white.opacity(focused ? 1 : 0)))
            .clipped()
            .animation(.easeOut(duration: railMotion), value: focused)
            .accessibilityLabel(L(tab.labelKey))
        }
    }

    private func icon(_ tint: Color) -> some View {
        Image(systemName: tab.symbol)
            .font(.system(size: dp(18), weight: .medium))
            .foregroundStyle(tint)
            .frame(width: dp(22), height: dp(22))
    }
}

// MARK: - Pages

/// One page of the side menu. Home, Search, the title page and the rest arrive in the next build steps; until then
/// a page shows its name.
private struct MainPage: View {
    let tab: MainTab

    var body: some View {
        switch tab {
        case .home: HomeScreen()
        case .search: SearchScreen()
        case .discover: DiscoverScreen()
        case .movies: BrowseScreen(type: "movie", title: L(tab.labelKey))
        case .series: BrowseScreen(type: "series", title: L(tab.labelKey))
        case .library: LibraryScreen()
        case .settings: SettingsScreen()
        case .live: LiveScreen()
        default: placeholder
        }
    }

    private var placeholder: some View {
        VStack(alignment: .leading, spacing: dp(12)) {
            Text(L(tab.labelKey)).font(MoriviaText.title).foregroundStyle(.white)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .padding(.top, dp(36))
        .padding(.leading, dp(24))
        .focusable()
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
