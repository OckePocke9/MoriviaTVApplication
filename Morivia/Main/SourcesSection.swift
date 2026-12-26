import SwiftUI

/// What is open over the sources' settings.
private enum SourcesAsk: Equatable {
    case most, sort, perResolution, perQuality, largest, smallest, words, pattern, nameLine, detailsLine, newGroup
    case part(ReleasePart)
}

/// What a value of a release does in the list.
private enum PickState: Int, CaseIterable {
    case none, prefer, require, hide

    /// What it is called; nothing for a value that comes as it comes.
    var word: String? {
        switch self {
        case .none: return nil
        case .prefer: return L("pick_prefer")
        case .require: return L("pick_require")
        case .hide: return L("pick_hide")
        }
    }
}

private extension Pick {
    func state(of value: String) -> PickState {
        if preferred.contains(value) { return .prefer }
        if required.contains(value) { return .require }
        return excluded.contains(value) ? .hide : .none
    }

    /// OK moves a value on: as it comes, prefer, require, hide, and as it comes again.
    func movedOn(_ value: String) -> Pick {
        let next = PickState(rawValue: state(of: value).rawValue + 1) ?? .none
        var made = self
        made.preferred.remove(value)
        made.required.remove(value)
        made.excluded.remove(value)
        switch next {
        case .none: break
        case .prefer: made.preferred.insert(value)
        case .require: made.required.insert(value)
        case .hide: made.excluded.insert(value)
        }
        return made
    }

    /// "Prefer 2 · Hide 1".
    var summary: String {
        let counts: [(PickState, Int)] = [(.prefer, preferred.count), (.require, required.count), (.hide, excluded.count)]
        let told: [String] = counts.compactMap { state, count in count > 0 ? "\(state.word ?? "") \(count)" : nil }
        return told.isEmpty ? L("rules_any") : told.joined(separator: "  ·  ")
    }
}

private func partName(_ part: ReleasePart) -> String {
    switch part {
    case .resolution: return L("part_resolution")
    case .quality: return L("part_quality")
    case .visual: return L("part_visual")
    case .audio: return L("part_audio")
    case .channels: return L("part_channels")
    case .encode: return L("part_encode")
    case .language: return L("part_language")
    case .group: return L("part_group")
    }
}

private func sortName(_ sort: String) -> String {
    switch sort {
    case SourceRules.sortQuality: return L("rules_sort_quality")
    case SourceRules.sortLargest: return L("rules_sort_largest")
    case SourceRules.sortSmallest: return L("rules_sort_smallest")
    default: return L("rules_sort_source")
    }
}

/**
 * Settings > Integrations: which sources are listed, in what order, and how they read. Kept for this profile; "Show hidden" in the
 * source list still shows everything.
 */
struct SourceSettings: View {
    @Environment(AppModel.self) private var app
    @Environment(\.settingsPlace) private var place
    @State private var ask: SourcesAsk?

    private static let counts = [0, 5, 10, 20, 30, 50, 100], few = [0, 1, 2, 3, 5, 10]
    private static let largestSizes = [0, 2, 5, 10, 20, 40, 80], smallestSizes = [0, 1, 2, 4, 8, 15]
    private static let sorts = [SourceRules.sortSource, SourceRules.sortQuality, SourceRules.sortLargest, SourceRules.sortSmallest]

    private var rules: SourceRules { app.settings.rules }

    private func change(_ edit: (inout SourceRules) -> Void) {
        var made = rules
        edit(&made)
        app.settings.changeRules(made)
    }

    private func count(_ n: Int) -> String { n == 0 ? L("sources_all") : String(n) }
    private func gigabytes(_ n: Int) -> String { n == 0 ? L("rules_any") : "\(n) GB" }
    private func orDash(_ text: String) -> String { text.trimmed.isEmpty ? "—" : text }
    private func orOriginal(_ text: String) -> String { text.trimmed.isEmpty ? L("sources_original") : text }

    var body: some View {
        let rules = rules
        VStack(alignment: .leading, spacing: dp(10)) {
            note("sources_intro")
            results(rules)
            choosing(rules)
            reading(rules)
        }
        .overDialog(ask) { window($0) }
    }

    private func note(_ key: String) -> some View {
        Text(L(key)).font(MoriviaText.small).foregroundStyle(MoriviaColors.textSecondary)
    }

    /// How many sources, of what size and in what order.
    @ViewBuilder
    private func results(_ rules: SourceRules) -> some View {
        let each = "  ·  " + L("sources_limit_sub")
        PaneHeading(text: L("sources_results"))
        SettingRow(title: L("sources_max"), subtitle: count(rules.maxResults)) { ask = .most }
        SettingRow(title: L("rules_sort"), subtitle: sortName(rules.sort)) { ask = .sort }
        SettingRow(title: L("sources_per_res"), subtitle: count(rules.perResolution) + each) { ask = .perResolution }
        SettingRow(title: L("sources_per_quality"), subtitle: count(rules.perQuality) + each) { ask = .perQuality }
        SettingRow(title: L("rules_smallest"), subtitle: gigabytes(rules.minGb)) { ask = .smallest }
        SettingRow(title: L("rules_largest"), subtitle: gigabytes(rules.maxGb)) { ask = .largest }
    }

    /// What is sorted first, required or hidden.
    @ViewBuilder
    private func choosing(_ rules: SourceRules) -> some View {
        PaneHeading(text: L("sources_picks"))
        note("sources_picks_sub")
        ForEach(ReleasePart.allCases, id: \.self) { part in
            SettingRow(title: partName(part), subtitle: rules.pick(part).summary, name: "part:" + part.key) { ask = .part(part) }
        }
        SettingRow(title: L("rules_words"), subtitle: orDash(rules.excludeWords)) { ask = .words }
        SettingRow(title: L("rules_pattern"), subtitle: orDash(rules.excludePattern)) { ask = .pattern }
    }

    /// How a source reads in the list.
    @ViewBuilder
    private func reading(_ rules: SourceRules) -> some View {
        PaneHeading(text: L("sources_format"))
        SettingRow(title: L("sources_name"), subtitle: orOriginal(rules.nameTemplate)) { ask = .nameLine }
        SettingRow(title: L("sources_details"), subtitle: orOriginal(rules.detailsTemplate)) { ask = .detailsLine }
        if !rules.nameTemplate.trimmed.isEmpty || !rules.detailsTemplate.trimmed.isEmpty {
            SettingRow(title: L("sources_reset"), subtitle: L("sources_reset_sub")) {
                change { $0.nameTemplate = ""; $0.detailsTemplate = "" }
                // This row goes with what it reset.
                place?.give(L("sources_name"))
            }
        }
    }

    private func close() { ask = nil }

    @ViewBuilder
    private func window(_ ask: SourcesAsk) -> some View {
        switch ask {
        case .most: number("sources_max", Self.counts, rules.maxResults, count) { n in change { $0.maxResults = n } }
        case .perResolution: number("sources_per_res", Self.few, rules.perResolution, count) { n in change { $0.perResolution = n } }
        case .perQuality: number("sources_per_quality", Self.few, rules.perQuality, count) { n in change { $0.perQuality = n } }
        case .largest: number("rules_largest", Self.largestSizes, rules.maxGb, gigabytes) { n in change { $0.maxGb = n } }
        case .smallest: number("rules_smallest", Self.smallestSizes, rules.minGb, gigabytes) { n in change { $0.minGb = n } }
        case .sort:
            ChoiceDialog(title: L("rules_sort"), choices: Self.sorts.map { Choice(id: $0, label: sortName($0)) }, selected: rules.sort,
                         onDismiss: close) { picked in
                change { $0.sort = picked }
                close()
            }
        case .part(let part): PickDialog(part: part, onAddGroup: { self.ask = .newGroup }, onDismiss: close)
        case .words, .pattern, .nameLine, .detailsLine, .newGroup: writing(ask)
        }
    }

    private func number(_ title: String, _ values: [Int], _ now: Int, _ label: (Int) -> String, _ onPick: @escaping (Int) -> Void) -> some View {
        ChoiceDialog(title: L(title), choices: values.map { Choice(id: String($0), label: label($0)) }, selected: String(now),
                     onDismiss: close) { picked in
            if let n = Int(picked) { onPick(n) }
            close()
        }
    }

    /// What is written with the keyboard.
    @ViewBuilder
    private func writing(_ ask: SourcesAsk) -> some View {
        switch ask {
        case .words:
            line("rules_words", hint: L("rules_words_hint"), rules.excludeWords) { text in change { $0.excludeWords = text } }
        case .pattern:
            line("rules_pattern", hint: L("playback_rule_hint"), rules.excludePattern) { text in
                // A pattern that is none is not kept.
                if (try? NSRegularExpression(pattern: text)) != nil || text.isEmpty { change { $0.excludePattern = text } }
            }
        case .nameLine:
            line("sources_name", hint: "{resolution} {quality} {visual}", message: fields, rules.nameTemplate) { text in
                change { $0.nameTemplate = text }
            }
        case .detailsLine:
            line("sources_details", hint: "{audio} {channels} · {size} · {group}", message: fields, rules.detailsTemplate) { text in
                change { $0.detailsTemplate = text }
            }
        case .newGroup:
            TextEntryDialog(title: L("sources_add_group"), hint: L("sources_group_hint"), confirmLabel: L("playback_save"),
                            onDismiss: { self.ask = .part(.group) }) { text in
                let added = Set(text.split(separator: ",").map { String($0).trimmed.lowercased() }.filter { !$0.isEmpty })
                // A new group starts as hidden, the most common wish; OK in the list changes it.
                if !added.isEmpty {
                    var pick = rules.pick(.group)
                    pick.excluded.formUnion(added)
                    app.settings.changeRules(rules.with(.group, pick))
                }
                self.ask = .part(.group)
            }
        default: EmptyView()
        }
    }

    private var fields: String {
        L("sources_template_sub") + "\n" + L("sources_fields", SourceRules.fields.map { "{\($0)}" }.joined(separator: " "))
    }

    private func line(_ title: String, hint: String, message: String? = nil, _ now: String, _ keep: @escaping (String) -> Void) -> some View {
        TextEntryDialog(title: L(title), message: message, hint: hint, initial: now, confirmLabel: L("playback_save"), allowBlank: true,
                        onDismiss: close) { text in
            keep(text.trimmed)
            close()
        }
    }
}

/// Every value of one part of a release, each pressed through prefer, require, hide and back. Stays open until Back.
private struct PickDialog: View {
    let part: ReleasePart
    let onAddGroup: () -> Void
    let onDismiss: () -> Void
    @Environment(AppModel.self) private var app
    @FocusState private var focus: String?

    private static let add = "\u{0}add"

    private var pick: Pick { app.settings.rules.pick(part) }

    private var rows: [Choice] {
        switch part {
        case .language: return spokenLanguageChoices() + [Choice(id: SourceRules.multi, label: "Multi")]
        case .group:
            let named: [String] = pick.preferred.union(pick.required).union(pick.excluded).sorted()
            return [Choice(id: Self.add, label: "+ " + L("sources_add_group"))] + named.map { Choice(id: $0, label: $0.uppercased()) }
        default: return part.values.map { Choice(id: $0, label: $0 == Release.unknown ? L("rules_other") : $0) }
        }
    }

    var body: some View {
        let rows = rows, pick = pick
        MoriviaDialog(width: dp(600), onDismiss: onDismiss) {
            VStack(alignment: .leading, spacing: dp(6)) {
                Text(partName(part)).font(MoriviaText.title).foregroundStyle(.white)
                Text(L("sources_picks_sub") + (part == .language ? "\n" + L("pick_language_note") : ""))
                    .font(MoriviaText.small).foregroundStyle(MoriviaColors.textSecondary)
            }
            FittingScroll(most: dp(360)) {
                LazyVStack(spacing: dp(8)) {
                    ForEach(rows) { row in
                        let state: PickState = row.id == Self.add ? .none : pick.state(of: row.id)
                        FocusButton(action: { press(row.id) }) { focused in
                            ChoiceRow(choice: Choice(id: row.id, label: row.label, detail: state.word), chosen: state != .none, focused: focused)
                        }
                        .focused($focus, equals: row.id)
                    }
                }
            }
        }
        .task { await takeFocus({ focus != nil }, { focus = rows.first?.id }) }
    }

    private func press(_ value: String) {
        if value == Self.add { return onAddGroup() }
        let rules = app.settings.rules
        app.settings.changeRules(rules.with(part, rules.pick(part).movedOn(value)))
    }
}
