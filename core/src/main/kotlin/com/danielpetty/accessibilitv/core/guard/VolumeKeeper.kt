package com.danielpetty.accessibilitv.core.guard

import kotlinx.serialization.Serializable
import kotlin.math.min

/**
 * The volume was turned down from one step to another. [forNobody] says that this was not for the sake of an app: the guard
 * was gone, or was checking the output.
 */
@Serializable
data class LoweredVolume(val from: Int, val to: Int, val forNobody: Boolean = false)

/**
 * At [step], the volume is higher than it has to be, because somebody has made up with it for something that was turned down
 * at the time. So everything is turned down by [db] now, which is below 0, see [GuardController.heldDb]. Or only the app that
 * played then still is, see [Leveller.missingDb]. In that case, this also says with which [gain] it was as loud as they wanted.
 */
@Serializable
data class HeldVolume(val step: Int, val db: Double, val gain: Double? = null) {
    /** What is left of that at the step [now], which is not 0. Whoever has turned the TV down while the guard was gone has taken care of that much. */
    fun at(now: Int, dbOf: (Int) -> Double): Double {
        val lowerDb = dbOf(step) - dbOf(now)
        // Android may not know how loud a step is.
        return if (lowerDb > 0) min(0.0, db + lowerDb) else db
    }
}

/**
 * The highest step up to [from] that is no louder than [goalDb], or the lowest one that can be heard at all. Silence would look
 * like a fault. For the lowest steps of some outputs, Android knows no level, and lets nothing through.
 */
internal fun stepDownTo(goalDb: Double, from: Int, dbOf: (Int) -> Double): Int {
    val heard = (from downTo 1).takeWhile { dbOf(it) > Double.NEGATIVE_INFINITY }
    return heard.firstOrNull { dbOf(it) <= goalDb } ?: heard.lastOrNull() ?: from
}

/**
 * Lowers the TV's volume for a while and brings it back, without ever ending up louder than the person chose.
 *
 * This is for sound that the effect cannot reach. Android does not say who changed the volume, so every change that
 * this class did not make itself counts as the person's own and ends the arrangement: their choice stands.
 *
 * Step 0 is no such change, because Android also shows it while the TV is muted, and then the step from before comes back.
 * Only when that is step 1, it may just as well have been the volume key. So where people often mute the TV, as they do with
 * the advertisements of a channel, it should not go that far down.
 */
class VolumeKeeper(
    /** What is left over from an earlier run that ended before it could bring the volume back. */
    leftOver: LoweredVolume? = null,
) {
    private var chosen = leftOver?.from ?: 0
    private var ours: Int? = leftOver?.to
    private var forNobody = leftOver?.forNobody ?: false

    /** True while the volume is lower than the person chose because of this class. */
    val isLowered: Boolean get() = ours != null
    val lowered: LoweredVolume? get() = ours?.let { LoweredVolume(chosen, it, forNobody) }

    /**
     * Lowers the volume by about [byDb], for an app that needs it, but not below the step [lowest]. If this class has turned it
     * down further than that before, it comes back up. [dbOf] gives the level of each volume step. Returns the step to set, or
     * null when nothing has to change.
     */
    fun lower(current: Int, byDb: Double, dbOf: (Int) -> Double, lowest: Int = 1): Int? {
        if (ours == null) chosen = current
        forNobody = false
        // Whoever has chosen a lower one than that gets it.
        val least = minOf(lowest, chosen)
        val step = maxOf(least, stepDownTo(dbOf(chosen) - byDb, chosen, dbOf))
        if (step >= current && (current != ours || current >= least)) return null
        ours = step.takeIf { it < chosen }
        return step
    }

    /** The volume is now [current]. Returns true when the person changed it. */
    fun changedByPerson(current: Int): Boolean {
        val expected = ours ?: return false
        if (current == expected || current == 0 && expected > 1) return false
        ours = null
        return true
    }

    /** The step that the person chose, if the volume can go back to it from the one that it has now. A muted TV has to wait. */
    fun goBackTo(current: Int): Int? = chosen.takeIf { ours == current }

    /** Ends the arrangement, because the volume is back or the TV did not take the change. */
    fun forget() {
        ours = null
    }
}
