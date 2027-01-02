package com.danielpetty.accessibilitv.guard

import android.content.Context
import android.os.Handler
import android.util.Log
import com.danielpetty.accessibilitv.core.guard.InputReport
import com.danielpetty.accessibilitv.core.guard.OpenInput
import com.danielpetty.accessibilitv.core.guard.openInputs

/** Asks the part of Android that looks after channels and HDMI inputs. Without an answer, nobody knows that one of them is shown. */
class AndroidInputReport(private val context: Context, handler: Handler) : InputReport {
    private val report = SystemReport(context, handler, Context.TV_INPUT_SERVICE) { openInputs(it, ::appOf) }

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

    /** Parts of the TV may share a number, and those of another profile are none of this app's business. */
    private fun appOf(number: Int): String? = orNull("Looking up an app by its number") { context.packageManager.getPackagesForUid(number)?.singleOrNull() }
}
