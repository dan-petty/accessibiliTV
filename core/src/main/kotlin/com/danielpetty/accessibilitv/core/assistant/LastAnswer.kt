package com.danielpetty.accessibilitv.core.assistant

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * What a helper outside of the TV answered when last asked. While the same is asked again, that stays on the screen. It goes
 * away at once when the question is about something else.
 */
class LastAnswer<T : Any> {
    private val latest = MutableStateFlow<T?>(null)

    @Volatile
    private var subject: Any? = null

    /** Null while nobody knows. */
    val value: StateFlow<T?> = latest.asStateFlow()

    /** Asks for another answer. With [isInDoubt], the last one does not count any more. */
    suspend fun renew(about: Any, isInDoubt: Boolean = false, ask: suspend () -> T?) {
        if (isInDoubt || about != subject) latest.value = null
        subject = about
        val answer = ask()
        // Meanwhile somebody may have asked about something else.
        if (about == subject) latest.value = answer
    }
}
