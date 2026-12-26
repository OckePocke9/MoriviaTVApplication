import SwiftUI

/// The add-ons page on morivia.app, where a signed-in viewer manages a profile's add-ons from a phone or computer.
enum AddonsWeb {
    /// The page; the profile's number on the account follows as `?profile=`, and nothing else.
    static let page = "https://morivia.app/addons"
    /// The address as a person types it.
    static let short = "morivia.app/addons"
    /// How often the TV reads its add-on list while the page may be open on a phone, and how many times at most.
    static let every: Duration = .seconds(4)
    static let mostReads = 150

    static func address(_ profile: Int) -> String { page + "?profile=" + String(profile) }
}

/**
 * Add-ons from your phone, with an account: the code opens this [profile]'s add-ons page on morivia.app. The TV reads its
 * add-on list every few seconds while this is open, and once as it closes, so what is added there comes in by itself.
 * Nothing is ever suggested or filled in for the viewer.
 */
struct AddonPhoneDialog: View {
    let title: String
    let profile: Int
    let onDone: () -> Void
    @Environment(AppModel.self) private var app
    @FocusState private var close: Bool

    var body: some View {
        MoriviaDialog(width: dp(720), spacing: 0, onDismiss: onDone) {
            Text(title).font(MoriviaText.title).foregroundStyle(.white)
            HStack(spacing: dp(28)) {
                PhoneCode(text: AddonsWeb.address(profile))
                VStack(alignment: .leading, spacing: dp(12)) {
                    Text(L("addons_web_where", AddonsWeb.short, app.profiles.active?.name ?? ""))
                    Text(L("addons_web_account"))
                }
                .font(MoriviaText.body)
                .foregroundStyle(MoriviaColors.textSecondary)
            }
            .padding(.top, dp(18))
            count.padding(.top, dp(14))
            ClosingButton(L("addons_close"), action: onDone).focused($close).padding(.top, dp(18))
        }
        .task { await takeFocus({ close }, { close = true }) }
        .task {
            for _ in 0..<AddonsWeb.mostReads {
                try? await Task.sleep(for: AddonsWeb.every)
                if Task.isCancelled { return }
                await app.sync.refreshAddons()
            }
        }
        .onDisappear { Task { await app.sync.refreshAddons() } }
    }

    /// How many add-ons the profile has, on a line kept from the start; a new number comes in softly.
    private var count: some View {
        let have = app.addons.addons.count
        return SoftChange(value: have) { n in
            Text(n > 0 ? L("experience_addons_count", n) : " ").font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary)
        }
    }
}

/// A QR code on white for a phone.
struct PhoneCode: View {
    let text: String

    var body: some View {
        QrCode(text: text)
            .padding(dp(14))
            .frame(width: dp(190), height: dp(190))
            .background(RoundedRectangle(cornerRadius: dp(14)).fill(Color.white))
    }
}
