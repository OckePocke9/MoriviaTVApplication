import Foundation

/**
 * What stands for an add-on or plugin repository on the remote input page (388). The page is plain http on the home network
 * and an address can hold a key, so the page gets only a name and a host, and its rows come back as ids made for that page
 * alone: never the address, and never a place in a list that may have shifted.
 */
struct RemoteRows: Sendable {
    let prefix: String
    /// The ids in the list's order, and the address each stands for.
    let ids: [String]
    private let addresses: [String: String]

    /// Letters and digits that are not mistaken for one another.
    private static let letters = Array("abcdefghjkmnpqrstuvwxyz23456789")
    private static let length = 8

    init(_ prefix: String, _ list: [String]) {
        self.prefix = prefix
        var ids: [String] = []
        var addresses: [String: String] = [:]
        for address in list {
            var id = ""
            repeat {
                id = prefix + String((0..<Self.length).compactMap { _ in Self.letters.randomElement() })
            } while addresses[id] != nil
            addresses[id] = address
            ids.append(id)
        }
        self.ids = ids
        self.addresses = addresses
    }

    /// Whether every one of [sent] is a row of this page or was typed on the other device.
    func know(_ sent: [String]) -> Bool { sent.allSatisfy { !$0.hasPrefix(prefix) || addresses[$0] != nil } }

    /// What was [sent], as addresses.
    func read(_ sent: [String]) -> [String] { sent.compactMap { $0.hasPrefix(prefix) ? addresses[$0] : $0 } }

    /// The name with the address's host after it, and nothing of what follows the host, where a key may be.
    static func shown(_ name: String, _ address: String) -> String {
        var host = URLComponents(string: address.trimmed)?.host ?? ""
        if host.hasPrefix("www.") { host.removeFirst(4) }
        return host.isEmpty || host == name ? name : name + " · " + host
    }
}
