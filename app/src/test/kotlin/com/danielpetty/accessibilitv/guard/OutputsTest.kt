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

    /** Android counts up with every output that connects. */
    private fun device(type: Int, number: Int) = device(type).also {
        val port = ReflectionHelpers.getField<Any>(it, "mPort")
        ReflectionHelpers.setField(ReflectionHelpers.getField<Any>(port, "mHandle"), "mId", number)
    }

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

    /** Android 10 has a fixed order, and from 13 on, Android says where sound goes. */
    @Test
    fun `Android 11 and 12 send sound to whatever was connected last`() {
        val bluetooth = AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
        val hearingAid = AudioDeviceInfo.TYPE_HEARING_AID
        fun inUse(version: Int, vararg connected: Int): String {
            pretend(version)
            // The first one is what the TV has started with.
            shadowOf(audio).setOutputDevices(connected.mapIndexed { index, type -> device(type, 7 + index) }.reversed())
            return outputs.inUse().device
        }
        val headphones = mapOf(
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES to "Headphones", AudioDeviceInfo.TYPE_WIRED_HEADSET to "Headphones",
            AudioDeviceInfo.TYPE_USB_HEADSET to "USB", AudioDeviceInfo.TYPE_USB_DEVICE to "USB", AudioDeviceInfo.TYPE_LINE_ANALOG to "Line out",
        )
        for ((type, name) in headphones) {
            for (version in listOf(30, 31, 32)) {
                assertEquals(name, inUse(version, AudioDeviceInfo.TYPE_HDMI, bluetooth, type))
                assertEquals("Bluetooth", inUse(version, AudioDeviceInfo.TYPE_HDMI, type, bluetooth))
                assertEquals("a cable to the TV does not count", name, inUse(version, type, AudioDeviceInfo.TYPE_HDMI))
                assertEquals(name, inUse(version, type, AudioDeviceInfo.TYPE_HDMI_ARC, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER))
                assertEquals("Hearing aid", inUse(version, type, hearingAid))
                assertEquals(if (version == 30) "Hearing aid" else name, inUse(version, hearingAid, type))
            }
            assertEquals("Bluetooth", inUse(29, AudioDeviceInfo.TYPE_HDMI, bluetooth, type))
            assertEquals(name, inUse(29, type, AudioDeviceInfo.TYPE_HDMI))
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
    fun `the next move has as much time as the first one`() {
        pretend(30)
        list(AudioDeviceInfo.TYPE_HDMI)
        repeat(3) {
            audio.isBluetoothA2dpOn = true
            assertTrue(outputs.isMoving())
            list(AudioDeviceInfo.TYPE_HDMI, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
            // The guard looks for the output all the time, but only asks about a move while something is unclear.
            assertEquals("Bluetooth", outputs.inUse().device)
            ShadowSystemClock.advanceBy(Duration.ofMinutes(10))
            audio.isBluetoothA2dpOn = false
            assertTrue(outputs.isMoving())
            list(AudioDeviceInfo.TYPE_HDMI)
            assertEquals("HDMI", outputs.inUse().device)
            ShadowSystemClock.advanceBy(Duration.ofMinutes(10))
        }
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
