// SPDX-License-Identifier: AGPL-3.0-only
//
// 车把按键触发后的叠加提示：把映射动作的 SF Symbol 图标渲染成一张透明底的圆角方块图，
// 由 `CfMotoVideoSource` 合成到 CarPlay 画面右上角，短暂显示后清除。

import UIKit

final class HandlebarToastOverlay {
    /// 渲染（无缓存：每次按键内容不同）。输出固定 160×160，合成时再按 CarPlay 画面宽等比缩放。
    static func render(symbolName: String) -> CGImage? {
        guard !symbolName.isEmpty, let symbol = UIImage(systemName: symbolName) else { return nil }
        let side: CGFloat = 160
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = false

        return UIGraphicsImageRenderer(size: CGSize(width: side, height: side), format: format).image { _ in
            // 半透明黑圆角背景，留出边距让右上角不顶到画面边缘。
            let inset: CGFloat = 8
            let background = CGRect(x: inset, y: inset, width: side - inset * 2, height: side - inset * 2)
            UIColor.black.withAlphaComponent(0.6).setFill()
            UIBezierPath(roundedRect: background, cornerRadius: side * 0.22).fill()

            // 橙色加粗图标，占方块约 62%，深底橙图更醒目。
            let iconSide = side * 0.62
            let iconRect = CGRect(x: (side - iconSide) / 2, y: (side - iconSide) / 2,
                                  width: iconSide, height: iconSide)
            let config = UIImage.SymbolConfiguration(pointSize: iconSide, weight: .bold)
            symbol.withConfiguration(config)
                .withTintColor(.systemOrange, renderingMode: .alwaysOriginal)
                .draw(in: iconRect)
        }.cgImage
    }
}
