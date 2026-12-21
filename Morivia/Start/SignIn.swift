import SwiftUI
import CoreImage.CIFilterBuiltins

/**
 * The start menu and the pages behind it, over one wall of posters that keeps gliding while the pages change: the page
 * leaving fades out as the next one fades in and settles into place. Written from `SignInMenuScreen.kt` and
 * `AccountScreens.kt` of build 374.
 */
struct SignInPages: View {
    @Environment(AppModel.self) private var app
    /// After signing in the screen is no longer a sign-in page; the last one stays while this fades away.
    @State private var last: Screen = .signInMenu

    var body: some View {
        let page: Screen = app.screen.signIn ? app.screen : last
        let dialog = page != .signInMenu
        ZStack {
            MoriviaColors.background.ignoresSafeArea()
            PosterWall(posters: app.wallPosters)
            SignInShades(dialog: dialog)
            ZStack {
                pageView(page)
                    .id(Self.key(page))
                    .transition(dialog ? SignInTiming.dialogTransition : SignInTiming.menuTransition)
            }
            .animation(SignInTiming.motion(SignInTiming.pageOut), value: Self.key(page))
            SignedOutNotice()
        }
        .ignoresSafeArea()
        .onChange(of: app.screen) { _, now in
            if now.signIn { last = now }
        }
        .onAppear {
            if app.screen.signIn { last = app.screen }
            // The wall glides for as long as a sign-in page is up: the TV does not start its screensaver here.
            UIApplication.shared.isIdleTimerDisabled = true
        }
        .onDisappear { UIApplication.shared.isIdleTimerDisabled = false }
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

    @ViewBuilder private func pageView(_ page: Screen) -> some View {
        switch page {
        case .signInQr: SignInQrScreen(signUp: false)
        case .signUpQr: SignInQrScreen(signUp: true)
        case .signInEmail(let signUp): EmailSignInScreen(signUp: signUp)
        default: SignInMenuScreen()
        }
    }

    private static func key(_ page: Screen) -> String {
        switch page {
        case .signInQr: return "qr"
        case .signUpQr: return "signup"
        case .signInEmail(let signUp): return signUp ? "email-signup" : "email"
        default: return "menu"
        }
    }
}

enum SignInTiming {
    static let pageIn = 0.38
    static let pageOut = 0.24
    /// The page coming in starts a few frames late, once it has been built, so building it is never part of the fade.
    static let pageInDelay = 0.06
    static let soft = 0.34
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

    /// The start menu fades in (its words slide in by themselves) and leaves fading with a short slide to the left.
    static var menuTransition: AnyTransition {
        let removal = AnyTransition.opacity
            .combined(with: .offset(x: -dp(450) / 16))
            .combined(with: leaving)
            .animation(motion(pageOut))
        let insertion = AnyTransition.opacity.animation(motion(pageIn, delay: pageInDelay))
        return .asymmetric(insertion: insertion, removal: removal)
    }

    /// A dialog fades in (it grows into place by itself) and leaves fading while it shrinks a little.
    static var dialogTransition: AnyTransition {
        let removal = AnyTransition.opacity
            .combined(with: .scale(scale: 0.97))
            .combined(with: leaving)
            .animation(motion(pageOut))
        let insertion = AnyTransition.opacity.animation(motion(pageIn, delay: pageInDelay))
        return .asymmetric(insertion: insertion, removal: removal)
    }

    /// A page on its way out takes no focus and no presses (Android 377): a press while it fades goes to the page
    /// coming in, never to the one leaving. Nothing about its look changes.
    private static var leaving: AnyTransition {
        .modifier(active: LeavingPage(leaving: true), identity: LeavingPage(leaving: false))
    }
}

/// Makes a sign-in page that is leaving unfocusable; see `SignInTiming.leaving`.
private struct LeavingPage: ViewModifier {
    let leaving: Bool

    func body(content: Content) -> some View {
        content.disabled(leaving)
    }
}

/**
 * The two shades over the wall belong to no page: the menu's (dark under its words) and the dialogs' (dim all over).
 * Opening a dialog its shade comes first and the menu's goes under it; closing, the menu's comes back first. The two
 * cross slowly and overlap, so the wall never shows brighter in between and its light changes softly.
 */
/**
 * "You were signed out", after the account ended without the viewer signing out (Android build 376, as Nuvio TV): a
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
                guard app.signedOutNotice else { return }
                while app.screen != .signInMenu {
                    try? await Task.sleep(for: .milliseconds(200))
                    if Task.isCancelled { return }
                }
                try? await Task.sleep(for: Self.after)
                if Task.isCancelled { return }
                withAnimation(SignInTiming.motion(SignInTiming.pageIn)) { shown = true }
                try? await Task.sleep(for: Self.shownFor)
                withAnimation(SignInTiming.motion(SignInTiming.pageOut + 0.12)) { shown = false }
                app.signedOutNotice = false
            }
    }

    private static let after: Duration = .milliseconds(1500)
    private static let shownFor: Duration = .milliseconds(3200)
}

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
    @State private var shown = false
    @State private var settled = false
    /// Counts the entries to the menu; a Back while it still faded out brings this same menu back, a new entry too.
    @State private var entry = 0
    /// The button asked for on entry: the one the viewer came by.
    @State private var asked: Int?
    /// The viewer has moved since the menu was entered: focus is theirs and is never asked for again behind them.
    @State private var moved = false

    var body: some View {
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
                        CapsuleButton(L(label), width: dp(320)) {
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
                // From the first moment the buttons can take focus, the one the viewer came by has it (Android 377).
                .defaultFocus($focused, min(max(app.signInFocus, 0), 2))
            }
            .frame(width: dp(450), alignment: .leading)
            .padding(.leading, dp(64))
            .offset(x: shown ? 0 : -dp(450) / 12)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .leading)
        .onAppear {
            enter()
            withAnimation(SignInTiming.motion(SignInTiming.pageIn, delay: SignInTiming.pageInDelay)) { shown = true }
        }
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
            // (Android 377). Focus otherwise falls on the first button when the page left behind is gone.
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
 * in at the top left and leaves at the bottom right. Where the wall stands follows the clock, not the app, so it
 * has moved on while the app was closed and never starts over.
 */
struct PosterWall: View {
    let posters: [String]

    private static let columns = 8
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
/// The dim over the wall is `SignInPages`'s, shared by every dialog.
private struct SignInBackdrop<Content: View>: View {
    @ViewBuilder let content: () -> Content
    @State private var shown = false

    var body: some View {
        ZStack {
            content()
                .padding(dp(36))
                .background(RoundedRectangle(cornerRadius: dp(24)).fill(MoriviaColors.dialog.opacity(0.97)))
                .scaleEffect(shown ? 1 : 0.94)
                .offset(y: shown ? 0 : dp(20))
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .onAppear {
            withAnimation(SignInTiming.motion(SignInTiming.pageIn, delay: SignInTiming.pageInDelay)) { shown = true }
        }
    }
}

private enum QrPhase { case loading, waiting, approved, expired, failed, notConfigured }

private let errorColor = Color(hex: 0xFF8A8A)

/**
 * A sign-in code that runs out is swapped for a new one by itself, while its page is on screen, a few times in a row:
 * about half an hour, so a TV left on the page does not keep asking the server for codes. After that, or when a new
 * code could not be had, the page says so and "New code" is there as before. Pressing it starts the count again.
 */
struct CodeRenewal {
    /// Six codes of five minutes.
    static let max = 6
    private(set) var count = 0
    private var stopped = false

    /// The code has run out: true when a new one is fetched by itself.
    mutating func onExpired(onScreen: Bool) -> Bool {
        if !onScreen || stopped || count >= Self.max { return false }
        count += 1
        return true
    }

    /// No new code came: the page shows that, and waits for "New code".
    mutating func onFetchFailed() { stopped = true }

    /// "New code" pressed: a fresh count.
    mutating func onManual() {
        count = 0
        stopped = false
    }
}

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
    @State private var now = Date()
    /// The code made ahead, taken once when the page opens.
    @State private var ahead: TvLogin?
    @State private var took = false
    @State private var renewal = CodeRenewal()
    /// The code on screen: when the page stops showing it (a new code, Back, Email and password, the page closing) it
    /// goes from the server, unless it was just approved.
    @State private var shown: TvLogin?
    /// A code renewed by itself keeps focus where the viewer left it.
    @State private var keepFocus = false
    @State private var focusedOnce = false
    @FocusState private var focus: Int?

    private static let codeTries = 3
    /// Unanswered questions about the code in a row before the page says the server cannot be reached.
    private static let pollFailures = 20
    private static let busy = "busy"

    var body: some View {
        let remaining = max(0, (login?.expiresAt ?? now).timeIntervalSince(now))
        // At 00:00 the page waits a moment for the next code instead of saying it ran out, while one comes by itself.
        let expired = phase == .expired || (phase == .waiting && login != nil && remaining == 0 && renewal.count >= CodeRenewal.max)
        SignInBackdrop {
            HStack(alignment: .center, spacing: dp(40)) {
                // The code fades in when it is ready and, once approved on the phone, over to a spinner.
                let code: String? = (!expired && phase == .waiting) ? login.map { signUp ? $0.signUpUrl : $0.webUrl } : nil
                let inBox: String = code ?? ((phase == .loading || phase == .approved) ? Self.busy : "")
                ZStack {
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

                VStack(alignment: .leading, spacing: 0) {
                    Text(L(signUp ? "account_signup_qr_title" : "account_qr_title"))
                        .font(MoriviaText.display).foregroundStyle(.white)
                    Spacer().frame(height: dp(12))
                    Text(L(signUp ? "account_signup_qr_steps" : "account_qr_steps", pageName))
                        .font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary)
                    Spacer().frame(height: dp(22))
                    let shownCode = expired ? "— — —" : (login?.code ?? " ")
                    ZStack(alignment: .leading) {
                        // The server's codes can be long; those are set smaller so they stay on one or two lines.
                        Text(verbatim: shownCode)
                            .font(MoriviaText.jakarta(shownCode.count > 24 ? 17 : shownCode.count > 10 ? 20 : 40))
                            .tracking(shownCode.count > 10 ? dp(1) : dp(6))
                            .foregroundStyle(.white)
                            .id(shownCode)
                            .transition(.opacity)
                    }
                    .animation(SignInTiming.motion(SignInTiming.soft), value: shownCode)
                    Spacer().frame(height: dp(10))
                    let at: QrPhase = expired ? .expired : phase
                    ZStack(alignment: .leading) {
                        Text(statusLine(at, remaining: remaining))
                            .font(MoriviaText.body)
                            .foregroundStyle(at == .notConfigured || at == .failed ? errorColor : MoriviaColors.textSecondary)
                            .id(lineKey(at))
                            .transition(.opacity)
                    }
                    .animation(SignInTiming.motion(SignInTiming.soft), value: lineKey(at))
                    Spacer().frame(height: dp(20))
                    // A new code can be asked for at any time, also while this one still counts down. The button keeps
                    // its place while there is no code to replace and fades in and out there, so nothing jumps.
                    let renew = expired || phase == .failed || phase == .waiting || phase == .loading
                    VStack(spacing: dp(10)) {
                        CapsuleButton(L("account_qr_new"), height: dp(44), width: dp(320)) {
                            guard renew else { return }
                            renewal.onManual()
                            keepFocus = false
                            attempt += 1
                        }
                        .opacity(renew ? 1 : 0)
                        .disabled(!renew)
                        .animation(SignInTiming.motion(SignInTiming.soft), value: renew)
                        .focused($focus, equals: 0)
                        CapsuleButton(L("account_use_email"), height: dp(44), width: dp(320)) {
                            app.screen = .signInEmail(signUp: signUp)
                        }
                        .focused($focus, equals: 1)
                    }
                    .frame(width: dp(320))
                }
                .frame(width: dp(400), alignment: .leading)
            }
        }
        .onExitCommand { if app.signInFromApp { app.backFromSignIn() } else { app.screen = .signInMenu } }
        .task(id: attempt) { await run() }
        .task(id: login?.code) {
            while login != nil && !Task.isCancelled {
                now = Date()
                try? await Task.sleep(for: .milliseconds(500))
            }
        }
        .onChange(of: phase) { _, now in placeFocus(now) }
        .onAppear {
            _ = takeAhead()
            placeFocus(phase)
        }
        .onDisappear {
            if let left = shown, TvCodeAhead.dropOnLeave(approved: phase == .approved) { app.dropTvLogin(left) }
            shown = nil
        }
    }

    /// On opening, and when the code could not be made or ran out, focus goes to New code; otherwise it stays where
    /// the viewer has it. Without a server there is no code to ask for, so Email and password.
    private func placeFocus(_ at: QrPhase) {
        if keepFocus { return }
        if at == .notConfigured { focus = 1 }
        else if !focusedOnce || at == .failed || at == .expired { focus = 0 }
        focusedOnce = true
    }

    /// The page without its code, for typing on a phone or computer.
    private var pageName: String {
        guard let url = login?.webUrl else { return "morivia.app" }
        var page = url.substringAfter("://")
        page = page.substringBefore("?").substringBefore("#")
        while page.hasSuffix("/") { page.removeLast() }
        return page
    }

    /// Changes only when the line's words change, so the countdown ticks without a fade.
    private func lineKey(_ at: QrPhase) -> String {
        switch at {
        case .waiting: return "waiting"
        default: return "\(at)"
        }
    }

    private func statusLine(_ at: QrPhase, remaining: TimeInterval) -> String {
        switch at {
        case .notConfigured: return L("account_not_configured")
        case .failed: return L("account_failed")
        case .expired: return L("account_qr_expired")
        case .approved: return L("account_qr_approved")
        case .waiting:
            let seconds = Int(remaining.rounded(.up))
            return L("account_qr_valid", String(format: "%02d:%02d", seconds / 60, seconds % 60))
        case .loading: return " "
        }
    }

    /// Takes the code made ahead, once: the page then opens with it, waiting, and its countdown at five minutes.
    private func takeAhead() -> TvLogin? {
        guard !took else { return nil }
        took = true
        guard let ready = app.takeTvLogin() else { return nil }
        ahead = ready
        shown = ready
        login = ready
        now = Date()
        phase = .waiting
        return ready
    }

    /// The code on screen goes from the server; the page no longer shows it.
    private func dropShown() {
        if let left = shown { app.dropTvLogin(left) }
        shown = nil
    }

    private func run() async {
        let taken = takeAhead()
        let account = app.account
        var current: TvLogin? = attempt == 0 ? (taken ?? ahead) : nil
        // A code on screen stays there until the next one has come, and then the two cross softly: the QR, the code
        // and its time change once, with no empty box or spinner in between.
        let swapping = current == nil && login != nil && phase == .waiting
        if current == nil && !swapping {
            login = nil
            guard account.server.configured else { phase = .notConfigured; return }
            phase = .loading
        }
        // One lost answer must not show an error: the code is asked for again, a new one each time.
        if current == nil {
            for round in 1...Self.codeTries {
                current = try? await account.startTvLogin()
                if current != nil || Task.isCancelled { break }
                if round < Self.codeTries { try? await Task.sleep(for: .milliseconds(900)) }
            }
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
        let onScreen = fetched.shownFrom(Date())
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
        now = Date()
        phase = .waiting
        var failures = 0
        while !Task.isCancelled {
            // As Nuvio TV: asked no more often than the server allows, and never more often than every two seconds.
            try? await Task.sleep(for: .milliseconds(Int(max(onScreen.pollSeconds, TvCode.pollFloor) * 1000)))
            if Task.isCancelled { return }
            if Date() >= onScreen.expiresAt {
                // On screen, the next code comes by itself with the same soft change as "New code"; this one's
                // questions to the server end here, before the next code is made.
                if renewal.onExpired(onScreen: scenePhase == .active) {
                    keepFocus = true
                    attempt += 1
                } else {
                    // The last code of the row: it goes from the server and the page says so.
                    dropShown()
                    phase = .expired
                }
                return
            }
            let approval: String
            do {
                switch try await account.pollTvLogin(onScreen) {
                case .pending: failures = 0; continue
                case .approved(let ticket): approval = ticket
                case .expired:
                    // The server says the code is over: the next one comes by itself as at 00:00, while renewals are left.
                    if renewal.onExpired(onScreen: scenePhase == .active) {
                        keepFocus = true
                        attempt += 1
                    } else {
                        dropShown()
                        phase = .expired
                    }
                    return
                }
            } catch {
                // One dropped answer must not end the sign-in; several in a row do.
                failures += 1
                if failures >= Self.pollFailures { phase = .failed; return }
                continue
            }
            failures = 0
            phase = .approved
            // The approval is handed out once, so a lost answer here is asked for again, not given up on.
            for round in 1...Self.codeTries {
                do {
                    try await account.finishTvLogin(approval)
                    app.accountSignedIn()
                    return
                } catch is AccountError {
                    // The server said no: asking again changes nothing.
                    break
                } catch {
                    if round < Self.codeTries { try? await Task.sleep(for: .milliseconds(900)) }
                }
            }
            phase = .failed
            return
        }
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
                            CapsuleButton(L("account_sign_in")) { app.screen = .signInEmail(signUp: false) }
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
        .onExitCommand { if !busy { app.screen = codePage } }
        .onAppear { field = .email }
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
            ZStack(alignment: .leading) {
                Text(error ?? " ").font(MoriviaText.small).foregroundStyle(errorColor)
                    .id(error ?? "")
                    .transition(.opacity)
            }
            .animation(SignInTiming.motion(SignInTiming.soft), value: error)
            Spacer().frame(height: dp(16))
            HStack(spacing: dp(14)) {
                CapsuleButton(L(signUp ? "account_create" : "account_sign_in"), action: submit)
                    .focused($field, equals: .confirm)
                CapsuleButton(L("player_back")) { if !busy { app.screen = codePage } }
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
        if password.isEmpty { return }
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
                busy = false
                if signedIn { app.accountSignedIn() } else { withAnimation { done = true } }
            } catch let e as AccountError {
                busy = false
                if e.code == 400 && !signUp { error = L("account_wrong") }
                else if (400...499).contains(e.code) && signUp { error = L("account_signup_refused") }
                else { error = L("account_failed") }
            } catch {
                busy = false
                self.error = L("account_failed")
            }
        }
    }
}
