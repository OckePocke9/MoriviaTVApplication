import Foundation
import Observation

/// Someone in the party.
struct PartyMember: Identifiable, Equatable {
    let id: String
    let name: String
    let host: Bool
}

/// A line said in the party. [mine] when this TV said it.
struct PartyMessage: Identifiable, Equatable {
    let id: Int64
    let name: String
    let text: String
    let mine: Bool
}

/// What the party is watching. [name] is what the TV shows, [heading] the title alone, and [hint]
/// names the sharer's source so others can pick the same one.
struct PartyTitle: Equatable {
    let type: String
    let titleId: String
    let videoId: String
    let name: String
    var hint: String?
    var heading: String
    var season: Int? = nil
    var episode: Int? = nil
    var episodeTitle: String? = nil
    var poster: String? = nil
    var background: String? = nil
    var logo: String? = nil

    init(type: String, titleId: String, videoId: String, name: String, hint: String?, heading: String? = nil,
         season: Int? = nil, episode: Int? = nil, episodeTitle: String? = nil,
         poster: String? = nil, background: String? = nil, logo: String? = nil) {
        self.type = type
        self.titleId = titleId
        self.videoId = videoId
        self.name = name
        self.hint = hint
        self.heading = heading ?? name
        self.season = season
        self.episode = episode
        self.episodeTitle = episodeTitle
        self.poster = poster
        self.background = background
        self.logo = logo
    }

    /// How the server tells whether two TVs are on the same film or episode.
    var key: String {
        let s: String = season.map { String($0) } ?? ""
        let e: String = episode.map { String($0) } ?? ""
        return [type.lowercased(), titleId, s, e].joined(separator: "|")
    }
}

/// Where someone in control was: [positionMs] was true at server time [at].
struct PartySync: Equatable {
    let videoId: String
    let playing: Bool
    let positionMs: Int64
    let at: Int64
    let rate: Float
    let seq: Int64
}

/// Why the party could not be reached, or ended.
enum PartyProblem: Equatable {
    case notFound, full, ended, removed, busy, unavailable, badCode, network
}

/// Watching together through the account server's watch party functions. The TV asks for the
/// party's state every few seconds and sends its own plays, pauses and seeks when it leads.
@MainActor @Observable
final class WatchParty {
    static let codeLength = 6
    /// The most people in one party, this TV included.
    static let maxMembers = 6
    private static let keepMessages = 50
    private static let alphabet: Set<Character> = Set("ABCDEFGHJKLMNPQRSTUVWXYZ0123456789")
    private static let pollMs: Int64 = 3_000
    private static let pressWaitMs: Int64 = 800
    private static let resendMs: Int64 = 6_000
    private static let driftMs: Int64 = 2_500

    @ObservationIgnored private let prefs = Prefs.named("morivia_party")
    @ObservationIgnored private let account: AccountStore

    /// False once the server says watch party is switched off.
    private(set) var enabled = true
    var available: Bool { account.signedIn && enabled }

    private(set) var code: String?
    private(set) var connected = false
    private(set) var busy = false
    private(set) var isHost = false

    /// Whether the server lets everyone play, pause and seek for the party, not only the host.
    private(set) var everyone = false

    /// The host's source is named to the others, so they can use the same one.
    private(set) var shareStream: Bool
    private(set) var members: [PartyMember] = []
    private(set) var title: PartyTitle?

    /// The newest position from someone else who is in control.
    private(set) var latest: PartySync?

    /// True while this TV's own plays, pauses and seeks lead the party.
    private(set) var driving = false

    private(set) var myId = ""

    /// Something to tell the viewer, once.
    var problem: PartyProblem?

    /// What has been said in the party, oldest first. Empty while the server has no chat.
    private(set) var messages: [PartyMessage] = []

    /// False when the server answers that it has no chat yet, so nothing is asked again.
    private(set) var chat = true

    /// A title the party moved to that has not been answered yet.
    var invitation: PartyTitle?

    var canControl: Bool { isHost || everyone }

    @ObservationIgnored private var partyId: String?
    @ObservationIgnored private var poll: Task<Void, Never>?
    @ObservationIgnored private var publishing: Task<Void, Never>?
    @ObservationIgnored private var starting: Task<Void, Never>?

    /// Server's clock minus this TV's.
    @ObservationIgnored private var offset: Int64 = 0

    /// The newest playback known, whoever sent it.
    @ObservationIgnored private var seq: Int64 = 0
    @ObservationIgnored private var seqSender = ""
    @ObservationIgnored private var sent: PartySync?

    @ObservationIgnored private lazy var deviceId: String = {
        if let saved = prefs.string("device") { return saved }
        let made: String = UUID().uuidString.lowercased()
        prefs.put("device", made)
        return made
    }()

    init(account: AccountStore) {
        self.account = account
        self.shareStream = Prefs.named("morivia_party").bool("share_stream", false)
    }

    private func serverNow() -> Int64 { nowMs() + offset }

    /// The source the party shares for [videoId], when it shares one.
    func sharedHint(videoId: String) -> String? {
        guard let t = title, t.videoId == videoId else { return nil }
        return t.hint
    }

    /// Asks whether the server has watch party switched on.
    func refresh() async {
        guard account.signedIn else { return }
        if let answer = try? await account.userRpc("watch_party_enabled") {
            enabled = answer.trimmed != "false"
        }
    }

    func create(name: String, color: String, first: PartyTitle, playing: Bool, positionMs: Int64, rate: Float) {
        leave()
        starting = Task { [weak self] in
            guard let self else { return }
            await self.begin {
                var body: JSONObject = self.identity(name, color)
                body["p_media"] = self.media(first)
                body["p_playback"] = self.playback(1, playing, positionMs, rate, first)
                let answer: JSONObject = try await self.withProfile("watch_party_create", body)
                if self.adopt(answer) {
                    self.title = first
                    self.invitation = nil
                    self.latest = nil
                    self.driving = true
                    self.seq = 1
                    self.seqSender = self.myId
                    self.sent = PartySync(videoId: first.videoId, playing: playing, positionMs: positionMs,
                                          at: self.serverNow(), rate: rate, seq: 1)
                    self.startPolling()
                }
            }
        }
    }

    /// False when [typed] is not a party code.
    @discardableResult
    func join(_ typed: String, name: String, color: String) -> Bool {
        let clean: String = String(typed.uppercased().filter { WatchParty.alphabet.contains($0) })
        guard clean.count == WatchParty.codeLength else { return false }
        leave()
        starting = Task { [weak self] in
            guard let self else { return }
            await self.begin {
                var body: JSONObject = self.identity(name, color)
                body["p_code"] = clean
                let answer: JSONObject = try await self.withProfile("watch_party_join", body)
                guard self.adopt(answer) else { return }
                // A party holds at most six people: the seventh leaves again straight away.
                if self.members.count > WatchParty.maxMembers {
                    self.starting = nil
                    self.send("watch_party_leave")
                    self.reset()
                    self.problem = .full
                } else {
                    self.startPolling()
                }
            }
        }
        return true
    }

    private func begin(_ block: () async throws -> Void) async {
        busy = true
        problem = nil
        defer { busy = false }
        do {
            await syncClock()
            try await block()
        } catch {
            if Task.isCancelled { return }
            problem = .network
        }
    }

    func leave() {
        send("watch_party_leave")
        reset()
    }

    /// The host ends the party for everyone.
    func endForAll() {
        send(isHost ? "watch_party_end" : "watch_party_leave")
        reset()
    }

    private func send(_ name: String) {
        guard let id = partyId else { return }
        let body: JSONObject = ["p_party_id": id, "p_device_id": deviceId]
        let account: AccountStore = self.account
        Task { _ = try? await account.userRpc(name, body) }
    }

    /// Says something to the party; it shows for everyone at their next look.
    func say(_ text: String) {
        guard let id = partyId else { return }
        let said: String = String(text.trimmed.prefix(200))
        guard !said.isEmpty else { return }
        let body: JSONObject = ["p_party_id": id, "p_device_id": deviceId, "p_text": said]
        Task { [weak self] in
            guard let self else { return }
            do {
                _ = try await self.account.userRpc("watch_party_say", body)
                await self.readMessages(id)
            } catch {
                if WatchParty.noChat(error) { self.chat = false }
            }
        }
    }

    private static func noChat(_ e: Error) -> Bool { (e as? AccountError)?.code == 404 }

    private func readMessages(_ id: String) async {
        let after: Int64 = messages.last?.id ?? 0
        let body: JSONObject = ["p_party_id": id, "p_device_id": deviceId, "p_after": after]
        let answer: JSONObject
        do {
            let text: String = try await account.userRpc("watch_party_messages", body)
            guard let parsed = parseObject(text) else { return }
            answer = parsed
        } catch {
            // A server without the chat answers that the function does not exist.
            if WatchParty.noChat(error) { chat = false }
            return
        }
        guard let list = answer.arr("messages") else { return }
        if list.isEmpty || partyId != id { return }
        let me: String = myId
        let fresh: [PartyMessage] = list.compactMap { $0 as? JSONObject }.map { o in
            PartyMessage(id: o.long("id") ?? 0, name: o.str("name"), text: o.str("text"), mine: o.str("member_id") == me)
        }
        guard !fresh.isEmpty else { return }
        // Saying something and the regular look can both answer at once; each line is kept once, in order.
        let merged: [PartyMessage] = (messages + fresh).distinct { $0.id }.sorted { $0.id < $1.id }
        messages = Array(merged.suffix(WatchParty.keepMessages))
    }

    private func reset() {
        starting?.cancel()
        poll?.cancel()
        publishing?.cancel()
        starting = nil
        poll = nil
        publishing = nil
        partyId = nil
        code = nil
        connected = false
        busy = false
        isHost = false
        everyone = false
        members = []
        messages = []
        title = nil
        latest = nil
        invitation = nil
        driving = false
        myId = ""
        seq = 0
        seqSender = ""
        sent = nil
    }

    func changeShareStream(_ value: Bool) {
        shareStream = value
        prefs.put("share_stream", value)
    }

    /// The host moves the party to a title; this TV then leads.
    func share(_ next: PartyTitle, playing: Bool, positionMs: Int64, rate: Float) {
        guard isHost else { return }
        title = next
        invitation = nil
        driving = true
        publish(next, playing, positionMs, rate, wait: 0, withMedia: true)
    }

    /// Sends where this TV is, when it is the one leading. [action] marks a press, which is sent
    /// soon; otherwise only a TV that has fallen out of step with what it last sent says so.
    func sync(videoId: String, playing: Bool, positionMs: Int64, rate: Float, action: Bool) {
        guard let now = title, now.videoId == videoId else { return }
        guard canControl, partyId != nil else { return }
        if action { driving = true }
        guard driving else { return }
        if !action {
            guard let last = sent else { return }
            if serverNow() - last.at < WatchParty.resendMs { return }
            let gap: Int64 = abs(position(last) - positionMs)
            if last.playing == playing && gap < WatchParty.driftMs { return }
        }
        publish(now, playing, positionMs, rate, wait: action ? WatchParty.pressWaitMs : 0, withMedia: false)
    }

    private func publish(_ what: PartyTitle, _ playing: Bool, _ positionMs: Int64, _ rate: Float, wait: Int64, withMedia: Bool) {
        guard let id = partyId else { return }
        seq += 1
        let number: Int64 = seq
        seqSender = myId
        sent = PartySync(videoId: what.videoId, playing: playing, positionMs: positionMs, at: serverNow(), rate: rate, seq: number)
        latest = nil
        var body: JSONObject = [
            "p_party_id": id,
            "p_device_id": deviceId,
            "p_playback": playback(number, playing, positionMs, rate, what)
        ]
        if withMedia { body["p_media"] = media(what) }
        // A run of skips becomes one update.
        publishing?.cancel()
        publishing = Task { [weak self] in
            if wait > 0 {
                try? await Task.sleep(for: .milliseconds(wait))
                if Task.isCancelled { return }
            }
            guard let self else { return }
            do {
                _ = try await self.account.userRpc("watch_party_update", body)
            } catch {
                if !Task.isCancelled { self.connected = false }
            }
        }
    }

    /// Where the one leading should be by now, or nil.
    func expected(_ videoId: String) -> Int64? {
        guard let s = latest, s.videoId == videoId else { return nil }
        return position(s)
    }

    private func position(_ s: PartySync) -> Int64 {
        guard s.playing else { return s.positionMs }
        let passed: Int64 = max(0, serverNow() - s.at)
        return s.positionMs + Int64(Double(passed) * Double(s.rate))
    }

    private func startPolling() {
        poll?.cancel()
        poll = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(for: .milliseconds(WatchParty.pollMs))
                if Task.isCancelled { return }
                guard let self, let id = self.partyId else { return }
                do {
                    let body: JSONObject = ["p_party_id": id, "p_device_id": self.deviceId]
                    let text: String = try await self.account.userRpc("watch_party_heartbeat", body)
                    guard let answer = parseObject(text) else { throw AccountError(message: "bad_response") }
                    if self.partyId == id { _ = self.adopt(answer) }
                    if self.partyId == id && self.chat { await self.readMessages(id) }
                } catch {
                    if Task.isCancelled { return }
                    self.connected = false
                }
            }
        }
    }

    /// Takes the server's picture of the party. False when it answered with a problem instead.
    private func adopt(_ answer: JSONObject) -> Bool {
        if let error = answer.text("error") {
            refused(error)
            return false
        }
        guard let party = answer.obj("party") else { return false }
        let me: String = answer.text("member_id") ?? myId
        let host: String? = party.text("host_member_id")
        let isNew: Bool = partyId == nil
        partyId = party.text("id") ?? partyId
        code = party.text("code") ?? code
        myId = me
        isHost = me == host
        let hostOnly: Bool = party.isNull("host_only") ? true : party.bool("host_only")
        everyone = !hostOnly
        connected = true
        let list: [JSONObject] = answer.objects("members")
        if !list.isEmpty {
            let people: [PartyMember] = list.map { o in
                let id: String = o.str("id")
                let shown: String = String(o.str("display_name").prefix(40))
                let name: String = shown.trimmed.isEmpty ? "TV" : shown
                return PartyMember(id: id, name: name, host: id == host)
            }
            members = people.sorted { a, b in
                if a.host != b.host { return a.host }
                return a.name < b.name
            }
        }

        let shared: PartyTitle? = party.obj("media").flatMap { titleFrom($0) }
        // The host names the title, so the host's own is never replaced by what the server echoes.
        if let shared, shared.key != title?.key, isNew || !isHost {
            title = shared
            driving = false
            latest = nil
            invitation = shared
        } else if let shared, !isHost, shared.key == title?.key, var mine = title {
            mine.hint = shared.hint ?? mine.hint
            title = mine
        }

        guard let state = party.obj("playback") else { return true }
        let number: Int64 = state.long("seq") ?? 0
        let sender: String = state.text("member_id") ?? ""
        let newer: Bool = number > seq || (number == seq && sender > seqSender)
        guard newer else { return true }
        seq = number
        seqSender = sender
        guard let on = title else { return true }
        let about: String? = state.text("media_key")
        if sender == myId { return true }
        if let about, about != on.key { return true }
        driving = false
        sent = nil
        let rawRate: Double = state.double("rate") ?? 1.0
        let rate: Float = Float(min(4, max(0.25, rawRate)))
        latest = PartySync(videoId: on.videoId, playing: !state.bool("paused"), positionMs: state.long("position_ms") ?? 0,
                           at: state.long("at") ?? 0, rate: rate, seq: number)
        return true
    }

    private func refused(_ error: String) {
        let found: PartyProblem
        switch error {
        case "party_not_found": found = .notFound
        case "party_full": found = .full
        case "party_ended", "ended": found = .ended
        case "removed", "not_member": found = .removed
        case "rate_limited": found = .busy
        case "unavailable": found = .unavailable
        case "invalid_code": found = .badCode
        default: found = .network
        }
        if found == .unavailable { enabled = false }
        // Being busy passes; everything else means this TV is not in the party.
        if found != .busy && found != .network { reset() }
        problem = found
    }

    private func syncClock() async {
        var best: Int64 = Int64.max
        for _ in 0..<3 {
            let before: Int64 = nowMs()
            guard let text = try? await account.userRpc("watch_party_clock"),
                  let server = Double(text.trimmed) else { return }
            let trip: Int64 = nowMs() - before
            // The quickest answer says the most about the server's clock.
            if trip < best {
                best = trip
                offset = Int64(server + Double(trip) / 2.0) - nowMs()
            }
        }
    }

    /// Servers with numbered profiles want to know which one; older ones reject the extra value.
    private func withProfile(_ name: String, _ body: JSONObject) async throws -> JSONObject {
        var numbered: JSONObject = body
        numbered["p_profile_index"] = 1
        let text: String
        do {
            text = try await account.userRpc(name, numbered)
        } catch let e as AccountError {
            if e.code != 404 { throw e }
            text = try await account.userRpc(name, body)
        }
        guard let answer = parseObject(text) else { throw AccountError(message: "bad_response") }
        return answer
    }

    private func identity(_ name: String, _ color: String) -> JSONObject {
        let shown: String = String(name.trimmed.prefix(40))
        return [
            "p_device_id": deviceId,
            "p_display_name": shown.trimmed.isEmpty ? "Morivia" : shown,
            "p_avatar_color": color,
            // Profiles here have no picture, but the server expects the value to be named.
            "p_avatar_url": NSNull()
        ]
    }

    private func playback(_ number: Int64, _ playing: Bool, _ positionMs: Int64, _ rate: Float, _ what: PartyTitle) -> JSONObject {
        let member: Any = myId.trimmed.isEmpty ? NSNull() : myId
        let clamped: Double = Double(min(4, max(0.25, rate)))
        return [
            "seq": number,
            "member_id": member,
            "paused": !playing,
            "position_ms": max(0, positionMs),
            "rate": clamped,
            "at": serverNow(),
            "media_key": what.key,
            "waiting": false
        ]
    }

    private func media(_ t: PartyTitle) -> JSONObject {
        var json: JSONObject = [
            "type": t.type,
            "meta_type": t.type,
            "meta_id": t.titleId,
            "video_id": t.videoId,
            "title": t.heading
        ]
        if let v = t.season { json["season"] = v }
        if let v = t.episode { json["episode"] = v }
        if let v = t.episodeTitle { json["episode_title"] = v }
        if let v = t.poster { json["poster"] = v }
        if let v = t.background { json["background"] = v }
        if let v = t.logo { json["logo"] = v }
        if let hint = t.hint {
            let field: String = WatchParty.isHash(hint) ? "info_hash" : "name"
            json["source"] = [field: hint] as JSONObject
        }
        return json
    }

    private func titleFrom(_ o: JSONObject) -> PartyTitle? {
        guard let id = o.text("meta_id") else { return nil }
        let heading: String = String((o.text("title") ?? "").prefix(120))
        let season: Int? = o.isNull("season") ? nil : (o.int("season") ?? 0)
        let episode: Int? = o.isNull("episode") ? nil : (o.int("episode") ?? 0)
        let source: JSONObject? = o.obj("source")
        let hash: String? = source?.text("info_hash")?.lowercased()
        let hint: String? = hash ?? source?.text("name")
        let type: String = o.text("meta_type") ?? o.text("type") ?? "movie"
        let fallbackVideo: String
        if let season, let episode { fallbackVideo = "\(id):\(season):\(episode)" } else { fallbackVideo = id }
        let videoId: String = o.text("video_id") ?? fallbackVideo
        return PartyTitle(type: type, titleId: id, videoId: videoId,
                          name: WatchParty.displayName(heading, season, episode), hint: hint, heading: heading,
                          season: season, episode: episode, episodeTitle: o.text("episode_title"),
                          poster: o.text("poster"), background: o.text("background"), logo: o.text("logo"))
    }

    private static func isHash(_ text: String) -> Bool {
        let digits: Set<Character> = Set("0123456789abcdef")
        return text.count == 40 && text.allSatisfy { digits.contains($0) }
    }

    nonisolated static func displayName(_ title: String, _ season: Int?, _ episode: Int?) -> String {
        guard let season, let episode else { return title }
        return title + " · S\(season) E\(episode)"
    }

    /// Names a source without its address, which may hold private keys.
    nonisolated static func hintFor(_ stream: Stream) -> String? {
        if let hash = stream.infoHash { return hash.lowercased() }
        var parts: [String] = [stream.name]
        if !stream.description.trimmed.isEmpty { parts.append(stream.description) }
        let joined: String = String(parts.joined(separator: "|").prefix(200))
        return joined.trimmed.isEmpty ? nil : joined
    }
}
