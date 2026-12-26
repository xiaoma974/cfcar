package com.example.carwithin

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.SecureRandom
import java.util.UUID
import org.json.JSONObject
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal data class NinebotVehicle(val address: String, val name: String, val serialLength: Int)
internal data class NinebotBleState(
    val saved: NinebotVehicle? = null,
    val vehicles: List<NinebotVehicle> = emptyList(),
    val devices: List<NinebotVehicle> = emptyList(),
    val status: String = "扫描并选择你的九号车辆",
    val busy: Boolean = false,
    val scanning: Boolean = false,
    val pressButton: Boolean = false,
)

// The service and every posted GATT callback own this state on the main looper.
@SuppressLint("MissingPermission")
internal class NinebotVehicleBle(
    private val context: Context,
    private val log: (String) -> Unit,
    private val navigation: (Boolean, String) -> Unit,
) {
    private enum class Phase { IDLE, SCAN, CONNECT, MTU, DISCOVER, PREPARE, PAIR, AUTH, START, ACTIVE, STOP }
    private val main = Handler(Looper.getMainLooper())
    private val adapter get() = context.getSystemService(BluetoothManager::class.java)?.adapter
    private val store = VehicleStore(context)
    private val mutableState = MutableStateFlow(store.snapshot(NinebotBleState()))
    val state = mutableState.asStateFlow()
    private var phase = Phase.IDLE
    private var scanCallback: ScanCallback? = null
    private var gatt: BluetoothGatt? = null
    private var attempt: NinebotVehicle? = null
    private var pairing = false
    private var recoveries = 0
    private var write: BluetoothGattCharacteristic? = null
    private var writePayloadLimit = DEFAULT_ATT_MTU - ATT_HEADER_SIZE
    private var sending = false
    private val outgoing = ArrayDeque<ByteArray>()
    private var timer: Runnable? = null
    private var writeTimer: Runnable? = null
    private var crypto: NinebotBleProtocol.Crypto? = null
    private var assembler = NinebotBleProtocol.Assembler()
    private var serial = byteArrayOf()
    private var key: ByteArray? = null
    private var readyUntil = 0L
    private var retries = 0

    fun useSize(model: InstrumentModel) {
        if (!model.supportsVehicleBle) return
        if (phase != Phase.IDLE) cancelPairing()
        store.useSize(model.name)
        mutableState.value = store.snapshot(state.value.copy(devices = emptyList()))
    }

    fun scan() {
        if (phase != Phase.IDLE || !checkBluetooth(scan = true)) return
        mutableState.value = state.value.copy(devices = emptyList())
        data class Evidence(val name: String? = null, val serialLength: Int? = null, val connectable: Boolean = false)
        val evidence = mutableMapOf<String, Evidence>()
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                main.post {
                    if (scanCallback !== this) return@post
                    val record = result.scanRecord ?: return@post
                    val address = result.device.address
                    if (address !in evidence && evidence.size >= 150) return@post
                    val (knownName, knownSerial, wasConnectable) = evidence[address] ?: Evidence()
                    val name = record.deviceName?.takeIf { it.isNotBlank() } ?: knownName
                    val id = listOf(0x0f1f, 0x434e, 0x424e).firstNotNullOfOrNull { company ->
                        record.getManufacturerSpecificData(company)?.let { NinebotBleProtocol.advertisement(company, it) }
                    }
                    val serialLength = id?.takeIf { it > 0 } ?: knownSerial ?: id
                    val connectable = result.isConnectable || wasConnectable
                    evidence[address] = Evidence(name, serialLength, connectable)
                    if (name == null || serialLength == null || !connectable) return@post
                    val vehicle = NinebotVehicle(address, name, serialLength)
                    val old = state.value.devices
                    val position = old.indexOfFirst { it.address == address }
                    if (position < 0) mutableState.value = state.value.copy(devices = old + vehicle)
                    else if (old[position] != vehicle) {
                        mutableState.value = state.value.copy(devices = old.toMutableList().apply { set(position, vehicle) })
                    }
                }
            }
            override fun onScanFailed(errorCode: Int) {
                main.post { if (scanCallback === this) finish("九号蓝牙扫描失败（$errorCode）") }
            }
        }
        scanCallback = callback
        update(Phase.SCAN, "正在扫描九号车辆…")
        try {
            val scanner = adapter?.bluetoothLeScanner ?: error("scanner unavailable")
            scanner.startScan(callback)
            later(12_000) { finish("扫描结束，请选择车辆") }
        } catch (_: Exception) {
            finish("无法开始蓝牙扫描，请检查蓝牙与权限")
        }
    }

    fun pair(vehicle: NinebotVehicle) {
        if (phase !in listOf(Phase.IDLE, Phase.SCAN) ||
            (vehicle !in state.value.devices && vehicle !in state.value.vehicles)) return
        if (!checkBluetooth(scan = false)) return
        stopScan()
        pairing = true
        recoveries = 0
        connect(vehicle)
    }

    fun select(vehicle: NinebotVehicle?) {
        if (phase != Phase.IDLE || vehicle != null && vehicle !in state.value.vehicles) return
        if (store.select(vehicle)) {
            mutableState.value = store.snapshot(state.value)
            update(Phase.IDLE, if (vehicle == null) "已关闭九号自动连接" else "启动投屏时自动连接 ${vehicle.name}")
        }
    }

    fun forget(vehicle: NinebotVehicle) {
        if (phase != Phase.IDLE) return
        if (store.forget(vehicle)) {
            mutableState.value = store.snapshot(state.value)
            update(Phase.IDLE, "已删除本机配对记录")
        }
    }

    fun startNavigation(): Boolean {
        val vehicle = state.value.saved ?: return false
        if (phase == Phase.SCAN) finish("已停止扫描")
        if (phase != Phase.IDLE || !checkBluetooth(scan = false)) return false
        pairing = false
        connect(vehicle)
        return true
    }

    fun cancelPairing() {
        if (phase == Phase.SCAN || pairing && phase != Phase.IDLE) finish("已取消车辆配对")
    }

    fun stopNavigation() {
        if (pairing || phase in listOf(Phase.IDLE, Phase.SCAN, Phase.STOP)) return
        if (phase == Phase.START || phase == Phase.ACTIVE) {
            // Finish queued fragments, then flush STOP before closing the GATT link.
            update(Phase.STOP, "正在通知仪表停止导航…")
            if (send(0x23, 0x71, payload = byteArrayOf(0))) {
                later(2_000) { finish("已断开导航蓝牙连接") }
            }
        } else finish("已取消仪表导航连接")
    }

    fun close() {
        stopScan()
        closeLink()
        phase = Phase.IDLE
    }

    private fun checkBluetooth(scan: Boolean): Boolean {
        if (!permissions(scan).all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) {
            update(phase, "请授予九号车辆所需的蓝牙权限")
            return false
        }
        if (adapter?.isEnabled != true) {
            update(phase, "请先开启手机蓝牙")
            return false
        }
        return true
    }

    private fun connect(vehicle: NinebotVehicle) {
        closeLink()
        attempt = vehicle
        assembler = NinebotBleProtocol.Assembler()
        readyUntil = 0
        serial = byteArrayOf()
        retries = 0
        update(Phase.CONNECT, "正在连接 ${vehicle.name}…")
        try {
            crypto = NinebotBleProtocol.Crypto(vehicle.name)
            gatt = adapter?.getRemoteDevice(vehicle.address)?.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
                ?: error("GATT unavailable")
            later(20_000) { fail("车辆蓝牙连接或服务发现超时") }
        } catch (_: Exception) {
            fail("无法连接车辆蓝牙")
        }
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(link: BluetoothGatt, status: Int, newState: Int) {
            current(link) {
                if (phase == Phase.STOP && newState == BluetoothProfile.STATE_DISCONNECTED) finish("已断开导航蓝牙连接")
                else if (status == BluetoothGatt.GATT_SUCCESS && newState == BluetoothProfile.STATE_CONNECTED) {
                    if (phase != Phase.CONNECT) return@current
                    update(Phase.MTU, "车辆蓝牙已连接，正在协商数据包大小…")
                    if (!link.requestMtu(REQUESTED_MTU)) fail("无法发起车辆蓝牙 MTU 协商")
                    else later(8_000) { fail("车辆蓝牙 MTU 协商超时") }
                } else if (status != BluetoothGatt.GATT_SUCCESS || newState == BluetoothProfile.STATE_DISCONNECTED) {
                    if (pairing && phase == Phase.CONNECT && status == GATT_CONNECTION_ERROR) {
                        log("九号蓝牙：建连失败（$status），准备重试")
                        recoverPairing()
                    } else {
                        fail("车辆蓝牙连接已断开（$status）")
                    }
                }
            }
        }

        override fun onMtuChanged(link: BluetoothGatt, mtu: Int, status: Int) {
            current(link) {
                if (phase != Phase.MTU) return@current
                if (status != BluetoothGatt.GATT_SUCCESS || mtu < MIN_AUTH_MTU) {
                    fail("车辆蓝牙 MTU 协商失败，认证需要至少 $MIN_AUTH_MTU 字节（MTU=$mtu，状态=$status）")
                    return@current
                }
                writePayloadLimit = minOf(mtu - ATT_HEADER_SIZE, MAX_ATTRIBUTE_SIZE)
                update(Phase.DISCOVER, "已协商蓝牙 MTU $mtu，正在查找车辆服务…")
                if (!link.discoverServices()) fail("无法发现车辆蓝牙服务")
                else later(12_000) { fail("车辆蓝牙服务发现或通知订阅超时") }
            }
        }

        override fun onServicesDiscovered(link: BluetoothGatt, status: Int) {
            current(link) {
                if (phase != Phase.DISCOVER) return@current
                val service = link.getService(SERVICE)
                val writable = service?.getCharacteristic(WRITE)
                val notify = service?.getCharacteristic(NOTIFY)
                val descriptor = notify?.getDescriptor(CCCD)
                if (status != BluetoothGatt.GATT_SUCCESS || writable == null || descriptor == null ||
                    writable.properties and (BluetoothGattCharacteristic.PROPERTY_WRITE or
                        BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) == 0 ||
                    !link.setCharacteristicNotification(notify, true)) {
                    fail("车辆指令或通知通道不可用")
                    return@current
                }
                write = writable
                val value = if (notify.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0)
                    BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE else BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
                @Suppress("DEPRECATION")
                val accepted = if (Build.VERSION.SDK_INT >= 33)
                    link.writeDescriptor(descriptor, value) == BluetoothStatusCodes.SUCCESS
                else {
                    descriptor.value = value
                    link.writeDescriptor(descriptor)
                }
                if (!accepted) fail("无法订阅车辆通知")
            }
        }

        override fun onDescriptorWrite(link: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            current(link) {
                if (phase != Phase.DISCOVER || descriptor.uuid != CCCD) return@current
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    fail("车辆拒绝订阅蓝牙通知")
                    return@current
                }
                update(Phase.PREPARE, "正在读取车辆认证参数…")
                handshake(0x04, 0x5b, byteArrayOf(), 3, 2_000, "读取车辆认证参数超时")
            }
        }

        override fun onCharacteristicChanged(link: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
            if (characteristic.uuid == NOTIFY) received(link, value.copyOf())
        }

        @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
        override fun onCharacteristicChanged(link: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < 33 && characteristic.uuid == NOTIFY) {
                characteristic.value?.let { received(link, it.copyOf()) }
            }
        }

        override fun onCharacteristicWrite(link: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            current(link) {
                if (characteristic.uuid != WRITE || !sending) return@current
                writeTimer?.let(main::removeCallbacks)
                writeTimer = null
                sending = false
                if (status != BluetoothGatt.GATT_SUCCESS) fail("车辆蓝牙写入失败（$status）")
                else pump()
            }
        }
    }

    private fun current(link: BluetoothGatt, action: () -> Unit) {
        main.post {
            if (gatt !== link) return@post
            try { action() } catch (_: SecurityException) { fail("车辆蓝牙权限已撤销") }
        }
    }

    private fun received(link: BluetoothGatt, bytes: ByteArray) = current(link) {
        assembler.append(bytes) { wire ->
            if (gatt !== link) return@append
            try {
                crypto?.decode(wire)?.let(::handle)
            } catch (_: NinebotBleProtocol.StaleSerial) {
                // Already consumed by this link.
            } catch (_: GeneralSecurityException) {
                if (phase == Phase.PAIR && readyUntil == 0L) recoverPairing()
                else if (phase == Phase.AUTH) fail("车辆密钥认证失败，请重新配对")
                else log("九号蓝牙：忽略认证校验失败的通知")
            }
        }
    }

    private fun handle(frame: NinebotBleProtocol.Frame) {
        if (frame.dst != 0x3e) return
        if (frame.src == 0x23 && frame.command == 0x71) {
            when {
                phase == Phase.START && frame.isNavigationAck() -> {
                    update(Phase.ACTIVE, "仪表已确认开启导航")
                    navigation(true, state.value.status)
                }
                phase in listOf(Phase.START, Phase.ACTIVE) && frame.index == 0x30 ->
                    send(0x23, 0x71, 0x30, byteArrayOf(1))
                phase == Phase.ACTIVE && frame.index == 0xff && frame.payload.contentEquals(byteArrayOf(0)) -> {
                    update(Phase.STOP, "仪表已退出导航")
                    navigation(false, state.value.status)
                    if (send(0x23, 0x71, 0xff)) later(2_000) { finish("仪表已退出导航") }
                }
            }
            return
        }
        if (frame.src != 0x04) return
        when {
            phase == Phase.PREPARE && frame.command == 0x5b -> prepare(frame)
            phase == Phase.PAIR && frame.command == 0x5c && frame.index == 0 && readyUntil == 0L -> {
                readyUntil = SystemClock.elapsedRealtime() + 60_000
                update(Phase.PAIR, "车机已就绪，请现在短按一下车上的 P 键", pressButton = true)
                pairProbe()
            }
            phase == Phase.PAIR && frame.command == 0x5c && frame.index == 1 -> authenticate()
            phase == Phase.AUTH && frame.command == 0x5d -> {
                if (frame.index != 1) fail("车辆未接受本机密钥，请重新配对")
                else if (pairing) {
                    val vehicle = attempt ?: return
                    try {
                        store.save(vehicle, checkNotNull(key))
                        mutableState.value = store.snapshot(state.value)
                        finish("已配对 ${vehicle.name}，启动 CarLife 时可自动唤醒仪表")
                    } catch (_: Exception) { fail("无法保存车辆配对密钥") }
                } else {
                    update(Phase.START, "车辆已认证，等待仪表确认开启导航…")
                    handshake(0x23, 0x71, byteArrayOf(1), 5, 1_000, "仪表开启导航确认超时")
                }
            }
        }
    }

    private fun prepare(frame: NinebotBleProtocol.Frame) {
        val remaining = frame.payload.size - 16
        val advertised = attempt?.serialLength ?: 0
        val length = if (advertised in 1..remaining) advertised else remaining
        if (length !in 1..64) {
            fail("车辆返回的认证参数长度无效")
            return
        }
        serial = frame.payload.copyOfRange(16, 16 + length)
        crypto?.startSerial(frame.payload.copyOf(16))
        if (pairing) {
            key = ByteArray(32).also { SecureRandom().nextBytes(it) }
            update(Phase.PAIR, "正在等待车机进入配对状态，请先不要按 P 键")
            pairProbe()
        } else {
            key = try { if (frame.index != 0) store.load(checkNotNull(attempt)) else null }
            catch (_: Exception) { null }
            if (key == null) fail("车辆配对密钥不可用，请打开车辆配对重新配对")
            else authenticate()
        }
    }

    private fun authenticate() {
        crypto?.authenticateWith(checkNotNull(key))
        update(Phase.AUTH, "正在认证车辆密钥…")
        handshake(0x04, 0x5d, serial, 3, 2_000, "车辆密钥认证超时，请重新配对")
    }

    private fun handshake(dst: Int, cmd: Int, payload: ByteArray, count: Int, delay: Long, failure: String) {
        if (count == 0) { fail(failure); return }
        if (sending || outgoing.isNotEmpty()) {
            later(delay) { handshake(dst, cmd, payload, count, delay, failure) }
        } else if (send(dst, cmd, payload = payload)) {
            later(delay) { handshake(dst, cmd, payload, count - 1, delay, failure) }
        }
    }

    private fun pairProbe() {
        if (readyUntil == 0L && retries++ >= 8) { recoverPairing(); return }
        if (readyUntil != 0L && SystemClock.elapsedRealtime() >= readyUntil) {
            fail("等待 P 键确认超时，请重新配对")
            return
        }
        if (sending || outgoing.isNotEmpty() || send(0x04, 0x5c, payload = checkNotNull(key))) {
            later(1_000, ::pairProbe)
        }
    }

    private fun recoverPairing() {
        val vehicle = attempt ?: return
        if (recoveries++ >= 2) { fail("车辆未进入配对状态，请重试并等待 P 键提示"); return }
        closeLink()
        update(Phase.CONNECT, "正在重新连接车辆，请先不要按 P 键…")
        later(1_500) { connect(vehicle) }
    }

    private fun send(dst: Int, cmd: Int, index: Int = 0, payload: ByteArray = byteArrayOf()): Boolean {
        return try {
            val packet = checkNotNull(crypto).encode(dst, cmd, index, payload)
            check(outgoing.size < 16)
            for (start in packet.indices step writePayloadLimit) {
                outgoing.add(packet.copyOfRange(start, minOf(start + writePayloadLimit, packet.size)))
            }
            pump()
            gatt != null
        } catch (_: Exception) {
            fail("车辆蓝牙指令发送失败")
            false
        }
    }

    @Suppress("DEPRECATION")
    private fun pump() {
        if (sending) return
        val packet = outgoing.removeFirstOrNull()
        if (packet == null) {
            if (phase == Phase.STOP) finish(state.value.status.replace("正在通知仪表停止导航…", "已发送停止导航指令"))
            return
        }
        val link = gatt ?: return
        val characteristic = write ?: return fail("车辆指令通道尚未就绪")
        val type = if (characteristic.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0)
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE else BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        val accepted = if (Build.VERSION.SDK_INT >= 33)
            link.writeCharacteristic(characteristic, packet, type) == BluetoothStatusCodes.SUCCESS
        else {
            characteristic.writeType = type
            characteristic.value = packet
            link.writeCharacteristic(characteristic)
        }
        if (!accepted) { fail("车辆蓝牙写入未提交"); return }
        sending = true
        writeTimer = Runnable { fail("车辆蓝牙写入超时") }.also { main.postDelayed(it, 2_000) }
    }

    private fun update(next: Phase, message: String, pressButton: Boolean = false) {
        cancelTimer()
        phase = next
        mutableState.value = state.value.copy(status = message, busy = next != Phase.IDLE,
            scanning = next == Phase.SCAN, pressButton = pressButton)
        val detail = attempt?.name?.let { message.replace(it, "车辆") } ?: message
        log("九号蓝牙：$detail")
    }

    private fun fail(message: String) {
        val signal = !pairing && phase in listOf(Phase.CONNECT, Phase.MTU, Phase.DISCOVER, Phase.PREPARE, Phase.AUTH, Phase.START, Phase.ACTIVE)
        finish(message)
        if (signal) navigation(false, message)
    }

    private fun finish(message: String) {
        stopScan()
        closeLink()
        pairing = false
        update(Phase.IDLE, message)
        attempt = null
    }

    private fun closeLink() {
        cancelTimer()
        writeTimer?.let(main::removeCallbacks)
        writeTimer = null
        val previous = gatt
        gatt = null
        runCatching { previous?.disconnect() }
        runCatching { previous?.close() }
        write = null
        writePayloadLimit = DEFAULT_ATT_MTU - ATT_HEADER_SIZE
        sending = false
        outgoing.clear()
        key?.fill(0)
        key = null
        crypto = null
    }

    private fun stopScan() {
        val previous = scanCallback ?: return
        scanCallback = null
        runCatching { adapter?.bluetoothLeScanner?.stopScan(previous) }
    }

    private fun cancelTimer() {
        timer?.let(main::removeCallbacks)
        timer = null
    }

    private fun later(delay: Long, action: () -> Unit) {
        cancelTimer()
        timer = Runnable(action).also { main.postDelayed(it, delay) }
    }

    companion object {
        private const val REQUESTED_MTU = 247
        private const val DEFAULT_ATT_MTU = 23
        private const val ATT_HEADER_SIZE = 3
        private const val MAX_ATTRIBUTE_SIZE = 512
        private const val GATT_CONNECTION_ERROR = 133
        // The captured PRE_COMM notification is 43 bytes plus the 3-byte ATT header.
        private const val MIN_AUTH_MTU = 46
        private val SERVICE = UUID.fromString("6e400001-b5a3-f393-e0a9-e50e24dcca9e")
        private val WRITE = UUID.fromString("6e400002-b5a3-f393-e0a9-e50e24dcca9e")
        private val NOTIFY = UUID.fromString("6e400003-b5a3-f393-e0a9-e50e24dcca9e")
        private val CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        fun permissions(scan: Boolean): Array<String> = when {
            Build.VERSION.SDK_INT >= 31 -> if (scan)
                arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
            else arrayOf(Manifest.permission.BLUETOOTH_CONNECT)
            Build.VERSION.SDK_INT < 31 && scan -> arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
            else -> emptyArray()
        }
    }
}

private class VehicleStore(context: Context) {
    private val prefs = context.getSharedPreferences("ninebot_vehicle", Context.MODE_PRIVATE)
    private val alias = "carwithin.ninebot.vehicle.v1"

    private fun records(): JSONObject {
        prefs.getString("garage", null)?.let { return JSONObject(it) }
        val address = prefs.getString("address", null) ?: return JSONObject()
        val name = prefs.getString("name", null) ?: return JSONObject()
        val key = prefs.getString("key", null) ?: return JSONObject()
        return JSONObject().put(address, record(NinebotVehicle(address, name, prefs.getInt("serial_length", 0)), key))
    }

    private fun record(vehicle: NinebotVehicle, key: String) = JSONObject()
        .put("name", vehicle.name).put("serial", vehicle.serialLength).put("key", key)

    private var size: String? = null

    fun useSize(value: String) {
        size = value
        if (!prefs.getBoolean("size_migrated", false)) {
            val previous = prefs.getString("selected_address", prefs.getString("address", null))
            prefs.edit().putString("selected_address_$value", previous)
                .putBoolean("size_migrated", true).commit()
        }
    }

    private fun selectionKey() = size?.let { "selected_address_$it" } ?: "selected_address"
    private fun selected() = prefs.getString(selectionKey(), prefs.getString("address", null)
        .takeUnless { prefs.getBoolean("size_migrated", false) })

    fun snapshot(state: NinebotBleState): NinebotBleState {
        val data = records()
        val vehicles = data.keys().asSequence().mapNotNull { address ->
            data.optJSONObject(address)?.let { NinebotVehicle(address, it.getString("name"), it.optInt("serial")) }
        }.sortedWith(compareBy<NinebotVehicle> { it.name }.thenBy { it.address }).toList()
        return state.copy(saved = vehicles.firstOrNull { it.address == selected() }, vehicles = vehicles)
    }

    fun save(vehicle: NinebotVehicle, password: ByteArray) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secret(create = true))
        cipher.updateAAD(vehicle.address.toByteArray(Charsets.UTF_8))
        val encrypted = Base64.encodeToString(cipher.iv + cipher.doFinal(password), Base64.NO_WRAP)
        val data = records()
        val selection = vehicle.address
        data.put(vehicle.address, record(vehicle, encrypted))
        check(write(data, selection))
    }

    fun load(vehicle: NinebotVehicle): ByteArray? {
        val entry = records().optJSONObject(vehicle.address) ?: return null
        val bytes = Base64.decode(entry.getString("key"), Base64.NO_WRAP)
        require(bytes.size == 60)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, secret(create = false), GCMParameterSpec(128, bytes.copyOf(12)))
        cipher.updateAAD(vehicle.address.toByteArray(Charsets.UTF_8))
        return cipher.doFinal(bytes, 12, bytes.size - 12)
    }

    fun select(vehicle: NinebotVehicle?) = write(records(), vehicle?.address)

    fun forget(vehicle: NinebotVehicle): Boolean {
        val data = records()
        if (data.remove(vehicle.address) == null) return false
        val editor = changed(data)
        prefs.all.filter { (key, value) -> key.startsWith("selected_address") && value == vehicle.address }
            .keys.forEach { editor.remove(it) }
        return editor.commit()
    }

    private fun changed(data: JSONObject) = prefs.edit().putString("garage", data.toString())
        .remove("address").remove("name").remove("serial_length").remove("key")

    private fun write(data: JSONObject, selection: String?) =
        changed(data).putString(selectionKey(), selection).commit()

    private fun secret(create: Boolean): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        check(create)
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(spec)
            generateKey()
        }
    }
}
