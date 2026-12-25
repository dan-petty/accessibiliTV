package com.danielpetty.accessibilitv.core.assistant

import com.danielpetty.accessibilitv.core.guard.Headline
import com.danielpetty.accessibilitv.core.guard.Mood
import com.danielpetty.accessibilitv.core.settings.Settings
import com.danielpetty.accessibilitv.core.settings.meansTheSameAs
import com.danielpetty.accessibilitv.core.settings.withoutIdleRules
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Where a wish stands. */
data class WishState(
    val wish: String,
    val isBusy: Boolean = true,
    /** In the words of the assistant. */
    val reply: String = "",
    /** Every change that was made. */
    val done: List<SettingsChange> = emptyList(),
    /** What could let more sound through, and waits for the person to agree. */
    val needAgreement: List<SettingsChange> = emptyList(),
    val problem: WishProblem? = null,
    /** The settings before and after everything in [done]. */
    val before: Settings? = null,
    val after: Settings? = null,
) {
    /** How everything is set now that this has changed, each thing once. */
    fun inWords(settings: Settings): List<String> = done.flatMap { it.asSetIn(settings) }.distinct()

    /** Only while nothing else that a wish can change has been changed since. */
    fun canBeUndone(settings: Settings) = before != null && before != after && after?.withRestOf(settings) == settings

    /** Nothing came of the wish but words. A small language model now and then says that it has changed something when it has not. */
    val isOnlyAnswer get() = !isBusy && problem == null && done.isEmpty() && needAgreement.isEmpty()

    /** Everything in [done] was like that before. A small language model now and then picks a value that counts already. */
    val isNothingNew get() = done.isNotEmpty() && before != null && after != null && before.meansTheSameAs(after)
}

/**
 * Carries out the latest wish and keeps what became of it, so that nobody has to wait in front of the screen. Use it from one
 * thread only. [change] works like the update function of a flow: it may call its argument more than once, and the last call
 * counts.
 */
class Wishes(private val change: ((Settings) -> Settings) -> Unit) {
    private val latest = MutableStateFlow<WishState?>(null)
    private var working: Any? = null

    val state: StateFlow<WishState?> = latest.asStateFlow()

    /**
     * Hands the wish and the settings that it starts from to [ask], and makes the changes that are safe. An earlier wish that is
     * still being worked on is given up.
     *
     * When the person tries a wish [again] that has done something and then broke off, or says the same while it is still being
     * worked on, it starts from where it began then, so that "a little quieter" does not count twice. What it has done already
     * stays as it is all the time, because taking that back could let more sound through. Whoever says the same some time later
     * was not content with that, so then it starts from what is set now.
     */
    suspend fun fulfil(wish: String, again: Boolean = false, ask: suspend (Settings) -> WishOutcome) {
        val now = changed { it }
        val halfway = latest.value?.takeIf { it.wish == wish && (it.isBusy || again && it.problem != null) && it.canBeUndone(now) }
        val begun = WishState(wish, done = halfway?.done.orEmpty(), before = halfway?.before, after = halfway?.after)
        val mine = Any()
        working = mine
        latest.value = begun
        var outcome = WishOutcome("", emptyList(), emptyList(), WishProblem.INCOMPLETE_ANSWER)
        try {
            outcome = ask(begun.before?.withRestOf(now) ?: now)
        } finally {
            if (working === mine) latest.value = begun.with(outcome)
        }
    }

    private fun WishState.with(outcome: WishOutcome): WishState {
        val answered = copy(isBusy = false, reply = outcome.reply, needAgreement = outcome.needAgreement, problem = outcome.problem)
        if (outcome.changes.isEmpty()) return answered
        var edit = SafeEdit(Settings(), emptyList())
        val before = changed { now ->
            val next = now.makeSafely(outcome.changes)
            edit = next.copy(settings = next.settings.withoutIdleRules(now))
            edit.settings
        }
        return answered.with(outcome.changes - edit.needAgreement.toSet(), before, edit.settings).copy(needAgreement = edit.needAgreement + outcome.needAgreement)
    }

    /** The person agrees to one of the changes that could let more sound through. */
    fun agree(to: SettingsChange) {
        val wish = latest.value?.takeIf { to in it.needAgreement } ?: return
        var after = Settings()
        val before = changed { now -> to.applyTo(now).also { after = it } }
        latest.value = wish.with(listOf(to), before, after).copy(needAgreement = wish.needAgreement - to)
    }

    /** [changes] have led from the settings [before] to the settings [after]. */
    private fun WishState.with(changes: List<SettingsChange>, before: Settings, after: Settings) = copy(
        done = done + changes,
        // Undoing leads back to where the wish began, unless something else has been changed since.
        before = this.before?.withRestOf(before)?.takeIf { this.after?.withRestOf(before) == before } ?: before,
        after = after,
    )

    /** Puts everything back that the wish has changed, as long as nothing else has been changed since. Nobody works on it any more. */
    fun undo() {
        val wish = latest.value ?: return
        working = null
        changed { now -> wish.before?.withRestOf(now)?.takeIf { wish.canBeUndone(now) } ?: now }
        latest.value = null
    }

    /** Makes a change and returns the settings from before. */
    private fun changed(edit: (Settings) -> Settings): Settings {
        var before = Settings()
        change { now ->
            before = now
            edit(now)
        }
        return before
    }
}

/** No wish changes what is taken from [now] here. Somebody may choose a faster model, for example, and then go on with the wish. */
private fun Settings.withRestOf(now: Settings) = copy(assistant = now.assistant, hub = now.hub, learning = now.learning, adjustments = now.adjustments)

/** What has become of a wish, for the first thing on the screen. [atHome] says whether a computer in the home was asked. */
fun WishState.headline(atHome: Boolean): Headline {
    val asked = "\u201C$wish\u201D"
    val problem = problem
    return when {
        isBusy -> Headline(Mood.OFF, "One moment", asked)
        problem != null -> Headline(Mood.CARE, problem.title(atHome), problem.advice(atHome, changedSomething = done.isNotEmpty()))
        needAgreement.isNotEmpty() -> Headline(Mood.CARE, "Do you agree?", "This could let more sound through.")
        isNothingNew -> Headline(Mood.OFF, "It was like that already", asked)
        done.isNotEmpty() -> Headline(Mood.GOOD, "Done", asked)
        else -> Headline(Mood.OFF, "Nothing was changed", asked)
    }
}

internal fun WishProblem.title(atHome: Boolean): String {
    val who = if (atHome) "The computer in your home" else "Claude"
    return when (this) {
        WishProblem.DECLINED -> "$who did not want to answer that"
        WishProblem.INCOMPLETE_ANSWER, WishProblem.TOO_MANY_STEPS -> "The answer made no sense"
        WishProblem.NOT_REACHABLE -> "$who does not answer"
        WishProblem.TOO_SLOW -> "$who took too long"
        WishProblem.KEY_REFUSED -> if (atHome) "$who does not know this TV" else "Claude did not accept the key"
        WishProblem.LIMIT_REACHED -> if (atHome) "$who is busy" else "Claude is busy, or your account has reached its limit"
        WishProblem.REQUEST_REFUSED -> "$who turned the question down"
    }
}

internal fun WishProblem.advice(atHome: Boolean, changedSomething: Boolean = false): String {
    // Whether the protection works right now is not known here.
    val relief = "The protection does not depend on ${if (atHome) "it" else "Claude"}."
    return when (this) {
        WishProblem.DECLINED, WishProblem.INCOMPLETE_ANSWER, WishProblem.TOO_MANY_STEPS ->
            if (changedSomething) "Look at what is different now, or try it in other words." else "Try it in other words."
        WishProblem.NOT_REACHABLE -> if (atHome) "Is it switched on? $relief" else "Is the TV online? $relief"
        WishProblem.TOO_SLOW -> if (atHome) "Perhaps a smaller model is fast enough. $relief" else "Try it again later. $relief"
        WishProblem.KEY_REFUSED -> if (atHome) "Connect it again. $relief" else "Enter the key again. $relief"
        WishProblem.LIMIT_REACHED -> "Try it again later. $relief"
        WishProblem.REQUEST_REFUSED -> "Perhaps it does not have the model that is chosen here. $relief"
    }
}
