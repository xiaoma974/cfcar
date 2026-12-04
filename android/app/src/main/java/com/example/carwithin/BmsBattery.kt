// Read-only frame layouts adapted from the CarWithin iOS maibms adapters (MIT).
package com.example.carwithin

import android.annotation.SuppressLint
import android.bluetooth.*
import android.bluetooth.le.*
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal enum class ReadOnlyBms(val title: String, val request: ByteArray) {
    ANT("蚂蚁保护板", byteArrayOf(0x7e, -95, 1, 0, 0, -11, 0x58, 0x62, -86, 0x55)),
    JBD("嘉佰达保护板", byteArrayOf(-35, -91, 3, 0, -1, -3, 0x77)),
    JK("极空保护板", ByteArray(0)),
    YANYANG("彦阳保护板", ByteArray(0)),
    LANBAO("蓝宝电量计", ByteArray(0)),
    LUXING("陆行电量计", ByteArray(0)),
    DL("电岭电量计", ByteArray(0));

    val hasSession get() = this in listOf(JBD, YANYANG, LANBAO, LUXING, DL)
    val isMeter get() = this in listOf(LANBAO, LUXING, DL)

    fun channels(): List<Triple<String, String, String>> = when (this) {
        JBD -> listOf(Triple("ff00", "ff02", "ff01"), Triple("ffe0", "ffe1", "ffe1"))
        LANBAO, LUXING -> listOf(Triple("ffe0", "ffe2", "ffe1"))
        DL -> listOf(Triple("ffe0", "ffe1", "ffe2"))
        YANYANG -> listOf(Triple("ffe0", "ffe2", "ffe1"), Triple("ffe0", "ffe1", "ffe1"),
            Triple("fee9", "d44bc439-abfd-45a2-b575-925416129600", "fee1"),
            Triple("fee9", "8ec90001-f315-4f60-9fb8-838830daea50", "8ec90002-f315-4f60-9fb8-838830daea50"))
        else -> listOf(Triple("ffe0", "ffe1", "ffe1"))
    }

    fun decode(packet: ByteArray, jkVersion: Int = 0): BmsReading? {
        fun u(i: Int) = packet[i].toInt() and 255
        fun be(i: Int) = (u(i) shl 8) or u(i + 1)
        fun le(i: Int) = u(i) or (u(i + 1) shl 8)
        return when (this) {
            JBD -> {
                if (packet.size < 30 || u(0) != 0xdd || u(1) != 3 || u(2) != 0 ||
                    u(3) + 7 != packet.size || u(packet.lastIndex) != 0x77) return null
                val sum = (2 until packet.size - 3).sumOf(::u)
                if (be(packet.size - 3) != (-sum and 65535) || u(23) > 100 || u(25) !in 1..32 ||
                    u(26) > 16 || 23 + u(26) * 2 > u(3) || be(4) == 0) return null
                val factor = if (u(24) and 128 != 0) .1 else .01
                BmsReading(u(23), be(4) / 100.0, -be(6).toShort() * factor,
                    be(8) * factor, be(10) * factor,
                    temperature = (0 until u(26)).map { be(27 + it * 2) }.filter { it in 2231..4731 }
                        .maxOrNull()?.let { (it - 2731) / 10.0 },
                    details = mapOf("循环次数" to be(12).toString(), "串数" to u(25).toString()))
            }
            JK -> {
                if (jkVersion == 0 || !validJk(packet) || u(4) != 2) return null
                fun int32(i: Int) = le(i) or (le(i + 2) shl 16)
                val offset = if (jkVersion < 11) -32 else 0
                val slots = if (jkVersion < 11) 24 else 32
                val mask = int32(70 + offset / 2)
                val registered = (0 until slots).filter { mask and (1 shl it) != 0 }
                val validInteger = registered.isNotEmpty() && registered.all { le(6 + it * 2) in 500..6000 }
                val floats = (0 until 24).map { Float.fromBits(int32(6 + it * 4)).toDouble() }
                val validFloat = floats.count { it in 0.5..6.0 } >= 2 && floats.all { it == 0.0 || it in 0.5..6.0 }
                if (validInteger == validFloat) return null
                if (validFloat) {
                    val cells = floats.take(floats.indexOfLast { it != 0.0 } + 1)
                    if (cells.any { it == 0.0 } || u(220) > 2) return null
                    BmsReading(null, cells.sum(), null, null, null, cells)
                } else {
                    val voltage = int32(150 + offset) / 1000.0
                    if (voltage <= 0 || voltage > 200) return null
                    BmsReading(u(173 + offset).takeIf { it <= 100 }, voltage, -int32(158 + offset) / 1000.0,
                        int32(174 + offset).toUInt().toLong() / 1000.0, int32(178 + offset).toUInt().toLong() / 1000.0,
                        (0..registered.last()).map { if (it in registered) le(6 + it * 2) / 1000.0 else null })
                }
            }
            ANT -> {
                if (packet.size < 108 || u(0) != 0x7e || u(1) !in listOf(0xa1, 0xc1) ||
                    u(2) != 0x11 || u(3) != 0 || u(4) != 0 || u(5) + 8 != packet.size) return null
                var crc = 65535
                for (i in 1 until packet.size - 2) {
                    crc = crc xor u(i)
                    repeat(8) { crc = if (crc and 1 == 0) crc ushr 1 else (crc ushr 1) xor 0xa001 }
                }
                if (crc != le(packet.size - 2)) return null
                val temps = u(8)
                val cells = u(9)
                val core = 34 + 2 * (temps + cells)
                if (temps > 16 || cells !in 1..64 || core + 70 > packet.size - 2 ||
                    le(core + 8) > 100 || le(core + 4) == 0) return null
                fun cap(offset: Int) = (le(offset).toLong() + (le(offset + 2).toLong() shl 16)) / 1_000_000.0
                BmsReading(le(core + 8), le(core + 4) / 100.0, le(core + 6).toShort() / 10.0,
                    cap(core + 20), cap(core + 16),
                    cells = (0 until cells).map {
                        val raw = le(34 + 2 * it)
                        if (raw == 65535) null else (raw and 8191).takeIf { it in 500..6000 }?.div(1000.0)
                    },
                    temperature = (0 until temps).map { le(34 + cells * 2 + it * 2).toShort().toInt() }
                        .filter { it != -40 && it in -50..200 }.maxOrNull()?.toDouble(),
                    power = le(core + 28) or (le(core + 30) shl 16))
            }
            else -> null
        }
    }
}

private fun validJk(packet: ByteArray): Boolean =
    packet.size == 300 && packet[0] == 0x55.toByte() && packet[1] == 0xaa.toByte() &&
        packet[2] == 0xeb.toByte() && packet[3] == 0x90.toByte() &&
        (0 until 299).sumOf { packet[it].toInt() }.toByte() == packet[299]

private fun jkRead(command: Int) = ByteArray(20).apply {
    byteArrayOf(-86, 0x55, -112, -21, command.toByte()).copyInto(this)
    this[19] = sumOf { it.toInt() }.toByte()
}

internal data class BmsReading(val percent: Int?, val volts: Double?, val amps: Double?, val remaining: Double?,
    val capacity: Double?, val cells: List<Double?> = emptyList(), val temperature: Double? = null,
    val power: Int? = null, val delta: Double? = null, val details: Map<String, String> = emptyMap()) {
    val cellDelta get() = delta ?: cells.filterNotNull().let { values ->
        if (values.size >= 2) values.max() - values.min() else null
    }
    val watts get() = power ?: if (volts != null && amps != null) (volts * amps).toInt() else null

    fun summary() = listOfNotNull(percent?.let { "$it%" },
        volts?.let { String.format(java.util.Locale.ROOT, "%.2f V", it) },
        amps?.let { String.format(java.util.Locale.ROOT, "%.1f A", it) },
        if (remaining != null && capacity != null) String.format(java.util.Locale.ROOT, "%.1f/%.1f Ah", remaining, capacity) else null
    ).joinToString(" · ")
}

internal data class BmsDevice(val device: BluetoothDevice, val label: String, val protocol: ReadOnlyBms)
internal data class BmsState(
    val scanning: Boolean = false,
    val devices: List<BmsDevice> = emptyList(),
    val connected: String? = null,
    val address: String? = null,
    val reading: BmsReading? = null,
    val status: String = "",
)

@SuppressLint("MissingPermission")
internal class BmsBattery(private val context: Context, private val overlay: (BmsReading?) -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    private val adapter get() = context.getSystemService(BluetoothManager::class.java)?.adapter
    private val mutable = MutableStateFlow(BmsState())
    val state = mutable.asStateFlow()
    private var scan: ScanCallback? = null
    private var gatt: BluetoothGatt? = null
    private var protocol: ReadOnlyBms? = null
    private var write: BluetoothGattCharacteristic? = null
    private var notify: BluetoothGattCharacteristic? = null
    private var session: BmsReadSession? = null
    private val prefs = context.getSharedPreferences("bms_devices", Context.MODE_PRIVATE)
    var lanbaoCode: String
        get() = prefs.getString("lanbao_match", "").orEmpty()
        set(value) { if (value.isEmpty() || value.matches(Regex("[0-9]{6}|[0-9a-fA-F]{12}")))
            prefs.edit().putString("lanbao_match", value).apply() }
    var jbdPassword = ""
    private var buffer = ByteArray(0)
    private var lastReading = 0L
    private var jkVersion = 0
    private val timeout = Runnable { disconnect("连接或订阅超时") }
    private val scanLimit = Runnable { stopScan() }
    private val poll = object : Runnable {
        override fun run() {
            val connection = gatt ?: return
            val target = write ?: return
            val kind = protocol ?: return
            val type = if (target.properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0)
                BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT else BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            val request = try {
                when {
                    kind.hasSession -> session?.request(SystemClock.elapsedRealtime())
                    kind == ReadOnlyBms.JK -> jkRead(if (jkVersion == 0) 0x97 else 0x96)
                    else -> kind.request
                }
            } catch (failure: Exception) {
                disconnect("只读协议初始化失败：${failure.message.orEmpty()}")
                return
            }
            if (request != null) runCatching {
                if (android.os.Build.VERSION.SDK_INT >= 33) connection.writeCharacteristic(target, request, type)
                else {
                    target.writeType = type
                    target.value = request
                    connection.writeCharacteristic(target)
                }
            }
            if (SystemClock.elapsedRealtime() - lastReading >= 5000) {
                mutable.value = mutable.value.copy(reading = null, status = (session as? JbdBmsSession)?.error ?: "等待有效电池数据")
                overlay(null)
            }
            main.postDelayed(this, 1200)
        }
    }

    fun start() {
        if (scan != null) return
        val scanner = runCatching { adapter?.bluetoothLeScanner }.getOrNull() ?: return
        val callback = object : ScanCallback() {
            override fun onScanResult(type: Int, result: ScanResult) {
                val name = result.scanRecord?.deviceName.orEmpty()
                val upper = name.uppercase(java.util.Locale.ROOT)
                val kind = when {
                    upper.startsWith("CJ01") -> return
                    upper.startsWith("ANT") -> ReadOnlyBms.ANT
                    upper.startsWith("YYBMS") || upper.startsWith("YY-") || upper.startsWith("彦阳") ||
                        upper.matches(Regex("BT[0-9]+")) -> ReadOnlyBms.YANYANG
                    upper.startsWith("EM2APP") -> ReadOnlyBms.LUXING
                    upper.startsWith("BLUEBABE") || upper.startsWith("BLUE") || upper.startsWith("LB") -> ReadOnlyBms.LANBAO
                    upper.startsWith("DL-BMS") ||
                        result.scanRecord?.getManufacturerSpecificData(0x6c64)?.let {
                            it.size >= 4 && it.copyOf(4).contentEquals(byteArrayOf(0x6b, 0x6a, 0x6d, 0x6b))
                        } == true -> ReadOnlyBms.DL
                    upper.startsWith("JK-") || upper.startsWith("JK_") || upper.startsWith("极空") -> ReadOnlyBms.JK
                    upper.startsWith("JBD") || upper.startsWith("XIAOXIANG") || upper.startsWith("嘉佰达") ||
                        upper.startsWith("DP04S") || upper.startsWith("GJ-") || upper.matches(Regex("AP2[0-9]S.*")) ||
                        result.scanRecord?.serviceUuids?.any { it.uuid == uuid("ff00") } == true -> ReadOnlyBms.JBD
                    result.scanRecord?.serviceUuids?.any { it.uuid == uuid("fee9") } == true -> ReadOnlyBms.YANYANG
                    else -> return
                }
                main.post {
                    if (scan !== this || mutable.value.devices.any { it.device.address == result.device.address }) return@post
                    val candidate = BmsDevice(result.device, name.ifBlank { kind.title }, kind)
                    mutable.value = mutable.value.copy(devices = (mutable.value.devices + candidate).take(24))
                }
            }
            override fun onScanFailed(error: Int) { main.post { if (scan === this) { stopScan(); mutable.value = mutable.value.copy(status = "扫描失败（$error）") } } }
        }
        scan = callback
        mutable.value = mutable.value.copy(scanning = true, devices = emptyList(), status = "扫描附近的保护板和电量计")
        if (runCatching { scanner.startScan(callback) }.isSuccess) main.postDelayed(scanLimit, 15000)
        else stopScan()
    }

    fun stopScan() {
        main.removeCallbacks(scanLimit)
        val callback = scan ?: return
        scan = null
        runCatching { adapter?.bluetoothLeScanner?.stopScan(callback) }
        mutable.value = mutable.value.copy(scanning = false, status = "")
    }

    fun connect(selection: BmsDevice) {
        if (state.value.devices.none { it.device.address == selection.device.address }) return
        stopScan()
        disconnect("")
        protocol = selection.protocol
        session = try {
            when {
                selection.protocol == ReadOnlyBms.DL -> DlBmsSession()
                selection.protocol == ReadOnlyBms.JBD -> JbdBmsSession(jbdPassword)
                selection.protocol.hasSession -> MeterBmsSession(selection.protocol, lanbaoCode)
                else -> null
            }
        } catch (failure: Exception) {
            disconnect("读数协议不可用：${failure.message.orEmpty()}")
            return
        }
        mutable.value = mutable.value.copy(connected = selection.label, address = selection.device.address, status = "连接中")
        gatt = runCatching { selection.device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE) }.getOrNull()
        if (gatt == null) disconnect("无法连接，请检查蓝牙权限")
        else main.postDelayed(timeout, 12000)
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(link: BluetoothGatt, status: Int, state: Int) {
            main.post {
                if (link !== gatt) return@post
                if (status != BluetoothGatt.GATT_SUCCESS || state == BluetoothProfile.STATE_DISCONNECTED) disconnect("蓝牙连接已断开（$status）")
                else if (state == BluetoothProfile.STATE_CONNECTED) {
                    if (protocol == ReadOnlyBms.DL) {
                        if (!link.requestMtu(185)) disconnect("电岭需要更大的蓝牙 MTU")
                    } else if (!link.discoverServices()) disconnect("无法发现服务")
                }
            }
        }
        override fun onMtuChanged(link: BluetoothGatt, mtu: Int, status: Int) {
            main.post {
                if (link !== gatt || protocol != ReadOnlyBms.DL) return@post
                if (status != BluetoothGatt.GATT_SUCCESS || mtu < 82) disconnect("电岭握手需要 MTU ≥ 82")
                else if (!link.discoverServices()) disconnect("无法发现服务")
            }
        }
        override fun onServicesDiscovered(link: BluetoothGatt, status: Int) {
            main.post {
                if (link !== gatt) return@post
                if (status != BluetoothGatt.GATT_SUCCESS) { disconnect("服务发现失败"); return@post }
                val channel = protocol?.channels()?.firstNotNullOfOrNull { (service, tx, rx) ->
                    val group = link.getService(uuid(service)) ?: return@firstNotNullOfOrNull null
                    val sender = group.getCharacteristic(uuid(tx)) ?: return@firstNotNullOfOrNull null
                    val receiver = group.getCharacteristic(uuid(rx)) ?: return@firstNotNullOfOrNull null
                    if (sender.properties and (BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) == 0 ||
                        receiver.properties and (BluetoothGattCharacteristic.PROPERTY_NOTIFY or BluetoothGattCharacteristic.PROPERTY_INDICATE) == 0)
                        return@firstNotNullOfOrNull null
                    sender to receiver
                }
                val tx = channel?.first
                val rx = channel?.second
                val cccd = rx?.getDescriptor(uuid("2902"))
                if (tx == null || rx == null || cccd == null || !link.setCharacteristicNotification(rx, true)) {
                    disconnect("未找到对应的只读电池通道")
                    return@post
                }
                write = tx
                notify = rx
                val flags = if (rx.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0)
                    BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE else BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
                val sent = if (android.os.Build.VERSION.SDK_INT >= 33) link.writeDescriptor(cccd, flags) == BluetoothStatusCodes.SUCCESS
                else { cccd.value = flags; link.writeDescriptor(cccd) }
                if (!sent) disconnect("无法订阅电池数据")
            }
        }
        override fun onDescriptorWrite(link: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            main.post {
                if (link !== gatt) return@post
                if (status != BluetoothGatt.GATT_SUCCESS) disconnect("订阅电池数据失败")
                else {
                    main.removeCallbacks(timeout)
                    mutable.value = mutable.value.copy(status = "等待读数")
                    poll.run()
                }
            }
        }
        override fun onCharacteristicChanged(link: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) =
            received(link, characteristic, value.copyOf())
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(link: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            characteristic.value?.let { received(link, characteristic, it.copyOf()) }
        }
    }

    private fun received(link: BluetoothGatt, characteristic: BluetoothGattCharacteristic, portion: ByteArray) {
        main.post {
            if (link !== gatt || characteristic !== notify || portion.size > 512) return@post
            val kind = protocol ?: return@post
            if (kind.hasSession) {
                try {
                    session?.append(portion, SystemClock.elapsedRealtime())?.forEach(::publish)
                } catch (failure: Exception) {
                    disconnect("电池协议读取失败：${failure.message.orEmpty()}")
                }
                return@post
            }
            buffer = (buffer + portion).takeLast(1024).toByteArray()
            val header = when (kind) {
                ReadOnlyBms.ANT -> 0x7e
                ReadOnlyBms.JBD -> 0xdd
                ReadOnlyBms.JK -> 0x55
                else -> return@post
            }
            val minimum = if (kind == ReadOnlyBms.ANT) 6 else 4
            while (buffer.size >= minimum) {
                if (buffer[0].toInt() and 255 != header) {
                    buffer = buffer.copyOfRange(1, buffer.size)
                    continue
                }
                if (kind == ReadOnlyBms.JK && (buffer[1] != 0xaa.toByte() || buffer[2] != 0xeb.toByte() || buffer[3] != 0x90.toByte())) {
                    buffer = buffer.copyOfRange(1, buffer.size)
                    continue
                }
                val total = when (kind) {
                    ReadOnlyBms.ANT -> (buffer[5].toInt() and 255) + 8
                    ReadOnlyBms.JBD -> (buffer[3].toInt() and 255) + 7
                    ReadOnlyBms.JK -> 300
                    else -> return@post
                }
                if (buffer.size < total) break
                val packet = buffer.copyOfRange(0, total)
                val jk = kind == ReadOnlyBms.JK && validJk(packet)
                if (jk && packet[4] == 3.toByte()) {
                    val model = String(packet, 6, 16, Charsets.US_ASCII).substringBefore('\u0000')
                    if (model.startsWith("JK", ignoreCase = true)) {
                        val software = String(packet, 30, 8, Charsets.US_ASCII).substringBefore('\u0000')
                        jkVersion = software.trim().trimStart('V', 'v').substringBefore('.').toIntOrNull()?.takeIf { it in 1..99 } ?: 0
                    }
                }
                val reading = kind.decode(packet, jkVersion)
                buffer = buffer.copyOfRange(if (reading != null || jk) total else 1, buffer.size)
                if (reading != null) publish(reading)
            }
        }
    }

    private fun publish(reading: BmsReading) {
        lastReading = SystemClock.elapsedRealtime()
        mutable.value = mutable.value.copy(reading = reading, status = "只读连接")
        overlay(reading)
    }

    fun disconnect(message: String = "") {
        main.removeCallbacks(timeout)
        main.removeCallbacks(poll)
        val previous = gatt
        gatt = null
        runCatching { previous?.close() }
        if (write != null) overlay(null)
        write = null
        notify = null
        session?.close()
        session = null
        protocol = null
        buffer = ByteArray(0)
        lastReading = 0
        jkVersion = 0
        mutable.value = mutable.value.copy(connected = null, address = null, reading = null, status = message)
    }

    private fun uuid(short: String) = UUID.fromString(if (short.length == 4) "0000$short-0000-1000-8000-00805f9b34fb" else short)
}
