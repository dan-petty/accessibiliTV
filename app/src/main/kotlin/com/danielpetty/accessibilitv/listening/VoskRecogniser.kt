package com.danielpetty.accessibilitv.listening

import android.content.Context
import android.os.Process
import com.danielpetty.accessibilitv.core.subtitle.Recogniser
import com.danielpetty.accessibilitv.core.subtitle.withCapitalI
import org.json.JSONObject
import org.vosk.LibVosk
import org.vosk.LogLevel
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.StorageService
import java.io.File
import java.io.IOException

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
        model = unpackedModel(context)
        recogniser = Recognizer(model, 16_000f)
    }

    /** Throws when there is no room for it. Vosk itself would go on until storage is full, and leave it like that. */
    private fun unpackedModel(context: Context): Model {
        val storage = context.getExternalFilesDir(null) ?: throw IOException("There is no storage")
        val folder = File(storage, FOLDER)
        // Vosk writes this file last. After an accident it is missing or empty, and then the copy takes room and is good for nothing.
        if (File(folder, "$MODEL/uuid").length() == 0L) {
            folder.deleteRecursively()
            if (storage.usableSpace < ROOM_NEEDED) throw IOException("There is no room")
        }
        return try {
            Model(StorageService.sync(context, MODEL, FOLDER))
        } catch (e: IOException) {
            // Next time it begins with a clean copy.
            folder.deleteRecursively()
            throw e
        }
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

    private fun String.field(name: String) = withCapitalI(JSONObject(this).optString(name))

    companion object {
        /** The folder in the assets of the app. */
        const val MODEL = "model-en-us"
        private const val FOLDER = "model"

        /** Twice as much as the model takes, so that something is left for others. */
        private const val ROOM_NEEDED = 150_000_000L
        private const val BEHIND_OTHERS = Process.THREAD_PRIORITY_DEFAULT + 5 * Process.THREAD_PRIORITY_LESS_FAVORABLE
    }
}
