package com.danielpetty.accessibilitv.home

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import com.danielpetty.accessibilitv.storage.AppFiles

/**
 * Looks after the guard when the TV has started or the app was updated. Some TVs drop the guard at such moments, and if
 * the app may move the switch in the accessibility settings, it puts it back.
 */
class StartReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val switch = GuardSwitch(context)
        if (!AppFiles(context).keeperNote.read().guardWanted || !switch.canBeMoved) return
        val pending = goAsync()
        val handler = Handler(Looper.getMainLooper())
        handler.postDelayed({
            if (Guard.isRunning) return@postDelayed pending.finish()
            switch.turnOff()
            handler.postDelayed({
                switch.turnOn()
                pending.finish()
            }, SWITCH_PAUSE_MS)
        }, PATIENCE_MS)
    }

    private companion object {
        /** Android usually has the guard running by then. */
        const val PATIENCE_MS = 25_000L
        const val SWITCH_PAUSE_MS = 2_000L
    }
}
