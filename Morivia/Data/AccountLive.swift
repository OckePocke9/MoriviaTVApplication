import Foundation

/**
 * Hears straight away when the account changes elsewhere, such as on morivia.app or another TV, over
 * the account server's live channel. Each change only says that something changed: [changed] then
 * fetches it the normal way. Open only while the app is in front; it reconnects by itself.
 */
@MainActor
final class AccountLive {
    private let account: AccountStore
    /// This TV's id on the account, so a row it wrote itself (one that carries the writer) is not fetched back.
    private let ownClient: () -> String
    /// Something in the account changed, or the channel came back after a break; true when the row says another device
    /// wrote it, and what is known of the row ([OwnWrites.rowOf]).
    private let changed: (_ elsewhere: Bool, _ row: String?) -> Void
    private var job: Task<Void, Never>?
    private var socket: URLSessionWebSocketTask?
    private var ref = 0
    /// Whether the channel is open and listening.
    private(set) var listening = false

    init(account: AccountStore, ownClient: @escaping () -> String, changed: @escaping (Bool, String?) -> Void) {
        self.account = account
        self.ownClient = ownClient
        self.changed = changed
    }

    func start() {
        if job != nil { return }
        job = Task { @MainActor [weak self] in try? await self?.run() }
    }

    func stop() {
        job?.cancel()
        job = nil
        close()
        listening = false
    }

    private func run() async throws {
        var failures = 0
        var first = true
        while true {
            try Task.checkCancellation()
            // A guest, or nobody signed in: no channel at all, only a look on this TV now and then.
            guard let user = account.userId, let token = await account.token() else {
                try await pause(Self.signedOutWaitMs)
                continue
            }
            let line = Line()
            let opened = await connect(user, token, line)
            try Task.checkCancellation()
            // Back after a break: whatever changed meanwhile is fetched once.
            if opened && !first { changed(false, nil) }
            first = false
            // Refused, or no answer in time (395): given up now, or it could stand open for hours and hear nothing.
            if !opened { line.closed = true }
            // Keeps the channel alive and its sign-in fresh until it closes.
            var lastToken = token
            while !line.closed {
                try await pause(Self.heartbeatMs)
                if line.closed { break }
                send(["topic": "phoenix", "event": "heartbeat", "payload": JSONObject(), "ref": nextRef()])
                if let now = await account.token(), now != lastToken {
                    lastToken = now
                    send(["topic": topic(user), "event": "access_token", "payload": ["access_token": now], "ref": nextRef()])
                }
                if account.userId != user { break }
            }
            close()
            // Refused (the server's limit reached) or broken: the paced sync carries on as if there were no
            // channel, and the channel is tried again only minutes later, never in a tight loop (379).
            failures = listening ? 0 : failures + 1
            listening = false
            try await pause(Self.retryWait(failures, Double.random(in: 0..<1)))
        }
    }

    /// One opened channel: whether it was joined, and whether it has closed.
    @MainActor
    private final class Line {
        var joined: Bool?
        var closed = false
        let answered = SyncSignal()

        func answer(_ ok: Bool) {
            guard joined == nil else { return }
            joined = ok
            answered.send()
        }
    }

    private func close() {
        socket?.cancel(with: .normalClosure, reason: nil)
        socket = nil
    }

    private func nextRef() -> String {
        ref += 1
        return String(ref)
    }

    private func topic(_ user: String) -> String { "realtime:morivia-\(user)" }

    private func send(_ message: JSONObject) {
        socket?.send(.string(jsonString(message))) { _ in }
    }

    private func connect(_ user: String, _ token: String, _ line: Line) async -> Bool {
        let server = account.server
        var address = server.url
        if address.hasPrefix("https://") { address = "wss://" + address.dropFirst(8) } else if address.hasPrefix("http://") { address = "ws://" + address.dropFirst(7) }
        guard let url = URL(string: address + "/realtime/v1/websocket?apikey=" + server.key + "&vsn=1.0.0") else { return false }
        let task = URLSession.shared.webSocketTask(with: url)
        socket = task
        task.resume()
        let changes: [JSONObject] = Self.tables.map { ["event": "*", "schema": "public", "table": $0, "filter": "user_id=eq.\(user)"] }
        let config: JSONObject = ["broadcast": ["self": false], "presence": ["key": ""], "postgres_changes": changes]
        let join = nextRef()
        send(["topic": topic(user), "event": "phx_join", "payload": ["config": config, "access_token": token] as JSONObject,
              "ref": join, "join_ref": join])
        Task { @MainActor [weak self] in
            while let self, let message = try? await task.receive() {
                if case .string(let text) = message { self.heard(text, user, line, task) }
            }
            line.answer(false)
            line.closed = true
        }
        _ = await line.answered.wait(Self.joinWaitMs)
        if line.joined == nil { line.joined = false }
        return line.joined == true
    }

    private func heard(_ text: String, _ user: String, _ line: Line, _ task: URLSessionWebSocketTask) {
        guard let message = parseObject(text) else { return }
        switch message.str("event") {
        case "phx_reply":
            guard message.str("topic") == topic(user), line.joined == nil else { return }
            let ok = message.obj("payload")?.str("status") == "ok"
            listening = ok
            line.answer(ok)
            if !ok { task.cancel(with: .normalClosure, reason: nil) }
        case "postgres_changes":
            AccountChanges.happened()
            let data = message.obj("payload")?.obj("data")
            let record = data?.obj("record")
            let writer = record?.str("origin_client_id") ?? ""
            if !writer.isEmpty && writer == ownClient() { return }
            changed(!writer.isEmpty, OwnWrites.rowOf(data?.str("table") ?? "", record))
        case "phx_error", "phx_close":
            task.cancel(with: .normalClosure, reason: nil)
        default: break
        }
    }

    /// The account's tables the app keeps in step with; all of them carry the owner's user_id.
    static let tables = ["account_data", "account_keys", "profiles", "addons", "library", "profile_settings", "profile_data"]
    private static let heartbeatMs: Int64 = 25_000
    private static let joinWaitMs: Int64 = 10_000
    private static let signedOutWaitMs: Int64 = 30_000
    // After a channel that worked broke: about a minute. After a refusal: two minutes, doubling to half an hour.
    nonisolated static let brokeWaitMs: Int64 = 60_000
    nonisolated static let refusedWaitMs: Int64 = 2 * 60_000
    nonisolated static let maxWaitMs: Int64 = 30 * 60_000

    /// The wait before trying again after [failures] tries in a row that did not open, give or take a quarter.
    nonisolated static func retryWait(_ failures: Int, _ random: Double) -> Int64 {
        let base = failures <= 0 ? brokeWaitMs : min(refusedWaitMs << Int64(min(failures - 1, 8)), maxWaitMs)
        return Int64(Double(base) * (0.75 + random * 0.5))
    }
}
