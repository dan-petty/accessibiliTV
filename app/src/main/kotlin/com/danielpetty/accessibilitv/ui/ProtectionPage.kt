package com.danielpetty.accessibilitv.ui

import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.danielpetty.accessibilitv.core.assistant.KnownApp
import com.danielpetty.accessibilitv.core.guard.GuardStatus
import com.danielpetty.accessibilitv.core.guard.Headline
import com.danielpetty.accessibilitv.core.guard.Mood
import com.danielpetty.accessibilitv.core.guard.headline
import com.danielpetty.accessibilitv.core.guard.inWords
import com.danielpetty.accessibilitv.core.guard.loudnessInWords
import com.danielpetty.accessibilitv.core.settings.AdAction
import com.danielpetty.accessibilitv.core.settings.MAX_REDUCTION_DB
import com.danielpetty.accessibilitv.core.settings.Protection
import com.danielpetty.accessibilitv.core.settings.QuietHours
import com.danielpetty.accessibilitv.core.settings.Settings
import com.danielpetty.accessibilitv.core.settings.Strength
import com.danielpetty.accessibilitv.core.settings.appsWithOtherAds
import com.danielpetty.accessibilitv.core.settings.appsWithOtherStrength
import com.danielpetty.accessibilitv.core.settings.namesInWords
import java.util.GregorianCalendar
import kotlin.math.roundToInt

/** [trouble] says why loud sounds may get through in the app that played last, which is [app]. */
@Composable
fun ProtectionPage(
    status: GuardStatus?,
    switchedOn: Boolean,
    app: String,
    settings: Settings,
    trouble: String? = null,
    isSaved: Boolean = true,
    /** The apps on this TV. */
    apps: List<KnownApp> = emptyList(),
    change: ((Settings) -> Settings) -> Unit,
) {
    val protection = settings.protection
    fun protect(edit: (Protection) -> Protection) = change { it.copy(protection = edit(it.protection)) }
    fun quiet(edit: (QuietHours) -> QuietHours) = change { it.copy(quietHours = edit(it.quietHours)) }
    val clock = DateFormat.getTimeFormat(LocalContext.current)
    fun time(minute: Int): String = clock.format(GregorianCalendar(2000, 0, 1, minute / 60, minute % 60).time)

    /** Names the [others], which a choice on this page does not reach. */
    fun String.butNotIn(others: Set<String>): String {
        val names = apps.filter { it.packageName in others }.map { it.label }
        return if (names.isEmpty()) this else "$this On the page \"Apps\", something else is set for ${names.namesInWords()}."
    }

    val headline = headline(status, switchedOn, app, isSaved)
    Page("Protection", pinned = { StatusCard(headline, status?.takeIf { switchedOn }?.loudnessInWords()) }) {
        // The film that somebody has just left may have been without protection, although all is well while nothing plays.
        if (trouble != null && headline.mood == Mood.GOOD && status?.playing == false) item { Remark(trouble) }
        item {
            SwitchRow("Hold loud sounds down", "In every app, as long as its sound goes through Android.", protection.enabled) { on -> protect { it.copy(enabled = on) } }
        }
        item {
            ChoiceRow("How firmly", protection.strength.inWords.butNotIn(settings.appsWithOtherStrength()), Strength.entries.map { Choice(it, it.label) }, protection.strength) { choice -> protect { it.copy(strength = choice) } }
        }
        item {
            StepRow("Extra care", "Holds loud sounds down further still.", protection.extraCareDb.roundToInt(), 0..Protection.MAX_EXTRA_CARE_DB.toInt(), 1, ::decibels) { db ->
                protect { it.copy(extraCareDb = db.toDouble()) }
            }
        }
        item {
            val learned = status?.takeIf { switchedOn && settings.learning.enabled }?.run { learned.inWords() }
            val detail = "Turns down before the loud parts of advertisements and jingles that it has heard before. Switching this off forgets them all."
            SwitchRow("Be ready for sounds that come again", listOfNotNull(detail, learned).joinToString(" "), settings.learning.enabled) { on ->
                change { it.copy(learning = it.learning.copy(enabled = on)) }
            }
        }
        item {
            StepRow("Lift quiet speech", "By up to this much, so that nobody has to turn the TV up. It only works while subtitles are on.", protection.liftQuietSpeechDb.roundToInt(), 0..Protection.MAX_LIFT_DB.toInt(), 1, ::decibels) { db ->
                protect { it.copy(liftQuietSpeechDb = db.toDouble()) }
            }
        }

        item { Heading("Advertisements") }
        item {
            val detail = "Some apps show it to other apps. In the others, advertisements are treated like everything else."
            ChoiceRow("When an advertisement plays", detail.butNotIn(settings.appsWithOtherAds()), AdAction.entries.map { Choice(it, it.label) }, settings.ads.action) { choice ->
                change { it.copy(ads = it.ads.copy(action = choice)) }
            }
        }
        if (settings.ads.action == AdAction.SOFTEN) item {
            StepRow("Turn advertisements down by", TEN_IS_HALF, settings.ads.softenDb.roundToInt(), REDUCTION, 2, ::decibels) { db ->
                change { it.copy(ads = it.ads.copy(softenDb = db.toDouble())) }
            }
        }

        item { Heading("Quiet hours") }
        item {
            SwitchRow("Quieter at certain hours", "Turns everything down a little more, for example at night.", settings.quietHours.enabled) { on -> quiet { it.copy(enabled = on) } }
        }
        if (settings.quietHours.enabled) {
            item { StepRow("From", null, settings.quietHours.startMinute, MINUTES, HALF_AN_HOUR, ::time) { start -> quiet { it.copy(startMinute = start) } } }
            item { StepRow("Until", null, settings.quietHours.endMinute, MINUTES, HALF_AN_HOUR, ::time) { end -> quiet { it.copy(endMinute = end) } } }
            item { StepRow("Turn everything down by", TEN_IS_HALF, settings.quietHours.softenDb.roundToInt(), REDUCTION, 2, ::decibels) { db -> quiet { it.copy(softenDb = db.toDouble()) } } }
        }

        item { Heading("When sound gets past the protection") }
        item {
            StepRow("Turn the TV itself down by", "For as long as an app plays such sound, or shows a channel or HDMI input of the TV, and never louder than your own choice afterwards. If you turn the TV back up, it usually stays like that in the same app for twelve hours.", protection.lowerUnprotectedDb.roundToInt(), REDUCTION, 2, ::decibels) { db ->
                protect { it.copy(lowerUnprotectedDb = db.toDouble()) }
            }
        }
    }
}

/** What the guard says about itself. */
@Composable
fun StatusCard(headline: Headline, loudness: String?) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp)
            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(16.dp))
            .heightIn(min = 118.dp)
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        Box(Modifier.size(20.dp).background(headline.mood.color, CircleShape))
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            // Read out when it changes. The loudness changes all the time, so it is not.
            Text(headline.title, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, headline.mood.color, style = MaterialTheme.typography.titleLarge)
            Text(headline.detail, style = MaterialTheme.typography.bodyMedium)
            if (loudness != null) Text(loudness, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

val Strength.label: String
    get() = when (this) {
        Strength.GENTLE -> "Gentle"
        Strength.STANDARD -> "Standard"
        Strength.STRONG -> "Strong"
    }

private val Strength.inWords: String
    get() = when (this) {
        Strength.GENTLE -> "Keeps most of the drama. Sudden sounds can still stand out."
        Strength.STANDARD -> "Sudden sounds come out a little louder than speech."
        Strength.STRONG -> "Keeps everything close to the level of speech."
    }

val AdAction.label: String
    get() = when (this) {
        AdAction.LEAVE -> "Do nothing special"
        AdAction.SOFTEN -> "Turn down"
        AdAction.MUTE -> "Mute"
    }

internal val REDUCTION = 0..MAX_REDUCTION_DB.toInt()
internal const val TEN_IS_HALF = "10 dB sounds about half as loud."
private const val HALF_AN_HOUR = 30
private val MINUTES = 0..24 * 60 - HALF_AN_HOUR

internal fun decibels(value: Int) = "$value dB"
