import Foundation

/**
 * Copy API keys fills in only what a profile is missing (391): a key the target profile has stays as it is, and the other
 * profile's key goes in only where the target has none.
 */
enum KeyFill {
    typealias Values = [String: Any]

    /// What to write into the target's set, and how many keys were filled in.
    struct Fill {
        var put: Values = [:]
        var filled = 0
    }

    /**
     * [unitOf] names the key an entry belongs to (a debrid service's token and name together, say), or nil for an entry that
     * only goes with filled keys, such as a setting of the same set. [present] tells whether a set holds a key. A key [skip]
     * names (a debrid code sign-in) is never copied.
     */
    static func fill(_ source: Values, _ target: Values, unitOf: (String) -> String?, present: (Values, String) -> Bool,
                     skip: (Values, String) -> Bool = { _, _ in false }) -> Fill {
        var out = Fill()
        for unit in Set(source.keys.compactMap(unitOf)) where present(source, unit) && !present(target, unit) && !skip(source, unit) {
            // The target had none of this key: the whole of it comes, but never over an entry the target has (an empty one
            // is none).
            for (key, value) in source where unitOf(key) == unit && empty(target[key]) { out.put[key] = value }
            out.filled += 1
        }
        if out.filled > 0 {
            for (key, value) in source where unitOf(key) == nil && target[key] == nil { out.put[key] = value }
        }
        return out
    }

    private static func empty(_ value: Any?) -> Bool { value == nil || (value as? String)?.trimmed.isEmpty == true }
    private static func text(_ values: Values, _ key: String) -> Bool { !((values[key] as? String) ?? "").trimmed.isEmpty }
    /// A code sign-in has more than a token.
    private static func byCode(_ values: Values, _ service: String) -> Bool { values[service + "_refresh"] != nil || values[service + "_client"] != nil }

    /// A debrid service's entries start with its name; its token is the key.
    static func debrid(_ source: Values, _ target: Values) -> Fill {
        fill(source, target, unitOf: { key in DebridService.allCases.first { key.hasPrefix($0.key + "_") }?.key },
             present: { text($0, $1 + "_token") }, skip: byCode)
    }

    /**
     * Whether a copy gives the target the first profile's debrid sign-in, as before 391: only when the keys the source uses
     * are the first profile's and hold a code sign-in (which is never copied), and the target has no debrid of its own at all,
     * neither a pasted key nor a sign-in.
     */
    static func takesFirstDebrid(sourceIsFirst: Bool, sourceHasCodeSignIn: Bool, target: Values) -> Bool {
        sourceIsFirst && sourceHasCodeSignIn && !DebridService.allCases.contains { text(target, $0.key + "_token") || byCode(target, $0.key) }
    }

    /// TMDB: the key, and the set's settings only with it.
    static func tmdb(_ source: Values, _ target: Values) -> Fill {
        fill(source, target, unitOf: { $0 == "key" ? "key" : nil }, present: text)
    }

    /// Keys kept in the settings, each one on its own; nothing else of them.
    static func single(_ source: Values, _ target: Values, keys: Set<String>) -> Fill {
        fill(source.filter { keys.contains($0.key) }, target, unitOf: { $0 }, present: text)
    }

    /// MDBList: the key with its user, nothing else of that set.
    static func mdblist(_ source: Values, _ target: Values) -> Fill {
        fill(source.filter { $0.key == "key" || $0.key == "user" }, target, unitOf: { _ in "key" }, present: text)
    }
}

/**
 * A profile that arrives from the account starts with API keys of its own, all empty, as one made in the editor does (391).
 * The profiles that were here before are remembered and left exactly as they are.
 */
enum ArrivedKeys {
    /// Whether profile [id] is still to get its own empty keys: once, and never the first profile.
    static func needsOwnKeys(_ id: String, primaryId: String?, recorded: Bool, known: Set<String>) -> Bool {
        recorded && id != primaryId && !known.contains(id)
    }

    static func firstRecord(alreadyRecorded: Bool, known: Set<String>, here: [String]) -> Set<String> {
        alreadyRecorded ? known : known.union(here)
    }
}
