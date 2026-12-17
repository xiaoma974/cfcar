// SPDX-License-Identifier: AGPL-3.0-only
//
// 蓝牙遥控 BLE 客户端：连接 ESP32-C3 五向拨动开关遥控器（CFMOTO-REMOTE-XX）。
// 订阅按键特征（8E7B0001，Notify，1 字节键码 1~15），交给 App 映射成 CarPlay 操作。
//
// 支持：手动扫描、设备列表、手动连接、连接成功后保存 identifier、下次自动重连、
// 断开/失败每 2 秒重试。所有回调都在主线程。

import CoreBluetooth
import Foundation

final class RemoteKeypadBLE: NSObject, CBCentralManagerDelegate, CBPeripheralDelegate {
    enum ConnectionState {
        case idle, scanning, connecting, connected, failed
    }

    struct Device {
        let name: String
        let peripheral: CBPeripheral
    }

    var onKey: ((UInt8) -> Void)?
    var onConnection: ((ConnectionState) -> Void)?
    var onState: ((String) -> Void)?
    var onDevicesChanged: (([Device]) -> Void)?

    private let queue = DispatchQueue(label: "CarWithin.remote.ble")
    private var central: CBCentralManager?
    private var discovered: [CBPeripheral] = []
    private var peripheral: CBPeripheral?
    private var lastTarget: CBPeripheral?
    private var keyCharacteristic: CBCharacteristic?
    private var enabled = false
    private var manualDisconnect = false
    private var scanStopWork: DispatchWorkItem?

    static var isEnabled: Bool {
        get { UserDefaults.standard.bool(forKey: "remoteKeypadEnabled") }
        set { UserDefaults.standard.set(newValue, forKey: "remoteKeypadEnabled") }
    }
    static var savedIdentifier: UUID? {
        get { UserDefaults.standard.string(forKey: "remoteKeypadDeviceUUID").flatMap(UUID.init) }
        set {
            if let id = newValue { UserDefaults.standard.set(id.uuidString, forKey: "remoteKeypadDeviceUUID") }
            else { UserDefaults.standard.removeObject(forKey: "remoteKeypadDeviceUUID") }
        }
    }
    /// CarPlay 重连后多媒体键（播放/上一首/下一首）可能未激活；开启后每次连上自动发一次
    /// 「播放」唤醒媒体通道。默认关。
    static var mediaWakeEnabled: Bool {
        get { UserDefaults.standard.object(forKey: "remoteKeypadMediaWake") as? Bool ?? false }
        set { UserDefaults.standard.set(newValue, forKey: "remoteKeypadMediaWake") }
    }

    private enum UUIDs {
        static let service = CBUUID(string: "8E7B0000-5C2D-4B7A-9F31-7D1B5D300001")
        static let key = CBUUID(string: "8E7B0001-5C2D-4B7A-9F31-7D1B5D300001")
    }
    private static let namePrefix = "CFMOTO-REMOTE"

    override init() {
        super.init()
        central = CBCentralManager(delegate: self, queue: queue)
    }

    // MARK: - 对外接口

    func start() {
        queue.async { [self] in
            guard !enabled else { return }
            enabled = true
            Self.isEnabled = true
            beginConnect()
        }
    }

    func stop() {
        queue.async { [self] in
            enabled = false
            Self.isEnabled = false
            central?.stopScan()
            discovered.removeAll()
            notifyDevices()
            if let peripheral {
                peripheral.delegate = nil
                central?.cancelPeripheralConnection(peripheral)
            }
            peripheral = nil
            keyCharacteristic = nil
            deliverConnection(.idle)
            report("蓝牙遥控已关闭")
        }
    }

    func scan() {
        queue.async { [self] in
            guard enabled, let central, central.state == .poweredOn else {
                report(central?.state != .poweredOn ? "请先开启蓝牙" : "请先开启蓝牙遥控功能")
                return
            }
            discovered.removeAll()
            notifyDevices()
            deliverConnection(.scanning)
            report("正在扫描蓝牙遥控…（10 秒自动停止）")
            central.scanForPeripherals(withServices: [UUIDs.service],
                                       options: [CBCentralManagerScanOptionAllowDuplicatesKey: false])
            scanStopWork?.cancel()
            let work = DispatchWorkItem { [weak self] in
                guard let self else { return }
                self.finishScan()
            }
            scanStopWork = work
            queue.asyncAfter(deadline: .now() + 10, execute: work)
        }
    }

    /// 提前结束扫描（扫描按钮在「扫描中」状态下切换为「停止扫描」）。
    func stopScanning() {
        queue.async { [self] in
            finishScan()
        }
    }

    /// 手动断开当前连接；不触发自动重连，停在「未连接」等用户重新操作。
    func disconnect() {
        queue.async { [self] in
            manualDisconnect = true
            scanStopWork?.cancel(); scanStopWork = nil
            central?.stopScan()
            discovered.removeAll()
            notifyDevices()
            if let peripheral {
                peripheral.delegate = nil
                central?.cancelPeripheralConnection(peripheral)
            }
            peripheral = nil
            keyCharacteristic = nil
            deliverConnection(.idle)
            report("已断开遥控器")
        }
    }

    private func finishScan() {
        scanStopWork?.cancel(); scanStopWork = nil
        central?.stopScan()
        if peripheral?.state == .connected {
            deliverConnection(.connected)
            report("扫描结束，保持连接")
        } else {
            deliverConnection(.idle)
            report("扫描结束")
        }
    }

    func connect(_ peripheral: CBPeripheral) {
        queue.async { [self] in
            guard enabled else { return }
            manualDisconnect = false
            scanStopWork?.cancel(); scanStopWork = nil
            central?.stopScan()
            lastTarget = peripheral
            self.peripheral = peripheral
            peripheral.delegate = self
            deliverConnection(.connecting)
            report("连接 \(peripheral.name ?? "遥控器")…")
            central?.connect(peripheral)
        }
    }

    // MARK: - 自动重连

    private func beginConnect() {
        guard enabled else { return }
        if let id = Self.savedIdentifier,
           let known = central?.retrievePeripherals(withIdentifiers: [id]).first {
            lastTarget = known
            peripheral = known
            known.delegate = self
            report("自动连接已保存的遥控器…")
            deliverConnection(.connecting)
            central?.connect(known)
        } else if let target = lastTarget {
            peripheral = target
            target.delegate = self
            report("重新连接 \(target.name ?? "遥控器")…")
            deliverConnection(.connecting)
            central?.connect(target)
        } else {
            deliverConnection(.idle)
            report(Self.savedIdentifier == nil ? "尚未连接过遥控器，请手动扫描" : "已保存的遥控器不在附近，请重新扫描")
        }
    }

    private func scheduleRetry() {
        guard enabled else { return }
        queue.asyncAfter(deadline: .now() + 2) { [weak self] in
            guard let self, self.enabled else { return }
            self.beginConnect()
        }
    }

    private func cleanupPeripheral() {
        peripheral?.delegate = nil
        peripheral = nil
        keyCharacteristic = nil
    }

    // MARK: - Central delegate

    func centralManagerDidUpdateState(_ central: CBCentralManager) {
        if central.state == .poweredOn, enabled { beginConnect() }
    }

    func centralManager(_ central: CBCentralManager, didDiscover peripheral: CBPeripheral,
                        advertisementData: [String: Any], rssi RSSI: NSNumber) {
        guard enabled else { return }
        let name = peripheral.name ?? advertisementData[CBAdvertisementDataLocalNameKey] as? String ?? ""
        guard name.uppercased().hasPrefix(Self.namePrefix) else { return }
        if !discovered.contains(where: { $0.identifier == peripheral.identifier }) {
            discovered.append(peripheral)
            notifyDevices()
        }
    }

    func centralManager(_ central: CBCentralManager, didConnect peripheral: CBPeripheral) {
        Self.savedIdentifier = peripheral.identifier   // 连接成功即保存，下次自动连
        report("已连接 \(peripheral.name ?? "遥控器")，订阅按键…")
        peripheral.discoverServices([UUIDs.service])
    }

    func centralManager(_ central: CBCentralManager, didFailToConnect peripheral: CBPeripheral, error: Error?) {
        report("连接失败：\(error?.localizedDescription ?? "未知错误")，2 秒后重试")
        cleanupPeripheral()
        deliverConnection(.failed)
        scheduleRetry()
    }

    func centralManager(_ central: CBCentralManager, didDisconnectPeripheral peripheral: CBPeripheral, error: Error?) {
        cleanupPeripheral()
        let wasManual = manualDisconnect
        manualDisconnect = false
        if enabled && !wasManual {
            report("已断开，2 秒后重连")
            deliverConnection(.failed)
            scheduleRetry()
        }
    }

    // MARK: - Peripheral delegate

    func peripheral(_ peripheral: CBPeripheral, didDiscoverServices error: Error?) {
        guard error == nil, let service = peripheral.services?.first(where: { $0.uuid == UUIDs.service }) else {
            report("未找到遥控器服务")
            return
        }
        peripheral.discoverCharacteristics([UUIDs.key], for: service)
    }

    func peripheral(_ peripheral: CBPeripheral, didDiscoverCharacteristicsFor service: CBService, error: Error?) {
        guard error == nil, let key = service.characteristics?.first(where: { $0.uuid == UUIDs.key }) else {
            report("未找到按键特征")
            return
        }
        keyCharacteristic = key
        peripheral.setNotifyValue(true, for: key)
    }

    func peripheral(_ peripheral: CBPeripheral, didUpdateNotificationStateFor characteristic: CBCharacteristic, error: Error?) {
        if let error {
            report("订阅按键失败：\(error.localizedDescription)")
            deliverConnection(.failed)
            return
        }
        report("已订阅按键，连接成功")
        deliverConnection(.connected)
    }

    func peripheral(_ peripheral: CBPeripheral, didUpdateValueFor characteristic: CBCharacteristic, error: Error?) {
        guard error == nil, characteristic.uuid == UUIDs.key,
              let data = characteristic.value, data.count >= 1 else { return }
        let code = data[data.startIndex]
        let callback = onKey
        DispatchQueue.main.async { callback?(code) }
    }

    // MARK: - 回调（主线程）

    private func deliverConnection(_ state: ConnectionState) {
        let callback = onConnection
        DispatchQueue.main.async { callback?(state) }
    }

    private func report(_ message: String) {
        let callback = onState
        DispatchQueue.main.async { callback?(message) }
    }

    private func notifyDevices() {
        let devices = discovered.map { Device(name: $0.name ?? "遥控器", peripheral: $0) }
        let callback = onDevicesChanged
        DispatchQueue.main.async { callback?(devices) }
    }
}
