import Foundation
import Observation
import CryptoKit

/**
 * API keys typed on morivia.app come to the TV, and keys typed on the TV go to the account, so the site shows them.
 * Table `account_keys`: one row per profile number (1–6) and service, and number 0 for every profile without a row
 * of its own. The port of Android's `KeySync`, with the same table, rows and saved state ("morivia_sync", "keys_…").
 *
 * On the TV a profile either uses the first profile's logins or has its own ([SharedLogin]). The first profile's
 * logins go with the first profile's row, or row 0 when it has none; a profile with a login of its own goes with its
 * own row (row 0 while it has none). A row of its own on the account gives the profile a login of its own here too.
 *
 * Per login this TV remembers the value both sides last agreed on (as a hash, never the key) and the row's time then.
 * The newer side wins: a row newer than that is applied exactly as if the key had been typed (checked with the
 * service first), a key changed here goes up, a row taken away on the site clears the key here, and a key cleared
 * here takes its row away. Trakt and Simkl are sign-ins, not keys, and stay on the TV; so does a debrid code sign-in.
 */
@MainActor
final class KeySync {
    /// One service as the TV keeps it for the profile in use.
    struct Slot {
        let service: String
        let login: SharedLogin
        /// The key in use; "" for none; nil when this service is not a key here (skip it).
        let read: @MainActor () -> String?
        /// Uses the key as if typed; false when the service refused it.
        let apply: @MainActor (String) async throws -> Bool
        let clear: @MainActor () -> Void
    }

    /// Set by the app: the profile in use's services, and how to give that profile a login of its own.
    var slots: @MainActor () -> [Slot] = { [] }
    var takeOwnLogin: @MainActor (SharedLogin) -> Void = { _ in }
    /// A key from the account was refused by its service.
    var refused: @MainActor () -> Void = {}

    private let account: AccountStore
    private let profiles: ProfileStore
    private let state = Prefs.named("morivia_sync")
    private let lock = SerialWork()

    /// What the keys read as when last looked at, and the push waiting to go after a change.
    private var lastSnapshot: String?
    private var pushTask: Task<Void, Never>?

    private struct Row {
        let index: Int
        let value: String
        let at: Int64
        let service: String
    }

    init(account: AccountStore, profiles: ProfileStore) {
        self.account = account
        self.profiles = profiles
    }

    /**
     * Forgets what this TV and the account last agreed on, at every sign-in and sign-out. A TV that has just signed
     * in knows nothing yet: it takes the account's keys, and a key missing here is never read as one cleared here.
     */
    func newSession() {
        let old: [String] = state.keys.filter { $0.hasPrefix("keys_") }
        if old.isEmpty { return }
        state.edit { e in
            for key in old { e.remove(key) }
        }
    }

    /**
     * Calls [push] a moment after [snapshot] reads differently, so a key typed, changed or cleared on this TV goes to
     * the account. The first reading is only remembered. A newer change waits for its own moment.
     */
    func watch(_ snapshot: @escaping @MainActor () -> String, push: @escaping @MainActor () async -> Void) {
        let now: String = withObservationTracking {
            snapshot()
        } onChange: { [weak self] in
            Task { @MainActor in self?.watch(snapshot, push: push) }
        }
        if let last = lastSnapshot, last != now {
            pushTask?.cancel()
            pushTask = Task { @MainActor in
                try? await Task.sleep(for: .milliseconds(KeySync.pushAfterMs))
                if Task.isCancelled { return }
                await push()
            }
        }
        lastSnapshot = now
    }

    /// Brings the profile in use's keys and the account's rows in step. [profileNumber] gives a profile's number on
    /// the account, or nil while it has none. A failure (an older account database without the table) leaves the keys
    /// on this TV as they are.
    func sync(_ profileNumber: @escaping @MainActor (String?) -> Int?) async {
        guard account.signedIn, let user = account.userId, let id = profiles.activeId else { return }
        await lock.run { [self] in
            do {
                try await self.syncAll(user, id, profileNumber)
            } catch {
                print("MoriviaSync: Key sync skipped")
            }
        }
    }

    private func syncAll(_ user: String, _ id: String, _ profileNumber: @MainActor (String?) -> Int?) async throws {
        let path: String = "/rest/v1/account_keys?user_id=eq.\(user)&select=user_id,profile_index,service,value,updated_at"
        let text: String = try await account.userGet(path)
        var rows: [Row] = []
        for item in parseArray(text) {
            guard let o = item as? JSONObject else { continue }
            // Never a key of another account, whatever the server answers.
            if o.str("user_id") != user { continue }
            let index: Int = o.int("profile_index") ?? -1
            let at: Int64 = o.long("updated_at") ?? 0
            rows.append(Row(index: index, value: o.str("value").trimmed, at: at, service: o.str("service")))
        }
        func row(_ index: Int?, _ service: String) -> Row? {
            guard let index else { return nil }
            return rows.first { $0.index == index && $0.service == service }
        }

        let first: String = profiles.primaryId ?? id
        let mine: Int? = profileNumber(id)
        let firstNumber: Int? = profileNumber(first)
        for slot in slots() {
            // A row of its own on the account: this profile gets a login of its own here.
            if id != first && row(mine, slot.service) != nil && !profiles.ownsLogin(id, slot.login) {
                takeOwnLogin(slot.login)
            }
            let owned: Bool = id != first && profiles.ownsLogin(id, slot.login)
            let ownIndex: Int? = owned ? mine : firstNumber
            let own: Row? = row(ownIndex, slot.service)
            let fallbackRow: Row? = row(0, slot.service)
            let remote: Row? = own ?? fallbackRow
            // Where a key typed here goes: the profile's own row, or for the first profile's logins its row if it has
            // one, else row 0.
            let target: Int?
            if owned {
                target = mine
            } else if own != nil {
                target = firstNumber
            } else {
                target = 0
            }
            // A profile not on the account yet has no number: it waits.
            guard let target else { continue }
            let holder: String = owned ? "own_\(id)" : "first"
            let targetExists: Bool = own != nil || (target == 0 && remote != nil)
            do {
                try await one(slot, holder: holder, remote: remote, fallback: owned && own == nil, target: target,
                              targetExists: targetExists)
            } catch let stop as CancellationError {
                throw stop
            } catch {
                print("MoriviaSync: Key sync skipped for \(slot.service)")
            }
        }
    }

    private func one(_ slot: Slot, holder: String, remote: Row?, fallback: Bool, target: Int, targetExists: Bool) async throws {
        guard let local = slot.read() else { return }
        let base: String = "keys_\(holder)_\(slot.service)"
        let agreed: String = state.string("\(base)_hash", "")
        let agreedAt: Int64 = state.long("\(base)_at", 0)
        let agreedIndex: Int = state.int("\(base)_index", -1)
        // Only what happened is written down, never a key.
        func log(_ what: String) { print("MoriviaSync: Key \(slot.service) (\(holder)): \(what)") }
        let remoteKey: RemoteKey? = remote.map { RemoteKey(index: $0.index, at: $0.at) }
        let step: KeyStep = keyStep(localHash: Self.hash(local), agreed: agreed, agreedAt: agreedAt, agreedIndex: agreedIndex,
                                    remote: remoteKey, fallback: fallback)
        switch step {
        case .nothing:
            return
        case .sendOwn:
            // A login of this profile's own, changed here, goes up before row 0 (everyone's default) is looked at.
            try await upload(slot.service, base: base, local: local, target: target)
            log("sent to row \(target)")
        case .followAccount:
            // Changed on the site (or another TV) since the two last agreed: the TV takes it.
            guard let remote else { return }
            if remote.value == local {
                log("same as row \(remote.index)")
                remember(base, local, at: remote.at, index: remote.index)
            } else if remote.value.isEmpty {
                slot.clear()
                log("cleared by row \(remote.index)")
                remember(base, "", at: remote.at, index: remote.index)
            } else if try await slot.apply(remote.value) {
                log("taken from row \(remote.index)")
                remember(base, remote.value, at: remote.at, index: remote.index)
            } else {
                // Refused by the service: the TV keeps what it had, and does not send it over the site's key.
                log("row \(remote.index) refused by the service")
                remember(base, local, at: remote.at, index: remote.index)
                refused()
            }
        case .clearHere:
            // Taken away on the site: the key goes from the TV too, unless it was changed here meanwhile.
            if !local.isEmpty { slot.clear() }
            log("row taken away on the site, cleared here")
            remember(base, "", at: 0, index: -1)
        case .removeOnAccount:
            // Cleared here, by the viewer, after this TV and the account agreed on it: the account follows.
            guard let user = account.userId else { return }
            // Only a row of this login's own goes; row 0 serves the other profiles too.
            if targetExists && (target != 0 || holder == "first") {
                let path: String = "/rest/v1/account_keys?user_id=eq.\(user)&profile_index=eq.\(target)&service=eq.\(slot.service)"
                try await account.userSend("DELETE", path)
            }
            log("cleared here, row \(target) removed")
            remember(base, "", at: 0, index: -1)
        case .send:
            // Typed here: the account follows.
            try await upload(slot.service, base: base, local: local, target: target)
            log("sent to row \(target)")
        }
    }

    private func remember(_ base: String, _ value: String, at: Int64, index: Int) {
        let hashed: String = Self.hash(value)
        state.edit { e in
            e.put("\(base)_hash", hashed)
            e.put("\(base)_at", at)
            e.put("\(base)_index", index)
        }
    }

    private func upload(_ service: String, base: String, local: String, target: Int) async throws {
        guard let user = account.userId else { return }
        let now: Int64 = nowMs()
        let row: JSONObject = [
            "user_id": user,
            "profile_index": target,
            "service": service,
            "value": local,
            "updated_at": now
        ]
        let body: String = jsonString([row])
        try await account.userSend("POST", "/rest/v1/account_keys?on_conflict=user_id,profile_index,service", body: body,
                                   prefer: "resolution=merge-duplicates,return=minimal")
        remember(base, local, at: now, index: target)
    }

    /// The key as this TV remembers it: a salted SHA-256, never the key itself. "" stays "".
    static func hash(_ value: String) -> String {
        if value.isEmpty { return "" }
        let digest = SHA256.hash(data: Data("morivia-key:\(value)".utf8))
        return digest.map { String(format: "%02x", $0) }.joined()
    }

    /// How long after a change on this TV the keys go to the account.
    static let pushAfterMs = 2_000
}

/// A key's row on the account, as far as deciding what to do goes.
struct RemoteKey: Equatable {
    let index: Int
    let at: Int64
}

enum KeyStep: Equatable {
    case nothing, sendOwn, followAccount, clearHere, removeOnAccount, send
}

/**
 * What one key sync does with a key. [localHash] is the key here ("" for none), [agreed] and [agreedAt] what this TV
 * and the account last agreed on (forgotten at every sign-in, see [KeySync.newSession]). A key is only removed from
 * the account when this TV had agreed on one with it and the viewer cleared it here since: a key merely missing here,
 * as on a TV that has just signed in, never takes the account's key away.
 */
func keyStep(localHash: String, agreed: String, agreedAt: Int64, agreedIndex: Int, remote: RemoteKey?, fallback: Bool) -> KeyStep {
    if fallback && !localHash.isEmpty && localHash != agreed { return .sendOwn }
    if let remote, remote.at > agreedAt || remote.index != agreedIndex { return .followAccount }
    if remote == nil && agreedAt > 0 && localHash == agreed { return .clearHere }
    if localHash == agreed { return .nothing }
    if !localHash.isEmpty { return .send }
    if !agreed.isEmpty && agreedAt > 0 { return .removeOnAccount }
    return .nothing
}

// MARK: - The app's keys

extension AppModel {
    /// The services whose API keys go both ways with morivia.app, for the profile in use.
    func keySlots() -> [KeySync.Slot] {
        let tmdb: TmdbStore = self.tmdb
        let mdblist: MdblistStore = self.mdblist
        let settings: ProfileSettings = self.settings
        let debrid: DebridStore = self.debrid
        var list: [KeySync.Slot] = []
        list.append(KeySync.Slot(service: "tmdb", login: .tmdb,
                                 read: { tmdb.apiKey ?? "" },
                                 apply: { key in try await tmdb.connect(key) },
                                 clear: { tmdb.disconnect() }))
        list.append(KeySync.Slot(service: "mdblist", login: .mdblistKey,
                                 read: { mdblist.apiKey ?? "" },
                                 apply: { key in
                                     do {
                                         try await mdblist.connectKey(key)
                                         return true
                                     } catch is TrackingRefused {
                                         return false
                                     }
                                 },
                                 clear: { mdblist.removeKey() }))
        list.append(KeySync.Slot(service: "introdb", login: .skipTimes,
                                 read: { settings.introDbKey },
                                 apply: { key in
                                     settings.changeIntroDbKey(key)
                                     return true
                                 },
                                 clear: { settings.changeIntroDbKey("") }))
        list.append(KeySync.Slot(service: "animeskip", login: .skipTimes,
                                 read: { settings.animeSkipId },
                                 apply: { key in
                                     settings.changeAnimeSkipId(key)
                                     return true
                                 },
                                 clear: { settings.changeAnimeSkipId("") }))
        for service in DebridService.allCases {
            list.append(KeySync.Slot(service: service.key, login: .debrid,
                                     read: { debrid.pastedKey(service) },
                                     apply: { key in
                                         do {
                                             try await debrid.connectWithKey(service, key)
                                             return true
                                         } catch let refusal as DebridError {
                                             if refusal.reason == .badKey { return false }
                                             throw refusal
                                         }
                                     },
                                     clear: { debrid.disconnect(service) }))
        }
        return list
    }

    /// What the keys of the profile in use are now, read so a change is noticed. Kept in memory only.
    func keySnapshot() -> String {
        let accounts: [String] = debrid.accounts.map { "\($0.key.key)=\($0.value)" }.sorted()
        let parts: [String] = [
            profiles.activeId ?? "",
            tmdb.apiKey ?? "",
            mdblist.apiKey ?? "",
            settings.introDbKey,
            settings.animeSkipId,
            accounts.joined(separator: ",")
        ]
        return parts.joined(separator: "\n")
    }

    /// Brings the keys in step with the account; never fails the account sync it runs in.
    func syncKeys() async {
        let sync: AccountSync = self.sync
        await keySync.sync { id in sync.numberOf(id) }
    }

    /// Wires the key sync up: its services, a login of the profile's own, the notice for a refused key, and a push a
    /// moment after any key changes on this TV.
    func startKeySync() {
        keySync.slots = { [weak self] in self?.keySlots() ?? [] }
        keySync.takeOwnLogin = { [weak self] login in self?.changeOwnLogin(login, own: true) }
        keySync.refused = { [weak self] in self?.showNotice("account_key_refused") }
        keySync.watch({ [weak self] in self?.keySnapshot() ?? "" }, push: { [weak self] in await self?.syncKeys() })
    }
}
