package com.danielpetty.accessibilitv.core.settings

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Everything a person can choose, in one immutable value.
 *
 * Loudness is always described by what it may not exceed, so that adding rules can only make things quieter. Call
 * [sane] on any value that comes from outside: a file, a person, the hub or a language model.
 */
@Serializable
data class Settings(
    val protection: Protection = Protection(),
    val ads: AdHandling = AdHandling(),
    val quietHours: QuietHours = QuietHours(),
    /** Extra care for single apps, by package name. */
    val apps: Map<String, AppRule> = emptyMap(),
    /** What the assistant holds down further by itself. */
    val adjustments: List<Adjustment> = emptyList(),
    val learning: Learning = Learning(),
    val subtitles: Subtitles = Subtitles(),
    val assistant: Assistant = Assistant(),
    val hub: Hub = Hub(),
) {
    fun sane(): Settings = copy(
        protection = protection.sane(),
        ads = ads.sane(),
        quietHours = quietHours.sane(),
        apps = apps.filterKeys { it.isNotBlank() }.mapValues { it.value.sane() },
        adjustments = adjustments.map { it.sane() }.filter { it.app.isNotBlank() && it.db > 0 }.distinctBy { it.app to it.onlyAds },
        learning = learning.sane(),
        subtitles = subtitles.sane(),
        hub = hub.sane(),
    )
}

/** How firmly loud sounds are held down. Later entries protect more, and the order is relied on. */
@Serializable
enum class Strength { GENTLE, STANDARD, STRONG }

@Serializable
data class Protection(
    val enabled: Boolean = true,
    val strength: Strength = Strength.STANDARD,
    /** Lowers the loudness limit below the one that comes with [strength], in dB. Never raises it. */
    val extraCareDb: Double = 0.0,
    /**
     * Lifts quiet speech by at most this much while subtitles are on, so there is no need to turn the TV up and be caught
     * out later. Nothing else in this app ever makes sound louder, so it is up to the person to ask for it. It has another name
     * in the file, because early test versions wrote 4 dB there under this one without having been asked.
     */
    @SerialName("raiseQuietSpeechDb")
    val liftQuietSpeechDb: Double = 0.0,
    /** Lowers the TV's own volume by about this much while an app sends its sound past the protection. 0 leaves it alone. */
    val lowerUnprotectedDb: Double = 6.0,
) {
    fun sane() = copy(
        extraCareDb = extraCareDb.within(0.0, MAX_EXTRA_CARE_DB),
        liftQuietSpeechDb = liftQuietSpeechDb.within(0.0, MAX_LIFT_DB),
        lowerUnprotectedDb = lowerUnprotectedDb.within(0.0, MAX_REDUCTION_DB),
    )

    companion object {
        const val MAX_EXTRA_CARE_DB = 12.0
        const val MAX_LIFT_DB = 8.0
    }
}

/** What happens to sound that is known to be an advertisement. Later entries protect more. */
@Serializable
enum class AdAction { LEAVE, SOFTEN, MUTE }

@Serializable
data class AdHandling(
    val action: AdAction = AdAction.SOFTEN,
    /** How far advertisements are turned down when [action] is [AdAction.SOFTEN], in dB. */
    val softenDb: Double = 8.0,
) {
    fun sane() = copy(softenDb = softenDb.within(0.0, MAX_REDUCTION_DB))
}

@Serializable
data class QuietHours(
    val enabled: Boolean = false,
    /** Minutes after midnight. The span may cross midnight. Equal start and end means the whole day. */
    val startMinute: Int = 21 * 60,
    val endMinute: Int = 7 * 60,
    /** Turns everything down by this much during quiet hours, in dB. */
    val softenDb: Double = 4.0,
) {
    fun sane() = copy(
        startMinute = startMinute.mod(MINUTES_PER_DAY),
        endMinute = endMinute.mod(MINUTES_PER_DAY),
        softenDb = softenDb.within(0.0, MAX_REDUCTION_DB),
    )

    fun covers(minuteOfDay: Int): Boolean {
        if (!enabled) return false
        val minute = minuteOfDay.mod(MINUTES_PER_DAY)
        return when {
            startMinute == endMinute -> true
            startMinute < endMinute -> minute in startMinute until endMinute
            else -> minute >= startMinute || minute < endMinute
        }
    }
}

/** Extra care for one app. A missing value means the general setting applies. */
@Serializable
data class AppRule(
    val strength: Strength? = null,
    /** Turns this app down by this much, in dB. */
    val softenDb: Double = 0.0,
    val adAction: AdAction? = null,
    val adSoftenDb: Double? = null,
) {
    fun sane() = copy(
        softenDb = softenDb.within(0.0, MAX_REDUCTION_DB),
        adSoftenDb = adSoftenDb?.within(0.0, MAX_REDUCTION_DB),
    )
}

/**
 * Something that the assistant holds down further, without having been asked. It is kept apart from what the person has
 * chosen, so that they can see it and take it back.
 */
@Serializable
data class Adjustment(
    /** Package name. */
    val app: String,
    /** Turns the advertisements of [app] down further. Otherwise it lowers the loudness limit for everything in it. */
    val onlyAds: Boolean,
    val db: Double,
    /** Why, in the words of the assistant. */
    val reason: String = "",
    /** When it was made, in milliseconds since 1970. */
    val at: Long = 0,
) {
    fun sane() = copy(db = db.within(0.0, MAX_DB))

    companion object {
        /** Any more would press on ordinary speech too. */
        const val MAX_DB = 8.0
    }
}

@Serializable
data class Learning(
    /** Remember loud sounds and turn them down before they start the next time. */
    val enabled: Boolean = true,
    val keepDays: Int = 60,
    /** Let the computer in the home listen to loud moments and say what they were. */
    val nameSounds: Boolean = false,
    /** Let the assistant look at the loud moments now and then, and hold down further what keeps getting through. */
    val adjustItself: Boolean = false,
) {
    fun sane() = copy(keepDays = keepDays.coerceIn(1, 365))
}

@Serializable
enum class CaptionPace {
    /** Words appear as they are spoken. */
    LIVE,

    /** Whole phrases appear at once, a moment later, with nothing moving in between. */
    CALM,
}

@Serializable
data class Subtitles(
    val enabled: Boolean = false,
    /** Language of the speech, as a BCP 47 tag. */
    val speechLanguage: String = "en-US",
    /** Show subtitles in this language instead. Null keeps the spoken one. */
    val translateTo: String? = null,
    val pace: CaptionPace = CaptionPace.LIVE,
    /** Let the assistant fix names and misheard words after a line is finished. */
    val polish: Boolean = true,
    /** Say in words what a loud or important sound was, for example "[explosion, softened]". */
    val describeSounds: Boolean = true,
    /** Text size relative to the standard size. */
    val textScale: Double = 1.0,
    val atTop: Boolean = false,
    /** How dark the box behind the text is, from 0 to 1. */
    val backgroundOpacity: Double = 0.75,
) {
    fun sane() = copy(
        speechLanguage = speechLanguage.ifBlank { "en-US" },
        translateTo = translateTo?.ifBlank { null },
        textScale = textScale.within(0.75, 2.0),
        backgroundOpacity = backgroundOpacity.within(0.0, 1.0),
    )
}

@Serializable
enum class AssistantProvider { OFF, CLAUDE, HOME_SERVER }

@Serializable
data class Assistant(
    val provider: AssistantProvider = AssistantProvider.OFF,
    /** Model that turns wishes into settings and judges what a loud sound was. Blank picks the default. */
    val model: String = "",
    /** Model that repairs subtitles, where speed matters most. Blank picks the default. */
    val captionModel: String = "",
) {
    /** The names of models belong to one provider and mean nothing to another. */
    fun from(provider: AssistantProvider) = if (provider == this.provider) this else Assistant(provider)
}

/** The program on the home computer that turns speech into words, and the port where it usually answers. */
@Serializable
enum class SpeechServer(val usualPort: Int) { NEMO_SPEECH(8080), WHISPER_LIVE_KIT(8000) }

/** The optional computer in the home that does heavier listening. Its access tokens are stored apart from the settings. */
@Serializable
data class Hub(
    val host: String = "",
    val speechServer: SpeechServer = SpeechServer.NEMO_SPEECH,
    val speechPort: Int = speechServer.usualPort,
    /** For LocalAI, which says what a loud sound was. */
    val analysisPort: Int = 8081,
    /** For the language model behind [AssistantProvider.HOME_SERVER]. LocalAI can do that as well. */
    val modelPort: Int = 8081,
) {
    val configured: Boolean get() = host.isNotBlank()

    fun sane() = copy(
        host = hostIn(host),
        speechPort = speechPort.coerceIn(PORTS),
        analysisPort = analysisPort.coerceIn(PORTS),
        modelPort = modelPort.coerceIn(PORTS),
    )

    companion object {
        val PORTS = 1..65_535

        /** Somebody may have copied a whole web address. */
        private fun hostIn(text: String): String {
            val place = text.trim().substringAfter("://").substringBefore('/')
            // More than one colon belongs to an IPv6 address.
            return if (place.count { it == ':' } == 1) place.substringBefore(':') else place
        }
    }
}

/** The most any single rule may turn sound down, in dB. Enough to be barely audible, and still a finite number. */
const val MAX_REDUCTION_DB = 30.0

internal const val MINUTES_PER_DAY = 24 * 60

/** Like coerceIn, but a value that is not a number becomes the lower bound. */
internal fun Double.within(low: Double, high: Double): Double = if (isNaN()) low else coerceIn(low, high)
