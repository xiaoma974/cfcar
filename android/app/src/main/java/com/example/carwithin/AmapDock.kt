package com.example.carwithin

/** Car+ Classic projection places the map shortcut in the left dock. Sample the icon before handling it. */
internal object AmapDock {
    fun isInSlot(x: Float, y: Float) = x in 0.009f..0.057f && y in 0.240f..0.349f

    fun matches(corner: Int, center: Int, tail: Int): Boolean {
        val red = corner ushr 16 and 255
        val green = corner ushr 8 and 255
        val blue = corner and 255
        return green >= 215 && green - red >= 20 && green - blue >= 40 &&
            isArrowBlue(center) && isArrowBlue(tail)
    }

    private fun isArrowBlue(pixel: Int): Boolean {
        val red = pixel ushr 16 and 255
        val green = pixel ushr 8 and 255
        val blue = pixel and 255
        return blue >= 175 && blue - red >= 105 && blue - green >= 45
    }
}
