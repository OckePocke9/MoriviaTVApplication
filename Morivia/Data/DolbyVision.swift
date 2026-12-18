import Foundation
import AVFoundation
import CoreMedia
import VideoToolbox

/// What happens to the Dolby Vision and HDR10+ metadata of one video track.
struct VideoPlan: Equatable {
    /// libdovi's mode when the metadata is rewritten to profile 8.1, otherwise nil.
    var convertMode: Int? = nil
    var dropMetadata = false
    var dropEnhancement = false
    var dropHdr10Plus = false

    /// The track is played as plain HEVC: the HDR10 (or SDR) picture without Dolby Vision.
    var asBaseLayer: Bool { dropMetadata }
    var changesNothing: Bool { convertMode == nil && !dropMetadata && !dropEnhancement && !dropHdr10Plus }
}

/**
 * The profile's Dolby Vision choices and the rules that decide what is done with a Dolby Vision track. The same
 * values and rules on every Morivia TV. AVPlayer cannot rewrite a track on its way to the decoder, so on the
 * Apple TV a track that should lose its Dolby Vision is played by MPV with the Dolby Vision metadata left out.
 */
enum DolbyVision {
    static let auto = "auto"
    static let base = "base"
    static let convert = "convert"
    static let pass = "pass"
    static let strip = "strip"

    /// libdovi's modes: profile 7 to 8.1, and profile 5 to 8.1.
    static let fromProfile7 = 2
    static let fromProfile5 = 3

    /// The profile in a codecs name such as "dvhe.07.06".
    static func profileOf(_ codecs: String?) -> Int? {
        guard let codecs else { return nil }
        let parts: [String] = codecs.components(separatedBy: ".")
        guard parts.count >= 2, parts[0].hasPrefix("dv") else { return nil }
        return Int(parts[1])
    }

    /// The same codecs name for profile 8, keeping the level.
    static func asProfile8(_ codecs: String) -> String {
        let parts: [String] = codecs.components(separatedBy: ".")
        guard let first = parts.first else { return codecs }
        return ([first, "08"] + parts.dropFirst(2)).joined(separator: ".")
    }

    /**
     * Decides for a track. [profile] is nil for video without Dolby Vision. [tvShows] says the screen handles
     * Dolby Vision, [decodes7] and [decodes8] what the device's decoders take.
     */
    static func plan(profile: Int?, choice: String, convert5: Bool, dropHdr10Plus: Bool,
                     tvShows: Bool, decodes7: Bool, decodes8: Bool, canConvert: Bool) -> VideoPlan {
        let baseLayer = VideoPlan(dropMetadata: true, dropEnhancement: true)
        let to81 = VideoPlan(convertMode: fromProfile7, dropEnhancement: true)
        var result = VideoPlan()
        switch profile {
        case .none:
            result = VideoPlan()
        case .some(5):
            // Profile 5 has no picture to fall back on, so it is only changed when asked.
            if choice == strip {
                result = baseLayer
            } else if convert5 && canConvert && choice != pass {
                result = VideoPlan(convertMode: fromProfile5)
            }
        case .some(4), .some(7), .some(8):
            // Profiles built on H.264 and AV1 are left to the decoder.
            let number: Int = profile ?? 0
            switch choice {
            case pass:
                result = VideoPlan()
            case base, strip:
                result = baseLayer
            case convert:
                if number != 7 {
                    result = VideoPlan()
                } else {
                    result = canConvert ? to81 : baseLayer
                }
            default:
                if number == 7 && tvShows && decodes7 {
                    result = VideoPlan()
                } else if number == 7 && tvShows && decodes8 && canConvert {
                    result = to81
                } else if number == 8 && tvShows && decodes8 {
                    result = VideoPlan()
                } else {
                    result = baseLayer
                }
            }
        default:
            result = VideoPlan()
        }
        result.dropHdr10Plus = dropHdr10Plus
        return result
    }

    /// What was done with the video's Dolby Vision, for the playback report: "dvh1.08.06 → HDR10".
    static func decision(codecs: String?, profile: Int?, plan: VideoPlan) -> String {
        let named: String = codecs ?? profile.map { String($0) } ?? "?"
        let result: String
        if plan.asBaseLayer {
            result = "HDR10"
        } else if plan.convertMode != nil {
            result = "Dolby Vision 8"
        } else {
            result = "Dolby Vision " + (profile.map { String($0) } ?? "?")
        }
        return named + " → " + result
    }

    // MARK: Reading a track

    /// What a video track says about its Dolby Vision: the profile and a codecs name, or nil for other video.
    /// The profile comes from the track's Dolby Vision configuration record (dvcC, dvvC or dvwC).
    static func read(_ format: CMFormatDescription) -> (profile: Int, codecs: String)? {
        let extensionKey: CFString = kCMFormatDescriptionExtension_SampleDescriptionExtensionAtoms
        let atoms: [String: Any]? = CMFormatDescriptionGetExtension(format, extensionKey: extensionKey) as? [String: Any]
        var record: Data?
        for name in ["dvcC", "dvvC", "dvwC"] where record == nil {
            record = atoms?[name] as? Data
        }
        guard let record, record.count >= 4 else { return nil }
        let bytes: [UInt8] = [UInt8](record)
        let profile: Int = Int(bytes[2] >> 1)
        let level: Int = (Int(bytes[2] & 1) << 5) | Int(bytes[3] >> 3)
        let subtype: FourCharCode = CMFormatDescriptionGetMediaSubType(format)
        let prefix: String = subtype == kCMVideoCodecType_DolbyVisionHEVC ? "dvh1" : "dvhe"
        let codecs: String = prefix + "." + String(format: "%02ld.%02ld", profile, level)
        return (profile, codecs)
    }
}

/// What the screen and the decoders can do with Dolby Vision. The Apple TV 4K decodes profiles 5 and 8 in
/// hardware; no Apple TV decodes the second layer of profile 7, and libdovi (which converts it) is not in the app.
struct DolbySupport {
    let screen: Bool
    let profile7: Bool
    let profile8: Bool
    let canConvert: Bool

    static func current() -> DolbySupport {
        let screen: Bool = AVPlayer.eligibleForHDRPlayback && AVPlayer.availableHDRModes.contains(.dolbyVision)
        let hevc: Bool = VTIsHardwareDecodeSupported(kCMVideoCodecType_HEVC)
        return DolbySupport(screen: screen, profile7: false, profile8: hevc, canConvert: false)
    }

    /// The device decodes Dolby Vision itself, so profile 5 comes out in the right colours on any screen.
    var decodesDolby: Bool { profile8 }
}

extension ProfileSettings {
    /// The profile's Dolby Vision choice for this source: the HDR10 base layer when the viewer set this file to play
    /// without Dolby Vision.
    func dolbyChoice(_ identity: String) -> String {
        withoutDolby(identity) ? DolbyVision.base : dolbyVision
    }

    /// Files the viewer chose to play without Dolby Vision (as HDR10), by source; at most the last 200. Kept as
    /// the source's identity as a Java string hash, the same on every TV.
    func withoutDolby(_ identity: String) -> Bool {
        stringSet("no_dolby").contains(String(javaStringHash(identity)))
    }

    func setWithoutDolby(_ identity: String, _ value: Bool) {
        let key: String = String(javaStringHash(identity))
        var now: [String] = Array(stringSet("no_dolby")).filter { $0 != key }
        if value { now.append(key) }
        set("no_dolby", Array(now.suffix(200)))
    }
}

/// Java's String.hashCode, so a key written here means the same on the account's other TVs.
private func javaStringHash(_ text: String) -> Int32 {
    var hash: Int32 = 0
    for unit in text.utf16 {
        hash = hash &* 31 &+ Int32(unit)
    }
    return hash
}
