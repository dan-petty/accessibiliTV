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
    /** All that the meter hears is short, like the clicks of a menu. */
    val onlyClicks: Boolean = false,
)

/**
 * Finds out whether the guard has the sound in its hands.
 *
 * Some apps hand Dolby sound or sound that is tied to the picture straight to the hardware. No app can hold that down,
 * so the honest thing is to notice it and say so. Once an app has done that, it takes proof to believe that it no longer
 * does: a short sound may be a click in a menu, which the guard hears whatever the film does.
 */
class PathWatch {
    private var silentSinceMs: Long? = null
    private var soundSinceMs: Long? = null
    private var goesPast = false
    private var last = Coverage.READY

    /** Another app plays now, or this one gets a new chance. */
    fun startOver() {
        goesPast = false
        last = Coverage.READY
    }

    fun update(signs: PathSigns, nowMs: Long): Coverage {
        // Effect and meter are replaced now and then. That alone changes nothing.
        val isNew = signs.effectWorks && signs.meterWorks && signs.levelDb == null
        val silent = signs.levelDb != null && signs.levelDb <= NOTHING_DB
        if (!isNew) {
            silentSinceMs = if (signs.playing && silent && !signs.faint) silentSinceMs ?: nowMs else null
            soundSinceMs = if (signs.playing && signs.levelDb != null && !silent && !signs.onlyClicks) soundSinceMs ?: nowMs else null
        }
        fun lasts(sinceMs: Long?, ms: Long) = sinceMs != null && nowMs - sinceMs >= ms
        if (signs.playing && signs.effectWorks) goesPast = when {
            // The ears of a person count more than what Android says.
            signs.failedSoundCheck || signs.path == SoundPath.PAST || signs.path == SoundPath.OTHER_MIXER -> true
            signs.path == SoundPath.GUARDED || lasts(soundSinceMs, PROOF_MS) -> false
            else -> goesPast || lasts(silentSinceMs, MISSING_MS)
        }
        return when {
            !signs.effectWorks -> Coverage.NOT_WORKING
            signs.playing && goesPast -> Coverage.BYPASSED
            isNew -> if (last == Coverage.PROTECTED) last else Coverage.READY
            signs.levelDb == null -> Coverage.LIMITER_ONLY
            silent -> Coverage.READY
            else -> Coverage.PROTECTED
        }.also { last = it }
    }

    companion object {
        /** Android's meter shows this when not a single sample differs from zero. */
        const val NOTHING_DB = -95.0

        /** Films do go silent, but rarely to exact zero for this long. */
        const val MISSING_MS = 4_000L

        /** Sound has to go on for this long to show that an app comes through again. */
        const val PROOF_MS = 2_000L
    }
}
