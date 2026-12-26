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

    // MARK: The walk

    func test1FirstStart() {
        app.launch()
        pause(8)
        look("start")
        press(.down)
        look("start-second")
        press(.down)
        look("start-third")
        press(.select, wait: 2)
        look("sign-up")
        press(.menu, wait: 1.5)
        look("start-again")
        press(.up)
        seek("Sign in", .up, most: 3)
        press(.select, wait: 4)
        look("sign-in")
        press(.menu, wait: 1.5)
        seek("Without", .down, most: 3)
        press(.select, wait: 0.3)
        look("guest-on-the-way")
        pause(3)
        look("who")
    }

    /// Goes through the first pages (Essential, then a layout) if they are up.
    private func firstPages() {
        for step in 1...4 {
            let now = focus.label
            if !["Essential", "Classic", "Continue"].contains(where: { now.contains($0) }) { return }
            press(.select, wait: 3)
            look("first-pages-\(step)")
        }
    }

    func test2Profile() {
        app.launch()
        pause(8)
        look("back-in")
        firstPages()
        // Longer than the import waits after Home.
        pause(25)
        look("home-after-a-while")
        press(.left, wait: 1.5)
        look("menu-open")
        seek("Profile 1", .up, most: 10)
        look("menu-profile")
        press(.select, wait: 2.5)
        look("who")
        seek("Add profile", .right, most: 6)
        look("who-add")
        press(.select, wait: 0.35)
        look("editor-on-the-way")
        pause(2)
        look("editor")
        press(.select, wait: 2)
        look("editor-keyboard")
        type("Nora")
        look("editor-typed")
        press(.menu, wait: 1.5)
        look("editor-after-keyboard")
        for step in 1...7 {
            press(.down)
            look("editor-down-\(step)")
        }
        press(.right, 3, wait: 0.5)
        look("editor-right")
        seek("Save", .down, most: 10)
        if !focus.label.contains("Save") { seek("Save", .up, most: 20) }
        look("editor-save")
        press(.select, wait: 2.5)
        look("who-with-new")
    }

    func test3IntoTheApp() {
        app.launch()
        pause(8)
        look("start-again-in")
        if !seek("Nora", .right, most: 6) { seek("Nora", .left, most: 6) }
        press(.select, wait: 0.5)
        look("into-1")
        pause(1)
        look("into-2")
        pause(4)
        look("into-3")
        firstPages()
        press(.menu, wait: 1.5)
        look("home-back")
        press(.menu, wait: 1.5)
        press(.left, wait: 1)
        look("menu-open-2")
        seek("Settings", .down, most: 12)
        press(.select, wait: 2)
        look("settings")
        press(.right, wait: 1)
        look("settings-right")
        for step in 1...8 {
            press(.down)
            look("settings-down-\(step)")
        }
    }
}
