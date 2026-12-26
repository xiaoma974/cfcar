// SPDX-License-Identifier: AGPL-3.0-only
package com.example.carwithin

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.UUID

/**
 * CarbitLink / EasyConn BLE BTP framing (`0x24 <cmd> <len> <payload...> <xor> 0x0A`)
 * used by motorcycle dashboards such as KOVE 450RR Man Island (1st gen, channel 21318)
 * to exchange handshake info and bootstrap a phone-hosted Wi-Fi Direct group.
 */
internal object EasyConnBleProtocol {
    val ADVERTISED_SERVICE_UUID: UUID = UUID.fromString("00006967-0000-1000-8000-00805f9b34fb")
    val CHARACTERISTIC_UUID: UUID = UUID.fromString("0000b362-d6d8-c7ec-bdf0-eab1bfc6bcbc")
    val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    const val HEAD: Byte = 0x24
    const val TAIL: Byte = 0x0A

    const val CMD_HANDSHAKE_REQ = 0x30
    const val CMD_BUILD_NET = 0x50
    const val CMD_SEND_AP_INFO = 0x52
    const val CMD_CAR_NET_INFO = 0x53
    const val CMD_HANDSHAKE_RESP = 0x59

    const val BUILD_STATUS_NOT_READY = -1
    const val BUILD_STATUS_PHONE_P2P_GO = 2

    data class Frame(val cmd: Int, val payload: ByteArray) {
        fun payloadText(): String = payload.toString(Charsets.UTF_8)
    }

    fun encode(cmd: Int, payload: ByteArray = ByteArray(0)): ByteArray {
        val total = payload.size + 5
        require(total in 5..256) { "EasyConn BLE frame size out of range: $total" }
        val out = ByteArray(total)
        out[0] = HEAD
        out[1] = (cmd and 0xFF).toByte()
        out[2] = ((total - 1) and 0xFF).toByte()
        if (payload.isNotEmpty()) System.arraycopy(payload, 0, out, 3, payload.size)
        var xor = 0
        for (i in 0 until total - 2) {
            xor = xor xor (out[i].toInt() and 0xFF)
        }
        out[total - 2] = (xor and 0xFF).toByte()
        out[total - 1] = TAIL
        return out
    }

    fun handshakeFrame(phoneId: String): ByteArray {
        val json = """{"phoneType":0,"phoneID":${JSONObject.quote(phoneId)}}"""
        return encode(CMD_HANDSHAKE_REQ, json.toByteArray(Charsets.UTF_8))
    }

    fun buildNetRequestFrame(): ByteArray = encode(CMD_BUILD_NET)

    fun apInfoFrame(ssid: String, password: String, mac: String = ""): ByteArray {
        val json = """{"auth":"WPA2","mac":${JSONObject.quote(mac)},"pwd":${JSONObject.quote(password)},"ssid":${JSONObject.quote(ssid)}}"""
        return encode(CMD_SEND_AP_INFO, json.toByteArray(Charsets.UTF_8))
    }

    fun chunks(bytes: ByteArray, maxChunkSize: Int = 20): List<ByteArray> {
        require(maxChunkSize > 0) { "maxChunkSize must be positive" }
        if (bytes.isEmpty()) return emptyList()
        val result = ArrayList<ByteArray>((bytes.size + maxChunkSize - 1) / maxChunkSize)
        var offset = 0
        while (offset < bytes.size) {
            val end = minOf(offset + maxChunkSize, bytes.size)
            result.add(bytes.copyOfRange(offset, end))
            offset = end
        }
        return result
    }

    fun parseBuildNetStatus(payload: ByteArray): Int? = runCatching {
        val json = JSONObject(payload.toString(Charsets.UTF_8))
        if (json.has("status")) json.getInt("status") else null
    }.getOrNull()

    fun parseCarIpv4(payload: ByteArray): String? = runCatching {
        val json = JSONObject(payload.toString(Charsets.UTF_8))
        val list = json.optJSONArray("data") ?: return@runCatching null
        var fallback: String? = null
        for (i in 0 until list.length()) {
            val item = list.optJSONObject(i) ?: continue
            val ip = item.optString("ip").trim()
            if (!isIpv4(ip)) continue
            if (item.optString("name").equals("wlan0", ignoreCase = true)) return@runCatching ip
            if (fallback == null) fallback = ip
        }
        fallback
    }.getOrNull()

    private fun isIpv4(value: String): Boolean {
        val parts = value.split('.')
        if (parts.size != 4) return false
        return parts.all { part ->
            val n = part.toIntOrNull()
            n != null && n in 0..255
        }
    }

    class FrameAssembler {
        private val buffer = ByteArrayOutputStream()

        fun append(chunk: ByteArray): List<Frame> {
            if (chunk.isEmpty()) return emptyList()
            buffer.write(chunk)
            val data = buffer.toByteArray()
            val frames = ArrayList<Frame>()
            var pos = 0
            while (pos < data.size) {
                if (data[pos] != HEAD) {
                    pos++
                    continue
                }
                if (data.size - pos < 3) break
                val total = (data[pos + 2].toInt() and 0xFF) + 1
                if (total < 5) {
                    pos++
                    continue
                }
                if (data.size - pos < total) break
                val tailOk = data[pos + total - 1] == TAIL
                var xor = 0
                for (i in 0 until total - 2) {
                    xor = xor xor (data[pos + i].toInt() and 0xFF)
                }
                val checksumOk = (xor and 0xFF) == (data[pos + total - 2].toInt() and 0xFF)
                if (tailOk && checksumOk) {
                    val cmd = data[pos + 1].toInt() and 0xFF
                    val payload = data.copyOfRange(pos + 3, pos + total - 2)
                    frames.add(Frame(cmd, payload))
                    pos += total
                } else {
                    pos++
                }
            }
            buffer.reset()
            if (pos < data.size) {
                buffer.write(data, pos, data.size - pos)
            }
            return frames
        }

        fun reset() {
            buffer.reset()
        }
    }
}
