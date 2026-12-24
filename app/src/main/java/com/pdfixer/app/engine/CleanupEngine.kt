package com.pdfixer.app.engine

import com.pdfixer.app.domain.model.CleanupAction
import com.pdfixer.app.domain.model.NormalizedBox
import com.pdfixer.app.domain.model.OcrLine
import com.pdfixer.app.domain.model.OcrSegment
import com.pdfixer.app.domain.model.PdfPage
import com.pdfixer.app.domain.model.RuleRecipe
import java.util.UUID

/**
 * Pure cleanup logic. It has no Android dependencies so every button and rule
 * can be tested on the JVM.
 */
object CleanupEngine {

    private val SPACE_RUN = Regex("[ \\t\\u00A0\\u2000-\\u200A\\u202F\\u205F\\u3000]+")
    private val EXCESS_BLANK_LINES = Regex("\\n{3,}")
    private val CONTROL_CHARS = Regex("[\\u0000-\\u0008\\u000B\\u000C\\u000E-\\u001F\\u007F]")
    private val LINE_END_HYPHEN = Regex("(\\p{L})-+\\s*$")
    private val TRAILING_HYPHEN = Regex("-+\\s*$")
    private val LIGATURES = listOf(
        "ﬀ" to "ff",
        "ﬁ" to "fi",
        "ﬂ" to "fl",
        "ﬃ" to "ffi",
        "ﬄ" to "ffl",
        "ﬅ" to "st",
        "ﬆ" to "st",
        "Ĳ" to "IJ",
        "ĳ" to "ij",
        "Œ" to "OE",
        "œ" to "oe",
    )

    private val MOJIBAKE = listOf(
        "â€™" to "’",
        "â€˜" to "‘",
        "â€œ" to "“",
        "â€\u009D" to "”",
        "â€\u009C" to "“",
        "â€”" to "—",
        "â€“" to "–",
        "â€¦" to "…",
        "â€¢" to "•",
        "â„¢" to "™",
        "Ã©" to "é",
        "Ã¨" to "è",
        "Ãª" to "ê",
        "Ã«" to "ë",
        "Ã " to "à",
        "Ã¢" to "â",
        "Ã§" to "ç",
        "Ã®" to "î",
        "Ã¯" to "ï",
        "Ã´" to "ô",
        "Ã»" to "û",
        "Ã¹" to "ù",
        "Ã¼" to "ü",
        "Ã¶" to "ö",
        "Ã¤" to "ä",
        "ÃŸ" to "ß",
        "Â\u00A0" to " ",
        "Â " to " ",
    )

    /** Collapse repeated spaces and tabs, trim line edges, and cap blank runs. */
    fun fixExtraSpaces(text: String): String {
        val normalized = text.replace("\r\n", "\n").replace('\r', '\n')
        val lines = normalized.split("\n").map { line -> line.replace(SPACE_RUN, " ").trim() }
        return lines.joinToString("\n").replace(EXCESS_BLANK_LINES, "\n\n")
    }

    /**
     * Join words split at a line break. A line ending in a plain hyphen joins
     * the next line only when that line starts with a lowercase letter. A soft
     * hyphen always joins.
     */
    fun fixLineBreakHyphens(text: String): String {
        val normalized = text.replace("\r\n", "\n").replace('\r', '\n')
        val lines = normalized.split("\n").toMutableList()
        val out = ArrayList<String>(lines.size)
        var i = 0
        while (i < lines.size) {
            var current = lines[i]
            while (i + 1 < lines.size) {
                val endsWithSoftHyphen = current.endsWith("\u00AD")
                val endsWithHyphen = LINE_END_HYPHEN.containsMatchIn(current) && !endsWithSoftHyphen
                val nextTrimmed = lines[i + 1].trimStart()
                val nextStartsLower = nextTrimmed.firstOrNull()?.isLowerCase() == true
                if (!endsWithSoftHyphen && !(endsWithHyphen && nextStartsLower)) break

                val joinedBase = if (endsWithSoftHyphen) {
                    current.dropLast(1)
                } else {
                    current.replace(TRAILING_HYPHEN, "")
                }
                current = joinedBase + nextTrimmed
                i += 1
            }
            // A soft hyphen inside a normal word is not a word break in OCR text.
            out += current.replace("\u00AD", "")
            i += 1
        }
        return out.joinToString("\n")
    }

    /** Repair ligatures, common UTF-8 mojibake, non-breaking spaces, and control characters. */
    fun fixEncodingAndLigatures(text: String): String {
        var out = text.replace("\r\n", "\n").replace('\r', '\n')
        for ((bad, good) in LIGATURES) out = out.replace(bad, good)
        for ((bad, good) in MOJIBAKE) out = out.replace(bad, good)
        out = out
            .replace("\u2028", "\n")
            .replace("\u2029", "\n")
            .replace("\u00AD", "")
            .replace("\u200B", "")
            .replace("\u200C", "")
            .replace("\u200D", "")
            .replace("\uFEFF", "")
            .replace(SPACE_RUN, " ")
            .replace(CONTROL_CHARS, "")
        return out
    }

    /** Applies one built-in action to the selected pages (default: all pages). */
    fun applyAction(
        pages: List<PdfPage>,
        action: CleanupAction,
        targetIndices: Set<Int>? = null,
    ): CleanupOutcome {
        if (action == CleanupAction.AUTO_CLEAN) {
            val autoResult = AutoCleanEngine.run(pages)
            val changedLines = autoResult.summary.flaggedHeaderFooterLines +
                autoResult.summary.normalizedTokens +
                autoResult.summary.borderPipesRemoved +
                autoResult.summary.numericSwapsFixed +
                autoResult.summary.consensusFixes +
                autoResult.summary.hyphenJoins
            return CleanupOutcome(
                pages = autoResult.pages,
                changedPages = autoResult.summary.changedPages,
                changedLines = changedLines,
            )
        }
        var changedPages = 0
        var changedLines = 0
        val out = pages.map { page ->
            if (targetIndices != null && page.index !in targetIndices) return@map page
            val result = when (action) {
                CleanupAction.FIX_EXTRA_SPACES -> mapEachLine(page) { fixExtraSpaces(it) }
                CleanupAction.FIX_ENCODING_LIGATURES -> mapEachLine(page) { fixEncodingAndLigatures(it) }
                CleanupAction.FIX_LINE_BREAK_HYPHENS -> joinHyphenatedLines(page)
                CleanupAction.AUTO_CLEAN -> error("Handled above")
            }
            if (result.changedLines > 0) {
                changedPages += 1
                changedLines += result.changedLines
            }
            page.copy(lines = result.lines)
        }
        return CleanupOutcome(out, changedPages, changedLines)
    }

    private fun mapEachLine(page: PdfPage, transform: (String) -> String): LineTransformResult {
        var changed = 0
        val lines = page.lines.map { line ->
            val next = transform(line.text)
            if (next != line.text) {
                changed += 1
                updateLinePreservingGeometry(line, next)
            } else {
                line
            }
        }
        return LineTransformResult(lines, changed)
    }

    /**
     * Joins stacked hyphenated lines while keeping each line's original segment box
     * separate inside [OcrLine.segments] instead of creating a double-tall union box.
     * That preserves true glyph height and font size during PDF overlay rendering.
     */
    internal fun joinHyphenatedLines(page: PdfPage): LineTransformResult {
        val source = page.lines
        val out = ArrayList<OcrLine>(source.size)
        var changed = 0
        var i = 0
        while (i < source.size) {
            var currentText = source[i].text.replace("\u00AD", "")
            var currentSegments = segmentsOf(source[i])
            var currentWords = source[i].safeWords()
            var merges = 0
            while (i + 1 < source.size) {
                val rawPrevText = source[i].text
                val endsWithSoftHyphen = rawPrevText.endsWith("\u00AD")
                val currentEndsWithHyphen = LINE_END_HYPHEN.containsMatchIn(currentText)
                val nextLine = source[i + 1]
                val nextTrimmed = nextLine.text.trimStart()
                val nextStartsLower = nextTrimmed.firstOrNull()?.isLowerCase() == true
                val shouldJoin = endsWithSoftHyphen || (currentEndsWithHyphen && nextStartsLower)
                if (!shouldJoin) break

                // currentText already has soft hyphens removed.
                val base = if (endsWithSoftHyphen) currentText else currentText.replace(TRAILING_HYPHEN, "")
                val nextCleaned = nextTrimmed.replace("\u00AD", "")
                currentText = base + nextCleaned

                // Keep separate segment boxes for the stacked lines (never union vertically).
                val nextSegments = segmentsOf(nextLine).map { seg ->
                    seg.copy(text = seg.text.replace("\u00AD", ""))
                }
                val updatedPrevSegments = if (currentSegments.isNotEmpty()) {
                    val lastIdx = currentSegments.lastIndex
                    val lastSeg = currentSegments[lastIdx]
                    val stripped = if (endsWithSoftHyphen) {
                        lastSeg.text.replace("\u00AD", "")
                    } else {
                        lastSeg.text.replace("\u00AD", "").replace(TRAILING_HYPHEN, "")
                    }
                    currentSegments.dropLast(1) + lastSeg.copy(text = stripped)
                } else {
                    emptyList()
                }
                currentSegments = updatedPrevSegments + nextSegments

                val nextWords = nextLine.safeWords()
                currentWords = currentWords + nextWords

                merges += 1
                i += 1
            }
            val firstLine = source[i - merges]
            if (merges == 0 && currentText == firstLine.text) {
                out += firstLine
            } else {
                if (merges > 0) changed += merges
                out += firstLine.copy(
                    text = currentText,
                    // Keep the primary anchor box (first line's height) instead of a double-tall union.
                    box = firstLine.box,
                    words = currentWords,
                    segments = currentSegments,
                )
            }
            i += 1
        }
        return LineTransformResult(out, changed)
    }

    private fun segmentsOf(line: OcrLine): List<OcrSegment> {
        val existing = line.safeSegments()
        if (existing.isNotEmpty()) return existing
        return listOf(
            OcrSegment(
                id = "${line.id}-s0",
                text = line.text,
                box = line.box,
                words = line.safeWords(),
            ),
        )
    }

    /**
     * Updates a line's text while keeping its original ID and box. When whitespace-delimited
     * word counts still match, child word/segment texts are updated in-place to preserve
     * per-word coordinates.
     */
    internal fun updateLinePreservingGeometry(old: OcrLine, newText: String): OcrLine {
        if (old.text == newText) return old
        val oldWords = old.safeWords()
        val updatedWords = if (oldWords.isNotEmpty()) {
            val tokens = newText.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            if (tokens.size == oldWords.size) {
                oldWords.mapIndexed { idx, w -> w.copy(text = tokens[idx]) }
            } else {
                emptyList()
            }
        } else {
            emptyList()
        }
        val oldSegments = old.safeSegments()
        val updatedSegments = when {
            oldSegments.size == 1 -> listOf(
                oldSegments[0].copy(text = newText, words = updatedWords),
            )
            oldSegments.size > 1 && updatedWords.isNotEmpty() -> {
                var cursor = 0
                oldSegments.map { seg ->
                    val segWordCount = seg.safeWords().size
                    if (segWordCount > 0 && cursor + segWordCount <= updatedWords.size) {
                        val slice = updatedWords.subList(cursor, cursor + segWordCount)
                        cursor += segWordCount
                        seg.copy(text = slice.joinToString(" ") { it.text }, words = slice)
                    } else {
                        seg
                    }
                }
            }
            else -> emptyList()
        }
        return old.copy(
            text = newText,
            words = updatedWords,
            segments = updatedSegments,
        )
    }

    // ---------------------------------------------------------------------
    // Rule application
    // ---------------------------------------------------------------------

    /** Compiles a recipe. Throws PatternSyntaxException for a bad pattern. */
    fun compile(recipe: RuleRecipe): Regex {
        val options = buildSet {
            if (recipe.ignoreCase) add(RegexOption.IGNORE_CASE)
            if (recipe.crossLine) {
                add(RegexOption.MULTILINE)
                add(RegexOption.DOT_MATCHES_ALL)
            }
        }
        return Regex(recipe.find, options)
    }

    /** Runs one recipe on plain text. When crossLine is false this is one line. */
    fun applyRecipeToString(text: String, recipe: RuleRecipe): String {
        if (recipe.find.isEmpty() || text.isEmpty()) return text
        val regex = compile(recipe)
        return if (recipe.global) regex.replace(text, recipe.replacement) else regex.replaceFirst(text, recipe.replacement)
    }

    /**
     * Applies recipes in order to the given pages. Returns new immutable pages.
     * Set [targetIndices] to limit the change to some pages (null = all pages).
     */
    fun applyRecipes(
        pages: List<PdfPage>,
        recipes: List<RuleRecipe>,
        targetIndices: Set<Int>? = null,
    ): RuleOutcome {
        if (recipes.isEmpty()) return RuleOutcome(pages, 0, 0)
        var changedPages = 0
        var replacements = 0
        val out = pages.map { page ->
            if (targetIndices != null && page.index !in targetIndices) return@map page
            val pageResult = applyRecipesToPage(page, recipes)
            if (pageResult.changed) {
                changedPages += 1
                replacements += pageResult.replacements
            }
            pageResult.page
        }
        return RuleOutcome(out, changedPages, replacements)
    }

    fun applyRecipesToPage(page: PdfPage, recipes: List<RuleRecipe>): PageRuleResult {
        var lines = page.lines
        var fallback = page.layoutFallback
        var replacements = 0
        var changed = false

        for (recipe in recipes) {
            if (recipe.find.isEmpty()) continue
            val regex = compile(recipe)
            if (recipe.crossLine) {
                val before = lines.joinToString("\n") { it.text }
                val matches = if (before.isEmpty()) emptySequence() else regex.findAll(before)
                val count = if (recipe.global) matches.count() else minOf(1, matches.count())
                if (count == 0) continue
                val after = if (recipe.global) regex.replace(before, recipe.replacement) else regex.replaceFirst(before, recipe.replacement)
                if (after == before) continue
                replacements += count
                changed = true
                val remapped = remapLines(page.index, lines, after, fallback)
                lines = remapped.first
                fallback = remapped.second
            } else {
                var localChanges = 0
                lines = lines.map { line ->
                    val next = applyRecipeToString(line.text, recipe)
                    if (next != line.text) {
                        localChanges += 1
                        updateLinePreservingGeometry(line, next)
                    } else {
                        line
                    }
                }
                if (localChanges > 0) {
                    changed = true
                    replacements += localChanges
                }
            }
        }
        return PageRuleResult(page.copy(lines = lines, layoutFallback = fallback), changed, replacements)
    }

    /**
     * Maps a changed whole-page text back to OCR lines using LCS sequence alignment.
     *
     * Untouched lines retain their exact original IDs, boxes, words, and segments.
     * Edited lines paired within a diff hunk retain their original line box.
     * Newly inserted lines receive an interpolated box between neighboring anchors
     * rather than wiping out every box on the page.
     */
    fun remapLines(
        pageIndex: Int,
        oldLines: List<OcrLine>,
        newText: String,
        alreadyFallback: Boolean,
    ): Pair<List<OcrLine>, Boolean> {
        val normalized = newText.replace("\r\n", "\n").replace('\r', '\n')
        val parts = if (normalized.isEmpty()) emptyList() else normalized.split("\n")
        if (parts.isEmpty()) return emptyList<OcrLine>() to false

        if (parts.size == oldLines.size) {
            val mapped = oldLines.mapIndexed { i, old ->
                if (parts[i] == old.text) old else updateLinePreservingGeometry(old, parts[i])
            }
            return mapped to alreadyFallback
        }

        val alignments = TextDiff.alignLines(oldLines.map { it.text }, parts)
        val tag = UUID.randomUUID().toString().take(6)
        val newLines = ArrayList<OcrLine>(alignments.size)
        for (i in alignments.indices) {
            val alignment = alignments[i]
            val oldIdx = alignment.oldIndex
            if (oldIdx != null) {
                val old = oldLines[oldIdx]
                newLines += if (alignment.exactMatch) {
                    old
                } else {
                    updateLinePreservingGeometry(old, alignment.text)
                }
            } else {
                val interpolated = interpolateBox(alignments, oldLines, i)
                newLines += OcrLine(
                    id = "p$pageIndex-auto-$tag-$i",
                    text = alignment.text,
                    box = interpolated,
                )
            }
        }
        val needsPageFallback = newLines.none { it.box.isUsable() }
        return newLines to needsPageFallback
    }

    /** Computes a reasonable normalized box between the nearest anchored neighbors. */
    private fun interpolateBox(
        alignments: List<LineAlignment>,
        oldLines: List<OcrLine>,
        targetIndex: Int,
    ): NormalizedBox {
        var prevIdx: Int? = null
        for (k in targetIndex - 1 downTo 0) {
            val oi = alignments[k].oldIndex
            if (oi != null && oldLines[oi].box.isUsable()) {
                prevIdx = k
                break
            }
        }
        var nextIdx: Int? = null
        for (k in targetIndex + 1 until alignments.size) {
            val oi = alignments[k].oldIndex
            if (oi != null && oldLines[oi].box.isUsable()) {
                nextIdx = k
                break
            }
        }

        return when {
            prevIdx != null && nextIdx != null -> {
                val prevBox = oldLines[alignments[prevIdx].oldIndex!!].box
                val nextBox = oldLines[alignments[nextIdx].oldIndex!!].box
                val span = (nextIdx - prevIdx).toFloat().coerceAtLeast(1f)
                val t = (targetIndex - prevIdx).toFloat() / span
                val top = prevBox.top + (nextBox.top - prevBox.top) * t
                val height = ((prevBox.height + nextBox.height) / 2f).coerceIn(0.012f, 0.06f)
                NormalizedBox(
                    left = minOf(prevBox.left, nextBox.left),
                    top = top,
                    right = maxOf(prevBox.right, nextBox.right),
                    bottom = top + height,
                ).clamped()
            }
            prevIdx != null -> {
                val prevBox = oldLines[alignments[prevIdx].oldIndex!!].box
                val step = (targetIndex - prevIdx) * maxOf(prevBox.height, 0.02f)
                val top = (prevBox.top + step).coerceAtMost(0.96f)
                NormalizedBox(prevBox.left, top, prevBox.right, (top + prevBox.height.coerceIn(0.012f, 0.06f))).clamped()
            }
            nextIdx != null -> {
                val nextBox = oldLines[alignments[nextIdx].oldIndex!!].box
                val step = (nextIdx - targetIndex) * maxOf(nextBox.height, 0.02f)
                val top = (nextBox.top - step).coerceAtLeast(0.02f)
                NormalizedBox(nextBox.left, top, nextBox.right, (top + nextBox.height.coerceIn(0.012f, 0.06f))).clamped()
            }
            else -> NormalizedBox(0.05f, 0.05f, 0.95f, 0.08f)
        }
    }

    /**
     * Replaces an entire page with cleaned text (for example from AI page cleanup).
     * Preserves edge blank lines and aligns untouched lines via LCS so existing
     * bounding boxes remain attached to their lines.
     */
    fun replacePageWithLines(
        page: PdfPage,
        cleanedLines: List<String>,
        keepLayoutWhenCountMatches: Boolean = true,
    ): PdfPage {
        val parts = cleanedLines
            .flatMap { it.replace("\r\n", "\n").replace('\r', '\n').split("\n") }
            .map { it.trimEnd() }
        if (parts.all { it.isBlank() }) {
            return page.copy(lines = emptyList())
        }
        if (keepLayoutWhenCountMatches && parts.size == page.lines.size) {
            return page.copy(
                lines = page.lines.mapIndexed { i, old ->
                    if (parts[i] == old.text) old else updateLinePreservingGeometry(old, parts[i])
                },
            )
        }
        val (remapped, needsFallback) = remapLines(
            pageIndex = page.index,
            oldLines = page.lines,
            newText = parts.joinToString("\n"),
            alreadyFallback = page.layoutFallback,
        )
        return page.copy(
            lines = remapped,
            layoutFallback = needsFallback,
        )
    }

    /** Replaces one line's text and keeps its box. */
    fun updateLineText(pages: List<PdfPage>, pageIndex: Int, lineId: String, newText: String): List<PdfPage> =
        pages.map { page ->
            if (page.index != pageIndex) return@map page
            var touched = false
            val lines = page.lines.map { line ->
                if (line.id == lineId && line.text != newText) {
                    touched = true
                    updateLinePreservingGeometry(line, newText)
                } else {
                    line
                }
            }
            if (touched) page.copy(lines = lines) else page
        }
}

data class LineTransformResult(val lines: List<OcrLine>, val changedLines: Int)

data class CleanupOutcome(
    val pages: List<PdfPage>,
    val changedPages: Int,
    val changedLines: Int,
)

data class RuleOutcome(
    val pages: List<PdfPage>,
    val changedPages: Int,
    val replacements: Int,
)

data class PageRuleResult(
    val page: PdfPage,
    val changed: Boolean,
    val replacements: Int,
)
