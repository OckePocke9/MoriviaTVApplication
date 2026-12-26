import Foundation

/**
 * When each document the account keeps last changed on this TV ("changed"), and which copy this TV and the account
 * last agreed on ("seen") (395). A change always counts as later than what was agreed, also on a TV whose clock is
 * behind the account's, and one made while the document was on its way is not taken for sent.
 */
final class SyncMarks {
    private let kept: Prefs
    private let changedPrefix: String
    private let seenPrefix: String
    private let now: () -> Int64
    /// What was sent and has no answer yet: the copy itself, and [changedAt] as it was before its values were read.
    private var onWay: [String: (copy: String, readAt: Int64)] = [:]

    init(_ kept: Prefs, changed: String, seen: String, now: @escaping () -> Int64 = nowMs) {
        self.kept = kept
        changedPrefix = changed
        seenPrefix = seen
        self.now = now
    }

    func changedAt(_ document: String) -> Int64 { kept.long(changedPrefix + document) }
    func seenAt(_ document: String) -> Int64 { kept.long(seenPrefix + document) }

    /// Whether anything was changed here that the account does not have yet, of those documents that [count].
    func unsent(_ count: (String) -> Bool = { _ in true }) -> Bool {
        kept.keys.contains { key in
            guard key.hasPrefix(changedPrefix) else { return false }
            let document = String(key.dropFirst(changedPrefix.count))
            return kept.long(key) > seenAt(document) && count(document)
        }
    }

    /// [document] was changed here just now.
    func changed(_ document: String) {
        kept.put(changedPrefix + document, max(now(), seenAt(document) + 1, changedAt(document) + 1))
    }

    /// The account's copy of [document], from [at], is on this TV now.
    func taken(_ document: String, _ at: Int64) {
        kept.edit { $0.put(seenPrefix + document, at).put(changedPrefix + document, at) }
    }

    /// [copy] of [document] goes up now. [readAt] is [changedAt] as it was before the values were read.
    func sending(_ document: String, _ copy: JSONObject, readAt: Int64) {
        onWay[document] = (sameForm(copy), readAt)
    }

    /**
     * The account keeps what was sent of [document] from [at]. When [changedAt] has moved since the values were read,
     * something was changed on the way and still has to go up. After [forget] or [forgetAll] nothing is agreed.
     */
    func sent(_ document: String, _ at: Int64) {
        guard let copy = onWay.removeValue(forKey: document) else { return }
        let current = changedAt(document)
        let changed = current == copy.readAt ? at : max(current, at + 1)
        kept.edit { $0.put(seenPrefix + document, at).put(changedPrefix + document, changed) }
    }

    /**
     * The account was asked and holds [theirs] of [document], from [at]. When that is what this TV sent and never
     * heard back about (the call was given up, or its answer was lost), it is this TV's own copy, not another
     * device's newer one.
     */
    func found(_ document: String, _ theirs: JSONObject?, _ at: Int64) {
        if let theirs, onWay[document]?.copy == sameForm(theirs) { sent(document, at) }
    }

    /// The time a copy sent now is given, for the documents whose time the TV sets: later than the one it replaces.
    func sendTime(readAt: Int64, theirAt: Int64) -> Int64 { max(readAt > 0 ? readAt : now(), theirAt + 1) }

    func forget(_ document: String) {
        onWay[document] = nil
        kept.edit { $0.remove(changedPrefix + document).remove(seenPrefix + document) }
    }

    /// Nothing is agreed any more: the first sync after a sign-in takes the account's copies.
    func forgetAll() {
        onWay = [:]
        let marks = kept.keys.filter { $0.hasPrefix(changedPrefix) || $0.hasPrefix(seenPrefix) }
        kept.edit { e in marks.forEach { e.remove($0) } }
    }
}

/// A document as text with its names in order: the account gives them back in an order of its own.
func sameForm(_ value: Any) -> String {
    guard JSONSerialization.isValidJSONObject(value),
          let data = try? JSONSerialization.data(withJSONObject: value, options: [.sortedKeys, .withoutEscapingSlashes]) else { return "" }
    return String(decoding: data, as: UTF8.self)
}
