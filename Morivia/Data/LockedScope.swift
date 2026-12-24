import Foundation

/// What this Apple TV build shows: the whole app. With [lockedOnly] on, only the sign-in pages, the profile page, the
/// loading screen, and in Settings only Account, Profiles and "Start with last profile" are visible.
enum LockedScope {
    static let lockedOnly = false

    /// The side menu's pages: only Settings while Home is not locked.
    static func shows(_ tab: MainTab) -> Bool {
        !lockedOnly || tab == .settings
    }

    /// Where the app lands after Loading, and where a new viewer starts.
    static var landing: MainTab { lockedOnly ? .settings : .home }

    /// Top Shelf cards and other links into titles: off while titles are hidden.
    static var opensLinks: Bool { !lockedOnly }

    /// Settings' sections: Account, Profiles, and Appearance with only "Start with last profile" in it.
    static func shows(_ section: SettingsSection) -> Bool {
        !lockedOnly || section == .account || section == .profiles || section == .appearance
    }
}
