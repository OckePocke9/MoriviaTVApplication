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

    private func type(_ text: String) {
        app.typeText(text)
        pause(1)
    }

    /// Opens the app with something to show and waits until Home is there.
    private func openHome() {
        app.launchEnvironment["MORIVIA_TRIAL_ADDON"] = "https://v3-cinemeta.strem.io/manifest.json"
        app.launch()
        pause(8)
    }

    /// Goes to a page in the side menu and into it.
    private func page(_ name: String) {
        for _ in 0..<8 where !["Home", "Search", "Discover", "Movies", "Series", "Live TV", "Library", "Settings"].contains(where: { focus.label == $0 || focus.label.hasPrefix($0 + ",") }) {
            press(.left, wait: 0.5)
        }
        if !seek(name, .down, most: 8) { seek(name, .up, most: 9) }
        press(.select, wait: 2.5)
    }

    /// OK held down, as for a card's menu.
    private func hold() {
        XCUIRemote.shared.press(.select, forDuration: 1.2)
        pause(1.2)
    }

    // MARK: The walk

    func test1Home() {
        openHome()
        look("start")
        seek("Without", .down, most: 3)
        press(.select, wait: 4)
        look("essential")
        press(.select, wait: 4)
        look("home-look")
        press(.select, wait: 14)
        look("home")
        press(.right)
        look("home-row1-second")
        press(.right, 3, wait: 0.4)
        look("home-row1-fifth")
        press(.down, wait: 1)
        look("home-row2")
        press(.down, wait: 1)
        look("home-row3")
        press(.right, 9, wait: 0.35)
        look("home-row3-tenth")
        press(.up, wait: 1)
        look("home-row2-again")
        press(.up, 2, wait: 0.8)
        look("home-top")
        press(.up, wait: 1)
        look("home-above")
        press(.down, wait: 1)
        hold()
        look("card-menu")
        press(.down, 2, wait: 0.5)
        look("card-menu-third")
        press(.select, wait: 1.5)
        look("card-menu-picked")
        press(.select, wait: 5)
        look("title-page")
        press(.menu, wait: 1.5)
        look("home-after-title")
        press(.menu, wait: 1.2)
        look("home-back-1")
        press(.menu, wait: 1.2)
        look("home-back-2")
    }

    func test2Pages() {
        openHome()
        page("Movies")
        look("movies")
        press(.down, 2, wait: 0.8)
        look("movies-row")
        press(.right, 6, wait: 0.35)
        look("movies-right")
        press(.right, 30, wait: 0.15)
        look("movies-end")
        press(.select, wait: 3)
        look("movies-see-all")
        press(.down, 3, wait: 0.5)
        look("movies-see-all-down")
        press(.menu, wait: 2)
        look("movies-back")
        page("Series")
        look("series")
        page("Discover")
        pause(3)
        look("discover")
        press(.right)
        press(.select, wait: 1.5)
        look("discover-filter")
        press(.down, 2, wait: 0.5)
        press(.select, wait: 1)
        look("discover-filter-ticked")
        press(.menu, wait: 3)
        look("discover-filtered")
        press(.down, 4, wait: 0.6)
        look("discover-down")
        press(.right, 3, wait: 0.35)
        look("discover-right")
    }

    func test3SearchAndLibrary() {
        openHome()
        page("Search")
        look("search")
        press(.select, wait: 2)
        look("search-keyboard")
        type("batman")
        look("search-typed")
        press(.menu, wait: 4)
        look("search-found")
        press(.down, wait: 1)
        look("search-down-1")
        press(.right, 2, wait: 0.5)
        look("search-right")
        press(.down, 2, wait: 1)
        look("search-down-3")
        press(.select, wait: 4)
        look("search-title")
        press(.menu, wait: 2)
        look("search-after-title")
        page("Library")
        look("library")
        press(.right, 2, wait: 0.5)
        press(.select, wait: 1.5)
        look("library-filter")
        press(.menu, wait: 1)
        press(.down, wait: 1)
        look("library-card")
        page("Live TV")
        look("live")
    }

    func test4Settings() {
        openHome()
        page("Settings")
        look("settings")
        for step in 1...12 {
            press(.down, wait: 1)
            look("settings-\(step)")
        }
        press(.right, wait: 1)
        look("settings-in")
        press(.down, 3, wait: 0.5)
        look("settings-in-down")
        press(.menu, wait: 1)
        look("settings-out")
    }
}
