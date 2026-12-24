package com.danielpetty.accessibilitv.ui

import android.util.Log
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.keepScreenOn
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.danielpetty.accessibilitv.connect.phone.PhoneEntry
import com.danielpetty.accessibilitv.connect.phone.PhoneField
import com.danielpetty.accessibilitv.connect.phone.QrCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.InetAddress
import kotlin.math.floor

/**
 * Asks for things that nobody wants to enter with a remote control. The TV shows a code, and the phone that scans it opens a
 * page with the [fields].
 *
 * [address] is where the phone finds this TV. [onValues] gets what was typed, and returns what is wrong with it, or null and
 * then goes on to another page.
 */
@Composable
fun PhonePage(title: String, why: String, fields: List<PhoneField>, address: () -> InetAddress?, onValues: suspend (Map<String, String>) -> String?) {
    var attempt by remember { mutableIntStateOf(0) }
    var url by remember { mutableStateOf<String?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { first.requestFocus() }
    LaunchedEffect(attempt) {
        problem = null
        var entry: PhoneEntry? = null
        try {
            withContext(Dispatchers.IO) { entry = address()?.let { listen(fields, it) } }
            url = entry?.url
            val values = entry?.await()
            url = null
            problem = when {
                entry == null -> "This TV is not in a home network right now, so the phone has no way to it."
                values == null -> "Nothing has arrived for ten minutes."
                else -> onValues(values)
            }
        } finally {
            entry?.close()
        }
    }

    Page(title) {
        item {
            Row(
                Modifier.keepScreenOn().padding(horizontal = 16.dp).focusRequester(first).focusable(),
                horizontalArrangement = Arrangement.spacedBy(32.dp),
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Text(why, style = MaterialTheme.typography.bodyLarge)
                    val steps = if (url != null) STEPS else listOfNotNull("One moment.".takeIf { problem == null })
                    steps.forEach { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
                url?.let { CodePicture(it, "Code for the camera of a phone", size = 272.dp) }
            }
        }
        problem?.let {
            item {
                ActionRow("Try again", it) {
                    first.requestFocus()
                    attempt++
                }
            }
        }
    }
}

private fun listen(fields: List<PhoneField>, address: InetAddress): PhoneEntry? = try {
    PhoneEntry(fields, address)
} catch (e: IOException) {
    Log.w("PhonePage", "The TV cannot listen for the phone: $e")
    null
}

/** Each square is a whole number of pixels wide, because a camera has a hard time with blurred edges. */
@Composable
fun CodePicture(text: String, description: String, size: Dp) {
    val code = remember(text) { QrCode(text) }
    val colors = MaterialTheme.colorScheme
    Canvas(Modifier.size(size).semantics { contentDescription = description }) {
        val width = this.size.minDimension
        val square = floor(width / code.size)
        val start = floor((width - square * code.size) / 2)
        drawRect(colors.inverseSurface)
        for (y in 0 until code.size) for (x in 0 until code.size) {
            if (code.isDark(x, y)) drawRect(colors.inverseOnSurface, Offset(start + x * square, start + y * square), Size(square, square))
        }
    }
}

private val STEPS = listOf(
    "1. Put the phone into the same network as this TV.",
    "2. Point its camera at the code, and open the page that it offers.",
    "3. Fill in the page and send it.",
    "The phone may say that the page is not secure. It encrypts what you type before it sends it, and only this TV can read that.",
)
