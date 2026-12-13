// SPDX-License-Identifier: AGPL-3.0-only
//
// Feeds the EasyConn link from CarPlay's own H.264.
//
// The dashboard demands a fixed canvas (a CFMOTO 150SCF asks for 1024x515, rounded to 1024x512) while
// CarPlay delivers whatever picture size it negotiated. So every access unit is decoded, letterboxed
// into the canvas and re-encoded — the same shape as ZeehoOutput, except frames are served on demand
// (the dash pulls with REQ_RV_DATA_NEXT) instead of on a fixed timer.

import AVFoundation
import Accelerate


import CoreImage
import Foundation
import UIKit
import VideoToolbox

struct CfMotoLiveStats {
    /// Size of the picture CarPlay produced.
    var carPlaySize = "—"
    /// Size of the canvas the dash negotiated, which is what we encode into.
    var canvasSize = "—"
    /// "1:1" when no rescaling happens, otherwise the factor applied before encoding.
    var scaleText = "—"
    /// Frames handed to the dash over the last two seconds, divided by two.
    var servedFPS: Double = 0
    /// Pictures CarPlay delivered over the last two seconds, divided by two. Compare with
    /// servedFPS: a gap means the dash is pulling faster than CarPlay produces, and the difference
    /// is answered from the cache.
    var sourceFPS: Double = 0
    /// Mbit/s CarPlay itself produced over the last two seconds.
    var sourceMbps: Double = 0
    /// Mbit/s actually put on the wire over the last two seconds.
    var bitrateMbps: Double = 0
    /// Share of served frames that were re-sent from the cache.
    var paddedRatio: Double = 0
    /// Share of served frames that were keyframes.
    var keyframeRatio: Double = 0
    var averageFrameKB: Double = 0
    var counters = ""
    /// Latest static-pad outcome, shown under the bitrate when the pad is enabled.
    var staticPadNote = ""
    /// Times the current pad has been sent since it was generated; 0 means no pad in use.
    var padReuses = 0
    /// False until a picture has actually been served, which is what separates "CarPlay has
    /// nothing new to show" from "CarPlay never started".
    var hasPicture = false

    /// "1024×512 · 19.8 fps · 1:1" - the one line both readouts show.
    var summary: String {
        String(format: "%@ · %.1f fps · 缩放 %@", canvasSize, servedFPS, scaleText)
    }
}

final class CfMotoVideoSource: XIAOMAVideoFrameSource, @unchecked Sendable {
    private let work = DispatchQueue(label: "CarWithin.cfmoto.codec", qos: .userInitiated)
    private let lock = NSLock()
    // 工作色彩空间设为 BT.709（非线性显示空间）：CarPlay 画面是 BT.709，叠加图标合成时
    // 若用默认的 linear sRGB 工作空间，画布会被 BT.709→linear→BT.709 往返一次（gamma 偏差导致
    // 画面变白/变暗）。直接用 BT.709 做工作空间，画布零转换，图标由 Core Image 自动转进来。
    private let context = CIContext(options: [
        .useSoftwareRenderer: true,
        .cacheIntermediates: false,
        .workingColorSpace: CGColorSpace(name: CGColorSpace.itur_709)!
    ])

    private var parameters = VideoParameterSets(codec: .h264)
    private var decoder: EasyConnH264Decoder?
    /// One box per decoder: the decoder's output closure captures it for its whole lifetime, so a
    /// per-call box would receive every picture after the first into a box nobody reads.
    private var decodeBox = DecodeBox()
    /// Latest decoded picture. CarPlay drops to 1-2 fps on a static screen while the pull path
    /// keeps serving at the configured rate, so idle pulls re-encode this picture instead of
    /// returning nothing.
    private var latestImage: CVPixelBuffer?
    /// The last picture already letterboxed to the canvas. Scaling runs on the CPU (CIContext with
    /// the software renderer), which cost ~100 ms per pull when idle repeats re-scaled the same
    /// picture; do it once per new picture instead.
    private var fittedBuffer: CVPixelBuffer?
    /// BSD 盲区雷达叠加图（透明底），在 letterbox 缩放后画进画布。nil 表示不叠加。
    private var overlay: CGImage?
    /// 车把按键映射动作的叠加提示（透明底），画在画面右边垂直居中。nil 表示不叠加。
    private var toastOverlay: CGImage?
    /// Last keyframe access unit, resent when a pull finds nothing new: no encoding, and a dash
    /// that lost its reference frames can always resume on it.
    private var lastKeyframeAU: Data?
    /// A new picture arrived that has not been encoded yet. Encoding the same picture twice can
    /// yield byte-identical P-frames, which §15.2 forbids (re-applying one corrupts the picture),
    /// so an unchanged picture is answered with the cached IDR instead.
    private var pictureDirty = true
    /// Whether the last access unit handed to the dash was a keyframe. Only a keyframe may be sent
    /// again, so this decides whether an unchanged picture can be answered from the cache.
    private var lastServedWasKeyframe = false
    /// Last time CarPlay handed us a picture. A long silence means the black frames the dash is
    /// seeing come from CarPlay, not from the EasyConn output, and the log should say so.
    /// Seeded at construction so the readout never subtracts distantPast - it printed
    /// 63931217258 seconds before the first session had prepared a canvas.
    private var lastInboundAt = Date()

    /// Synthetic colour-bar source: validates the whole EasyConn path (canvas, encoder, framing,
    /// pulls, repeats) without waiting for CarPlay, on the bench or on the bike.
    var testPattern = false
    private var patternTask: Task<Void, Never>?
    /// VideoToolbox encodes are serialized: the work queue and the pull path both encode.
    private let encodeLock = NSLock()
    /// 编码结果信号量：VideoToolbox 回调线程 signal，encode() 等待侧 wait，替代忙等轮询。
    private let encodeSemaphore = DispatchSemaphore(value: 0)
    private var encoder: EasyConnH264Encoder?
    private var canvas: XIAOMAVideoCanvas?
    private var encoderSettings = XIAOMAEncoderParameters()

    /// Encoder hint: the next encode should be forced to an IDR.
    private var waitingForIDR = true
    /// Decoder gate, kept separate on purpose. Padding a pull re-encodes the current picture as an
    /// IDR every few milliseconds, and clearing one shared flag there would tell a *dead decoder*
    /// that it no longer needs a keyframe - the exact state (decoder nil, flag false) that froze the
    /// dash before.
    private var decoderNeedsKeyframe = true
    /// When the decoder started waiting for a keyframe. A long wait means the link died while the
    /// app was in the background, and repeating the last picture would freeze the dash for good.
    private var decoderWaitingSince = Date.distantPast
    /// 等关键帧期间周期性打日志的时间点，避免每帧都刷屏。
    private var lastWaitLogAt = Date.distantPast
    /// How long a pull may keep being answered from the cached picture before CarPlay is asked for
    /// a keyframe. Configured by CfMotoTuning.idrWaitSeconds.
    private var idrGiveUpAfter: TimeInterval = 2.0
    private var sequence: UInt64 = 0
    private var lastCodecFailure = -Double.infinity
    private var lastKeyframe = -Double.infinity
    /// Result of the in-flight encode, written by the VideoToolbox callback under `lock`.
    private var encodedResult: Result<EasyConnEncodedFrame, Error>?
    private var pending = 0
    private var stopped = false

    /// Asks CarPlay for a fresh keyframe (the dash just resynchronised its decoder).
    var onKeyframeRequest: (() -> Void)?
    /// When the last keyframe request went out, so a struggling decoder cannot spam the channel.
    private var lastKeyframeRequestAt = Date.distantPast
    /// 诊断日志：上次打印「关键帧请求被抑制」的时间，避免黑屏时每 1 秒刷一条。
    private var lastSuppressionLogAt = Date.distantPast
    /// Set while the app is backgrounded. Only used to decide that the encoder must be rebuilt: the
    /// keyframe gate looks at whether frames are arriving, because CarPlay keeps sending while
    /// backgrounded whenever something is actually playing or changing on screen.
    /// True while the app is backgrounded. CarPlay suspends its video there, so a keyframe request
    /// cannot be answered - each one is an encrypted write on the event channel, and a failed write
    /// closes that channel. Better not to ask at all.
    private var isBackgrounded = false
    var log: ((String) -> Void)?

    /// Counters for the status card: where a pull stalls is what the rider needs to see.
    private var inbound = 0        // access units arriving from CarPlay
    private var decodedCount = 0   // decoded to a picture
    private var encodedCount = 0   // re-encoded into an access unit
    private var pulls = 0          // REQ_RV_DATA_NEXT (114) served or timed out
    private var servedCount = 0    // frames actually handed to the link
    private var nonH264 = 0        // access units dropped because CarPlay sent H.265
    private var paramSets = 0      // SPS/PPS absorbed from the stream
    // Why decode() returned nothing, counted per reason: this is what pinpoints a stuck gate.
    private var dropWaitingIDR = 0
    private var dropCooldown = 0
    private var dropNoDecoder = 0
    private var dropNoPicture = 0
    /// AUs that carried only SPS/PPS. CarPlay splits them off about 40% of the time; skipping them is
    /// correct (the decoder is configured from `parameters`), so they must not look like lost frames.
    private var parameterSetOnly = 0
    private var dropNoCallback = 0
    private var decodeErrors = 0
    /// Idle pulls answered by re-encoding the last picture.
    private var repeatedCount = 0
    /// Rolling window of (when, how many bytes) for the live rate readout. Bytes are kept because
    /// the bitrate shown on screen has to be what is actually being sent now, not since the session
    /// started, which is what the cumulative counters would give.
    private var servedWindow: [(at: TimeInterval, bytes: Int)] = []
    /// Arrival times of pictures from CarPlay, for the source-side readout.
    private var sourceWindow: [(at: TimeInterval, bytes: Int)] = []

    /// A second encoder that compresses the still picture at a low bitrate, used to answer idle
    /// pulls when that is enabled. Separate from the main encoder so its rate control is never
    /// disturbed: the main one keeps producing full-quality frames the moment anything moves.
    private var padEncoder: EasyConnH264Encoder?
    private var padCanvasKey = ""
    private var padEncodedResult: Result<EasyConnEncodedFrame, Error>?
    /// Serialises pad encodes. The pad path is on the pull thread and must not block the main
    /// encode lock, which the work queue needs.
    private let padLock = NSLock()
    /// 静止补帧编码结果信号量：回调 signal，等待侧 wait，替代忙等轮询。
    private let padSemaphore = DispatchSemaphore(value: 0)
    /// The pad access unit, valid only while the picture has not changed since it was made.
    private var padKeyframeAU: Data?
    private var padGeneration = -1
    /// The picture generation whose pad came out no smaller than the normal keyframe. Remembered so
    /// a rejected pad is not re-attempted on every pull for the same picture.
    private var padRejectedGeneration = -1
    /// When the last fresh picture arrived. The pad only makes sense once the picture has really
    /// stopped: between two frames of live video there is a 40 ms gap, and treating that as "static"
    /// cost one wasted pad encode per picture and filled the log with rejections.
    private var lastPictureUptime: TimeInterval = 0
    /// Last time the rejection was explained, so a screen that keeps changing says it once.
    private var lastPadRejectLog: TimeInterval = 0

    /// How long the picture must have been unchanged before a pad is worth making.
    /// Seconds the picture must be unchanged before the static pad applies (CfMotoTuning).
    private var staticIdleSeconds: TimeInterval = 0.35
    /// Bumped for every freshly decoded picture, so a cached pad can be checked for staleness.
    private var pictureGeneration = 0
    private var padCount = 0
    /// Cached copy of CfMotoTuning.staticPadEnabled: the pull path runs many times a second and a
    /// UserDefaults read per pull is not free. Refreshed whenever the tuning is applied.
    private var staticPadOn = false
    /// Cached copy of CfMotoTuning.staticPFrame: 静止时发 skip P 帧（对标春风 6.2）还是补帧 IDR。
    private var staticPFrameOn = false
    // 硬件解码暂时禁用（写死软解），decoderHardware 先注释掉。
    // private var decoderHardware = false
    /// Latest static-pad outcome, for the line under the bitrate readout.
    private var lastPadNote = ""
    /// How many times the current pad has been served since it was generated.
    private var padReuses = 0
    /// Cached copies of the pull-path tuning values, read once when the tuning is applied instead
    /// of on every pull.
    private var bufferDepth = 6
    /// Every frame is a keyframe: no repeat can reference a picture the dash lost, and no pull
    /// ever waits for a keyframe. Costs roughly double the bitrate.
    private var allIntraOn = false
    /// Minimum time between two served frames, from the configured frame rate.
    ///
    /// The dash keeps no cadence of its own, so without this the serve rate is whatever our reply
    /// latency allows (measured 51-116 pulls/s on a real 150SCF).
    private var serveInterval: TimeInterval = 0.05
    /// Uptime of the last frame handed to the dash; the pacing above measures from here.
    private var lastServeAt: TimeInterval = 0

    /// One line per session describing the stream CarPlay actually produces. It is the first thing
    /// to look at when the picture is wrong: profile, level and reorder depth decide whether a
    /// stream can be handed anywhere else untouched.
    private var loggedCarPlaySPS = false
    /// Cumulative bytes and keyframes handed to the dash, for the average frame size and IDR share.
    private var servedBytes = 0
    private var servedKeyframes = 0
    /// Size of the picture CarPlay actually produced, and of the canvas we encode into: the pair
    /// that decides whether `fitted()` scales (blurring the dash text) or passes the picture through.
    private var sourceWidth = 0
    private var sourceHeight = 0
    /// `parameters` is mutated on the work queue; this flag is the lock-protected view of it.
    private var parametersReady = false
    /// Throttles per-frame diagnostics so a stalled pipeline says why once, not 30 times a second.
    private var lastDiagnostic = -Double.infinity

    /// Logs at most once every two seconds.
    private func diagnose(_ message: @autoclosure () -> String) {
        let now = ProcessInfo.processInfo.systemUptime
        guard now - lastDiagnostic >= 2 else { return }
        lastDiagnostic = now
        log?("CFMOTO \(message())")
    }

    /// Seconds since CarPlay last produced a picture (large values mean CarPlay itself is silent).
    var inboundIdle: TimeInterval {
        lock.lock(); defer { lock.unlock() }
        // lastInboundAt is reset when a session prepares, so this is "seconds this session has
        // gone without a picture" - not a subtraction from distantPast, which printed 63931202261.
        return Date().timeIntervalSince(lastInboundAt)
    }

    var counters: String {
        lock.lock(); defer { lock.unlock() }
        return countersLocked()
    }

    /// Same string, for callers that already hold the lock.
    private func countersLocked() -> String {
        let format = nonH264 > 0
            ? "CarPlay 发的是 H.265（车机只认 H.264，已丢弃 \(nonH264) 帧）"
            : (parametersReady ? "画面格式：H.264 已就绪" : "画面格式：还在等 CarPlay 的参数")
        // Plain words on purpose: this line is read at the bike, where "拉帧" and "重发" mean nothing.
        var parts = [
            // CarPlay sends SPS/PPS as their own access unit about 40% of the time; those never
            // become a picture, and leaving them out made the counts look like lost frames
            // (1753 in, 946 decoded) when the difference was entirely parameter sets.
            "CarPlay 送来 \(inbound) 帧（其中 \(parameterSetOnly) 帧只是参数包）",
            format,
            "解出画面 \(decodedCount) 帧",
            "重新压缩 \(encodedCount) 帧",
            "车机索要 \(pulls) 次",
            "成功交付 \(servedCount) 帧",
            (padCount > 0 ? "其中重复上一帧 \(repeatedCount) 次（轻量包生成 \(padCount) 个）" : "其中重复上一帧 \(repeatedCount) 次"),
        ]
        var problems: [String] = []
        if dropWaitingIDR > 0 { problems.append("等关键帧丢了 \(dropWaitingIDR)") }
        if dropCooldown > 0 { problems.append("重建太频繁跳过 \(dropCooldown)") }
        if dropNoDecoder > 0 { problems.append("没有解码器 \(dropNoDecoder)") }
        if dropNoPicture > 0 { problems.append("空画面 \(dropNoPicture)") }
        if dropNoCallback > 0 { problems.append("解码器没回应 \(dropNoCallback)") }
        if decodeErrors > 0 { problems.append("解码出错 \(decodeErrors)") }
        if !problems.isEmpty { parts.append("异常：" + problems.joined(separator: "、")) }
        return parts.joined(separator: " · ")
    }

    /// Applies the manual overrides from the EasyConn page on top of the profile's suggestion.
    /// A dash profile proposes values tuned for a self-drawn dashboard; a mirrored CarPlay map has
    /// more detail, so the bitrate is worth raising when the link can carry it.
    static func tuned(_ parameters: XIAOMAEncoderParameters) -> XIAOMAEncoderParameters {
        var tuned = parameters
        tuned.bitrate = CfMotoTuning.bitrate
        tuned.frameRate = CfMotoTuning.frameRate
        tuned.keyframeIntervalSeconds = CfMotoTuning.keyframeSeconds
        tuned.forceBaseline = (CfMotoTuning.encodeProfile == .baseline)
        return tuned
    }

    /// Rebuilds the encoder after a settings change, so a new bitrate or profile applies to the
    /// running session instead of waiting for the next one. The next frame is forced to an IDR,
    /// which is what a rebuilt encoder needs anyway.
    func reloadTuning() {
        lock.lock()
        let old = encoder
        encoder = nil
        waitingForIDR = true
        encoderSettings = CfMotoVideoSource.tuned(encoderSettings)
        let stalePadForTuning = padEncoder
        staticPadOn = CfMotoTuning.staticPadEnabled
        staticPFrameOn = CfMotoTuning.staticPFrame
        // decoderHardware = CfMotoTuning.hardwareDecode
        bufferDepth = CfMotoTuning.bufferDepth
        idrGiveUpAfter = CfMotoTuning.idrWaitSeconds
        staticIdleSeconds = CfMotoTuning.staticIdleSeconds
        serveInterval = 1.0 / Double(max(1, CfMotoTuning.frameRate))
        allIntraOn = CfMotoTuning.allIntra
        padEncoder = nil; padCanvasKey = ""; padKeyframeAU = nil; padGeneration = -1
        lock.unlock()
        old?.invalidate()
        stalePadForTuning?.invalidate()
        log?("CFMOTO 画面参数已应用：\(CfMotoTuning.fullSummary)（编码器已重建）")
    }

    /// 设置 BSD 盲区雷达叠加图（透明底 CGImage，nil 清除）。下一次画面 letterbox 时画进去。
    /// 只更新字段，把 CPU 软渲染（fitted 的叠加合成）放到 work 队列异步做，避免阻塞调用线程。
    func setOverlay(_ image: CGImage?) {
        lock.lock()
        overlay = image
        lock.unlock()
        recomposeOnWorkQueue()
    }

    /// 设置车把按键动作提示（透明底 CGImage，nil 清除）。下次画面 letterbox 时画进画面右侧。
    /// 同样只更新字段，合成放到 work 队列异步执行。
    func setToastOverlay(_ image: CGImage?) {
        lock.lock()
        toastOverlay = image
        lock.unlock()
        recomposeOnWorkQueue()
    }

    /// 在 work 队列上串行地用当前画面重新合成，供 setOverlay/setToastOverlay 异步刷新。
    /// 与 process() 共用同一条串行队列，不会和正常的解码/letterbox 并发。
    private func recomposeOnWorkQueue() {
        work.async { [weak self] in
            guard let self else { return }
            lock.lock()
            let latest = latestImage
            let currentCanvas = canvas
            lock.unlock()
            guard let latest, let currentCanvas else {
                lock.lock()
                fittedBuffer = nil
                lock.unlock()
                return
            }
            if let rebuilt = try? fitted(latest, width: currentCanvas.width, height: currentCanvas.height) {
                lock.lock()
                fittedBuffer = rebuilt
                pictureDirty = true
                lock.unlock()
            }
        }
    }

    // MARK: - XIAOMAVideoFrameSource

    func prepare(canvas: XIAOMAVideoCanvas, parameters: XIAOMAEncoderParameters) {
        lock.lock()
        let previous = self.canvas
        self.canvas = canvas
        self.encoderSettings = CfMotoVideoSource.tuned(parameters)
        self.staticPadOn = CfMotoTuning.staticPadEnabled
        self.staticPFrameOn = CfMotoTuning.staticPFrame
        self.bufferDepth = CfMotoTuning.bufferDepth
        self.idrGiveUpAfter = CfMotoTuning.idrWaitSeconds
        self.staticIdleSeconds = CfMotoTuning.staticIdleSeconds
        self.serveInterval = 1.0 / Double(max(1, CfMotoTuning.frameRate))
        self.allIntraOn = CfMotoTuning.allIntra
        let sizeChanged = previous == nil || previous!.width != canvas.width || previous!.height != canvas.height
        var retired: EasyConnH264Encoder?
        if sizeChanged {
            retired = encoder
            encoder = nil
            waitingForIDR = true
            decoderNeedsKeyframe = true
            decoderWaitingSince = Date()
        }
        lock.unlock()
        // Outside the lock: invalidate waits for the encoder's in-flight frame, and the callback that
        // completes it needs this same lock.
        retired?.invalidate()

        // Report the settings actually applied, not the profile default: the EasyConn page can
        // override the bitrate, and printing the raw value made a 6 Mbit/s session read as 2.5.
        let effective = encoderSettings
        log?("CFMOTO canvas \(canvas.width)x\(canvas.height)（车机请求 \(canvas.requestedWidth)x\(canvas.requestedHeight)）" +
             String(format: " · 实际编码 %.1f Mbps @ %d fps · 关键帧 %.1f 秒 · %@",
                    Double(effective.bitrate) / 1_000_000, effective.frameRate,
                    effective.keyframeIntervalSeconds,
                    CfMotoTuning.encodeProfile.title))
        if sizeChanged {
            // A keyframe of the previous canvas must never answer a pull for this one: a cached
            // access unit from the old size would decode as garbage on the dash.
            lock.lock(); fittedBuffer = nil; lastKeyframeAU = nil; lock.unlock()
            lock.lock()
            let stalePad = padEncoder
            padEncoder = nil; padCanvasKey = ""; padKeyframeAU = nil; padGeneration = -1
            lock.unlock()
            stalePad?.invalidate()
        }
        // Seed a black picture so the very first pull has an answer. Without it the dash's first
        // 114 finds nothing, waits out its 9 s timeout and drops the link - twice in a row after a
        // restart, which is what made "start CarPlay" appear to hang on 正在连接 until the simulator
        // was restarted too. CarPlay replaces this the moment it produces a frame.
        lock.lock(); lastInboundAt = Date(); lock.unlock()
        if lock.withLock({ fittedBuffer == nil }) {
            if let hint = hintFrame(width: canvas.width, height: canvas.height) {
                lock.lock(); fittedBuffer = hint; lock.unlock()
            }
        }
        startPatternIfNeeded()
    }

    /// A cheap access unit for an idle pull: the still picture re-compressed at a low bitrate.
    ///
    /// A static screen means no fresh picture, and the link still wants an answer twenty times a
    /// second, so the full-quality keyframe goes out twenty times - 63 KB each at 6 Mbit/s, about
    /// 10 Mbit/s for a screen that is not moving. Compressing that same still at a quarter of the
    /// bitrate makes the repeat roughly six times cheaper. The picture softens, which is why the
    /// rider turns this on deliberately.
    ///
    /// Returns nil when a pad cannot be produced, so the caller falls back to the full-quality
    /// cached keyframe.
    private func staticPadAccessUnit(_ image: CVPixelBuffer, canvas: XIAOMAVideoCanvas) -> Data? {
        let generation = lock.withLock { pictureGeneration }
        if lock.withLock({ padGeneration == generation }), let cached = lock.withLock({ padKeyframeAU }) {
            return cached
        }
        padLock.lock()
        defer { padLock.unlock() }
        // Another pull may have produced it while this one waited; a rejected pad is remembered
        // so the same picture is not re-encoded on every idle pull.
        if lock.withLock({ padGeneration == generation }), let cached = lock.withLock({ padKeyframeAU }) {
            return cached
        }
        if lock.withLock({ padRejectedGeneration == generation }) { return nil }
        let key = "\(canvas.width)x\(canvas.height)"
        lock.lock()
        var retiredPad: EasyConnH264Encoder?
        if padEncoder == nil || padCanvasKey != key {
            // Take it out of the field under the lock, invalidate it after releasing: its callback
            // stores the result under this same lock, so invalidating while holding it would hang
            // exactly the way the main encoder used to.
            retiredPad = padEncoder
            padEncoder = nil
            do {
                padEncoder = try EasyConnH264Encoder(
                    width: canvas.width, height: canvas.height,
                    fps: encoderSettings.frameRate, bitrate: CfMotoTuning.staticPadBitrate,
                    profileLevel: CfMotoTuning.encodeProfile.encoderLevel,
                    // Bias quantisation directly: a lone keyframe after idle would otherwise ignore
                    // the bitrate target entirely.
                    quality: CfMotoTuning.staticPadQuality,
                    keyframeSeconds: encoderSettings.keyframeIntervalSeconds
                ) { [weak self] outcome in
                    guard let self else { return }
                    self.lock.lock(); self.padEncodedResult = outcome; self.lock.unlock()
                    self.padSemaphore.signal()
                }
                padCanvasKey = key
            } catch {
                padEncoder = nil
                lock.unlock()
                retiredPad?.invalidate()
                log?("静止补帧：低码率编码器建不起来，改用正常关键帧（\(error.localizedDescription)）")
                return nil
            }
        }
        padEncodedResult = nil
        let encoder = padEncoder
        lock.unlock()
        retiredPad?.invalidate()
        guard let encoder else { return nil }
        do {
            // 编码前清掉上一帧遗留的信号与结果，避免旧信号/旧结果串到本次。
            while padSemaphore.wait(timeout: .now()) == .success {}
            lock.lock(); padEncodedResult = nil; lock.unlock()
            try encoder.encode(image,
                               presentationTime: CMTime(seconds: ProcessInfo.processInfo.systemUptime,
                                                        preferredTimescale: 1_000_000),
                               forceKeyframe: true)
            encoder.complete()
            var outcome = lock.withLock { padEncodedResult }
            if outcome == nil {
                if padSemaphore.wait(timeout: DispatchTime.now() + 0.25) == .success {
                    outcome = lock.withLock { padEncodedResult }
                }
            }
            lock.lock(); padEncodedResult = nil; lock.unlock()
            guard let frame = try outcome?.get() else { return nil }
            lock.lock()
            let padSize = frame.data.count
            let fullSize = lastKeyframeAU?.count ?? 0
            // A pad that is not clearly smaller is not worth a second encode: reuse the normal
            // keyframe instead, and do not try again for this picture. "Clearly smaller" is the
            // user-tunable minimum saving, because a simple screen's normal keyframe is already
            // small and a too-strict gate just encodes the normal frame again after the pad.
            let minSaving = CfMotoTuning.staticPadMinSavingPct
            let useful = fullSize == 0 || padSize * 100 <= fullSize * (100 - minSaving)
            lastPadNote = useful
                ? "轻量包 \(padSize / 1024) KB（正常关键帧 \(fullSize / 1024) KB）"
                : "轻量包 \(padSize / 1024) KB 未省 \(minSaving)%（正常 \(fullSize / 1024) KB）"
            padKeyframeAU = useful ? frame.data : nil
            padGeneration = generation
            if !useful { padRejectedGeneration = generation }
            padReuses = 0
            padCount += 1
            lock.unlock()
            guard useful else {
                // Reported once per picture; the caller then reuses the normal keyframe.
                let now = ProcessInfo.processInfo.systemUptime
                if now - lastPadRejectLog >= 10 {
                    lastPadRejectLog = now
                    log?("静止补帧：轻量包 \(padSize / 1024) KB 未比正常关键帧 \(fullSize / 1024) KB 小 \(minSaving)%，改用正常帧（每 10 秒最多提示一次）")
                }
                return nil
            }
            log?("静止补帧：轻量包 \(padSize / 1024) KB" +
                 (fullSize > 0 ? "（正常关键帧 \(fullSize / 1024) KB）" : "") +
                 String(format: " · 补帧码率 %.1f Mbps", CfMotoTuning.staticPadMbps))
            return frame.data
        } catch {
            lock.lock()
            let brokenPad = padEncoder
            padEncoder = nil
            padCanvasKey = ""
            padGeneration = -1
            lock.unlock()
            brokenPad?.invalidate()
            log?("静止补帧失败，改用正常关键帧：\(error.localizedDescription)")
            return nil
        }
    }

    /// Appends one arrival to the source-side window. Call with the lock held.
    private func noteSourceLocked(bytes: Int) {
        let now = ProcessInfo.processInfo.systemUptime
        sourceWindow.append((now, bytes))
        while let first = sourceWindow.first, now - first.at > 3 { sourceWindow.removeFirst() }
    }

    /// Reports CarPlay's own stream parameters once per session.
    private func logCarPlayStreamOnce(_ data: Data) {
        guard !loggedCarPlaySPS, let info = XIAOMAH264SPS.parse(accessUnit: data) else { return }
        loggedCarPlaySPS = true
        var text = "CarPlay 原始流：\(info.summary)"
        if info.levelIdc > 41 { text += " ← level 偏高，老车机解码器可能不接受" }
        if let reorder = info.maxNumReorderFrames, reorder > 0 { text += " ← 含 B 帧重排" }
        log?(text)
    }

    /// Asks CarPlay for a keyframe whenever the decoder needs one, at most once a second.
    /// 对标春风 6.2：直发不拦。静止掉帧（CarPlay 20 秒才吐 1 帧）不代表通道断了，
    /// 拦掉请求反而让解码器永远等不到关键帧、画面卡死。保留 1 秒限流即可。
    private func requestKeyframeIfUseful(force: Bool = false) {
        let now = Date()
        lock.lock()
        let tooSoon = !force && now.timeIntervalSince(lastKeyframeRequestAt) < 1
        let send = !tooSoon
        if send { lastKeyframeRequestAt = now }
        let gap = now.timeIntervalSince(lastInboundAt)
        let sinceRequest = now.timeIntervalSince(lastKeyframeRequestAt)
        let sinceSuppress = now.timeIntervalSince(lastSuppressionLogAt)
        let logSuppress = !send && sinceSuppress >= 5
        if logSuppress { lastSuppressionLogAt = now }
        lock.unlock()
        if send {
            log?("🅲 引擎发起关键帧请求\(force ? "（强制）" : "")：距上次收帧 \(String(format: "%.1f", gap)) 秒")
        } else if logSuppress {
            log?("🅲 关键帧请求被抑制：距上次请求 \(String(format: "%.1f", sinceRequest)) 秒（tooSoon）")
        }
        guard send else { return }
        onKeyframeRequest?()
    }

    /// Called when the app leaves or returns to the foreground.
    ///
    /// Backgrounding revokes the hardware encoder: the session handle stays non-nil but
    /// VTCompressionSessionEncodeFrame then fails with -12903 (kVTInvalidSessionErr). Dropping it
    /// here turns that failed encode into a clean rebuild on the next pull, which also falls back to
    /// the software encoder when the hardware one refuses to come back.
    func setBackgrounded(_ value: Bool) {
        lock.lock()
        let changed = isBackgrounded != value
        isBackgrounded = value
        let retired = value ? encoder : nil
        let retiredPad = value ? padEncoder : nil
        // 进后台也主动释放解码器：软解 VT 会话在后台同样会被系统作废（-12903），
        // 主动释放比被动挨打可控，回前台 resynchronize 再重建、立即请求 IDR。
        let retiredDecoder = value ? decoder : nil
        if value {
            encoder = nil; waitingForIDR = true
            padEncoder = nil; padCanvasKey = ""; padKeyframeAU = nil; padGeneration = -1
            decoder = nil; decodeBox = DecodeBox(); decoderNeedsKeyframe = true; decoderWaitingSince = Date()
        }
        lock.unlock()
        guard changed else { return }
        retired?.invalidate()
        retiredPad?.invalidate()
        retiredDecoder?.invalidate()
        if value {
            log?("App 进入后台：已释放编码器 + 解码器，下次需要时自动重建")
        } else {
            log?("🅱 App 回到前台：编码器/解码器将按需重建")
        }
    }

    /// Hard reset, the equivalent of the reference client's `restartStream()`: drop the decoder,
    /// mark that the next frame must be a keyframe, and ask CarPlay for one.
    ///
    /// Used when the app comes back from the background, where the decompression session is the part
    /// that does not survive. Dropping it is what makes the rebuild deterministic; keeping a decoder
    /// that has silently stopped delivering is what froze the dash (decoder nil while waitingForIDR
    /// stayed false, so nothing ever rebuilt it).
    func resynchronize() {
        lock.lock()
        let retired = decoder
        decoder = nil
        decodeBox = DecodeBox()
        waitingForIDR = true
        decoderNeedsKeyframe = true
        decoderWaitingSince = Date()
        // decoderHardware = CfMotoTuning.hardwareDecode
        lock.unlock()
        // Outside the lock: invalidate waits for the decoder to drain, and the frame callbacks it
        // waits on take this lock.
        retired?.invalidate()
        log?("🅲 resynchronize：解码器已释放，准备立即请求关键帧")
        requestKeyframeIfUseful(force: true)
    }

    /// Serves one pull, paced to the configured frame rate.
    ///
    /// The dash has no cadence of its own: it sends the next REQ_RV_DATA_NEXT the moment a frame
    /// arrives, so our reply latency *is* its frame rate. Measured on a real 150SCF - 92-116 pulls
    /// per second when a P-frame reply took ~10 ms, 51-87 when an all-intra one took ~18 ms - and
    /// nothing throttled it. That was the root of three separate complaints:
    ///
    /// - the picture was soft, because 3 Mbit/s spread over 100 fps is 3.7 KB per frame, 0.06
    ///   bit/pixel, and no encoder can render text at that rate;
    /// - stripes flickered in, because VideoToolbox has to drop or crush frames to stay inside its
    ///   byte limit, and a dropped frame breaks the reference chain the dash is still decoding;
    /// - the wire carried 13-26 Mbit/s for a 1024x512 picture while the readout said 70 fps, which
    ///   is more frames than the panel can show and more than the link needs to carry.
    ///
    /// Pacing fixes all three at once: every frame gets the bit budget the setting promised, the
    /// encoder is never squeezed, and the dash still receives every picture it can actually show.
    func nextFrame(timeout: TimeInterval) async -> XIAOMAEncodedFrame? {
        let frame = await serveFrame(timeout: timeout)
        lock.lock()
        let interval = serveInterval
        let last = lastServeAt
        lock.unlock()
        // Pace even an empty answer: a dash that gets nothing retries immediately, which would
        // spin the link at full speed through the first moments of a session.
        if interval > 0, last > 0 {
            let wait = interval - (ProcessInfo.processInfo.systemUptime - last)
            if wait > 0 { try? await Task.sleep(nanoseconds: UInt64(wait * 1_000_000_000)) }
        }
        lock.lock()
        lastServeAt = ProcessInfo.processInfo.systemUptime
        lock.unlock()
        return frame
    }

    /// One pull answered from the picture in hand. `nextFrame` paces the result.
    private func serveFrame(timeout: TimeInterval) async -> XIAOMAEncodedFrame? {
        lock.lock()
        pulls += 1
        let prepared = fittedBuffer
        let canvas = self.canvas
        let waiting = decoderNeedsKeyframe
        let since = decoderWaitingSince
        lock.unlock()

        // One pull, one encode of the picture in hand: the dash is lock-step, so a queue in between
        // only adds staleness and overflow. Nothing to encode yet means CarPlay has not produced a
        // picture at all, which only happens in the first moments of a session.
        lock.lock()
        let dirty = pictureDirty
        let cacheIsCurrent = lastServedWasKeyframe
        let cachedKeyframe = lastKeyframeAU
        let pictureIdle = ProcessInfo.processInfo.systemUptime - lastPictureUptime
        lock.unlock()
        // 静止发 P 帧（对标春风 6.2 的 GOP 推流）：静止时持续编 skip P 帧，车机保持上一个
        // 全质量 IDR 的画面，所以又清晰又省码率。需要车机解码器支持 P 帧；花屏/卡住就关掉
        // 回退到下面的补帧/缓存 IDR。
        if !dirty, staticPFrameOn, let prepared, let canvas {
            if let frame = encode(prepared, canvas: canvas, force: false) {
                lock.lock()
                servedCount += 1
                encodedCount += 1
                pictureDirty = false
                lastServedWasKeyframe = frame.isKeyframe
                noteServed(frame.data.count, keyframe: frame.isKeyframe)
                sequence &+= 1
                let seq = sequence
                lock.unlock()
                return XIAOMAEncodedFrame(accessUnit: frame.data, isKeyframe: frame.isKeyframe,
                                    presentationTime: ProcessInfo.processInfo.systemUptime, sequence: seq)
            }
            // encode 失败（丢帧/编码器重建中）则落到补帧/缓存分支兜底。
        }
        // Only reuse the cache when the frame already sent *was* a keyframe: then the cache and the
        // current picture agree. If the last frame was a P, the cached IDR is older than the picture
        // in hand, and resending it is how the progress bar walked backwards (52 s, 51 s, 52 s).
        if !dirty, staticPadOn, pictureIdle >= staticIdleSeconds, let prepared, let canvas,
           let pad = staticPadAccessUnit(prepared, canvas: canvas) {
            // The still picture, re-compressed small: same content, a fraction of the bytes.
            lock.lock()
            servedCount += 1; repeatedCount += 1; padReuses += 1
            noteServed(pad.count, keyframe: true)
            sequence &+= 1
            let seq = sequence
            lock.unlock()
            if waiting, Date().timeIntervalSince(since) > idrGiveUpAfter { requestKeyframeIfUseful() }
            return XIAOMAEncodedFrame(accessUnit: pad, isKeyframe: true,
                                presentationTime: ProcessInfo.processInfo.systemUptime, sequence: seq)
        }

        if !dirty, cacheIsCurrent, let keyframe = cachedKeyframe {
            // The picture has not changed since the last encode, so the cached IDR is exactly what
            // the dash should see; re-encoding identical content risks a byte-identical P-frame.
            lock.lock()
            servedCount += 1; repeatedCount += 1
            lastServedWasKeyframe = true
            noteServed(keyframe.count, keyframe: true)
            sequence &+= 1
            let seq = sequence
            lock.unlock()
            if waiting, Date().timeIntervalSince(since) > idrGiveUpAfter { requestKeyframeIfUseful() }
            return XIAOMAEncodedFrame(accessUnit: keyframe, isKeyframe: true,
                                presentationTime: ProcessInfo.processInfo.systemUptime, sequence: seq)
        }
        if let prepared, let canvas {
            if waiting, Date().timeIntervalSince(since) > idrGiveUpAfter {
                // The decoder cannot use the stream; keep the link alive while CarPlay is asked for
                // a keyframe. Answering nothing would park a lock-step dash until its 9 s timeout.
                diagnose("等关键帧 \(Int(Date().timeIntervalSince(since)))s，先用当前画面维持会话")
                requestKeyframeIfUseful()
            }
            if let frame = encode(prepared, canvas: canvas, force: !dirty) {
                lock.lock()
                servedCount += 1
                encodedCount += 1
                pictureDirty = false
                lastServedWasKeyframe = frame.isKeyframe
                noteServed(frame.data.count, keyframe: frame.isKeyframe)
                sequence &+= 1
                let seq = sequence
                lock.unlock()
                return XIAOMAEncodedFrame(accessUnit: frame.data, isKeyframe: frame.isKeyframe,
                                    presentationTime: ProcessInfo.processInfo.systemUptime, sequence: seq)
            }
        }

        // No picture, or the encoder is momentarily unavailable: the cached keyframe is stale, so it
        // is a last resort and the log says so. It beats stalling the link.
        lock.lock()
        let keyframe = lastKeyframeAU
        lock.unlock()
        if let keyframe {
            if prepared != nil { diagnose("编码不可用，暂用旧关键帧补帧") }
            lock.lock()
            servedCount += 1; repeatedCount += 1
            noteServed(keyframe.count, keyframe: true)
            sequence &+= 1
            let seq = sequence
            lock.unlock()
            return XIAOMAEncodedFrame(accessUnit: keyframe, isKeyframe: true,
                                presentationTime: ProcessInfo.processInfo.systemUptime, sequence: seq)
        }

        diagnose("无任何可发画面（CarPlay 尚未产出），本次拉帧回空")
        return nil
    }


    /// Caller holds `lock`. Feeds the rolling window used by the live readout and by diagnostics.
    private func noteServed(_ bytes: Int, keyframe: Bool) {
        let now = ProcessInfo.processInfo.systemUptime
        servedWindow.append((now, bytes))
        servedWindow.removeAll { now - $0.at > 3 }
        servedBytes += bytes
        if keyframe { servedKeyframes += 1 }
    }

    private func nextSequence() -> UInt64 {
        lock.lock(); defer { lock.unlock() }
        sequence &+= 1
        return sequence
    }

    func mediaStopped() {
    }

    func shutdown() {
        patternTask?.cancel(); patternTask = nil
        lock.lock()
        stopped = true
        let oldDecoder = decoder; decoder = nil
        let oldEncoder = encoder; encoder = nil
        let oldPad = padEncoder; padEncoder = nil
        padEncodedResult = nil; padKeyframeAU = nil; padGeneration = -1
        lock.unlock()
        // Invalidate OUTSIDE the lock. VTCompressionSessionInvalidate waits for the in-flight frame,
        // and the callback that finishes it stores the result under this same lock - so invalidating
        // while holding it deadlocks. shutdown() runs on the receiver's serial queue, so that
        // deadlock wedged every later start: no listener, no CarPlay session, nothing in the log.
        oldDecoder?.invalidate()
        oldEncoder?.invalidate()
        oldPad?.invalidate()
    }

    /// Re-arm after `shutdown()`.
    ///
    /// `shutdown()` latches `stopped` so a stale session cannot leak frames into the next one;
    /// a later `start()` therefore has to undo that before `prepare` can encode again.
    /// Upstream 1.0.83 only ever tore the source down for good, so this has no counterpart there.
    func restart() {
        lock.lock()
        stopped = false
        lock.unlock()
    }

    // MARK: - CarPlay input

    /// Called by the receiver for every access unit CarPlay produces. Never blocks the caller.
    func append(_ data: Data, codec: VideoCodec, keyframe: Bool) {
        if testPattern { return }
        guard codec == .h264 else {
            // CarPlay negotiated HEVC: EasyConn carries H.264, so nothing can be sent.
            lock.lock(); nonH264 += 1; lock.unlock()
            return
        }
        let now = Date()
        lock.lock()
        inbound += 1
        let gap = now.timeIntervalSince(lastInboundAt)
        lastInboundAt = now
        let inboundCount = inbound
        lock.unlock()
        if gap > 2 {
            log?("🅰 CarPlay 距上一帧 \(String(format: "%.1f", gap)) 秒才来新帧（累计 \(inboundCount) 帧）")
        }
        logCarPlayStreamOnce(data)
        lock.lock()
        let reject = stopped || pending >= bufferDepth
        if !reject { pending += 1 }
        lock.unlock()
        if reject { requestKeyframeIfUseful() }
        guard !reject else { diagnose("input dropped by backpressure (pending=\(pending))"); return }

        work.async { [weak self] in
            guard let self else { return }
            defer { self.lock.lock(); self.pending -= 1; self.lock.unlock() }
            self.process(data, keyframe: keyframe)
        }
    }

    private func process(_ data: Data, keyframe: Bool) {
        lock.lock(); let alive = !stopped; let canvas = self.canvas; lock.unlock()
        guard alive, let canvas else { return }

        guard let image = decode(data, keyframe: keyframe) else { return }
        lock.lock(); decodedCount += 1; lock.unlock()
        noteSourceSize(CVPixelBufferGetWidth(image), CVPixelBufferGetHeight(image),
                       format: CVPixelBufferGetPixelFormatType(image), canvas: canvas)
        guard let prepared = try? fitted(image, width: canvas.width, height: canvas.height) else {
            diagnose("letterbox failed")
            return
        }
        // Only decode and letterbox here. Encoding happens on the pull, because this link is
        // lock-step: the dash asks for one frame and waits. A free-running encoder pushed 20-24
        // frames/s into a 3-deep queue while the dash consumed 15/s, so the queue overflowed
        // several times a second; XIAOMAFrameQueue's overflow policy flushes and closes its keyframe gate,
        // which left the queue empty and gated essentially always (measured: 100% of pulls were
        // padded, not one queued frame ever served).
        lock.lock()
        fittedBuffer = prepared; pictureDirty = true; pictureGeneration += 1
        lastPictureUptime = ProcessInfo.processInfo.systemUptime
        lock.unlock()
    }


    /// Records the size CarPlay actually produced and reports the scale factor once per change.
    /// A 1:1 match is what makes `fitted()` a pass-through; anything else resamples every frame and
    /// softens the dash text, so it has to be visible in the log.
    private func noteSourceSize(_ width: Int, _ height: Int, format: UInt32, canvas: XIAOMAVideoCanvas) {
        lock.lock()
        let changed = width != sourceWidth || height != sourceHeight
        sourceWidth = width; sourceHeight = height
        lock.unlock()
        guard changed else { return }
        let scaleX = Double(canvas.width) / Double(max(width, 1))
        let scaleY = Double(canvas.height) / Double(max(height, 1))
        let factor = min(scaleX, scaleY)
        let verdict: String
        if abs(scaleX - 1) < 0.01 && abs(scaleY - 1) < 0.01 {
            verdict = "1:1，不缩放"
        } else if factor > 1.01 {
            verdict = String(format: "放大了 %.2f 倍，画面会糊", factor)
        } else if factor < 0.99 {
            verdict = String(format: "缩小到 %.2f 倍，画面会糊", factor)
        } else {
            verdict = "宽高比不同，会留黑边"
        }
        log?("CarPlay 画面 \(width)×\(height)，车机要 \(canvas.width)×\(canvas.height)：\(verdict)\(Self.pixelFormatNote(format))")
    }

    /// 改动⑦ 的验证口：把解码器实际给出的像素格式写进日志。
    /// 420v / 420f 表示「解码 → 编码」已经零色彩转换；BGRA 表示这台设备回退到了改动前的
    /// RGB 往返（那时每帧多 1.06 MB/帧的缓冲和两次色彩转换），可以直接回退代码。
    private static func pixelFormatNote(_ format: UInt32) -> String {
        if format == kCVPixelFormatType_420YpCbCr8BiPlanarVideoRange {
            return " · 解码输出 420v（零色彩转换）"
        }
        if format == kCVPixelFormatType_420YpCbCr8BiPlanarFullRange {
            return " · 解码输出 420f（零色彩转换）"
        }
        if format == kCVPixelFormatType_32BGRA {
            return " · 解码输出 BGRA（RGB 往返仍在，改动⑦ 未生效）"
        }
        return String(format: " · 解码输出 格式 0x%08X", format)
    }

    /// Everything the UI and the periodic diagnostic line need, read under one lock.
    var liveStats: CfMotoLiveStats {
        lock.lock(); defer { lock.unlock() }
        let now = ProcessInfo.processInfo.systemUptime
        let window: TimeInterval = 2.0
        let recent = servedWindow.filter { now - $0.at <= window }
        let fps = Double(recent.count) / window
        // Bits actually put on the wire over the last two seconds, not the session average: the
        // point of showing it is to compare against the configured cap right now.
        let bytesPerSecond = Double(recent.reduce(0) { $0 + $1.bytes }) / window
        let recentSource = sourceWindow.filter { now - $0.at <= window }
        let sourceFPS = Double(recentSource.count) / window
        let sourceMbps = Double(recentSource.reduce(0) { $0 + $1.bytes }) / window * 8 / 1_000_000
        let canvasText = canvas.map { "\($0.width)×\($0.height)" } ?? "—"
        let sourceText = sourceWidth > 0 ? "\(sourceWidth)×\(sourceHeight)" : "—"
        var scaleText = "—"
        if let canvas, sourceWidth > 0, sourceHeight > 0 {
            let sx = Double(canvas.width) / Double(sourceWidth)
            let sy = Double(canvas.height) / Double(sourceHeight)
            if abs(sx - 1) < 0.01 && abs(sy - 1) < 0.01 { scaleText = "1:1" }
            else { scaleText = String(format: "%.2f×", min(sx, sy)) }
        }
        return CfMotoLiveStats(
            carPlaySize: sourceText, canvasSize: canvasText, scaleText: scaleText,
            servedFPS: fps,
            sourceFPS: sourceFPS, sourceMbps: sourceMbps,
            bitrateMbps: bytesPerSecond * 8 / 1_000_000,
            paddedRatio: servedCount > 0 ? Double(repeatedCount) / Double(servedCount) : 0,
            keyframeRatio: servedCount > 0 ? Double(servedKeyframes) / Double(servedCount) : 0,
            averageFrameKB: servedCount > 0 ? Double(servedBytes) / Double(servedCount) / 1024 : 0,
            counters: countersLocked(),
            staticPadNote: lastPadNote,
            padReuses: padReuses,
            hasPicture: servedCount > 0)
    }

    // MARK: - Decode

    private func decode(_ data: Data, keyframe: Bool) -> CVPixelBuffer? {
        var picture: [Data] = []
        var sawParameterSet = false
        var hasPicture = false

        do {
            for unit in try AnnexB.units(in: data) {
                if VideoCodec.h264.parameterSet(unit) != nil {
                    sawParameterSet = true
                    if parameters.absorb(unit) {
                        lock.lock(); waitingForIDR = true; decoderWaitingSince = Date(); paramSets += 1
                        parametersReady = parameters.isComplete; lock.unlock()
                    }
                } else {
                    picture.append(unit)
                    // 与 append 里删除的 carriesPicture 判断对齐：只有类型 1/5 的图像片才算
                    // 「来了一帧新画面」，SEI/AUD 等杂项不计入 source 窗口。
                    if let type = VideoCodec.h264.nalType(unit), type == 1 || type == 5 {
                        hasPicture = true
                    }
                }
            }
            // 把 source 计数窗口的写回放到 NAL 拆分之后统一做，省掉 append 里的逐字节预扫。
            if hasPicture {
                lock.lock(); noteSourceLocked(bytes: data.count); lock.unlock()
            }
            // A missing decoder must always mean "rebuild needed". The field log showed the two can
            // disagree (decoder nil while the gate was false), and then the rebuild branch is skipped
            // for every frame: 2579 frames were counted as "no decoder" and the dash stayed frozen on
            // the last cached picture with the link healthy.
            lock.lock()
            if decoder == nil, !decoderNeedsKeyframe {
                decoderNeedsKeyframe = true
                if decoderWaitingSince == .distantPast { decoderWaitingSince = Date() }
            }
            let needsRebuild = decoderNeedsKeyframe
            let waitedLong = Date().timeIntervalSince(decoderWaitingSince)
            lock.unlock()

            if needsRebuild {
                guard parameters.isComplete, !picture.isEmpty else {
                    lock.lock(); dropWaitingIDR += 1; lock.unlock()
                    requestKeyframeIfUseful()
                    return nil
                }
                // 对齐春风 6.2 寸：解码器重建严格等关键帧（IDR）。P 帧无法独立解码，
                // 用非关键帧强行重建只会花屏，所以等不到 IDR 就丢帧 + 积极请求关键帧。
                guard keyframe else {
                    lock.lock(); dropWaitingIDR += 1; lock.unlock()
                    if waitedLong > 3 {
                        requestKeyframeIfUseful(force: true)
                        let now = Date()
                        lock.lock(); let lastLog = lastWaitLogAt; lock.unlock()
                        if now.timeIntervalSince(lastLog) >= 10 {
                            lock.lock(); lastWaitLogAt = now; lock.unlock()
                            log?("🅳 解码器等关键帧已 \(Int(waitedLong))s（本帧非关键帧，丢弃并请求 IDR）")
                        }
                    } else {
                        requestKeyframeIfUseful()
                    }
                    return nil
                }
                guard lock.withLock({ ProcessInfo.processInfo.systemUptime - lastCodecFailure >= 0.5 }) else {
                    lock.lock(); dropCooldown += 1; lock.unlock()
                    requestKeyframeIfUseful(force: true)
                    return nil
                }
                log?("🅳 解码器拿到关键帧，重建（已等 \(String(format: "%.1f", waitedLong)) 秒）")
                // Build outside the lock: a throwing initialiser must not leave it held.
                let freshBox = DecodeBox()
                let rebuilt = try EasyConnH264Decoder(configuration: parameters.decoderConfigurationRecord(),
                    output: { freshBox.set(image: $0) },
                    failure: { freshBox.set(error: $0) })
                lock.lock()
                let previousDecoder = decoder
                decoder = rebuilt
                decodeBox = freshBox
                decoderNeedsKeyframe = false
                decoderWaitingSince = .distantPast
                // A brand-new decoder starts from an IDR, so the encoder's next frame should be one
                // too: the dash's decoder is being rebuilt from the same stream.
                waitingForIDR = true
                lock.unlock()
                previousDecoder?.invalidate()
                log?("🅵 解码器恢复：等了 \(String(format: "%.1f", waitedLong)) 秒")
            }
            guard let decoder else {
                lock.lock(); dropNoDecoder += 1; lock.unlock()
                requestKeyframeIfUseful()
                diagnose("解码器缺失，已请求关键帧（本帧丢弃）")
                return nil
            }
            guard !picture.isEmpty else {
                lock.lock()
                if sawParameterSet {
                    // CarPlay sends SPS/PPS as their own access unit; skipping them is correct, so
                    // this must not look like a decode failure in the log.
                    parameterSetOnly += 1
                } else {
                    dropNoPicture += 1
                }
                let key = decoderNeedsKeyframe
                lock.unlock()
                // Outside the lock: diagnose() must not run while it is held.
                if !sawParameterSet { diagnose("空访问单元（无图像片，waitingIDR=\(key)）") }
                return nil
            }
            try decoder.decode(AnnexB.lengthPrefixed(picture),
                               presentationTimeMicroseconds: Int64(ProcessInfo.processInfo.systemUptime * 1_000_000),
                               isKeyframe: keyframe)
            decoder.waitForFrames()
            // Read the box after the rebuild above, so it is the one this decoder writes to.
            let box = lock.withLock { decodeBox }
            if let image = box.take() {
                lock.lock(); latestImage = image; lock.unlock()
                return image
            }
            if let failure = box.error { throw failure }
            lock.lock(); dropNoCallback += 1; lock.unlock()
            diagnose("decoder produced no picture (keyframe=\(keyframe) units=\(picture.count))")
            return nil
        } catch {
            lock.lock()
            let broken = decoder
            decoder = nil
            waitingForIDR = true
            decoderNeedsKeyframe = true
            decoderWaitingSince = Date()
            lock.unlock()
            broken?.invalidate()
            lock.lock()
            lastCodecFailure = ProcessInfo.processInfo.systemUptime
            decodeErrors += 1
            lock.unlock()
            log?("🅳 解码失败：\(error.localizedDescription)——立即请求关键帧重建")
            requestKeyframeIfUseful(force: true)
            return nil
        }
    }

    // MARK: - Encode

    /// - Parameter force: force an IDR even if one is not due. The pull path uses it to pad a pull
    ///   with the *current* picture: only an IDR may be sent more than once (§15.2), and the dash
    ///   must not be shown a picture older than the one it already has.
    private func encode(_ image: CVPixelBuffer, canvas: XIAOMAVideoCanvas, force: Bool = false) -> EasyConnEncodedFrame? {
        // The work queue encodes new pictures while an idle pull may encode the last one.
        encodeLock.lock()
        defer { encodeLock.unlock() }
        let now = ProcessInfo.processInfo.systemUptime

        do {
            lock.lock()
            if encoder == nil {
                guard now - lastCodecFailure >= 0.5 else { lock.unlock(); return nil }
                let settings = encoderSettings
                // The VideoToolbox callback runs on its own thread, so hand the result back through
                // the lock instead of a local variable captured by the escaping closure.
                encoder = try EasyConnH264Encoder(width: canvas.width, height: canvas.height,
                                          fps: settings.frameRate, bitrate: settings.bitrate,
                                          profileLevel: CfMotoTuning.encodeProfile.encoderLevel,
                                          qualityPriority: CfMotoTuning.qualityPriority,
                                          keyframeSeconds: settings.keyframeIntervalSeconds) { [weak self] outcome in
                    guard let self else { return }
                    self.lock.lock(); self.encodedResult = outcome; self.lock.unlock()
                    self.encodeSemaphore.signal()
                }
                encodedResult = nil
                // 新编码器会话没有参考帧，下一帧必须强制 IDR（P 帧模式下尤为重要，
                // 否则 force=false 的 P 帧会参考一个不存在的画面）。
                lastKeyframe = -Double.infinity
                lock.unlock()
            } else {
                lock.unlock()
            }
            guard let encoder else { return nil }

            // The dash decodes a clean IDR at least once per second (a real dash runs GOP 1 s), and
            // its pull loop can start mid-stream, so force one instead of waiting for a keyframe that
            // may never come from CarPlay.
            let stale = now - lastKeyframe >= max(0.2, encoderSettings.keyframeIntervalSeconds)
            let keyframeWanted = force || allIntraOn || lock.withLock { waitingForIDR } || stale
            // image 已经由 process() 完成 letterbox / 内容缩放（fittedBuffer），这里直接编码，
            // 避免二次缩放。
            // 编码前清掉上一帧遗留的信号与结果，避免旧帧串到本次（信号量替代忙等轮询）。
            while encodeSemaphore.wait(timeout: .now()) == .success {}
            lock.lock(); encodedResult = nil; lock.unlock()

            try encoder.encode(image,
                               presentationTime: CMTime(seconds: now, preferredTimescale: 1_000_000),
                               forceKeyframe: keyframeWanted)
            encoder.complete()

            // complete() returns when VideoToolbox has finished, but the callback that carries the
            // access unit runs on its own thread and may land a moment later. Reading the box once,
            // immediately, lost every frame after the first: the late result was then consumed by the
            // *next* encode, so each read saw nil. Wait for it, briefly, on a semaphore.
            var outcome = lock.withLock { encodedResult }
            if outcome == nil {
                if encodeSemaphore.wait(timeout: DispatchTime.now() + 0.25) == .success {
                    outcome = lock.withLock { encodedResult }
                }
            }
            lock.lock(); encodedResult = nil; lock.unlock()
            let frame = try outcome?.get()
            if let frame, frame.isKeyframe {
                lastKeyframe = now
                lock.lock(); lastKeyframeAU = frame.data; waitingForIDR = false; lock.unlock()
            }
            return frame
        } catch EasyConnH264EncoderError.frameDropped {
            return nil
        } catch {
            lock.lock()
            let broken = encoder
            encoder = nil
            waitingForIDR = true
            lock.unlock()
            broken?.invalidate()
            lock.lock(); lastCodecFailure = ProcessInfo.processInfo.systemUptime; lock.unlock()
            diagnose("encode failed: \(error.localizedDescription)")
            return nil
        }
    }

    /// Draws a black frame with a short hint telling the rider the phone-side CarPlay has not
    /// produced a picture yet. CarPlay replaces this the moment it delivers its first frame.
    private func hintFrame(width: Int, height: Int) -> CVPixelBuffer? {
        var buffer: CVPixelBuffer?
        let attributes = [kCVPixelBufferIOSurfacePropertiesKey: [:] as CFDictionary] as CFDictionary
        guard CVPixelBufferCreate(kCFAllocatorDefault, width, height, kCVPixelFormatType_32BGRA,
                                  attributes, &buffer) == kCVReturnSuccess, let buffer else { return nil }
        CVPixelBufferLockBaseAddress(buffer, [])
        defer { CVPixelBufferUnlockBaseAddress(buffer, []) }
        guard let base = CVPixelBufferGetBaseAddress(buffer) else { return nil }
        let bitmap = CGImageAlphaInfo.premultipliedFirst.rawValue | CGBitmapInfo.byteOrder32Little.rawValue
        guard let context = CGContext(data: base, width: width, height: height, bitsPerComponent: 8,
                                      bytesPerRow: CVPixelBufferGetBytesPerRow(buffer),
                                      space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: bitmap) else { return nil }

        let w = CGFloat(width), h = CGFloat(height)
        context.setFillColor(CGColor(red: 0, green: 0, blue: 0, alpha: 1))
        context.fill(CGRect(x: 0, y: 0, width: w, height: h))

        // UIKit draws with the origin at the top-left; flip the context so NSString.draw lands
        // right side up in this bottom-left CVPixelBuffer.
        UIGraphicsPushContext(context)
        context.translateBy(x: 0, y: h)
        context.scaleBy(x: 1, y: -1)

        let paragraph = NSMutableParagraphStyle()
        paragraph.alignment = .center
        paragraph.lineSpacing = 18
        let attrs: [NSAttributedString.Key: Any] = [
            .font: UIFont.boldSystemFont(ofSize: 52),
            .foregroundColor: UIColor.white,
            .paragraphStyle: paragraph
        ]
        let text = "手机 CarPlay 未启动成功\n请检查 iPhone 上的 CarPlay" as NSString
        text.draw(in: CGRect(x: 40, y: h * 0.34, width: w - 80, height: h * 0.34), withAttributes: attrs)
        UIGraphicsPopContext()

        return buffer
    }

    /// Letterboxes the CarPlay picture into the exact canvas the dash negotiated, optionally
    /// shrinking it by `CfMotoTuning.contentScale` and centring it with black borders (round-dash
    /// safe area). The encoder still produces the full canvas size, so the SPS stays compliant.
    private func fitted(_ image: CVPixelBuffer, width: Int, height: Int) throws -> CVPixelBuffer {
        let scale = CfMotoTuning.contentScale
        // 目标内容尺寸 = 画布 × 缩放系数（向下取 16 倍数）。
        let contentW = max(16, (Int(Double(width) * scale) / 16) * 16)
        let contentH = max(16, (Int(Double(height) * scale) / 16) * 16)
        let activeOverlay = lock.withLock { overlay }
        let activeToast = lock.withLock { toastOverlay }
        // 100% 且尺寸一致、也没有叠加图：直接用原画面，不做任何缩放（原行为）。
        if scale >= 0.999, activeOverlay == nil, activeToast == nil,
           CVPixelBufferGetWidth(image) == width, CVPixelBufferGetHeight(image) == height {
            return image
        }
        var buffer: CVPixelBuffer?
        // 输出和源同格式的 YUV，并复制源 buffer 的色彩附件（YCbCr 矩阵 / video range），
        // 让 CIContext 按相同的范围写回。之前的 BGRA 往返会因范围假设不一致整幅发白发亮。
        let srcFormat = CVPixelBufferGetPixelFormatType(image)
        let status = CVPixelBufferCreate(kCFAllocatorDefault, width, height, srcFormat,
                                         [kCVPixelBufferIOSurfacePropertiesKey: [:]] as CFDictionary, &buffer)
        guard status == kCVReturnSuccess, let buffer else {
            throw ConfigurationError("CFMOTO: cannot allocate \(width)x\(height) canvas (\(status))")
        }
        CVBufferPropagateAttachments(image, buffer)

        // 无叠加层且是 420v 时，用 vImage 直接缩放平面（Y + 交错 CbCr），省掉 CIContext 的
        // YUV→RGB→YUV 往返；不满足条件或 vImage 失败则回退下面的 CIContext 路径。
        if activeOverlay == nil, activeToast == nil,
           srcFormat == kCVPixelFormatType_420YpCbCr8BiPlanarVideoRange,
           scalePlanar420v(image, into: buffer, width: width, height: height,
                           contentW: contentW, contentH: contentH) {
            return buffer
        }

        let source = CIImage(cvPixelBuffer: image)
        // 渲染输出沿用源画面的色彩空间。CarPlay 视频是 BT.709；若 buffer 缺色彩空间附件
        // 导致 colorSpace 为 nil，显式回退到 BT.709，而不是 DeviceRGB(sRGB)，避免轻微色偏。
        let outputColorSpace = source.colorSpace
            ?? CGColorSpace(name: CGColorSpace.itur_709)
            ?? CGColorSpaceCreateDeviceRGB()
        // 把 CarPlay 画面等比缩到内容尺寸，再居中放到画布（四周黑边）。
        let sourceW = source.extent.width
        let sourceH = source.extent.height
        let fit = min(CGFloat(contentW) / sourceW, CGFloat(contentH) / sourceH)
        let placed = source
            .transformed(by: CGAffineTransform(scaleX: fit, y: fit))
            .transformed(by: CGAffineTransform(
                translationX: (CGFloat(width) - sourceW * fit) / 2,
                y: (CGFloat(height) - sourceH * fit) / 2))
        let bounds = CGRect(x: 0, y: 0, width: width, height: height)
        // CIContext 渲染到 YUV(420v) 时，CIImage 四周的透明区域可能被填成绿色（色度平面=0），
        // 而不是黑色。先叠一个不透明黑底，保证 letterbox 边是真正的黑（Y=16/Cb=128/Cr=128）。
        let black = CIImage(color: CIColor(red: 0, green: 0, blue: 0)).cropped(to: bounds)
        var canvas: CIImage = placed.composited(over: black)
        if let overlay = activeOverlay {
            canvas = Self.composite(CIImage(cgImage: overlay), over: canvas, in: bounds)
        }
        if let toast = activeToast {
            canvas = Self.compositeRightCenter(CIImage(cgImage: toast), over: canvas, in: placed.extent)
        }
        context.render(canvas, to: buffer, bounds: bounds,
                       colorSpace: outputColorSpace)
        return buffer
    }

    /// 用 vImage 对 420v 双平面做纯缩放并居中到黑底画布（黑边 Y=16/Cb=128/Cr=128）。
    /// 只处理 420v 且尺寸为偶数的情形；任何一步失败返回 false，让调用方回退 CIContext。
    private func scalePlanar420v(_ image: CVPixelBuffer, into buffer: CVPixelBuffer,
                                 width: Int, height: Int, contentW: Int, contentH: Int) -> Bool {
        guard CVPixelBufferGetPixelFormatType(image) == kCVPixelFormatType_420YpCbCr8BiPlanarVideoRange,
              CVPixelBufferGetPlaneCount(image) >= 2,
              CVPixelBufferGetPlaneCount(buffer) >= 2 else { return false }
        let srcW = CVPixelBufferGetWidth(image)
        let srcH = CVPixelBufferGetHeight(image)
        let srcChromaW = CVPixelBufferGetWidthOfPlane(image, 1)
        let srcChromaH = CVPixelBufferGetHeightOfPlane(image, 1)
        guard srcW > 0, srcH > 0, srcChromaW > 0, srcChromaH > 0,
              srcW % 2 == 0, srcH % 2 == 0 else { return false }

        let fit = min(Double(contentW) / Double(srcW), Double(contentH) / Double(srcH))
        var scaledW = min(width, Int((Double(srcW) * fit).rounded()))
        var scaledH = min(height, Int((Double(srcH) * fit).rounded()))
        scaledW = max(2, scaledW & ~1)
        scaledH = max(2, scaledH & ~1)
        var offsetX = ((width - scaledW) / 2) & ~1
        var offsetY = ((height - scaledH) / 2) & ~1
        guard scaledW >= 2, scaledH >= 2, offsetX >= 0, offsetY >= 0,
              offsetX + scaledW <= width, offsetY + scaledH <= height else { return false }

        CVPixelBufferLockBaseAddress(image, [])
        CVPixelBufferLockBaseAddress(buffer, [])
        defer {
            CVPixelBufferUnlockBaseAddress(buffer, [])
            CVPixelBufferUnlockBaseAddress(image, [])
        }

        guard let srcY = CVPixelBufferGetBaseAddressOfPlane(image, 0),
              let srcCbCr = CVPixelBufferGetBaseAddressOfPlane(image, 1),
              let dstY = CVPixelBufferGetBaseAddressOfPlane(buffer, 0),
              let dstCbCr = CVPixelBufferGetBaseAddressOfPlane(buffer, 1) else { return false }

        let srcYRow = CVPixelBufferGetBytesPerRowOfPlane(image, 0)
        let srcCbCrRow = CVPixelBufferGetBytesPerRowOfPlane(image, 1)
        let dstYRow = CVPixelBufferGetBytesPerRowOfPlane(buffer, 0)
        let dstCbCrRow = CVPixelBufferGetBytesPerRowOfPlane(buffer, 1)

        // 先把整个输出填成 video range 黑（Y=16、Cb/Cr=128），再往居中区域写缩放结果。
        memset(dstY, 16, dstYRow * CVPixelBufferGetHeightOfPlane(buffer, 0))
        memset(dstCbCr, 128, dstCbCrRow * CVPixelBufferGetHeightOfPlane(buffer, 1))

        let dstYRegion = dstY.advanced(by: offsetY * dstYRow + offsetX)
        let dstCbCrRegion = dstCbCr.advanced(by: (offsetY / 2) * dstCbCrRow + offsetX)

        var srcYBuffer = vImage_Buffer(data: srcY, height: vImagePixelCount(srcH),
                                       width: vImagePixelCount(srcW), rowBytes: srcYRow)
        var dstYBuffer = vImage_Buffer(data: dstYRegion, height: vImagePixelCount(scaledH),
                                       width: vImagePixelCount(scaledW), rowBytes: dstYRow)
        var srcCbCrBuffer = vImage_Buffer(data: srcCbCr, height: vImagePixelCount(srcChromaH),
                                          width: vImagePixelCount(srcChromaW), rowBytes: srcCbCrRow)
        var dstCbCrBuffer = vImage_Buffer(data: dstCbCrRegion, height: vImagePixelCount(scaledH / 2),
                                          width: vImagePixelCount(scaledW / 2), rowBytes: dstCbCrRow)

        let yError = vImageScale_Planar8(&srcYBuffer, &dstYBuffer, nil, vImage_Flags(kvImageNoFlags))
        guard yError == kvImageNoError else { return false }
        let cbcrError = vImageScale_CbCr8(&srcCbCrBuffer, &dstCbCrBuffer, nil, vImage_Flags(kvImageNoFlags))
        guard cbcrError == kvImageNoError else { return false }
        return true
    }

    /// 把 BSD 姿态 + 盲区条放到画布顶部（CIImage 左下原点，y 大 = 画面顶部），铺满宽留边距。
    private static func composite(_ overlay: CIImage, over canvas: CIImage, in bounds: CGRect) -> CIImage {
        let margin = max(6, bounds.width * 0.01)
        let overlayWidth = bounds.width - margin * 2
        let scale = overlayWidth / max(1, overlay.extent.width)
        let scaled = overlay.transformed(by: CGAffineTransform(scaleX: scale, y: scale))
        let positioned = scaled.transformed(by: CGAffineTransform(
            translationX: (bounds.midX - scaled.extent.width / 2) - scaled.extent.minX,
            y: (bounds.height - margin - scaled.extent.height) - scaled.extent.minY))
        return positioned.composited(over: canvas).cropped(to: bounds)
    }

    /// 把车把动作图标放到 CarPlay 画面右边垂直居中的位置（CIImage 左下原点，y 大 = 画面顶部）。
    private static func compositeRightCenter(_ toast: CIImage, over canvas: CIImage, in carplayRect: CGRect) -> CIImage {
        let targetHeight = carplayRect.width * 0.10
        let scale = targetHeight / max(1, toast.extent.height)
        let scaled = toast.transformed(by: CGAffineTransform(scaleX: scale, y: scale))
        let margin = targetHeight * 0.15
        let positioned = scaled.transformed(by: CGAffineTransform(
            translationX: (carplayRect.maxX - margin - scaled.extent.width) - scaled.extent.minX,
            y: (carplayRect.midY - scaled.extent.height / 2) - scaled.extent.minY))
        return positioned.composited(over: canvas)
    }
}
/// Carries one decoder output from VideoToolbox's callback thread back to the caller.
///
/// Reading a captured local right after `waitForFrames()` is not enough: the callback can land a
/// moment later, which silently dropped almost every frame. `take` waits briefly for it.
private final class DecodeBox: @unchecked Sendable {
    private let lock = NSLock()
    private let gate = DispatchSemaphore(value: 0)
    private var image: CVPixelBuffer?
    private var failure: Error?

    func set(image: CVPixelBuffer) {
        lock.lock()
        let first = self.image == nil
        if first { self.image = image }
        lock.unlock()
        if first { gate.signal() }
    }

    func set(error: Error) {
        lock.lock()
        let first = failure == nil
        if first { failure = error }
        lock.unlock()
        if first { gate.signal() }
    }

    var error: Error? { lock.lock(); defer { lock.unlock() }; return failure }

    func take(timeout: TimeInterval = 0.05) -> CVPixelBuffer? {
        let deadline = DispatchTime.now() + timeout
        while true {
            lock.lock()
            let value = image
            if value != nil { image = nil }   // consume: one picture answers one frame
            lock.unlock()
            if let value { return value }
            // 没有画面时等信号，而不是 2ms 忙等；超时保持原有 timeout 语义。
            if gate.wait(timeout: deadline) == .timedOut { return nil }
        }
    }
}

// MARK: - Test pattern

extension CfMotoVideoSource {
    /// Turns the synthetic source on or off while the link is live, not just at start.
    func setTestPattern(_ on: Bool) {
        testPattern = on
        if on {
            startPatternIfNeeded()
        } else {
            patternTask?.cancel(); patternTask = nil
            log?("CFMOTO 测试图案已停止")
        }
    }

    /// Starts the synthetic source once a canvas is known. Idempotent.
    fileprivate func startPatternIfNeeded() {
        guard testPattern, patternTask == nil else { return }
        if lock.withLock({ canvas == nil }) {
            // The canvas only exists after the dash asks for it (REQ 16); say so instead of
            // looking broken when nothing happens yet.
            log?("CFMOTO 测试图案已开启，等车机请求画布后开始发送")
        } else {
            log?("CFMOTO 测试图案开始发送")
        }
        patternTask = Task { [weak self] in
            var tick = 0
            while !Task.isCancelled {
                guard let self else { return }
                self.emitPattern(tick)
                tick &+= 1
                try? await Task.sleep(nanoseconds: 66_000_000)   // ~15 fps
            }
        }
    }

    /// Draws colour bars with a moving marker and pushes them through the normal encode path.
    fileprivate func emitPattern(_ tick: Int) {
        lock.lock()
        let canvas = self.canvas
        let alive = !stopped
        lock.unlock()
        guard alive, let canvas else { return }

        guard let buffer = drawPattern(width: canvas.width, height: canvas.height, tick: tick) else { return }
        // Same shape as a real picture: hand it to the pull path instead of encoding here, so the
        // test pattern travels the exact code the dash sees in normal use.
        lock.lock()
        decodedCount += 1
        fittedBuffer = buffer
        pictureDirty = true
        pictureGeneration += 1
        lastPictureUptime = ProcessInfo.processInfo.systemUptime
        lock.unlock()
    }

    fileprivate func drawPattern(width: Int, height: Int, tick: Int) -> CVPixelBuffer? {
        var buffer: CVPixelBuffer?
        let attributes = [kCVPixelBufferIOSurfacePropertiesKey: [:] as CFDictionary] as CFDictionary
        guard CVPixelBufferCreate(kCFAllocatorDefault, width, height, kCVPixelFormatType_32BGRA,
                                  attributes, &buffer) == kCVReturnSuccess, let buffer else { return nil }
        CVPixelBufferLockBaseAddress(buffer, [])
        defer { CVPixelBufferUnlockBaseAddress(buffer, []) }
        guard let base = CVPixelBufferGetBaseAddress(buffer) else { return nil }
        let bitmap = CGImageAlphaInfo.premultipliedFirst.rawValue | CGBitmapInfo.byteOrder32Little.rawValue
        guard let context = CGContext(data: base, width: width, height: height, bitsPerComponent: 8,
                                      bytesPerRow: CVPixelBufferGetBytesPerRow(buffer),
                                      space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: bitmap) else { return nil }

        let w = CGFloat(width), h = CGFloat(height)
        context.setFillColor(CGColor(red: 0, green: 0, blue: 0, alpha: 1))
        context.fill(CGRect(x: 0, y: 0, width: w, height: h))

        // SMPTE-ish bars: a swapped colour channel is immediately visible on the dash.
        let bars: [(CGFloat, CGFloat, CGFloat)] = [
            (0.75, 0.75, 0.75), (0.75, 0.75, 0), (0, 0.75, 0.75), (0, 0.75, 0),
            (0.75, 0, 0.75), (0.75, 0, 0), (0, 0, 0.75), (0.1, 0.1, 0.1)
        ]
        let barW = w / CGFloat(bars.count)
        let barH = h * 0.72
        for (index, colour) in bars.enumerated() {
            context.setFillColor(CGColor(red: colour.0, green: colour.1, blue: colour.2, alpha: 1))
            context.fill(CGRect(x: CGFloat(index) * barW, y: h - barH, width: barW + 1, height: barH))
        }

        // Corner markers: red top-left, green top-right. Rotated or flipped output shows up here.
        context.setFillColor(CGColor(red: 1, green: 0, blue: 0, alpha: 1))
        context.fill(CGRect(x: 0, y: h - 40, width: 40, height: 40))
        context.setFillColor(CGColor(red: 0, green: 1, blue: 0, alpha: 1))
        context.fill(CGRect(x: w - 40, y: h - 40, width: 40, height: 40))

        // Moving bar: proves frames are arriving, and at what rate.
        let travel = w - 60
        let x = CGFloat(tick % 90) / 90 * travel
        context.setFillColor(CGColor(red: 1, green: 1, blue: 1, alpha: 1))
        context.fill(CGRect(x: x, y: h * 0.80, width: 60, height: 16))

        // Progress bar on the bottom edge fills once per 90 ticks (~6 s), a coarse clock.
        context.setFillColor(CGColor(red: 0.2, green: 0.8, blue: 1, alpha: 1))
        context.fill(CGRect(x: 0, y: 0, width: w * CGFloat(tick % 90) / 90, height: 10))

        return buffer
    }
}




