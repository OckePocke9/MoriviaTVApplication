import Foundation
import UIKit

/**
 * One video played by KSPlayer. The app sees only what is here and in KSTypes.swift: which engine is behind it, and that
 * engine's FFmpeg, never show outside this framework.
 */
@MainActor
public final class MoriviaKSPlayer {
    private let box: KSBox

    /// Opens the video and plays it as soon as enough of it is there.
    public init(address: URL, settings: KSSettings) {
        box = KSBox(address: address, settings: settings)
    }

    /// The view the picture is drawn in; nil for a file with sound only.
    public var view: UIView? { box.view }

    /// Told ten times a second while the video is open, with where playback is.
    public var onTick: ((KSReading) -> Void)? {
        get { box.onTick }
        set { box.onTick = newValue }
    }

    /// Told when the subtitle showing changes.
    public var onLines: ((KSLines) -> Void)? {
        get { box.onLines }
        set { box.onLines = newValue }
    }

    public var reading: KSReading { box.reading() }
    public var sounds: [KSTrack] { box.sounds() }
    public var subtitles: [KSTrack] { box.subtitles() }
    public var chapters: [KSChapter] { box.chapters() }

    public func setPaused(_ paused: Bool) { box.setPaused(paused) }

    /// Jumps to exactly there; plays on, or shows the picture there when it is paused.
    public func seek(to seconds: Double) { box.seek(to: seconds) }
    public func setSpeed(_ speed: Float) { box.setSpeed(speed) }
    public func selectSound(_ id: Int) { box.selectSound(id) }

    /// Nil turns the video's own subtitles off.
    public func selectSubtitle(_ id: Int?) { box.selectSubtitle(id) }

    /// More shows the words later.
    public func setSubtitleDelay(_ seconds: Double) { box.subtitleDelay = seconds }

    /// More plays the sound later.
    public func setSoundDelay(_ seconds: Double) { box.setSoundDelay(seconds) }

    /// Extra loudness in decibels; 0 is as recorded.
    public func setBoost(_ decibels: Int) { box.setBoost(decibels) }

    /// How the picture fills its view: .scaleAspectFit, .scaleAspectFill or .scaleToFill.
    public func setContentMode(_ mode: UIView.ContentMode) { box.setContentMode(mode) }

    /// Stops and lets go of everything; the player cannot be used after it.
    public func close() { box.close() }

    /// Which KSPlayer this is, for the information page.
    public nonisolated static let version = "KSPlayer 5 October 2026 (be7f60d)"
}
