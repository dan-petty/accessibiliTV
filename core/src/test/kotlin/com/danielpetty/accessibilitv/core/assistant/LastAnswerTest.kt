package com.danielpetty.accessibilitv.core.assistant

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class LastAnswerTest {
    private val last = LastAnswer<String>()

    @Test
    fun `an answer stays while the same is asked again, unless it is in doubt`() = runTest {
        last.renew("lamp") { "is on" }
        last.renew("lamp") {
            assertEquals("is on", last.value.value)
            "is off"
        }
        assertEquals("is off", last.value.value)
        last.renew("lamp", isInDoubt = true) {
            assertNull(last.value.value)
            "is on"
        }
        assertEquals("is on", last.value.value)
    }

    @Test
    fun `an answer about something else does not count, however late it comes`() = runTest {
        val late = CompletableDeferred<String>()
        launch { last.renew("lamp") { late.await() } }
        runCurrent()
        last.renew("door") {
            assertNull(last.value.value)
            "is shut"
        }
        late.complete("is on")
        runCurrent()
        assertEquals("is shut", last.value.value)
    }

    @Test
    fun `whoever cannot be asked leaves no answer behind`() = runTest {
        last.renew("lamp") { "is on" }
        last.renew("door") { null }
        assertNull(last.value.value)
    }
}
