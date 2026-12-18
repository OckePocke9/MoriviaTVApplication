import SwiftUI

/// The ways to give a key: a code sign-in (debrid only), sent from morivia.app, or typed with the remote.
let keyWayCode = "code"
let keyWayWeb = "web"
let keyWayTyped = "key"

/// How long a code for morivia.app is waited on.
private let keyWaitSeconds: TimeInterval = 10 * 60

/**
 * Connects a service that only knows API keys the same way as the debrid services: first how, then either a code to
 * scan, where the phone pastes the key on morivia.app, or the key typed with the remote. [connect] returns nil when
 * the key worked, otherwise what went wrong. The port of Android's `ApiKeyDialog`.
 */
struct ApiKeyDialog: View {
    let title: String
    let keyPage: String
    let onDone: () -> Void
    /// Typing with the remote, when it is not the plain key box: a field that may be left empty, say.
    let typed: AnyView?
    let connect: (String) async -> String?
    @State private var picked: String?

    /// [way] is the way already picked ([keyWayWeb] or [keyWayTyped]), or nil to ask first.
    init(title: String, keyPage: String, way: String? = nil, typed: AnyView? = nil, onDone: @escaping () -> Void,
         connect: @escaping (String) async -> String?) {
        self.title = title
        self.keyPage = keyPage
        self.typed = typed
        self.onDone = onDone
        self.connect = connect
        _picked = State(initialValue: way)
    }

    var body: some View {
        if picked == nil {
            ChoiceDialog(title: title, choices: [
                Choice(id: keyWayWeb, label: L("key_with_web")),
                Choice(id: keyWayTyped, label: L("debrid_with_key"))
            ], selected: keyWayWeb, mark: false, onDismiss: onDone) { way in
                picked = way
            }
        } else if picked == keyWayWeb {
            WebKeyDialog(title: title, keyPage: keyPage, onDone: onDone, connect: connect)
        } else if let typed {
            typed
        } else {
            TypedKeyDialog(title: title, keyPage: keyPage, onDone: onDone, connect: connect)
        }
    }
}

/**
 * A code to scan or type on morivia.app, where the viewer pastes the key. The page locks it so only this TV can read
 * it; the TV tries it with the service and tells the page how it went. No sign-in is needed.
 */
private struct WebKeyDialog: View {
    let title: String
    let keyPage: String
    let onDone: () -> Void
    let connect: (String) async -> String?
    @Environment(AppModel.self) private var app
    @State private var attempt = 0
    @State private var link: KeyLink?
    @State private var failed = false
    @State private var problem: String?
    @State private var worked = false

    var body: some View {
        let note: String = problem ?? L("debrid_key_message", keyPage)
        let page: String? = link == nil ? nil : KeyLink.typePage
        CodeDialog(title: title, qr: link?.webUrl, code: link?.code, page: page, failed: failed,
                   onRetry: { attempt += 1 }, onDone: onDone, note: note, noteIsError: problem != nil)
            .task(id: attempt) { await wait() }
            .onDisappear { dropUnused() }
    }

    @MainActor
    private func wait() async {
        failed = false
        problem = nil
        link = nil
        let made: KeyLink
        do {
            made = try await KeyLink.start(app.account, service: title, keyPage: keyPage)
        } catch {
            if !Task.isCancelled { failed = true }
            return
        }
        if Task.isCancelled { return }
        link = made
        let until: Date = Date().addingTimeInterval(keyWaitSeconds)
        while Date() < until {
            try? await Task.sleep(for: .milliseconds(1500))
            if Task.isCancelled { return }
            let arrived: String? = try? await made.take()
            guard let key = arrived else { continue }
            let wrong: String? = await connect(key)
            guard let wrong else {
                worked = true
                await made.answer("ok")
                onDone()
                return
            }
            // The page shows the same words, and the viewer can send another key at once.
            problem = wrong
            await made.answer(wrong)
        }
        failed = true
    }

    /// Closed without a key: the code goes from the server now rather than in ten minutes.
    @MainActor
    private func dropUnused() {
        guard !worked, let made = link else { return }
        Task { await made.drop() }
    }
}
