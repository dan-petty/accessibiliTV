package com.danielpetty.accessibilitv.core.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Fast Fourier transform in place, for blocks of [size] samples. [size] must be a power of two. */
class Fft(val size: Int) {
    init {
        require(size >= 2 && size.countOneBits() == 1) { "$size is not a power of two" }
    }

    private val cosines = DoubleArray(size / 2) { cos(2 * PI * it / size) }
    private val sines = DoubleArray(size / 2) { sin(2 * PI * it / size) }
    private val swaps = IntArray(size) { Integer.reverse(it) ushr (32 - size.countTrailingZeroBits()) }

    fun forward(re: DoubleArray, im: DoubleArray) = transform(re, im, direction = -1)

    /** Undoes [forward], including its scale. */
    fun inverse(re: DoubleArray, im: DoubleArray) {
        transform(re, im, direction = 1)
        for (i in 0 until size) {
            re[i] /= size.toDouble()
            im[i] /= size.toDouble()
        }
    }

    private fun transform(re: DoubleArray, im: DoubleArray, direction: Int) {
        require(re.size == size && im.size == size)
        for (i in 0 until size) {
            val j = swaps[i]
            if (j > i) {
                re[i] = re[j].also { re[j] = re[i] }
                im[i] = im[j].also { im[j] = im[i] }
            }
        }
        var length = 2
        while (length <= size) {
            val half = length / 2
            val step = size / length
            for (start in 0 until size step length) {
                for (k in 0 until half) {
                    val c = cosines[k * step]
                    val s = direction * sines[k * step]
                    val a = start + k
                    val b = a + half
                    val tr = re[b] * c - im[b] * s
                    val ti = re[b] * s + im[b] * c
                    re[b] = re[a] - tr
                    im[b] = im[a] - ti
                    re[a] += tr
                    im[a] += ti
                }
            }
            length *= 2
        }
    }
}
