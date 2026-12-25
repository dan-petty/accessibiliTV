package com.danielpetty.accessibilitv.guard

import android.media.AudioAttributes
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.os.Handler

/** Watches which players are running. Android says what kind they are, but not which app they belong to. */
class Players(
    private val audio: AudioManager,
    private val handler: Handler,
    private val onStart: () -> Unit,
    /** Called when players start, stop or take turns. */
    private val onChange: () -> Unit,
) {
    private var media: List<AudioPlaybackConfiguration> = emptyList()

    /** A film, a song or a game is running, as far as Android tells. */
    val isPlaying: Boolean get() = media.isNotEmpty()

    /** Something that has a volume of its own can be heard, such as an alarm or a voice that reads out the screen. Not the [QuietTone]. */
    var hasOthers = false
        private set

    /** A player hands its sound to the hardware together with the picture. Nothing in between can touch it. */
    val isTunnelled: Boolean get() = media.any { it.audioAttributes.flags and AudioAttributes.FLAG_HW_AV_SYNC != 0 }

    private val callback = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(configs: List<AudioPlaybackConfiguration>) {
            val before = media
            look(configs)
            // They compare by the number that Android gives each player.
            val hasStarted = media.any { it !in before }
            if (hasStarted || media.size != before.size) onChange()
            if (hasStarted) onStart()
        }
    }

    fun start() {
        audio.registerAudioPlaybackCallback(callback, handler)
        look(audio.activePlaybackConfigurations)
    }

    fun stop() = audio.unregisterAudioPlaybackCallback(callback)

    private fun look(all: List<AudioPlaybackConfiguration>) {
        media = all.filter(::isMedia)
        hasOthers = all.any { it.audioAttributes.usage !in MEDIA }
    }

    private fun isMedia(player: AudioPlaybackConfiguration) =
        player.audioAttributes.let { it.usage in MEDIA && it.contentType != AudioAttributes.CONTENT_TYPE_SONIFICATION }

    private companion object {
        val MEDIA = setOf(AudioAttributes.USAGE_MEDIA, AudioAttributes.USAGE_GAME, AudioAttributes.USAGE_UNKNOWN)
    }
}
