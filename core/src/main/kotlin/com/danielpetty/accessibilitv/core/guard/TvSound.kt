package com.danielpetty.accessibilitv.core.guard

/** The sound effect that everything this TV mixes passes through. */
interface Effect {
    /**
     * Puts a fresh effect in place. One that is already there goes first, because Android refuses a second one while
     * the first is stuck on an output that is no longer in use. False when the TV refuses.
     */
    fun build(setting: EffectSetting): Boolean

    /** Passes on what has changed. False when the effect no longer takes it. */
    fun apply(setting: EffectSetting): Boolean

    /**
     * Asks the effect for a value it was given. Android does not say so when an effect has died, so only asking helps.
     * False when there is no answer or a different one.
     */
    fun answers(): Boolean

    fun release()
}

/** Shows how loud the mixed sound is. */
interface Meter {
    fun build(): Boolean

    /**
     * Root mean square level of about the last half second, over all channels, in dB relative to full scale. Exactly
     * [PathWatch.ZERO_DB] when nothing arrives at all, and null when there is no reading.
     */
    fun levelDb(): Double?

    /** The highest peak in the half second of the last [levelDb], on the same scale. [PathWatch.ZERO_DB] when it is too faint for 16 bits. */
    val peakDb: Double

    /**
     * Copies the latest [SNAPSHOT] samples of the sound into [samples], as unsigned bytes with 128 as zero and with all
     * channels in one. They are scaled up so that quiet sound keeps its detail. Returns the sample rate in Hz, or null
     * when there is nothing to copy.
     */
    fun snapshot(samples: ByteArray): Double?

    fun release()

    companion object {
        const val SNAPSHOT = 1024
    }
}

/** The volume of the TV, in its own steps. Android keeps one for each output. */
interface Volume {
    /** Call this once in each step of the guard. Returns the [step] of [output], which is the [TvState.device] in use. */
    fun look(output: String, nowMs: Long): Int

    /** The step at the last [look], or the one that Android has shown after a [set] since. 0 also means that the TV is muted. */
    val step: Int

    /**
     * Whether [step] belongs to the output in use for certain. When sound moves to another one, it can take a moment until
     * step and name fit together again.
     */
    val isCertain: Boolean

    /** Whether sound is known to be somewhere else by now than at the last [look]. Asking for that takes a moment. */
    val hasMoved: Boolean

    /** Level of one step in dB. The highest step is at or near 0. */
    fun dbOf(step: Int): Double

    /** How far Android turns the sound down at [step] although the headphones set the volume themselves, see [MediaVolume.dbAnyway]. */
    fun dbAnyway(step: Int): Double

    /** The level that what is no media can have right now, in dB, see [MediaVolume.othersDb]. */
    fun othersDb(): Double

    /**
     * Asks for another step. On some connections Android ignores that, so look at [step] afterwards. Does nothing and
     * returns false when the volume has changed since the last [look], or when that was not certain.
     */
    fun set(step: Int): Boolean

    /**
     * Silences all sound while [block] runs, and brings it back as it was. The silence is real when [block] starts, so
     * this may take a tenth of a second. It must not outlast this process, even if that ends halfway.
     *
     * There is no silence while it is not certain what would have to come back. Then [block] only runs if it cannot wait.
     * Returns whether it has run.
     *
     * A soundbar can take the silence for the key "volume down", and Android shows that as soon as it says so. With
     * [isSoundbar], this undoes that. Hardly anybody ever presses that key in just this moment.
     */
    fun quietly(canWait: Boolean = false, isSoundbar: Boolean = false, block: () -> Unit): Boolean
}

/** A quiet steady tone that this app plays itself, to find out how an output behaves. */
interface Tone {
    /** [levelDb] is relative to full scale. */
    fun start(levelDb: Double)

    fun stop()
}

/** Android's own word on where sound goes. */
interface PathReport {
    /** Asks where the sound goes that plays now. The answer follows a moment later on the same thread, null when Android does not say. */
    fun ask(answer: (SoundPaths?) -> Unit)
}

/** What the TV says about itself right now. */
data class TvState(
    /** Some app plays media. The [Tone] does not count. */
    val playing: Boolean = false,
    /** A player says that its sound goes straight to the hardware together with the picture. */
    val tunnelled: Boolean = false,
    /** Package name of the app that is playing or, when that is unknown, of the one in front. */
    val app: String? = null,
    /**
     * The name of a channel or an HDMI input of the TV itself that is shown, and [app] is only the one that shows it. No app plays
     * its sound, so [playing] does not say that there is any.
     */
    val input: String? = null,
    /** Where the sound goes: kind and name of the output, and how it treats surround sound. */
    val output: String = "",
    /** The same without the surround sound. Android keeps a volume for each of these. */
    val device: String = output,
    /** Someone has spoken in the last few seconds. Only known while subtitles are being made. */
    val speech: Boolean = false,
    val minuteOfDay: Int = 12 * 60,
    /** False in standby. Not even a tone that nobody hears may play then, because it could wake a soundbar. */
    val awake: Boolean = true,
    /** Something plays that is no media, such as an alarm or a voice that reads out the screen. The [Tone] does not count. */
    val others: Boolean = false,
    /** The sound goes over the air, to headphones or a speaker. Most of them set the volume themselves. */
    val wireless: Boolean = false,
    /**
     * The sound goes over a cable to a soundbar or receiver. Some of them take every change of the volume that an app makes
     * for a key press, or for nothing at all, and put their own number back a moment later.
     */
    val soundbar: Boolean = false,
) {
    val isInput get() = input != null
}
