package com.example.carwithin

import com.example.carwithin.vendor.carlife.CarLifeLink
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

/**
 * 延后开通道路径的异常回归。
 *
 * <p>CMD 先连通、读线程先启动；若后续通道打不开，本轮会被放弃并关闭 socket。旧读线程必须安静退出，
 * 不能把「本轮放弃」当成整条会话断开，也不能让版本协商重复发送。覆盖三条路径：
 *
 * 1. 后续通道始终不可达 → 以「超时」结束一次，版本协商只发一次，不出现「通道被本端关闭」；
 * 2. CMD 起初不可达、随后就绪 → 重试成功，不误报断开，只有真正连上的那轮协商；
 * 3. 延后开通道期间调用 stop() → 只以「已停止」结束一次，CMD 读线程不再补报断开。
 */
class CarLifeDeferredChannelTest {
    private companion object {
        const val CMD_PORT = 7240
        val LATER_PORTS = listOf(8240, 9240, 9241, 9242, 9340, 9440)
        const val MSG_VERSION = 98305
        const val MSG_MD_VERSION = 65538
        const val MSG_MD_INFO = 65540
        const val MSG_PHONE_CHALLENGE = 98376
    }

    private val servers = Collections.synchronizedList(mutableListOf<ServerSocket>())
    private val clients = Collections.synchronizedList(mutableListOf<Socket>())
    private val versions = AtomicInteger()
    private val closes = Collections.synchronizedList(mutableListOf<String>())
    private val states = Collections.synchronizedList(mutableListOf<String>())

    private fun listen(port: Int): ServerSocket =
        ServerSocket(port, 8, InetAddress.getByName("127.0.0.1")).also { servers += it }

    /** 接受连接并统计 HU 版本协商帧（CMD 短头：2 字节长度 + 2 字节保留 + 4 字节消息号）。 */
    private fun acceptAndCount(server: ServerSocket) {
        Thread {
            while (!server.isClosed) {
                val client = try {
                    server.accept()
                } catch (_: Exception) {
                    return@Thread
                }
                clients += client
                Thread {
                    try {
                        val input = DataInputStream(client.getInputStream())
                        while (true) {
                            val head = ByteArray(8)
                            input.readFully(head)
                            val length = ((head[0].toInt() and 0xFF) shl 8) or (head[1].toInt() and 0xFF)
                            val id = ((head[4].toInt() and 0xFF) shl 24) or
                                ((head[5].toInt() and 0xFF) shl 16) or
                                ((head[6].toInt() and 0xFF) shl 8) or (head[7].toInt() and 0xFF)
                            if (id == MSG_VERSION) versions.incrementAndGet()
                            if (length > 0) input.readFully(ByteArray(length))
                        }
                    } catch (_: Exception) {
                    }
                }.also { it.isDaemon = true; it.start() }
            }
        }.also { it.isDaemon = true; it.start() }
    }

    private fun link(deferred: Boolean = true) = CarLifeLink(object : CarLifeLink.Callback {
        override fun onState(state: String) { states += state }
        override fun onVideoInit(width: Int, height: Int, fps: Int) = Unit
        override fun onVideoFrame(data: ByteArray, timestampSec: Long) = Unit
        override fun onClosed(reason: String) { closes += reason }
    }, 1024, 608, 30).also { it.configureHost(1, deferred, false) }

    @Test
    fun failedLaterChannelEndsWithOneTimeoutAndOneNegotiation() {
        acceptAndCount(listen(CMD_PORT))
        val link = link()
        link.connect(1200)

        assertEquals("会话应当只结束一次，实际：$closes", 1, closes.size)
        assertTrue("应当报告等待超时，实际：$closes", closes.single().contains("超时"))
        assertFalse("旧读线程不应把本轮放弃上报为断开：$closes",
            closes.any { it.contains("被本端关闭") || it.contains("视频通道断开") })
        assertEquals("版本协商只应发送一次", 1, versions.get())
    }

    @Test
    fun retryWhenCommandPortAppearsLaterSucceedsWithoutSpuriousClose() {
        val link = link()
        val worker = Thread { link.connect(8000) }.also { it.isDaemon = true; it.start() }
        try {
            // 首次尝试时 CMD 尚未监听，其余通道先于 CMD 就绪。
            Thread.sleep(2500)
            LATER_PORTS.forEach { listen(it) }
            val server = listen(CMD_PORT).apply { soTimeout = 5000 }
            server.accept().use { client ->
                client.soTimeout = 2000
                val input = DataInputStream(client.getInputStream())
                val length = input.readUnsignedShort()
                input.readUnsignedShort()
                assertEquals("重试应发送版本协商", MSG_VERSION, input.readInt())
                input.readFully(ByteArray(length))

                worker.join(3000)
                assertFalse("连接线程应已返回", worker.isAlive)
                assertTrue("重试后应当连满七通道，实际状态：$states", states.any { it.contains("七个通道全部连通") })
                assertTrue("重试成功时不应上报会话结束，实际：$closes", closes.isEmpty())
                link.stop()
                assertEquals("只有真正连上的那轮协商", -1, input.read())
            }
        } finally {
            link.stop()
            worker.join(3000)
        }
    }

    @Test
    fun stopDuringDeferredOpenClosesOnceAsStopped() {
        acceptAndCount(listen(CMD_PORT))
        val link = link()
        val worker = Thread { link.connect(5000) }.also { it.isDaemon = true; it.start() }
        Thread.sleep(700)
        link.stop()
        worker.join(4000)

        assertEquals("停止只应结束一次，实际：$closes", 1, closes.size)
        assertEquals("原因应当是被主动停止", "已停止", closes.single())
        assertEquals("停止前只协商过一次", 1, versions.get())
    }


    @Test
    fun abandoningAnAttemptWhileCmdReaderRunsKeepsTheSessionAlive() {
        acceptAndCount(listen(CMD_PORT))
        val link = link()
        val worker = Thread { link.connect(8000) }.also { it.isDaemon = true; it.start() }
        // CMD 已连通、读线程已在读，正在等待 VIDEO。
        Thread.sleep(600)
        val abandon = CarLifeLink::class.java.getDeclaredMethod("abandonAttempt")
        abandon.isAccessible = true
        abandon.invoke(link)
        Thread.sleep(800)
        assertTrue("放弃一轮不应结束会话，旧读线程必须安静退出，实际：$closes", closes.isEmpty())
        link.stop()
        worker.join(6000)
        assertEquals(listOf("已停止"), closes)
    }
    @Test
    fun retryAfterPartialHandshakeSendsFreshChallenge() {
        val server = listen(CMD_PORT).apply { soTimeout = 5000 }
        val link = link()
        val worker = Thread { link.connect(8000) }.also { it.isDaemon = true; it.start() }
        try {
            val firstChallenge = readChallenge(server.accept().also { clients += it })
            val secondClient = server.accept().also { clients += it }
            LATER_PORTS.forEach { listen(it) }
            val secondChallenge = readChallenge(secondClient)
            worker.join(3000)

            assertFalse("每轮握手都应生成独立挑战", firstChallenge.contentEquals(secondChallenge))
            assertTrue("重试后应当连满七通道，实际状态：$states", states.any { it.contains("七个通道全部连通") })
            assertTrue("重试不应结束会话，实际：$closes", closes.isEmpty())
        } finally {
            link.stop()
            worker.join(3000)
        }
    }

    private fun readChallenge(client: Socket): ByteArray {
        client.soTimeout = 1500
        val input = DataInputStream(client.getInputStream())
        val output = DataOutputStream(client.getOutputStream())
        val versionLength = input.readUnsignedShort()
        input.readUnsignedShort()
        assertEquals(MSG_VERSION, input.readInt())
        input.readFully(ByteArray(versionLength))

        for ((message, payload) in listOf(
            MSG_MD_VERSION to byteArrayOf(8, 1),
            MSG_MD_INFO to byteArrayOf(0x22, 1, 0x78),
        )) {
            output.writeShort(payload.size)
            output.writeShort(0)
            output.writeInt(message)
            output.write(payload)
        }
        output.flush()
        val challengeLength = input.readUnsignedShort()
        input.readUnsignedShort()
        assertEquals(MSG_PHONE_CHALLENGE, input.readInt())
        return ByteArray(challengeLength).also { input.readFully(it) }
    }

    @After
    fun tearDown() {
        clients.forEach { runCatching { it.close() } }
        servers.forEach { runCatching { it.close() } }
        clients.clear()
        servers.clear()
    }
}
