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
}
