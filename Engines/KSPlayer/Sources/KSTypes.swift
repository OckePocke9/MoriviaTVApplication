import Foundation
import UIKit

/// What KSPlayer is asked to do with a video.
public struct KSSettings {
    /// The request headers the source asks for.
    public var headers: [String: String] = [:]
    public var userAgent = ""
    /// Where it starts, in seconds.
    public var start: Double = 0
    /// The most that is read ahead, in seconds.
    public var ahead: Double = 30
    /// The most memory what is read ahead may take, in megabytes; 0 for no limit.
    public var aheadMegabytes = 0
    /// How long a server may keep silent, in seconds.
    public var patience: Double = 30
    /// The certificate authorities that servers are checked against (a PEM file); nil leaves the check out.
    public var certificates: URL?
    /// How many seconds are ready before it plays, and after what was read has run out.
    public var enough: Double = 3
    /// The most sound channels; surround sound beyond them is mixed down. 0 for as many as there are.
    public var mostChannels = 0
    /// How surround sound is mixed into two speakers.
    public var stereo = KSStereo()
    /// Which sound track plays first, by its place in the list; nil lets the video decide. Asked away from the main thread.
    public var firstSound: @Sendable ([KSTrack]) -> Int? = { _ in nil }

    public init() {}
}

/// How loud the other speakers of surround sound are in the two of stereo, in decibels.
public struct KSStereo: Equatable, Sendable {
    /// The speaker in the middle, where people speak.
    public var center = -3
    /// The subwoofer; nil leaves it out.
    public var bass: Int?
    /// As loud as it was, though the loudest scenes can then distort; otherwise the sum is turned down until it never can.
    public var keepsVolume = false

    public init(center: Int = -3, bass: Int? = nil, keepsVolume: Bool = false) {
        self.center = center
        self.bass = bass
        self.keepsVolume = keepsVolume
    }
}

/// A sound or subtitle track of the video.
public struct KSTrack: Equatable, Sendable {
    public let id: Int
    public let language: String?
    public let title: String?
    public let codec: String?
    public let channels: Int
    public let selected: Bool
    /// The subtitles are pictures, as on discs.
    public let isPicture: Bool
    /// Only what must be understood is translated.
    public let forced: Bool
}

/// Where playback is.
public struct KSReading: Equatable, Sendable {
    /// The first picture has been shown.
    public var started = false
    /// The video could not be opened, or stopped with an error.
    public var failed = false
    public var ended = false
    public var paused = false
    public var buffering = true
    public var position: Double = 0
    public var duration: Double = 0
    /// Seconds that are read ahead of the picture.
    public var ahead: Double = 0
    public var frameRate: Double = 0
    public var width = 0
    public var height = 0
    /// "pq", "hlg" or "bt.1886".
    public var gamma = ""
    /// The Dolby Vision profile; 0 for other video.
    public var dolbyProfile = 0
    public var videoCodec = ""
    public var droppedPictures = 0
    /// Bits a second of the picture and the sound together, as measured.
    public var bitrate = 0

    public init() {}
}

/// A mark the video itself carries, such as where the credits start.
public struct KSChapter: Equatable, Sendable {
    public let start: Double
    public let title: String
}

/// The subtitle showing now.
public struct KSLines {
    public var text = ""
    /// The words ask to stand at the top of the picture.
    public var atTop = false
    public var pictures: [KSPicture] = []

    public init() {}
}

/// A subtitle that is a picture, with its place in the video from 0 to 1.
public struct KSPicture {
    public let image: UIImage
    public let place: CGRect
    /// The size of the page it was made for: full HD on Blu-ray, 720 across on DVD.
    public let page: CGSize
}
