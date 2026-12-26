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
    /// On the clock of [TvCode.now].
    let expiresAtMs: Int64
    /// How often the server may be asked about the code: never more often than every two seconds.
    let pollMs: Int64

    /// The same code, put on screen at [now]: it counts down from a full five minutes, never past the server's own end.
    func shownFrom(_ now: Int64) -> TvLogin {
        TvLogin(code: code, secret: secret, webUrl: webUrl, expiresAtMs: TvCodeAhead.shownUntil(expiresAtMs, now: now), pollMs: pollMs)
    }
}

/// [body] is the server's answer, kept to tell a session that ended from any other refusal; never logged. [retryAfter]:
/// the answer said when to come back.
struct AccountError: Error, LocalizedError {
    let message: String
    var code: Int = 0
    var body = ""
    var retryAfter = false
    var errorDescription: String? { message }
    /// The server asked the TV to slow down (386): 429, or 503 that says when to come back.
    var tooMany: Bool { AccountCooldown.limited(code, retryAfter) }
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

    /// This TV's name, sent with a code request (386); set by the app from its device registration.
    @ObservationIgnored var deviceName: () -> String = { "Apple TV" }

    @ObservationIgnored private var accessToken: String?
    /// How far this TV's clock was ahead of the server's when [accessToken] came; nil for one kept since before 395.
    @ObservationIgnored private var clockAhead: Int64?
    @ObservationIgnored private var refreshToken: String?
    @ObservationIgnored private var refreshing: Task<String?, Never>?
    /// When the last renewal failed without the session being refused; 0 when the last one worked or none failed.
    @ObservationIgnored private var renewFailedAt: Int64 = 0
    /// The access token the server last turned down as expired; [token] renews it even if the clock says it is good.
    @ObservationIgnored private var refused: String?
    /// Counts sign-ins and sign-outs, so an answer that arrives late can tell it is out of date.
    @ObservationIgnored private var sessions = 0
    /// Read by views that depend on being signed in.
    private(set) var revision = 0

    var signedIn: Bool { _ = revision; return refreshToken != nil }

    func load() {
        accessToken = Keychain.read("access") ?? prefs.string("access")
        refreshToken = Keychain.read("refresh") ?? prefs.string("refresh")
        clockAhead = prefs.contains("clock_ahead") ? prefs.long("clock_ahead") : nil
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
        // The TV says what it is (386): its name and the type "tv". A server without that form of the function is asked
        // once more in the old form, so a code can always be had.
        let answer: MoriviaHttp.Answer
        do {
            answer = try await send("/rest/v1/rpc/tv_start", ["p_nonce": secret, "p_device_name": deviceName(), "p_device_type": "tv"])
        } catch let e as AccountError where TvCode.noSuchFunction(e.code, e.body) {
            answer = try await send("/rest/v1/rpc/tv_start", ["p_nonce": secret])
        }
        guard let started = TvCode.parseStart(answer.text, now: TvCode.now(), serverNow: webDateMs(answer.date)) else {
            throw AccountError(message: "no_code")
        }
        return TvLogin(code: started.code, secret: secret, webUrl: "\(Self.linkPage)?code=\(started.code)",
                       expiresAtMs: started.expiresAtMs, pollMs: started.pollMs)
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
        let access = accessToken, refresh = refreshToken
        // A token that has run out (the TV was asleep) ends nothing on the server: it is renewed once for this.
        let good = access != refused && SessionCheck.stillGood(expires: access.flatMap { Self.time(in: $0, "exp") }, ahead: clockAhead, now: nowMs())
        clearSession()
        guard server.configured, let access else { return }
        // Ends this TV's session on the server too; the TV is signed out either way.
        Task { @MainActor in
            var token = access
            if !good {
                guard let refresh, let fresh = try? await post("/auth/v1/token?grant_type=refresh_token", ["refresh_token": refresh]),
                      let (renewed, _) = findTokens(parseObject(fresh)) else { return }
                token = renewed
            }
            _ = try? await MoriviaHttp.send("POST", server.url + "/auth/v1/logout?scope=local", headers: headers(token), body: Data())
        }
    }

    /// A valid access token, renewed first when it is about to run out; nil when signed out.
    func token() async -> String? {
        if let running = refreshing { return await running.value }
        guard let access = accessToken else { return nil }
        // The TV's clock can be off by hours (after a restart without network time, say): how far it was when the token
        // came is kept with it. A token the server has called expired is renewed whatever the clock says.
        if access != refused && SessionCheck.stillGood(expires: Self.time(in: access, "exp"), ahead: clockAhead, now: nowMs()) { return access }
        guard let refresh = refreshToken else { return nil }
        // A renewal that just failed (no answer, a server error, asked to slow down) is not tried again by every call
        // waiting behind it: the token in hand is used until the pause is over (386).
        if renewFailedAt != 0 && Uptime.ms - renewFailedAt < Self.renewPauseMs { return access }
        let before = sessions
        // A task of its own: it runs to its end also when what asked for it is given up meanwhile (395). The server has
        // replaced the sign-in by then, and an answer thrown away left this TV with the used one.
        let task = Task<String?, Never> { @MainActor in
            do {
                let body = try await post("/auth/v1/token?grant_type=refresh_token", ["refresh_token": refresh])
                // Signed out, or signed in anew, while the answer was on its way: it belongs to the old session.
                if sessions == before {
                    try keepSession(body)
                    sessions = before
                }
                renewFailedAt = 0
            } catch {
                if sessions == before {
                    renewFailedAt = max(Uptime.ms, 1)
                    // Only an answer that says the session or its refresh token is no longer valid ends it (383); any
                    // other refusal, a proxy's 403, being asked to slow down, a server error or no answer keeps it.
                    if let e = error as? AccountError, SessionCheck.refreshRefused(e.code, e.body) {
                        clearSession()
                        onSessionEnded?()
                    }
                }
            }
            return accessToken
        }
        refreshing = task
        let result = await task.value
        refreshing = nil
        return result
    }

    // MARK: Requests

    /**
     * Runs [call] with a valid token. When the server says the token has run out although the TV's clock does not
     * (a clock that is behind), the token is renewed and [call] runs once more. An answer that comes after the viewer signed
     * out, or signed in to another account, belongs to nobody here any more: the work that asked for it is called off.
     */
    private func signedIn<T>(_ call: (String) async throws -> T) async throws -> T {
        let mine = sessions
        do {
            let answer = try await withToken(call)
            if sessions != mine { throw CancellationError() }
            return answer
        } catch {
            if sessions != mine { throw CancellationError() }
            if !calledOff(error) { AccountChanges.shared.callFailed() }
            throw error
        }
    }

    private func withToken<T>(_ call: (String) async throws -> T) async throws -> T {
        guard let token = await token() else { throw AccountError(message: "signed_out", code: 401) }
        do {
            return try await call(token)
        } catch let e as AccountError where SessionCheck.tokenRanOut(e.code, e.body) {
            refused = token
            guard let fresh = await self.token(), fresh != token else { throw e }
            return try await call(fresh)
        }
    }

    /// Calls a server function that needs no sign-in, such as the codes that bring API keys from morivia.app.
    func publicRpc(_ name: String, _ args: JSONObject) async throws -> String {
        try await post("/rest/v1/rpc/\(name)", args)
    }

    /// Calls a server function as the signed-in viewer and returns its answer.
    @discardableResult
    func userRpc(_ name: String, _ args: JSONObject = [:]) async throws -> String {
        try await signedIn { try await self.post("/rest/v1/rpc/\(name)", args, bearer: $0) }
    }

    /// The same for a call that must reach the server at most once (395): the system's own network library never sends a
    /// write a second time after a connection broke, so the caller learns that no answer came.
    func userRpcOnce(_ name: String, _ args: JSONObject) async throws -> String { try await userRpc(name, args) }

    /// Whether the account still exists on the server. An access token keeps working for up to an hour after
    /// the account was deleted (on morivia.app, say), so the TV asks once at start instead of showing an
    /// empty account until then. False when the server no longer knows the session, nil when it could not tell.
    func sessionAlive() async -> Bool? {
        // A token turned down only as run out (a clock that is behind kept it) is renewed once and the question asked
        // once more; the sign-in ends only when the server says the session, its renewal or the account is gone.
        let verdict = await SessionCheck.check(
            token: await token(), userId: { self.userId },
            ask: { bearer in
                let path = "/auth/v1/user"
                let answer = try? await AccountCooldown.send("GET", path) {
                    try await MoriviaHttp.exchange("GET", self.server.url + path, headers: self.headers(bearer), timeout: 12)
                }
                return answer.map { ($0.code, $0.text) }
            },
            renew: { old in
                self.refused = old
                return await self.token()
            })
        switch verdict {
        case .alive: return true
        case .gone: return false
        case .unknown: return nil
        }
    }

    private func headers(_ bearer: String?) -> [String: String] {
        var h = ["apikey": server.key, "Accept": "application/json"]
        if let bearer { h["Authorization"] = "Bearer \(bearer)" }
        return h
    }

    /// Reads from the account server's tables as the signed-in viewer.
    func userGet(_ path: String) async throws -> String {
        try await signedIn { token in
            let answer = try await AccountCooldown.send("GET", path) {
                try await MoriviaHttp.exchange("GET", self.server.url + path, headers: self.headers(token))
            }
            guard (200..<300).contains(answer.code) else { throw AccountError(message: "http", code: answer.code) }
            return answer.text
        }
    }

    /// Writes to the account server's tables as the signed-in viewer: POST, PATCH or DELETE.
    @discardableResult
    func userSend(_ method: String, _ path: String, body: String? = nil, prefer: String? = nil) async throws -> String {
        try await signedIn { token in
            var headers = self.headers(token)
            if let prefer { headers["Prefer"] = prefer }
            let answer = try await AccountCooldown.send(method, path) {
                try await MoriviaHttp.exchange(method, self.server.url + path, headers: headers, body: body?.data(using: .utf8))
            }
            guard (200..<300).contains(answer.code) else {
                throw AccountError(message: self.serverMessage(answer.text) ?? "http", code: answer.code)
            }
            return answer.text
        }
    }

    private func post(_ path: String, _ json: JSONObject, bearer: String? = nil) async throws -> String {
        try await send(path, json, bearer: bearer).text
    }

    /// Sign-in requests answer within seconds or not at all: no half-minute waits on a dead connection.
    private func send(_ path: String, _ json: JSONObject, bearer: String? = nil) async throws -> MoriviaHttp.Answer {
        guard server.configured else { throw AccountError(message: "not_configured") }
        let body = jsonString(json).data(using: .utf8)
        func call() async throws -> MoriviaHttp.Answer {
            let answer = try await AccountCooldown.send("POST", path) {
                try await MoriviaHttp.exchange("POST", self.server.url + path, headers: self.headers(bearer), body: body, timeout: 12)
            }
            guard (200..<300).contains(answer.code) else {
                throw AccountError(message: serverMessage(answer.text) ?? "http", code: answer.code, body: answer.text,
                                   retryAfter: answer.retryAfter != nil)
            }
            return answer
        }
        // The sign-in calls are asked once more on server trouble (see [AuthRetry]), but not when the server asked the TV
        // to slow down (386): the next request waits for the time it named instead.
        let signInCall = AccountCooldown.signInPath(path)
        do {
            return try await call()
        } catch let e as AccountError where signInCall && !e.tooMany && AuthRetry.status(e.code) {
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
        clockAhead = SessionCheck.clockAhead(issued: Self.time(in: access, "iat"), now: nowMs())
        prefs.put("clock_ahead", clockAhead)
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
        clockAhead = nil
        prefs.edit { $0.remove("access").remove("refresh").remove("clock_ahead") }
        revision += 1
    }

    private func readClaims(_ token: String) {
        guard let claims = Self.claims(token) else { return }
        email = claims.text("email")
        userId = claims.text("sub")
    }

    /// A time the server wrote into the token: "exp", when it runs out, or "iat", when it was given.
    private static func time(in token: String, _ claim: String) -> Int64? {
        guard let at = claims(token)?.long(claim), at > 0 else { return nil }
        return at * 1000
    }

    static func claims(_ token: String) -> JSONObject? {
        let parts = token.split(separator: ".")
        guard parts.count > 1 else { return nil }
        var b64 = String(parts[1]).replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
        while b64.count % 4 != 0 { b64 += "=" }
        guard let data = Data(base64Encoded: b64) else { return nil }
        return (try? JSONSerialization.jsonObject(with: data)) as? JSONObject
    }

    /// How long a failed renewal is not tried again (386).
    private static let renewPauseMs: Int64 = 30_000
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
