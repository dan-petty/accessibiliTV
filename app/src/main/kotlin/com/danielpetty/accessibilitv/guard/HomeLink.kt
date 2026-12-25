package com.danielpetty.accessibilitv.guard

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Messenger
import android.os.SystemClock
import com.danielpetty.accessibilitv.core.link.FromGuard
import com.danielpetty.accessibilitv.core.link.ToGuard
import com.danielpetty.accessibilitv.home.KeeperService
import com.danielpetty.accessibilitv.link.sendText
import com.danielpetty.accessibilitv.link.text

/**
 * The guard's line to the rest of the app. As long as it is open, Android keeps that process alive, and starts it again
 * should it die. After a second accident in a short time, Android would only do that after half an hour, and after many of
 * them not at all. But it does so for anyone who asks anew, so this does.
 */
class HomeLink(private val context: Context, private val onMessage: (ToGuard) -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    private val incoming = Messenger(
        Handler(Looper.getMainLooper()) { message ->
            message.text?.let { onMessage(ToGuard.decode(it)) }
            true
        },
    )

    @Volatile
    private var home: Messenger? = null

    private val keeper = Intent(context, KeeperService::class.java)
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            home = Messenger(binder)
            sinceMs = SystemClock.elapsedRealtime()
            // Started as well as bound, so that it lives on for a while when the guard dies, and can bring it back.
            orNull("Starting the rest of the app") { context.startService(keeper) }
        }

        override fun onServiceDisconnected(name: ComponentName) = lost()
        override fun onBindingDied(name: ComponentName) = lost()
    }

    private var sinceMs = 0L
    private var waitMs = SHORTEST_WAIT_MS
    private val askAnew = Runnable {
        if (home == null) {
            close()
            open()
        }
    }

    fun open() {
        orNull("Reaching the rest of the app") { context.bindService(keeper, connection, Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT) }
    }

    fun send(message: FromGuard) {
        home?.sendText(message.encode(), answerTo = incoming)
    }

    fun close() {
        main.removeCallbacks(askAnew)
        orNull("Leaving the rest of the app") { context.unbindService(connection) }
        home = null
    }

    /** Gives Android some time to do it, and more each time, because a part with a fault would only die again. */
    private fun lost() {
        home = null
        if (main.hasCallbacks(askAnew)) return
        if (SystemClock.elapsedRealtime() - sinceMs > LASTED_MS) waitMs = SHORTEST_WAIT_MS
        main.postDelayed(askAnew, waitMs)
        waitMs = minOf(2 * waitMs, LONGEST_WAIT_MS)
    }

    private companion object {
        const val SHORTEST_WAIT_MS = 5_000L
        const val LONGEST_WAIT_MS = 600_000L

        /** Whatever has lived for that long has no fault that ends it at once. */
        const val LASTED_MS = 300_000L
    }
}
