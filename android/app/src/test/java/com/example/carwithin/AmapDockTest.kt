package com.example.carwithin

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AmapDockTest {
    @Test fun interceptsTheAmapIconOnlyAtTheDockSlot() {
        assertTrue(AmapDock.isInSlot(42f / 1280f, 176f / 600f))
        assertFalse(AmapDock.isInSlot(42f / 1280f, 240f / 600f))
        assertFalse(AmapDock.isInSlot(140f / 1280f, 176f / 600f))
        assertTrue(AmapDock.matches(0xffc3f99d.toInt(), 0xff0185ff.toInt(), 0xff0185ff.toInt()))
        assertFalse(AmapDock.matches(0xffebf2f2.toInt(), 0xff0185ff.toInt(), 0xff0185ff.toInt()))
        assertFalse(AmapDock.matches(0xffc3f99d.toInt(), 0xff2ada5a.toInt(), 0xff2ada5a.toInt()))
    }
}
