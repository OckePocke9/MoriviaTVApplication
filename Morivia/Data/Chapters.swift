import Foundation

/// A named point in a file.
struct Chapter: Hashable, Sendable {
    let startMs: Int64
    let title: String?
}

/**
 * Reads the chapter list of a Matroska or MP4 file over HTTP. Only the parts that describe the
 * file are fetched, with range requests.
 */
enum Chapters {
    /// Gives up to `length` bytes of the file from `offset`, or nil when it cannot.
    typealias Reader = (_ offset: Int64, _ length: Int) async -> [UInt8]?

    static func read(_ url: String, headers: [String: String]) async -> [Chapter] {
        guard url.hasPrefix("http") else { return [] }
        let reader: Reader = { offset, length in
            await fetch(url, headers, offset, length)
        }
        return await parse(reader)
    }

    static func parse(_ read: Reader) async -> [Chapter] {
        guard let head = await read(0, headSize) else { return [] }
        var chapters: [Chapter] = []
        if head.count > 4 && uint(head, 0, 4) == ebml {
            chapters = await matroska(head, read)
        } else if head.count > 8 && fourCC(head, 4) == "ftyp" {
            chapters = await mp4(read)
        }
        // One chapter at the start is the same as having none.
        let sorted: [Chapter] = chapters.sorted { $0.startMs < $1.startMs }
        var seen: Set<Int64> = []
        var distinct: [Chapter] = []
        for chapter in sorted where !seen.contains(chapter.startMs) {
            seen.insert(chapter.startMs)
            distinct.append(chapter)
        }
        return distinct.count > 1 ? distinct : []
    }

    // MARK: Length

    /// How long a Matroska or MP4 file says it is, in milliseconds; 0 when it cannot be told.
    static func length(_ url: String, headers: [String: String]) async -> Int64 {
        guard url.hasPrefix("http") else { return 0 }
        let reader: Reader = { offset, length in
            await fetch(url, headers, offset, length)
        }
        guard let head = await reader(0, headSize) else { return 0 }
        if head.count > 4 && uint(head, 0, 4) == ebml { return matroskaLength(head) }
        if head.count > 8 && fourCC(head, 4) == "ftyp" { return await mp4Length(reader) }
        return 0
    }

    /// The segment's information near the start of the file: a duration, counted in the scale beside it.
    private static func matroskaLength(_ head: [UInt8]) -> Int64 {
        guard let header = element(head, 0), header.size >= 0 else { return 0 }
        guard let segment = element(head, header.data + header.size), segment.id == segmentId else { return 0 }
        guard let info = children(head, segment.data, head.count).first(where: { $0.id == infoId }) else { return 0 }
        var scale: Double = 1_000_000
        var duration: Double = 0
        for part in children(head, info.data, info.end(head)) {
            if part.id == scaleId {
                scale = Double(uint(head, part.data, part.size))
            } else if part.id == durationId && part.size == 4 {
                duration = Double(Float(bitPattern: UInt32(truncatingIfNeeded: uint(head, part.data, 4))))
            } else if part.id == durationId && part.size == 8 {
                duration = Double(bitPattern: UInt64(bitPattern: uint(head, part.data, 8)))
            }
        }
        return sane(duration * scale / 1_000_000)
    }

    /// The film's header (mvhd), the first box in moov.
    private static func mp4Length(_ read: Reader) async -> Int64 {
        var offset: Int64 = 0
        for _ in 0..<maxBoxes {
            guard let header = await read(offset, 16), header.count >= 8 else { return 0 }
            var size: Int64 = uint(header, 0, 4)
            var skip: Int64 = 8
            if size == 1 && header.count >= 16 {
                size = uint(header, 8, 8)
                skip = 16
            }
            if size < skip { return 0 }
            if fourCC(header, 4) == "moov" {
                let wanted: Int64 = min(size, Int64(partSize))
                guard let moov = await read(offset, Int(wanted)) else { return 0 }
                guard let mvhd = box(moov, Int(skip), moov.count, "mvhd"), mvhd.to - mvhd.from >= 32 else { return 0 }
                let long: Bool = moov[mvhd.from] == 1
                let scale: Int64 = uint(moov, mvhd.from + (long ? 20 : 12), 4)
                let duration: Int64 = uint(moov, mvhd.from + (long ? 24 : 16), long ? 8 : 4)
                if scale <= 0 { return 0 }
                return sane(Double(duration) * 1000 / Double(scale))
            }
            offset += size
        }
        return 0
    }

    /// A length in milliseconds, or 0 when no film is that long.
    private static func sane(_ ms: Double) -> Int64 {
        guard ms.isFinite, ms > 0, ms < 100 * 60 * 60_000 else { return 0 }
        return Int64(ms)
    }

    private static func fetch(_ url: String, _ headers: [String: String], _ offset: Int64, _ length: Int) async -> [UInt8]? {
        guard let address = URL(string: url), length > 0 else { return nil }
        var request = URLRequest(url: address, timeoutInterval: 20)
        request.setValue(MoriviaHttp.userAgent, forHTTPHeaderField: "User-Agent")
        for (name, value) in headers { request.setValue(value, forHTTPHeaderField: name) }
        let last: Int64 = offset + Int64(length) - 1
        request.setValue("bytes=\(offset)-\(last)", forHTTPHeaderField: "Range")
        guard let answer = try? await MoriviaHttp.session.bytes(for: request) else { return nil }
        let stream: URLSession.AsyncBytes = answer.0
        let response: URLResponse = answer.1
        defer { stream.task.cancel() }
        let code: Int = (response as? HTTPURLResponse)?.statusCode ?? 0
        // A server that ignores the range sends the whole file; its start is still usable.
        guard code == 206 || (code == 200 && offset == 0) else { return nil }
        var out: [UInt8] = []
        out.reserveCapacity(min(length, 1 << 20))
        do {
            for try await byte in stream {
                out.append(byte)
                if out.count >= length { break }
            }
        } catch {
            return out.isEmpty ? nil : out
        }
        return out
    }

    // MARK: Matroska

    /// An element's id, where its content starts and how long it is (-1 when not stated).
    private struct Element {
        let id: Int64
        let data: Int
        let size: Int

        func end(_ bytes: [UInt8]) -> Int {
            if size < 0 { return bytes.count }
            return min(bytes.count, data + size)
        }
    }

    private static func element(_ bytes: [UInt8], _ at: Int) -> Element? {
        guard at >= 0, at < bytes.count else { return nil }
        let idLength: Int = bytes[at].leadingZeroBitCount + 1
        guard (1...4).contains(idLength), at + idLength < bytes.count else { return nil }
        let id: Int64 = uint(bytes, at, idLength)
        let sizeAt: Int = at + idLength
        let sizeLength: Int = bytes[sizeAt].leadingZeroBitCount + 1
        guard (1...8).contains(sizeLength), sizeAt + sizeLength <= bytes.count else { return nil }
        let mask: Int64 = (Int64(1) << Int64(7 * sizeLength)) - 1
        let size: Int64 = uint(bytes, sizeAt, sizeLength) & mask
        let stated: Int = size == mask ? -1 : Int(clamping: size)
        return Element(id: id, data: sizeAt + sizeLength, size: stated)
    }

    private static func children(_ bytes: [UInt8], _ from: Int, _ to: Int) -> [Element] {
        var found: [Element] = []
        var at = from
        while at < to {
            guard let child = element(bytes, at) else { break }
            found.append(child)
            if child.size < 0 || child.data + child.size > to { break }
            at = child.data + child.size
        }
        return found
    }

    private static func matroska(_ head: [UInt8], _ read: Reader) async -> [Chapter] {
        guard let header = element(head, 0), header.size >= 0 else { return [] }
        guard let segment = element(head, header.data + header.size), segment.id == segmentId else { return [] }
        var at: Int64?
        for child in children(head, segment.data, head.count) {
            if child.id == chaptersId && child.size >= 0 && child.data + child.size <= head.count {
                return editions(head, child)
            }
            // The index at the start says where the chapters are, counted from the segment's content.
            if child.id == seekHead {
                let seeks: [Element] = children(head, child.data, child.end(head)).filter { $0.id == seekId }
                for seek in seeks {
                    let parts: [Element] = children(head, seek.data, seek.end(head))
                    guard let target = parts.first(where: { $0.id == seekTarget }),
                          let position = parts.first(where: { $0.id == seekPosition }) else { continue }
                    if uint(head, target.data, target.size) == chaptersId {
                        at = Int64(segment.data) + uint(head, position.data, position.size)
                    }
                }
            }
            if child.id == clusterId { break }
        }
        guard let offset = at else { return [] }
        guard var bytes = await read(offset, partSize) else { return [] }
        guard var found = element(bytes, 0) else { return [] }
        guard found.id == chaptersId, found.size >= 0, found.size <= limit else { return [] }
        let whole: Int = found.data + found.size
        if whole > bytes.count {
            guard let more = await read(offset, whole) else { return [] }
            guard let again = element(more, 0) else { return [] }
            bytes = more
            found = again
        }
        return editions(bytes, found)
    }

    /// The chapters of the default edition, or of the first.
    private static func editions(_ bytes: [UInt8], _ chapters: Element) -> [Chapter] {
        let all: [Element] = children(bytes, chapters.data, chapters.end(bytes)).filter { $0.id == editionId }
        let marked: Element? = all.first { edition in
            children(bytes, edition.data, edition.end(bytes)).contains { part in
                part.id == editionDefault && uint(bytes, part.data, part.size) == 1
            }
        }
        guard let edition = marked ?? all.first else { return [] }
        var found: [Chapter] = []
        for atom in children(bytes, edition.data, edition.end(bytes)) where atom.id == atomId {
            var start: Int64?
            var title: String?
            var hidden = false
            for part in children(bytes, atom.data, atom.end(bytes)) {
                let length: Int = part.end(bytes) - part.data
                switch part.id {
                case timeStart:
                    start = uint(bytes, part.data, length) / 1_000_000
                case hiddenId:
                    hidden = uint(bytes, part.data, length) == 1
                case displayId:
                    if title == nil {
                        let name: Element? = children(bytes, part.data, part.end(bytes)).first { $0.id == stringId }
                        if let name {
                            title = text(bytes, name.data, name.end(bytes))
                        }
                    }
                default:
                    break
                }
            }
            guard let start, !hidden else { continue }
            let shown: String? = title.flatMap { $0.trimmed.isEmpty ? nil : $0 }
            found.append(Chapter(startMs: start, title: shown))
        }
        return found
    }

    private static func text(_ bytes: [UInt8], _ from: Int, _ to: Int) -> String {
        guard from < to, from >= 0, to <= bytes.count else { return "" }
        let raw = String(decoding: bytes[from..<to], as: UTF8.self)
        return raw.trimmingCharacters(in: CharacterSet(charactersIn: "\u{0} "))
    }

    // MARK: MP4

    /// The chapter list some tools put in moov/udta/chpl.
    private static func mp4(_ read: Reader) async -> [Chapter] {
        var offset: Int64 = 0
        for _ in 0..<maxBoxes {
            guard let header = await read(offset, 16), header.count >= 8 else { return [] }
            var size: Int64 = uint(header, 0, 4)
            var skip: Int64 = 8
            if size == 1 && header.count >= 16 {
                size = uint(header, 8, 8)
                skip = 16
            }
            if size < skip { return [] }
            if fourCC(header, 4) == "moov" {
                if size > Int64(limit) { return [] }
                guard let moov = await read(offset, Int(size)) else { return [] }
                guard let udta = box(moov, Int(skip), moov.count, "udta") else { return [] }
                guard let chpl = box(moov, udta.from, udta.to, "chpl") else { return [] }
                return neroChapters(moov, chpl.from, chpl.to)
            }
            offset += size
        }
        return []
    }

    /// Where the named box's content starts and ends.
    private static func box(_ bytes: [UInt8], _ from: Int, _ to: Int, _ name: String) -> (from: Int, to: Int)? {
        var at = from
        while at + 8 <= to {
            let size: Int64 = uint(bytes, at, 4)
            if size < 8 || Int64(at) + size > Int64(to) { return nil }
            if fourCC(bytes, at + 4) == name { return (at + 8, at + Int(size)) }
            at += Int(size)
        }
        return nil
    }

    private static func neroChapters(_ bytes: [UInt8], _ from: Int, _ to: Int) -> [Chapter] {
        guard from < bytes.count else { return [] }
        let version: UInt8 = bytes[from]
        var at: Int = from + 4 + (version == 1 ? 4 : 0)
        if at >= to { return [] }
        let count = Int(bytes[at])
        at += 1
        var found: [Chapter] = []
        for _ in 0..<count {
            if at + 9 > to { return found }
            let start: Int64 = uint(bytes, at, 8) / 10_000
            let length = Int(bytes[at + 8])
            at += 9
            if at + length > to { return found }
            let name: String = String(decoding: bytes[at..<(at + length)], as: UTF8.self).trimmed
            found.append(Chapter(startMs: start, title: name.isEmpty ? nil : name))
            at += length
        }
        return found
    }

    // MARK: Bytes

    private static func uint(_ bytes: [UInt8], _ at: Int, _ length: Int) -> Int64 {
        var value: Int64 = 0
        let end: Int = min(bytes.count, at + length)
        guard at >= 0, at < end else { return 0 }
        for i in at..<end { value = (value << 8) | Int64(bytes[i]) }
        return value
    }

    private static func fourCC(_ bytes: [UInt8], _ at: Int) -> String {
        guard at >= 0, at + 4 <= bytes.count else { return "" }
        return String(bytes: bytes[at..<(at + 4)], encoding: .isoLatin1) ?? ""
    }

    private static let headSize = 256 * 1024
    private static let partSize = 32 * 1024
    private static let limit = 24 * 1024 * 1024
    private static let maxBoxes = 24

    private static let ebml: Int64 = 0x1A45DFA3
    private static let segmentId: Int64 = 0x18538067
    private static let seekHead: Int64 = 0x114D9B74
    private static let seekId: Int64 = 0x4DBB
    private static let seekTarget: Int64 = 0x53AB
    private static let seekPosition: Int64 = 0x53AC
    private static let clusterId: Int64 = 0x1F43B675
    private static let infoId: Int64 = 0x1549A966
    private static let scaleId: Int64 = 0x2AD7B1
    private static let durationId: Int64 = 0x4489
    private static let chaptersId: Int64 = 0x1043A770
    private static let editionId: Int64 = 0x45B9
    private static let editionDefault: Int64 = 0x45DB
    private static let atomId: Int64 = 0xB6
    private static let timeStart: Int64 = 0x91
    private static let hiddenId: Int64 = 0x98
    private static let displayId: Int64 = 0x80
    private static let stringId: Int64 = 0x85
}

/// Intro, recap and credits found from the names a file gives its chapters.
func chapterSegments(_ chapters: [Chapter], durationMs: Int64) -> [SkipSegment] {
    var found: [SkipSegment] = []
    for (i, chapter) in chapters.enumerated() {
        guard let name = chapter.title?.lowercased() else { continue }
        let kind: SkipSegment.Kind
        if chapterNameMatches(chapterRecap, name) {
            kind = .recap
        } else if chapterNameMatches(chapterIntro, name) {
            kind = .intro
        } else if chapterNameMatches(chapterOutro, name) {
            kind = .outro
        } else {
            continue
        }
        let end: Int64 = i + 1 < chapters.count ? chapters[i + 1].startMs : durationMs
        let length: Int64 = end - chapter.startMs
        // A long "intro" is a first act, not a title sequence.
        guard length >= 1 && length <= chapterMaxSegmentMs else { continue }
        found.append(SkipSegment(kind: kind, startMs: chapter.startMs, endMs: end))
    }
    return found
}

private func chapterNameMatches(_ regex: NSRegularExpression, _ text: String) -> Bool {
    let range = NSRange(text.startIndex..., in: text)
    return regex.firstMatch(in: text, options: [], range: range) != nil
}

private let chapterIntro: NSRegularExpression = compiledRegex(#"\b(intro|opening( credits| theme)?|title sequence|op)\b"#)
private let chapterRecap: NSRegularExpression = compiledRegex(#"\b(recap|previously)\b"#)
private let chapterOutro: NSRegularExpression = compiledRegex(#"\b(outro|ending|(end |closing )?credits|ed)\b"#)
private let chapterMaxSegmentMs: Int64 = 5 * 60_000
