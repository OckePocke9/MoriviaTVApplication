import SwiftUI
import AVFoundation

/// The player item for a trailer's files: an HLS list as it is (capped at [maxHeight]), two files put together, or one.
@MainActor
func trailerItem(_ source: TrailerSource, maxHeight: Int) async -> AVPlayerItem? {
    let item: AVPlayerItem
    switch source {
    case .hls(let url), .single(let url):
        guard let address = URL(string: url) else { return nil }
        item = AVPlayerItem(url: address)
    case .split(let video, let audio):
        guard let videoUrl = URL(string: video), let audioUrl = URL(string: audio) else { return nil }
        let pictureAsset = AVURLAsset(url: videoUrl)
        let soundAsset = AVURLAsset(url: audioUrl)
        let composition = AVMutableComposition()
        do {
            guard let picture = try await pictureAsset.loadTracks(withMediaType: .video).first else { return nil }
            let length: CMTime = try await pictureAsset.load(.duration)
            let range = CMTimeRange(start: .zero, duration: length)
            let videoTrack = composition.addMutableTrack(withMediaType: .video, preferredTrackID: kCMPersistentTrackID_Invalid)
            try videoTrack?.insertTimeRange(range, of: picture, at: .zero)
            if let sound = try await soundAsset.loadTracks(withMediaType: .audio).first {
                let soundLength: CMTime = try await soundAsset.load(.duration)
                let audioTrack = composition.addMutableTrack(withMediaType: .audio, preferredTrackID: kCMPersistentTrackID_Invalid)
                try audioTrack?.insertTimeRange(CMTimeRange(start: .zero, duration: CMTimeMinimum(length, soundLength)), of: sound, at: .zero)
            }
        } catch {
            return nil
        }
        item = AVPlayerItem(asset: composition)
    }
    item.preferredMaximumResolution = CGSize(width: maxHeight * 16 / 9, height: maxHeight)
    return item
}

/// Finds and plays a trailer: the first of a title's trailers that can play, dropping from 4K to 1080p when YouTube stops
/// serving the 4K files. Shared by the full-screen trailer and the one behind a page.
@MainActor @Observable
final class TrailerEngine {
    let player = AVPlayer()
    private(set) var started = false
    private(set) var playing = false
    private(set) var failed = false
    private(set) var ended = false
    private(set) var position: Double = 0
    private(set) var length: Double = 0

    @ObservationIgnored private var maxHeight = 1080
    @ObservationIgnored private var shownId: String?
    @ObservationIgnored private var ids: [String] = []
    @ObservationIgnored private var observers: [NSKeyValueObservation] = []
    @ObservationIgnored private var timeObserver: Any?
    @ObservationIgnored private var endObserver: NSObjectProtocol?
    @ObservationIgnored private var playWhenReady = true

    func start(_ ids: [String], allow4k: Bool, muted: Bool = false, paused: Bool = false) async {
        self.ids = ids
        maxHeight = YouTubeTrailers.maxHeight(allow4k)
        player.isMuted = muted
        playWhenReady = !paused
        await load()
    }

    private func load() async {
        let list: [String] = (shownId.map { [$0] } ?? []) + ids
        guard let (id, source) = await YouTubeTrailers.shared.firstPlayable(list, maxHeight: maxHeight),
              let item = await trailerItem(source, maxHeight: maxHeight) else {
            failed = true
            return
        }
        shownId = id
        watch(item)
        player.replaceCurrentItem(with: item)
        if playWhenReady { player.play() }
    }

    private func watch(_ item: AVPlayerItem) {
        clear()
        observers.append(item.observe(\.status) { [weak self] observed, _ in
            let status: AVPlayerItem.Status = observed.status
            Task { @MainActor in
                guard let self else { return }
                if status == .failed { await self.fail() }
                if status == .readyToPlay {
                    let seconds: Double = observed.duration.seconds
                    self.length = seconds.isFinite ? seconds : 0
                }
            }
        })
        observers.append(player.observe(\.timeControlStatus) { [weak self] observed, _ in
            let status: AVPlayer.TimeControlStatus = observed.timeControlStatus
            Task { @MainActor in
                self?.playing = status == .playing
                if status == .playing { self?.started = true }
            }
        })
        timeObserver = player.addPeriodicTimeObserver(forInterval: CMTime(seconds: 0.5, preferredTimescale: 600), queue: .main) { [weak self] time in
            let seconds: Double = time.seconds
            Task { @MainActor in self?.position = seconds }
        }
        endObserver = NotificationCenter.default.addObserver(forName: .AVPlayerItemDidPlayToEndTime, object: item, queue: .main) { [weak self] _ in
            Task { @MainActor in
                self?.started = false
                self?.ended = true
            }
        }
    }

    /// A 4K trailer that YouTube stops serving is tried again at 1080p, as on a TV that cannot show 4K.
    private func fail() async {
        started = false
        let lower: Int = YouTubeTrailers.maxHeight(false)
        if maxHeight > lower, let shownId {
            await YouTubeTrailers.shared.forget(shownId, maxHeight: maxHeight)
            maxHeight = lower
            await load()
        } else {
            failed = true
        }
    }

    func setPaused(_ paused: Bool) {
        playWhenReady = !paused
        if paused { player.pause() } else if player.currentItem != nil { player.play() }
    }

    func setMuted(_ muted: Bool) { player.isMuted = muted }

    func toggle() {
        if player.timeControlStatus == .paused { player.play() } else { player.pause() }
    }

    func seek(by seconds: Double) {
        let upper: Double = length > 0 ? length : .infinity
        let target: Double = max(0, min(upper, player.currentTime().seconds + seconds))
        position = target
        player.seek(to: CMTime(seconds: target, preferredTimescale: 600), toleranceBefore: .zero, toleranceAfter: .zero)
    }

    private func clear() {
        observers = []
        if let timeObserver { player.removeTimeObserver(timeObserver) }
        timeObserver = nil
        if let endObserver { NotificationCenter.default.removeObserver(endObserver) }
        endObserver = nil
    }

    func stop() {
        player.pause()
        clear()
        player.replaceCurrentItem(with: nil)
    }
}

/**
 * Morivia's trailer player. The trailer's video files are read from YouTube by Morivia's own code and played in
 * Morivia's own player. OK pauses, Left and Right move back and forward (further the longer the key is pressed in a
 * row), Up shows the progress line and Down hides it; Back closes. Up to three of the title's trailers are tried;
 * when none plays, the YouTube app is offered instead. A trailer that started by itself takes no keys but Back.
 */
struct TrailerScreen: View {
    let id: String
    @Environment(AppModel.self) private var app
    @State private var engine = TrailerEngine()
    @State private var controls = true
    @State private var touched = 0
    @State private var repeats = 0
    @State private var lastKey = Date.distantPast
    @FocusState private var focused: Bool

    var body: some View {
        let auto: Bool = app.trailerAuto
        ZStack {
            Color.black.ignoresSafeArea()
            if !engine.failed {
                TrailerVideo(player: engine.player, fill: false)
                    .ignoresSafeArea()
                    .opacity(engine.started ? 1 : 0)
                    .animation(.easeOut(duration: railMotion), value: engine.started)
            }
            if !engine.started && !engine.failed {
                MoriviaSpinner(size: dp(40))
            }
            if auto && !engine.failed {
                Text(L("trailer_back_hint"))
                    .font(MoriviaText.body)
                    .foregroundStyle(MoriviaColors.textSecondary)
                    .padding(.top, dp(36))
                    .padding(.trailing, dp(48))
                    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topTrailing)
                    .opacity(engine.started ? 1 : 0)
            }
            if engine.failed && !auto {
                VStack(spacing: dp(20)) {
                    Text(L("trailer_failed")).font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary)
                    CapsuleButton(L("trailer_open_youtube"), primary: true) { openYouTube() }
                }
            }
            if controls && engine.started && !engine.failed && !auto {
                VStack(alignment: .leading, spacing: dp(14)) {
                    Spacer()
                    HStack {
                        Text(L("detail_trailer")).font(MoriviaText.title).foregroundStyle(.white)
                        Spacer()
                        Text(clock(engine.position) + " / " + clock(engine.length)).font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary)
                    }
                    TrailerBar(share: engine.length > 0 ? min(1, max(0, engine.position / engine.length)) : 0)
                }
                .padding(.horizontal, dp(64))
                .padding(.top, dp(60))
                .padding(.bottom, dp(40))
                .background(LinearGradient(colors: [.clear, .black.opacity(0.8)], startPoint: .center, endPoint: .bottom).ignoresSafeArea())
                .transition(.opacity)
            }
        }
        .animation(.easeOut(duration: railMotion), value: controls && engine.started)
        .focusable(!engine.failed || auto)
        .focused($focused)
        .onAppear { focused = true }
        .task {
            await engine.start([id] + app.trailerOthers, allow4k: app.settings.trailer4k)
        }
        .onDisappear { engine.stop() }
        .onChange(of: engine.ended) { _, ended in if ended { app.trailer = nil } }
        // A trailer that started by itself and cannot play just closes, as at its end.
        .onChange(of: engine.failed) { _, failed in if failed && app.trailerAuto { app.trailer = nil } }
        .task(id: "\(touched)|\(engine.playing)") {
            controls = true
            guard engine.playing else { return }
            try? await Task.sleep(for: .seconds(3))
            if !Task.isCancelled { controls = false }
        }
        .onPlayPauseCommand {
            guard !app.trailerAuto else { return }
            engine.toggle()
            touched += 1
        }
        .onTapGesture {
            guard !app.trailerAuto else { return }
            engine.toggle()
            touched += 1
        }
        .onMoveCommand { direction in
            guard !app.trailerAuto, !engine.failed else { return }
            switch direction {
            case .left: engine.seek(by: -step())
            case .right: engine.seek(by: step())
            case .up: controls = true
            case .down:
                controls = false
                return
            default: break
            }
            touched += 1
        }
        .onExitCommand { app.trailer = nil }
    }

    /// How far Left or Right moves: 3 seconds, and further when pressed again and again (5, 8, then 12 seconds).
    private func step() -> Double {
        let now = Date()
        repeats = now.timeIntervalSince(lastKey) < 0.6 ? repeats + 1 : 0
        lastKey = now
        if repeats >= 12 { return 12 }
        if repeats >= 6 { return 8 }
        if repeats >= 2 { return 5 }
        return 3
    }

    private func openYouTube() {
        guard !YouTubeTrailers.trailersPaused, let url = URL(string: "youtube://watch/\(id)") else { return }
        UIApplication.shared.open(url) { opened in
            Task { @MainActor in if !opened { app.showNotice("notice_no_trailer_app") } }
        }
        app.trailer = nil
    }

    private func clock(_ seconds: Double) -> String {
        let s: Int = seconds.isFinite ? max(0, Int(seconds)) : 0
        return String(format: "%d:%02d", s / 60, s % 60)
    }
}

/// The trailer's progress line.
private struct TrailerBar: View {
    let share: Double
    @Environment(\.moriviaTheme) private var theme

    var body: some View {
        GeometryReader { geo in
            ZStack(alignment: .leading) {
                Capsule().fill(Color.white.opacity(0.25))
                Capsule().fill(theme.accent).frame(width: geo.size.width * share)
            }
        }
        .frame(height: dp(5))
    }
}

/**
 * A trailer playing behind a page (the Home hero, or a title's page) in Morivia's own player. It fades in once its
 * picture shows, under the same fade into the page colour as the picture, and reports when it ends ([onEnd] with true)
 * or cannot play (false). [others] are tried when [id] cannot play. While [paused] it holds its place and fades out.
 */
struct BackgroundTrailer: View {
    let id: String
    var others: [String] = []
    var muted = true
    var paused = false
    var zoom: CGFloat = 1.35
    let onEnd: (Bool) -> Void
    @Environment(AppModel.self) private var app
    @Environment(\.moriviaSurfaces) private var surfaces
    @Environment(\.layoutDirection) private var direction
    @Environment(\.scenePhase) private var phase
    @State private var engine = TrailerEngine()

    var body: some View {
        let page: Color = surfaces.background
        let rtl: Bool = direction == .rightToLeft
        ZStack {
            TrailerVideo(player: engine.player, fill: true)
                .scaleEffect(zoom)
            // The same fade into the page as the picture: from the text side and from below.
            LinearGradient(stops: rtl
                ? [.init(color: .clear, location: 0.35), .init(color: page, location: 0.75)]
                : [.init(color: page, location: 0.25), .init(color: .clear, location: 0.65)],
                startPoint: .leading, endPoint: .trailing)
            LinearGradient(stops: [.init(color: .clear, location: 0.55), .init(color: page, location: 1)], startPoint: .top, endPoint: .bottom)
        }
        .clipped()
        .opacity(engine.started && !paused ? 1 : 0)
        .animation(.easeOut(duration: railMotion), value: engine.started && !paused)
        .allowsHitTesting(false)
        .task { await engine.start([id] + others, allow4k: app.settings.trailer4k, muted: muted, paused: paused) }
        .onDisappear { engine.stop() }
        .onChange(of: muted) { _, now in engine.setMuted(now) }
        .onChange(of: paused) { _, now in engine.setPaused(now || phase != .active) }
        // When the app leaves the screen the trailer pauses.
        .onChange(of: phase) { _, now in engine.setPaused(paused || now != .active) }
        .onChange(of: engine.ended) { _, ended in if ended { onEnd(true) } }
        .onChange(of: engine.failed) { _, failed in if failed { onEnd(false) } }
    }
}

/// The trailer's picture, fitted ([fill] false) or filling its place.
private struct TrailerVideo: UIViewRepresentable {
    let player: AVPlayer
    let fill: Bool

    func makeUIView(context: Context) -> TrailerView {
        let view = TrailerView()
        view.playerLayer.player = player
        view.playerLayer.videoGravity = fill ? .resizeAspectFill : .resizeAspect
        return view
    }

    func updateUIView(_ view: TrailerView, context: Context) {
        view.playerLayer.player = player
    }

    final class TrailerView: UIView {
        override class var layerClass: AnyClass { AVPlayerLayer.self }
        var playerLayer: AVPlayerLayer { layer as! AVPlayerLayer }
    }
}
