import AVFoundation
import AVKit
import CoreMedia
import UIKit

/**
 * Matching the TV's refresh rate (and dynamic range) to the video, so that a 24 fps film is not shown unevenly on a
 * 60 Hz picture. On tvOS the system picks the display mode itself from the criteria the app states, when the
 * viewer has Match Content turned on in the Apple TV's settings.
 */
enum FrameRate {
    private static let common: [Double] = [23.976, 24, 25, 29.97, 30, 48, 50, 59.94, 60]

    /// The usual frame rate behind these frame times (microseconds, in order), or 0 when they show none.
    static func fromTimes(_ times: [Int64]) -> Double {
        if times.count < 2 { return 0 }
        var steps: [Int64] = []
        for i in 0..<(times.count - 1) { steps.append(times[i + 1] - times[i]) }
        let middle: Int64 = steps.sorted()[steps.count / 2]
        if middle <= 0 { return 0 }
        // A dropped frame leaves a double step; such steps are left out of the average.
        let usual: [Int64] = steps.filter { $0 > middle * 3 / 4 && $0 < middle * 5 / 4 }
        let sum: Int64 = usual.reduce(0, +)
        if sum <= 0 { return 0 }
        let rate: Double = 1_000_000.0 * Double(usual.count) / Double(sum)
        guard let near = common.min(by: { abs($0 - rate) < abs($1 - rate) }) else { return 0 }
        return abs(near - rate) < near * 0.01 ? near : 0
    }
}

/// The light range of a picture, as the display is asked for it.
enum VideoRange: Equatable, Sendable {
    case sdr, hdr10, hlg, dolbyVision

    /// From mpv's `video-params/gamma` ("pq", "hlg", ...); Dolby Vision is told by the codec.
    static func of(gamma: String, dolbyVision: Bool) -> VideoRange {
        if dolbyVision { return .dolbyVision }
        if gamma == "pq" { return .hdr10 }
        if gamma == "hlg" { return .hlg }
        return .sdr
    }
}

/**
 * Asks the TV for a display mode that fits the video: its frame rate and its light range. A frame rate of zero
 * with a standard range gives the display back.
 */
@MainActor
enum DisplayMatch {
    static func apply(frameRate: Double, height: Int, width: Int, range: VideoRange,
                      matchFrameRate: Bool, matchResolution: Bool) {
        if !matchFrameRate && !matchResolution {
            reset()
            return
        }
        // With the picture size to match too, it waits for the size, so the TV switches once instead of twice.
        if matchResolution && height <= 0 && frameRate > 0 { return }
        let rate: Double = matchFrameRate ? frameRate : 0
        if rate <= 0 && range == .sdr {
            reset()
            return
        }
        guard let manager = displayManager() else { return }
        guard let format = formatDescription(range: range, width: width, height: height) else { return }
        let criteria = AVDisplayCriteria(refreshRate: Float(rate), formatDescription: format)
        manager.preferredDisplayCriteria = criteria
    }

    /// Changes the TV to what a video asks for, and waits until it shows a picture again.
    static func change(to criteria: AVDisplayCriteria) async {
        guard let manager = displayManager(), available else { return }
        manager.preferredDisplayCriteria = criteria
        // The change is told of a moment after it was asked for.
        try? await Task.sleep(for: .milliseconds(100))
        await settled()
    }

    /// Waits while the TV is changing mode, at most a few seconds.
    static func settled() async {
        for _ in 0..<longestSwitch where switching {
            try? await Task.sleep(for: .milliseconds(100))
        }
    }

    /// Tenths of a second a TV may need to change its mode.
    private static let longestSwitch = 60

    /// Gives the display back to the TV's own mode, when the player closes.
    static func reset() {
        displayManager()?.preferredDisplayCriteria = nil
    }

    /// True while the TV is changing mode; the picture is best held until it is done.
    static var switching: Bool { displayManager()?.isDisplayModeSwitchInProgress ?? false }

    /// False when the viewer has Match Content turned off in the Apple TV's settings, so asking does nothing.
    static var available: Bool { displayManager()?.isDisplayCriteriaMatchingEnabled ?? false }

    private static func displayManager() -> AVDisplayManager? {
        let scenes: [UIWindowScene] = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
        for scene in scenes {
            let key: UIWindow? = scene.windows.first { $0.isKeyWindow }
            if let window = key ?? scene.windows.first { return window.avDisplayManager }
        }
        return nil
    }

    /// A stand-in description of the video that carries what the display needs: codec, size and light range.
    private static func formatDescription(range: VideoRange, width: Int, height: Int) -> CMVideoFormatDescription? {
        var extensions: [String: Any] = [:]
        let primaries: String = kCMFormatDescriptionColorPrimaries_ITU_R_2020 as String
        let matrix: String = kCMFormatDescriptionYCbCrMatrix_ITU_R_2020 as String
        switch range {
        case .sdr:
            extensions[kCMFormatDescriptionExtension_ColorPrimaries as String] = kCMFormatDescriptionColorPrimaries_ITU_R_709_2 as String
            extensions[kCMFormatDescriptionExtension_TransferFunction as String] = kCMFormatDescriptionTransferFunction_ITU_R_709_2 as String
            extensions[kCMFormatDescriptionExtension_YCbCrMatrix as String] = kCMFormatDescriptionYCbCrMatrix_ITU_R_709_2 as String
        case .hdr10, .dolbyVision:
            extensions[kCMFormatDescriptionExtension_ColorPrimaries as String] = primaries
            extensions[kCMFormatDescriptionExtension_TransferFunction as String] = kCMFormatDescriptionTransferFunction_SMPTE_ST_2084_PQ as String
            extensions[kCMFormatDescriptionExtension_YCbCrMatrix as String] = matrix
        case .hlg:
            extensions[kCMFormatDescriptionExtension_ColorPrimaries as String] = primaries
            extensions[kCMFormatDescriptionExtension_TransferFunction as String] = kCMFormatDescriptionTransferFunction_ITU_R_2100_HLG as String
            extensions[kCMFormatDescriptionExtension_YCbCrMatrix as String] = matrix
        }
        let codec: CMVideoCodecType = range == .dolbyVision ? kCMVideoCodecType_DolbyVisionHEVC : kCMVideoCodecType_HEVC
        let w: Int32 = Int32(clamping: width > 0 ? width : 1920)
        let h: Int32 = Int32(clamping: height > 0 ? height : 1080)
        var format: CMVideoFormatDescription?
        let status: OSStatus = CMVideoFormatDescriptionCreate(
            allocator: kCFAllocatorDefault,
            codecType: codec,
            width: w,
            height: h,
            extensions: extensions as CFDictionary,
            formatDescriptionOut: &format
        )
        return status == noErr ? format : nil
    }
}
