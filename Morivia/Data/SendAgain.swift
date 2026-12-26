import Foundation

/**
 * What the account could not take, for want of a network or an answer, goes again by itself while the app is in front
 * (395): half a minute later, then after longer and longer waits, and at once when the network comes back, until nothing
 * waits. While nothing has failed it does nothing at all.
 */
@MainActor
final class SendAgain {
    /// Whether anything made here is still not on the account although it was tried.
    private let waits: () -> Bool
    /// Whether the account may be asked now: signed in, and not told to slow down.
    private let mayTry: () -> Bool
    private let send: () async -> Void
    private let failures = SyncSignal()
    private let network = SyncSignal()
    private var job: Task<Void, Never>?

    init(waits: @escaping () -> Bool, mayTry: @escaping () -> Bool, send: @escaping () async -> Void) {
        self.waits = waits
        self.mayTry = mayTry
        self.send = send
    }

    /// A call to the account failed.
    func failed() { failures.send() }
    /// The TV has a network again.
    func networkBack() { network.send() }

    func start() {
        if job != nil { return }
        // Something may be left from before the app went to the back.
        failed()
        job = Task { @MainActor [weak self] in await self?.run() }
    }

    func stop() {
        job?.cancel()
        job = nil
    }

    private func run() async {
        var tries = 0
        while !Task.isCancelled {
            if !waits() {
                tries = 0
                guard await failures.wait() else { return }
                // A network that came back before this failure says nothing about it.
                network.take()
                if !waits() {
                    // What failed may be on its own way still: looked at once more when that is over.
                    guard (try? await pause(Self.settleMs)) != nil else { return }
                    continue
                }
            }
            let back = await network.wait(Self.waitMs(tries))
            if Task.isCancelled { return }
            // The network has just come up: a moment for it to carry something.
            if back { guard (try? await pause(Self.networkSettleMs)) != nil else { return } }
            tries += 1
            if mayTry() && waits() { await send() }
        }
    }

    nonisolated static let settleMs: Int64 = 5_000
    nonisolated static let networkSettleMs: Int64 = 1_000
    /// How long after try number [tries] the next one comes: 30 s, 1, 2 and 4 minutes, then every 5.
    nonisolated static func waitMs(_ tries: Int) -> Int64 { tries >= 4 ? 5 * 60_000 : 30_000 << Int64(max(tries, 0)) }
}
