package com.example.carwithin

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import java.net.Inet4Address
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Exercise the phone encoder and MirrorSession callbacks against local dashboards. */
class DashboardVideoTest {
    private val local = InetAddress.getByName("127.0.0.1") as Inet4Address
    private fun server(port: Int) = ServerSocket(port, 1, local).apply { soTimeout = 8000 }
    private fun connect(port: Int) = Socket(local, port).apply { soTimeout = 8000 }
    private fun Socket.read(size: Int) = TailingProtocol.exact(getInputStream(), size)
    private fun Socket.send(bytes: ByteArray) = getOutputStream().write(bytes)

    private fun stream(model: InstrumentModel, lost: Boolean, exercise: (MirrorSession) -> Unit) {
        val worker = Executors.newSingleThreadExecutor()
        val logs = java.util.concurrent.CopyOnWriteArrayList<String>()
        val events = mutableListOf<String>()
        val session = MirrorSession(InstrumentationRegistry.getInstrumentation().targetContext,
            P2pController.Route(null, "lo", local, local, null), null, false, model.profile, null,
            object : MirrorSession.Listener {
                override fun stats(message: String) = Unit
                override fun log(message: String) { logs.add(message) }
                override fun finished() { events.add("finished") }
                override fun transportLost(reason: String) { events.add("lost") }
            })
        try {
            val running = worker.submit { session.run() }
            exercise(session)
            running.get(8, TimeUnit.SECONDS)
            assertEquals(logs.joinToString(), listOf(if (lost) "lost" else "finished"), events)
        } finally {
            session.stop()
            worker.shutdownNow()
        }
    }

    @Test fun vogeEncodedFramesThenVideoEof() {
        server(10930).use { wake ->
            stream(InstrumentModel.VOGE_SR250GT, true) {
                wake.accept().use { peer ->
                    peer.soTimeout = 4000
                    assertEquals(0x70000010, TailingProtocol.read(peer.getInputStream()).command())
                    peer.send(TailingProtocol.message(0x70000011, """{"status":true}"""))
                }
                connect(10922).use { control ->
                    control.send(TailingProtocol.message(0x10010, """{"HUID":"test-dash"}"""))
                    assertEquals(0x10011, TailingProtocol.read(control.getInputStream(), true).command())
                    connect(10921).use { media ->
                        connect(10920).use { video ->
                            val size = ByteBuffer.allocate(4).order(LITTLE_ENDIAN).putShort(1024).putShort(608).array()
                            for (command in listOf(16, 112)) {
                                media.send(TailingProtocol.auxiliary(command, 42, if (command == 16) size else null))
                                assertEquals(command + 1, TailingProtocol.readAuxiliary(media.getInputStream()).command())
                            }
                            repeat(5) { index ->
                                video.send(TailingProtocol.auxiliary(114, 42, null))
                                val sizeBytes = ByteBuffer.wrap(video.read(4)).order(LITTLE_ENDIAN).int
                                assertTrue(sizeBytes in 5..2097152)
                                val frame = video.read(sizeBytes)
                                if (index == 0) assertTrue(Avc.hasNal(frame, 7) && Avc.hasNal(frame, 8) && Avc.hasNal(frame, 5))
                            }
                            video.shutdownOutput()
                            // Keep both control sockets alive until the sender detects the video failure.
                            assertEquals(-1, video.getInputStream().read())
                        }
                    }
                }
            }
        }
    }

    @Test fun zxmotoEncodedParameterSetsAndManualStop() {
        server(11113).use { ey ->
            server(11111).use { video ->
                stream(InstrumentModel.ZXMOTO_500RR_2026, false) { session ->
                    ey.accept().use {
                        video.accept().use { peer ->
                            peer.soTimeout = 8000
                            assertArrayEquals(ZxmotoConnection.dimensions(4, 400, 800), peer.read(16))
                            peer.send(ByteBuffer.allocate(13).order(LITTLE_ENDIAN).put(0x4f).put(0x4b)
                                .putShort(400).putShort(800).putShort(800).putShort(400).put(30).putShort(4000).array())
                            var sps = false
                            var pps = false
                            var key = false
                            var stopped = false
                            for (i in 1..40) {
                                val header = ByteBuffer.wrap(peer.read(12)).order(LITTLE_ENDIAN)
                                val command = header.get(3).toInt()
                                val size = header.getInt(8)
                                assertTrue(size in 0..2097152)
                                val body = peer.read(size)
                                if (command == 5) { stopped = true; break }
                                if (command != 0) continue
                                val frame = body.copyOfRange(4, size)
                                if (Avc.hasNal(frame, 7)) sps = true
                                if (Avc.hasNal(frame, 8)) pps = true
                                if (Avc.hasNal(frame, 5)) {
                                    assertTrue(sps && pps)
                                    assertFalse(Avc.hasNal(frame, 7) || Avc.hasNal(frame, 8))
                                    if (!key) session.stop()
                                    key = true
                                }
                            }
                            assertTrue(key && stopped)
                        }
                    }
                }
            }
        }
    }
}
