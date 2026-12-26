import SwiftUI

/**
 * The first time a profile is opened with an account (385): after the loading screen, what the account keeps for this profile
 * (add-ons, plugins, Library, in progress, hours watched). The numbers fade in when known; when the account cannot be asked
 * they stay dashes. Continue goes on to Essential or Advanced, Back to Who's watching (395). It also names the account and has
 * Sign out next to Continue, which asks first and signs out exactly as Settings > Account does; every profile has it (390).
 */
struct ProfileNumbers: View {
    @Environment(AppModel.self) private var app
    @FocusState private var focus: Spot?
    @State private var ask = false
    @State private var grown = false

    private enum Spot { case go, out }

    /// Five numbers since 389: the card is wide enough for each cell's name ("Continue Watching").
    private static let width = dp(620)
    private static let buttonGap = dp(14)

    var body: some View {
        ZStack {
            card
                .scaleEffect(grown ? 1 : 0.94)
                .offset(y: grown ? 0 : dp(28))
                .disabled(ask)
            if ask { question }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .onExitCommand { if !ask { app.firstPagesBack() } }
        // The card grows softly into place, as the sign-in pages' dialogs do.
        .onAppear { withAnimation(Soft.motion(0.38, delay: 0.06)) { grown = true } }
        // Continue asks for focus until it has it.
        .task { await takeFocus({ focus != nil }, { focus = .go }) }
    }

    private var card: some View {
        // Every profile of the account has Sign out (390).
        let canSignOut = app.profiles.activeId != nil
        return VStack(alignment: .leading, spacing: 0) {
            WelcomeHeading()
            Spacer().frame(height: dp(12))
            Text(L("welcome_body")).font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary)
            Spacer().frame(height: dp(6))
            // Which account it is (386); its line is kept also while no email is known, so nothing moves.
            Text(app.account.email.map { L("settings_account_signed_in", $0) } ?? " ")
                .font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary).lineLimit(1)
            Spacer().frame(height: dp(22))
            numbers
            Spacer().frame(height: dp(28))
            HStack(spacing: Self.buttonGap) {
                // The two are equally wide and fill the card's text column (395).
                let wide = canSignOut ? (Self.width - Self.buttonGap) / 2 : dp(320)
                CapsuleButton(L("account_continue"), height: dp(44), width: wide, fit: true) { app.numbersDone() }
                    .focused($focus, equals: .go)
                if canSignOut {
                    CapsuleButton(L("settings_sign_out"), height: dp(44), width: wide, fit: true) { ask = true }
                        .focused($focus, equals: .out)
                }
            }
            .focusSection()
        }
        .frame(width: Self.width, alignment: .leading)
        .padding(dp(36))
        .background(RoundedRectangle(cornerRadius: dp(24)).fill(MoriviaColors.dialog.opacity(0.97)))
    }

    /**
     * Room for the five numbers from the first frame, each fading in when known; Continue works before they come. What this TV
     * has counted for the profile (389) comes first; until then the account's own numbers, and a number counted later fades in
     * where the account's stood. Hours watched: this TV's count, else the account's own (390). Continue Watching stays a dash
     * until this TV has counted its row (395): the account counts started episodes, the row shows each title once.
     */
    private var numbers: some View {
        let counts = app.entryCounts
        let here = app.profileTotals
        let service = app.trakt.connected || app.simkl.connected || app.mdblist.connected
        let shown: [(String, Int?)] = [
            ("addons_title", here.addons ?? counts?.addons),
            ("plugins_title", here.plugins ?? counts?.plugins),
            ("tab_library", ProfileTotals.libraryShown(counted: here.library, account: counts?.library, guestTitles: app.entryGuestTitles)),
            ("continue_title", here.progress),
            ("numbers_hours_watched", FirstEntry.hoursShown(counted: here.hours ?? app.entryHours, accountWatched: counts?.watched,
                                                            watchedHere: app.history.watchedCount, anyService: service)),
        ]
        // The five stand with the same visible gap between them (390), each as wide as its own name or number.
        return EvenGaps {
            ForEach(shown, id: \.0) { label, number in
                NumberCell(label: L(label), number: number)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    /// The same question as Sign out in Settings > Account: one press of OK never signs the TV out by itself.
    private var question: some View {
        ChoiceDialog(title: L("account_sign_out_title"),
                     choices: [Choice(id: "cancel", label: L("editor_cancel")), Choice(id: "out", label: L("settings_sign_out"))],
                     selected: "cancel", mark: false, message: L("account_sign_out_body"),
                     onDismiss: closed,
                     onPick: { picked in
                         closed()
                         if picked == "out" { app.signOutHere() }
                     })
    }

    private func closed() {
        ask = false
        Task { @MainActor in await takeFocus({ focus != nil }, { focus = .out }) }
    }
}

/// "Welcome back, name" for a profile that was on the account at sign-in, "Welcome, name" for one made later (395). A long
/// name makes the whole line smaller until it fits; it keeps the height of its full size, so nothing under it moves.
private struct WelcomeHeading: View {
    @Environment(AppModel.self) private var app
    /// The words the page came with: while it fades out after Sign out they stay.
    @State private var kept = ""

    /// The longest name in the longest language still fits at this part of the size.
    private static let smallest = 12.0 / 28.0

    var body: some View {
        let now = app.profiles.active.map { L(app.welcome.isBack($0.id) ? "welcome_back_name" : "welcome_name", ownDirection($0.name)) }
        Text(" ")
            .font(MoriviaText.display)
            .frame(maxWidth: .infinity)
            .overlay(alignment: .leading) {
                Text(now ?? kept)
                    .font(MoriviaText.display)
                    .foregroundStyle(.white)
                    .lineLimit(1)
                    .minimumScaleFactor(Self.smallest)
                    .accessibilityAddTraits(.isHeader)
            }
            .onChange(of: now, initial: true) { _, words in if let words { kept = words } }
    }
}

/// One number over its name; a screen reader says the two together (395).
private struct NumberCell: View {
    let label: String
    let number: Int?

    var body: some View {
        VStack(alignment: .leading, spacing: dp(2)) {
            ZStack(alignment: .leading) {
                Text(number.map(String.init) ?? "–")
                    .font(MoriviaText.title)
                    .foregroundStyle(number == nil ? MoriviaColors.textTertiary : .white)
                    .fixedSize()
                    .id(number)
                    .transition(.opacity)
            }
            .animation(Soft.motion(), value: number)
            // A long name in some languages takes a second line rather than being cut (389).
            Text(label).font(MoriviaText.small).foregroundStyle(MoriviaColors.textSecondary).lineLimit(2)
        }
        .layoutValue(key: LeastWidth.self, value: longestWord)
        .accessibilityElement(children: .combine)
    }

    private var longestWord: CGFloat {
        let font = MoriviaFonts.uiFont(MoriviaFonts.inter, size: dp(13), weight: 400)
        return label.split(separator: " ").map { textWidth(String($0), font) }.max().map { $0.rounded(.up) } ?? 0
    }
}

private struct LeastWidth: LayoutValueKey { static let defaultValue: CGFloat = 0 }

/**
 * The numbers page's row (390): each cell as wide as it needs, the same gap between every two, the first at the start and the
 * last at the end. When the names do not fit side by side the widest give up width first and wrap.
 */
struct EvenGaps: Layout {
    /// The least gap kept between two of the numbers when their names are long.
    private static let leastGap = dp(16)

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout Void) -> CGSize {
        let widths = widths(subviews, proposal.width)
        let height = zip(subviews, widths).map { $0.sizeThatFits(ProposedViewSize(width: $1, height: nil)).height }.max() ?? 0
        return CGSize(width: proposal.width ?? widths.reduce(0, +), height: height)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout Void) {
        let widths = widths(subviews, bounds.width)
        let gap = widths.count > 1 ? max(0, bounds.width - widths.reduce(0, +)) / CGFloat(widths.count - 1) : 0
        var x = bounds.minX
        for (cell, width) in zip(subviews, widths) {
            cell.place(at: CGPoint(x: x, y: bounds.minY), anchor: .topLeading, proposal: ProposedViewSize(width: width, height: nil))
            x += width + gap
        }
    }

    private func widths(_ cells: Subviews, _ total: CGFloat?) -> [CGFloat] {
        let natural = cells.map { $0.sizeThatFits(.unspecified).width.rounded(.up) }
        guard let total, total.isFinite else { return natural }
        return Self.widths(natural: natural, total: total, leastGap: Self.leastGap, least: cells.map { $0[LeastWidth.self] })
    }

    /**
     * The cells' widths: their own [natural] widths when they fit in [total] with at least [leastGap] between them; else the
     * widest are made narrower, all to one width, until they fit; none narrower than its longest word ([least], 395) while the
     * others can give the room.
     */
    static func widths(natural: [CGFloat], total: CGFloat, leastGap: CGFloat, least: [CGFloat]) -> [CGFloat] {
        guard let widest = natural.max() else { return natural }
        let room = max(total - leastGap * CGFloat(natural.count - 1), CGFloat(natural.count))
        if natural.reduce(0, +) <= room { return natural }
        let floors = least.reduce(0, +)
        let keepsWords = floors >= 1 && floors <= room
        func cut(_ most: CGFloat) -> [CGFloat] {
            zip(natural, least).map { own, word in max(min(own, most), keepsWords ? min(own, word) : 0) }
        }
        var most = widest
        while most > 1 && cut(most).reduce(0, +) > room { most -= 1 }
        return cut(most)
    }
}
