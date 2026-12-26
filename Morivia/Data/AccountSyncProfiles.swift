import Foundation

// The profiles, their PINs, their order and what each keeps for itself, in step with the account.
extension AccountSync {
    // MARK: Fetching the list

    /**
     * A TV with no profile yet takes the account's first one as its primary profile. The others are
     * paired by name, and those the TV does not have are added. With [mayRest] the list read less than ten seconds ago
     * still counts (395); waiting removals and the PIN locks go to and come from the account all the same.
     */
    func pullProfiles(mayRest: Bool = false) async throws {
        try await retryDeletes()
        if mayRest && listMemory.recent(account.userId, now: Uptime.ms) {
            let locked = try await lockedNumbers()
            // A lock that is gone may mean that the profile is gone: only the list itself tells.
            let opened = profiles.profiles.contains { p in p.accountPin && numberOf(p.id).map { !locked.contains($0) } ?? false }
            if !opened {
                followLocks(listMemory.numbers, locked)
                return
            }
        }
        listMemory.begin()
        let rows = try await profileRows()
        let locked = try await lockedNumbers()
        // A profile deleted here whose removal the account has not taken yet is not brought back (380); its number
        // stays taken below (sendProfiles gets every row), so no new profile is given it meanwhile.
        settleNewFirst(rows)
        for row in PendingDeletes.withoutPending(rows, pendingDeletes, number: Self.indexOf).sorted(by: { Self.indexOf($0) < Self.indexOf($1) }) {
            pair(row, locked: locked)
        }
        listAsked(true)
        followFirst()
        // The locks before anything is sent: a call that fails below leaves no locked profile open here.
        let onAccount = Set(rows.map(Self.indexOf))
        followLocks(onAccount, locked)
        var byIndex: [Int: JSONObject] = [:]
        for row in rows { byIndex[Self.indexOf(row)] = row }
        try await sendProfiles(byIndex)
        // Read before this TV's own choices go up, so a choice that just went up is not undone by the rows read before it.
        followOwnAddons(rows)
        try await sendOwnAddons()
        followOwnData(rows)
        try await sendOwnData()
        followPictureLinks(rows)
        try await sendPictureLinks()
        try await followOrder(rows)
        listMemory.applied(account.userId, onAccount, now: Uptime.ms)
        if newFirst?.taken == true || firstMet { firstMade() }
        firstMet = false
    }

    private static func indexOf(_ row: JSONObject) -> Int { row.int("profile_index") ?? 0 }

    /// Ties one of the account's profiles to the one it is here, or makes it.
    private func pair(_ row: JSONObject, locked: Set<Int>) {
        let n = Self.indexOf(row)
        let name = row.str("name").trimmed
        if n < 1 || name.isEmpty { return }
        var local = profiles.profiles.first { prefs.int("number_\($0.id)") == n }
        // The number was meant for a profile made here that never got there, and another device took it first (397): what is
        // there is a profile of its own, and the one made here goes up under a number of its own.
        if let made = local, !isThatOne(made, row) {
            untie(made.id, n)
            local = nil
        }
        if local == nil, let same = profiles.profiles.first(where: { prefs.int("number_\($0.id)") == 0 && $0.name.lowercased() == name.lowercased() }) {
            // A first profile made here meets the account's: what lies there comes here first, and is not written over (395).
            if same.id == profiles.primaryId { meetsFirst() }
            local = same
        }
        // Added once only: a profile removed on this TV stays removed. The account has six at most, and those always show here,
        // also beside one made here that it had no room for (397).
        if local == nil && !prefs.bool("added_\(n)") {
            // With its lock from the first moment it shows.
            local = profiles.create(name, accountTheme(row) ?? themeFor(row.str("avatar_color_hex")), avatar: accountAvatar(row) ?? "",
                                    accountPin: locked.contains(n))
        }
        if let local { prefs.edit { $0.put("number_\(local.id)", n).put("added_\(n)", true).put("met_\(local.id)", true) } }
    }

    /// Whether the account's [row], with the number of [local], is that profile: it has been there as this one before, or it is
    /// what was sent up without an answer, or it has the same name.
    private func isThatOne(_ local: Profile, _ row: JSONObject) -> Bool {
        if onAccount(local.id) || newFirst?.profileId == local.id { return true }
        return prefs.string("asked_\(local.id)") == stateOf(row) || row.str("name").trimmed.lowercased() == local.name.trimmed.lowercased()
    }

    /// The name, theme and picture of one of the account's profiles, as they are written down here.
    private func stateOf(_ row: JSONObject) -> String { profileState(row.str("name").trimmed, row.str("theme"), row.str("avatar")) }

    /// The account's profiles as they are now, from the newest function the server has.
    private func profileRows() async throws -> [JSONObject] {
        // v4 (382) also says whether each profile uses the first one's add-ons, plugins, Collections and media servers, its
        // picture link and its place; an older server without it still gives the profiles.
        // Only a server that says it has no such function is asked in the older form: no answer at all is no answer for any
        // of them, and four waits in a row would keep the viewer on the sign-in page.
        for name in ["sync_pull_profiles_v4", "sync_pull_profiles_v3", "sync_pull_profiles_v2"] {
            do { return try listed(try await account.userRpc(name)) } catch let e as AccountError where TvCode.noSuchFunction(e.code, e.body) {}
        }
        return try listed(try await account.userRpc("sync_pull_profiles"))
    }

    /// The profiles in [answer]; one that is no list at all is no answer, never an account without profiles.
    private func listed(_ answer: String) throws -> [JSONObject] {
        guard parseJSON(answer) is [Any] else { throw AccountError(message: "no_list") }
        return rows(answer)
    }

    // MARK: The account's first profile, made here (395, [NewFirst])

    /// A first profile made here that the account has not answered for, or whose own copies are not up yet.
    var newFirst: NewFirst? {
        get { NewFirst(prefs.string(Names.newFirst)) }
        set { prefs.put(Names.newFirst, newValue?.text) }
    }

    /// The account's first profile is another device's: from here on its copies come here before any go up.
    private func meetsFirst() {
        firstMet = true
        firstElsewhere()
    }

    /// Whether the account holds profile [id], as far as this TV has seen (395).
    func onAccount(_ id: String) -> Bool { prefs.contains("sent_\(id)") || prefs.bool("met_\(id)") }

    /// Whether [id] is a first profile just made here whose own copies take the place of the account's rows (395).
    func replacesRows(_ id: String) -> Bool { newFirst.map { $0.taken && $0.profileId == id } ?? false }

    /// The own copies of the first profile [id] are on the account.
    func rowsReplaced(_ id: String) { if newFirst?.profileId == id { newFirst = nil } }

    /// Reads from the account's profiles whether the first one, made here ([asked]), got there, and it alone.
    @discardableResult
    private func settleNewFirst(_ rows: [JSONObject], asked: NewFirst? = nil, wasThere: Bool = false) -> NewFirst.Answer? {
        guard var asked = asked ?? newFirst else { return nil }
        guard profiles.profiles.contains(where: { $0.id == asked.profileId }) else {
            newFirst = nil
            return nil
        }
        if asked.taken { return .ours }
        var there: [Int: String] = [:]
        for row in PendingDeletes.withoutPending(rows, pendingDeletes, number: Self.indexOf) {
            there[Self.indexOf(row)] = stateOf(row)
        }
        let answer = asked.answer(there, wasThere: wasThere)
        switch answer {
        case .missing: break
        case .ours:
            asked.taken = true
            newFirst = asked
        case .alike:
            newFirst = nil
        case .notOurs:
            newFirst = nil
            prefs.edit { $0.remove("number_\(asked.profileId)").remove("added_\(asked.number)") }
        }
        return answer
    }

    /**
     * The first profile here was made while another device made the account's (395): the lowest number is first, as on
     * every other TV, and the one made here goes on with what it has as lists of its own, last in the row as any new one.
     */
    private func followFirst() {
        guard let made = profiles.primaryId, numberOf(made) == nil else { return }
        let numbered = profiles.profiles.compactMap { p in numberOf(p.id).map { (p.id, $0) } }
        guard let first = numbered.min(by: { $0.1 < $1.1 }) else { return }
        profiles.makePrimary(first.0)
        profiles.arrange(profiles.profiles.map(\.id).filter { $0 != made })
        _ = profiles.startsOwnAddons(made)
        profiles.setOwnAddons(made, true)
        for kind in OwnData.allCases {
            _ = profiles.startsOwnData(made, kind)
            profiles.setOwnData(made, kind, true)
        }
        for login in SharedLogin.allCases {
            _ = profiles.startsOwnLogin(made, login)
            profiles.setOwnLogin(made, login, true)
        }
        prefs.edit { e in
            e.put(Names.ownAddonsPending + made, true)
            OwnData.allCases.forEach { e.put(ownDataPending($0, made), true) }
        }
        meetsFirst()
    }

    // MARK: PIN locks

    /// The numbers of the account's profiles that have a PIN.
    private func lockedNumbers() async throws -> Set<Int> {
        let found = rows(try await account.userRpc("sync_pull_profile_locks")).filter { $0.bool("pin_enabled") }
        locksRead = Set(found.map(Self.indexOf))
        return locksRead
    }

    /// A lock set on the account locks the profile here, and one taken away there opens it here.
    private func followLocks(_ onAccount: Set<Int>, _ locked: Set<Int>) {
        for local in profiles.profiles {
            guard let n = numberOf(local.id), onAccount.contains(n) else { continue }
            guard let lock = AccountLocks.follow(lockedHere: local.accountPin, lockedOnAccount: locked.contains(n),
                                                 changing: pinsChanging[local.id] != nil) else { continue }
            var p = local
            p.accountPin = lock
            if !lock { p.pinHash = nil }
            profiles.update(p)
        }
    }

    /// The row profile_pin_check and profile_pin_change answer with.
    struct PinCheck: Equatable {
        let ok: Bool
        let attemptsLeft: Int
        let retryAfterSeconds: Int

        init(_ raw: String) {
            let answer = parseJSON(raw)
            let row = (answer as? [Any])?.first as? JSONObject ?? answer as? JSONObject ?? [:]
            ok = row.bool("ok")
            attemptsLeft = row.int("attempts_left") ?? 0
            retryAfterSeconds = row.int("retry_after_seconds") ?? 0
        }
    }

    /**
     * Asks the account whether [pin] opens the profile. Nil when the account could not be asked
     * (offline, or the profile is not on the account): the TV then goes by the last PIN that was right.
     */
    func checkPin(_ profile: Profile, _ pin: String) async -> PinCheck? {
        guard active, let n = numberOf(profile.id) else { return nil }
        // The account counts wrong tries too: five lock the profile's PIN there for three minutes (386). So one PIN
        // typed is one try: it is never sent again by itself when the line is cut (395).
        return (try? await account.userRpcOnce("profile_pin_check", ["p_profile_id": n, "p_pin": pin])).map(PinCheck.init)
    }

    /// What became of a PIN change sent to the account (391).
    enum PinChange { case saved, refused, notSent, noAccount, lockedElsewhere }

    /**
     * Whether the account has a PIN on this profile that this TV has not heard of (395): one set on another TV or on the
     * site meanwhile. The lock is then shown here too. No when the account cannot be asked: the change itself then tells.
     */
    func lockedElsewhere(_ profileId: String) async -> Bool {
        guard active, let n = numberOf(profileId), let locked = try? await lockedNumbers(), locked.contains(n) else { return false }
        showLock(profileId)
        return true
    }

    /// The profile is locked on the account: its lock is shown here too.
    private func showLock(_ profileId: String) {
        guard var p = profiles.profiles.first(where: { $0.id == profileId }), !p.accountPin else { return }
        p.accountPin = true
        profiles.update(p)
    }

    /**
     * A PIN chosen or taken away on this TV goes to the account, so every TV asks for the same one. A profile locked
     * there needs its [current] PIN, which the account checks (378). The lock on this TV changes only once the account
     * has said yes (391): then the profile, read afresh, takes the new PIN. No second try is made by itself, since a
     * change sent twice could count as a wrong PIN on the account; when the answer is lost, the account is asked once
     * whether it took the change (395, [tookPin]).
     */
    func setPin(_ profileId: String, _ pin: String?, current: String? = nil) async -> PinChange {
        guard active else { return .noAccount }
        // The account asked the TV to slow down: said at once instead of after a wait nobody sees (395).
        if AccountCooldown.turnsAway() { return .notSent }
        // Until the account answers, a read of the profiles leaves this lock as this TV has it (381).
        pinsChanging[profileId, default: 0] += 1
        defer {
            let left = (pinsChanging[profileId] ?? 1) - 1
            pinsChanging[profileId] = left > 0 ? left : nil
        }
        return await lock.withLock {
            do {
                followAccount()
                try await pullProfiles()
                guard let n = numberOf(profileId) else { return .notSent }
                let lockedBefore = locksRead.contains(n)
                // Locked on another TV meanwhile (395): sent without the PIN it has, the change would only count as a
                // wrong try there.
                if AccountLocks.lockedMeanwhile(pin: pin, current: current, lockedOnAccount: lockedBefore) {
                    showLock(profileId)
                    return .lockedElsewhere
                }
                var ok: Bool
                do {
                    ok = PinCheck(try await account.userRpcOnce("profile_pin_change", [
                        "p_profile_id": n, "p_current_pin": current ?? "", "p_new_pin": pin ?? ""])).ok
                } catch {
                    guard AccountLocks.answerLost(error), try await tookPin(n, pin, lockedBefore: lockedBefore) else { throw error }
                    ok = true
                }
                guard ok else { return .refused }
                // Under the same lock as every fetch, so no read of the profiles falls between the yes and this.
                if var p = profiles.profiles.first(where: { $0.id == profileId })?.withPin(pin) {
                    p.accountPin = pin != nil
                    profiles.update(p)
                }
                return .saved
            } catch {
                failed = true
                listMemory.failed()
                return .notSent
            }
        }
    }

    /**
     * Whether the account took a PIN change whose answer never came (395). A lock set or taken away shows in the account's
     * lock state; a lock that only got another PIN is asked with the new one, once, since a wrong PIN counts as a try.
     */
    private func tookPin(_ n: Int, _ pin: String?, lockedBefore: Bool) async throws -> Bool {
        if let pin, AccountLocks.asksNewPin(pin: pin, lockedBefore: lockedBefore) {
            return PinCheck(try await account.userRpcOnce("profile_pin_check", ["p_profile_id": n, "p_pin": pin])).ok
        }
        return try await lockedNumbers().contains(n) == (pin != nil)
    }

    // MARK: The order

    /**
     * The profiles show in the account's order on every TV and on the site (378). The first time an account has no
     * order yet, the order this TV had is sent up once, so a move made before stays.
     */
    private func followOrder(_ rows: [JSONObject]) async throws {
        guard rows.contains(where: { $0.keys.contains("sort_order") }) else { return }
        // A move made here the account has not taken yet goes again, instead of following the account's older order;
        // once it has gone, the account is followed again (391).
        if prefs.bool(Names.orderPending) {
            do { try await sendOrderNow() } catch {
                if calledOff(error) { throw error }
                listMemory.failed()
            }
            return
        }
        let placed = rows.map { (Self.indexOf($0), $0.isNull("sort_order") ? nil : $0.int("sort_order")) }
        if placed.allSatisfy({ $0.1 == nil }) {
            if prefs.bool(Names.orderSent) { return }
            let here = numbersHere
            if !here.isEmpty && here != here.sorted() { try await sendOrder(here) }
            prefs.put(Names.orderSent, true)
            return
        }
        prefs.put(Names.orderSent, true)
        var byNumber: [Int: String] = [:]
        for p in profiles.profiles { if let n = numberOf(p.id) { byNumber[n] = p.id } }
        profiles.arrange(accountOrder(placed).compactMap { byNumber[$0] })
    }

    /// The account's numbers of the profiles here, in the order they show.
    private var numbersHere: [Int] { profiles.profiles.compactMap { numberOf($0.id) } }

    private func sendOrder(_ numbers: [Int]) async throws {
        try await OwnWrites.around { try await account.userRpc("profiles_set_order", ["p_order": numbers]) }
    }

    private func sendOrderNow() async throws {
        let numbers = numbersHere
        if !numbers.isEmpty { try await sendOrder(numbers) }
        prefs.edit { $0.put(Names.orderSent, true).put(Names.orderPending, false) }
    }

    /// A profile moved on Who's watching: the account takes the new order at once.
    func orderChanged() {
        guard active else { return }
        // Kept until the account has the order, so a fetch meanwhile does not put the old one back (391).
        prefs.put(Names.orderPending, true)
        alone(onFailure: { self.listMemory.failed() }) {
            self.followAccount()
            try await self.sendOrderNow()
        }
    }

    // MARK: Changes made here

    /// A profile changed on this TV (name, colour or picture): the account follows straight away.
    func profilesChanged() {
        guard active else { return }
        alone {
            self.followAccount()
            try await self.pullProfiles()
        }
    }

    /// A profile removed on this TV goes from the account too, with what the account kept for it.
    func profileDeleted(_ profileId: String) {
        dropWaiting(profileId)
        guard let n = numberOf(profileId) else { return }
        // One the account never said it has (397): it may be there all the same, sent without an answer, or the number may be
        // another device's profile by now. So only a row that is still just what was sent goes; nothing sent, nothing goes.
        let there = onAccount(profileId) || replacesRows(profileId)
        let asked = prefs.string("asked_\(profileId)") ?? newFirst.flatMap { $0.profileId == profileId ? $0.sent : nil }
        untie(profileId, n)
        guard active, account.userId != nil, there || asked != nil else { return }
        prefs.put(Names.deletingAs + String(n), there ? nil : asked)
        // Kept until the account has it gone: a failed call (offline) is tried again on every fetch, and the profile
        // never comes back here meanwhile (380).
        pendingDeletes = PendingDeletes.added(pendingDeletes, n)
        alone { try await self.sendDelete(n) }
    }

    /// Forgets that profile [id] here is number [n] on the account.
    private func untie(_ id: String, _ n: Int) {
        prefs.edit { $0.remove("number_\(id)").remove("sent_\(id)").remove("seen_\(id)").remove("asked_\(id)").remove("met_\(id)").remove("added_\(n)") }
    }

    /// Profile numbers deleted on this TV that the account has not removed yet (380).
    var pendingDeletes: Set<Int> {
        get { PendingDeletes.decode(prefs.string(Names.deleting)) }
        set { prefs.put(Names.deleting, PendingDeletes.encode(newValue)) }
    }

    /// Asks the account to remove profile [n]. A failure keeps it for the next fetch.
    private func sendDelete(_ n: Int) async throws {
        guard let user = account.userId else { return }
        var done = true
        do {
            var row = "/rest/v1/profiles?user_id=eq.\(user)&profile_index=eq.\(n)"
            if let sent = prefs.string(Names.deletingAs + String(n)).flatMap(ProfileParts.init(_:)) {
                row += "&name=eq.\(urlEncode(sent.name))&theme=eq.\(urlEncode(sent.theme))&avatar=eq.\(urlEncode(sent.avatar))"
            }
            try await OwnWrites.around { try await account.userSend("DELETE", row) }
            prefs.remove(Names.deletingAs + String(n))
        } catch {
            if calledOff(error) { throw error }
            failed = true
            listMemory.failed()
            done = false
        }
        pendingDeletes = PendingDeletes.answered(pendingDeletes, n, done: done)
    }

    /// Removals the account has not taken yet go again before the profiles are read (380).
    private func retryDeletes() async throws {
        for n in pendingDeletes.sorted() { try await sendDelete(n) }
    }

    /**
     * The other way: a profile made or renamed on this TV goes to the account, so a new account
     * gets the profile its owner makes here. A name changed on the account comes to the TV, unless
     * the profile was changed here since the two last agreed.
     */
    private func sendProfiles(_ onAccount: [Int: JSONObject]) async throws {
        var held = Set(onAccount.keys)
        var taken = held
        for p in profiles.profiles { taken.insert(prefs.int("number_\(p.id)")) }
        // The first profile first, so it has the lowest number; every other new one a number above it (379), so a
        // new profile never becomes the first one on a TV that reads the account afresh (lowest number = first).
        let primary = profiles.primaryId
        let inTurn = profiles.profiles.filter { $0.id == primary } + profiles.profiles.filter { $0.id != primary }
        for id in inTurn.map(\.id) {
            // Read again each time: the viewer may have changed it while the one before was sent.
            guard let local = profiles.profiles.first(where: { $0.id == id }) else { continue }
            let given = prefs.int("number_\(local.id)")
            if let row = onAccount[given] {
                try await settle(local, given, row)
            } else if self.onAccount(local.id) {
                // It was on the account and is there no longer: removed on the site or on another TV, so it goes
                // from this one too. The account decides which profiles there are, also when none is left.
                dropWaiting(local.id)
                untie(local.id, given)
                removeProfile(local.id)
            } else {
                try await sendNew(local, given, first: local.id == primary, onAccount: onAccount, held: &held, taken: &taken)
            }
        }
    }

    /**
     * A profile made here goes up for the first time, with the number it was given before ([given]) or a free one. A number
     * another device took meanwhile is given up for the next, and what lies there is never written over (397). An account
     * with six profiles takes no more: this one then stays on this TV, and everything else goes on as usual.
     */
    private func sendNew(_ local: Profile, _ given: Int, first: Bool, onAccount: [Int: JSONObject], held: inout Set<Int>,
                         taken: inout Set<Int>) async throws {
        let here = profileState(local.name, local.theme.key, local.avatar)
        let becomesFirst = NewFirst.becomes(first: first, onAccount: onAccount.keys, removing: pendingDeletes)
        var n = given
        while held.count < maxProfiles {
            if n == 0 {
                let firstNumber = first ? nil : numberOf(profiles.primaryId)
                guard let free = newProfileNumber(taken, firstNumber: firstNumber, max: maxProfileNumber) else { return }
                n = free
                prefs.edit { $0.put("number_\(local.id)", n).put("added_\(n)", true) }
            }
            taken.insert(n)
            if becomesFirst {
                held.insert(n)
                return try await pushFirst(local, n, here)
            }
            switch try await insert(local, n, here) {
            case .there:
                held.insert(n)
                return
            case .noRoom:
                return untie(local.id, n)
            case .numberTaken:
                held.insert(n)
                untie(local.id, n)
                n = 0
            }
        }
        if n != 0 { untie(local.id, n) }
    }

    private enum Inserted { case there, numberTaken, noRoom }

    /// Sends [local] up as a new row, never over one that is there.
    private func insert(_ local: Profile, _ n: Int, _ here: String) async throws -> Inserted {
        prefs.put("asked_\(local.id)", profileState(local.name.trimmed, local.theme.key, local.avatar))
        do {
            try await OwnWrites.around {
                try await account.userSend("POST", "/rest/v1/profiles", body: jsonString(rowOf(local, n)), prefer: "return=minimal")
            }
            agree(local.id, sent: here, seen: here)
        } catch let e as AccountError {
            if e.code == 409 { return .numberTaken }
            if e.message.contains("too_many_profiles") || e.body.contains("too_many_profiles") { return .noRoom }
            // A server that takes no rows this way gets it as a change.
            guard [400, 403, 404, 405, 422].contains(e.code) else { throw e }
            try await push(local, n, here)
        }
        return .there
    }

    /// A profile as the account's table holds it.
    private func rowOf(_ local: Profile, _ n: Int) -> JSONObject {
        ["profile_index": n, "name": local.name.trimmed, "avatar_color_hex": accountColor(local.theme), "theme": local.theme.key,
         "avatar": local.avatar]
    }

    /// Brings one profile here ([local], number [n]) and the account's [row] of it to agree.
    private func settle(_ local: Profile, _ n: Int, _ row: JSONObject) async throws {
        // Name, theme and picture: what this TV last sent, and what it last saw on the account. A theme that was removed
        // from Morivia reads as Original here, so it is not sent up as a change.
        let here = profileState(local.name, local.theme.key, local.avatar)
        var sent = prefs.string("sent_\(local.id)").map(Self.withoutRetiredTheme)
        var seen = prefs.string("seen_\(local.id)").map(Self.withoutRetiredTheme)
        // It went up, but the answer never came: from there on the two are compared as ever (397).
        if sent == nil, let asked = prefs.string("asked_\(local.id)"), asked == stateOf(row) {
            sent = asked
            seen = asked
        }
        var theirs = local
        let name = row.str("name").trimmed
        if !name.isEmpty { theirs.name = name }
        if let theme = accountTheme(row) { theirs.theme = theme }
        if let avatar = accountAvatar(row) { theirs.avatar = avatar }
        let there = profileState(theirs.name, theirs.theme.key, theirs.avatar)
        guard let sent else {
            // The two met for the first time, such as one made on two TVs under the same name: the account's counts.
            if here != there { profiles.update(theirs) }
            agree(local.id, sent: there, seen: there)
            return
        }
        if !sent.hasPrefix(Self.stateV2) || sent != here {
            // Last sent by an older Morivia, before theme and picture went up, or changed here since it was last sent. What
            // was changed on the account meanwhile comes here instead of being written over, each part by itself (397).
            let both = ProfileParts.met(here: here, sent: sent, there: there, seen: seen)
            var now = local
            if let both, let theme = MoriviaTheme.allCases.first(where: { $0.key == both.theme }) {
                now.name = both.name
                now.theme = theme
                now.avatar = both.avatar
            }
            let state = profileState(now.name, now.theme.key, now.avatar)
            if state != here { profiles.update(now) }
            try await push(now, n, state)
        } else if seen != there {
            // Changed on the account (the site or another TV), and untouched here.
            profiles.update(theirs)
            agree(local.id, sent: there, seen: there)
        } else if row.isNull("theme") || row.isNull("avatar") {
            // The account has no theme or picture yet (set from the site, or by an older Morivia).
            try await push(local, n, here)
        }
    }

    private func agree(_ id: String, sent: String, seen: String) {
        prefs.edit { $0.put("sent_\(id)", sent).put("seen_\(id)", seen).remove("asked_\(id)") }
    }

    private func push(_ local: Profile, _ n: Int, _ here: String) async throws {
        try await OwnWrites.around {
            try await account.userRpc("sync_push_profile", [
                "p_profile_id": n, "p_name": local.name, "p_avatar_color_hex": accountColor(local.theme),
                "p_theme": local.theme.key, "p_avatar": local.avatar])
        }
        agree(local.id, sent: here, seen: here)
    }

    /// The account's first profile goes up as a new row or not at all, never over one that is there (395).
    private func pushFirst(_ local: Profile, _ n: Int, _ here: String) async throws {
        let asked = NewFirst(profileId: local.id, number: n, taken: false, sent: profileState(local.name.trimmed, local.theme.key, local.avatar))
        newFirst = asked
        var wasThere = false
        do {
            try await OwnWrites.around {
                try await account.userSend("POST", "/rest/v1/profiles", body: jsonString(rowOf(local, n)), prefer: "return=minimal")
            }
        } catch let e as AccountError {
            // 409: a profile with this number was there before this TV asked, so what lies there may be its: from here
            // on nothing is replaced, however much it looks like this one. A server that takes no rows this way gets
            // it as every other profile.
            wasThere = e.code == 409
            if wasThere {
                newFirst = nil
                meetsFirst()
            } else if [400, 403, 404, 405, 422].contains(e.code) {
                newFirst = nil
                try await push(local, n, here)
                return
            } else {
                throw e
            }
        }
        let answer = settleNewFirst(try await profileRows(), asked: asked, wasThere: wasThere)
        // Not this TV's: the next try follows the account's list as it is.
        guard answer == .ours || answer == .alike else { throw AccountError(message: "first_profile_elsewhere") }
        agree(local.id, sent: here, seen: here)
    }

    /// Whether a profile was made, changed, moved or deleted here, or chose something, that the account does not have yet.
    func profilesWait(numbered: Bool = false) -> Bool {
        if !pendingDeletes.isEmpty || prefs.bool(Names.orderPending) { return true }
        let choices = [Names.ownAddonsPending, Names.ownDataPending, Names.picturePending]
        if prefs.keys.contains(where: { key in choices.contains { key.hasPrefix($0) } }) { return true }
        return profiles.profiles.contains { p in
            prefs.string("sent_\(p.id)").map(Self.withoutRetiredTheme) != profileState(p.name, p.theme.key, p.avatar)
                && (!numbered || prefs.contains("number_\(p.id)") || roomOnAccount)
        }
    }

    /// Whether the account has room and a number left for a profile made here ([newProfileNumber]).
    private var roomOnAccount: Bool {
        listMemory.numbers.union(numbersHere).count < maxProfiles && newProfileNumber(Set(numbersHere), firstNumber: numberOf(profiles.primaryId), max: maxProfileNumber) != nil
    }

    // MARK: Theme and picture, as the account writes them

    private func accountColor(_ theme: MoriviaTheme) -> String { String(format: "#%06X", theme.accentHex) }

    private func profileState(_ name: String, _ theme: String, _ avatar: String) -> String {
        ProfileParts(name: name, theme: theme, avatar: avatar).text
    }

    private static let stateV2 = ProfileParts.mark

    /// A saved profile state with a removed theme as Original.
    private static func withoutRetiredTheme(_ state: String) -> String {
        guard state.hasPrefix(stateV2) else { return state }
        var parts = state.dropFirst(stateV2.count).components(separatedBy: "|")
        guard parts.count >= 3, MoriviaTheme.retired.contains(parts[parts.count - 2].lowercased()) else { return state }
        parts[parts.count - 2] = MoriviaTheme.original.key
        return stateV2 + parts.joined(separator: "|")
    }

    /// The profile's theme on the account, or nil when it has none or one this Morivia does not know. A theme Morivia no
    /// longer has is Original.
    private func accountTheme(_ row: JSONObject) -> MoriviaTheme? {
        if row.isNull("theme") { return nil }
        let key = row.str("theme")
        return MoriviaTheme(rawValue: key) ?? (MoriviaTheme.retired.contains(key.lowercased()) ? .original : nil)
    }

    /// The profile's picture on the account ("" for the initial), or nil when it has none or one this Morivia does not draw.
    private func accountAvatar(_ row: JSONObject) -> String? {
        if row.isNull("avatar") { return nil }
        let name = row.str("avatar")
        return AvatarCatalog.acceptable(name) ? name : nil
    }

    private func themeFor(_ hex: String) -> MoriviaTheme {
        guard hex.hasPrefix("#"), let wanted = UInt32(hex.dropFirst(), radix: 16) else { return .original }
        func distance(_ c: UInt32) -> Int {
            [16, 8, 0].map { shift -> Int in
                let d = Int((c >> UInt32(shift)) & 255) - Int((wanted >> UInt32(shift)) & 255)
                return d * d
            }.reduce(0, +)
        }
        return MoriviaTheme.allCases.min { distance($0.accentHex) < distance($1.accentHex) } ?? .original
    }

    // MARK: What a profile keeps for itself

    /**
     * The account says which profiles use the first profile's add-ons (an older server says nothing: all do). A choice
     * made on this TV that has not reached the account yet stays as it is here until it has.
     */
    private func followOwnAddons(_ rows: [JSONObject]) {
        for row in rows {
            guard row.keys.contains("uses_primary_addons") else { return }
            guard let local = other(row), !prefs.bool(Names.ownAddonsPending + local.id) else { continue }
            if row.isNull("uses_primary_addons") || row.bool("uses_primary_addons") {
                // Shared on the account (385: lists are no longer shared): this TV keeps, or once makes, the profile's own
                // list and tells the account so.
                sharedOnAccount(local.id)
                prefs.put(Names.ownAddonsPending + local.id, true)
            } else if !profiles.ownsAddons(local.id) {
                profiles.setOwnAddons(local.id, true)
                ownAddonsChanged(local.id)
            }
        }
    }

    /// The profile here that [row] is about, unless it is the account's first.
    private func other(_ row: JSONObject) -> Profile? {
        let n = Self.indexOf(row)
        return n < 2 ? nil : profiles.profiles.first { numberOf($0.id) == n }
    }

    /**
     * The choice of own add-ons made on this TV goes to the account, once the profile has its number there; tried
     * again with every profile sync until it has gone (379).
     */
    private func sendOwnAddons() async throws {
        for local in profiles.profiles where prefs.bool(Names.ownAddonsPending + local.id) {
            guard let n = numberOf(local.id), (2...maxProfileNumber).contains(n) else { continue }
            do {
                try await OwnWrites.around {
                    try await account.userRpc("profile_set_own_addons", ["p_profile_id": n, "p_own": profiles.ownsAddons(local.id)])
                }
                prefs.remove(Names.ownAddonsPending + local.id)
            } catch {
                if calledOff(error) { throw error }
                listMemory.failed()
            }
        }
    }

    /// A profile's own-add-ons choice changed on this TV: the account follows now, or with a later sync.
    func setOwnAddons(_ profileId: String) {
        guard active else { return }
        prefs.put(Names.ownAddonsPending + profileId, true)
        alone {
            self.followAccount()
            try await self.pullProfiles()
            if self.profiles.activeId == profileId { try await self.syncAddonsInUse() }
        }
    }

    /**
     * The account says, kind by kind, which profiles use the first profile's plugins, Collections and media servers
     * (382; a server before v4 says nothing: all do, as before). A choice made here that has not gone up yet stays.
     */
    private func followOwnData(_ rows: [JSONObject]) {
        for kind in OwnData.allCases {
            for row in rows {
                guard row.keys.contains(kind.accountFlag) else { return }
                guard let local = other(row), !prefs.bool(ownDataPending(kind, local.id)) else { continue }
                if row.isNull(kind.accountFlag) || row.bool(kind.accountFlag) {
                    // Shared on the account (385): kept, or once made, the profile's own, and the account is told.
                    sharedOnAccount(local.id)
                    prefs.put(ownDataPending(kind, local.id), true)
                } else if !profiles.ownsData(local.id, kind) {
                    profiles.setOwnData(local.id, kind, true)
                    ownDataChanged(local.id, kind)
                }
            }
        }
    }

    /// The own-list choices made on this TV go to the account once the profile has its number there (382).
    private func sendOwnData() async throws {
        for local in profiles.profiles {
            let waits = OwnData.allCases.filter { prefs.bool(ownDataPending($0, local.id)) }
            guard !waits.isEmpty, let n = numberOf(local.id), (2...maxProfileNumber).contains(n) else { continue }
            // A new profile takes all three of its own at once, in one call.
            let all = waits.count == OwnData.allCases.count && waits.allSatisfy { profiles.ownsData(local.id, $0) }
            let calls: [(String, Bool)] = all ? [("all", true)] : waits.map { ($0.key, profiles.ownsData(local.id, $0)) }
            do {
                for (kind, own) in calls {
                    try await OwnWrites.around {
                        try await account.userRpc("profile_set_own_data", ["p_profile_id": n, "p_kind": kind, "p_own": own])
                    }
                }
                prefs.edit { e in waits.forEach { e.remove(ownDataPending($0, local.id)) } }
            } catch {
                if calledOff(error) { throw error }
                listMemory.failed()
            }
        }
    }

    /// A profile's own-list choice changed on this TV: the account follows now, or with a later sync (382).
    func setOwnData(_ profileId: String, _ kinds: [OwnData]) {
        guard active else { return }
        prefs.edit { e in kinds.forEach { e.put(ownDataPending($0, profileId), true) } }
        Task { @MainActor in
            await lock.withLock {
                do {
                    followAccount()
                    try await pullProfiles()
                } catch { if !calledOff(error) { failed = true } }
            }
            await ownDataSent()
        }
    }

    private func ownDataPending(_ kind: OwnData, _ profileId: String) -> String { Names.ownDataPending + kind.key + "_" + profileId }

    /**
     * The account's own picture link of each profile, and whether it is shown (382; never logged). A choice made on
     * this TV that has not gone up yet stays as it is here.
     */
    private func followPictureLinks(_ rows: [JSONObject]) {
        for row in rows {
            guard row.keys.contains("uses_picture_link") else { return }
            let n = Self.indexOf(row)
            guard var local = profiles.profiles.first(where: { numberOf($0.id) == n }) else { continue }
            let link = row.isNull("picture_url") ? nil : Optional(row.str("picture_url")).flatMap { PictureLink.acceptable($0) ? $0 : nil }
            let uses = prefs.contains(Names.picturePending + local.id) ? local.usesPictureLink : row.bool("uses_picture_link") && link != nil
            if local.pictureUrl == link && local.usesPictureLink == uses { continue }
            local.pictureUrl = link
            local.usesPictureLink = uses
            profiles.update(local)
            pictureChanged(local.id)
        }
    }

    private func sendPictureLinks() async throws {
        for local in profiles.profiles where prefs.contains(Names.picturePending + local.id) {
            guard let n = numberOf(local.id) else { continue }
            let use = prefs.bool(Names.picturePending + local.id)
            do {
                try await OwnWrites.around { try await account.userRpc("profile_use_picture_link", ["p_profile_id": n, "p_use": use]) }
                prefs.remove(Names.picturePending + local.id)
            } catch {
                if calledOff(error) { throw error }
                listMemory.failed()
                // An account without the link any more (removed on the site) answers no_link: the choice is done.
                if let e = error as? AccountError, (e.message + e.body).contains("no_link") { prefs.remove(Names.picturePending + local.id) }
            }
        }
    }

    /// The profile shows its own picture, or a built-in one again (382): the account follows now, or later.
    func usePictureLink(_ profileId: String, _ use: Bool) {
        guard active else { return }
        prefs.put(Names.picturePending + profileId, use)
        alone { try await self.sendPictureLinks() }
    }

    /// The names of what is remembered here between fetches.
    private enum Names {
        /// The account had no profile order and this TV sent its own once (378), and an order moved here the account has not taken yet (391).
        static let orderSent = "order_sent", orderPending = "order_pending"
        static let deleting = "deleting"
        /// What was sent up as the profile of that number, for one the account never answered for (397).
        static let deletingAs = "deleting_as_"
        static let newFirst = "new_first"
        // Choices made on this TV that the account does not have yet: own add-ons (379), own lists and own picture (382).
        static let ownAddonsPending = "own_addons_pending_", ownDataPending = "own_data_pending_", picturePending = "picture_pending_"
    }
}

/**
 * The number a new profile gets on the account (379): the lowest free one above the first profile's, so the first
 * profile always has the lowest number and every TV agrees on it. The first profile itself ([firstNumber] nil)
 * takes the lowest free one. Nil when there is no such number: the profile then stays on this TV only.
 */
func newProfileNumber(_ taken: Set<Int>, firstNumber: Int?, max: Int) -> Int? {
    let from = (firstNumber ?? 0) + 1
    return from > max ? nil : (from...max).first { !taken.contains($0) }
}

/// Who is first after the first profile goes: the one with the lowest number on the account, else the first here.
func heirOf(_ remaining: [String], _ numberOf: (String) -> Int?) -> String? {
    stable(remaining) { (numberOf($0) ?? .max) < (numberOf($1) ?? .max) }.first
}
