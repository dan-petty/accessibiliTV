package com.danielpetty.accessibilitv.connect

import com.danielpetty.accessibilitv.connect.listening.LocalAiListener
import com.danielpetty.accessibilitv.connect.speech.HomeSpeech
import com.danielpetty.accessibilitv.connect.speech.NemoSpeech
import com.danielpetty.accessibilitv.connect.speech.WhisperLiveSpeech
import com.danielpetty.accessibilitv.core.assistant.AssistantModel
import com.danielpetty.accessibilitv.core.assistant.AssistantUnavailable
import com.danielpetty.accessibilitv.core.assistant.OfferedModel
import com.danielpetty.accessibilitv.core.assistant.Trouble
import com.danielpetty.accessibilitv.core.learn.SoundAnalyst
import com.danielpetty.accessibilitv.core.settings.AssistantProvider
import com.danielpetty.accessibilitv.core.settings.CaptionPace
import com.danielpetty.accessibilitv.core.settings.Settings
import com.danielpetty.accessibilitv.core.settings.SpeechServer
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

    /**
     * The models that the assistant can be. Looking them up costs nothing, so this is also how to find out whether a key or an
     * address is right. Throws [AssistantUnavailable] when something is wrong with them.
     */
    suspend fun offeredModels(): List<OfferedModel> = when (val model = model("", Care.QUICK)) {
        is ClaudeModel -> model.offered()
        is HomeServerModel -> model.offered()
        else -> emptyList()
    }

    /** Which of the [offered] models turns wishes into settings. Null when the one that was chosen is not among them. */
    fun inUse(offered: List<OfferedModel>): OfferedModel? = offered.named(settings.assistant.model.ifBlank { if (isClaude) ClaudeModel.DEFAULT_MODEL else "" })

    /** The same for the one that repairs or translates subtitles. */
    fun inUseForSubtitles(offered: List<OfferedModel>): OfferedModel? = offered.named(captionModel)

    /** Without a name, a home server takes its first model. */
    private fun List<OfferedModel>.named(id: String) = firstOrNull { id.isEmpty() || it.id == id }

    private val isClaude = settings.assistant.provider == AssistantProvider.CLAUDE
    private val captionModel = settings.assistant.captionModel.ifBlank { if (isClaude) ClaudeModel.QUICK_MODEL else settings.assistant.model }

    /** Repairs or translates finished lines, if the settings ask for that. */
    fun phraseCare(onTrouble: (Trouble?) -> Unit): PhraseCare? {
        val subtitles = settings.subtitles
        // Live subtitles never change words that are on the screen already.
        if (subtitles.translateTo == null && !(subtitles.polish && subtitles.pace == CaptionPace.CALM)) return null
        return PhraseCare(model(captionModel, Care.QUICK) ?: return null, model(captionModel, Care.UNHURRIED) ?: return null, subtitles.translateTo, onTrouble)
    }

    /** Turns speech into words. The language is a tag like "de-DE". */
    fun speech(language: String = settings.subtitles.speechLanguage): HomeSpeech? {
        val home = home ?: return null
        return when (hub.speechServer) {
            SpeechServer.NEMO_SPEECH -> NemoSpeech(home, hub.speechPort, keys.speech, language)
            SpeechServer.WHISPER_LIVE_KIT -> WhisperLiveSpeech(home, hub.speechPort, keys.speech, language)
        }
    }

    /** Says what a loud sound was. */
    fun soundAnalyst(): SoundAnalyst? {
        val home = home ?: return null
        return if (keys.listening.isBlank()) null else LocalAiListener(home, keys.listening, hub.analysisPort)
    }

    private fun model(name: String, care: Care): AssistantModel? {
        if (!hasAssistant) return null
        if (isClaude) return ClaudeModel(keys.claude, name, care)
        return home?.let { HomeServerModel(it, hub.modelPort, keys.model.ifBlank { keys.listening }, name, care) }
    }
}
