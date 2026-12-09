# CarWithin

**English** · [简体中文](README.md)

[![Platform: iOS 16.0+](https://img.shields.io/badge/iOS-16.0%2B-blue)](#download-and-install) [![Status: released](https://img.shields.io/badge/status-released-brightgreen)](#quick-start) [![Release](https://img.shields.io/github/v/release/xmz28/CarWithin?label=release)](https://github.com/xmz28/CarWithin/releases/tag/v1.1.1)

CarWithin runs CarPlay on the same iPhone that generates its interface. Use CarPlay directly on your iPhone for navigation and music, or send the display to a head unit, tablet, computer, or another phone on the local network. A receiving browser can send touch input back to CarPlay.

![CarWithin connection diagram showing playback on iPhone and output to a browser, wireless CarLife, compatible dashboards, or experimental AirPlay.](docs/images/carwithin-connections-en.png)

## Download and install

**Official CarWithin downloads:** Get the app from this repository’s GitHub Releases. The release assets contain the APK, IPA, and matching source archives.

### iPhone / iPad

[Download iOS 1.1.1 (build 25)](https://github.com/xmz28/CarWithin/releases/tag/v1.1.1)

- Under Assets, download `CarWithin-1.1.1-unsigned.ipa`, then sign and install it with your usual sideloading tool. To update an existing installation, reuse the same bundle ID and a compatible signing configuration.
- Requires iOS/iPadOS 16.0 or later on arm64. On-device CarPlay, audio, and background behavior are not fully tested on iOS 16.x. CarWithin uses private iOS interfaces, so compatibility may need to be rechecked after an OS update.

### Android

[Download Android 1.1.0 APK](https://github.com/xmz28/CarWithin/releases/download/android-v1.1.0/CarWithin-Android-1.1.0.apk) · [Release notes](https://github.com/xmz28/CarWithin/releases/tag/android-v1.1.0) · [Matching source](https://github.com/xmz28/CarWithin/releases/download/android-v1.1.0/CarWithin-Android-1.1.0-source.zip) · [Setup and dashboard compatibility](android/README.en.md)

- Requires Android 8.0 or later. Running CarLife on the same phone requires a compatible CarLife component.
- If you already have the public build installed, go to Settings → About → Check for updates.

## 1.1.1 Updates

- **Importable vehicle presets:** Import `.cwprofile` packages from files, GitHub links, or QR codes under Settings → Vehicle Presets, with single or grouped menus, swipe-to-delete, and automatic GitHub Release update checks.
- **Declarative protocol engine:** Describe bounded TCP/UDP control handshakes, heartbeats, length-framed replies, UDP video packetization (H.264 or JPEG), and an independent CarPlay source canvas. See the [vehicle preset specification](docs/vehicle-presets.md).
- Verified on-vehicle video output with a declarative preset on a Ninebot 5-inch dashboard. Reconnection, extended sessions, and other models and display sizes still need testing.

<details>
<summary>Previous releases</summary>

## 1.1.0 Updates

- Start or stop CarPlay directly from Shortcuts. Fixed the overlay left behind when closing Picture in Picture.
- Added experimental CFMOTO 800MT-X, Voge 250RR, and direct CarLink output. Expanded dashboard auto-start.
- Improved CarPlay startup and ANT reconnection, and reduced the download size.

## What’s new in iOS 1.0.11

- Added experimental presets for TAILG 7-inch, Zontes 150D, and ZEEHO AE3 / AE3i 5-inch dashboards.
- Corrected the initial canvas for ZEEHO AE5i Pro and the generic 2024 Benelli 552X preset.
- Improved reconnects for Ninebot 5- and 7-inch dashboards, handling of Shouqu connection loss, and auto-start after CFMoto and ZEEHO 6.2-inch recovery timeouts.
- Live Activities are off by default on new installations. Existing preferences are retained.

See [source builds and MFi identity](SOURCE-BUILD.md#ios) for development.

## What’s new in iOS 1.0.10

- Added ZXMOTO 820R and ZEEHO AE6 Pro, plus experimental presets for Wuyang Honda NWG150 and Haojue UFR150 VVL. The two experimental presets still need extended vehicle testing.
- Improved reconnection on KOVE 450RR Isle of Man II (H.264), ZEEHO 6.2-inch, and CFMOTO 5- and 6.2-inch dashboards.
- Added Shortcuts and Live Activities, independent BMS display options, and customizable volume-button controls.
- Stabilized the order of Bluetooth scan results and extended support for legacy ANT battery telemetry.

## What’s new in 1.0.9

- **Ninebot auto-start and reconnect:** Once auto-start is enabled, return to the vehicle, connect your iPhone to the dashboard Wi-Fi, and open CarWithin to start CarPlay automatically. Pair the vehicle first if it requires Bluetooth wake-up. Automatic recovery after returning to the vehicle was tested on 4.3-inch and 5-inch dashboards. The 4.3-inch, 5-inch, and 7-inch profiles save paired vehicles separately and select them automatically after pairing.
- The browser receiver retries unresponsive connections and requests fresh video on reconnect. Repeated background reconnects were tested.
- **Dashboard auto-start:** Available on supported ZEEHO, CFMOTO, and Ninebot models, plus 4.3-inch Tailing and Shouqu dashboards. Turn it on in Connection Settings or Diagnostics & Experiments. It is off by default.
- Added a KOVE 800X Hard profile with 592×800 portrait H.264 output. The contributor confirmed projection on a vehicle with the public iOS release.
- Updated Shouqu recovery and experimental profiles. Vehicle testing is still pending.
- Improved first-frame recovery and ANT data reconnection. First-frame compatibility passed on a newer iPhone. Older iPhones and ANT hardware still need testing.

## What’s new in 1.0.8

- Shouqu 4.3-inch resends static JPEG frames. Experimental 5-inch and 6.2-inch profiles are available. The 6.2-inch profile accepts 1024×512 or 1024×544 as reported by the dashboard. Sustained projection still needs vehicle testing.
- Reduced frame scheduling delay on Ninebot 4.3-inch, verified on a vehicle.
- Fixed an early disconnect on dashboards using the ZEEHO AE4i Pro+ preset. Added ZEEHO AE5i Pro, Honda NS150GX (2025), Cyclone RT150E, ten experimental dashboard presets contributed by Leon, and a separate KOVE 450RR Isle of Man II H.264 preset.
- Renamed the vehicle settings page and updated contributor credits.

## What’s new in 1.0.7

- Fixed the KOVE 625X dashboard handshake. Projection was confirmed on one bike.
- Ninebot 4.3-inch adds BLE pairing and auto-wake. Video starts after a valid dashboard heartbeat and stops if contact is lost.
- Set per-output margins in Settings → Display → CarPlay display area.
- Added experimental dashboard profiles for Honda NS150LA, NS125LA ABS with the 5-inch TFT, and 2025/2026 ZXMOTO 500RR.
- BMS cards add large-value and draggable layouts and remaining/total capacity. Added read-only Dianling support and Xiaoha battery-level broadcasts.
- Fixed a case where Picture in Picture could not reopen after being closed.

Contributors reported successful projection on both Honda models. Long-running Ninebot black screens, ZXMOTO variants, and the new BMS devices still require hardware follow-up.

## What’s new in 1.0.6

- Added support for Shouqu 480×208 instrument projection.
- Added a ZEEHO AE4i Pro+ profile and improved CFMOTO dimension negotiation, connection retries and encoder recovery.
- Expanded optional BMS cards and access for multiple battery brands. New models still require hardware validation.
- Added more motorcycle instrument profiles and improved connection diagnostics.

The Shouqu report covers the tested instrument only. Other models, firmware, lock-screen behavior and extended use need separate testing.

## What is new in 1.0.5

- Added output profiles for ZEEHO SE+ 5/5.5-inch, AE2 Pro 5-inch, and CFMOTO 5/6.2-inch dashboards, with a reorganized output menu.
- Added optional ANT BMS telemetry and battery cards, disabled by default.
- Added English app and browser-receiver interfaces; some new dashboard messages still fall back to Chinese.
- Improved saved Wi-Fi passwords, CarLife discovery and AirPlay recovery, and added supporter and contributor views.
- Added Feedback & Suggestions between Diagnostics and experiments and About.

The maintainer checked existing functionality for regressions. The new ZEEHO, CFMOTO and ANT BMS paths still need corresponding hardware testing by the maintainer; builds and simulated protocol tests do not establish compatibility with every model.

</details>

## Quick start

1. **Use CarPlay on the iPhone.** Open CarWithin, save your Wi-Fi details in the app if prompted, and start CarPlay. Once the display appears, you can use touch controls or switch to fullscreen.
2. **Use another device as the display.** Under Settings → Current output, choose Browser. Open Output settings and enable the local receiver page. Connect the iPhone and receiver to the same Wi-Fi. The network can be offline or provided by another device's hotspot. The iPhone running CarWithin must itself join Wi-Fi. Start CarPlay and open the HTTP address displayed by the app in the receiving browser.
3. **Use Safari on the same iPhone.** After starting CarPlay, use the option to open the receiver in the local browser under the app's output settings. If the page prompts you to start playback, tap it.
4. **Stop sharing when finished.** Stop CarPlay from the iPhone. The browser receiver has no sign-in. A device that can reach its address can view and control the CarPlay session, so use a trusted network.

## Browser playback and audio

| Mode | When to use it | Default port |
| --- | --- | --- |
| HTTP | First connection, network troubleshooting, or MSE compatibility playback | 9888 |
| HTTPS | Lower-latency playback in browsers with WebCodecs support | 9889 |

Set the HTTP port under Settings → Output settings. Set the HTTPS port and certificate under Settings → HTTPS settings. A blank HTTPS port typically uses the HTTP port plus one. Use the full address shown in the app.

### Set up HTTPS

1. Open the HTTP receiver page on the **receiving device**, then choose HTTPS setup. Check its certificate fingerprint against the iPhone app log.
2. On **iPhone or iPad**, download and install the profile, then enable full trust for its certificate under **General → About → Certificate Trust Settings**. On **Android**, download the Android certificate and follow the setup page to install it as a CA certificate. Menu names vary by device and OS.
3. Open the HTTPS address shown in the app. Browsers without WebCodecs use compatibility playback.

### Use a domain name

Choose an address mode under HTTPS settings:

- **Local IP:** use the iPhone's LAN address and trust its local certificate as described above.
- **sslip.io:** generate a hostname from the current IP without registering an account. The receiver still needs to trust the local certificate, and DNS resolution generally needs internet access. Use the new address displayed by the app after the IP changes.
- **DuckDNS:** enter a dedicated `name.duckdns.org` hostname and Token, then update it to the current IP. Obtain a domain certificate with an external ACME tool and import a P12/PFX containing its private key and full certificate chain. CarWithin does not issue or renew certificates automatically. Update DNS when the IP changes and replace the certificate before it expires. The Token, certificate, and file password stay in the device Keychain.

These modes do not create an internet tunnel or guarantee access through a head unit's private-network restrictions. The complete DuckDNS/public-certificate/head-unit path has not been verified; Tesla compatibility is not claimed.

### Choose where audio plays

- **iPhone output** is the default. Sound follows the speaker or Bluetooth device currently selected by iOS, including a paired head unit.
- **Wi-Fi audio** sends sound to the browser. Select it in the app's audio settings, then restart CarPlay. The page starts video and attempts to play audio automatically. If the browser blocks autoplay, use the on-page button to enable audio. Calls and Siri stay on the iPhone.
- On a computer, press Esc to exit browser fullscreen. The statistics control shows the decoder, dropped frames, and audio buffering.

## Display settings and the vehicle button

- **Follow the receiving display.** The browser reports its viewport. When several receiver pages connect, the first one determines the stream settings and the others receive the same video stream. If the first page closes, a remaining page can take over.
- **Use a fixed size.** If a head unit stretches the picture, shows a black screen, or stutters, try a fixed lower resolution, 30 FPS, or H.264 in the display settings. Applying a new display configuration may require restarting CarPlay.
- **Customize the vehicle button.** Use the vehicle settings to enable the button, pick a photo as its icon, or restore the default. Changes take effect when CarPlay starts again. In app fullscreen, use the vehicle button on the CarPlay home screen to exit. If the vehicle button is disabled, use the upper-left exit button.
- **Picture in Picture and background playback.** Choose when PiP should start in the Background and PiP section on the settings home page. The default is When leaving the app; you can also choose immediately after video appears or turn off automatic activation. For lock-screen use, enable **Allow CarPlay While Locked** under **Settings → General → CarPlay → CarWithin** on the iPhone. PiP shows live video. Use the app or browser for touch input.

## Wi-Fi presets and common settings

The top settings group includes User guide, Wi-Fi and network, Wi-Fi presets, Current output and Output settings. HTTPS settings appears when Browser output is selected.

Enter Wi-Fi credentials and go back to save them automatically. Enable the open-network option for a network without a password. Each SSID has one preset; editing its password updates that preset. Tap a saved preset when changing networks. Swipe to delete, then confirm; this also removes its saved password. The Wi-Fi form no longer rebuilds repeatedly while typing, reducing input stalls.

Some connection settings are locked while CarPlay is running; stop the session before editing them. Appearance, driving side, and audio are available on the settings home page. Logs are under Diagnostics and experiments; versions and updates are under About.

Vehicle presets marked **Experimental** need an on-dashboard video test or have a reproducible interruption. This includes the Shouqu 4.3-inch and 6.2-inch presets and both 5-inch presets.

## Other output methods

- **Wireless CarLife.** For compatible head units, connect the head unit and iPhone to the same Wi-Fi. Select CarLife in CarWithin, open CarLife on the head unit, then start CarPlay. CarWithin can discover the head unit or use an IP address you enter. CarLife carries video and touch input, with H.264 up to 1080p at 30 FPS. Audio can play through the head unit's Bluetooth connection.
- **CarLink (experimental).** Optional direct output for head units that expose an ICCOA CarLink session on the current Wi-Fi network. Sustained video and touch input still require vehicle testing. [Setup and build instructions](docs/carlink-direct.md)
- **AirPlay (experimental).** Select AirPlay and start CarPlay. When the display is ready, use the AirPlay picker on the main screen to select a video receiver on the same network. AirPlay video is buffered. Touch input stays on the iPhone, and audio follows the iPhone or head unit Bluetooth route.

Fixed display sizes support common landscape and portrait aspect ratios.

### Main dashboard presets

- **Ninebot and Tailing:** Ninebot 4.3-, 5-, and 7-inch displays, and the Tailing 4.3-inch TL-DASH-V2.
- **ZEEHO and CFMOTO:** ZEEHO AE4 MAX2+ 6.2-inch, AE4i Pro+, AE5i Pro, AE6 Pro, AE2 Pro, and SE+, plus CFMOTO 5- and 6.2-inch dashboards.
- **Motorcycles:** KOVE 625X, 800X Hard, and 450RR Isle of Man II (H.264), ZXMOTO 820R, Honda NS150LA/NS125LA/NS150GX, and Cyclone RT150E.
- **Experimental:** Wuyang Honda NWG150, Haojue UFR150 VVL, Shouqu 4.3-, 5-, and 6.2-inch displays, and others. See Settings → Current Output for all presets.
- **External vehicle presets:** Import third-party `.cwprofile` packages under Settings → Vehicle Presets. Imported profiles appear at the top of Current Output. Developers can follow the [vehicle preset specification](docs/vehicle-presets.md) and [`Examples/VehiclePresets`](Examples/VehiclePresets).

<details>
<summary>Connection steps and vehicle test notes</summary>

### KOVE 800X Hard

Join the dashboard Wi-Fi on the iPhone, select **KOVE 800X 硬汉**, and start CarPlay. Press **ESC** on the dashboard to open the projection page. Use the iPhone for touch control and send audio through its own output or Bluetooth. [Contribution and road test](https://github.com/xmz28/CarWithin/issues/163)

### KOVE 625X

Open the dashboard connection screen, join the dashboard Wi-Fi on the iPhone, select KOVE 625X under Current output, and start CarPlay. The default address is `192.168.4.1:8200`. No QR scan is required. One bike was verified. Other firmware versions and long sessions still need testing. [Road-test record](docs/凯越仪表实验测试.md#2026-12-01-凯越-625x-实车验收)

### ZEEHO AE4 MAX2+ 6.2-inch display

Connect the iPhone to the instrument Wi-Fi, select the matching preset and choose ZEEHO 6.2-inch under Current output. Open projection on the instrument, then start CarPlay. Instrument IP discovery is enabled by default; turn it off under Output settings to use the retained manual address. Video uses H.264 at 1024×480 and up to 25 fps. Audio plays through the iPhone or Bluetooth. Operate CarPlay on the phone.

One instrument was tested successfully, including screen lock. Other models and long sessions require further testing.

### ZEEHO AE2 Pro 5-inch display

Connect the iPhone to the dashboard Wi-Fi, select the matching preset, then choose `极核 AE2 Pro 5 寸` under Current output. Start projection on the dashboard and start CarPlay in the app. The default dashboard address is `192.168.0.1`, configurable in Output settings. Video uses H.264 at the size reported by the dashboard, up to 25 fps. Projection was confirmed on one AE2 Pro.

### Additional dashboard support

- **Ninebot 7-inch:** Connect to the dashboard Wi-Fi, select this output, start CarPlay, then enable navigation casting in Ninebot app and keep it running in the background. Display was confirmed on one dashboard.
- **Ninebot 4.3-inch:** Connect to the dashboard Wi-Fi and choose this output. The default dashboard address is `192.168.169.1`. For auto-wake, follow the vehicle pairing prompts and select the vehicle before starting CarPlay. If pairing or wake fails, start CarPlay first, then enable navigation casting in the Ninebot app and keep it in the background. Please include diagnostics if the dashboard goes black or restarts.
- **AirPlay (experimental):** Startup and reconnection may fail, and the receiver may retain the last picture after stopping.

### ZEEHO SE+ 5/5.5-inch display

Choose the separate SE+ output. The 5/5.5-inch label names the intended profile family: one profile negotiates the reported pixel dimensions, rather than two independently verified physical-size implementations. Both ZEEHO modes offer automatic IP discovery and retain manual addresses. The 6.2-inch mode keeps its isolated original handshake/output at 1024×480 and 25 FPS.

SE+ offers a 1600×770 wide canvas or 800×480 compatibility canvas, plus 25/30/60 FPS targets. Start with 30 FPS and default compatibility transcoding. H.264 passthrough is opt-in and still needs instrument testing, as do sustained 60 FPS and lock-screen stability. Sent FPS is not panel refresh. The sound page provides the system audio route picker. See [implementation and validation scope](docs/zeeho-seplus-experimental.md).

### Ninebot 5-inch display

Connect the iPhone to the instrument Wi-Fi, select its saved Wi-Fi preset, and choose Ninebot 5-inch under Current output. Start CarPlay. If the dashboard has no picture, keep CarWithin running, enable projection navigation in the Ninebot app, then close the Ninebot app from the app switcher after the dashboard shows a picture and return to CarWithin. The default instrument IP is `192.168.1.1`, configurable under Output settings. Audio plays through the iPhone or Bluetooth; control CarPlay on the phone.

One instrument was tested with repeated backgrounding and screen locks. Perceived latency was approximately 500–600 ms. Other instrument versions need testing.

**Startup order: start local CarPlay in CarWithin first, then enable navigation casting in the Ninebot app.** Starting Ninebot casting first can occupy the local casting port. If you see `bind …:5012 failed: Address already in use (errno 48)`, stop CarWithin, exit navigation casting in the Ninebot app and other casting apps, then retry in that order. This error means a local port is occupied; if Wi-Fi also disconnects, include the startup log so it can be investigated separately. Whether the Ninebot app must remain running for a 5-inch dashboard varies by model. For 7-inch and 4.3-inch dashboards, keep it in the background as described in their sections.

### Tailing 4.3-inch display

This mode targets the **TL-DASH-V2** instrument display. Other models and firmware still need testing.

1. Connect the iPhone to the instrument's Wi-Fi and enter that network's credentials in Wi-Fi and network.
2. Select Tailing 4.3-inch under Current output. The instrument IP defaults to `192.168.1.1`; change it under Output settings if needed.
3. Enable mirroring on the instrument, exit other mirroring apps, and start local CarPlay in CarWithin. The connection card on the main screen shows its status.

The instrument receives 480×272 video at up to 20 FPS. Audio uses the iPhone's current speaker or Bluetooth route. The instrument does not send touch input back; operate CarPlay on the iPhone. Matching display parameters are applied automatically; switching to another output restores its previous settings.

Video and recovery after locking the iPhone have been confirmed on one instrument. If locking invalidates the decoder, CarWithin rebuilds it from a keyframe and resumes; a brief pause may occur. Extended playback, repeated locking, network-loss recovery, and other instruments have not all been verified.

### CFMOTO 5-inch and 6.2-inch dashboards

Join the dashboard Wi-Fi on the iPhone, select the corresponding CFMOTO output, enable dashboard projection and start CarPlay. Set the dashboard address in Output settings. Leaving it blank tries `.1` on the local subnet; this is a guess, not a discovered DHCP gateway. Enter the real address if it fails. A separate PXC session uses TCP 10920/10921/10922 and probe port 10930, with negotiated, aligned video dimensions. Audio and controls remain on the iPhone or its Bluetooth device. The maintainer has no CFMOTO dashboard, so connection, video and background behavior need hardware testing.

</details>

### ANT BMS battery cards

Enable reading under Settings → Battery & BMS and explicitly select the Bluetooth device. The feature is off by default and only queries telemetry; it does not change battery parameters. Configure fields, position, size and transparency for charge level, voltage, current, power, temperature and cell-voltage spread. Old values are hidden after five seconds without valid new data.

Cards appear in the phone preview and can be composited into Ninebot 4.3/5/7-inch and supported ZEEHO dashboard outputs. The maintainer has no ANT BMS hardware; connectivity, background behavior and model compatibility need testing. See [implementation scope](docs/ant-bms-display.md).

## Feedback, support and contributors

Settings → Feedback & Suggestions opens the [feedback survey](https://v.wjx.cn/vm/e5IX6eZ.aspx). Copy diagnostic logs from Diagnostics and experiments → Logs → Copy logs, and check for unrelated personal information before submitting them.

About → Appreciation & Support lists supporters and development/testing contributions; Buy me a coffee provides Alipay and WeChat options. Support is optional and does not affect features, updates or adaptation priorities.

Development and testing contributions: [yiquchangge1](https://github.com/yiquchangge1) (SE+), [武汉 / yuliang-shuji](https://github.com/yuliang-shuji) (AE2 Pro), [Boos4721](https://github.com/Boos4721) (multi-brand BMS, card layouts, Dianling and Xiaoha), [扫毒单位 / SDDW007](https://github.com/SDDW007) (CFMOTO), [ranchen-love](https://github.com/ranchen-love) (CFMOTO 5-inch), [飞扬大大 / F31C-73BD](https://github.com/F31C-73BD) (ZEEHO AE4i Pro+).

[ZaNgVVB](https://github.com/ZaNgVVB) (Ninebot 4.3-inch BLE pairing and auto-wake), [Margele](https://github.com/Margele) (Original Ninebot pairing and navigation auto-start), [chang797](https://github.com/chang797) (Ninebot 4.3-inch heartbeat, disconnect handling, low-latency video pacing, first-frame retries, ANT channel and telemetry compatibility, ANT reconnection, and the vehicle Bluetooth shortcut), [idkdnsnsjs](https://github.com/idkdnsnsjs) (Custom CarPlay display area), [windinvade](https://github.com/windinvade) (2025/2026 ZXMOTO 500RR experimental profiles), [ajian862813451](https://github.com/ajian862813451) (ANT BMS capacity display and ZEEHO vehicle testing), [yin8086](https://github.com/yin8086) (Honda NS150LA support and vehicle testing), [gan-jibamao](https://github.com/gan-jibamao) (Honda NS125LA iOS support and vehicle testing), [zs1211](https://github.com/zs1211) (Honda NS125LA protocol documentation), [DavidPisces](https://github.com/DavidPisces) (Picture in Picture reopening and recovery), 圖圖🚗📱 (Shouqu instrument adaptation and vehicle testing).

[lnuygah](https://github.com/lnuygah) (Honda NS150GX 2025 adaptation and vehicle testing), [CoolTian20](https://github.com/CoolTian20) (Cyclone RT150E portrait preset), [shado1111w](https://github.com/shado1111w) (ZEEHO AE5i Pro 6.2-inch preset), [xxjtong](https://github.com/xxjtong) (KOVE 800X Hard dashboard source and vehicle testing), [qwer2y](https://github.com/qwer2y) (KOVE 450RR Isle of Man II H.264 adaptation, reconnect recovery, and vehicle testing), [jm9h5z47tm-dev](https://github.com/jm9h5z47tm-dev) (ZEEHO AE4i Pro+ handshake fix and AE6 Pro handlebar controls with vehicle testing).

Leon (adaptation source code for 10 experimental dashboard presets), [XiAn-JackMa](https://github.com/XiAn-JackMa) (volume-button mapping, automatic volume restore, and CFMOTO 150SCF vehicle testing), [JerryFake](https://github.com/JerryFake) (ZXMOTO 820R dashboard adaptation and vehicle testing), [nfx3636245877-dotcom](https://github.com/nfx3636245877-dotcom) (background BMS overlay rendering and vehicle feedback, ANT reconnect on foreground).

[kanen321](https://github.com/kanen321) (CFMOTO 800MT-X instrument support, dual-channel keepalive and portrait layout), [silas-zones](https://github.com/silas-zones) (Voge 250RR instrument support and on-bike test-pattern verification), [FANpingan](https://github.com/FANpingan) (Android Honor CarLife adapter connection fix).

[Yont502](https://github.com/Yont502) (ZEEHO AE3/AE3i five-inch profiles and protocol validation), [zhanxin-xu](https://github.com/zhanxin-xu) (Android KOVE 450RR Man Island first generation, EasyConn Bluetooth and full Amap layout), [lzmdps](https://github.com/lzmdps) (Full Amap layout for OPPO Car+ on Android), [zzw757026112-oss](https://github.com/zzw757026112-oss) (iOS 16 startup sequencing reference from CarWithinPro).

## Check for updates and install a newer version

- About → Check for updates shows the latest release, including when your installed version is already current. Expand the full release notes or use Version history for older releases.
- Automatic checks run while the app is idle in the foreground, with a 24-hour interval after success and a 15-minute retry after failure. A new-version prompt offers Download, Later, and Ignore this version. Checks are deferred and package downloads restricted during a CarPlay session.
- After downloading and verifying the IPA, CarWithin opens the system share sheet. Open it in a compatible signing tool or save it to a folder you choose. Signing and installation are completed in that tool; CarWithin does not install the IPA itself.
- When upgrading from 1.0.0, its older updater opens the GitHub release page. Download, sign, and install this version there; in-app downloading and sharing become available after upgrading.

## Troubleshooting

- **CarPlay stays on Connecting.** After about five seconds, the app shows a small hint. Try turning the iPhone Wi-Fi off and on and check the saved credentials. The hint does not interrupt startup.
- **The page will not open.** Check that CarPlay is running and the local receiver page is enabled. Confirm that the devices can reach each other and try the HTTP address first. If HTTPS shows a certificate error, follow the setup steps on the receiving device.
- **The page connects but shows no picture.** Try a different browser, H.264, a lower resolution, or a lower frame rate. X Browser played HTTP and HTTPS on a Redmi K30 5G in testing. Chrome 109 on the same device showed an H.265 decoding error. If switching pages exhausts the hardware decoder, restart the browser and try again.
- **The picture plays without sound.** Select Wi-Fi audio in the app, restart CarPlay, and use the browser's enable-audio button if it appears. Check the volume on the receiving device.
- **Check your version or report a problem.** Open **Settings → About** for the installed version, update check, and release history. For a bug report, include the device models, OS and browser versions, HTTP or HTTPS, codec and resolution, and any relevant lines from the app's diagnostic log. [Report an issue](https://github.com/xmz28/CarWithin/issues)

## How it works and license

A virtual accessory lets the iPhone connect to its local CarPlay receiver. CarWithin presents video and audio generated by iOS and sends touch events back. The browser receives the video over WebSocket, using MSE for compatibility or WebCodecs for low-latency decoding where supported.

CarWithin is based on tds-car-kit. The combined distribution is licensed under AGPL-3.0-only; underlying GPL-3.0-or-later code and third-party components retain their own licenses. See LICENSE and THIRD_PARTY_NOTICES.txt. The CarLife implementation is adapted from [OpenXPlay-Stream](https://github.com/OpenXPlay/OpenXPlay-Stream) under AGPL-3.0-only. Protocol work draws on [PlayPort](https://github.com/youcci/playport), [DiPlay](https://github.com/shihabal3amri/DiPlay), and [xcertplay](https://github.com/shilapi/xcertplay). The project also uses the MIT-licensed [BigInt](https://github.com/attaswift/BigInt) library. CarWithin is an independent project and has no official affiliation with Apple.


## Author and support

### ☕ Buy me a coffee

CarWithin started as a small side project. Thank you to everyone who shared their experience and helped me spot device compatibility and display issues. If CarWithin has been useful to you, you're welcome to buy me a coffee to support ongoing development, testing, and maintenance.

| Alipay QR code | WeChat appreciation code | Douyin QR code |
| :---: | :---: | :---: |
| <img src="docs/support/alipay.png" alt="Alipay QR code" width="200"> | <img src="docs/support/wechat.png" alt="WeChat appreciation code" width="200"> | <img src="docs/support/douyin.png" alt="Douyin QR code" width="200"> |
| [Open the Alipay link](https://qr.alipay.com/fkx16608y1puemmltuocze0) | [View the full-size WeChat code](docs/support/wechat.png) | [Follow on Douyin](https://v.douyin.com/x64M2NbYj0A/) |

Contributions are entirely optional. Downloads, features, and updates are available to everyone. Starring the project, sharing it, and reporting issues are also ways to help.

[Follow the author on Douyin](https://v.douyin.com/x64M2NbYj0A/)

Copyright © 2026 xmz28

---

## Star History

Thank you to everyone who has starred CarWithin!

<a href="https://www.star-history.com/?repos=xmz28%2FCarWithin&amp;type=date&amp;legend=top-left">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="https://api.star-history.com/svg?repos=xmz28/CarWithin&amp;type=Date&amp;theme=dark&amp;legend=top-left">
    <source media="(prefers-color-scheme: light)" srcset="https://api.star-history.com/svg?repos=xmz28/CarWithin&amp;type=Date&amp;legend=top-left">
    <img alt="CarWithin Star History Chart" src="https://api.star-history.com/svg?repos=xmz28/CarWithin&amp;type=Date&amp;legend=top-left" width="100%">
  </picture>
</a>
