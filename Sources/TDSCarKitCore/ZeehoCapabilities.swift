import Foundation

/// 极核仪表在 0x10010 协商阶段可能回传 `supportFunction` 位图。
/// 目前只做「原样记录 + 置位列表」，不猜测每一位的语义，避免对外发布未经验证的协议结论。
public struct ZeehoCapabilities: Equatable {
    public static let defaultsKey = "zeehoLastCapabilities"

    public let bits: UInt32

    public init(bits: UInt32) {
        self.bits = bits
    }

    public var setBitIndexes: [Int] {
        (0..<32).filter { bits & (1 << UInt32($0)) != 0 }
    }

    public var summary: String {
        let hex = String(bits, radix: 16)
        guard !setBitIndexes.isEmpty else { return "0x\(hex)（未置位）" }
        let list = setBitIndexes.map(String.init).joined(separator: ",")
        return "0x\(hex)（置位 \(list)）"
    }

    public static func summary(bits: UInt32) -> String {
        ZeehoCapabilities(bits: bits).summary
    }
}
