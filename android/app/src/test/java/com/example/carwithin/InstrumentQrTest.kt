package com.example.carwithin

import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class InstrumentQrTest {
    @Test
    fun readsEyLinkAndEasyConnQueryFields() {
        val ey = InstrumentQr.parse("https://example.test?SSID=KOVE%2B625X&PWD=%20pass%20&IP=192.168.4.1&mac=021122334455")
        assertEquals("KOVE+625X", ey.ssid)
        assertEquals(" pass ", ey.password)
        assertEquals("02:11:22:33:44:55", ey.mac)

        val easyConn = InstrumentQr.parse("ssid=QJ123&pwd=abc+defg&mac=02%3A11%3A22%3A33%3A44%3A55%0A")
        assertEquals("QJ123", easyConn.ssid)
        assertEquals("abc+defg", easyConn.password)
        assertEquals("02:11:22:33:44:55", easyConn.mac)
        assertNull(InstrumentQr.parse("ssid=QJ123&mac=invalid").mac)
    }

    @Test
    fun keepsEscapedWifiFieldsAndParsesMotoFun() {
        val wifi = InstrumentQr.parse("""WIFI:T:WPA;S:Dash\;1;P:abc\:x\\z;;""")
        assertEquals("Dash;1", wifi.ssid)
        assertEquals("""abc:x\z""", wifi.password)

        val motoFun = InstrumentQr.parse("https://example.test?Wifi=MOTO%2D88#pass%2B123")
        assertEquals("MOTO-88", motoFun.ssid)
        assertEquals("pass+123", motoFun.password)
    }

    @Test
    fun rejectsInvalidOrAmbiguousInput() {
        for (text in listOf("https://example.test?pwd=example", "ssid=A&SSID=B", "ssid=%GG", "ssid=%0A")) {
            assertThrows(IllegalArgumentException::class.java) { InstrumentQr.parse(text) }
        }
    }

    @Test
    fun decodesPixelsAndUsesTheSameParser() {
        val text = "WIFI:T:WPA;S:Test-Dashboard;P:sample123;;"
        val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 256, 256)
        val pixels = IntArray(matrix.width * matrix.height) { index ->
            if (matrix[index % matrix.width, index / matrix.width]) 0xff000000.toInt() else -1
        }
        val params = InstrumentQr.parse(decodeInstrumentQrPixels(matrix.width, matrix.height, pixels))
        assertEquals("Test-Dashboard", params.ssid)
        assertEquals("sample123", params.password)
    }
}
