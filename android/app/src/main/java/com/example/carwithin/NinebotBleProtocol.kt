package com.example.carwithin

import java.security.GeneralSecurityException
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

// Ported from the project's iOS V2Crypto and Advertisement implementations.
internal object NinebotBleProtocol {
    fun advertisement(company: Int, data: ByteArray): Int? {
        if (data.size < 2) return null
        val end = data.lastIndex
        val checksum = (0 until end).sumOf { data[it].unsigned() }.inv() and 255
        if (checksum != data[end].unsigned()) return null
        val version = when (company) {
            0x424e -> {
                if (end < 2 || (data[0].unsigned() in 1..15 && end < 4)) return null
                data[1].unsigned()
            }
            0x434e -> if (end >= 3) data[2].unsigned() else return null
            0x0f1f -> data[0].unsigned() and 15
            else -> return null
        }
        if (version !in 2..3) return null
        if (company != 0x0f1f) return 0
        var offset = 1
        var serialLength = 0
        while (offset < end) {
            val marker = data[offset++].unsigned()
            val type = marker shr 5
            val length = marker and 31
            if (offset + length > end || (type == 0 && length != 2)) return null
            if (type in 1..3) {
                if (length == 0) return null
                serialLength = length
            }
            offset += length
        }
        return serialLength
    }

    data class Frame(val src: Int, val dst: Int, val command: Int, val index: Int, val payload: ByteArray) {
        fun isNavigationAck() = src == 0x23 && dst == 0x3e && command == 0x71 && index == 0 &&
            (payload.isEmpty() || (payload.size == 1 && payload[0].unsigned() in 0..1))
    }

    class Assembler {
        private val buffer = ByteArray(255)
        private var count = 0
        fun append(bytes: ByteArray, frame: (ByteArray) -> Unit) {
            for (byte in bytes) {
                if (count == 0 && byte.unsigned() != 0x5a) continue
                if (count == 1 && byte.unsigned() != 0xa5) {
                    count = if (byte.unsigned() == 0x5a) 1 else 0
                    continue
                }
                if (count == 2 && byte.unsigned() > 242) {
                    count = 0
                    continue
                }
                buffer[count++] = byte
                if (count >= 3 && count == buffer[2].unsigned() + 13) {
                    val wire = buffer.copyOf(count)
                    count = 0
                    frame(wire)
                }
            }
        }
    }

    class StaleSerial : GeneralSecurityException()
    class Crypto(name: String) {
        private val nameBytes = name.toByteArray(Charsets.UTF_8).takeLast(16).toByteArray()
        private var auth = ByteArray(16)
        private var tx = 0L
        private var rx = 0L
        private val aes = Cipher.getInstance("AES/ECB/NoPadding")

        init { setKey(nameBytes, null) }

        fun startSerial(parameter: ByteArray) {
            require(parameter.size == 16)
            auth = parameter
            tx = 1
            rx = 1
            setKey(nameBytes, auth)
        }

        fun authenticateWith(key: ByteArray) = setKey(key, auth)

        private fun setKey(first: ByteArray, second: ByteArray?) {
            val digest = MessageDigest.getInstance("SHA-1")
                .digest(first.copyOf(16) + (second?.copyOf(16) ?: constant))
            aes.init(Cipher.ENCRYPT_MODE, SecretKeySpec(digest.copyOf(16), "AES"))
        }

        fun encode(destination: Int, command: Int, index: Int, payload: ByteArray): ByteArray {
            require(payload.size <= 242)
            val header = byteArrayOf(0x5a, 0xa5.toByte(), payload.size.toByte())
            val body = byteArrayOf(0x3e, destination.toByte(), command.toByte(), index.toByte()) + payload
            val previous = maxOf(tx, rx)
            if (previous == 0L) {
                val sum = checksum(body)
                return header + maskInitial(body) + byteArrayOf(0, 0, sum.toByte(), (sum shr 8).toByte(), 0, 0)
            }
            check(previous < 0xffffffffL)
            tx = previous + 1
            val nonce = nonce(tx)
            return header + crypt(body, nonce) + tag(header, body, nonce) + byteArrayOf((tx shr 8).toByte(), tx.toByte())
        }

        fun decode(wire: ByteArray): Frame {
            require(wire.size >= 13 && wire[0].unsigned() == 0x5a && wire[1].unsigned() == 0xa5 &&
                wire[2].unsigned() <= 242 && wire.size == wire[2].unsigned() + 13)
            val end = wire.size - 6
            val header = wire.copyOfRange(0, 3)
            val ciphertext = wire.copyOfRange(3, end)
            val low = (wire[wire.size - 2].unsigned() shl 8) or wire.last().unsigned()
            var high = rx and 0xffff0000L
            if (low and 0x8000 == 0 && rx and 0x8000L != 0L) high += 0x10000
            val serial = high or low.toLong()
            val body = if (serial == 0L) {
                if (rx != 0L || tx != 0L) throw StaleSerial()
                maskInitial(ciphertext).also {
                    val expected = wire[end + 2].unsigned() or (wire[end + 3].unsigned() shl 8)
                    if (checksum(it) != expected) throw GeneralSecurityException()
                }
            } else {
                if (serial <= rx || serial > 0xffffffffL) throw StaleSerial()
                val nonce = nonce(serial)
                crypt(ciphertext, nonce).also {
                    if (!MessageDigest.isEqual(tag(header, it, nonce), wire.copyOfRange(end, end + 4))) {
                        throw GeneralSecurityException()
                    }
                    rx = serial
                }
            }
            return Frame(body[0].unsigned(), body[1].unsigned(), body[2].unsigned(), body[3].unsigned(), body.copyOfRange(4, body.size))
        }

        private fun nonce(serial: Long) =
            ByteArray(4) { (serial shr ((3 - it) * 8)).toByte() } + auth.copyOf(8)

        private fun maskInitial(input: ByteArray): ByteArray {
            val mask = aes.doFinal(constant)
            return ByteArray(input.size) { (input[it].toInt() xor mask[it % 16].toInt()).toByte() }
        }

        private fun crypt(input: ByteArray, nonce: ByteArray): ByteArray {
            val output = input.copyOf()
            for (start in output.indices step 16) {
                val mask = aes.doFinal(byteArrayOf(1) + nonce + byteArrayOf(0, 0, (start / 16 + 1).toByte()))
                for (i in 0 until minOf(16, output.size - start)) {
                    output[start + i] = (output[start + i].toInt() xor mask[i].toInt()).toByte()
                }
            }
            return output
        }

        private fun tag(header: ByteArray, body: ByteArray, nonce: ByteArray): ByteArray {
            var result = aes.doFinal(byteArrayOf(0x59) + nonce + byteArrayOf(0, 0, body.size.toByte()))
            result = aes.doFinal(xorBlock(result, header))
            for (start in body.indices step 16) {
                result = aes.doFinal(xorBlock(result, body.copyOfRange(start, minOf(start + 16, body.size))))
            }
            return xorBlock(result, aes.doFinal(byteArrayOf(1) + nonce + byteArrayOf(0, 0, 0))).copyOf(4)
        }

        private fun xorBlock(block: ByteArray, data: ByteArray) = block.copyOf().apply {
            for (i in data.indices) this[i] = (this[i].toInt() xor data[i].toInt()).toByte()
        }
    }

    private fun Byte.unsigned() = toInt() and 255
    private fun checksum(data: ByteArray) = data.sumOf { it.unsigned() }.inv() and 0xffff
    private val constant = byteArrayOf(0x97.toByte(), 0xcf.toByte(), 0xb8.toByte(), 2, 0x84.toByte(), 0x41,
        0x43, 0xde.toByte(), 0x56, 0, 0x2b, 0x3b, 0x34, 0x78, 0x0a, 0x5d)
}
