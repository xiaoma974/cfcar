package com.example.carwithin

import org.junit.Assert.*
import org.junit.Test
import java.io.DataInputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class ZxmotoSessionTest {
    @Test fun year26WithEy() = exercise(InstrumentModel.ZXMOTO_500RR_2026, true)
    @Test fun year25WithoutEy() = exercise(InstrumentModel.ZXMOTO_500RR_2025, false)

    private fun DataInputStream.readEy(): String {
        assertEquals(0x4559, readUnsignedShort())
        val size = readInt()
        assertTrue(size in 1..256)
        assertEquals(0, readInt())
        return String(ByteArray(size).also { readFully(it) })
    }

    private fun exercise(model: InstrumentModel, withEy: Boolean) {
        val local = InetAddress.getByName("127.0.0.1") as Inet4Address
        val route = P2pController.Route(null, "lo", local, local, null)
        val executor = Executors.newSingleThreadExecutor()
        val frame = byteArrayOf(0, 0, 0, 1, 0x65, 1)
        val control = ServerSocket(0, 1, local)
        control.soTimeout = 5000
        val port = control.localPort
        try {
            ServerSocket(0, 1, local).use { video ->
                video.soTimeout = 5000
                if (!withEy) control.close()
                val peer = executor.submit {
                    (if (withEy) control.accept() else null).use { ey ->
                        ey?.soTimeout = 5000
                        val messages = ey?.let { DataInputStream(it.getInputStream()) }
                        if (messages != null) assertTrue(messages.readEy().contains("timeZone"))
                        video.accept().use { socket ->
                            socket.soTimeout = 5000
                            val input = DataInputStream(socket.getInputStream())
                            fun expect(bytes: ByteArray) {
                                assertArrayEquals(bytes, ByteArray(bytes.size).also { input.readFully(it) })
                            }
                            expect(ZxmotoConnection.dimensions(4, 400, 800))
                            val output = socket.getOutputStream()
                            output.write(byteArrayOf(0x54, 0x50) + ByteArray(13))
                            output.write(0x4f)
                            output.write(ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
                                .put(0x4b).putShort(400).putShort(800).putShort(960).putShort(480)
                                .put(25).putShort(3000).array())
                            if (messages != null) assertTrue(messages.readEy().contains("activate"))
                            expect(ZxmotoConnection.dimensions(6, 800, 400))
                            expect(Kove450RRConnection.hardVideoPacket(frame, 37))
                            expect(Kove450RRConnection.packet(5, 0).array())
                            assertEquals(-1, input.read())
                            if (messages != null) assertEquals(-1, messages.read())
                        }
                    }
                }
                ZxmotoConnection(checkNotNull(model.profile)).use { link ->
                    assertEquals(ZxmotoConnection.Geometry(960, 480, 25, 3_000_000),
                        link.start(route, video.localPort, port))
                    assertFalse(link.shouldReopen(java.io.EOFException()))
                    link.send(frame, 37, 1000)
                    assertTrue(link.shouldReopen(java.io.EOFException()))
                    assertFalse(link.shouldReopen(java.io.IOException()))
                    link.finish()
                    peer.get(6, TimeUnit.SECONDS)
                }
            }
        } finally {
            control.close()
            executor.shutdownNow()
        }
    }
}
