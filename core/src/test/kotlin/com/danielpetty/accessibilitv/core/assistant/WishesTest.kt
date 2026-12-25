package com.danielpetty.accessibilitv.core.assistant

import com.danielpetty.accessibilitv.core.guard.Mood
import com.danielpetty.accessibilitv.core.settings.AdAction
import com.danielpetty.accessibilitv.core.settings.AdHandling
import com.danielpetty.accessibilitv.core.settings.AppRule
import com.danielpetty.accessibilitv.core.settings.Assistant
import com.danielpetty.accessibilitv.core.settings.AssistantProvider
import com.danielpetty.accessibilitv.core.settings.Protection
import com.danielpetty.accessibilitv.core.settings.Settings
import com.danielpetty.accessibilitv.core.settings.Strength
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WishesTest {
    private val settings = MutableStateFlow(Settings())
    private val wishes = Wishes { edit -> settings.update(edit) }
    private val state get() = wishes.state.value!!

    private val quieterAds = ads { it.copy(softenDb = 14.0) }
    private val mutedAds = ads { it.copy(action = AdAction.MUTE) }
    private val gentle = protection { it.copy(strength = Strength.GENTLE) }

    private fun ads(edit: (AdHandling) -> AdHandling) =
        SettingsChange({ listOf(if (it.ads.action == AdAction.MUTE) "Advertisements: muted" else "Advertisements: ${it.ads.softenDb} dB") }) { it.copy(ads = edit(it.ads)) }

    private fun protection(edit: (Protection) -> Protection) =
        SettingsChange({ listOf("Protection: ${it.protection.strength}", "Limit: ${it.protection.extraCareDb} dB") }) { it.copy(protection = edit(it.protection)) }

    private fun outcome(vararg changes: SettingsChange, ask: List<SettingsChange> = emptyList(), problem: WishProblem? = null) =
        WishOutcome("Here you are.", changes.toList(), ask, problem)

    @Test
    fun `a wish changes what is safe, says so, and can be undone`() = runTest {
        wishes.fulfil("adverts are too loud") { outcome(quieterAds, mutedAds) }
        assertEquals(14.0 to AdAction.MUTE, settings.value.ads.softenDb to settings.value.ads.action)
        assertEquals(listOf(quieterAds, mutedAds), state.done)
        assertEquals("Here you are.", state.reply)
        assertEquals(Mood.GOOD, state.headline(atHome = false).mood)
        assertTrue(state.canBeUndone(settings.value))
        wishes.undo()
        assertEquals(Settings(), settings.value)
        assertNull(wishes.state.value)
    }

    @Test
    fun `an answer without a change is just that, whatever the assistant claims`() = runTest {
        wishes.fulfil("louder adverts, please") { WishOutcome("I have muted the adverts.", emptyList(), emptyList()) }
        assertTrue(state.isOnlyAnswer)
        assertEquals("Nothing was changed", state.headline(atHome = true).title)
        val others = listOf(outcome(quieterAds), outcome(ask = listOf(gentle)), outcome(problem = WishProblem.TOO_SLOW))
        for (other in others) {
            wishes.fulfil("quieter adverts, please") {
                assertFalse(state.isOnlyAnswer, "there is no answer yet")
                other
            }
            assertFalse(state.isOnlyAnswer, "$other")
        }
    }

    @Test
    fun `a change that makes no difference is not sold as one, and does not come as a surprise later`() = runTest {
        val sameForOne = SettingsChange({ listOf("Advertisements in YouTube: 8 dB") }) { it.copy(apps = mapOf("youtube" to AppRule(adSoftenDb = 8.0))) }
        wishes.fulfil("adverts in YouTube are too loud") { outcome(sameForOne) }
        assertEquals(listOf("Advertisements in YouTube: 8 dB"), state.inWords(settings.value))
        assertTrue(state.isNothingNew)
        assertEquals("It was like that already", state.headline(atHome = true).title)
        assertFalse(state.canBeUndone(settings.value))
        assertEquals(Settings(), settings.value, "otherwise YouTube would stay as it is when every app gets quieter advertisements")
        wishes.fulfil("adverts in YouTube are still too loud") { outcome(sameForOne, quieterAds) }
        assertFalse(state.isNothingNew)
        assertEquals("Done", state.headline(atHome = true).title)
        assertEquals(setOf("youtube"), settings.value.apps.keys, "this time YouTube is an exception")
    }

    @Test
    fun `what could let more sound through waits for the person`() = runTest {
        wishes.fulfil("more drama, but quieter adverts") { outcome(quieterAds, ask = listOf(gentle)) }
        assertEquals(Strength.STANDARD, settings.value.protection.strength)
        assertEquals("Do you agree?", state.headline(atHome = false).title)
        wishes.agree(state.needAgreement.single())
        assertEquals(Strength.GENTLE, settings.value.protection.strength)
        assertEquals(listOf(quieterAds, gentle), state.done)
        assertTrue(state.needAgreement.isEmpty())
        wishes.agree(gentle)
        assertEquals(2, state.done.size, "agreeing twice does nothing more")
        wishes.undo()
        assertEquals(Settings(), settings.value, "one undo leads back to where the wish began")
    }

    @Test
    fun `a change that has become a weakening in the meantime waits as well`() = runTest {
        wishes.fulfil("quieter adverts") {
            settings.update { it.copy(ads = it.ads.copy(softenDb = 20.0)) }
            outcome(quieterAds)
        }
        assertEquals(20.0, settings.value.ads.softenDb)
        assertEquals(listOf(quieterAds), state.needAgreement)
        assertTrue(state.done.isEmpty())
        assertFalse(state.canBeUndone(settings.value), "there is nothing to take back")
    }

    @Test
    fun `nothing is undone once something else has been changed`() = runTest {
        wishes.fulfil("quieter adverts") { outcome(quieterAds) }
        settings.update { it.copy(subtitles = it.subtitles.copy(enabled = true)) }
        val now = settings.value
        assertFalse(state.canBeUndone(now))
        wishes.undo()
        assertEquals(now, settings.value)
    }

    private suspend fun fiveMore(problem: WishProblem? = null, again: Boolean = false, think: suspend () -> Unit = {}) =
        wishes.fulfil("adverts are still too loud", again) { from ->
            think()
            outcome(ads { it.copy(softenDb = from.ads.softenDb + 5) }, problem = problem)
        }

    @Test
    fun `a wish that broke off halfway starts again from where it began`() = runTest {
        fiveMore(WishProblem.NOT_REACHABLE)
        assertEquals(13.0, settings.value.ads.softenDb)
        fiveMore(again = true)
        assertEquals(13.0, settings.value.ads.softenDb)
        assertEquals(listOf("Advertisements: 13.0 dB"), state.inWords(settings.value), "it was only done once")
        fiveMore()
        assertEquals(18.0, settings.value.ads.softenDb, "a wish that went well can be made again to get more of it")
        wishes.undo()
        assertEquals(13.0, settings.value.ads.softenDb)

        fiveMore(WishProblem.NOT_REACHABLE)
        settings.update { it.copy(subtitles = it.subtitles.copy(enabled = true)) }
        fiveMore(again = true)
        assertEquals(23.0, settings.value.ads.softenDb, "nothing is taken back once something else has been changed")
    }

    @Test
    fun `whoever says the same some days later wants more than was done then`() = runTest {
        fiveMore(WishProblem.TOO_SLOW)
        fiveMore()
        assertEquals(18.0, settings.value.ads.softenDb)
        assertEquals("Done", state.headline(atHome = false).title)
        wishes.undo()
        assertEquals(13.0, settings.value.ads.softenDb, "that is how it was before this wish")
    }

    @Test
    fun `another model can be chosen before the wish is tried again`() = runTest {
        fiveMore(WishProblem.TOO_SLOW)
        val faster = Assistant(AssistantProvider.HOME_SERVER, model = "small")
        settings.update { it.copy(assistant = faster) }
        assertTrue(state.canBeUndone(settings.value))
        fiveMore(again = true)
        assertEquals(13.0, settings.value.ads.softenDb)
        wishes.undo()
        assertEquals(Settings(assistant = faster), settings.value)
    }

    @Test
    fun `everything that a wish has changed is listed as it is now`() = runTest {
        wishes.fulfil("Explosions are too loud") { outcome(protection { it.copy(strength = Strength.STRONG, extraCareDb = 3.0) }, problem = WishProblem.TOO_SLOW) }
        wishes.fulfil("Explosions are too loud", again = true) { outcome(protection { it.copy(extraCareDb = 6.0) }) }
        assertEquals(listOf("Protection: STRONG", "Limit: 6.0 dB"), state.inWords(settings.value))
        settings.update { it.copy(protection = it.protection.copy(strength = Strength.STANDARD)) }
        assertEquals(listOf("Protection: STANDARD", "Limit: 6.0 dB"), state.inWords(settings.value), "somebody has changed it since")
    }

    @Test
    fun `whoever loses patience during the second try does not get twice as much`() = runTest {
        fiveMore(WishProblem.NOT_REACHABLE)
        val second = launch { fiveMore(again = true) { awaitCancellation() } }
        runCurrent()
        fiveMore()
        second.cancel()
        runCurrent()
        assertEquals(13.0, settings.value.ads.softenDb)
        wishes.undo()
        assertEquals(Settings(), settings.value)
    }

    @Test
    fun `whoever makes a wish again keeps what it has made quieter already`() = runTest {
        val switchedOn = SettingsChange({ listOf("Switched on: ${it.protection.enabled}") }) { it.copy(protection = it.protection.copy(enabled = true)) }
        val off = Settings(protection = Protection(enabled = false))
        settings.value = off
        wishes.fulfil("Explosions are too loud") { outcome(switchedOn, mutedAds, problem = WishProblem.NOT_REACHABLE) }
        val safer = settings.value

        val answer = CompletableDeferred<WishOutcome>()
        val again = launch {
            wishes.fulfil("Explosions are too loud", again = true) { from ->
                assertEquals(off, from)
                answer.await()
            }
        }
        runCurrent()
        assertEquals(safer, settings.value, "nothing gets louder while the assistant thinks")
        again.cancel()
        runCurrent()
        assertEquals(safer, settings.value)
        assertEquals(listOf("Switched on: true", "Advertisements: muted"), state.inWords(settings.value))

        wishes.fulfil("Explosions are too loud", again = true) { outcome(problem = WishProblem.TOO_SLOW) }
        assertEquals(safer, settings.value)
        assertEquals(listOf("Switched on: true", "Advertisements: muted"), state.inWords(settings.value))

        // This time it only wants the adverts to be a little quieter, and says nothing about the protection.
        val softerAds = ads { AdHandling(AdAction.SOFTEN, 14.0) }
        wishes.fulfil("Explosions are too loud", again = true) { outcome(softerAds) }
        assertEquals(safer, settings.value)
        assertEquals(listOf(softerAds), state.needAgreement)
        wishes.agree(softerAds)
        assertEquals(listOf("Switched on: true", "Advertisements: 14.0 dB"), state.inWords(settings.value))
        wishes.undo()
        assertEquals(off, settings.value, "one undo leads back to where the first try began")
    }

    @Test
    fun `a wish that is taken back while it is tried again does not come true later`() = runTest {
        wishes.fulfil("quieter adverts") { outcome(quieterAds, problem = WishProblem.NOT_REACHABLE) }
        val answer = CompletableDeferred<WishOutcome>()
        launch { wishes.fulfil("quieter adverts", again = true) { answer.await() } }
        runCurrent()
        assertTrue(state.canBeUndone(settings.value))
        wishes.undo()
        assertEquals(Settings(), settings.value)
        answer.complete(outcome(quieterAds))
        runCurrent()
        assertEquals(Settings(), settings.value)
        assertNull(wishes.state.value)
    }

    @Test
    fun `an agreement given after other changes can be taken back by itself`() = runTest {
        wishes.fulfil("more drama, but quieter adverts") { outcome(quieterAds, ask = listOf(gentle)) }
        settings.update { it.copy(subtitles = it.subtitles.copy(enabled = true)) }
        val before = settings.value
        wishes.agree(gentle)
        assertTrue(state.canBeUndone(settings.value))
        wishes.undo()
        assertEquals(before, settings.value)
    }

    @Test
    fun `another wish takes the place of one that is still being worked on`() = runTest {
        val first = CompletableDeferred<WishOutcome>()
        val second = CompletableDeferred<WishOutcome>()
        launch { wishes.fulfil("quieter adverts") { first.await() } }
        runCurrent()
        assertEquals("One moment", state.headline(atHome = false).title)
        // Somebody has lost patience and says the same again.
        launch { wishes.fulfil("quieter adverts") { second.await() } }
        runCurrent()
        first.complete(outcome(quieterAds))
        runCurrent()
        assertTrue(state.isBusy)
        assertEquals(Settings(), settings.value)
        second.complete(outcome(mutedAds))
        runCurrent()
        assertEquals(listOf(mutedAds), state.done)
    }

    @Test
    fun `whatever goes wrong, the next wish can be made`() = runTest {
        assertFailsWith<IllegalStateException> { wishes.fulfil("first") { error("a bug") } }
        assertFalse(state.isBusy)
        assertEquals(WishProblem.INCOMPLETE_ANSWER, state.problem)
        val job = launch { wishes.fulfil("second") { CompletableDeferred<WishOutcome>().await() } }
        runCurrent()
        job.cancel()
        runCurrent()
        assertFalse(state.isBusy)
    }

    @Test
    fun `every problem is explained, whoever was asked, and what was done before it stays visible`() = runTest {
        for (problem in WishProblem.entries) {
            settings.value = Settings()
            wishes.fulfil("quieter adverts") { outcome(quieterAds, problem = problem) }
            assertEquals(listOf(quieterAds), state.done)
            for (atHome in listOf(true, false)) {
                val headline = state.headline(atHome)
                assertEquals(Mood.CARE, headline.mood)
                assertFalse(atHome && "Claude" in headline.title + headline.detail, "$headline")
                assertFalse(!atHome && "computer" in headline.title + headline.detail, "$headline")
                assertFalse("works" in headline.detail, "nobody knows here whether the protection works: $headline")
            }
        }
    }
}
