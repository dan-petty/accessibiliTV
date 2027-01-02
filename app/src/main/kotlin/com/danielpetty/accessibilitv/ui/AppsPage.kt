package com.danielpetty.accessibilitv.ui

import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import com.danielpetty.accessibilitv.core.ads.AdHintTracker
import com.danielpetty.accessibilitv.core.assistant.KnownApp
import com.danielpetty.accessibilitv.core.guard.GuardMemory
import com.danielpetty.accessibilitv.core.settings.AdAction
import com.danielpetty.accessibilitv.core.settings.AdHandling
import com.danielpetty.accessibilitv.core.settings.AppRule
import com.danielpetty.accessibilitv.core.settings.Settings
import com.danielpetty.accessibilitv.core.settings.Strength
import kotlin.math.roundToInt

@Composable
fun AppsPage(
    apps: List<KnownApp>,
    settings: Settings,
    findings: GuardMemory,
    output: String?,
    /** The guard finds out by itself where the sound of an app goes. */
    asksAndroid: Boolean,
    onOpen: (KnownApp) -> Unit,
) {
    val leftAt = rememberSaveable { mutableStateOf<String?>(null) }
    Page("Apps") {
        item {
            val how = if (asksAndroid) "Play something in an app for a few minutes, and this list shows how it is there." else "A sound check shows which ones do."
            Remark("Some apps hand their sound straight to the TV or soundbar, where nothing can hold it down. $how")
        }
        items(apps, key = { it.packageName }) { app ->
            val rule = settings.apps[app.packageName]
            ActionRow(
                title = app.label,
                detail = if (rule == null) null else "Has settings of its own",
                state = checkResult(findings, app.packageName, output),
                modifier = Modifier.wayBack(leftAt, app.packageName),
            ) {
                leftAt.value = app.packageName
                onOpen(app)
            }
        }
    }
}

@Composable
fun AppPage(
    app: KnownApp,
    rule: AppRule?,
    /** What happens to advertisements in apps without a rule for that. */
    ads: AdHandling,
    findings: GuardMemory,
    /** Where the sound goes right now, or null when the guard does not run. */
    output: String?,
    canCheck: Boolean,
    onRule: (AppRule?) -> Unit,
    onCheck: () -> Unit,
    onAdBreaks: (Boolean?) -> Unit,
    onForget: () -> Unit,
) {
    val name = app.packageName
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { first.requestFocus() }
    fun edit(change: (AppRule) -> AppRule) = onRule(change(rule ?: AppRule()).takeIf { it != AppRule() })

    Page(app.label) {
        item {
            ActionRow(
                title = "Check the sound",
                detail = if (canCheck) {
                    "${app.label} opens. Play something with steady sound there. The sound goes off for three seconds, and the TV asks whether you heard that."
                } else {
                    "The protection has to run first."
                },
                state = checkResult(findings, name, output),
                modifier = Modifier.focusRequester(first),
                onClick = { if (canCheck) onCheck() },
            )
        }
        item {
            ChoiceRow("How firmly loud sounds are held down here", null, listOf(Choice<Strength?>(null, AS_EVERYWHERE)) + Strength.entries.map { Choice(it, it.label) }, rule?.strength) { choice ->
                edit { it.copy(strength = choice) }
            }
        }
        item { StepRow("Turn this app down by", TEN_IS_HALF, (rule?.softenDb ?: 0.0).roundToInt(), REDUCTION, 2, ::decibels) { db -> edit { it.copy(softenDb = db.toDouble()) } } }
        if (AdHintTracker.mayFindAdsIn(name)) {
            item {
                ChoiceRow("When an advertisement plays here", null, listOf(Choice<AdAction?>(null, AS_EVERYWHERE)) + AdAction.entries.map { Choice(it, it.label) }, rule?.adAction) { choice ->
                    edit { it.copy(adAction = choice, adSoftenDb = it.adSoftenDb.takeIf { choice != null }) }
                }
            }
            if (rule?.adAction == AdAction.SOFTEN) item {
                StepRow("Turn its advertisements down by", TEN_IS_HALF, (rule.adSoftenDb ?: ads.softenDb).roundToInt(), REDUCTION, 2, ::decibels) { db -> edit { it.copy(adSoftenDb = db.toDouble()) } }
            }
            item {
                ChoiceRow(
                    title = "Are there advertisements that you cannot wind forward?",
                    detail = "If so, the TV takes it for an advertisement whenever winding is not possible in this app.",
                    choices = listOf(Choice(null, "Find out"), Choice(true, "Yes"), Choice(false, "No")),
                    chosen = findings.adPatterns[name]?.confirmed,
                    onChoose = onAdBreaks,
                )
            }
        } else {
            item { Remark("This app gives no sign of its advertisements, so nobody can tell them from the programme. They are held down like everything else.") }
        }
        item {
            ActionRow(
                "Start over with this app",
                "Forgets where its sound goes, how loud it usually is, that you turned the volume back up in it, and your answer about its advertisements. Everything else that you chose stays.",
            ) { onForget() }
        }
    }
}

/** Some apps of a TV play channels from the internet themselves, and also show those from the antenna, which take another way. */
private fun checkResult(findings: GuardMemory, app: String, output: String?): String {
    val goesThrough = listOf(false, true).mapNotNull { isInput -> output?.let { findings.goesThrough(app, it, isInput) } }
    return when {
        goesThrough.isEmpty() -> "Not checked yet"
        goesThrough.all { it } -> "Goes through the protection"
        goesThrough.none { it } -> "Goes past the protection"
        else -> "Some of it goes past the protection"
    }
}

private const val AS_EVERYWHERE = "As everywhere"
