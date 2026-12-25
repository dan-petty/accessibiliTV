package com.danielpetty.accessibilitv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.danielpetty.accessibilitv.core.assistant.SettingsChange
import com.danielpetty.accessibilitv.core.assistant.WishState
import com.danielpetty.accessibilitv.core.assistant.headline
import com.danielpetty.accessibilitv.core.settings.Settings

/**
 * What has become of a wish: what the assistant says, what is different now, and what still needs a yes. [trouble] says why loud
 * sounds may get through all the same.
 */
@Composable
fun WishPage(
    state: WishState,
    atHome: Boolean,
    settings: Settings,
    trouble: String?,
    onAgree: (SettingsChange) -> Unit,
    onUndo: () -> Unit,
    onRepeat: () -> Unit,
) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { first.requestFocus() }
    Page("Your wish", pinned = { StatusCard(state.headline(atHome), null) }) {
        item {
            val text = when {
                state.isBusy && atHome -> "A computer without a graphics card can take two minutes or more. It goes on when you leave this page."
                state.isBusy -> "This takes a few seconds, sometimes up to a minute. It goes on when you leave this page."
                else -> state.reply.ifBlank { if (state.done.isEmpty()) "The settings are as they were." else "This is different now:" }
            }
            Remark(text, Modifier.focusRequester(first).focusable())
        }
        if (state.isOnlyAnswer && state.reply.isNotBlank()) item {
            Remark("This is only an answer. All settings are as they were. If you wanted something changed, try it in other words.")
        }
        if (state.isNothingNew) item {
            Remark("It was set like this before, so nothing sounds different. If that was not enough, say how much more you want.")
        }
        items(state.inWords(settings)) {
            Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Tick()
                Text(it, style = MaterialTheme.typography.titleMedium)
            }
        }
        // The assistant should have said so too, but this must not depend on it, least of all when it gave no answer.
        if (trouble != null && (state.done.isNotEmpty() || state.problem != null)) item { Remark(trouble) }
        if (!settings.protection.enabled) item { Remark("The protection is switched off, so nothing is held down, whatever else is set.") }
        items(state.needAgreement) {
            ActionRow(it.inWords(settings), "Choose this if you agree. Sounds could then get louder than now.") {
                // This row is about to go away.
                first.requestFocus()
                onAgree(it)
            }
        }
        if (state.canBeUndone(settings)) item { ActionRow("Take it back", "Everything will be as it was before this wish.", onClick = onUndo) }
        if (state.problem != null) item {
            ActionRow("Try again") {
                first.requestFocus()
                onRepeat()
            }
        }
    }
}

/** A line to write in. The keyboard of the TV opens by itself. */
@Composable
fun WritePage(title: String, example: String, onDone: (String) -> Unit) {
    val text = rememberTextFieldState()
    val field = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val colors = MaterialTheme.colorScheme
    val letters = MaterialTheme.typography.bodyLarge
    LaunchedEffect(Unit) { field.requestFocus() }
    fun done() {
        val written = text.text.trim().toString()
        if (written.isEmpty()) return
        keyboard?.hide()
        onDone(written)
    }

    Page(title) {
        item {
            BasicTextField(
                state = text,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth().focusRequester(field),
                textStyle = letters.copy(color = colors.onSurface),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Send),
                onKeyboardAction = { done() },
                lineLimits = TextFieldLineLimits.SingleLine,
                cursorBrush = SolidColor(colors.primary),
                decorator = { line ->
                    Box(Modifier.fillMaxWidth().background(colors.surfaceVariant, RoundedCornerShape(12.dp)).padding(horizontal = 16.dp, vertical = 14.dp)) {
                        if (text.text.isEmpty()) Text(example, style = letters, color = colors.onSurfaceVariant)
                        line()
                    }
                },
            )
        }
        item { Remark("The keyboard has a key with a microphone, for saying it instead. If you cannot see the keyboard, press OK.") }
        item { ActionRow("Send it", onClick = ::done) }
    }
}
