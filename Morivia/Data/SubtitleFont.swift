import CoreText
import Foundation
import Observation

/// What a font file says about itself.
enum FontFile {
    /// The family's name in a TrueType or OpenType file, which is what mpv asks for; nil for anything else. English in the Windows
    /// set goes first, as that is what other programs go by. A file with several fonts in it is not taken.
    static func family(_ data: Data) -> String? {
        let bytes = [UInt8](data)
        func pair(_ at: Int) -> Int? { at >= 0 && at + 1 < bytes.count ? Int(bytes[at]) << 8 | Int(bytes[at + 1]) : nil }
        func four(_ at: Int) -> Int? {
            guard let high = pair(at), let low = pair(at + 2) else { return nil }
            return high << 16 | low
        }
        guard let kind = four(0), kinds.contains(kind), let tables = pair(4) else { return nil }
        guard let record = (0..<tables).map({ 12 + $0 * 16 }).first(where: { four($0) == nameTable }),
              let start = four(record + 8), let count = pair(start + 2), let words = pair(start + 4) else { return nil }
        var found: String?
        for entry in (0..<count).map({ start + 6 + $0 * 12 }) where pair(entry + 6) == familyName {
            guard let platform = pair(entry), let language = pair(entry + 4), let length = pair(entry + 8), let place = pair(entry + 10) else { return found }
            let from = start + words + place
            guard length > 0, from + length <= bytes.count else { continue }
            let written = Data(bytes[from..<(from + length)])
            let read: String? = String(data: written, encoding: platform == macintosh ? .isoLatin1 : .utf16BigEndian)
            guard let name = read?.trimmed.nilIfEmpty else { continue }
            if platform == windows && language == english { return name }
            found = found ?? name
        }
        return found
    }

    /// TrueType, "OTTO", and "true".
    private static let kinds = [0x0001_0000, 0x4F54_544F, 0x7472_7565]
    private static let nameTable = 0x6E61_6D65
    private static let familyName = 1, macintosh = 1, windows = 3, english = 0x409
}

/// A subtitle font the viewer sent from another device. One is kept for the whole TV.
@MainActor
@Observable
final class SubtitleFont {
    static let shared = SubtitleFont()
    nonisolated static let mostBytes = 15_000_000

    /// The family's name of the font kept; nil without one.
    private(set) var name: String?
    @ObservationIgnored private var face: CTFontDescriptor?

    /// The folder mpv reads the font from; it holds nothing else.
    let folder: URL = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0].appendingPathComponent("morivia-subtitle-font", isDirectory: true)
    private var file: URL { folder.appendingPathComponent("font.ttf") }

    init() { read() }

    private func read() {
        name = nil
        face = nil
        guard let data = try? Data(contentsOf: file), let made = CTFontManagerCreateFontDescriptorFromData(data as CFData) else { return }
        name = FontFile.family(data)
        face = made
    }

    /// Keeps [data] as the font; false when it is none this TV can use.
    func keep(_ data: Data) -> Bool {
        guard FontFile.family(data) != nil, CTFontManagerCreateFontDescriptorFromData(data as CFData) != nil else { return false }
        do {
            try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
            try data.write(to: file, options: .atomic)
        } catch { return false }
        read()
        return name != nil
    }

    func remove() {
        try? FileManager.default.removeItem(at: file)
        read()
    }

    /// The font at [size]; nil without one.
    func font(_ size: CGFloat, bold: Bool) -> CTFont? {
        guard name != nil, let face else { return nil }
        let plain = CTFontCreateWithFontDescriptor(face, size, nil)
        return bold ? CTFontCreateCopyWithSymbolicTraits(plain, size, nil, .traitBold, .traitBold) ?? plain : plain
    }
}
