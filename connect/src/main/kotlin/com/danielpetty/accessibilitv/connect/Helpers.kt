package com.danielpetty.accessibilitv.connect

import com.danielpetty.accessibilitv.connect.listening.LocalAiListener
import com.danielpetty.accessibilitv.core.assistant.AssistantModel
import com.danielpetty.accessibilitv.core.assistant.Trouble
import com.danielpetty.accessibilitv.core.learn.SoundAnalyst
import com.danielpetty.accessibilitv.core.settings.AssistantProvider
import com.danielpetty.accessibilitv.core.settings.CaptionPace
import com.danielpetty.accessibilitv.core.settings.Settings
import com.danielpetty.accessibilitv.core.subtitle.PhraseCare
import kotlinx.serialization.Serializable

/** Keys and passwords. This is not a data class, because its text would then carry them into every log. */
@Serializable
class Keys(
    /** For Claude. */
    val claude: String = "",
    /** For the home server that turns speech into words. */
    val speech: String = "",
    /** From pairing with LocalAI, which says what a loud sound was. */
    val listening: String = "",
    /** For the language model on the home server. Blank means that [listening] is used. */
    val model: String = "",
) {
    fun with(claude: String = this.claude, speech: String = this.speech, listening: String = this.listening, model: String = this.model) =
        Keys(claude, speech, listening, model)

    override fun equals(other: Any?) =
        other is Keys && claude == other.claude && speech == other.speech && listening == other.listening && model == other.model

    override fun hashCode() = listOf(claude, speech, listening, model).hashCode()
}

/**
 * Everyone outside of the TV who can help, the way settings and keys describe them. Null stands for a helper that nobody
 * has set up. Making one can take a moment, so that does not belong on the main thread.
 */
class Helpers(private val settings: Settings, private val keys: Keys) {
    private val hub = settings.hub
    private val home by lazy { if (hub.configured) HomeNetwork(hub.host) else null }

    /** Quick enough for the main thread. */
    val hasAssistant: Boolean
        get() = when (settings.assistant.provider) {
            AssistantProvider.OFF -> false
            AssistantProvider.CLAUDE -> keys.claude.isNotBlank()
            AssistantProvider.HOME_SERVER -> hub.configured
        }

    /** Turns wishes into settings. */
    fun assistant(): AssistantModel? = model(settings.assistant.model, Care.NORMAL)

    /** Repairs or translates finished lines, if the settings ask for that. */
    fun phraseCare(onTrouble: (Trouble?) -> Unit): PhraseCare? {
        val subtitles = settings.subtitles
        // Live subtitles never change words that are on the screen already.
        if (subtitles.translateTo == null && !(subtitles.polish && subtitles.pace == CaptionPace.CALM)) return null
        val byDefault = if (settings.assistant.provider == AssistantProvider.CLAUDE) ClaudeModel.QUICK_MODEL else settings.assistant.model
        val name = settings.assistant.captionModel.ifBlank { byDefault }
        return PhraseCare(model(name, Care.QUICK) ?: return null, model(name, Care.NORMAL) ?: return null, subtitles.translateTo, onTrouble)
    }

    /** Says what a loud sound was. */
    fun soundAnalyst(): SoundAnalyst? {
        val home = home ?: return null
        return if (keys.listening.isBlank()) null else LocalAiListener(home, keys.listening, hub.analysisPort)
    }

    private fun model(name: String, care: Care): AssistantModel? {
        if (!hasAssistant) return null
        if (settings.assistant.provider == AssistantProvider.CLAUDE) return ClaudeModel(keys.claude, name, care)
        return home?.let { HomeServerModel(it, hub.modelPort, keys.model.ifBlank { keys.listening }, name, care) }
    }
}
