import Foundation

// Shared by the app and its Top Shelf extension, so it uses Foundation only.

/// One Continue Watching card on the Apple TV home screen's Top Shelf.
struct TopShelfCard: Codable, Equatable {
    /// Unique per profile and video, so the system can tell cards apart.
    let key: String
    let title: String
    /// The morivia:// link that opens the app on this video.
    let link: String
    /// The picture's address, wide when [wide] is true, else a poster.
    let image: String?
    let wide: Bool
    /// How much has been watched, 0 to 1, or nil for a next episode not started.
    let progress: Double?
}

/// What the app leaves for the Top Shelf: the row's heading in the app language and its cards.
struct TopShelfRow: Codable, Equatable {
    let heading: String
    let cards: [TopShelfCard]
}

/**
 * The Top Shelf's cards travel from the app to its extension through a file in the App Group's shared folder.
 * A build without the App Group (an unsigned or sideloaded copy whose signer left it out) has no shared folder:
 * then nothing is written and the Top Shelf shows the app's still picture instead.
 */
enum TopShelfShare {
    private static let fileName = "home_screen_row.json"

    /// The app's own id, also when asked from inside the extension (whose id is the app's plus one more part).
    private static var appId: String {
        let own: String = Bundle.main.bundleIdentifier ?? "com.morivia.tv"
        guard Bundle.main.bundleURL.pathExtension == "appex", let dot = own.lastIndex(of: ".") else { return own }
        return String(own[..<dot])
    }

    /// The App Group's folder: the one named after this copy's id first, then the one the project declares.
    static var folder: URL? {
        let names: [String] = ["group." + appId, "group.com.morivia.tv"]
        for name in names {
            if let url = FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: name) { return url }
        }
        return nil
    }

    private static var fileURL: URL? { folder?.appendingPathComponent(fileName) }

    /// Saves [row]; an empty row clears the Top Shelf. Returns false when there is no shared folder.
    @discardableResult
    static func write(_ row: TopShelfRow) -> Bool {
        guard let url = fileURL else { return false }
        guard let data = try? JSONEncoder().encode(row) else { return false }
        do {
            try data.write(to: url, options: .atomic)
            return true
        } catch {
            return false
        }
    }

    static func read() -> TopShelfRow? {
        guard let url = fileURL, let data = try? Data(contentsOf: url) else { return nil }
        return try? JSONDecoder().decode(TopShelfRow.self, from: data)
    }
}
