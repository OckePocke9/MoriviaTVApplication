import Foundation
import CryptoKit

/**
 * An API key typed on morivia.app instead of with the remote. The TV makes a code, a secret and a key pair; the page
 * locks the API key with the TV's public key (ECDH P-256, then AES-GCM), so Morivia's server only passes on a sealed
 * copy that this TV alone can open. No sign-in is needed: the code is enough. The port of Android's `KeyLink`, with
 * the same server functions (key_create, key_take, key_answer) and the same sealed format.
 */
@MainActor
final class KeyLink {
    let code: String
    private let account: AccountStore
    private let secret: String
    private let privateKey: P256.KeyAgreement.PrivateKey

    private init(account: AccountStore, code: String, secret: String, privateKey: P256.KeyAgreement.PrivateKey) {
        self.account = account
        self.code = code
        self.secret = secret
        self.privateKey = privateKey
    }

    /// The page the QR code opens, with the code already filled in.
    var webUrl: String { "\(KeyLink.page)?k=\(code)" }

    /// The key the page sent, or nil while nothing has come.
    func take() async throws -> String? {
        let args: JSONObject = ["p_code": code, "p_secret": secret]
        let text: String = try await account.publicRpc("key_take", args).trimmed
        if text.isEmpty || text == "null" { return nil }
        let sealed: String
        if text.hasPrefix("\"") {
            // The sealed copy came as a JSON string holding the JSON object.
            guard let inner = parseJSON(text) as? String else { return nil }
            sealed = inner
        } else {
            sealed = text
        }
        guard let o = parseObject(sealed) else { return nil }
        return open(o)
    }

    /// Tells the page how it went: "ok", or what went wrong, which the page shows.
    func answer(_ text: String) async {
        let args: JSONObject = ["p_code": code, "p_secret": secret, "p_answer": text]
        _ = try? await account.publicRpc("key_answer", args)
    }

    /// Takes the code away on the server; it would run out by itself within minutes anyway.
    func drop() async {
        let args: JSONObject = ["p_code": code, "p_secret": secret, "p_answer": "", "p_drop": true]
        _ = try? await account.publicRpc("key_answer", args)
    }

    /// Opens the sealed key: version 1, the page's own public key ("epk"), the nonce ("iv") and the locked key with
    /// its 16-byte tag at the end ("ct").
    private func open(_ sealed: JSONObject) -> String? {
        if sealed.int("v") != 1 { return nil }
        guard let epk = KeyLink.decode(sealed.str("epk")),
              let iv = KeyLink.decode(sealed.str("iv")),
              let ct = KeyLink.decode(sealed.str("ct")),
              ct.count > KeyLink.tagLength
        else { return nil }
        do {
            let theirs = try P256.KeyAgreement.PublicKey(derRepresentation: epk)
            let shared: SharedSecret = try privateKey.sharedSecretFromKeyAgreement(with: theirs)
            var hasher = SHA256()
            shared.withUnsafeBytes { hasher.update(bufferPointer: $0) }
            hasher.update(data: Data(KeyLink.label.utf8))
            let digest: SHA256.Digest = hasher.finalize()
            let key = SymmetricKey(data: Data(digest))
            let nonce = try AES.GCM.Nonce(data: iv)
            let body: Data = ct.prefix(ct.count - KeyLink.tagLength)
            let tag: Data = ct.suffix(KeyLink.tagLength)
            let box = try AES.GCM.SealedBox(nonce: nonce, ciphertext: body, tag: tag)
            let plain: Data = try AES.GCM.open(box, using: key)
            let typed: String = String(decoding: plain, as: UTF8.self).trimmed
            return typed.isEmpty ? nil : typed
        } catch {
            return nil
        }
    }

    static let page = "https://morivia.app/"
    /// Where the code is typed by hand.
    static let typePage = "https://morivia.app/key"
    private static let label = "morivia-key-v1"
    private static let tagLength = 16

    /// Makes a code for [service] and registers it; [keyPage] is where the viewer finds the key.
    static func start(_ account: AccountStore, service: String, keyPage: String) async throws -> KeyLink {
        let letters: [Character] = Array(AccountStore.codeLetters)
        var code = ""
        for _ in 0..<AccountStore.codeLength {
            code.append(letters[Int.random(in: 0..<letters.count)])
        }
        var raw = [UInt8](repeating: 0, count: 24)
        for i in 0..<raw.count { raw[i] = UInt8.random(in: 0...255) }
        let secret: String = urlSafe(Data(raw).base64EncodedString())
        let privateKey = P256.KeyAgreement.PrivateKey()
        // The public key as X.509 SubjectPublicKeyInfo, as the page and the Android app use it.
        let publicKey: String = privateKey.publicKey.derRepresentation.base64EncodedString()
        let args: JSONObject = [
            "p_code": code,
            "p_secret": secret,
            "p_service": service,
            "p_key_page": keyPage,
            "p_public_key": publicKey
        ]
        _ = try await account.publicRpc("key_create", args)
        return KeyLink(account: account, code: code, secret: secret, privateKey: privateKey)
    }

    /// Base64 without padding, with "-" and "_" for "+" and "/".
    private static func urlSafe(_ base64: String) -> String {
        var text: String = base64.replacingOccurrences(of: "+", with: "-")
        text = text.replacingOccurrences(of: "/", with: "_")
        return text.replacingOccurrences(of: "=", with: "")
    }

    /// Reads Base64 in either alphabet, with or without padding and line breaks.
    private static func decode(_ text: String) -> Data? {
        var clean: String = text.components(separatedBy: .whitespacesAndNewlines).joined()
        clean = clean.replacingOccurrences(of: "-", with: "+")
        clean = clean.replacingOccurrences(of: "_", with: "/")
        while clean.count % 4 != 0 { clean += "=" }
        if clean.isEmpty { return nil }
        return Data(base64Encoded: clean)
    }
}
