import Foundation

/**
 * The check at every start whether the signed-in account still exists: the server is asked who the session belongs to.
 * Only a clear answer that it is gone leaves the account; when the server or the network cannot answer (no answer, a
 * timeout, a server error, an answer that cannot be read), the session is kept. The port of `SessionCheck.kt` (396).
 */
enum SessionCheck {
    private static let ended = [
        "refresh_token_not_found", "refresh token not found", "invalid refresh token", "refresh_token_already_used",
        "already used", "invalid_grant", "session_not_found", "session not found", "session_expired", "session expired",
    ]
    private static let missing = ended + ["user_not_found", "user not found", "does not exist", "user_banned", "bad_jwt"]

    private static func has(_ body: String?, _ words: [String]) -> Bool {
        let text = (body ?? "").lowercased()
        return words.contains { text.contains($0) }
    }

    /**
     * Whether a refused renewal means the session has ended (383): a 400, 401 or 403 whose answer says the refresh
     * token is not found, invalid or already used, or the session is not found or expired. Everything else keeps it.
     */
    static func refreshRefused(_ code: Int, _ body: String?) -> Bool { [400, 401, 403].contains(code) && has(body, ended) }

    /// Whether an answer says the session, token or user does not exist.
    static func sessionMissing(_ body: String?) -> Bool { has(body, missing) }

    /**
     * Whether a refused question may only mean the token on this TV has run out (386): a 401, or a 403 whose answer
     * says the token is bad or expired. The account server answers an expired token on its own pages with 403; a TV
     * whose clock is behind keeps such a token, so it is renewed and the question asked once more before anything ends.
     */
    static func tokenRanOut(_ code: Int?, _ body: String?) -> Bool {
        code == 401 || (code == 403 && has(body, ["bad_jwt", "token is expired"]))
    }

    /**
     * How far the TV's time of day was ahead of the server's when a token came (395; negative: behind): the server
     * writes into it when it was given ([issued]). Nil when it does not say.
     */
    static func clockAhead(issued: Int64?, now: Int64) -> Int64? { issued.map { now - $0 } }

    /**
     * Whether a token that runs out at [expires], the server's time, is still good for a minute. [ahead] takes the
     * TV's own error off its clock: a TV an hour or more ahead renewed its session at every single request (395).
     */
    static func stillGood(expires: Int64?, ahead: Int64?, now: Int64) -> Bool {
        guard let expires else { return false }
        return expires - (now - (ahead ?? 0)) > 60_000
    }

    enum Verdict { case alive, gone, unknown }

    /**
     * [code] is the server's status for the question (nil when no answer came: no network or a timeout), [body] its
     * answer and [userId] the account this TV believes it is signed in to.
     */
    static func verdict(code: Int?, body: String?, userId: String?) -> Verdict {
        guard let code else { return .unknown }
        if code == 401 { return .gone }
        // A 403 or 404 counts only when it says the session, token or user does not exist: a proxy in front of the
        // server can answer 403 without any of that (383).
        if (code == 403 || code == 404) && sessionMissing(body) { return .gone }
        guard (200..<300).contains(code), let user = parseObject(body ?? "") else { return .unknown }
        let id = user.str("id").trimmed
        let email = user.str("email").trimmed
        if id.isEmpty { return .unknown }
        // Another account than the one kept here, or one without an email: not a session to keep.
        if let userId, id != userId { return .gone }
        return email.isEmpty || email == "null" ? .gone : .alive
    }

    /**
     * The whole check at start (386). [ask] puts the question with a token and gives the answer (nil: none came),
     * [renew] marks that token as turned down and gives the token after a renewal: nil when the renewal was refused
     * as invalid (the session is then cleared), the same token when it failed in any other way.
     *
     * An answer that only says the token ran out never ends anything by itself: the token is renewed once and the
     * question asked once more. Gone only when the renewal is refused as invalid, or the answer says the session or
     * the account is gone; a renewal that fails otherwise, or a new token turned down again, keeps the sign-in.
     */
    @MainActor
    static func check(token: String?, userId: () -> String?, ask: (String) async -> (Int, String)?,
                      renew: (String) async -> String?) async -> Verdict {
        guard let token else { return .gone }
        let answer = await ask(token)
        if !tokenRanOut(answer?.0, answer?.1) { return verdict(code: answer?.0, body: answer?.1, userId: userId()) }
        guard let fresh = await renew(token) else { return .gone }
        if fresh == token { return .unknown }
        let again = await ask(fresh)
        if tokenRanOut(again?.0, again?.1) { return .unknown }
        return verdict(code: again?.0, body: again?.1, userId: userId())
    }
}

/**
 * Server trouble on a sign-in call is asked once more at once (Morivia has one server, so it asks that one again): a
 * gateway or server error, or a connection that could not be made. A plain timeout and any other answer are not asked
 * again here.
 */
enum AuthRetry {
    static func status(_ code: Int) -> Bool {
        code == 408 || (500...504).contains(code) || (520...526).contains(code) || code == 530
    }

    static func error(_ e: Error) -> Bool {
        guard let u = e as? URLError else { return false }
        return [.cannotFindHost, .dnsLookupFailed, .cannotConnectToHost, .secureConnectionFailed, .notConnectedToInternet].contains(u.code)
    }
}

/**
 * What went wrong on a sign-in page (386), so the page can say it in words of its own. Decided by the kind of failure,
 * the server's status and its error code; the message words are read only for the older answers that have no error
 * code, and only where the status already says it is a sign-in refusal.
 */
enum SignInError {
    case noNetwork, timedOut, tooMany, notConfirmed, exists, weakPassword, signupClosed, wrong, signupRefused, failed

    /// [e] from a sign-in call; [signUp] when an account was being made.
    static func of(_ e: Error, signUp: Bool) -> SignInError {
        if let u = e as? URLError {
            switch u.code {
            case .timedOut: return .timedOut
            case .cannotFindHost, .dnsLookupFailed, .cannotConnectToHost, .notConnectedToInternet, .networkConnectionLost: return .noNetwork
            default: return .failed
            }
        }
        guard let a = e as? AccountError else { return .failed }
        if a.tooMany { return .tooMany }
        return of(status: a.code, errorCode: errorCode(a.body), signUp: signUp)
    }

    /// [status] and [errorCode] (the server's error_code, or nil) of a refused sign-in call.
    static func of(status: Int, errorCode: String?, signUp: Bool) -> SignInError {
        if status == 429 { return .tooMany }
        switch errorCode {
        case "over_request_rate_limit", "over_email_send_rate_limit": return .tooMany
        case "email_not_confirmed": return .notConfirmed
        case "user_already_exists", "email_exists": return .exists
        case "weak_password": return .weakPassword
        case "signup_disabled", "email_provider_disabled": return .signupClosed
        case "invalid_credentials": return .wrong
        default: break
        }
        if signUp && (400..<500).contains(status) { return .signupRefused }
        return !signUp && status == 400 ? .wrong : .failed
    }

    /**
     * The server's error code: "error_code" in newer answers; in older ones the sign-in refusal for an address not yet
     * confirmed has none, and is told by its fixed description.
     */
    static func errorCode(_ body: String?) -> String? {
        guard let o = parseObject(body ?? "") else { return nil }
        if let code = o.text("error_code") { return code }
        let description = (o.text("error_description") ?? o.str("msg")).lowercased()
        return description.contains("email not confirmed") ? "email_not_confirmed" : nil
    }
}
