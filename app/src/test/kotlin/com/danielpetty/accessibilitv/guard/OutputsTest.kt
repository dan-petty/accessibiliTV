package com.danielpetty.accessibilitv.guard

import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import com.google.common.collect.ImmutableList
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.AudioDeviceInfoBuilder
import org.robolectric.shadows.ShadowSystemClock
import org.robolectric.util.ReflectionHelpers
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@Suppress("DEPRECATION")
class OutputsTest {
    private val app = RuntimeEnvironment.getApplication()
    private val audio = app.getSystemService(AudioManager::class.java)
    private val outputs = Outputs(audio, app.contentResolver)

    private fun device(type: Int) = AudioDeviceInfoBuilder.newBuilder().setType(type).build()

    /** The list that Android gives to apps. */
    private fun list(vararg types: Int) = shadowOf(audio).setOutputDevices(types.map(::device))

    private fun pretend(version: Int) = ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", version)

    @After
    fun `back to the real version`() = pretend(34)

    @Test
    fun `older versions of Android show by their headphones that the list is old`() {
        for (version in listOf(29, 30, 31, 32)) {
            pretend(version)
            for ((type, connect) in listOf<Pair<Int, (Boolean) -> Unit>>(
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP to { audio.isBluetoothA2dpOn = it },
                AudioDeviceInfo.TYPE_WIRED_HEADPHONES to { audio.isWiredHeadsetOn = it },
                AudioDeviceInfo.TYPE_USB_HEADSET to { audio.isWiredHeadsetOn = it },
            )) {
                list(AudioDeviceInfo.TYPE_HDMI)
                assertFalse(outputs.isMoving())
                connect(true)
                assertTrue(outputs.isMoving())
                list(AudioDeviceInfo.TYPE_HDMI, type)
                assertFalse(outputs.isMoving())
                connect(false)
                assertTrue(outputs.isMoving())
                list(AudioDeviceInfo.TYPE_HDMI)
                assertFalse(outputs.isMoving())
            }
        }
    }

    @Test
    fun `newer versions of Android say nothing about what is not on the list yet`() {
        val media = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()
        val answer = { devices: List<AudioDeviceInfo> -> shadowOf(audio).setAudioDevicesForAttributes(media, ImmutableList.copyOf(devices)) }
        list(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_HDMI_ARC)
        answer(emptyList())
        assertEquals("no answer yet, but this is most likely", "HDMI ARC", outputs.inUse().device)
        answer(listOf(device(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)))
        assertEquals("TV speakers", outputs.inUse().device)
        assertFalse(outputs.isMoving())
        answer(emptyList())
        assertEquals("TV speakers", outputs.inUse().device)
        assertTrue(outputs.isMoving())
        answer(listOf(device(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)))
        assertFalse(outputs.isMoving())
        assertEquals("Bluetooth", outputs.inUse().device)
        answer(emptyList())
        ShadowSystemClock.advanceBy(Duration.ofMillis(100))
        assertEquals("Bluetooth", outputs.inUse().device)
        ShadowSystemClock.advanceBy(Duration.ofMillis(1_100))
        assertEquals("the answer does not come any more", "HDMI ARC", outputs.inUse().device)
    }

    @Test
    fun `a TV whose list never fits does not wait for ever`() {
        pretend(30)
        list(AudioDeviceInfo.TYPE_HDMI)
        audio.isWiredHeadsetOn = true
        assertTrue(outputs.isMoving())
        ShadowSystemClock.advanceBy(Duration.ofMillis(1_100))
        repeat(3) { assertFalse(outputs.isMoving()) }
        audio.isWiredHeadsetOn = false
        assertFalse(outputs.isMoving())
        audio.isWiredHeadsetOn = true
        assertTrue(outputs.isMoving())
    }
}
