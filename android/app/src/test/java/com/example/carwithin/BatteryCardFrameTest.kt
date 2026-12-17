package com.example.carwithin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BatteryCardFrameTest {
    @Test
    fun readingShowsStatusBeforeSelectingADevice() {
        val frame = BatteryCardFrame(BatteryCardConfig(), null, null, readingEnabled = true)

        assertTrue(frame.visible)
        assertEquals("BMS · 未选择设备", frame.statusLabel)
        assertEquals("蚂蚁 · 等待电池数据", frame.copy(name = "蚂蚁").statusLabel)
    }

    @Test
    fun explicitHideSettingsStillApply() {
        val frame = BatteryCardFrame(BatteryCardConfig(), null, "蚂蚁", readingEnabled = true)

        assertFalse(frame.copy(readingEnabled = false).visible)
        assertFalse(frame.copy(config = frame.config.copy(enabled = false)).visible)
        assertFalse(frame.copy(config = frame.config.copy(loss = 1)).visible)
    }
}
