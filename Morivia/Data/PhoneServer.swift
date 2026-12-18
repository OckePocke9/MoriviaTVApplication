import Foundation
import Network

/// What the phone asks for: add-on addresses, plugin repositories and collection ids to keep, in order, and JSON to import.
struct PhoneChange: Equatable {
    let addons: [String]
    let plugins: [String]
    let collections: [String]
    let imported: String
}

/// One line on the phone's page. [key] comes back with the change.
struct PhoneEntry {
    let key: String
    let name: String
}

/// What the TV made of a text from the phone; [message] is shown on the phone.
struct KeyAnswer {
    let accepted: Bool
    let message: String
}

/// The words on the phone's page, in the TV's language.
struct PhonePageTexts {
    let title: String
    var addons: String = ""
    var address: String = ""
    var add: String = ""
    var collections: String = ""
    var importLabel: String = ""
    let send: String
    let sent: String
    var plugins: String = ""
    var key: String = ""
    var keyWhere: String = ""
}

/**
 * A small web page on the TV for the phone. It only runs while its dialog is open, its address holds a random part,
 * and nothing changes until the change is confirmed on the TV. The port of Android's `PhoneServer` (the page for the
 * lists, and the page with one field); the same page, form fields and answers.
 */
final class PhoneServer: @unchecked Sendable {
    private let texts: PhonePageTexts
    private let addons: [PhoneEntry]
    private let collections: [PhoneEntry]
    private let plugins: [PhoneEntry]
    /// Set when the page is for sending one text (a key, say) instead.
    private let onKey: (@MainActor (String) -> KeyAnswer)?
    /// Where the service shows the key, without "https://".
    private let keyAddress: String
    private let onChange: @MainActor (PhoneChange) -> Void

    private let token: String
    private let queue = DispatchQueue(label: "morivia.phone-server")
    // Touched on [queue] only once the listener runs.
    private var listener: NWListener?
    private var closed = false
    private var told = false

    init(texts: PhonePageTexts, addons: [PhoneEntry], collections: [PhoneEntry], plugins: [PhoneEntry],
         onKey: (@MainActor (String) -> KeyAnswer)? = nil, keyAddress: String = "",
         onChange: @escaping @MainActor (PhoneChange) -> Void) {
        self.texts = texts
        self.addons = addons
        self.collections = collections
        self.plugins = plugins
        self.onKey = onKey
        self.keyAddress = keyAddress
        self.onChange = onChange
        let letters: [Character] = Array(PhoneServer.alphabet)
        var made = ""
        for _ in 0..<10 { made.append(letters[Int.random(in: 0..<letters.count)]) }
        token = made
    }

    /// Starts the page. [ready] gets the address to open, or nil when the TV is on no local network.
    func start(_ ready: @escaping @MainActor (String?) -> Void) {
        guard let host = PhoneServer.localAddress() else {
            Task { @MainActor in ready(nil) }
            return
        }
        let made: NWListener
        do {
            made = try NWListener(using: .tcp, on: .any)
        } catch {
            Task { @MainActor in ready(nil) }
            return
        }
        listener = made
        let token: String = self.token
        made.stateUpdateHandler = { [weak self] state in
            guard let self else { return }
            switch state {
            case .ready:
                let port: UInt16 = self.listener?.port?.rawValue ?? 0
                let url: String? = port == 0 ? nil : "http://\(host):\(port)/\(token)"
                self.tell(ready, url)
            case .failed:
                self.tell(ready, nil)
                self.close()
            default:
                break
            }
        }
        made.newConnectionHandler = { [weak self] connection in
            guard let self, !self.closed else {
                connection.cancel()
                return
            }
            self.accept(connection)
        }
        made.start(queue: queue)
    }

    /// Stops the page; a phone that opens it again gets no answer.
    func close() {
        queue.async { [self] in
            closed = true
            listener?.cancel()
            listener = nil
        }
    }

    private func tell(_ ready: @escaping @MainActor (String?) -> Void, _ url: String?) {
        if told { return }
        told = true
        Task { @MainActor in ready(url) }
    }

    // MARK: Requests

    private enum Read {
        case more
        case bad
        case request(method: String, path: String, length: Int, body: Data)
    }

    private func accept(_ connection: NWConnection) {
        connection.start(queue: queue)
        // A phone that never finishes its request is let go.
        queue.asyncAfter(deadline: .now() + 15) { connection.cancel() }
        receive(connection, Data())
    }

    private func receive(_ connection: NWConnection, _ had: Data) {
        connection.receive(minimumIncompleteLength: 1, maximumLength: 65_536) { [weak self] data, _, isComplete, error in
            guard let self else {
                connection.cancel()
                return
            }
            var got: Data = had
            if let data { got.append(data) }
            switch PhoneServer.read(got) {
            case .more:
                if isComplete || error != nil {
                    connection.cancel()
                } else {
                    self.receive(connection, got)
                }
            case .bad:
                connection.cancel()
            case .request(let method, let path, let length, let body):
                self.answer(connection, method: method, path: path, length: length, body: body)
            }
        }
    }

    /// The request in [got] once all of it is here: its method, path (without "?…" and a closing "/"), stated length
    /// and body. A body larger than the page ever sends is not waited for: it gets "400 Bad Request".
    private static func read(_ got: Data) -> Read {
        guard let end = got.range(of: Data("\r\n\r\n".utf8)) else {
            return got.count > headLimit ? .bad : .more
        }
        let head: String = String(decoding: got[got.startIndex..<end.lowerBound], as: UTF8.self)
        let lines: [String] = head.components(separatedBy: "\r\n")
        guard let first = lines.first else { return .bad }
        var length = 0
        for line in lines.dropFirst() where line.lowercased().hasPrefix("content-length:") {
            length = Int(line.substringAfter(":").trimmed) ?? 0
        }
        let parts: [String] = first.components(separatedBy: " ")
        guard parts.count >= 2 else { return .bad }
        var path: String = parts[1].substringBefore("?")
        while path.hasSuffix("/") { path.removeLast() }
        let bodyStart: Data.Index = end.upperBound
        let available: Int = got.count - (bodyStart - got.startIndex)
        if length <= 0 || length > maxBody {
            return .request(method: parts[0], path: path, length: length, body: Data())
        }
        if available < length { return .more }
        let body = Data(got[bodyStart..<(bodyStart + length)])
        return .request(method: parts[0], path: path, length: length, body: body)
    }

    private func answer(_ connection: NWConnection, method: String, path: String, length: Int, body: Data) {
        if path != "/\(token)" {
            send(connection, "404 Not Found", "")
            return
        }
        if method == "GET" {
            send(connection, "200 OK", onKey != nil ? keyPage("") : page())
            return
        }
        if let onKey, method == "POST", length >= 1 && length <= PhoneServer.maxKeyBody {
            let entered: String = PhoneServer.field(String(decoding: body, as: UTF8.self), "key")
            if entered.isEmpty {
                send(connection, "200 OK", keyPage(""))
                return
            }
            Task { @MainActor in
                let reply: KeyAnswer = onKey(entered)
                self.queue.async {
                    let html: String = reply.accepted ? self.shell("<p>\(self.escape(reply.message))</p>") : self.keyPage(reply.message)
                    self.send(connection, "200 OK", html)
                }
            }
            return
        }
        if onKey == nil && method == "POST" && length >= 1 && length <= PhoneServer.maxBody {
            let change: PhoneChange = PhoneServer.parse(String(decoding: body, as: UTF8.self))
            let onChange = self.onChange
            Task { @MainActor in onChange(change) }
            send(connection, "200 OK", shell("<p>\(escape(texts.sent))</p>"))
            return
        }
        send(connection, "400 Bad Request", "")
    }

    private func send(_ connection: NWConnection, _ status: String, _ body: String) {
        let data = Data(body.utf8)
        let head: String = "HTTP/1.1 \(status)\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: \(data.count)\r\n"
            + "Cache-Control: no-store\r\nConnection: close\r\n\r\n"
        var out = Data(head.utf8)
        out.append(data)
        connection.send(content: out, completion: .contentProcessed { _ in connection.cancel() })
    }

    // MARK: Forms

    /// A form value as the phone's browser encoded it: "+" for a space and %XX for the rest.
    private static func formDecode(_ text: String) -> String {
        let spaced: String = text.replacingOccurrences(of: "+", with: " ")
        return spaced.removingPercentEncoding ?? spaced
    }

    private static func field(_ body: String, _ name: String) -> String {
        for pair in body.components(separatedBy: "&") where pair.substringBefore("=") == name {
            let value: String = pair.contains("=") ? pair.substringAfter("=") : ""
            return formDecode(value).trimmed
        }
        return ""
    }

    private static func parse(_ body: String) -> PhoneChange {
        var fields: [(String, String)] = []
        for pair in body.components(separatedBy: "&") {
            let name: String = formDecode(pair.substringBefore("="))
            let value: String = pair.contains("=") ? formDecode(pair.substringAfter("=")) : ""
            fields.append((name, value))
        }
        func values(_ name: String) -> [String] {
            fields.filter { $0.0 == name }.map { $0.1.trimmed }.filter { !$0.isEmpty }
        }
        let imported: String = values("import").first ?? ""
        return PhoneChange(addons: values("addon"), plugins: values("plugin"), collections: values("collection"), imported: imported)
    }

    // MARK: Pages

    private func keyPage(_ problem: String) -> String {
        let link: String = "<a href=\"https://\(escape(keyAddress))\" target=\"_blank\" rel=\"noreferrer\">\(escape(keyAddress))</a>"
        // A plain text field (typed on the phone for the TV) has no service to point to.
        let whereText: String = keyAddress.trimmed.isEmpty ? "" : escape(texts.keyWhere).replacingOccurrences(of: escape(keyAddress), with: link)
        return shell(#"""
        <p>\#(whereText)</p>
        <form method="post" action="/\#(token)">
        <label>\#(escape(texts.key))<input type="text" name="key" autocomplete="off" autocapitalize="off" autocorrect="off" spellcheck="false" required></label>
        <button class="send">\#(escape(texts.send))</button>
        </form>
        <p>\#(escape(problem))</p>
        """#)
    }

    private func rows(_ name: String, _ entries: [PhoneEntry]) -> String {
        entries.map { entry -> String in
            "<li><input type=\"hidden\" name=\"\(name)\" value=\"\(escape(entry.key))\"><span>\(escape(entry.name))</span>"
                + "<button type=\"button\" data-do=\"up\">▲</button><button type=\"button\" data-do=\"down\">▼</button>"
                + "<button type=\"button\" data-do=\"remove\">✕</button></li>"
        }.joined()
    }

    private func page() -> String {
        let addonRows: String = rows("addon", addons)
        let pluginRows: String = rows("plugin", plugins)
        let collectionRows: String = rows("collection", collections)
        return shell(#"""
        <form method="post" action="/\#(token)">
        <h2>\#(escape(texts.addons))</h2><ul id="addons">\#(addonRows)</ul>
        <div class="new"><input data-list="addons" data-name="addon" type="url" placeholder="\#(escape(texts.address))"><button type="button" class="add">\#(escape(texts.add))</button></div>
        <h2>\#(escape(texts.plugins))</h2><ul id="plugins">\#(pluginRows)</ul>
        <div class="new"><input data-list="plugins" data-name="plugin" type="text" placeholder="\#(escape(texts.address))"><button type="button" class="add">\#(escape(texts.add))</button></div>
        <h2>\#(escape(texts.collections))</h2><ul>\#(collectionRows)</ul>
        <label>\#(escape(texts.importLabel))<textarea name="import" rows="5"></textarea></label>
        <button class="send">\#(escape(texts.send))</button>
        </form>
        <script>
        document.addEventListener('click', function (e) {
          var what = e.target.dataset.do, li = e.target.closest('li');
          if (!what) return;
          if (what === 'remove') li.remove();
          if (what === 'up' && li.previousElementSibling) li.parentNode.insertBefore(li, li.previousElementSibling);
          if (what === 'down' && li.nextElementSibling) li.parentNode.insertBefore(li.nextElementSibling, li);
        });
        function addFrom(field) {
          var value = field.value.trim();
          if (!value) return;
          var li = document.createElement('li');
          li.innerHTML = '<input type="hidden"><span></span><button type="button" data-do="up">▲</button><button type="button" data-do="down">▼</button><button type="button" data-do="remove">✕</button>';
          li.querySelector('input').name = field.dataset.name;
          li.querySelector('input').value = value;
          li.querySelector('span').textContent = value;
          document.getElementById(field.dataset.list).appendChild(li);
          field.value = '';
        }
        document.querySelectorAll('.add').forEach(function (b) { b.onclick = function () { addFrom(b.previousElementSibling); }; });
        document.querySelector('form').onsubmit = function () { document.querySelectorAll('.new input').forEach(addFrom); };
        </script>
        """#)
    }

    private func shell(_ content: String) -> String {
        let title: String = escape(texts.title)
        return #"""
        <!DOCTYPE html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
        <title>\#(title)</title><style>
        body{background:#0f0f11;color:#fff;font:16px system-ui,sans-serif;margin:0 auto;padding:20px;max-width:560px}
        ul{list-style:none;padding:0}li{display:flex;gap:8px;align-items:center;background:#1c1c1f;border-radius:14px;padding:10px 12px;margin:8px 0}
        li span{flex:1;overflow-wrap:anywhere}button{background:#2c2c30;color:#fff;border:0;border-radius:10px;padding:9px 13px;font:inherit}
        input[type=url],input[type=text],textarea{box-sizing:border-box;background:#1c1c1f;color:#fff;border:1px solid #333;border-radius:12px;padding:11px;font:inherit;width:100%}
        .new{display:flex;gap:8px}label{display:block;margin-top:18px}a{color:#5fd4c4}.send{display:block;width:100%;margin-top:20px;background:#12a594;padding:14px;font-weight:600}
        </style></head><body><h1>\#(title)</h1>\#(content)</body></html>
        """#
    }

    private func escape(_ text: String) -> String {
        var out: String = text.replacingOccurrences(of: "&", with: "&amp;")
        out = out.replacingOccurrences(of: "<", with: "&lt;")
        out = out.replacingOccurrences(of: ">", with: "&gt;")
        return out.replacingOccurrences(of: "\"", with: "&quot;")
    }

    // MARK: Network

    private static let alphabet = "abcdefghijkmnpqrstuvwxyz23456789"
    private static let maxBody = 1_000_000
    // Room for 2,000 characters of any script once the phone has encoded them for the form.
    private static let maxKeyBody = 32_768
    private static let headLimit = 16_384

    /// The TV's IPv4 address on the home network: Ethernet or Wi-Fi first.
    static func localAddress() -> String? {
        var list: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&list) == 0, let start = list else { return nil }
        defer { freeifaddrs(list) }
        var found: [(rank: Int, order: Int, address: String)] = []
        var cursor: UnsafeMutablePointer<ifaddrs>? = start
        while let item = cursor {
            cursor = item.pointee.ifa_next
            let flags: UInt32 = item.pointee.ifa_flags
            if flags & UInt32(IFF_UP) == 0 || flags & UInt32(IFF_LOOPBACK) != 0 { continue }
            guard let socketAddress = item.pointee.ifa_addr, socketAddress.pointee.sa_family == UInt8(AF_INET) else { continue }
            var host = [CChar](repeating: 0, count: Int(NI_MAXHOST))
            let result: Int32 = getnameinfo(socketAddress, socklen_t(socketAddress.pointee.sa_len), &host, socklen_t(host.count),
                                            nil, 0, NI_NUMERICHOST)
            if result != 0 { continue }
            let address: String = host.withUnsafeBufferPointer { buffer -> String in
                guard let base = buffer.baseAddress else { return "" }
                return String(cString: base)
            }
            if !siteLocal(address) { continue }
            let name: String = String(cString: item.pointee.ifa_name)
            found.append((rank: name.hasPrefix("en") ? 0 : 1, order: found.count, address: address))
        }
        let sorted = found.sorted { a, b in a.rank != b.rank ? a.rank < b.rank : a.order < b.order }
        return sorted.first?.address
    }

    /// 10.x, 172.16–31.x and 192.168.x: addresses of a home network.
    private static func siteLocal(_ address: String) -> Bool {
        let parts: [Int] = address.components(separatedBy: ".").compactMap { Int($0) }
        guard parts.count == 4 else { return false }
        if parts[0] == 10 { return true }
        if parts[0] == 172 && (16...31).contains(parts[1]) { return true }
        return parts[0] == 192 && parts[1] == 168
    }
}
