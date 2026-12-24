package com.danielpetty.accessibilitv.guard

import android.media.AudioAttributes
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.os.Handler

/** Watches which players are running. Android says what kind they are, but not which app they belong to. */
class Players(private val audio: AudioManager, private val handler: Handler, private val onStart: () -> Unit) {
    private var media: List<AudioAttributes> = emptyList()

    /** A film, a song or a game is running, as far as Android tells. */
    val isPlaying: Boolean get() = media.isNotEmpty()

    /** A player hands its sound to the hardware together with the picture. Nothing in between can touch it. */
    val isTunnelled: Boolean get() = media.any { it.flags and AudioAttributes.FLAG_HW_AV_SYNC != 0 }

    private val callback = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(configs: List<AudioPlaybackConfiguration>) {
            val before = media.size
            media = mediaIn(configs)
            if (media.size > before) onStart()
        }
    }

    fun start() {
        audio.registerAudioPlaybackCallback(callback, handler)
        media = mediaIn(audio.activePlaybackConfigurations)
    }

    fun stop() = audio.unregisterAudioPlaybackCallback(callback)

    private fun mediaIn(configs: List<AudioPlaybackConfiguration>) =
        configs.map { it.audioAttributes }.filter { it.usage in MEDIA && it.contentType != AudioAttributes.CONTENT_TYPE_SONIFICATION }

    private companion object {
        val MEDIA = setOf(AudioAttributes.USAGE_MEDIA, AudioAttributes.USAGE_GAME, AudioAttributes.USAGE_UNKNOWN)
    }
}
