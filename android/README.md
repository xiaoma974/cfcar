# CarWithin Android

**简体中文** · [English](README.en.md) · [CarWithin 项目首页](../README.md)

CarWithin 在同一台 Android 手机上接收系统 CarLife 画面，支持手机预览、触控回传和 Wi-Fi Direct 仪表投屏。

## 下载与安装

当前公开版本为 **1.0.9（构建 4）**。下载 APK 后在手机上打开并按系统提示安装。最低安装目标为 Android 8.0（API 26）。同机 CarLife 还需要手机自带兼容的车联组件，首版以 OPPO Car+ 为测试环境。其他手机、系统版本和 Car+ 版本需要独立验证。 [下载 APK](https://github.com/xmz28/CarWithin/releases/download/android-v1.0.9/CarWithin-Android-1.0.9.apk) · [发布说明](https://github.com/xmz28/CarWithin/releases/tag/android-v1.0.9)

已安装公开 1.0.0 的用户可从「设置 → 关于 → 检查更新」获取 1.0.9，也可以下载本页 APK 直接覆盖安装。1.0.9 可以检查独立 Android Release 和含 Android 清单的双端 Release。点「下载 APK」会打开浏览器，再由 Android 确认安装。

## 开始使用

1. 打开手机 Wi-Fi，让仪表进入其投屏或导航互联模式。
2. 在 CarWithin 首页打开「当前输出」，选择仪表类型，扫描并连接自己的仪表。首次扫描按系统提示授予附近设备或位置权限。
3. 回首页点「启动本机 CarLife」。进入 Car+ 后可回 CarWithin 查看界面或切换全屏。应用会向已连接的仪表发送画面，后续启动也会尝试重连上次成功连接的仪表。
4. 无画面时，从「当前输出」先测试动态测试图。使用结束后，在首页停止 CarLife。

「设置 → 画面帧率」可选 20、30 或 60 FPS，用于本机 CarLife。实际帧率取决于手机和仪表。其他仪表沿用各自的投屏预设。

在「输出设置 → 显示区域」可以按仪表型号调整四边留白、预览并恢复默认。

### 九号 4.3 寸蓝牙配对

1. 在「连接设置 → 输出设置」选择「九号 4.3 寸」，在「九号车辆配对」中扫描并选择自己的车辆。
2. 等到 App 提示「车机已就绪」，再短按一次 P 键。
3. 回首页启动本机 CarLife。仪表进入导航后，首次需要扫描并选择本车的 Wi-Fi 仪表。后续启动会尝试自动唤醒并使用已关联的仪表。若仪表已经连接，可在停止 CarLife 后手动关联。
4. 若切回九号出行后车辆密钥失效，可使用「重新配对（按 P 键）」。

九号 4.3 寸在收到本次会话的有效心跳后才开始发送画面。已建立的会话连续 4 秒无有效回应时结束投屏。

## 局域网浏览器与 BMS

选择「局域网浏览器」输出，启动 CarLife，用同一局域网的设备打开首页显示的地址。需要接收端播放声音时，在「声音」中选择「随画面传输（Wi-Fi）」。

在「设置 → 电池与 BMS」扫描设备、配置电池卡片或手动记录骑行。新增极核、首驱、凯越和摩托莫里尼档位均为实验档，新增 BMS 设备需真机验证。

## 兼容性

| 设备或功能 | 验证范围 |
|---|---|
| OPPO PHB110，Android 16 | 已验证本机 CarLife 出画与触控 |
| 九号 KZ110 5 寸 | 已验证 OPPO 同机 CarLife 到仪表出画 |
| 九号 4.3 寸 | Redmi K30 5G（Android 13）与一台实车已验证配对、自动唤醒与投屏 |
| 九号 7 寸 | 实验模式，待对应仪表验证 |
| 台铃 4.3 寸、极核 6.2 寸 | 已接入协议预设，待 CarWithin 真机验证 |

## 从源码构建

复现公开 APK 时，从 `android-v1.0.9` 标签取得源码，再用 Android Studio 打开其中的 `android/`。需要 JDK 21 和 Android SDK 37。首次构建由 Gradle Wrapper 下载对应版本和依赖。 [对应源码](https://github.com/xmz28/CarWithin/tree/android-v1.0.9/android) · [源码 ZIP](https://github.com/xmz28/CarWithin/releases/download/android-v1.0.9/CarWithin-Android-1.0.9-source.zip)

```powershell
.\gradlew.bat testDebugUnitTest lintDebug assembleDebug
```

Linux 或 macOS 使用 ./gradlew，参数相同。Debug APK 位于 app/build/outputs/apk/debug/。正式发行包使用发布者自己的发行签名；应用版本和构建号定义在 app/build.gradle.kts。

代码按仓库的 [AGPL-3.0](../LICENSE) 发布。复用模块和第三方文本见 [Android 第三方声明](https://github.com/xmz28/CarWithin/blob/android-v1.0.9/android/THIRD_PARTY_NOTICES.md)。
