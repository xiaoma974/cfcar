package com.example.carwithin

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class BmsMeterProtocolTest {
    private fun modbus(payload: ByteArray) = bmsWithCrc(byteArrayOf(1, 3, payload.size.toByte()) + payload)
    private fun hex(text: String) = text.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test fun luxingReadsExactlyFourRegistersAndRejectsBadCrc() {
        val session = MeterBmsSession(ReadOnlyBms.LUXING, "")
        assertArrayEquals(hex("01030FA0005986C6"), session.request(0))
        assertNull(session.request(100))
        assertTrue(session.append(modbus(ByteArray(178)), 200).isEmpty())
        assertArrayEquals(hex("01030FFC003606F8"), session.request(500))
        val data = ByteBuffer.allocate(108).order(ByteOrder.LITTLE_ENDIAN)
        data.put(0, 4).put(3, 68).put(7, 2).put(8, 60).put(9, 61)
        data.putShort(20, -240).putInt(22, 48000).putInt(26, -500)
        data.putShort(30, 4200).putShort(32, 4190).putShort(34, -1).putShort(36, 4210)
        data.putShort(92, 4210).putShort(94, 4190).putShort(102, 1000).putShort(104, 1000).put(106, 80).put(107, 100)
        val frame = modbus(data.array())
        val invalid = frame.clone().apply { this[lastIndex] = (last().toInt() xor 1).toByte() }
        assertTrue(session.append(invalid, 550).isEmpty())
        assertTrue(session.append(frame.copyOfRange(0, 17), 600).isEmpty())
        val reading = session.append(frame.copyOfRange(17, frame.size), 700).single()
        assertEquals(48.0, reading.volts!!, 0.001)
        assertEquals(-5.0, reading.amps!!, 0.001)
        assertEquals(80.0, reading.remaining!!, 0.001)
        assertEquals(0.02, reading.cellDelta!!, 0.001)
        assertArrayEquals(hex("01031068002D00CB"), session.request(1000))
        assertTrue(session.append(modbus(ByteArray(90)), 1050).isEmpty())
        assertArrayEquals(hex("010310380030C0D3"), session.request(1200))
    }

    @Test fun dlTakesOnlyCompleteTelemetryAndReportsRealCapacity() {
        val data = ByteBuffer.allocate(110).order(ByteOrder.LITTLE_ENDIAN)
        data.put(0, 15).put(1, 20).putInt(2, 300).putInt(6, 264).putShort(10, 804)
        data.putShort(12, 3).putInt(14, 24).putShort(18, 88).put(20, 1).put(21, 21)
        repeat(20) { data.putShort(46 + it * 2, (4010 + it).toShort()) }
        val reading = decodeDl(data.array())!!
        assertEquals(88, reading.percent)
        assertEquals(26.4, reading.remaining!!, 0.001)
        assertEquals(20, reading.cells.size)
        assertNull(decodeDl(data.array().copyOf(80)))
    }

    @Test fun adaptiveZeehoProfilesBoundReportedSizesAndPreserveTransport() {
        val se = StreamProfile.zeehoSePlus()
        val ae = StreamProfile.zeehoAe2()
        assertTrue(se.acceptsMediaSize(800, 480))
        assertFalse(se.acceptsMediaSize(801, 480))
        assertFalse(se.acceptsMediaSize(480, 800))
        assertTrue(ae.acceptsMediaSize(1023, 481))
        assertFalse(ae.acceptsMediaSize(1024, 1081))
        assertEquals(se, StreamProfile.decode(se.encode()))
        assertEquals(ae, StreamProfile.decode(ae.encode()))
    }

    @Test fun rideRetainsShortVoltageDropsAndBreaksAfterMissingSamples() {
        val ride = BatteryRide(1, "车", "电池")
        fun reading(volts: Double) = BmsReading(70, volts, null, null, null)
        val first = ride.sample(reading(78.0), 0, null)
        val within = first.sample(reading(73.0), 1200, 0).sample(reading(77.0), 2400, 1200)
        val resumed = within.sample(reading(76.0), 10000, 2400)
        assertEquals(2400L, resumed.covered)
        assertEquals(2, resumed.points.size)
        assertEquals(73.0, resumed.points.first().low, 0.001)
        assertEquals(77.0, resumed.points.first().latest, 0.001)
        assertTrue(resumed.points.last().gap)
    }

    @Test fun jbdUsesOnlyReadAndUserSuppliedLoginFrames() {
        val jbd = JbdBmsSession("Ab1234")
        assertArrayEquals(hex("DDA50300FFFD77"), jbd.request(0))
        assertNull(jbd.request(10))
        val auth = jbd.request(3100)!!
        assertArrayEquals(byteArrayOf(-1, -86, 0x15, 6) + "Ab1234".toByteArray(), auth.copyOf(10))
        val response = byteArrayOf(-1, -86, 0x15, 1, 0, 0x16)
        assertTrue(jbd.append(response.copyOfRange(0, 4), 3200).isEmpty())
        assertTrue(jbd.append(response.copyOfRange(4, 6), 3300).isEmpty())
        assertArrayEquals(hex("DDA50300FFFD77"), jbd.request(3500))
    }
    @Test fun jbdLegacyChallengeUsesProvidedMacAndPassword() {
        val session = JbdBmsSession("Ab1234", "AA:BB:CC:DD:EE:FF")
        fun reply(command: Int, value: Int) =
            byteArrayOf(-1, -86, command.toByte(), 1, value.toByte(), (command + 1 + value).toByte())
        session.request(0)
        session.request(3100)
        session.append(reply(0x15, 1), 3200)
        assertArrayEquals("000000".toByteArray(), session.request(3300)!!.copyOfRange(4, 10))
        session.append(reply(0x15, 0), 3400)
        assertEquals(0x17.toByte(), session.request(3500)!![2])
        session.append(reply(0x17, 9), 3600)
        val expected = hex("AA BB CC DD EE FF".replace(" ", "")).mapIndexed { i, b ->
            ((b.toInt() xor "Ab1234"[i].code) + 9).toByte()
        }.toByteArray()
        assertArrayEquals(expected, session.request(3700)!!.copyOfRange(4, 10))
        session.append(reply(0x18, 0), 3800)
        assertArrayEquals(hex("DDA50300FFFD77"), session.request(3900))
    }

    @Test fun shouquPushAndKoveUseDistinctMediaFraming() {
        val shouqu = ByteBuffer.allocate(30).order(ByteOrder.LITTLE_ENDIAN)
        shouqu.putShort(1024).putShort(543).putInt(8, 3).put(29, 1)
        assertArrayEquals(hex("030000000004200201"), ShouquConnection.pushMediaReply(shouqu.array()))
        val pxc = ByteBuffer.allocate(30).order(ByteOrder.LITTLE_ENDIAN)
        pxc.putShort(1025).putShort(515).putInt(24).putInt(0).put(29, 1)
        assertArrayEquals(hex("020000000004040201"), TailingConnection.easyConnCaptureReply(pxc.array()))
        val annexB = hex("000000016701000000016502")
        val media = Kove450RRConnection.hardVideoPacket(annexB, 1)
        assertArrayEquals(hex("AABBCC00000000001000000001000000") + annexB, media)
        assertTrue(InstrumentModel.SHOUQU_FIVE.matches("SQ_0102"))
        assertFalse(InstrumentModel.SHOUQU_43.matches("SQ_0102"))
    }

    @Test fun csvPreservesIntervalTimesAndExtrema() {
        val read = BmsReading(60, 69.7, null, null, null)
        val ride = BatteryRide(0, "", "").sample(read, 253, null)
            .sample(read.copy(volts = 68.5), 1111, 253)
        assertTrue(ride.voltageCsv().endsWith("0.253,1.111,68.500,69.700,68.500,true,interval\r\n"))
    }

    @Test fun cfmoto800MtxProfileCaptureAndTimeSync() {
        val profile = InstrumentModel.CFMOTO_800MTX.profile!!
        assertEquals(448, profile.width())
        assertEquals(736, profile.height())
        assertEquals(30, profile.avcLevel())
        assertEquals(profile, StreamProfile.decode(profile.encode()))
        assertTrue(profile.easyConn())
        assertTrue(profile.cfmoto800Mtx())
        assertTrue(InstrumentModel.CFMOTO_800MTX.usesNamedAp)
        assertTrue(InstrumentModel.CFMOTO_800MTX.matches("CFMOTO-1234AB"))
        assertTrue(InstrumentModel.CFMOTO_800MTX.matches("DIRECT-CFMOTO_ABCD"))

        val pxc800 = ByteBuffer.allocate(30).order(ByteOrder.LITTLE_ENDIAN)
        pxc800.putShort(800).putShort(951).putInt(8, 2).put(29, 1.toByte())
        assertArrayEquals(hex("020000002003B00301"), TailingConnection.easyConnCaptureReply(pxc800.array(), true))

        val hdPortrait = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(720).putShort(1280).putInt(30).putInt(2).array()
        val hdReply = TailingConnection.easyConnCaptureReply(hdPortrait, true)
        val parsedHd = ByteBuffer.wrap(hdReply).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(720, java.lang.Short.toUnsignedInt(parsedHd.getShort(4)))
        assertEquals(1280, java.lang.Short.toUnsignedInt(parsedHd.getShort(6)))

        try {
            TailingConnection.easyConnCaptureReply(hdPortrait, false)
            fail("Expected default EasyConn to reject height > 1080")
        } catch (_: java.io.IOException) { }

        val oversized = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(1200).putShort(1920).putInt(30).putInt(2).array()
        try {
            TailingConnection.easyConnCaptureReply(oversized, true)
            fail("Expected 800MT-X to reject total pixels > 1920*1080")
        } catch (_: java.io.IOException) { }

        val validSync = ByteArray(45)
        validSync[0] = -2; validSync[8] = 1
        "2026-12-06 11:30:00.123000000".toByteArray().copyInto(validSync, 16)
        assertArrayEquals(validSync, TailingConnection.easyConnTimeSyncReply(validSync))

        val epochSync = ByteArray(45)
        "1970-01-01 00:00:05.000000000".toByteArray().copyInto(epochSync, 16)
        val epochReply = TailingConnection.easyConnTimeSyncReply(epochSync)
        assertEquals(45, epochReply.size)
        val stamp = String(epochReply, 16, 29, Charsets.UTF_8)
        assertFalse(stamp.startsWith("1970"))
        assertTrue(stamp.contains(":"))

        val emptyReply = TailingConnection.easyConnTimeSyncReply(ByteArray(0))
        assertEquals(45, emptyReply.size)
        assertEquals(-2, ByteBuffer.wrap(emptyReply).order(ByteOrder.LITTLE_ENDIAN).getInt(0))
    }
}
