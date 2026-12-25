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
 * does: a short sound may come from a menu, which the guard hears whatever the film does.
 */
class PathWatch {
    private var updatedMs = 0L
    private var silentSinceMs: Long? = null

    /** Something other than a click was heard. Until then, clicks are as good as silence. */
    private var hasSounded = false
    private var goesPast = false

    /** How much of an app was heard since it was said to go past. Long silences wear that down. */
    private var proofMs = 0L

    /** How long nothing may be heard. This grows with every silence that turns out to be just silence. */
    private var patienceMs = MISSING_MS
    private var last = Coverage.READY

    /** Another app plays now, or this one gets a new chance. */
    fun startOver() {
        newSound()
        goesPast = false
        last = Coverage.READY
    }

    /** Something has started to play. It may take another way than what was heard before. */
    fun newSound() {
        hasSounded = false
        patienceMs = MISSING_MS
    }

    fun update(signs: PathSigns, nowMs: Long): Coverage {
        // Effect and meter are replaced now and then. That alone changes nothing.
        val isNew = signs.effectWorks && signs.meterWorks && signs.levelDb == null
        val nothing = signs.levelDb != null && signs.levelDb <= NOTHING_DB
        val sounds = signs.playing && signs.levelDb != null && !nothing && !signs.onlyClicks
        if (sounds) hasSounded = true
        val silent = nothing || signs.onlyClicks && !hasSounded
        if (!isNew) silentSinceMs = if (signs.playing && silent && !signs.faint) silentSinceMs ?: nowMs else null
        if (signs.playing && signs.effectWorks) goesPast = when {
            // The ears of a person count more than what Android says.
            signs.failedSoundCheck || signs.path == SoundPath.PAST || signs.path == SoundPath.OTHER_MIXER -> true.also { proofMs = 0 }
            signs.path == SoundPath.GUARDED -> false
            goesPast -> !isProven(sounds, nowMs - updatedMs)
            else -> silentSinceMs.let { it != null && nowMs - it >= patienceMs }.also { proofMs = 0 }
        }
        updatedMs = nowMs
        return when {
            !signs.effectWorks -> Coverage.NOT_WORKING
            signs.playing && goesPast -> Coverage.BYPASSED
            isNew -> if (last == Coverage.PROTECTED) last else Coverage.READY
            signs.levelDb == null -> Coverage.LIMITER_ONLY
            silent -> Coverage.READY
            else -> Coverage.PROTECTED
        }.also { last = it }
    }

    /** Whether enough of an app was heard by now. Sounds with pauses between them count together, as in a game. */
    private fun isProven(sounds: Boolean, elapsedMs: Long): Boolean {
        proofMs = if (sounds) proofMs + elapsedMs else maxOf(0, proofMs - elapsedMs / RARE)
        if (proofMs < PROOF_MS) return false
        patienceMs = minOf(patienceMs * 2, MOST_PATIENCE_MS)
        return true
    }

    companion object {
        /** Android's meter shows this when not a single sample differs from zero. */
        const val NOTHING_DB = -95.0

        /** Films do go silent, but rarely to exact zero for this long. */
        const val MISSING_MS = 4_000L
        const val MOST_PATIENCE_MS = 32_000L

        /** This much sound shows that an app comes through after all. */
        const val PROOF_MS = 2_000L

        /** Sounds with silences between them that are this many times as long prove nothing. */
        private const val RARE = 20
    }
}
