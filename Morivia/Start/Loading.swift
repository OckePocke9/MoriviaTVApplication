import SwiftUI

/**
 * Loading screen: the Morivia name with a loading line under it, on the same lit stage as Who's watching, in the
 * colour of the profile used last (or just chosen), so nothing changes colour or place from one to the other.
 */
struct LoadingScreen: View {
    let theme: MoriviaTheme
    @Environment(AppModel.self) private var app
    /// After a profile is chosen it is up at once (380): the root's fade from Who's watching already brings it in, and a
    /// second fade of its own after that only held it back. As the app's first screen it still fades in out of the dark.
    @State private var shown = LoadingEntry.fromProfile ? 1.0 : 0.0
    /// The name keeps the look it had on the first frame to the last: a profile's settings landing while this screen
    /// shows (its App icon choice, or what the account sync brings) never restyle it mid-way.
    @State private var markFollows: Bool?

    var body: some View {
        MoriviaStage(theme: theme) {
            VStack(spacing: dp(40)) {
                MoriviaWordmark(markSize: startMarkSize, textSize: startMarkText, theme: theme,
                                markFollowsTheme: markFollows ?? app.settings.iconFollowsTheme)
                MoriviaLoadingLine(theme: theme)
            }
            .opacity(shown)
        }
        .onAppear {
            if markFollows == nil { markFollows = app.settings.iconFollowsTheme }
        }
        .task {
            LoadingEntry.fromProfile = false
            if shown == 1 { return }
            // The fade starts once the first heavy frames are over (fonts, the mark, the stage), so every step of it shows.
            await Frames.settle()
            withAnimation(Soft.eased(0.52)) { shown = 1 }
        }
    }
}

/// How the next loading screen comes (380).
@MainActor
enum LoadingEntry {
    /// Set as a profile is chosen: that loading screen is up at once, with no fade of its own.
    static var fromProfile = false
}

/// The Morivia name on the start screens (start menu, Loading): one size everywhere, so it never jumps between them.
let startMarkSize: CGFloat = dp(44)
let startMarkText: CGFloat = dp(32)
