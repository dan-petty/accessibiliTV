package com.danielpetty.accessibilitv.guard

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Messenger
import com.danielpetty.accessibilitv.core.link.FromGuard
import com.danielpetty.accessibilitv.core.link.ToGuard
import com.danielpetty.accessibilitv.home.KeeperService
import com.danielpetty.accessibilitv.link.sendText
import com.danielpetty.accessibilitv.link.text

/**
 * The guard's line to the rest of the app. As long as it is open, Android keeps that process alive, and starts it again
 * should it die.
 */
class HomeLink(private val context: Context, private val onMessage: (ToGuard) -> Unit) {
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
            // Started as well as bound, so that it lives on for a while when the guard dies, and can bring it back.
            orNull("Starting the rest of the app") { context.startService(keeper) }
        }

        override fun onServiceDisconnected(name: ComponentName) {
            home = null
        }
    }

    fun open() {
        orNull("Reaching the rest of the app") { context.bindService(keeper, connection, Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT) }
    }

    fun send(message: FromGuard) {
        home?.sendText(message.encode(), answerTo = incoming)
    }

    fun close() {
        orNull("Leaving the rest of the app") { context.unbindService(connection) }
        home = null
    }
}
