package com.danielpetty.accessibilitv.core.subtitle

import kotlin.math.abs

/**
 * Breaks a finished phrase into lines where a reader would pause: after punctuation and before joining words, never
 * after an article or a preposition, and with lines of similar length.
 */
class PhraseBreaker(private val maxChars: Int, private val maxLines: Int) {
    init {
        require(maxChars >= 10) { "lines of $maxChars characters are too short to read" }
        require(maxLines >= 1)
    }

    /** Subtitles to show one after another, each with at most [maxLines] lines of at most [maxChars] characters. */
    fun blocks(text: String): List<List<String>> = lines(wordsOf(text).flatMap(::cutLongWord)).chunked(maxLines)

    /** The cheapest way to split the words into lines, found by working backwards from the last word. */
    private fun lines(words: List<String>): List<String> {
        if (words.isEmpty()) return emptyList()
        val cost = DoubleArray(words.size + 1) { Double.POSITIVE_INFINITY }
        val lineEnd = IntArray(words.size + 1)
        cost[words.size] = 0.0
        val target = (words.sumOf { it.length + 1 } - 1).let { total -> total.toDouble() / ((total + maxChars - 1) / maxChars) }
        for (start in words.indices.reversed()) {
            var length = -1
            for (end in start + 1..words.size) {
                length += words[end - 1].length + 1
                if (length > maxChars) break
                val last = end == words.size
                val uneven = abs(length - target) / maxChars
                val total = LINE_COST + uneven * uneven * UNEVEN_COST + (if (last) 0.0 else breakCost(words, end)) + cost[end]
                if (total < cost[start]) {
                    cost[start] = total
                    lineEnd[start] = end
                }
            }
        }
        val result = mutableListOf<String>()
        var at = 0
        while (at < words.size) {
            result += words.subList(at, lineEnd[at]).joinToString(" ")
            at = lineEnd[at]
        }
        return result
    }

    private fun breakCost(words: List<String>, end: Int): Double {
        val before = words[end - 1]
        val after = words[end].bare()
        return when {
            before.last() in SENTENCE_END -> 0.0
            before.last() in CLAUSE_END -> 0.5
            before.bare() in KEEP_WITH_NEXT -> 4.0
            after in GOOD_START -> 1.0
            else -> 2.0
        }
    }

    private fun cutLongWord(word: String): List<String> = if (word.length <= maxChars) listOf(word) else word.chunked(maxChars)

    private companion object {
        const val LINE_COST = 3.0
        const val UNEVEN_COST = 6.0
        const val SENTENCE_END = ".?!…"
        const val CLAUSE_END = ",;:—–"
        val KEEP_WITH_NEXT = setOf(
            "a", "an", "the", "my", "your", "his", "her", "its", "our", "their", "this", "that", "these", "those", "of", "to", "in", "on",
            "at", "by", "for", "with", "from", "into", "mr", "mrs", "ms", "dr", "i'm", "you're", "we're", "they're", "is", "are", "was", "were", "not", "no", "very",
        )
        val GOOD_START = setOf(
            "and", "but", "or", "so", "because", "when", "while", "if", "that", "which", "who", "where", "than", "then",
            "of", "to", "in", "on", "at", "by", "for", "with", "from", "into", "before", "after", "until", "since",
        )
    }
}
