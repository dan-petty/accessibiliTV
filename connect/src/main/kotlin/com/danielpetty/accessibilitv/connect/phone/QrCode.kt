package com.danielpetty.accessibilitv.connect.phone

import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter

/** Something for the camera of a phone, made of squares. The light margin is part of it, because cameras need that to find it. */
class QrCode(text: String) {
    // With nothing said about the size, each square is a single point.
    private val points = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0)

    /** How many squares there are on each side. */
    val size: Int get() = points.width

    fun isDark(x: Int, y: Int): Boolean = points.get(x, y)
}
