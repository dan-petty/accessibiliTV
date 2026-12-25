package com.danielpetty.accessibilitv.guard

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import com.danielpetty.accessibilitv.core.ads.PlayState
import com.danielpetty.accessibilitv.core.ads.SessionSnapshot
import com.danielpetty.accessibilitv.home.StartReceiver

/**
 * Android only shows media sessions to an app that may read notifications. This one asks for none and looks at none.
 *
 * When a TV ends the whole app, Android starts this part of it again after ten seconds, and before any other. So this has
 * the app look after the guard as well.
 */
class SessionListener : NotificationListenerService() {
    override fun onListenerConnected() {
        // Mostly, the guard comes back by itself. A slow TV needs some time for that while it starts.
        val waitMs = if (SystemClock.elapsedRealtime() < STARTING_MS) 25_000L else 5_000L
        Handler(mainLooper).postDelayed({ sendBroadcast(Intent(this, StartReceiver::class.java)) }, waitMs)
    }

    private companion object {
        const val STARTING_MS = 180_000L
    }
}

/** What other apps say about the thing that they are playing. Tells the guard about it whenever something changes. */
class MediaSessions(
    context: Context,
    private val handler: Handler,
    private val onSession: (SessionSnapshot) -> Unit,
    private val onGone: (app: String) -> Unit,
) {
    private val manager = context.getSystemService(MediaSessionManager::class.java)
    private val listener = ComponentName(context, SessionListener::class.java)
    private val watched = mutableMapOf<MediaSession.Token, Watch>()

    /** Packages of the apps that say they are playing. */
    val playing: List<String> get() = watched.values.filter { it.isPlaying }.map { it.app }

    /** Looks for new sessions. Call it every second or so, also because the permission can come and go. */
    fun refresh() {
        val sessions = orNull("Asking for media sessions") {
            try {
                manager.getActiveSessions(listener)
            } catch (e: SecurityException) {
                emptyList()
            }
        } ?: return
        val present = sessions.associateBy { it.sessionToken }
        (watched.keys - present.keys).forEach { token -> watched.remove(token)?.end() }
        present.forEach { (token, controller) -> watched.getOrPut(token) { Watch(controller).also { it.begin() } }.look() }
    }

    fun stop() {
        watched.values.forEach { it.end() }
        watched.clear()
    }

    private inner class Watch(private val controller: MediaController) : MediaController.Callback() {
        val app: String = controller.packageName
        var isPlaying = false
            private set

        fun begin() = controller.registerCallback(this, handler)

        fun end() {
            controller.unregisterCallback(this)
            onGone(app)
        }

        override fun onPlaybackStateChanged(state: PlaybackState?) = look()
        override fun onMetadataChanged(metadata: MediaMetadata?) = look()

        fun look() {
            val state = controller.playbackState ?: return
            val metadata = controller.metadata
            isPlaying = state.state == PlaybackState.STATE_PLAYING
            val marked = metadata?.getLong(ADVERTISEMENT) == 1L
            // A new video allows nothing at all for a moment. That says nothing about advertisements.
            if (state.actions == 0L && !marked) return
            onSession(
                SessionSnapshot(
                    app = app,
                    state = when (state.state) {
                        PlaybackState.STATE_PLAYING -> PlayState.PLAYING
                        PlaybackState.STATE_PAUSED -> PlayState.PAUSED
                        PlaybackState.STATE_BUFFERING, PlaybackState.STATE_CONNECTING -> PlayState.BUFFERING
                        else -> PlayState.OTHER
                    },
                    canSeek = state.actions and PlaybackState.ACTION_SEEK_TO != 0L,
                    speed = state.playbackSpeed,
                    durationMs = metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION)?.takeIf { it > 0 },
                    markedAsAd = marked,
                ),
            )
        }
    }

    private companion object {
        /** From the AndroidX media library, which many apps use to describe what they play. */
        const val ADVERTISEMENT = "android.media.metadata.ADVERTISEMENT"
    }
}
