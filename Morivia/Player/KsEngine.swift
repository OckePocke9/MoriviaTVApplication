import MoriviaKS
import UIKit

/// The certificate authorities the engines beside AVPlayer check a server against: their FFmpeg knows none of its own on tvOS.
enum Certificates {
    static let file: URL? = Bundle.main.url(forResource: "cacert", withExtension: "pem")
}

/// A subtitle that is a picture, as on discs, with its place from 0 to 1 on the page it was made for.
struct SubtitlePicture {
    let image: UIImage
    let place: CGRect
    /// The page's size, which tells its shape: full HD on Blu-ray, 720 across on DVD.
    let page: CGSize
}

/// The subtitle the engine shows now, for Morivia to draw.
struct EngineLines {
    var text = ""
    var atTop = false
    var pictures: [SubtitlePicture] = []
}

/**
 * KSPlayer, in the framework scripts/build-ksplayer.sh makes. It opens nearly every file, such as Matroska with any sound, and
 * draws the picture with Metal. Its subtitles are handed over as words and pictures, so they look like all others in Morivia.
 */
@MainActor
final class KsEngine: OwnEngine {
    let kind = EngineKind.ksplayer
    private let player: MoriviaKSPlayer

    /// Told ten times a second with where playback is.
    var onReading: ((KSReading) -> Void)?
    /// Told when the subtitle showing changes.
    var onLines: ((EngineLines) -> Void)?

    init(url: URL, settings: KSSettings) {
        player = MoriviaKSPlayer(address: url, settings: settings)
        player.onTick = { [weak self] reading in self?.onReading?(reading) }
        player.onLines = { [weak self] lines in
            var shown = EngineLines(text: lines.text, atTop: lines.atTop)
            shown.pictures = lines.pictures.map { SubtitlePicture(image: $0.image, place: $0.place, page: $0.page) }
            self?.onLines?(shown)
        }
    }

    /// The view the picture is drawn in.
    var view: UIView? { player.view }

    static func state(_ now: KSReading) -> EngineState {
        EngineState(started: now.started, positionMs: Int64(now.position * 1000), durationMs: Int64(now.duration * 1000), paused: now.paused,
                    buffering: now.buffering, ended: now.ended, frameRate: now.frameRate, height: now.height, width: now.width,
                    hdr: now.gamma == "pq" || now.gamma == "hlg", gamma: now.gamma)
    }

    var tracks: [EngineTrack] {
        player.sounds.map { Self.track($0, type: "audio") } + player.subtitles.map { Self.track($0, type: "sub") }
    }

    private static func track(_ track: KSTrack, type: String) -> EngineTrack {
        EngineTrack(id: track.id, type: type, language: track.language, title: track.title, codec: track.codec, channels: track.channels,
                    selected: track.selected, external: false, forced: track.forced, isDefault: false)
    }

    var chapters: [Chapter] {
        let found: [Chapter] = player.chapters.map { Chapter(startMs: Int64($0.start * 1000), title: $0.title.nilIfEmpty) }
        return found.count > 1 ? found : []
    }

    func setPaused(_ paused: Bool) { player.setPaused(paused) }
    func seek(toMs ms: Int64) { player.seek(to: Double(max(0, ms)) / 1000) }
    func setSpeed(_ speed: Float) { player.setSpeed(speed) }
    func selectAudio(_ id: Int) { player.selectSound(id) }
    func selectSubtitle(_ id: Int?) { player.selectSubtitle(id) }
    func setSubtitleDelay(ms: Int64) { player.setSubtitleDelay(Double(ms) / 1000) }
    func setAudioDelay(ms: Int64) { player.setSoundDelay(Double(ms) / 1000) }
    func setBoost(_ decibels: Int) { player.setBoost(decibels) }

    // The zoom is made by the view around the picture, as for AVPlayer.
    func setPicture(stretch: Bool, fill: Bool, zoom: Double) {
        player.setContentMode(stretch ? .scaleToFill : (fill ? .scaleAspectFill : .scaleAspectFit))
    }

    func release() {
        onReading = nil
        onLines = nil
        player.close()
    }
}
