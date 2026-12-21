import Foundation

/**
 * Whether the account server still knows this TV's session, from its answer to `/auth/v1/user` (Android build 376,
 * as Nuvio TV checks it): the answer must be this account, with an email. Only a clear answer ends a session; no
 * answer, a timeout or a server fault keeps it.
 */
enum SessionCheck {
    enum Verdict { case alive, gone, unknown }

    static func verdict(code: Int?, body: String?, userId: String?) -> Verdict {
        guard let code else { return .unknown }
        if [401, 403, 404].contains(code) { return .gone }
        guard (200..<300).contains(code) else { return .unknown }
        guard let body, let o = parseObject(body) else { return .unknown }
        let id = o.str("id")
        if id.isEmpty { return .unknown }
        if let userId, id != userId { return .gone }
        let email = o.str("email").trimmingCharacters(in: .whitespaces)
        if email.isEmpty || email == "null" { return .gone }
        return .alive
    }
}

/// Which failures of a sign-in call are asked once more at once (Nuvio TV's one retry on a fallback address; we have one server).
enum AuthRetry {
    static func status(_ code: Int) -> Bool {
        code == 408 || (500...504).contains(code) || (520...526).contains(code) || code == 530
    }

    static func error(_ e: Error) -> Bool {
        guard let u = e as? URLError else { return false }
        return [.cannotFindHost, .dnsLookupFailed, .cannotConnectToHost, .secureConnectionFailed].contains(u.code)
    }
}
