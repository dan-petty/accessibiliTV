package com.danielpetty.accessibilitv.ui

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ListItem
import androidx.tv.material3.ListItemDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.SelectableSurfaceDefaults
import androidx.tv.material3.Surface
import androidx.tv.material3.Switch
import androidx.tv.material3.Text

/** One page: a title, something that stays in view, and rows that scroll. */
@Composable
fun Page(title: String, pinned: (@Composable () -> Unit)? = null, rows: LazyListScope.() -> Unit) {
    Column(Modifier.fillMaxSize().padding(top = 32.dp, start = 16.dp, end = 48.dp)) {
        Text(title, Modifier.padding(start = 16.dp, bottom = 12.dp), style = MaterialTheme.typography.headlineMedium)
        pinned?.invoke()
        LazyColumn(
            modifier = Modifier.fillMaxSize().focusRestorer(),
            contentPadding = PaddingValues(top = 8.dp, bottom = 40.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            content = rows,
        )
    }
}

/** Text between rows. */
@Composable
fun Remark(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier.padding(horizontal = 16.dp, vertical = 8.dp).widthIn(max = 640.dp),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
fun Heading(text: String) {
    Text(text, Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp), style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary)
}

@Composable
fun ActionRow(title: String, detail: String? = null, state: String? = null, modifier: Modifier = Modifier, onClick: () -> Unit) {
    ListItem(
        selected = false,
        onClick = onClick,
        headlineContent = { Text(title) },
        supportingContent = detail?.let { { Text(it) } },
        trailingContent = state?.let { { Text(it) } },
        scale = ListItemDefaults.scale(focusedScale = 1f),
        modifier = modifier,
    )
}

@Composable
fun SwitchRow(title: String, detail: String? = null, on: Boolean, modifier: Modifier = Modifier, onChange: (Boolean) -> Unit) {
    ListItem(
        selected = false,
        onClick = { onChange(!on) },
        headlineContent = { Text(title) },
        supportingContent = detail?.let { { Text(it) } },
        trailingContent = { Switch(checked = on, onCheckedChange = null) },
        scale = ListItemDefaults.scale(focusedScale = 1f),
        modifier = modifier.semantics {
            role = Role.Switch
            toggleableState = ToggleableState(on)
        },
    )
}

class Choice<T>(val value: T, val label: String)

/** A question with a few answers next to each other. */
@Composable
fun <T> ChoiceRow(title: String, detail: String? = null, choices: List<Choice<T>>, chosen: T, onChoose: (T) -> Unit) {
    val current = remember { FocusRequester() }
    Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
        RowText(title, detail)
        Row(
            modifier = Modifier.padding(top = 8.dp).focusRestorer(current).focusGroup().selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            choices.forEach { choice ->
                val isChosen = choice.value == chosen
                Pill(
                    // A colour alone would not tell everybody which one it is.
                    text = if (isChosen) "\u2713 ${choice.label}" else choice.label,
                    selected = isChosen,
                    modifier = if (isChosen) Modifier.focusRequester(current) else Modifier,
                    onClick = { onChoose(choice.value) },
                )
            }
        }
    }
}

/** A number that goes up and down in steps. It stays put at either end, so the focus does not jump away. */
@Composable
fun StepRow(title: String, detail: String? = null, value: Int, range: IntRange, step: Int, show: (Int) -> String, onChange: (Int) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp).focusGroup(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        RowText(title, detail, Modifier.weight(1f).padding(end = 16.dp))
        Pill("\u2212", Modifier.semantics { contentDescription = "$title: less" }) { onChange((value - step).coerceIn(range)) }
        Text(show(value), Modifier.widthIn(min = 84.dp), textAlign = TextAlign.Center, style = MaterialTheme.typography.titleMedium)
        Pill("+", Modifier.semantics { contentDescription = "$title: more" }) { onChange((value + step).coerceIn(range)) }
    }
}

@Composable
private fun RowText(title: String, detail: String?, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun Pill(text: String, modifier: Modifier = Modifier, selected: Boolean = false, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        selected = selected,
        onClick = onClick,
        modifier = modifier,
        shape = SelectableSurfaceDefaults.shape(RoundedCornerShape(50)),
        colors = SelectableSurfaceDefaults.colors(
            containerColor = colors.surfaceVariant,
            contentColor = colors.onSurface,
            focusedContainerColor = colors.inverseSurface,
            focusedContentColor = colors.inverseOnSurface,
            pressedContainerColor = colors.inverseSurface,
            pressedContentColor = colors.inverseOnSurface,
            selectedContainerColor = colors.primaryContainer,
            selectedContentColor = colors.onPrimaryContainer,
            focusedSelectedContainerColor = colors.primary,
            focusedSelectedContentColor = colors.onPrimary,
            pressedSelectedContainerColor = colors.primary,
            pressedSelectedContentColor = colors.onPrimary,
        ),
        scale = SelectableSurfaceDefaults.scale(focusedScale = 1f, focusedSelectedScale = 1f),
    ) {
        Text(text, Modifier.padding(horizontal = 20.dp, vertical = 9.dp), style = MaterialTheme.typography.labelLarge)
    }
}
