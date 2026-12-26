import SwiftUI
import UIKit
import UIKit.UIGestureRecognizerSubclass

/// Knows how long the remote has been left alone, and whether the Showcase is on screen. The port of `ShowcaseClock`.
@MainActor @Observable
final class ShowcaseClock {
    static let shared = ShowcaseClock()

    private(set) var showing = false
    @ObservationIgnored private var lastInput: TimeInterval = ProcessInfo.processInfo.systemUptime

    /// When the remote was last pressed or touched, by [Uptime]; 0 before the first time. Background news waits for a
    /// rest after it.
    @ObservationIgnored private(set) var pressedAt: Int64 = 0

    func touch() { lastInput = ProcessInfo.processInfo.systemUptime }

    /// The viewer used the remote.
    func pressed() {
        pressedAt = Uptime.ms
        touch()
    }

    func idleMillis() -> Int64 { Int64((ProcessInfo.processInfo.systemUptime - lastInput) * 1000) }

    func show() { showing = true }

    func hide() {
        touch()
        showing = false
    }
}

/**
 * Notes every press of the remote and every touch of its surface, for the idle time, and then steps aside: it never
 * recognises anything, so the press goes on to the page as before.
 */
private final class RemoteInputWatcher: UIGestureRecognizer {
    override func pressesBegan(_ presses: Set<UIPress>, with event: UIPressesEvent) {
        ShowcaseClock.shared.pressed()
        state = .failed
    }

    override func touchesBegan(_ touches: Set<UITouch>, with event: UIEvent) {
        ShowcaseClock.shared.pressed()
        state = .failed
    }
}

/// Puts the input watcher on the app's window. Place it once, behind everything (`.background(ShowcaseInputWatch())`).
struct ShowcaseInputWatch: UIViewRepresentable {
    func makeUIView(context: Context) -> WatchView { WatchView() }

    func updateUIView(_ uiView: WatchView, context: Context) {}

    final class WatchView: UIView {
        private var watched: UIWindow?
        private var focusMoves: NSObjectProtocol?

        override init(frame: CGRect) {
            super.init(frame: frame)
            isUserInteractionEnabled = false
            // Focus moving from one item to the next is the remote in use, too.
            focusMoves = NotificationCenter.default.addObserver(forName: UIFocusSystem.didUpdateNotification, object: nil, queue: .main) { _ in
                Task { @MainActor in ShowcaseClock.shared.touch() }
            }
        }

        required init?(coder: NSCoder) { nil }

        override func didMoveToWindow() {
            super.didMoveToWindow()
            guard let window, window !== watched else { return }
            watched = window
            let watcher = RemoteInputWatcher(target: nil, action: nil)
            watcher.cancelsTouchesInView = false
            watcher.delaysTouchesBegan = false
            watcher.delaysTouchesEnded = false
            window.addGestureRecognizer(watcher)
        }
    }
}

/// Titles with a wide picture, from the rows on Home.
@MainActor
private func showcaseSlides(_ app: AppModel) -> [MetaPreview] {
    guard case .ready(let hero, let rows, _) = app.home else { return [] }
    let fromRows: [MetaPreview] = rows.flatMap { Array($0.items.prefix(8)) }
    let all: [MetaPreview] = (hero + fromRows).filter { $0.background != nil }
    return all.distinct { $0.id }
}

private let showcaseCheck: Duration = .milliseconds(2000)
private let showcaseSlideSeconds: Double = 10
private let showcaseShowFade: Double = 0.9
private let showcaseHideFade: Double = 0.45

/// Starts the Showcase after the chosen idle time and draws it over everything. The port of `ShowcaseHost`.
struct ShowcaseHost: View {
    @Environment(AppModel.self) private var app

    var body: some View {
        let clock: ShowcaseClock = ShowcaseClock.shared
        ZStack {
            if clock.showing {
                // It comes and goes with a soft fade instead of jumping onto the screen.
                ShowcaseView()
                    .transition(.asymmetric(insertion: .opacity.animation(.easeInOut(duration: showcaseShowFade)),
                                            removal: .opacity.animation(.easeInOut(duration: showcaseHideFade))))
            }
        }
        .task { await watch() }
    }

    private func watch() async {
        let clock: ShowcaseClock = ShowcaseClock.shared
        while !Task.isCancelled {
            try? await Task.sleep(for: showcaseCheck)
            if Task.isCancelled { return }
            let minutes: Int = app.settings.showcaseMinutes
            let browsing: Bool = app.screen == .main && app.experience.mode != nil && app.playing == nil && app.streams.request == nil
            if !browsing {
                clock.touch()
                continue
            }
            if minutes <= 0 || clock.showing { continue }
            if clock.idleMillis() < Int64(minutes) * 60_000 { continue }
            if showcaseSlides(app).isEmpty { continue }
            clock.show()
        }
    }
}

/// The pictures of Home's titles, one after another, until any key is pressed. That key does nothing else.
private struct ShowcaseView: View {
    @Environment(AppModel.self) private var app
    @State private var list: [MetaPreview] = []
    @State private var index = 0
    @FocusState private var focused: Bool

    var body: some View {
        FocusButton(action: close) { _ in
            ZStack {
                Color.black
                if !list.isEmpty {
                    ShowcaseSlide(item: list[index % list.count])
                        .id(list[index % list.count].id)
                        .transition(.opacity.animation(.easeInOut(duration: 1.2)))
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .ignoresSafeArea()
        }
        .focused($focused)
        .onMoveCommand { _ in close() }
        .onExitCommand { close() }
        .onPlayPauseCommand { close() }
        .ignoresSafeArea()
        .onAppear {
            list = Array(showcaseSlides(app).shuffled().prefix(30))
            index = 0
            focused = true
            if list.isEmpty { close() }
        }
        .task(id: list.count) {
            while list.count > 1 && !Task.isCancelled {
                try? await Task.sleep(for: .seconds(showcaseSlideSeconds))
                if Task.isCancelled { return }
                index = (index + 1) % list.count
            }
        }
    }

    private func close() { ShowcaseClock.shared.hide() }
}

private struct ShowcaseSlide: View {
    let item: MetaPreview
    @State private var zoom: CGFloat = 1
    @State private var logoFailed = false
    @State private var logo: UIImage?

    private var facts: [String] {
        var parts: [String] = []
        let genres: String = item.genres.prefix(2).joined(separator: ", ")
        if !genres.isEmpty { parts.append(genres) }
        if let year = item.releaseInfo { parts.append(year) }
        if let rating = item.imdbRating { parts.append("★ \(rating)") }
        return parts
    }

    var body: some View {
        ZStack(alignment: .bottomLeading) {
            // A slow zoom keeps the picture alive and spares the screen.
            CachedPicture(url: item.background)
                .scaleEffect(zoom)
            LinearGradient(stops: [
                .init(color: .clear, location: 0.5),
                .init(color: Color.black.opacity(0.88), location: 1),
            ], startPoint: .top, endPoint: .bottom)
            VStack(alignment: .leading, spacing: 0) {
                titleView
                Spacer().frame(height: dp(12))
                Text(joinFacts(facts)).font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary)
            }
            .padding(dp(48))
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .clipped()
        .onAppear {
            withAnimation(.linear(duration: showcaseSlideSeconds + 1.5)) { zoom = 1.09 }
        }
        .task(id: item.logo) {
            guard let url = item.logo else { logoFailed = true; return }
            let loaded: UIImage? = await PictureCache.shared.load(url)
            if loaded == nil { logoFailed = true } else { logo = loaded }
        }
    }

    @ViewBuilder
    private var titleView: some View {
        if let logo, !logoFailed {
            Image(uiImage: logo)
                .resizable()
                .scaledToFit()
                .frame(width: dp(320), height: dp(96), alignment: .bottomLeading)
                .accessibilityLabel(item.name)
        } else if logoFailed || item.logo == nil {
            Text(item.name)
                .font(MoriviaText.display)
                .foregroundStyle(.white)
                .lineLimit(2)
                .frame(width: dp(560), alignment: .leading)
        } else {
            // The logo's place is kept while it loads, so the name never flashes first.
            Color.clear.frame(width: dp(320), height: dp(96))
        }
    }
}
