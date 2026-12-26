import Foundation
import Observation
import CryptoKit

let maxProfiles = 6

/// The highest number a profile may have on the account. Numbers of deleted profiles are left behind, so they go past six.
let maxProfileNumber = 99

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
    /// A picture of the profile's own, its https link, set on morivia.app (382); nil when it has none.
    var pictureUrl: String? = nil
    /// Whether [pictureUrl] is the picture shown instead of [avatar] (382).
    var usesPictureLink: Bool = false

    /// The own picture shown for this profile, or nil: then the drawing or the initial (382).
    var shownLink: String? {
        guard usesPictureLink, let url = pictureUrl, PictureLink.acceptable(url) else { return nil }
        return url
    }
    var initial: String { Profile.initial(of: name) }
    var locked: Bool { pinHash != nil || accountPin }

    func pinMatches(_ pin: String) -> Bool { pinHash != nil && pinHash == Profile.hashPin(id, pin) }

    func withPin(_ pin: String?) -> Profile {
        var p = self
        p.pinHash = pin.map { Profile.hashPin(id, $0) }
        p.accountPin = accountPin && pin != nil
        return p
    }

    /// The letter of a profile called [name]: the first whole sign of it (395), or a question mark.
    static func initial(of name: String) -> String {
        let sign = VisibleSigns.first(name).uppercased()
        return sign.isEmpty ? "?" : sign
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

/// Text taken sign by sign as it is seen (395): an emoji made of several, a flag, a letter with its accent is one sign and
/// never cut in two.
enum VisibleSigns {
    /// The first whole sign of [text], leaving out spaces and invisible marks before it; empty when there is none.
    static func first(_ text: String) -> String {
        let sign = text.first { c in
            !c.isWhitespace && !c.unicodeScalars.allSatisfy { [.format, .control, .spaceSeparator].contains($0.properties.generalCategory) }
        }
        return sign.map(String.init) ?? ""
    }

    /// As many whole signs from the start of [text] as fit in [length] characters, as the account counts them (UTF-16).
    static func take(_ text: String, _ length: Int) -> String {
        if text.utf16.count <= length { return text }
        var out = ""
        var used = 0
        for c in text {
            used += String(c).utf16.count
            if used > length { break }
            out.append(c)
        }
        return out
    }
}

/// The profiles on this device. There is one set for the TV used without an account and one for each
/// account that has signed in here, so an account never shows the guest's profiles or the other way round.
@MainActor @Observable
final class ProfileStore {
    @ObservationIgnored private var prefs = Prefs.named(ProfileStore.guestSpace)

    private(set) var profiles: [Profile] = []
    private(set) var activeId: String?
    private var primaryKey: String?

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

    /// The first profile. The logins a profile takes from another are this one's.
    var primaryId: String? {
        if let key = primaryKey, profiles.contains(where: { $0.id == key }) { return key }
        return profiles.first?.id
    }

    /// Makes [id] the first profile (379: the heir with the lowest number on the account, as on every TV).
    func makePrimary(_ id: String) {
        guard profiles.contains(where: { $0.id == id }), id != primaryKey else { return }
        primaryKey = id
        prefs.put(Self.keyPrimary, id)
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

    /// Puts the profiles in the order of [ids]; profiles not in it keep their order after those that are (378).
    func arrange(_ ids: [String]) {
        let now = profiles.map(\.id)
        let wanted = profileOrder(now, ids)
        if wanted == now { return }
        keepPrimary()
        profiles = wanted.compactMap { id in profiles.first { $0.id == id } }
        save()
    }

    // MARK: What a profile keeps for itself

    // Read by the questions below, so the screens showing them follow a change.
    private var choicesChanged = 0

    private func has(_ key: String) -> Bool { choicesChanged >= 0 && prefs.bool(key) }

    /// Keeps [on] under [key] for profile [id], unless it is the first one, whose things are the shared ones.
    private func mark(_ id: String, _ key: String, _ on: Bool) {
        if id == primaryId || prefs.bool(key) == on { return }
        prefs.put(key, on)
        choicesChanged += 1
    }

    /// True the first time it is asked for [key], and never again.
    private func starts(_ key: String) -> Bool {
        if prefs.bool(key) { return false }
        prefs.put(key, true)
        return true
    }

    /// Whether a profile uses its own login for an integration instead of the first profile's.
    /// The first profile's logins are the shared ones, so for it this is always false.
    func ownsLogin(_ id: String, _ login: SharedLogin) -> Bool { id != primaryId && has("own_\(login.key)_\(id)") }
    /// Whether [id] had chosen a login of its own, read even after it became the first profile.
    func ownedBefore(_ id: String, _ login: SharedLogin) -> Bool { prefs.bool("own_\(login.key)_\(id)") }
    func setOwnLogin(_ id: String, _ login: SharedLogin, _ own: Bool) { mark(id, "own_\(login.key)_\(id)", own) }

    /// Whether a profile uses add-ons of its own instead of the first profile's (379).
    func ownsAddons(_ id: String) -> Bool { id != primaryId && has("own_addons_\(id)") }
    func ownedAddonsBefore(_ id: String) -> Bool { prefs.bool("own_addons_\(id)") }
    func setOwnAddons(_ id: String, _ own: Bool) { mark(id, "own_addons_\(id)", own) }

    /// Whether a profile keeps its own plugins, Collections or media servers instead of the first profile's (382).
    func ownsData(_ id: String, _ kind: OwnData) -> Bool { id != primaryId && has(kind.prefKey(id)) }
    func ownedDataBefore(_ id: String, _ kind: OwnData) -> Bool { prefs.bool(kind.prefKey(id)) }
    func setOwnData(_ id: String, _ kind: OwnData, _ own: Bool) { mark(id, kind.prefKey(id), own) }

    /// True the first time a profile takes its own [kind], add-ons or a login of its own: it then starts empty, nothing copied.
    func startsOwnData(_ id: String, _ kind: OwnData) -> Bool { starts("own_started_\(kind.key)_\(id)") }
    func startsOwnAddons(_ id: String) -> Bool { starts("own_started_addons_\(id)") }
    func startsOwnLogin(_ id: String, _ login: SharedLogin) -> Bool { starts("own_started_\(login.key)_\(id)") }

    /// Whether the profile used last is no longer here: removed on this TV or another device (395).
    var lastUsedGone: Bool { usedLastIsGone(prefs.string(Self.keyLastId), profiles.map(\.id)) }

    /// Theme of the profile used last: the loading screen shows it on every cold start.
    var lastTheme: MoriviaTheme { MoriviaTheme.fromKey(prefs.string(Self.keyLastTheme)) }

    func load() {
        profiles = parseArray(prefs.string(Self.keyList) ?? "[]").compactMap { item in
            guard let o = item as? JSONObject else { return nil }
            return Profile(id: o.str("id"), name: o.str("name"), theme: MoriviaTheme.fromKey(o.str("theme")),
                           pinHash: o.text("pin"), avatar: o.str("avatar"), accountPin: o.bool("apin"),
                           pictureUrl: o.text("purl"), usesPictureLink: o.bool("plink"))
        }
        let last = prefs.string(Self.keyLastId)
        activeId = profiles.contains { $0.id == last } ? last : nil
        primaryKey = prefs.string(Self.keyPrimary)
        // The loading screen comes in Original too when the profile used last is gone (395): set here, before its first
        // frame, so its colour never changes while it shows.
        if lastUsedGone { rememberTheme(.original) }
    }

    @discardableResult
    func create(_ name: String, _ theme: MoriviaTheme, pin: String? = nil, avatar: String = "", accountPin: Bool = false) -> Profile {
        var profile = Profile(id: UUID().uuidString.lowercased(), name: name.trimmed, theme: theme, avatar: avatar).withPin(pin)
        profile.accountPin = accountPin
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
            ["id": $0.id, "name": $0.name, "theme": $0.theme.key, "pin": $0.pinHash ?? "", "avatar": $0.avatar,
             "apin": $0.accountPin, "purl": $0.pictureUrl ?? "", "plink": $0.usesPictureLink]
        }
        prefs.put(Self.keyList, jsonString(array))
    }

    static let guestSpace = "morivia_profiles"
    private static let keyPrimary = "primary"
    private static let keyList = "profiles"
    private static let keyLastId = "last_profile_id"
    private static let keyLastTheme = "last_theme"
}

/// Whether the profile used last, [lastUsed], is missing among those [here]; never when none was used yet.
func usedLastIsGone(_ lastUsed: String?, _ here: [String]) -> Bool { lastUsed.map { !here.contains($0) } ?? false }

/**
 * Whether Who's watching opens when the profile in use is removed elsewhere: from the app's pages ([inside]) and from that
 * profile's own loading screen, which would wait for it for ever; never from the loading screen the app starts with
 * ([starting]), which goes on by itself (395).
 */
func removedLeadsToPicker(loading: Bool, starting: Bool, inside: Bool) -> Bool { inside || (loading && !starting) }

/// [current] in the order of [wanted]: those in [wanted] first, in its order, then the rest in their own order.
func profileOrder(_ current: [String], _ wanted: [String]) -> [String] {
    let first = wanted.filter(current.contains).distinct { $0 }
    return first + current.filter { !first.contains($0) }
}

/// The account's profiles in the order they show (378): by their place (sort_order), those without one last, then by
/// their number. Each pair is (profile number, place or nil).
func accountOrder(_ rows: [(Int, Int?)]) -> [Int] {
    rows.sorted { a, b in (a.1 == nil ? 1 : 0, a.1 ?? 0, a.0) < (b.1 == nil ? 1 : 0, b.1 ?? 0, b.0) }.map(\.0)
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
