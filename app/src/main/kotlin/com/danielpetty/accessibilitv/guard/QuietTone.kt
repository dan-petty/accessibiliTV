package com.danielpetty.accessibilitv.guard

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import com.danielpetty.accessibilitv.core.audio.dbToAmplitude
import com.danielpetty.accessibilitv.core.guard.Tone
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt

/** A low hum that takes the same way through the TV as a film does. At the level it is used at, hardly anyone can hear it. */
class QuietTone : Tone {
    private var track: AudioTrack? = null
    val isPlaying: Boolean get() = track != null

    override fun start(levelDb: Double) {
        stop()
        val peak = dbToAmplitude(levelDb) * sqrt(2.0)
        val samples = FloatArray(FRAMES * 2) { (peak * sin(2 * PI * HZ * (it / 2) / RATE)).toFloat() }
        orNull("Playing the test tone") {
            val fresh = AudioTrack.Builder()
                .setAudioAttributes(attributes)
                .setAudioFormat(
                    AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setSampleRate(RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build(),
                )
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(samples.size * Float.SIZE_BYTES)
                .build()
            track = fresh
            fresh.write(samples, 0, samples.size, AudioTrack.WRITE_BLOCKING)
            fresh.setLoopPoints(0, FRAMES, -1)
            fresh.play()
        }
    }

    override fun stop() {
        orNull("Stopping the test tone") { track?.release() }
        track = null
    }

    private companion object {
        const val RATE = 48_000
        const val HZ = 100

        /** One second, which is a whole number of waves, so the loop has no seam. */
        const val FRAMES = RATE

        /** Media, so that it is mixed where films are, and marked as a signal so that [Players] can tell it apart. */
        val attributes: AudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .setAllowedCapturePolicy(AudioAttributes.ALLOW_CAPTURE_BY_NONE)
            .build()
    }
}
