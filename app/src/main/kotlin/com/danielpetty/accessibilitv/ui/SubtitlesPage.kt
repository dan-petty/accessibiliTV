package com.danielpetty.accessibilitv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import com.danielpetty.accessibilitv.core.settings.CaptionPace
import com.danielpetty.accessibilitv.core.settings.Settings
import com.danielpetty.accessibilitv.core.settings.Subtitles
import com.danielpetty.accessibilitv.core.subtitle.CaptionStatus
import com.danielpetty.accessibilitv.core.subtitle.LANGUAGES
import com.danielpetty.accessibilitv.core.subtitle.captionHeadline
import com.danielpetty.accessibilitv.core.subtitle.careInWords
import com.danielpetty.accessibilitv.core.subtitle.languageName
import com.danielpetty.accessibilitv.guard.Overlay
import kotlin.math.roundToInt

@Composable
fun SubtitlesPage(
    status: CaptionStatus,
    guardRuns: Boolean,
    /** Somebody who can repair and translate has been set up. */
    hasAssistant: Boolean,
    surroundOff: Boolean,
    settings: Settings,
    app: (String) -> String,
    onAsk: () -> Unit,
    onSurround: () -> Unit,
    change: ((Settings) -> Settings) -> Unit,
) {
    val focus = LocalFocusManager.current
    val subtitles = settings.subtitles
    fun edit(how: (Subtitles) -> Subtitles) = change { it.copy(subtitles = how(it.subtitles)) }

    Page("Subtitles", pinned = { StatusCard(captionHeadline(status, subtitles, guardRuns, app), if (subtitles.enabled) careInWords(status, subtitles, hasAssistant) else null) }) {
        item {
            SwitchRow("Show what is said", "In every app that lets others hear its sound. Many paid streaming services do not.", subtitles.enabled) { on -> edit { it.copy(enabled = on) } }
        }
        if (subtitles.enabled && !status.isRunning) item {
            ActionRow("Give the permission", "Android asks whether this app may record the screen. It only takes the sound and never looks at the picture.") {
                // This row is about to go away.
                focus.moveFocus(FocusDirection.Up)
                onAsk()
            }
        }
        if (subtitles.enabled && !surroundOff) item { SurroundRow(onSurround) }
        item {
            ChoiceRow(
                title = "How they appear",
                detail = if (subtitles.pace == CaptionPace.LIVE) "Word by word, as it is said." else "One line at a time, once it has been said.",
                choices = listOf(Choice(CaptionPace.LIVE, "At once"), Choice(CaptionPace.CALM, "Calmly")),
                chosen = subtitles.pace,
            ) { pace -> edit { it.copy(pace = pace) } }
        }
        item {
            PickRow("Spoken language", "The TV itself only understands English. A computer in your home can know the others.", languages(subtitles.speechLanguage), subtitles.speechLanguage) { tag ->
                edit { it.copy(speechLanguage = tag) }
            }
        }
        item {
            val choices = listOf(Choice(null, "Off")) + languages(subtitles.translateTo)
            PickRow("Translate into", "Takes an assistant. Lines then appear once they have been said.", choices, subtitles.translateTo) { tag ->
                edit { it.copy(translateTo = tag) }
            }
        }
        if (subtitles.pace == CaptionPace.CALM && subtitles.translateTo == null) item {
            SwitchRow("Repair misheard words", "An assistant looks over each line before it appears.", subtitles.polish) { on -> edit { it.copy(polish = on) } }
        }
        item {
            SwitchRow("Say what loud sounds are", "For example [siren]. It takes a computer in your home that listens to them.", subtitles.describeSounds) { on ->
                edit { it.copy(describeSounds = on) }
            }
        }

        item { Heading("Look") }
        item { Sample(subtitles) }
        item {
            StepRow("Size", null, percent(subtitles.textScale), 75..200, 25, { "$it %" }) { size -> edit { it.copy(textScale = size / 100.0) } }
        }
        item {
            StepRow("Dark background", null, percent(subtitles.backgroundOpacity), 0..100, 25, { "$it %" }) { dark -> edit { it.copy(backgroundOpacity = dark / 100.0) } }
        }
        item {
            ChoiceRow("Place", null, listOf(Choice(false, "At the bottom"), Choice(true, "At the top")), subtitles.atTop) { top -> edit { it.copy(atTop = top) } }
        }
    }
}

/** What subtitles look like over a bright picture, in their true size. */
@Composable
private fun Sample(style: Subtitles) {
    val size = with(LocalDensity.current) { (LocalConfiguration.current.screenHeightDp.dp * Overlay.TEXT_HEIGHT * style.textScale.toFloat()).toSp() }
    Box(
        Modifier.padding(horizontal = 16.dp).fillMaxWidth().height(76.dp).background(Brush.horizontalGradient(listOf(Color(0xFF5B7C99), Color(0xFFD9C7A3))), RoundedCornerShape(12.dp)),
        contentAlignment = Alignment.Center,
    ) {
        Text("This is what is said", Modifier.background(Color.Black.copy(alpha = style.backgroundOpacity.toFloat())).padding(horizontal = 8.dp), Color.White, size)
    }
}

/** The list to choose from, and what somebody has chosen in another way. */
private fun languages(chosen: String?): List<Choice<String>> =
    (LANGUAGES.map { it.tag } + listOfNotNull(chosen)).distinct().map { Choice(it, languageName(it)) }

private fun percent(share: Double) = (share * 100).roundToInt()
