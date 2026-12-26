import AVFoundation

/// How a video's sound is sent out: as a film's, in as many channels as the viewer wants, wherever the Apple TV sends its sound.
@MainActor
enum SoundOutput {
    /// Called as a video opens, before any engine makes a sound.
    static func open(_ settings: ProfileSettings) {
        let session = AVAudioSession.sharedInstance()
        // Long sound is what tvOS sends on to HomePods and other AirPlay speakers in step with the picture.
        try? session.setCategory(.playback, mode: .moviePlayback, policy: .longFormAudio)
        try? session.setSupportsMultichannelContent(true)
        try? session.setActive(true)
        let able: Int = session.maximumOutputNumberOfChannels
        try? session.setPreferredOutputNumberOfChannels(channels(settings, able: able))
        if let out = session.currentRoute.outputs.first { settings.useOutput(key(out.portType.rawValue, out.uid)) }
    }

    /// Called when the video has closed.
    static func close() {
        let session = AVAudioSession.sharedInstance()
        try? session.setPreferredOutputNumberOfChannels(session.maximumOutputNumberOfChannels)
    }

    /// How many channels to send out of the [able] the output takes.
    static func channels(_ settings: ProfileSettings, able: Int) -> Int {
        let wanted: Int = most(settings)
        return wanted == 0 ? able : min(wanted, able)
    }

    /// The most channels the viewer wants; 0 for as many as there are.
    static func most(_ settings: ProfileSettings) -> Int { settings.downmix ? 2 : settings.maxAudioChannels }

    /// What the sound delay of an output is kept under: what kind it is and which one, without the name its owner gave it.
    static func key(_ kind: String, _ id: String) -> String {
        var mark: UInt32 = 2_166_136_261
        for byte in id.utf8 { mark = (mark ^ UInt32(byte)) &* 16_777_619 }
        return kind + ":" + String(mark, radix: 36)
    }
}
