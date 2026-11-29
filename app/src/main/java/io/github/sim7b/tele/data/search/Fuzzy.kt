package io.github.sim7b.tele.data.search

/**
 * Typing mistakes forgiven ("brekin bad" finds Breaking Bad): a word of the query matches a word of a name
 * within a few edits (letters added, removed, changed or swapped), more for longer words. Short words (3 letters
 * and less) must match exactly: too many names would match them.
 */
object Fuzzy {

    /** Edits allowed for a query word of [length] letters. */
    fun allowed(length: Int): Int = when {
        length <= 3 -> 0
        length <= 6 -> 1
        else -> 2
    }

    /**
     * Edits between [word] (typed) and [target] or its start (a word still being typed), null past the allowed
     * ones. 0: [target] starts with [word].
     */
    fun distance(word: String, target: String): Int? {
        if (target.startsWith(word)) return 0
        val max = allowed(word.length)
        if (max == 0) return null
        // The whole target, or its start as long as the word (± the edits allowed)
        var best: Int? = null
        val shortest = (word.length - max).coerceAtLeast(1)
        val longest = minOf(target.length, word.length + max)
        for (end in shortest..longest) {
            val d = bounded(word, target, end, max) ?: continue
            if (best == null || d < best) best = d
            if (d == 1) break
        }
        return best
    }

    /**
     * Edits between [a] and the first [bLength] letters of [b], null past [max] (Damerau-Levenshtein, optimal
     * string alignment: a swap of two letters is one edit). Rows stop as soon as they all exceed [max].
     */
    internal fun bounded(a: String, b: String, bLength: Int, max: Int): Int? {
        if (kotlin.math.abs(a.length - bLength) > max) return null
        var previous2 = IntArray(bLength + 1)
        var previous = IntArray(bLength + 1) { it }
        var current = IntArray(bLength + 1)
        for (i in 1..a.length) {
            current[0] = i
            var rowMin = current[0]
            for (j in 1..bLength) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                var value = minOf(previous[j] + 1, current[j - 1] + 1, previous[j - 1] + cost)
                if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) value = minOf(value, previous2[j - 2] + 1)
                current[j] = value
                if (value < rowMin) rowMin = value
            }
            if (rowMin > max) return null
            val recycled = previous2
            previous2 = previous
            previous = current
            current = recycled
        }
        return previous[bLength].takeIf { it <= max }
    }

    /** Total edits for every word of [query] found among [words], null when one is not found. */
    fun match(query: List<String>, words: List<String>): Int? {
        var total = 0
        for (word in query) {
            var best: Int? = null
            for (target in words) {
                val d = distance(word, target) ?: continue
                if (best == null || d < best) best = d
                if (d == 0) break
            }
            total += best ?: return null
        }
        return total
    }
}
