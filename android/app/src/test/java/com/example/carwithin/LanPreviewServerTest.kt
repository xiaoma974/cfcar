package com.example.carwithin

import java.net.Inet4Address
import java.net.InetAddress
import java.net.URL
import java.net.HttpURLConnection
import org.junit.Assert.*
import org.junit.Test

class LanPreviewServerTest {
    @Test fun browserBatteryOverlayUsesTheSessionAndViewerSize() {
        val address = InetAddress.getByName("127.0.0.1") as Inet4Address
        val image = byteArrayOf(1, 2, 3)
        LanPreviewServer(address, { null }, { _, _, _ -> }, { _, _, _ -> }, port = 0,
            batteryOverlay = { w, h -> if (w == 800 && h == 480) image else null }).use { server ->
            val root = URL(server.url)
            val route = Regex("""<base href="([^"]+)">""").find(root.readText())!!.groupValues[1]
            val base = URL(root, route)
            assertEquals(404, request(URL(root, "battery?800,480"), "GET"))
            assertEquals(204, request(URL(base, "battery?640,480"), "GET"))
            assertArrayEquals(image, URL(base, "battery?800,480").readBytes())
        }
    }

    @Test fun onlySessionUrlAcceptsControlAndViewportReports() {
        val address = InetAddress.getByName("127.0.0.1") as Inet4Address
        val events = java.util.concurrent.ConcurrentLinkedQueue<String>()
        LanPreviewServer(address, { 1L to byteArrayOf(1, 2, 3) },
            { action, _, _ -> events.add("touch:$action") },
            { id, w, h -> events.add("$id:$w:$h") }, port = 0).use { server ->
            val root = URL(server.url)
            assertEquals("/", root.path)
            val page = root.openConnection() as HttpURLConnection
            val base = try {
                page.instanceFollowRedirects = false
                page.connectTimeout = 3000
                page.readTimeout = 3000
                assertEquals(200, page.responseCode)
                val html = page.inputStream.bufferedReader().use { it.readText() }
                val route = Regex("""<base href="([^"]+)">""").find(html)!!.groupValues[1]
                URL(root, route)
            } finally { page.disconnect() }
            val bookmark = URL(root, "/00000000-0000-0000-0000-000000000000/")
            assertEquals(200, request(bookmark, "GET"))
            assertEquals(404, request(URL(root, "touch?0,0.5,0.25"), "POST"))
            assertEquals(404, request(URL(base, "/video"), "GET"))
            assertEquals(200, request(base, "GET"))
            assertEquals(204, request(URL(base, "touch?0,0.5,0.25"), "POST"))
            assertEquals(400, request(URL(base, "touch?0,1.5,0.25"), "POST"))
            assertEquals(204, request(URL(base, "screen?abcdef12,800,480"), "POST"))
            assertEquals(listOf("touch:0", "abcdef12:800:480"), events.toList())
        }
    }

    @Test fun browserAudioStaysWithinTheSessionAndPreservesPcm() {
        val address = InetAddress.getByName("127.0.0.1") as Inet4Address
        val feed = BrowserAudioFeed()
        LanPreviewServer(address, { null }, { _, _, _ -> }, { _, _, _ -> }, port = 0, audio = feed).use { server ->
            val root = URL(server.url)
            val html = root.readText()
            val route = Regex("""<base href="([^"]+)">""").find(html)!!.groupValues[1]
            assertEquals(404, request(URL(root, "/audio"), "GET"))
            val connection = URL(URL(root, route), "audio").openConnection() as HttpURLConnection
            connection.readTimeout = 3000
            try {
                assertEquals(200, connection.responseCode)
                val pcm = byteArrayOf(1, 2, 3, 4)
                feed.send(44100, 2, pcm)
                java.io.DataInputStream(connection.inputStream).use { input ->
                    assertEquals(44100, input.readInt())
                    assertEquals(2, input.readInt())
                    assertEquals(pcm.size, input.readInt())
                    assertArrayEquals(pcm, ByteArray(pcm.size).also { input.readFully(it) })
                }
            } finally { connection.disconnect() }
        }
    }

    @Test fun onlyValidXiaohaBroadcastsProvideBatteryPercent() {
        assertEquals("HBB123" to 42, xiaohaAdvertisement(" hbb123soc042 "))
        assertEquals("HBB1" to 100, xiaohaAdvertisement("HBB1SOC100"))
        assertNull(xiaohaAdvertisement("HBB123SOC101"))
        assertNull(xiaohaAdvertisement("OTHER SOC050"))
    }

    private fun request(url: URL, method: String): Int {
        val connection = url.openConnection() as HttpURLConnection
        return try {
            connection.requestMethod = method
            connection.connectTimeout = 3000
            connection.readTimeout = 3000
            connection.responseCode
        } finally { connection.disconnect() }
    }
}
