package com.example.carwithin

// Read-only DL wire layout adapted from NinebotEnhance 2eb54bb (Apache-2.0)
// and the CarWithin iOS BMSDLSession.
import org.bouncycastle.asn1.sec.SECNamedCurves
import org.bouncycastle.crypto.agreement.ECDHBasicAgreement
import org.bouncycastle.crypto.generators.ECKeyPairGenerator
import org.bouncycastle.crypto.params.ECDomainParameters
import org.bouncycastle.crypto.params.ECKeyGenerationParameters
import org.bouncycastle.crypto.params.ECPrivateKeyParameters
import org.bouncycastle.crypto.params.ECPublicKeyParameters
import org.bouncycastle.util.BigIntegers
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

internal class DlBmsSession : BmsReadSession {
    private val domain = SECNamedCurves.getByName("secp256k1").let { ECDomainParameters(it.curve, it.g, it.n, it.h) }
    private var key: ECPrivateKeyParameters? = null
    private var publicKey: ByteArray? = null
    private var secret: ByteArray? = null
    private var serial = 0
    private var function = 0
    private var waiting = false
    private var sent = 0L
    private var buffer = ByteArray(0)

    override fun request(now: Long): ByteArray? {
        if (waiting && now - sent < 3000) return null
        if (secret == null && key == null) {
            val generator = ECKeyPairGenerator().apply { init(ECKeyGenerationParameters(domain, SecureRandom())) }
            val pair = generator.generateKeyPair()
            key = pair.private as ECPrivateKeyParameters
            publicKey = (pair.public as ECPublicKeyParameters).q.getEncoded(false).copyOfRange(1, 65)
        }
        serial = (serial + 1) and 65535
        function = if (secret == null) 0 else 0x17
        val payload = if (function == 0) checkNotNull(publicKey) else ByteArray(0)
        val body = byteArrayOf(-91, 0x5a, 0, 0x40, function.toByte(), serial.toByte(), (serial ushr 8).toByte(),
            1, 0, 1, 0, payload.size.toByte(), 0) + payload
        val sum = body.sumOf { it.toInt() and 255 }
        val frame = body + byteArrayOf(sum.toByte(), (sum ushr 8).toByte())
        waiting = true
        sent = now
        buffer = ByteArray(0)
        return if (function == 0) frame else crypt(frame.copyOf(16), Cipher.ENCRYPT_MODE)
    }

    override fun append(bytes: ByteArray, now: Long): List<BmsReading> {
        if (!waiting || now - sent >= 3000) return emptyList()
        buffer += bytes
        if (buffer.size > 320) { buffer = ByteArray(0); return emptyList() }
        while (waiting) {
            val encrypted = secret != null
            val length = if (encrypted) buffer.size / 16 * 16 else buffer.size
            if (length < (if (encrypted) 16 else 13)) break
            val plain = if (encrypted) crypt(buffer.copyOf(length), Cipher.DECRYPT_MODE) else buffer
            val d = BmsBytes(plain)
            if (d.u(0) != 0x5a || d.u(1) != 0xa5 || d.u(2) != 0 || d.u(3) != 0x40) {
                discard(if (encrypted) 16 else 1)
                continue
            }
            val bytesInFrame = 15 + d.le(11)
            if (bytesInFrame > 157) { discard(if (encrypted) 16 else 1); continue }
            val wireLength = if (encrypted) (bytesInFrame + 15) / 16 * 16 else bytesInFrame
            if (length < wireLength) break
            discard(wireLength)
            val checksum = (0 until bytesInFrame - 2).sumOf { d.u(it) } and 65535
            if (d.le(bytesInFrame - 2) != checksum || (bytesInFrame until wireLength).any { d.u(it) != 0 } ||
                d.u(4) != function || d.le(5) != serial || d.le(7) != 1 || d.le(9) != 1) continue
            val payload = plain.copyOfRange(13, bytesInFrame - 2)
            if (function == 0) {
                if (payload.size != 64) continue
                val peer = runCatching { ECPublicKeyParameters(domain.curve.decodePoint(byteArrayOf(4) + payload), domain) }.getOrNull()
                    ?: continue
                val agreement = ECDHBasicAgreement().apply { init(checkNotNull(key)) }
                val shared = runCatching { BigIntegers.asUnsignedByteArray(32, agreement.calculateAgreement(peer)) }.getOrNull()
                    ?: continue
                if (shared.all { it == 0.toByte() }) continue
                secret = shared
                key = null
                publicKey = null
                waiting = false
            } else {
                val reading = decodeDl(payload) ?: continue
                waiting = false
                return listOf(reading)
            }
        }
        return emptyList()
    }

    private fun discard(count: Int) { buffer = buffer.copyOfRange(count, buffer.size) }
    private fun crypt(bytes: ByteArray, mode: Int): ByteArray {
        val material = checkNotNull(secret)
        return Cipher.getInstance("AES/CBC/NoPadding").apply {
            init(mode, SecretKeySpec(material.copyOfRange(0, 16), "AES"), IvParameterSpec(material.copyOfRange(16, 32)))
        }.doFinal(bytes)
    }

    override fun close() {
        secret?.fill(0)
        secret = null
        key = null
        publicKey = null
        buffer = ByteArray(0)
        waiting = false
    }
}

internal fun decodeDl(payload: ByteArray): BmsReading? {
    if (payload.size !in 46..142) return null
    val d = BmsBytes(payload)
    val full = payload.size == 142 || (payload.size >= 78 && d.u(0) in 32..126 &&
        (0 until 32).all { d.u(it) == 0 || d.u(it) in 32..126 })
    val offset = if (full) 32 else 0
    val base = if (full) 78 else 46
    val cells = d.u(offset + 1)
    val sensors = d.u(offset + 20)
    if (cells !in 1..32 || sensors > 9 || payload.size < base + cells * 2) return null
    val volts = d.le(offset + 10) / 10.0
    if (volts > 650) return null
    fun capacity(index: Int) = d.u32(index).takeUnless { it == 0xffffffffL }?.div(10.0)
    val cellValues = (0 until cells).map {
        val raw = d.le(base + it * 2)
        if (raw == 65535) null else {
            val millivolts = if (raw > 10000) kotlin.math.round(raw / 13.4) else raw.toDouble()
            millivolts.takeIf { it in 500.0..6000.0 }?.div(1000.0)
        }
    }
    val temp = (0 until sensors).map { d.u(offset + 21 + it).toByte().toInt() }.filter { it in -50..120 }.maxOrNull()
    val details = buildMap {
        put("协议", if (full) "电岭 DL FC17 完整" else "电岭 DL FC17 精简")
        if (full) {
            put("设备名称", d.text(0, 32))
            d.u32(74).takeUnless { it == 0xffffffffL }?.let { put("循环次数", it.toString()) }
        }
    }
    return BmsReading(d.le(offset + 18).takeIf { it <= 100 }, volts, d.le(offset + 12).toShort() / 10.0,
        capacity(offset + 6), capacity(offset + 2), cellValues, temp?.toDouble(), d.le32(offset + 14),
        if (full) d.le(68).takeIf { it <= 5500 }?.div(1000.0) else null, details)
}
