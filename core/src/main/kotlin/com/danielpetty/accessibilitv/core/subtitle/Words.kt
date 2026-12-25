package com.danielpetty.accessibilitv.core.subtitle

internal fun wordsOf(text: String): List<String> = text.split(WHITESPACE).filter { it.isNotEmpty() }

/** A word as it is compared: without case and without the punctuation around it. */
internal fun String.bare(): String = lowercase().filter { it.isLetterOrDigit() || it == '\'' }.trim('\'')

internal fun sameWord(a: String, b: String): Boolean = a == b || a.bare().let { it.isNotEmpty() && it == b.bare() }

/** How many words at the start are the same in both lists, ignoring case and punctuation. */
internal fun sharedStart(a: List<String>, b: List<String>): Int {
    var n = 0
    while (n < a.size && n < b.size && sameWord(a[n], b[n])) n++
    return n
}

/**
 * Finds where [shown] ends inside [heard], when a recogniser has changed its mind about earlier words. It returns the
 * number of words of [heard] that the shown ones already account for, so that only the rest needs to be added.
 */
internal fun endOfShown(shown: List<String>, heard: List<String>): Int {
    if (sharedStart(shown, heard) == shown.size) return shown.size
    val last = editDistances(shown, heard, ::sameWord)
    val best = last.min()
    return last.indexOfLast { it == best }
}

/** How many words or letters have to be changed, added or left out to turn [a] into [b]. */
internal fun <T> edits(a: List<T>, b: List<T>, same: (T, T) -> Boolean = { x, y -> x == y }): Int = editDistances(a, b, same).last()

/** Edits needed to turn [a] into the first j of [b], for every j. */
private fun <T> editDistances(a: List<T>, b: List<T>, same: (T, T) -> Boolean): IntArray {
    var row = IntArray(b.size + 1) { it }
    for (i in 1..a.size) {
        val next = IntArray(b.size + 1)
        next[0] = i
        for (j in 1..b.size) {
            val change = row[j - 1] + if (same(a[i - 1], b[j - 1])) 0 else 1
            next[j] = minOf(change, row[j] + 1, next[j - 1] + 1)
        }
        row = next
    }
    return row
}

/** True for a word that ends a sentence, and not for "Mr." or an initial. */
internal fun endsSentence(word: String): Boolean {
    val end = word.trimEnd('"', '\'', '\u201D', '\u2019', ')', '\u00BB')
    return when (end.lastOrNull()) {
        '?', '!', '\u2026' -> true
        '.' -> end.length > 2 && end.bare() !in ABBREVIATIONS
        else -> false
    }
}

private val ABBREVIATIONS = setOf("mr", "mrs", "ms", "dr", "st", "prof", "sr", "jr", "vs", "no", "gen", "col", "sgt", "lt", "capt", "rev", "sen", "rep", "gov")
private val WHITESPACE = Regex("\\s+")

/**
 * Some recognisers write everything small and leave out all punctuation. Only "I" is put right here: a capital letter at the
 * start would look like a new sentence, and a phrase is just as often the rest of the one before.
 */
fun withCapitalI(phrase: String): String = wordsOf(phrase).joinToString(" ") { if (it == "i" || it.startsWith("i'")) "I" + it.drop(1) else it }
