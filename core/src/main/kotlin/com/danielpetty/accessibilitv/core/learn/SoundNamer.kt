package com.danielpetty.accessibilitv.core.learn

import com.danielpetty.accessibilitv.core.assistant.AssistantUnavailable
import com.danielpetty.accessibilitv.core.guard.LoudMoment
import com.danielpetty.accessibilitv.core.subtitle.PauseFinder
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlin.math.max

/** Finds out what loud sounds were, by letting an [analyst] listen to them again. */
class SoundNamer(
    private val analyst: SoundAnalyst,
    private val recent: RecentSound,
    private val onNamed: (LoudMoment, what: String) -> Unit,
) {
    private class Recording(val moment: LoudMoment, val samples: ShortArray)

    /** Listens to each of the [moments] shortly after it has been reported. Runs until it is cancelled. */
    suspend fun name(moments: Flow<LoudMoment>) = coroutineScope {
        // An analyst can be slower than an action film. Then the latest sounds are the ones that somebody still remembers.
        val waiting = Channel<Recording>(MOST_WAITING, BufferOverflow.DROP_OLDEST)
        launch {
            for (recording in waiting) {
                try {
                    analyst.listen(recording.samples).inAWord()?.let { onNamed(recording.moment, it) }
                } catch (e: AssistantUnavailable) {
                    // The next one may work out again.
                    delay(REST_MS)
                }
            }
        }
        moments.collect { moment ->
            launch {
                delay(MARGIN_MS)
                // The end of a long moment is as good as its beginning, which may be too long ago.
                val end = moment.at + moment.durationMs + MARGIN_MS
                val samples = recent.between(max(moment.at - MARGIN_MS, end - LONGEST_MS), end)
                // An app that keeps its sound to itself leaves nothing but silence here.
                if (samples.size >= SHORTEST && PauseFinder.rms(samples) >= PauseFinder.SILENT) waiting.send(Recording(moment, samples))
            }
        }
    }

    private companion object {
        const val MARGIN_MS = 500L

        /** Up to this length a [SoundAnalyst] gives its clearest answers. */
        const val LONGEST_MS = 10_000L

        /** Half a second, in samples. */
        const val SHORTEST = 8_000
        const val MOST_WAITING = 4
        const val REST_MS = 5_000L
    }
}
