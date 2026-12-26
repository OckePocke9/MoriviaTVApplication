import Foundation
import Observation

/// Settings that belong to one profile, with the shared file name ("morivia_settings_<profile>") and keys,
/// so the account's shared settings mean the same on every TV. Reloaded whenever another profile is chosen.
/// Every setting is read through [revision], so a change shows at once wherever it is used.
@MainActor @Observable
final class ProfileSettings {
    @ObservationIgnored private var prefs: Prefs?
    /// Where the Anime-Skip and IntroDB keys are kept: the profile's own set, or the first profile's while it uses its keys.
    @ObservationIgnored private var keyPrefs: Prefs?
    /// Where every profile's Live TV sources are kept: the first profile's set.
    @ObservationIgnored private var livePrefs: Prefs?
    private(set) var revision = 0

    func loadFor(_ profileId: String, keysFrom: String? = nil, liveFrom: String? = nil) {
        prefs = Self.set(profileId)
        keyPrefs = Self.set(keysFrom ?? profileId)
        livePrefs = Self.set(liveFrom ?? profileId)
        plain = false
        output = ""
        revision += 1
    }

    private static func set(_ profileId: String) -> Prefs { Prefs.named(OwnSettings.prefix + profileId) }

    func deleteFor(_ profileId: String) { Self.set(profileId).clear() }

    /// Signed out, no profile's text settings apply: normal size, Morivia's font. Nothing saved changes.
    func plainText() {
        plain = true
        revision += 1
    }
    @ObservationIgnored private var plain = false

    // MARK: Reading and writing

    func bool(_ key: String, _ fallback: Bool) -> Bool { _ = revision; return prefs?.bool(key, fallback) ?? fallback }
    func int(_ key: String, _ fallback: Int) -> Int { _ = revision; return prefs?.int(key, fallback) ?? fallback }
    func string(_ key: String, _ fallback: String) -> String { _ = revision; return prefs?.string(key) ?? fallback }
    func stringSet(_ key: String) -> Set<String> { _ = revision; return prefs?.stringSet(key) ?? [] }

    func set(_ key: String, _ value: Any?) {
        prefs?.put(key, value)
        revision += 1
    }

    // MARK: Appearance

    var blackBackground: Bool { bool("black_background", false) }
    var blackCards: Bool { bool("black_cards", false) }
    /// All text a size larger, for reading from further away.
    var largeText: Bool { bool("large_text", false) && !plain }
    var iconFollowsTheme: Bool { bool("icon_follows_theme", true) }
    /// The app's typeface: Morivia's own pair, Plus Jakarta Sans everywhere, or the device's.
    var appFont: String { plain ? Self.fontMorivia : string("app_font", Self.fontMorivia) }
    var focusGlow: Bool { bool("focus_glow", false) }
    var sidebarNames: Bool { bool("sidebar_names", false) }
    /// The closed side menu names its icons under them.
    var railLabels: Bool { bool("rail_labels", true) }
    /// Live TV has its tab in the side menu.
    var liveTv: Bool { bool("live_tv", true) }
    /// "Fast navigation": focus jumps without zooming.
    var reduceMotion: Bool { bool("reduce_motion", false) }
    var hiddenDetail: Set<String> { stringSet("hidden_detail") }
    /// The title page has a Trailer button.
    var trailerButton: Bool { bool("trailer_button", true) }
    /// Hero trailers play without sound.
    var heroTrailersMuted: Bool { bool("hero_trailers_muted", true) }
    /// A title page plays its trailer by itself after a moment.
    var trailerAutoplay: Bool { bool("trailer_autoplay", true) }
    var trailerDelaySeconds: Int { int("trailer_delay_seconds", 7) }
    /// The trailer plays behind the page instead of filling the screen.
    var trailerInBackground: Bool { bool("trailer_in_background", false) }
    var trailerPauseOnScroll: Bool { bool("trailer_pause_on_scroll", true) }
    var trailer4k: Bool { bool("trailer_4k", true) }

    /// Shows or hides one part of the title page.
    func showDetail(_ section: String, _ shown: Bool) {
        var hidden: Set<String> = hiddenDetail
        if shown { hidden.remove(section) } else { hidden.insert(section) }
        set("hidden_detail", Array(hidden))
    }

    // MARK: Layout and Home

    var cardSize: String { string("card_size", Self.cardMedium) }
    var landscapeCards: Bool { bool("landscape_cards", false) }
    var posterLabels: Bool { bool("poster_labels", false) }
    /// A small mark on cards of titles in this profile's library.
    var libraryMarks: Bool { bool("library_marks", true) }
    /// The title's trailer plays silently behind the Home hero after resting on it for a moment.
    var heroTrailers: Bool { bool("hero_trailers", false) }
    var showHero: Bool { bool("show_hero", true) }
    var showContinue: Bool { bool("show_continue", true) }
    /// New episodes of followed series as a row on Home.
    /// Favourite live channels as a row on Home.
    var showLiveRow: Bool { bool("show_live_row", true) }
    /// Idle minutes before the Showcase starts; 0 for never.
    var showcaseMinutes: Int { int("showcase_minutes", Self.showcaseDefault) }
    var showCatalogType: Bool { bool("show_catalog_type", true) }
    var showAddonName: Bool { bool("show_addon_name", false) }
    var blurUnwatched: Bool { bool("blur_unwatched", false) }
    var catalogOrder: [String] { string("catalog_order", "").split(separator: "\n").map(String.init).filter { !$0.isEmpty } }
    var hiddenCatalogs: Set<String> { stringSet("hidden_catalogs") }
    /// Catalogs whose titles are featured at the top of Home; none chosen means the first rows.
    var heroCatalogs: Set<String> { stringSet("hero_catalogs") }
    var hideUnreleased: Bool { bool("hide_unreleased", false) }
    /// The featured picture covers the whole screen.
    var fullHero: Bool { bool("full_hero", false) }
    /// Next up follows the furthest episode seen instead of the one just finished.
    var nextFromFurthest: Bool { bool("next_from_furthest", false) }
    var showUnaired: Bool { bool("show_unaired", false) }
    /// When the next episode's card appears.
    var upNextAt: String { string("up_next_at", "end") }
    /// How far back Trakt's paused playback counts for Continue Watching, in days; 0 for all of it.
    var continueDays: Int { int("continue_days", 0) }
    /// Where "More like this" comes from.
    var similarSource: String { string("similar_source", Self.similarAuto) }
    var hiddenServiceLists: Set<String> { stringSet("hidden_service_lists") }
    var homeScreenRow: Bool { bool("home_screen_row", true) }

    /// Changes whenever Home has to be rebuilt for a new arrangement.
    var catalogArrangement: String {
        catalogOrder.joined(separator: ",") + "|" + hiddenCatalogs.sorted().joined(separator: ",") + "|"
            + heroCatalogs.sorted().joined(separator: ",") + "|" + String(hideUnreleased)
    }

    /// Sorts by the viewer's order; catalogs they have not placed keep the add-on order, after the placed ones.
    func arranged<T>(_ items: [T], key: (T) -> String) -> [T] {
        let order = catalogOrder
        return items.enumerated().sorted { a, b in
            let ia = order.firstIndex(of: key(a.element)) ?? Int.max, ib = order.firstIndex(of: key(b.element)) ?? Int.max
            return ia != ib ? ia < ib : a.offset < b.offset
        }.map(\.element)
    }

    func changeCatalogOrder(_ keys: [String]) { set("catalog_order", keys.joined(separator: "\n")) }

    func setCatalogHidden(_ key: String, _ hidden: Bool) {
        var s = hiddenCatalogs
        if hidden { s.insert(key) } else { s.remove(key) }
        set("hidden_catalogs", s)
    }

    func setHeroCatalog(_ key: String, _ featured: Bool) {
        var s = heroCatalogs
        if featured { s.insert(key) } else { s.remove(key) }
        set("hero_catalogs", s)
    }

    func setServiceListHidden(_ key: String, _ hidden: Bool) {
        var s = hiddenServiceLists
        if hidden { s.insert(key) } else { s.remove(key) }
        set("hidden_service_lists", s)
    }

    // MARK: Keys of the profile's own (or the shared ones)

    var animeSkipId: String { _ = revision; return keyPrefs?.string("anime_skip_id") ?? "" }
    var introDbKey: String { _ = revision; return keyPrefs?.string("introdb_key") ?? "" }
    /// An address for posters with {imdb} where the title's IMDb id goes, such as a rating-poster service.
    var posterPattern: String { _ = revision; return keyPrefs?.string("poster_pattern") ?? "" }

    func changeAnimeSkipId(_ v: String) { keyPrefs?.put("anime_skip_id", v.trimmed); revision += 1 }
    func changeIntroDbKey(_ v: String) { keyPrefs?.put("introdb_key", v.trimmed); revision += 1 }
    func changePosterPattern(_ v: String) { keyPrefs?.put("poster_pattern", v.trimmed); revision += 1 }

    /// Empties a profile's own Anime-Skip and IntroDB keys, before it starts using keys of its own.
    func clearKeysOf(_ profileId: String) {
        Self.set(profileId).edit { $0.remove("anime_skip_id").remove("introdb_key") }
        revision += 1
    }

    // MARK: Live TV sources

    private static func liveKey(_ profileId: String) -> String { "live_" + profileId }

    /// A profile's live TV sources and favourite channels; kept under its own id, so profiles never share them.
    func liveData(_ profileId: String) -> JSONObject { parseObject(livePrefs?.string(Self.liveKey(profileId)) ?? "{}") ?? [:] }
    func saveLiveData(_ profileId: String, _ data: JSONObject) { livePrefs?.put(Self.liveKey(profileId), jsonString(data)) }

    /// Copy settings: [to]'s Live TV sources and favourites become [from]'s, in the first profile's set read by its name, so
    /// this also works before any profile has been opened since the app started (393).
    func copyLiveData(from: String, to: String, first: String) {
        let kept = Self.set(first).string(Self.liveKey(from)).flatMap(parseObject) ?? [:]
        Self.set(first).put(Self.liveKey(to), jsonString(kept))
    }

    /// A deleted profile's Live TV sources go from the first profile's set too (392).
    func forgetLiveData(_ profileId: String, first: String) { Self.set(first).remove(Self.liveKey(profileId)) }

    /// The poster from [posterPattern] for an IMDb title, or nil to use the usual one.
    func posterFor(_ id: String) -> String? {
        let pattern = posterPattern
        guard !pattern.trimmed.isEmpty, id.hasPrefix("tt"), pattern.contains("{imdb}") else { return nil }
        return pattern.replacingOccurrences(of: "{imdb}", with: id.substringBefore(":"))
    }

    // MARK: Playback

    var autoplay: String { string("autoplay", Self.autoplayManual) }
    var autoplayRegex: String { string("autoplay_regex", "") }
    var sourceWaitSeconds: Int { int("source_wait", 15) }
    /// Which player opens a source on the Apple TV. Infuse unless the viewer chose otherwise; kept on this TV only.
    var playerChoice: String { string(Self.playerKey, Self.playerExternal) }
    /// The viewer has said which player it is to be.
    var playerChosen: Bool { !string(Self.playerKey, "").isEmpty }
    var autoplayNext: Bool { bool("autoplay_next", true) }
    /// Filters, sorting and the finer points of autoplay.
    var rules: SourceRules { SourceRules.parse(string("source_rules", "")) }
    func changeRules(_ value: SourceRules) { set("source_rules", value.toJson()) }

    /// The add-on and release group last watched of a series, as "addon\ngroup".
    func bingeFor(_ titleId: String) -> String? {
        let v: String = string("binge_\(titleId)", "")
        return v.isEmpty ? nil : v
    }

    /// Keeps the link that started a video and the release group of its series. The links stay on this TV.
    func rememberStart(_ videoId: String, _ titleId: String, _ stream: Stream) {
        guard let prefs else { return }
        if let group = stream.bingeGroup {
            // The newest series are kept, in order, so what goes to the account stays small.
            let order = StoredForm.bingeOrder(StoredForm.lines(prefs.string(StoredForm.bingeOrder)), after: titleId)
            prefs.edit { e in
                e.put("binge_\(titleId)", stream.addon + "\n" + group)
                e.put(StoredForm.bingeOrder, order.kept.joined(separator: "\n"))
                order.dropped.forEach { e.remove("binge_\($0)") }
            }
        }
        if stream.url == nil && !stream.isTorrent { return }
        var links: JSONObject = parseObject(prefs.string("last_links", "{}")) ?? [:]
        let entry: JSONObject = [
            "at": nowMs(), "addon": stream.addon, "name": stream.name, "description": stream.description,
            "url": stream.url ?? "", "infoHash": stream.infoHash ?? "", "fileIdx": stream.fileIdx ?? -1,
            "binge": stream.bingeGroup ?? "", "headers": stream.headers,
        ]
        links[videoId] = entry
        // Only the most recent fifty are kept.
        while links.count > 50 {
            let oldest: String? = links.keys.min { a, b in
                let ta: Int64 = (links[a] as? JSONObject)?.long("at") ?? 0
                let tb: Int64 = (links[b] as? JSONObject)?.long("at") ?? 0
                return ta < tb
            }
            guard let oldest else { break }
            links.removeValue(forKey: oldest)
        }
        prefs.put("last_links", jsonString(links))
    }

    /// The link that played this video last, if it is still young enough.
    func lastLink(_ videoId: String) -> Stream? {
        _ = revision
        guard let prefs, let links = parseObject(prefs.string("last_links", "{}")), let o = links.obj(videoId) else { return nil }
        let age: Int64 = nowMs() - (o.long("at") ?? 0)
        if age > Int64(rules.reuseHours) * 3_600_000 { return nil }
        var headers: [String: String] = [:]
        if let h = o.obj("headers") { for key in h.keys { headers[key] = h.str(key) } }
        let file: Int = o.int("fileIdx") ?? -1
        return Stream(addon: o.str("addon"), name: o.str("name"), description: o.str("description"),
                      url: o.text("url"), externalUrl: nil, ytId: nil, infoHash: o.text("infoHash"),
                      headers: headers, bingeGroup: o.text("binge"), fileIdx: file >= 0 ? file : nil)
    }
    /// Whether torrent (peer-to-peer) sources are played without a debrid account.
    var p2pAllowed: Bool { bool("p2p_allowed", false) }
    var skipIntroAuto: Bool { bool("skip_auto_intro", bool("skip_auto", false)) }
    var skipRecapAuto: Bool { bool("skip_auto_recap", bool("skip_auto", false)) }
    var skipCreditsAuto: Bool { bool("skip_auto_credits", bool("skip_auto", false)) }

    /// Whether this kind of part is jumped over without asking.
    func skipsAutomatically(_ kind: SkipSegment.Kind) -> Bool {
        switch kind {
        case .intro: return skipIntroAuto
        case .recap: return skipRecapAuto
        case .outro: return skipCreditsAuto
        }
    }
    /// A source the player chosen cannot open goes on in another of Morivia's own before another source is tried: KSPlayer first,
    /// then MPV.
    var engineOnFail: Bool { bool("mpv_on_fail", true) }
    var animePlayer: String { string(Self.animePlayerKey, Self.animePlayerSame) }

    /// The engine anime opens in, or nil when anime follows the usual choice.
    func animeEngine(_ meta: MetaDetail?) -> String? {
        guard animePlayer != Self.animePlayerSame, let meta, Self.isAnime(meta) else { return nil }
        return animePlayer
    }

    /// Which of Morivia's own engines opens this title when nothing else decides.
    func engine(for meta: MetaDetail?) -> EngineKind { EngineKind.chosen(animeEngine(meta) ?? playerChoice) ?? .avplayer }

    /// Anime: an anime database id, an "Anime" genre, or Japanese animation.
    static func isAnime(_ meta: MetaDetail) -> Bool {
        if ["kitsu:", "mal:", "anilist:", "anidb:"].contains(where: { meta.id.hasPrefix($0) }) { return true }
        if meta.genres.contains(where: { $0.lowercased() == "anime" }) { return true }
        let animation: Bool = meta.genres.contains { $0.lowercased() == "animation" }
        let japan: Bool = (meta.country ?? "").lowercased().contains("japan")
        return animation && japan
    }
    var matchFrameRate: Bool { bool("match_frame_rate", true) }
    var matchResolution: Bool { bool("match_resolution", false) }
    var nightLevel: Int { int("night_level", 0) }
    var stillWatchingAfter: Int { int("still_watching", 3) }
    var subtitleLanguage: String { string("subtitle_language", Self.languageDefault) }
    var secondSubtitleLanguage: String { string("subtitle_language_2", Self.languageOff) }
    var audioLanguage: String { string("audio_language", Self.languageDefault) }
    var subtitleSize: Int { int("subtitle_size", 100) }
    var subtitleColor: String { string("subtitle_color", Self.subtitleWhite) }
    var subtitleBackground: Bool { bool("subtitle_background", false) }
    var subtitleOutline: Bool { bool("subtitle_outline", true) }
    var subtitleBold: Bool { bool("subtitle_bold", false) }
    var subtitleRaise: Int { int("subtitle_raise", 0) }
    var addonSubtitlesFirst: Bool { bool("addon_subtitles_first", true) }
    var subtitlesPreferredOnly: Bool { bool("subtitles_preferred_only", false) }
    var forcedSubtitles: Bool { bool("forced_subtitles", false) }
    var hideSoundDescriptions: Bool { bool("hide_sdh", false) }
    /// The sound delay: the one kept for where the sound goes now when each output keeps its own, else the shared one.
    var audioDelayMs: Int {
        let shared: Int = int("audio_delay", 0)
        if !delayPerOutput || output.isEmpty { return shared }
        return int("audio_delay_\(output)", shared)
    }
    var volumeBoost: Int { int("volume_boost", 0) }
    var externalSkipTimes: Bool { bool("external_skip_times", true) }
    var mpvDecoding: String { string("mpv_decoding", Self.mpvAuto) }
    var dimControlsOnHdr: Bool { bool("dim_hdr_controls", true) }
    var skipSilence: Bool { bool("skip_silence", false) }
    /// Tunneled playback: picture and sound are handed to the TV together.
    var tunneling: Bool { bool("tunneling", false) }
    /// Each loudspeaker or headset keeps its own sound delay.
    var delayPerOutput: Bool { bool("delay_per_output", false) }
    /// Where the sound goes now, set as a video starts; only used while [delayPerOutput] is on.
    @ObservationIgnored private var output = ""

    /// Called as a video starts: takes up the sound delay kept for where the sound goes now.
    func useOutput(_ key: String) {
        guard delayPerOutput else { return }
        output = key
        revision += 1
    }

    func changeAudioDelay(_ ms: Int) {
        let value: Int = min(max(ms, -2000), 2000)
        let key: String = delayPerOutput && !output.isEmpty ? "audio_delay_\(output)" : "audio_delay"
        set(key, value)
    }

    func changeDelayPerOutput(_ value: Bool) { set("delay_per_output", value) }

    func changeAutoplay(_ mode: String, _ regex: String) {
        prefs?.edit { e in
            e.put("autoplay", mode)
            e.put("autoplay_regex", regex)
        }
        revision += 1
    }

    // Buffers and the network.
    var buffer: BufferChoices {
        // The old switch for a longer buffer becomes four minutes ahead.
        let oldAhead: Int = bool("long_buffer", false) ? 240 : BufferChoices.standardAhead
        var b = BufferChoices()
        b.aheadSeconds = int("buffer_ahead", oldAhead)
        b.startMs = int("buffer_start", 0)
        b.memoryMb = int("buffer_memory", 0)
        b.diskMb = int("buffer_disk", 0)
        b.connections = int("buffer_connections", 1)
        b.chunkMb = int("buffer_chunk", 8)
        return b
    }

    func changeBuffer(_ v: BufferChoices) {
        prefs?.edit { e in
            e.put("buffer_ahead", v.aheadSeconds)
            e.put("buffer_start", v.startMs)
            e.put("buffer_memory", v.memoryMb)
            e.put("buffer_disk", v.diskMb)
            e.put("buffer_connections", v.connections)
            e.put("buffer_chunk", v.chunkMb)
        }
        revision += 1
    }

    // Dolby Vision, HDR10+ and the display.
    var dolbyVision: String { string("dolby_vision", Self.dolbyAuto) }
    var convertProfile5: Bool { bool("dv5_convert", false) }
    var dropHdr10Plus: Bool { bool("drop_hdr10_plus", false) }

    // Decoding and mixing of surround sound.
    var audioDecoders: String { string("audio_decoders", Self.decodersAuto) }
    var maxAudioChannels: Int { int("max_channels", 0) }
    var downmix: Bool { bool("downmix", false) }
    /// Dolby Digital (AC-3) and Dolby Digital Plus go to the TV or receiver undecoded when it takes them.
    var passthrough: Bool { bool("dolby_passthrough", true) }
    var centerLevel: Int { int("mix_center", -3) }
    var lfeLevel: Int { int("mix_lfe", Self.lfeOff) }
    var keepMixVolume: Bool { bool("mix_keep_volume", false) }

    // Subtitles.
    /// ASS/SSA subtitles keep the file's own fonts, colours and positions.
    var assStyles: Bool { bool("ass_styles", true) }
    /// An add-on's subtitle file is matched to the film by itself once, soon after it starts.
    var autoSyncSubtitles: Bool { bool("auto_sync_subtitles", false) }
    /// Styled subtitles are drawn into the picture at the video's size instead of over it at the screen's.
    var assIntoVideo: Bool { bool("ass_into_video", false) }
    /// The player's list shows only the languages chosen here.
    var onlyPreferredSubtitles: Bool { bool("only_preferred_subtitles", false) }

    /// Whether the player's list shows subtitles in [language].
    func listsSubtitle(_ language: String?) -> Bool {
        let wanted: [String] = wantedSubtitleLanguages
        return !onlyPreferredSubtitles || wanted.isEmpty || wanted.contains { Languages.matches(language ?? "", $0) }
    }

    func changeSubtitleStyle(_ v: SubtitleStyle) { set("subtitle_style", v.toJson()) }

    /// How subtitles look goes back to how Morivia comes.
    func resetSubtitleStyle() {
        changeSubtitleStyle(SubtitleStyle())
        set("subtitle_color", Self.subtitleWhite)
        set("subtitle_bold", false)
        set("subtitle_outline", true)
        set("subtitle_background", false)
        set("subtitle_raise", 0)
        set("subtitle_size", 100)
    }

    // MARK: Constants (the shared values)

    static let showcaseDefault = 5
    static let mpvAuto = "auto", mpvDirect = "direct", mpvOff = "off"
    static let similarAuto = "auto", similarTmdb = "tmdb", similarTrakt = "trakt", similarSimkl = "simkl"
    static let subtitleWhite = "white", subtitleYellow = "yellow", subtitleCyan = "cyan", subtitleGreen = "green"
    static let cardSmall = "small", cardMedium = "medium", cardLarge = "large"
    static let autoplayManual = "manual", autoplayFirst = "first", autoplayMatch = "match"
    static let playerInternal = "internal", playerKs = "ksplayer", playerMpv = "mpv", playerExternal = "external", playerAsk = "ask"
    static let animePlayerSame = "same"
    /// The player choices have keys of their own here: the other TVs' choice is between other players.
    static let playerKey = "player_appletv", animePlayerKey = "anime_player_appletv"
    static let fontMorivia = "morivia", fontJakarta = "jakarta", fontDevice = "device"
    static let languageAuto = "auto", languageDefault = "en", languageOff = "off", languageDevice = "device"
    static let decodersDevice = "device", decodersAuto = "auto", decodersApp = "app"
    /// Dolby Vision handling (the shared `DolbyVision` values).
    static let dolbyAuto = "auto", dolbyBase = "base", dolbyConvert = "convert", dolbyPass = "pass", dolbyStrip = "strip"
    /// The LFE level that leaves the low-frequency channel out of a stereo mix.
    static let lfeOff = -100
}

/// The profile's choices about buffering and the network, kept under the same keys on every TV.
struct BufferChoices: Equatable, Sendable {
    /// How many seconds are kept ready ahead of the picture.
    var aheadSeconds = BufferChoices.standardAhead
    /// How much has to be ready before the picture starts, 0 for the player's own choice.
    var startMs = 0
    /// Most memory the buffer may take, in MB, 0 to let Morivia decide.
    var memoryMb = 0
    /// Room on the device's storage for what has been downloaded of the film, in MB, 0 for none.
    var diskMb = 0
    /// How many pieces of a file are downloaded at the same time.
    var connections = 1
    var chunkMb = 8

    static let standardAhead = 50
}

extension SubtitleStyle {
    /// The same JSON on every TV (`SubtitleStyle.toJson`).
    func toJson() -> String {
        let o: JSONObject = [
            "font": font, "textAlpha": textAlpha, "outlineColor": outlineColor, "outlineWidth": outlineWidth,
            "backColor": backColor, "backAlpha": backAlpha, "corner": corner, "shadow": shadow,
            "hdrColor": hdrColor, "hdrBrightness": hdrBrightness
        ]
        return jsonString(o)
    }
}
