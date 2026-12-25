package com.danielpetty.accessibilitv.guard

import android.media.AudioAttributes
import android.media.AudioManager
import com.google.common.collect.ImmutableList
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.AudioDeviceInfoBuilder

/** Media goes to an output of this [type], and nothing else is connected. Without this, Android never knows where it goes. */
fun AudioManager.playThrough(type: Int) {
    val device = AudioDeviceInfoBuilder.newBuilder().setType(type).build()
    val media = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()
    shadowOf(this).setOutputDevices(listOf(device))
    shadowOf(this).setAudioDevicesForAttributes(media, ImmutableList.of(device))
}
