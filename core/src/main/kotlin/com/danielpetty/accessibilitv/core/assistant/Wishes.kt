package com.danielpetty.accessibilitv.core.assistant

import com.danielpetty.accessibilitv.core.guard.Headline
import com.danielpetty.accessibilitv.core.guard.Mood
import com.danielpetty.accessibilitv.core.settings.Settings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Where a wish stands. */
data class WishState(
    val wish: String,
    val isBusy: Boolean = true,
    /** In the words of the assistant. */
    val reply: String = "",
    /** What has been changed, in the words of the TV. */
    val done: List<String> = emptyList(),
    /** What could let more sound through, and waits for the person to agree. */
    val needAgreement: List<SettingsChange> = emptyList(),
    val problem: WishProblem? = null,
    /** The settings before and after everything in [done]. */
    val before: Settings? = null,
    val after: Settings? = null,
) {
    /** Only while nothing else has been changed since. */
    fun canBeUndone(settings: Settings) = before != null && after == settings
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
     * Hands the wish to [ask] and makes the changes that are safe. An earlier wish that is still being worked on is given up.
     * When the same wish broke off halfway before, it starts again from where it began then.
     */
    suspend fun fulfil(wish: String, ask: suspend () -> WishOutcome) {
        if (latest.value?.let { it.wish == wish && it.problem != null } == true) undo()
        val mine = Any()
        working = mine
        latest.value = WishState(wish)
        var outcome: WishOutcome? = null
        try {
            outcome = ask()
        } finally {
            if (working === mine) {
                latest.value = outcome?.let { WishState(wish).with(it) } ?: WishState(wish, isBusy = false, problem = WishProblem.INCOMPLETE_ANSWER)
            }
        }
    }

    private fun WishState.with(outcome: WishOutcome): WishState {
        val answered = copy(isBusy = false, reply = outcome.reply, needAgreement = outcome.needAgreement, problem = outcome.problem)
        if (outcome.changes.isEmpty()) return answered
        var edit = SafeEdit(Settings(), emptyList())
        val before = changed { now -> now.makeSafely(outcome.changes).also { edit = it }.settings }
        return answered.copy(
            done = (outcome.changes - edit.needAgreement.toSet()).map { it.summary },
            needAgreement = edit.needAgreement + outcome.needAgreement,
            before = before,
            after = edit.settings,
        )
    }

    /** The person agrees to one of the changes that could let more sound through. */
    fun agree(to: SettingsChange) {
        val wish = latest.value?.takeIf { to in it.needAgreement } ?: return
        var after = Settings()
        val before = changed { now -> to.applyTo(now).also { after = it } }
        latest.value = wish.copy(
            done = wish.done + to.summary,
            needAgreement = wish.needAgreement - to,
            // Undoing leads back to where the wish began, unless something else has been changed since.
            before = if (wish.after == before) wish.before else before,
            after = after,
        )
    }

    /** Puts everything back that the wish has changed, as long as nothing else has been changed since. */
    fun undo() {
        val wish = latest.value ?: return
        changed { now -> wish.before.takeIf { wish.canBeUndone(now) } ?: now }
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

/** What has become of a wish, for the first thing on the screen. [atHome] says whether a computer in the home was asked. */
fun WishState.headline(atHome: Boolean): Headline {
    val asked = "\u201C$wish\u201D"
    val problem = problem
    return when {
        isBusy -> Headline(Mood.OFF, "One moment", asked)
        problem != null -> Headline(Mood.CARE, problem.title(atHome), problem.advice(atHome, changedSomething = done.isNotEmpty()))
        needAgreement.isNotEmpty() -> Headline(Mood.CARE, "Do you agree?", "This could let more sound through.")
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

internal fun WishProblem.advice(atHome: Boolean, changedSomething: Boolean = false): String = when (this) {
    WishProblem.DECLINED, WishProblem.INCOMPLETE_ANSWER, WishProblem.TOO_MANY_STEPS ->
        if (changedSomething) "Look at what is different now, or try it in other words." else "Try it in other words. The protection works as before."
    WishProblem.NOT_REACHABLE -> if (atHome) "Is it switched on? The protection works without it." else "Is the TV online? The protection works without it."
    WishProblem.TOO_SLOW -> if (atHome) "Perhaps a smaller model is fast enough. The protection works without it." else "Try it again later. The protection works without it."
    WishProblem.KEY_REFUSED -> if (atHome) "Connect it again. The protection works without it." else "Enter the key again. The protection works without it."
    WishProblem.LIMIT_REACHED -> "Try it again later. The protection works without it."
    WishProblem.REQUEST_REFUSED -> "Perhaps it does not have the model that is chosen here. The protection works without it."
}
