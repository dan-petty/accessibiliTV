package com.danielpetty.accessibilitv.core.settings

/** What is going on when the guard decides how firm to be. */
data class Situation(
    /** Package name of the app in front, or null when it is unknown. */
    val app: String? = null,
    val minuteOfDay: Int = 12 * 60,
    val isAd: Boolean = false,
)

/**
 * The protection that applies in one [Situation], after the general settings, the app's own rule, quiet hours and the
 * handling of advertisements have been put together.
 */
data class ActiveProtection(
    val enabled: Boolean,
    val strength: Strength,
    /** How far the loudness limit sits below the usual one for [strength], in dB. */
    val extraCareDb: Double,
    /** How far everything is turned down, in dB. */
    val softenDb: Double,
    /** How far quiet speech may be lifted, in dB. */
    val liftDb: Double,
    val mute: Boolean,
    /** How far the TV's own volume goes down while an app cannot be protected, in dB. */
    val lowerUnprotectedDb: Double = 0.0,
) {
    /** True when nothing would sound louder under this than under [other]. */
    fun protectsAtLeastAsMuchAs(other: ActiveProtection): Boolean = when {
        !other.enabled -> true
        !enabled -> false
        lowerUnprotectedDb < other.lowerUnprotectedDb - ROUNDING_DB -> false
        mute -> true
        other.mute -> false
        else -> strength >= other.strength &&
            extraCareDb >= other.extraCareDb - ROUNDING_DB &&
            softenDb >= other.softenDb - ROUNDING_DB &&
            liftDb <= other.liftDb + ROUNDING_DB
    }

    private companion object {
        const val ROUNDING_DB = 1e-9
    }
}

/** The one place that says what applies when. The guard acts on it, and [weakerIn] checks proposed changes with it. */
fun Settings.protectionIn(situation: Situation): ActiveProtection {
    val rule = situation.app?.let { apps[it] }
    val adAction = if (situation.isAd) rule?.adAction ?: ads.action else AdAction.LEAVE
    var soften = rule?.softenDb ?: 0.0
    if (quietHours.covers(situation.minuteOfDay)) soften += quietHours.softenDb
    if (adAction != AdAction.LEAVE) soften += rule?.adSoftenDb ?: ads.softenDb
    return ActiveProtection(
        enabled = protection.enabled,
        strength = rule?.strength ?: protection.strength,
        extraCareDb = protection.extraCareDb,
        softenDb = soften.within(0.0, MAX_REDUCTION_DB),
        liftDb = protection.liftQuietSpeechDb,
        mute = adAction == AdAction.MUTE,
        lowerUnprotectedDb = protection.lowerUnprotectedDb,
    )
}

/**
 * Every kind of situation in which [proposed] would let more sound through than these settings do. Empty means the
 * change is safe to make without asking.
 *
 * It compares outcomes and not individual fields, so a rule that weakens protection by an indirect route, such as an
 * app rule that undercuts the general one, is found as well. The settings only change with the time of day at the edges
 * of quiet hours, so looking once in each stretch between those edges covers the whole day.
 */
fun Settings.weakerIn(proposed: Settings): List<Situation> {
    val everyApp = apps.keys + proposed.apps.keys + null
    val everyStretch = setOf(
        quietHours.startMinute, quietHours.endMinute, proposed.quietHours.startMinute, proposed.quietHours.endMinute,
    )
    return everyApp.flatMap { app ->
        everyStretch.flatMap { minute ->
            listOf(false, true).map { isAd -> Situation(app, minute, isAd) }
        }
    }.filterNot { proposed.protectionIn(it).protectsAtLeastAsMuchAs(protectionIn(it)) }
}

/** True when moving to [proposed] could let more sound through, now or later. */
fun Settings.isWeakenedBy(proposed: Settings): Boolean =
    weakerIn(proposed).isNotEmpty() || (learning.enabled && !proposed.learning.enabled)
