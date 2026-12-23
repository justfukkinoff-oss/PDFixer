package com.pdfixer.app.engine

data class MarkedLine(val text: String, val changed: Boolean)

data class TextDiffResult(
    val before: List<MarkedLine>,
    val after: List<MarkedLine>,
)

/**
 * Alignment entry mapping a resulting line back to its source line index when available.
 * [oldIndex] is null only for newly inserted lines with no counterpart in the original list.
 */
data class LineAlignment(
    val oldIndex: Int?,
    val newIndex: Int,
    val text: String,
    val exactMatch: Boolean,
)

/**
 * Line-level before/after comparison and sequence alignment using LCS.
 * Preserves anchors for untouched lines even when lines are inserted, deleted, or merged.
 */
object TextDiff {

    private const val MAX_DP_CELLS = 2_000_000L

    fun compare(before: String, after: String): TextDiffResult {
        val a = before.replace("\r\n", "\n").replace('\r', '\n').split("\n")
        val b = after.replace("\r\n", "\n").replace('\r', '\n').split("\n")
        val n = a.size
        val m = b.size
        val changedA = BooleanArray(n)
        val changedB = BooleanArray(m)

        if (n.toLong() * m.toLong() > MAX_DP_CELLS) {
            // Very large pages: fall back to a cheap positional comparison.
            val common = minOf(n, m)
            for (i in 0 until common) {
                if (a[i] != b[i]) {
                    changedA[i] = true
                    changedB[i] = true
                }
            }
            for (i in common until n) changedA[i] = true
            for (j in common until m) changedB[j] = true
        } else {
            val lcs = buildLcsTable(a, b)
            var i = 0
            var j = 0
            while (i < n && j < m) {
                when {
                    a[i] == b[j] -> {
                        i += 1
                        j += 1
                    }
                    lcs[i + 1][j] >= lcs[i][j + 1] -> {
                        changedA[i] = true
                        i += 1
                    }
                    else -> {
                        changedB[j] = true
                        j += 1
                    }
                }
            }
            while (i < n) {
                changedA[i] = true
                i += 1
            }
            while (j < m) {
                changedB[j] = true
                j += 1
            }
        }
        return TextDiffResult(
            before = a.mapIndexed { index, line -> MarkedLine(line, changedA[index]) },
            after = b.mapIndexed { index, line -> MarkedLine(line, changedB[index]) },
        )
    }

    /**
     * Aligns [newLines] against [oldLines] via LCS so untouched lines retain their exact
     * original indices and boxes. Inside each edited hunk between exact anchors, lines are
     * paired positionally 1:1 so in-place edits keep the original box, while extra inserted
     * lines yield `oldIndex = null` for interpolated box placement.
     */
    fun alignLines(oldLines: List<String>, newLines: List<String>): List<LineAlignment> {
        val n = oldLines.size
        val m = newLines.size
        if (m == 0) return emptyList()
        if (n == 0) {
            return newLines.mapIndexed { j, text ->
                LineAlignment(oldIndex = null, newIndex = j, text = text, exactMatch = false)
            }
        }
        if (n == m && oldLines == newLines) {
            return newLines.mapIndexed { j, text ->
                LineAlignment(oldIndex = j, newIndex = j, text = text, exactMatch = true)
            }
        }

        // Fast fallback for huge inputs to avoid O(n*m) memory pressure.
        if (n.toLong() * m.toLong() > MAX_DP_CELLS) {
            return newLines.mapIndexed { j, text ->
                val oldIdx = if (j < n) j else null
                val exact = oldIdx != null && oldLines[oldIdx] == text
                LineAlignment(oldIndex = oldIdx, newIndex = j, text = text, exactMatch = exact)
            }
        }

        val lcs = buildLcsTable(oldLines, newLines)
        val anchors = ArrayList<Pair<Int, Int>>()
        var i = 0
        var j = 0
        while (i < n && j < m) {
            when {
                oldLines[i] == newLines[j] -> {
                    anchors += i to j
                    i += 1
                    j += 1
                }
                lcs[i + 1][j] >= lcs[i][j + 1] -> i += 1
                else -> j += 1
            }
        }

        val out = ArrayList<LineAlignment>(m)
        var oldCursor = 0
        var newCursor = 0

        fun emitHunk(oldEnd: Int, newEnd: Int) {
            val oldCount = oldEnd - oldCursor
            val newCount = newEnd - newCursor
            val paired = minOf(oldCount, newCount)
            for (k in 0 until paired) {
                val oi = oldCursor + k
                val nj = newCursor + k
                out += LineAlignment(
                    oldIndex = oi,
                    newIndex = nj,
                    text = newLines[nj],
                    exactMatch = oldLines[oi] == newLines[nj],
                )
            }
            for (k in paired until newCount) {
                val nj = newCursor + k
                out += LineAlignment(
                    oldIndex = null,
                    newIndex = nj,
                    text = newLines[nj],
                    exactMatch = false,
                )
            }
        }

        for ((anchorOld, anchorNew) in anchors) {
            emitHunk(anchorOld, anchorNew)
            out += LineAlignment(
                oldIndex = anchorOld,
                newIndex = anchorNew,
                text = newLines[anchorNew],
                exactMatch = true,
            )
            oldCursor = anchorOld + 1
            newCursor = anchorNew + 1
        }
        emitHunk(n, m)
        return out
    }

    private fun buildLcsTable(a: List<String>, b: List<String>): Array<IntArray> {
        val n = a.size
        val m = b.size
        val lcs = Array(n + 1) { IntArray(m + 1) }
        for (i in n - 1 downTo 0) {
            for (j in m - 1 downTo 0) {
                lcs[i][j] = if (a[i] == b[j]) {
                    lcs[i + 1][j + 1] + 1
                } else {
                    maxOf(lcs[i + 1][j], lcs[i][j + 1])
                }
            }
        }
        return lcs
    }
}
