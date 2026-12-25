package com.danielpetty.accessibilitv.storage

import android.util.Log
import com.danielpetty.accessibilitv.core.storage.JsonFile
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * The one [KeeperNote] of the main process, whose parts take turns in changing it. What storage has no room for is still
 * known here for as long as the process lives. By then, the TV has started [start] times.
 */
class KeptNote(private val file: JsonFile<KeeperNote>, start: Int) {
    private var note = file.read().atStart(start)
    private val writer = Executors.newSingleThreadExecutor()

    @Synchronized
    fun read() = note

    /** Nobody else reads or changes the note while [change] is at work. If storage takes longer than [patienceMs], the file comes late. */
    @Synchronized
    fun update(patienceMs: Long = Long.MAX_VALUE, change: (KeeperNote) -> KeeperNote) {
        val changed = change(note)
        if (changed == note) return
        note = changed
        val written = writer.submit {
            try {
                file.write(changed)
            } catch (e: IOException) {
                Log.w("Keeper", "Could not write a file: $e")
            }
        }
        try {
            written.get(patienceMs, TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            Log.w("Keeper", "Storage is slow, so a note comes late")
        }
    }
}
