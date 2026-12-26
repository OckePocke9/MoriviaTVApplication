import Foundation
import Observation

/**
 * What a PIN check answered: right or not, and until when ([Uptime]) the profile's PIN takes no tries.
 * [unchecked]: the PIN could not be checked at all (391), which is not a wrong try; or the account did not answer and the
 * PIN is not the last right one known here (395), which counts as a try, although the account may have another by now.
 */
struct PinAnswer: Equatable {
    var ok: Bool
    var blockedUntil: Int64 = 0
    var unchecked = false

    /**
     * Whether this TV can check a PIN by itself when the account cannot be asked (391): a lock of its own, or an account's
     * lock whose last right PIN is kept here. An account's lock never opened on this TV cannot be checked.
     */
    static func checkableHere(accountPin: Bool, keptHash: String?) -> Bool { !accountPin || keptHash != nil }

    /// The answer when it was checked on this TV because the account did not answer: a PIN of the account's that is not
    /// known here may still be right.
    func withoutAccount(accountPin: Bool) -> PinAnswer {
        var a = self
        if accountPin && !ok { a.unchecked = true }
        return a
    }
}

/// One profile's wrong tries on this TV: [fails] in a row, and the end of a lockout ([Uptime], 0 when none).
struct PinTries: Equatable {
    var fails = 0
    var blockedUntil: Int64 = 0
}

/// The PIN rule: five wrong tries in a row lock the profile's PIN for three minutes, as on the account (386).
enum PinRule {
    static let tries = 5
    static let lockMs: Int64 = 3 * 60_000

    static func blocked(_ t: PinTries, now: Int64) -> Bool { t.blockedUntil > now }

    /// The end ([now]'s clock) of a lockout kept from before a restart as [end] in wall time, where it is [wall] now; 0 when over.
    static func resumed(_ end: Int64, wall: Int64, now: Int64) -> Int64 {
        let left = min(end - wall, lockMs)
        return left > 0 ? now + left : 0
    }

    /// The tries after one more check that was [right] at [now]; a check during a lockout changes nothing.
    static func after(_ t: PinTries, right: Bool, now: Int64) -> PinTries {
        if blocked(t, now: now) { return t }
        if right { return PinTries() }
        return t.fails + 1 >= tries ? PinTries(fails: 0, blockedUntil: now + lockMs) : PinTries(fails: t.fails + 1)
    }
}

/**
 * The wrong tries kept on this TV, per profile, also across a restart: for a profile without an account, and for an
 * account's profile while the account cannot be asked. The account's own count is the server's (profile_pin_check).
 * A lockout runs on the clock that never jumps: the TV's own time set back or ahead makes it neither longer nor shorter.
 * Only its end is kept in wall time, for the next start, and even then it is never longer than the rule.
 */
@MainActor @Observable
final class PinGuard {
    @ObservationIgnored private let prefs = Prefs.named("morivia_pin_tries")
    /// Read by the PIN pads, so a lockout shows the moment it starts.
    private var until: [String: Int64]

    init() {
        let kept = prefs
        let now = nowMs(), up = Uptime.ms
        until = kept.keys.filter { $0.hasPrefix("until_") }.reduce(into: [:]) { all, key in
            all[key.removingPrefix("until_")] = PinRule.resumed(kept.long(key), wall: now, now: up)
        }
    }

    private func keep(_ id: String, _ t: PinTries) {
        let end = t.blockedUntil > 0 ? nowMs() + t.blockedUntil - Uptime.ms : 0
        prefs.edit { $0.put("fails_\(id)", t.fails).put("until_\(id)", end) }
        until[id] = t.blockedUntil
    }

    /// Until when ([Uptime]) the profile's PIN takes no tries, or 0.
    func blockedUntil(_ id: String) -> Int64 {
        let end = until[id] ?? 0
        return end > Uptime.ms ? end : 0
    }

    /// Counts a check made on this TV.
    func local(_ id: String, right: Bool) -> PinAnswer {
        let now = Uptime.ms
        let before = PinTries(fails: prefs.int("fails_\(id)"), blockedUntil: until[id] ?? 0)
        if PinRule.blocked(before, now: now) { return PinAnswer(ok: false, blockedUntil: before.blockedUntil) }
        let after = PinRule.after(before, right: right, now: now)
        keep(id, after)
        return PinAnswer(ok: right, blockedUntil: after.blockedUntil > now ? after.blockedUntil : 0)
    }

    /// What the account answered: its lockout is shown here too, and a right PIN clears the count kept here.
    func fromAccount(_ id: String, ok: Bool, retryAfterSeconds: Int) -> PinAnswer {
        let end: Int64 = !ok && retryAfterSeconds > 0 ? Uptime.ms + Int64(retryAfterSeconds) * 1000 : 0
        if ok || end > 0 { keep(id, PinTries(fails: 0, blockedUntil: end)) }
        return PinAnswer(ok: ok, blockedUntil: end)
    }

    func forget(_ id: String) {
        prefs.edit { $0.remove("fails_\(id)").remove("until_\(id)") }
        until[id] = nil
    }
}
