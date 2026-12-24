package com.danielpetty.accessibilitv.core.guard

import kotlinx.serialization.Serializable

/** The volume was turned down from one step to another. */
@Serializable
data class LoweredVolume(val from: Int, val to: Int)

/**
 * Lowers the TV's volume for a while and brings it back, without ever ending up louder than the person chose.
 *
 * This is for sound that the effect cannot reach. Android does not say who changed the volume, so every change that
 * this class did not make itself counts as the person's own and ends the arrangement: their choice stands.
 */
class VolumeKeeper(
    /** What is left over from an earlier run that ended before it could bring the volume back. */
    leftOver: LoweredVolume? = null,
) {
    private var chosen = leftOver?.from ?: 0
    private var ours: Int? = leftOver?.to
    private var lastStepMs = 0L

    /** True while the volume is lower than the person chose because of this class. */
    val isLowered: Boolean get() = ours != null
    val lowered: LoweredVolume? get() = ours?.let { LoweredVolume(chosen, it) }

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

    /** Ends the arrangement for good. Returns the step the person chose, if the volume has to go back to it. */
    fun giveBack(current: Int): Int? = chosen.takeIf { ours == current }.also { ours = null }

    /** The TV did not take the change. */
    fun forget() {
        ours = null
    }

    private companion object {
        const val STEP_MS = 400L
    }
}
