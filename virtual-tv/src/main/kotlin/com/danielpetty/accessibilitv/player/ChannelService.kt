package com.danielpetty.accessibilitv.player

import android.content.Context
import android.media.tv.TvInputService
import android.net.Uri
import android.view.Surface

/** Brings a channel to the TV, the way apps with TV from the internet do. There is nothing on it. It only has to be open. */
class ChannelService : TvInputService() {
    override fun onCreateSession(inputId: String): Session = Channel(this)

    private class Channel(context: Context) : Session(context) {
        override fun onTune(channelUri: Uri) = true
        override fun onSetSurface(surface: Surface?) = true
        override fun onSetStreamVolume(volume: Float) = Unit
        override fun onSetCaptionEnabled(enabled: Boolean) = Unit
        override fun onRelease() = Unit
    }
}
