import Foundation

// The add-on list, kept the same on this TV and on the account.
extension AccountSync {
    /// Whose add-on list the profile in use reads and the account keeps: its own, or the first profile's (379).
    private func addonOwner() -> String? {
        if let active = profiles.activeId, profiles.ownsAddons(active) { return active }
        return profiles.primaryId
    }

    /**
     * The profile's number on the account (from 1) whose add-ons the profile in use reads, for the add-ons page on
     * morivia.app; nil without an account or before the profile has reached it.
     */
    func addonPageNumber() -> Int? { active ? numberOf(addonOwner()) : nil }

    /// True once this TV has had the add-on list of the profile in use from the account at least once.
    var addonListHere: Bool { (addonOwner() ?? profiles.activeId).map { prefs.bool("addons_joined_\($0)") } ?? false }

    /// A list of the profile's own begun on this TV is empty and already the account's: entering it waits for nothing (379).
    func ownListStarted(_ profileId: String) { prefs.put("addons_joined_\(profileId)", true) }

    /// The add-on list changed on this TV: the account follows a moment later.
    func addonsChanged() {
        guard active, let profile = profiles.activeId else { return }
        addonsJob?.cancel()
        addonsJob = Task { @MainActor in
            guard (try? await pause(3_000)) != nil else { return }
            defer { if !Task.isCancelled { addonsJob = nil } }
            await lock.withLock {
                guard profiles.activeId == profile else { return }
                do {
                    followAccount()
                    try await pullProfiles()
                    try await syncAddonsInUse()
                } catch {
                    if calledOff(error) { return }
                    failed = true
                    addonsLeft = true
                }
            }
        }
    }

    /**
     * Reads only the add-on list of the profile in use from the account, as while the add-ons page on morivia.app is
     * open on a phone (388). Never waits behind a running sync: then that sync brings the list anyway.
     */
    func refreshAddons() async {
        guard active, profiles.activeId != nil, lock.tryLock() else { return }
        defer { lock.unlock() }
        try? await syncAddonsInUse()
    }

    /// The add-ons the profile in use reads, once its owner has a number on the account.
    func syncAddonsInUse() async throws {
        guard let owner = addonOwner(), let n = numberOf(owner), let user = account.userId else { return }
        // What waited goes with this; a change made meanwhile starts its own round.
        let waited = addonsLeft
        addonsLeft = false
        do { try await syncAddons(n, owner, user) } catch {
            if waited { addonsLeft = true }
            throw error
        }
    }

    /**
     * Both ways: an add-on added, taken away, switched off or moved on one side is added, taken away or moved on the
     * other. Every change reaches Home as one, and none at all when the list ends as it was.
     */
    private func syncAddons(_ n: Int, _ profile: String, _ user: String) async throws {
        // [profile] is the list's owner; the one in use may be another.
        let inUse = profiles.activeId
        let answer = try await account.userGet("/rest/v1/addons?user_id=eq.\(user)&profile_id=eq.\(n)&select=*")
        // By the address the TV knows an add-on by; the account's own spelling is kept for writing back.
        var remote = InOrder<String, JSONObject>()
        var order: [String] = []
        for row in stable(rows(answer), { ($0.int("sort_order") ?? 0) < ($1.int("sort_order") ?? 0) }) {
            let url = AddonStore.normalize(row.str("url"))
            if row.str("url").trimmed.isEmpty || remote.has(url) { continue }
            remote[url] = row
            order.append(url)
        }
        let on = order.filter { url in remote[url].map { $0.isNull("enabled") || $0.bool("enabled") } ?? false }
        var known = Set(prefs.stringSet("addons_\(profile)").map(AddonStore.normalize))
        var skip = prefs.stringSet("addons_skip_\(profile)")
        func here() -> [String] { addons.addons.map(\.manifestUrl) }
        // An account with nothing where this TV knew several: its list was started over, so this TV fills it again.
        if addonListStartedOver(order, known) { known = [] }
        let firstJoin = !prefs.bool("addons_joined_\(profile)")
        if firstJoin {
            // Add-ons another account left on this TV stay on the TV only.
            if !prefs.bool("carry", true) { skip.formUnion(here().filter { !remote.has($0) }) }
            prefs.edit { $0.put("addons_joined_\(profile)", true).put("addons_skip_\(profile)", skip) }
        }
        applying = true
        defer { applying = false }
        try await addons.batch {
            if firstJoin {
                // Defaults a guest was given by an earlier build leave this TV unless the account has them itself: nothing
                // goes up to an account because it was a default.
                let given = addons.guestDefaults
                let drop = guestDefaultsToDrop(remote: Set(order), here: Array(given))
                for a in addons.addons where drop.contains(a.manifestUrl) { addons.remove(a) }
                given.forEach { addons.forgetGuestDefault($0) }
            }
            let removed = addons.removedByUser
            let plan = planAddons(remote: order, on: on, known: known, here: here(), removedByUser: removed)
            // Taken away or switched off on the account: goes from this TV too.
            for a in addons.addons where plan.removeHere.contains(a.manifestUrl) { addons.remove(a) }
            known.formIntersection(on)
            // On the account and not here (new, or lost here without the viewer taking it away): installed here.
            for url in plan.installHere {
                _ = try? await addons.install(url)
                if here().contains(url) { known.insert(url) }
            }
            guard profiles.activeId == inUse else { return }
            // Taken away here by the viewer, and only that: goes from the account. The row is named by its id
            // where the account gives one, so the address (which can hold a key) stays out of the request line.
            for url in plan.deleteRemote {
                let row = remote[url] ?? [:]
                let filter = row.isNull("id") ? "url=eq." + urlEncode(row.text("url") ?? url) : "id=eq." + urlEncode("\(row["id"]!)")
                try await OwnWrites.around { try await account.userSend("DELETE", "/rest/v1/addons?user_id=eq.\(user)&profile_id=eq.\(n)&\(filter)") }
                known.remove(url)
            }
            // The account takes so many for each profile (397): what it has stays, then as many more as there is room for, in
            // the order they stand here. The rest stay on this TV only, and nothing takes them for removed on the account.
            let kept = order.filter { !plan.deleteRemote.contains($0) }.count
            // Told, or the account has no such add-on any more.
            addons.forgetRemoved(removed.filter { plan.deleteRemote.contains($0) || !remote.has($0) })
            let (mine, left) = AccountLimits.addonsThatFit(here().filter { !skip.contains($0) && (!remote.has($0) || on.contains($0)) },
                                                           onAccount: remote.has, kept: kept)
            // What the account has once this is over: one added here while it is sent is no part of it, and goes with the next (397).
            var sent = mine
            let theirs = on.filter(mine.contains)
            if let last = prefs.string("addons_order_\(profile)"), mine.joined(separator: "\n") == last, theirs.count == mine.count, theirs != mine {
                // Only the order changed, and it changed on the account.
                await addons.arrange(theirs + here().filter { !theirs.contains($0) })
                sent = theirs
            } else if mine != theirs {
                // Added or moved here: the account takes this TV's list.
                let body: [JSONObject] = mine.enumerated().compactMap { i, url in
                    guard let addon = addons.addons.first(where: { $0.manifestUrl == url }) else { return nil }
                    return ["profile_id": n, "url": remote[url]?.str("url") ?? url, "name": addon.name, "sort_order": i, "enabled": true]
                }
                if !body.isEmpty {
                    try await OwnWrites.around {
                        try await account.userSend("POST", "/rest/v1/addons?on_conflict=user_id,profile_id,url", body: jsonString(body),
                                                   prefer: "resolution=merge-duplicates,return=minimal")
                    }
                }
            }
            known.formUnion(sent)
            prefs.edit { $0.put("addons_\(profile)", known).put("addons_order_\(profile)", sent.joined(separator: "\n")) }
            if prefs.int("addons_over_\(profile)") != left {
                prefs.put("addons_over_\(profile)", left)
                roomChanged()
            }
        }
    }
}

/// What the account has room for in each profile (397).
enum AccountLimits {
    static let addons = 50
    static let library = LibraryImport.limit

    /// Of [mine], in its order, the add-ons that are on the account, or go there now, and how many there is no room for.
    /// [kept] is how many the account holds, those switched off too.
    static func addonsThatFit(_ mine: [String], onAccount: (String) -> Bool, kept: Int) -> (there: [String], left: Int) {
        var room = addons - kept
        let there = mine.filter { url in
            if onAccount(url) { return true }
            room -= 1
            return room >= 0
        }
        return (there, mine.count - there.count)
    }

    /// Of what waits to go into the Library ([saved]), what goes: titles the account has already, then the newest ones for
    /// as long as there is room. The keys of the rest stay on this TV only.
    static func titlesThatFit(_ saved: [SavedTitle], onAccount: Set<String>) -> (go: [SavedTitle], left: Set<String>) {
        var room = library - onAccount.count
        var left: Set<String> = []
        let go = stable(saved) { $0.addedAt > $1.addedAt }.filter { one in
            let key = LibraryImport.key(one.title)
            if onAccount.contains(key) { return true }
            room -= 1
            if room < 0 { left.insert(key) }
            return room >= 0
        }
        return (go, left)
    }

    /// Whether the account answered that the Library has no room for more.
    static func libraryFull(_ error: AccountError) -> Bool { (error.message + error.body).contains("Library is full") }
}

/// What one add-on sync does: the account wins, and only add-ons the viewer took away here are deleted there.
struct AddonPlan: Equatable {
    let removeHere: [String]
    let installHere: [String]
    let deleteRemote: [String]
}

/**
 * [remote] is every add-on on the account, [on] those switched on, [known] what this TV has seen on the account,
 * [here] what this TV has now and [removedByUser] what the viewer took away on this TV.
 */
func planAddons(remote: [String], on: [String], known: Set<String>, here: [String], removedByUser: Set<String>) -> AddonPlan {
    AddonPlan(removeHere: here.filter { remote.contains($0) ? !on.contains($0) : known.contains($0) },
              installHere: on.filter { !here.contains($0) && !removedByUser.contains($0) },
              deleteRemote: remote.filter { !here.contains($0) && removedByUser.contains($0) })
}

/// The guest defaults given by an earlier build that leave this TV when a profile first joins an account: every one
/// the account does not have itself, also when the account has no add-ons. Nothing goes up because it was a default.
func guestDefaultsToDrop(remote: Set<String>, here defaults: [String]) -> [String] { defaults.filter { !remote.contains($0) } }

/// Whether the account's add-on list was started over: nothing there where this TV knew several.
func addonListStartedOver(_ remote: [String], _ known: Set<String>) -> Bool { remote.isEmpty && known.count >= 2 }
