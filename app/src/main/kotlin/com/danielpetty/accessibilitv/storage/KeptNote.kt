package com.danielpetty.accessibilitv.storage

import android.util.Log
import com.danielpetty.accessibilitv.core.storage.JsonFile
import java.io.IOException

/**
 * The one [KeeperNote] of the main process, whose parts take turns in changing it. What storage has no room for is still
 * known here for as long as the process lives. By then, the TV has started [start] times.
 */
class KeptNote(private val file: JsonFile<KeeperNote>, start: Int) {
    private var note = file.read().atStart(start)

    @Synchronized
    fun read() = note

    /** Nobody else reads or changes the note while [change] is at work. */
    @Synchronized
    fun update(change: (KeeperNote) -> KeeperNote) {
        val changed = change(note)
        if (changed == note) return
        note = changed
        try {
            file.write(changed)
        } catch (e: IOException) {
            Log.w("Keeper", "Could not write a file: $e")
        }
    }
}
