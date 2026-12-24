package com.danielpetty.accessibilitv.connect.phone

import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.net.InetAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class QrCodeTest {
    @Test
    fun `a camera reads the address back`() {
        PhoneEntry(listOf(PhoneField("key", "Key", secret = true)), InetAddress.getLoopbackAddress()).use { entry ->
            val code = QrCode(entry.url)
            assertEquals(entry.url, read(code))
            for (i in 0 until code.size) for (edge in 0..3) assertFalse(code.isDark(edge, i) || code.isDark(i, edge), "the margin is light")
        }
    }

    private fun read(code: QrCode): String {
        val scale = 6
        val side = code.size * scale
        val picture = IntArray(side * side) { if (code.isDark(it % side / scale, it / side / scale)) 0x000000 else 0xFFFFFF }
        return QRCodeReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(side, side, picture)))).text
    }
}
