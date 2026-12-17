package com.example.carwithin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 五羊本田 NWG150（7 寸 1024×608）。实车观察：Wi-Fi Direct 设备名是 `NWG150-C885B9`，
 * `DIRECT-go-` 前缀只出现在热点 SSID（`DIRECT-go-NWG150-C885B9`）上，所以两种形态都要能匹配。
 */
class HondaNwg150Test {
    @Test
    fun presetUsesTheVerifiedCanvasAndEasyConnDialect() {
        val profile = InstrumentModel.HONDA_NWG150.profile!!
        assertEquals(1024, profile.width())
        assertEquals(608, profile.height())
        assertEquals(30, profile.fps())
        assertEquals(4000000, profile.bitrate())
        assertEquals(StreamProfile.Transport.NS150LA_TCP, profile.transport())
        assertTrue(profile.easyConn())
        assertTrue(InstrumentModel.HONDA_NWG150.usesNamedAp)
    }

    @Test
    fun matchesBothTheDeviceNameAndTheHotspotSsid() {
        assertTrue(InstrumentModel.HONDA_NWG150.matches("NWG150-C885B9"))
        assertTrue(InstrumentModel.HONDA_NWG150.matches("DIRECT-go-NWG150-C885B9"))
        assertFalse(InstrumentModel.HONDA_NWG150.matches("DIRECT-go-SDH-A1B2C3"))
        assertFalse(InstrumentModel.HONDA_NWG150.matches("DIRECT-LA-123456"))
        assertFalse(InstrumentModel.HONDA_NWG150.matches(null))
    }
}
