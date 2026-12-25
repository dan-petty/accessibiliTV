package com.danielpetty.accessibilitv.core.learn

import com.danielpetty.accessibilitv.core.guard.Learned
import com.danielpetty.accessibilitv.core.storage.JsonFile
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.builtins.serializer
import java.io.File
import java.io.IOException
import kotlin.math.max
import kotlin.math.min

/**
 * All sounds that have come again, and how well it was predicted so far when they are loud. Each sound has a small file of its
 * own in [folder], so that a damaged one costs no more than that.
 */
internal class KnownSounds(
    private val folder: File,
    /** Sounds that were not heard for this many days are forgotten. */
    private val keepDays: Int,
    /** Today, counted in days from 1970. */
    private val today: () -> Long,
    private val trouble: (String, Throwable) -> Unit,
) {
    private val files = mutableMapOf<KnownSound, File>()
    private val record = JsonFile(File(folder, RECORD), ListSerializer(Boolean.serializer())) { emptyList() }

    /** For the latest loud moments that were expected, whether they came. Oldest first. */
    private var cameTrue = record.read()

    val all: Set<KnownSound> get() = files.keys

    init {
        for (file in folder.listFiles().orEmpty()) {
            if (file.name == RECORD) continue
            // What was cut short while it was being written ends in ".new".
            val sound = if (file.extension == "json") soundIn(file).read() else null
            if (sound?.isWhole == true) files[sound] = file else file.delete()
        }
        forgetOld()
    }

    /** Whether enough of the latest predictions have come true to trust the next one, whichever sound it is about. */
    private val isMostlyRight get() = cameTrue.count { it }.let { it >= ENOUGH && it >= MOSTLY * cameTrue.size }

    private val KnownSound.isProven get() = inARow >= ENOUGH

    /**
     * Whether the guard may turn the TV down before this [sound] is loud. When it was wrong about others, that does not count
     * against a sound that came as expected again and again.
     */
    fun trusts(sound: KnownSound) = isMostlyRight || sound.isProven

    /** What the guard can say about all this. */
    fun sumUp() =
        Learned(files.size, cameTrue.size, cameTrue.count { it }, trusted = if (isMostlyRight) files.size else files.keys.count { it.isProven })

    /** Adds a sound, or writes down what has changed about it. */
    fun keep(sound: KnownSound) {
        forgetOld()
        if (sound !in files) {
            if (files.size == MOST) forget(files.keys.minBy { it.heardOn })
            files[sound] = (1..MOST).map { File(folder, "$it.json") }.first { it !in files.values }
        }
        write { soundIn(files.getValue(sound)).write(sound) }
    }

    /** A sound was on. When exactly is nobody's business, so only the day is written down. */
    fun heard(sound: KnownSound) {
        // It goes to the end. So when there are too many sounds on one day, the one that was heard least recently is let go.
        files[sound] = files.remove(sound) ?: return
        if (sound.heardOn >= today()) return
        sound.heardOn = today()
        keep(sound)
    }

    /** Something loud was expected in this [sound], and has come or not. A sound that fails again and again is forgotten. */
    fun judge(sound: KnownSound, came: Boolean) {
        val before = cameTrue
        cameTrue = (before + came).takeLast(LATEST)
        if (cameTrue != before) write { record.write(cameTrue) }
        val inARow = if (came) (max(sound.inARow, 0) + 1).coerceAtMost(ENOUGH) else min(sound.inARow, 0) - 1
        if (sound !in files || inARow == sound.inARow) return
        sound.inARow = inARow
        if (inARow == -MOST_MISSED) forget(sound) else keep(sound)
    }

    fun forget(sound: KnownSound) {
        files.remove(sound)?.delete()
    }

    private fun forgetOld() = files.keys.filter { today() - it.heardOn > keepDays }.forEach(::forget)

    private fun soundIn(file: File) = JsonFile(file, KnownSound.serializer().nullable) { null }

    private fun write(block: () -> Unit) = try {
        block()
    } catch (e: IOException) {
        // It is still known until the guard starts again.
        trouble("Could not write down a sound", e)
    }

    private companion object {
        const val RECORD = "record.json"
        const val MOST = 300
        const val LATEST = 20
        const val ENOUGH = 3
        const val MOSTLY = 0.7
        const val MOST_MISSED = 3
    }
}
