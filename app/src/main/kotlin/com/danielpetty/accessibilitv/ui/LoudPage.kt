package com.danielpetty.accessibilitv.ui

import android.text.format.DateUtils
import androidx.compose.foundation.focusable
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.danielpetty.accessibilitv.core.guard.LoudLog
import com.danielpetty.accessibilitv.core.guard.LoudMoment

/** The latest loud moments. Choosing one leads to the settings of its app, where something can be done about it. */
@Composable
fun LoudPage(log: LoudLog, label: (String?) -> String, onOpen: (String) -> Unit, onForget: () -> Unit) {
    val context = LocalContext.current
    val leftAt = rememberSaveable { mutableStateOf<Long?>(null) }
    Page("Loud moments") {
        if (log.moments.isEmpty()) {
            item { Remark("Nothing yet. Whatever stands out from the speech around it will be listed here, with about what was left of it.", Modifier.focusable()) }
        } else {
            item { Remark("What stood out from the speech around it, and about what was left of it. Choose one to change the settings of its app.") }
            items(log.moments.takeLast(SHOWN).asReversed(), key = { it.at }) { moment ->
                val time = DateUtils.formatDateTime(context, moment.at, TIME)
                ActionRow(moment.title(label), moment.inWords(), time, modifier = Modifier.wayBack(leftAt, moment.at)) {
                    moment.app?.let {
                        leftAt.value = moment.at
                        onOpen(it)
                    }
                }
            }
            item { ActionRow("Forget these", "Clears this list. Nothing else changes.") { onForget() } }
        }
    }
}

private fun LoudMoment.title(label: (String?) -> String): String {
    val name = if (app == null) "Unknown app" else label(app)
    return if (isAd) "$name, advertisement" else name
}

/** Nobody walks through more than this with a remote control. */
private const val SHOWN = 50
private const val TIME = DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_ABBREV_WEEKDAY
