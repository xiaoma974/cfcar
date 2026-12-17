// SPDX-License-Identifier: AGPL-3.0-or-later
// Ported from OpenCfMoto (Android) PxcHandshake.kt (handle) and XIAOMABikeProfile.kt
// (Cfdl26PortraitProfile.handleUnknownControl — the universal cmd + 1 policy)
//
// One handler per :10922 connection. Deterministic: frame in → reply frames out (written in
// order on the SAME connection) + events for the engine. Shared session state (profile, HUID,
// identity, signer, canvas) lives in `XIAOMALinkSessionContext` (docs/spec/control-plane.md §3, §5, §11).

import Foundation

/// The PXC channel a :10922 connection selected with its first frame.
public enum XIAOMAPxcChannel: String, Sendable, Equatable {
    case carCtrl = "CAR_CTRL"
    case carData = "CAR_DATA"
}

/// What the engine must know about a handled control frame.
public enum XIAOMAControlChannelEvent: Sendable, Equatable {
    /// 0x10000 / 0x20000 (acked). `startHeartbeat` is true only for the first select on this
    /// connection (Android starts a second heartbeat thread on a duplicated select; iOS dedupes).
    case channelSelected(XIAOMAPxcChannel, startHeartbeat: Bool)
    /// CLIENT_INFO parsed, profile selected, 0x10011 reply built.
    case dashIdentified(XIAOMADashInfo, XIAOMABikeProfile)
    /// CLIENT_INFO did not parse: logged loudly, NO reply (Android parity).
    case clientInfoUnparsable(String)
    /// CHECK_SN answered (0x103e1 + 0x201c0).
    case checkSnCompleted(serial: String)
    /// 0x10600 answered.
    case timeSync(XIAOMAHuTimeSync.Mode)
    /// Any other frame acked cmd + 1 (empty).
    case acked(request: UInt32)
}

/// Replies (in order) and events for one inbound frame.
public struct XIAOMAControlChannelResponse: Sendable, Equatable {
    public var replies: [XIAOMAPxcFrame]
    public var events: [XIAOMAControlChannelEvent]

    public init(replies: [XIAOMAPxcFrame] = [], events: [XIAOMAControlChannelEvent] = []) {
        self.replies = replies
        self.events = events
    }
}

public final class XIAOMAControlChannelHandler: @unchecked Sendable {
    public let context: XIAOMALinkSessionContext
    /// XIAOMALog prefix (":10922").
    public let tag: String
    private let lock = NSLock()
    private var selectedChannels: Set<String> = []
    private var _channel: XIAOMAPxcChannel?

    public init(context: XIAOMALinkSessionContext, tag: String = ":10922") {
        self.context = context
        self.tag = tag
    }

    /// CLIENT_INFO / CHECK_SN payloads larger than this are not parsed (real ones are < 1 KiB; frames
    /// may be up to 1 MiB): treated as unparsable (review SEC-4).
    public static let maxJSONPayloadBytes = 64 * 1024
    /// Payload text logged per frame (a peer could otherwise fill the log ring with 1 MiB lines).
    static let maxLoggedPayloadChars = 2048

    /// The payload text for a log line, cut to `maxLoggedPayloadChars`.
    private static func loggable(_ frame: XIAOMAPxcFrame) -> String {
        let text = frame.payloadText
        guard text.count > maxLoggedPayloadChars else { return text }
        return String(text.prefix(maxLoggedPayloadChars)) + "\u{2026}(\(frame.payload.count) bytes)"
    }

    /// The channel this connection selected (nil until 0x10000 / 0x20000).
    public var channel: XIAOMAPxcChannel? { lock.lock(); defer { lock.unlock() }; return _channel }

    /// Handles one inbound frame (Android `PxcHandshake.handle`).
    public func handle(_ frame: XIAOMAPxcFrame) -> XIAOMAControlChannelResponse {
        switch frame.cmd {
        case XIAOMAPxcCmd.channelCarCtrl:
            return select(.carCtrl, ack: XIAOMAPxcCmd.channelCarCtrlAck)
        case XIAOMAPxcCmd.channelCarData:
            return select(.carData, ack: XIAOMAPxcCmd.channelCarDataAck)
        case XIAOMAPxcCmd.clientInfo:
            return onClientInfo(frame)
        case XIAOMAPxcCmd.querySpeed:
            return XIAOMAControlChannelResponse(replies: [XIAOMAPxcFrame(cmd: XIAOMAPxcCmd.querySpeedReply)])
        case XIAOMAPxcCmd.checkSn:
            return onCheckSn(frame)
        case XIAOMAPxcCmd.heartbeat:
            return XIAOMAControlChannelResponse(replies: [XIAOMAPxcFrame(cmd: XIAOMAPxcCmd.heartbeatAck)])
        case XIAOMAPxcCmd.heartbeatAck, XIAOMAPxcCmd.checkSnResultAck:
            return XIAOMAControlChannelResponse() // acks from the bike — nothing to do
        case XIAOMAPxcCmd.huTimeSync:
            return onTimeSync(frame)
        case XIAOMAPxcCmd.huQueryTime:
            return XIAOMAControlChannelResponse(replies: [XIAOMAHuQueryTime.replyFrame()])
        default:
            return ackUnknown(frame)
        }
    }

    private func select(_ ch: XIAOMAPxcChannel, ack: UInt32) -> XIAOMAControlChannelResponse {
        lock.lock()
        let first = selectedChannels.insert(ch.rawValue).inserted && selectedChannels.count == 1
        if _channel == nil { _channel = ch }
        lock.unlock()
        return XIAOMAControlChannelResponse(replies: [XIAOMAPxcFrame(cmd: ack)], events: [.channelSelected(ch, startHeartbeat: first)])
    }

    private func onClientInfo(_ frame: XIAOMAPxcFrame) -> XIAOMAControlChannelResponse {
        guard frame.payload.count <= Self.maxJSONPayloadBytes else {
            XIAOMALog.e("LINK", "[\(tag)] !! CLIENT_INFO 有 \(frame.payload.count) 字节\u{2014}太大不像真的，不解析/不回复")
            return XIAOMAControlChannelResponse(events: [.clientInfoUnparsable(Self.loggable(frame))])
        }
        let text = frame.payloadText
        guard let info = XIAOMABikeClientInfo.parse(text) else {
            XIAOMALog.e("LINK", "[\(tag)] !! CLIENT_INFO 解析失败——不回复（与 Android 一致）；车机可能会卡住。长度=\(frame.payload.count) hex=\(frame.payload.prefix(48).hexString)")
            return XIAOMAControlChannelResponse(events: [.clientInfoUnparsable(text)])
        }
        XIAOMALog.i("LINK", "[\(tag)] 车机触控=\(info.supportsScreenTouch) 支持HID=\(info.optBoolean("supportHID")) 支持镜像覆盖触控=\(info.optBoolean("supportMirrorOverlayTouch")) Wi-Fi套接字超时=\(info.socketTimeoutSeconds.map(String.init) ?? "-")")
        let (profile, reply, dash) = context.applyClientInfo(info, tag: tag)
        let replyFrame = XIAOMAPhoneClientInfoReply.frame(reply)
        return XIAOMAControlChannelResponse(replies: [replyFrame], events: [.dashIdentified(dash, profile)])
    }

    private func onCheckSn(_ frame: XIAOMAPxcFrame) -> XIAOMAControlChannelResponse {
        // An oversized payload is answered like an unparsable one (empty id), without parsing it.
        let serial = frame.payload.count <= Self.maxJSONPayloadBytes ? XIAOMACheckSn.serial(from: frame.payload) : ""
        let result = XIAOMACheckSn.result(serial: serial)
        return XIAOMAControlChannelResponse(
            replies: [XIAOMAPxcFrame(cmd: XIAOMAPxcCmd.checkSnAck), XIAOMAPxcFrame(cmd: XIAOMAPxcCmd.checkSnResult, payload: result.jsonData)],
            events: [.checkSnCompleted(serial: serial)])
    }

    private func onTimeSync(_ frame: XIAOMAPxcFrame) -> XIAOMAControlChannelResponse {
        let ack = context.timeSyncAck(for: frame)
        _ = context.noteTimeSync()
        return XIAOMAControlChannelResponse(replies: [XIAOMAPxcFrame(cmd: XIAOMAPxcCmd.huTimeSyncAck, payload: ack.payload)],
                                      events: [.timeSync(ack.mode)])
    }

    /// The universal policy: ack EVERY other frame with cmd + 1 and an empty payload (the CFDL26
    /// burst and newer CFDL16 units gate the media ports on these acks).
    private func ackUnknown(_ frame: XIAOMAPxcFrame) -> XIAOMAControlChannelResponse {
        let ack = XIAOMAPxcCmd.reply(to: frame.cmd)
        return XIAOMAControlChannelResponse(replies: [XIAOMAPxcFrame(cmd: ack)], events: [.acked(request: frame.cmd)])
    }
}
