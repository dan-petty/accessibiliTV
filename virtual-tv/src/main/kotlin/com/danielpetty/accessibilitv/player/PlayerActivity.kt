package com.danielpetty.accessibilitv.player

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.media.tv.TvContract
import android.media.tv.TvView
import android.os.Bundle
import android.os.PowerManager
import android.util.Log
import android.view.Gravity
import android.view.WindowManager
import android.widget.TextView
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Plays test sounds the way a video app would. It is told with adb what to play:
 *
 *     adb shell am start -n com.danielpetty.accessibilitv.player/.PlayerActivity --es play speech:8:-29,tone:2:-9,speech:4:-29
 *
 * Each part has a kind, a length in seconds, a level in dB relative to full scale and, if it does not begin at the start of
 * the sound, the second at which it does. During a part whose kind starts with "ad-", nobody may wind forward, as in real
 * apps during advertisements. With "--ez private true" the app keeps its sound to itself. With "--ez hurried true" it asks
 * for the shortcut that games use, which leads past all sound effects. With "--ez surround true" it has six channels, and
 * everything comes from the one in the middle, like the voices in films. With "--ei awake 60" the processor does not sleep
 * for the next 60 seconds, even when the screen is off.
 *
 * With "--ez channel true" instead of all that, it shows a channel until something else is on the screen.
 */
class PlayerActivity : Activity() {
    private val session by lazy { MediaSession(this, "player").apply { isActive = true } }
    private val screen by lazy { TextView(this) }
    private val channel by lazy { TvView(this) }
    private var player: Thread? = null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        screen.textSize = 40f
        screen.gravity = Gravity.CENTER
        play(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        play(intent)
    }

    override fun onStop() {
        channel.reset()
        super.onStop()
    }

    override fun onDestroy() {
        stop()
        session.release()
        super.onDestroy()
    }

    private fun stop() {
        player?.interrupt()
        player?.join()
    }

    private fun play(intent: Intent) {
        stop()
        channel.reset()
        if (intent.getBooleanExtra("channel", false)) {
            setContentView(channel)
            return channel.tune(TvContract.buildInputId(ComponentName(this, ChannelService::class.java)), TvContract.buildChannelUri(1))
        }
        setContentView(screen)
        intent.getIntExtra("awake", 0).takeIf { it > 0 }?.let {
            getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "player:awake").acquire(it * 1_000L)
        }
        val parts = intent.getStringExtra("play")?.split(',')?.map(::Part) ?: return
        val capture = if (intent.getBooleanExtra("private", false)) AudioAttributes.ALLOW_CAPTURE_BY_NONE else AudioAttributes.ALLOW_CAPTURE_BY_ALL
        val hurried = intent.getBooleanExtra("hurried", false)
        val speakers = if (intent.getBooleanExtra("surround", false)) AudioFormat.CHANNEL_OUT_5POINT1 else AudioFormat.CHANNEL_OUT_STEREO
        player = thread(name = "player") { play(parts, capture, hurried, speakers) }
    }

    private fun play(parts: List<Part>, capture: Int, hurried: Boolean, speakers: Int) {
        val channels = speakers.countOneBits()
        // One channel has to carry as much as two together.
        val (used, louder) = if (channels == 2) listOf(0, 1) to 1.0 else listOf(MIDDLE) to sqrt(2.0)
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                    .setAllowedCapturePolicy(capture)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    // Only sound that the TV need not convert may take the shortcut.
                    .setSampleRate(if (hurried) AudioTrack.getNativeOutputSampleRate(AudioManager.STREAM_MUSIC) else RATE)
                    .setChannelMask(speakers)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build(),
            )
            .setBufferSizeInBytes(BUFFER_MS * RATE / 1000 * 2 * channels)
            .setPerformanceMode(if (hurried) AudioTrack.PERFORMANCE_MODE_LOW_LATENCY else AudioTrack.PERFORMANCE_MODE_NONE)
            .build()
        track.play()
        Log.i(TAG, if (track.performanceMode == AudioTrack.PERFORMANCE_MODE_LOW_LATENCY) "started on the shortcut" else "started")
        for (part in parts) {
            say(PlaybackState.STATE_PLAYING, canSeek = !part.isAd)
            runOnUiThread { screen.text = part.kind }
            val sound = soundOf(part.kind)
            val gain = 10.0.pow(part.levelDb / 20) * louder
            val from = (part.from * RATE).toInt()
            val block = ShortArray(channels * BLOCK)
            for (start in 0 until (part.seconds * RATE).toInt() step BLOCK) {
                if (Thread.currentThread().isInterrupted) break
                for (i in 0 until BLOCK) {
                    val sample = (gain * sound(from + start + i) * FULL_SCALE).toInt().coerceIn(-FULL_SCALE, FULL_SCALE).toShort()
                    for (channel in used) block[channels * i + channel] = sample
                }
                track.write(block, 0, block.size)
            }
        }
        track.stop()
        try {
            // What is still on its way comes out first.
            Thread.sleep(BUFFER_MS.toLong())
        } catch (_: InterruptedException) {
            // Something else is to be played.
        }
        track.release()
        say(PlaybackState.STATE_PAUSED, canSeek = true)
        Log.i(TAG, "done")
    }

    private fun say(state: Int, canSeek: Boolean) {
        session.setMetadata(MediaMetadata.Builder().putLong(MediaMetadata.METADATA_KEY_DURATION, 3_600_000).build())
        session.setPlaybackState(
            PlaybackState.Builder()
                .setState(state, 0, 1f)
                .setActions(PlaybackState.ACTION_PLAY_PAUSE or (if (canSeek) PlaybackState.ACTION_SEEK_TO else 0))
                .build(),
        )
    }

    /** A sound whose average level is that of a square wave at full scale. Its loudest moments are higher. */
    private fun soundOf(kind: String): (Int) -> Double = when (kind) {
        "silence" -> { _ -> 0.0 }
        "tone" -> { i -> sqrt(2.0) * sin(2 * PI * 1_000 * i / RATE) }
        "noise" -> Random(1).let { random -> { _ -> sqrt(3.0) * random.nextDouble(-1.0, 1.0) } }
        "siren" -> { i -> siren(i.toDouble() / RATE) }
        "tune" -> tune()
        "speech" -> speech().let { samples -> { i -> samples[(i / 3) % samples.size] * (3 - i % 3) / 3 + samples[(i / 3 + 1) % samples.size] * (i % 3) / 3 } }
        else -> error("There is no sound called $kind")
    }

    /** Goes up and down every five seconds. */
    private fun siren(second: Double): Double {
        val turn = 2 * PI * 1_100 * second - 2_000 * cos(2 * PI * second / 5)
        return (sin(turn) + 0.5 * sin(2 * turn) + 0.3 * sin(3 * turn)) / sqrt(0.67)
    }

    /** Sixteen seconds of music that is the same each time, like that of an advertisement: four chords a second. */
    private fun tune(): (Int) -> Double {
        val random = Random(7)
        val chords = List(64) { DoubleArray(3) { 150 * 2.0.pow(random.nextDouble(0.0, 5.0)) } }
        return { i -> chords[i / (RATE / 4) % chords.size].sumOf { sin(2 * PI * it * i / RATE) } * sqrt(2.0 / 3) }
    }

    /** Eleven seconds with 16 000 samples a second. */
    private fun speech(): DoubleArray {
        val bytes = assets.open("speech.wav").use { it.readBytes() }
        val samples = ShortArray((bytes.size - WAV_HEADER) / 2)
        ByteBuffer.wrap(bytes, WAV_HEADER, 2 * samples.size).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(samples)
        val level = sqrt(samples.sumOf { it.toDouble() * it } / samples.size)
        return DoubleArray(samples.size) { samples[it] / level }
    }

    private class Part(text: String) {
        private val words = text.split(':')
        val isAd = text.startsWith("ad-")
        val kind = words[0].removePrefix("ad-")
        val seconds = words[1].toDouble()
        val levelDb = words.getOrElse(2) { "0" }.toDouble()
        val from = words.getOrElse(3) { "0" }.toDouble()
    }

    private companion object {
        const val TAG = "Player"
        const val RATE = 48_000
        const val BLOCK = 480
        const val BUFFER_MS = 200

        /** Android's order is left, right, middle, bass, back left, back right. */
        const val MIDDLE = 2
        const val FULL_SCALE = 32_767
        const val WAV_HEADER = 44
    }
}
