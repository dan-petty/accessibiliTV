package com.danielpetty.accessibilitv.connect.phone

import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/**
 * Plays the phone for virtual-tv/try.py. Arguments: a picture of the screen of the TV, and what a person types into the page
 * behind the code in it, as NAME=VALUE. Prints a line with the address and port of the TV, and after it what the phone sends.
 */
fun main(args: Array<String>) {
    val phone = Phone(codeIn(ImageIO.read(File(args.first()))))
    val typed = args.drop(1).associate { it.substringBefore('=') to it.substringAfter('=') }
    println(phone.host.replace(':', ' '))
    System.out.write(phone.request(phone.encrypt(typed)))
    System.out.flush()
}

/** What the QR code in a picture says. This reader misses one code in eighty, but not when it looks again from a slant. */
internal fun codeIn(picture: BufferedImage): String {
    for (degrees in listOf(0.0, 3.0, -7.0, 20.0)) {
        val turned = BufferedImage(picture.width, picture.height, BufferedImage.TYPE_INT_RGB)
        turned.createGraphics().apply {
            rotate(Math.toRadians(degrees), picture.width / 2.0, picture.height / 2.0)
            drawImage(picture, 0, 0, null)
            dispose()
        }
        val pixels = turned.getRGB(0, 0, turned.width, turned.height, null, 0, turned.width)
        try {
            return QRCodeReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(turned.width, turned.height, pixels)))).text
        } catch (_: ReaderException) {
            // Once more from another side.
        }
    }
    error("There is no code in the picture.")
}
