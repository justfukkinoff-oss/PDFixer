package com.pdfixer.app.engine

import com.pdfixer.app.domain.model.CleanupAction
import com.pdfixer.app.domain.model.NormalizedBox
import com.pdfixer.app.domain.model.OcrLine
import com.pdfixer.app.domain.model.PdfPage
import com.pdfixer.app.domain.model.RuleRecipe
import com.pdfixer.app.domain.model.RuleSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CleanupEngineTest {

    private fun line(id: String, text: String, top: Float): OcrLine =
        OcrLine(id = id, text = text, box = NormalizedBox(0.1f, top, 0.9f, top + 0.04f))

    private fun page(index: Int = 1, vararg texts: String, fallback: Boolean = false): PdfPage =
        PdfPage(
            index = index,
            imagePath = "/tmp/page_$index.jpg",
            widthPx = 1000,
            heightPx = 1400,
            widthPt = 612f,
            heightPt = 792f,
            lines = texts.mapIndexed { i, text -> line("p$index-l$i", text, 0.1f + i * 0.05f) },
            layoutFallback = fallback,
        )

    @Test
    fun fixExtraSpacesCollapsesRunsTrimsLinesAndCapsBlankLines() {
        val input = "Hello   world\t\tagain\n  Second    line  \n\n\n\nNext"
        assertEquals(
            "Hello world again\nSecond line\n\nNext",
            CleanupEngine.fixExtraSpaces(input),
        )
    }

    @Test
    fun fixExtraSpacesActionCountsChangedPagesAndLines() {
        val pages = listOf(
            page(1, "A   B", "clean line"),
            page(2, "C\t\tD"),
        )
        val outcome = CleanupEngine.applyAction(pages, CleanupAction.FIX_EXTRA_SPACES)
        assertEquals(2, outcome.changedPages)
        assertEquals(2, outcome.changedLines)
        assertEquals("A B", outcome.pages[0].lines[0].text)
        assertEquals("clean line", outcome.pages[0].lines[1].text)
        assertEquals("C D", outcome.pages[1].lines[0].text)
        assertEquals(2, outcome.pages[0].lines.size)
    }

    @Test
    fun fixLineBreakHyphensJoinsLowercaseContinuationAndKeepsSeparateSegmentBoxes() {
        val source = page(1, "inter-", "national", "exam-", "ple")
        val outcome = CleanupEngine.applyAction(listOf(source), CleanupAction.FIX_LINE_BREAK_HYPHENS)
        val lines = outcome.pages[0].lines

        assertEquals(2, lines.size)
        assertEquals("international", lines[0].text)
        assertEquals("example", lines[1].text)
        // Primary line box stays single-line height instead of a double-tall union.
        assertEquals(0.1f, lines[0].box.top, 0.0001f)
        assertEquals(0.14f, lines[0].box.bottom, 0.0001f)
        // Separate segment boxes preserve both stacked line coordinates.
        assertEquals(2, lines[0].segments.size)
        assertEquals(0.1f, lines[0].segments[0].box.top, 0.0001f)
        assertEquals(0.14f, lines[0].segments[0].box.bottom, 0.0001f)
        assertEquals(0.15f, lines[0].segments[1].box.top, 0.0001f)
        assertEquals(0.19f, lines[0].segments[1].box.bottom, 0.0001f)
        assertEquals("inter", lines[0].segments[0].text)
        assertEquals("national", lines[0].segments[1].text)
        assertEquals(1, outcome.changedPages)
        assertEquals(2, outcome.changedLines)
    }

    @Test
    fun fixLineBreakHyphensKeepsUppercaseCompoundAndJoinsSoftHyphen() {
        assertEquals("well-\nKnown", CleanupEngine.fixLineBreakHyphens("well-\nKnown"))
        assertEquals("cooperate", CleanupEngine.fixLineBreakHyphens("co\u00AD\noperate"))
        assertEquals("state-of-the-art", CleanupEngine.fixLineBreakHyphens("state-of-the-art"))
        assertEquals("readable", CleanupEngine.fixLineBreakHyphens("read\u00ADable"))
    }

    @Test
    fun fixEncodingRepairsLigaturesMojibakeSpacesAndInvisibleCharacters() {
        val input = "ﬁle ﬂow oﬃce â€™ â€” Ã©\u00A0test\u200B"
        assertEquals("file flow office ’ — é test", CleanupEngine.fixEncodingAndLigatures(input))
        assertEquals("a b", CleanupEngine.fixEncodingAndLigatures("a\u00A0b"))
        assertEquals("line one\nline two", CleanupEngine.fixEncodingAndLigatures("line one\u2028line two"))
    }

    @Test
    fun fixEncodingActionCountsOnlyChangedLines() {
        val source = page(1, "ﬁle", "plain")
        val outcome = CleanupEngine.applyAction(listOf(source), CleanupAction.FIX_ENCODING_LIGATURES)
        assertEquals(1, outcome.changedPages)
        assertEquals(1, outcome.changedLines)
        assertEquals("file", outcome.pages[0].lines[0].text)
        assertEquals("plain", outcome.pages[0].lines[1].text)
    }

    @Test
    fun builtInActionsOnCleanPagesReportNoChanges() {
        val clean = listOf(page(1, "Already clean.", "Second line."))
        for (action in listOf(
            CleanupAction.FIX_EXTRA_SPACES,
            CleanupAction.FIX_LINE_BREAK_HYPHENS,
            CleanupAction.FIX_ENCODING_LIGATURES,
        )) {
            val outcome = CleanupEngine.applyAction(clean, action)
            assertEquals("Action $action should not change clean text", 0, outcome.changedPages)
            assertEquals(0, outcome.changedLines)
            assertEquals(clean, outcome.pages)
        }
    }

    @Test
    fun crossLineRulePreservesUntouchedLineBoxViaLcsAlignment() {
        val source = page(1, "Hello", "World", "Again")
        val recipe = RuleRecipe(
            title = "Join greeting",
            find = "Hello\\nWorld",
            replacement = "Hello World",
            crossLine = true,
            source = RuleSource.OFFLINE,
        )
        val outcome = CleanupEngine.applyRecipes(listOf(source), listOf(recipe))

        assertEquals("Hello World\nAgain", outcome.pages[0].text())
        assertFalse(outcome.pages[0].layoutFallback)
        assertEquals(2, outcome.pages[0].lines.size)
        // Untouched line "Again" retains its exact original ID and box.
        assertEquals("p1-l2", outcome.pages[0].lines[1].id)
        assertEquals(source.lines[2].box, outcome.pages[0].lines[1].box)
        assertEquals(1, outcome.changedPages)
        assertEquals(1, outcome.replacements)
    }

    @Test
    fun sameLineCountRuleKeepsOriginalBoxes() {
        val source = page(1, "teh cat", "teh dog")
        val recipe = RuleRecipe(
            title = "Fix typo",
            find = "teh",
            replacement = "the",
            explanation = "common typo",
        )
        val outcome = CleanupEngine.applyRecipes(listOf(source), listOf(recipe))
        val page = outcome.pages[0]

        assertEquals("the cat\nthe dog", page.text())
        assertFalse(page.layoutFallback)
        assertEquals(source.lines.map { it.box }, page.lines.map { it.box })
        assertEquals(2, outcome.replacements)
    }

    @Test
    fun ruleCanTargetOnlyOnePage() {
        val pages = listOf(page(1, "teh cat"), page(2, "teh dog"))
        val recipe = RuleRecipe(title = "Fix typo", find = "teh", replacement = "the")
        val outcome = CleanupEngine.applyRecipes(pages, listOf(recipe), targetIndices = setOf(2))

        assertEquals("teh cat", outcome.pages[0].text())
        assertEquals("the dog", outcome.pages[1].text())
        assertEquals(1, outcome.changedPages)
        assertEquals(1, outcome.replacements)
    }

    @Test
    fun recipeWithNoMatchLeavesPagesEqual() {
        val pages = listOf(page(1, "Nothing to change"))
        val recipe = RuleRecipe(title = "No match", find = "zzz", replacement = "x")
        val outcome = CleanupEngine.applyRecipes(pages, listOf(recipe))

        assertEquals(pages, outcome.pages)
        assertEquals(0, outcome.changedPages)
        assertEquals(0, outcome.replacements)
    }

    @Test
    fun nonGlobalRuleReplacesOnlyFirstMatch() {
        val recipe = RuleRecipe(title = "First only", find = "a", replacement = "X", global = false)
        assertEquals("Xba a", CleanupEngine.applyRecipeToString("aba a", recipe))
    }

    @Test
    fun updateLineTextKeepsBoxAndIgnoresNoOpEdits() {
        val pages = listOf(page(1, "one", "two"))
        val updated = CleanupEngine.updateLineText(pages, 1, "p1-l1", "TWO")
        assertEquals("TWO", updated[0].lines[1].text)
        assertEquals(pages[0].lines[1].box, updated[0].lines[1].box)
        assertEquals(updated, CleanupEngine.updateLineText(updated, 1, "p1-l1", "TWO"))
        assertEquals(updated, CleanupEngine.updateLineText(updated, 1, "missing", "x"))
    }

    @Test
    fun replacePageWithLinesKeepsBoxesViaAlignmentAndClearsBlankPage() {
        val source = page(1, "one", "two")

        val sameCount = CleanupEngine.replacePageWithLines(source, listOf("ONE", "TWO"))
        assertFalse(sameCount.layoutFallback)
        assertEquals(listOf("ONE", "TWO"), sameCount.lines.map { it.text })
        assertEquals(source.lines.map { it.box }, sameCount.lines.map { it.box })

        val merged = CleanupEngine.replacePageWithLines(source, listOf("one two"))
        assertFalse(merged.layoutFallback)
        assertEquals(listOf("one two"), merged.lines.map { it.text })
        assertEquals(source.lines[0].box, merged.lines[0].box)

        val cleared = CleanupEngine.replacePageWithLines(source, listOf("  ", ""))
        assertTrue(cleared.lines.isEmpty())
    }
}
