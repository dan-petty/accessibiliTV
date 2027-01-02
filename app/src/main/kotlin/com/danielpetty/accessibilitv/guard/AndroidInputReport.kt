package com.danielpetty.accessibilitv.guard

import android.content.Context
import android.content.Intent
import android.media.tv.TvContract
import android.os.Handler
import android.util.Log
import com.danielpetty.accessibilitv.core.guard.InputReport
import com.danielpetty.accessibilitv.core.guard.OpenInput
import com.danielpetty.accessibilitv.core.guard.openInputs

/** Asks the part of Android that looks after channels and HDMI inputs. Without an answer, nobody knows that one of them is shown. */
class AndroidInputReport(private val context: Context, handler: Handler) : InputReport {
    private val report = SystemReport(context, handler, Context.TV_INPUT_SERVICE) { report ->
        openInputs(report) { number -> orNull("Looking up an app by its number") { context.appThatShows(number) } }
    }

    /** The last answer. */
    @Volatile
    var last: List<OpenInput>? = null
        private set

    override fun ask(answer: (List<OpenInput>?) -> Unit) = report.ask { open ->
        if (open != null && open != last) {
            Log.i("Guard", "Android says that these inputs are open: $open")
            last = open
        }
        answer(open)
    }
}

/**
 * The app with this [number], which shows a channel or an HDMI input right now. Many parts of a TV can share one number. Then it is
 * the one that Android could open a channel with. Null when that is none or several of them, or one of another profile.
 */
internal fun Context.appThatShows(number: Int): String? {
    val apps = packageManager.getPackagesForUid(number).orEmpty()
    return apps.singleOrNull() ?: CHANNELS.flatMap { address ->
        packageManager.queryIntentActivities(Intent(Intent.ACTION_VIEW).setDataAndType(address, TvContract.Channels.CONTENT_ITEM_TYPE), 0)
    }.map { it.activityInfo.packageName }.distinct().singleOrNull { it in apps }
}

/** A channel and an HDMI input. Neither has to exist. Some apps only show one of the two. */
private val CHANNELS = listOf(TvContract.buildChannelUri(1), TvContract.buildChannelUriForPassthroughInput("any"))
