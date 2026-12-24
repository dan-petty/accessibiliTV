package com.danielpetty.accessibilitv.core.guard

import kotlinx.serialization.Serializable
import kotlin.math.roundToInt

/** One loud moment, as the person sees it in a list. It holds no sound and nothing that was said. */
@Serializable
data class LoudMoment(
    /** When it began, in milliseconds since 1970. */
    val at: Long,
    /** Package name of the app that was playing, or null when it was unknown. */
    val app: String? = null,
    val isAd: Boolean = false,
    /** The loudest half second ahead of the guard, in dB relative to normal speech. */
    val loudDb: Double,
    /** About what the guard left of it, on the same scale. */
    val leftDb: Double,
    val durationMs: Long,
    /** What it was, in a word or two, if a computer in the home has listened. */
    val what: String? = null,
) {
    /** For the screen and for the assistant, for example "17 dB louder than speech, about 4 dB left, siren". */
    fun inWords(): String {
        val left = if (leftDb < 1) "held down to the level of speech" else "about ${leftDb.roundToInt()} dB left"
        return listOfNotNull("${loudDb.roundToInt()} dB louder than speech", left.takeIf { loudDb - leftDb >= 1 }, what).joinToString()
    }
}

/** The latest loud moments, oldest first. */
@Serializable
data class LoudLog(val moments: List<LoudMoment> = emptyList()) {
    fun plus(moment: LoudMoment, keepDays: Int): LoudLog =
        LoudLog((moments + moment).filter { moment.at - it.at <= keepDays * MS_PER_DAY }.takeLast(MOST))

    /** A computer in the home has listened to the moment that began then. */
    fun named(at: Long, what: String) = LoudLog(moments.map { if (it.at == at) it.copy(what = what) else it })

    private companion object {
        const val MOST = 300
        const val MS_PER_DAY = 86_400_000L
    }
}
