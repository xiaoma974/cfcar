// SPDX-License-Identifier: AGPL-3.0-only
//
// 春风 EasyConn 的输出设置：连接、端口测试、测试图案、日志（内联，不做二级页）、
// 画面参数（手动覆盖）与逐条说明。
//
// 版式照 1.0.83 的 `cfmotoOutputSections()`（提交 17b1c48 那一版：隐藏画质之前），
// 文案逐条搬过来，只把宿主从 `ReceiverViewController` 换成这个独立文件。
//
// 只在「春风 EasyConn」这一项下面出现；春风 5 寸 / 6.2 寸 仍然走上游原来的
// `CfmotoOutput`，看不到这些控件，行为也不变。

import UIKit

extension SettingsRow {
    /// 1.0.6 只有 `.note(UILabel)`；补一个字符串版本，省掉每行都包一个 UILabel。
    static func note(_ text: String) -> Self {
        let label = UILabel()
        label.text = text
        return .note(label)
    }
}

final class CfMotoEasyConnPanel {
    /// 只弱引用：面板的生命周期跟着设置页，输出跟着接收器。
    weak var output: CfMotoEasyConnOutput?
    /// 仪表 IP 输入框由设置页提供（那里本来就有）。
    var addressField: UITextField?
    /// 需要整页刷新时调用（探测结果、参数落盘后）。
    var onChange: (() -> Void)?
    /// 分享日志文件时的宿主。
    var presenter: () -> UIViewController? = { nil }
    /// 车把按键入口行，由宿主（ReceiverViewController）注入，插在「测试图案」下方。
    var handlebarRow: SettingsRow?
    /// 蓝牙遥控入口行，由宿主（ReceiverViewController）注入，插在「车把按键」下方。
    var remoteKeypadRow: SettingsRow?
    /// BSD 盲区雷达入口行，由宿主（ReceiverViewController）注入，插在「蓝牙遥控」下方。
    var bsdRow: SettingsRow?
    /// 画面参数入口行，由宿主（ReceiverViewController）注入，插在「测试图案」下方。
    var videoPageRow: SettingsRow?

    private static let authorURL = URL(string: "https://v.douyin.com/O5t53whlfhQ")!
    private static let supportURL = URL(string: "https://qr.alipay.com/fkx10645kpvdtzpiis4zzac")!
    private static let tutorialURL = URL(string: "https://v.douyin.com/k1PvmQL1BVo/")!

    private let portField: UITextField = {
        let field = UITextField()
        field.keyboardType = .numberPad
        field.textAlignment = .right
        field.placeholder = "10930"
        field.returnKeyType = .done
        field.inputAccessoryView = CfMotoEasyConnPanel.keyboardToolbar(for: field)
        return field
    }()

    private let bitrateField = CfMotoEasyConnPanel.numberField("5.0", decimal: true)
    private let fpsField = CfMotoEasyConnPanel.numberField("20", decimal: false)
    private let keyframeField = CfMotoEasyConnPanel.numberField("1.0", decimal: true)
    private let qualityPrioritySwitch = UISwitch()
    private let canvasWaitField = CfMotoEasyConnPanel.numberField("4", decimal: false)
    private let canvasField = CfMotoEasyConnPanel.plainField("1024*512")
    private let profileMenu = ChoiceMenu(items: CfMotoEncodeProfile.allCases.map(\.title))
    // 硬件解码暂时禁用（写死软解），开关先注释掉。
    // private let hardwareDecodeSwitch = UISwitch()
    private let staticPadSwitch = UISwitch()
    private let pFrameSwitch = UISwitch()
    private let allIntraSwitch = UISwitch()
    private let bufferDepthField = CfMotoEasyConnPanel.numberField("6", decimal: false)
    private let idrWaitField = CfMotoEasyConnPanel.numberField("2.0", decimal: true)
    private let staticIdleField = CfMotoEasyConnPanel.numberField("0.35", decimal: true)
    private let staticPadSavingField = CfMotoEasyConnPanel.numberField("30", decimal: false)
    private let staticPadMaxField = CfMotoEasyConnPanel.numberField("0.8", decimal: true)
    private let staticPadQualityField = CfMotoEasyConnPanel.numberField("0.15", decimal: true)
    private let connectTimeoutField = CfMotoEasyConnPanel.numberField("5", decimal: false)
    private let contentScaleSlider = UISlider()
    private let contentScaleLabel = UILabel()

    /// 日志直显在这里（不做二级页面）。
    private let logView: UITextView = {
        let view = UITextView()
        view.isEditable = false
        view.isSelectable = true
        view.font = .monospacedSystemFont(ofSize: 11, weight: .regular)
        view.textColor = .label
        view.backgroundColor = .secondarySystemBackground
        view.layer.cornerRadius = 10
        view.clipsToBounds = true
        view.textContainerInset = UIEdgeInsets(top: 8, left: 8, bottom: 8, right: 8)
        view.heightAnchor.constraint(equalToConstant: 220).isActive = true
        return view
    }()

    /// BSD 盲区雷达 BLE 状态已移到独立页面（bsdRadarPage），这里不再占用面板顶部。

    /// 设备信息框（软件版本 / iOS 版本 / Wi-Fi 名 / 本机 IP）：和日志框同样式，只读、可复制。
    private let infoBox: UITextView = {
        let view = UITextView()
        view.isEditable = false
        view.isSelectable = true
        view.isScrollEnabled = false
        view.font = .monospacedSystemFont(ofSize: 11, weight: .regular)
        view.textColor = .label
        view.backgroundColor = .secondarySystemBackground
        view.layer.cornerRadius = 10
        view.clipsToBounds = true
        view.textContainerInset = UIEdgeInsets(top: 8, left: 8, bottom: 8, right: 8)
        return view
    }()

    private var probeText = CWL("未测试")
    private var probePassed = false
    /// 局域网扫描的结果，直接显示在按钮上（按钮标题下方那行说明）。
    private var scanText = CWL("未扫描")
    private var scanRunning = false
    private var logTimer: Timer?

    init() {
        for field in [bitrateField, fpsField, keyframeField, canvasWaitField,
                      canvasField,
                      bufferDepthField, idrWaitField, staticIdleField, staticPadSavingField,
                      staticPadMaxField, staticPadQualityField, connectTimeoutField] {
            field.addTarget(self, action: #selector(commitTuning), for: .editingDidEnd)
            field.addTarget(self, action: #selector(commitTuning), for: .editingDidEndOnExit)
        }
        portField.addTarget(self, action: #selector(commitPort), for: .editingDidEnd)
        portField.addTarget(self, action: #selector(commitPort), for: .editingDidEndOnExit)
        for toggle in [qualityPrioritySwitch, staticPadSwitch, allIntraSwitch, pFrameSwitch] {
            toggle.addTarget(self, action: #selector(commitTuning), for: .valueChanged)
        }
        profileMenu.addAction(UIAction { [weak self] _ in self?.commitTuning() }, for: .valueChanged)
        contentScaleSlider.minimumValue = 0.5
        contentScaleSlider.maximumValue = 1.0
        contentScaleSlider.value = Float(CfMotoTuning.contentScale)
        contentScaleSlider.addTarget(self, action: #selector(contentScaleChanged), for: .valueChanged)
        contentScaleSlider.addTarget(self, action: #selector(contentScaleSaved), for: [.touchUpInside, .touchUpOutside])
        updateContentScaleLabel()
    }

    // MARK: - 页面内容

    func sections() -> [SettingsSection] {
        refreshFields()
        refreshInfoBox()
        refreshLogView()
        startLogTimer()
        let linkRows: [SettingsRow] = [
            addressRow,
            .field(CWL("EasyConn 端口"), portField, placeholder: "10930"),
            .field(CWL("连不上自动停止（分钟，0 关）"), connectTimeoutField, placeholder: "5"),
            .note(CWL("从启动开始计时：车机一直没连上（或掉线后一直没恢复）超过这个时间，就自动停止 CarPlay。只对春风 EasyConn 生效。")),
            .action(scanTitle, icon: scanIcon, detail: { [weak self] in self?.scanText }) { [weak self] in
                self?.runScan()
            },
            .view(ipHintLabel()),
            .view(contactHintLabel()),
            .action(CWL("端口测试（探测车机）"), icon: ("antenna.radiowaves.left.and.right", .systemGreen),
                    detail: { [weak self] in self?.probeText }) { [weak self] in
                self?.runProbe()
            },
            .action(testPatternTitle, icon: testPatternIcon, detail: { [weak self] in self?.testPatternDetail }) { [weak self] in
                self?.toggleTestPattern()
            },
        ] + (videoPageRow.map { [$0] } ?? [])

        let optionalRows: [SettingsRow] = (handlebarRow.map { [$0] } ?? [])
            + (remoteKeypadRow.map { [$0] } ?? [])
            + (bsdRow.map { [$0] } ?? [])

        let logInfoRow: [SettingsRow] = [.view(infoBox)]

        let logRows: [SettingsRow] = [
            .view(logView),
            .action(CWL("浏览器打开实时日志"), icon: ("safari", .systemBlue),
                    detail: { [weak self] in self?.logURLText }) { [weak self] in
                self?.openLogPage()
            },
            .action(CWL("分享日志文件"), icon: ("square.and.arrow.up", .systemBlue)) { [weak self] in
                self?.shareLog()
            },
            .action(CWL("复制日志"), icon: ("doc.on.doc", .systemBlue)) { [weak self] in
                UIPasteboard.general.string = self?.output?.logDump ?? ""
            },
            .action(CWL("清空日志"), icon: ("trash", .systemGray), destructive: true) { [weak self] in
                self?.output?.store.clear()
                self?.refreshLogView()
            },
        ]

        let creditRows: [SettingsRow] = [
            .view(sponsorHintLabel()),
            .externalLink(CWL("抖音（获取更新）"), icon: ("heart.fill", .systemRed), detail: CWL("关注修改者")) {
                UIApplication.shared.open(Self.authorURL)
            },
            .externalLink(CWL("赞助"), icon: ("cup.and.saucer.fill", .systemOrange), detail: CWL("请修改者喝瑞幸")) {
                UIApplication.shared.open(Self.supportURL)
            },
            .externalLink(CWL("使用教程"), icon: ("book.fill", .systemBlue), detail: CWL("抖音视频")) {
                UIApplication.shared.open(Self.tutorialURL)
            },
        ]

        let connectionRows: [SettingsRow] = linkRows + optionalRows + logInfoRow + creditRows + logRows

        return [
            SettingsSection("春风 EasyConn（MotoPlay）", connectionRows),
        ]
    }

    /// 画面参数二级页面：从首页移入，避免首页过长。
    func videoSections() -> [SettingsSection] {
        refreshFields()
        let staticPadRows: [SettingsRow] = staticPadSwitch.isOn ? [
            .field(CWL("静止判定（秒）"), staticIdleField, placeholder: "0.35"),
            .field(CWL("补帧码率上限（Mbps）"), staticPadMaxField, placeholder: "2.0"),
            .field(CWL("补帧画质（0.05–0.5）"), staticPadQualityField, placeholder: "0.35"),
            .field(CWL("补帧最小节省（%）"), staticPadSavingField, placeholder: "10"),
        ] : []

        let videoParamRows: [SettingsRow] = [
            .field(CWL("码率（Mbps）"), bitrateField, placeholder: "5"),
            .field(CWL("帧率上限（10–40）"), fpsField, placeholder: "20"),
            .field(CWL("关键帧间隔（秒）"), keyframeField, placeholder: "1.0"),
            .control(CWL("画质优先（不管码率）"), qualityPrioritySwitch),
            .control(CWL("静止画面发 P 帧（省流量）"), pFrameSwitch),
            .control(CWL("静止画面用轻量补帧"), staticPadSwitch),
        ] + staticPadRows + [
            .field(CWL("启动等待画布（秒）"), canvasWaitField, placeholder: "4"),
            .field(CWL("固定画布（留空跟随车机）"), canvasField, placeholder: "1024*512"),
            .control(CWL("编码档位"), profileMenu),
            // .control(CWL("硬件解码优先（省 CPU）"), hardwareDecodeSwitch),
            .field(CWL("缓存深度（帧）"), bufferDepthField, placeholder: "6"),
            .field(CWL("等关键帧上限（秒）"), idrWaitField, placeholder: "2.0"),
            .control(CWL("强制全关键帧"), allIntraSwitch),
            .control(CWL("内容缩放"), contentScaleSlider),
            .note(contentScaleLabel),
            .note("当前：" + CfMotoTuning.summary),
            .action(CWL("恢复默认参数"), icon: ("arrow.counterclockwise", .systemGray), destructive: true) { [weak self] in
                self?.restoreDefaults()
            },
        ]

        let videoHelpRows: [SettingsRow] = [
            .note(CWL("码率：画面的清晰度。越大越清楚，也越费流量，一般 5 就够。")),
            .note(CWL("帧率：每秒显示多少张画面。20 就很流畅，调高更费流量还没什么用。")),
            .note(CWL("关键帧间隔：每隔几秒传一张完整画面当「基准」。数字越小，断线后恢复越快，但越费流量。不动它就行。")),
            .note(CWL("画质优先：开 = 用最高画质编码、不受码率限制（码率可能飙很高，画面最清晰）；关 = 按码率控制（默认）。")),
            .note(CWL("静止发 P 帧：画面不动时也能大幅省流量（比补帧更省、还不糊）。车机显示正常就保持打开；花屏或卡住再关掉。")),
            .note(CWL("静止补帧：备用的省流开关（上面 P 帧关掉时才生效）：画面不动时传一张稍糊的小图来省流量。")),
            .note(CWL("静止判定：画面几秒不动就算「静止」（只有开补帧时才用得上）。")),
            .note(CWL("补帧码率上限：补帧小图最多用多少清晰度。调高静止更清楚，但更费流量。")),
            .note(CWL("补帧画质：补帧小图的清晰度。越大越清楚，也越费流量。")),
            .note(CWL("补帧最小节省：补帧小图得省下多少流量才值得用。默认 10 就行，不用动。")),
            .note(CWL("等待画布：开机时最多等车机几秒来报屏幕尺寸。只有开机画面老糊才调大，一般不用动。")),
            .note(CWL("固定画布：填「宽*高」（比如 1024*512），星号用键盘输入；留空 = 自动跟车机走。只有画面比例不对或糊了，才填车机的真实分辨率。改完需停止再启动 CarPlay 生效。")),
            .note(CWL("编码档位：Baseline 兼容最稳（老车机用）；Main 均衡；High 最省流量（春风车机实测支持）。正常选 High，花屏再退回 Baseline。")),
            // .note(CWL("硬件解码优先：开 = 用系统硬解省电省 CPU，但锁屏/后台可能被系统收回后自动切回软解；关 = 全程软解最稳（默认）。")),
            .note(CWL("缓存深度：画面缓存几帧。默认 6 是均衡值，不用动。")),
            .note(CWL("等关键帧上限：画面卡住后最多用旧画面撑几秒才刷新。默认 2 秒就行。")),
            .note(CWL("全关键帧：每一帧都是完整画面，不怕丢帧、不怕花屏，但流量翻倍。开启后「静止发 P 帧」「静止补帧」都不再生效。链路正常就不用开。")),
            .note(CWL("内容缩放：画面四周留黑边，避免圆形屏幕把边缘裁掉。方屏保持 100% 不用动。")),
        ]

        let videoRows: [SettingsRow] = videoParamRows + videoHelpRows

        return [
            SettingsSection(CWL("画面参数（手动覆盖）"), videoRows),
        ]
    }

    private var addressRow: SettingsRow {
        guard let addressField else { return .note(CWL("缺少仪表 IP 输入框")) }
        return .field(CWL("车机 IP 地址"), addressField, placeholder: "192.168.0.1")
    }

    private var testPatternTitle: String {
        output?.testPatternEnabled == true ? CWL("停止测试图案") : CWL("启动测试图案")
    }

    private var testPatternIcon: (String, UIColor) {
        output?.testPatternEnabled == true ? ("stop.fill", .systemRed) : ("play.fill", .systemGreen)
    }

    private var testPatternDetail: String? {
        probePassed ? nil : CWL("先通过端口测试")
    }

    private var scanTitle: String {
        scanRunning ? CWL("扫描局域网设备（扫描中…）") : CWL("扫描局域网设备")
    }

    private var scanIcon: (String, UIColor) {
        scanRunning ? ("hourglass", .systemOrange) : ("magnifyingglass", .systemBlue)
    }

    private var logURLText: String {
        output?.logURL ?? CWL("未连接 Wi-Fi")
    }

    // MARK: - 端口 / 测试图案

    @objc private func commitPort() {
        let raw = (portField.text ?? "").trimmingCharacters(in: .whitespaces)
        let value = UInt16(raw) ?? 10930
        CfMotoEasyConnOutput.probePort = value == 0 ? 10930 : value
        refreshFields()
        onChange?()
    }

    // MARK: - 局域网扫描

    private func runScan() {
        guard !scanRunning else { return }
        scanRunning = true
        let port = CfMotoEasyConnOutput.probePort
        scanText = CWL("扫描中…（探测 \(port) 端口，约 1–3 秒）")
        onChange?()
        output?.log(CWL("开始扫描局域网：本机所在网段，探测 \(port) 端口"))
        LanPortScanner.scan(port: port) { [weak self] outcome in
            guard let self else { return }
            self.scanRunning = false
            self.applyScan(outcome, port: port)
            self.onChange?()
        }
    }

    /// 扫到的第一台直接填进「车机 IP 地址」，并走 1.0.6 原来的保存路径落盘。
    private func applyScan(_ outcome: LanPortScanner.Outcome, port: UInt16) {
        let seconds = String(format: "%.1f", outcome.seconds)
        if let failure = outcome.failure {
            scanText = failure
            output?.log(CWL("扫描未进行：\(failure)"))
            return
        }
        guard !outcome.open.isEmpty else {
            // 整个网段都「连都连不上」，基本是 iOS 的「本地网络」权限没给，而不是车机没开。
            if outcome.unreachable >= max(1, outcome.scanned * 9 / 10) {
                scanText = CWL("整个网段都连不上：检查「设置 › CarWithin › 本地网络」是否允许")
                output?.log(CWL("扫描 \(outcome.network)：\(outcome.unreachable)/\(outcome.scanned) 台连不上，疑似没有本地网络权限（\(seconds)s）"))
                return
            }
            scanText = CWL("\(outcome.scanned) 台里没有开 \(port) 的设备（\(seconds)s）")
            output?.log(CWL("扫描 \(outcome.network)：\(outcome.scanned) 台都没有开 \(port) 端口（\(seconds)s）"))
            return
        }
        let chosen = outcome.open[0]
        addressField?.text = chosen
        // `saveHeadUnitOutput` 是 1.0.6 自己的保存入口（写 UserDefaults 的 cfmotoAddress）。
        addressField?.sendActions(for: .editingDidEnd)
        probeText = CWL("未测试")
        probePassed = false
        if outcome.open.count == 1 {
            scanText = CWL("扫描到 \(chosen)，已填入车机 IP（\(seconds)s）")
        } else {
            let all = outcome.open.joined(separator: "、")
            scanText = CWL("扫描到 \(outcome.open.count) 台（\(all)），已填入 \(chosen)")
        }
        output?.log(CWL("扫描 \(outcome.network)：开 \(port) 的设备 \(outcome.open.joined(separator: "、"))，已填入 \(chosen)（\(seconds)s）"))
    }

    /// 地址留空时用本机当前 Wi-Fi 的网关（春风仪表热点固定把仪表放在 .1）。
    /// 与投屏路径 `NativeReceiver` 里的 fallback 一致，footer 文案也承诺了这一点。
    private func effectiveHost() -> String {
        let raw = (addressField?.text ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        if !raw.isEmpty { return raw }
        if let local = ReceiverConfiguration.wifiIPv4Address(),
           let gateway = PxcConnection.gateway(for: local) {
            return gateway
        }
        return ""
    }

    private func runProbe() {
        output?.ensureLogServer()
        probeText = CWL("探测中…")
        onChange?()
        let host = effectiveHost()
        // 一步两段：先探测 10930；车机应答之后再拉链路，要它的分辨率。
        output?.probeThenQueryCanvas(host: host, port: CfMotoEasyConnOutput.probePort,
                                     progress: { [weak self] step in
            guard let self else { return }
            self.probeText = step
            self.onChange?()
        }) { [weak self] message, ok in
            guard let self else { return }
            self.probeText = message
            self.probePassed = ok
            self.onChange?()
        }
    }

    private func toggleTestPattern() {
        guard probePassed || output?.testPatternEnabled == true else {
            probeText = CWL("先点「端口测试」，通过了才能开测试图案")
            onChange?()
            return
        }
        // 1.0.83 的做法：测试图案自己起一条链路，不依赖 CarPlay 是否在跑。
        let host = effectiveHost()
        output?.toggleTestPattern(host: host, port: CfMotoEasyConnOutput.probePort)
        onChange?()
    }

    // MARK: - 日志

    private func startLogTimer() {
        output?.ensureLogServer()
        guard logTimer == nil else { return }
        let timer = Timer(timeInterval: 1.0, repeats: true) { [weak self] _ in
            guard let self else { return }
            guard self.logView.window != nil else {
                self.logTimer?.invalidate()
                self.logTimer = nil
                return
            }
            self.refreshInfoBox()
            self.refreshLogView()
        }
        RunLoop.main.add(timer, forMode: .common)
        logTimer = timer
    }

    private func refreshLogView() {
        // 1.0.83 的面板日志就是日志环原文（`store.text`），不带诊断表头，方便和车边截图对照。
        let body = output?.store.text ?? ""
        guard logView.text != body else { return }
        let offset = logView.contentOffset
        logView.text = body
        logView.contentOffset = offset
    }

    // MARK: - 设备信息框

    /// 四行固定内容，跟着日志每秒刷一次：换 Wi-Fi、掉网、切热点能立刻看出来。
    private func refreshInfoBox() {
        let info = Bundle.main.infoDictionary
        let version = info?["CFBundleShortVersionString"] as? String ?? "?"
        let build = info?["CFBundleVersion"] as? String ?? "?"
        let name = info?["CFBundleDisplayName"] as? String
            ?? info?["CFBundleName"] as? String
            ?? "CarWithin"
        let body = [
            alignedRow("软件版本", "\(name) \(version) (\(build))"),
            alignedRow("iOS 版本", UIDevice.current.systemVersion),
            alignedRow("Wi-Fi", currentWiFiText),
            alignedRow("本地 IP", ReceiverConfiguration.wifiIPv4Address() ?? "未连接 Wi-Fi"),
        ].joined(separator: "\n")
        guard infoBox.text != body else { return }
        let offset = infoBox.contentOffset
        infoBox.text = body
        infoBox.contentOffset = offset
    }

    private func ipHintLabel() -> UILabel {
        let label = UILabel()
        label.numberOfLines = 0
        let warning = CWL("端口测试前 关闭春风官方APP后台")
        let body = CWL("春风车机IP默认为192.168.0.1或192.168.49.1\n端口测试不通过请尝试更换车机IP")
        let full = warning + "\n" + body
        let attr = NSMutableAttributedString(string: full, attributes: [
            .font: UIFont.preferredFont(forTextStyle: .footnote),
            .foregroundColor: UIColor.systemOrange
        ])
        let range = (full as NSString).range(of: warning)
        attr.addAttribute(.font, value: UIFont.preferredFont(forTextStyle: .title3), range: range)
        attr.addAttribute(.foregroundColor, value: UIColor.magenta, range: range)
        label.attributedText = attr
        return label
    }

    private func sponsorHintLabel() -> UILabel {
        let label = UILabel()
        label.text = CWL("下方赞助跟关注的是修改者150SCF小马   原作者抖音@小米周")
        label.font = .preferredFont(forTextStyle: .body)
        label.textColor = .systemBlue
        label.numberOfLines = 0
        return label
    }

    private func contactHintLabel() -> UILabel {
        let label = UILabel()
        label.text = CWL("西安的车友使用有问题，可以私聊我，方便我来排查问题")
        label.font = .preferredFont(forTextStyle: .title2)
        label.textColor = .systemPink
        label.numberOfLines = 0
        return label
    }

    /// Wi-Fi 名用预设里填的那个：系统 SSID 需要定位授权 + wifi-info 权限，侧载签名读不到，
    /// 所以这里不再尝试读系统名称。
    private var currentWiFiText: String {
        "\(WiFiPresetStore.selected()?.ssid ?? "未设置")（预设）"
    }

    /// 等宽字体下的对齐：中日韩字符按两格算，标签右侧补空格，让四行的值从同一列开始。
    private func alignedRow(_ label: String, _ value: String) -> String {
        var cells = 0
        for scalar in label.unicodeScalars {
            let v = scalar.value
            let wide = (v >= 0x1100 && v <= 0x115F) || (v >= 0x2E80 && v <= 0xA4CF)
                || (v >= 0xAC00 && v <= 0xD7A3) || (v >= 0xF900 && v <= 0xFAFF)
                || (v >= 0xFE30 && v <= 0xFE6F) || (v >= 0xFF00 && v <= 0xFF60)
                || (v >= 0xFFE0 && v <= 0xFFE6)
            cells += wide ? 2 : 1
        }
        return label + String(repeating: " ", count: max(1, 9 - cells)) + value
    }

    private func openLogPage() {
        guard let url = output?.logURLValue else {
            // 1.0.83 把这一句也写进 EasyConn 日志，车边排查时能看到当时为什么打不开。
            output?.log(CWL("日志服务地址未知：请先连接 Wi-Fi"))
            probeText = CWL("先连上 Wi-Fi，或在本机直接用浏览器打开 127.0.0.1:\(CfMotoLogServer.defaultPort)")
            onChange?()
            return
        }
        UIApplication.shared.open(url)
    }

    private func shareLog() {
        guard let file = output?.store.fileForSharing(), let host = presenter() else { return }
        let sheet = UIActivityViewController(activityItems: [file], applicationActivities: nil)
        sheet.popoverPresentationController?.sourceView = logView
        sheet.popoverPresentationController?.sourceRect = logView.bounds
        host.present(sheet, animated: true)
    }

    // MARK: - 写参数

    @objc private func contentScaleChanged() {
        CfMotoTuning.contentScale = Double(contentScaleSlider.value)
        updateContentScaleLabel()
    }

    @objc private func contentScaleSaved() {
        let pct = Int((CfMotoTuning.contentScale * 100).rounded())
        output?.log(CWL("内容缩放改为 \(pct)%（下一帧画面即生效）"))
    }

    private func updateContentScaleLabel() {
        let pct = Int((CfMotoTuning.contentScale * 100).rounded())
        contentScaleLabel.text = pct >= 100
            ? CWL("内容占满画布（100%），圆形屏会裁掉四角")
            : CWL("内容占画布 \(pct)%，居中、四周留黑边，圆形屏不裁内容")
        contentScaleLabel.font = .preferredFont(forTextStyle: .footnote)
        contentScaleLabel.textColor = .secondaryLabel
        contentScaleLabel.numberOfLines = 0
    }

    /// 即时生效的画面参数快照：只有这些字段变化才需要 reloadTuning（重建编码器）。
    private struct ImmediateTuningSnapshot: Equatable {
        var bitrateMbps: Double
        var frameRate: Int
        var keyframeSeconds: Double
        var qualityPriority: Bool
        var encodeProfile: CfMotoEncodeProfile
        // var hardwareDecode: Bool
        var staticPadEnabled: Bool
        var staticPFrame: Bool
        var bufferDepth: Int
        var idrWaitSeconds: Double
        var staticIdleSeconds: Double
        var staticPadMinSavingPct: Int
        var staticPadMaxMbps: Double
        var staticPadQuality: Double
        var allIntra: Bool
    }

    private static func immediateTuningSnapshot() -> ImmediateTuningSnapshot {
        ImmediateTuningSnapshot(
            bitrateMbps: CfMotoTuning.bitrateMbps,
            frameRate: CfMotoTuning.frameRate,
            keyframeSeconds: CfMotoTuning.keyframeSeconds,
            qualityPriority: CfMotoTuning.qualityPriority,
            encodeProfile: CfMotoTuning.encodeProfile,
            // hardwareDecode: CfMotoTuning.hardwareDecode,
            staticPadEnabled: CfMotoTuning.staticPadEnabled,
            staticPFrame: CfMotoTuning.staticPFrame,
            bufferDepth: CfMotoTuning.bufferDepth,
            idrWaitSeconds: CfMotoTuning.idrWaitSeconds,
            staticIdleSeconds: CfMotoTuning.staticIdleSeconds,
            staticPadMinSavingPct: CfMotoTuning.staticPadMinSavingPct,
            staticPadMaxMbps: CfMotoTuning.staticPadMaxMbps,
            staticPadQuality: CfMotoTuning.staticPadQuality,
            allIntra: CfMotoTuning.allIntra
        )
    }

    @objc private func commitTuning() {
        let oldImmediate = Self.immediateTuningSnapshot()

        if let value = number(bitrateField) { CfMotoTuning.bitrateMbps = value }
        if let value = Int((fpsField.text ?? "").trimmingCharacters(in: .whitespaces)) { CfMotoTuning.frameRate = value }
        if let value = number(keyframeField) { CfMotoTuning.keyframeSeconds = value }
        CfMotoTuning.qualityPriority = qualityPrioritySwitch.isOn
        // 下面三个字段只保存、下次启动才生效，不触发编码器重建。
        if let value = number(canvasWaitField) { CfMotoTuning.canvasWaitSeconds = value }
        let rawCanvas = (canvasField.text ?? "").trimmingCharacters(in: .whitespaces)
        if rawCanvas.isEmpty {
            if CfMotoTuning.canvasOverride != nil {
                output?.log(CWL("固定画布已清空，跟随车机"))
            }
            CfMotoTuning.canvasOverride = ""
        } else if CfMotoTuning.parsedCanvas(rawCanvas) == nil {
            output?.log(CWL("固定画布无效（需 宽*高，宽高都 ≥160），未保存：") + rawCanvas)
        } else {
            CfMotoTuning.canvasOverride = rawCanvas
        }
        if CfMotoEncodeProfile.allCases.indices.contains(profileMenu.selectedSegmentIndex) {
            CfMotoTuning.encodeProfile = CfMotoEncodeProfile.allCases[profileMenu.selectedSegmentIndex]
        }
        // CfMotoTuning.hardwareDecode = hardwareDecodeSwitch.isOn
        CfMotoTuning.staticPadEnabled = staticPadSwitch.isOn
        CfMotoTuning.staticPFrame = pFrameSwitch.isOn
        if let value = Int((bufferDepthField.text ?? "").trimmingCharacters(in: .whitespaces)) { CfMotoTuning.bufferDepth = value }
        if let value = number(idrWaitField) { CfMotoTuning.idrWaitSeconds = value }
        if let value = number(staticIdleField) { CfMotoTuning.staticIdleSeconds = value }
        if let value = Int((staticPadSavingField.text ?? "").trimmingCharacters(in: .whitespaces)) {
            CfMotoTuning.staticPadMinSavingPct = value
        }
        if let value = number(staticPadMaxField) { CfMotoTuning.staticPadMaxMbps = value }
        if let value = number(staticPadQualityField) { CfMotoTuning.staticPadQuality = value }
        CfMotoTuning.allIntra = allIntraSwitch.isOn
        if let value = Int((connectTimeoutField.text ?? "").trimmingCharacters(in: .whitespaces)) {
            CfMotoTuning.connectTimeoutMinutes = value
        }

        if Self.immediateTuningSnapshot() != oldImmediate {
            output?.reloadTuning()
        }
        refreshFields()
        onChange?()
    }

    private func restoreDefaults() {
        CfMotoTuning.reset()
        refreshFields()
        output?.reloadTuning()
        onChange?()
    }

    // MARK: - 字段填充

    private func refreshFields() {
        bitrateField.text = trimmed(CfMotoTuning.bitrateMbps, digits: 1)
        fpsField.text = "\(CfMotoTuning.frameRate)"
        keyframeField.text = trimmed(CfMotoTuning.keyframeSeconds, digits: 1)
        qualityPrioritySwitch.isOn = CfMotoTuning.qualityPriority
        canvasWaitField.text = trimmed(CfMotoTuning.canvasWaitSeconds, digits: 0)
        if let size = CfMotoTuning.canvasOverrideSize {
            canvasField.text = "\(size.width)*\(size.height)"
        } else {
            canvasField.text = ""
        }
        profileMenu.selectedSegmentIndex = CfMotoEncodeProfile.allCases.firstIndex(of: CfMotoTuning.encodeProfile) ?? 0
        // hardwareDecodeSwitch.isOn = CfMotoTuning.hardwareDecode
        staticPadSwitch.isOn = CfMotoTuning.staticPadEnabled
        pFrameSwitch.isOn = CfMotoTuning.staticPFrame
        bufferDepthField.text = "\(CfMotoTuning.bufferDepth)"
        idrWaitField.text = trimmed(CfMotoTuning.idrWaitSeconds, digits: 1)
        staticIdleField.text = trimmed(CfMotoTuning.staticIdleSeconds, digits: 2)
        staticPadSavingField.text = "\(CfMotoTuning.staticPadMinSavingPct)"
        staticPadMaxField.text = trimmed(CfMotoTuning.staticPadMaxMbps, digits: 2)
        staticPadQualityField.text = trimmed(CfMotoTuning.staticPadQuality, digits: 2)
        allIntraSwitch.isOn = CfMotoTuning.allIntra
        connectTimeoutField.text = "\(CfMotoTuning.connectTimeoutMinutes)"
        contentScaleSlider.value = Float(CfMotoTuning.contentScale)
        updateContentScaleLabel()
        portField.text = "\(CfMotoEasyConnOutput.probePort)"
    }

    private func trimmed(_ value: Double, digits: Int) -> String {
        var text = String(format: "%.\(digits)f", value)
        while text.contains("."), text.hasSuffix("0") { text.removeLast() }
        if text.hasSuffix(".") { text.removeLast() }
        return text
    }

    private func number(_ field: UITextField) -> Double? {
        let raw = (field.text ?? "").replacingOccurrences(of: ",", with: ".")
        return Double(raw.trimmingCharacters(in: .whitespacesAndNewlines))
    }

    // MARK: - 控件工厂

    private static func numberField(_ placeholder: String, decimal: Bool) -> UITextField {
        let field = plainField(placeholder)
        field.keyboardType = decimal ? .decimalPad : .numberPad
        return field
    }

    private static func plainField(_ placeholder: String) -> UITextField {
        let field = UITextField()
        field.placeholder = placeholder
        field.keyboardType = .asciiCapable
        field.textAlignment = .right
        field.autocorrectionType = .no
        field.autocapitalizationType = .none
        field.returnKeyType = .done
        field.inputAccessoryView = keyboardToolbar(for: field)
        return field
    }

    /// numberPad/decimalPad 没有「完成」键，加一个键盘工具栏：点完成就收起键盘并触发保存。
    private static func keyboardToolbar(for field: UITextField) -> UIToolbar {
        let toolbar = UIToolbar()
        toolbar.sizeToFit()
        let flexible = UIBarButtonItem(barButtonSystemItem: .flexibleSpace, target: nil, action: nil)
        let done = UIBarButtonItem(title: CWL("完成"), style: .done, target: field,
                                   action: #selector(UIResponder.resignFirstResponder))
        toolbar.items = [flexible, done]
        return toolbar
    }
}
