import Foundation

/**
 * The engines Morivia plays videos with. Apple's own AVPlayer shows Dolby Vision and passes Dolby Atmos on, but opens only MP4,
 * MOV and HLS. KSPlayer opens nearly every file. MPV stands in reserve, and plays the films inside disc images.
 */
enum EngineKind: String, CaseIterable, Sendable {
    case avplayer, ksplayer, mpv

    /// The engine's own name, the same in every language.
    var name: String {
        switch self {
        case .avplayer: return "AVPlayer"
        case .ksplayer: return "KSPlayer"
        case .mpv: return "MPV"
        }
    }

    /// The player choice in Settings that stands for it.
    var choice: String {
        switch self {
        case .avplayer: return ProfileSettings.playerInternal
        case .ksplayer: return ProfileSettings.playerKs
        case .mpv: return ProfileSettings.playerMpv
        }
    }

    /// The engine a player choice stands for; nil for another app, "Ask every time" and "Same as other titles".
    static func chosen(_ choice: String) -> EngineKind? { allCases.first { $0.choice == choice } }

    /// "Play with KSPlayer".
    var playWith: String { self == .mpv ? L("player_switch_mpv") : L("player_play_with", name) }

    /// The engines as rows of a chooser.
    static var choices: [Choice] { allCases.map { Choice(id: $0.choice, label: $0.name) } }
}

/// A sound, subtitle or video track of the video, as an engine beside AVPlayer lists it.
struct EngineTrack: Equatable {
    let id: Int
    let type: String
    let language: String?
    let title: String?
    let codec: String?
    let channels: Int
    let selected: Bool
    /// Added from outside the video, such as an add-on's subtitle file.
    let external: Bool
    let forced: Bool
    /// The video marks it as the one to show when nothing else is asked for.
    let isDefault: Bool
}

/// Where playback is.
struct EngineState: Equatable {
    /// The first picture has been shown.
    var started = false
    var positionMs: Int64 = 0
    var durationMs: Int64 = 0
    var paused = false
    var buffering = true
    var ended = false
    var frameRate: Double = 0
    var height: Int = 0
    var width: Int = 0
    var hdr = false
    /// The picture's transfer: "pq", "hlg", "bt.1886" and so on.
    var gamma = ""
}

/// An engine beside AVPlayer: it reads the file itself and tells what is in it.
@MainActor
protocol OwnEngine: AnyObject {
    var kind: EngineKind { get }
    func setPaused(_ paused: Bool)
    func seek(toMs ms: Int64)
    func setSpeed(_ speed: Float)
    func selectAudio(_ id: Int)
    /// Nil turns the video's own subtitles off.
    func selectSubtitle(_ id: Int?)
    func setSubtitleDelay(ms: Int64)
    func setAudioDelay(ms: Int64)
    /// Extra loudness in decibels.
    func setBoost(_ decibels: Int)
    /// How the picture fills the screen; [zoom] is a power of two, 0 for none.
    func setPicture(stretch: Bool, fill: Bool, zoom: Double)
    func release()
}

/// Which engine plays a file, and which one takes over from another.
enum EngineChoice {
    /// The kinds of file AVPlayer opens, and those it never does.
    private static let openedByAVPlayer: Set<String> = ["mp4", "m4v", "mov", "qt", "3gp", "m3u8", "m3u"]
    private static let closedToAVPlayer: Set<String> = [
        "mkv", "mk3d", "webm", "avi", "divx", "wmv", "asf", "flv", "f4v", "mpg", "mpeg", "vob", "ts", "m2ts", "mts", "tp", "rm", "rmvb",
        "ogm", "ogv", "mpd", "iso", "img",
    ]
    /// Endings that mean something else in a release's name, such as TS for a film copied in a cinema.
    private static let unclearInNames: Set<String> = ["ts", "tp", "rm", "qt", "img"]

    /// The file's kind, such as "mkv": from its link, else from what the add-on writes about it. Nil when neither tells.
    static func fileType(_ link: String, _ stated: [String] = []) -> String? {
        let known: Set<String> = openedByAVPlayer.union(closedToAVPlayer)
        // The path's end, then the values a link carries, such as ?file=Film.mkv.
        let afterHost: String = link.components(separatedBy: "://").last ?? link
        let path: String = afterHost.substringBefore("#").substringBefore("?")
        if path.contains("/"), let found = ending(path), known.contains(found) { return found }
        let query: String = afterHost.contains("?") ? afterHost.substringAfter("?") : ""
        for part in query.components(separatedBy: "&") {
            if let found = ending(part), known.contains(found) { return found }
        }
        let clear: Set<String> = known.subtracting(unclearInNames)
        for text in stated {
            for word in text.components(separatedBy: .whitespacesAndNewlines) {
                if let found = ending(word), clear.contains(found) { return found }
            }
        }
        return nil
    }

    private static func ending(_ text: String) -> String? {
        let plain: String = (text.removingPercentEncoding ?? text).trimmingCharacters(in: CharacterSet(charactersIn: "\"'()[]{}<>,;/ "))
        guard let dot = plain.lastIndex(of: ".") else { return nil }
        let found: String = plain[plain.index(after: dot)...].lowercased()
        return found.isEmpty || found.count > 5 ? nil : found
    }

    /// AVPlayer can never open this kind of file.
    static func closed(_ type: String?) -> Bool { type.map { closedToAVPlayer.contains($0) } ?? false }

    /**
     * The engine a video starts in. One that AVPlayer cannot open goes to KSPlayer at once when others may take over
     * ([takesOver]), and so does one that is [closed] to it for another reason. A disc image's film is read by MPV, and a party
     * stays with an engine that can keep in step.
     */
    static func first(_ wanted: EngineKind, type: String?, takesOver: Bool, closed: Bool = false, disc: Bool = false, party: Bool = false) -> EngineKind {
        if disc { return wanted == .avplayer ? .mpv : wanted }
        if party && wanted == .mpv { return Self.closed(type) ? .ksplayer : .avplayer }
        if wanted == .avplayer && (closed || Self.closed(type)) && takesOver { return .ksplayer }
        return wanted
    }

    /// The add-on says the video is in HDR10+.
    static func saysHdr10Plus(_ stated: [String]) -> Bool {
        stated.contains { $0.range(of: #"\bhdr10(\+|p\b|plus\b)"#, options: [.regularExpression, .caseInsensitive]) != nil }
    }

    /// The engine that has a go after those in [tried] could not open the video; nil when none is left.
    static func next(after tried: Set<EngineKind>, type: String?, disc: Bool = false, party: Bool = false) -> EngineKind? {
        [EngineKind.ksplayer, .mpv, .avplayer].first { kind in
            if tried.contains(kind) { return false }
            switch kind {
            case .avplayer: return !closed(type) && !disc
            case .ksplayer: return true
            case .mpv: return !party
            }
        }
    }

    /// The other engines the viewer can choose for the video.
    static func others(than kind: EngineKind, type: String?, disc: Bool = false, party: Bool = false) -> [EngineKind] {
        EngineKind.allCases.filter { other in
            switch other {
            case kind: return false
            case .avplayer: return !closed(type) && !disc
            case .ksplayer: return true
            case .mpv: return !party
            }
        }
    }

    /**
     * Where a video with Dolby Vision [profile] belongs when the engine playing it cannot do what is asked; nil to stay.
     * AVPlayer shows Dolby Vision as it is and cannot leave it out: the HDR10 picture under it is KSPlayer's to show. Profile 5
     * has no picture under it: where the TV or the engine cannot show Dolby Vision, MPV works its colours out.
     */
    static func dolby(_ profile: Int, in kind: EngineKind, plan: VideoPlan, asked choice: String, decodes: Bool, type: String?,
                      tried: Set<EngineKind> = [], party: Bool = false) -> EngineKind? {
        let mpv: EngineKind? = party || tried.contains(.mpv) ? nil : .mpv
        switch kind {
        case .avplayer:
            if plan.asBaseLayer { return profile == 5 || tried.contains(.ksplayer) ? mpv : .ksplayer }
            let kept: Bool = choice == DolbyVision.pass || choice == DolbyVision.strip
            return profile == 5 && !decodes && !kept ? mpv : nil
        case .ksplayer:
            guard profile == 5 else { return nil }
            if decodes && !closed(type) && type != nil && !plan.asBaseLayer && !tried.contains(.avplayer) { return .avplayer }
            return mpv
        case .mpv:
            return nil
        }
    }
}

// MARK: Tracks

/// A subtitle track of the video itself, for deciding which one shows.
struct OwnSubtitle: Equatable {
    let language: String?
    var forced = false
    /// The video marks it as its own choice.
    var isDefault = false
    var selected = false
}

/// What shows by itself when a video starts.
enum FirstSubtitle: Equatable {
    /// What the engine shows already.
    case keep
    case off
    /// The video's own track, by its place among them.
    case own(Int)
    case addon(AddonSubtitle)
}

/**
 * The subtitle a video starts with. [wanted] are the profile's languages, the first choice first. With [onlyForced] and the
 * sound already in the first of them, only the words the video forces on show. Otherwise the first language that an add-on or
 * the video has is taken: from the add-on when [addonsFirst], else from the video. With neither language anywhere, the track
 * the video marks as its own choice shows when it states no language, as on home-made files.
 */
func firstSubtitle(wanted: [String], heard: String?, own: [OwnSubtitle], addons: [AddonSubtitle], addonsFirst: Bool,
                   onlyForced: Bool) -> FirstSubtitle {
    guard let first = wanted.first else { return .keep }
    if onlyForced, let heard, Languages.matches(heard, first) {
        return own.firstIndex { $0.forced && Languages.matches($0.language, first) }.map { .own($0) } ?? .off
    }
    for language in wanted {
        let place: Int? = ownSubtitle(in: language, own)
        if let place, !addonsFirst { return .own(place) }
        if let file = addons.first(where: { Languages.matches($0.lang, language) }) { return .addon(file) }
        if let place { return .own(place) }
    }
    if own.contains(where: { $0.selected }) { return .keep }
    return own.firstIndex { $0.isDefault && Languages.unstated($0.language) }.map { .own($0) } ?? .keep
}

/// The video's own track in a language: the one showing, else a whole one before one with only the forced words.
func ownSubtitle(in language: String, _ own: [OwnSubtitle]) -> Int? {
    let places: [Int] = own.indices.filter { Languages.matches(own[$0].language, language) }
    return places.first { own[$0].selected } ?? places.first { !own[$0].forced } ?? places.first
}

/// A track the viewer chose, found again when another engine takes over: engines name tracks in ways of their own.
struct TrackPick: Equatable {
    let place: Int
    let language: String?

    /// Its place among the other engine's tracks: at the same place when the language is the same, else the first in it.
    func among(_ languages: [String?]) -> Int? {
        if languages.indices.contains(place), Languages.same(languages[place], language) { return place }
        return Languages.unstated(language) ? nil : languages.firstIndex { Languages.same($0, language) }
    }
}
