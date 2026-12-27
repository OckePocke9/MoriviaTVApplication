import XCTest

/**
 * Walks through the app with the remote and keeps a picture of every page and a line about what has focus. For looking a build
 * over without an Apple TV; it is never part of the app.
 */
final class Tour: XCTestCase {
    private let app = XCUIApplication()
    private static let folder = URL(fileURLWithPath: "/tmp/morivia-tour")
    private static var count = 0

    override func setUp() {
        super.setUp()
        continueAfterFailure = true
        try? FileManager.default.createDirectory(at: Self.folder, withIntermediateDirectories: true)
        app.launchArguments = ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
    }

    // MARK: The remote

    private func press(_ button: XCUIRemote.Button, _ times: Int = 1, wait: TimeInterval = 0.7) {
        for _ in 0..<times {
            XCUIRemote.shared.press(button)
            pause(wait)
        }
    }

    private func pause(_ seconds: TimeInterval) { RunLoop.current.run(until: Date().addingTimeInterval(seconds)) }

    /// What has focus: its words and where it is.
    private var focus: (label: String, frame: CGRect) {
        let one = app.descendants(matching: .any).matching(NSPredicate(format: "hasFocus == true")).firstMatch
        guard one.exists else { return ("(nothing)", .zero) }
        let label = one.label
        if !label.isEmpty { return (label, one.frame) }
        let words = one.descendants(matching: .staticText).allElementsBoundByIndex.prefix(3).map(\.label).joined(separator: " / ")
        return (words.isEmpty ? "(no words) \(one.elementType.rawValue)" : words, one.frame)
    }

    private func write(_ line: String) {
        let file = Self.folder.appendingPathComponent("tour.txt")
        let data = Data((line + "\n").utf8)
        if let handle = try? FileHandle(forWritingTo: file) {
            handle.seekToEndOfFile()
            handle.write(data)
            try? handle.close()
        } else {
            try? data.write(to: file)
        }
    }

    /// Keeps a picture and says what has focus.
    private func look(_ name: String, picture: Bool = true) {
        Self.count += 1
        let number = String(format: "%03d", Self.count)
        let now = focus
        let place = "x \(Int(now.frame.minX)) y \(Int(now.frame.minY)) w \(Int(now.frame.width)) h \(Int(now.frame.height))"
        write("\(number) \(name) | \(now.label.replacingOccurrences(of: "\n", with: " ")) | \(place) | running \(app.state == .runningForeground)")
        if picture && app.state == .runningForeground {
            let data = XCUIScreen.main.screenshot().pngRepresentation
            try? data.write(to: Self.folder.appendingPathComponent("\(number)-\(name).png"))
        }
    }

    /// Presses [button] until what has focus says [words].
    @discardableResult
    private func seek(_ words: String, _ button: XCUIRemote.Button, most: Int = 14) -> Bool {
        for _ in 0...most {
            if focus.label.localizedCaseInsensitiveContains(words) { return true }
            press(button, wait: 0.45)
        }
        write("--- not found: \(words)")
        return false
    }

    /// Types only when a keyboard is up, so a page that did not open one does not end the walk.
    private func type(_ text: String) {
        guard focus.label == "Keyboard" || app.keyboards.count > 0 else { return write("--- no keyboard for: \(text)") }
        app.typeText(text)
        pause(1)
    }

    /// Presses [button] [times] and writes what has focus after each press.
    private func steps(_ name: String, _ button: XCUIRemote.Button, _ times: Int, wait: TimeInterval = 0.7) {
        for step in 1...times {
            press(button, wait: wait)
            look("\(name)-\(step)", picture: false)
        }
    }

    /// Opens the app with something to show and waits until its page is there: Home, or the tab asked for.
    private func openApp(_ tab: String? = nil) {
        app.launchEnvironment["MORIVIA_TRIAL_ADDON"] = "https://v3-cinemeta.strem.io/manifest.json"
        app.launchEnvironment["MORIVIA_TRIAL_TAB"] = tab
        app.launch()
        pause(10)
    }

    /// A page opened by itself can leave focus in the menu: Right goes into the page.
    private func intoPage() {
        look("focus-first", picture: false)
        if focus.frame.maxX < 200 || focus.label == "(nothing)" { press(.right, wait: 1.2) }
        look("focus-in-page", picture: false)
    }

    // MARK: The walk

    func test1MenuSteps() {
        openApp()
        seek("Without", .down, most: 3)
        press(.select, wait: 4)
        press(.select, wait: 4)
        press(.select, wait: 14)
        look("home")
        press(.left, 3, wait: 0.8)
        look("menu-open")
        steps("menu-down", .down, 9)
        look("menu-after-down")
        press(.left, 3, wait: 0.8)
        look("menu-open-again")
        steps("menu-up", .up, 9)
        look("menu-after-up")
        press(.right, wait: 1)
        look("menu-left-behind")
    }

    func test9zNewProfile() {
        openApp()
        press(.left, 3, wait: 0.8)
        press(.up, 9, wait: 0.6)
        look("menu-profile")
        press(.select, wait: 4)
        look("who")
        seek("Add profile", .right, most: 3)
        press(.select, wait: 4)
        look("editor")
        if focus.label != "Keyboard" { press(.select, wait: 2) }
        type("Nora")
        look("editor-typed")
        press(.down, 4, wait: 0.5)
        look("editor-done")
        press(.select, wait: 2)
        look("editor-named")
        steps("editor-down", .down, 12, wait: 0.5)
        look("editor-bottom")
        if !seek("Save", .left, most: 3) { seek("Save", .down, most: 4) }
        press(.select, wait: 5)
        look("who-with-new")
        press(.select, wait: 6)
        look("into-new")
    }

    func test3Search() {
        openApp("SEARCH")
        look("search")
        // Opened by itself the page leaves focus in the menu: Right goes into it.
        if focus.label != "Movies and series" { press(.right, wait: 1) }
        look("search-in")
        press(.select, wait: 2)
        look("search-keyboard")
        type("batman")
        look("search-typed")
        // "done" keeps the words; Menu takes them back.
        press(.down, 4, wait: 0.5)
        press(.select, wait: 5)
        look("search-found")
        press(.down, wait: 1)
        look("search-down-1")
        press(.right, 2, wait: 0.5)
        press(.down, 2, wait: 1)
        look("search-down-3")
        press(.select, wait: 5)
        look("search-title")
        press(.menu, wait: 2)
        look("search-after-title")
    }

    /// OK on Search in the open menu: the page is to come and take focus. Written every tenth of a second or so.
    func test2SearchFromTheMenu() {
        openApp()
        press(.left, 3, wait: 0.8)
        seek("Search", .down, most: 3)
        look("menu-on-search")
        XCUIRemote.shared.press(.select)
        for step in 1...10 { look("menu-search-ok-\(step)", picture: false) }
        look("menu-search-page")
    }

    /// A series' page from top to bottom, an episode's menu, the ratings, a name searched for, and Back all the way.
    func test8SeriesTitle() {
        openApp("SERIES")
        intoPage()
        press(.down, 2, wait: 1)
        look("title-from")
        XCUIRemote.shared.press(.select)
        for step in 1...6 { look("title-opens-\(step)", picture: step % 2 == 0) }
        pause(3)
        look("title")
        steps("title-buttons", .right, 6, wait: 0.5)
        look("title-last-button")
        press(.down, wait: 1.2)
        look("title-seasons")
        press(.right, 2, wait: 0.6)
        press(.select, wait: 1.5)
        look("title-season-picked")
        press(.down, wait: 1.2)
        look("title-ratings-chip")
        press(.select, wait: 4)
        look("title-ratings")
        press(.up, wait: 0.8)
        look("title-ratings-list")
        press(.down, 3, wait: 0.8)
        look("title-ratings-list-down")
        press(.menu, wait: 1.5)
        press(.down, wait: 1.2)
        look("title-episodes")
        press(.right, 3, wait: 0.6)
        look("title-episodes-3")
        XCUIRemote.shared.press(.select, forDuration: 1.2)
        pause(1.5)
        look("title-episode-menu")
        press(.down, 6, wait: 0.4)
        look("title-episode-menu-end")
        press(.select, wait: 4)
        look("title-episode-comments")
        press(.menu, wait: 1.5)
        look("title-episode-after")
        for row in 1...6 {
            press(.down, wait: 1.3)
            look("title-row-\(row)")
            press(.right, 2, wait: 0.5)
            look("title-row-\(row)-right", picture: false)
        }
        press(.up, 12, wait: 0.5)
        look("title-top-again")
        press(.select, wait: 5)
        look("title-sources")
        press(.menu, wait: 2)
        look("title-after-sources")
        press(.menu, wait: 2)
        look("title-left")
    }

    /// A film's page: its description in full, marked as watched and back, a comment opened, a person's name searched for.
    func test9aFilmTitle() {
        openApp("MOVIES")
        intoPage()
        press(.down, 2, wait: 1)
        press(.right, wait: 0.8)
        press(.select, wait: 5)
        look("film")
        if seek("Mark watched", .right, most: 5) {
            press(.select, wait: 1.5)
            look("film-watched")
            press(.select, wait: 1.5)
            look("film-unwatched")
        }
        if seek("Read more", .right, most: 5) {
            press(.select, wait: 1.5)
            look("film-more")
            press(.menu, wait: 1.5)
            look("film-more-closed")
        }
        press(.down, wait: 1.3)
        look("film-people")
        press(.right, wait: 0.6)
        press(.select, wait: 6)
        look("film-name-searched")
        press(.down, 2, wait: 1)
        look("film-name-found")
    }

    // MARK: The players

    /// The test files of trial/files: served on this Mac, and over https from the trial branch.
    private static let here = "http://127.0.0.1:8765/"
    private static let away = "https://raw.githubusercontent.com/OckePocke9/MoriviaTVApplication/claude/project-thread-gtuhn4/trial/files/"

    /// Plays [url] in [engine] (nil: the one the profile chose) and takes a picture at each of [at] seconds.
    /// [doing] is carried out by the app itself: "6 audio 1" = six seconds after the picture came, the second sound track.
    private func play(_ name: String, _ url: String, in engine: String?, doing: String = "", set: String = "", at: [Double] = [9]) {
        app.launchEnvironment = ["MORIVIA_TRIAL_ADDON": "https://v3-cinemeta.strem.io/manifest.json", "MORIVIA_TRIAL_PLAY": url]
        app.launchEnvironment["MORIVIA_TRIAL_ENGINE"] = engine
        app.launchEnvironment["MORIVIA_TRIAL_DO"] = doing
        app.launchEnvironment["MORIVIA_TRIAL_SET"] = set
        app.launch()
        if app.staticTexts.matching(NSPredicate(format: "label CONTAINS[c] 'without'")).firstMatch.waitForExistence(timeout: 9) {
            // Run alone: the first pages come before anything can play.
            seek("Without", .down, most: 3)
            press(.select, wait: 4)
            press(.select, wait: 4)
            press(.select, wait: 8)
        }
        var past: Double = 0
        for moment in at {
            pause(moment - past)
            past = moment
            look("\(name)-\(Int(moment))s")
        }
    }

    func test9b1AVPlayer() {
        play("av-h264-mp4", Self.here + "h264.mp4", in: "avplayer", doing: "4 speed 1.5;8 speed 1;10 seek 30", at: [7, 14])
        press(.playPause, wait: 2)
        look("av-paused")
        press(.playPause, wait: 2)
        press(.right, wait: 2)
        look("av-right")
        press(.down, 2, wait: 0.7)
        look("av-controls")
        play("av-hdr10-mp4", Self.here + "hdr10.mp4", in: "avplayer", at: [10])
        play("av-https-mp4", Self.away + "h264.mp4", in: "avplayer", at: [10])
        play("av-hls-dolby", "https://devstreaming-cdn.apple.com/videos/streaming/examples/adv_dv_atmos/main.m3u8", in: "avplayer", doing: "8 sub 0;12 audio 1", at: [10, 22])
    }

    func test9b2KSPlayer() {
        play("ks-hdr10-mkv", Self.here + "hdr10.mkv", in: "ksplayer", doing: "6 sub 0;10 sub 1;13 audio 1;16 audio 2;19 seek 30;23 speed 1.5", at: [6, 13, 17, 26, 31])
        play("ks-https-mkv", Self.away + "hdr10.mkv", in: "ksplayer", doing: "5 sub 1;6 subdelay 2000;10 toggle", at: [12, 18])
        press(.playPause, wait: 2)
        look("ks-again")
        press(.down, 2, wait: 0.7)
        look("ks-controls")
        play("ks-stereo", Self.here + "hdr10.mkv", in: "ksplayer", doing: "6 aspect 1;10 aspect 4", set: "downmix=true;subtitle_size=150", at: [9, 14])
        play("ks-h264", Self.here + "h264.mp4", in: "ksplayer", doing: "4 seek 36", at: [8, 18])
        play("ks-av1", Self.here + "av1.mkv", in: "ksplayer", at: [10])
    }

    /// The remote while the film plays and no controls are up.
    func test9b5Keys() {
        play("keys", Self.here + "hdr10.mkv", in: "ksplayer", at: [6])
        press(.playPause, wait: 2)
        look("keys-paused")
        press(.playPause, wait: 2)
        look("keys-goes-on")
        press(.select, wait: 2)
        look("keys-ok-paused")
        press(.select, wait: 9)
        look("keys-controls-gone")
        press(.down, wait: 1)
        look("keys-down")
        press(.menu, wait: 2)
        look("keys-back-1")
        press(.menu, wait: 3)
        look("keys-back-2")
        press(.menu, wait: 3)
        look("keys-back-3")
    }

    func test9b3MPV() {
        play("mpv-hdr10-mkv", Self.here + "hdr10.mkv", in: "mpv", doing: "6 sub 0;10 sub 1;13 audio 1;16 audio 2;19 seek 30;23 speed 1.5", set: "downmix=false;subtitle_size=100", at: [6, 13, 17, 26, 31])
        play("mpv-https-mkv", Self.away + "hdr10.mkv", in: "mpv", doing: "5 sub 1;6 subdelay 2000;8 night 2;10 toggle", at: [12, 18])
        press(.playPause, wait: 2)
        look("mpv-again")
        press(.down, 2, wait: 0.7)
        look("mpv-controls")
        play("mpv-av1", Self.here + "av1.mkv", in: "mpv", at: [10])
        play("mpv-h264", Self.here + "h264.mp4", in: "mpv", doing: "4 seek 36", at: [8, 18])
    }

    /// One takes over from another: a kind of file AVPlayer never opens, a broken one, one that is not there, and by hand.
    func test9b4TakesOver() {
        play("over-mkv", Self.here + "hdr10.mkv", in: "avplayer", at: [10])
        play("over-by-hand", Self.here + "h264.mp4", in: "avplayer", doing: "4 engine 1;10 engine 2;16 engine 0", at: [9, 15, 22])
        play("over-broken", Self.here + "broken.mkv", in: nil, at: [12, 30])
        play("over-missing", Self.here + "nothing.mkv", in: nil, at: [15, 40])
        press(.menu, wait: 3)
        look("over-left")
    }

    /// The Apple TV's own Home screen with the app on it: its icon, and the picture above the apps when it stands in the top
    /// row. It is taken there if it is not: OK held, then whatever the system offers, each step in a picture.
    func test9yHomeScreen() {
        openApp()
        XCUIRemote.shared.press(.home)
        pause(5)
        shot("apple-home")
        // Settings and the test's own app stand before it in the top row.
        for step in 1...3 {
            press(.right, wait: 3)
            shot("apple-home-right-\(step)")
        }
        press(.left, wait: 4)
        shot("apple-home-left")
    }

    /// A picture of whatever is on the screen, the system's own pages too.
    private func shot(_ name: String) {
        Self.count += 1
        let number = String(format: "%03d", Self.count)
        write("\(number) \(name) | the system's own page")
        try? XCUIScreen.main.screenshot().pngRepresentation.write(to: Self.folder.appendingPathComponent("\(number)-\(name).png"))
    }

    func test4Discover() {
        openApp("DISCOVER")
        intoPage()
        pause(3)
        look("discover")
        steps("discover-right", .right, 3)
        press(.select, wait: 1.5)
        look("discover-filter")
        press(.down, 2, wait: 0.5)
        press(.select, wait: 1)
        look("discover-filter-ticked")
        press(.menu, wait: 3)
        look("discover-filtered")
        press(.down, 4, wait: 0.6)
        look("discover-down")
    }

    func test5SeriesAndSeeAll() {
        openApp("SERIES")
        intoPage()
        look("series")
        steps("series-down", .down, 2, wait: 1)
        look("series-row")
        press(.right, 45, wait: 0.2)
        look("series-end")
        press(.select, wait: 4)
        look("series-see-all")
        press(.down, 3, wait: 0.6)
        look("series-see-all-down")
        press(.menu, wait: 2)
        look("series-back")
    }

    func test6LibraryAndLive() {
        openApp("LIBRARY")
        look("library")
        steps("library-right", .right, 3)
        press(.select, wait: 1.5)
        look("library-picked")
        press(.menu, wait: 1)
        look("library-after")
        openApp("LIVE")
        look("live")
        steps("live-down", .down, 3)
        look("live-down")
    }

    func test7Settings() {
        openApp("SETTINGS")
        look("settings")
        for step in 1...10 {
            press(.down, wait: 1.2)
            look("settings-\(step)")
        }
        press(.up, 12, wait: 0.4)
        for section in 1...8 {
            press(.right, wait: 0.8)
            look("settings-in-\(section)", picture: false)
            press(.down, 6, wait: 0.4)
            look("settings-in-\(section)-down")
            press(.menu, wait: 1)
            look("settings-out-\(section)", picture: false)
            press(.down, wait: 0.9)
        }
    }
}
