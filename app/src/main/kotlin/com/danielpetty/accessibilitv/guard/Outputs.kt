package com.danielpetty.accessibilitv.guard

import android.content.ContentResolver
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings

/** Where sound comes out. [device] is a name for people, and also what the guard remembers the volume by. */
data class Output(val type: Int, val device: String, val hasSurround: Boolean = false) {
    /** With surround sound, an app may take another way through the TV. So what the checks bring to light only counts for this. */
    val name get() = if (hasSurround) "$device with surround sound" else device
}

/** Finds out where media goes right now. */
class Outputs(private val audio: AudioManager, private val resolver: ContentResolver) {
    /** The answer that [inUse] gave last. */
    var last = Output(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, "TV")
        private set

    private var movingSinceMs: Long? = null

    /** Whether Android has ever said by itself where media goes. */
    private var hasAnswered = false

    /** Keeps to the last answer when Android gives none. The guard asks at every step, and has to go on in any case. */
    fun inUse(): Output {
        orNull("Asking where sound goes") { device()?.let { last = describe(it) } }
        // As soon as that is over, the next move has all the time that it needs again.
        if (movingSinceMs != null) isMoving()
        return last
    }

    /**
     * Whether headphones have just come or gone and [inUse] does not know that yet. Android renews the list of what is
     * connected a moment later than the volume. Before Android 13, only the usual kinds of headphones show that.
     */
    fun isMoving(): Boolean {
        val now = SystemClock.elapsedRealtime()
        movingSinceMs = if (orNull("Asking whether sound moves") { isListOld() } == true) movingSinceMs ?: now else null
        // Whatever takes longer than that is no move, but a TV that is different.
        return movingSinceMs.let { it != null && now - it < LONGEST_MOVE_MS }
    }

    @Suppress("DEPRECATION") // Whether headphones are connected does not say where sound goes. But that answer is never old.
    private fun isListOld(): Boolean {
        // This leaves out what is not on the list.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return audio.getAudioDevicesForAttributes(media).isEmpty()
        val listed = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { it.type }
        return audio.isBluetoothA2dpOn != (AudioDeviceInfo.TYPE_BLUETOOTH_A2DP in listed) || audio.isWiredHeadsetOn != listed.any { it in WIRED }
    }

    private fun describe(device: AudioDeviceInfo): Output {
        val kind = KINDS[device.type] ?: "Other output"
        val product = device.productName?.toString()?.trim().orEmpty()
        // Android puts the name of the TV here when the device has none.
        val named = product.takeIf { it.isNotEmpty() && it != Build.MODEL && !it.equals(kind, ignoreCase = true) }
        // Asked for every output, although it only counts for some. So any TV shows whether its Android answers this.
        val isSurroundOff = isSurroundOff()
        return Output(device.type, if (named == null) kind else "$kind ($named)", hasSurround = device.type in HDMI && !isSurroundOff)
    }

    /** Apps are told to send plain stereo. Otherwise they may send sound that only the TV or soundbar can unpack. */
    fun isSurroundOff(): Boolean = surroundMode() == SURROUND_NEVER

    private fun surroundMode() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        audio.encodedSurroundMode
    } else {
        // Android 12L and 13 have that function as well, but it only answers apps that belong to the system.
        Settings.Global.getInt(resolver, SURROUND_SETTING, 0)
    }

    private fun device(): AudioDeviceInfo? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val routed = audio.getAudioDevicesForAttributes(media)
            if (routed.isNotEmpty()) return routed.minBy { rank(it.type, VOLUME_ORDER) }.also { hasAnswered = true }
            // What has only just connected gets its name in a moment.
            if (hasAnswered && isMoving()) return null
        }
        // Older versions only say what is connected. Sound goes to whatever a person has put on, then to the cable.
        val connected = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).filter { it.type in KINDS }
        val first = connected.minByOrNull { rank(it.type, ROUTING_ORDER) }
        // Of several, Android 11 and 12 use the latest one, and every one that connects gets a higher number than the last.
        val equals = latestFirst()
        return if (first?.type in equals) connected.filter { it.type in equals }.maxByOrNull { it.id } else first
    }

    /** Between these, it only counts which one was connected last. That is LastRemovableMediaDevices in the sources of Android. */
    private fun latestFirst(): Set<Int> = when (Build.VERSION.SDK_INT) {
        Build.VERSION_CODES.R -> PLUGGED + AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
        Build.VERSION_CODES.S, Build.VERSION_CODES.S_V2 -> PLUGGED + BLUETOOTH + AudioDeviceInfo.TYPE_HEARING_AID
        else -> emptySet()
    }

    private fun rank(type: Int, order: List<Int>) = order.indexOf(type).let { if (it < 0) order.size else it }

    companion object {
        /** Name of the system setting that says whether apps may send surround sound. */
        const val SURROUND_SETTING = "encoded_surround_output"
        const val SURROUND_NEVER = 1

        val HDMI = setOf(AudioDeviceInfo.TYPE_HDMI, AudioDeviceInfo.TYPE_HDMI_ARC, AudioDeviceInfo.TYPE_HDMI_EARC)
        val BLUETOOTH = setOf(
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER,
            AudioDeviceInfo.TYPE_BLE_BROADCAST,
        )

        /** Android keeps these for soundbars and receivers. */
        val SOUNDBARS = setOf(
            AudioDeviceInfo.TYPE_HDMI_ARC, AudioDeviceInfo.TYPE_HDMI_EARC, AudioDeviceInfo.TYPE_LINE_DIGITAL, AudioDeviceInfo.TYPE_AUX_LINE,
        )

        private const val LONGEST_MOVE_MS = 1_000L
        private val WIRED = setOf(AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_USB_HEADSET)
        private val PLUGGED = WIRED + AudioDeviceInfo.TYPE_USB_DEVICE + AudioDeviceInfo.TYPE_LINE_ANALOG
        private val media = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()
        private val KINDS = mapOf(
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER to "TV speakers",
            AudioDeviceInfo.TYPE_HDMI to "HDMI",
            AudioDeviceInfo.TYPE_HDMI_ARC to "HDMI ARC",
            AudioDeviceInfo.TYPE_HDMI_EARC to "HDMI eARC",
            AudioDeviceInfo.TYPE_LINE_DIGITAL to "Optical cable",
            AudioDeviceInfo.TYPE_LINE_ANALOG to "Line out",
            AudioDeviceInfo.TYPE_AUX_LINE to "Line out",
            AudioDeviceInfo.TYPE_HEARING_AID to "Hearing aid",
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES to "Headphones",
            AudioDeviceInfo.TYPE_WIRED_HEADSET to "Headphones",
            AudioDeviceInfo.TYPE_USB_HEADSET to "USB",
            AudioDeviceInfo.TYPE_USB_DEVICE to "USB",
        ) + BLUETOOTH.associateWith { "Bluetooth" }

        /** The one of several outputs whose volume Android changes. AudioService.selectOneAudioDevice does the same. */
        private val VOLUME_ORDER = listOf(
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_HDMI_ARC, AudioDeviceInfo.TYPE_HDMI_EARC,
            AudioDeviceInfo.TYPE_AUX_LINE, AudioDeviceInfo.TYPE_LINE_DIGITAL,
        )
        private val ROUTING_ORDER = listOf(
            AudioDeviceInfo.TYPE_HEARING_AID, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_SPEAKER,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_LINE_ANALOG, AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE,
            AudioDeviceInfo.TYPE_HDMI_ARC, AudioDeviceInfo.TYPE_HDMI_EARC, AudioDeviceInfo.TYPE_HDMI, AudioDeviceInfo.TYPE_AUX_LINE,
            AudioDeviceInfo.TYPE_LINE_DIGITAL,
        )
    }
}
