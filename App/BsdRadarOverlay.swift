// SPDX-License-Identifier: AGPL-3.0-only
//
// BSD 盲区雷达叠加图：把雷达预警（左 / 右 / 尾灯 + 最近目标距离）渲染成一张透明底的小条，
// 由 `CfMotoVideoSource` composited 到 CarPlay 画面再编码给车机。
//
// 布局：底部 640×88 的圆角半透明条，左、中、右三段分别对应左侧盲区、正后方、右侧盲区。
// 有目标时按危险等级着色（近=红，中=橙，远=黄），无目标时灰暗；旁标最近目标距离。

import CoreGraphics
import Foundation
import UIKit

final class BsdRadarOverlay {
    private var cachedWarning: BsdRadarBLE.Warning?
    private var cachedImage: CGImage?

    /// 渲染（相同预警复用缓存位图）。
    func render(_ warning: BsdRadarBLE.Warning) -> CGImage? {
        if let cachedWarning, cachedWarning == warning, let cachedImage { return cachedImage }
        let image = Self.draw(warning)
        cachedWarning = warning
        cachedImage = image
        return image
    }

    func clear() {
        cachedWarning = nil
        cachedImage = nil
    }

    // MARK: - 绘制

    private static func draw(_ warning: BsdRadarBLE.Warning) -> CGImage? {
        let size = CGSize(width: 640, height: 88)
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = false
        return UIGraphicsImageRenderer(size: size, format: format).image { ctx in
            let c = ctx.cgContext
            let rect = CGRect(origin: .zero, size: size)

            UIColor.black.withAlphaComponent(0.55).setFill()
            UIBezierPath(roundedRect: rect, cornerRadius: 18).fill()

            let third = size.width / 3
            let activeColor = color(for: warning.level)
            drawSegment(c, centerX: third * 0.5, active: warning.left, distance: warning.leftDistance,
                        direction: -1, activeColor: activeColor)
            drawSegment(c, centerX: third * 1.5, active: warning.tail, distance: warning.tailDistance,
                        direction: 0, activeColor: activeColor)
            drawSegment(c, centerX: third * 2.5, active: warning.right, distance: warning.rightDistance,
                        direction: 1, activeColor: activeColor)
        }.cgImage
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
    private static func drawSegment(_ c: CGContext, centerX: CGFloat, active: Bool,
                                    distance: Int?, direction: Int, activeColor: UIColor) {
        let centerY: CGFloat = 44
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
            // 数字画在竖线下方。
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
}
