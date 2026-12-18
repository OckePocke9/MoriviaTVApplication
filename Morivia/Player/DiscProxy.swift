import Foundation
import Network

/**
 * Plays one file from inside a disc image on a web server. The image is never downloaded: a small web server on the
 * Apple TV (reachable only from the Apple TV itself) answers the player's requests for the file with the matching
 * bytes of the image, read from the server as they are needed. The port of Android's `DiscProxy`.
 */
final class DiscProxy: @unchecked Sendable {
    let file: DiscFile
    /// The address the player opens; set once the server listens.
    private(set) var address = ""

    private let url: String
    private let headers: [String: String]
    private let listener: NWListener
    private let queue = DispatchQueue(label: "morivia-disc")
    private let lock = NSLock()
    private var closedFlag = false
    private var connections: [NWConnection] = []
    private var waiting: CheckedContinuation<UInt16, Error>?

    private var closed: Bool {
        lock.lock()
        defer { lock.unlock() }
        return closedFlag
    }

    private init(url: String, headers: [String: String], file: DiscFile) throws {
        self.url = url
        self.headers = headers
        self.file = file
        let parameters = NWParameters.tcp
        // Only the Apple TV itself can reach it.
        parameters.requiredInterfaceType = .loopback
        parameters.allowLocalEndpointReuse = true
        listener = try NWListener(using: parameters, on: .any)
    }

    /// Starts listening and sets [address].
    private func start() async throws {
        listener.newConnectionHandler = { [weak self] connection in
            guard let self, !self.closed else {
                connection.cancel()
                return
            }
            self.connections.append(connection)
            connection.start(queue: self.queue)
            Task { await self.answer(connection) }
        }
        listener.stateUpdateHandler = { [weak self] state in
            guard let self else { return }
            switch state {
            case .ready:
                let port: UInt16 = self.listener.port?.rawValue ?? 0
                self.finishWaiting(.success(port))
            case .failed(let error):
                self.finishWaiting(.failure(error))
            case .cancelled:
                self.finishWaiting(.failure(DiscImageError.closed))
            default:
                break
            }
        }
        let port: UInt16 = try await withCheckedThrowingContinuation { (done: CheckedContinuation<UInt16, Error>) in
            queue.async {
                self.waiting = done
                self.listener.start(queue: self.queue)
            }
        }
        let name: String = (file.path as NSString).lastPathComponent
        let encoded: String = name.addingPercentEncoding(withAllowedCharacters: .urlPathAllowed) ?? name
        address = "http://127.0.0.1:\(port)/\(encoded)"
    }

    /// Runs on [queue], where the listener reports its state.
    private func finishWaiting(_ result: Result<UInt16, Error>) {
        guard let done = waiting else { return }
        waiting = nil
        done.resume(with: result)
    }

    func close() {
        lock.lock()
        closedFlag = true
        lock.unlock()
        queue.async {
            self.listener.cancel()
            self.connections.forEach { $0.cancel() }
            self.connections = []
        }
    }

    // MARK: Answering the player

    private func answer(_ connection: NWConnection) async {
        defer { connection.cancel() }
        guard let head = try? await receiveHead(connection) else { return }
        let lines: [String] = head.components(separatedBy: "\r\n")
        guard let first = lines.first, !first.isEmpty else { return }
        var range: String?
        for line in lines.dropFirst() where line.lowercased().hasPrefix("range:") {
            range = line.substringAfter(":").trimmed
        }
        let isHead: Bool = first.hasPrefix("HEAD")
        let size: Int64 = file.size
        let (from, to) = Self.span(range, size: size)
        if from >= size || from > to {
            let refusal: String = "HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */\(size)\r\nContent-Length: 0\r\n\r\n"
            try? await send(connection, Data(refusal.utf8))
            return
        }
        let partial: Bool = range != nil
        var reply: String = partial ? "HTTP/1.1 206 Partial Content\r\n" : "HTTP/1.1 200 OK\r\n"
        reply += "Content-Type: video/mp2t\r\n"
        reply += "Accept-Ranges: bytes\r\n"
        reply += "Content-Length: \(to - from + 1)\r\n"
        if partial { reply += "Content-Range: bytes \(from)-\(to)/\(size)\r\n" }
        reply += "Connection: close\r\n\r\n"
        do {
            try await send(connection, Data(reply.utf8))
            if !isHead { try await copy(from, to, connection) }
        } catch {
            return
        }
    }

    /// The bytes a Range header asks for, as first and last position in the file.
    private static func span(_ range: String?, size: Int64) -> (Int64, Int64) {
        guard let range else { return (0, size - 1) }
        let spec: String = range.removingPrefix("bytes=")
        let parts: [String] = spec.components(separatedBy: "-")
        let a: Int64? = parts.first.flatMap { Int64($0.trimmed) }
        let b: Int64? = parts.count > 1 ? Int64(parts[1].trimmed) : nil
        if a == nil, let b { return (max(0, size - b), size - 1) }
        let last: Int64 = min(b ?? (size - 1), size - 1)
        return (a ?? 0, last)
    }

    /// Sends bytes [from]..[to] of the file, run by run, each read from the image a piece at a time.
    private func copy(_ from: Int64, _ to: Int64, _ connection: NWConnection) async throws {
        var fileAt: Int64 = 0
        for run in file.extents {
            if closed { return }
            let runEnd: Int64 = fileAt + run.length - 1
            if runEnd >= from && fileAt <= to {
                var start: Int64 = run.offset + (max(from, fileAt) - fileAt)
                let end: Int64 = run.offset + (min(to, runEnd) - fileAt)
                while start <= end {
                    if closed { return }
                    let last: Int64 = min(end, start + Self.piece - 1)
                    let data: Data = try await Self.fetch(url, headers: headers, from: start, to: last)
                    try await send(connection, data)
                    start = last + 1
                }
            }
            if fileAt > to { return }
            fileAt += run.length
        }
    }

    private func send(_ connection: NWConnection, _ data: Data) async throws {
        try await withCheckedThrowingContinuation { (done: CheckedContinuation<Void, Error>) in
            connection.send(content: data, completion: .contentProcessed { error in
                if let error {
                    done.resume(throwing: error)
                } else {
                    done.resume()
                }
            })
        }
    }

    /// The player's request, up to the empty line after its headers.
    private func receiveHead(_ connection: NWConnection) async throws -> String {
        var buffer = Data()
        let end = Data("\r\n\r\n".utf8)
        while buffer.count < 16_384 {
            let piece: Data? = try await withCheckedThrowingContinuation { (done: CheckedContinuation<Data?, Error>) in
                connection.receive(minimumIncompleteLength: 1, maximumLength: 8192) { data, _, complete, error in
                    if let error {
                        done.resume(throwing: error)
                    } else if let data, !data.isEmpty {
                        done.resume(returning: data)
                    } else {
                        done.resume(returning: complete ? nil : Data())
                    }
                }
            }
            guard let piece else { break }
            buffer.append(piece)
            if buffer.range(of: end) != nil { break }
        }
        return String(decoding: buffer, as: UTF8.self)
    }

    // MARK: Reading the image

    /// The image's server only, without caching: the bytes pass straight through.
    private static let session: URLSession = {
        let config = URLSessionConfiguration.ephemeral
        config.timeoutIntervalForRequest = 30
        config.timeoutIntervalForResource = 300
        config.requestCachePolicy = .reloadIgnoringLocalCacheData
        config.urlCache = nil
        config.httpAdditionalHeaders = ["User-Agent": MoriviaHttp.userAgent]
        return URLSession(configuration: config)
    }()

    /// Bytes [from]..[to] of the image, with one request; the server must answer with that part.
    private static func fetch(_ url: String, headers: [String: String], from: Int64, to: Int64) async throws -> Data {
        guard let address = URL(string: url) else { throw DiscImageError.broken }
        var request = URLRequest(url: address)
        for (name, value) in headers { request.setValue(value, forHTTPHeaderField: name) }
        request.setValue("bytes=\(from)-\(to)", forHTTPHeaderField: "Range")
        let (data, response) = try await session.data(for: request)
        let code: Int = (response as? HTTPURLResponse)?.statusCode ?? 0
        if code != 206 { throw DiscImageError.range(code) }
        return data
    }

    /// Reads the image's file list and starts serving its film, or returns nil when no film is found.
    static func open(_ url: String, headers: [String: String]) async throws -> DiscProxy? {
        let pieces = PieceCache(url: url, headers: headers)
        // Small reads are served from 64 KB pieces, so reading the file list takes a few dozen requests.
        let reader = UdfReader { offset, length in try await pieces.read(offset, length) }
        let files: [DiscFile] = try await reader.files()
        guard let film = UdfReader.mainTitle(files) else { return nil }
        let proxy = try DiscProxy(url: url, headers: headers, file: film)
        try await proxy.start()
        return proxy
    }

    /// How much of the image one request reads while the film plays.
    private static let piece: Int64 = 4 * 1024 * 1024
    fileprivate static let chunk: Int64 = 64 * 1024

    /// The image's first reads, kept in 64 KB pieces while the file list is read.
    private final class PieceCache {
        let url: String
        let headers: [String: String]
        var chunks: [Int64: [UInt8]] = [:]

        init(url: String, headers: [String: String]) {
            self.url = url
            self.headers = headers
        }

        func chunk(_ index: Int64) async throws -> [UInt8] {
            if let kept = chunks[index] { return kept }
            let start: Int64 = index * DiscProxy.chunk
            let data: Data = try await DiscProxy.fetch(url, headers: headers, from: start, to: start + DiscProxy.chunk - 1)
            let bytes: [UInt8] = [UInt8](data)
            chunks[index] = bytes
            return bytes
        }

        /// Exactly [length] bytes at [offset]; past the end of the image the rest stays zero.
        func read(_ offset: Int64, _ length: Int) async throws -> [UInt8] {
            var out: [UInt8] = [UInt8](repeating: 0, count: max(0, length))
            var done = 0
            while done < length {
                let at: Int64 = offset + Int64(done)
                let piece: [UInt8] = try await chunk(at / DiscProxy.chunk)
                let inside: Int = Int(at % DiscProxy.chunk)
                let n: Int = min(length - done, piece.count - inside)
                if n <= 0 { break }
                for i in 0..<n { out[done + i] = piece[inside + i] }
                done += n
            }
            return out
        }
    }
}
