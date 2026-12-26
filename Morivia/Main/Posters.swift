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

/**
 * A title card: the artwork on dark glass, the name underneath the artwork while it loads. In focus it grows a little
 * and gets a white ring. The port of `PosterCard`.
 */
struct PosterCard: View {
    let item: MetaPreview
    var height: CGFloat? = nil
    var width: CGFloat? = nil
    var onFocused: () -> Void = {}
    let onOpen: () -> Void
    @Environment(AppModel.self) private var app
    @Environment(\.moriviaTheme) private var theme
    @Environment(\.moriviaSurfaces) private var surfaces
    @State private var shown = false

    var body: some View {
        let settings = app.settings
        // Landscape cards use the wide artwork; a title without it has its poster cropped, so rows stay even.
        let wide = settings.landscapeCards && (item.background != nil || (item.type != TmdbStore.person && posterRatio(item.posterShape) < 1))
        let ratio = wide ? 16.0 / 9.0 : posterRatio(item.posterShape)
        let art = wide ? (item.background ?? item.poster) : item.poster
        let size: CGSize = {
            if let width { return CGSize(width: width, height: width / ratio) }
            let h = height ?? settings.rowCardHeight
            return CGSize(width: h * ratio, height: h)
        }()
        // A long press opens the title menu.
        FocusButton(action: onOpen, onLongPress: item.type == TmdbStore.person ? nil : { app.titleMenu = item }) { focused in
            let shape = RoundedRectangle(cornerRadius: dp(12))
            ZStack {
                shape.fill(focused ? MoriviaColors.glassFocus : surfaces.cardRest)
                // The name stands in until the artwork is there, so a card is never blank or named twice.
                if !shown {
                    Text(item.name)
                        .font(MoriviaText.small)
                        .foregroundStyle(MoriviaColors.textSecondary)
                        .multilineTextAlignment(.center)
                        .lineLimit(3)
                        .padding(dp(10))
                }
                if let art {
                    CachedPicture(url: art, onLoaded: { shown = true })
                        .frame(width: size.width, height: size.height)
                }
                if shown && settings.posterLabels {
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
            }
            .frame(width: size.width, height: size.height)
            .clipShape(shape)
            .overlay(shape.strokeBorder(focused ? Color.white : (shown ? .clear : Color.white.opacity(0.10)), lineWidth: dp(2)))
            .background {
                if settings.focusGlow && focused {
                    // Three ever fainter rings outwards from the card.
                    ForEach(1...3, id: \.self) { ring in
                        RoundedRectangle(cornerRadius: dp(12) + CGFloat(ring) * dp(3))
                            .fill(theme.accent.opacity(0.42 / Double(ring)))
                            .padding(-CGFloat(ring) * dp(3))
                    }
                }
            }
            .scaleEffect(focusZoom(focused, 1.08, reduce: settings.reduceMotion))
            .animation(.easeOut(duration: focusDuration), value: focused)
            .onChange(of: focused) { _, now in if now { onFocused() } }
            .accessibilityLabel(item.name)
        }
        .frame(width: size.width, height: size.height)
    }
}

/// The last card of a Home row: opens the whole catalog.
struct SeeAllCard: View {
    var height: CGFloat
    var onFocused: () -> Void = {}
    let onClick: () -> Void
    @Environment(\.moriviaSurfaces) private var surfaces

    var body: some View {
        FocusButton(action: onClick) { focused in
            let ink: Color = focused ? MoriviaColors.inkDark : .white
            VStack(spacing: dp(12)) {
                Image(systemName: "chevron.right")
                    .font(.system(size: dp(18), weight: .semibold))
                    .foregroundStyle(ink)
                    .frame(width: dp(44), height: dp(44))
                    .background(Circle().fill(focused ? MoriviaColors.inkDark.opacity(0.08) : MoriviaColors.glassButton))
                Text(L("home_see_all")).font(MoriviaText.body).foregroundStyle(ink)
            }
            .frame(width: dp(128), height: height)
            .background(RoundedRectangle(cornerRadius: dp(12)).fill(focused ? Color.white : surfaces.cardRest))
            .animation(.easeOut(duration: focusDuration), value: focused)
            .onChange(of: focused) { _, now in if now { onFocused() } }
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
        .frame(maxWidth: .infinity, maxHeight: .infinity)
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
