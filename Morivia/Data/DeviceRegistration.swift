import Foundation
import UIKit

/**
 * Tells the account which TVs use it (`device_register`): right after a sign-in, at a signed-in
 * start, and when the app comes back to front at most every fifteen minutes. The list itself is on morivia.app.
 * Never for a guest; a failure is silent and tried again next time.
 */
@MainActor
final class DeviceRegistration {
    private let account: AccountStore
    private let prefs = Prefs.named("morivia_device")
    private var last: Date?
    private var running = false

    init(account: AccountStore) { self.account = account }

    private var installationId: String {
        if let saved = prefs.string("installation") { return saved }
        let made = UUID().uuidString.lowercased()
        prefs.put("installation", made)
        return made
    }

    func signedIn() async { await register(force: true) }

    func foreground() async { await register(force: false) }

    func signedOut() { last = nil }

    private func register(force: Bool) async {
        guard account.signedIn, !running else { return }
        if !force, let last, Date().timeIntervalSince(last) < Self.every { return }
        running = true
        defer { running = false }
        let info = Bundle.main.infoDictionary
        let version = "\(info?["CFBundleShortVersionString"] as? String ?? "0") (\(info?["CFBundleVersion"] as? String ?? "0"))"
        let params: JSONObject = [
            "p_installation_id": installationId,
            "p_device_name": Self.name,
            "p_platform": "tvOS \(UIDevice.current.systemVersion)",
            "p_app_name": "Morivia",
            "p_app_version": version,
        ]
        if (try? await account.userRpc("device_register", params)) != nil { last = Date() }
    }

    /// What this TV is called, for the account's list of TVs and a code request (386).
    static var name: String { deviceName(UIDevice.current.name) }

    static func deviceName(_ configured: String) -> String {
        let name = configured.trimmingCharacters(in: .whitespacesAndNewlines)
        return String((name.isEmpty ? "Apple TV" : name).prefix(160))
    }

    private static let every: TimeInterval = 15 * 60
}
