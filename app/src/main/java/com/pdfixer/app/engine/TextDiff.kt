package com.pdfixer.app.engine

data class MarkedLine(val text: String, val changed: Boolean)

data class TextDiffResult(
    val before: List<MarkedLine>,
    val after: List<MarkedLine>,
)

/**
 * Line-level before/after comparison for previews. Unified diff alignment is
 * not needed here; each side gets its own changed-line marks from one LCS pass.
 */
object TextDiff {
    fun compare(before: String, after: String): TextDiffResult {
        val a = before.replace("\r\n", "\n").replace('\r', '\n').split("\n")
        val b = after.replace("\r\n", "\n").replace('\r', '\n').split("\n")
        val n = a.size
        val m = b.size
        val changedA = BooleanArray(n)
        val changedB = BooleanArray(m)

        if (n.toLong() * m.toLong() > 2_000_000L) {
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
}
