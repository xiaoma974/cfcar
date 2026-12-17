package com.example.carwithin

// Read-only Android port of the CarWithin iOS meter adapters. See maibms MIT notice.
internal interface BmsReadSession : AutoCloseable {
    fun request(now: Long): ByteArray?
    fun append(bytes: ByteArray, now: Long): List<BmsReading>
    override fun close() {}
}

internal class BmsBytes(private val bytes: ByteArray) {
    fun u(i: Int) = bytes[i].toInt() and 255
    fun be(i: Int) = (u(i) shl 8) or u(i + 1)
    fun le(i: Int) = u(i) or (u(i + 1) shl 8)
    fun be32(i: Int) = (be(i) shl 16) or be(i + 2)
    fun le32(i: Int) = le(i) or (le(i + 2) shl 16)
    fun u32(i: Int) = le32(i).toUInt().toLong()
    fun text(i: Int, count: Int) = bytes.copyOfRange(i, i + count).takeWhile { it != 0.toByte() }
        .filter { it in 32..126 }.toByteArray().toString(Charsets.US_ASCII).trim()
}

internal fun bmsCrc(bytes: ByteArray, polynomial: Int = 0xa001): Int {
    var crc = 65535
    for (byte in bytes) {
        crc = crc xor (byte.toInt() and 255)
        repeat(8) { crc = if (crc and 1 == 0) crc ushr 1 else (crc ushr 1) xor polynomial }
    }
    return crc
}

internal fun bmsWithCrc(bytes: ByteArray, polynomial: Int = 0xa001, bigEndian: Boolean = false): ByteArray {
    val crc = bmsCrc(bytes, polynomial)
    val low = crc.toByte()
    val high = (crc ushr 8).toByte()
    return bytes + if (bigEndian) byteArrayOf(high, low) else byteArrayOf(low, high)
}

internal class MeterBmsSession(private val kind: ReadOnlyBms, match: String) : BmsReadSession {
    private data class Query(val register: Int, val count: Int)
    private val luxing = listOf(Query(4000, 89), Query(4092, 54), Query(4200, 45), Query(4152, 48))
    private val lanbaoCode = match.takeIf { it.matches(Regex("[0-9]{6}")) }?.map { (it - '0').toByte() }?.toByteArray()
        ?: match.takeIf { it.matches(Regex("[0-9a-fA-F]{12}")) }
            ?.chunked(2)?.map { it.toInt(16).toByte() }?.toByteArray() ?: ByteArray(6) { 6 }
    private var step = 0
    private var address = 1
    private var yyLayout = 0
    private var yyProbes = 0
    private var yyAddressTried = false
    private var yyCells = 0
    private var yySensors = Triple(0, 0, 0)
    private var yyThermal = true
    private var halt = false
    private var latest: BmsReading? = null
    private var lastMain = -10000L
    private var capacity: Double? = null
    private var lastAuxiliary = -20000L
    private val details = linkedMapOf<String, String>()
    private var relayAt = -20000L
    private var cyclesAt = -20000L
    private var buffer = ByteArray(0)
    private var pending: Query? = null
    private var sent = 0L

    override fun request(now: Long): ByteArray? {
        if (halt) return null
        pending?.let { query ->
            if (now - sent < 2800) return null
            advance(query, timedOut = true)
            pending = null
            buffer = ByteArray(0)
        }
        val query = when (kind) {
            ReadOnlyBms.LUXING -> luxing[step % luxing.size]
            ReadOnlyBms.LANBAO -> if (step % 5 == 4) Query(2, 153) else Query(1, 130)
            ReadOnlyBms.YANYANG -> when {
                step == -1 -> Query(0, 1)
                yyLayout == 0 && yyProbes < 2 -> Query(63, 4)
                yyLayout == 2 -> listOf(Query(1, 47), Query(48, 42), Query(90, 22))[step % 3]
                step % 2 == 0 -> Query(1, 79)
                else -> Query(80, 80)
            }
            else -> return null
        }
        pending = query
        sent = now
        if (kind == ReadOnlyBms.LANBAO) {
            val body = byteArrayOf(-6, 0x50, 0x28, -96, 0x15, 0, 9) + lanbaoCode +
                byteArrayOf(query.register.toByte(), 0, if (query.register == 1) 111 else -122)
            return bmsWithCrc(body, 0xc328, bigEndian = true) + 0xe5.toByte()
        }
        val target = if (query.register == 0) 0 else address
        return bmsWithCrc(byteArrayOf(target.toByte(), 3, (query.register shr 8).toByte(), query.register.toByte(),
            0, query.count.toByte()))
    }

    private fun advance(query: Query, timedOut: Boolean = false) {
        if (kind != ReadOnlyBms.YANYANG) {
            step = (step + 1) % if (kind == ReadOnlyBms.LUXING) 4 else 5
        } else if (timedOut && yyLayout == 0) {
            when (query.register) {
                63 -> yyProbes++
                1 -> if (!yyAddressTried) { yyAddressTried = true; step = -1 } else { yyLayout = 2; step = 0 }
                else -> { yyLayout = 2; step = 0 }
            }
        } else if (timedOut) {
            step = 0
        }
    }

    override fun append(bytes: ByteArray, now: Long): List<BmsReading> {
        val query = pending ?: return emptyList()
        if (now - sent >= 2800) return emptyList()
        buffer = (buffer + bytes).takeLast(512).toByteArray()
        while (buffer.size >= 5) {
            if (kind == ReadOnlyBms.LANBAO) {
                if (buffer[0] != 0xfa.toByte() || buffer[1] != 0x50.toByte() || buffer[4] != 0x15.toByte()) {
                    skip()
                    continue
                }
                if (buffer.size < query.count) return emptyList()
                val frame = buffer.copyOf(query.count)
                if (frame.last() != 0xe5.toByte() || !bmsWithCrc(frame.copyOf(frame.size - 3), 0xc328, true)
                        .contentEquals(frame.copyOf(frame.size - 1))) {
                    skip()
                    continue
                }
                finish(query)
                return listOfNotNull(decodeLanbao(BmsBytes(frame.copyOfRange(16, frame.size - 3)), query.count, now))
            }
            val source = buffer[0].toInt() and 255
            val function = buffer[1].toInt() and 255
            if ((source != address && !(query.register == 0 && source in 1..247)) || function !in listOf(3, 0x83)) {
                skip()
                continue
            }
            val size = if (function == 0x83) 5 else (buffer[2].toInt() and 255) + 5
            if (function == 3 && size != query.count * 2 + 5) { skip(); continue }
            if (buffer.size < size) return emptyList()
            val frame = buffer.copyOf(size)
            if (!bmsWithCrc(frame.copyOf(size - 2)).contentEquals(frame)) { skip(); continue }
            if (function == 0x83) {
                pending = null
                buffer = ByteArray(0)
                advance(query, timedOut = true)
                return emptyList()
            }
            finish(query)
            val data = BmsBytes(frame.copyOfRange(3, size - 2))
            return listOfNotNull(if (kind == ReadOnlyBms.LUXING) decodeLuxing(data, query.register, now)
                else decodeYanYang(data, query.register, now))
        }
        return emptyList()
    }

    private fun skip() { buffer = buffer.copyOfRange(1, buffer.size) }
    private fun finish(query: Query) {
        pending = null
        buffer = ByteArray(0)
        advance(query)
    }

    private fun decodeLuxing(d: BmsBytes, register: Int, now: Long): BmsReading? {
        when (register) {
            4200 -> {
                relayAt = now
                details["中继绑定"] = if (d.u(0) == 1) "已绑定" else "未绑定"
                details["中继连接"] = if (d.u(1) == 1) "已连接" else "未连接"
                details["中继名称"] = d.text(51, 33)
                return null
            }
            4152 -> {
                cyclesAt = now
                if (d.le(0) != 65535) details["循环次数"] = d.le(0).toString()
                else details.remove("循环次数")
                return null
            }
            4092 -> Unit
            else -> return null
        }
        val cells = d.u(0)
        if (cells > 30 || d.u(2) > 1 || d.u(4) > 1 || d.u(7) > 8) return null
        val volts = (d.u32(22) / 1000.0).takeIf { it > 0 && it <= 650 }
        val amps = (d.le32(26) / 100.0).takeIf { kotlin.math.abs(it) <= 10000 }
        val soc = d.u(106).takeIf { it <= 100 }
        val capacity = d.le(102).takeIf { it in 1..65534 }?.div(10.0)
        val values = (0 until cells).map { cell(d.le(30 + it * 2)) }
        val temperatures = buildList {
            if (d.u(2) > 0) add(d.u(3).toByte().toInt() - 40)
            if (d.u(4) > 0) add(d.u(5).toByte().toInt() - 40)
            repeat(d.u(7)) { add(d.u(8 + it).toByte().toInt() - 40) }
        }.filter { it != -40 && it in -50..150 }
        val high = d.le(92)
        val low = d.le(94)
        val delta = if (low in 500..6000 && high in low..6000) (high - low) / 1000.0 else null
        if (volts == null && amps == null && soc == null && values.isEmpty()) return null
        val currentDetails = details.filterKeys { key -> if (key == "循环次数") now - cyclesAt <= 15000 else now - relayAt <= 15000 }
        return BmsReading(soc, volts, amps, if (capacity != null && soc != null) capacity * soc / 100 else null,
            capacity, values, temperatures.maxOrNull()?.toDouble(), d.le(20).toShort().toInt().takeUnless { it == 32767 },
            delta, currentDetails + ("协议" to "陆行 EM2APP / EM02"))
    }

    private fun decodeLanbao(d: BmsBytes, size: Int, now: Long): BmsReading? {
        if (size == 153) {
            capacity = (d.be32(48).toUInt().toLong() / 1000.0).takeIf { it > 0 }
            lastAuxiliary = now
            details["序列号"] = d.text(0, 16)
            details["循环次数"] = d.be(57).toString()
            return null
        }
        val volts = d.be(0) / 100.0
        val soc = d.be(6) / 10
        if (volts <= 0 || volts > 650 || soc > 100) return null
        val fresh = now - lastAuxiliary <= 15000
        return BmsReading(soc, volts, d.be32(2) / 100.0, d.be32(15).toUInt().toLong() / 100000.0,
            capacity.takeIf { fresh }, temperature = d.u(14).toByte().toDouble(), power = d.be32(19),
            delta = d.be(86) / 1000.0, details = (if (fresh) details.toMap() else emptyMap()) +
                mapOf("协议" to "蓝宝 FA50 双表", "中继名称" to d.text(57, 25)))
    }

    private fun decodeYanYang(d: BmsBytes, register: Int, now: Long): BmsReading? {
        if (register == 0) {
            val found = d.le(0)
            if (found in 1..247) { address = found; yyProbes = 0 }
            else yyLayout = 2
            step = 0
            return null
        }
        if (register == 63) {
            yyLayout = if (d.le32(0) == 0x4d444253) 1 else 2
            yyProbes = 2
            step = 0
            return null
        }
        if (yyLayout == 2) {
            if (register == 48 && yyCells > 18 && now - lastMain <= 5000) {
                val prior = latest ?: return null
                val extra = (18 until yyCells).map { cell(d.be(40 + (it - 18) * 2)) }
                step = 2
                return prior.copy(cells = prior.cells.take(18) + extra).also { latest = it }
            }
            if (register != 1) { step = 0; return null }
            val count = d.u(12)
            val sensorCount = d.u(13)
            val volts = (d.be(22).toLong() or (d.be(24).toLong() shl 16)) / 1000.0
            if (count !in 1..25 || sensorCount > 4 || volts !in 1.0..200.0) return null
            val values = (0 until minOf(count, 18)).map { cell(d.be(44 + it * 2)) ?: return null }
            val tolerance = maxOf(1.0, volts * 0.1)
            val extra = count - values.size
            val sum = values.sum()
            if (volts < sum + extra * 0.5 - tolerance || volts > sum + extra * 6 + tolerance) return null
            val temperatures = if (thermalAllowed(d.be(0))) listOf(81, 80, 83, 82).take(sensorCount)
                .map { d.u(it) }.filter { it in 1..127 }.map { it - 40 } else emptyList()
            yyCells = count
            lastMain = now
            step = 1
            return BmsReading(null, volts, null, null, null, values,
                temperature = temperatures.maxOrNull()?.toDouble(), details = mapOf("协议" to "彦阳旧 A"))
                .also { latest = it }
        }
        if (register == 1) {
            if (d.le32(124) != 0x4d444253) { halt = true; return null }
            val volts = d.le32(150) / 1000.0
            yyCells = d.u(148)
            yySensors = Triple(d.u(103), d.u(104), d.u(105))
            if (volts <= 0 || volts > 200 || yyCells !in 1..25 || yySensors.first > 8 ||
                yySensors.second > 1 || yySensors.third > 1) return null
            yyLayout = 1
            yyThermal = thermalAllowed(d.be(2))
            val amps = d.le32(154) / 100.0
            val previous = latest?.takeIf { now - lastAuxiliary <= 5000 }
            lastMain = now
            step = 1
            return (previous ?: BmsReading(null, volts, amps, null, null)).copy(volts = volts, amps = amps,
                power = (volts * amps).toInt(), details = mapOf("协议" to "彦阳 B", "型号" to d.text(12, 26)))
                .also { latest = it }
        }
        val prior = latest?.takeIf { now - lastMain <= 5000 } ?: return null
        if (register != 80) return null
        val state = (d.le32(144) ushr 26) and 3
        val amps = prior.amps?.let { if (state == 1) -kotlin.math.abs(it) else if (state == 2) kotlin.math.abs(it) else it }
        val temperatures = if (yyThermal) buildList {
            if (yySensors.second > 0) add(d.u(64))
            if (yySensors.third > 0) add(d.u(65))
            repeat(yySensors.first) { add(d.u(66 + it)) }
        }.filter { it != 0 && it != 166 }.map { it - 40 } else emptyList()
        lastAuxiliary = now
        step = 0
        return prior.copy(percent = d.u(80).takeIf { it <= 100 }, amps = amps,
            power = if (amps != null) prior.volts?.let { (it * amps).toInt() } else null,
            remaining = d.le(78) / 10.0, capacity = d.le(76) / 10.0,
            cells = (0 until yyCells).mapNotNull { cell(d.le(2 + it * 2)) },
            temperature = temperatures.maxOrNull()?.toDouble(),
            details = prior.details + ("循环次数" to d.u(95).toString())).also { latest = it }
    }

    private fun thermalAllowed(prefix: Int) = prefix !in listOf(0x0001, 0x5948, 0x0008, 0x0009, 0x000a, 0x010a)
    private fun cell(millivolts: Int) = millivolts.takeIf { it in 500..6000 }?.div(1000.0)
}
