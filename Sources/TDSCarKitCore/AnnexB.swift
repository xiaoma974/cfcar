import Foundation

public enum AnnexB {
    private static let startCode = Data([0, 0, 0, 1])
    private static let maximumUnitBytes = 8 * 1024 * 1024

    /// Ranges of the raw NAL units (without start codes) in `data`.
    /// The ranges use `data`'s indices, so callers can slice the original buffer
    /// instead of copying each NAL unit into a new `Data`.
    public static func unitRanges(in data: Data) throws -> [Range<Int>] {
        guard data.count <= maximumUnitBytes else { throw ProtocolError.limitExceeded("video access unit") }
        let count = data.count
        var starts: [(offset: Int, length: Int)] = []
        data.withUnsafeBytes { raw in
            guard let bytes = raw.baseAddress?.assumingMemoryBound(to: UInt8.self) else { return }
            var i = 0
            while i + 2 < count {
                if bytes[i] == 0, bytes[i + 1] == 0 {
                    if bytes[i + 2] == 1 { starts.append((i, 3)); i += 3; continue }
                    if i + 3 < count, bytes[i + 2] == 0, bytes[i + 3] == 1 { starts.append((i, 4)); i += 4; continue }
                }
                i += 1
            }
        }
        guard let first = starts.first, data.prefix(first.offset).allSatisfy({ $0 == 0 }) else {
            throw ProtocolError.malformed("Annex B start code")
        }
        var ranges: [Range<Int>] = []
        ranges.reserveCapacity(starts.count)
        let base = data.startIndex
        for (index, entry) in starts.enumerated() {
            let begin = entry.offset + entry.length
            let end = index + 1 < starts.count ? starts[index + 1].offset : count
            guard end > begin else { throw ProtocolError.malformed("empty NAL unit") }
            ranges.append((base + begin)..<(base + end))
        }
        return ranges
    }

    /// Rejects empty, out-of-bounds, or oversized ranges.
    private static func checkedRange(_ range: Range<Int>, in data: Data) throws -> Range<Int> {
        guard !range.isEmpty,
              range.lowerBound >= data.startIndex, range.upperBound <= data.endIndex else {
            throw ProtocolError.malformed("NAL unit range")
        }
        guard range.count <= maximumUnitBytes else { throw ProtocolError.malformed("NAL unit size") }
        return range
    }

    /// Copies one NAL unit out of `data` as a standalone buffer with a zero-based index.
    public static func unit(_ range: Range<Int>, in data: Data) throws -> Data {
        let range = try checkedRange(range, in: data)
        var result = Data(capacity: range.count)
        result.append(data[range])
        return result
    }

    /// Splits complete Annex-B access units into raw NAL units (without start codes).
    public static func units(in data: Data) throws -> [Data] {
        try unitRanges(in: data).map { try unit($0, in: data) }
    }

    public static func lengthPrefixed(_ units: [Data]) throws -> Data {
        var capacity = 0
        for unit in units {
            guard !unit.isEmpty, unit.count <= maximumUnitBytes else { throw ProtocolError.malformed("NAL unit size") }
            capacity += 4 + unit.count
        }
        var result = Data()
        result.reserveCapacity(capacity)
        for unit in units {
            result.putBE32(UInt32(unit.count)); result.append(unit)
        }
        return result
    }

    /// Builds the length-prefixed sample for `ranges` without copying the units first.
    public static func lengthPrefixed(_ ranges: [Range<Int>], in data: Data) throws -> Data {
        var capacity = 0
        for range in ranges {
            let range = try checkedRange(range, in: data)
            capacity += 4 + range.count
        }
        var result = Data()
        result.reserveCapacity(capacity)
        for range in ranges {
            result.putBE32(UInt32(range.count)); result.append(data[range])
        }
        return result
    }

    /// Builds an Annex-B byte stream from `ranges` in one allocation.
    public static func annexB(_ ranges: [Range<Int>], in data: Data) throws -> Data {
        var capacity = 0
        for range in ranges {
            let range = try checkedRange(range, in: data)
            capacity += 4 + range.count
        }
        var result = Data()
        result.reserveCapacity(capacity)
        for range in ranges {
            result.append(startCode); result.append(data[range])
        }
        return result
    }
}
