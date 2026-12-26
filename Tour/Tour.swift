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

    /// The Apple TV's own Home screen with the app on it: its icon, and the picture above the apps when it stands in the top
    /// row. It is taken there if it is not: OK held, then whatever the system offers, each step in a picture.
    func test9yHomeScreen() {
        openApp()
        XCUIRemote.shared.press(.home)
        pause(4)
        shot("apple-home")
        XCUIRemote.shared.press(.select, forDuration: 2)
        pause(2)
        shot("apple-home-held")
        press(.select, wait: 2)
        shot("apple-home-moving")
        press(.up, 4, wait: 0.8)
        shot("apple-home-up")
        press(.select, wait: 1.5)
        XCUIRemote.shared.press(.menu)
        pause(3)
        shot("apple-home-placed")
        press(.up, 3, wait: 0.8)
        shot("apple-home-top")
        press(.left, 6, wait: 0.8)
        shot("apple-home-top-left")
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
