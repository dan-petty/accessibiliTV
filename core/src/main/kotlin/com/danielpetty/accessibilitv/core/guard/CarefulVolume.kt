package com.danielpetty.accessibilitv.core.guard

import kotlinx.serialization.Serializable

/** Android's volume for media, as far as an ordinary app can use it. */
interface MediaVolume {
    /** The output that sound goes to right now. */
    val output: String

    /** The step on that output, or 0 while sound is muted. */
    val step: Int

    fun dbOf(step: Int): Double

    /**
     * How far Android turns the sound down at [step] although the device sets the volume itself, in dB. Some headphones are
     * too loud even at their lowest steps, so Android helps there. 0 at all other steps, and for devices that it does not help.
     */
    fun dbAnyway(step: Int): Double

    /**
     * Sets the step on the output in use. 0 also mutes all other outputs, and any other step ends that. Where the device
     * at the other end of the cable holds the volume, muting is all that works.
     */
    fun set(step: Int)
}

/** What a moment of silence has taken away and still has to give back. */
@Serializable
data class OwedSound(
    /** Outputs that were left at 0, with the steps that they had before. */
    val steps: Map<String, Int> = emptyMap(),
    /** All outputs are muted right now. These are the steps that were last seen on them. Null when they are not muted. */
    val muted: Map<String, Int>? = null,
) {
    /** The step that this output has to get back, or null when it is owed nothing. */
    fun on(output: String): Int? = steps[output] ?: muted?.let { it[output] ?: UNKNOWN_STEP }
}

/** For an output that was never seen with sound. Quiet, but it shows that the TV is not broken. */
private const val UNKNOWN_STEP = 1

/**
 * The volume, with moments of silence that always end.
 *
 * Android has one mute for all outputs but a step for each. So when headphones connect during such a moment, they are
 * muted as well, and the output they replace is left at 0. This class keeps track of both, even when the guard dies
 * halfway. It never gives an output a step that belongs to another one, because that could be far too loud.
 */
class CarefulVolume(
    private val media: MediaVolume,
    private var owed: OwedSound = OwedSound(),
    /** Called with everything that a later run has to know. */
    private val remember: (OwedSound) -> Unit = {},
    private val sleep: (Long) -> Unit = Thread::sleep,
) : Volume {
    private val seen = mutableMapOf<String, Int>()
    private var output = media.output

    override val step: Int get() = media.step

    override fun dbOf(step: Int) = media.dbOf(step)

    override fun dbAnyway(step: Int) = media.dbAnyway(step)

    /** Does nothing when the sound has just moved to another output, because the step was not meant for that one. */
    override fun set(step: Int) {
        if (media.output == output) media.set(step)
    }

    /** Call this before each step of the guard. [output] is the one that the guard is told about. */
    fun startTick(output: String) {
        this.output = output
        giveBack(output)
    }

    override fun quietly(block: () -> Unit) {
        val step = media.step
        if (step == 0 || media.output != output) return block()
        val before = owed
        owe(OwedSound(steps = owed.steps + (output to step), muted = seen.toMap()))
        media.set(0)
        // Some TVs do not let apps change the volume at all. Waiting would only make things worse there.
        if (media.step != 0) {
            owe(before)
            return block()
        }
        sleep(UNTIL_SILENT_MS)
        try {
            block()
            sleep(UNTIL_HELD_MS)
        } finally {
            // Whoever presses "volume up" in this moment counts from 0, and would be left with a TV that is almost silent.
            if (media.output == output && media.step in 1 until minOf(step, A_FEW_PRESSES)) media.set(step)
            giveBack(media.output)
        }
    }

    /** Ends the silence on [output], unless somebody has done so already. */
    private fun giveBack(output: String) {
        val step = media.step
        // Sound may move between two questions. What does not belong together is left for next time.
        if (media.output != output) return
        val before = owed.on(output)
        if (step == 0 && before != null) media.set(before) else seen[output] = step
        owe(OwedSound(steps = owed.steps - output))
    }

    private fun owe(owed: OwedSound) {
        if (owed == this.owed) return
        this.owed = owed
        remember(owed)
    }

    private companion object {
        /** Sound that Android has already mixed still has to run out. */
        const val UNTIL_SILENT_MS = 100L

        /** An effect that was just switched on leaves out the first piece that Android mixes. TVs mix pieces of 20 to 50 ms. */
        const val UNTIL_HELD_MS = 80L
        const val A_FEW_PRESSES = 7
    }
}
