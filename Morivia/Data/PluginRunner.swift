import Foundation
import JavaScriptCore
import Darwin

/**
 * Runs one provider script in its own JavaScript engine (JavaScriptCore, where Android uses QuickJS). The script can
 * only fetch web addresses, read HTML and write to nowhere: no files, no app data, and no devices on the home network
 * (except the machine its repository comes from). The same helpers as on Android: fetch, html.select, btoa, atob and
 * a silent console.
 */
enum PluginRunner {
    /// How long the script may run, as Android's evaluation time limit.
    static let timeLimit: Double = 20
    /// How long one web request may take, from start to the last byte.
    static let fetchTimeout: TimeInterval = 15
    /// The largest answer a web request may bring.
    static let maxBody = 4 * 1024 * 1024

    static let prelude = """
        var module = { exports: {} }; var exports = module.exports;
        var console = { log: function () {}, warn: function () {}, error: function () {}, info: function () {} };
        async function fetch(url, options) {
          var r = JSON.parse(await __fetch(String(url), JSON.stringify(options || {})));
          if (r.error) throw new Error(r.error);
          return {
            ok: r.status >= 200 && r.status < 300, status: r.status, url: r.url, headers: r.headers,
            text: async function () { return r.body; }, json: async function () { return JSON.parse(r.body); }
          };
        }
        var html = { select: function (source, selector) { return JSON.parse(__select(String(source), String(selector))); } };
        function btoa(text) { return __encode(String(text)); }
        function atob(text) { return __decode(String(text)); }
        """

    static let runCode = """
        async function __run(request) {
          var provider = module.exports;
          if (typeof provider.streams !== 'function' && typeof streams === 'function') {
            provider = { streams: streams, search: typeof search === 'function' ? search : null };
          }
          if (typeof provider.streams !== 'function') throw new Error('The script has no streams function');
          if (typeof provider.search === 'function') {
            var item = await provider.search(request);
            if (item === null) return [];
            request.item = item;
          }
          return (await provider.streams(request)) || [];
        }
        """

    /// The script's streams for [request] (a JSON object as text), as the JSON array it returned.
    static func streams(script: String, request: String, repositoryHost: String) async throws -> [Any] {
        let run = PluginRun(repositoryHost: repositoryHost)
        let text: String = try await withTaskCancellationHandler {
            try await run.start(script: script, request: request, deadline: timeLimit + 5)
        } onCancel: {
            run.stop()
        }
        guard let array = parseJSON(text) as? [Any] else { throw PluginError("The script did not return a list") }
        return array
    }

    // MARK: Time limit

    private typealias SetTimeLimit = @convention(c) (JSContextGroupRef?, Double, UnsafeRawPointer?, UnsafeMutableRawPointer?) -> Void

    /// JavaScriptCore's own execution time limit, which stops a script stuck in a loop. It is not in the public
    /// headers, so it is looked up by name; without it only the overall deadline applies.
    private static let setTimeLimit: SetTimeLimit? = {
        guard let symbol = dlsym(UnsafeMutableRawPointer(bitPattern: -2), "JSContextGroupSetExecutionTimeLimit") else { return nil }
        return unsafeBitCast(symbol, to: SetTimeLimit.self)
    }()

    static func limitTime(_ context: JSContext) {
        guard let setTimeLimit else { return }
        let group: JSContextGroupRef? = JSContextGetGroup(context.jsGlobalContextRef)
        setTimeLimit(group, timeLimit, nil, nil)
    }

    // MARK: Helpers the script calls

    /// btoa: the text's characters as single bytes (ISO-8859-1), in base 64.
    static func encode(_ text: String) -> String {
        let data: Data = text.data(using: .isoLatin1, allowLossyConversion: true) ?? Data()
        return data.base64EncodedString()
    }

    /// atob: base 64 to text with one character per byte (ISO-8859-1); line breaks and missing padding are allowed.
    static func decode(_ text: String) -> String? {
        var clean: String = text.filter { !$0.isWhitespace }
        let rest: Int = clean.count % 4
        if rest == 1 { return nil }
        if rest > 0 { clean += String(repeating: "=", count: 4 - rest) }
        guard let data = Data(base64Encoded: clean) else { return nil }
        return String(data: data, encoding: .isoLatin1)
    }

    /// The message of a JavaScript error value.
    static func message(of error: JSValue?) -> String {
        guard let error else { return "script" }
        let property: JSValue? = error.forProperty("message")
        if let property, !property.isUndefined, !property.isNull {
            let text: String? = property.toString()
            if let text, !text.isEmpty { return text }
        }
        let whole: String? = error.toString()
        return whole ?? "script"
    }

    private static let session: URLSession = {
        let config = URLSessionConfiguration.ephemeral
        config.timeoutIntervalForRequest = fetchTimeout
        config.timeoutIntervalForResource = fetchTimeout
        config.httpAdditionalHeaders = ["User-Agent": MoriviaHttp.userAgent]
        return URLSession(configuration: config)
    }()

    /// fetch: the answer as JSON text with status, url, headers (names in lower case) and body, or with error.
    static func fetch(_ url: String, _ optionsText: String, _ repositoryHost: String) async -> String {
        do {
            guard let address = URL(string: url) else { throw PluginError("Only http and https addresses can be fetched") }
            let scheme: String = (address.scheme ?? "").lowercased()
            let host: String = address.host ?? ""
            guard scheme == "http" || scheme == "https", !host.isEmpty else { throw PluginError("Only http and https addresses can be fetched") }
            let options: JSONObject = parseObject(optionsText) ?? [:]
            let methodText: String = options.str("method").uppercased()
            let method: String = methodText.isEmpty ? "GET" : methodText
            let headers: JSONObject = options.obj("headers") ?? [:]
            var request = URLRequest(url: address, timeoutInterval: fetchTimeout)
            request.httpMethod = method
            for key in headers.keys { request.setValue(headers.str(key), forHTTPHeaderField: key) }
            if method != "GET" && method != "HEAD" {
                request.httpBody = Data(bodyText(options["body"]).utf8)
                if headers.str("Content-Type").trimmed.isEmpty {
                    request.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
                }
            }
            // Checked on every hop, so a redirect cannot reach into the home network.
            if !(try allowed(host, repositoryHost)) { throw PluginError("Addresses on the home network cannot be fetched") }
            let guardian = PluginRedirectGuard(repositoryHost: repositoryHost)
            let (bytes, response) = try await session.bytes(for: request, delegate: guardian)
            if guardian.blocked { throw PluginError("Addresses on the home network cannot be fetched") }
            var data = Data()
            for try await byte in bytes {
                data.append(byte)
                if data.count > maxBody { throw PluginError("The answer is too large") }
            }
            let http: HTTPURLResponse? = response as? HTTPURLResponse
            var received: JSONObject = [:]
            for (name, value) in http?.allHeaderFields ?? [:] {
                received[String(describing: name).lowercased()] = String(describing: value)
            }
            var out: JSONObject = [:]
            out["status"] = http?.statusCode ?? 0
            out["url"] = http?.url?.absoluteString ?? url
            out["headers"] = received
            out["body"] = String(decoding: data, as: UTF8.self)
            return jsonString(out)
        } catch let e as PluginError {
            return jsonString(["error": e.message] as JSONObject)
        } catch {
            let text: String = error.localizedDescription
            return jsonString(["error": text.isEmpty ? "Fetch failed" : text] as JSONObject)
        }
    }

    /// A request body as text: text as it is, anything else as JSON.
    private static func bodyText(_ value: Any?) -> String {
        guard let value, !(value is NSNull) else { return "" }
        if let s = value as? String { return s }
        if let n = value as? NSNumber { return n.stringValue }
        return jsonString(value)
    }

    // MARK: Home network

    /// True when [host] may be fetched: the repository's own machine, or a name with no home-network address.
    static func allowed(_ host: String, _ repositoryHost: String) throws -> Bool {
        if host.caseInsensitiveCompare(repositoryHost) == .orderedSame { return true }
        guard let found = addresses(host) else { throw PluginError("Unable to resolve host \(host)") }
        return !found.contains { homeNetwork($0) }
    }

    /// The addresses a name stands for, each as its bytes (4 or 16); nil when it cannot be looked up.
    private static func addresses(_ host: String) -> [[UInt8]]? {
        var hints = addrinfo()
        hints.ai_family = AF_UNSPEC
        hints.ai_socktype = SOCK_STREAM
        var result: UnsafeMutablePointer<addrinfo>?
        guard getaddrinfo(host, nil, &hints, &result) == 0, let first = result else { return nil }
        defer { freeaddrinfo(first) }
        var out: [[UInt8]] = []
        var node: UnsafeMutablePointer<addrinfo>? = first
        while let current = node {
            if let address = current.pointee.ai_addr {
                if current.pointee.ai_family == AF_INET {
                    address.withMemoryRebound(to: sockaddr_in.self, capacity: 1) { p in
                        var raw = p.pointee.sin_addr
                        let bytes: [UInt8] = withUnsafeBytes(of: &raw) { Array($0) }
                        out.append(bytes)
                    }
                } else if current.pointee.ai_family == AF_INET6 {
                    address.withMemoryRebound(to: sockaddr_in6.self, capacity: 1) { p in
                        var raw = p.pointee.sin6_addr
                        let bytes: [UInt8] = withUnsafeBytes(of: &raw) { Array($0) }
                        out.append(bytes)
                    }
                }
            }
            node = current.pointee.ai_next
        }
        return out
    }

    /// Loopback, private, link-local, unspecified, multicast and unique-local addresses.
    static func homeNetwork(_ a: [UInt8]) -> Bool {
        if a.count == 4 { return homeNetwork4(a) }
        guard a.count == 16 else { return false }
        // An IPv4 address written as IPv6 (::ffff:a.b.c.d) is checked as IPv4.
        let mapped: Bool = a[0..<10].allSatisfy { $0 == 0 } && a[10] == 0xff && a[11] == 0xff
        if mapped { return homeNetwork4(Array(a[12..<16])) }
        let zeros: Bool = a[0..<15].allSatisfy { $0 == 0 }
        if zeros && (a[15] == 0 || a[15] == 1) { return true }
        if a[0] == 0xff { return true }
        if a[0] == 0xfe && (a[1] & 0xc0) == 0x80 { return true }
        if a[0] == 0xfe && (a[1] & 0xc0) == 0xc0 { return true }
        return (a[0] & 0xfe) == 0xfc
    }

    private static func homeNetwork4(_ a: [UInt8]) -> Bool {
        if a[0] == 127 || a[0] == 10 || a[0] == 0 { return true }
        if a[0] == 172 && (a[1] & 0xf0) == 16 { return true }
        if a[0] == 192 && a[1] == 168 { return true }
        if a[0] == 169 && a[1] == 254 { return true }
        return a[0] >= 224 && a[0] <= 239
    }
}

/// Stops a redirect that leads into the home network (or away from http and https).
private final class PluginRedirectGuard: NSObject, URLSessionTaskDelegate, @unchecked Sendable {
    let repositoryHost: String
    private let lock = NSLock()
    private var stopped = false

    var blocked: Bool {
        lock.lock(); defer { lock.unlock() }
        return stopped
    }

    init(repositoryHost: String) { self.repositoryHost = repositoryHost }

    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest) async -> URLRequest? {
        let scheme: String = (request.url?.scheme ?? "").lowercased()
        let host: String = request.url?.host ?? ""
        let web: Bool = scheme == "http" || scheme == "https"
        var ok = false
        if web && !host.isEmpty {
            ok = (try? PluginRunner.allowed(host, repositoryHost)) ?? false
        }
        if ok { return request }
        lock.withLock { stopped = true }
        return nil
    }
}

/// One run of a provider script: its engine, its web requests and the answer it gives once.
private final class PluginRun: @unchecked Sendable {
    let repositoryHost: String
    private let queue = DispatchQueue(label: "morivia.plugin.run")
    private let lock = NSLock()
    private var continuation: CheckedContinuation<String, Error>?
    private var finished = false
    private var fetches: [Task<Void, Never>] = []
    /// Only touched on [queue].
    private var context: JSContext?
    private var scriptError: String?

    init(repositoryHost: String) { self.repositoryHost = repositoryHost }

    func start(script: String, request: String, deadline: Double) async throws -> String {
        try await withCheckedThrowingContinuation { (cont: CheckedContinuation<String, Error>) in
            lock.lock()
            if finished {
                lock.unlock()
                cont.resume(throwing: CancellationError())
                return
            }
            continuation = cont
            lock.unlock()
            queue.async { [self] in evaluate(script: script, request: request) }
            DispatchQueue.global().asyncAfter(deadline: .now() + deadline) { [weak self] in
                self?.finish(.failure(PluginError("The script took too long")))
            }
        }
    }

    func stop() { finish(.failure(CancellationError())) }

    private var isFinished: Bool {
        lock.lock(); defer { lock.unlock() }
        return finished
    }

    private func finish(_ result: Result<String, Error>) {
        lock.lock()
        if finished {
            lock.unlock()
            return
        }
        finished = true
        let cont = continuation
        continuation = nil
        let running = fetches
        fetches = []
        lock.unlock()
        running.forEach { $0.cancel() }
        cont?.resume(with: result)
        queue.async { [self] in
            context?.exceptionHandler = nil
            context = nil
        }
    }

    /// Fails the run when the last evaluation threw. Returns true when it did.
    private func failed() -> Bool {
        guard let error = scriptError else { return false }
        finish(.failure(PluginError(error)))
        return true
    }

    private func evaluate(script: String, request: String) {
        if isFinished { return }
        let js: JSContext = JSContext()
        context = js
        PluginRunner.limitTime(js)
        js.exceptionHandler = { [weak self] _, exception in
            self?.scriptError = PluginRunner.message(of: exception)
        }
        define(js)
        js.evaluateScript(PluginRunner.prelude, withSourceURL: URL(string: "morivia.js"))
        if failed() { return }
        js.evaluateScript(script, withSourceURL: URL(string: "provider.js"))
        if failed() { return }
        js.evaluateScript(PluginRunner.runCode, withSourceURL: URL(string: "run.js"))
        if failed() { return }
        let call: String = "__run(" + request + ").then(function (r) { return JSON.stringify(r); })"
        let promise: JSValue? = js.evaluateScript(call, withSourceURL: URL(string: "call.js"))
        if failed() { return }
        let onDone: @convention(block) (JSValue?) -> Void = { [weak self] value in
            let text: String = (value?.isString ?? false) ? (value?.toString() ?? "[]") : "null"
            self?.finish(.success(text))
        }
        let onFail: @convention(block) (JSValue?) -> Void = { [weak self] error in
            self?.finish(.failure(PluginError(PluginRunner.message(of: error))))
        }
        let doneValue: Any = unsafeBitCast(onDone, to: AnyObject.self)
        let failValue: Any = unsafeBitCast(onFail, to: AnyObject.self)
        promise?.invokeMethod("then", withArguments: [doneValue, failValue])
        _ = failed()
    }

    /// The host functions the prelude wraps: __fetch, __select, __encode and __decode.
    private func define(_ js: JSContext) {
        let fetch: @convention(block) (String, String) -> JSValue? = { [weak self] url, options in
            guard let current = JSContext.current() else { return nil }
            return JSValue(newPromiseIn: current) { resolve, _ in
                self?.startFetch(url, options, resolve)
            }
        }
        let select: @convention(block) (String, String) -> String = { source, selector in
            PluginHtml.select(source, selector)
        }
        let encode: @convention(block) (String) -> String = { text in
            PluginRunner.encode(text)
        }
        let decode: @convention(block) (String) -> String = { text in
            if let decoded = PluginRunner.decode(text) { return decoded }
            let current: JSContext? = JSContext.current()
            current?.exception = JSValue(newErrorFromMessage: "bad base-64", in: current)
            return ""
        }
        js.setObject(unsafeBitCast(fetch, to: AnyObject.self), forKeyedSubscript: "__fetch" as NSString)
        js.setObject(unsafeBitCast(select, to: AnyObject.self), forKeyedSubscript: "__select" as NSString)
        js.setObject(unsafeBitCast(encode, to: AnyObject.self), forKeyedSubscript: "__encode" as NSString)
        js.setObject(unsafeBitCast(decode, to: AnyObject.self), forKeyedSubscript: "__decode" as NSString)
    }

    /// Fetches on a background task and hands the answer back to the script on the engine's own queue.
    private func startFetch(_ url: String, _ options: String, _ resolve: JSValue?) {
        let host: String = repositoryHost
        let task = Task { [weak self] in
            let answer: String = await PluginRunner.fetch(url, options, host)
            guard let self else { return }
            self.queue.async { [self] in
                if self.isFinished { return }
                _ = resolve?.call(withArguments: [answer])
                _ = self.failed()
            }
        }
        lock.lock()
        let alreadyDone: Bool = finished
        if !alreadyDone { fetches.append(task) }
        lock.unlock()
        if alreadyDone { task.cancel() }
    }
}

// MARK: - HTML

/**
 * A small HTML reader for html.select: builds the element tree and finds elements with a CSS selector, as Jsoup does
 * on Android (tags, #id, .class, attribute tests with =, ^=, $=, *= and Jsoup's ~= regular expression, the combinators
 * space, >, + and ~, and :first-child, :last-child, :nth-child, :eq, :lt, :gt, :contains, :containsOwn, :matches,
 * :has and :not). Each element found gives its text, its inner HTML and its attributes; at most 500 are returned.
 */
enum PluginHtml {
    final class Node {
        /// The tag name in lower case; "" for text and "#root" for the document.
        let tag: String
        var attributes: [(String, String)] = []
        var children: [Node] = []
        weak var parent: Node?
        var text = ""
        /// Text of script and style, written out as it is.
        var raw = false

        init(tag: String) { self.tag = tag }

        var isElement: Bool { !tag.isEmpty && tag != "#root" }

        func attribute(_ name: String) -> String? {
            for (key, value) in attributes where key == name { return value }
            return nil
        }
    }

    static let maxFound = 500
    private static let maxDepth = 256
    private static let voidTags: Set<String> = ["area", "base", "br", "col", "embed", "hr", "img", "input", "link", "meta",
                                                "param", "source", "track", "wbr"]
    private static let rawTags: Set<String> = ["script", "style"]
    private static let textTags: Set<String> = ["textarea", "title"]
    private static let blockTags: Set<String> = ["address", "article", "aside", "blockquote", "dd", "div", "dl", "dt",
                                                 "fieldset", "figure", "footer", "form", "h1", "h2", "h3", "h4", "h5", "h6",
                                                 "header", "hr", "li", "main", "nav", "ol", "p", "pre", "section", "table",
                                                 "tbody", "td", "th", "thead", "tr", "ul", "br"]
    private static let closesParagraph: Set<String> = ["address", "article", "aside", "blockquote", "div", "dl", "fieldset",
                                                       "figure", "footer", "form", "h1", "h2", "h3", "h4", "h5", "h6",
                                                       "header", "hr", "main", "nav", "ol", "p", "pre", "section", "table", "ul"]
    private static let autoClose: [String: Set<String>] = [
        "li": ["li"], "option": ["option"], "dt": ["dt", "dd"], "dd": ["dt", "dd"],
        "tr": ["tr", "td", "th"], "td": ["td", "th"], "th": ["td", "th"]
    ]

    /// The elements of [source] that [selector] finds, as a JSON array of { text, html, attr }; empty when the
    /// selector cannot be read.
    static func select(_ source: String, _ selector: String) -> String {
        var reader = SelectorReader(selector)
        guard let groups = reader.readList() else { return "[]" }
        let root: Node = parse(source)
        var found: [Any] = []
        var pending: [Node] = Array(root.children.reversed())
        while let node = pending.popLast() {
            if node.isElement {
                if groups.contains(where: { matches(node, $0, $0.count - 1) }) {
                    var attributes: JSONObject = [:]
                    for (key, value) in node.attributes where attributes[key] == nil { attributes[key] = value }
                    let entry: JSONObject = ["text": text(node), "html": inner(node), "attr": attributes]
                    found.append(entry)
                    if found.count >= maxFound { break }
                }
                pending.append(contentsOf: node.children.reversed())
            }
        }
        return jsonString(found)
    }

    // MARK: Reading the page

    static func parse(_ source: String) -> Node {
        let b: [UInt8] = Array(source.utf8)
        let n: Int = b.count
        let root = Node(tag: "#root")
        var stack: [Node] = [root]
        var i = 0
        var textStart = 0

        func add(_ node: Node) {
            let top: Node = stack[stack.count - 1]
            node.parent = top
            top.children.append(node)
        }
        func flush(_ end: Int) {
            guard end > textStart else { return }
            let piece = String(decoding: b[textStart..<end], as: UTF8.self)
            let node = Node(tag: "")
            node.text = piece.htmlDecoded
            add(node)
        }
        func find(_ pattern: String, from: Int, ignoreCase: Bool) -> Int? {
            let p: [UInt8] = Array(pattern.utf8)
            guard !p.isEmpty, from <= n - p.count else { return nil }
            var k = from
            while k <= n - p.count {
                var same = true
                for m in 0..<p.count {
                    let c: UInt8 = ignoreCase ? lower(b[k + m]) : b[k + m]
                    if c != p[m] { same = false; break }
                }
                if same { return k }
                k += 1
            }
            return nil
        }
        func readName(_ start: Int) -> (String, Int) {
            var j = start
            while j < n {
                let c: UInt8 = b[j]
                if isSpace(c) || c == 0x3E || c == 0x2F || c == 0x3D { break }
                j += 1
            }
            return (String(decoding: b[start..<j], as: UTF8.self).lowercased(), j)
        }
        func close(_ name: String) {
            var at: Int = stack.count - 1
            while at > 0 {
                if stack[at].tag == name {
                    stack.removeSubrange(at...)
                    return
                }
                at -= 1
            }
        }

        while i < n {
            guard b[i] == 0x3C, i + 1 < n else {
                i += 1
                continue
            }
            let next: UInt8 = b[i + 1]
            if next == 0x21 || next == 0x3F {
                // A comment, a doctype or a processing instruction.
                flush(i)
                if find("<!--", from: i, ignoreCase: false) == i {
                    let end: Int? = find("-->", from: i + 4, ignoreCase: false)
                    i = end.map { $0 + 3 } ?? n
                } else {
                    let end: Int? = find(">", from: i + 2, ignoreCase: false)
                    i = end.map { $0 + 1 } ?? n
                }
                textStart = i
                continue
            }
            if next == 0x2F {
                let (name, after) = readName(i + 2)
                if name.isEmpty || !isLetter(b[i + 2]) {
                    i += 1
                    continue
                }
                flush(i)
                let end: Int? = find(">", from: after, ignoreCase: false)
                i = end.map { $0 + 1 } ?? n
                textStart = i
                close(name)
                continue
            }
            guard isLetter(next) else {
                i += 1
                continue
            }
            flush(i)
            let (tag, afterName) = readName(i + 1)
            var j: Int = afterName
            var attributes: [(String, String)] = []
            var selfClosing = false
            while j < n {
                while j < n && isSpace(b[j]) { j += 1 }
                if j >= n { break }
                if b[j] == 0x3E {
                    j += 1
                    break
                }
                if b[j] == 0x2F {
                    if j + 1 < n && b[j + 1] == 0x3E {
                        selfClosing = true
                        j += 2
                        break
                    }
                    j += 1
                    continue
                }
                let (attrName, afterAttr) = readName(j)
                if attrName.isEmpty {
                    j += 1
                    continue
                }
                j = afterAttr
                while j < n && isSpace(b[j]) { j += 1 }
                var value = ""
                if j < n && b[j] == 0x3D {
                    j += 1
                    while j < n && isSpace(b[j]) { j += 1 }
                    if j < n && (b[j] == 0x22 || b[j] == 0x27) {
                        let quote: UInt8 = b[j]
                        var k: Int = j + 1
                        while k < n && b[k] != quote { k += 1 }
                        value = String(decoding: b[(j + 1)..<k], as: UTF8.self)
                        j = min(k + 1, n)
                    } else {
                        var k: Int = j
                        while k < n && !isSpace(b[k]) && b[k] != 0x3E { k += 1 }
                        value = String(decoding: b[j..<k], as: UTF8.self)
                        j = k
                    }
                }
                attributes.append((attrName, value.htmlDecoded))
            }
            i = j
            if let closes = autoClose[tag] {
                while stack.count > 1, closes.contains(stack[stack.count - 1].tag) { stack.removeLast() }
            }
            if closesParagraph.contains(tag), stack.count > 1, stack[stack.count - 1].tag == "p" { stack.removeLast() }
            let element = Node(tag: tag)
            element.attributes = attributes
            add(element)
            if rawTags.contains(tag) || textTags.contains(tag) {
                // Everything up to the closing tag is the element's text.
                let end: Int = find("</" + tag, from: i, ignoreCase: true) ?? n
                if end > i {
                    let inside = Node(tag: "")
                    let piece = String(decoding: b[i..<end], as: UTF8.self)
                    inside.raw = rawTags.contains(tag)
                    inside.text = inside.raw ? piece : piece.htmlDecoded
                    inside.parent = element
                    element.children.append(inside)
                }
                let gt: Int? = end < n ? find(">", from: end, ignoreCase: false) : nil
                i = gt.map { $0 + 1 } ?? n
            } else if !selfClosing && !voidTags.contains(tag) && stack.count < maxDepth {
                stack.append(element)
            }
            textStart = i
        }
        flush(n)
        return root
    }

    private static func isSpace(_ c: UInt8) -> Bool { c == 0x20 || c == 0x09 || c == 0x0A || c == 0x0D || c == 0x0C }
    private static func isLetter(_ c: UInt8) -> Bool { (c >= 0x41 && c <= 0x5A) || (c >= 0x61 && c <= 0x7A) }
    private static func lower(_ c: UInt8) -> UInt8 { c >= 0x41 && c <= 0x5A ? c + 32 : c }

    // MARK: Text and HTML of an element

    /// The element's text with its white space joined into single spaces, as Jsoup's text().
    static func text(_ node: Node) -> String {
        var out = ""
        appendText(node, &out)
        return normalized(out)
    }

    /// Only the element's own text, as Jsoup's ownText().
    static func ownText(_ node: Node) -> String {
        var out = ""
        for child in node.children where !child.isElement && !child.raw { out += child.text }
        return normalized(out)
    }

    private static func appendText(_ node: Node, _ out: inout String) {
        for child in node.children {
            if child.isElement {
                if rawTags.contains(child.tag) { continue }
                let block: Bool = blockTags.contains(child.tag)
                if block { out += " " }
                appendText(child, &out)
                if block { out += " " }
            } else if !child.raw {
                out += child.text
            }
        }
    }

    private static func normalized(_ text: String) -> String {
        text.components(separatedBy: .whitespacesAndNewlines).filter { !$0.isEmpty }.joined(separator: " ")
    }

    /// The element's inner HTML.
    static func inner(_ node: Node) -> String {
        var out = ""
        for child in node.children { write(child, &out) }
        return out
    }

    private static func write(_ node: Node, _ out: inout String) {
        guard node.isElement else {
            out += node.raw ? node.text : escape(node.text, quotes: false)
            return
        }
        out += "<" + node.tag
        for (key, value) in node.attributes { out += " " + key + "=\"" + escape(value, quotes: true) + "\"" }
        out += ">"
        if voidTags.contains(node.tag) { return }
        for child in node.children { write(child, &out) }
        out += "</" + node.tag + ">"
    }

    private static func escape(_ text: String, quotes: Bool) -> String {
        var out = ""
        for c in text {
            switch c {
            case "&": out += "&amp;"
            case "<": out += quotes ? "<" : "&lt;"
            case ">": out += quotes ? ">" : "&gt;"
            case "\"": out += quotes ? "&quot;" : "\""
            case "\u{00A0}": out += "&nbsp;"
            default: out.append(c)
            }
        }
        return out
    }

    // MARK: Selectors

    struct AttributeTest {
        let name: String
        /// "" (present), "=", "^=", "$=", "*=" or "~=" (a regular expression).
        let op: String
        let value: String
    }

    indirect enum PseudoTest {
        case firstChild, lastChild, onlyChild
        case nthChild(Int, Int)
        case nthLastChild(Int, Int)
        case eq(Int), lt(Int), gt(Int)
        case contains(String), containsOwn(String)
        case matches(NSRegularExpression), matchesOwn(NSRegularExpression)
        case not([[Step]])
        case has([[Step]])
    }

    struct Compound {
        var tag: String?
        var id: String?
        var classes: [String] = []
        var attributes: [AttributeTest] = []
        var pseudos: [PseudoTest] = []
    }

    struct Step {
        /// How it joins the step before it: " " (inside), ">" (child), "+" (right after) or "~" (after).
        let combinator: Character
        let compound: Compound
    }

    /// Reads a selector list, step by step.
    struct SelectorReader {
        let c: [Character]
        var i = 0

        init(_ text: String) { c = Array(text) }

        mutating func readList() -> [[Step]]? {
            var groups: [[Step]] = []
            var steps: [Step] = []
            var pending: Character = " "
            while i < c.count {
                let ch: Character = c[i]
                if ch.isWhitespace {
                    i += 1
                    continue
                }
                if ch == "," {
                    if steps.isEmpty { return nil }
                    groups.append(steps)
                    steps = []
                    pending = " "
                    i += 1
                    continue
                }
                if ch == ">" || ch == "+" || ch == "~" {
                    pending = ch
                    i += 1
                    continue
                }
                guard let compound = readCompound() else { return nil }
                steps.append(Step(combinator: pending, compound: compound))
                pending = " "
            }
            if steps.isEmpty { return nil }
            groups.append(steps)
            return groups
        }

        private static func isNameChar(_ ch: Character) -> Bool {
            ch.isLetter || ch.isNumber || ch == "-" || ch == "_"
        }

        private mutating func readName() -> String {
            var out = ""
            while i < c.count, Self.isNameChar(c[i]) {
                out.append(c[i])
                i += 1
            }
            return out
        }

        /// The text up to the closing bracket that matches the one just passed, with nested brackets and quotes.
        private mutating func readInside(_ open: Character, _ close: Character) -> String? {
            var depth = 1
            var quote: Character?
            var out = ""
            while i < c.count {
                let ch: Character = c[i]
                i += 1
                if let q = quote {
                    if ch == q { quote = nil }
                } else if ch == "\"" || ch == "'" {
                    quote = ch
                } else if ch == open {
                    depth += 1
                } else if ch == close {
                    depth -= 1
                    if depth == 0 { return out }
                }
                out.append(ch)
            }
            return nil
        }

        private static func unquoted(_ text: String) -> String {
            let t: String = text.trimmed
            if t.count >= 2, let first = t.first, let last = t.last, first == last, first == "\"" || first == "'" {
                return String(t.dropFirst().dropLast())
            }
            return t
        }

        private mutating func readCompound() -> Compound? {
            var compound = Compound()
            var any = false
            while i < c.count {
                let ch: Character = c[i]
                if ch == "*" {
                    i += 1
                    any = true
                } else if Self.isNameChar(ch) {
                    compound.tag = readName().lowercased()
                    any = true
                } else if ch == "#" {
                    i += 1
                    let name: String = readName()
                    if name.isEmpty { return nil }
                    compound.id = name
                    any = true
                } else if ch == "." {
                    i += 1
                    let name: String = readName()
                    if name.isEmpty { return nil }
                    compound.classes.append(name.lowercased())
                    any = true
                } else if ch == "[" {
                    i += 1
                    guard let inside = readInside("[", "]"), let test = Self.attributeTest(inside) else { return nil }
                    compound.attributes.append(test)
                    any = true
                } else if ch == ":" {
                    i += 1
                    let name: String = readName().lowercased()
                    var argument: String?
                    if i < c.count && c[i] == "(" {
                        i += 1
                        argument = readInside("(", ")")
                        if argument == nil { return nil }
                    }
                    guard let pseudo = Self.pseudoTest(name, argument) else { return nil }
                    compound.pseudos.append(pseudo)
                    any = true
                } else {
                    break
                }
            }
            return any ? compound : nil
        }

        private static func attributeTest(_ inside: String) -> AttributeTest? {
            for op in ["^=", "$=", "*=", "~=", "="] {
                if let r = inside.range(of: op) {
                    let name: String = String(inside[..<r.lowerBound]).trimmed.lowercased()
                    let value: String = unquoted(String(inside[r.upperBound...]))
                    if name.isEmpty { return nil }
                    return AttributeTest(name: name, op: op, value: value)
                }
            }
            let name: String = inside.trimmed.lowercased()
            return name.isEmpty ? nil : AttributeTest(name: name, op: "", value: "")
        }

        /// "odd", "even", "3", "2n+1", "-n+3" as (a, b) of an+b.
        private static func formula(_ text: String) -> (Int, Int)? {
            let t: String = text.replacingOccurrences(of: " ", with: "").lowercased()
            if t == "odd" { return (2, 1) }
            if t == "even" { return (2, 0) }
            if let b = Int(t) { return (0, b) }
            guard let nAt = t.firstIndex(of: "n") else { return nil }
            let aText: String = String(t[..<nAt])
            let bText: String = String(t[t.index(after: nAt)...])
            let a: Int
            if aText.isEmpty || aText == "+" {
                a = 1
            } else if aText == "-" {
                a = -1
            } else {
                guard let value = Int(aText) else { return nil }
                a = value
            }
            let b: Int
            if bText.isEmpty {
                b = 0
            } else {
                guard let value = Int(bText.hasPrefix("+") ? String(bText.dropFirst()) : bText) else { return nil }
                b = value
            }
            return (a, b)
        }

        private static func pseudoTest(_ name: String, _ argument: String?) -> PseudoTest? {
            switch name {
            case "first-child": return .firstChild
            case "last-child": return .lastChild
            case "only-child": return .onlyChild
            case "nth-child":
                guard let argument, let f = formula(argument) else { return nil }
                return .nthChild(f.0, f.1)
            case "nth-last-child":
                guard let argument, let f = formula(argument) else { return nil }
                return .nthLastChild(f.0, f.1)
            case "eq", "lt", "gt":
                guard let argument, let n = Int(argument.trimmed) else { return nil }
                if name == "eq" { return .eq(n) }
                return name == "lt" ? .lt(n) : .gt(n)
            case "contains", "containsown":
                guard let argument else { return nil }
                let text: String = unquoted(argument).lowercased()
                return name == "contains" ? .contains(text) : .containsOwn(text)
            case "matches", "matchesown":
                guard let argument, let regex = try? NSRegularExpression(pattern: unquoted(argument)) else { return nil }
                return name == "matches" ? .matches(regex) : .matchesOwn(regex)
            case "not", "has":
                guard let argument else { return nil }
                var reader = SelectorReader(argument)
                guard let groups = reader.readList() else { return nil }
                return name == "not" ? .not(groups) : .has(groups)
            default:
                return nil
            }
        }
    }

    private static func siblings(_ node: Node) -> [Node] {
        guard let parent = node.parent else { return [node] }
        return parent.children.filter { $0.isElement }
    }

    private static func position(_ node: Node) -> (index: Int, count: Int) {
        let list: [Node] = siblings(node)
        let index: Int = list.firstIndex { $0 === node } ?? 0
        return (index, list.count)
    }

    /// Whether a 1-based [place] fits an+b.
    private static func fits(_ place: Int, _ a: Int, _ b: Int) -> Bool {
        if a == 0 { return place == b }
        let diff: Int = place - b
        return diff % a == 0 && diff / a >= 0
    }

    /// Whether [node] fits the steps up to [index], read from right to left.
    static func matches(_ node: Node, _ steps: [Step], _ index: Int) -> Bool {
        guard index >= 0, matchesCompound(node, steps[index].compound) else { return false }
        if index == 0 { return true }
        switch steps[index].combinator {
        case ">":
            guard let parent = node.parent, parent.isElement else { return false }
            return matches(parent, steps, index - 1)
        case "+":
            let list: [Node] = siblings(node)
            guard let at = list.firstIndex(where: { $0 === node }), at > 0 else { return false }
            return matches(list[at - 1], steps, index - 1)
        case "~":
            let list: [Node] = siblings(node)
            guard let at = list.firstIndex(where: { $0 === node }) else { return false }
            for before in list[..<at] where matches(before, steps, index - 1) { return true }
            return false
        default:
            var up: Node? = node.parent
            while let current = up, current.isElement {
                if matches(current, steps, index - 1) { return true }
                up = current.parent
            }
            return false
        }
    }

    private static func matchesCompound(_ node: Node, _ compound: Compound) -> Bool {
        if let tag = compound.tag, node.tag != tag { return false }
        if let id = compound.id, node.attribute("id") != id { return false }
        if !compound.classes.isEmpty {
            let classText: String = (node.attribute("class") ?? "").lowercased()
            let own: Set<String> = Set(classText.split(whereSeparator: { $0.isWhitespace }).map(String.init))
            for name in compound.classes where !own.contains(name) { return false }
        }
        for test in compound.attributes where !matchesAttribute(node, test) { return false }
        for pseudo in compound.pseudos where !matchesPseudo(node, pseudo) { return false }
        return true
    }

    private static func matchesAttribute(_ node: Node, _ test: AttributeTest) -> Bool {
        guard let raw = node.attribute(test.name) else { return false }
        let value: String = raw.trimmed.lowercased()
        let wanted: String = test.value.lowercased()
        switch test.op {
        case "": return true
        case "=": return value == wanted
        case "^=": return value.hasPrefix(wanted)
        case "$=": return value.hasSuffix(wanted)
        case "*=": return value.contains(wanted)
        case "~=":
            guard let regex = try? NSRegularExpression(pattern: test.value) else { return false }
            return found(regex, raw)
        default: return false
        }
    }

    private static func found(_ regex: NSRegularExpression, _ text: String) -> Bool {
        regex.firstMatch(in: text, range: NSRange(text.startIndex..., in: text)) != nil
    }

    private static func matchesPseudo(_ node: Node, _ pseudo: PseudoTest) -> Bool {
        switch pseudo {
        case .firstChild: return position(node).index == 0
        case .lastChild:
            let p = position(node)
            return p.index == p.count - 1
        case .onlyChild: return position(node).count == 1
        case .nthChild(let a, let b): return fits(position(node).index + 1, a, b)
        case .nthLastChild(let a, let b):
            let p = position(node)
            return fits(p.count - p.index, a, b)
        case .eq(let n): return position(node).index == n
        case .lt(let n): return position(node).index < n
        case .gt(let n): return position(node).index > n
        case .contains(let t): return text(node).lowercased().contains(t)
        case .containsOwn(let t): return ownText(node).lowercased().contains(t)
        case .matches(let regex): return found(regex, text(node))
        case .matchesOwn(let regex): return found(regex, ownText(node))
        case .not(let groups): return !groups.contains { matches(node, $0, $0.count - 1) }
        case .has(let groups):
            var pending: [Node] = node.children.filter { $0.isElement }
            while let current = pending.popLast() {
                if groups.contains(where: { matches(current, $0, $0.count - 1) }) { return true }
                pending.append(contentsOf: current.children.filter { $0.isElement })
            }
            return false
        }
    }
}
