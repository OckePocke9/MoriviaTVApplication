import SwiftUI

@main
struct MoriviaApp: App {
    @State private var app = AppModel()

    var body: some Scene {
        WindowGroup {
            MoriviaRoot()
                .modifier(HomeScreenLinks())
                .environment(app)
        }
    }
}

/// One screen in the root's stack: the screen on show, or one fading away over it.
struct RootLayer: Identifiable, Equatable {
    let id: Int
    let screen: Screen
    /// Came in under a screen fading away over it, so it shows at once with no fade of its own.
    var crossIn = false
    /// Fading away over the next screen, on top of it.
    var leaving = false
    var alpha: Double = 1
    /// The theme a leaving screen keeps while it fades: what changes under it (a sign-out turning the app Original)
    /// is never seen on it.
    var keptTheme: MoriviaTheme? = nil
}

/**
 * The screen around everything: the page colour, the screen on show and the fades between screens.
 *
 * Into and out of the sign-in pages the screen left stays on top while the next one is built under it, and only
 * then fades away over it: the two cross, so nothing dark ever shows in between. Other changes fade one screen out
 * as the next fades in. Loading, Who's watching and the profile editor stand on one stage, drawn once under them:
 * the light and its colour carry on from one to the next instead of going dark in between.
 */
struct MoriviaRoot: View {
    @Environment(AppModel.self) private var app
    @State private var layers: [RootLayer] = [RootLayer(id: 0, screen: .loading)]
    @State private var serial = 0
    /// The shared stage is lit.
    @State private var stageOn = true
    @State private var wasAway = false
    @Environment(\.scenePhase) private var scenePhase

    private static let loadingMinimumMs = 1200
    /// Other screens cross in this long.
    private static let fade = 0.42
    /// Between the profile pages' stage and the app.
    private static let stageCross = 0.46
    /// The screen left fades away over the next one in this long.
    private static let coverFade = 0.46
    /// The new screen's heavy first frames pass unseen under the screen left before that one fades.
    private static let coverWait: Duration = .milliseconds(80)
    /// The shared stage fades as fast as the old page fades out.
    private static let stageFade = 0.21
    /// How long the stage's light holds when a page off the stage comes: the old page's fade.
    private static let stageHold = 0.28

    var body: some View {
        let theme = app.theme
        let wanted = Self.wanted(app.screen)
        ZStack {
            MoriviaColors.background.ignoresSafeArea()
            if stageOn {
                MoriviaGlow(theme: stageTheme)
                    .transition(.opacity)
            }
            // A new app language redraws every page.
            ZStack {
                ForEach(layers) { layer in
                    layerView(layer)
                }
            }
            .id(app.language)
            .disabled(ShowcaseClock.shared.showing)
            if app.screen == .main {
                ShowcaseHost()
            }
        }
        .background(ShowcaseInputWatch())
        .environment(\.moriviaTheme, theme)
        .environment(\.moriviaSurfaces, MoriviaSurfaces.of(blackBackground: app.settings.blackBackground, blackCards: app.settings.blackCards))
        .animation(.easeInOut(duration: Self.fade), value: app.experience.mode)
        .preferredColorScheme(.dark)
        .onChange(of: wanted) { _, now in change(to: now) }
        .onAppear { start(Self.wanted(app.screen)) }
        .task {
            guard app.screen == .loading else { return }
            // The loading screen stays until what comes next is ready, and never shorter than a moment.
            let started = Date()
            await app.warmUp()
            if app.startupSplash {
                let left = Self.loadingMinimumMs - Int(Date().timeIntervalSince(started) * 1000)
                if left > 0 { try? await Task.sleep(for: .milliseconds(left)) }
            }
            // The next page is built only once the line has finished its sweep and stands empty.
            await LoadingSweep.shared.awaitEnd()
            app.screen = app.screenAfterLoading()
        }
        .onChange(of: scenePhase) { _, phase in
            switch phase {
            case .active:
                if wasAway { app.reopened() }
                wasAway = false
                Task { await app.devices.foreground() }
                app.sync.foreground(true)
            case .background:
                wasAway = true
                app.sync.foreground(false)
            default: break
            }
        }
    }

    /// The stage's colour: the one the page on it asks for, else the last profile's.
    private var stageTheme: MoriviaTheme {
        SharedStage.shared.theme ?? app.profiles.lastTheme
    }

    /// The sign-in pages are one screen here: the wall keeps gliding while its pages change on top of it.
    private static func wanted(_ screen: Screen) -> Screen {
        screen.signIn ? .signInMenu : screen
    }

    private static func onStage(_ screen: Screen) -> Bool {
        switch screen {
        case .loading, .whoIsWatching, .profileEditor: return true
        default: return false
        }
    }

    @ViewBuilder private func layerView(_ layer: RootLayer) -> some View {
        let staged = Self.onStage(layer.screen)
        ZStack {
            if layer.leaving && staged {
                // Fading away over a screen off the stage, the page takes the stage's light along with it.
                MoriviaGlow(theme: stageTheme)
            }
            screenView(layer.screen)
                .environment(\.moriviaSharedStage, staged)
                .environment(\.moriviaTheme, layer.keptTheme ?? app.theme)
        }
        .opacity(layer.alpha)
        .zIndex(layer.leaving ? 1 : 0)
        .disabled(layer.leaving)
        .transition(.asymmetric(insertion: layer.crossIn ? AnyTransition.identity : AnyTransition.opacity, removal: .opacity))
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
            mainView
        }
    }

    @ViewBuilder private var mainView: some View {
        // Once, before Home, until an experience is chosen.
        if app.experience.mode == nil && app.playing == nil {
            ExperienceSetup()
                .transition(.opacity)
        } else {
            MainShell()
                .transition(.opacity)
        }
    }

    // MARK: Changing screens

    @MainActor private func start(_ wanted: Screen) {
        guard layers.count == 1, let only = layers.first, only.screen != wanted else { return }
        layers = [RootLayer(id: only.id, screen: wanted)]
        stageOn = Self.onStage(wanted)
    }

    @MainActor private func change(to wanted: Screen) {
        guard let current = layers.last(where: { !$0.leaving }), current.screen != wanted else { return }
        let crossing = (wanted == .signInMenu) != (current.screen == .signInMenu) && !app.settings.reduceMotion
        serial += 1
        let id = serial
        let toStage = Self.onStage(wanted)
        if crossing {
            cross(to: wanted, id: id, toStage: toStage)
            return
        }
        let stageAndMain = (current.screen == .main) != (wanted == .main)
            && (Self.onStage(current.screen) || current.screen == .main) && (toStage || wanted == .main)
        let motion: Animation? = app.settings.reduceMotion
            ? nil
            : SignInTiming.motion(stageAndMain ? Self.stageCross : Self.fade)
        withAnimation(motion) {
            layers.removeAll { !$0.leaving }
            layers.append(RootLayer(id: id, screen: wanted))
        }
        guard toStage != stageOn else { return }
        // Leaving the stage, its light stays until the old page has faded out and then gives way; coming onto it,
        // the light comes at once.
        let light: Animation? = app.settings.reduceMotion
            ? nil
            : SignInTiming.motion(Self.stageFade, delay: toStage ? 0 : Self.stageHold)
        withAnimation(light) { stageOn = toStage }
    }

    /// The screen on show stays on top, the next one is built under it, and then the one on top fades away.
    @MainActor private func cross(to wanted: Screen, id: Int, toStage: Bool) {
        // Every screen there now fades away over the new one, also one still fading from an earlier change.
        let covers: Set<Int> = Set(layers.map(\.id))
        var quiet = Transaction()
        quiet.disablesAnimations = true
        withTransaction(quiet) {
            for index in layers.indices where !layers[index].leaving {
                layers[index].leaving = true
                layers[index].keptTheme = app.theme
            }
            layers.append(RootLayer(id: id, screen: wanted, crossIn: true))
            // The stage changes unseen, under the screen on top.
            stageOn = toStage
        }
        Task { @MainActor in
            // Out of Loading, its line finishes its sweep first.
            await LoadingSweep.shared.awaitEnd()
            try? await Task.sleep(for: Self.coverWait)
            withAnimation(SignInTiming.motion(Self.coverFade)) {
                for index in layers.indices where covers.contains(layers[index].id) {
                    layers[index].alpha = 0
                }
            }
            // Faded away: taken off without a further fade.
            try? await Task.sleep(for: .milliseconds(Int(Self.coverFade * 1000) + 40))
            var gone = Transaction()
            gone.disablesAnimations = true
            withTransaction(gone) {
                layers.removeAll { covers.contains($0.id) }
            }
        }
    }
}
