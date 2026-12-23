package com.pdfixer.app.engine

import com.pdfixer.app.domain.model.CleanupAction
import com.pdfixer.app.domain.model.NormalizedBox
import com.pdfixer.app.domain.model.OcrLine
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
        var changedPages = 0
        var changedLines = 0
        val out = pages.map { page ->
            if (targetIndices != null && page.index !in targetIndices) return@map page
            val result = when (action) {
                CleanupAction.FIX_EXTRA_SPACES -> mapEachLine(page) { fixExtraSpaces(it) }
                CleanupAction.FIX_ENCODING_LIGATURES -> mapEachLine(page) { fixEncodingAndLigatures(it) }
                CleanupAction.FIX_LINE_BREAK_HYPHENS -> joinHyphenatedLines(page)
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
            if (next != line.text) changed += 1
            line.copy(text = next)
        }
        return LineTransformResult(lines, changed)
    }

    private fun joinHyphenatedLines(page: PdfPage): LineTransformResult {
        // Redaction mode never merges lines, because a merge changes the box.
        if (page.isRedactionMode) return mapEachLine(page) { it.replace("\u00AD", "") }
        val source = page.lines
        val out = ArrayList<OcrLine>(source.size)
        var changed = 0
        var i = 0
        while (i < source.size) {
            var line = source[i].copy(text = source[i].text.replace("\u00AD", ""))
            var merges = 0
            while (i + 1 < source.size) {
                val endsWithSoftHyphen = source[i].text.endsWith("\u00AD")
                val currentEndsWithHyphen = LINE_END_HYPHEN.containsMatchIn(line.text)
                val nextTrimmed = source[i + 1].text.trimStart()
                val nextStartsLower = nextTrimmed.firstOrNull()?.isLowerCase() == true
                val shouldJoin = source[i].text.endsWith("\u00AD") ||
                    (currentEndsWithHyphen && nextStartsLower)
                if (!shouldJoin) break

                // line.text already has soft hyphens removed at the top of the loop.
                val base = if (endsWithSoftHyphen) line.text else line.text.replace(TRAILING_HYPHEN, "")
                line = line.copy(
                    text = base + nextTrimmed,
                    box = line.box.union(source[i + 1].box),
                    // Joined lines cover two rows, so old word boxes no longer fit.
                    words = emptyList(),
                )
                merges += 1
                i += 1
            }
            if (merges > 0) changed += merges
            out += line
            i += 1
        }
        return LineTransformResult(out, changed)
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
                val remapped = remapLines(page.index, lines, after, fallback, page.isRedactionMode)
                lines = remapped.first
                fallback = remapped.second
            } else {
                var localChanges = 0
                lines = lines.map { line ->
                    val next = applyRecipeToString(line.text, recipe)
                    if (next != line.text) localChanges += 1
                    line.copy(text = next)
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
     * Maps a changed whole-page text back to OCR lines.
     *
     * Same line count: boxes stay with their original lines.
     * Different line count (heavy merge/split): positions are no longer trusted,
     * so the page is marked for graceful single-column fallback layout.
     */
    fun remapLines(
        pageIndex: Int,
        oldLines: List<OcrLine>,
        newText: String,
        alreadyFallback: Boolean,
        isRedactionMode: Boolean = false,
    ): Pair<List<OcrLine>, Boolean> {
        val normalized = newText.replace("\r\n", "\n").replace('\r', '\n')
        val parts = if (normalized.isEmpty()) emptyList() else normalized.split("\n")
        if (parts.size == oldLines.size) {
            return oldLines.mapIndexed { i, old -> old.copy(text = parts[i]) } to alreadyFallback
        }
        if (isRedactionMode) {
            // Strict anchoring: keep the original boxes, no single-column fallback.
            val anchored = LineLayout.autoPlaced(oldLines, parts, pageIndex, "auto", isRedactionMode = true)
            return anchored to alreadyFallback
        }
        val newLines = LineLayout.autoPlaced(oldLines, parts, pageIndex, "auto")
        return newLines to true
    }

    /** Replaces an entire page with cleaned text (for example from AI page cleanup). */
    fun replacePageWithLines(
        page: PdfPage,
        cleanedLines: List<String>,
        keepLayoutWhenCountMatches: Boolean = true,
    ): PdfPage {
        val parts = cleanedLines
            .flatMap { it.replace("\r\n", "\n").replace('\r', '\n').split("\n") }
            .map { it.trimEnd() }
            .dropWhile { it.isBlank() }
            .dropLastWhile { it.isBlank() }
        if (parts.isEmpty()) {
            return page.copy(lines = emptyList())
        }
        if (keepLayoutWhenCountMatches && parts.size == page.lines.size) {
            return page.copy(
                lines = page.lines.mapIndexed { i, old -> old.copy(text = parts[i]) },
            )
        }
        if (page.isRedactionMode) {
            val anchored = LineLayout.autoPlaced(
                oldLines = page.lines,
                texts = parts,
                pageIndex = page.index,
                idPrefix = "clean",
                isRedactionMode = true,
            )
            return page.copy(lines = anchored)
        }
        return page.copy(
            lines = LineLayout.autoPlaced(page.lines, parts, page.index, "clean"),
            layoutFallback = true,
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
                    line.copy(text = newText)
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
