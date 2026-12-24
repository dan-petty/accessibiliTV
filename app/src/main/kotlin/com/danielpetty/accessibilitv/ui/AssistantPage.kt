package com.danielpetty.accessibilitv.ui

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import com.danielpetty.accessibilitv.connect.Helpers
import com.danielpetty.accessibilitv.core.assistant.AssistantCheck
import com.danielpetty.accessibilitv.core.assistant.OfferedModel
import com.danielpetty.accessibilitv.core.assistant.WishState
import com.danielpetty.accessibilitv.core.assistant.assistantHeadline
import com.danielpetty.accessibilitv.core.assistant.headline
import com.danielpetty.accessibilitv.core.settings.Adjustment
import com.danielpetty.accessibilitv.core.settings.Assistant
import com.danielpetty.accessibilitv.core.settings.AssistantProvider
import com.danielpetty.accessibilitv.core.settings.Settings
import kotlin.math.roundToInt

/** Wishes in plain words, and what the assistant holds down by itself. */
@Composable
fun AssistantPage(
    settings: Settings,
    helpers: Helpers,
    check: AssistantCheck?,
    wish: WishState?,
    label: (String) -> String,
    onWish: (String) -> Unit,
    onOpen: (String) -> Unit,
    change: ((Settings) -> Settings) -> Unit,
) {
    val focus = LocalFocusManager.current
    val leftAt = rememberSaveable { mutableStateOf<String?>(null) }
    fun open(page: String) {
        leftAt.value = page
        onOpen(page)
    }

    Page("Assistant", pinned = { AssistantCard(settings.assistant, helpers, check) }) {
        if (helpers.hasAssistant) {
            item { ActionRow("Say what should be different", "In your own words, in any language.", modifier = Modifier.wayBack(leftAt, Extra.WRITE_WISH)) { open(Extra.WRITE_WISH) } }
            item { ActionRow("Write it on your phone", modifier = Modifier.wayBack(leftAt, Extra.PHONE_WISH)) { open(Extra.PHONE_WISH) } }
            item { Suggestions(leftAt, onWish) }
            if (wish != null) item {
                val title = wish.headline(atHome = settings.assistant.provider == AssistantProvider.HOME_SERVER).title
                ActionRow("Your latest wish: \u201C${wish.wish}\u201D", title, modifier = Modifier.wayBack(leftAt, Extra.WISH)) { open(Extra.WISH) }
            }

            item { Heading("By itself") }
            item {
                SwitchRow(
                    "Hold down further what keeps getting through",
                    "Every few hours, the assistant looks at the list of loud moments. It can turn an app or its advertisements down a little more, but never up.",
                    settings.learning.adjustItself,
                ) { on -> change { it.copy(learning = it.learning.copy(adjustItself = on)) } }
            }
            items(settings.adjustments) { adjustment ->
                ActionRow(adjustment.title(label), "${adjustment.reason} Choose this to take it back.".trim(), "${decibels(adjustment.db.roundToInt())} less") {
                    // This row is about to go away.
                    focus.moveFocus(FocusDirection.Up)
                    change { it.copy(adjustments = it.adjustments - adjustment) }
                }
            }
            item { Heading("Who helps") }
        }
        item {
            ActionRow("Choose who helps", "Claude, or a computer in your home.", settings.assistant.provider.label, modifier = Modifier.wayBack(leftAt, Extra.HELPER)) { open(Extra.HELPER) }
        }
    }
}

/** Ready-made wishes, side by side. The arrow keys lead to the left ones first, and not to those closest to the middle of the screen. */
@Composable
private fun Suggestions(leftAt: MutableState<String?>, onWish: (String) -> Unit) {
    val rows = SUGGESTIONS.chunked(2)
    val left = remember { rows.map { FocusRequester() } }
    Column(
        modifier = Modifier
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .focusProperties {
                onEnter = {
                    when (requestedFocusDirection) {
                        FocusDirection.Down -> left.first().requestFocus()
                        FocusDirection.Up -> left.last().requestFocus()
                    }
                }
            }
            .focusGroup(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        rows.forEachIndexed { index, row ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                for (wish in row) {
                    val place = if (wish == row.first()) Modifier.focusRequester(left[index]) else Modifier
                    Pill("\u201C$wish\u201D", place.wayBack(leftAt, wish)) {
                        leftAt.value = wish
                        onWish(wish)
                    }
                }
            }
        }
    }
}

/** Who the assistant is. */
@Composable
fun HelperPage(
    settings: Settings,
    helpers: Helpers,
    check: AssistantCheck?,
    hasClaudeKey: Boolean,
    /** The TV was asked to forget the key and could not. */
    keyStays: Boolean,
    onOpen: (String) -> Unit,
    onForgetKey: () -> Unit,
    onCheck: () -> Unit,
    change: ((Settings) -> Settings) -> Unit,
) {
    val focus = LocalFocusManager.current
    val leftAt = rememberSaveable { mutableStateOf<String?>(null) }
    val models = check?.models.orEmpty()
    fun open(page: String) {
        leftAt.value = page
        onOpen(page)
    }
    fun edit(how: (Assistant) -> Assistant) = change { it.copy(assistant = how(it.assistant)) }

    Page("Who helps", pinned = { AssistantCard(settings.assistant, helpers, check) }) {
        item {
            val providers = AssistantProvider.entries.map { Choice(it, it.label) }
            ChoiceRow("Who the assistant is", settings.assistant.provider.inWords, providers, settings.assistant.provider) { provider -> edit { it.from(provider) } }
        }
        when (settings.assistant.provider) {
            AssistantProvider.OFF -> Unit
            AssistantProvider.CLAUDE -> {
                item {
                    ActionRow(
                        if (hasClaudeKey) "Change the key" else "Enter a key with your phone",
                        "You can make one at platform.claude.com, for an account of your own.",
                        if (hasClaudeKey) "Saved" else null,
                        done = hasClaudeKey,
                        modifier = Modifier.wayBack(leftAt, Extra.PHONE_KEY),
                    ) { open(Extra.PHONE_KEY) }
                }
                if (hasClaudeKey) item {
                    ActionRow("Forget the key", if (keyStays) KEY_STAYS else null) {
                        // This row is about to go away.
                        focus.moveFocus(FocusDirection.Up)
                        onForgetKey()
                    }
                }
            }
            AssistantProvider.HOME_SERVER -> item {
                ActionRow(
                    "Where the model is",
                    "LocalAI listens on port 8081 and Ollama on port 11434.",
                    "Port ${settings.hub.modelPort}",
                    modifier = Modifier.wayBack(leftAt, Extra.PHONE_MODEL),
                ) { open(Extra.PHONE_MODEL) }
            }
        }
        if (helpers.hasAssistant) item { ActionRow("Check the connection again", onClick = onCheck) }
        if (models.size > 1) {
            item { ModelRow("Model for wishes", null, models, helpers.inUse(models)) { id -> edit { it.copy(model = id) } } }
            item { ModelRow("Model for subtitles", "Repairs and translates lines while you watch, so a small and quick one is best.", models, helpers.inUseForSubtitles(models)) { id -> edit { it.copy(captionModel = id) } } }
        }
    }
}

@Composable
private fun AssistantCard(assistant: Assistant, helpers: Helpers, check: AssistantCheck?) =
    StatusCard(assistantHeadline(assistant.provider, helpers.hasAssistant, check, check?.let { helpers.inUse(it.models) }), null)

@Composable
private fun ModelRow(title: String, detail: String?, models: List<OfferedModel>, inUse: OfferedModel?, onChoose: (String) -> Unit) =
    PickRow(title, detail, models.map { Choice(it.id, it.name) }, inUse?.id, width = 260.dp) { id -> if (id != null) onChoose(id) }

private fun Adjustment.title(label: (String) -> String) = if (onlyAds) "${label(app)}, only advertisements" else label(app)

private val AssistantProvider.label: String
    get() = when (this) {
        AssistantProvider.OFF -> "Nobody"
        AssistantProvider.CLAUDE -> "Claude"
        AssistantProvider.HOME_SERVER -> "A computer at home"
    }

private val AssistantProvider.inWords: String
    get() = when (this) {
        AssistantProvider.OFF -> "The protection never needs an assistant."
        AssistantProvider.CLAUDE -> "It answers over the internet, and Anthropic bills your account for what is used."
        AssistantProvider.HOME_SERVER -> "A language model on the computer that is connected under \"Home computer\". Nothing leaves your home."
    }

private val SUGGESTIONS = listOf("Advertisements are too loud", "Explosions are too loud", "Voices are too quiet", "Quieter after 9 in the evening")
