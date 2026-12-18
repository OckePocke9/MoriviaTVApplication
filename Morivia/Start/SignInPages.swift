import SwiftUI
import CoreImage.CIFilterBuiltins

/// The start menu and the pages behind it, over one wall of posters that keeps gliding while the pages change:
/// the page leaving fades out as the next one fades in and settles into place. The port of `SignInPages`.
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
        }
        .ignoresSafeArea()
        .onChange(of: app.screen) { _, now in
            if now.signIn { last = now }
        }
        .onAppear {
            if app.screen.signIn { last = app.screen }
            // A code to sign in with is made while the menu is up, so the QR code is there the moment its page opens.
            app.prefetchTvLogin()
            // The wall glides for as long as a sign-in page is up: the TV does not start its screensaver here.
            UIApplication.shared.isIdleTimerDisabled = true
        }
        .onDisappear { UIApplication.shared.isIdleTimerDisabled = false }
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

    /// Fast out, slow in: the curve every sign-in page moves with.
    static func motion(_ duration: Double, delay: Double = 0) -> Animation {
        Animation.timingCurve(0.4, 0, 0.2, 1, duration: duration).delay(delay)
    }

    /// The start menu fades in (its words slide in by themselves) and leaves fading with a short slide to the left.
    static var menuTransition: AnyTransition {
        let removal = AnyTransition.opacity
            .combined(with: .offset(x: -dp(450) / 16))
            .animation(motion(pageOut))
        let insertion = AnyTransition.opacity.animation(motion(pageIn, delay: pageInDelay))
        return .asymmetric(insertion: insertion, removal: removal)
    }

    /// A dialog fades in (it grows into place by itself) and leaves fading while it shrinks a little.
    static var dialogTransition: AnyTransition {
        let removal = AnyTransition.opacity
            .combined(with: .scale(scale: 0.97))
            .animation(motion(pageOut))
        let insertion = AnyTransition.opacity.animation(motion(pageIn, delay: pageInDelay))
        return .asymmetric(insertion: insertion, removal: removal)
    }
}

/**
 * The two shades over the wall belong to no page: the menu's (dark under its words) and the dialogs' (dim all over).
 * Opening a dialog its shade comes first and the menu's goes under it; closing, the menu's comes back first. The wall
 * never shows brighter in between, and the shade stays put while one dialog gives way to another.
 */
private struct SignInShades: View {
    let dialog: Bool

    var body: some View {
        let menuMotion: Animation = dialog
            ? SignInTiming.motion(SignInTiming.pageOut, delay: SignInTiming.pageIn)
            : SignInTiming.motion(SignInTiming.pageOut)
        let dimMotion: Animation = dialog
            ? SignInTiming.motion(SignInTiming.pageIn)
            : SignInTiming.motion(SignInTiming.pageIn, delay: SignInTiming.pageOut / 2)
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
/// The shade under the words is drawn by `SignInPages`.
struct SignInMenuScreen: View {
    @Environment(AppModel.self) private var app
    @FocusState private var focused: Int?
    @State private var shown = false

    var body: some View {
        ZStack(alignment: .leading) {
            VStack(alignment: .leading, spacing: 0) {
                MoriviaWordmark(markSize: dp(44), textSize: dp(32))
                Spacer().frame(height: dp(30))
                Text(L("signin_headline"))
                    .font(MoriviaText.jakarta(38))
                    .lineSpacing(dp(12))
                    .foregroundStyle(.white)
                    .padding(.top, dp(6))
                Spacer().frame(height: dp(12))
                Text(L("signin_subline"))
                    .font(MoriviaFonts.font(MoriviaFonts.inter, size: dp(15), weight: 400))
                    .lineSpacing(dp(7))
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
            }
            .frame(width: dp(450), alignment: .leading)
            .padding(.leading, dp(64))
            .offset(x: shown ? 0 : -dp(450) / 12)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .leading)
        .onAppear {
            // Focus lands on the way the viewer came in or left by: Continue without account after a guest signs out.
            let want = min(max(app.signInFocus, 0), 2)
            focused = want
            withAnimation(SignInTiming.motion(SignInTiming.pageIn, delay: SignInTiming.pageInDelay)) { shown = true }
            Task {
                try? await Task.sleep(for: SignInTiming.settle)
                focused = want
            }
        }
        .onChange(of: focused) { _, now in if let now { app.signInFocus = now } }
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
 * Sign In: a QR code and a short code the viewer approves on morivia.app, with a five-minute countdown.
 * Sign Up is the same page; its QR code opens the site's page for a new account, with the code along.
 * A code made while the menu was up is shown at once, its five minutes counting from the moment the page opens.
 */
struct SignInQrScreen: View {
    let signUp: Bool
    @Environment(AppModel.self) private var app
    @State private var attempt = 0
    @State private var login: TvLogin?
    @State private var phase: QrPhase = .loading
    @State private var now = Date()
    /// The code made ahead, taken once when the page opens.
    @State private var ahead: TvLogin?
    @State private var took = false
    @FocusState private var focus: Int?

    private static let codeTries = 3
    /// Unanswered questions about the code in a row before the page says the server cannot be reached.
    private static let pollFailures = 20

    var body: some View {
        let remaining = max(0, (login?.expiresAt ?? now).timeIntervalSince(now))
        let expired = phase == .expired || (phase == .waiting && login != nil && remaining == 0)
        SignInBackdrop {
            HStack(alignment: .center, spacing: dp(40)) {
                let code = (!expired && phase == .waiting) ? login.map { signUp ? $0.signUpUrl : $0.webUrl } : nil
                ZStack {
                    RoundedRectangle(cornerRadius: dp(18)).fill(code != nil ? Color.white : MoriviaColors.glassRest)
                    if let code {
                        QrCode(text: code).padding(dp(18)).transition(.opacity)
                    } else if phase == .loading || phase == .approved {
                        MoriviaSpinner().transition(.opacity)
                    }
                }
                .frame(width: dp(264), height: dp(264))
                .animation(.easeOut(duration: SignInTiming.soft), value: code)

                VStack(alignment: .leading, spacing: 0) {
                    Text(L(signUp ? "account_signup_qr_title" : "account_qr_title"))
                        .font(MoriviaText.display).foregroundStyle(.white)
                    Spacer().frame(height: dp(12))
                    Text(L(signUp ? "account_signup_qr_steps" : "account_qr_steps", pageName))
                        .font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary)
                    Spacer().frame(height: dp(22))
                    let shownCode = expired ? "— — —" : (login?.code ?? " ")
                    let length = login?.code.count ?? 0
                    Text(verbatim: shownCode)
                        .font(MoriviaText.jakarta(length > 24 ? 17 : length > 10 ? 20 : 40))
                        .tracking(length > 10 ? dp(1) : dp(6))
                        .foregroundStyle(.white)
                    Spacer().frame(height: dp(10))
                    Text(statusLine(expired: expired, remaining: remaining))
                        .font(MoriviaText.body)
                        .foregroundStyle(phase == .notConfigured || phase == .failed ? errorColor : MoriviaColors.textSecondary)
                        .animation(.easeOut(duration: SignInTiming.soft), value: phase)
                    Spacer().frame(height: dp(20))
                    let again = expired || phase == .failed
                    VStack(spacing: dp(10)) {
                        if again {
                            CapsuleButton(L("account_qr_new"), height: dp(44), width: dp(320)) { attempt += 1 }
                                .focused($focus, equals: 0)
                        }
                        CapsuleButton(L("account_use_email"), height: dp(44), width: dp(320)) {
                            app.screen = .signInEmail(signUp: signUp)
                        }
                        .focused($focus, equals: 1)
                    }
                }
                .frame(width: dp(400), alignment: .leading)
            }
        }
        .onExitCommand { app.screen = .signInMenu }
        .task(id: attempt) { await run() }
        .task(id: login?.code) {
            while login != nil && !Task.isCancelled {
                now = Date()
                try? await Task.sleep(for: .milliseconds(500))
            }
        }
        .onChange(of: phase) { _, now in focus = (now == .expired || now == .failed) ? 0 : 1 }
        .onAppear {
            _ = takeAhead()
            focus = 1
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

    private func statusLine(expired: Bool, remaining: TimeInterval) -> String {
        switch expired ? .expired : phase {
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
        login = ready
        now = Date()
        phase = .waiting
        return ready
    }

    private func run() async {
        let taken = takeAhead()
        let account = app.account
        // The first round uses the code made ahead; "New code" always makes a fresh one.
        var current: TvLogin? = attempt == 0 ? (taken ?? ahead) : nil
        if current == nil {
            login = nil
            guard account.server.configured else { phase = .notConfigured; return }
            phase = .loading
            // One lost answer must not show an error: the code is asked for again, a new one each time.
            for round in 1...Self.codeTries {
                current = try? await account.startTvLogin()
                if current != nil || Task.isCancelled { break }
                if round < Self.codeTries { try? await Task.sleep(for: .milliseconds(900)) }
            }
        }
        guard let current, !Task.isCancelled else {
            if !Task.isCancelled { phase = .failed }
            return
        }
        login = current
        phase = .waiting
        var failures = 0
        while !Task.isCancelled {
            try? await Task.sleep(for: .seconds(current.pollSeconds))
            if Task.isCancelled { return }
            if Date() >= current.expiresAt { phase = .expired; return }
            let approval: String?
            do {
                approval = try await account.pollTvLogin(current)
            } catch {
                // One dropped answer must not end the sign-in; several in a row do.
                failures += 1
                if failures >= Self.pollFailures { phase = .failed; return }
                continue
            }
            failures = 0
            guard let approval else { continue }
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

    var body: some View {
        SignInBackdrop {
            VStack(alignment: .leading, spacing: 0) {
                Text(L(signUp ? "account_signup_title" : "account_email_title"))
                    .font(MoriviaText.display).foregroundStyle(.white)
                Spacer().frame(height: dp(24))
                if done {
                    // Created: the form fades over to what happens next.
                    VStack(alignment: .leading, spacing: dp(24)) {
                        Text(L("account_check_email")).font(MoriviaText.body).foregroundStyle(.white)
                        CapsuleButton(L("account_sign_in")) { app.screen = .signInEmail(signUp: false) }
                            .focused($field, equals: .after)
                    }
                    .transition(.opacity)
                    .onAppear { field = .after }
                } else {
                    form.transition(.opacity)
                }
            }
            .frame(width: dp(440), alignment: .leading)
            .animation(.easeOut(duration: SignInTiming.soft), value: done)
        }
        .onExitCommand { if !busy { app.screen = signUp ? .signUpQr : .signInQr } }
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
                .textContentType(.password)
                .disabled(busy)
                .focused($field, equals: .password)
                .onSubmit(submit)
            Spacer().frame(height: dp(10))
            Text(error ?? " ").font(MoriviaText.small).foregroundStyle(errorColor)
            Spacer().frame(height: dp(16))
            HStack(spacing: dp(14)) {
                CapsuleButton(L(signUp ? "account_create" : "account_sign_in"), action: submit)
                    .focused($field, equals: .confirm)
                CapsuleButton(L("player_back")) { if !busy { app.screen = signUp ? .signUpQr : .signInQr } }
                if busy { MoriviaSpinner(size: dp(26)) }
            }
        }
    }

    private func submit() {
        guard !busy else { return }
        let address = email.trimmed
        let account = app.account
        if !account.server.configured { error = L("account_not_configured"); return }
        if !address.contains("@") || address.count < 5 { error = L("account_bad_email"); return }
        if password.count < 6 { error = L("account_password_short"); return }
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
                if signedIn { app.accountSignedIn() } else { done = true }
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
