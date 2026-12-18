import SwiftUI

/// Settings → Advanced: network test, problem reports, stored data and facts about this device.
struct AdvancedPane: View {
    @Environment(AppModel.self) private var app
    @State private var testing = false
    @State private var speed: String?
    @State private var testingSource = false
    @State private var sourceSpeed: String?
    @State private var checking = false
    @State private var reach: [Diagnostics.Reach]?
    @State private var cacheSize = PictureCache.shared.diskSize
    @State private var askClear = false
    @State private var reports = Diagnostics.reports()
    @State private var openReport: Diagnostics.ProblemReport?
    @State private var askDeleteReports = false
    @State private var facts: [(String, String)] = []

    var body: some View {
        VStack(alignment: .leading, spacing: dp(10)) {
            PaneTitle(text: L("settings_advanced"))
            PaneHeading(text: L("advanced_network"))
            SettingRow(title: L("advanced_speed"), subtitle: testing ? L("advanced_speed_testing") : (speed ?? L("advanced_speed_sub"))) {
                testSpeed()
            }
            SettingRow(title: L("advanced_check"), subtitle: L(checking ? "advanced_speed_testing" : "advanced_check_sub")) { check() }
            if let last = app.lastStream {
                SettingRow(title: L("advanced_source_speed"),
                           subtitle: testingSource ? L("advanced_speed_testing") : (sourceSpeed ?? L("advanced_source_speed_sub"))) {
                    testSource(last.0, last.1)
                }
            }

            PaneHeading(text: L("report_heading"))
            if reports.isEmpty {
                SettingRow(title: L("report_none"), subtitle: L("report_none_sub")) {}
            } else {
                ForEach(reports) { r in
                    SettingRow(title: r.reason, subtitle: dateTime(r.time) + "  ·  " + r.title) { openReport = r }
                }
                SettingRow(title: L("report_delete")) { askDeleteReports = true }
            }
            let played: [(String, String)] = Diagnostics.lastPlayback()
            if !played.isEmpty {
                PaneHeading(text: L("advanced_last_playback"))
                ForEach(Array(played.enumerated()), id: \.offset) { _, line in SettingRow(title: line.0, subtitle: line.1) {} }
            }

            PaneHeading(text: L("advanced_storage"))
            SettingRow(title: L("advanced_clear_images"), subtitle: L("advanced_images_size", cacheSize / (1024 * 1024))) {
                PictureCache.shared.clear()
                cacheSize = PictureCache.shared.diskSize
            }
            SettingRow(title: L("advanced_clear_continue"), subtitle: L("advanced_clear_continue_sub")) { askClear = true }

            PaneHeading(text: L("advanced_device"))
            ForEach(Array(facts.enumerated()), id: \.offset) { _, fact in
                SettingRow(title: fact.0, subtitle: fact.1.isEmpty ? L("advanced_none") : fact.1) {}
            }
        }
        .onAppear { facts = deviceFacts() }
        .fullScreenCover(isPresented: Binding(get: { reach != nil }, set: { if !$0 { reach = nil } })) {
            // A list to read: any choice closes it.
            let results: [Diagnostics.Reach] = reach ?? []
            ChoiceDialog(title: L("advanced_check"), choices: results.enumerated().map { i, r in
                Choice(id: String(i), label: r.name, detail: r.ms.map { L("advanced_latency", $0) } ?? L("advanced_check_down"))
            }, selected: "0", mark: false, onDismiss: { reach = nil }) { _ in reach = nil }
            .presentationBackground(.clear)
        }
        .fullScreenCover(item: $openReport) { report in
            ReportDetailsDialog(report: report) { openReport = nil }
                .presentationBackground(.clear)
        }
        .fullScreenCover(isPresented: $askDeleteReports) {
            ChoiceDialog(title: L("report_delete"), choices: [
                Choice(id: "keep", label: L("pin_cancel")), Choice(id: "delete", label: L("report_delete_confirm")),
            ], selected: "keep", mark: false, onDismiss: { askDeleteReports = false }) { picked in
                if picked == "delete" {
                    Diagnostics.clearReports()
                    reports = []
                }
                askDeleteReports = false
            }
            .presentationBackground(.clear)
        }
        .fullScreenCover(isPresented: $askClear) {
            ChoiceDialog(title: L("advanced_clear_continue"), choices: [
                Choice(id: "keep", label: L("pin_cancel")), Choice(id: "clear", label: L("advanced_clear")),
            ], selected: "keep", mark: false, onDismiss: { askClear = false }) { picked in
                if picked == "clear" {
                    app.history.clearContinue()
                    app.showNotice("advanced_cleared")
                }
                askClear = false
            }
            .presentationBackground(.clear)
        }
    }

    private func testSpeed() {
        guard !testing else { return }
        testing = true
        Task {
            do {
                let wait: Int = try await Diagnostics.latency()
                let mbit: Double = try await Diagnostics.speed()
                speed = String(format: "%.1f Mbit/s · ", mbit) + L("advanced_latency", wait)
            } catch {
                speed = L("advanced_speed_failed")
            }
            testing = false
        }
    }

    private func testSource(_ url: String, _ headers: [String: String]) {
        guard !testingSource else { return }
        testingSource = true
        Task {
            if let mbit = try? await Diagnostics.speed(url, headers: headers) {
                sourceSpeed = String(format: "%.1f Mbit/s", mbit)
            } else {
                sourceSpeed = L("advanced_speed_failed")
            }
            testingSource = false
        }
    }

    private func check() {
        guard !checking else { return }
        checking = true
        var places: [(String, String)] = []
        let server: AccountServer = AccountServer.morivia
        if !server.url.isEmpty { places.append((L("advanced_check_account"), server.url + "/auth/v1/health")) }
        places.append(("TMDB", "https://api.themoviedb.org/3/configuration"))
        for addon in app.addons.addons { places.append((addon.name, addon.manifestUrl)) }
        Task {
            reach = await Diagnostics.reach(places)
            checking = false
        }
    }

    private func deviceFacts() -> [(String, String)] {
        let decoders: String = Diagnostics.decoders()
            .map { "\($0.0) (\(L($0.1 ? "advanced_hardware" : "advanced_software")))" }
            .joined(separator: ", ")
        return [
            (L("advanced_model"), Diagnostics.device()),
            (L("advanced_screen"), Diagnostics.screen()),
            (L("advanced_hdr"), Diagnostics.hdr().joined(separator: ", ")),
            (L("advanced_decoders"), decoders),
            (L("advanced_crash"), Diagnostics.lastCrash() ?? ""),
        ]
    }
}

func dateTime(_ ms: Int64) -> String {
    let formatter = DateFormatter()
    formatter.locale = Strings.locale
    formatter.dateStyle = .short
    formatter.timeStyle = .short
    return formatter.string(from: Date(timeIntervalSince1970: TimeInterval(ms) / 1000))
}

/// One saved report in full, with a button to close it.
struct ReportDetailsDialog: View {
    let report: Diagnostics.ProblemReport
    let onDismiss: () -> Void

    var body: some View {
        MoriviaDialog(width: dp(640), onDismiss: onDismiss) {
            Text(report.reason).font(MoriviaText.title).foregroundStyle(.white)
            Text(dateTime(report.time) + "  ·  " + report.title).font(MoriviaText.small).foregroundStyle(MoriviaColors.textSecondary)
            // Label and value side by side, so a whole report fits on the screen. The reason is already the heading.
            VStack(alignment: .leading, spacing: dp(8)) {
                ForEach(Array(report.lines.dropFirst().enumerated()), id: \.offset) { _, line in
                    HStack(alignment: .top, spacing: 0) {
                        Text(line.0).font(MoriviaText.small).foregroundStyle(MoriviaColors.textTertiary).frame(width: dp(170), alignment: .leading)
                        Text(line.1).font(MoriviaText.small).foregroundStyle(.white).lineLimit(2)
                    }
                }
            }
            .padding(.top, dp(10))
            CapsuleButton(L("report_close"), primary: true, action: onDismiss)
                .padding(.top, dp(12))
        }
    }
}
