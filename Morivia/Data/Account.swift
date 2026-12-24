import Foundation
import Observation
import Security

/// The account server: Morivia's own Supabase project, by its address and public client key.
struct AccountServer {
    let url: String
    let key: String
    var configured: Bool { !url.isEmpty && !key.isEmpty }
    var host: String { url.substringAfter("://").substringBefore("/") }

    /// Set at build time from the workflow's secrets (MORIVIA_SUPABASE_URL, MORIVIA_SUPABASE_KEY).
    static let morivia = AccountServer(
        url: ((Bundle.main.object(forInfoDictionaryKey: "MoriviaAccountURL") as? String) ?? "").trimmed.removingSuffix("/"),
        key: ((Bundle.main.object(forInfoDictionaryKey: "MoriviaAccountKey") as? String) ?? "").trimmed)
}

/// A sign-in code shown on the TV. The viewer approves it at [webUrl] while signed in there;
/// [secret] never leaves the TV and is what lets it collect the approval.
struct TvLogin: Equatable {
    let code: String
    let secret: String
    let webUrl: String
    /// The same page opened on "create account": a new viewer makes the account there and approves the TV.
    var signUpUrl: String { webUrl + "#/signup" }
    let expiresAt: Date
    let pollSeconds: Double

    /// The same code, put on screen at [now]: it counts down from a full five minutes, never past the server's own end.
    func shownFrom(_ now: Date) -> TvLogin {
        TvLogin(code: code, secret: secret, webUrl: webUrl, expiresAt: TvCodeAhead.shownUntil(expiresAt, now: now), pollSeconds: pollSeconds)
    }
}

struct AccountError: Error, LocalizedError {
    let message: String
    var code: Int = 0
    var errorDescription: String? { message }
}

/// The Morivia account: signs in to the account server (a code approved on morivia.app, or email
/// and password), keeps the session between starts and renews it before it runs out.
@MainActor @Observable
final class AccountStore {
    @ObservationIgnored private let prefs = Prefs.named("morivia_account")

    /// Morivia's own account server. There is no other: the app talks to this one only.
    let server = AccountServer.morivia

    private(set) var email: String?
    private(set) var userId: String?
    /// Told when the server ended the session on its own (its refresh token refused), not when the viewer signed out.
    @ObservationIgnored var onSessionEnded: (() -> Void)?
    /// Told when a session starts on this TV (a sign-in), not when one is renewed.
    @ObservationIgnored var onSignedIn: (() -> Void)?

    @ObservationIgnored private var accessToken: String?
    @ObservationIgnored private var refreshToken: String?
    @ObservationIgnored private var refreshing: Task<String?, Never>?
    /// Counts sign-ins and sign-outs, so an answer that arrives late can tell it is out of date.
    @ObservationIgnored private var sessions = 0
    /// Read by views that depend on being signed in.
    private(set) var revision = 0

    var signedIn: Bool { _ = revision; return refreshToken != nil }

    func load() {
        accessToken = Keychain.read("access") ?? prefs.string("access")
        refreshToken = Keychain.read("refresh") ?? prefs.string("refresh")
        if let a = accessToken { readClaims(a) }
        revision += 1
    }

    // MARK: Sign-in with a code

    /// Asks the account server for a code: the server makes the code and says how long it lives and
    /// how often it may be asked about. The secret (a nonce) is what lets this TV collect the approval.
    func startTvLogin() async throws -> TvLogin {
        var bytes = [UInt8](repeating: 0, count: 24)
        _ = SecRandomCopyBytes(kSecRandomDefault, bytes.count, &bytes)
        let secret = Data(bytes).base64EncodedString()
            .replacingOccurrences(of: "+", with: "-").replacingOccurrences(of: "/", with: "_").replacingOccurrences(of: "=", with: "")
        let text = try await post("/rest/v1/rpc/tv_start", ["p_nonce": secret])
        guard let started = TvCode.parseStart(text, now: Date()) else { throw AccountError(message: "no_code") }
        return TvLogin(code: started.code, secret: secret, webUrl: "\(Self.linkPage)?code=\(started.code)",
                       expiresAt: started.expiresAt, pollSeconds: started.poll)
    }

    /// What the server says about the code now: still waiting, approved (with what it left for this TV) or run out.
    func pollTvLogin(_ login: TvLogin) async throws -> TvCode.Status {
        TvCode.parseStatus(try await post("/rest/v1/rpc/tv_status", ["p_code": login.code, "p_nonce": login.secret]))
    }

    /// The TV no longer shows this code: it goes from the server and can no longer be approved.
    func dropTvLogin(_ login: TvLogin) async throws {
        _ = try await post("/rest/v1/rpc/tv_drop", ["p_code": login.code, "p_nonce": login.secret])
    }

    /// Swaps an approved code's answer for a session of this TV's own.
    func finishTvLogin(_ approval: String) async throws {
        // The site leaves a one-time ticket ("otp:…") made by the tv-approve function, so no password is asked
        // for on the other device. A site not yet updated leaves a refresh token instead.
        if approval.hasPrefix(Self.ticket) {
            try keepSession(try await post("/auth/v1/verify", ["type": "magiclink", "token_hash": String(approval.dropFirst(Self.ticket.count))]))
        } else {
            try keepSession(try await post("/auth/v1/token?grant_type=refresh_token", ["refresh_token": approval]))
        }
    }

    // MARK: Email and password

    func signIn(email: String, password: String) async throws {
        try keepSession(try await post("/auth/v1/token?grant_type=password", ["email": email, "password": password]))
    }

    /// Creates an account. Returns false when the server first wants the address confirmed by email.
    func signUp(email: String, password: String) async throws -> Bool {
        let body = try await post("/auth/v1/signup", ["email": email, "password": password])
        if findTokens(parseObject(body)) != nil {
            try keepSession(body)
            return true
        }
        return false
    }

    func signOut() {
        let token = accessToken
        clearSession()
        guard let token, server.configured else { return }
        // Ends this TV's session on the server too; the TV is signed out either way.
        let server = self.server
        Task.detached {
            _ = try? await MoriviaHttp.send("POST", server.url + "/auth/v1/logout?scope=local",
                                            headers: ["apikey": server.key, "Authorization": "Bearer \(token)"], body: Data())
        }
    }

    /// A valid access token, renewed first when it is about to run out; nil when signed out.
    func token() async -> String? {
        if let running = refreshing { return await running.value }
        guard let access = accessToken else { return nil }
        if let expires = expiryOf(access), expires.timeIntervalSinceNow > 60 { return access }
        guard let refresh = refreshToken else { return nil }
        let before = sessions
        let task = Task<String?, Never> { @MainActor in
            do {
                let body = try await post("/auth/v1/token?grant_type=refresh_token", ["refresh_token": refresh])
                // Signed out, or signed in anew, while the answer was on its way: it belongs to the old session.
                if sessions == before {
                    try keepSession(body)
                    sessions = before
                }
            } catch let e as AccountError {
                // A refused refresh token means the session ended on the server; a network fault, a timeout or being
                // asked to slow down (408, 429) keeps it.
                if sessions == before, (400..<500).contains(e.code), e.code != 408, e.code != 429 {
                    clearSession()
                    onSessionEnded?()
                }
            } catch {}
            return accessToken
        }
        refreshing = task
        let result = await task.value
        refreshing = nil
        return result
    }

    // MARK: Requests

    /// Calls a server function that needs no sign-in, such as the codes that bring API keys from morivia.app.
    func publicRpc(_ name: String, _ args: JSONObject) async throws -> String {
        try await post("/rest/v1/rpc/\(name)", args)
    }

    /// Calls a server function as the signed-in viewer and returns its answer.
    func userRpc(_ name: String, _ args: JSONObject = [:]) async throws -> String {
        guard AccountScope.allows(function: name) else { throw AccountError(message: "not_from_this_app") }
        guard let token = await token() else { throw AccountError(message: "signed_out", code: 401) }
        return try await post("/rest/v1/rpc/\(name)", args, bearer: token)
    }

    /// Whether the account still exists on the server. An access token keeps working for up to an hour after
    /// the account was deleted (on morivia.app, say), so the TV asks once at start instead of showing an
    /// empty account until then. False when the server no longer knows the session, nil when it could not tell.
    func sessionAlive() async -> Bool? {
        guard let access = await token() else { return signedIn ? nil : false }
        func ask(_ bearer: String) async -> (Int, String)? {
            guard let a = try? await MoriviaHttp.send("GET", server.url + "/auth/v1/user",
                                                      headers: ["apikey": server.key, "Authorization": "Bearer \(bearer)"], timeout: 10)
            else { return nil }
            return (a.code, a.text)
        }
        var answer = await ask(access)
        // A token the server no longer takes is renewed once before the session counts as gone.
        if answer?.0 == 401, let renewed = await token(), renewed != access { answer = await ask(renewed) }
        // The answer must be this account, with an email.
        switch SessionCheck.verdict(code: answer?.0, body: answer?.1, userId: userId) {
        case .alive: return true
        case .gone: return false
        case .unknown: return nil
        }
    }

    /// Reads from the account server's tables as the signed-in viewer.
    func userGet(_ path: String) async throws -> String {
        guard let token = await token() else { throw AccountError(message: "signed_out", code: 401) }
        let (code, text) = try await MoriviaHttp.send("GET", server.url + path, headers: [
            "apikey": server.key, "Authorization": "Bearer \(token)", "Accept": "application/json"])
        guard (200..<300).contains(code) else { throw AccountError(message: "http", code: code) }
        return text
    }

    /// Writes to the account server's tables as the signed-in viewer: POST, PATCH or DELETE.
    @discardableResult
    func userSend(_ method: String, _ path: String, body: String? = nil, prefer: String? = nil) async throws -> String {
        guard AccountScope.allowsTableWrites else { throw AccountError(message: "not_from_this_app") }
        guard let token = await token() else { throw AccountError(message: "signed_out", code: 401) }
        var headers = ["apikey": server.key, "Authorization": "Bearer \(token)", "Accept": "application/json"]
        if let prefer { headers["Prefer"] = prefer }
        let (code, text) = try await MoriviaHttp.send(method, server.url + path, headers: headers, body: body?.data(using: .utf8))
        guard (200..<300).contains(code) else { throw AccountError(message: serverMessage(text) ?? "http", code: code) }
        return text
    }

    /// Sign-in requests answer within seconds or not at all: no half-minute waits on a dead connection.
    private func post(_ path: String, _ json: JSONObject, bearer: String? = nil) async throws -> String {
        guard server.configured else { throw AccountError(message: "not_configured") }
        var headers = ["apikey": server.key, "Accept": "application/json"]
        if let bearer { headers["Authorization"] = "Bearer \(bearer)" }
        let body = jsonString(json).data(using: .utf8)
        func call() async throws -> String {
            let (code, text) = try await MoriviaHttp.send("POST", server.url + path, headers: headers, body: body, timeout: 12)
            guard (200..<300).contains(code) else { throw AccountError(message: serverMessage(text) ?? "http", code: code) }
            return text
        }
        // A sign-in call meeting a server fault or no connection is asked once more at once.
        let signInCall = path.hasPrefix("/auth/") || path.hasPrefix("/rest/v1/rpc/tv_")
        do {
            return try await call()
        } catch let e as AccountError where signInCall && AuthRetry.status(e.code) {
            return try await call()
        } catch let e where signInCall && AuthRetry.error(e) {
            return try await call()
        }
    }

    private func serverMessage(_ text: String) -> String? {
        guard let o = parseObject(text) else { return nil }
        return ["error_description", "msg", "message", "error"].map { o.str($0) }.first { !$0.trimmed.isEmpty }
    }

    // MARK: Session

    private func keepSession(_ body: String) throws {
        guard let root = parseObject(body) else { throw AccountError(message: "bad_response") }
        guard let (access, refresh) = findTokens(root) else { throw AccountError(message: serverMessage(body) ?? "bad_response") }
        let wasSignedIn = refreshToken != nil
        sessions += 1
        accessToken = access
        refreshToken = refresh
        if Keychain.write("access", access) && Keychain.write("refresh", refresh) {
            prefs.edit { $0.remove("access").remove("refresh") }
        } else {
            // A sideloaded build without keychain rights keeps the tokens in the app's settings instead.
            prefs.edit { $0.put("access", access).put("refresh", refresh) }
        }
        readClaims(access)
        revision += 1
        if !wasSignedIn { onSignedIn?() }
    }

    /// Tokens sit at the top level, or inside "session" or "data", depending on the endpoint.
    private func findTokens(_ o: JSONObject?) -> (String, String)? {
        guard let o else { return nil }
        let access = o.str("access_token"), refresh = o.str("refresh_token")
        if !access.isEmpty && !refresh.isEmpty { return (access, refresh) }
        return ["session", "data"].lazy.compactMap { self.findTokens(o.obj($0)) }.first
    }

    private func clearSession() {
        sessions += 1
        accessToken = nil
        refreshToken = nil
        email = nil
        userId = nil
        Keychain.delete("access")
        Keychain.delete("refresh")
        prefs.edit { $0.remove("access").remove("refresh") }
        revision += 1
    }

    private func readClaims(_ token: String) {
        guard let claims = Self.claims(token) else { return }
        email = claims.text("email")
        userId = claims.text("sub")
    }

    private func expiryOf(_ token: String) -> Date? {
        guard let exp = Self.claims(token)?.double("exp"), exp > 0 else { return nil }
        return Date(timeIntervalSince1970: exp)
    }

    static func claims(_ token: String) -> JSONObject? {
        let parts = token.split(separator: ".")
        guard parts.count > 1 else { return nil }
        var b64 = String(parts[1]).replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
        while b64.count % 4 != 0 { b64 += "=" }
        guard let data = Data(base64Encoded: b64) else { return nil }
        return (try? JSONSerialization.jsonObject(with: data)) as? JSONObject
    }

    /// Where a code is approved: the site opens its "Link TV" page when the address carries a code.
    static let linkPage = "https://morivia.app/"
    /// Letters and digits that cannot be mistaken for each other on a TV screen.
    static let codeLetters = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    static let codeLength = 8
    /// What an approval starts with when it is a one-time ticket from the tv-approve function.
    static let ticket = "otp:"
}

/// The account's tokens live in the keychain, which tvOS keeps even when it clears an app's caches.
enum Keychain {
    private static let service = "com.morivia.tv.account"

    static func read(_ key: String) -> String? {
        let query: [String: Any] = [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service,
                                    kSecAttrAccount as String: key, kSecReturnData as String: true, kSecMatchLimit as String: kSecMatchLimitOne]
        var out: AnyObject?
        guard SecItemCopyMatching(query as CFDictionary, &out) == errSecSuccess, let data = out as? Data else { return nil }
        return String(data: data, encoding: .utf8)
    }

    @discardableResult
    static func write(_ key: String, _ value: String) -> Bool {
        delete(key)
        let query: [String: Any] = [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service,
                                    kSecAttrAccount as String: key, kSecValueData as String: Data(value.utf8),
                                    kSecAttrAccessible as String: kSecAttrAccessibleAfterFirstUnlock]
        return SecItemAdd(query as CFDictionary, nil) == errSecSuccess
    }

    static func delete(_ key: String) {
        let query: [String: Any] = [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service,
                                    kSecAttrAccount as String: key]
        SecItemDelete(query as CFDictionary)
    }
}
