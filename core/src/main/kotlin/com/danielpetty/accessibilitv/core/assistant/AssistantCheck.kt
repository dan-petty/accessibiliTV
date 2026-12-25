package com.danielpetty.accessibilitv.core.assistant

import com.danielpetty.accessibilitv.core.guard.Headline
import com.danielpetty.accessibilitv.core.guard.Mood
import com.danielpetty.accessibilitv.core.settings.AssistantProvider

/** A language model that can be chosen by its [id]. */
data class OfferedModel(val id: String, val name: String)

/** What came out when the assistant was last asked which models it has. This also shows whether it can be reached at all. */
data class AssistantCheck(val models: List<OfferedModel> = emptyList(), val problem: WishProblem? = null)

/**
 * Says who helps, and whether that works. [isSetUp] is false while a key or an address is missing, [check] is null until the
 * assistant has answered, and [model] is the one that is in use.
 */
fun assistantHeadline(provider: AssistantProvider, isSetUp: Boolean, check: AssistantCheck?, model: OfferedModel?): Headline {
    val atHome = provider == AssistantProvider.HOME_SERVER
    val who = if (atHome) "The computer in your home" else "Claude"
    val problem = check?.problem
    return when {
        provider == AssistantProvider.OFF ->
            Headline(Mood.OFF, "Nobody helps yet", "The protection does not depend on an assistant. With one, you can say in your own words what should be quieter.")
        !isSetUp && atHome -> Headline(Mood.CARE, "No computer is connected yet", "Connect one on the page \"Home computer\".")
        !isSetUp -> Headline(Mood.CARE, "Claude needs a key", "You can enter it with your phone.")
        check == null -> Headline(Mood.OFF, "One moment", if (atHome) "Asking the computer in your home." else "Asking Claude.")
        problem != null -> Headline(Mood.CARE, problem.title(atHome), problem.advice(atHome))
        check.models.isEmpty() -> Headline(Mood.CARE, "$who has no language model", "The protection does not depend on it.")
        model == null -> Headline(Mood.CARE, "The chosen model is not there any more", "Choose another one below.")
        else -> Headline(Mood.GOOD, "$who is ready", model.name)
    }
}
