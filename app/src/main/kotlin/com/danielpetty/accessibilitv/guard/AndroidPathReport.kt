package com.danielpetty.accessibilitv.guard

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Process
import android.util.Log
import com.danielpetty.accessibilitv.core.guard.PathReport
import com.danielpetty.accessibilitv.core.guard.SoundPaths
import com.danielpetty.accessibilitv.core.guard.soundPaths

/** Asks Android's sound system. Nothing else tells for sure where the sound of an app goes. */
class AndroidPathReport(context: Context, handler: Handler) : PathReport {
    private val report = SystemReport(context, handler, "media.audio_flinger") {
        soundPaths(it, Process.myPid(), halvesSurround = Build.VERSION.SDK_INT < Build.VERSION_CODES.S_V2)
    }
    private var last: SoundPaths? = null

    override fun ask(answer: (SoundPaths?) -> Unit) = report.ask { paths ->
        if (paths != null && paths != last) {
            Log.i("Guard", "Android says that sound goes ${paths.path ?: "somewhere"}: ${paths.ways}")
            last = paths
        }
        answer(paths)
    }
}
