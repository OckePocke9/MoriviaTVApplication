import Foundation

/**
 * The version row in Settings > About (387). A viewer sees the version alone; five presses of OK in a row show the build
 * number beside it on this Apple TV, and five more hide it. Fewer presses change nothing, and leaving the row starts the
 * count again. For the owner and the developer.
 */
struct VersionPresses {
    static let needed = 5
    private var made = 0

    /// True on the press that shows or hides the build number.
    mutating func press() -> Bool {
        made += 1
        guard made == Self.needed else { return false }
        made = 0
        return true
    }

    mutating func leave() { made = 0 }

    /// "0.1", or "0.1 by 397" with the build number.
    static func shown(_ version: String, build: String, withBuild: Bool) -> String {
        withBuild ? "\(version) by \(build)" : version
    }
}
