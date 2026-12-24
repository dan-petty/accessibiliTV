package com.danielpetty.accessibilitv.core.guard

import kotlinx.serialization.Serializable

/** Whether the sound that plays now goes through the guard. */
@Serializable
enum class Coverage {
    /** Sound passes through the effect, and the meter confirms it. */
    PROTECTED,

    /** The effect is in place, but there is nothing to hear, so it cannot be confirmed. */
    READY,

    /** The effect is in place, but the meter does not work. Sudden sound is held down, loud programmes are not levelled. */
    LIMITER_ONLY,

    /** The app sends its sound past the effect. Nothing here can hold it down. */
    BYPASSED,

    /** The effect itself is missing, for example because another equalizer app took it over. */
    NOT_WORKING,
}

/** What can be observed about the path that sound takes. */
data class PathSigns(
    /** The effect exists, is switched on, listens to this app and accepted the last change. */
    val effectWorks: Boolean,
    /** Some app plays media right now. */
    val playing: Boolean,
    /** Level at the effect in dB relative to full scale, or null when the meter gives no fresh reading. */
    val levelDb: Double?,
    /** The volume is so low that quiet sound disappears on its way to the meter. */
    val faint: Boolean = false,
    /** A player says that its sound goes straight to the hardware together with the picture. */
    val tunnelled: Boolean = false,
    /** The result of the sound check for this app on this output: true when the person still heard sound that was switched off. */
    val failedSoundCheck: Boolean = false,
)

/**
 * Finds out whether the guard has the sound in its hands.
 *
 * Some apps hand Dolby sound or sound that is tied to the picture straight to the hardware. No app can hold that down,
 * so the honest thing is to notice it and say so.
 */
class PathWatch {
    private var silentSinceMs: Long? = null

    fun update(signs: PathSigns, nowMs: Long): Coverage {
        val silent = signs.levelDb != null && signs.levelDb <= NOTHING_DB
        silentSinceMs = if (signs.playing && silent && !signs.faint) silentSinceMs ?: nowMs else null
        val missingFor = silentSinceMs?.let { nowMs - it } ?: 0
        return when {
            !signs.effectWorks -> Coverage.NOT_WORKING
            signs.playing && (signs.tunnelled || signs.failedSoundCheck) -> Coverage.BYPASSED
            signs.levelDb == null -> Coverage.LIMITER_ONLY
            !silent -> Coverage.PROTECTED
            missingFor >= MISSING_MS -> Coverage.BYPASSED
            else -> Coverage.READY
        }
    }

    companion object {
        /** Android's meter shows this when not a single sample differs from zero. */
        const val NOTHING_DB = -95.0

        /** Films do go silent, but rarely to exact zero for this long. */
        const val MISSING_MS = 4_000L
    }
}
