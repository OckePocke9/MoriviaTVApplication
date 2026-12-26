import Foundation

// The small tools every part of the app uses: settings storage, JSON reading and HTTP.

// MARK: - Settings storage

/// A named set of settings, with the same names and keys on every Morivia TV.
/// Small sets live in UserDefaults; large ones (add-on manifests, history) in a file, because tvOS gives
/// UserDefaults only about 500 KB in all.
final class Prefs {
    enum Backing { case defaults, file }

    let name: String
    private let backing: Backing
    private var values: [String: Any]
    private let defaults: UserDefaults?

    private static var opened: [String: Prefs] = [:]
    private static let lock = NSLock()

    /// The set called [name]; the same object every time it is asked for.
    static func named(_ name: String, _ backing: Backing = .defaults) -> Prefs {
        lock.lock(); defer { lock.unlock() }
        if let p = opened[name] { return p }
        let p = Prefs(name: name, backing: backing)
        opened[name] = p
        return p
    }

    private init(name: String, backing: Backing) {
        self.name = name
        self.backing = backing
        switch backing {
        case .defaults:
            defaults = UserDefaults(suiteName: "morivia.\(name)")
            values = UserDefaults.standard.persistentDomain(forName: "morivia.\(name)") ?? [:]
        case .file:
            defaults = nil
            values = (try? Data(contentsOf: Prefs.fileURL(name)))
                .flatMap { try? PropertyListSerialization.propertyList(from: $0, format: nil) as? [String: Any] } ?? [:]
        }
    }

    private static func fileURL(_ name: String) -> URL {
        let base = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0].appendingPathComponent("morivia-prefs", isDirectory: true)
        try? FileManager.default.createDirectory(at: base, withIntermediateDirectories: true)
        return base.appendingPathComponent(name + ".plist")
    }

    /// Every name a file-backed or defaults-backed set has been saved under, for clearing a profile's sets.
    var keys: [String] { Array(values.keys) }
    /// Every value, for copying a set to another profile.
    var all: [String: Any] { values }

    func contains(_ key: String) -> Bool { values[key] != nil }
    func string(_ key: String) -> String? { values[key] as? String }
    func string(_ key: String, _ fallback: String) -> String { (values[key] as? String) ?? fallback }
    func int(_ key: String, _ fallback: Int = 0) -> Int { (values[key] as? NSNumber)?.intValue ?? fallback }
    func long(_ key: String, _ fallback: Int64 = 0) -> Int64 { (values[key] as? NSNumber)?.int64Value ?? fallback }
    func double(_ key: String, _ fallback: Double = 0) -> Double { (values[key] as? NSNumber)?.doubleValue ?? fallback }
    func bool(_ key: String, _ fallback: Bool = false) -> Bool { (values[key] as? NSNumber)?.boolValue ?? fallback }
    func stringSet(_ key: String) -> Set<String> { Set((values[key] as? [String]) ?? []) }

    /// Changes several values at once and saves them together. Only what really became another value counts as a change.
    func edit(_ change: (Editor) -> Void) {
        let editor = Editor()
        change(editor)
        var touched: [String] = []
        var emptied = false
        if editor.clearAll && !values.isEmpty {
            emptied = true
            values.removeAll()
            if defaults != nil { UserDefaults.standard.removePersistentDomain(forName: "morivia.\(name)") }
        }
        for (key, value) in editor.changes {
            if let value {
                if let had = values[key], Self.same(had, value) { continue }
                values[key] = value
                defaults?.set(value, forKey: key)
            } else {
                if values.removeValue(forKey: key) == nil { continue }
                defaults?.removeObject(forKey: key)
            }
            touched.append(key)
        }
        if !emptied && touched.isEmpty { return }
        if backing == .file { saveFile() }
        Prefs.tell(name, emptied ? nil : touched)
    }

    private static func same(_ a: Any, _ b: Any) -> Bool {
        guard let a = a as? NSObject, let b = b as? NSObject else { return false }
        // True is not the same as 1 here: the account keeps them as different kinds.
        if let x = a as? NSNumber, let y = b as? NSNumber, isTruth(x) != isTruth(y) { return false }
        return a.isEqual(b)
    }

    /// Whether a number is really true or false.
    static func isTruth(_ n: NSNumber) -> Bool { CFGetTypeID(n) == CFBooleanGetTypeID() }

    /// Told at once after every change: the set's name and the keys changed (nil when it was emptied). What the account
    /// keeps of the settings follows through these.
    @MainActor private static var listeners: [@MainActor (String, [String]?) -> Void] = []

    private static func tell(_ name: String, _ keys: [String]?) {
        if Thread.isMainThread {
            MainActor.assumeIsolated { listeners.forEach { $0(name, keys) } }
        } else {
            Task { @MainActor in listeners.forEach { $0(name, keys) } }
        }
    }

    @MainActor static func listen(_ hears: @escaping @MainActor (String, [String]?) -> Void) { listeners.append(hears) }

    func put(_ key: String, _ value: Any?) { edit { $0.put(key, value) } }
    func remove(_ key: String) { edit { $0.remove(key) } }
    func clear() { edit { $0.clear() } }
    /// The whole set becomes [values], saved once.
    func replace(with values: [String: Any]) {
        edit { e in
            e.clear()
            for (key, value) in values { e.put(key, value) }
        }
    }

    private func saveFile() {
        let url = Prefs.fileURL(name)
        if values.isEmpty { try? FileManager.default.removeItem(at: url); return }
        if let data = try? PropertyListSerialization.data(fromPropertyList: values, format: .binary, options: 0) {
            try? data.write(to: url, options: .atomic)
        }
    }

    final class Editor {
        fileprivate var changes: [(String, Any?)] = []
        fileprivate var clearAll = false
        @discardableResult func put(_ key: String, _ value: Any?) -> Editor {
            switch value {
            case let set as Set<String>: changes.append((key, set.sorted()))
            case let v?: changes.append((key, v))
            case nil: changes.append((key, nil))
            }
            return self
        }
        @discardableResult func remove(_ key: String) -> Editor { changes.append((key, nil)); return self }
        @discardableResult func clear() -> Editor { clearAll = true; changes.removeAll(); return self }
    }
}

// MARK: - JSON

typealias JSONObject = [String: Any]

func parseJSON(_ text: String) -> Any? {
    guard let data = text.data(using: .utf8) else { return nil }
    return try? JSONSerialization.jsonObject(with: data, options: [.fragmentsAllowed])
}

func parseObject(_ text: String) -> JSONObject? { parseJSON(text) as? JSONObject }
func parseArray(_ text: String) -> [Any] { (parseJSON(text) as? [Any]) ?? [] }

func jsonString(_ value: Any) -> String {
    guard JSONSerialization.isValidJSONObject(value) || value is String || value is NSNumber || value is NSNull,
          let data = try? JSONSerialization.data(withJSONObject: value, options: [.fragmentsAllowed, .withoutEscapingSlashes])
    else { return "null" }
    return String(decoding: data, as: UTF8.self)
}

extension Dictionary where Key == String, Value == Any {
    /// The value as text, or "" when it is missing or null (org.json's optString, without its "null").
    func str(_ key: String) -> String {
        switch self[key] {
        case let s as String: return s
        case let n as NSNumber: return CFGetTypeID(n) == CFBooleanGetTypeID() ? (n.boolValue ? "true" : "false") : n.stringValue
        default: return ""
        }
    }

    /// The value as trimmed text, or nil when it is missing, null, empty or "null".
    func text(_ key: String) -> String? {
        let s = str(key).trimmingCharacters(in: .whitespacesAndNewlines)
        return s.isEmpty || s == "null" ? nil : s
    }

    func int(_ key: String) -> Int? {
        switch self[key] {
        case let n as NSNumber: return n.intValue
        case let s as String: return Int(s) ?? Double(s).map { Int($0) }
        default: return nil
        }
    }

    func long(_ key: String) -> Int64? {
        switch self[key] {
        case let n as NSNumber: return n.int64Value
        case let s as String: return Int64(s)
        default: return nil
        }
    }

    func double(_ key: String) -> Double? {
        switch self[key] {
        case let n as NSNumber: return n.doubleValue
        case let s as String: return Double(s)
        default: return nil
        }
    }

    func bool(_ key: String) -> Bool {
        switch self[key] {
        case let n as NSNumber: return n.boolValue
        case let s as String: return s == "true"
        default: return false
        }
    }

    func isNull(_ key: String) -> Bool { self[key] == nil || self[key] is NSNull }
    func obj(_ key: String) -> JSONObject? { self[key] as? JSONObject }
    func arr(_ key: String) -> [Any]? { self[key] as? [Any] }
    func objects(_ key: String) -> [JSONObject] { (self[key] as? [Any])?.compactMap { $0 as? JSONObject } ?? [] }

    /// The non-empty texts of a list (org.json's strings() helper).
    func strings(_ key: String) -> [String] {
        ((self[key] as? [Any]) ?? []).compactMap { v -> String? in
            if let s = v as? String { return s }
            if let n = v as? NSNumber { return n.stringValue }
            return nil
        }.filter { !$0.trimmingCharacters(in: .whitespaces).isEmpty }
    }
}

// MARK: - HTTP

struct HttpError: Error, LocalizedError {
    let code: Int
    let message: String
    var errorDescription: String? { message.isEmpty ? "HTTP \(code)" : message }
}

/// Morivia's web requests: one shared session, Morivia's own User-Agent, the same timeouts on every TV.
enum MoriviaHttp {
    static let userAgent = "MoriviaTV/\(Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "0")"

    static let session: URLSession = {
        let config = URLSessionConfiguration.default
        config.timeoutIntervalForRequest = 20
        config.timeoutIntervalForResource = 60
        config.httpAdditionalHeaders = ["User-Agent": userAgent]
        config.urlCache = URLCache(memoryCapacity: 16 << 20, diskCapacity: 64 << 20)
        return URLSession(configuration: config)
    }()

    /// Sends a request and returns the status code and the body as text. Never throws for an HTTP error code.
    static func send(_ method: String, _ url: String, headers: [String: String] = [:], body: Data? = nil,
                     timeout: TimeInterval = 20) async throws -> (code: Int, text: String) {
        let answer = try await exchange(method, url, headers: headers, body: body, timeout: timeout)
        return (answer.code, answer.text)
    }

    /// What a server answered: its status, its text and the two headers the account reads.
    struct Answer {
        let code: Int
        let text: String
        /// When to come back, in the server's own words ("Retry-After").
        var retryAfter: String?
        /// The server's own time of day ("Date").
        var date: String?
    }

    /// The same as [send], with the headers.
    static func exchange(_ method: String, _ url: String, headers: [String: String] = [:], body: Data? = nil,
                         timeout: TimeInterval = 20) async throws -> Answer {
        guard let u = URL(string: url) else { throw HttpError(code: 0, message: "bad address") }
        var request = URLRequest(url: u, timeoutInterval: timeout)
        request.httpMethod = method
        for (k, v) in headers { request.setValue(v, forHTTPHeaderField: k) }
        if let body {
            request.httpBody = body
            if headers["Content-Type"] == nil { request.setValue("application/json", forHTTPHeaderField: "Content-Type") }
        }
        let (data, response) = try await session.data(for: request)
        let http = response as? HTTPURLResponse
        return Answer(code: http?.statusCode ?? 0, text: String(decoding: data, as: UTF8.self),
                      retryAfter: http?.value(forHTTPHeaderField: "Retry-After"), date: http?.value(forHTTPHeaderField: "Date"))
    }

    static func getText(_ url: String, headers: [String: String] = [:], timeout: TimeInterval = 20) async throws -> String {
        let (code, text) = try await send("GET", url, headers: headers, timeout: timeout)
        guard (200..<300).contains(code) else { throw HttpError(code: code, message: "HTTP \(code)") }
        return text
    }

    static func getJSON(_ url: String, headers: [String: String] = [:]) async throws -> JSONObject {
        let text = try await getText(url, headers: headers)
        guard let o = parseObject(text) else { throw HttpError(code: 0, message: "not JSON") }
        return o
    }

    static func getArray(_ url: String, headers: [String: String] = [:]) async throws -> [Any] {
        let text = try await getText(url, headers: headers)
        guard let a = parseJSON(text) as? [Any] else { throw HttpError(code: 0, message: "not JSON") }
        return a
    }
}

/// Encodes a value for a URL path or query, spaces as %20 (form encoding with + swapped for %20).
func urlEncode(_ value: String) -> String {
    var allowed = CharacterSet.alphanumerics
    allowed.insert(charactersIn: "-._*")
    return value.addingPercentEncoding(withAllowedCharacters: allowed) ?? value
}

// MARK: - Small helpers

extension String {
    var trimmed: String { trimmingCharacters(in: .whitespacesAndNewlines) }
    var nilIfEmpty: String? { isEmpty ? nil : self }

    func substringAfter(_ s: String) -> String {
        guard let r = range(of: s) else { return self }
        return String(self[r.upperBound...])
    }

    func substringBefore(_ s: String) -> String {
        guard let r = range(of: s) else { return self }
        return String(self[..<r.lowerBound])
    }

    func removingSuffix(_ s: String) -> String { hasSuffix(s) ? String(dropLast(s.count)) : self }
    func removingPrefix(_ s: String) -> String { hasPrefix(s) ? String(dropFirst(s.count)) : self }

    /// Add-ons sometimes leave HTML codes such as "&amp;" in their text; this shows the characters they stand for.
    var htmlDecoded: String {
        guard contains("&") else { return self }
        let names = ["amp": "&", "lt": "<", "gt": ">", "quot": "\"", "apos": "'", "nbsp": " ", "ndash": "–", "mdash": "—",
                     "hellip": "…", "lsquo": "‘", "rsquo": "’", "ldquo": "“", "rdquo": "”"]
        guard let regex = try? NSRegularExpression(pattern: "&(#[xX][0-9a-fA-F]{1,6}|#[0-9]{1,7}|[a-zA-Z]{2,8});") else { return self }
        let ns = self as NSString
        var out = ""
        var last = 0
        for m in regex.matches(in: self, range: NSRange(location: 0, length: ns.length)) {
            out += ns.substring(with: NSRange(location: last, length: m.range.location - last))
            let code = ns.substring(with: m.range(at: 1))
            var replacement: String?
            if code.lowercased().hasPrefix("#x"), let p = UInt32(code.dropFirst(2), radix: 16), let s = Unicode.Scalar(p) {
                replacement = String(Character(s))
            } else if code.hasPrefix("#"), let p = UInt32(code.dropFirst()), let s = Unicode.Scalar(p) {
                replacement = String(Character(s))
            } else {
                replacement = names[code]
            }
            out += replacement ?? ns.substring(with: m.range)
            last = m.range.location + m.range.length
        }
        out += ns.substring(from: last)
        return out
    }
}

/// Milliseconds since 1970.
func nowMs() -> Int64 { Int64(Date().timeIntervalSince1970 * 1000) }

/// The time since the TV started, asleep or not: nobody sets it, so waits and codes are counted on it.
enum Uptime {
    static var ms: Int64 {
        var t = timespec()
        clock_gettime(CLOCK_MONOTONIC, &t)
        return Int64(t.tv_sec) * 1000 + Int64(t.tv_nsec) / 1_000_000
    }
}

/// A web date such as "Sat, 26 Dec 2026 17:00:00 GMT", in milliseconds since 1970; nil when it cannot be read.
func webDateMs(_ text: String?) -> Int64? {
    guard let text = text?.trimmed, !text.isEmpty else { return nil }
    let f = DateFormatter()
    f.locale = Locale(identifier: "en_US_POSIX")
    f.timeZone = TimeZone(identifier: "GMT")
    f.dateFormat = "EEE, dd MMM yyyy HH:mm:ss zzz"
    return f.date(from: text).map { Int64($0.timeIntervalSince1970 * 1000) }
}

/// Today as yyyy-MM-dd in the device's time zone.
func todayString() -> String {
    let f = DateFormatter()
    f.locale = Locale(identifier: "en_US_POSIX")
    f.dateFormat = "yyyy-MM-dd"
    return f.string(from: Date())
}

extension Array {
    subscript(safe index: Int) -> Element? { indices.contains(index) ? self[index] : nil }

    /// In the order of [key], turned round when [falling]; those with the same key keep the order they had.
    func ordered<K: Comparable>(falling: Bool = false, by key: (Element) -> K) -> [Element] {
        map(key).enumerated()
            .sorted { $0.element == $1.element ? $0.offset < $1.offset : ($0.element < $1.element) != falling }
            .map { self[$0.offset] }
    }
}

extension Sequence {
    /// Keeps the first element for each key, in order (Kotlin's distinctBy).
    func distinct<K: Hashable>(by key: (Element) -> K) -> [Element] {
        var seen = Set<K>()
        return filter { seen.insert(key($0)).inserted }
    }
}
