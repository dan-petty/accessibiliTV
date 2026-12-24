package com.danielpetty.accessibilitv.home

import android.content.Context
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Eleven seconds of clear speech with 16 000 samples a second, for trying out whoever is meant to understand it. They are from
 * the inaugural address of John F. Kennedy, which is in the public domain.
 */
fun Context.recordedSpeech(): ShortArray {
    val file = assets.open("speech.wav").use { it.readBytes() }
    val samples = ByteBuffer.wrap(file, WAV_HEADER, file.size - WAV_HEADER).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
    return ShortArray(samples.remaining()).also(samples::get)
}

private const val WAV_HEADER = 44
