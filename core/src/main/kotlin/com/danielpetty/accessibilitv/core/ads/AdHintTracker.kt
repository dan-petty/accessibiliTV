package com.danielpetty.accessibilitv.core.ads

import kotlinx.serialization.Serializable

enum class PlayState { PLAYING, PAUSED, BUFFERING, OTHER }

/** One look at the media session another app publishes. Times are milliseconds on a clock that never jumps. */
data class SessionSnapshot(
    val app: String,
    val state: PlayState,
    /** The app currently allows seeking. Several apps withdraw this for the length of an advertisement. */
    val canSeek: Boolean,
    val speed: Float,
    /** Null when the app gives no duration, as live streams do. */
    val durationMs: Long?,
    /** The app has marked this item as an advertisement itself. */
    val markedAsAd: Boolean,
)

enum class AdBelief { AD, PROGRAMME, UNKNOWN }

enum class AdSign {
    /** The app says so. */
    MARKED,

    /** The app withdrew seeking. */
    SEEK_WITHDRAWN,

    /** The app reports playing at zero speed. */
    ZERO_SPEED,
}

data class AdHint(val belief: AdBelief, val app: String? = null, val sign: AdSign? = null) {
    val isAd: Boolean get() = belief == AdBelief.AD

    companion object {
        val UNKNOWN = AdHint(AdBelief.UNKNOWN)
    }
}

/**
 * What this TV has shown about one app. Apps differ, and the same app differs between TVs, so a rule that has not been
 * seen to work in both states here stays off.
 */
@Serializable
data class AdPattern(
    /** Breaks that looked like advertisements: seeking went away while playing, and came back for the same item. */
    val breaksSeen: Int = 0,
    /** The person's own answer to "does this app have advert breaks like this?". Wins over what was observed. */
    val confirmed: Boolean? = null,
) {
    companion object {
        const val BREAKS_NEEDED = 2
    }
}

/**
 * Guesses from media sessions whether an advertisement is playing.
 *
 * No sign works in every app and some apps give none, so [AdBelief.UNKNOWN] is the normal answer and protection never
 * waits for a hint. A hint may only make things quieter. It ends by itself, so a missed ending cannot leave the sound
 * turned down for good.
 */
class AdHintTracker(patterns: Map<String, AdPattern> = emptyMap(), private val onPattern: (String, AdPattern) -> Unit = { _, _ -> }) {
    private class AppState {
        var seekableDurationMs: Long? = null
        var wasSeekable = false
        var seekGoneSinceMs: Long? = null
        var adSinceMs: Long? = null
        var lastAdSignMs = 0L
        var sign: AdSign? = null
        var gone = false
    }

    private val patterns = patterns.toMutableMap()
    private val states = HashMap<String, AppState>()
    private var current: String? = null

    fun patternOf(app: String): AdPattern = patterns[app] ?: AdPattern()

    /** Records the person's own answer, which switches the learned rule on or off for this app. */
    fun confirm(app: String, hasAdBreaks: Boolean?) = store(app, patternOf(app).copy(confirmed = hasAdBreaks))

    fun forget(app: String) {
        patterns -= app
        states -= app
    }

    fun onSession(snapshot: SessionSnapshot, nowMs: Long): AdHint {
        val state = states.getOrPut(snapshot.app) { AppState() }
        if (snapshot.state == PlayState.PLAYING || current == null) current = snapshot.app
        learn(snapshot, state, nowMs)

        val sign = signOf(snapshot)
        when {
            sign != null -> {
                if (state.adSinceMs == null) state.adSinceMs = nowMs
                state.lastAdSignMs = nowMs
                state.sign = sign
            }
            // A buffering gap between two advertisements must not flip the hint back and forth.
            snapshot.state == PlayState.BUFFERING || snapshot.state == PlayState.OTHER -> Unit
            else -> state.adSinceMs = null
        }
        return hint(nowMs)
    }

    /** The app took its session away. Some apps do this between two advertisements, so the hint lingers briefly. */
    fun onSessionGone(app: String, nowMs: Long): AdHint {
        states[app]?.let {
            it.seekGoneSinceMs = null
            if (it.adSinceMs != null) it.lastAdSignMs = nowMs
            it.gone = true
        }
        return hint(nowMs)
    }

    /** The current best guess. Call it from time to time, because hints run out. */
    fun hint(nowMs: Long): AdHint {
        val app = current ?: return AdHint.UNKNOWN
        val state = states[app] ?: return AdHint.UNKNOWN
        val since = state.adSinceMs
        if (since != null) {
            val tooLong = nowMs - since > LONGEST_BREAK_MS
            val lapsed = state.gone && nowMs - state.lastAdSignMs > LINGER_MS
            if (!tooLong && !lapsed) return AdHint(AdBelief.AD, app, state.sign)
            return AdHint(AdBelief.UNKNOWN, app)
        }
        return AdHint(if (state.wasSeekable && hasRule(app)) AdBelief.PROGRAMME else AdBelief.UNKNOWN, app)
    }

    /** Whether this app withdraws seeking for advertisements, as far as anyone knows. */
    private fun hasRule(app: String) = patternOf(app).run { confirmed ?: (app in SEEK_GOES_AWAY || breaksSeen >= AdPattern.BREAKS_NEEDED) }

    private fun signOf(s: SessionSnapshot): AdSign? = when {
        s.markedAsAd -> AdSign.MARKED
        s.app in GIVES_NO_SIGN -> null
        s.app in SPEED_GOES_TO_ZERO && s.state == PlayState.PLAYING && s.speed == 0f -> AdSign.ZERO_SPEED
        s.canSeek || !hasRule(s.app) -> null
        s.app == PRIME_VIDEO -> AdSign.SEEK_WITHDRAWN.takeIf { s.state != PlayState.OTHER }
        // Live streams cannot be sought either, but they have no duration.
        else -> AdSign.SEEK_WITHDRAWN.takeIf { s.state == PlayState.PLAYING && s.durationMs != null }
    }

    /** Counts breaks in which seeking went away while playing and came back for an item of the same length. */
    private fun learn(s: SessionSnapshot, state: AppState, nowMs: Long) {
        state.gone = false
        if (s.state != PlayState.PLAYING) return
        if (s.canSeek) {
            val goneFor = state.seekGoneSinceMs?.let { nowMs - it }
            val sameItem = s.durationMs != null && s.durationMs == state.seekableDurationMs
            if (goneFor != null && goneFor in PLAUSIBLE_BREAK_MS && sameItem) {
                store(s.app, patternOf(s.app).let { it.copy(breaksSeen = it.breaksSeen + 1) })
            }
            state.seekGoneSinceMs = null
            state.seekableDurationMs = s.durationMs
            state.wasSeekable = true
        } else if (state.wasSeekable && state.seekGoneSinceMs == null) {
            state.seekGoneSinceMs = nowMs
        }
    }

    private fun store(app: String, pattern: AdPattern) {
        patterns[app] = pattern
        onPattern(app, pattern)
    }

    companion object {
        /** Longer than any gap seen between two advertisements of one break. */
        const val LINGER_MS = 5_000L

        /** No hint outlives this, whatever the session says. */
        const val LONGEST_BREAK_MS = 6 * 60_000L

        private val PLAUSIBLE_BREAK_MS = 4_000L..240_000L

        /** Withdraws seeking about a second before an advertisement is heard, while it still says that it is paused. */
        private const val PRIME_VIDEO = "com.amazon.amazonvideo.livingroom"

        /** These withdraw seeking during advertisements, as several people recorded on their TVs in November 2026. */
        private val SEEK_GOES_AWAY = setOf(PRIME_VIDEO, "com.google.android.youtube.tv")

        /** Paramount+ is reported to play advertisements at a speed of zero. */
        private val SPEED_GOES_TO_ZERO = setOf("com.cbs.ott")

        /** These were seen to change nothing in their session during advertisements. */
        private val GIVES_NO_SIGN = setOf("com.netflix.ninja", "com.tubitv", "tv.pluto.android")

        /** False when nobody can tell the advertisements in this app from its programmes. */
        fun mayFindAdsIn(app: String) = app !in GIVES_NO_SIGN
    }
}
