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
    val meterWorks: Boolean,
    /** Level at the effect in dB relative to full scale. Null when the meter does not work or has just been built. */
    val levelDb: Double?,
    /** The volume is so low that quiet sound disappears on its way to the meter. */
    val faint: Boolean = false,
    /** Where the sound goes according to Android, or null when that is not certain. */
    val path: SoundPath? = null,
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
    private var last = Coverage.READY

    fun update(signs: PathSigns, nowMs: Long) = coverage(signs, nowMs).also { last = it }

    private fun coverage(signs: PathSigns, nowMs: Long): Coverage {
        // Effect and meter are replaced now and then. That alone changes nothing.
        val isNew = signs.effectWorks && signs.meterWorks && signs.levelDb == null
        if (isNew) return if (last == Coverage.PROTECTED || last == Coverage.BYPASSED) last else Coverage.READY
        val silent = signs.levelDb != null && signs.levelDb <= NOTHING_DB
        silentSinceMs = if (signs.playing && silent && !signs.faint) silentSinceMs ?: nowMs else null
        val missingFor = silentSinceMs?.let { nowMs - it } ?: 0
        return when {
            !signs.effectWorks -> Coverage.NOT_WORKING
            // The ears of a person count more than what Android says.
            signs.playing && (signs.failedSoundCheck || signs.path == SoundPath.PAST || signs.path == SoundPath.OTHER_MIXER) -> Coverage.BYPASSED
            signs.levelDb == null -> Coverage.LIMITER_ONLY
            !silent -> Coverage.PROTECTED
            missingFor >= MISSING_MS && signs.path != SoundPath.GUARDED -> Coverage.BYPASSED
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
