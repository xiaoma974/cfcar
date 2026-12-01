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
    func render(_ warning: BsdRadarBLE.Warning, _ attitude: BsdRadarBLE.Attitude) -> CGImage? {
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
    private static let attitudeRowHeight: CGFloat = 58
    private static let radarRowHeight: CGFloat = 88
    private static let gap: CGFloat = 4
    private static let height: CGFloat = attitudeRowHeight + gap + radarRowHeight

    private static func draw(_ warning: BsdRadarBLE.Warning, _ attitude: BsdRadarBLE.Attitude) -> CGImage? {
        let size = CGSize(width: width, height: height)
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = false
        return UIGraphicsImageRenderer(size: size, format: format).image { ctx in
            let c = ctx.cgContext
            drawAttitudeRow(c, in: CGRect(x: 0, y: 0, width: width, height: attitudeRowHeight),
                            attitude: attitude)
            drawRadarRow(c, in: CGRect(x: 0, y: attitudeRowHeight + gap, width: width, height: radarRowHeight),
                         warning: warning)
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

    private static func drawRadarRow(_ c: CGContext, in rect: CGRect, warning: BsdRadarBLE.Warning) {
        UIColor.black.withAlphaComponent(0.55).setFill()
        UIBezierPath(roundedRect: rect, cornerRadius: 18).fill()

        let cellW = rect.width / 3
        let centerY = rect.midY
        let activeColor = color(for: warning.level)
        drawSegment(c, centerX: cellW * 0.5, centerY: centerY, active: warning.left,
                    distance: warning.leftDistance, direction: -1, activeColor: activeColor)
        drawSegment(c, centerX: cellW * 1.5, centerY: centerY, active: warning.tail,
                    distance: warning.tailDistance, direction: 0, activeColor: activeColor)
        drawSegment(c, centerX: cellW * 2.5, centerY: centerY, active: warning.right,
                    distance: warning.rightDistance, direction: 1, activeColor: activeColor)
    }

    private static func color(for level: Int) -> UIColor {
        switch level {
        case 3: return .systemRed
        case 2: return .systemOrange
        case 1: return .systemYellow
        default: return .systemOrange
        }
    }

    /// 画一段。direction: -1 左箭头，0 后车，1 右箭头。
    private static func drawSegment(_ c: CGContext, centerX: CGFloat, centerY: CGFloat, active: Bool,
                                    distance: Int?, direction: Int, activeColor: UIColor) {
        let color: UIColor = active ? activeColor : UIColor.white.withAlphaComponent(0.22)
        let text = distance.map { "\($0)m" } ?? "--"
        let attributes: [NSAttributedString.Key: Any] = [
            .font: UIFont.monospacedDigitSystemFont(ofSize: 26, weight: .bold),
            .foregroundColor: active ? UIColor.white : UIColor.white.withAlphaComponent(0.35)
        ]
        let textSize = (text as NSString).size(withAttributes: attributes)

        color.setFill()
        if direction == 0 {
            // 正后方：双竖线（像后车）。
            let barWidth: CGFloat = 8
            for offset in [-10, 2] {
                let bar = CGRect(x: centerX + CGFloat(offset) - barWidth / 2, y: centerY - 16,
                                 width: barWidth, height: 32)
                UIBezierPath(roundedRect: bar, cornerRadius: 3).fill()
            }
            (text as NSString).draw(at: CGPoint(x: centerX - textSize.width / 2, y: centerY + 20),
                                    withAttributes: attributes)
        } else {
            // 左右箭头（三角形），数字并排画在箭头背侧。
            let tipX = centerX + CGFloat(direction) * 22
            let backX = centerX - CGFloat(direction) * 12
            c.move(to: CGPoint(x: tipX, y: centerY))
            c.addLine(to: CGPoint(x: backX, y: centerY - 22))
            c.addLine(to: CGPoint(x: backX, y: centerY + 22))
            c.closePath()
            c.fillPath()

            let textX = direction < 0 ? centerX + 20 : centerX - 20 - textSize.width
            (text as NSString).draw(at: CGPoint(x: textX, y: centerY - textSize.height / 2),
                                    withAttributes: attributes)
        }
    }

    // MARK: 文字

    private static func drawText(_ text: String, center: CGPoint, font: UIFont, color: UIColor) {
        let attributes: [NSAttributedString.Key: Any] = [.font: font, .foregroundColor: color]
        let size = (text as NSString).size(withAttributes: attributes)
        (text as NSString).draw(at: CGPoint(x: center.x - size.width / 2, y: center.y - size.height / 2),
                                withAttributes: attributes)
    }
}
