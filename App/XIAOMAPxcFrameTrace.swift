// SPDX-License-Identifier: AGPL-3.0-or-later
// 详细帧日志：把协议帧收发日志统一成 official_app_dash.py 的输出样式。
//
//   功能:中文名 命令:0xYYYY 长度大于/等于N 正文:... 原始字节:...
//
// 心跳（0x70000000/64）和拉帧（114）频率高，这里做了节流；其余命令逐帧打印。

import Foundation

public enum FrameTrace {
    private static let lock = NSLock()
    private static var controlCounts: [UInt32: Int] = [:]
    private static var mediaCounts: [Int16: Int] = [:]

    /// 控制帧（CmdBaseHead，16 字节头）。
    public static func logControl(_ direction: String, _ frame: XIAOMAPxcFrame, tag: String) {
        let n = bumpControl(frame.cmd)
        if isHeartbeat(frame.cmd) && n > 3 && n % 15 != 0 { return }
        emit(direction: direction, tag: tag, name: XIAOMAPxcCmd.nameCN(of: frame.cmd),
             cmdText: XIAOMAPxcCmd.hex(frame.cmd), headerLen: XIAOMAPxcFrame.headerSize,
             body: frame.payload, raw: frame.encoded())
    }

    /// 媒体帧（ReqBase，8 字节头）。
    public static func logMedia(_ direction: String, _ message: XIAOMAMediaMessage, tag: String) {
        let n = bumpMedia(message.cmdType)
        if isMediaHeartbeat(message.cmdType) && n > 3 && n % 15 != 0 { return }
        if message.cmdType == XIAOMAMediaCmd.reqDataNext && n > 5 && n % 60 != 0 { return }
        emit(direction: direction, tag: tag, name: XIAOMAMediaCmd.nameCN(of: message.cmdType),
             cmdText: String(message.cmdType), headerLen: XIAOMAMediaMessage.headerSize,
             body: message.body, raw: message.encoded())
    }

    private static func isHeartbeat(_ cmd: UInt32) -> Bool {
        cmd == XIAOMAPxcCmd.heartbeat || cmd == XIAOMAPxcCmd.heartbeatAck
    }

    private static func isMediaHeartbeat(_ cmd: Int16) -> Bool {
        cmd == XIAOMAMediaCmd.reqHeartbeat || cmd == XIAOMAMediaCmd.rlyHeartbeat
    }

    private static func bumpControl(_ cmd: UInt32) -> Int {
        lock.lock(); defer { lock.unlock() }
        controlCounts[cmd, default: 0] += 1
        return controlCounts[cmd]!
    }

    private static func bumpMedia(_ cmd: Int16) -> Int {
        lock.lock(); defer { lock.unlock() }
        mediaCounts[cmd, default: 0] += 1
        return mediaCounts[cmd]!
    }

    /// 每次会话开始时重置节流计数（心跳/拉帧的「前 N 次」从新会话重新算起）。
    public static func reset() {
        lock.lock(); defer { lock.unlock() }
        controlCounts.removeAll()
        mediaCounts.removeAll()
    }

    /// 拼一条 official_app_dash.py 风格的日志：
    /// `[tag] [方向] 功能:X 命令:Y 长度大于/等于N 正文:... 原始字节:...`
    private static func emit(direction: String, tag: String, name: String, cmdText: String,
                             headerLen: Int, body: Data, raw: Data) {
        var line = "功能:\(name) 命令:\(cmdText) "
        if body.isEmpty {
            line += "长度等于\(headerLen) 没有正文"
        } else {
            line += "长度大于\(headerLen) 正文:\(summary(body))"
        }
        line += " 原始字节:\(raw.map { String(format: "%02x", $0) }.joined(separator: " "))"
        XIAOMALog.i("LINK", "[\(tag)] [\(direction)] \(line)")
    }

    /// 正文摘要：文本优先（转义换行），否则 hex。上限放得很宽，正常帧（CLIENT_INFO 等）完整显示，
    /// 只对恶意超大正文兜底，避免刷爆日志环。
    private static func summary(_ data: Data) -> String {
        let text = String(decoding: data, as: UTF8.self)
        let printable = !text.isEmpty && text.unicodeScalars.allSatisfy { s in
            if s.value == 0xFFFD { return false }          // 非 UTF-8 字节 → 二进制
            if s.value == 0x0A || s.value == 0x0D || s.value == 0x09 { return true }  // \n \r \t
            if s.value < 128 { return s.value >= 0x20 && s.value <= 0x7E }
            return true
        }
        if printable {
            let clean = text
                .replacingOccurrences(of: "\r", with: "")
                .replacingOccurrences(of: "\n", with: "\\n")
            return clean.count > 4000 ? String(clean.prefix(4000)) + "…" : clean
        }
        return data.hexDump(limit: 256)
    }
}
