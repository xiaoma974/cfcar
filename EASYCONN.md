# 春风 EasyConn 输出项（基于 1.3 内核，小马修改）

> 当前版本：CarWithin 1.3（小马修改版，版本号 1.3.0），从 1.2.0 修改版一路移植而来。
> 最早在官方 1.0.6 上做最小移植，后经 1.1.1、1.2.0 迭代，现为完整移植版本。

## 做了什么

在「当前输出」里新增 **春风 EasyConn(小马修改)**，位置紧跟「浏览器」之后。

它完全走独立的小马输出端 `CfMotoEasyConnOutput`（`App/XIAOMA*.swift` 整套），**不经过官方 5 寸 / 6.2 寸的 `CfmotoOutput` 通路**。官方线路原样保留，互不影响。

## 当前包含的功能

1. **输出模式**：`HeadUnitOutput.cfmotoEasyConn = 203`，菜单只保留 5 项（浏览器 / 春风 EasyConn / CarLife / CarLink / AirPlay）。
2. **画面参数面板**（EasyConn 输出设置页）：
   - 码率 / 帧率 / 关键帧间隔 / 编码档位（Baseline/Main/High）/ 画质优先
   - 静止发 P 帧 / 静止补帧（静止判定/补帧码率上限/补帧画质/最小节省）
   - 缓存深度 / 等关键帧上限 / 强制全关键帧 / 内容缩放
   - 固定画布 / 启动等待画布 / 连不上自动停止
3. **连接诊断**：端口测试（探测 10930）、测试图案、扫描车机。
4. **车把按键**（音量键映射为功能键）。
5. **蓝牙遥控 / BSD 盲区雷达**：底层能力保留，菜单已屏蔽（需要时再放开）。
6. **日志**：内存环（设置页）+ 文件 + 网页 `:10950`，三处同源。
7. **车辆名称**：默认 CFMOTO；**车辆按钮图标**：摩托车符号。
8. **关于页「检查更新」**：跳转夸克网盘。

## 隔离开关

`ReceiverConfiguration.cfmotoTuned`（1 个 Bool）是唯一隔离开关：

```swift
if configuration.cfmotoTuned {
    cfmotoEasyConn.start(...) / append(...)   // 小马输出
} else {
    cfmoto5 / cfmoto62 输出                    // 官方原样
}
```

## 关键实现文件

- 链路：`XIAOMAEasyConnLink` / `XIAOMALinkSession` / `XIAOMAControlChannelHandler` / `XIAOMAMediaChannelHandler`
- 视频源：`XIAOMACfMotoVideoSource`（解码→letterbox→编码）
- 编解码：`XIAOMAEasyConnH264Encoder` / `XIAOMAEasyConnH264Decoder`
- 输出/面板/调参：`XIAOMACfMotoEasyConnOutput` / `XIAOMACfMotoEasyConnLink` / `XIAOMACfMotoEasyConnPanel` / `XIAOMACfMotoTuning`
- 日志：`XIAOMACfMotoLogStore` / `XIAOMACfMotoLogServer` / `XIAOMACrashCatcher`
- 周边：`XIAOMABsdRadarBLE` / `XIAOMAHandlebarProbe` / `XIAOMARemoteKeypadBLE`

## 编译验证

- 1.2.0 修改版：CI `BUILD SUCCEEDED`（版本 1.0.90 / 1.2.0），IPA 含 MFI 证书。
- 1.3 修改版：代码移植 + 工程生成 + 静态检查完成，CI 因 GitHub macOS runner 容量受限排队超时，需等 runner 恢复或本地编译。

本机编译：

```sh
python3 Tools/generate_project.py
xcodebuild -project TDSCarKit.xcodeproj -scheme TDSCarKit \
  -configuration Release -sdk iphoneos CODE_SIGNING_ALLOWED=NO -derivedDataPath build
```
