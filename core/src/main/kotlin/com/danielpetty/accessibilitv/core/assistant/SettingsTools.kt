package com.danielpetty.accessibilitv.core.assistant

import com.danielpetty.accessibilitv.core.settings.AdAction
import com.danielpetty.accessibilitv.core.settings.AppRule
import com.danielpetty.accessibilitv.core.settings.CaptionPace
import com.danielpetty.accessibilitv.core.settings.MAX_REDUCTION_DB
import com.danielpetty.accessibilitv.core.settings.Protection
import com.danielpetty.accessibilitv.core.settings.Settings
import com.danielpetty.accessibilitv.core.settings.Strength
import com.danielpetty.accessibilitv.core.settings.isWeakenedBy
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlin.math.roundToInt

/** An app on this TV, by the name a person would use and the name the system uses. */
data class KnownApp(val label: String, val packageName: String)

/** One change to the settings, with a description written here and not by the model, so that it says what really happens. */
class SettingsChange(val summary: String, private val edit: (Settings) -> Settings) {
    fun applyTo(settings: Settings): Settings = edit(settings).sane()
}

sealed interface ToolOutcome {
    /** Safe to make at once: nothing gets louder in any situation. */
    data class Apply(val change: SettingsChange) : ToolOutcome

    /** Could let more sound through, so the person has to agree first. */
    data class AskFirst(val change: SettingsChange) : ToolOutcome

    data class Reject(val reason: String) : ToolOutcome
}

/**
 * The functions through which a language model may change settings.
 *
 * The model proposes and this class decides. Values are checked against fixed limits, and any change that would weaken
 * protection anywhere is held back until the person agrees, whatever the model says about it. The model has no way to
 * reach the audio, the keys or the server settings.
 */
class SettingsTools(private val apps: List<KnownApp>) {
    val specs: List<ToolSpec> = listOf(
        ToolSpec(
            SET_PROTECTION,
            "Changes how firmly sudden loud sounds are held down in every app. Use null for anything the person did not ask about.",
            strictObject {
                choice("strength", STRENGTHS, "gentle keeps most of the drama, standard suits most people, strong keeps everything close to speech level", optional = true)
                field("extra_care_db", "integer", "Lowers the loudness limit further, 0 to ${Protection.MAX_EXTRA_CARE_DB.toInt()} dB. 3 is noticeable, 6 is a lot.", optional = true)
                field("lift_quiet_speech_db", "integer", "How far quiet speech is raised, 0 to ${Protection.MAX_LIFT_DB.toInt()} dB. 0 turns it off.", optional = true)
            },
        ),
        ToolSpec(
            SET_ADS,
            "Changes what happens to sound recognised as an advertisement, in one app or in all of them.",
            strictObject {
                field("app", "string", "Name of the app as the person said it, or null for all apps", optional = true)
                choice("action", AD_ACTIONS, "leave does nothing special, soften turns advertisements down, mute silences them", optional = true)
                field("soften_db", "integer", "How far to turn advertisements down, 0 to ${MAX_REDUCTION_DB.toInt()} dB. 10 sounds about half as loud.", optional = true)
            },
        ),
        ToolSpec(
            SET_APP,
            "Gives one app its own level of care. Use it for wishes about a single app that are not only about advertisements.",
            strictObject {
                field("app", "string", "Name of the app as the person said it")
                choice("strength", STRENGTHS, "How firmly loud sounds are held down in this app", optional = true)
                field("soften_db", "integer", "Turns everything in this app down, 0 to ${MAX_REDUCTION_DB.toInt()} dB", optional = true)
            },
        ),
        ToolSpec(
            SET_QUIET_HOURS,
            "Turns everything down during part of the day.",
            strictObject {
                field("enabled", "boolean", "Whether quiet hours are in use")
                field("start", "string", "Start time as HH:MM on a 24 hour clock, or null to keep it", optional = true)
                field("end", "string", "End time as HH:MM on a 24 hour clock, or null to keep it", optional = true)
                field("soften_db", "integer", "How far to turn everything down, 0 to ${MAX_REDUCTION_DB.toInt()} dB. 4 is modest.", optional = true)
            },
        ),
        ToolSpec(
            SET_SUBTITLES,
            "Changes the generated subtitles.",
            strictObject {
                field("enabled", "boolean", "Turns subtitles on or off", optional = true)
                field("size_percent", "integer", "Text size, 75 to 200. 100 is the usual size.", optional = true)
                choice("position", listOf("top", "bottom"), "Where on the screen they appear", optional = true)
                choice("pace", listOf("live", "calm"), "live shows words as they are spoken, calm shows whole phrases a moment later with no movement", optional = true)
                field("translate_to", "string", "Language to show subtitles in, as a tag such as es or fr-CA, or the word off for the spoken language", optional = true)
                field("describe_sounds", "boolean", "Whether important sounds are described in words", optional = true)
                field("fix_mistakes", "boolean", "Whether misheard words and names are repaired after each line", optional = true)
            },
        ),
    )

    fun decide(call: ToolCall, current: Settings): ToolOutcome {
        val change = when (val parsed = parse(call, current)) {
            is Parsed.Bad -> return ToolOutcome.Reject(parsed.reason)
            is Parsed.Good -> parsed.change
        }
        val proposed = change.applyTo(current)
        return when {
            proposed == current -> ToolOutcome.Reject("The settings are already like that, so nothing was changed.")
            current.isWeakenedBy(proposed) -> ToolOutcome.AskFirst(change)
            else -> ToolOutcome.Apply(change)
        }
    }

    private sealed interface Parsed {
        class Good(val change: SettingsChange) : Parsed
        class Bad(val reason: String) : Parsed
    }

    private fun parse(call: ToolCall, current: Settings): Parsed = when (call.name) {
        SET_PROTECTION -> protection(call.input)
        SET_ADS -> ads(call.input, current)
        SET_APP -> appCare(call.input)
        SET_QUIET_HOURS -> quietHours(call.input, current)
        SET_SUBTITLES -> subtitles(call.input)
        else -> Parsed.Bad("There is no function called ${call.name}.")
    }

    private fun protection(input: JsonObject): Parsed {
        val strength = input.strength() ?: return badChoice("strength", STRENGTHS)
        val care = input.db("extra_care_db", Protection.MAX_EXTRA_CARE_DB) ?: return badRange("extra_care_db", Protection.MAX_EXTRA_CARE_DB)
        val lift = input.db("lift_quiet_speech_db", Protection.MAX_LIFT_DB) ?: return badRange("lift_quiet_speech_db", Protection.MAX_LIFT_DB)
        return good(
            listOfNotNull(
                strength.value?.let { "Protection: ${it.word}" },
                care.value?.let { "Loudness limit: ${it.asDb()} below the usual one" },
                lift.value?.let { if (it == 0.0) "Quiet speech: left as it is" else "Quiet speech: raised by up to ${it.asDb()}" },
            ),
        ) { s ->
            s.copy(
                protection = s.protection.copy(
                    strength = strength.value ?: s.protection.strength,
                    extraCareDb = care.value ?: s.protection.extraCareDb,
                    liftQuietSpeechDb = lift.value ?: s.protection.liftQuietSpeechDb,
                ),
            )
        }
    }

    private fun ads(input: JsonObject, current: Settings): Parsed {
        val action = input.choiceOf("action", AdAction.entries, AD_ACTIONS) ?: return badChoice("action", AD_ACTIONS)
        val soften = input.db("soften_db", MAX_REDUCTION_DB) ?: return badRange("soften_db", MAX_REDUCTION_DB)
        val name = input.text("app")
        val app = if (name == null) null else find(name) ?: return unknownApp(name)
        val rule = app?.let { current.apps[it.packageName] }
        val newAction = action.value ?: rule?.adAction ?: current.ads.action
        val newSoften = soften.value ?: rule?.adSoftenDb ?: current.ads.softenDb
        if (action.value == null && soften.value == null) return nothingAsked()
        val effect = when (newAction) {
            AdAction.LEAVE -> "left as they are"
            AdAction.SOFTEN -> "turned down by ${newSoften.asDb()}"
            AdAction.MUTE -> "muted"
        }
        return good(listOf("Advertisements in ${app?.label ?: "every app"}: $effect")) { s ->
            if (app == null) {
                s.copy(ads = s.ads.copy(action = action.value ?: s.ads.action, softenDb = soften.value ?: s.ads.softenDb))
            } else {
                s.withRule(app) { it.copy(adAction = action.value ?: it.adAction, adSoftenDb = soften.value ?: it.adSoftenDb) }
            }
        }
    }

    private fun appCare(input: JsonObject): Parsed {
        val name = input.text("app") ?: return Parsed.Bad("Say which app this is for.")
        val app = find(name) ?: return unknownApp(name)
        val strength = input.strength() ?: return badChoice("strength", STRENGTHS)
        val soften = input.db("soften_db", MAX_REDUCTION_DB) ?: return badRange("soften_db", MAX_REDUCTION_DB)
        return good(
            listOfNotNull(
                strength.value?.let { "Protection in ${app.label}: ${it.word}" },
                soften.value?.let { if (it == 0.0) "${app.label}: not turned down" else "${app.label}: turned down by ${it.asDb()}" },
            ),
        ) { s -> s.withRule(app) { it.copy(strength = strength.value ?: it.strength, softenDb = soften.value ?: it.softenDb) } }
    }

    private fun quietHours(input: JsonObject, current: Settings): Parsed {
        val enabled = input.flag("enabled") ?: return Parsed.Bad("enabled must be true or false.")
        val start = input.time("start") ?: return Parsed.Bad("start must be a time such as 21:30.")
        val end = input.time("end") ?: return Parsed.Bad("end must be a time such as 07:00.")
        val soften = input.db("soften_db", MAX_REDUCTION_DB) ?: return badRange("soften_db", MAX_REDUCTION_DB)
        val quiet = current.quietHours.copy(
            enabled = enabled,
            startMinute = start.value ?: current.quietHours.startMinute,
            endMinute = end.value ?: current.quietHours.endMinute,
            softenDb = soften.value ?: current.quietHours.softenDb,
        )
        val summary = if (!enabled) "Quiet hours: off" else
            "Quiet hours: ${quiet.startMinute.asClock()} to ${quiet.endMinute.asClock()}, everything turned down by ${quiet.softenDb.asDb()}"
        return good(listOf(summary)) { it.copy(quietHours = quiet) }
    }

    private fun subtitles(input: JsonObject): Parsed {
        val size = input.number("size_percent")
        if (size != null && size !in 75.0..200.0) return Parsed.Bad("size_percent must be between 75 and 200.")
        val position = input.choiceOf("position", listOf(true, false), listOf("top", "bottom")) ?: return badChoice("position", listOf("top", "bottom"))
        val pace = input.choiceOf("pace", CaptionPace.entries, listOf("live", "calm")) ?: return badChoice("pace", listOf("live", "calm"))
        val enabled = input.flag("enabled")
        val sounds = input.flag("describe_sounds")
        val fix = input.flag("fix_mistakes")
        val language = input.text("translate_to")
        val spoken = language.equals("off", ignoreCase = true)
        if (language != null && !spoken && !LANGUAGE_TAG.matches(language)) return Parsed.Bad("translate_to must be a language tag such as es or fr-CA, or off.")
        return good(
            listOfNotNull(
                enabled?.let { if (it) "Subtitles: on" else "Subtitles: off" },
                size?.let { "Subtitle size: ${it.roundToInt()}%" },
                position.value?.let { if (it) "Subtitles at the top" else "Subtitles at the bottom" },
                pace.value?.let { if (it == CaptionPace.CALM) "Subtitles appear in whole phrases" else "Subtitles appear word by word" },
                language?.let { if (spoken) "Subtitles in the spoken language" else "Subtitles translated to $language" },
                sounds?.let { if (it) "Sounds are described in words" else "Sounds are not described" },
                fix?.let { if (it) "Misheard words are repaired" else "Misheard words are left alone" },
            ),
        ) { s ->
            s.copy(
                subtitles = s.subtitles.copy(
                    enabled = enabled ?: s.subtitles.enabled,
                    textScale = size?.div(100.0) ?: s.subtitles.textScale,
                    atTop = position.value ?: s.subtitles.atTop,
                    pace = pace.value ?: s.subtitles.pace,
                    translateTo = if (language == null) s.subtitles.translateTo else language.takeUnless { spoken },
                    describeSounds = sounds ?: s.subtitles.describeSounds,
                    polish = fix ?: s.subtitles.polish,
                ),
            )
        }
    }

    private fun Settings.withRule(app: KnownApp, edit: (AppRule) -> AppRule) =
        copy(apps = apps + (app.packageName to edit(apps[app.packageName] ?: AppRule())))

    private fun find(name: String): KnownApp? {
        val wanted = name.plain()
        return apps.firstOrNull { it.packageName == name }
            ?: apps.firstOrNull { it.label.plain() == wanted }
            ?: apps.filter { wanted.isNotEmpty() && (wanted in it.label.plain() || it.label.plain() in wanted) }.singleOrNull()
    }

    private fun unknownApp(name: String) =
        Parsed.Bad("There is no app called \"$name\" on this TV. Apps here: ${apps.joinToString { it.label }}.")

    private fun good(parts: List<String>, edit: (Settings) -> Settings): Parsed =
        if (parts.isEmpty()) nothingAsked() else Parsed.Good(SettingsChange(parts.joinToString(". "), edit))

    private fun nothingAsked() = Parsed.Bad("Every value was null, so there was nothing to change.")
    private fun badChoice(field: String, options: List<String>) = Parsed.Bad("$field must be one of ${options.joinToString()} or null.")
    private fun badRange(field: String, max: Double) = Parsed.Bad("$field must be a number between 0 and ${max.toInt()} or null.")

    /** A value that was read successfully, where null means "leave it as it is". A failed read is a null [Read]. */
    private class Read<T>(val value: T?)

    private fun JsonObject.isLeftOut(name: String) = this[name] == null || this[name] == JsonNull

    private fun JsonObject.db(name: String, max: Double): Read<Double>? =
        if (isLeftOut(name)) Read(null) else number(name)?.takeIf { it in 0.0..max }?.let { Read(it) }

    private fun <T> JsonObject.choiceOf(name: String, values: List<T>, words: List<String>): Read<T>? =
        if (isLeftOut(name)) Read(null) else words.indexOf(text(name)).takeIf { it >= 0 }?.let { Read(values[it]) }

    private fun JsonObject.strength() = choiceOf("strength", Strength.entries, STRENGTHS)

    private fun JsonObject.time(name: String): Read<Int>? {
        if (isLeftOut(name)) return Read(null)
        val (hour, minute) = CLOCK.matchEntire(text(name).orEmpty())?.destructured ?: return null
        return Read(hour.toInt() * 60 + minute.toInt())
    }

    private val Strength.word get() = STRENGTHS[ordinal]

    companion object {
        const val SET_PROTECTION = "set_protection"
        const val SET_ADS = "set_ad_handling"
        const val SET_APP = "set_app_care"
        const val SET_QUIET_HOURS = "set_quiet_hours"
        const val SET_SUBTITLES = "set_subtitles"

        private val STRENGTHS = Strength.entries.map { it.name.lowercase() }
        private val AD_ACTIONS = AdAction.entries.map { it.name.lowercase() }
        private val CLOCK = Regex("([01]?\\d|2[0-3]):([0-5]\\d)")
        private val LANGUAGE_TAG = Regex("[A-Za-z]{2,3}(-[A-Za-z0-9]{2,8})*")

        private fun String.plain() = lowercase().filter { it.isLetterOrDigit() }
        private fun Double.asDb() = if (this == toInt().toDouble()) "${toInt()} dB" else "%.1f dB".format(java.util.Locale.ROOT, this)
        private fun Int.asClock() = "%02d:%02d".format(java.util.Locale.ROOT, this / 60, this % 60)
    }
}
