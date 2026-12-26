// SPDX-License-Identifier: AGPL-3.0-only
//
// 春风 EasyConn 专用 H.264 解码器。
//
// 为什么单独写一份而不是复用 TailingH264Decoder：
// TailingH264Decoder 被 9 条输出链路共用（春风 6.2 寸、亿连、凯越、九号、Zeeho、Tailing…），
// 其中亿连那条会把解码 buffer 的 baseAddress 直接当 ARGB8888 喂给 vImageScale_ARGB8888
// （EylinkOutput），把共享解码器改成平面 YUV 会让它花屏。与其给共享解码器加参数，
// 不如给 EasyConn 单独复制一份、写死 420v —— 这样共享解码器一个字都不用动，回退也最干净。
//
// 改动⑦-解码端「改 NV12，去掉 RGB 往返」：
// 原来解码器输出写死 32BGRA，于是每帧都要先做一次 YUV 4:2:0 → RGB 4:4:4（色度上采样），
// 到了编码器再转回 YUV 4:2:0（色度降采样）；而且 BGRA 不携带 YCbCr 矩阵 / video range 附件，
// 编码器只能靠默认值猜范围，猜错就整幅发白发亮。
// 这里写死 420v（8bit bi-planar YUV，video range），与 EasyConnH264Encoder 声明的 420v 对齐：
// 直通路径（无叠加层 + 1:1）解码 → 编码零色彩转换，缓冲从 4 字节/像素降到 1.5 字节/像素。
// 回退：把下面 attributes 里的 420v 换回 BGRA（或直接改用 TailingH264Decoder）即可。
//
// 其余逻辑与 TailingH264Decoder 完全一致（软件解码优先、逐帧等待、invalidate 兜底）。

import AVFoundation
import Foundation
import VideoToolbox

private final class EasyConnH264DecoderCallbackBox {
    var output: ((CVPixelBuffer) -> Void)?
    var failure: ((Error) -> Void)?
}

private let easyConnDecompressionCallback: VTDecompressionOutputCallback = { reference, _, status, _, imageBuffer, _, _ in
    guard let reference else { return }
    let box = Unmanaged<EasyConnH264DecoderCallbackBox>.fromOpaque(reference).takeUnretainedValue()
    guard status == noErr else {
        box.failure?(EasyConnH264DecoderError.decode(status))
        return
    }
    guard let imageBuffer else { return }
    box.output?(imageBuffer)
}

final class EasyConnH264Decoder {
    private var session: VTDecompressionSession?
    private var formatDescription: CMVideoFormatDescription?
    private let callbackBox = EasyConnH264DecoderCallbackBox()
    private(set) var nalUnitHeaderLength = 4
    private(set) var backendDescription = CWL("系统解码")

    init(
        configuration: Data,
        hardwareDecode: Bool = false,
        output: @escaping (CVPixelBuffer) -> Void,
        failure: @escaping (Error) -> Void
    ) throws {
        callbackBox.output = output
        callbackBox.failure = failure
        try configure(configuration: configuration, hardwareDecode: hardwareDecode)
    }

    deinit { invalidate() }

    func decode(_ data: Data, presentationTimeMicroseconds: Int64, isKeyframe: Bool) throws {
        guard let session, let formatDescription else { throw EasyConnH264DecoderError.invalidated }

        var blockBuffer: CMBlockBuffer?
        let createBlockStatus = CMBlockBufferCreateWithMemoryBlock(
            allocator: kCFAllocatorDefault,
            memoryBlock: nil,
            blockLength: data.count,
            blockAllocator: kCFAllocatorDefault,
            customBlockSource: nil,
            offsetToData: 0,
            dataLength: data.count,
            flags: 0,
            blockBufferOut: &blockBuffer
        )
        guard createBlockStatus == kCMBlockBufferNoErr, let blockBuffer else {
            throw EasyConnH264DecoderError.blockBuffer(createBlockStatus)
        }
        let copyStatus = data.withUnsafeBytes { bytes -> OSStatus in
            guard let source = bytes.baseAddress else { return kCMBlockBufferBadLengthParameterErr }
            return CMBlockBufferReplaceDataBytes(
                with: source,
                blockBuffer: blockBuffer,
                offsetIntoDestination: 0,
                dataLength: data.count
            )
        }
        guard copyStatus == kCMBlockBufferNoErr else { throw EasyConnH264DecoderError.blockCopy(copyStatus) }

        var timing = CMSampleTimingInfo(
            duration: .invalid,
            presentationTimeStamp: CMTime(value: presentationTimeMicroseconds, timescale: 1_000_000),
            decodeTimeStamp: .invalid
        )
        var sampleSize = data.count
        var sampleBuffer: CMSampleBuffer?
        let sampleStatus = CMSampleBufferCreateReady(
            allocator: kCFAllocatorDefault,
            dataBuffer: blockBuffer,
            formatDescription: formatDescription,
            sampleCount: 1,
            sampleTimingEntryCount: 1,
            sampleTimingArray: &timing,
            sampleSizeEntryCount: 1,
            sampleSizeArray: &sampleSize,
            sampleBufferOut: &sampleBuffer
        )
        guard sampleStatus == noErr, let sampleBuffer else { throw EasyConnH264DecoderError.sampleBuffer(sampleStatus) }
        if !isKeyframe {
            CMSetAttachment(
                sampleBuffer,
                key: kCMSampleAttachmentKey_NotSync,
                value: kCFBooleanTrue,
                attachmentMode: kCMAttachmentMode_ShouldNotPropagate
            )
        }

        var infoFlags = VTDecodeInfoFlags()
        let decodeStatus = VTDecompressionSessionDecodeFrame(
            session,
            sampleBuffer: sampleBuffer,
            flags: [._EnableAsynchronousDecompression, ._1xRealTimePlayback],
            frameRefcon: nil,
            infoFlagsOut: &infoFlags
        )
        guard decodeStatus == noErr else { throw EasyConnH264DecoderError.decode(decodeStatus) }
    }

    /// Called on the dedicated decode worker so VT cannot build an unbounded frame backlog.
    func waitForFrames() {
        if let session { VTDecompressionSessionWaitForAsynchronousFrames(session) }
    }

    func invalidate() {
        guard let session else { return }
        VTDecompressionSessionWaitForAsynchronousFrames(session)
        VTDecompressionSessionInvalidate(session)
        self.session = nil
        formatDescription = nil
        callbackBox.output = nil
        callbackBox.failure = nil
    }

    private func configure(configuration: Data, hardwareDecode: Bool) throws {
        let parsed = try EasyConnAVCConfigurationRecord(data: configuration)
        nalUnitHeaderLength = parsed.nalUnitHeaderLength
        let retainedSets = parsed.parameterSets.map { $0 as NSData }
        var pointers = retainedSets.map { $0.bytes.assumingMemoryBound(to: UInt8.self) }
        var sizes = retainedSets.map(\.length)
        var description: CMFormatDescription?
        let formatStatus = CMVideoFormatDescriptionCreateFromH264ParameterSets(
            allocator: kCFAllocatorDefault,
            parameterSetCount: pointers.count,
            parameterSetPointers: &pointers,
            parameterSetSizes: &sizes,
            nalUnitHeaderLength: Int32(parsed.nalUnitHeaderLength),
            formatDescriptionOut: &description
        )
        guard formatStatus == noErr, let description else { throw EasyConnH264DecoderError.format(formatStatus) }
        formatDescription = description

        let attributes: [CFString: Any] = [
            kCVPixelBufferPixelFormatTypeKey: kCVPixelFormatType_420YpCbCr8BiPlanarVideoRange,
            kCVPixelBufferIOSurfacePropertiesKey: [:] as CFDictionary,
            kCVPixelBufferMetalCompatibilityKey: true
        ]
        var record = VTDecompressionOutputCallbackRecord(
            decompressionOutputCallback: easyConnDecompressionCallback,
            decompressionOutputRefCon: Unmanaged.passUnretained(callbackBox).toOpaque()
        )
        // 暂时禁用硬解（恢复原来的写死软解）：锁屏/后台最稳，硬解被系统撤销会卡死。
        // 要重新启用硬解时，把下面这行改成：
        //   if #available(iOS 17.0, macOS 10.9, *), !hardwareDecode {
        var specification: CFDictionary?
        if #available(iOS 17.0, macOS 10.9, *) {
            specification = [kVTVideoDecoderSpecification_EnableHardwareAcceleratedVideoDecoder: false] as CFDictionary
        }
        var created: VTDecompressionSession?
        let sessionStatus = VTDecompressionSessionCreate(
            allocator: kCFAllocatorDefault,
            formatDescription: description,
            decoderSpecification: specification,
            imageBufferAttributes: attributes as CFDictionary,
            outputCallback: &record,
            decompressionSessionOut: &created
        )
        guard sessionStatus == noErr, let created else { throw EasyConnH264DecoderError.create(sessionStatus) }
        session = created
        if #available(iOS 17.0, macOS 10.9, *) {
            var value: Unmanaged<CFBoolean>?
            let queried = VTSessionCopyProperty(created, key: kVTDecompressionPropertyKey_UsingHardwareAcceleratedVideoDecoder,
                allocator: nil, valueOut: &value)
            if queried == noErr, let value {
                backendDescription = CFBooleanGetValue(value.takeRetainedValue()) ? CWL("硬件解码") : CWL("CPU 软件解码")
            } else { backendDescription = CWL("请求 CPU 软件解码（系统未提供类型查询）") }
        }
        _ = VTSessionSetProperty(created, key: kVTDecompressionPropertyKey_RealTime, value: kCFBooleanTrue)
    }
}

private struct EasyConnAVCConfigurationRecord {
    let nalUnitHeaderLength: Int
    let parameterSets: [Data]

    init(data: Data) throws {
        let bytes = [UInt8](data)
        guard bytes.count >= 7, bytes[0] == 1 else { throw EasyConnH264DecoderError.invalidConfiguration }
        nalUnitHeaderLength = Int(bytes[4] & 0x03) + 1
        var index = 5
        let spsCount = Int(bytes[index] & 0x1f)
        index += 1
        var sets: [Data] = []
        for _ in 0..<spsCount {
            sets.append(try Self.readParameterSet(bytes, index: &index))
        }
        guard index < bytes.count else { throw EasyConnH264DecoderError.invalidConfiguration }
        let ppsCount = Int(bytes[index])
        index += 1
        for _ in 0..<ppsCount {
            sets.append(try Self.readParameterSet(bytes, index: &index))
        }
        guard spsCount > 0, ppsCount > 0 else { throw EasyConnH264DecoderError.missingParameterSets }
        parameterSets = sets
    }

    private static func readParameterSet(_ bytes: [UInt8], index: inout Int) throws -> Data {
        guard index + 2 <= bytes.count else { throw EasyConnH264DecoderError.invalidConfiguration }
        let count = Int(bytes[index]) << 8 | Int(bytes[index + 1])
        index += 2
        guard count > 0, index + count <= bytes.count else { throw EasyConnH264DecoderError.invalidConfiguration }
        let result = Data(bytes[index..<(index + count)])
        index += count
        return result
    }
}

enum EasyConnH264DecoderError: LocalizedError {
    case invalidConfiguration
    case missingParameterSets
    case format(OSStatus)
    case create(OSStatus)
    case blockBuffer(OSStatus)
    case blockCopy(OSStatus)
    case sampleBuffer(OSStatus)
    case decode(OSStatus)
    case invalidated

    var errorDescription: String? {
        switch self {
        case .invalidConfiguration: CWL("EasyConn H.264 配置不是有效的 avcC 数据")
        case .missingParameterSets: CWL("EasyConn H.264 配置缺少 SPS/PPS")
        case .format(let code): CWL("创建 EasyConn H.264 解码格式失败（{1}）", [String(describing: code)])
        case .create(let code): CWL("创建 EasyConn VideoToolbox 解码器失败（{1}）", [String(describing: code)])
        case .blockBuffer(let code): CWL("创建 EasyConn 视频压缩数据块失败（{1}）", [String(describing: code)])
        case .blockCopy(let code): CWL("复制 EasyConn 视频压缩数据失败（{1}）", [String(describing: code)])
        case .sampleBuffer(let code): CWL("创建 EasyConn 视频样本失败（{1}）", [String(describing: code)])
        case .decode(let code): CWL("EasyConn VideoToolbox 解码失败（{1}）", [String(describing: code)])
        case .invalidated: CWL("EasyConn H.264 解码器已停止")
        }
    }
}
