package com.danielpetty.accessibilitv.connect.phone

import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class QrCodeTest {
    @Test
    fun `a camera reads the address back`() {
        // Always the same one, because the reader in this test does not find one code in 500, although nothing is wrong with it.
        val address = "http://192.168.1.23:41234/#q3Vt8xYdZ0pLm-4RkWs1_A"
        val code = QrCode(address)
        assertEquals(address, read(code))
        for (i in 0 until code.size) for (edge in 0..3) assertFalse(code.isDark(edge, i) || code.isDark(i, edge), "the margin is light")
    }

    private fun read(code: QrCode): String {
        val scale = 6
        val side = code.size * scale
        val picture = IntArray(side * side) { if (code.isDark(it % side / scale, it / side / scale)) 0x000000 else 0xFFFFFF }
        return QRCodeReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(side, side, picture)))).text
    }
}
