package com.danielpetty.accessibilitv.home

import android.os.Messenger
import com.danielpetty.accessibilitv.core.guard.GuardStatus
import com.danielpetty.accessibilitv.core.link.ToGuard
import com.danielpetty.accessibilitv.link.sendText
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The guard, as the rest of the app sees it. It lives in another process, and [KeeperService] keeps the line to it. */
object Guard {
    private val latest = MutableStateFlow<GuardStatus?>(null)

    @Volatile
    internal var line: Messenger? = null

    /** What the guard says about itself. Null when it is not running. */
    val status: StateFlow<GuardStatus?> = latest.asStateFlow()
    val isRunning: Boolean get() = line != null

    /** What the guard said when something played last. The app in front may be the home screen by now, or this one. */
    @Volatile
    var whilePlaying: GuardStatus? = null
        private set

    /** False when the guard is not running. */
    fun tell(message: ToGuard): Boolean = line?.sendText(message.encode()) == true

    internal fun heard(status: GuardStatus?) {
        if (status?.playing == true && status.app != null) whilePlaying = status
        latest.value = status
    }
}
