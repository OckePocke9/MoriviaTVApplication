import SwiftUI
import UIKit

private let favouritesGroup = "\u{1}favourites"
private let allGroup = ""

/// The Live TV tab: channels from the viewer's own sources, by group, with what is on now and next.
/// OK plays a channel; holding OK opens its guide, where it can be marked a favourite and aired programmes play
/// from the provider's archive.
struct LiveScreen: View {
    @Environment(AppModel.self) private var app
    @State private var group = allGroup
    @State private var managing = false
    // With no source yet, Add a source goes straight to adding one.
    @State private var addFirst = false
    @State private var guideFor: LiveChannel?
    // Focus goes back into the list after the player or a dialog closes, so it is never left nowhere.
    @State private var restoreKey: String?
    @FocusState private var focusedKey: String?
    @FocusState private var addFocused: Bool
    // The clock the now-and-next lines follow.
    @State private var now: Int64 = nowMs()
    // Read on entering, and again at once when a source is added or taken away.
    @State private var knownSources = -1

    var body: some View {
        let live: LiveTvStore = app.live
        VStack(alignment: .leading, spacing: 0) {
            Text(L("tab_live")).font(MoriviaText.display).foregroundStyle(.white)
                .padding(.leading, dp(48))
                .padding(.top, dp(36))
            Spacer().frame(height: dp(16))
            if live.sources.isEmpty {
                emptyPage
            } else {
                channelsPage(live)
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .task(id: live.sources.count) {
            let changed: Bool = knownSources >= 0
            knownSources = live.sources.count
            await live.refresh(force: changed)
        }
        .task {
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 30_000_000_000)
                now = nowMs()
            }
        }
        .onAppear { if restoreKey == nil { restoreKey = live.lastChannel } }
        .onChange(of: app.playing == nil) { _, closed in
            if closed, let key = live.lastChannel { restoreKey = key }
        }
        .fullScreenCover(isPresented: $managing) {
            SourcesFlow(startAdding: addFirst) {
                managing = false
                addFirst = false
                restoreKey = live.lastChannel ?? ""
                Task { await live.refresh(force: true) }
            }
            .presentationBackground(.clear)
        }
        .fullScreenCover(item: $guideFor) { channel in
            ChannelGuide(channel: channel) {
                guideFor = nil
                restoreKey = channel.key
            }
            .presentationBackground(.clear)
        }
    }

    private var emptyPage: some View {
        VStack(alignment: .leading, spacing: 0) {
            Text(L("live_empty")).font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary)
            Spacer().frame(height: dp(10))
            Text(L("live_own_sources")).font(MoriviaText.small).foregroundStyle(MoriviaColors.textTertiary)
            Spacer().frame(height: dp(20))
            // Opening the page lands on its only button, as the other pages land on their first card.
            CapsuleButton(L("live_add_source"), primary: true) {
                addFirst = true
                managing = true
            }
            .focused($addFocused)
        }
        .frame(width: dp(760), alignment: .leading)
        .padding(.leading, dp(48))
        .onAppear { addFocused = true }
    }

    private func shownChannels(_ live: LiveTvStore) -> [LiveChannel] {
        switch group {
        case allGroup: return live.channels
        case favouritesGroup: return live.favouriteChannels()
        default: return live.channels.filter { $0.group == group }
        }
    }

    @ViewBuilder
    private func channelsPage(_ live: LiveTvStore) -> some View {
        let shown: [LiveChannel] = shownChannels(live)
        let groups: [String] = live.groups()
        ScrollView(.horizontal) {
            LazyHStack(spacing: dp(10)) {
                SelectChip(text: L("streams_all"), selected: group == allGroup) { group = allGroup }
                if !live.favourites.isEmpty {
                    SelectChip(text: L("live_favourites"), selected: group == favouritesGroup) { group = favouritesGroup }
                }
                ForEach(groups, id: \.self) { g in
                    SelectChip(text: g, selected: group == g) { group = g }
                }
                // Set a little apart, like Manage lists in Library.
                Spacer().frame(width: dp(16))
                SelectChip(text: L("live_sources"), selected: false) { managing = true }
            }
            .padding(.horizontal, dp(48))
            .padding(.vertical, dp(6))
        }
        .scrollClipDisabled()
        .focusSection()
        Spacer().frame(height: dp(14))
        if live.loading && live.channels.isEmpty {
            MoriviaSpinner(size: dp(36))
                .frame(maxWidth: .infinity)
                .padding(dp(40))
        } else if shown.isEmpty {
            Text(L(live.failed ? "live_failed" : "live_no_channels"))
                .font(MoriviaText.body)
                .foregroundStyle(MoriviaColors.textSecondary)
                .padding(.leading, dp(48))
                .padding(.top, dp(12))
        } else {
            channelList(shown)
        }
    }

    private func channelList(_ shown: [LiveChannel]) -> some View {
        let restoreId: String = "\(restoreKey ?? "\u{0}")|\(shown.count)|\(managing)|\(guideFor == nil)"
        return ScrollViewReader { proxy in
            ScrollView(.vertical) {
                LazyVStack(spacing: dp(10)) {
                    ForEach(shown) { channel in
                        ChannelRow(channel: channel, now: now,
                                   onPlay: { app.playChannel(channel, in: shown) },
                                   onMenu: { guideFor = channel })
                            .focused($focusedKey, equals: channel.key)
                            .id(channel.key)
                    }
                }
                .padding(.horizontal, dp(48))
                .padding(.top, dp(4))
                .padding(.bottom, dp(48))
            }
            .scrollClipDisabled()
            .focusSection()
            .task(id: restoreId) { await restore(shown, proxy) }
        }
    }

    /// Puts focus back on the channel last played (or the first one when it is no longer shown).
    private func restore(_ shown: [LiveChannel], _ proxy: ScrollViewProxy) async {
        guard let key = restoreKey, !managing, guideFor == nil, let first = shown.first else { return }
        let target: String = shown.contains { $0.key == key } ? key : first.key
        proxy.scrollTo(target, anchor: .center)
        // The player hands focus back a moment after it closes.
        // Asked again only until it has focus, so a quick press is never pulled back.
        for _ in 0..<4 {
            try? await Task.sleep(nanoseconds: 120_000_000)
            if Task.isCancelled { return }
            if focusedKey == target { break }
            focusedKey = target
        }
        restoreKey = nil
        app.live.lastChannel = nil
    }
}

// MARK: - A channel in the list

private struct ChannelRow: View {
    let channel: LiveChannel
    let now: Int64
    let onPlay: () -> Void
    let onMenu: () -> Void
    @Environment(AppModel.self) private var app
    @Environment(\.moriviaTheme) private var theme
    @Environment(\.moriviaSurfaces) private var surfaces
    @Environment(\.moriviaReduceMotion) private var reduceMotion

    var body: some View {
        let pair: (LiveProgramme?, LiveProgramme?) = app.live.nowAndNext(channel, at: now)
        let favourite: Bool = app.live.favourites.contains(channel.key)
        FocusButton(action: onPlay, onLongPress: onMenu) { focused in
            face(focused: focused, on: pair.0, next: pair.1, favourite: favourite)
        }
    }

    private func progress(_ p: LiveProgramme) -> Double {
        let length: Int64 = max(1, p.end - p.start)
        let part: Double = Double(now - p.start) / Double(length)
        return min(1, max(0, part))
    }

    private func face(focused: Bool, on: LiveProgramme?, next: LiveProgramme?, favourite: Bool) -> some View {
        let shape = RoundedRectangle(cornerRadius: dp(14))
        let fill: Color = focused ? Color.white.opacity(0.14) : surfaces.cardRest
        let edge: Color = focused ? Color.white : restEdge(surfaces)
        return HStack(spacing: 0) {
            ZStack {
                RoundedRectangle(cornerRadius: dp(8)).fill(Color.black.opacity(0.35))
                logoOrLetters
            }
            .frame(width: dp(96), height: dp(54))
            .clipShape(RoundedRectangle(cornerRadius: dp(8)))
            Spacer().frame(width: dp(18))
            VStack(alignment: .leading, spacing: 0) {
                HStack(spacing: dp(8)) {
                    Text(channel.name).font(MoriviaText.body).foregroundStyle(.white).lineLimit(1)
                    if favourite {
                        Text("★").font(MoriviaText.small).foregroundStyle(theme.accent)
                    }
                }
                if let on {
                    Text(on.title).font(MoriviaText.small).foregroundStyle(MoriviaColors.textSecondary).lineLimit(1)
                    Spacer().frame(height: dp(6))
                    WatchBar(fraction: progress(on)).frame(width: dp(260))
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            if let next {
                Spacer().frame(width: dp(18))
                Text(startTime(next.start) + "  " + next.title)
                    .font(MoriviaText.small)
                    .foregroundStyle(MoriviaColors.textTertiary)
                    .lineLimit(1)
                    .frame(width: dp(340), alignment: .leading)
            }
        }
        .padding(.horizontal, dp(18))
        .padding(.vertical, dp(12))
        .background(shape.fill(fill))
        .overlay(shape.stroke(edge, lineWidth: dp(2)))
        .scaleEffect(focusZoom(focused, 1.02, reduce: reduceMotion))
        .animation(.easeOut(duration: focusDuration), value: focused)
    }

    @ViewBuilder
    private var logoOrLetters: some View {
        if let logo = channel.logo {
            ChannelLogo(url: logo).padding(dp(6))
        } else {
            Text(String(channel.name.prefix(3)).uppercased())
                .font(MoriviaText.body)
                .foregroundStyle(MoriviaColors.textSecondary)
        }
    }
}

/// A channel's logo, fitted inside its box rather than filling it.
private struct ChannelLogo: View {
    let url: String
    @State private var image: UIImage?

    var body: some View {
        ZStack {
            if let image {
                Image(uiImage: image).resizable().scaledToFit()
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .task(id: url) {
            if let hit = PictureCache.shared.cached(url) {
                image = hit
                return
            }
            let loaded: UIImage? = await PictureCache.shared.load(url)
            if !Task.isCancelled { image = loaded }
        }
    }
}

/// With black cards a faint edge shows where a card is; otherwise the card colour does.
private func restEdge(_ surfaces: MoriviaSurfaces) -> Color {
    surfaces.cardRest == Color.black ? Color.white.opacity(0.10) : Color.clear
}

private let shortTime: DateFormatter = {
    let f = DateFormatter()
    f.dateStyle = .none
    f.timeStyle = .short
    return f
}()

private let shortDay: DateFormatter = {
    let f = DateFormatter()
    f.locale = Locale.current
    f.dateFormat = "EEE"
    return f
}()

/// A programme's start, as the TV shows times.
private func startTime(_ at: Int64) -> String {
    shortTime.string(from: Date(timeIntervalSince1970: Double(at) / 1000))
}

private func dayName(_ at: Int64) -> String {
    shortDay.string(from: Date(timeIntervalSince1970: Double(at) / 1000))
}

// MARK: - A channel's guide

/// A channel's guide: today's programmes, the one on now marked; aired ones play from the archive.
private struct ChannelGuide: View {
    let channel: LiveChannel
    let onDismiss: () -> Void
    @Environment(AppModel.self) private var app

    var body: some View {
        let live: LiveTvStore = app.live
        let now: Int64 = nowMs()
        let programmes: [LiveProgramme] = live.programmes(channel).filter { $0.end > now - LiveParsing.dayMs }
        let favourite: Bool = live.favourites.contains(channel.key)
        var choices: [Choice] = [
            Choice(id: "play", label: L("live_watch_now")),
            Choice(id: "favourite", label: L(favourite ? "live_favourite_remove" : "live_favourite_add"))
        ]
        for (i, p) in programmes.enumerated() {
            let aired: Bool = p.end <= now
            let archive: Bool = aired && live.catchUp(channel, p) != nil
            if aired && !archive { continue }
            let detail: String?
            if now >= p.start && now < p.end {
                detail = L("live_on_now")
            } else if archive {
                detail = L("live_from_archive")
            } else {
                detail = nil
            }
            let label: String = dayName(p.start) + " " + startTime(p.start) + "  " + p.title
            choices.append(Choice(id: "p\(i)", label: label, detail: detail))
        }
        return ChoiceDialog(title: channel.name, choices: choices, selected: "play", mark: false, onDismiss: onDismiss) { key in
            onDismiss()
            pick(key, programmes)
        }
    }

    private func pick(_ key: String, _ programmes: [LiveProgramme]) {
        let live: LiveTvStore = app.live
        if key == "play" {
            app.playChannel(channel, in: live.channels)
        } else if key == "favourite" {
            live.toggleFavourite(channel.key)
        } else if key.hasPrefix("p") {
            guard let index = Int(key.dropFirst()), let p = programmes[safe: index] else { return }
            if p.end <= nowMs() {
                app.playCatchUp(channel, p)
            } else {
                app.playChannel(channel, in: live.channels)
            }
        }
    }
}

// MARK: - Sources

private enum SourcesStage: Equatable {
    case list
    case removing(LiveSource)
    case kind
    case field
}

/// The profile's sources: each can be taken away; a new one is added with its kind, address and login, typed
/// with the remote one field at a time. Nothing is sent anywhere but the source itself.
private struct SourcesFlow: View {
    let startAdding: Bool
    let onDismiss: () -> Void
    @Environment(AppModel.self) private var app
    @State private var stage: SourcesStage = .list
    @State private var kind = LiveSource.m3u
    @State private var step = 0
    @State private var name = ""
    @State private var url = ""
    @State private var user = ""
    @State private var password = ""

    init(startAdding: Bool, onDismiss: @escaping () -> Void) {
        self.startAdding = startAdding
        self.onDismiss = onDismiss
        _stage = State(initialValue: startAdding ? .kind : .list)
    }

    var body: some View {
        switch stage {
        case .list: listDialog
        case .removing(let source): removeDialog(source)
        case .kind: kindDialog
        case .field: fieldDialog.id(step)
        }
    }

    /// Opened from the empty page, finishing or leaving the steps closes everything and shows the channels.
    private func addingDone() {
        if startAdding {
            onDismiss()
        } else {
            stage = .list
        }
    }

    private var listDialog: some View {
        MoriviaDialog(width: dp(640), onDismiss: onDismiss) {
            Text(L("live_sources")).font(MoriviaText.title).foregroundStyle(.white)
            Text(L("live_own_sources")).font(MoriviaText.small).foregroundStyle(MoriviaColors.textSecondary)
            ScrollView {
                VStack(spacing: dp(8)) {
                    ForEach(app.live.sources) { s in
                        SettingRow(title: s.name, subtitle: sourceLine(s)) { stage = .removing(s) }
                    }
                }
                .padding(dp(6))
            }
            .frame(maxHeight: dp(320))
            CapsuleButton(L("live_add_source"), primary: true) { stage = .kind }
        }
    }

    private func sourceLine(_ s: LiveSource) -> String {
        let kindName: String = s.kind == LiveSource.xtream ? "Xtream Codes" : "M3U"
        let host: String = URL(string: s.url)?.host ?? s.url
        return kindName + " · " + host
    }

    private func removeDialog(_ source: LiveSource) -> some View {
        let choices: [Choice] = [Choice(id: "remove", label: L("continue_remove")), Choice(id: "keep", label: L("party_not_now"))]
        return ChoiceDialog(title: source.name, choices: choices, selected: "keep", mark: false,
                            onDismiss: { stage = .list }) { picked in
            if picked == "remove" { app.live.remove(source.id) }
            stage = .list
        }
    }

    private var kindDialog: some View {
        let choices: [Choice] = [Choice(id: LiveSource.m3u, label: L("live_kind_m3u")),
                                 Choice(id: LiveSource.xtream, label: L("live_kind_xtream"))]
        return ChoiceDialog(title: L("live_add_source"), choices: choices, selected: nil, mark: false,
                            onDismiss: addingDone) { picked in
            kind = picked
            step = 0
            name = ""
            url = ""
            user = ""
            password = ""
            stage = .field
        }
    }

    private var xtream: Bool { kind == LiveSource.xtream }
    /// Steps: name, address, then for Xtream user and password, then the guide (may be left empty).
    private var lastStep: Int { xtream ? 4 : 2 }

    private var fieldTitle: String {
        switch step {
        case 0: return L("live_field_name")
        case 1: return L(xtream ? "live_field_server" : "live_field_playlist")
        case 2: return L(xtream ? "live_field_user" : "live_field_guide")
        case 3: return L("live_field_password")
        default: return L("live_field_guide")
        }
    }

    private var fieldHint: String {
        if step == 1 || step == lastStep { return "https://" }
        return ""
    }

    private var fieldDialog: some View {
        let guideStep: Bool = step == lastStep
        let message: String? = step == 0 ? L("live_own_sources") : (guideStep ? L("live_field_guide_sub") : nil)
        return SourceFieldDialog(title: fieldTitle, message: message, hint: fieldHint,
                                 confirmLabel: L(guideStep ? "live_add_source" : "live_next"),
                                 secure: xtream && step == 3, words: step == 0 || (xtream && step == 2),
                                 allowBlank: guideStep, onDismiss: addingDone) { value in
            confirm(value, guideStep: guideStep)
        }
    }

    private func confirm(_ value: String, guideStep: Bool) {
        if step == 0 { name = value }
        if step == 1 { url = value.trimmed }
        if xtream && step == 2 { user = value }
        if xtream && step == 3 { password = value }
        if !guideStep {
            step += 1
            return
        }
        let fallbackName: String = xtream ? "Xtream" : "M3U"
        let id: String = String(UUID().uuidString.lowercased().prefix(8))
        let source = LiveSource(id: id, name: name.trimmed.isEmpty ? fallbackName : name, kind: kind, url: url,
                                user: user, password: password, guide: value.trimmed)
        app.live.add(source)
        addingDone()
    }
}

/// One line to type on the TV's keyboard: hidden for a password, and the guide may be left empty.
private struct SourceFieldDialog: View {
    let title: String
    let message: String?
    let hint: String
    let confirmLabel: String
    let secure: Bool
    let words: Bool
    let allowBlank: Bool
    let onDismiss: () -> Void
    let onConfirm: (String) -> Void
    @State private var text = ""
    @FocusState private var field: Bool

    var body: some View {
        MoriviaDialog(width: dp(560), onDismiss: onDismiss) {
            Text(title).font(MoriviaText.title).foregroundStyle(.white)
            if let message {
                Text(message).font(MoriviaText.small).foregroundStyle(MoriviaColors.textSecondary)
            }
            entry
            HStack(spacing: dp(12)) {
                CapsuleButton(confirmLabel, primary: true) {
                    if allowBlank || !text.trimmed.isEmpty { onConfirm(text) }
                }
                CapsuleButton(L("pin_cancel"), action: onDismiss)
            }
        }
        .onAppear { field = true }
    }

    @ViewBuilder
    private var entry: some View {
        if secure {
            SecureField(hint, text: $text).focused($field)
        } else {
            TextField(hint, text: $text)
                .focused($field)
                .autocorrectionDisabled()
                .textInputAutocapitalization(words ? .words : .never)
        }
    }
}

// MARK: - Home row

/// A row of the profile's favourite channels for Home.
struct LiveChannelsRow: View {
    @Environment(AppModel.self) private var app

    var body: some View {
        let favourites: [LiveChannel] = app.live.favouriteChannels()
        Group {
            if !favourites.isEmpty {
                VStack(alignment: .leading, spacing: dp(10)) {
                    Text(L("live_home_row")).font(MoriviaText.rowTitle).foregroundStyle(.white)
                        .padding(.leading, dp(48))
                    ScrollView(.horizontal) {
                        LazyHStack(spacing: dp(18)) {
                            ForEach(favourites) { channel in
                                LiveChannelCard(channel: channel) { app.playChannel(channel, in: favourites) }
                            }
                        }
                        .padding(.horizontal, dp(48))
                        .padding(.vertical, dp(8))
                    }
                    .scrollClipDisabled()
                    .focusSection()
                }
            }
        }
        .task { await app.live.refresh() }
    }
}

private struct LiveChannelCard: View {
    let channel: LiveChannel
    let onPlay: () -> Void
    @Environment(AppModel.self) private var app
    @Environment(\.moriviaSurfaces) private var surfaces
    @Environment(\.moriviaReduceMotion) private var reduceMotion

    var body: some View {
        let onNow: String = app.live.nowAndNext(channel).0?.title ?? channel.name
        FocusButton(action: onPlay) { focused in
            card(focused: focused, onNow: onNow)
        }
    }

    private func card(focused: Bool, onNow: String) -> some View {
        let shape = RoundedRectangle(cornerRadius: dp(12))
        let edge: Color = focused ? Color.white : restEdge(surfaces)
        return VStack(alignment: .leading, spacing: dp(10)) {
            ZStack {
                shape.fill(surfaces.cardRest)
                logoOrName
            }
            .frame(width: dp(220), height: dp(124))
            .clipShape(shape)
            .overlay(shape.stroke(edge, lineWidth: dp(2)))
            .scaleEffect(focusZoom(focused, 1.06, reduce: reduceMotion))
            .animation(.easeOut(duration: focusDuration), value: focused)
            Text(onNow)
                .font(MoriviaText.small)
                .foregroundStyle(focused ? Color.white : MoriviaColors.textSecondary)
                .lineLimit(1)
        }
        .frame(width: dp(220), alignment: .leading)
    }

    @ViewBuilder
    private var logoOrName: some View {
        if let logo = channel.logo {
            ChannelLogo(url: logo).padding(dp(20))
        } else {
            Text(channel.name)
                .font(MoriviaText.body)
                .foregroundStyle(.white)
                .lineLimit(2)
                .multilineTextAlignment(.center)
                .padding(dp(12))
        }
    }
}
