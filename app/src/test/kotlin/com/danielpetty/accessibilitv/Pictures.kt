package com.danielpetty.accessibilitv

import android.graphics.Bitmap
import android.graphics.Canvas
import java.io.File

/** Tests leave pictures behind for people to look at, in build/pictures. */
fun savePicture(name: String, width: Int, height: Int, draw: (Canvas) -> Unit) {
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    draw(Canvas(bitmap))
    File("build/pictures").apply { mkdirs() }.resolve("$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
}
