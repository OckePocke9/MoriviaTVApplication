import Foundation
import Observation
import CryptoKit

let maxProfiles = 6

struct Profile: Identifiable, Equatable {
    let id: String
    var name: String
    var theme: MoriviaTheme
    /// SHA-256 of the profile id and its 4-digit PIN, or nil when the profile is not locked.
    var pinHash: String? = nil
    /// The name of a drawn picture, or empty for the initial.
    var avatar: String = ""
    /// The lock is the account's: the PIN is checked there, and [pinHash] only keeps the last PIN that was right, for when the TV is offline.
    var accountPin: Bool = false

    var initial: String { name.trimmed.first.map { String($0).uppercased() } ?? "?" }
    var locked: Bool { pinHash != nil || accountPin }

    func pinMatches(_ pin: String) -> Bool { pinHash != nil && pinHash == Profile.hashPin(id, pin) }

    func withPin(_ pin: String?) -> Profile {
        var p = self
        p.pinHash = pin.map { Profile.hashPin(id, $0) }
        p.accountPin = accountPin && pin != nil
        return p
    }

    static func hashPin(_ id: String, _ pin: String) -> String {
        SHA256.hash(data: Data("morivia-pin:\(id):\(pin)".utf8)).map { String(format: "%02x", $0) }.joined()
    }
}

/// The integrations a profile may sign in to on its own; otherwise it uses the first profile's login.
enum SharedLogin: String, CaseIterable {
    case debrid, tmdb, skipTimes = "skip", mdblistKey = "mdblist_key"
    var key: String { rawValue }
}

/// The profiles on this device. There is one set for the TV used without an account and one for each
/// account that has signed in here, so an account never shows the guest's profiles or the other way round.
@MainActor @Observable
final class ProfileStore {
    @ObservationIgnored private var prefs = Prefs.named(ProfileStore.guestSpace)

    private(set) var profiles: [Profile] = []
    private(set) var activeId: String?
    private var primaryKey: String?
    // Read by [ownsLogin], so the screens showing it follow a change.
    private var loginChanges = 0

    var active: Profile? { profiles.first { $0.id == activeId } }

    /// Shows the profiles of [userId]'s account, or with nil those made without an account.
    func use(_ userId: String?) {
        prefs = Prefs.named(userId == nil ? Self.guestSpace : Self.guestSpace + "_" + userId!)
        load()
    }

    /// Every profile made without an account, for clearing them and what they kept.
    func guestIds() -> [String] {
        let raw = Prefs.named(Self.guestSpace).string(Self.keyList) ?? "[]"
        return parseArray(raw).compactMap { ($0 as? JSONObject)?.text("id") }
    }

    func clearGuests() { Prefs.named(Self.guestSpace).clear() }

    /// The primary profile, the first one made: it can never be removed, and every profile uses its settings.
    var primaryId: String? {
        if let key = primaryKey, profiles.contains(where: { $0.id == key }) { return key }
        return profiles.first?.id
    }

    private func keepPrimary() {
        let id = primaryId
        if id != primaryKey {
            primaryKey = id
            prefs.put(Self.keyPrimary, id)
        }
    }

    /// Moves a profile one place left (-1) or right (1) on Who's watching. Returns false at an end.
    @discardableResult
    func move(_ id: String, _ delta: Int) -> Bool {
        guard let from = profiles.firstIndex(where: { $0.id == id }) else { return false }
        let to = from + delta
        guard profiles.indices.contains(to) else { return false }
        keepPrimary()
        let p = profiles.remove(at: from)
        profiles.insert(p, at: to)
        save()
        return true
    }

    /// Whether a profile uses its own login for an integration instead of the first profile's.
    func ownsLogin(_ id: String, _ login: SharedLogin) -> Bool {
        loginChanges >= 0 && id != primaryId && prefs.bool("own_\(login.key)_\(id)")
    }

    func ownedBefore(_ id: String, _ login: SharedLogin) -> Bool { prefs.bool("own_\(login.key)_\(id)") }

    func setOwnLogin(_ id: String, _ login: SharedLogin, _ own: Bool) {
        guard id != primaryId else { return }
        prefs.put("own_\(login.key)_\(id)", own)
        loginChanges += 1
    }

    /// True the first time a profile takes a login of its own for [login]: it then starts empty.
    func startsOwnLogin(_ id: String, _ login: SharedLogin) -> Bool {
        let key = "own_started_\(login.key)_\(id)"
        if prefs.bool(key) { return false }
        prefs.put(key, true)
        return true
    }

    /// Theme of the profile used last: the loading screen shows it on every cold start.
    var lastTheme: MoriviaTheme { MoriviaTheme.fromKey(prefs.string(Self.keyLastTheme)) }

    func load() {
        profiles = parseArray(prefs.string(Self.keyList) ?? "[]").compactMap { item in
            guard let o = item as? JSONObject else { return nil }
            return Profile(id: o.str("id"), name: o.str("name"), theme: MoriviaTheme.fromKey(o.str("theme")),
                           pinHash: o.text("pin"), avatar: o.str("avatar"), accountPin: o.bool("apin"))
        }
        let last = prefs.string(Self.keyLastId)
        activeId = profiles.contains { $0.id == last } ? last : nil
        primaryKey = prefs.string(Self.keyPrimary)
    }

    @discardableResult
    func create(_ name: String, _ theme: MoriviaTheme, pin: String? = nil, avatar: String = "") -> Profile {
        let profile = Profile(id: UUID().uuidString.lowercased(), name: name.trimmed, theme: theme, avatar: avatar).withPin(pin)
        profiles.append(profile)
        save()
        keepPrimary()
        return profile
    }

    func update(_ profile: Profile) {
        if let index = profiles.firstIndex(where: { $0.id == profile.id }) {
            var p = profile
            p.name = p.name.trimmed
            profiles[index] = p
        }
        save()
        if profile.id == activeId { rememberTheme(profile.theme) }
    }

    func delete(_ id: String) {
        profiles.removeAll { $0.id == id }
        if activeId == id { activeId = nil }
        save()
    }

    func select(_ profile: Profile) {
        activeId = profile.id
        prefs.put(Self.keyLastId, profile.id)
        rememberTheme(profile.theme)
    }

    /// Leaves the profile without choosing another (back to Who's watching).
    func deselect() { activeId = nil }

    /// Every profile of this space goes, with the one in use.
    func clearAll() {
        profiles.removeAll()
        activeId = nil
        prefs.clear()
    }

    func rememberTheme(_ theme: MoriviaTheme) {
        prefs.put(Self.keyLastTheme, theme.key)
        UserDefaults.standard.set(theme.key, forKey: AppPrefs.lastThemeKey)
    }

    private func save() {
        let array: [JSONObject] = profiles.map {
            ["id": $0.id, "name": $0.name, "theme": $0.theme.key, "pin": $0.pinHash ?? "", "avatar": $0.avatar, "apin": $0.accountPin]
        }
        prefs.put(Self.keyList, jsonString(array))
    }

    static let guestSpace = "morivia_profiles"
    private static let keyPrimary = "primary"
    private static let keyList = "profiles"
    private static let keyLastId = "last_profile_id"
    private static let keyLastTheme = "last_theme"
}

/// How this TV is used: not chosen yet, without an account, or signed in to a Morivia account.
enum SessionMode: String { case signedOut = "SIGNED_OUT", guest = "GUEST", account = "ACCOUNT" }

/// Remembers [SessionMode] between starts.
@MainActor @Observable
final class SessionStore {
    @ObservationIgnored private let prefs = Prefs.named("morivia_session")
    private(set) var mode: SessionMode = .signedOut
    /// The start menu was left once (a way in was chosen); signed out after that, the TV is used without an account.
    private(set) var seenStart = false

    func load() {
        mode = SessionMode(rawValue: prefs.string("mode") ?? "") ?? .signedOut
        // A TV that was already signed in or used without an account has been past the menu.
        seenStart = prefs.bool("seen_start", mode != .signedOut)
    }

    func markSeen() {
        if seenStart { return }
        seenStart = true
        prefs.put("seen_start", true)
    }

    /// Signed out of an account: the start menu shows at every start again until a way in is chosen.
    func forgetSeen() {
        seenStart = false
        prefs.put("seen_start", false)
    }

    func set(_ newMode: SessionMode) {
        mode = newMode
        prefs.put("mode", newMode.rawValue)
    }
}

/// The name of the one profile a TV used without an account gets by itself.
let guestProfileName = "Profile 1"

/// The theme the app shows with no profile chosen: an account's first profile's on Who's watching, else Original.
func themeWithoutProfile(_ mode: SessionMode, signingOut: Bool, firstProfile: MoriviaTheme?) -> MoriviaTheme {
    (mode == .account && !signingOut) ? (firstProfile ?? .original) : .original
}

/// Where an opening of the app lands once the loading screen is done.
enum StartPage { case menu, home, whoIsWatching }

/**
 * A fresh opening (a cold start, or the app left and opened again): one profile without a lock goes straight in;
 * with "Start with last profile" on, the profile used last does too, unless it has a PIN lock or is gone.
 * lastLocked is nil when there is no profile used last.
 */
func startPage(mode: SessionMode, seenStart: Bool, profileCount: Int, onlyLocked: Bool, rememberLast: Bool, lastLocked: Bool?) -> StartPage {
    if mode == .signedOut && !seenStart { return .menu }
    if profileCount == 1 && !onlyLocked { return .home }
    if rememberLast && lastLocked == false { return .home }
    return .whoIsWatching
}
