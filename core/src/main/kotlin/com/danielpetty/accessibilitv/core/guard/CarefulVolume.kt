package com.danielpetty.accessibilitv.core.guard

import kotlinx.serialization.Serializable

/** Android's volume for media, as far as an ordinary app can use it. */
interface MediaVolume {
    /** The output that sound goes to right now. When it moves, this can be the old one for a moment longer. */
    val output: String

    /** Whether [output] is a moment behind right now. Android does not let an app notice that for every output. */
    val isMoving: Boolean

    /** The step on that output, or 0 while sound is muted. */
    val step: Int

    fun dbOf(step: Int): Double

    /**
     * How far Android turns the sound down at [step] although the device sets the volume itself, in dB. Some headphones are
     * too loud even at their lowest steps, so Android helps there. 0 at all other steps, and for devices that it does not help.
     */
    fun dbAnyway(step: Int): Double

    /**
     * How far Android turns down the loudest of everything that is no media, at the step in use. Alarms and voices that read
     * out the screen have curves of their own.
     */
    fun othersDb(): Double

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
 *
 * When sound moves to another output, its name and its step do not always change at the same moment. So a step that is new
 * only counts once it has stayed for a while.
 */
class CarefulVolume(
    private val media: MediaVolume,
    private var owed: OwedSound = OwedSound(),
    /** Called with everything that a later run has to know. */
    private val remember: (OwedSound) -> Unit = {},
    private val sleep: (Long) -> Unit = Thread::sleep,
) : Volume {
    private var output = media.output
    private var nowMs = 0L

    /** Since when the output in use has the [step] that it has. At first, that is long enough. */
    private var sinceMs = -CERTAIN_MS

    override var step = media.step
        private set

    /** The last step of each output that was certain. The first one is, unless sound moves just as this app starts. */
    private val known = if (media.isMoving) mutableMapOf() else mutableMapOf(output to step)

    /** The steps that were seen since then, too short to be certain. */
    private val passing = mutableListOf<Int>()

    /** The last step that was seen while the name of its output was not known yet. */
    private var early: Int? = null

    /** Sound was seen moving. Until then, a step that has not changed says nothing. */
    private var movesUntilMs = 0L

    override val isCertain get() = known[output] == step && nowMs >= movesUntilMs

    override fun dbOf(step: Int) = media.dbOf(step)

    override fun dbAnyway(step: Int) = media.dbAnyway(step)

    override fun othersDb() = media.othersDb()

    override fun look(output: String, nowMs: Long): Int {
        this.nowMs = nowMs
        if (output != this.output) {
            leave(media.step)
            this.output = output
            sinceMs = nowMs
            early?.let(::oweAtMost)
            early = null
        }
        see(media.step)
        // Every output shows 0 while sound is muted. So whatever was known before, that alone says nothing.
        if (owed != NOTHING && (if (step == 0) hasStayed else isCertain)) {
            giveBack()
            see(media.step)
        }
        return step
    }

    /** Sound has moved to another output, and Android shows the step [next] now. */
    private fun leave(next: Int) {
        // Somebody may have turned the old one down just before.
        val before = known[output] ?: 0
        passing.lastOrNull { it in 1 until before }?.let { known[output] = it }
        passing.clear()
        // This may still be the step of the old one.
        if (next == step) movesUntilMs = nowMs + CERTAIN_MS
    }

    private fun see(now: Int) {
        val isNew = now != step
        if (isNew) {
            step = now
            sinceMs = nowMs
        }
        // Asking Android where sound goes takes a moment, and this happens all the time.
        if (!isNew && known[output] == now && passing.isEmpty()) return
        if (hasMoved()) {
            if (isNew && now > 0) early = now
            // On a slow TV, the name can take even longer.
            if (hasStayed) sinceMs = nowMs
            return
        }
        early = null
        if (isNew) passing += now
        if (now > 0) oweAtMost(now)
        if (hasStayed) know(now)
    }

    private fun know(step: Int) {
        known[output] = step
        passing.clear()
    }

    private val hasStayed get() = nowMs - sinceMs >= CERTAIN_MS

    override fun set(step: Int): Boolean {
        if (!isCertain) return false
        // This was not meant for a new output, even if that has the same step.
        if (hasMoved()) movesUntilMs = nowMs + CERTAIN_MS
        val isOurs = isCertain && media.step == this.step
        if (isOurs) {
            media.set(step)
            // If the TV has not taken it, the look below shows that. Headphones that have come in this very moment cannot show it.
            know(step)
        }
        see(media.step)
        return isOurs
    }

    private fun hasMoved() = media.isMoving || media.output != output

    override fun quietly(canWait: Boolean, isSoundbar: Boolean, block: () -> Unit): Boolean {
        val step = media.step
        // Only what is certain can be given back.
        val isUnclear = step != 0 && (step != known[output] || hasMoved())
        if (isUnclear && canWait) return false
        // Whoever presses "volume up" in this moment counts from 0, and would be left with a TV that is almost silent.
        if (isUnclear || step == 0) block() else inSilence(step, tooLow = if (isSoundbar) step else minOf(step, A_FEW_PRESSES), block)
        return true
    }

    /** Anything below [tooLow] at the end of the silence is nobody's choice. */
    private fun inSilence(step: Int, tooLow: Int, block: () -> Unit) {
        val before = owed
        owe(OwedSound(steps = owed.steps + (output to step), muted = known.filterValues { it > 0 }))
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
            if (media.step in 1 until tooLow && !hasMoved()) media.set(step)
            giveBack()
        }
    }

    /** Ends the silence on the [output] in use, unless somebody has done so already. */
    private fun giveBack() {
        // The next looks will tell what the new output has to get back.
        if (hasMoved()) return
        val before = owed.on(output)
        if (media.step == 0 && before != null) {
            media.set(before)
            if (media.step == 0) return
        }
        owe(OwedSound(steps = owed.steps - output))
    }

    /** Somebody has ended the silence with [step] before anything could be given back here. They may mute it again right after that. */
    private fun oweAtMost(step: Int) {
        val before = owed.on(output) ?: return
        owe(OwedSound(steps = owed.steps + (output to minOf(before, step))))
    }

    private fun owe(owed: OwedSound) {
        if (owed == this.owed) return
        this.owed = owed
        remember(owed)
    }

    private companion object {
        val NOTHING = OwedSound()

        /** On most TVs, the names of all outputs are up to date again long before that. */
        const val CERTAIN_MS = 250L

        /** Sound that Android has already mixed still has to run out. */
        const val UNTIL_SILENT_MS = 100L

        /** An effect that was just switched on leaves out the first piece that Android mixes. TVs mix pieces of 20 to 50 ms. */
        const val UNTIL_HELD_MS = 80L
        const val A_FEW_PRESSES = 7
    }
}
