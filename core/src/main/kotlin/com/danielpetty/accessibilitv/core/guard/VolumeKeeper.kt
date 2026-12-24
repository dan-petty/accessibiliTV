package com.danielpetty.accessibilitv.core.guard

/**
 * Lowers the TV's volume for a while and brings it back, without ever ending up louder than the person chose.
 *
 * This is for sound that the effect cannot reach. Android does not say who changed the volume, so every change that
 * this class did not make itself counts as the person's own and ends the arrangement: their choice stands.
 */
class VolumeKeeper {
    private var chosen = 0
    private var ours: Int? = null
    private var lastStepMs = 0L

    /** True while the volume is lower than the person chose because of this class. */
    val isLowered: Boolean get() = ours != null

    /**
     * Lowers the volume by about [byDb]. [dbOf] gives the level of each volume step.
     * Returns the step to set, or null when nothing has to change.
     */
    fun lower(current: Int, byDb: Double, dbOf: (Int) -> Double): Int? {
        if (ours == null) chosen = current
        val goal = dbOf(chosen) - byDb
        // Never all the way to zero, which would look like a fault.
        val step = (chosen downTo 1).firstOrNull { dbOf(it) <= goal } ?: minOf(chosen, 1)
        if (step >= current) return null
        ours = step
        return step
    }

    /** The volume is now [current]. Returns true when the person changed it. */
    fun changedByPerson(current: Int): Boolean {
        val expected = ours ?: return false
        if (current == expected) return false
        ours = null
        return true
    }

    /** Brings the volume back one step at a time. Returns the step to set now, or null when there is nothing to do yet. */
    fun raise(current: Int, nowMs: Long): Int? {
        val expected = ours ?: return null
        if (current != expected) {
            ours = null
            return null
        }
        if (expected >= chosen) {
            ours = null
            return null
        }
        if (nowMs - lastStepMs < STEP_MS) return null
        lastStepMs = nowMs
        val next = expected + 1
        ours = next.takeIf { it < chosen }
        return next
    }

    private companion object {
        const val STEP_MS = 400L
    }
}

/** Where the TV applies its volume. Limits have to follow the volume when it comes before the effect. */
enum class VolumePlace {
    BEFORE_EFFECT,

    /** In the amplifier, a soundbar or a receiver. */
    AFTER_EFFECT,

    /** Android cannot change the volume on this output. */
    FIXED,
}

/**
 * Judges a small experiment: a steady tone plays, the volume goes down, and the meter ahead of the effect is read
 * before and after. [expectedDropDb] is what Android says the volume change is worth.
 */
fun judgeVolume(accepted: Boolean, meterDropDb: Double, expectedDropDb: Double): VolumePlace = when {
    !accepted -> VolumePlace.FIXED
    // When in doubt, say BEFORE_EFFECT. Being wrong that way makes sound quieter, being wrong the other way makes it louder.
    meterDropDb < expectedDropDb / 4 && expectedDropDb >= 1 -> VolumePlace.AFTER_EFFECT
    else -> VolumePlace.BEFORE_EFFECT
}
