import SwiftUI

/// The width over the height of a card for a catalog's poster shape.
func posterRatio(_ shape: String) -> CGFloat {
    switch shape {
    case "landscape": return 16.0 / 9.0
    case "square": return 1
    default: return 2.0 / 3.0
    }
}

extension ProfileSettings {
    /// The height every card in a row shares, so posters, squares and landscape cards line up.
    var rowCardHeight: CGFloat {
        switch cardSize {
        case Self.cardSmall: return dp(160)
        case Self.cardLarge: return dp(232)
        default: return dp(192)
        }
    }
}

/// "Movies", "Series", or the add-on's own type name with a capital letter.
func typeLabel(_ type: String, plural: Bool = true) -> String {
    switch type {
    case "movie": return L(plural ? "type_movies" : "type_movie")
    case "series": return L(plural ? "type_series" : "type_series_one")
    case "tv": return L("type_tv")
    case "channel": return L("type_channels")
    case TmdbStore.person: return L("type_people")
    default: return type.prefix(1).uppercased() + type.dropFirst()
    }
}

/// Posters in a line of a grid: landscape cards are wider, so fewer of them fit.
@MainActor
func posterColumnCount(_ settings: ProfileSettings) -> Int { settings.landscapeCards ? 4 : 6 }

/// How much a title's card grows in focus, from its middle.
let cardGrowth: CGFloat = 1.08

/// The columns of a grid of title cards, with the spacing every grid of the app uses.
@MainActor
func posterGridColumns(_ settings: ProfileSettings) -> [GridItem] {
    Array(repeating: GridItem(.flexible(), spacing: dp(18), alignment: .top), count: posterColumnCount(settings))
}

/// The width of one card in a grid of [columns] across [total] points, after the side padding and the gaps.
func posterGridCardWidth(total: CGFloat, columns: Int, sidePadding: CGFloat) -> CGFloat {
    let gaps = dp(18) * CGFloat(max(columns, 1) - 1)
    return max(dp(60), floor((total - sidePadding * 2 - gaps) / CGFloat(max(columns, 1))))
}

/**
 * A title card: the artwork on dark glass, the name underneath the artwork while it loads. In focus it grows a little
 * and gets a white ring. OK opens the title's page, unless [onOpen] does something else; holding OK opens its menu.
 */
struct PosterCard: View {
    let item: MetaPreview
    var height: CGFloat? = nil
    var width: CGFloat? = nil
    /// A wide card whatever the setting; everywhere else the setting decides.
    var landscape = false
    var onFocused: () -> Void = {}
    var onOpen: (() -> Void)? = nil
    @Environment(AppModel.self) private var app
    @Environment(\.moriviaTheme) private var theme
    @Environment(\.moriviaSurfaces) private var surfaces
    @State private var shown = false
    /// The picture has had its time to come; see [standInWait].
    @State private var waited = false

    /**
     * How long a card waits for its picture before its name stands in for it. A card built again as its row comes back into
     * view gets its picture from memory a moment later, and must not flash its name on the way.
     */
    private static let standInWait: Duration = .milliseconds(300)
    private static let corner = dp(12)

    private var person: Bool { item.type == TmdbStore.person }

    /// Landscape cards use the wide artwork; a title without it has its poster cropped, so rows stay even.
    private var wide: Bool {
        (landscape || app.settings.landscapeCards) && (item.background != nil || (!person && posterRatio(item.posterShape) < 1))
    }

    private var art: String? { wide ? item.background ?? item.poster : app.settings.posterFor(item.id) ?? item.poster }

    private var size: CGSize {
        let ratio = wide ? 16.0 / 9.0 : posterRatio(item.posterShape)
        if let width { return CGSize(width: width, height: width / ratio) }
        let high = height ?? app.settings.rowCardHeight
        return CGSize(width: high * ratio, height: high)
    }

    var body: some View {
        let art = art, size = size
        FocusButton(action: { if let onOpen { onOpen() } else { app.openTitle(item) } },
                    onLongPress: person ? nil : { app.titleMenu = item }) { focused in
            face(art, size, focused)
                .onChange(of: focused) { _, now in
                    guard now else { return }
                    onFocused()
                    app.readTitleAhead(item)
                }
        }
        .frame(width: size.width, height: size.height)
        .onChange(of: art) { _, _ in
            shown = false
            waited = false
        }
        .task(id: art) {
            if art != nil { try? await Task.sleep(for: Self.standInWait) }
            if !Task.isCancelled { waited = true }
        }
    }

    private func face(_ art: String?, _ size: CGSize, _ focused: Bool) -> some View {
        let shape = RoundedRectangle(cornerRadius: Self.corner)
        let standIn = !shown && waited
        // Without artwork a faint edge keeps the card visible, also with black cards.
        let edge: Color = focused ? .white : (standIn ? Color.white.opacity(0.10) : .clear)
        return ZStack {
            shape.fill(focused ? MoriviaColors.glassFocus : surfaces.cardRest)
            // The name stands in until the artwork is there, so a card is never blank or named twice.
            if standIn {
                Text(item.name)
                    .font(MoriviaText.small)
                    .foregroundStyle(MoriviaColors.textSecondary)
                    .multilineTextAlignment(.center)
                    .lineLimit(3)
                    .padding(dp(10))
            }
            if let art {
                CachedPicture(url: art, onLoaded: { shown = true }).frame(width: size.width, height: size.height)
            }
            if shown && app.settings.posterLabels { label }
        }
        .frame(width: size.width, height: size.height)
        .overlay(alignment: .topTrailing) { CornerMark(kind: mark).padding(dp(8)) }
        .clipShape(shape)
        .overlay(shape.strokeBorder(edge, lineWidth: dp(2)))
        .background { if app.settings.focusGlow && focused { glow } }
        .scaleEffect(focusZoom(focused, cardGrowth, reduce: app.settings.reduceMotion))
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(item.name)
    }

    private var label: some View {
        Text(item.name)
            .font(MoriviaText.small)
            .foregroundStyle(.white)
            .lineLimit(wide ? 1 : 2)
            .multilineTextAlignment(.center)
            .padding(.horizontal, dp(8))
            .padding(.vertical, dp(6))
            .frame(maxWidth: .infinity)
            .background(Color.black.opacity(0.72))
            .frame(maxHeight: .infinity, alignment: .bottom)
    }

    /// Three ever fainter rings outwards from the card.
    private var glow: some View {
        ForEach(1...3, id: \.self) { ring in
            RoundedRectangle(cornerRadius: Self.corner + CGFloat(ring) * dp(3))
                .fill(theme.accent.opacity(0.42 / Double(ring)))
                .padding(-CGFloat(ring) * dp(3))
        }
    }

    /// One mark in the top corner: a check once the title is seen to the end with nothing left, which takes the place of the
    /// library mark; until then the library mark, for a title in the library.
    private var mark: CornerMark.Kind? {
        if !shown || person { return nil }
        if app.history.isFinished(item.id, item.type) { return .finished }
        return app.settings.libraryMarks && app.history.inLibrary(item.id) ? .library : nil
    }
}

/// The mark in a card's top corner; one gives way to the other softly.
private struct CornerMark: View {
    enum Kind { case library, finished }

    let kind: Kind?
    @Environment(\.moriviaTheme) private var theme

    var body: some View {
        ZStack(alignment: .topTrailing) {
            switch kind {
            case .library: library.transition(.opacity)
            case .finished: finished.transition(.opacity)
            case nil: EmptyView()
            }
        }
        .animation(Soft.eased(railMotion), value: kind)
        .accessibilityHidden(true)
    }

    /// The Library icon on a dark round.
    private var library: some View {
        MoriviaIcon(MoriviaIcons.library, size: dp(16))
            .foregroundStyle(.white)
            .frame(width: dp(30), height: dp(30))
            .background(Circle().fill(Color.black.opacity(0.66)))
    }

    /// A small round in the theme colour with a white check, softly lifted off the picture.
    private var finished: some View {
        WatchedCheck()
            .stroke(.white, style: StrokeStyle(lineWidth: dp(20) / 24 * 2.3, lineCap: .square, lineJoin: .miter))
            .frame(width: dp(20), height: dp(20))
            .frame(width: dp(21), height: dp(21))
            .background(Circle().fill(theme.swatch).shadow(color: .black.opacity(0.35), radius: dp(5), y: dp(2)))
    }
}

/// The check of the watched mark, on a grid of 24.
private struct WatchedCheck: Shape {
    func path(in rect: CGRect) -> Path {
        let u = min(rect.width, rect.height) / 24
        var check = Path()
        check.move(to: CGPoint(x: 5.2 * u, y: 12.4 * u))
        check.addLine(to: CGPoint(x: 9.3 * u, y: 16.4 * u))
        check.addLine(to: CGPoint(x: 18.8 * u, y: 6.9 * u))
        return check
    }
}

/// The last card of a row: opens the whole list.
struct SeeAllCard: View {
    var height: CGFloat
    let onClick: () -> Void
    @Environment(\.moriviaSurfaces) private var surfaces

    var body: some View {
        FocusButton(action: onClick) { focused in
            let ink: Color = focused ? MoriviaColors.inkDark : .white
            VStack(spacing: dp(12)) {
                MoriviaIcon(MoriviaIcons.chevronRight, size: dp(22))
                    .foregroundStyle(ink)
                    .frame(width: dp(44), height: dp(44))
                    .background(Circle().fill(focused ? MoriviaColors.inkDark.opacity(0.08) : MoriviaColors.glassButton))
                Text(L("home_see_all")).font(MoriviaText.body).foregroundStyle(ink)
            }
            .frame(width: dp(128), height: height)
            .background(RoundedRectangle(cornerRadius: dp(12)).fill(focused ? Color.white : surfaces.cardRest))
        }
    }
}

// MARK: - Pictures

/// Pictures from the network, kept in memory (decoded) and on disk, so a card scrolled back into view shows at once.
@MainActor
final class PictureCache {
    static let shared = PictureCache()
    private let memory = NSCache<NSString, UIImage>()
    private var running: [String: Task<UIImage?, Never>] = [:]
    private let session: URLSession = {
        let config = URLSessionConfiguration.default
        config.urlCache = URLCache(memoryCapacity: 32 << 20, diskCapacity: 256 << 20)
        config.requestCachePolicy = .returnCacheDataElseLoad
        return URLSession(configuration: config)
    }()

    init() { memory.countLimit = 400 }

    func cached(_ url: String) -> UIImage? { memory.object(forKey: url as NSString) }

    /// What the stored pictures take on disk, in bytes.
    var diskSize: Int { session.configuration.urlCache?.currentDiskUsage ?? 0 }

    /// Forgets every stored picture, in memory and on disk.
    func clear() {
        memory.removeAllObjects()
        session.configuration.urlCache?.removeAllCachedResponses()
    }

    func load(_ url: String) async -> UIImage? {
        if let image = cached(url) { return image }
        if let task = running[url] { return await task.value }
        let session = self.session
        let task = Task<UIImage?, Never>.detached(priority: .userInitiated) {
            guard let address = URL(string: url), let (data, _) = try? await session.data(from: address),
                  let image = UIImage(data: data) else { return nil }
            // Decoded here, off the main thread, so showing it costs nothing.
            return image.preparingForDisplay() ?? image
        }
        running[url] = task
        let image = await task.value
        running[url] = nil
        if let image { memory.setObject(image, forKey: url as NSString) }
        return image
    }

    /// Counts the times the TV got a network: a picture on the screen that could not be had is then asked for again (397).
    let networks = NetworkRounds()

    func networkBack() { networks.count += 1 }

    /// Reads [urls], [atOnce] at a time, and returns once each is there or cannot be had.
    func ready(_ urls: [String], atOnce: Int = 12) async {
        let wanted = urls.distinct { $0 }.filter { cached($0) == nil }
        await withTaskGroup(of: Void.self) { group in
            for (i, url) in wanted.enumerated() {
                if i >= atOnce { await group.next() }
                if Task.isCancelled { break }
                group.addTask { @MainActor in _ = await self.load(url) }
            }
        }
    }

    /// Reads pictures ahead, so they are ready when their cards come into view.
    func prefetch(_ urls: [String]) {
        for url in urls where cached(url) == nil && running[url] == nil {
            Task { _ = await load(url) }
        }
    }
}

/// See `PictureCache.networks`.
@MainActor @Observable
final class NetworkRounds {
    fileprivate(set) var count = 0
}

/// A picture from the network, filling its frame; it fades in when it arrives, or shows at once when cached.
struct CachedPicture: View {
    let url: String?
    /// The part of the picture that stays when it is cut to the frame.
    var alignment: Alignment = .center
    var onLoaded: () -> Void = {}
    /// Called when the picture cannot be had.
    var onFailed: () -> Void = {}
    @State private var image: UIImage?
    /// The picture could not be had; it is asked for again when the TV gets a network.
    @State private var missed = false
    @State private var again = 0

    private struct Ask: Equatable {
        let url: String?
        let again: Int
    }

    var body: some View {
        ZStack {
            if let image {
                Image(uiImage: image).resizable().scaledToFill().transition(.opacity)
            }
        }
        .frame(minWidth: 0, maxWidth: .infinity, minHeight: 0, maxHeight: .infinity, alignment: alignment)
        .clipped()
        .onChange(of: PictureCache.shared.networks.count) { _, _ in if missed { again += 1 } }
        .task(id: Ask(url: url, again: again)) {
            missed = false
            guard let url else { image = nil; return }
            if let hit = PictureCache.shared.cached(url) {
                image = hit
                onLoaded()
                return
            }
            image = nil
            let loaded = await PictureCache.shared.load(url)
            guard !Task.isCancelled else { return }
            missed = loaded == nil
            withAnimation(.easeOut(duration: 0.2)) { image = loaded }
            if loaded != nil { onLoaded() } else { onFailed() }
        }
    }
}
