package com.danielpetty.accessibilitv.storage

import android.content.Context
import com.danielpetty.accessibilitv.core.guard.GuardLoss
import com.danielpetty.accessibilitv.core.guard.GuardMemory
import com.danielpetty.accessibilitv.core.guard.LoudLog
import com.danielpetty.accessibilitv.core.guard.LoweredVolume
import com.danielpetty.accessibilitv.core.guard.OwedSound
import com.danielpetty.accessibilitv.core.settings.Settings
import com.danielpetty.accessibilitv.core.storage.JsonFile
import com.danielpetty.accessibilitv.core.subtitle.CaptionRevival
import kotlinx.serialization.Serializable
import java.io.File

/** Everything this app keeps. Each file has one process that writes it, and any process may read it. */
class AppFiles(context: Context) {
    private val folder: File = context.filesDir

    /** What the person has chosen. Written by the main process. */
    val settings = JsonFile(File(folder, "settings.json"), Settings.serializer()) { Settings() }

    /** The latest loud moments. Written by the main process. */
    val loudLog = JsonFile(File(folder, "loud.json"), LoudLog.serializer()) { LoudLog() }

    /** What the guard has found out. Written by the guard. */
    val guardMemory = JsonFile(File(folder, "guard.json"), GuardMemory.serializer()) { GuardMemory() }

    /** A folder for the sounds that have come again. Written by the guard. */
    val knownSounds = File(folder, "sounds")

    /** What the guard has silenced and not brought back yet. Written by the guard. */
    val owedSound = JsonFile(File(folder, "owed.json"), OwedSound.serializer()) { OwedSound() }

    /** What the rest of the app has to know to stand in for the guard. Written by the main process. */
    val keeperNote = JsonFile(File(folder, "keeper.json"), KeeperNote.serializer()) { KeeperNote() }
}

@Serializable
data class KeeperNote(
    /** The person wants the guard to run. False once they have switched it off in the settings of the TV. */
    val guardWanted: Boolean = false,
    /** Outputs that were turned down while the guard was gone. */
    val turnedDown: Map<String, LoweredVolume> = emptyMap(),
    /** The version of the guard's own notes when that last changed. As long as it is still the same, they are older. */
    val guardVersion: Long = 0,
    /** The number of the start of the TV that the rest belongs to. Android counts them. */
    val start: Int = 0,
    val loss: GuardLoss = GuardLoss(),
    /** How often it has asked Android for the sound of other apps lately. */
    val askedForSound: CaptionRevival.Asked = CaptionRevival.Asked(),
) {
    /** What still holds once the TV has started for the [number]th time. */
    fun atStart(number: Int) = if (number == start) this else copy(start = number, loss = GuardLoss(), askedForSound = CaptionRevival.Asked())
}
