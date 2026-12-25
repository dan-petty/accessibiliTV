package com.danielpetty.accessibilitv.connect.phone

import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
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

/** What the QR code in a picture says. */
internal fun codeIn(picture: BufferedImage): String {
    val pixels = picture.getRGB(0, 0, picture.width, picture.height, null, 0, picture.width)
    return QRCodeReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(picture.width, picture.height, pixels)))).text
}
