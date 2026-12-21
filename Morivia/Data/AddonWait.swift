import Foundation

/**
 * How long the loading screen waits for the account's add-on list. As Nuvio TV, entering a profile does not wait for
 * the account when the TV already has the account's list; only the first entry on this TV waits a moment for it.
 * The port of `AddonWait.kt` (build 374).
 */
enum AddonWait {
    /// At most this long on the first entry; offline, the app then opens on what the TV has.
    static let firstEntryMs = 3_000

    static func forEntry(signedIn: Bool, listHere: Bool) -> Int {
        (signedIn && !listHere) ? firstEntryMs : 0
    }
}
