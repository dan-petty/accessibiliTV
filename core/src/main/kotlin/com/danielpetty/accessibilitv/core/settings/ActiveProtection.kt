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
    /** How much of [softenDb] also applies to the programme around an advertisement, in dB. */
    val softenVoicesDb: Double = softenDb,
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
    val ads = adsIn(situation.app)
    val adAction = if (situation.isAd) ads.action else AdAction.LEAVE
    fun adjusted(onlyAds: Boolean) = adjustments.filter { it.app == situation.app && it.onlyAds == onlyAds }.sumOf { it.db }
    var soften = rule?.softenDb ?: 0.0
    if (quietHours.covers(situation.minuteOfDay)) soften += quietHours.softenDb
    val softenVoices = soften
    if (adAction != AdAction.LEAVE) soften += ads.softenDb + adjusted(onlyAds = true)
    return ActiveProtection(
        enabled = protection.enabled,
        strength = rule?.strength ?: protection.strength,
        extraCareDb = (protection.extraCareDb + adjusted(onlyAds = false)).within(0.0, Protection.MAX_EXTRA_CARE_DB),
        softenDb = soften.within(0.0, MAX_REDUCTION_DB),
        softenVoicesDb = softenVoices.within(0.0, MAX_REDUCTION_DB),
        // Without subtitles, nobody tells the guard when somebody speaks.
        liftDb = if (subtitles.enabled) protection.liftQuietSpeechDb else 0.0,
        mute = adAction == AdAction.MUTE,
        lowerUnprotectedDb = protection.lowerUnprotectedDb,
    )
}

/**
 * Every kind of situation in which [proposed] would let more sound through than these settings do. Empty means the
 * change is safe to make without asking.
 *
 * It compares outcomes and not individual fields, so a rule that weakens protection by an indirect route, such as an
 * app rule that undercuts the general one, is found as well.
 */
fun Settings.weakerIn(proposed: Settings): List<Situation> =
    situationsWith(proposed).filterNot { proposed.protectionIn(it).protectsAtLeastAsMuchAs(protectionIn(it)) }

/** True when nothing is different under [other], because it only has a rule for an app that is like the general one. */
fun Settings.meansTheSameAs(other: Settings): Boolean =
    copy(apps = other.apps) == other && situationsWith(other).all { protectionIn(it) == other.protectionIn(it) }

/**
 * The same without what is new in the rules for single apps since [before] and makes no difference. It would only keep an app out
 * of what somebody chooses for every app later.
 */
fun Settings.withoutIdleRules(before: Settings): Settings {
    var settings = this
    for (app in apps.keys) {
        val old = before.apps[app] ?: AppRule()
        fun leaveOut(part: AppRule.() -> AppRule) {
            val without = settings.copy(apps = settings.apps + (app to settings.apps.getValue(app).part()))
            if (settings.meansTheSameAs(without)) settings = without
        }
        leaveOut { copy(strength = old.strength) }
        leaveOut { copy(adAction = old.adAction) }
        leaveOut { copy(adSoftenDb = old.adSoftenDb) }
    }
    return settings.copy(apps = settings.apps.filter { (app, rule) -> app in before.apps || rule != AppRule() })
}

/**
 * Every kind of situation that can make a difference between these settings and [others]. They only change with the time of
 * day at the edges of quiet hours, so looking once in each stretch between those edges covers the whole day.
 */
private fun Settings.situationsWith(others: Settings): List<Situation> {
    val everyApp = (apps.keys + others.apps.keys + (adjustments + others.adjustments).map { it.app }) + null
    val everyStretch = setOf(quietHours.startMinute, quietHours.endMinute, others.quietHours.startMinute, others.quietHours.endMinute)
    return everyApp.flatMap { app ->
        everyStretch.flatMap { minute ->
            listOf(false, true).map { isAd -> Situation(app, minute, isAd) }
        }
    }
}

/**
 * True when moving to [proposed] could let more sound through, now or later. While the protection or the subtitles are
 * switched off, a weaker setting makes no difference yet, but it would once they are on again.
 */
fun Settings.isWeakenedBy(proposed: Settings): Boolean =
    weakerIn(proposed).isNotEmpty() || switchedOn().weakerIn(proposed.switchedOn()).isNotEmpty() || (learning.enabled && !proposed.learning.enabled)

private fun Settings.switchedOn() = copy(protection = protection.copy(enabled = true), subtitles = subtitles.copy(enabled = true))

/** Holds these things down further, on top of what has been adjusted before, and never beyond [Adjustment.MAX_DB]. */
fun Settings.adjusted(further: List<Adjustment>): Settings {
    val all = adjustments.associateBy { it.app to it.onlyAds }.toMutableMap()
    for (adjustment in further) {
        val key = adjustment.app to adjustment.onlyAds
        val before = all[key]?.db ?: 0.0
        if (adjustment.db > 0 && before < Adjustment.MAX_DB) all[key] = adjustment.copy(db = before + adjustment.db)
    }
    return copy(adjustments = all.values.toList()).sane()
}
