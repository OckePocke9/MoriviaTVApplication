import SwiftUI

@main
struct MoriviaApp: App {
    @State private var app = AppModel()

    init() {
        // The loading screen's one deadline counts from the start of the app (388).
        LoadingDeadline.start()
        MoriviaFonts.warm()
    }

    var body: some Scene {
        WindowGroup {
            MoriviaRoot()
                .modifier(HomeScreenLinks())
                .environment(app)
        }
    }
}

/// One screen in the root: the one on show, or the one it fades from.
struct RootPage: Identifiable, Equatable {
    let id: Int
    let screen: Screen
    var leaving = false
}

extension Screen {
    /// Stands on the [SharedStage].
    var staged: Bool {
        switch self {
        case .loading, .whoIsWatching, .profileEditor: return true
        default: return false
        }
    }

    /// The stage's screens and Main: the changes among them are the root fade's own, never the sign-in pages'.
    var stageOrMain: Bool { staged || self == .main }
}

/**
 * The screen around everything: the page colour, the screen on show and the fades between screens.
 *
 * Into and out of the sign-in pages a picture of the screen left stays on top while the next one is built under it, and only
 * then fades away over it: the two cross, so nothing dark ever shows in between, and nothing that changes as the account is
 * left is seen on it. In every other change the old screen fades out, then the new one, built unseen meanwhile, fades in. Loading, Who's watching and the profile editor stand on one stage, drawn
 * once under them: the light and its colour carry on from one to the next instead of going dark in between.
 */
struct MoriviaRoot: View {
    @Environment(AppModel.self) private var app
    @State private var pages: [RootPage] = [RootPage(id: 0, screen: .loading)]
    /// How far the change from one screen to the next has come, and up to where the next one is drawn unseen.
    @State private var along = 1.0
    @State private var unseenTo = 0.0
    /// The picture of the screen left, over the next one, and how strongly it still shows.
    @State private var cover: UIView?
    @State private var coverLight = 0.0
    /// The picture's own way out, while it runs.
    @State private var uncovering: Task<Void, Never>?
    @State private var change: Task<Void, Never>?
    /// How strongly the shared stage is lit.
    @State private var stageLight = 1.0
    @State private var stageHeld: Task<Void, Never>?
    @Environment(\.scenePhase) private var scenePhase

    /// The least time the loading screen shows as the app opens.
    private static let loadingLeast: Int64 = 1200
    /// The screen left fades away over the next one in this long.
    private static let coverFade = 0.46
    /// So many frames on time in a row under the cover before it fades.
    private static let coverCalmFrames = 4
    /// One screen changes into another in this long, unless named below.
    private static let screenFade = 0.42
    /// The eased fade between Main and the stage (Settings to a profile, a profile to Home).
    private static let mainStageFade = 0.46
    /// The loading screen fades into Home in this long (380).
    private static let loadingOut = 0.4
    /// The shared stage fades as fast as the old page fades out: half of its fade.
    private static let stageFade = 0.21
    /// How long the stage's light holds when a page off the stage comes: the few unseen frames and the old page's fade.
    private static let stageHold = 0.28
    /// The longest the stage waits under Home for Home's big picture.
    private static let homePictureWait: Int64 = 2500
    /// The longest the stage page stays over a Home built unseen, waiting for Home's big picture.
    private static let homePictureReady: Int64 = 1200
    /// The longest the stage stays lit under Main while Main fades in.
    private static let mainInWait: Int64 = 2500
    /// Frames Home's big picture is drawn unseen before Home fades in.
    private static let pictureDrawnFrames = 2

    var body: some View {
        let theme = app.theme
        let surfaces = MoriviaSurfaces.of(blackBackground: app.settings.blackBackground, blackCards: app.settings.blackCards)
        let wanted = Self.wanted(app.screen)
        ZStack {
            surfaces.background.ignoresSafeArea()
            if stageLight > 0 {
                MoriviaGlow(theme: stageTheme).opacity(stageLight)
            }
            // A new app language redraws every page.
            ZStack {
                ForEach(pages) { page in
                    pageView(page)
                }
            }
            .id(app.language)
            .disabled(ShowcaseClock.shared.showing)
            if let cover {
                StillPicture(view: cover)
                    .id(ObjectIdentifier(cover))
                    .ignoresSafeArea()
                    .opacity(coverLight)
                    .allowsHitTesting(false)
                    .transition(.identity)
            }
            if app.screen == .main {
                ShowcaseHost()
            }
        }
        // Every page is laid out on the whole screen, as on Android: what must keep clear of its edges does so itself.
        .ignoresSafeArea()
        .background(ShowcaseInputWatch())
        .environment(\.moriviaTheme, theme)
        .environment(\.moriviaSurfaces, surfaces)
        .preferredColorScheme(.dark)
        // A page on its way out never closes the app: Back takes the change back (397).
        .onExitCommand(perform: backOnTheWay)
        .onChange(of: wanted) { _, now in
            change?.cancel()
            change = Task { await go(to: now) }
        }
        .onChange(of: TextAsk(app.settings), initial: true) { _, _ in takeText(pages.last?.screen ?? .loading) }
        .onAppear { GlowPictures.warm(app.profiles.profiles.map(\.theme)) }
        .task { await openApp() }
        // TRIAL ONLY, never on main: an add-on for the walk, so its pages have something to show.
        .task {
            guard let url = ProcessInfo.processInfo.environment["MORIVIA_TRIAL_ADDON"] else { return }
            await until { app.screen == .main && app.experience.mode != nil }
            if app.addons.addons.isEmpty { _ = try? await app.addons.install(url, byUser: true) }
            // The walk can open a tab by itself, so every page is seen whatever the menu does.
            if let name = ProcessInfo.processInfo.environment["MORIVIA_TRIAL_TAB"], let tab = MainTab(rawValue: name) { app.mainTab = tab }
            TrialPlay.open(app)
        }
        .onChange(of: scenePhase) { _, phase in
            switch phase {
            case .active:
                if app.leftByExit {
                    // Left with Exit and opened again while it still ran: it lands where a cold start would.
                    app.leftByExit = false
                    app.reopened()
                }
                ShowcaseClock.shared.touch()
                app.sync.foreground(true)
                Task { await app.devices.foreground() }
            case .background:
                app.sync.foreground(false)
            default: break
            }
        }
    }

    /// nil while one page stands still: Back is then the page's own, or the system's.
    private var backOnTheWay: (() -> Void)? {
        guard pages.count > 1 || cover != nil else { return nil }
        return { app.backOnTheWay() }
    }

    /// The stage's colour: the one the page on it asks for, else the last profile's.
    private var stageTheme: MoriviaTheme { SharedStage.shared.theme ?? app.profiles.lastTheme }

    /// The sign-in pages are one screen here: the wall keeps gliding while its pages change on top of it.
    private static func wanted(_ screen: Screen) -> Screen { screen.signIn ? .signInMenu : screen }

    @ViewBuilder private func pageView(_ page: RootPage) -> some View {
        screenView(page.screen)
            .environment(\.moriviaStagePage, page.screen.staged ? page.screen : nil)
            .modifier(HalfFade(along: along, leaving: page.leaving, unseenTo: unseenTo))
            .zIndex(Double(page.id))
            // The page on its way out takes no more keys.
            .disabled(page.leaving)
            .transition(.identity)
    }

    @ViewBuilder private func screenView(_ screen: Screen) -> some View {
        switch screen {
        case .loading:
            LoadingScreen(theme: app.profiles.lastTheme)
        case .signInMenu, .signInQr, .signUpQr, .signInEmail:
            SignInPages()
        case .whoIsWatching:
            WhoIsWatchingScreen()
        case .profileEditor(let profileId, let fromSettings):
            ProfileEditorScreen(profileId: profileId, fromSettings: fromSettings)
        case .main:
            MainShell()
        }
    }

    // MARK: Opening the app

    /// The loading screen stays until what comes next is ready, and never shorter than a moment.
    private func openApp() async {
        guard app.screen == .loading else { return }
        let started = Uptime.ms
        await app.warmUp()
        if app.startupSplash {
            let left = Self.loadingLeast - (Uptime.ms - started)
            if left > 0 { try? await Task.sleep(for: .milliseconds(left)) }
        }
        // The line keeps sweeping while the page after it is built (387): it runs to its end only as the loading screen
        // fades out, so it never stands still and grey.
        let next = app.screenAfterLoading()
        // Straight into Home (one profile): as after choosing a profile on Who's watching, the loading screen stays until
        // Home is built and its big picture drawn unseen, and only then fades into it.
        if next == .main { SharedStage.shared.awaitHomePicture = true }
        app.screen = next
    }

    // MARK: The app's text

    /// The settings the app's text follows.
    private struct TextAsk: Equatable {
        let font: String
        let large: Bool
        @MainActor init(_ settings: ProfileSettings) {
            font = settings.appFont
            large = settings.largeText
        }
    }

    /// The text turns into the open profile's typeface and size on its own pages and the sign-in pages only: under the loading
    /// screen and Who's watching it keeps the look they opened with (384).
    private func takeText(_ screen: Screen) {
        if screen.staged { return }
        TextLook.shared.take(choice: app.settings.appFont, large: app.settings.largeText)
    }

    // MARK: Changing screens

    /// Every change of the pages themselves is made at once; only [along], the cover and the light glide.
    private func go(to wanted: Screen) async {
        // A change under way that turns round (397): what shows now is the page this one starts from.
        let turned = pages.count > 1 ? HalfFade.turned(at: FadeNow.along) : (old: false, strength: 1.0)
        guard let current = turned.old ? pages.first(where: \.leaving) : pages.last(where: { !$0.leaving }) else { return }
        if current.screen == wanted && pages.count == 1 { return }
        let from = current.screen
        let crossing = (wanted == .signInMenu) != (from == .signInMenu)
        // A picture of the loading screen is taken only once its line has finished its sweep.
        if crossing && from == .loading {
            await LoadingSweep.shared.finish()
            if Task.isCancelled { return }
        }
        let picture = crossing && !app.settings.reduceMotion ? StillPicture.ofScreen() : nil
        takeText(wanted)
        let next = RootPage(id: (pages.map(\.id).max() ?? 0) + 1, screen: wanted)
        if let picture {
            await cross(to: next, from: from, under: picture)
        } else if pages.count == 1 {
            await fade(to: next, from: from)
        } else {
            // Who's watching and Main are still there and come back as they were; the editor and the loading screen begin anew.
            let still = wanted == .whoIsWatching || wanted == .main ? pages.first { $0.screen == wanted } : nil
            await turn(to: still ?? next, from: current, showing: turned.strength)
        }
    }

    /**
     * The change under way is turned round (397): the page that shows goes on from the strength it has, back to full when it is
     * the one wanted, else out, and only then the wanted page comes in. A page nobody had seen yet does not show at all, and
     * nothing leaps to full strength first.
     */
    private func turn(to next: RootPage, from current: RootPage, showing strength: Double) async {
        let wanted = next.screen
        let seconds = Self.screenFade
        var coming = next
        coming.leaving = false
        // Still under a picture from the change before this one: that goes on fading meanwhile.
        if cover != nil { Task { await uncover() } }
        if current.id == next.id {
            atOnce {
                pages = [coming]
                unseenTo = 0
                go(on: HalfFade.coming(strength))
            }
            light(from: current.screen, to: wanted, covered: false, turned: true)
            RootFade.shared.started(wanted)
            if strength < 1 { await moving(Soft.steady(seconds * (1 - strength) / 2)) { along = 1 } }
        } else {
            var old = current
            old.leaving = true
            atOnce {
                pages = [old, coming]
                unseenTo = 0.5
                go(on: HalfFade.going(strength))
            }
            light(from: current.screen, to: wanted, covered: false, turned: true)
            if wanted == .signInMenu { app.startMenuShown() }
            if strength > 0 { await moving(Soft.steady(seconds * strength / 2)) { along = 0.5 } }
            if Task.isCancelled { return }
            await Frames.settle()
            if Task.isCancelled { return }
            await ready(from: current.screen, to: wanted)
            if Task.isCancelled { return }
            RootFade.shared.started(wanted)
            await moving(Soft.steady(seconds / 2)) { along = 1 }
        }
        if Task.isCancelled { return }
        atOnce {
            pages = [coming]
            unseenTo = 0
        }
        RootFade.shared.finished(wanted)
    }

    /// The change of pages stands at [place] of its way from now, without a motion.
    private func go(on place: Double) {
        along = place
        FadeNow.along = place
    }

    /// The [picture] of the screen left stays on top, the next screen is built under it, and then the picture fades away.
    private func cross(to next: RootPage, from: Screen, under picture: UIView) async {
        RootFade.shared.coverUp = true
        uncovering = nil
        atOnce {
            cover = picture
            coverLight = 1
            pages = [next]
            unseenTo = 0
            go(on: 1)
        }
        light(from: from, to: next.screen, covered: true)
        RootFade.shared.started(next.screen)
        RootFade.shared.finished(next.screen)
        if next.screen == .signInMenu { app.startMenuShown() }
        // The new screen's heavy first frames pass unseen under the picture; then it fades, only as fast as frames are drawn,
        // so a late one never makes it leap (395).
        await Frames.settle(calm: Self.coverCalmFrames)
        if Task.isCancelled { return }
        await uncover()
    }

    /// Fades the picture away, once, however many wait for it; a change of page that comes meanwhile never breaks it off.
    private func uncover() async {
        guard let gone = cover else { return }
        if uncovering == nil {
            uncovering = Task {
                await moving(Soft.steady(Self.coverFade)) { coverLight = 0 }
                // Another picture has come meanwhile: that one goes by itself.
                guard cover === gone else { return }
                atOnce { cover = nil }
                uncovering = nil
                RootFade.shared.coverUp = false
            }
        }
        await uncovering?.value
    }

    /// The old screen fades out, then the new one, built and drawn unseen until then, fades in.
    private func fade(to next: RootPage, from: Screen) async {
        let wanted = next.screen
        atOnce {
            if var old = pages.last {
                old.leaving = true
                pages = [old, next]
            }
            unseenTo = 0
            go(on: 0)
        }
        light(from: from, to: wanted, covered: false)
        if wanted == .signInMenu { app.startMenuShown() }
        // Between the stage and Main, the next screen is built and drawn unseen until frames come on time again.
        if from.stageOrMain && wanted.stageOrMain { await Frames.settle() } else { await Frames.next(Frames.built) }
        if Task.isCancelled { return }
        // Still under a picture from the change before this one: the page it lies over leaves only once the picture has gone,
        // so three pages never show at once (397).
        await uncover()
        if Task.isCancelled { return }
        await ready(from: from, to: wanted)
        if Task.isCancelled { return }
        RootFade.shared.started(wanted)
        let intoMain = (from == .main) != (wanted == .main) && from.stageOrMain && wanted.stageOrMain && !app.settings.reduceMotion
        let seconds = !intoMain ? Self.screenFade : from == .loading ? Self.loadingOut : Self.mainStageFade
        await moving(Soft.steady(seconds)) { along = 1 }
        if Task.isCancelled { return }
        atOnce { pages = [next] }
        RootFade.shared.finished(wanted)
    }

    /**
     * Waits until the new screen is worth showing. From the stage into Home, the stage page stays until Home's big picture is
     * there, so Home never shows without it and then has it pop in; at most a moment, if no picture comes, and only after a
     * profile was chosen or the app goes straight into Home.
     */
    private func ready(from: Screen, to wanted: Screen) async {
        // The next page is built and its heavy first frames passed under the empty line: the line sweeps again while it waits
        // for its picture, then runs to its end into it (387).
        if from == .loading { LoadingSweep.shared.resume() }
        let chosen = SharedStage.shared.awaitHomePicture
        if wanted == .main {
            SharedStage.shared.awaitHomePicture = false
            var hero = false
            if app.settings.showHero, case .ready(let titles, _, _) = app.home { hero = !titles.isEmpty }
            // Past the loading screen's deadline (388) its picture is not waited for: Home opens and it comes in.
            let wait = from == .loading ? min(Self.homePictureReady, LoadingDeadline.waitLeftMs) : Self.homePictureReady
            if chosen && from.staged && hero && wait > 0 && app.mainTab == .home {
                await until(wait) { SharedStage.shared.homePicture }
                await Frames.next(Self.pictureDrawnFrames)
            }
        }
        // Out of the loading screen as soon as what comes next is ready: its sweep runs on to the end, sped up (383), and the
        // fade starts while it runs, so the line runs straight into the app (387).
        if from == .loading { await LoadingSweep.shared.finish(lead: Self.loadingOut / 2) }
        // Opened from Who's watching's menu (390): the fade starts as the menu's card has gone.
        if case .profileEditor = wanted { await EditorHold.wait() }
    }

    // MARK: The stage's light

    /**
     * The stage under the change [from] one screen [to] another. Leaving the stage, its light stays until the old page has faded
     * out and then gives way as the new page fades in, so the screen never goes black in between. From the stage into Home it
     * stays lit under Home until Home's big picture is there, at most a moment, and until Main is fully in and hides it.
     */
    private func light(from: Screen, to wanted: Screen, covered: Bool, turned: Bool = false) {
        stageHeld?.cancel()
        // Off to the sign-in pages: a profile chosen before no longer waits for Home's picture after them.
        if !wanted.staged && wanted != .main { SharedStage.shared.awaitHomePicture = false }
        if wanted.staged {
            // Coming from Main, the stage lights at once under Main, which hides it until it fades out over the lit stage: no
            // dark step between Main and Who's watching or the profile editor.
            if covered || (from == .main && !turned) || app.settings.reduceMotion { atOnce { stageLight = 1 } }
            else { withAnimation(Soft.eased(Self.stageFade)) { stageLight = 1 } }
            return
        }
        if wanted == .main && from.staged {
            stageHeld = Task {
                await until(Self.homePictureWait) { SharedStage.shared.homePicture }
                // However long Main takes to be built before its fade starts (388): the light stays under the loading screen
                // until then, so it never goes out with that page still up.
                await until { RootFade.shared.coming == .main || RootFade.shared.shown == .main }
                await until(Self.mainInWait) { RootFade.shared.shown == .main }
                if Task.isCancelled { return }
                if RootFade.shared.shown == .main || app.settings.reduceMotion { atOnce { stageLight = 0 } }
                else { withAnimation(Soft.eased(Self.stageFade).delay(Self.stageHold)) { stageLight = 0 } }
            }
            return
        }
        if stageLight == 0 { return }
        if covered || app.settings.reduceMotion { atOnce { stageLight = 0 } }
        else { withAnimation(Soft.eased(Self.stageFade).delay(Self.stageHold)) { stageLight = 0 } }
    }
}

/// A picture of what is on the screen, shown as it was taken.
struct StillPicture: UIViewRepresentable {
    let view: UIView

    func makeUIView(context: Context) -> UIView { view }
    func updateUIView(_ view: UIView, context: Context) {}

    /// What the TV shows now; nil when it cannot be taken.
    @MainActor static func ofScreen() -> UIView? {
        let scenes = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
        guard let window = scenes.compactMap(\.keyWindow).first else { return nil }
        let picture = window.snapshotView(afterScreenUpdates: false)
        picture?.isUserInteractionEnabled = false
        return picture
    }
}
