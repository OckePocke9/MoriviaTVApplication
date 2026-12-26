import SwiftUI

/// A heading with a row of cards under it, on a page from edge to edge.
struct HeadedRow<Cards: View>: View {
    let heading: String
    let row: String
    /// The card the row is entered at.
    let first: String?
    let spacing: CGFloat
    let focus: FocusState<CardKey?>.Binding
    let cards: () -> Cards

    init(_ heading: String, _ row: String, first: String?, spacing: CGFloat = dp(18), focus: FocusState<CardKey?>.Binding,
         @ViewBuilder cards: @escaping () -> Cards) {
        self.heading = heading
        self.row = row
        self.first = first
        self.spacing = spacing
        self.focus = focus
        self.cards = cards
    }

    var body: some View {
        VStack(alignment: .leading, spacing: dp(12)) {
            RowHeading(heading)
            CardRow(id: row, first: first, focus: focus, spacing: spacing, inset: TitleRow.start, toEdge: true, cards: cards)
        }
    }
}

struct RowHeading: View {
    let text: String
    init(_ text: String) { self.text = text }

    var body: some View {
        Text(text).font(MoriviaText.rowTitle).foregroundStyle(.white).lineLimit(1).padding(.leading, TitleRow.start)
    }
}

// MARK: - People

extension CreditPerson {
    /// Its card on the page: one person can both direct and play.
    var cardName: String { "\(id)/\(job ?? "")" }
}

extension TmdbCompany {
    /// A company and a network can have the same number.
    var cardName: String { "\(network)/\(id)" }
}

/// Cast and crew with a photo; OK shows the person's page.
struct CreditCard: View {
    let person: CreditPerson
    @Environment(AppModel.self) private var app

    private var role: String? {
        switch person.job {
        case nil: person.character
        case "Director": L("detail_director")
        case "Creator": L("detail_creator")
        default: L("detail_writer")
        }
    }

    var body: some View {
        let part: String = role ?? ""
        FocusButton(action: { app.trail.openEntity(.person(id: person.id, name: person.name)) }) { focused in
            VStack(spacing: 0) {
                ZStack {
                    Text(initials(person.name)).font(MoriviaText.title).foregroundStyle(.white)
                    if let photo = person.photo { CachedPicture(url: photo) }
                }
                .frame(width: dp(100), height: dp(100))
                .background(MoriviaColors.glassButton)
                .clipShape(Circle())
                .overlay(Circle().strokeBorder(Color.white.opacity(focused ? 1 : 0), lineWidth: dp(2)))
                .scaleEffect(focusZoom(focused, 1.08, reduce: app.settings.reduceMotion))
                // Under the name, who they are in the title: the character, or the job. One line each, always kept, so every
                // card is as tall as the others and the part sits right under the name.
                Text(ownDirection(person.name))
                    .foregroundStyle(focused ? Color.white : MoriviaColors.textSecondary)
                    .padding(.top, dp(10))
                Text(part.trimmed.isEmpty ? " " : ownDirection(part)).foregroundStyle(MoriviaColors.textTertiary)
            }
            .font(MoriviaText.small)
            .lineLimit(1)
            .frame(width: dp(124))
        }
    }
}

/// A person known only by name: a round badge with initials. OK searches for the name.
struct NameCard: View {
    let person: NamedPerson
    @Environment(AppModel.self) private var app

    var body: some View {
        FocusButton(action: search) { focused in
            VStack(spacing: 0) {
                Text(initials(person.name))
                    .font(MoriviaText.title)
                    .foregroundStyle(focused ? MoriviaColors.inkDark : .white)
                    .frame(width: dp(96), height: dp(96))
                    .background(focused ? Color.white : MoriviaColors.glassButton, in: Circle())
                Text(ownDirection(person.name))
                    .foregroundStyle(focused ? Color.white : MoriviaColors.textSecondary)
                    .lineLimit(2)
                    .multilineTextAlignment(.center)
                    .padding(.top, dp(10))
                Text(person.roles.joined(separator: ", ")).foregroundStyle(MoriviaColors.textTertiary).lineLimit(1)
            }
            .font(MoriviaText.small)
            .frame(width: dp(124))
        }
    }

    /// Leaves the title's page and shows what the add-ons find for the name.
    private func search() {
        ScreenLeave.shared.run {
            app.trail.clear()
            app.seeAll = nil
            app.continueAll = false
            app.search.type(person.name)
            app.search.submit()
            app.mainTab = .search
        }
    }
}

func initials(_ name: String) -> String {
    name.split(separator: " ").prefix(2).compactMap { $0.first.map { String($0).uppercased() } }.joined()
}

// MARK: - Trailers and companies

/// A trailer by its YouTube picture.
struct TrailerCard: View {
    let id: String
    let onPlay: () -> Void
    @Environment(AppModel.self) private var app
    @Environment(\.moriviaSurfaces) private var surfaces

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: dp(12))
        FocusButton(action: onPlay) { focused in
            ZStack {
                // No YouTube picture while trailers are paused (see YouTubeTrailers.trailersPaused).
                if !YouTubeTrailers.trailersPaused { CachedPicture(url: "https://i.ytimg.com/vi/\(id)/mqdefault.jpg") }
                ArtBadge(text: "▶")
            }
            .frame(width: dp(224), height: dp(126))
            .background(surfaces.cardRest)
            .clipShape(shape)
            .overlay(shape.strokeBorder(Color.white.opacity(focused ? 1 : 0), lineWidth: dp(2)))
            .scaleEffect(focusZoom(focused, 1.06, reduce: app.settings.reduceMotion))
        }
    }
}

/// A production company or network, on a card light or dark, whichever keeps its logo readable.
struct CompanyCard: View {
    let company: TmdbCompany
    @Environment(AppModel.self) private var app
    @State private var logo: UIImage?
    @State private var pale = false

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: dp(12))
        FocusButton(action: open) { focused in
            ZStack {
                if let logo {
                    Image(uiImage: logo).resizable().scaledToFit().transition(.opacity)
                } else if company.logo == nil {
                    Text(company.name).font(MoriviaText.small).foregroundStyle(MoriviaColors.inkDark).lineLimit(2).multilineTextAlignment(.center)
                }
            }
            .padding(dp(14))
            .frame(width: dp(150), height: dp(76))
            .background(pale ? Self.dark : Color.white.opacity(focused ? 1 : 0.82))
            .clipShape(shape)
            .overlay(shape.strokeBorder(Color.white.opacity(focused ? 1 : 0), lineWidth: dp(2)))
            .scaleEffect(focusZoom(focused, 1.08, reduce: app.settings.reduceMotion))
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(company.name)
        }
        .task(id: company.logo) {
            guard logo == nil, let url = company.logo else { return }
            if let known = PictureCache.shared.cached(url) {
                logo = known
                pale = Self.isPale(known)
                return
            }
            guard let loaded = await PictureCache.shared.load(url), !Task.isCancelled else { return }
            withAnimation(Soft.motion()) {
                logo = loaded
                pale = Self.isPale(loaded)
            }
        }
    }

    private static let dark = Color(red: 0x2A / 255, green: 0x2A / 255, blue: 0x30 / 255)

    private func open() { app.trail.openEntity(.company(id: company.id, name: company.name, network: company.network)) }

    /// Whether a see-through logo is drawn in white or near white, and so needs a dark card.
    private static func isPale(_ image: UIImage) -> Bool {
        let side = 40
        guard let picture = image.cgImage,
              let context = CGContext(data: nil, width: side, height: side, bitsPerComponent: 8, bytesPerRow: side * 4,
                                      space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue) else { return false }
        context.draw(picture, in: CGRect(x: 0, y: 0, width: side, height: side))
        guard let bytes = context.data?.assumingMemoryBound(to: UInt8.self) else { return false }
        return LogoTone.isPale(UnsafeBufferPointer(start: bytes, count: side * side * 4))
    }
}

/// How light a logo is.
enum LogoTone {
    /// [pixels] are red, green, blue and opacity, the colours already dimmed by their opacity.
    static func isPale(_ pixels: UnsafeBufferPointer<UInt8>) -> Bool {
        var total = 0.0
        var count = 0
        for at in stride(from: 0, to: pixels.count - 3, by: 4) where pixels[at + 3] >= 128 {
            let light: Double = 0.299 * Double(pixels[at]) + 0.587 * Double(pixels[at + 1]) + 0.114 * Double(pixels[at + 2])
            total += light * 255 / Double(pixels[at + 3])
            count += 1
        }
        return count > 0 && total / Double(count) > 200
    }
}

// MARK: - Comments

/// Comments and reviews as cards; one with spoilers keeps its text to itself until opened.
struct CommentsRow: View {
    let comments: [TitleComment]
    let focus: FocusState<CardKey?>.Binding
    @State private var open: TitleComment?

    var body: some View {
        HeadedRow(L("detail_comments"), TitleRow.comments, first: comments.first.map { "\($0.id)" }, spacing: dp(16), focus: focus) {
            ForEach(comments.map { CommentOfRow(card: "\($0.id)", comment: $0) }, id: \.card) { one in
                CommentCard(comment: one.comment) { open = one.comment }.card(CardKey(row: TitleRow.comments, card: one.card), focus)
            }
        }
        .overDialog(open) { comment in CommentDialog(comment: comment) { open = nil } }
    }
}

private struct CommentOfRow {
    let card: String
    let comment: TitleComment
}

private struct CommentCard: View {
    let comment: TitleComment
    let onOpen: () -> Void
    @Environment(AppModel.self) private var app
    @Environment(\.moriviaSurfaces) private var surfaces

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: dp(14))
        FocusButton(action: onOpen) { focused in
            VStack(alignment: .leading, spacing: dp(8)) {
                CommentHeading(comment: comment)
                Text(comment.spoiler ? L("comment_spoiler") : ownDirection(comment.text))
                    .font(MoriviaText.small)
                    .foregroundStyle(comment.spoiler ? MoriviaColors.textTertiary : MoriviaColors.textSecondary)
                    .lineLimit(4)
                    .multilineTextAlignment(.leading)
            }
            .padding(dp(16))
            .frame(width: dp(300), height: dp(140), alignment: .topLeading)
            .background(surfaces.cardRest)
            .clipShape(shape)
            .overlay(shape.strokeBorder(Color.white.opacity(focused ? 1 : 0), lineWidth: dp(2)))
            .scaleEffect(focusZoom(focused, 1.05, reduce: app.settings.reduceMotion))
        }
    }
}

private struct CommentHeading: View {
    let comment: TitleComment

    var body: some View {
        let parts: [String?] = [
            comment.user.trimmed.isEmpty ? "Trakt" : comment.user,
            comment.stars.map { "★ \($0)" },
            comment.review ? L("comment_review") : nil,
            comment.likes > 0 ? "♥ \(comment.likes)" : nil,
        ]
        // A fixed line keeps every card the same, also when a name has a symbol taller than the text.
        Text(joinFacts(parts.compactMap { $0 }))
            .font(MoriviaText.small)
            .foregroundStyle(.white)
            .lineLimit(1)
            .frame(height: dp(22), alignment: .leading)
    }
}

private struct CommentDialog: View {
    let comment: TitleComment
    let onDismiss: () -> Void
    @FocusState private var close: Bool

    var body: some View {
        MoriviaDialog(width: dp(720), spacing: 0, onDismiss: onDismiss) {
            CommentHeading(comment: comment)
            ScrollArea(most: dp(320)) {
                Text(ownDirection(comment.text)).font(MoriviaText.body).lineSpacing(dp(4)).foregroundStyle(.white)
            }
            .padding(.top, dp(12))
            ClosingButton(L("addons_close"), action: onDismiss).focused($close).padding(.top, dp(16))
        }
        .onAppear { close = true }
    }
}

/// The comments on one episode, with spoilers hidden until asked for.
struct EpisodeCommentsDialog: View {
    let meta: MetaDetail
    let video: Video
    let onDismiss: () -> Void
    @State private var comments: [TitleComment]?
    @State private var loading = true
    @State private var spoilers = false
    @FocusState private var close: Bool

    var body: some View {
        MoriviaDialog(width: dp(720), spacing: 0, onDismiss: onDismiss) {
            Text(video.title.trimmed.isEmpty ? meta.name : video.title).font(MoriviaText.title).foregroundStyle(.white).lineLimit(1)
            list.padding(.top, dp(12))
            HStack(spacing: dp(14)) {
                ClosingButton(L("addons_close"), action: onDismiss).focused($close)
                if comments?.contains(where: \.spoiler) == true {
                    CapsuleButton(L(spoilers ? "comments_hide_spoilers" : "comments_show_spoilers"), softText: true) { spoilers.toggle() }
                        .transition(.opacity)
                }
            }
            .padding(.top, dp(16))
        }
        .animation(Soft.motion(), value: loading)
        .onAppear { close = true }
        .task(id: video.id) {
            let found: [TitleComment]? = await TraktPublic.comments(meta.type, meta.id, season: video.season, episode: video.episode)
            if Task.isCancelled { return }
            comments = found
            loading = false
        }
    }

    @ViewBuilder
    private var list: some View {
        if loading {
            MoriviaSpinner(size: dp(28))
        } else if let comments, !comments.isEmpty {
            ScrollArea(most: dp(300)) {
                ForEach(comments) { comment in
                    let hidden: Bool = comment.spoiler && !spoilers
                    CommentHeading(comment: comment)
                    SoftChange(value: hidden ? L("comment_spoiler_hidden") : ownDirection(comment.text)) {
                        Text($0).font(MoriviaText.body).lineSpacing(dp(4)).foregroundStyle(MoriviaColors.textSecondary)
                    }
                    .padding(.top, dp(4))
                    .padding(.bottom, dp(16))
                }
            }
        } else {
            Text(L(comments == nil ? "comments_failed" : "comments_none")).font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary)
        }
    }
}

// MARK: - The episodes' ratings

/// One season at a time: a season is picked at the top, its episodes are listed below.
struct EpisodeRatingsDialog: View {
    let meta: MetaDetail
    let onDismiss: () -> Void
    @State private var ratings: [Int: [Int: Double]]?
    @State private var loading = true
    @State private var season: Int?
    @State private var row = Glide(across: true)
    @State private var span: CGFloat = 0
    @FocusState private var close: Bool
    @FocusState private var chip: Int?

    private static let pad = dp(32)

    var body: some View {
        // Regular seasons first; specials (season 0) last.
        let seasons: [Int] = (ratings ?? [:]).keys.sorted { ($0 == 0 ? 1 : 0, $0) < ($1 == 0 ? 1 : 0, $1) }
        let shown: Int? = season.flatMap { seasons.contains($0) ? $0 : nil } ?? seasons.first
        MoriviaDialog(width: dp(820), spacing: 0, onDismiss: onDismiss) {
            Text(L("ratings_title")).font(MoriviaText.title).foregroundStyle(.white)
            Text(L("ratings_from")).font(MoriviaText.small).foregroundStyle(MoriviaColors.textTertiary)
            Group {
                if loading {
                    MoriviaSpinner(size: dp(28))
                } else if let shown, let ratings {
                    VStack(alignment: .leading, spacing: dp(12)) {
                        chips(seasons, shown)
                        // The new season's list fades in over the old one.
                        SteadyCrossfade(shown) { at in episodes(at, ratings[at] ?? [:]) }
                    }
                } else {
                    Text(L("ratings_none")).font(MoriviaText.body).foregroundStyle(MoriviaColors.textSecondary)
                }
            }
            .padding(.top, dp(12))
            ClosingButton(L("addons_close"), action: onDismiss).focused($close).padding(.top, dp(16))
        }
        .animation(Soft.motion(), value: loading)
        .onAppear { close = true }
        .task(id: meta.id) {
            let found: [Int: [Int: Double]]? = await TraktPublic.episodeRatings(meta.id)
            if Task.isCancelled { return }
            ratings = found
            loading = false
        }
    }

    private func chips(_ seasons: [Int], _ shown: Int) -> some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: dp(10)) {
                ForEach(seasons, id: \.self) { number in
                    SelectChip(text: number == 0 ? L("detail_specials") : L("detail_season", number), selected: number == shown) { season = number }
                        .focused($chip, equals: number)
                        .background(GeometryReader { place in
                            // The season in focus glides whole into view.
                            Color.clear.onChange(of: chip == number) { _, now in
                                if now { bring(place.frame(in: .named(Self.space))) }
                            }
                        })
                }
            }
            .padding(.vertical, dp(4))
            .coordinateSpace(name: Self.space)
            .moved(by: row)
        }
        .scrollDisabled(true)
        .background(GeometryReader { room in Color.clear.onChange(of: room.size.width, initial: true) { _, now in span = now } })
        .focusSection()
    }

    private static let space = "ratingsSeasons"

    private func bring(_ chip: CGRect) {
        let edge = dp(40)
        if chip.maxX + edge > row.offset + span { row.glide(to: chip.maxX + edge - span) } else if chip.minX - edge < row.offset { row.glide(to: max(0, chip.minX - edge)) }
    }

    private func episodes(_ season: Int, _ values: [Int: Double]) -> some View {
        ScrollArea(most: dp(230)) {
            ForEach(Array(1...max(values.keys.max() ?? 1, 1)), id: \.self) { number in
                HStack(spacing: dp(14)) {
                    Text(values[number].map { String(format: "%.1f", $0) } ?? "–")
                        .font(MoriviaText.small)
                        .foregroundStyle(.white)
                        .frame(width: dp(48), height: dp(30))
                        .background(values[number].map(Self.heat) ?? MoriviaColors.glassButton, in: RoundedRectangle(cornerRadius: dp(6)))
                    Text(name(season, number)).font(MoriviaText.body).foregroundStyle(.white).lineLimit(1)
                }
                .padding(.bottom, dp(6))
            }
        }
    }

    private func name(_ season: Int, _ number: Int) -> String {
        let title: String = meta.videos.first { $0.season == season && $0.episode == number }?.title ?? ""
        return ["\(number)", title.trimmed.isEmpty ? nil : ownDirection(title)].compactMap { $0 }.joined(separator: "  ·  ")
    }

    private static func heat(_ rating: Double) -> Color {
        switch rating {
        case 8.5...: Color(hex: 0x1B7F4B)
        case 7.8...: Color(hex: 0x4C9A3B)
        case 7.0...: Color(hex: 0xB8941F)
        case 6.0...: Color(hex: 0xC96A1E)
        default: Color(hex: 0xB23B3B)
        }
    }
}
