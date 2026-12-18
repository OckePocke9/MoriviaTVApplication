import Foundation

/// One run of bytes inside the disc image.
struct DiscExtent: Equatable {
    let offset: Int64
    let length: Int64
}

/// A file inside a disc image: its name, size and where its bytes lie in the image.
struct DiscFile: Equatable {
    let path: String
    let size: Int64
    let extents: [DiscExtent]
}

enum DiscImageError: Error {
    case notUdf
    case broken
    case range(Int)
    case closed
}

/// Little-endian reading of a part of a byte array; reads past the end give zero.
private struct DiscBytes {
    let raw: [UInt8]
    let base: Int

    init(_ raw: [UInt8], base: Int = 0) {
        self.raw = raw
        self.base = base
    }

    var count: Int { max(0, raw.count - base) }

    func u8(_ at: Int) -> Int {
        let index: Int = base + at
        return index >= 0 && index < raw.count ? Int(raw[index]) : 0
    }

    func u16(_ at: Int) -> Int { u8(at) | (u8(at + 1) << 8) }

    func u32(_ at: Int) -> Int64 { Int64(u16(at)) | (Int64(u16(at + 2)) << 16) }

    func i32(_ at: Int) -> Int { Int(Int32(truncatingIfNeeded: u32(at))) }

    func i64(_ at: Int) -> Int64 { u32(at) | (u32(at + 4) << 32) }
}

/**
 * Reads the UDF file system of a Blu-ray (or other UDF) disc image without downloading it: only the few sectors that
 * describe the files are read. Handles UDF 1.02 to 2.60, including the metadata partition Blu-ray discs use. The film
 * is then played straight from the image by reading the bytes of its stream file. The port of Android's `UdfReader`.
 */
final class UdfReader {
    private struct Partition {
        let number: Int
        let start: Int64
    }

    /// A partition map: the physical partition it refers to, and the metadata file's runs for a metadata map.
    private struct PartitionMap {
        let partition: Int
        var metadata: [DiscExtent]?
    }

    /// Reads [length] bytes at [offset] of the image; the answer is exactly [length] bytes long.
    private let read: (Int64, Int) async throws -> [UInt8]
    private var blockSize: Int = UdfReader.sector
    private var partitions: [Partition] = []
    private var maps: [PartitionMap] = []

    init(read: @escaping (Int64, Int) async throws -> [UInt8]) {
        self.read = read
    }

    private func sector(_ number: Int64, _ count: Int = 1) async throws -> [UInt8] {
        try await read(number * Int64(Self.sector), count * Self.sector)
    }

    /// Where logical block [lbn] of partition map [ref] lies in the image.
    private func position(_ ref: Int, _ lbn: Int64) throws -> Int64 {
        guard ref >= 0, ref < maps.count else { throw DiscImageError.broken }
        let map: PartitionMap = maps[ref]
        let size: Int64 = Int64(blockSize)
        guard let metadata = map.metadata else { return (partitions[map.partition].start + lbn) * size }
        // Inside the metadata partition: walk the metadata file's runs.
        var skip: Int64 = lbn * size
        for run in metadata {
            if skip < run.length { return run.offset + skip }
            skip -= run.length
        }
        throw DiscImageError.broken
    }

    /// All files in the image, with their paths from the root.
    func files() async throws -> [DiscFile] {
        let anchor = DiscBytes(try await sector(Self.anchor))
        guard anchor.u16(0) == Self.tagAnchor else { throw DiscImageError.notUdf }
        let vdsLength: Int64 = anchor.u32(16)
        let vdsStart: Int64 = anchor.u32(20)
        let count: Int = min(64, max(1, Int(vdsLength / Int64(Self.sector))))
        let vds: [UInt8] = try await sector(vdsStart, count)
        var volume: DiscBytes?
        scan: for index in 0..<(vds.count / Self.sector) {
            let descriptor = DiscBytes(vds, base: index * Self.sector)
            switch descriptor.u16(0) {
            case Self.tagPartition:
                partitions.append(Partition(number: descriptor.u16(22), start: descriptor.u32(188)))
            case Self.tagVolume:
                volume = descriptor
            case Self.tagTerminator:
                break scan
            default:
                break
            }
        }
        guard let lv = volume else { throw DiscImageError.broken }
        let size: Int = lv.i32(212)
        blockSize = size >= 512 && size <= 65536 ? size : Self.sector
        let mapCount: Int = min(64, max(0, lv.i32(268)))
        var at = 440
        var metadataMaps: [(Int, Int64)] = []
        for _ in 0..<mapCount {
            let type: Int = lv.u8(at)
            let length: Int = lv.u8(at + 1)
            if type == 1 {
                let number: Int = lv.u16(at + 4)
                guard let partition = partitions.firstIndex(where: { $0.number == number }) else { throw DiscImageError.broken }
                maps.append(PartitionMap(partition: partition, metadata: nil))
            } else {
                let idBytes: [UInt8] = (0..<23).map { UInt8(lv.u8(at + 5 + $0)) }
                let id: String = String(bytes: idBytes, encoding: .isoLatin1) ?? ""
                let number: Int = lv.u16(at + 38)
                guard let partition = partitions.firstIndex(where: { $0.number == number }) else { throw DiscImageError.broken }
                if id.hasPrefix("*UDF Metadata Partition") { metadataMaps.append((maps.count, lv.u32(at + 40))) }
                maps.append(PartitionMap(partition: partition, metadata: nil))
            }
            at += max(6, length)
        }
        // The metadata file is a normal file entry in the physical partition; its runs hold the metadata partition.
        for (index, location) in metadataMaps {
            let partition: Int = maps[index].partition
            let physical: Int = maps.firstIndex { $0.partition == partition && $0.metadata == nil } ?? index
            let entryAt: Int64 = (partitions[partition].start + location) * Int64(blockSize)
            let entry = DiscBytes(try await read(entryAt, blockSize))
            maps[index].metadata = try runs(entry, ref: physical)
        }
        // The file set descriptor, from the volume's contents use.
        let fsdLbn: Int64 = lv.u32(252)
        let fsdRef: Int = lv.u16(256)
        let fsd = DiscBytes(try await read(try position(fsdRef, fsdLbn), blockSize))
        guard fsd.u16(0) == Self.tagFileSet else { throw DiscImageError.broken }
        let rootLbn: Int64 = fsd.u32(404)
        let rootRef: Int = fsd.u16(408)
        return try await walk(rootRef, rootLbn, "", depth: 0)
    }

    /// The runs of a file entry's data, or for small entries the place its data is kept inside the entry.
    private func runs(_ entry: DiscBytes, ref: Int, entryAt: Int64 = -1) throws -> [DiscExtent] {
        let extended: Bool = entry.u16(0) == Self.tagExtendedEntry
        let eaLength: Int = entry.i32(extended ? 208 : 168)
        let adLength: Int = entry.i32(extended ? 212 : 172)
        let adStart: Int = (extended ? 216 : 176) + eaLength
        let kind: Int = entry.u16(34) & 7
        let size: Int64 = entry.i64(56)
        if kind == Self.adEmbedded { return [DiscExtent(offset: entryAt + Int64(adStart), length: size)] }
        var out: [DiscExtent] = []
        var at: Int = adStart
        let end: Int = adStart + adLength
        while at < end {
            let raw: Int64 = entry.u32(at)
            let length: Int64 = raw & 0x3fff_ffff
            let type: Int = Int(raw >> 30)
            if length == 0 { break }
            let lbn: Int64 = entry.u32(at + 4)
            let partRef: Int = kind == Self.adLong ? entry.u16(at + 8) : ref
            // Type 1 and 2 are space set aside but never written; only recorded runs hold data.
            if type == 0 { out.append(DiscExtent(offset: try position(partRef, lbn), length: length)) }
            at += kind == Self.adLong ? 16 : 8
        }
        return out
    }

    private func walk(_ ref: Int, _ lbn: Int64, _ path: String, depth: Int) async throws -> [DiscFile] {
        if depth > 8 { return [] }
        let entryAt: Int64 = try position(ref, lbn)
        let entry = DiscBytes(try await read(entryAt, blockSize))
        let size: Int64 = entry.i64(56)
        var collected: [UInt8] = []
        for run in try runs(entry, ref: ref, entryAt: entryAt) {
            let length: Int = Int(min(run.length, Int64(Self.maxDirectory)))
            collected.append(contentsOf: try await read(run.offset, length))
        }
        let keep: Int = Int(max(0, min(size, Int64(collected.count))))
        let data = DiscBytes(Array(collected.prefix(keep)))
        var out: [DiscFile] = []
        var at = 0
        while at + 38 <= data.count {
            if data.u16(at) != Self.tagFileId { break }
            let characteristics: Int = data.u8(at + 18)
            let nameLength: Int = data.u8(at + 19)
            let childLength: Int = data.i32(at + 20)
            let childLbn: Int64 = data.u32(at + 24)
            let childRef: Int = data.u16(at + 28)
            let iuLength: Int = data.u16(at + 36)
            let nameAt: Int = at + 38 + iuLength
            let parent: Bool = characteristics & 8 != 0
            let directory: Bool = characteristics & 2 != 0
            if !parent && nameLength > 0 && childLength != 0 {
                let rawName: [UInt8] = (0..<nameLength).map { UInt8(data.u8(nameAt + $0)) }
                let name: String = Self.name(rawName)
                let full: String = path.isEmpty ? name : path + "/" + name
                if directory {
                    out += try await walk(childRef, childLbn, full, depth: depth + 1)
                } else {
                    let childAt: Int64 = try position(childRef, childLbn)
                    let child = DiscBytes(try await read(childAt, blockSize))
                    let extents: [DiscExtent] = try runs(child, ref: childRef, entryAt: childAt)
                    out.append(DiscFile(path: full, size: child.i64(56), extents: extents))
                }
            }
            at += (38 + iuLength + nameLength + 3) / 4 * 4
        }
        return out
    }

    /// A UDF name: 8-bit or 16-bit characters after a byte that says which.
    private static func name(_ raw: [UInt8]) -> String {
        guard let first = raw.first else { return "" }
        let rest: [UInt8] = Array(raw.dropFirst())
        if first == 8 { return String(bytes: rest, encoding: .isoLatin1) ?? "" }
        if first == 16 { return String(bytes: rest, encoding: .utf16BigEndian) ?? "" }
        return String(bytes: raw, encoding: .isoLatin1) ?? ""
    }

    static let sector = 2048
    private static let anchor: Int64 = 256
    private static let tagPartition = 5
    private static let tagVolume = 6
    private static let tagTerminator = 8
    private static let tagAnchor = 2
    private static let tagFileSet = 256
    private static let tagFileId = 257
    private static let tagExtendedEntry = 266
    private static let adLong = 1
    private static let adEmbedded = 3
    private static let maxDirectory = 1 << 20

    /// The film on a Blu-ray image: the largest stream file. Other UDF images give their largest video.
    static func mainTitle(_ files: [DiscFile]) -> DiscFile? {
        let streams: [DiscFile] = files.filter { file in
            let upper: String = file.path.uppercased()
            return upper.contains("BDMV/STREAM/") && upper.hasSuffix(".M2TS")
        }
        if let film = streams.max(by: { $0.size < $1.size }) { return film }
        return files.filter { isVideoName($0.path) }.max(by: { $0.size < $1.size })
    }

    static func isDiscImage(_ url: String) -> Bool {
        url.substringBefore("?").lowercased().hasSuffix(".iso")
    }

    private static let videoExtensions: Set<String> = ["mkv", "mp4", "m2ts", "ts", "vob", "avi", "mov"]

    private static func isVideoName(_ path: String) -> Bool {
        let ext: String = (path as NSString).pathExtension.lowercased()
        return videoExtensions.contains(ext)
    }
}
