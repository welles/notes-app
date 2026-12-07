package dev.welles.notes.feature.tasks

import kotlin.math.max
import kotlin.math.min

/** Result of looking something up by spoken name (assistants). */
sealed interface Match<out T> {
    data class Found<T>(val item: T) : Match<T>
    data object None : Match<Nothing>
    data class Ambiguous<T>(val candidates: List<T>) : Match<T>
}

/**
 * Finds a task or context by name as an assistant passes it ("milch kaufen" for "Milch kaufen!"): case, umlauts and
 * punctuation do not matter. Tried in order, the first step with any hit decides: same name, one name containing the
 * other, then small typos. Several hits in that step are ambiguous.
 */
object Matching {
    fun <T> find(query: String, items: List<T>, name: (T) -> String): Match<T> {
        val q = TaskText.normalize(query)
        if (q.isEmpty()) return Match.None
        val named = items.map { it to TaskText.normalize(name(it)) }.filter { it.second.isNotEmpty() }

        named.filter { it.second == q }.decide()?.let { return it }
        // Whole words only, and a short name does not swallow a longer query ("an" in "Zahnarzt anrufen").
        named.filter { (_, n) -> " $n ".contains(" $q ") || (n.length >= 3 && " $q ".contains(" $n ")) }.decide()?.let { return it }

        val distances = named.map { (item, n) -> item to distance(n, q) }.filter { (_, d) -> d <= tolerance(q) }
        val best = distances.minOfOrNull { it.second } ?: return Match.None
        return distances.filter { it.second == best }.map { it.first to "" }.decide() ?: Match.None
    }

    private fun <T> List<Pair<T, String>>.decide(): Match<T>? = when (size) {
        0 -> null
        1 -> Match.Found(single().first)
        else -> Match.Ambiguous(map { it.first })
    }

    /** About one typo per four letters, at least one; none in very short names ("Tee" is not "See"). */
    private fun tolerance(q: String) = if (q.length < 4) 0 else max(1, q.length / 4)

    /** Levenshtein distance. */
    internal fun distance(a: String, b: String): Int {
        var previous = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val current = IntArray(b.length + 1)
            current[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                current[j] = min(min(current[j - 1] + 1, previous[j] + 1), previous[j - 1] + cost)
            }
            previous = current
        }
        return previous[b.length]
    }
}
