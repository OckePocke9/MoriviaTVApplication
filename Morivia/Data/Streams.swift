import Foundation
import Observation

/// One add-on's answer in the source list.
struct AddonStreams: Equatable {
    let addon: String
    var streams: [Stream]
    var loading: Bool
    var failed: Bool
}

/// The title (and episode) whose sources are being looked for.
struct StreamRequest: Equatable {
    let meta: MetaDetail
    let video: Video?
    var type: String { meta.type }
    var videoId: String { video?.id ?? meta.id }
}

/// What the player is playing: the source, the names shown, the title and episode, and where to start.
struct PlayRequest: Equatable {
    let stream: Stream
    let title: String
    let subtitle: String?
    var meta: MetaDetail? = nil
    var video: Video? = nil
    var startMs: Int64 = 0
    /// Which engine plays it: nil follows the profile's player choice.
    var engine: EngineKind? = nil
    /// Started by Morivia rather than picked by the viewer, so another source may be tried if it fails.
    var auto: Bool = false

    /// The episode after this one, in season order; specials are left out.
    var nextVideo: Video? { video.flatMap { meta?.videoAfter($0) } }
}

/// Peer-to-peer playback of torrent sources. The Apple TV app has no
/// torrent engine, so a torrent plays only through a debrid account, and the P2P setting changes nothing yet.
enum PeerToPeer {
    /// True once the app has a torrent engine that can play a torrent source.
    static let available = false
}

extension AppModel {
    /// Torrent sources are listed when a debrid account turns them into links, or, without one, when P2P is on and
    /// can play them.
    var torrentSources: Bool { debrid.resolving || (settings.p2pAllowed && PeerToPeer.available) }

    /// A source this Apple TV can offer: what the debrid account holds, or, with no debrid account and P2P on, any
    /// torrent. P2P is off unless the viewer turned it on after reading the notice.
    func offers(_ stream: Stream) -> Bool {
        if debrid.offers(stream) { return true }
        guard stream.isTorrent, !stream.markedUncached, !debrid.resolving else { return false }
        return settings.p2pAllowed && PeerToPeer.available
    }
}

/// The source list: asks every add-on with streams at the same time and shows answers as they arrive. The port of
/// `StreamModel`: the viewer's media servers first, then the add-ons, then the plugin providers.
@MainActor @Observable
final class StreamModel {
    private(set) var request: StreamRequest?
    private(set) var answers: [AddonStreams] = []
    /// The source the player last had, so coming back to the list stands on it and not at the top.
    var played: Stream?
    /// True once the automatic start was tried (or skipped) for this request, so coming back shows the list.
    var autoplayHandled = false
    /// The list was opened by Up next: the same release group then starts by itself.
    var fromUpNext = false
    /// Opened by a watch party's Watch: the list is never shown, and leaving the player leaves this page too.
    var partyOnly = false
    /// Told of each add-on's answer as it comes, also one asked for ahead of time: the debrid services are asked then
    /// which torrents they hold, so the list has nothing left to wait for when it opens.
    @ObservationIgnored var found: (([Stream]) async -> Void)?
    /// Sources that autoplay has already tried for this request.
    @ObservationIgnored var tried: Set<String> = []

    var loading: Bool { answers.contains { $0.loading } }

    @ObservationIgnored private let addons: AddonStore
    @ObservationIgnored private let media: MediaStore
    @ObservationIgnored private let plugins: PluginStore
    @ObservationIgnored private var tasks: [Task<Void, Never>] = []
    /// Answers asked for ahead of time (what Play would open on a title's page), with when they were asked.
    @ObservationIgnored private var ahead: (videoId: String, at: Date, answers: [String: Task<[Stream], Never>])?
    /// Those of them that have come through, by add-on.
    @ObservationIgnored private var aheadHere: [String: [Stream]] = [:]
    /// How long sources asked for ahead of time are used before they are asked for again.
    private static let aheadFresh: TimeInterval = 10 * 60

    init(addons: AddonStore, media: MediaStore, plugins: PluginStore) {
        self.addons = addons
        self.media = media
        self.plugins = plugins
    }

    /// The viewer's own servers are asked first, then the add-ons, then the plugin providers.
    private func asks(_ req: StreamRequest) -> [(String, () async throws -> [Stream])] {
        let servers: MediaStore = media
        let fromServers: [(String, () async throws -> [Stream])] = servers.servers.map { server in
            (server.name, { try await servers.streams(server, req.meta, req.video) })
        }
        let fromAddons: [(String, () async throws -> [Stream])] = addons.addons
            .filter { $0.serves("stream", req.type, req.videoId) }
            .map { addon in
                (addon.name, { try await AddonStore.streams(addon, req.type, req.videoId) })
            }
        let store: PluginStore = plugins
        let fromPlugins: [(String, () async throws -> [Stream])] = store.sources(req.type).map { pair in
            (pair.provider.name, { try await store.streams(pair.repository, pair.provider, req.meta, req.video) })
        }
        return fromServers + fromAddons + fromPlugins
    }

    func open(_ meta: MetaDetail, _ video: Video?, upNext: Bool = false) {
        close()
        let req = StreamRequest(meta: meta, video: video)
        autoplayHandled = false
        fromUpNext = upNext
        partyOnly = false
        tried = []
        request = req
        let asks = asks(req)
        let early = ahead.flatMap { $0.videoId == req.videoId && Date().timeIntervalSince($0.at) < Self.aheadFresh ? $0.answers : nil } ?? [:]
        // Answers fetched ahead for another episode are no longer wanted. Those for this one are kept, so coming back to Play
        // a little later lists them at once again.
        if early.isEmpty {
            ahead?.answers.values.forEach { $0.cancel() }
            ahead = nil
            aheadHere = [:]
        }
        // What already came through shows at once, with the page; the rest fill in as each add-on answers.
        let here = aheadHere
        answers = asks.map { AddonStreams(addon: $0.0, streams: here[$0.0] ?? [], loading: here[$0.0] == nil, failed: false) }
        tasks = asks.enumerated().filter { here[$0.element.0] == nil }.map { index, ask in
            Task { [self] in
                var streams: [Stream] = []
                var failed = false
                // An answer asked for ahead of time is used when it came through; otherwise ask again.
                if let waiting = early[ask.0] { streams = await waiting.value }
                if streams.isEmpty {
                    do { streams = try await ask.1() } catch { failed = true }
                }
                guard !Task.isCancelled, request == req, index < answers.count else { return }
                answers[index] = AddonStreams(addon: ask.0, streams: streams, loading: false, failed: failed)
            }
        }
    }

    /// Looks for sources ahead of time: what Play would open on a title's page.
    func preload(_ meta: MetaDetail, _ video: Video?) {
        let req = StreamRequest(meta: meta, video: video)
        if let ahead, ahead.videoId == req.videoId, Date().timeIntervalSince(ahead.at) < Self.aheadFresh { return }
        ahead?.answers.values.forEach { $0.cancel() }
        aheadHere = [:]
        let at = Date()
        var started: [String: Task<[Stream], Never>] = [:]
        for (name, ask) in asks(req) {
            started[name] = Task { [self] in
                let streams = (try? await ask()) ?? []
                if ahead?.videoId == req.videoId, ahead?.at == at, !Task.isCancelled, !streams.isEmpty { aheadHere[name] = streams }
                await found?(streams)
                return streams
            }
        }
        ahead = (req.videoId, at, started)
    }

    /// After a start that failed: true when autoplay may try another source.
    func retry(_ tries: Int) -> Bool {
        if request == nil || tried.count >= tries { return false }
        autoplayHandled = false
        return true
    }

    func close() {
        tasks.forEach { $0.cancel() }
        tasks = []
        request = nil
        answers = []
        played = nil
    }
}
