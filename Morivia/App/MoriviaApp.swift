import SwiftUI

@main
struct MoriviaApp: App {
    @State private var app = AppModel()

    var body: some Scene {
        WindowGroup {
            MoriviaRoot()
                .environment(app)
        }
    }
}

/// The screen around everything: the page colour, the screen on show and the fades between screens.
struct MoriviaRoot: View {
    @Environment(AppModel.self) private var app

    private static let loadingMinimum: Duration = .milliseconds(1200)

    var body: some View {
        let theme = app.theme
        ZStack {
            MoriviaColors.background.ignoresSafeArea()
            // A new app language redraws every page, as the Android app is recreated.
            Group {
            switch app.screen {
            case .loading:
                LoadingScreen(theme: theme)
                    .transition(.opacity)
            case .signInMenu, .signInQr, .signUpQr, .signInEmail:
                SignInPages()
                    .transition(.opacity)
            case .whoIsWatching:
                WhoIsWatchingScreen()
                    .transition(.opacity)
            case .profileEditor(let profileId, let fromSettings):
                ProfileEditorScreen(profileId: profileId, fromSettings: fromSettings)
                    .id(profileId ?? "new")
                    .transition(.opacity)
            case .main:
                // Once, before Home, until an experience is chosen.
                if app.experience.mode == nil && app.playing == nil {
                    ExperienceSetup()
                        .transition(.opacity)
                } else {
                    MainShell()
                        .transition(.opacity)
                }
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
        .animation(.easeInOut(duration: 0.26), value: app.screen)
        .animation(.easeInOut(duration: 0.26), value: app.experience.mode)
        .preferredColorScheme(.dark)
        .task {
            guard app.screen == .loading else { return }
            async let ready: Void = app.warmUp()
            if app.startupSplash { try? await Task.sleep(for: Self.loadingMinimum) }
            await ready
            app.screen = app.screenAfterLoading()
        }
    }
}
