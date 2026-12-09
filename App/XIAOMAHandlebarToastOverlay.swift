// SPDX-License-Identifier: AGPL-3.0-only
//
// 车把按键触发后的叠加提示：把映射动作的 SF Symbol 图标渲染成一张透明底的圆角图，
// 由 `CfMotoVideoSource` 合成到 CarPlay 画面右上角，短暂显示后清除。
// 带 valueText 时渲染成「图标 + 文字」的横向药丸（三击调音量显示音量值）。

import UIKit

final class HandlebarToastOverlay {
    /// 渲染（无缓存：每次按键内容不同）。valueText 为空时只渲染图标方块，否则渲染图标+文字药丸。
    static func render(symbolName: String, valueText: String? = nil) -> CGImage? {
        guard !symbolName.isEmpty, let symbol = UIImage(systemName: symbolName) else { return nil }
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = false

        if let valueText, !valueText.isEmpty {
            return renderIconWithText(symbol: symbol, text: valueText, format: format)
        }
        return renderIconOnly(symbol: symbol, format: format)
    }

    /// 只图标：固定 160×160 圆角方块。
    private static func renderIconOnly(symbol: UIImage, format: UIGraphicsImageRendererFormat) -> CGImage? {
        let side: CGFloat = 160
        return UIGraphicsImageRenderer(size: CGSize(width: side, height: side), format: format).image { _ in
            let inset: CGFloat = 8
            let background = CGRect(x: inset, y: inset, width: side - inset * 2, height: side - inset * 2)
            UIColor.black.withAlphaComponent(0.6).setFill()
            UIBezierPath(roundedRect: background, cornerRadius: side * 0.22).fill()

            let iconSide = side * 0.62
            let iconRect = CGRect(x: (side - iconSide) / 2, y: (side - iconSide) / 2,
                                  width: iconSide, height: iconSide)
            let config = UIImage.SymbolConfiguration(pointSize: iconSide, weight: .bold)
            symbol.withConfiguration(config)
                .withTintColor(.systemOrange, renderingMode: .alwaysOriginal)
                .draw(in: iconRect)
        }.cgImage
    }

    /// 图标 + 文字：横向药丸，左边橙色图标，右边白色音量值。
    private static func renderIconWithText(symbol: UIImage, text: String, format: UIGraphicsImageRendererFormat) -> CGImage? {
        let height: CGFloat = 160
        let iconSide: CGFloat = 96
        let paddingX: CGFloat = 28
        let gap: CGFloat = 12
        let font = UIFont.systemFont(ofSize: 64, weight: .bold)
        let textSize = (text as NSString).size(withAttributes: [.font: font])
        let width = paddingX + iconSide + gap + textSize.width + paddingX

        return UIGraphicsImageRenderer(size: CGSize(width: width, height: height), format: format).image { _ in
            let background = CGRect(x: 0, y: 0, width: width, height: height)
            UIColor.black.withAlphaComponent(0.6).setFill()
            UIBezierPath(roundedRect: background, cornerRadius: height * 0.5).fill()

            let iconRect = CGRect(x: paddingX, y: (height - iconSide) / 2, width: iconSide, height: iconSide)
            let config = UIImage.SymbolConfiguration(pointSize: iconSide, weight: .bold)
            symbol.withConfiguration(config)
                .withTintColor(.systemOrange, renderingMode: .alwaysOriginal)
                .draw(in: iconRect)

            let textRect = CGRect(x: paddingX + iconSide + gap, y: (height - textSize.height) / 2,
                                  width: textSize.width, height: textSize.height)
            let attrs: [NSAttributedString.Key: Any] = [.font: font, .foregroundColor: UIColor.white]
            (text as NSString).draw(in: textRect, withAttributes: attrs)
        }.cgImage
    }

    /// 微信消息：横向药丸，左边橙色气泡图标，右边「发送者（橙色加粗）+ 正文（白色）」，超长截断。
    static func renderMessage(title: String, body: String) -> CGImage? {
        guard !body.isEmpty else { return nil }
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = false

        let height: CGFloat = 160
        let iconSide: CGFloat = 96
        let paddingX: CGFloat = 28
        let gap: CGFloat = 12
        let maxTextWidth: CGFloat = 900
        let titleFont = UIFont.systemFont(ofSize: 52, weight: .bold)
        let bodyFont = UIFont.systemFont(ofSize: 52, weight: .regular)

        let fullText = title.isEmpty ? body : (title + "  " + body)
        let fullSize = (fullText as NSString).size(withAttributes: [.font: titleFont])
        let textWidth = min(fullSize.width, maxTextWidth)
        let width = paddingX + iconSide + gap + textWidth + paddingX

        return UIGraphicsImageRenderer(size: CGSize(width: width, height: height), format: format).image { _ in
            let background = CGRect(x: 0, y: 0, width: width, height: height)
            UIColor.black.withAlphaComponent(0.6).setFill()
            UIBezierPath(roundedRect: background, cornerRadius: height * 0.5).fill()

            let iconRect = CGRect(x: paddingX, y: (height - iconSide) / 2, width: iconSide, height: iconSide)
            let config = UIImage.SymbolConfiguration(pointSize: iconSide, weight: .bold)
            UIImage(systemName: "bubble.left.fill")?
                .withConfiguration(config)
                .withTintColor(.systemOrange, renderingMode: .alwaysOriginal)
                .draw(in: iconRect)

            let textRect = CGRect(x: paddingX + iconSide + gap, y: (height - fullSize.height) / 2,
                                  width: textWidth, height: fullSize.height)
            let attrs = NSMutableAttributedString()
            if !title.isEmpty {
                attrs.append(NSAttributedString(string: title + "  ",
                                                attributes: [.font: titleFont, .foregroundColor: UIColor.systemOrange]))
            }
            attrs.append(NSAttributedString(string: body,
                                            attributes: [.font: bodyFont, .foregroundColor: UIColor.white]))
            let paragraph = NSMutableParagraphStyle()
            paragraph.lineBreakMode = .byTruncatingTail
            attrs.addAttribute(.paragraphStyle, value: paragraph,
                               range: NSRange(location: 0, length: attrs.length))
            attrs.draw(in: textRect)
        }.cgImage
    }
}
