import SwiftUI

/// The headings of the source groups, in their order.
private let qualityGroups = ["4K", "1080p", "720p", "SD"]

private func qualityGroup(_ stream: Stream) -> Int { qualityGroups.firstIndex(of: stream.quality ?? "") ?? qualityGroups.count - 1 }

/// One source in the list, under a name that stays the same when the order changes.
private struct ListedSource: Identifiable {
    let id: String
    let stream: Stream
    /// The heading over it, when it is the first of its group.
    var heading: String?

    static func list(_ streams: [Stream]) -> [ListedSource] {
        var seen: [String: Int] = [:]
        var before: Int?
        return streams.map { s in
            let link: String = s.url ?? s.externalUrl ?? s.ytId ?? s.infoHash ?? ""
            let base = "\(s.addon)/\(link)/\(s.fileIdx ?? -1)/\(s.name)"
            let count = seen[base, default: 0]
            seen[base] = count + 1
            let group = qualityGroup(s)
            defer { before = group }
            return ListedSource(id: "\(base)/\(count)", stream: s, heading: group == before ? nil : qualityGroups[group])
        }
    }
}

/// What the page shows of the add-ons' answers, after the profile's source rules.
private struct Listing {
    /// How many sources the rules hold back.
    let filteredOut: Int
    /// Every source that is listed, whatever add-on is picked.
    let playable: [Stream]
    let shown: [ListedSource]
    let hiddenTorrents: Int
    /// The torrents the debrid services are asked about, and whether an answer is still missing.
    let hashes: [String]
    let checking: Bool

    @MainActor
    init(_ app: AppModel, _ answers: [AddonStreams], filter: String, all showFiltered: Bool) {
        let debrid: DebridStore = app.debrid
        let rules: SourceRules = app.settings.rules
        let torrents: Bool = app.torrentSources
        let given: [Stream] = answers.flatMap { $0.streams }
        let listed: [Stream] = given.filter { s in
            let opens: Bool = s.url != nil || s.externalUrl != nil || s.ytId != nil || s.isUsenet || (torrents && s.isTorrent)
            return opens && app.offers(s)
        }
        let passing: [Stream] = listed.filter { rules.allows($0) }
        filteredOut = listed.count - passing.count
        // Sources that start at once come first: web links, then torrents a debrid service already holds.
        let ruled: [Stream] = rules.sorted(showFiltered ? listed : passing)
        let ordered: [Stream] = ruled.filter { !debrid.waits($0) } + ruled.filter { debrid.waits($0) }
        // "Show hidden" lists everything, past the limits too.
        let playable: [Stream] = showFiltered ? ordered : rules.limited(ordered)
        let picked: [Stream] = playable.filter { filter.isEmpty || $0.addon == filter }
        // Grouped by picture size, 4K first, each group keeping its own order.
        let grouped: [Stream] = qualityGroups.indices.flatMap { group in picked.filter { qualityGroup($0) == group } }
        self.playable = playable
        shown = ListedSource.list(grouped)
        hiddenTorrents = torrents ? 0 : given.filter { $0.isTorrent }.count
        hashes = debrid.resolving ? given.compactMap { $0.isTorrent ? $0.infoHash : $0.debridLink?.hash } : []
        checking = debrid.canCheck && hashes.contains { !debrid.checked.contains($0.lowercased()) }
    }
}

private extension DebridStore {
    /// A torrent no service has said it holds yet, while some service has said what it holds.
    func waits(_ s: Stream) -> Bool {
        guard resolving, s.isTorrent, !cached.isEmpty, let hash = s.infoHash?.lowercased() else { return false }
        return !cached.contains(hash)
    }
}

/// The source list for a movie or an episode: every add-on's answers in groups by picture size, filterable by add-on, after the
/// profile's source rules, with the automatic start.
struct StreamsScreen: View {
    @Environment(AppModel.self) private var app
    @State private var filter = ""
    @State private var showFiltered = false

    var body: some View {
        // Worked out here, so moving through the list never does it again.
        if let request = app.streams.request {
            SourcesPage(request: request, listing: Listing(app, app.streams.answers, filter: filter, all: showFiltered),
                        filter: $filter, showFiltered: $showFiltered)
        }
    }
}

private struct SourcesPage: View {
    let request: StreamRequest
    let listing: Listing
    @Binding var filter: String
    @Binding var showFiltered: Bool
    @Environment(AppModel.self) private var app
    @Environment(\.moriviaSurfaces) private var surfaces
    /// A source is being looked for to start by itself; nil until that has begun.
    @State private var autoPending: Bool?
    /// The player has been open, started from a watch party's Watch.
    @State private var started = false
    /// A source waiting for the viewer to say which player opens it.
    @State private var choosing: PendingStart?
    /// A source on its way to another player app: its link is being made.
    @State private var handing: Task<Void, Never>?
    @State private var places = PagePlaces()
    /// The list stands further down than its start: its top then fades out under the title.
    @State private var scrolled = false
    /// How far the list has come in.
    @State private var listIn: Double?
    /// The source this page gave focus to; once focus has gone on from there, it is the viewer's.
    @State private var given: CardKey?
    @FocusState private var focus: CardKey?
    @FocusState private var chip: String?

    private static let list = "sources"
    private static let allChip = "", filteredChip = "\u{0}filtered"
    /// The same release group gets this long to answer before another source is taken.
    private static let groupWait: TimeInterval = 5
    /// How long joining a party's title waits for the add-ons to find the host's source.
    private static let partyWait: TimeInterval = 30
    /// How far the list fades out under the title once it is scrolled, and how far it rises as it comes in.
    private static let fade = dp(40), rise = dp(24)

    /// In a watch party that shares its source: that one is started when this TV finds it too.
    private var shared: String? {
        guard let title = app.party.title, title.videoId == request.videoId else { return nil }
        return title.hint
    }

    private struct Checked: Equatable {
        let any: Bool
        let cached: Int
    }

    private struct Ahead: Equatable {
        let loading: Bool
        let count: Int
    }

    var body: some View {
        let model = app.streams
        let answers: [AddonStreams] = model.answers
        // From a watch party's Watch the list is never seen: Back from the player goes straight back to the party page.
        let waits: Bool = autoPending ?? startsItself || handing != nil || (model.partyOnly && started)
        let chips: Bool = (answers.count > 1 && !listing.playable.isEmpty) || listing.filteredOut > 0
        return ZStack(alignment: .topLeading) {
            art
            VStack(alignment: .leading, spacing: 0) {
                Text(L("streams_title")).font(MoriviaText.small).foregroundStyle(MoriviaColors.textTertiary)
                Text(request.meta.name).font(MoriviaText.display).foregroundStyle(.white).lineLimit(1).padding(.top, dp(4))
                if let subtitle {
                    Text(subtitle).font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary).lineLimit(1)
                }
                Spacer().frame(height: dp(18))
                if chips { filters(answers).padding(.bottom, dp(16)) }
                sources
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
            .padding(.horizontal, dp(64))
            .padding(.top, dp(40))
        }
        .disabled(waits)
        .restingSpot(listing.shown.isEmpty && !chips && !waits)
        .overlay {
            if waits {
                // Joining a party's source, the list is never seen: the cover is whole, and the player comes in over it.
                AutoStartCover(solid: shared != nil || model.partyOnly, onCancel: stopStarting).transition(.opacity)
            }
        }
        .animation(Soft.motion(), value: waits)
        .onExitCommand { if waits { stopStarting() } else { ScreenLeave.shared.run { app.streams.close() } } }
        .environment(\.pagePlaces, places)
        .onAppear {
            places.ask = { focus = $0 }
            places.page.moved = { offset in if (offset > 0.5) != scrolled { scrolled = offset > 0.5 } }
            if listIn == nil { listIn = listing.shown.isEmpty ? 0 : 1 }
        }
        .onChange(of: focus) { _, now in places.focused(now) }
        .onDisappear { handing?.cancel() }
        .onChange(of: listing.shown.isEmpty) { _, none in if !none { withAnimation(Soft.eased(railMotion)) { listIn = 1 } } }
        // The source that was played has focus after the player, otherwise the first one. It keeps it, also when the cached ones
        // have moved to the top, until the viewer moves on.
        .task(id: Checked(any: !listing.shown.isEmpty && !waits, cached: app.debrid.resolving ? app.debrid.cached.count : 0)) {
            await start(on: listing.shown, waits)
        }
        .focusReturns({ focus != nil || chip != nil || waits || listing.shown.isEmpty }, { focus = places.last })
        .onChange(of: app.playing != nil) { _, playing in
            if playing { started = true } else if started && model.partyOnly { model.close() }
        }
        // Starts again when the player hands back a source that would not start, so the next one is taken.
        .task(id: request.videoId + "|" + String(model.autoplayHandled)) { await autoStart() }
        .task(id: listing.hashes.count) { if !listing.hashes.isEmpty { await app.debrid.checkCached(listing.hashes) } }
        .task(id: Ahead(loading: model.loading, count: app.debrid.prepareCount)) { await prepareAhead() }
        .overDialog(when: choosing != nil) { chooser }
    }

    /// The title's artwork, faint, dark under the words.
    private var art: some View {
        ZStack {
            surfaces.background
            CachedPicture(url: request.meta.background ?? request.meta.poster).opacity(0.28)
            startToEnd([
                .init(color: surfaces.background, location: 0),
                .init(color: surfaces.background.opacity(0.8), location: 0.7),
                .init(color: surfaces.background.opacity(0.4), location: 1),
            ])
        }
        .ignoresSafeArea()
        .accessibilityHidden(true)
    }

    /// All, one per add-on that has something to show, and what the rules hold back.
    private func filters(_ answers: [AddonStreams]) -> some View {
        let counts: [String: Int] = Dictionary(grouping: listing.playable, by: \.addon).mapValues(\.count)
        let named: [String] = answers.count > 1 ? answers.map(\.addon).filter { counts[$0] != nil }.distinct { $0 } : []
        return ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: dp(10)) {
                SelectChip(text: "\(L("streams_all"))  \(listing.playable.count)", selected: filter.isEmpty) { filter = "" }
                    .focused($chip, equals: Self.allChip)
                ForEach(named, id: \.self) { name in
                    SelectChip(text: "\(name)  \(counts[name] ?? 0)", selected: filter == name) { filter = name }.focused($chip, equals: name)
                }
                if listing.filteredOut > 0 {
                    SelectChip(text: L("streams_filtered", listing.filteredOut), selected: showFiltered) { showFiltered.toggle() }
                        .focused($chip, equals: Self.filteredChip)
                }
            }
        }
        .scrollClipDisabled()
        .focusSection()
        // Always entered at its start.
        .defaultFocus($chip, Self.allChip, priority: .userInitiated)
    }

    /// The sources, or why there are none.
    @ViewBuilder
    private var sources: some View {
        let model = app.streams
        if model.answers.isEmpty {
            note(L("streams_no_addons"))
        } else if !listing.shown.isEmpty {
            list
        } else if model.loading || listing.checking {
            // Until the debrid services have said which torrents they hold, an empty list only means "not yet".
            HStack(spacing: dp(14)) {
                MoriviaSpinner(size: dp(24))
                note(L("streams_looking"))
            }
        } else {
            note(L("streams_none"))
        }
        if listing.shown.isEmpty && listing.hiddenTorrents > 0 && !model.loading {
            note(L("streams_torrents_hidden", listing.hiddenTorrents)).padding(.top, dp(10))
        }
    }

    /// The source in focus rests at one height and the list glides under it, as on Home.
    private var list: some View {
        let come = listIn ?? 0
        return ScrollView(.vertical, showsIndicators: false) {
            LazyVStack(alignment: .leading, spacing: dp(10)) {
                ForEach(listing.shown) { one in
                    if let heading = one.heading {
                        Text(heading)
                            .font(MoriviaText.title)
                            .foregroundStyle(.white)
                            .padding(.top, one.id == listing.shown.first?.id ? 0 : dp(12))
                    }
                    StreamRow(stream: one.stream, rules: app.settings.rules, held: app.debrid.holds(one.stream), resolving: app.debrid.resolving) {
                        start(one.stream)
                    }
                    .equatable()
                    .card(CardKey(row: Self.list, card: one.id), $focus)
                }
                if app.streams.loading { MoriviaSpinner(size: dp(24)).padding(dp(12)).frame(maxWidth: .infinity) }
                if listing.hiddenTorrents > 0 { note(L("streams_torrents_hidden", listing.hiddenTorrents)) }
            }
            .padding(.bottom, dp(48))
            .coordinateSpace(name: CardSpace.page)
            .moved(by: places.page)
        }
        .scrollDisabled(true)
        .focusSection()
        .fadedWhole(come)
        .offset(y: (1 - come) * Self.rise)
        // Scrolled, the sources fade out under the title instead of being cut in half by it.
        .mask {
            VStack(spacing: 0) {
                LinearGradient(colors: [.black.opacity(scrolled ? 0 : 1), .black], startPoint: .top, endPoint: .bottom).frame(height: Self.fade)
                Color.black
            }
            .ignoresSafeArea(edges: .bottom)
        }
    }

    private func start(on shown: [ListedSource], _ waits: Bool) async {
        guard !shown.isEmpty, !waits, given == nil || focus == given || (focus == nil && chip == nil) else { return }
        let at = app.streams.played.flatMap { played in shown.first { $0.stream == played } } ?? shown[0]
        let goal = CardKey(row: Self.list, card: at.id)
        given = goal
        places.remember(goal)
        await takeFocus({ focus == goal }, { focus = goal })
    }

    /// Turns the first torrent sources into links ahead of time, when the profile asks for it.
    private func prepareAhead() async {
        let model = app.streams, debrid = app.debrid
        guard !model.loading, debrid.prepareCount > 0, debrid.resolving else { return }
        for stream in model.answers.flatMap({ $0.streams }).filter({ $0.isTorrent }).prefix(debrid.prepareCount) {
            if Task.isCancelled { return }
            // One that is not ready ahead of time is asked for again when the viewer picks it.
            _ = try? await debrid.resolve(stream, request.video)
        }
    }

    /// Which player opens the source, asked with "Ask every time".
    @ViewBuilder
    private var chooser: some View {
        if let pending = choosing {
            PlayerChooser(internalToo: true, onDismiss: { choosing = nil }) { picked in
                choosing = nil
                if let target = ExternalPlayers.app(forChoice: picked) {
                    openElsewhere(pending.stream, auto: pending.auto, target)
                } else {
                    play(pending.stream, auto: pending.auto, engine: EngineKind.chosen(picked))
                }
            }
        }
    }

    private func note(_ text: String) -> some View {
        Text(text).font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary)
    }

    /// "Season 1  ·  Episode 3  ·  Title" for an episode, or nil for a movie.
    private var subtitle: String? {
        guard let video = request.video else { return nil }
        return [
            video.season.map { $0 == 0 ? L("detail_specials") : L("detail_season", $0) },
            video.episode.map { L("detail_episode", $0) },
            video.title.trimmed.isEmpty ? nil : video.title,
        ].compactMap { $0 }.joined(separator: "  ·  ")
    }

    /// The release group of the series' last episode, with "same group" on.
    private var group: String? { app.settings.rules.binge && request.video != nil ? app.settings.bingeFor(request.meta.id) : nil }
    /// The source this was last played from, with "use it again" on.
    private var remembered: Stream? { app.settings.rules.reuseLast ? app.settings.lastLink(request.videoId) : nil }

    /// Whether a source starts here without being picked.
    private var startsItself: Bool {
        guard !app.streams.autoplayHandled else { return false }
        return app.settings.autoplay != ProfileSettings.autoplayManual || (app.streams.fromUpNext && group != nil) || remembered != nil || shared != nil
    }

    /// Automatic start: waits for the add-ons' answers and starts the first source that fits. Autoplay modes start a source; so do
    /// the remembered link, the same release group of a series and the source a watch party shares.
    private func autoStart() async {
        let model = app.streams
        let settings = app.settings
        let rules: SourceRules = settings.rules
        let hint: String? = shared
        let group: String? = self.group, remembered: Stream? = self.remembered
        autoPending = startsItself
        guard startsItself else { return }
        if hint == nil, let remembered, startable(remembered) {
            begin(remembered)
            return
        }
        let rule: NSRegularExpression? = try? NSRegularExpression(pattern: settings.autoplayRegex, options: [.caseInsensitive])
        let began = Date()
        let deadline: Date = began.addingTimeInterval(TimeInterval(settings.sourceWaitSeconds))
        var askedExact = false
        while autoPending == true && !Task.isCancelled {
            let debrid: DebridStore = app.debrid
            let given: [Stream] = model.answers.flatMap { $0.streams }
            let sortedFit: [Stream] = rules.sorted(given.filter { startable($0) && rules.allows($0) })
            let held: [Stream] = sortedFit.filter { !debrid.waits($0) } + sortedFit.filter { debrid.waits($0) }
            // An add-on whose sources failed to start twice in a row comes last.
            let steady: [Stream] = held.filter { !SourceHealth.shaky($0.addon) } + held.filter { SourceHealth.shaky($0.addon) }
            let candidates: [Stream] = rules.limited(steady)
            let sameGroup: Stream? = group.flatMap { key in candidates.first { ($0.addon + "\n" + ($0.bingeGroup ?? "")) == key } }
            let scoped: [Stream] = candidates.filter { rules.autoplayFrom($0) }
            var byMode: Stream? = nil
            if settings.autoplay == ProfileSettings.autoplayFirst {
                byMode = scoped.first
            } else if settings.autoplay == ProfileSettings.autoplayMatch, let rule {
                byMode = scoped.first { releaseFound(rule, $0.name + " " + $0.description) }
            }
            let waited: TimeInterval = Date().timeIntervalSince(began)
            let groupWaitOver: Bool = group == nil || !model.loading || waited > Self.groupWait
            var pick: Stream? = sameGroup ?? (groupWaitOver ? byMode : nil)
            if let hint {
                let same: [Stream] = given.filter { WatchParty.hintFor($0) == hint }
                let exact: Stream? = same.first { startable($0) }
                // The host's source is listed but its debrid service has not said yet that it holds it: that answer is waited for
                // (asked at once), rather than starting another source.
                let exactWaiting: Bool = exact == nil && waited < Self.partyWait && !debrid.checked.contains(hint) && !same.isEmpty
                if exactWaiting && !askedExact {
                    askedExact = true
                    Task { await debrid.checkCached([hint]) }
                }
                // Joining a party never shows the list: once the add-ons have answered and none has the host's exact source, the
                // best one this TV has starts instead.
                if exactWaiting {
                    pick = nil
                } else if exact != nil || model.loading {
                    pick = exact
                } else {
                    pick = pick ?? candidates.first
                }
                // Just after the app starts the debrid service may not be known yet, and nothing seems playable for a moment.
                let partyWaits: Bool = (model.loading || candidates.isEmpty || exactWaiting) && waited < Self.partyWait
                if pick == nil && !partyWaits && (!model.loading || Date() > deadline) { pick = candidates.first }
                if pick == nil && partyWaits {
                    try? await Task.sleep(for: .milliseconds(200))
                    continue
                }
            }
            if let pick {
                begin(pick)
                return
            }
            if !model.loading || Date() > deadline {
                model.autoplayHandled = true
                autoPending = false
                return
            }
            try? await Task.sleep(for: .milliseconds(200))
        }
    }

    /// Opens in the player: a web link, or a torrent or Usenet release through a debrid service.
    private func plays(_ s: Stream, _ debrid: DebridStore) -> Bool {
        s.url != nil || (debrid.resolving && (s.isTorrent || s.isUsenet))
    }

    /// A source Morivia may start by itself: it plays here and has not been tried for this title yet.
    private func startable(_ s: Stream) -> Bool {
        plays(s, app.debrid) && app.offers(s) && !app.streams.tried.contains(s.identity)
    }

    private func begin(_ stream: Stream) {
        app.streams.autoplayHandled = true
        app.streams.tried.insert(stream.identity)
        autoPending = false
        start(stream, auto: true)
    }

    /// Back, or "Show the list", while a source is being started by itself or handed to another app.
    private func stopStarting() {
        autoPending = false
        handing?.cancel()
        handing = nil
        app.streams.autoplayHandled = true
    }

    /// Opens a source as the profile's player choice says: "Ask every time" asks first, another app is given the link at
    /// once. Anime with its own player skips both, and so do a source that needs request headers, which another app
    /// cannot be given, and a video watched in a party, which only Morivia's own player keeps in step.
    private func start(_ stream: Stream, auto: Bool = false) {
        let settings = app.settings
        let choice: String = settings.playerChoice
        let ownEngine: Bool = settings.animeEngine(request.meta) != nil || app.party.code != nil
        let elsewhere: Bool = !ownEngine && plays(stream, app.debrid)
        if elsewhere && stream.headers.isEmpty && choice == ProfileSettings.playerAsk {
            app.streams.played = stream
            choosing = PendingStart(stream: stream, auto: auto)
        } else if elsewhere, let target = ExternalPlayers.chosen(choice), target.takes(stream.headers),
                  settings.playerChosen || ExternalPlayers.installed(target) {
            openElsewhere(stream, auto: auto, target)
        } else if auto {
            play(stream, auto: true)
        } else {
            // Picked by hand, the list fades into the player's loading screen instead of being cut from it.
            ScreenLeave.shared.run(.through) { play(stream, auto: false) }
        }
    }

    /// Hands the source to another app, starting where the viewer left off. When its link cannot be made, a source
    /// that Morivia picked itself gives way to the next one; otherwise a notice says what is wrong.
    private func openElsewhere(_ stream: Stream, auto: Bool, _ target: ExternalPlayers.Target) {
        let model: AppModel = app
        let handed: PlayRequest = playRequest(stream, auto: auto)
        model.streams.played = stream
        model.settings.rememberStart(request.videoId, request.meta.id, stream)
        handing?.cancel()
        handing = Task { @MainActor in
            let outcome: AppModel.HandOver = await model.handOver(handed, to: target)
            if Task.isCancelled { return }
            handing = nil
            switch outcome {
            case .opened:
                SourceHealth.worked(stream.addon)
            case .noApp:
                model.showNotice("notice_no_player_app")
            case .notReady:
                // The list must have seen that this start was dealt with before the next one is let in.
                try? await Task.sleep(for: .milliseconds(100))
                if model.streams.request == request, tryAnotherSource(handed, app: model) { return }
                model.showNotice(stream.url == nil ? "debrid_not_cached" : "player_error")
            }
        }
    }

    private func playRequest(_ stream: Stream, auto: Bool, engine: EngineKind? = nil) -> PlayRequest {
        PlayRequest(stream: stream, title: request.meta.name, subtitle: subtitle, meta: request.meta, video: request.video,
                    startMs: app.history.resumeMs(request.videoId), engine: engine, auto: auto)
    }

    private func play(_ stream: Stream, auto: Bool, engine: EngineKind? = nil) {
        app.streams.played = stream
        if plays(stream, app.debrid) {
            app.settings.rememberStart(request.videoId, request.meta.id, stream)
            app.playing = playRequest(stream, auto: auto, engine: engine)
        } else if let id = stream.ytId {
            app.playTrailers([id])
        } else if let link = stream.externalUrl.flatMap(URL.init(string:)) {
            UIApplication.shared.open(link)
        }
    }
}

/// A source waiting in the player chooser, with how it was started.
private struct PendingStart {
    let stream: Stream
    let auto: Bool
}

/// One source: a quality badge, the add-on's name for it and its details, and the size.
private struct StreamRow: View, Equatable {
    let stream: Stream
    let rules: SourceRules
    /// A debrid service has said it holds this torrent.
    let held: Bool
    let resolving: Bool
    let onClick: () -> Void
    @Environment(\.moriviaTheme) private var theme
    @Environment(\.moriviaSurfaces) private var surfaces

    nonisolated static func == (a: StreamRow, b: StreamRow) -> Bool {
        a.stream == b.stream && a.held == b.held && a.resolving == b.resolving && a.rules == b.rules
    }

    var body: some View {
        // Worked out once per source, not again each time focus moves.
        let title = self.title, details = self.details, size = stream.size
        FocusButton(action: onClick) { focused in
            let soft: Color = focused ? MoriviaColors.inkDark.opacity(0.62) : MoriviaColors.textSecondary
            HStack(spacing: dp(18)) {
                badge(focused)
                VStack(alignment: .leading, spacing: 0) {
                    if held { heldMark.padding(.bottom, dp(3)) }
                    Text(title).font(MoriviaText.body).foregroundStyle(focused ? MoriviaColors.inkDark : .white).lineLimit(1)
                    if !details.trimmed.isEmpty { Text(details).font(MoriviaText.small).foregroundStyle(soft).lineLimit(2) }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                if let size { Text(size).font(MoriviaText.small).foregroundStyle(soft) }
            }
            .padding(.horizontal, dp(18))
            .padding(.vertical, dp(12))
            .frame(maxWidth: .infinity, minHeight: dp(72))
            .background(RoundedRectangle(cornerRadius: dp(18)).fill(focused ? Color.white : surfaces.cardRest))
        }
    }

    private func badge(_ focused: Bool) -> some View {
        let ink: Color = focused && theme.isLight ? MoriviaColors.inkDark : .white
        return VStack(spacing: 0) {
            Text(stream.quality ?? kindBadge(stream.release.quality)).font(MoriviaText.body).foregroundStyle(ink)
            if let hdr = stream.hdr {
                Text(hdr).font(MoriviaText.small).foregroundStyle(focused && theme.isLight ? ink : ink.opacity(0.8))
            }
        }
        .lineLimit(1)
        .frame(width: dp(78), height: dp(44))
        .background(RoundedRectangle(cornerRadius: dp(12)).fill(focused ? theme.accent : MoriviaColors.glassButton))
    }

    /// A debrid service holds it: it starts at once.
    private var heldMark: some View {
        Text(L("stream_cached"))
            .font(MoriviaText.small)
            .foregroundStyle(theme.isLight ? MoriviaColors.inkDark : .white)
            .padding(.horizontal, dp(8))
            .padding(.vertical, dp(1))
            .background(RoundedRectangle(cornerRadius: dp(8)).fill(theme.accent))
    }

    private var details: String {
        if stream.url == nil && !stream.isTorrent && !stream.isUsenet { return L("streams_external") }
        return rules.detailsOf(stream) ?? stream.description
    }

    private var title: String {
        if let own = rules.nameOf(stream) { return own }
        let kind: String = stream.isUsenet ? "Usenet" : !stream.isTorrent ? "" : resolving ? "Debrid" : "P2P"
        let parts: [String] = [stream.addon, stream.name.replacingOccurrences(of: "\n", with: " "), kind]
        return parts.filter { !$0.trimmed.isEmpty }.distinct { $0 }.joined(separator: "  ·  ")
    }
}

/// With no resolution in its name, the badge names the kind of copy instead ("WEB", "BluRay").
private func kindBadge(_ quality: String) -> String {
    switch quality {
    case "BluRay REMUX": return "REMUX"
    case "WEB-DL", "WEBRip": return "WEB"
    case "HDRip", "HC HD-Rip": return "HD"
    case "DVDRip": return "DVD"
    case "HDTV": return "TV"
    case Release.unknown: return "—"
    default: return quality
    }
}

/// Shown while Morivia waits for the first source that fits, or makes a link for another player app; the button shows
/// the list instead.
private struct AutoStartCover: View {
    /// Nothing of the list is seen through it.
    let solid: Bool
    let onCancel: () -> Void
    @FocusState private var focused: Bool
    @Environment(\.moriviaSurfaces) private var surfaces

    var body: some View {
        ZStack {
            (solid ? surfaces.background : Color.black.opacity(0.72)).ignoresSafeArea()
            VStack(spacing: dp(18)) {
                MoriviaSpinner(size: dp(40))
                Text(L("streams_autoplay")).font(MoriviaText.heading).foregroundStyle(.white)
                CapsuleButton(L("streams_autoplay_cancel"), action: onCancel)
                    .focused($focused)
                    .padding(.top, dp(4))
            }
        }
        .firstFocus({ focused }, { focused = true })
    }
}
