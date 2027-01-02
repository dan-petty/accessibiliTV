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
import java.io.IOException
import kotlin.concurrent.thread

/**
 * Has a part of Android write down what it is doing, as "adb shell dumpsys" does. Android only allows that after "adb shell pm
 * grant", and until then every question stays without an answer.
 */
internal class SystemReport<T : Any>(
    private val context: Context,
    private val handler: Handler,
    /** Android's name for that part. */
    private val service: String,
    /** Makes something of what it writes, on a thread of its own. */
    private val understand: (String) -> T,
) {
    private var isBusy = false

    /** Call this on the thread of [handler]. The answer comes on the same thread, usually a few milliseconds later. */
    fun ask(answer: (T?) -> Unit) {
        if (isBusy || !isAllowed(context)) return answer(null)
        isBusy = true
        thread(name = "report") {
            val said = read()?.let { orNull("Understanding the report of $service") { understand(it) } }
            handler.post {
                isBusy = false
                answer(said)
            }
        }
    }

    private fun read(): String? = try {
        orNull("Asking $service") {
            // Sound and picture may have to wait while that part of Android writes, so both ends of the pipe have to be quick.
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
            find()?.let { part ->
                val (output, input) = ParcelFileDescriptor.createPipe()
                makeRoom(input)
                thread(name = "report request") {
                    Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
                    input.use { orNull("Asking $service") { part.request(it) } }
                }
                ParcelFileDescriptor.AutoCloseInputStream(output).use { it.readBytes() }.decodeToString()
            }
        }
    } catch (e: IOException) {
        null.also { Log.w("Guard", "Reading the report of $service failed: $e") }
    } catch (e: ReflectiveOperationException) {
        null.also { Log.w("Guard", "This Android hides $service: $e") }
    } finally {
        // What comes now is only work for this app.
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
    }

    /** Android has no official way to get at it, but lets every app use this one. Null when this TV has no such part. */
    @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
    private fun find() = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java).invoke(null, service) as IBinder?

    private fun IBinder.request(pipe: ParcelFileDescriptor) = try {
        dump(pipe.fileDescriptor, emptyArray())
    } catch (e: RemoteException) {
        Log.w("Guard", "$service went away while it was asked: $e")
        Unit
    }

    /** With a pipe that takes the whole report at once, nobody has to wait for this app. */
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
