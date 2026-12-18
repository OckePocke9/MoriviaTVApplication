import SwiftUI

/// A toggle bound to one profile setting by its Android key.
struct KeyToggle: View {
    let title: String
    var subtitle: String? = nil
    let key: String
    let checked: Bool
    @Environment(AppModel.self) private var app

    var body: some View {
        SettingToggle(title: title, subtitle: subtitle, checked: checked) { app.settings.set(key, $0) }
    }
}

/// Settings → Layout: cards, Home's rows, the hero, the side menu, motion, trailers and the parts of the title page.
struct LayoutPane: View {
    @Environment(AppModel.self) private var app
    @State private var choosing = ""
    @State private var askClear = false
    @State private var editingPosters = false

    var body: some View {
        let s = app.settings
        VStack(alignment: .leading, spacing: dp(10)) {
            PaneTitle(text: L("settings_layout"))
            SettingRow(title: L("layout_card_size"), subtitle: sizeName(s.cardSize)) { choosing = "size" }
            KeyToggle(title: L("layout_landscape"), key: "landscape_cards", checked: s.landscapeCards)
            KeyToggle(title: L("layout_labels"), key: "poster_labels", checked: s.posterLabels)
            KeyToggle(title: L("layout_library_marks"), subtitle: L("layout_library_marks_sub"), key: "library_marks", checked: s.libraryMarks)
            KeyToggle(title: L("layout_hero"), key: "show_hero", checked: s.showHero)
            KeyToggle(title: L("layout_full_hero"), key: "full_hero", checked: s.fullHero)
            KeyToggle(title: L("layout_hero_trailers"), subtitle: L("layout_hero_trailers_sub"), key: "hero_trailers", checked: s.heroTrailers)
            if s.heroTrailers {
                KeyToggle(title: L("layout_hero_trailers_muted"), subtitle: L("layout_hero_trailers_muted_sub"),
                          key: "hero_trailers_muted", checked: s.heroTrailersMuted)
            }
            KeyToggle(title: L("layout_continue"), key: "show_continue", checked: s.showContinue)
            KeyToggle(title: L("layout_new_episodes"), subtitle: L("layout_new_episodes_sub"), key: "show_new_episodes", checked: s.showNewEpisodes)
            KeyToggle(title: L("tab_live"), subtitle: L("layout_live_tv_sub"), key: "live_tv", checked: s.liveTv)
            KeyToggle(title: L("layout_live_row"), subtitle: L("layout_live_row_sub"), key: "show_live_row", checked: s.showLiveRow)
            KeyToggle(title: L("layout_home_row"), subtitle: L("layout_home_row_sub"), key: "home_screen_row", checked: s.homeScreenRow)
            KeyToggle(title: L("layout_furthest"), subtitle: L("layout_furthest_sub"), key: "next_from_furthest", checked: s.nextFromFurthest)
            KeyToggle(title: L("layout_unaired"), key: "show_unaired", checked: s.showUnaired)
            KeyToggle(title: L("layout_hide_unreleased"), key: "hide_unreleased", checked: s.hideUnreleased)
            KeyToggle(title: L("layout_type"), key: "show_catalog_type", checked: s.showCatalogType)
            KeyToggle(title: L("layout_addon"), key: "show_addon_name", checked: s.showAddonName)
            KeyToggle(title: L("layout_blur"), subtitle: L("layout_blur_sub"), key: "blur_unwatched", checked: s.blurUnwatched)
            KeyToggle(title: L("layout_glow"), key: "focus_glow", checked: s.focusGlow)
            KeyToggle(title: L("layout_sidebar_names"), key: "sidebar_names", checked: s.sidebarNames)
            KeyToggle(title: L("layout_rail_labels"), key: "rail_labels", checked: s.railLabels)
            SettingRow(title: L("settings_search_history_clear"), subtitle: L("settings_search_history_clear_sub")) { askClear = true }
            KeyToggle(title: L("layout_reduce_motion"), subtitle: L("layout_reduce_motion_sub"), key: "reduce_motion", checked: s.reduceMotion)
            SettingRow(title: L("layout_showcase"), subtitle: L("layout_showcase_sub") + "  ·  " + showcaseName(s.showcaseMinutes)) { choosing = "showcase" }
            SettingRow(title: L("layout_poster_pattern"), subtitle: s.posterPattern.isEmpty ? L("layout_poster_pattern_sub") : s.posterPattern) {
                editingPosters = true
            }
            PaneHeading(text: L("detail_trailers"))
            KeyToggle(title: L("layout_trailer_autoplay"), subtitle: L("layout_trailer_autoplay_sub"), key: "trailer_autoplay", checked: s.trailerAutoplay)
            if s.trailerAutoplay {
                SettingRow(title: L("layout_trailer_delay"), subtitle: L("layout_trailer_delay_sub") + "  ·  \(s.trailerDelaySeconds) s") {
                    choosing = "delay"
                }
                KeyToggle(title: L("layout_trailer_background"), subtitle: L("layout_trailer_background_sub"),
                          key: "trailer_in_background", checked: s.trailerInBackground)
                if s.trailerInBackground {
                    KeyToggle(title: L("layout_trailer_pause_scroll"), subtitle: L("layout_trailer_pause_scroll_sub"),
                              key: "trailer_pause_on_scroll", checked: s.trailerPauseOnScroll)
                }
            }
            KeyToggle(title: L("layout_trailer_button"), subtitle: L("layout_trailer_button_sub"), key: "trailer_button", checked: s.trailerButton)
            KeyToggle(title: L("layout_trailer_4k"), subtitle: L("layout_trailer_4k_sub"), key: "trailer_4k", checked: s.trailer4k)
            PaneHeading(text: L("layout_detail_page"))
            ForEach(detailParts, id: \.0) { part in
                SettingToggle(title: L(part.1), checked: !s.hiddenDetail.contains(part.0)) { s.showDetail(part.0, $0) }
            }
        }
        .fullScreenCover(isPresented: Binding(get: { !choosing.isEmpty }, set: { if !$0 { choosing = "" } })) {
            chooser.presentationBackground(.clear)
        }
        .fullScreenCover(isPresented: $askClear) {
            MoriviaDialog(onDismiss: { askClear = false }) {
                Text(L("settings_search_history_ask")).font(MoriviaText.title).foregroundStyle(.white)
                HStack(spacing: dp(12)) {
                    CapsuleButton(L("search_recent_clear"), primary: true) {
                        app.search.clearRecent()
                        askClear = false
                        app.showNotice("settings_search_history_cleared")
                    }
                    CapsuleButton(L("pin_cancel")) { askClear = false }
                }
            }
            .presentationBackground(.clear)
        }
        .fullScreenCover(isPresented: $editingPosters) {
            PosterPatternDialog(initial: app.settings.posterPattern) { value in
                if let value { app.settings.changePosterPattern(value) }
                editingPosters = false
            }
            .presentationBackground(.clear)
        }
    }

    private let detailParts: [(String, String)] = [
        ("cast", "detail_cast"), ("collection", "layout_detail_collection"), ("trailers", "detail_trailers"),
        ("similar", "detail_similar"), ("comments", "detail_comments"), ("companies", "detail_companies"),
    ]

    private func sizeName(_ size: String) -> String {
        switch size {
        case ProfileSettings.cardSmall: return L("layout_small")
        case ProfileSettings.cardLarge: return L("layout_large")
        default: return L("layout_medium")
        }
    }

    private func showcaseName(_ minutes: Int) -> String {
        minutes == 0 ? L("plugins_off") : Lp("layout_showcase_after", minutes)
    }

    @ViewBuilder
    private var chooser: some View {
        let s = app.settings
        switch choosing {
        case "size":
            let sizes: [String] = [ProfileSettings.cardSmall, ProfileSettings.cardMedium, ProfileSettings.cardLarge]
            ChoiceDialog(title: L("layout_card_size"), choices: sizes.map { Choice(id: $0, label: sizeName($0)) },
                         selected: s.cardSize, onDismiss: { choosing = "" }) { picked in
                s.set("card_size", picked)
                choosing = ""
            }
        case "showcase":
            ChoiceDialog(title: L("layout_showcase"), choices: [0, 1, 2, 5, 10, 20].map { Choice(id: String($0), label: showcaseName($0)) },
                         selected: String(s.showcaseMinutes), onDismiss: { choosing = "" }) { picked in
                s.set("showcase_minutes", Int(picked) ?? ProfileSettings.showcaseDefault)
                choosing = ""
            }
        default:
            ChoiceDialog(title: L("layout_trailer_delay"), choices: (3...15).map { Choice(id: String($0), label: "\($0) s") },
                         selected: String(s.trailerDelaySeconds), onDismiss: { choosing = "" }) { picked in
                s.set("trailer_delay_seconds", Int(picked) ?? 7)
                choosing = ""
            }
        }
    }
}

/// The address pattern for posters by IMDb id, typed with the TV's keyboard; empty uses the usual posters.
private struct PosterPatternDialog: View {
    let initial: String
    /// The new pattern, or nil when cancelled.
    let onDone: (String?) -> Void
    @State private var text = ""
    @FocusState private var field: Bool

    var body: some View {
        MoriviaDialog(width: dp(560), onDismiss: { onDone(nil) }) {
            Text(L("layout_poster_pattern")).font(MoriviaText.title).foregroundStyle(.white)
            Text(L("layout_poster_pattern_help")).font(MoriviaText.small).foregroundStyle(MoriviaColors.textSecondary)
            TextField("", text: $text).focused($field)
            HStack(spacing: dp(12)) {
                CapsuleButton(L("editor_save"), primary: true) { onDone(text) }
                CapsuleButton(L("pin_cancel")) { onDone(nil) }
            }
        }
        .onAppear {
            text = initial
            field = true
        }
    }
}
