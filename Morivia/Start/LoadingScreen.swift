import SwiftUI

/// Loading screen: the Morivia name on the last profile's stage, with a loading line under it.
struct LoadingScreen: View {
    let theme: MoriviaTheme

    var body: some View {
        MoriviaStage(theme: theme) {
            VStack(spacing: dp(40)) {
                MoriviaWordmark(markSize: dp(64), textSize: dp(46), theme: theme)
                MoriviaLoadingLine(theme: theme)
            }
        }
    }
}

#Preview {
    LoadingScreen(theme: .original)
}
