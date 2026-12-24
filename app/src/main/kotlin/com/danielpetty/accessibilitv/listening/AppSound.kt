package com.danielpetty.accessibilitv.listening

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.os.Process
import android.os.SystemClock
import android.util.Log
import com.danielpetty.accessibilitv.core.subtitle.SpeechFormat
import com.danielpetty.accessibilitv.guard.orNull

/**
 * What other apps play, as Android hands it out once the person has agreed. An app that does not want that gives silence.
 * The volume of the TV makes no difference, and the guard comes after this.
 */
class AppSound(
    private val projection: MediaProjection,
    /** Takes 20 milliseconds of sound at a time, on a thread of its own. It must not wait for anything. */
    private val onSound: (ShortArray) -> Unit,
    /** Android hands out nothing any more, and trying again has not helped. */
    private val onLost: () -> Unit,
) : AutoCloseable {
    @Volatile
    private var isOpen = true

    init {
        Thread(::listen, "app sound").start()
    }

    override fun close() {
        isOpen = false
    }

    private fun listen() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        var failures = 0
        while (isOpen && failures < MOST_FAILURES) {
            val beganMs = SystemClock.elapsedRealtime()
            orNull("Hearing other apps", ::hear)
            // The sound system of the TV may have started over, and then it only takes another try.
            failures = if (SystemClock.elapsedRealtime() - beganMs >= WORKED_MS) 1 else failures + 1
            if (isOpen) Thread.sleep(REST_MS)
        }
        if (isOpen) onLost()
    }

    /** Returns when this is closed or when no more sound comes. */
    private fun hear() {
        val record = open()
        try {
            record.startRecording()
            val format = SpeechFormat()
            val stereo = ShortArray(2 * SpeechFormat.TV_RATE / 50)
            var filled = 0
            while (isOpen) {
                val count = record.read(stereo, filled, stereo.size - filled)
                if (count <= 0) {
                    Log.w("AppSound", "No more sound, code $count")
                    return
                }
                filled += count
                if (filled == stereo.size) {
                    onSound(format.convert(stereo))
                    filled = 0
                }
            }
        } finally {
            record.release()
        }
    }

    /** Whoever has given the projection has also allowed this. */
    @SuppressLint("MissingPermission")
    private fun open(): AudioRecord = AudioRecord.Builder()
        .setAudioFormat(
            // This is what almost every TV plays, and what the well-known tools for this use.
            AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(SpeechFormat.TV_RATE)
                .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                .build(),
        )
        .setAudioPlaybackCaptureConfig(
            // Android hands out no other kinds of sound.
            AudioPlaybackCaptureConfiguration.Builder(projection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .build(),
        )
        .build()

    private companion object {
        const val MOST_FAILURES = 5
        const val WORKED_MS = 10_000L
        const val REST_MS = 1_000L
    }
}
