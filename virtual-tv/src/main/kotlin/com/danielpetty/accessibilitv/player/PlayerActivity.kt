package com.danielpetty.accessibilitv.player

import android.app.Activity
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Bundle
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.util.Log
import android.view.Gravity
import android.view.WindowManager
import android.widget.TextView
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Plays test sounds the way a video app would. It is told with adb what to play:
 *
 *     adb shell am start -n com.danielpetty.accessibilitv.player/.PlayerActivity --es play speech:8:-29,tone:2:-9,speech:4:-29
 *
 * Each part has a kind, a length in seconds and a level in dB relative to full scale. During a part whose kind starts
 * with "ad-", nobody may wind forward, as in real apps during advertisements. With "--ez private true" the app keeps its
 * sound to itself.
 */
class PlayerActivity : Activity() {
    private val session by lazy { MediaSession(this, "player").apply { isActive = true } }
    private val screen by lazy { TextView(this) }
    private var player: Thread? = null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        screen.textSize = 40f
        screen.gravity = Gravity.CENTER
        setContentView(screen)
        play(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        play(intent)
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
        intent.getStringExtra("dump")?.let { service -> thread { repeat(3) { dump(service) } } }
        val parts = intent.getStringExtra("play")?.split(',')?.map(::Part) ?: return
        val capture = if (intent.getBooleanExtra("private", false)) AudioAttributes.ALLOW_CAPTURE_BY_NONE else AudioAttributes.ALLOW_CAPTURE_BY_ALL
        player = thread(name = "player") { play(parts, capture) }
    }

    /** Finds out whether an app may read what a service of Android tells about itself, and how long that takes. */
    private fun dump(service: String) {
        fun report(way: String, read: () -> String) {
            val began = System.nanoTime()
            val outcome = runCatching(read).fold({ "${it.length} characters, with levels: ${"Signal power history" in it}" }, { it.toString() })
            Log.i(TAG, "dump $way: $outcome, after ${(System.nanoTime() - began) / 1_000_000} ms")
        }
        report("as a program") { ProcessBuilder("dumpsys", service).start().inputStream.bufferedReader().readText() }
        report("through Binder") {
            val binder = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java).invoke(null, service) as IBinder
            val (read, write) = ParcelFileDescriptor.createPipe()
            thread { write.use { binder.dump(it.fileDescriptor, emptyArray()) } }
            ParcelFileDescriptor.AutoCloseInputStream(read).bufferedReader().readText()
        }
    }

    private fun play(parts: List<Part>, capture: Int) {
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
                    .setSampleRate(RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build(),
            )
            .setBufferSizeInBytes(BUFFER_MS * RATE / 1000 * 4)
            .build()
        track.play()
        Log.i(TAG, "started")
        for (part in parts) {
            say(PlaybackState.STATE_PLAYING, canSeek = !part.isAd)
            runOnUiThread { screen.text = part.kind }
            val sound = soundOf(part.kind)
            val gain = 10.0.pow(part.levelDb / 20)
            val block = ShortArray(2 * BLOCK)
            for (start in 0 until (part.seconds * RATE).toInt() step BLOCK) {
                if (Thread.currentThread().isInterrupted) break
                for (i in 0 until BLOCK) {
                    val sample = (gain * sound(start + i) * FULL_SCALE).toInt().coerceIn(-FULL_SCALE, FULL_SCALE).toShort()
                    block[2 * i] = sample
                    block[2 * i + 1] = sample
                }
                track.write(block, 0, block.size)
            }
        }
        track.stop()
        // What is still on its way comes out first.
        if (!Thread.currentThread().isInterrupted) Thread.sleep(BUFFER_MS.toLong())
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
        "speech" -> speech().let { samples -> { i -> samples[(i / 3) % samples.size] * (3 - i % 3) / 3 + samples[(i / 3 + 1) % samples.size] * (i % 3) / 3 } }
        else -> error("There is no sound called $kind")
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
        val isAd = text.startsWith("ad-")
        val kind = text.removePrefix("ad-").substringBefore(':')
        val seconds = text.split(':')[1].toDouble()
        val levelDb = text.split(':').getOrElse(2) { "0" }.toDouble()
    }

    private companion object {
        const val TAG = "Player"
        const val RATE = 48_000
        const val BLOCK = 480
        const val BUFFER_MS = 200
        const val FULL_SCALE = 32_767
        const val WAV_HEADER = 44
    }
}
