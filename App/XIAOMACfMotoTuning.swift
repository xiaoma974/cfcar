// SPDX-License-Identifier: AGPL-3.0-only

import Foundation

/// Manual overrides for the EasyConn video path, persisted in UserDefaults.
///
/// The defaults start from what the production MOTO-HUB Android app uses for a TFT dash - 2.5 Mbit/s,
/// a keyframe every second - but cap the frame rate at 20 fps, because the dash is display-only and
/// 30 fps just thins out each frame. The overrides
/// exist for the cases those defaults do not cover:
///
/// - a 2:1 dash showing a busy CarPlay map wants more bitrate than a self-drawn dashboard does,
///   and 5 GHz has the room;
/// - a weak link wants less, and fewer keyframes;
/// - a dash that renegotiates its canvas oddly can be pinned.
///
/// Everything here is read when a session prepares the encoder, so a change applies to the next
/// session and - for the encoder keys - immediately, because the encoder is rebuilt.

/// H.264 编码档位（EasyConn 视频通道手动覆盖）。默认 Baseline，与旧「强制 Baseline」开关的
/// 默认值一致；Main / High 压缩率更高，春风车机实测支持 High（官方 APP 用 High）。
enum CfMotoEncodeProfile: String, CaseIterable {
    case baseline
    case main
    case high

    var title: String {
        switch self {
        case .baseline: return CWL("Baseline（兼容最稳）")
        case .main: return CWL("Main（均衡）")
        case .high: return CWL("High（最省流量）")
        }
    }

    /// 映射到 EasyConn 编码器的 ProfileLevel。
    var encoderLevel: EasyConnH264Encoder.ProfileLevel {
        switch self {
        case .baseline: return .baseline31
        case .main: return .mainAuto
        case .high: return .highAuto
        }
    }
}

enum CfMotoTuning {
    private static var defaults: UserDefaults { .standard }

    // MARK: Bitrate

    /// 0.6 ... 12 Mbit/s.
    static var bitrateMbps: Double {
        get { clamp(double(for: .bitrate, fallback: 5.0), 0.6, 12) }
        set { defaults.set(clamp(newValue, 0.6, 12), forKey: Key.bitrate) }
    }

    static var bitrate: Int { Int((bitrateMbps * 1_000_000).rounded()) }

    // MARK: Frame rate

    /// 10 ... 40 fps, and now a real ceiling: the pull path waits `1 / frameRate` between frames.
    ///
    /// Before that, the dash kept no cadence of its own and asked for the next frame the instant
    /// one arrived, so the serve rate was set by our reply latency (51-116 pulls/s measured) and
    /// this value only told the encoder what to expect.
    static var frameRate: Int {
        get { Int(clamp(Double(int(for: .frameRate, fallback: 20)), 10, 40)) }
        set { defaults.set(Int(clamp(Double(newValue), 10, 40)), forKey: Key.frameRate) }
    }

    // MARK: Keyframes

    /// 0.2 ... 5 s between forced IDRs. Shorter recovers faster on a lossy link and costs bitrate;
    /// longer is leaner but a dropped frame smears until the next one.
    static var keyframeSeconds: Double {
        get { clamp(double(for: .keyframe, fallback: 1.0), 0.2, 5) }
        set { defaults.set(clamp(newValue, 0.2, 5), forKey: Key.keyframe) }
    }

    // MARK: Profile

    /// Baseline@3.1 is what the official CFMOTO app emits; Main profile compresses ~10% better.
    // MARK: Static picture

    /// Answer an idle pull with a smaller keyframe instead of the full-quality one.
    ///
    /// A still picture means every pull is answered with the same keyframe, so the wire carries
    /// pull-rate x keyframe-size: 63 KB at 20 fps is 10 Mbit/s for a screen that is not even
    /// changing. Re-encoding that still picture at
    /// a quarter of the bitrate makes the repeat six times cheaper, at the cost of a softer still
    /// image - which is exactly the picture a rider reads, so it is off by default.
    static var staticPadEnabled: Bool {
        get { defaults.object(forKey: Key.staticPad) as? Bool ?? false }
        set { defaults.set(newValue, forKey: Key.staticPad) }
    }

    /// Bitrate used for those pads, as a share of the configured one.
    static var staticPadBitrate: Int {
        let main = bitrateMbps * 1_000_000
        // 35% of the main rate, clamped to 400 kbit/s and the user-tunable ceiling. Follow the
        // main rate so a high-quality session (e.g. 8 Mbit/s) gets a pad that is still readable,
        // instead of pinning every session to one small ceiling.
        return max(400_000, min(Int(staticPadMaxMbps * 1_000_000), Int(main * 0.35)))
    }

    static var staticPadMbps: Double { Double(staticPadBitrate) / 1_000_000 }

    /// Ceiling for the pad bitrate, in Mbit/s. The pad is 35% of the main rate but never above
    /// this. Raising it sharpens a still picture; the cost is a bigger pad that the minimum-saving
    /// gate may reject. 0.4 ... 4.0.
    static var staticPadMaxMbps: Double {
        get { clamp(double(for: .staticPadMax, fallback: 2.0), 0.4, 4.0) }
        set { defaults.set(clamp(newValue, 0.4, 4.0), forKey: Key.staticPadMax) }
    }

    /// Compression-quality bias for the pad encoder (0 = smallest/softest, 1 = best). Lower keeps
    /// the pad cheap; higher sharpens the still picture but grows the pad. 0.05 ... 0.5.
    static var staticPadQuality: Double {
        get { clamp(double(for: .staticPadQuality, fallback: 0.35), 0.05, 0.5) }
        set { defaults.set(clamp(newValue, 0.05, 0.5), forKey: Key.staticPadQuality) }
    }

    /// 主编码器压缩质量（0.5 = 最软/最省码率，1 = 最高画质）。降一点能省码率，文字/地图略软。
    /// 默认 1.0（与现状一致）。范围 0.5 ... 1.0。
    static var quality: Double {
        get { clamp(double(for: .quality, fallback: 1.0), 0.5, 1.0) }
        set { defaults.set(clamp(newValue, 0.5, 1.0), forKey: Key.quality) }
    }

    /// 硬件解码优先：开 = VideoToolbox 硬解（省 CPU，后台被系统撤销后自动回退软解）；
    /// 关 = 写死软解（锁屏最稳，与现状一致）。默认关。
    static var hardwareDecode: Bool {
        get { defaults.object(forKey: Key.hardwareDecode) as? Bool ?? false }
        set { defaults.set(newValue, forKey: Key.hardwareDecode) }
    }

    /// Minimum size saving the pad must show before it replaces the normal keyframe, in percent.
    ///
    /// 0 accepts any pad that is smaller; higher only takes clear savings. Default 30 turned out
    /// too strict for simple screens: a 14 KB pad against a 19 KB keyframe is 26% and got thrown
    /// away, after which the normal keyframe was encoded a second time - a visible stutter. Make
    /// it a knob so each dash's content can pick its own trade-off.
    static var staticPadMinSavingPct: Int {
        get { Int(clamp(Double(int(for: .staticPadMinSaving, fallback: 10)), 0, 60)) }
        set { defaults.set(Int(clamp(Double(newValue), 0, 60)), forKey: Key.staticPadMinSaving) }
    }

    /// 静止画面改发 skip P 帧（对标春风 6.2 的 GOP 推流），而不是低码率补帧 IDR。
    ///
    /// 默认关：每帧 IDR 最鲁棒（不怕车机丢帧/中途接入）。打开后静止时持续编 P 帧，车机
    /// 保持上一个全质量 IDR 的画面，静止码率可压到几百 kbps 且画质不糊，但需要车机解码器
    /// 支持 P 帧；若车机花屏/卡住，关掉即可回退到补帧。
    static var staticPFrame: Bool {
        get { defaults.object(forKey: Key.staticPFrame) as? Bool ?? false }
        set { defaults.set(newValue, forKey: Key.staticPFrame) }
    }

    /// H.264 编码档位（默认 Baseline，与旧「强制 Baseline 开关」的默认一致）。
    /// 旧值迁移：旧的 `cfmotoTuningBaseline`（Bool）开=Baseline、关=Main。
    static var encodeProfile: CfMotoEncodeProfile {
        get {
            if let raw = defaults.string(forKey: Key.encodeProfile),
               let profile = CfMotoEncodeProfile(rawValue: raw) {
                return profile
            }
            if let old = defaults.object(forKey: Key.baseline) as? Bool {
                return old ? .baseline : .main
            }
            return .baseline
        }
        set { defaults.set(newValue.rawValue, forKey: Key.encodeProfile) }
    }

    // MARK: Start-up

    /// How long the start waits for the dash to report its canvas before using the remembered size.
    static var canvasWaitSeconds: Double {
        get { clamp(double(for: .canvasWait, fallback: 4), 0, 15) }
        set { defaults.set(clamp(newValue, 0, 15), forKey: Key.canvasWait) }
    }

    /// "1024x512" pins the canvas and the CarPlay render size; nil follows the dash.
    static var canvasOverride: String? {
        get {
            let raw = (defaults.string(forKey: Key.canvasOverride) ?? "").trimmingCharacters(in: .whitespaces)
            return raw.isEmpty ? nil : raw
        }
        set {
            let raw = (newValue ?? "").trimmingCharacters(in: .whitespaces)
            defaults.set(raw, forKey: Key.canvasOverride)
        }
    }

    /// 解析「宽*高」（也兼容「宽x高」），无效返回 nil。下限 160 是给圆形屏中央的长方形 CarPlay 窗口留余地。
    static func parsedCanvas(_ raw: String?) -> (width: Int, height: Int)? {
        guard let raw, !raw.isEmpty else { return nil }
        let parts = raw.lowercased().replacingOccurrences(of: "*", with: "x").split(separator: "x")
        guard parts.count == 2, let w = Int(parts[0]), let h = Int(parts[1]), w >= 160, h >= 160 else { return nil }
        return (w / 2 * 2, h / 2 * 2)
    }

    /// The parsed override, or nil when it is absent or malformed.
    static var canvasOverrideSize: (width: Int, height: Int)? {
        parsedCanvas(canvasOverride)
    }

    // MARK: Housekeeping

    /// Short one-liner for the settings status line.
    static var summary: String {
        let extras = canvasOverrideSize.map { " · 固定画布 \($0.width)×\($0.height)" } ?? ""
        let pad = staticPadEnabled ? String(format: " · 静止补帧 %.1f Mbps · 上限 %.1f · q %.2f · 门槛 %d%%", staticPadMbps, staticPadMaxMbps, staticPadQuality, staticPadMinSavingPct) : ""
        let intra = allIntra ? " · 全关键帧" : ""
        let pFrame = staticPFrame ? " · 静止发 P 帧" : ""
        let stop = connectTimeoutMinutes > 0 ? " · 连不上停 \(connectTimeoutMinutes) 分钟" : " · 连不上不自动停"
        let scale = contentScale < 0.999 ? String(format: " · 内容缩放 %.0f%%", contentScale * 100) : ""
        return String(format: "%.1f Mbps · %d fps · 关键帧 %.1f 秒 · %@ · 等待画布 %.0f 秒",
                      bitrateMbps, frameRate, keyframeSeconds,
                      encodeProfile.title,
                      canvasWaitSeconds) + extras + pad + intra + pFrame + stop + scale
    }

    /// Every option on one line, for the log.
    static var fullSummary: String {
        let canvas = canvasOverrideSize.map { "\($0.width)×\($0.height)" } ?? "跟随车机"
        let pad = staticPadEnabled ? String(format: "开（%.1f Mbps · 上限 %.1f Mbps · q %.2f · 门槛 %d%%）", staticPadMbps, staticPadMaxMbps, staticPadQuality, staticPadMinSavingPct) : "关"
        return String(format: "码率 %.1f Mbps · 帧率 %d · 关键帧 %.1f 秒 · 等待画布 %.0f 秒 · 固定画布 %@ · 档位 %@ · 静止补帧 %@ · 缓存 %d 帧 · 等关键帧 %.1f 秒 · 静止判定 %.2f 秒 · 全关键帧 %@ · 静止发 P 帧 %@ · 连不上停 %@ · 内容缩放 %.0f%%",
                      bitrateMbps, frameRate, keyframeSeconds, canvasWaitSeconds, canvas,
                      encodeProfile.title, pad, bufferDepth, idrWaitSeconds, staticIdleSeconds,
                      allIntra ? "开" : "关", staticPFrame ? "开" : "关",
                      connectTimeoutMinutes > 0 ? "\(connectTimeoutMinutes) 分钟" : "关",
                      contentScale * 100)
    }

    static func reset() {
        for key in Key.all { defaults.removeObject(forKey: key) }
    }

    /// True when every key still holds its default, so the UI can say so.
    static var isDefault: Bool { Key.all.allSatisfy { defaults.object(forKey: $0) == nil } }

    // MARK: Pull path

    /// 2 ... 20 access units CarPlay may get ahead of the dash before frames are dropped.
    ///
    /// Pulls are capped at the configured frame rate but CarPlay may still deliver faster, so
    /// whatever it produces beyond that rate is either held (smoother, later) or dropped
    /// (current, earlier). This is that trade-off as one number.
    static var bufferDepth: Int {
        get { Int(clamp(Double(int(for: .bufferDepth, fallback: 6)), 2, 20)) }
        set { defaults.set(Int(clamp(Double(newValue), 2, 20)), forKey: Key.bufferDepth) }
    }

    /// 0.5 ... 10 s to keep answering pulls with the cached picture while a keyframe is missing.
    ///
    /// Short asks CarPlay for a new keyframe sooner; long leaves it alone. Either way the dash is
    /// answered, because a locked-step pull that gets nothing parks for nine seconds.
    static var idrWaitSeconds: Double {
        get { clamp(double(for: .idrWait, fallback: 2.0), 0.5, 10) }
        set { defaults.set(clamp(newValue, 0.5, 10), forKey: Key.idrWait) }
    }

    // MARK: Static detection

    /// 0.15 ... 2 s the picture must be unchanged before the static pad is used.
    ///
    /// Shorter reacts sooner but treats the gap between two frames of live video as "static";
    /// longer is conservative. Only matters while the pad is on.
    static var staticIdleSeconds: Double {
        get { clamp(double(for: .staticIdle, fallback: 0.35), 0.15, 2) }
        set { defaults.set(clamp(newValue, 0.15, 2), forKey: Key.staticIdle) }
    }

    // MARK: All-intra

    /// Encode every frame as a keyframe.
    ///
    /// Roughly doubles the bitrate and removes two whole classes of trouble: a repeat can never
    /// reference a picture the dash lost, and no pull ever waits for a keyframe. What it costs is
    /// bandwidth, which is why it is off by default.
    static var allIntra: Bool {
        get { defaults.object(forKey: Key.allIntra) as? Bool ?? false }
        set { defaults.set(newValue, forKey: Key.allIntra) }
    }

    // MARK: Content scale

    /// 0.5 ... 1.0 内容占画布的比例；<1 时 CarPlay 画面等比缩小并居中，四周留黑边，
    /// 供圆形仪表屏避开边缘裁剪。编码/SPS 仍是车机协商的画布尺寸。
    static var contentScale: Double {
        get { clamp(double(for: .contentScale, fallback: 1.0), 0.5, 1.0) }
        set { defaults.set(clamp(newValue, 0.5, 1.0), forKey: Key.contentScale) }
    }

    // MARK: 连不上自动停止

    /// 车机一直没连上（或掉线后一直没恢复）达到这个分钟数就自动停止 CarPlay；0 = 不自动停止。
    /// 只对「春风 EasyConn」生效，别的输出不受影响。
    static var connectTimeoutMinutes: Int {
        get { Int(clamp(Double(int(for: .connectTimeout, fallback: 5)), 0, 120)) }
        set { defaults.set(Int(clamp(Double(newValue), 0, 120)), forKey: Key.connectTimeout) }
    }

    // MARK: Internals

    private enum Key {
        static let bitrate = "cfmotoTuningBitrate"
        static let frameRate = "cfmotoTuningFPS"
        static let keyframe = "cfmotoTuningKeyframe"
        static let baseline = "cfmotoTuningBaseline"
        static let encodeProfile = "cfmotoTuningEncodeProfile"
        static let canvasWait = "cfmotoTuningCanvasWait"
        static let canvasOverride = "cfmotoTuningCanvasOverride"
        static let staticPad = "cfmotoTuningStaticPad"
        static let staticPadMinSaving = "cfmotoTuningStaticPadMinSaving"
        static let staticPFrame = "cfmotoTuningStaticPFrame"
        static let staticPadMax = "cfmotoTuningStaticPadMax"
        static let staticPadQuality = "cfmotoTuningStaticPadQuality"
        static let quality = "cfmotoTuningQuality"
        static let hardwareDecode = "cfmotoTuningHardwareDecode"
        static let bufferDepth = "cfmotoTuningBufferDepth"
        static let idrWait = "cfmotoTuningIDRWait"
        static let staticIdle = "cfmotoTuningStaticIdle"
        static let allIntra = "cfmotoTuningAllIntra"
        static let connectTimeout = "cfmotoTuningConnectTimeout"
        static let contentScale = "cfmotoTuningContentScale"
        static let all = [bitrate, frameRate, keyframe, baseline, encodeProfile, canvasWait, canvasOverride, staticPad,
                          staticPadMinSaving, staticPadMax, staticPadQuality, quality, hardwareDecode, bufferDepth, idrWait, staticIdle, allIntra,
                          connectTimeout, contentScale, staticPFrame]
    }

    private enum Field { case bitrate, frameRate, keyframe, canvasWait, idrWait, staticIdle, bufferDepth, staticPadMinSaving, staticPadMax, staticPadQuality, quality, connectTimeout, contentScale }

    private static func double(for field: Field, fallback: Double) -> Double {
        switch field {
        case .bitrate: return defaults.object(forKey: Key.bitrate) as? Double ?? fallback
        case .keyframe: return defaults.object(forKey: Key.keyframe) as? Double ?? fallback
        case .canvasWait: return defaults.object(forKey: Key.canvasWait) as? Double ?? fallback
        case .idrWait: return defaults.object(forKey: Key.idrWait) as? Double ?? fallback
        case .staticIdle: return defaults.object(forKey: Key.staticIdle) as? Double ?? fallback
        case .staticPadMax: return defaults.object(forKey: Key.staticPadMax) as? Double ?? fallback
        case .staticPadQuality: return defaults.object(forKey: Key.staticPadQuality) as? Double ?? fallback
        case .quality: return defaults.object(forKey: Key.quality) as? Double ?? fallback
        case .contentScale: return defaults.object(forKey: Key.contentScale) as? Double ?? fallback
        default: return fallback
        }
    }

    private static func int(for field: Field, fallback: Int) -> Int {
        switch field {
        case .frameRate: return defaults.object(forKey: Key.frameRate) as? Int ?? fallback
        case .bufferDepth: return defaults.object(forKey: Key.bufferDepth) as? Int ?? fallback
        case .staticPadMinSaving: return defaults.object(forKey: Key.staticPadMinSaving) as? Int ?? fallback
        case .connectTimeout: return defaults.object(forKey: Key.connectTimeout) as? Int ?? fallback
        default: return fallback
        }
    }

    private static func clamp(_ value: Double, _ low: Double, _ high: Double) -> Double {
        min(max(value, low), high)
    }
}




