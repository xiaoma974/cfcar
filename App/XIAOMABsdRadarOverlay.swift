// SPDX-License-Identifier: AGPL-3.0-only
//
// BSD 盲区雷达 + 姿态叠加图：渲染成一张透明底的顶部双行条，
// 由 `CfMotoVideoSource` composited 到 CarPlay 画面顶部再编码给车机。
//
// 布局（铺满画布宽，两行各三等分）：
//   第一行（姿态）：压弯角 │ 俯仰角 │ 前后加速度
//   第二行（盲区）：左侧盲区 │ 正后方 │ 右侧盲区
// 有目标时按危险等级着色（近=红，中=橙，远=黄），无目标时灰暗；旁标最近目标距离。

import CoreGraphics
import Foundation
import UIKit

final class BsdRadarOverlay {
    private var cachedWarning: BsdRadarBLE.Warning?
    private var cachedAttitude: BsdRadarBLE.Attitude?
    private var cachedImage: CGImage?

    /// 渲染（相同预警 + 相同姿态复用缓存位图）。
    ///
    /// 改动 A3：盲区三个方向都没有目标时返回 nil —— 这时画面不需要叠加任何东西，
    /// `CfMotoVideoSource` 收到 nil 就走 420v 直通（零色彩转换），开雷达的人也能吃到改动⑦。
    /// 一旦有车进入盲区（left/right/tail 任一为真），overlay 立刻回来。
    func render(_ warning: BsdRadarBLE.Warning, _ attitude: BsdRadarBLE.Attitude) -> CGImage? {
        if !warning.left, !warning.right, !warning.tail {
            clear()
            return nil
        }
        if let cachedWarning, cachedWarning == warning,
           let cachedAttitude, cachedAttitude == attitude, let cachedImage {
            return cachedImage
        }
        let image = Self.draw(warning, attitude)
        cachedWarning = warning
        cachedAttitude = attitude
        cachedImage = image
        return image
    }

    func clear() {
        cachedWarning = nil
        cachedAttitude = nil
        cachedImage = nil
    }

    // MARK: - 绘制

    private static let width: CGFloat = 1280
    private static let radarBarHeight: CGFloat = 30
    private static let attitudeRowHeight: CGFloat = 58
    private static let gap: CGFloat = 4
    private static let height: CGFloat = radarBarHeight + gap + attitudeRowHeight

    private static func draw(_ warning: BsdRadarBLE.Warning, _ attitude: BsdRadarBLE.Attitude) -> CGImage? {
        let size = CGSize(width: width, height: height)
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = false
        return UIGraphicsImageRenderer(size: size, format: format).image { ctx in
            let c = ctx.cgContext
            drawRadarBar(c, in: CGRect(x: 0, y: 0, width: width, height: radarBarHeight),
                         warning: warning)
            drawAttitudeRow(c, in: CGRect(x: 0, y: radarBarHeight + gap, width: width, height: attitudeRowHeight),
                            attitude: attitude)
        }.cgImage
    }

    // MARK: 姿态行

    private static func drawAttitudeRow(_ c: CGContext, in rect: CGRect, attitude: BsdRadarBLE.Attitude) {
        UIColor.black.withAlphaComponent(0.55).setFill()
        UIBezierPath(roundedRect: rect, cornerRadius: 12).fill()

        let cellW = rect.width / 3
        let roll = attitude.rollDeg
        let rollArrow = roll < -0.5 ? "◀" : (roll > 0.5 ? "▶" : "·")
        drawText("\(rollArrow) \(Int(roll.rounded()))°",
                 center: CGPoint(x: cellW * 0.5, y: rect.midY),
                 font: .monospacedDigitSystemFont(ofSize: 34, weight: .bold),
                 color: rollColor(roll))

        let pitch = attitude.pitchDeg
        let pitchText: String
        if pitch >= 0.5 {
            pitchText = "⛰ +\(Int(pitch.rounded()))°"
        } else if pitch <= -0.5 {
            pitchText = "⛰ \(Int(pitch.rounded()))°"
        } else {
            pitchText = "⛰ 0°"
        }
        drawText(pitchText,
                 center: CGPoint(x: cellW * 1.5, y: rect.midY),
                 font: .systemFont(ofSize: 24, weight: .semibold),
                 color: .white)

        drawText(String(format: "前后 %.2fg", attitude.axG),
                 center: CGPoint(x: cellW * 2.5, y: rect.midY),
                 font: .monospacedDigitSystemFont(ofSize: 24, weight: .semibold),
                 color: .white)
    }

    private static func rollColor(_ roll: Double) -> UIColor {
        let magnitude = abs(roll)
        if magnitude >= 40 { return .systemRed }
        if magnitude >= 20 { return .systemYellow }
        return .white
    }

    // MARK: 盲区行

    /// 顶部盲区色条：横跨整个画布宽，高度 30，分三段（左 / 正后方 / 右）。
    /// 有目标段亮危险色（近红 / 中橙 / 远黄），无目标段灰暗；段内标最近目标距离。
    private static func drawRadarBar(_ c: CGContext, in rect: CGRect, warning: BsdRadarBLE.Warning) {
        let cellW = rect.width / 3
        let segGap: CGFloat = 2
        let activeColor = color(for: warning.level)
        drawBarSegment(c, in: CGRect(x: rect.minX, y: rect.minY, width: cellW - segGap, height: rect.height),
                       active: warning.left, distance: warning.leftDistance, activeColor: activeColor)
        drawBarSegment(c, in: CGRect(x: rect.minX + cellW, y: rect.minY, width: cellW - segGap, height: rect.height),
                       active: warning.tail, distance: warning.tailDistance, activeColor: activeColor)
        drawBarSegment(c, in: CGRect(x: rect.minX + cellW * 2, y: rect.minY, width: cellW - segGap, height: rect.height),
                       active: warning.right, distance: warning.rightDistance, activeColor: activeColor)
    }

    private static func color(for level: Int) -> UIColor {
        switch level {
        case 3: return .systemRed
        case 2: return .systemOrange
        case 1: return .systemYellow
        default: return .systemOrange
        }
    }

    private static func drawBarSegment(_ c: CGContext, in rect: CGRect, active: Bool,
                                       distance: Int?, activeColor: UIColor) {
        let color = active ? activeColor : UIColor.white.withAlphaComponent(0.22)
        color.setFill()
        UIBezierPath(roundedRect: rect, cornerRadius: 6).fill()

        let text = distance.map { "\($0)m" } ?? "--"
        let attributes: [NSAttributedString.Key: Any] = [
            .font: UIFont.monospacedDigitSystemFont(ofSize: 18, weight: .bold),
            .foregroundColor: active ? UIColor.white : UIColor.white.withAlphaComponent(0.35)
        ]
        let textSize = (text as NSString).size(withAttributes: attributes)
        (text as NSString).draw(at: CGPoint(x: rect.midX - textSize.width / 2,
                                            y: rect.midY - textSize.height / 2),
                                withAttributes: attributes)
    }

    // MARK: 文字

    private static func drawText(_ text: String, center: CGPoint, font: UIFont, color: UIColor) {
        let attributes: [NSAttributedString.Key: Any] = [.font: font, .foregroundColor: color]
        let size = (text as NSString).size(withAttributes: attributes)
        (text as NSString).draw(at: CGPoint(x: center.x - size.width / 2, y: center.y - size.height / 2),
                                withAttributes: attributes)
    }
}
