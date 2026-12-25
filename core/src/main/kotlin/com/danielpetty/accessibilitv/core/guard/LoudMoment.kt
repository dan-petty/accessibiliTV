package com.danielpetty.accessibilitv.core.guard

import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.roundToInt

/** One loud moment, as the person sees it in a list. It holds no sound and nothing that was said. */
@Serializable
data class LoudMoment(
    /** When it began, in milliseconds since 1970. */
    val at: Long,
    /** Package name of the app that was playing, or null when it was unknown. */
    val app: String? = null,
    val isAd: Boolean = false,
    /** The loudest half second ahead of the guard, in dB relative to speech. If a programme has quiet voices, those count. */
    val loudDb: Double,
    /** About what the guard left of it, on the same scale. */
    val leftDb: Double,
    val durationMs: Long,
    /** What it was, in a word or two, if a computer in the home has listened. */
    val what: String? = null,
    /** Somebody turned the TV down during it or right after it. Nothing tells more clearly that it was too loud. */
    val turnedDown: Boolean = false,
    /** The guard knew the sound from earlier and turned it down before it was loud. */
    val expected: Boolean = false,
) {
    /** The guard reports a moment again when there is more to say about it. Its clocks may differ a little by then. */
    fun isSameAs(other: LoudMoment) = abs(at - other.at) < SAME_MS

    /** False when the protection was switched off. */
    val wasHeldDown: Boolean get() = loudDb - leftDb >= 1

    /** For the screen and for the assistant, for example "17 dB louder than speech, about 4 dB left, siren". */
    fun inWords(): String {
        val left = when {
            !wasHeldDown -> "not held down"
            leftDb < 1 -> "held down to the level of speech"
            else -> "about ${leftDb.roundToInt()} dB left"
        }
        val ahead = "turned down ahead of time".takeIf { expected }
        return listOfNotNull("${loudDb.roundToInt()} dB louder than speech", left, ahead, what, REACTION.takeIf { turnedDown }).joinToString()
    }
}

/** The latest loud moments, oldest first. No two began at the same time. */
@Serializable
data class LoudLog(
    val moments: List<LoudMoment> = emptyList(),
    /** The assistant has looked at everything up to then, in milliseconds since 1970. */
    val reviewedAt: Long = 0,
) {
    /** Adds a moment, or puts a new report about one in the place of the old one. Its time stays, because others know it by that. */
    fun plus(moment: LoudMoment, keepDays: Int): LoudLog {
        val before = moments.firstOrNull(moment::isSameAs)
        val latest = if (before == null) moment else moment.copy(at = before.at, what = moment.what ?: before.what)
        return copy(moments = (moments.filter { it != before && moment.at - it.at <= keepDays * MS_PER_DAY } + latest).takeLast(MOST))
    }

    /** A computer in the home has listened to the moment that began then. */
    fun named(at: Long, what: String) = copy(moments = moments.map { if (it.at == at) it.copy(what = what) else it })
}

private const val REACTION = "then somebody turned the TV down"
private const val SAME_MS = 500L
private const val MOST = 300
private const val MS_PER_DAY = 86_400_000L
