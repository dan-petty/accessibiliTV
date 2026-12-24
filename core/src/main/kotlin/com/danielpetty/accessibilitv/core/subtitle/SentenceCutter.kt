package com.danielpetty.accessibilitv.core.subtitle

/**
 * Finishes a phrase at the end of a sentence. Calm subtitles only show finished phrases, but engines wait for a pause, and
 * a newsreader makes none for minutes. It passes everything on to [next].
 */
class SentenceCutter(private val next: SpeechEvents) : SpeechEvents {
    /** Words of the phrase in progress that were passed on as finished. */
    private val given = mutableListOf<String>()
    private var before = emptyList<String>()

    override fun heard(phrase: String) {
        val words = wordsOf(phrase)
        val start = endOfShown(given, words)
        val open = words.drop(start)
        // Only words that two reports agree on, and that something follows, are sure to stay.
        val sure = (sharedStart(words, before) - start).coerceAtMost(open.size - 1)
        before = words
        val end = if (sure > 0) cut(open.take(sure)) else 0
        if (end > 0) {
            given += open.take(end)
            next.finished(open.take(end).joinToString(" "))
        }
        if (open.size > end) next.heard(open.drop(end).joinToString(" "))
    }

    override fun finished(phrase: String) {
        val words = wordsOf(phrase)
        val rest = words.drop(endOfShown(given, words))
        given.clear()
        before = emptyList()
        if (rest.isNotEmpty()) next.finished(rest.joinToString(" "))
    }

    override fun stateChanged(state: SpeechState) = next.stateChanged(state)

    /** How many of these words make a phrase of their own. 0 when there is no good place yet. */
    private fun cut(words: List<String>): Int {
        val sentence = words.indexOfLast(::endsSentence) + 1
        if (sentence > 0 || words.size < MANY_WORDS) return sentence
        val clause = words.indexOfLast { it.last() in CLAUSE_ENDS } + 1
        return if (clause >= MANY_WORDS / 2) clause else MANY_WORDS
    }

    private companion object {
        const val CLAUSE_ENDS = ",;:"

        /** What fits into two blocks on the screen, or about six seconds of speech. */
        const val MANY_WORDS = 16
    }
}
