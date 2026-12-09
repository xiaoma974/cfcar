// SPDX-License-Identifier: AGPL-3.0-only
//
// BSD 盲区雷达 BLE 客户端：连接 ESP32-S3 盲区雷达（BSD-XXXX），订阅运行状态与目标轨迹，
// 把「左 / 右 / 尾灯预警 + 最近目标距离」交给上层叠加到 CarPlay 画面。
//
// 协议见 esp 源码 `基于3.0的BLE方案和双客户端源码/BLE_PROTOCOL.md`（固件 1.6.0，BLE 协议 v2）：
//   - 服务 8E7A0000-5C2D-4B7A-9F31-7D1B5D300001
//   - Status 8E7A0003-…（Read + Notify，10 字节）：flags bit1/2/3 = 左/尾/右灯
//   - Tracks 8E7A0004-…（Notify，分包）：目标 id/区域/危险等级/距离/速度/x/y
//
// 只连用户显式选中的设备，不做「第一个 BSD 设备自动配对」。扫描时按服务 UUID 过滤，
// 连接后仍以设备名 `BSD-` 前缀二次确认，避免连到同服务的其它外设。

import CoreBluetooth
import Foundation

final class BsdRadarBLE: NSObject, CBCentralManagerDelegate, CBPeripheralDelegate {
    struct Warning: Equatable {
        var radarOnline = false
        var left = false
        var right = false
        var tail = false
        /// 最近的左侧目标距离（米，nil 表示没有）。
        var leftDistance: Int?
        /// 最近的右侧目标距离（米，nil 表示没有）。
        var rightDistance: Int?
        /// 最近的正后方目标距离（米，nil 表示没有）。
        var tailDistance: Int?
        /// 最近的目标危险等级（0 无，1 远，2 中，3 近）。
        var level: Int = 0
    }

    struct Track {
        var zone: Int          // 0 左，1 中，2 右
        var level: Int         // 1 远，2 中，3 近
        var distance: Int      // 米
    }

    /// 姿态 + 运动数据（attitude 特征，20Hz）。
    struct Attitude: Equatable {
        var rollDeg = 0.0        // 压弯角，左负右正
        var pitchDeg = 0.0       // 俯仰角，上坡+下坡-
        var axG = 0.0            // 前后加速度 g
        var ayG = 0.0            // 左右加速度 g
        var azG = 0.0            // 上下加速度 g
        var gxDps = 0.0          // 角速度 °/s
        var gyDps = 0.0
        var gzDps = 0.0
    }

    /// 微信消息（message 特征，雷达通过 ANCS 从 iPhone 拿到后转发）。
    struct Message {
        var title = ""   // 发送者 / 群名
        var body = ""    // 消息正文
    }

    /// BLE 连接状态（供春风 EasyConn 设置面板显示连接成功/失败提醒）。
    enum ConnectionState {
        case idle
        case scanning
        case connecting
        case connected
        case failed
    }

    /// 总开关持久化：上次开启过，这次启动就自动扫描（对齐蓝牙遥控的做法）。
    static var isEnabled: Bool {
        get { UserDefaults.standard.bool(forKey: "bsdRadarEnabled") }
        set { UserDefaults.standard.set(newValue, forKey: "bsdRadarEnabled") }
    }

    /// 每收到一次 Status 通知就回调一次（主线程）。
    var onWarning: ((Warning) -> Void)?
    /// 每收到一次 attitude 通知就回调一次（主线程，20Hz）。
    var onAttitude: ((Attitude) -> Void)?
    /// 每收到一条微信消息就回调一次（主线程）。
    var onMessage: ((Message) -> Void)?
    /// 每扫描到一台 iPhone/iPad 就回调一次名字（主线程，供「扫描手机」界面点选）。
    var onAncsDevice: ((String) -> Void)?
    /// 连接状态变化（主线程）。
    var onConnection: ((ConnectionState) -> Void)?
    /// 连接/扫描状态文案（主线程）。
    var onState: ((String) -> Void)?
    /// 每收到一次原始 BLE 数据就回调一次（主线程，供日志框打印「收到什么」）。
    var onData: ((String) -> Void)?

    private enum UUIDs {
        static let service = CBUUID(string: "8E7A0000-5C2D-4B7A-9F31-7D1B5D300001")
        static let status = CBUUID(string: "8E7A0003-5C2D-4B7A-9F31-7D1B5D300001")
        static let tracks = CBUUID(string: "8E7A0004-5C2D-4B7A-9F31-7D1B5D300001")
        static let attitude = CBUUID(string: "8E7A0008-5C2D-4B7A-9F31-7D1B5D300001")
        static let message = CBUUID(string: "8E7A0009-5C2D-4B7A-9F31-7D1B5D300001")
        static let ancsCtrl = CBUUID(string: "8E7A000A-5C2D-4B7A-9F31-7D1B5D300001")
    }

    private let queue = DispatchQueue(label: "CarWithin.bsd.ble")
    private var central: CBCentralManager?
    private var peripheral: CBPeripheral?
    private var statusCharacteristic: CBCharacteristic?
    private var tracksCharacteristic: CBCharacteristic?
    private var attitudeCharacteristic: CBCharacteristic?
    private var messageCharacteristic: CBCharacteristic?
    private var ancsCtrlCharacteristic: CBCharacteristic?
    private var started = false
    private var connecting = false
    private var connected = false
    private var scanStopWork: DispatchWorkItem?
    /// Tracks 按 sequence 重组的分包缓冲。
    private var pendingTracks: (sequence: UInt8, parts: [UInt8: Data])?
    /// Message 按 sequence 重组的分包缓冲。
    private var pendingMessage: (sequence: UInt8, parts: [UInt8: Data])?
    private var lastWarning = Warning()

    override init() {
        super.init()
        central = CBCentralManager(delegate: self, queue: queue)
    }

    // MARK: - 对外接口

    func start() {
        queue.async { [self] in
            started = true
            Self.isEnabled = true
            beginScan()
        }
    }

    func stop() {
        queue.async { [self] in
            started = false
            Self.isEnabled = false
            connecting = false
            connected = false
            scanStopWork?.cancel(); scanStopWork = nil
            central?.stopScan()
            if let peripheral {
                peripheral.delegate = nil
                central?.cancelPeripheralConnection(peripheral)
            }
            peripheral = nil
            statusCharacteristic = nil
            tracksCharacteristic = nil
            attitudeCharacteristic = nil
            messageCharacteristic = nil
            ancsCtrlCharacteristic = nil
            pendingTracks = nil
            pendingMessage = nil
            lastWarning = Warning()
            deliverConnection(.idle)
        }
    }

    /// 让雷达开始扫描周围 iPhone/iPad 并通过 onAncsDevice 上报（不自动连接）。
    func requestAncsScan() {
        queue.async { [self] in
            guard let peripheral, let ancsCtrlCharacteristic else {
                report("雷达未连接或不支持扫描手机")
                return
            }
            peripheral.writeValue(Data([0x01]), for: ancsCtrlCharacteristic, type: .withResponse)
        }
    }

    /// 让雷达连接指定名字的 iPhone（需先 requestAncsScan 上报过）。
    func connectAncsDevice(name: String) {
        queue.async { [self] in
            guard let peripheral, let ancsCtrlCharacteristic else {
                report("雷达未连接或不支持扫描手机")
                return
            }
            guard let nameData = name.data(using: .utf8) else { return }
            var command = Data([0x02])
            command.append(nameData)
            peripheral.writeValue(command, for: ancsCtrlCharacteristic, type: .withResponse)
        }
    }

    /// 取消雷达的扫描手机。
    func cancelAncsScan() {
        queue.async { [self] in
            guard let peripheral, let ancsCtrlCharacteristic else { return }
            peripheral.writeValue(Data([0x03]), for: ancsCtrlCharacteristic, type: .withResponse)
        }
    }

    // MARK: - 扫描与连接

    private func beginScan() {
        guard started else { return }
        guard let central, central.state == .poweredOn else {
            if central?.state != .unknown && central?.state != .resetting {
                report("请开启蓝牙并允许 CarWithin 使用蓝牙")
            }
            return
        }
        if let peripheral, peripheral.state == .connected {
            return
        }
        if connected { return }
        deliverConnection(.scanning)
        report("正在扫描 BSD 盲区雷达…（10 秒自动停止）")
        central.scanForPeripherals(withServices: [UUIDs.service],
                                   options: [CBCentralManagerScanOptionAllowDuplicatesKey: false])
        scanStopWork?.cancel()
        let work = DispatchWorkItem { [weak self] in self?.finishScan() }
        scanStopWork = work
        queue.asyncAfter(deadline: .now() + 10, execute: work)
    }

    /// 扫描超时/提前结束：停止扫描；没连上就回到 idle（对齐蓝牙遥控的 10 秒上限）。
    private func finishScan() {
        scanStopWork?.cancel(); scanStopWork = nil
        central?.stopScan()
        if peripheral?.state == .connected {
            deliverConnection(.connected)
        } else {
            deliverConnection(.idle)
            report("扫描结束")
        }
    }

    /// 暂停扫描但保留开关状态（投屏停止/进后台时省电；下次 setup 仍按 isEnabled 恢复）。
    func suspend() {
        queue.async { [self] in
            finishScan()
        }
    }

    func centralManagerDidUpdateState(_ central: CBCentralManager) {
        if central.state == .poweredOn { beginScan() }
    }

    func centralManager(_ central: CBCentralManager, didDiscover peripheral: CBPeripheral,
                        advertisementData: [String: Any], rssi RSSI: NSNumber) {
        guard started, self.peripheral == nil else { return }
        let name = peripheral.name ?? advertisementData[CBAdvertisementDataLocalNameKey] as? String ?? ""
        guard name.uppercased().hasPrefix("BSD-") else { return }
        scanStopWork?.cancel(); scanStopWork = nil
        central.stopScan()
        self.peripheral = peripheral
        peripheral.delegate = self
        connecting = true
        deliverConnection(.connecting)
        report("已发现 \(name)，连接中…")
        central.connect(peripheral)
    }

    func centralManager(_ central: CBCentralManager, didConnect peripheral: CBPeripheral) {
        connecting = false
        connected = true
        report("已连接 \(peripheral.name ?? "BSD 雷达")，订阅预警…")
        peripheral.discoverServices([UUIDs.service])
    }

    func centralManager(_ central: CBCentralManager, didFailToConnect peripheral: CBPeripheral, error: Error?) {
        connecting = false
        deliverConnection(.failed)
        report("BSD 雷达连接失败，稍后重试")
        self.peripheral = nil
        scheduleRescan()
    }

    func centralManager(_ central: CBCentralManager, didDisconnectPeripheral peripheral: CBPeripheral, error: Error?) {
        connected = false
        connecting = false
        statusCharacteristic = nil
        tracksCharacteristic = nil
        attitudeCharacteristic = nil
        messageCharacteristic = nil
        ancsCtrlCharacteristic = nil
        pendingTracks = nil
        pendingMessage = nil
        deliverConnection(.failed)
        report("BSD 雷达已断开，自动重连中…")
        self.peripheral = nil
        scheduleRescan()
    }

    private func scheduleRescan() {
        guard started else { return }
        queue.asyncAfter(deadline: .now() + 2) { [weak self] in self?.beginScan() }
    }

    // MARK: - 服务与特征

    func peripheral(_ peripheral: CBPeripheral, didDiscoverServices error: Error?) {
        guard error == nil, let service = peripheral.services?.first(where: { $0.uuid == UUIDs.service }) else {
            report("未找到 BSD 盲区雷达服务")
            return
        }
        peripheral.discoverCharacteristics([UUIDs.status, UUIDs.tracks, UUIDs.attitude, UUIDs.message, UUIDs.ancsCtrl], for: service)
    }

    func peripheral(_ peripheral: CBPeripheral, didDiscoverCharacteristicsFor service: CBService, error: Error?) {
        guard error == nil else { report("读取 BSD 雷达特征失败"); return }
        guard let status = service.characteristics?.first(where: { $0.uuid == UUIDs.status }),
              let tracks = service.characteristics?.first(where: { $0.uuid == UUIDs.tracks }) else {
            report("BSD 雷达特征不完整，请确认固件为 1.6.0")
            return
        }
        statusCharacteristic = status
        tracksCharacteristic = tracks
        peripheral.setNotifyValue(true, for: status)
        peripheral.setNotifyValue(true, for: tracks)
        if let attitude = service.characteristics?.first(where: { $0.uuid == UUIDs.attitude }) {
            attitudeCharacteristic = attitude
            peripheral.setNotifyValue(true, for: attitude)
            report("已订阅 BSD 雷达预警（状态 + 轨迹 + 姿态）")
        } else {
            report("已订阅 BSD 雷达预警（状态 + 轨迹）；固件无姿态特征")
        }
        if let message = service.characteristics?.first(where: { $0.uuid == UUIDs.message }) {
            messageCharacteristic = message
            peripheral.setNotifyValue(true, for: message)
        }
        if let ancsCtrl = service.characteristics?.first(where: { $0.uuid == UUIDs.ancsCtrl }) {
            ancsCtrlCharacteristic = ancsCtrl
            peripheral.setNotifyValue(true, for: ancsCtrl)
        }
        deliverConnection(.connected)
    }

    func peripheral(_ peripheral: CBPeripheral, didUpdateNotificationStateFor characteristic: CBCharacteristic, error: Error?) {
        if let error {
            report("订阅 BSD 雷达通知失败：\(error.localizedDescription)")
        }
    }

    // MARK: - 数据解析

    func peripheral(_ peripheral: CBPeripheral, didUpdateValueFor characteristic: CBCharacteristic, error: Error?) {
        guard error == nil, let data = characteristic.value else { return }
        if characteristic.uuid == UUIDs.status {
            parseStatus(data)
        } else if characteristic.uuid == UUIDs.tracks {
            parseTracks(data)
        } else if characteristic.uuid == UUIDs.attitude {
            parseAttitude(data)
        } else if characteristic.uuid == UUIDs.message {
            parseMessage(data)
        } else if characteristic.uuid == UUIDs.ancsCtrl {
            parseAncsCtrl(data)
        }
    }

    /// ANCS 控制通知：[0]=0x81 [1]=名字长 [2..]=设备名。
    private func parseAncsCtrl(_ data: Data) {
        let bytes = [UInt8](data)
        guard bytes.count >= 2, bytes[0] == 0x81 else { return }
        let nameLen = Int(bytes[1])
        guard bytes.count >= 2 + nameLen else { return }
        guard let name = String(bytes: Array(bytes[2..<(2 + nameLen)]), encoding: .utf8), !name.isEmpty else { return }
        let callback = onAncsDevice
        DispatchQueue.main.async { callback?(name) }
    }

    private func parseStatus(_ data: Data) {
        guard data.count >= 6 else { return }
        deliverData("STATUS", data)
        let flags = data[data.startIndex + 1]
        var warning = lastWarning
        warning.radarOnline = flags & 0x01 != 0
        warning.left = flags & 0x02 != 0
        warning.tail = flags & 0x04 != 0
        warning.right = flags & 0x08 != 0
        lastWarning = warning
        deliver(warning)
    }

    private func parseTracks(_ data: Data) {
        guard data.count >= 5 else { return }
        deliverData("TRACKS", data)
        let bytes = [UInt8](data)
        guard bytes[0] == 2 else { return }   // BLE 协议版本
        let sequence = bytes[1]
        let part = bytes[2]
        let totalParts = bytes[3]
        let count = bytes[4]

        var payload = Data(data.dropFirst(5))
        if totalParts > 1 {
            // 多分包：按 (sequence, part) 重组。最后一包到达后合并。
            if pendingTracks?.sequence != sequence || pendingTracks == nil {
                pendingTracks = (sequence, [:])
            }
            pendingTracks?.parts[part] = payload
            guard let pending = pendingTracks, pending.parts.count == Int(totalParts) else { return }
            pendingTracks = nil
            payload = Data()
            for index in 0..<Int(totalParts) {
                if let chunk = pending.parts[UInt8(index)] { payload.append(chunk) }
            }
        } else {
            pendingTracks = nil
        }

        var tracks: [Track] = []
        var cursor = payload.startIndex
        for _ in 0..<count {
            guard cursor + 8 <= payload.endIndex else { break }
            let b = [UInt8](payload[cursor..<cursor + 8])
            let zone = Int(b[1] & 0x03)
            let level = Int((b[1] >> 2) & 0x03)
            let distance = Int(b[2])
            tracks.append(Track(zone: zone, level: level, distance: distance))
            cursor += 8
        }
        apply(tracks: tracks)
    }

    private func apply(tracks: [Track]) {
        var warning = lastWarning
        warning.leftDistance = tracks.filter { $0.zone == 0 }.map(\.distance).min()
        warning.rightDistance = tracks.filter { $0.zone == 2 }.map(\.distance).min()
        warning.tailDistance = tracks.filter { $0.zone == 1 }.map(\.distance).min()
        warning.level = tracks.map(\.level).max() ?? 0
        lastWarning = warning
        deliver(warning)
    }

    private func parseAttitude(_ data: Data) {
        guard data.count >= 17 else { return }
        let b = [UInt8](data)
        guard b[0] == 2 else { return }   // BLE 协议版本
        func i16(_ index: Int) -> Double {
            let raw = Int16(bitPattern: UInt16(b[index]) | (UInt16(b[index + 1]) << 8))
            return Double(raw)
        }
        var attitude = Attitude()
        attitude.rollDeg = i16(1) / 100.0
        attitude.pitchDeg = i16(3) / 100.0
        attitude.axG = i16(5) / 1000.0
        attitude.ayG = i16(7) / 1000.0
        attitude.azG = i16(9) / 1000.0
        attitude.gxDps = i16(11) / 100.0
        attitude.gyDps = i16(13) / 100.0
        attitude.gzDps = i16(15) / 100.0
        deliverAttitude(attitude)
    }

    /// 微信消息分包重组：包格式 [0]=版本 [1]=序列 [2]=分包序 [3]=总包数 [4]=本包长 [5..]=数据。
    /// 重组后 payload：[0]=标题长 [1..2]=正文长(LE) [3..]=标题 [..]=正文。
    private func parseMessage(_ data: Data) {
        guard data.count >= 5 else { return }
        deliverData("MSG", data)
        let bytes = [UInt8](data)
        guard bytes[0] == 2 else { return }   // BLE 协议版本
        let sequence = bytes[1]
        let part = bytes[2]
        let totalParts = bytes[3]

        var payload = Data(data.dropFirst(5))
        if totalParts > 1 {
            if pendingMessage?.sequence != sequence || pendingMessage == nil {
                pendingMessage = (sequence, [:])
            }
            pendingMessage?.parts[part] = payload
            guard let pending = pendingMessage, pending.parts.count == Int(totalParts) else { return }
            pendingMessage = nil
            payload = Data()
            for index in 0..<Int(totalParts) {
                if let chunk = pending.parts[UInt8(index)] { payload.append(chunk) }
            }
        } else {
            pendingMessage = nil
        }

        let p = [UInt8](payload)
        guard p.count >= 3 else { return }
        let titleLen = Int(p[0])
        let bodyLen = Int(p[1]) | (Int(p[2]) << 8)
        guard p.count >= 3 + titleLen else { return }
        let title = String(bytes: Array(p[3..<(3 + titleLen)]), encoding: .utf8) ?? ""
        let bodyEnd = min(p.count, 3 + titleLen + bodyLen)
        let body = String(bytes: Array(p[(3 + titleLen)..<bodyEnd]), encoding: .utf8) ?? ""
        var message = Message()
        message.title = title
        message.body = body
        let callback = onMessage
        DispatchQueue.main.async { callback?(message) }
    }

    private func deliverAttitude(_ attitude: Attitude) {
        let callback = onAttitude
        DispatchQueue.main.async { callback?(attitude) }
    }

    private func deliverConnection(_ state: ConnectionState) {
        let callback = onConnection
        DispatchQueue.main.async { callback?(state) }
    }

    private func deliver(_ warning: Warning) {
        let callback = onWarning
        DispatchQueue.main.async { callback?(warning) }
    }

    private func deliverData(_ label: String, _ data: Data) {
        let hex = data.map { String(format: "%02X", Int($0)) }.joined(separator: " ")
        let callback = onData
        DispatchQueue.main.async { callback?("[\(label)] \(hex)") }
    }

    private func report(_ message: String) {
        let callback = onState
        DispatchQueue.main.async { callback?(message) }
    }
}
