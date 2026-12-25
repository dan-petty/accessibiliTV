package com.danielpetty.accessibilitv.guard

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.RemoteException
import android.system.ErrnoException
import android.system.Os
import android.util.Log
import com.danielpetty.accessibilitv.core.guard.PathReport
import com.danielpetty.accessibilitv.core.guard.SoundPaths
import com.danielpetty.accessibilitv.core.guard.soundPaths
import java.io.IOException
import kotlin.concurrent.thread

/**
 * Reads what Android's sound system says about itself. Nothing else tells for sure where the sound of an app goes. Android
 * only allows it after "adb shell pm grant", and until then every question stays without an answer.
 */
class AndroidPathReport(private val context: Context, private val handler: Handler) : PathReport {
    private var isBusy = false
    private var last: SoundPaths? = null

    /** Call this on the thread of [handler]. The answer comes on the same thread, usually a few milliseconds later. */
    override fun ask(answer: (SoundPaths?) -> Unit) {
        if (isBusy || !isAllowed(context)) return answer(null)
        isBusy = true
        thread(name = "report") {
            val paths = read()?.let { soundPaths(it, Process.myPid(), halvesSurround = Build.VERSION.SDK_INT < Build.VERSION_CODES.S_V2) }
            handler.post {
                isBusy = false
                if (paths != last) Log.i("Guard", "Android says that sound goes ${paths?.path ?: "somewhere"}: ${paths?.ways}")
                last = paths
                answer(paths)
            }
        }
    }

    private fun read(): String? = try {
        orNull("Asking the sound system") {
            // It holds its mixers still while it writes, so both ends of the pipe have to be quick.
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
            val service = soundSystem()
            val (output, input) = ParcelFileDescriptor.createPipe()
            makeRoom(input)
            thread(name = "report request") {
                Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
                input.use { orNull("Asking the sound system") { service.request(it) } }
            }
            ParcelFileDescriptor.AutoCloseInputStream(output).use { it.readBytes() }.decodeToString()
        }
    } catch (e: IOException) {
        null.also { Log.w("Guard", "Reading the report of the sound system failed: $e") }
    } catch (e: ReflectiveOperationException) {
        null.also { Log.w("Guard", "This Android hides its sound system: $e") }
    } finally {
        // What comes now is only work for this app.
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
    }

    /** Android has no official way to get at it, but lets every app use this one. */
    @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
    private fun soundSystem() =
        Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java).invoke(null, "media.audio_flinger") as IBinder

    private fun IBinder.request(pipe: ParcelFileDescriptor) = try {
        dump(pipe.fileDescriptor, emptyArray())
    } catch (e: RemoteException) {
        Log.w("Guard", "The sound system went away while it was asked: $e")
        Unit
    }

    /** With a pipe that takes the whole report at once, the sound system never waits for this app. */
    private fun makeRoom(pipe: ParcelFileDescriptor) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        try {
            Os.fcntlInt(pipe.fileDescriptor, SET_PIPE_SIZE, PIPE_SIZE)
        } catch (e: ErrnoException) {
            Log.i("Guard", "The pipe keeps its size: $e")
        }
    }

    companion object {
        /** F_SETPIPE_SZ in Linux. */
        private const val SET_PIPE_SIZE = 1031
        private const val PIPE_SIZE = 1 shl 18

        fun isAllowed(context: Context) = context.checkSelfPermission(Manifest.permission.DUMP) == PackageManager.PERMISSION_GRANTED
    }
}
