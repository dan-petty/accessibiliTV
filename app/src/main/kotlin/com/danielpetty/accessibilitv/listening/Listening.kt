package com.danielpetty.accessibilitv.listening

import android.app.AppOpsManager
import android.content.Context
import android.content.Intent
import android.os.Process
import com.danielpetty.accessibilitv.core.subtitle.CaptionStatus
import com.danielpetty.accessibilitv.guard.orNull
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Hearing what other apps play, as the rest of the app sees it. [ListeningService] does it. */
object Listening {
    private val latest = MutableStateFlow(CaptionStatus())

    val status: StateFlow<CaptionStatus> = latest.asStateFlow()

    internal fun update(edit: (CaptionStatus) -> CaptionStatus) = latest.update(edit)

    /**
     * Lets Android ask the person. If a computer has allowed it for good, the answer comes at once.
     *
     * A no to something that was [justSwitchedOn] switches it off again. At any other time it only means not now.
     */
    fun ask(context: Context, justSwitchedOn: Boolean = false) {
        if (status.value.isRunning) return
        orNull("Asking for the sound of other apps") {
            context.startActivity(
                Intent(context, AskActivity::class.java)
                    .putExtra(AskActivity.JUST_SWITCHED_ON, justSwitchedOn)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION),
            )
        }
    }

    /** Only a computer can do that. See scripts/setup-tv.sh. */
    fun isAllowedForGood(context: Context): Boolean = orNull("Looking up a permission") {
        val rules = context.getSystemService(AppOpsManager::class.java)
        rules.unsafeCheckOpNoThrow("android:project_media", Process.myUid(), context.packageName) == AppOpsManager.MODE_ALLOWED
    } == true
}
