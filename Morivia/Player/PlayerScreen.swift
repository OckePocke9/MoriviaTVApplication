import SwiftUI
import AVFoundation

/**
 * The player: AVPlayer with Morivia's own controls (not AVPlayerViewController's). OK or Play/Pause pauses and plays,
 * Left and Right jump 10 seconds, any key shows the controls, Back hides them and then leaves. The port of the
 * standard player in `PlayerScreen`; mpv for MKV and what AVPlayer cannot open, subtitles, tracks and Up next come in
 * the next build steps.
 */
struct PlayerScreen: View {
    let request: PlayRequest
    @Environment(AppModel.self) private var app
    @State private var engine = PlayerEngine()
    @State private var controls = true
    @State private var hideTask: Task<Void, Never>?
    @FocusState private var focused: Bool

    private static let seekStep: Double = 10
    private static let controlsFor: Duration = .seconds(4)

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            VideoLayer(player: engine.player).ignoresSafeArea()
            if engine.buffering && engine.error == nil {
                MoriviaSpinner()
            }
            if let error = engine.error {
                VStack(spacing: dp(18)) {
                    Text(L("player_error")).font(MoriviaText.title).foregroundStyle(.white)
                    Text(error).font(MoriviaText.small).foregroundStyle(MoriviaColors.textSecondary).lineLimit(3).multilineTextAlignment(.center)
                }
                .padding(dp(40))
                .frame(maxWidth: dp(600))
            }
            ControlsOverlay(request: request, engine: engine)
                .opacity(controls || engine.error != nil || !engine.playing ? 1 : 0)
                .animation(.easeOut(duration: railMotion), value: controls)
        }
        .focusable()
        .focused($focused)
        .onAppear {
            focused = true
            Task { await engine.start(request, debrid: app.debrid) }
            showControls()
        }
        .onDisappear { engine.stop() }
        .onPlayPauseCommand { engine.toggle(); showControls() }
        .onTapGesture { engine.toggle(); showControls() }
        .onMoveCommand { direction in
            switch direction {
            case .left: engine.seek(by: -Self.seekStep)
            case .right: engine.seek(by: Self.seekStep)
            default: break
            }
            showControls()
        }
        .onExitCommand {
            if controls && engine.playing && engine.error == nil {
                controls = false
            } else {
                app.playing = nil
            }
        }
    }

    private func showControls() {
        controls = true
        hideTask?.cancel()
        hideTask = Task {
            try? await Task.sleep(for: Self.controlsFor)
            if !Task.isCancelled && engine.playing { controls = false }
        }
    }
}

/// The title, the time and the progress bar over a shade at the bottom.
private struct ControlsOverlay: View {
    let request: PlayRequest
    let engine: PlayerEngine
    @Environment(\.moriviaTheme) private var theme

    var body: some View {
        VStack(alignment: .leading, spacing: dp(10)) {
            Spacer()
            Text(request.title).font(MoriviaText.title).foregroundStyle(.white).lineLimit(1)
            if let subtitle = request.subtitle {
                Text(subtitle).font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary).lineLimit(1)
            }
            GeometryReader { geo in
                let share = engine.duration > 0 ? min(1, max(0, engine.position / engine.duration)) : 0
                ZStack(alignment: .leading) {
                    Capsule().fill(Color.white.opacity(0.25))
                    Capsule().fill(theme.accent).frame(width: geo.size.width * share)
                }
            }
            .frame(height: dp(5))
            HStack {
                Image(systemName: engine.playing ? "pause.fill" : "play.fill").foregroundStyle(.white)
                Text(clock(engine.position)).font(MoriviaText.small).foregroundStyle(.white)
                Spacer()
                Text(clock(engine.duration)).font(MoriviaText.small).foregroundStyle(MoriviaColors.textSecondary)
            }
        }
        .padding(.horizontal, dp(48))
        .padding(.bottom, dp(36))
        .background(
            LinearGradient(colors: [.clear, .black.opacity(0.8)], startPoint: .center, endPoint: .bottom).ignoresSafeArea()
        )
    }

    private func clock(_ seconds: Double) -> String {
        guard seconds.isFinite, seconds > 0 else { return "0:00" }
        let s = Int(seconds)
        return s >= 3600 ? String(format: "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60) : String(format: "%d:%02d", s / 60, s % 60)
    }
}

/// AVPlayer and what the controls show of it.
@MainActor @Observable
final class PlayerEngine {
    let player = AVPlayer()
    private(set) var position: Double = 0
    private(set) var duration: Double = 0
    private(set) var playing = false
    private(set) var buffering = true
    private(set) var error: String?

    @ObservationIgnored private var timeObserver: Any?
    @ObservationIgnored private var statusObservation: NSKeyValueObservation?
    @ObservationIgnored private var waitObservation: NSKeyValueObservation?

    /// Plays the source: a web link at once, a torrent or Usenet release once the debrid service gave its link.
    func start(_ request: PlayRequest, debrid: DebridStore) async {
        if request.stream.url != nil {
            load(request, link: request.stream.url ?? "")
            return
        }
        do {
            let link: String = try await debrid.resolve(request.stream, request.video)
            load(request, link: link)
        } catch {
            buffering = false
            self.error = (error as? DebridError)?.reason == .notCached ? L("streams_none") : L("player_retry")
        }
    }

    private func load(_ request: PlayRequest, link: String) {
        guard let address = URL(string: link) else {
            error = link
            return
        }
        // The add-on's request headers go with every request for the video.
        var options: [String: Any] = [:]
        if !request.stream.headers.isEmpty { options["AVURLAssetHTTPHeaderFieldsKey"] = request.stream.headers }
        let item = AVPlayerItem(asset: AVURLAsset(url: address, options: options))
        statusObservation = item.observe(\.status) { [weak self] item, _ in
            Task { @MainActor in
                guard let self else { return }
                if item.status == .failed { self.error = item.error?.localizedDescription ?? "" }
                if item.status == .readyToPlay {
                    let seconds = item.duration.seconds
                    self.duration = seconds.isFinite ? seconds : 0
                }
            }
        }
        waitObservation = player.observe(\.timeControlStatus) { [weak self] player, _ in
            Task { @MainActor in
                self?.playing = player.timeControlStatus == .playing
                self?.buffering = player.timeControlStatus == .waitingToPlayAtSpecifiedRate
            }
        }
        timeObserver = player.addPeriodicTimeObserver(forInterval: CMTime(seconds: 0.5, preferredTimescale: 600), queue: .main) { [weak self] time in
            Task { @MainActor in self?.position = time.seconds }
        }
        player.replaceCurrentItem(with: item)
        if request.startMs > 0 {
            player.seek(to: CMTime(value: request.startMs, timescale: 1000), toleranceBefore: .zero, toleranceAfter: .zero)
        }
        player.play()
    }

    func toggle() {
        if player.timeControlStatus == .paused { player.play() } else { player.pause() }
    }

    func seek(by seconds: Double) {
        let target = max(0, min(duration > 0 ? duration - 1 : .infinity, position + seconds))
        position = target
        player.seek(to: CMTime(seconds: target, preferredTimescale: 600), toleranceBefore: .zero, toleranceAfter: .zero)
    }

    func stop() {
        player.pause()
        if let timeObserver { player.removeTimeObserver(timeObserver) }
        timeObserver = nil
        statusObservation = nil
        waitObservation = nil
        player.replaceCurrentItem(with: nil)
    }
}

/// The video itself, drawn by an AVPlayerLayer.
private struct VideoLayer: UIViewRepresentable {
    let player: AVPlayer

    func makeUIView(context: Context) -> PlayerView {
        let view = PlayerView()
        view.playerLayer.player = player
        view.playerLayer.videoGravity = .resizeAspect
        return view
    }

    func updateUIView(_ view: PlayerView, context: Context) {
        view.playerLayer.player = player
    }

    final class PlayerView: UIView {
        override class var layerClass: AnyClass { AVPlayerLayer.self }
        var playerLayer: AVPlayerLayer { layer as! AVPlayerLayer }
    }
}
