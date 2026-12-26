import SwiftUI
import CoreImage.CIFilterBuiltins

/// One page of the sign-in pages: coming in ([come]) once it is built, and fading out ([stay]) when it is left.
private struct SignInPage: Identifiable, Equatable {
    let screen: Screen
    /// How far it has come in, 0 to 1.
    var come: Double
    /// 1 while it is the page on show, gliding to 0 as it goes.
    var stay = 1.0

    var id: String {
        switch screen {
        case .signInQr: return "qr"
        case .signUpQr: return "signup"
        case .signInEmail(let signUp): return signUp ? "email-signup" : "email"
        default: return "menu"
        }
    }
}

/**
 * The start menu and the pages behind it, over one wall of posters that keeps gliding while the pages change: the page
 * leaving fades out as the next one fades in and settles into place.
 */
struct SignInPages: View {
    @Environment(AppModel.self) private var app
    /// After signing in the screen is no longer a sign-in page; the last one stays while this fades away.
    @State private var last: Screen = .signInMenu
    @State private var pages: [SignInPage] = []

    var body: some View {
        let dialog = last != .signInMenu
        ZStack {
            MoriviaColors.background.ignoresSafeArea()
            ZStack {
                if app.wallPosters.count >= PosterWall.columns {
                    // One that comes while the page shows fades in behind its words (397).
                    PosterWall(posters: app.wallPosters).transition(.opacity)
                }
            }
            .animation(SignInTiming.motion(SignInTiming.wallIn), value: app.wallPosters.isEmpty)
            SignInShades(dialog: dialog)
            ForEach(pages) { page in
                pageView(page.screen)
                    .environment(\.signInCome, page.come)
                    .environment(\.signInStay, page.stay)
                    .fadedWhole(page.stay)
                    .opacity(max(page.come, barelyThere))
                    // A page on its way out takes no focus and no presses (377): a press while it fades goes to the page coming
                    // in, never to the one leaving.
                    .disabled(page.screen != last || !app.screen.signIn)
                    .transition(.identity)
            }
            SignedOutNotice()
        }
        .ignoresSafeArea()
        // One page on its way to the next: Back before the next one has focus goes back, and never out of the app (397).
        .onExitCommand(perform: pages.count > 1 || last != .signInMenu ? backOnTheWay : nil)
        .onChange(of: app.screen) { _, now in if now.signIn { show(now) } }
        .onAppear {
            // The first page is there at once; what is above it brings it in.
            last = app.screen.signIn ? app.screen : .signInMenu
            pages = [SignInPage(screen: last, come: 1)]
            // The wall glides for as long as a sign-in page is up: the TV does not start its screensaver here.
            UIApplication.shared.isIdleTimerDisabled = true
        }
        .onDisappear { UIApplication.shared.isIdleTimerDisabled = false }
        .task { await app.keepWall() }
        // A code to sign in with is made while the menu is up, so the QR code is there the moment its page opens. It
        // is kept fresh while the menu is up (a few codes at most while nobody presses anything).
        .task(id: app.screen == .signInMenu) {
            let onMenu: Bool = app.screen == .signInMenu
            app.prefetchTvLogin(active: true)
            while onMenu && !Task.isCancelled {
                try? await Task.sleep(for: TvCodeAhead.checkEvery)
                if Task.isCancelled { return }
                app.prefetchTvLogin()
            }
        }
    }

    /// Back while the page asked for last is still coming in: the page before it comes back, as with Back on the page itself.
    private func backOnTheWay() {
        guard pages.count > 1 else { return }
        switch app.screen {
        case .signInQr, .signUpQr: if app.signInFromApp { app.backFromSignIn() } else { app.screen = .signInMenu }
        case .signInEmail(let signUp):
            FromEmail.back = true
            app.screen = signUp ? .signUpQr : .signInQr
        default: break
        }
    }

    /// The page left fades out while [now] is built unseen and then comes in, only as fast as frames are drawn (395). One
    /// still on its way out when it is asked for again comes back from where it stands.
    private func show(_ now: Screen) {
        guard now != last else { return }
        last = now
        let next = SignInPage(screen: now, come: 0)
        if !pages.contains(where: { $0.id == next.id }) { atOnce { pages.append(next) } }
        withAnimation(SignInTiming.motion(SignInTiming.pageOut)) {
            for index in pages.indices where pages[index].id != next.id { pages[index].stay = 0 }
        }
        withAnimation(SignInTiming.motion(SignInTiming.pageIn)) {
            for index in pages.indices where pages[index].id == next.id { pages[index].stay = 1 }
        }
        Task {
            // Only a few frames: the motion takes late ones as they come, and the page never lags behind the keyboard.
            await Frames.next(SignInTiming.pageBuildFrames)
            withAnimation(Soft.steady(SignInTiming.pageIn)) {
                for index in pages.indices where pages[index].id == next.id { pages[index].come = 1 }
            }
            try? await Task.sleep(for: SignInTiming.settle)
            // Faded out: taken away, unless the viewer has come back to it.
            atOnce { pages.removeAll { $0.stay == 0 && $0.screen != last } }
        }
    }

    @ViewBuilder private func pageView(_ page: Screen) -> some View {
        switch page {
        case .signInQr: SignInQrScreen(signUp: false)
        case .signUpQr: SignInQrScreen(signUp: true)
        case .signInEmail(let signUp): EmailSignInScreen(signUp: signUp)
        default: SignInMenuScreen()
        }
    }
}

private struct SignInComeKey: EnvironmentKey { static let defaultValue = 1.0 }
private struct SignInStayKey: EnvironmentKey { static let defaultValue = 1.0 }

extension EnvironmentValues {
    /// How far the sign-in page around this has come in, for its movement.
    fileprivate var signInCome: Double {
        get { self[SignInComeKey.self] }
        set { self[SignInComeKey.self] = newValue }
    }
    /// How much of the sign-in page around this is left as it goes.
    fileprivate var signInStay: Double {
        get { self[SignInStayKey.self] }
        set { self[SignInStayKey.self] = newValue }
    }
}

enum SignInTiming {
    static let pageIn = 0.38
    static let pageOut = 0.24
    /// The frames a page is given to be built, unseen, before it starts to come in.
    static let pageBuildFrames = 3
    static let soft = 0.34
    /// The wall coming in behind a page that already shows.
    static let wallIn = 0.9
    /// After this the page that was left has faded out and been taken away.
    static let settle: Duration = .milliseconds(460)
    /// The shades over the wall as a dialog opens or closes: slower than the pages, so the wall's light changes softly.
    static let shade = 0.62
    static let shadeOut = 0.76
    static let shadeLag = 0.12
    static let shadeBackLag = 0.06

    /// Fast out, slow in: the curve every sign-in page moves with.
    static func motion(_ duration: Double, delay: Double = 0) -> Animation {
        Animation.timingCurve(0.4, 0, 0.2, 1, duration: duration).delay(delay)
    }

    /// Fast out, linear in.
    static func outLinear(_ duration: Double, delay: Double = 0) -> Animation {
        Animation.timingCurve(0.4, 0, 1, 1, duration: duration).delay(delay)
    }
}

/**
 * "You were signed out", after the account ended without the viewer signing out (376): a
 * moment after the start menu has settled it fades in at the bottom, stays about three seconds and fades out. It takes
 * no room, so nothing on the menu moves.
 */
private struct SignedOutNotice: View {
    @Environment(AppModel.self) private var app
    @State private var shown = false

    var body: some View {
        NoticePill(text: L("account_signed_out_notice"))
            .opacity(shown ? 1 : 0)
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottom)
            .padding(.bottom, dp(36))
            .allowsHitTesting(false)
            .accessibilityHidden(!shown)
            .task(id: app.signedOutNotice) {
                guard app.signedOutNotice else {
                    hide()
                    return
                }
                // Only on the start menu itself, once it has stood there for a moment (397): never over a code page opened
                // meanwhile, nor under a page still fading away.
                repeat { await until { Self.menuStands(app) } } while await until(Self.after) { !Self.menuStands(app) }
                if Task.isCancelled { return }
                withAnimation(SignInTiming.motion(SignInTiming.pageIn)) { shown = true }
                await until(Self.shownFor) { app.screen != .signInMenu }
                if Task.isCancelled { return }
                hide()
                app.signedOutNotice = false
            }
    }

    private static func menuStands(_ app: AppModel) -> Bool {
        app.screen == .signInMenu && !RootFade.shared.fading && !RootFade.shared.coverUp
    }

    private func hide() {
        withAnimation(SignInTiming.motion(SignInTiming.pageOut + 0.12)) { shown = false }
    }

    private static let after: Int64 = 1_500
    private static let shownFor: Int64 = 3_200
}

/**
 * The two shades over the wall belong to no page: the menu's (dark under its words) and the dialogs' (dim all over).
 * Opening a dialog its shade comes first and the menu's goes under it; closing, the menu's comes back first. The two
 * cross slowly and overlap, so the wall never shows brighter in between and its light changes softly.
 */
private struct SignInShades: View {
    let dialog: Bool

    var body: some View {
        let dimMotion: Animation = dialog
            ? SignInTiming.motion(SignInTiming.shade)
            : SignInTiming.outLinear(SignInTiming.shade, delay: SignInTiming.shadeBackLag)
        let menuMotion: Animation = dialog
            ? SignInTiming.motion(SignInTiming.shadeOut, delay: SignInTiming.shadeLag)
            : SignInTiming.motion(SignInTiming.shade)
        ZStack {
            // Solid under the words on the left, open over the posters on the right.
            LinearGradient(stops: [
                .init(color: MoriviaColors.background, location: 0),
                .init(color: MoriviaColors.background.opacity(0.96), location: 0.34),
                .init(color: MoriviaColors.background.opacity(0.70), location: 0.62),
                .init(color: MoriviaColors.background.opacity(0.34), location: 1),
            ], startPoint: .leading, endPoint: .trailing)
            .opacity(dialog ? 0 : 1)
            .animation(menuMotion, value: dialog)
            LinearGradient(colors: [MoriviaColors.background.opacity(0.72), MoriviaColors.background.opacity(0.94)],
                           startPoint: .top, endPoint: .bottom)
            .opacity(dialog ? 1 : 0)
            .animation(dimMotion, value: dialog)
        }
        .ignoresSafeArea()
        .allowsHitTesting(false)
    }
}

// MARK: - Start menu

/// Start menu: Sign In, Continue without account, Sign Up, beside a slowly gliding wall of posters.
struct SignInMenuScreen: View {
    @Environment(AppModel.self) private var app
    @FocusState private var focused: Int?
    @Environment(\.signInCome) private var come
    @Environment(\.signInStay) private var stay
    @Environment(\.layoutDirection) private var direction
    @State private var settled = false
    /// Counts the entries to the menu; a Back while it still faded out brings this same menu back, a new entry too.
    @State private var entry = 0
    /// The button asked for on entry: the one the viewer came by.
    @State private var asked: Int?
    /// The viewer has moved since the menu was entered: focus is theirs and is never asked for again behind them.
    @State private var moved = false

    var body: some View {
        // The words come in from the edge they stand at, also when the page is mirrored (395).
        let edge: CGFloat = direction == .rightToLeft ? 1 : -1
        ZStack(alignment: .leading) {
            VStack(alignment: .leading, spacing: 0) {
                MoriviaWordmark(markSize: startMarkSize, textSize: startMarkText)
                Spacer().frame(height: dp(30))
                Text(L("signin_headline"))
                    .font(MoriviaText.jakarta(38))
                    .lineSpacing(dp(50 - 38))
                    .foregroundStyle(.white)
                    // Room above the first line, so the dot of an i is not cut off.
                    .padding(.top, dp(6))
                Spacer().frame(height: dp(12))
                Text(L("signin_subline"))
                    .font(MoriviaFonts.font(MoriviaFonts.inter, size: dp(15), weight: 400))
                    .lineSpacing(dp(22 - 15))
                    .foregroundStyle(MoriviaColors.textSecondary)
                Spacer().frame(height: dp(32))
                VStack(alignment: .leading, spacing: dp(12)) {
                    ForEach(Array(["signin_sign_in", "signin_guest", "signin_sign_up"].enumerated()), id: \.offset) { index, label in
                        // In a long language the words get smaller instead of being cut (395).
                        CapsuleButton(L(label), width: dp(320), fit: true) {
                            switch index {
                            case 0: app.screen = .signInQr
                            case 1: app.continueAsGuest()
                            default: app.screen = .signUpQr
                            }
                        }
                        .focused($focused, equals: index)
                    }
                }
                .focusSection()
                // From the first moment the buttons can take focus, the one the viewer came by has it (377).
                .defaultFocus($focused, min(max(app.signInFocus, 0), 2))
            }
            .frame(width: dp(450), alignment: .leading)
            .padding(.leading, dp(64))
            .offset(x: edge * dp(450) * CGFloat(1 - come) / 12)
            .offset(x: edge * dp(450) * CGFloat(1 - stay) / 16)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .leading)
        .onAppear { enter() }
        // Back pressed while the menu still faded out brings it back before it was gone: a new entry too.
        .onChange(of: app.screen == .signInMenu) { _, now in
            if now { enter() } else { settled = false }
        }
        .task(id: entry) {
            guard entry > 0 else { return }
            try? await Task.sleep(for: SignInTiming.settle)
            if Task.isCancelled { return }
            // A dialog opened meanwhile: nothing here is asked for.
            if app.screen.signIn && app.screen != .signInMenu { return }
            let want = asked ?? min(max(app.signInFocus, 0), 2)
            // Asked for again only when the viewer has not moved: an Up or Down pressed meanwhile is never undone
            // (377). Focus otherwise falls on the first button when the page left behind is gone.
            if !moved && focused != want { focused = want }
            app.signInFocus = focused ?? want
            settled = true
        }
        .onChange(of: focused) { old, now in
            // From one button to another that the menu did not ask for: the viewer moved.
            if let old, let now, old != now, now != asked { moved = true }
            if settled || moved, let now {
                app.signInFocus = now
                // Someone is at the TV: the code made ahead is kept fresh again.
                app.prefetchTvLogin(active: true)
            }
        }
    }

    /// Focus lands on the way the viewer came in or left by: Continue without account after a guest signs out.
    private func enter() {
        let want = min(max(app.signInFocus, 0), 2)
        settled = false
        moved = false
        asked = want
        focused = want
        entry += 1
    }
}

// MARK: - Poster wall


/**
 * The wall behind every sign-in page: the films most watched right now, gliding down to the right. A film comes
 * in at the top left and leaves at the bottom right (mirrored in right-to-left). Where the wall stands follows the clock, not
 * the app, so it has moved on while the app was closed and never starts over.
 */
struct PosterWall: View {
    let posters: [String]

    static let columns = 8
    private static let poster = dp(150)
    private static let gap = dp(16)
    /// How far the wall glides to the right in a second.
    private static let speed = dp(9)

    var body: some View {
        if posters.count >= Self.columns {
            let rows = posters.count / Self.columns
            let stepX = Self.poster + Self.gap
            let stepY = Self.poster * 1.5 + Self.gap
            // One poster down for each poster to the right: a straight line from corner to corner.
            let speedY = Self.speed * (stepY / stepX)
            let tileWidth = stepX * CGFloat(Self.columns)
            let tileHeight = stepY * CGFloat(rows)
            TimelineView(.animation) { context in
                let seconds = context.date.timeIntervalSince1970
                ZStack(alignment: .topLeading) {
                    ForEach(0..<(rows * Self.columns), id: \.self) { index in
                        let homeX = CGFloat(index % Self.columns) * stepX
                        let homeY = CGFloat(index / Self.columns) * stepY
                        let x = (homeX + CGFloat(seconds) * Self.speed).truncatingRemainder(dividingBy: tileWidth) - stepX
                        let y = (homeY + CGFloat(seconds) * speedY).truncatingRemainder(dividingBy: tileHeight) - stepY
                        WallPoster(url: posters[index], width: Self.poster, height: Self.poster * 1.5)
                            .offset(x: x, y: y)
                    }
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
            }
            .allowsHitTesting(false)
            .ignoresSafeArea()
        }
    }
}

/// One poster of the wall. Grey only until the picture is there: a fill under every poster is not drawn for nothing.
private struct WallPoster: View {
    let url: String
    let width: CGFloat
    let height: CGFloat
    @State private var loaded = false

    var body: some View {
        ZStack {
            if !loaded {
                MoriviaColors.glassRest
            }
            // The grey goes once the picture has faded in over it.
            CachedPicture(url: url, onLoaded: {
                withAnimation(.easeOut(duration: 0.2).delay(0.2)) { loaded = true }
            })
        }
        .frame(width: width, height: height)
        .clipShape(RoundedRectangle(cornerRadius: dp(10)))
        .onChange(of: url) { _, _ in loaded = false }
    }
}

// MARK: - Sign in with a code

/// Every sign-in page is a dialog over the dimmed poster wall; the dialog grows softly into place.
/// The dim over the wall is `SignInPages`'s, shared by every dialog, so it stays put while one gives way to another.
private struct SignInBackdrop<Content: View>: View {
    @ViewBuilder let content: () -> Content
    @Environment(\.signInCome) private var come
    @Environment(\.signInStay) private var stay
    @State private var height: CGFloat = 0

    var body: some View {
        ZStack {
            content()
                .padding(dp(36))
                .background(RoundedRectangle(cornerRadius: dp(24)).fill(MoriviaColors.dialog.opacity(0.97)))
                .background(GeometryReader { room in Color.clear.onAppear { height = room.size.height } })
                .scaleEffect(0.94 + 0.06 * come)
                .offset(y: height * CGFloat(1 - come) / 14)
                .scaleEffect(0.97 + 0.03 * stay)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }
}

/**
 * Takes the room of one line whatever [content] needs: a second line of it is drawn on below, over room that is empty then,
 * so nothing after it moves (386). A screen reader reads [spoken] out once each time it changes (395).
 */
private struct OneLineRoom<Content: View>: View {
    let font: Font
    var spoken: String? = nil
    @ViewBuilder let content: () -> Content

    var body: some View {
        Text(" ").font(font).hidden()
            .frame(maxWidth: .infinity, alignment: .leading)
            .overlay(alignment: .topLeading) {
                ZStack(alignment: .topLeading) { content() }
                    .lineLimit(2)
                    .fixedSize(horizontal: false, vertical: true)
            }
            .announced(spoken)
    }
}

extension SignInError {
    /// The words a sign-in page shows for what went wrong (386).
    var text: String {
        switch self {
        case .noNetwork: return L("account_no_network")
        case .timedOut: return L("account_timed_out")
        case .tooMany: return L("account_too_many")
        case .notConfirmed: return L("account_not_confirmed")
        case .exists: return L("account_exists")
        case .weakPassword: return L("account_weak_password")
        case .signupClosed: return L("account_signup_closed")
        case .wrong: return L("account_wrong")
        case .signupRefused: return L("account_signup_refused")
        case .failed: return L("account_failed")
        }
    }

    /// What went wrong on a code page (388): no email or password is typed there, so a refusal never says they were wrong; it
    /// says the sign-in did not work instead.
    static func onCodePage(_ e: Error) -> SignInError {
        let error = of(e, signUp: false)
        return error == .wrong ? .failed : error
    }
}

/// Set when Email and password goes back to its code page, which then puts focus on Email and password (387).
@MainActor private enum FromEmail { static var back = false }

enum QrPhase { case loading, waiting, approved, expired, failed, notConfigured }

private let errorColor = Color(hex: 0xFF8A8A)

/**
 * Sign In: a QR code and a short code the viewer approves on morivia.app, with a five-minute countdown.
 * Sign Up is the same page; its QR code opens the site's page for a new account, with the code along.
 */
struct SignInQrScreen: View {
    let signUp: Bool
    @Environment(AppModel.self) private var app
    @Environment(\.scenePhase) private var scenePhase
    @State private var attempt = 0
    @State private var login: TvLogin?
    @State private var phase: QrPhase = .loading
    @State private var now = TvCode.now()
    /// What the last failure was (386): the page says it in its own words instead of one general error.
    @State private var problem: SignInError?
    /// The code made ahead, taken once when the page opens.
    @State private var ahead: TvLogin?
    @State private var took = false
    @State private var renewal = CodeRenewal()
    /// The code on screen: when the page stops showing it (a new code, Back, Email and password, the page closing) it
    /// goes from the server, unless it was just approved.
    @State private var shown: TvLogin?
    /// The time each code last showed, so the line of a code going away keeps its own time while the new one fades in at its
    /// full five minutes (387): the countdown starts again in one soft change, not with a jump.
    @State private var lastTimes: [String: Int64] = [:]
    @State private var focusedOnce = false
    /// Back from Email and password lands on Email and password, not on New code (387).
    @State private var fromEmail = false
    @FocusState private var focus: Int?

    private static let codeTries = 3
    /// Unanswered questions about the code in a row before the page says the server cannot be reached.
    private static let pollFailures = 20
    private static let busy = "busy"
    private static let tryAgainAfter: Duration = .milliseconds(900)

    private var remaining: Int64 { max((login?.expiresAtMs ?? 0) - now, 0) }
    /// At 00:00 the page waits a moment for the next code instead of saying it ran out, while one comes by itself.
    private var expired: Bool {
        phase == .expired || (phase == .waiting && login != nil && remaining == 0 && renewal.count >= CodeRenewal.max)
    }
    /// Approved on the phone, nothing on the page changes (390): the code, its time and the buttons stand as they are until
    /// the page goes softly on to Who's watching.
    private var quiet: Bool { phase == .waiting || phase == .approved }

    var body: some View {
        SignInBackdrop {
            HStack(alignment: .center, spacing: dp(40)) {
                codeBox
                VStack(alignment: .leading, spacing: 0) {
                    Text(L(signUp ? "account_signup_qr_title" : "account_qr_title"))
                        .font(MoriviaText.display).foregroundStyle(.white)
                    Text(L(signUp ? "account_signup_qr_steps" : "account_qr_steps", pageName))
                        .font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary)
                        .padding(.top, dp(12))
                    codeLetters.padding(.top, dp(22))
                    statusLine.padding(.top, dp(10))
                    buttons.padding(.top, dp(20))
                }
                .frame(width: dp(400), alignment: .leading)
            }
        }
        .onExitCommand {
            // Approved, the sign-in goes on to its profiles: Back would only lose it (397).
            if phase == .approved { return }
            if app.signInFromApp { app.backFromSignIn() } else { app.screen = .signInMenu }
        }
        .task(id: attempt) { await run() }
        .task(id: login?.code) {
            while let code = login?.code, !Task.isCancelled {
                now = TvCode.now()
                lastTimes[code] = remaining
                try? await Task.sleep(for: .milliseconds(500))
            }
        }
        .onChange(of: phase) { _, now in placeFocus(now) }
        .onAppear {
            fromEmail = FromEmail.back
            FromEmail.back = false
            _ = takeAhead()
            placeFocus(phase)
        }
        .onDisappear {
            if let left = shown, TvCodeAhead.dropOnLeave(approved: phase == .approved) { app.dropTvLogin(left) }
            shown = nil
        }
    }

    /// The code as a picture. It fades in when it is ready.
    private var codeBox: some View {
        let code: String? = !expired && quiet ? login.map { signUp ? $0.signUpUrl : $0.webUrl } : nil
        let inBox: String = code ?? (phase == .loading ? Self.busy : "")
        return ZStack {
            RoundedRectangle(cornerRadius: dp(18)).fill(code != nil ? Color.white : MoriviaColors.glassRest)
            ZStack {
                if inBox == Self.busy {
                    MoriviaSpinner()
                } else if !inBox.isEmpty {
                    QrCode(text: inBox)
                }
            }
            .id(inBox)
            .transition(.opacity)
            .padding(dp(18))
        }
        .frame(width: dp(264), height: dp(264))
        .animation(SignInTiming.motion(SignInTiming.soft), value: inBox)
    }

    /// The code in letters.
    private var codeLetters: some View {
        // A code nobody asks the account about any more, as no new one came, goes like one that ran out (395).
        let over = expired || (phase == .failed && login != nil)
        let letters = over ? "— — —" : (login?.code ?? " ")
        return ZStack(alignment: .leading) {
            // The server's codes can be long; those are set smaller so they stay on one or two lines.
            Text(verbatim: letters)
                .font(MoriviaText.jakarta(letters.count > 24 ? 17 : letters.count > 10 ? 20 : 40))
                .tracking(letters.count > 10 ? dp(1) : dp(6))
                .foregroundStyle(.white)
                .id(letters)
                .transition(.opacity)
        }
        .animation(SignInTiming.motion(SignInTiming.soft), value: letters)
    }

    /// The validity time while the code is valid, or what went wrong. It crosses softly when its words change, never as the
    /// time runs.
    private var statusLine: some View {
        let at: QrPhase = expired ? .expired : phase == .approved ? .waiting : phase
        let line: String
        var key = "\(at)"
        var wrong = false
        var spoken: String?
        switch at {
        case .notConfigured:
            line = L("account_not_configured")
            wrong = true
            spoken = line
        case .failed:
            line = problem?.text ?? L("account_failed")
            key = "failed \(line)"
            wrong = true
            spoken = line
        case .expired:
            line = L("account_qr_expired")
            spoken = line
        case .waiting, .approved:
            line = L("account_qr_valid", Self.clock(remaining))
            key = "code \(login?.code ?? "")"
            // Said when the state changes, never the running time (395): the new code letter by letter, or that it was approved.
            spoken = phase == .approved ? L("account_connected_title") : login?.code.map(String.init).joined(separator: " ")
        case .loading: line = " "
        }
        return OneLineRoom(font: MoriviaText.body, spoken: spoken) {
            StatusWords(line: line, key: key, wrong: wrong)
                .animation(SignInTiming.motion(SignInTiming.soft), value: key)
        }
    }

    private var buttons: some View {
        // A new code can be asked for at any time, also while this one still counts down. The button keeps its place while
        // there is no code to replace and fades in and out there, so nothing jumps.
        let renew = expired || phase == .failed || quiet || phase == .loading
        return VStack(spacing: dp(10)) {
            CapsuleButton(L("account_qr_new"), height: dp(44), width: dp(320), fit: true) {
                // Approved, the sign-in goes on: the button stays as it was but asks for nothing.
                guard renew, phase != .approved else { return }
                renewal.onManual()
                attempt += 1
            }
            .opacity(renew ? 1 : 0)
            .disabled(!renew)
            .animation(SignInTiming.motion(SignInTiming.soft), value: renew)
            .focused($focus, equals: 0)
            CapsuleButton(L("account_use_email"), height: dp(44), width: dp(320), fit: true) {
                guard phase != .approved else { return }
                app.screen = .signInEmail(signUp: signUp)
            }
            .focused($focus, equals: 1)
        }
        .frame(width: dp(320))
    }

    static func clock(_ ms: Int64) -> String {
        let seconds = (ms + 999) / 1000
        return String(format: "%02d:%02d", Int(seconds / 60), Int(seconds % 60))
    }

    private func placeFocus(_ at: QrPhase) {
        if let button = Self.focus(at, opening: !focusedOnce, fromEmail: fromEmail) { focus = button }
        focusedOnce = true
    }

    /// The button focus goes to: on opening, and when no code could be made or the last one ran out, New code (0); without a
    /// server there is no code to ask for, so Email and password (1). nil: it stays where the viewer has it, also as one code
    /// gives way to the next (397).
    static func focus(_ at: QrPhase, opening: Bool, fromEmail: Bool) -> Int? {
        switch at {
        case .notConfigured: 1
        case .failed, .expired: 0
        default: opening ? (fromEmail ? 1 : 0) : nil
        }
    }

    /// The page without its code, for typing on a phone or computer.
    private var pageName: String {
        guard let url = login?.webUrl else { return "morivia.app" }
        var page = url.substringAfter("://")
        page = page.substringBefore("?").substringBefore("#")
        while page.hasSuffix("/") { page.removeLast() }
        return page
    }

    /// Takes the code made ahead, once: the page then opens with it, waiting, and its countdown at five minutes.
    private func takeAhead() -> TvLogin? {
        guard !took else { return nil }
        took = true
        guard let ready = app.takeTvLogin() else { return nil }
        ahead = ready
        shown = ready
        login = ready
        now = TvCode.now()
        phase = .waiting
        return ready
    }

    /// The code on screen goes from the server; the page no longer shows it.
    private func dropShown() {
        if let left = shown { app.dropTvLogin(left) }
        shown = nil
    }

    /// The code on screen has run out: on screen the next one comes by itself with the same soft change as "New code", while
    /// renewals are left; the last code of the row goes from the server and the page says so.
    private func ranOut() {
        if renewal.onExpired(onScreen: scenePhase == .active) {
            attempt += 1
        } else {
            dropShown()
            phase = .expired
        }
    }

    private func run() async {
        let account = app.account
        // A new code (pressed, or the one before ran out) is the one kept ready when there is one, so the change is at
        // once (387); the next is then made ahead for the time after, one request per code as before.
        let taken = attempt == 0 ? takeAhead() ?? ahead : app.takeTvLogin()
        var current: TvLogin? = taken
        // A code on screen stays there until the next one has come, and then the two cross softly: the QR, the code
        // and its time change once, with no empty box or spinner in between.
        let swapping = current == nil && login != nil && phase == .waiting
        if current == nil && !swapping {
            login = nil
            guard account.server.configured else { phase = .notConfigured; return }
            phase = .loading
        }
        problem = nil
        // Opened while a code made ahead is on its way (395): that one is waited for, as the first of the tries.
        let coming = attempt == 0 && current == nil && app.tvLoginComing
        if coming {
            current = await app.comingTvLogin()
            if current == nil { try? await Task.sleep(for: Self.tryAgainAfter) }
        }
        // One lost answer must not show an error: the code is asked for again, a new one each time. Asked to slow down, the
        // page asks no more (386).
        var round = TvCodeAhead.firstOwnTry(waited: coming)
        while current == nil && round <= Self.codeTries && !Task.isCancelled {
            do { current = try await account.startTvLogin() } catch { problem = SignInError.onCodePage(error) }
            if current != nil || problem == .tooMany { break }
            if round < Self.codeTries { try? await Task.sleep(for: Self.tryAgainAfter) }
            round += 1
        }
        if Task.isCancelled {
            // Made for a page that no longer shows it: it goes from the server.
            if let made = current, made.code != shown?.code { app.dropTvLogin(made) }
            return
        }
        guard let fetched = current else {
            renewal.onFetchFailed()
            phase = .failed
            return
        }
        // On screen a code always counts down from a full five minutes (the server gives it ten).
        let onScreen = fetched.code == shown?.code ? fetched : fetched.shownFrom(TvCode.now())
        // Its QR picture is drawn before it is shown, so the swap is one soft change.
        await QrPictures.shared.prepare(signUp ? onScreen.signUpUrl : onScreen.webUrl)
        if Task.isCancelled {
            if onScreen.code != shown?.code { app.dropTvLogin(onScreen) }
            return
        }
        // The code it replaces goes from the server.
        if let left = shown, left.code != onScreen.code { app.dropTvLogin(left) }
        shown = onScreen
        login = onScreen
        now = TvCode.now()
        phase = .waiting
        await ask(onScreen)
    }

    /// Asks the account about the code on screen until it is approved or over.
    private func ask(_ onScreen: TvLogin) async {
        let account = app.account
        var failures = 0
        while !Task.isCancelled {
            // Asked no more often than the server allows, and never more often than every two seconds.
            try? await Task.sleep(for: .milliseconds(max(onScreen.pollMs, TvCode.pollFloorMs)))
            if Task.isCancelled { return }
            // Its questions to the server end here, before the next code is made.
            if TvCode.now() >= onScreen.expiresAtMs { return ranOut() }
            let approval: String
            do {
                let said = try await account.pollTvLogin(onScreen)
                failures = 0
                problem = nil
                switch said {
                case .pending: continue
                case .approved(let ticket): approval = ticket
                // The server says the code is over: the next one comes by itself as at 00:00.
                case .expired: return ranOut()
                }
            } catch {
                if Task.isCancelled { return }
                // One dropped answer must not end the sign-in; several in a row do. Asked to slow down, the question gets no
                // answer until the time the server named has passed, and that says nothing about the code.
                problem = SignInError.onCodePage(error)
                if problem != .tooMany {
                    failures += 1
                    if failures >= Self.pollFailures {
                        phase = .failed
                        return
                    }
                }
                continue
            }
            phase = .approved
            await finish(approval)
            return
        }
    }

    /// The approval is handed out once, so a lost answer here is asked for again, not given up on.
    private func finish(_ approval: String) async {
        for round in 1...Self.codeTries {
            do {
                try await app.account.finishTvLogin(approval)
                app.accountSignedIn()
                return
            } catch {
                problem = SignInError.onCodePage(error)
                // The server said no: asking again changes nothing.
                if error is AccountError { break }
                if round < Self.codeTries { try? await Task.sleep(for: Self.tryAgainAfter) }
            }
        }
        phase = .failed
    }
}

/// The status line's words; new ones fade in over the old, which keep what they said last.
private struct StatusWords: View {
    let line: String
    let key: String
    let wrong: Bool

    var body: some View {
        Text(line)
            .font(MoriviaText.body)
            .foregroundStyle(wrong ? errorColor : MoriviaColors.textSecondary)
            .id(key)
            .transition(.opacity)
    }
}

/// A QR code for [text], drawn crisp at any size. It is worked out away from the screen's thread and kept, so the
/// page never waits for it; a code made ahead is already drawn when its page opens.
struct QrCode: View {
    let text: String
    @State private var drawn: UIImage?
    @State private var drawnFor = ""

    var body: some View {
        let kept: UIImage? = QrPictures.shared.cached(text)
        let ready: UIImage? = kept ?? (drawnFor == text ? drawn : nil)
        ZStack {
            if let ready {
                Image(uiImage: ready).interpolation(.none).resizable().scaledToFit()
            }
        }
        .task(id: text) {
            let picture = await QrPictures.shared.picture(text)
            drawn = picture
            drawnFor = text
        }
    }
}

/// QR codes, one pixel a module, made away from the screen's thread and kept for a while.
final class QrPictures: @unchecked Sendable {
    static let shared = QrPictures()

    private let lock = NSLock()
    private var made: [String: UIImage] = [:]
    private static let kept = 8

    func cached(_ text: String) -> UIImage? {
        lock.lock()
        defer { lock.unlock() }
        return made[text]
    }

    /// Draws the code for [text] ahead, so it shows the moment it is needed.
    func prepare(_ text: String) async {
        _ = await picture(text)
    }

    func picture(_ text: String) async -> UIImage? {
        if let hit = cached(text) { return hit }
        let task = Task.detached(priority: .userInitiated) { () -> UIImage? in
            QrPictures.render(text)
        }
        let picture: UIImage? = await task.value
        if let picture { keep(text, picture) }
        return picture
    }

    private func keep(_ text: String, _ picture: UIImage) {
        lock.lock()
        defer { lock.unlock() }
        if made.count >= Self.kept { made.removeAll() }
        made[text] = picture
    }

    private static func render(_ text: String) -> UIImage? {
        let filter = CIFilter.qrCodeGenerator()
        filter.message = Data(text.utf8)
        filter.correctionLevel = "M"
        guard let output = filter.outputImage,
              let cg = CIContext().createCGImage(output, from: output.extent) else { return nil }
        return UIImage(cgImage: cg)
    }
}

// MARK: - Email

/// Sign in, or create an account, with email and password.
struct EmailSignInScreen: View {
    let signUp: Bool
    @Environment(AppModel.self) private var app
    @State private var email = ""
    @State private var password = ""
    @State private var busy = false
    @State private var error: String?
    @State private var done = false
    @FocusState private var field: Field?

    private enum Field { case email, password, confirm, after }
    /// As on morivia.app: a new account's password has at least eight characters; signing in asks only for one.
    private static let signUpPassword = 8

    private var codePage: Screen { signUp ? .signUpQr : .signInQr }

    var body: some View {
        SignInBackdrop {
            VStack(alignment: .leading, spacing: 0) {
                Text(L(signUp ? "account_signup_title" : "account_email_title"))
                    .font(MoriviaText.display).foregroundStyle(.white)
                Spacer().frame(height: dp(24))
                ZStack(alignment: .topLeading) {
                    // Created: the form fades over to what happens next.
                    if done {
                        VStack(alignment: .leading, spacing: dp(24)) {
                            Text(L("account_check_email")).font(MoriviaText.body).foregroundStyle(.white)
                            CapsuleButton(L("account_sign_in"), fit: true) { app.screen = .signInEmail(signUp: false) }
                                .focused($field, equals: .after)
                        }
                        .transition(.asymmetric(insertion: .opacity.animation(SignInTiming.motion(SignInTiming.soft, delay: 0.12)),
                                                removal: .opacity.animation(SignInTiming.motion(0.2))))
                        .onAppear { field = .after }
                    } else {
                        form.transition(.opacity.animation(SignInTiming.motion(0.2)))
                    }
                }
            }
            .frame(width: dp(440), alignment: .leading)
        }
        // While the account answers, Back does nothing (395).
        .onExitCommand(perform: back)
        .onAppear { field = .email }
    }

    private func back() {
        if busy { return }
        FromEmail.back = true
        app.screen = codePage
    }

    private var form: some View {
        VStack(alignment: .leading, spacing: 0) {
            TextField(L("account_email"), text: $email)
                .textContentType(.username)
                .keyboardType(.emailAddress)
                .autocorrectionDisabled()
                .textInputAutocapitalization(.never)
                .disabled(busy)
                .focused($field, equals: .email)
                .onSubmit { field = .password }
            Spacer().frame(height: dp(12))
            SecureField(L("account_password"), text: $password)
                .textContentType(signUp ? .newPassword : .password)
                .disabled(busy)
                .focused($field, equals: .password)
                .onSubmit(submit)
            Spacer().frame(height: dp(10))
            // A message fades in and out in its own line, which is always there.
            // A longer message (some languages) runs on into the room under its line, so the buttons never move (386).
            OneLineRoom(font: MoriviaText.small, spoken: error) {
                Text(error ?? " ").font(MoriviaText.small).foregroundStyle(errorColor)
                    .id(error ?? "")
                    .transition(.opacity)
                    .animation(SignInTiming.motion(SignInTiming.soft), value: error)
            }
            Spacer().frame(height: dp(16))
            HStack(spacing: dp(14)) {
                CapsuleButton(L(signUp ? "account_create" : "account_sign_in"), fit: true, action: submit)
                    .focused($field, equals: .confirm)
                CapsuleButton(L("player_back"), fit: true, action: back)
                MoriviaSpinner(size: dp(26))
                    .opacity(busy ? 1 : 0)
                    .animation(SignInTiming.motion(SignInTiming.soft), value: busy)
            }
        }
    }

    private func submit() {
        guard !busy else { return }
        let address = email.trimmed
        let account = app.account
        if !account.server.configured { error = L("account_not_configured"); return }
        if !address.contains("@") || address.count < 5 { error = L("account_bad_email"); return }
        if signUp && password.count < Self.signUpPassword { error = L("account_password_short"); return }
        // Signing in with no password says so on the message line and goes to the password field (394).
        if password.isEmpty {
            error = L("signin_password_empty")
            field = .password
            return
        }
        // Sent with the keyboard's own key, the field it was typed in goes off while the account answers, and focus with it.
        let from = field
        busy = true
        error = nil
        Task {
            do {
                let signedIn: Bool
                if signUp {
                    signedIn = try await account.signUp(email: address, password: password)
                } else {
                    try await account.signIn(email: address, password: password)
                    signedIn = true
                }
                // Signed in, the account's profiles are fetched before this page goes: until then the wheel stays and nothing
                // here can be pressed once more (395).
                if signedIn {
                    app.accountSignedIn()
                } else {
                    busy = false
                    withAnimation(SignInTiming.motion(SignInTiming.soft)) { done = true }
                }
            } catch {
                busy = false
                self.error = SignInError.of(error, signUp: signUp).text
                // Focus is back where it was (397), so the password can be typed again at once.
                await takeFocus({ field != nil || app.screen != .signInEmail(signUp: signUp) }, { field = from ?? .password })
            }
        }
    }
}
