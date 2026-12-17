import Foundation

/// Header encoding for server-to-client WebSocket frames. Server frames are never masked.
public enum WebSocketFraming {
    /// Header size for an unmasked frame.
    public static func headerSize(for payloadLength: Int) -> Int {
        precondition(payloadLength >= 0, "negative WebSocket payload length")
        if payloadLength < 126 { return 2 }
        if payloadLength <= 65_535 { return 4 }
        return 10
    }

    /// Builds an unmasked server frame header.
    public static func header(opcode: UInt8, payloadLength: Int) -> Data {
        var header = Data(capacity: headerSize(for: payloadLength))
        appendHeader(opcode: opcode, payloadLength: payloadLength, to: &header)
        return header
    }

    /// Appends an unmasked server frame header.
    public static func appendHeader(opcode: UInt8, payloadLength: Int, to header: inout Data) {
        precondition(payloadLength >= 0, "negative WebSocket payload length")
        header.append(0x80 | opcode)
        if payloadLength < 126 { header.append(UInt8(payloadLength)) }
        else if payloadLength <= 65_535 {
            header.append(126)
            header.append(UInt8(truncatingIfNeeded: payloadLength >> 8))
            header.append(UInt8(truncatingIfNeeded: payloadLength))
        } else {
            header.append(127)
            for shift in stride(from: 56, through: 0, by: -8) {
                header.append(UInt8(truncatingIfNeeded: UInt64(payloadLength) >> shift))
            }
        }
    }
}
