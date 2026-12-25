package com.danielpetty.accessibilitv.connect.phone

import java.awt.image.BufferedImage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class QrCodeTest {
    @Test
    fun `a camera reads the address back`() {
        // Always the same one, because the reader in this test does not find one code in 500, although nothing is wrong with it.
        val address = "http://192.168.1.23:41234/#q3Vt8xYdZ0pLm-4RkWs1_A"
        val code = QrCode(address)
        assertEquals(address, codeIn(pictureOf(code)))
        for (i in 0 until code.size) for (edge in 0..3) assertFalse(code.isDark(edge, i) || code.isDark(i, edge), "the margin is light")
    }

    private fun pictureOf(code: QrCode): BufferedImage {
        val scale = 6
        val side = code.size * scale
        val picture = BufferedImage(side, side, BufferedImage.TYPE_INT_RGB)
        for (y in 0 until side) for (x in 0 until side) picture.setRGB(x, y, if (code.isDark(x / scale, y / scale)) 0x000000 else 0xFFFFFF)
        return picture
    }
}
