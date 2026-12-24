import Foundation

/**
 * What this Apple TV app may change on the account. Everything a profile has there (its add-ons, settings, plugins,
 * Collections, media servers and API keys) belongs to that profile alone, and this app reads each profile's own. The
 * pages that change them here come with their own steps; until then what is set up on this Apple TV stays on it. What
 * is watched, the library, watch parties and this TV's own registration go to the account as always.
 */
enum AccountScope {
    /// False: profiles, PINs, add-ons, settings and keys changed on this Apple TV are never sent to the account.
    static let sendsSetup = false

    /// The server functions that change a profile's setup.
    private static let setupFunctions: Set<String> = [
        "set_profile_pin", "profile_pin_change", "sync_push_profile", "sync_push_profile_settings",
        "sync_push_profile_data", "profile_set_own_addons",
    ]

    /// Whether a server function may be called: the second guard, behind the places that no longer call these.
    static func allows(function name: String) -> Bool { sendsSetup || !setupFunctions.contains(name) }

    /// Whether the account's tables may be written to directly; only a profile's setup is ever written that way.
    static var allowsTableWrites: Bool { sendsSetup }
}
