# EasyConn 移植清单（相对 1.3 基线）

> 用途：当原作者发布 1.4 时，照着这份清单把「春风 EasyConn」整体移植过去。
> 基线：CarWithin-main1.3y原版（879 个文件）→ CarWithin-main1.3y修改版。

## 一、结论

| 类型 | 数量 | 移植动作 |
|---|---|---|
| A 新增文件 | 66 | 60 个 Swift + 1 个 CI + 2 个证书 + 3 个文档，直接拷贝 |
| M 修改文件 | 5 | 都是小改动/加分支（见第三节），diff 合并即可 |
| D 删除文件 | **0** | 不删任何 1.3 原有文件 |

唯一隔离开关是 `ReceiverConfiguration.cfmotoTuned`（1 个 Bool）。5 寸 / 6.2 寸（`CfmotoOutput`）路径原样保留。

**约束**：不修改 `Package.swift`、`Tools/generate_project.py`、`App/CfmotoOutput.swift`。工程由 `generate_project.py` 全量 glob `App/*.swift` 生成，新文件拷进去自动进构建。

---

## 二、66 个新增文件（直接拷贝）

### A1 · 链路核心（EasyConn 的 OpenCfMotoCore 栈，带 XIAOMA 前缀）
```
XIAOMAEasyConnLink.swift  XIAOMALinkSession.swift  XIAOMALinkOptions.swift  XIAOMALinkTypes.swift
XIAOMALinkSessionContext.swift  XIAOMALinkStatsTracker.swift
XIAOMAPOSIXTransport.swift  XIAOMATransport.swift  XIAOMAInterfaceAddresses.swift
XIAOMAClientInfo.swift  XIAOMAControlChannelHandler.swift  XIAOMAMediaChannelHandler.swift
XIAOMAMediaMessage.swift  XIAOMAConfigCapture.swift  XIAOMAHuTimeSync.swift
XIAOMAPxcCmd.swift  XIAOMAPxcFrame.swift  XIAOMAPxcFrameTrace.swift  XIAOMAPxcTouchFrame.swift
XIAOMAPxcProbe.swift  XIAOMAPxcOrgJSON.swift  XIAOMADashProbeClient.swift
```

### A2 · 车型画像 / QR / 触控
```
XIAOMABikeProfile.swift  XIAOMABikeProfileSelection.swift  XIAOMABikeQR.swift  XIAOMABikeQRParser.swift
XIAOMAGhostTouchFilter.swift
```

### A3 · 签名 / 日志
```
XIAOMAPureSwiftHuidSigner.swift  XIAOMARSAKeyMaterial.swift  XIAOMARSABigUInt.swift
XIAOMALog.swift  XIAOMALogRedactor.swift  XIAOMAProblemReport.swift  XIAOMACrashCatcher.swift
```

### A4 · 视频管线
```
XIAOMACfMotoVideoSource.swift  XIAOMAEasyConnH264Encoder.swift  XIAOMAEasyConnH264Decoder.swift
XIAOMAFrameQueue.swift  XIAOMAVideoTypes.swift  XIAOMAH264SPS.swift  XIAOMAOcmAnnexB.swift
```

### A5 · 契约 / 工具
```
XIAOMASettingsTypes.swift  XIAOMAByteIO.swift  XIAOMAOrderedJSON.swift  XIAOMAAsync.swift
XIAOMAAppJvmText.swift  XIAOMALanPortScanner.swift
```

### A6 · EasyConn 适配层（App 层）
```
XIAOMACfMotoEasyConnLink.swift   # 引擎（推流 + 探测 + 状态 + onProbeFailed）
XIAOMACfMotoEasyConnOutput.swift # 适配（start/append/分辨率查询/日志网页/叠加）
XIAOMACfMotoEasyConnPanel.swift  # 设置面板（画面参数 + 连不上自动停 + 日志）
XIAOMACfMotoTuning.swift         # 参数持久化（码率/帧率/画布/超时/画质优先等）
XIAOMACfMotoLogStore.swift       # 文件日志环
XIAOMACfMotoLogServer.swift      # :10950 日志网页
```

### A7 · 周边（车把按键 / 蓝牙遥控 / BSD 雷达）
```
XIAOMAHandlebarProbe.swift  XIAOMAHandlebarMapping.swift  XIAOMAHandlebarToastOverlay.swift
XIAOMARemoteKeypadBLE.swift  XIAOMARemoteKeyMapping.swift
XIAOMABsdRadarBLE.swift  XIAOMABsdRadarOverlay.swift
```

### A8 · CI / 证书 / 文档
```
.github/workflows/ios.yml         # 版本号 1.3.0 BUILD 130
offline-mfi/certificate.p7b       # 临时 MFI 证书
offline-mfi/identity.pk8
EASYCONN.md  EASYCONN-PORT.md  EASYCONN-TUNING-PLAN.md
```

---

## 三、5 个修改文件（diff 合并）

| 文件 | 改动 | 内容 |
|---|---|---|
| `App/AppDelegate.swift` | +7 | `didFinishLaunching` 里加 `CrashCatcher.install()` |
| `App/ReceiverConfiguration.swift` | +2 | 加 `var cfmotoTuned = false` |
| `App/CarPlayMediaSession.swift` | +13 | 媒体键唤醒 workaround（`RemoteKeypadBLE.mediaWakeEnabled` 时） |
| `App/NativeReceiver.swift` | +32 | 加 `cfmotoEasyConn` + `easyConnOutput`/`onEasyConnLog`/`appendEasyConnLog`/`setBsdRadarOverlay`/`setHandlebarToast`；start/append/stop 走 `cfmotoTuned` 分支 |
| `App/ReceiverViewController.swift` | +900 | 唯一大改动：enum case + 菜单 5 项 + 面板 + 等画布启动 + 实时读数 + 车把按键/蓝牙遥控/BSD 雷达 + 前后台 + 设置页 case + 检查更新跳夸克 |

---

## 四、移植步骤（1.4 出来时）

1. **拷贝**：把第二、三节的 60 个 `XIAOMA*.swift` 拷进 1.4 的 `App/`；`ios.yml`、证书、文档按需。
2. **合并**：5 个文件逐个打补丁。`ReceiverViewController` 按关键字定位：`cfmotoEasyConn` / `cfmotoTuned` / `easyConnPanel` / `pendingCarPlayStart` / `EasyConn`。
3. **注意 1.4 的变化**：
   - enum 名（1.2→1.3 是 `HeadUnitOutput`，1.4 可能再改）；
   - `receiver.onListening` 签名（1.2 是 `{ port in }`，1.3 是 `{ port, prepared in }`，1.4 可能再变）；
   - 启动闸门 `gate`/`preparedSource`/`startSource`（1.3 新增的 CarLink 机制，EasyConn 的等画布 fire 里要复用 `gate.listenerReady`）。
4. **跑 CI**：`generate_project.py` 自动 glob 新文件，构建验证。
5. **不删任何文件**。

---

## 五、风险与注意

- **唯一需要人工判断的合并点**：`ReceiverViewController.swift`（尤其 `planDisplay`、`onListening` 启动流程、`stop()`、`backgrounded()`、`configureSettingsControls` 的 brands 分组）、`NativeReceiver.swift`。我们的改动都是「加分支」式最小侵入，但 1.4 如果重构了启动流程，需要重新适配。
- **菜单 5 项**：`menuOrder` 只保留 `.browser, .cfmotoEasyConn, .carLife, .carLinkDirect, .airPlay`；`menuIndex` 改成 `firstIndex ?? 0`（防被屏蔽车型崩溃）；`brands` 分组注释掉。
- **BSD / 蓝牙遥控已屏蔽**：`bsdRadar.start()`、`remoteKeypad.start()`、`bsdRow`、`remoteKeypadRow` 都注释了，1.4 移植时保持注释（需要时再放开）。
- **车辆名称 / 图标**：默认 `CFMOTO`、`motorcycle` 符号，是 1.2→1.3 的定制项，1.4 按需保留或改回。
- **检查更新**：跳夸克网盘 `https://pan.quark.cn/s/51c84e965c2d?pwd=6Aq9`。
