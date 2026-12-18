import Foundation
import TVServices

/**
 * The Top Shelf above Morivia's icon: the open profile's Continue Watching, as the app left it in the App Group's
 * shared folder. Choosing a card opens Morivia on it through its morivia:// link. With nothing left (no profile open,
 * the row switched off, or no shared folder in this copy) tvOS shows the app's still Top Shelf picture.
 */
final class ContentProvider: TVTopShelfContentProvider {
    override func loadTopShelfContent(completionHandler: @escaping (TVTopShelfContent?) -> Void) {
        guard let row = TopShelfShare.read(), !row.cards.isEmpty else {
            completionHandler(nil)
            return
        }
        var items: [TVTopShelfSectionedItem] = []
        for card in row.cards {
            if let item = Self.item(card) { items.append(item) }
        }
        if items.isEmpty {
            completionHandler(nil)
            return
        }
        let section = TVTopShelfItemCollection<TVTopShelfSectionedItem>(items: items)
        section.title = row.heading
        let content = TVTopShelfSectionedContent(sections: [section])
        completionHandler(content)
    }

    private static func item(_ card: TopShelfCard) -> TVTopShelfSectionedItem? {
        guard let link = URL(string: card.link) else { return nil }
        let item = TVTopShelfSectionedItem(identifier: card.key)
        item.title = card.title
        item.imageShape = card.wide ? .hdtv : .poster
        if let address = card.image, let picture = URL(string: address) {
            item.setImageURL(picture, for: .screenScale1x)
            item.setImageURL(picture, for: .screenScale2x)
        }
        if let progress = card.progress {
            item.playbackProgress = progress
        }
        let action = TVTopShelfAction(url: link)
        item.playAction = action
        item.displayAction = action
        return item
    }
}
