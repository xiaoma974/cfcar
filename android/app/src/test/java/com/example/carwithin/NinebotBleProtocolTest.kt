package com.example.carwithin

import org.junit.Assert.*
import org.junit.Test

class NinebotBleProtocolTest {
    @Test fun matchesIosEncryptedNavigationVectorAndRejectsReplay() {
        val parameter = ByteArray(16) { it.toByte() }
        val key = ByteArray(16) { (it + 16).toByte() }
        val sender = NinebotBleProtocol.Crypto("test")
        sender.startSerial(parameter)
        sender.authenticateWith(key)
        repeat(4) { sender.encode(0x3a, 0x71, 0, byteArrayOf(1)) }
        val packet = sender.encode(0x3a, 0x71, 0, byteArrayOf(1))
        val expected = intArrayOf(0x5a, 0xa5, 1, 0x71, 0xb2, 0xff, 0x80, 0x60, 0xe9, 0x73, 0x12, 0x54, 0, 6)
        assertArrayEquals(expected.map(Int::toByte).toByteArray(), packet)
        val frames = mutableListOf<ByteArray>()
        val assembler = NinebotBleProtocol.Assembler()
        assembler.append(packet.copyOfRange(0, 5), frames::add)
        assertTrue(frames.isEmpty())
        assembler.append(packet.copyOfRange(5, packet.size), frames::add)
        val receiver = NinebotBleProtocol.Crypto("test")
        receiver.startSerial(parameter)
        receiver.authenticateWith(key)
        assertEquals(0x71, receiver.decode(frames.single()).command)
        assertThrows(NinebotBleProtocol.StaleSerial::class.java) { receiver.decode(packet) }
    }

    @Test fun recognisesAndroidCompanyIdAndRejectsCorruptedAdvertisement() {
        val payload = byteArrayOf(3, 0x22, 0x11, 0x22)
        val checksum = payload.sumOf { it.toInt() and 255 }.inv().toByte()
        assertEquals(2, NinebotBleProtocol.advertisement(0x0f1f, payload + checksum))
        assertNull(NinebotBleProtocol.advertisement(0x1f0f, payload + checksum))
        assertNull(NinebotBleProtocol.advertisement(0x0f1f, payload + 0.toByte()))
    }

    @Test fun onlyExpectedNavigationStartRepliesUnlockOutput() {
        val reply = NinebotBleProtocol.Frame(0x23, 0x3e, 0x71, 0, byteArrayOf())
        assertTrue(reply.isNavigationAck())
        assertTrue(reply.copy(payload = byteArrayOf(0)).isNavigationAck())
        assertTrue(reply.copy(payload = byteArrayOf(1)).isNavigationAck())
        assertFalse(reply.copy(index = 0x30, payload = byteArrayOf(1)).isNavigationAck())
        assertFalse(reply.copy(src = 4).isNavigationAck())
        assertFalse(reply.copy(payload = byteArrayOf(2)).isNavigationAck())
    }
}
