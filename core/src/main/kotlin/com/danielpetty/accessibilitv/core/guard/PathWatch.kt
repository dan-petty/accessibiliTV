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
    /** The volume is so low that quiet sound may disappear on its way to the meter. */
    val faint: Boolean = false,
    /** The TV is muted, so nothing can arrive. */
    val muted: Boolean = false,
    /** Where the sound goes according to Android, or null when that is not certain. */
    val path: SoundPath? = null,
    /** The result of the sound check for this app on this output: true when the person still heard sound that was switched off. */
    val failedSoundCheck: Boolean = false,
    /** All that the meter hears is short, like the clicks of a menu. */
    val onlyClicks: Boolean = false,
    /** Something else can be heard as well, such as a voice that reads out the screen. It may be all that the meter hears. */
    val others: Boolean = false,
    /** The TV itself shows a channel or an HDMI input. */
    val isInput: Boolean = false,
)

/**
 * Finds out whether the guard has the sound in its hands.
 *
 * Some apps hand Dolby sound or sound that is tied to the picture straight to the hardware. No app can hold that down,
 * so the honest thing is to notice it and say so. Once an app has done that, it takes proof to believe that it no longer
 * does: a short sound may come from a menu or from the controls of the app, which the guard hears whatever the film does.
 */
class PathWatch {
    private var updatedMs = 0L
    private var silentSinceMs: Long? = null

    /** Since when the sound goes on that can be heard now. */
    private var soundSinceMs: Long? = null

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
        val sounds = signs.playing && signs.levelDb != null && !nothing && !signs.onlyClicks && !signs.others
        if (sounds) hasSounded = true
        soundSinceMs = if (sounds) soundSinceMs ?: nowMs else null
        val silent = nothing || signs.onlyClicks && !hasSounded
        // Quiet scenes look like silence when the volume is low. But then the meter still shows that there is something.
        val missing = signs.levelDb == ZERO_DB || signs.onlyClicks && !hasSounded && !signs.faint
        if (!isNew) silentSinceMs = if (signs.playing && missing && !signs.muted) silentSinceMs ?: nowMs else null
        if (signs.playing && signs.effectWorks) goesPast = when {
            // The ears of a person count more than what Android says.
            signs.failedSoundCheck || signs.path == SoundPath.PAST || signs.path == SoundPath.OTHER_MIXER -> true.also { proofMs = 0 }
            // So the silence until now was just silence, and only what comes after this answer counts.
            signs.path == SoundPath.GUARDED -> false.also { if (silentSinceMs != null) silentSinceMs = nowMs }
            goesPast -> !isProven(soundSinceMs.let { it != null && nowMs - it >= SHORT_MS }, nowMs - updatedMs, signs.isInput)
            else -> silentSinceMs.let { it != null && nowMs - it >= if (signs.faint) MOST_PATIENCE_MS else patienceMs }.also { proofMs = 0 }
        }
        updatedMs = nowMs
        return when {
            !signs.effectWorks -> Coverage.NOT_WORKING
            signs.playing && goesPast -> Coverage.BYPASSED
            isNew -> if (last == Coverage.PROTECTED) last else Coverage.READY
            signs.levelDb == null -> Coverage.LIMITER_ONLY
            silent || signs.others && last != Coverage.PROTECTED -> Coverage.READY
            else -> Coverage.PROTECTED
        }.also { last = it }
    }

    /**
     * Whether enough of an app was heard by now. Only sound that [lasts] counts. With pauses in it, as in a game, it adds up.
     * An input has to be heard for longer, and most of the time.
     */
    private fun isProven(lasts: Boolean, elapsedMs: Long, isInput: Boolean): Boolean {
        proofMs = if (lasts) proofMs + elapsedMs else maxOf(0, proofMs - if (isInput) elapsedMs else elapsedMs / RARE)
        if (proofMs < if (isInput) INPUT_PROOF_MS else PROOF_MS) return false
        patienceMs = minOf(patienceMs * 2, MOST_PATIENCE_MS)
        return true
    }

    companion object {
        /** Android's meter shows exactly this when not a single sample differs from zero. Faint sound is any other number, also below this. */
        const val ZERO_DB = -96.0

        /** What the meter shows up to here is as good as silence. */
        const val NOTHING_DB = -95.0

        /** Films do go silent, but rarely to exact zero for this long. */
        const val MISSING_MS = 4_000L
        const val MOST_PATIENCE_MS = 32_000L

        /**
         * Only what a sound lasts beyond this speaks for an app. The controls of many apps beep or chime for a moment, also
         * while the film goes past, and the meter goes on hearing that for another half second.
         */
        const val SHORT_MS = 800L

        /** This much of such sound shows that an app comes through after all. */
        const val PROOF_MS = 2_000L

        /**
         * The same for an input. As long as someone holds an arrow key in its list of channels, one click follows another, and
         * to the meter that is a single long sound.
         */
        const val INPUT_PROOF_MS = 15_000L

        /** Sounds with silences between them that are this many times as long prove nothing. */
        private const val RARE = 20
    }
}
