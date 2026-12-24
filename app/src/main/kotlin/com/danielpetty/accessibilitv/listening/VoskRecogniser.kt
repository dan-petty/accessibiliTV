package com.danielpetty.accessibilitv.listening

import android.content.Context
import android.os.Process
import com.danielpetty.accessibilitv.core.subtitle.Recogniser
import com.danielpetty.accessibilitv.core.subtitle.inSentenceCase
import org.json.JSONObject
import org.vosk.LibVosk
import org.vosk.LogLevel
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.StorageService

/**
 * Understands English on the TV itself, with Vosk and its small model. The model is part of the app and has to be unpacked
 * the first time, which takes a few seconds and 75 MB of room.
 */
class VoskRecogniser(context: Context) : Recogniser {
    private val model: Model
    private val recogniser: Recognizer
    private var said = ""

    init {
        // A film must not stutter for its subtitles, so this thread steps back a little.
        Process.setThreadPriority(BEHIND_OTHERS)
        LibVosk.setLogLevel(LogLevel.WARNINGS)
        model = Model(StorageService.sync(context, MODEL, "model"))
        recogniser = Recognizer(model, 16_000f)
    }

    override fun accept(samples: ShortArray): Boolean {
        val isComplete = recogniser.acceptWaveForm(samples, samples.size)
        said = if (isComplete) recogniser.result.field("text") else recogniser.partialResult.field("partial")
        return isComplete
    }

    override fun words() = said

    override fun finish() = recogniser.finalResult.field("text")

    override fun close() {
        recogniser.close()
        model.close()
    }

    private fun String.field(name: String) = inSentenceCase(JSONObject(this).optString(name))

    companion object {
        /** The folder in the assets of the app. */
        const val MODEL = "model-en-us"
        private const val BEHIND_OTHERS = Process.THREAD_PRIORITY_DEFAULT + 5 * Process.THREAD_PRIORITY_LESS_FAVORABLE
    }
}
