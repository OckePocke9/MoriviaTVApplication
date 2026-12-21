import SwiftUI

// Watch party on screen: Settings → Watch party, the player's party panel, the sync chip and chat over the
// picture, and the invitation asked from every screen. The player hands its state in through closures.

private let partyDriftMs: Int64 = 3_000
private let partySeekToleranceMs: Int64 = 1_500
private let partyPauseToleranceMs: Int64 = 750
/// The one leading checks this often (in one-second ticks) that the others still know where it is.
private let partySyncEveryTicks = 3

/// Where the player is, as the party needs it.
struct PartyPlayerState {
    let playing: Bool
    let positionMs: Int64
    let rate: Float
}

/// What the party may do to the player: read where it is, jump, play or pause, and change speed.
struct PartyPlayerHooks {
    let current: () -> PartyPlayerState
    let seek: (Int64) -> Void
    let setPlaying: (Bool) -> Void
    let setRate: (Float) -> Void
}

// MARK: - Helpers

/// The profile's name, as the party shows it.
@MainActor
func partyMyName(_ app: AppModel) -> String {
    let name: String = app.profiles.active?.name ?? ""
    return name.trimmed.isEmpty ? "TV" : name
}

/// The profile's colour, which the party shows beside the name on apps that draw one.
@MainActor
func partyMyColor(_ app: AppModel) -> String {
    let hex: UInt32 = app.profiles.active?.theme.accentHex ?? 0
    return String(format: "#%06X", hex & 0xFFFFFF)
}

/// The video a play request is about, or nil without a title.
func partyVideoId(_ request: PlayRequest) -> String? {
    if let video = request.video { return video.id }
    return request.meta?.id
}

/// What the others are told this TV is playing.
@MainActor
func partyTitle(for request: PlayRequest, party: WatchParty) -> PartyTitle? {
    guard let meta = request.meta, let videoId = partyVideoId(request) else { return nil }
    let video: Video? = request.video
    let hint: String? = party.shareStream ? WatchParty.hintFor(request.stream) : nil
    return PartyTitle(type: meta.type, titleId: meta.id, videoId: videoId,
                      name: WatchParty.displayName(meta.name, video?.season, video?.episode), hint: hint,
                      heading: meta.name, season: video?.season, episode: video?.episode, episodeTitle: video?.title,
                      poster: meta.poster, background: meta.background, logo: meta.logo)
}

/// Moves the party to what this TV is playing.
@MainActor
func shareWithParty(_ request: PlayRequest, party: WatchParty, state: PartyPlayerState) {
    guard let next = partyTitle(for: request, party: party) else { return }
    party.share(next, playing: state.playing, positionMs: state.positionMs, rate: state.rate)
}

/// Called after the viewer plays, pauses, seeks or changes speed, so the others follow.
@MainActor
func announceToParty(_ request: PlayRequest, party: WatchParty, state: PartyPlayerState) {
    guard let videoId = partyVideoId(request) else { return }
    party.sync(videoId: videoId, playing: state.playing, positionMs: state.positionMs, rate: state.rate, action: true)
}

/// Leaving the video while leading pauses the others. Call it before the player stops.
@MainActor
func partyVideoClosing(_ request: PlayRequest, party: WatchParty, state: PartyPlayerState) {
    guard let videoId = partyVideoId(request) else { return }
    guard party.driving, party.title?.videoId == videoId, state.playing else { return }
    party.sync(videoId: videoId, playing: false, positionMs: state.positionMs, rate: state.rate, action: true)
}

/// Whether the player shows its Watch party button.
@MainActor
func partyButtonShown(_ app: AppModel) -> Bool {
    let party: WatchParty = app.party
    return party.available && (!app.experience.essential || party.code != nil)
}

/// The number on the player's Watch party button: the people in the party, or nil outside one.
@MainActor
func partyBadge(_ party: WatchParty) -> String? {
    guard party.code != nil, !party.members.isEmpty else { return nil }
    return String(party.members.count)
}

private func partyProblemKey(_ problem: PartyProblem) -> String {
    switch problem {
    case .notFound, .badCode: return "party_error_not_found"
    case .full: return "party_error_full"
    case .ended: return "party_ended"
    case .removed: return "party_error_removed"
    case .busy: return "party_error_busy"
    case .unavailable: return "party_unavailable"
    case .network: return "party_error_network"
    }
}

@MainActor
private func partyMemberName(_ member: PartyMember, _ party: WatchParty) -> String {
    member.id == party.myId ? L("party_you", member.name) : member.name
}

private func partyMemberLine(_ member: PartyMember) -> String? {
    member.host ? L("party_host") : nil
}

/// True while a joiner does not see the host.
@MainActor
private func partyWaitingForHost(_ party: WatchParty) -> Bool {
    !party.isHost && !party.members.contains { $0.host }
}

// MARK: - Join

/// A party code is six digits, typed on a number pad like a profile's PIN; the digits show as they are typed.
@MainActor
struct PartyJoinDialog: View {
    let onDone: () -> Void
    @Environment(AppModel.self) private var app
    @State private var digits = ""
    @State private var error = false
    @FocusState private var focus: String?
    // Closing, the pad fades out the way it came instead of vanishing with its page.
    @State private var closing = false

    var body: some View {
        MoriviaDialog(width: dp(440), onDismiss: close) {
            Text(L("party_join_title")).font(MoriviaText.title).foregroundStyle(.white).frame(maxWidth: .infinity)
            HStack(spacing: dp(10)) {
                ForEach(0..<WatchParty.codeLength, id: \.self) { i in
                    box(i)
                }
            }
            .frame(maxWidth: .infinity)
            Text(error ? L("party_join_wrong") : " ")
                .font(MoriviaText.small).foregroundStyle(Color(hex: 0xFF8A8A)).frame(maxWidth: .infinity)
            pad
        }
        .opacity(closing ? 0 : 1)
        .onAppear { focus = "5" }
    }

    private func box(_ i: Int) -> some View {
        let chars: [Character] = Array(digits)
        let shown: String = i < chars.count ? String(chars[i]) : ""
        return Text(shown)
            .font(MoriviaFonts.font(MoriviaFonts.inter, size: dp(22), weight: 600))
            .foregroundStyle(.white)
            .frame(width: dp(40), height: dp(52))
            .background(RoundedRectangle(cornerRadius: dp(10)).fill(Color.white.opacity(i < chars.count ? 0.2 : 0.08)))
    }

    private var pad: some View {
        let keys: [String] = ["1", "2", "3", "4", "5", "6", "7", "8", "9", "back", "0", "ok"]
        let columns: [GridItem] = Array(repeating: GridItem(.fixed(dp(76)), spacing: dp(12)), count: 3)
        return LazyVGrid(columns: columns, spacing: dp(12)) {
            ForEach(keys, id: \.self) { key in
                FocusButton(action: { press(key) }) { focused in
                    keyFace(key)
                        .font(MoriviaFonts.font(MoriviaFonts.inter, size: dp(22), weight: 600))
                        .foregroundStyle(focused ? MoriviaColors.inkDark : .white)
                        .frame(width: dp(76), height: dp(56))
                        .background(RoundedRectangle(cornerRadius: dp(14)).fill(focused ? Color.white : MoriviaColors.glassButton))
                }
                .focused($focus, equals: key)
            }
        }
        .frame(maxWidth: .infinity)
    }

    @ViewBuilder
    private func keyFace(_ key: String) -> some View {
        if key == "back" {
            Image(systemName: "delete.left")
        } else if key == "ok" {
            Image(systemName: "xmark")
        } else {
            Text(key)
        }
    }

    private func press(_ key: String) {
        switch key {
        case "back":
            if !digits.isEmpty { digits.removeLast() }
        case "ok":
            close()
        default:
            guard digits.count < WatchParty.codeLength else { return }
            digits += key
            error = false
            if digits.count == WatchParty.codeLength {
                let typed: String = digits
                Task {
                    try? await Task.sleep(for: .milliseconds(150))
                    complete(typed)
                }
            }
        }
    }

    private func complete(_ typed: String) {
        if app.party.join(typed, name: partyMyName(app), color: partyMyColor(app)) {
            close()
        } else {
            error = true
            digits = ""
        }
    }

    /// Fades the pad out, then closes its page at once, so it goes the way it came.
    private func close() {
        guard !closing else { return }
        let reduce = app.settings.reduceMotion
        withAnimation(reduce ? nil : .easeOut(duration: railMotion)) { closing = true }
        DispatchQueue.main.asyncAfter(deadline: .now() + (reduce ? 0 : railMotion)) {
            var quiet = Transaction()
            quiet.disablesAnimations = true
            withTransaction(quiet) { onDone() }
        }
    }
}

// MARK: - Code

/// The party code, large enough to read across the room, with a QR code another device can read and pass on.
@MainActor
struct PartyCodeView: View {
    let code: String
    @Environment(AppModel.self) private var app

    var body: some View {
        let party: WatchParty = app.party
        HStack(alignment: .center, spacing: dp(24)) {
            VStack(alignment: .leading, spacing: dp(2)) {
                Text(L("party_code")).font(MoriviaText.small).foregroundStyle(MoriviaColors.textTertiary)
                Text(code)
                    .font(MoriviaFonts.font(MoriviaFonts.jakarta, size: dp(36), weight: 700))
                    .tracking(dp(6))
                    .foregroundStyle(.white)
                if let status = status(party) {
                    Text(status).font(MoriviaText.small).foregroundStyle(MoriviaColors.textSecondary)
                }
            }
            QrCode(text: "Morivia watch party: \(code)")
                .frame(width: dp(88), height: dp(88))
                .padding(dp(8))
                .background(RoundedRectangle(cornerRadius: dp(10)).fill(Color.white))
        }
    }

    private func status(_ party: WatchParty) -> String? {
        if !party.connected { return L("party_connecting") }
        if partyWaitingForHost(party) { return L("party_waiting_host") }
        return nil
    }
}

// MARK: - Settings

/// Settings → Watch party: join, see who is there, and choose who controls.
@MainActor
struct WatchPartyPane: View {
    @Environment(AppModel.self) private var app
    @State private var joining = false
    @State private var takeFocus = false
    @FocusState private var firstFocused: Bool

    var body: some View {
        let party: WatchParty = app.party
        let code: String? = party.code
        let refocus: String = "\(code == nil)|\(joining)|\(party.busy)"
        VStack(alignment: .leading, spacing: dp(10)) {
            PaneTitle(text: L("party_title"))
            Text(L("party_intro")).font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary)
            Spacer().frame(height: dp(6))
            if party.available {
                rows(party, code)
            } else {
                let why: String = app.account.signedIn ? "party_unavailable" : "party_sign_in"
                Text(L(why)).font(MoriviaText.body).foregroundStyle(.white)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .task { await party.refresh() }
        // The rows change when a party starts or ends; the first new one takes the focus.
        .onChange(of: refocus) { _, _ in
            guard takeFocus, !joining, !party.busy else { return }
            takeFocus = false
            Task {
                try? await Task.sleep(for: .milliseconds(50))
                firstFocused = true
            }
        }
        .fullScreenCover(isPresented: $joining) {
            PartyJoinDialog { joining = false }
                .presentationBackground(.clear)
        }
    }

    @ViewBuilder
    private func rows(_ party: WatchParty, _ code: String?) -> some View {
        if let code {
            PartyCodeView(code: code)
            if party.isHost {
                Text(L("party_code_hint")).font(MoriviaText.small).foregroundStyle(MoriviaColors.textSecondary)
            }
            if let title = party.title {
                Text(L("party_now", title.name)).font(MoriviaText.body).foregroundStyle(.white)
                if !party.isHost {
                    SettingRow(title: L("party_watch")) { party.invitation = title }
                }
            }
            SettingRow(title: L(party.isHost ? "party_end" : "party_leave")) {
                takeFocus = true
                if party.isHost { party.endForAll() } else { party.leave() }
            }
            .focused($firstFocused)
        } else {
            SettingRow(title: L("party_join"), subtitle: party.busy ? L("party_connecting") : nil) {
                takeFocus = true
                joining = true
            }
            .focused($firstFocused)
            Text(L("party_start_from_player")).font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary)
        }
        SettingToggle(title: L("party_share_stream"), subtitle: L("party_share_stream_sub"), checked: party.shareStream) {
            party.changeShareStream($0)
        }
        if code != nil && !party.members.isEmpty {
            PaneHeading(text: L("party_members"))
            ForEach(party.members) { member in
                SettingRow(title: partyMemberName(member, party), subtitle: partyMemberLine(member)) {}
            }
        }
    }
}

// MARK: - Player panel

/// One press answers: the quick replies in the party chat.
private let partyQuick: [String] = ["👍", "😂", "😮", "❤️", "⏸️?"]

/// The player's party panel: start or join, move the party here, chat, and who is there.
@MainActor
struct PartyPanel: View {
    let request: PlayRequest
    let hooks: PartyPlayerHooks
    let onClose: () -> Void
    @Environment(AppModel.self) private var app
    @State private var joining = false
    @State private var saying = false

    var body: some View {
        let party: WatchParty = app.party
        let code: String? = party.code
        let chatOpen: Bool = code != nil && party.chat && party.connected
        PartyPanelFrame(title: L("party_title"), sections: sections(party), focusOn: chatOpen ? "say" : nil,
                        note: note(party), code: code) { picked in
            pick(picked, party)
        }
        // A party starting or ending builds the panel anew, so the focus lands on its first row.
        .id(code == nil)
        .fullScreenCover(isPresented: $joining) {
            PartyJoinDialog { joining = false }
                .presentationBackground(.clear)
        }
        .fullScreenCover(isPresented: $saying) {
            TextEntryDialog(title: L("party_say"), hint: "", confirmLabel: L("party_send"),
                            onDismiss: { saying = false },
                            onConfirm: { text in
                                party.say(text)
                                saying = false
                            })
                .presentationBackground(.clear)
        }
    }

    private func note(_ party: WatchParty) -> String? {
        if party.busy { return L("party_connecting") }
        if party.code != nil && party.isHost { return L("party_code_hint") }
        return nil
    }

    private func sections(_ party: WatchParty) -> [PanelSection] {
        guard party.code != nil else {
            let choices: [Choice] = [Choice(id: "start", label: L("party_start")), Choice(id: "join", label: L("party_join"))]
            return [PanelSection(id: "actions", heading: nil, choices: choices)]
        }
        var actions: [Choice] = []
        if party.connected && party.isHost && party.title?.videoId != partyVideoId(request) {
            actions.append(Choice(id: "move", label: L("party_move_here")))
        }
        actions.append(Choice(id: "leave", label: L(party.isHost ? "party_end" : "party_leave")))
        var result: [PanelSection] = [PanelSection(id: "actions", heading: nil, choices: actions)]
        if party.chat && party.connected {
            var talk: [Choice] = [Choice(id: "say", label: L("party_say"))]
            for quick in partyQuick {
                talk.append(Choice(id: "q:" + quick, label: quick))
            }
            let recent: [PartyMessage] = Array(party.messages.suffix(6).reversed())
            for m in recent {
                let who: String = m.mine ? L("party_you", m.name) : m.name
                talk.append(Choice(id: "t:\(m.id)", label: m.text, detail: who))
            }
            result.append(PanelSection(id: "chat", heading: L("party_chat"), choices: talk))
        }
        let people: [Choice] = party.members.map { member in
            Choice(id: "m:" + member.id, label: partyMemberName(member, party), detail: partyMemberLine(member))
        }
        result.append(PanelSection(id: "members", heading: L("party_members"), choices: people))
        return result
    }

    private func pick(_ picked: String, _ party: WatchParty) {
        switch picked {
        case "start":
            if let first = partyTitle(for: request, party: party) {
                let state: PartyPlayerState = hooks.current()
                party.create(name: partyMyName(app), color: partyMyColor(app), first: first,
                             playing: state.playing, positionMs: state.positionMs, rate: state.rate)
            }
        case "join":
            joining = true
        case "say":
            saying = true
        case "move":
            shareWithParty(request, party: party, state: hooks.current())
            onClose()
        case "leave":
            if party.isHost { party.endForAll() } else { party.leave() }
            onClose()
        default:
            if picked.hasPrefix("q:") { party.say(picked.removingPrefix("q:")) }
        }
    }
}

/// The side panel's frame for the party: like the player's other panels, with the party code on top and the
/// focus on a chosen row (the chat) without marking it, so one stray OK cannot end the party.
@MainActor
private struct PartyPanelFrame: View {
    let title: String
    let sections: [PanelSection]
    let focusOn: String?
    let note: String?
    let code: String?
    let onPick: (String) -> Void
    @FocusState private var focus: String?

    var body: some View {
        ZStack(alignment: .trailing) {
            Color.black.opacity(0.35).ignoresSafeArea()
            VStack(alignment: .leading, spacing: dp(12)) {
                Text(title).font(MoriviaText.title).foregroundStyle(.white)
                if let code {
                    PartyCodeView(code: code)
                }
                if let note {
                    Text(note).font(MoriviaText.small).foregroundStyle(MoriviaColors.textTertiary)
                }
                ScrollView(.vertical) {
                    LazyVStack(alignment: .leading, spacing: dp(4)) {
                        ForEach(sections) { section in
                            if let heading = section.heading {
                                Text(heading).font(MoriviaText.small).foregroundStyle(MoriviaColors.textTertiary)
                                    .padding(.leading, dp(20)).padding(.top, dp(14)).padding(.bottom, dp(4))
                            }
                            ForEach(section.choices) { choice in
                                PartyPanelRow(choice: choice) { onPick(choice.id) }
                                    .focused($focus, equals: choice.id)
                            }
                        }
                    }
                    .padding(.bottom, dp(28))
                }
                .scrollClipDisabled()
            }
            .padding(.horizontal, dp(26))
            .padding(.top, dp(36))
            .frame(width: dp(430))
            .frame(maxHeight: .infinity, alignment: .top)
            .background(
                UnevenRoundedRectangle(topLeadingRadius: dp(24), bottomLeadingRadius: dp(24))
                    .fill(MoriviaColors.dialog)
                    .ignoresSafeArea()
            )
            .focusSection()
        }
        .onAppear {
            let first: String? = sections.first?.choices.first?.id
            focus = focusOn ?? first
        }
    }
}

@MainActor
private struct PartyPanelRow: View {
    let choice: Choice
    let action: () -> Void

    var body: some View {
        FocusButton(action: action) { focused in
            VStack(alignment: .leading, spacing: dp(2)) {
                Text(choice.label).font(MoriviaText.rowTitle).lineLimit(2)
                if let detail = choice.detail {
                    Text(detail).font(MoriviaText.small).opacity(0.7).lineLimit(1)
                }
            }
            .foregroundStyle(focused ? MoriviaColors.inkDark : .white)
            .padding(.horizontal, dp(20))
            .padding(.vertical, dp(8))
            .frame(maxWidth: .infinity, minHeight: dp(48), alignment: .leading)
            .background(RoundedRectangle(cornerRadius: dp(14)).fill(focused ? Color.white : Color.clear))
            .animation(.easeOut(duration: focusDuration), value: focused)
        }
    }
}

// MARK: - Playback

/**
 * Keeps the player together with the party: sends where it is when this TV leads, follows when
 * someone else does, and shows the party's messages over the picture. Lay it over the whole player.
 * [started] is true once the video really plays; [quiet] is true when nothing else is on screen, so
 * Catch up may take the focus; [restoreFocus] gives the focus back to the player after Catch up.
 */
@MainActor
struct PartyPlayback: View {
    let request: PlayRequest
    let hooks: PartyPlayerHooks
    let started: Bool
    let controls: Bool
    let quiet: Bool
    let restoreFocus: () -> Void
    @Environment(AppModel.self) private var app

    var body: some View {
        let party: WatchParty = app.party
        if party.code != nil, let videoId = partyVideoId(request) {
            PartyPlaybackLayer(request: request, videoId: videoId, hooks: hooks, started: started, controls: controls,
                               quiet: quiet, restoreFocus: restoreFocus, party: party)
                .id(videoId)
        }
    }
}

private struct PartyFollowKey: Equatable {
    let latest: PartySync?
    let started: Bool
    let together: Bool
}

@MainActor
private struct PartyPlaybackLayer: View {
    let request: PlayRequest
    let videoId: String
    let hooks: PartyPlayerHooks
    let started: Bool
    let controls: Bool
    let quiet: Bool
    let restoreFocus: () -> Void
    let party: WatchParty

    @State private var asked = false
    @State private var asking = false
    @State private var behind: Int64 = 0
    @State private var wasOff = false
    @State private var backInSync = false
    @State private var heard: PartyMessage?
    @State private var seen: Int64
    @FocusState private var catchUpFocused: Bool

    init(request: PlayRequest, videoId: String, hooks: PartyPlayerHooks, started: Bool, controls: Bool, quiet: Bool,
         restoreFocus: @escaping () -> Void, party: WatchParty) {
        self.request = request
        self.videoId = videoId
        self.hooks = hooks
        self.started = started
        self.controls = controls
        self.quiet = quiet
        self.restoreFocus = restoreFocus
        self.party = party
        _seen = State(initialValue: party.messages.last?.id ?? 0)
    }

    private var together: Bool { party.title?.videoId == videoId }
    private var off: Bool { abs(behind) > partyDriftMs }

    private var message: String? {
        if !party.connected { return L("party_reconnecting") }
        if off && behind > 0 { return L("party_behind", Int(behind / 1000)) }
        if off { return L("party_ahead", Int(-behind / 1000)) }
        if backInSync { return L("party_in_sync") }
        return nil
    }

    var body: some View {
        let askKey: String = "\(started)|\(party.connected)|\(together)"
        let loopKey: Bool = together && started
        let followKey = PartyFollowKey(latest: party.latest, started: started, together: together)
        let newestId: Int64? = party.messages.last?.id
        ZStack {
            chip
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
            said
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topTrailing)
        }
        // A new video on the host's TV: ask before moving everyone.
        .task(id: askKey) { askAboutVideo() }
        // The one leading checks now and then that the others still know where it is; the gap to the one leading is measured.
        .task(id: loopKey) { await measure(loopKey) }
        // Following: each new press from the one leading is copied at once.
        .task(id: followKey) { follow() }
        .task(id: off) { await settleChip() }
        // Something someone else said shows over the picture for a few seconds.
        .task(id: newestId) { await showHeard() }
        .fullScreenCover(isPresented: Binding(get: { questionShown }, set: { if !$0 { asking = false } })) {
            question
                .presentationBackground(.clear)
        }
    }

    private var questionShown: Bool {
        asking && !together && partyTitle(for: request, party: party) != nil
    }

    @ViewBuilder
    private var question: some View {
        let next: PartyTitle? = partyTitle(for: request, party: party)
        PartyQuestion(title: L("party_switch_title"), message: L("party_switch_body", next?.name ?? ""),
                      yes: L("party_switch"),
                      onYes: {
                          asking = false
                          shareWithParty(request, party: party, state: hooks.current())
                      },
                      onNo: { asking = false })
    }

    @ViewBuilder
    private var chip: some View {
        if let text = message, quiet {
            HStack(spacing: dp(16)) {
                Text(text).font(MoriviaText.body).foregroundStyle(.white).padding(.vertical, dp(6))
                if off && party.connected {
                    CapsuleButton(L("party_catch_up"), primary: true, height: dp(40)) { catchUp() }
                        .focused($catchUpFocused)
                        .task(id: controls) { if !controls { catchUpFocused = true } }
                }
            }
            .padding(.leading, dp(24))
            .padding(.trailing, off ? dp(8) : dp(24))
            .padding(.vertical, dp(8))
            .background(Capsule().fill(MoriviaColors.dialog.opacity(0.94)))
            .padding(.top, controls ? dp(124) : dp(36))
            .transition(.opacity)
        }
    }

    @ViewBuilder
    private var said: some View {
        if let m = heard {
            SaidBubble(message: m)
                .padding(.top, dp(36))
                .padding(.trailing, dp(48))
                .transition(.opacity)
        }
    }

    private func askAboutVideo() {
        if together { asking = false }
        guard started, party.connected, party.isHost, !together, !asked else { return }
        guard let current = party.title else { return }
        // Going on to the next episode while leading needs no question.
        if party.driving && current.titleId == request.meta?.id {
            shareWithParty(request, party: party, state: hooks.current())
        } else {
            asking = true
        }
        asked = true
    }

    private func measure(_ running: Bool) async {
        var tick = 0
        while running && !Task.isCancelled {
            try? await Task.sleep(for: .seconds(1))
            if Task.isCancelled { return }
            tick += 1
            let state: PartyPlayerState = hooks.current()
            if tick % partySyncEveryTicks == 0 && party.driving {
                party.sync(videoId: videoId, playing: state.playing, positionMs: state.positionMs, rate: state.rate, action: false)
            }
            if party.driving {
                behind = 0
            } else if let target = party.expected(videoId) {
                behind = target - state.positionMs
            } else {
                behind = 0
            }
        }
        if !Task.isCancelled { behind = 0 }
    }

    private func follow() {
        guard together, started else { return }
        guard let s = party.latest, s.videoId == videoId else { return }
        guard let target = party.expected(videoId) else { return }
        let state: PartyPlayerState = hooks.current()
        let tolerance: Int64 = s.playing ? partySeekToleranceMs : partyPauseToleranceMs
        if abs(state.positionMs - target) > tolerance { hooks.seek(target) }
        if abs(state.rate - s.rate) > 0.01 { hooks.setRate(s.rate) }
        if state.playing != s.playing { hooks.setPlaying(s.playing) }
    }

    private func settleChip() async {
        if off {
            wasOff = true
            backInSync = false
        } else if wasOff {
            wasOff = false
            backInSync = true
            try? await Task.sleep(for: .milliseconds(2500))
            if !Task.isCancelled { backInSync = false }
        }
    }

    private func showHeard() async {
        guard let newest = party.messages.last, newest.id > seen else { return }
        seen = newest.id
        if newest.mine { return }
        heard = newest
        try? await Task.sleep(for: .seconds(6))
        if !Task.isCancelled { heard = nil }
    }

    private func catchUp() {
        guard let target = party.expected(videoId) else { return }
        hooks.seek(target)
        hooks.setPlaying(party.latest?.playing ?? true)
        behind = 0
        restoreFocus()
    }
}

/// A line someone said, over the picture: the name in the accent colour, then the words.
@MainActor
private struct SaidBubble: View {
    let message: PartyMessage
    @Environment(\.moriviaTheme) private var theme

    var body: some View {
        // As wide as the words, up to the most the bubble may be; longer lines wrap.
        ViewThatFits(in: .horizontal) {
            face(lineLimit: 1).fixedSize()
            face(lineLimit: 4).frame(width: dp(520))
        }
        .frame(width: dp(520), alignment: .trailing)
    }

    private func face(lineLimit: Int) -> some View {
        let name: Text = Text(message.name + "  ").foregroundColor(theme.accent)
        let words: Text = Text(message.text).foregroundColor(.white)
        return (name + words)
            .font(MoriviaText.body)
            .lineLimit(lineLimit)
            .padding(.horizontal, dp(20))
            .padding(.vertical, dp(12))
            .background(RoundedRectangle(cornerRadius: dp(18)).fill(MoriviaColors.dialog.opacity(0.94)))
    }
}

// MARK: - Question

/// A short yes or no question about the party. "Not now" has the focus.
@MainActor
struct PartyQuestion: View {
    let title: String
    let message: String
    let yes: String
    let onYes: () -> Void
    let onNo: () -> Void
    @FocusState private var notNow: Bool

    var body: some View {
        MoriviaDialog(width: dp(600), onDismiss: onNo) {
            Text(title).font(MoriviaText.title).foregroundStyle(.white)
            Text(message).font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary)
            HStack(spacing: dp(12)) {
                CapsuleButton(yes, primary: true, action: onYes)
                CapsuleButton(L("party_not_now"), action: onNo)
                    .focused($notNow)
            }
            .padding(.top, dp(6))
        }
        .onAppear { notNow = true }
    }
}

// MARK: - Every screen

/// Watches the party from every screen: invitations and anything that went wrong. Place it once in the app,
/// over the main screens.
@MainActor
struct PartyHost: View {
    @Environment(AppModel.self) private var app

    var body: some View {
        let party: WatchParty = app.party
        let problemShown: String? = party.problem.map { partyProblemKey($0) }
        let invitationId: String? = party.invitation?.videoId
        Color.clear
            .frame(width: 0, height: 0)
            .allowsHitTesting(false)
            .accessibilityHidden(true)
            .task(id: problemShown) {
                guard let problem = party.problem else { return }
                app.showNotice(partyProblemKey(problem))
                party.problem = nil
            }
            .task(id: invitationId) {
                // Already playing or choosing a source for it: nothing to ask.
                if let invitation = party.invitation, alreadyThere(invitation) { party.invitation = nil }
            }
            .fullScreenCover(isPresented: Binding(get: { asking }, set: { if !$0 { party.invitation = nil } })) {
                invitationQuestion
                    .presentationBackground(.clear)
            }
    }

    private func alreadyThere(_ invitation: PartyTitle) -> Bool {
        let playingId: String? = app.playing.flatMap { partyVideoId($0) }
        let choosing: String? = app.streams.request?.videoId
        return invitation.videoId == playingId || invitation.videoId == choosing
    }

    private var asking: Bool {
        guard let invitation = app.party.invitation else { return false }
        return app.screen == .main && !alreadyThere(invitation)
    }

    @ViewBuilder
    private var invitationQuestion: some View {
        let party: WatchParty = app.party
        let invitation: PartyTitle? = party.invitation
        PartyQuestion(title: L("party_invite_title"), message: L("party_now", invitation?.name ?? ""),
                      yes: L("party_watch"),
                      onYes: {
                          party.invitation = nil
                          guard let invitation else { return }
                          openInvitation(invitation)
                      },
                      onNo: { party.invitation = nil })
    }

    private func openInvitation(_ invitation: PartyTitle) {
        Task {
            guard let meta = await app.addons.meta(invitation.type, invitation.titleId) else {
                app.showNotice("notice_no_details")
                return
            }
            app.playing = nil
            let video: Video? = meta.videos.first { $0.id == invitation.videoId }
            app.streams.open(meta, video)
        }
    }
}
