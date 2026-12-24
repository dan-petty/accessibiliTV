package com.danielpetty.accessibilitv.core.assistant

import com.danielpetty.accessibilitv.core.guard.Mood
import com.danielpetty.accessibilitv.core.settings.AssistantProvider
import kotlin.test.Test
import kotlin.test.assertEquals

class AssistantCheckTest {
    private val opus = OfferedModel("claude-opus-5-6", "Claude Opus 5.6")

    @Test
    fun `it is ready only after it has answered with the model that is in use`() {
        fun headline(provider: AssistantProvider, isSetUp: Boolean, check: AssistantCheck?, model: OfferedModel? = null) =
            assistantHeadline(provider, isSetUp, check, model).let { it.mood to it.title }

        val home = AssistantProvider.HOME_SERVER
        val claude = AssistantProvider.CLAUDE
        assertEquals(Mood.OFF to "Nobody helps yet", headline(AssistantProvider.OFF, false, null))
        assertEquals(Mood.CARE to "Claude needs a key", headline(claude, false, null))
        assertEquals(Mood.CARE to "No computer is connected yet", headline(home, false, null))
        assertEquals(Mood.OFF to "One moment", headline(claude, true, null))
        assertEquals(Mood.CARE to "Claude did not accept the key", headline(claude, true, AssistantCheck(problem = WishProblem.KEY_REFUSED)))
        assertEquals(Mood.CARE to "The computer in your home does not answer", headline(home, true, AssistantCheck(problem = WishProblem.NOT_REACHABLE)))
        assertEquals(Mood.CARE to "The computer in your home has no language model", headline(home, true, AssistantCheck()))
        assertEquals(Mood.CARE to "The chosen model is not there any more", headline(claude, true, AssistantCheck(listOf(opus))))
        assertEquals(Mood.GOOD to "Claude is ready", headline(claude, true, AssistantCheck(listOf(opus)), opus))
    }
}
