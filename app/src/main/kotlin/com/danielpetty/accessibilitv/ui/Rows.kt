package com.danielpetty.accessibilitv.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ListItem
import androidx.tv.material3.ListItemDefaults
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.SelectableSurfaceDefaults
import androidx.tv.material3.Surface
import androidx.tv.material3.Switch
import androidx.tv.material3.Text

/** One page: a title, something that stays in view, and rows that scroll. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Page(title: String, pinned: (@Composable () -> Unit)? = null, rows: LazyListScope.() -> Unit) {
    val scrolling = with(LocalDensity.current) { remember(this) { InFullView(above = 100.dp.toPx(), below = 40.dp.toPx()) } }
    Column(Modifier.fillMaxSize().padding(top = 32.dp, start = 16.dp, end = 48.dp)) {
        Text(title, Modifier.padding(start = 16.dp, bottom = 12.dp), style = MaterialTheme.typography.headlineMedium)
        pinned?.invoke()
        CompositionLocalProvider(LocalBringIntoViewSpec provides scrolling) {
            LazyColumn(
                modifier = Modifier.fillMaxSize().focusRestorer(),
                contentPadding = PaddingValues(top = 8.dp, bottom = 40.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                content = rows,
            )
        }
    }
}

/** Scrolls no further than needed, but shows what belongs to a row above it, and stays clear of the edge that some TVs cut off. */
private class InFullView(private val above: Float, private val below: Float) : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
        val hiddenAbove = above - offset
        val hiddenBelow = offset + size + below - containerSize
        return when {
            hiddenAbove > 0 -> -hiddenAbove
            hiddenBelow > 0 -> hiddenBelow
            else -> 0f
        }
    }
}

/** Gives this row the focus once, when the page is shown again after the person left it from [here]. */
@Composable
fun <T> Modifier.wayBack(leftAt: MutableState<T?>, here: T): Modifier {
    val row = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        if (leftAt.value == here) {
            row.requestFocus()
            leftAt.value = null
        }
    }
    return focusRequester(row)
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
fun ActionRow(title: String, detail: String? = null, state: String? = null, done: Boolean = false, modifier: Modifier = Modifier, onClick: () -> Unit) {
    ListItem(
        selected = false,
        onClick = onClick,
        headlineContent = { Text(title) },
        supportingContent = detail?.let { { Text(it) } },
        trailingContent = state?.let {
            {
                Row(Modifier.padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (done) Tick()
                    Text(it)
                }
            }
        },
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
        trailingContent = { Switch(checked = on, onCheckedChange = null, modifier = Modifier.padding(start = 16.dp)) },
        scale = ListItemDefaults.scale(focusedScale = 1f),
        modifier = modifier.semantics {
            role = Role.Switch
            toggleableState = ToggleableState(on)
        },
    )
}

class Choice<out T>(val value: T, val label: String)

/** A question with a few answers next to each other. */
@Composable
fun <T> ChoiceRow(title: String, detail: String? = null, choices: List<Choice<T>>, chosen: T, onChoose: (T) -> Unit) {
    val current = remember { FocusRequester() }
    Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
        RowText(title, detail)
        // With large text, they may need a second line.
        FlowRow(
            modifier = Modifier.padding(top = 8.dp).focusRestorer(current).focusGroup().selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            choices.forEach { choice ->
                val isChosen = choice.value == chosen
                Pill(
                    text = choice.label,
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
        val now = show(value)
        Pill("\u2212", Modifier.readOut("$title: less", now)) { onChange((value - step).coerceIn(range)) }
        Text(now, Modifier.widthIn(min = 84.dp), textAlign = TextAlign.Center, style = MaterialTheme.typography.titleMedium)
        Pill("+", Modifier.readOut("$title: more", now)) { onChange((value + step).coerceIn(range)) }
    }
}

/** One of many, to go through with two buttons. After the last comes the first. The [width] is that of the longest label. */
@Composable
fun <T> PickRow(title: String, detail: String? = null, choices: List<Choice<T>>, chosen: T, width: Dp = 184.dp, onChoose: (T) -> Unit) {
    val index = choices.indexOfFirst { it.value == chosen }
    fun choose(by: Int) = onChoose(choices[if (index < 0) 0 else (index + by).mod(choices.size)].value)
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp).focusGroup(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        RowText(title, detail, Modifier.weight(1f).padding(end = 16.dp))
        val now = choices.getOrNull(index)?.label.orEmpty()
        Pill("\u2039", Modifier.readOut("$title: previous", now)) { choose(-1) }
        Text(now, Modifier.width(width), textAlign = TextAlign.Center, style = MaterialTheme.typography.titleMedium)
        Pill("\u203A", Modifier.readOut("$title: next", now)) { choose(1) }
    }
}

/** What a screen reader says about a button that changes [value]. It says the value again whenever that is a new one. */
private fun Modifier.readOut(what: String, value: String) = semantics {
    contentDescription = what
    stateDescription = value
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
        Row(
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // A colour alone would not tell everybody which one it is.
            if (selected) Tick()
            Text(text, style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
fun Tick() {
    val color = LocalContentColor.current
    Canvas(Modifier.size(width = 14.dp, height = 11.dp)) {
        val line = Path().apply {
            moveTo(0f, size.height * 0.55f)
            lineTo(size.width * 0.35f, size.height)
            lineTo(size.width, 0f)
        }
        drawPath(line, color, style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}
