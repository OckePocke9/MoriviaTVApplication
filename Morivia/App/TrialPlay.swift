import AVFoundation
import SwiftUI

/// TRIAL ONLY, never on main: plays a test file in the player asked for, does what the walk asks at set times and writes down
/// what the player says about itself once a second.
enum TrialPlay {
    private static let environment = ProcessInfo.processInfo.environment
    private static let file = "/tmp/morivia-tour/play.txt"

    @MainActor
    static func open(_ app: AppModel) {
        guard let url = environment["MORIVIA_TRIAL_PLAY"] else { return }
        // "key=value;key=value": numbers and true/false are kept as such.
        for part in (environment["MORIVIA_TRIAL_SET"] ?? "").split(separator: ";") {
            let pair = part.split(separator: "=", maxSplits: 1).map(String.init)
            guard pair.count == 2 else { continue }
            if let number = Int(pair[1]) {
                app.settings.set(pair[0], number)
            } else if pair[1] == "true" || pair[1] == "false" {
                app.settings.set(pair[0], pair[1] == "true")
            } else {
                app.settings.set(pair[0], pair[1])
            }
        }
        let name: String = url.components(separatedBy: "/").last ?? url
        let stream = Stream(addon: "Trial", name: name, description: "", url: url, externalUrl: nil, ytId: nil, infoHash: nil, headers: [:], bingeGroup: nil)
        write("=== \(name) in \(environment["MORIVIA_TRIAL_ENGINE"] ?? "the profile's player")")
        app.playing = PlayRequest(stream: stream, title: "Trial film", subtitle: name, engine: environment["MORIVIA_TRIAL_ENGINE"].flatMap(EngineKind.init(rawValue:)))
    }

    private static func write(_ line: String) {
        print("TRIAL \(line)")
        if !FileManager.default.fileExists(atPath: file) { FileManager.default.createFile(atPath: file, contents: nil) }
        guard let handle = FileHandle(forWritingAtPath: file) else { return }
        handle.seekToEndOfFile()
        handle.write(Data((line + "\n").utf8))
        try? handle.close()
    }

    @MainActor
    static func watch(_ engine: PlayerEngine) async {
        guard environment["MORIVIA_TRIAL_PLAY"] != nil else { return }
        // "6 audio 1;9 sub 0": seconds since the picture came, what to do, and with what.
        var steps = (environment["MORIVIA_TRIAL_DO"] ?? "").split(separator: ";").map { $0.split(separator: " ").map(String.init) }
        let begun = Date()
        var came: Date?
        var last = ""
        while !Task.isCancelled {
            if came == nil && engine.hasStarted { came = Date() }
            if let came {
                while let step = steps.first, step.count >= 2, Date().timeIntervalSince(came) >= Double(step[0]) ?? 0 {
                    steps.removeFirst()
                    write("    > " + step.dropFirst().joined(separator: " "))
                    act(engine, step[1], step.count > 2 ? Double(step[2]) ?? 0 : 0)
                }
            }
            let now = state(engine)
            if now != last { write(String(format: "%5.1f ", Date().timeIntervalSince(begun)) + now) }
            last = now
            try? await Task.sleep(for: .seconds(1))
        }
        write("    closed")
    }

    @MainActor
    private static func act(_ engine: PlayerEngine, _ what: String, _ value: Double) {
        let at = Int(value)
        switch what {
        case "audio":
            if engine.kind == .avplayer {
                if let all = engine.audible?.options, all.indices.contains(at) { engine.selectAudio(all[at]) }
            } else if engine.ownSounds.indices.contains(at) { engine.selectOwnSound(engine.ownSounds[at].id) }
        case "sub":
            if engine.kind == .avplayer {
                if let all = engine.legible?.options, all.indices.contains(at) { engine.selectLegible(all[at]) }
            } else if engine.ownSubtitles.indices.contains(at) { engine.selectOwnSubtitle(engine.ownSubtitles[at].id) }
        case "suboff": engine.subtitlesOff()
        case "subdelay": engine.setSubtitleDelay(ms: Int64(at))
        case "audiodelay": engine.setAudioDelay(ms: Int64(at))
        case "seek": engine.seek(toMs: Int64(value * 1000))
        case "speed": engine.setSpeed(Float(value))
        case "toggle": engine.toggle()
        case "aspect": engine.setAspect(AspectMode.allCases[at])
        case "night": engine.setNightLevel(at)
        case "engine": engine.switchTo(EngineKind.allCases[at])
        default: write("    ? \(what)")
        }
    }

    @MainActor
    private static func state(_ engine: PlayerEngine) -> String {
        let session = AVAudioSession.sharedInstance()
        let kind = engine.kind
        func tracks(_ all: [EngineTrack]) -> String {
            all.map { "\($0.selected ? "*" : "")\($0.language ?? "?")/\($0.codec ?? "?")/\($0.channels)" }.joined(separator: " ")
        }
        func options(_ group: AVMediaSelectionGroup?, _ chosen: AVMediaSelectionOption?) -> String {
            (group?.options ?? []).map { "\($0 == chosen ? "*" : "")\($0.extendedLanguageTag ?? "?")" }.joined(separator: " ")
        }
        let sounds = kind == .avplayer ? options(engine.audible, engine.selectedAudible) : tracks(engine.ownSounds)
        let subtitles = kind == .avplayer ? options(engine.legible, engine.selectedLegible) : tracks(engine.ownSubtitles)
        let picture = engine.picture
        let stats = engine.stats
        var parts: [String] = [kind.rawValue]
        parts.append(String(format: "%.1f/%.1f s", engine.position, engine.duration))
        var how: String = engine.hasStarted ? "started" : "not started"
        how += engine.playing ? " playing" : " still"
        if engine.buffering { how += " waiting" }
        if engine.ended { how += " ended" }
        parts.append(how)
        parts.append(String(format: "x%.2f", engine.speed))
        parts.append("picture \(picture.width)x\(picture.height) " + String(format: "%.3f ", picture.frameRate) + picture.gamma)
        parts.append("sound [\(sounds)]")
        parts.append("subtitles [\(subtitles)]")
        parts.append("text \"" + engine.subtitleText.replacingOccurrences(of: "\n", with: " / ") + "\"")
        if !engine.subtitlePictures.isEmpty { parts.append("\(engine.subtitlePictures.count) subtitle pictures") }
        parts.append("chapters \(engine.chapters.count)")
        parts.append("stats [\(stats.video) | \(stats.videoDecoder) | \(stats.audio) | \(stats.audioDecoder)]")
        parts.append("first \(stats.firstFrameMs) ms, stalls \(stats.rebuffers), dropped \(stats.droppedFrames)")
        let outputs: [String] = session.currentRoute.outputs.map(\.portType.rawValue)
        parts.append("out \(outputs.joined(separator: ",")) \(session.outputNumberOfChannels)/\(session.maximumOutputNumberOfChannels)")
        if let note = engine.startNote { parts.append("note " + note) }
        if let problem = engine.problem { parts.append("problem " + problem) }
        if let error = engine.error { parts.append("ERROR " + error) }
        return parts.joined(separator: " | ")
    }
}
