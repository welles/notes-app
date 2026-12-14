package dev.welles.notes.feature.ideas.data

/** Line by line comparison of two versions of an idea (longest common subsequence), as on the web. */
object LineDiff {
    enum class Kind { Same, Removed, Added }

    data class Line(val kind: Kind, val text: String)

    /** Above this many cells the table is not built: the old text counts as removed, the new one as added. */
    private const val MAX_CELLS = 4_000_000L

    fun compare(from: String, to: String): List<Line> {
        val a = if (from.isEmpty()) emptyList() else from.split('\n')
        val b = if (to.isEmpty()) emptyList() else to.split('\n')
        // Common head and tail first: an edit in a long text compares only the middle.
        var head = 0
        while (head < a.size && head < b.size && a[head] == b[head]) head++
        var tail = 0
        while (tail < a.size - head && tail < b.size - head && a[a.size - 1 - tail] == b[b.size - 1 - tail]) tail++
        val midA = a.subList(head, a.size - tail)
        val midB = b.subList(head, b.size - tail)
        val result = ArrayList<Line>(a.size + b.size)
        a.subList(0, head).forEach { result += Line(Kind.Same, it) }
        if (midA.size.toLong() * midB.size > MAX_CELLS) {
            midA.forEach { result += Line(Kind.Removed, it) }
            midB.forEach { result += Line(Kind.Added, it) }
        } else {
            val n = midA.size
            val m = midB.size
            val lcs = Array(n + 1) { IntArray(m + 1) }
            for (i in n - 1 downTo 0) for (j in m - 1 downTo 0)
                lcs[i][j] = if (midA[i] == midB[j]) lcs[i + 1][j + 1] + 1 else maxOf(lcs[i + 1][j], lcs[i][j + 1])
            var i = 0
            var j = 0
            while (i < n && j < m) {
                when {
                    midA[i] == midB[j] -> { result += Line(Kind.Same, midA[i]); i++; j++ }
                    lcs[i + 1][j] >= lcs[i][j + 1] -> result += Line(Kind.Removed, midA[i++])
                    else -> result += Line(Kind.Added, midB[j++])
                }
            }
            while (i < n) result += Line(Kind.Removed, midA[i++])
            while (j < m) result += Line(Kind.Added, midB[j++])
        }
        a.subList(a.size - tail, a.size).forEach { result += Line(Kind.Same, it) }
        return result
    }
}
